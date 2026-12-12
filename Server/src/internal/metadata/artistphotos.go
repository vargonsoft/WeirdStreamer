package metadata

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"html"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"time"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/fileio"
	"github.com/weirdstreamer/server/internal/media"
)

// Artists' photos (docs/MUSIC.md, Artist photos): after matching albums, the job looks for a photo of each
// artist that has a MusicBrainz ID (from their matched releases or tags) and no artist.jpg in their folder:
// fanart.tv's best-liked artist thumbnail (with config.yml's metadata.fanartKey), else the Wikidata entry
// MusicBrainz links them to and its image on Wikimedia Commons, kept with the credit line its licence wants.
// Found ones are kept (fetched again only if their file goes); artists with none are looked at again after
// 30 days.

const artistPhotoWait = 30 * 24 * time.Hour

// The sites asked (variables for the tests).
var (
	fanartAPI      = "https://webservice.fanart.tv/v3/music/"
	wikidataEntity = "https://www.wikidata.org/wiki/Special:EntityData/"
	commonsAPI     = "https://commons.wikimedia.org/w/api.php"
)

// photoHTTP fetches from fanart.tv and Wikimedia.
var photoHTTP = &http.Client{Timeout: 60 * time.Second}

// FanartKey is the fanart.tv key in use ("" when none is set).
func FanartKey() string {
	if config.GlobalConfig == nil {
		return ""
	}
	return strings.TrimSpace(config.GlobalConfig.Metadata.FanartKey)
}

// artistPhotos looks for the photos due, saying what it found for the job's result ("" when nothing was due).
func (m *MusicMatcher) artistPhotos(ctx context.Context) string {
	known, err := m.db.MusicArtistPhotos()
	if err != nil {
		log.Printf("[MUSIC] Artist photos: %v", err)
		return ""
	}
	due := map[string]string{} // MusicBrainz ID: name
	for _, lib := range config.GlobalConfig.Media.Paths {
		if !lib.Music() {
			continue
		}
		x, err := m.indexes.For(lib)
		if err != nil {
			continue
		}
		for _, ar := range x.Artists {
			if ar.MBID == "" || (ar.Photo != "" && ar.Photo != media.ArtistPhotoFile(ar.MBID)) {
				continue // none to look for, or a picture in their folder
			}
			if p, ok := known[ar.MBID]; ok {
				if p.Source != "" {
					if _, err := os.Stat(p.File); err == nil {
						continue
					}
				} else if time.Since(time.Unix(p.CheckedAt, 0)) < artistPhotoWait {
					continue
				}
			}
			due[ar.MBID] = ar.Name
		}
	}
	if len(due) == 0 {
		return ""
	}
	ids := make([]string, 0, len(due))
	for id := range due {
		ids = append(ids, id)
	}
	sort.Strings(ids)
	m.job.SetTotal(len(ids))
	found, failed := 0, 0
	for _, id := range ids {
		if !m.job.Wait(ctx, nil) {
			return ""
		}
		m.job.SetDetail(due[id])
		p, err := m.findArtistPhoto(ctx, id)
		m.job.Step(1)
		if ctx.Err() != nil {
			return ""
		}
		if err != nil {
			failed++
			log.Printf("[MUSIC] Photo of %s: %v", due[id], err)
			continue // looked for again next run
		}
		if err := m.db.SaveMusicArtistPhoto(p); err != nil {
			log.Printf("[MUSIC] Photo of %s: %v", due[id], err)
			continue
		}
		if p.Source != "" {
			found++
		}
	}
	result := fmt.Sprintf("artist photos: %d looked for, %d found", len(ids), found)
	if failed > 0 {
		result += fmt.Sprintf(", %d failed", failed)
	}
	return result
}

// findArtistPhoto looks for an artist's photo on fanart.tv, then Wikimedia Commons, and saves the one found.
// A row with no source says there's none; an error that the sites couldn't be asked.
func (m *MusicMatcher) findArtistPhoto(ctx context.Context, mbid string) (database.ArtistPhoto, error) {
	row := database.ArtistPhoto{MBID: mbid}
	file := media.ArtistPhotoFile(mbid)
	if file == "" {
		return row, errors.New("no artwork folder")
	}
	if key := FanartKey(); key != "" {
		u, err := fanartPhoto(ctx, key, mbid)
		if err != nil {
			return row, err
		}
		if u != "" {
			if err := downloadPhoto(ctx, u, file); err != nil {
				return row, err
			}
			row.Source, row.File = "fanart", file
			return row, nil
		}
	}
	u, credit, err := m.commonsPhoto(ctx, mbid)
	if err != nil || u == "" {
		return row, err
	}
	if err := downloadPhoto(ctx, u, file); err != nil {
		return row, err
	}
	row.Source, row.File, row.Credit = "commons", file, credit
	return row, nil
}

// fanartPhoto is the address of fanart.tv's best-liked thumbnail of the artist, "" when it has none.
func fanartPhoto(ctx context.Context, key, mbid string) (string, error) {
	var reply struct {
		Thumbs []struct {
			URL   string `json:"url"`
			Likes string `json:"likes"`
		} `json:"artistthumb"`
	}
	status, err := getJSON(ctx, fanartAPI+url.PathEscape(mbid)+"?api_key="+url.QueryEscape(key), &reply)
	switch {
	case status == http.StatusNotFound:
		return "", nil // no images of them
	case status == http.StatusUnauthorized || status == http.StatusForbidden:
		return "", errors.New("fanart.tv refused the key (config.yml's metadata.fanartKey)")
	case err != nil:
		return "", fmt.Errorf("fanart.tv: %w", err)
	}
	best, bestLikes := "", -1
	for _, t := range reply.Thumbs {
		var likes int
		fmt.Sscan(t.Likes, &likes)
		if t.URL != "" && likes > bestLikes {
			best, bestLikes = t.URL, likes
		}
	}
	return best, nil
}

// commonsPhoto is the address of the artist's Wikidata image on Wikimedia Commons (1000 px across) and
// its credit line, "" when MusicBrainz links them to no Wikidata entry or it has no image.
func (m *MusicMatcher) commonsPhoto(ctx context.Context, mbid string) (string, string, error) {
	var artist struct {
		Relations []struct {
			Type string `json:"type"`
			URL  struct {
				Resource string `json:"resource"`
			} `json:"url"`
		} `json:"relations"`
	}
	if err := m.mb.get(ctx, "/artist/"+url.PathEscape(mbid), url.Values{"inc": {"url-rels"}}, &artist); err != nil {
		if err == errMBNotFound {
			return "", "", nil
		}
		return "", "", err
	}
	qid := ""
	for _, r := range artist.Relations {
		if r.Type == "wikidata" {
			qid = r.URL.Resource[strings.LastIndex(r.URL.Resource, "/")+1:]
			break
		}
	}
	if !regexp.MustCompile(`^Q[0-9]+$`).MatchString(qid) {
		return "", "", nil
	}
	var entity struct {
		Entities map[string]struct {
			Claims map[string][]struct {
				Mainsnak struct {
					Datavalue struct {
						Value json.RawMessage `json:"value"`
					} `json:"datavalue"`
				} `json:"mainsnak"`
			} `json:"claims"`
		} `json:"entities"`
	}
	if _, err := getJSON(ctx, wikidataEntity+qid+".json", &entity); err != nil {
		return "", "", fmt.Errorf("Wikidata: %w", err)
	}
	var name string
	for _, e := range entity.Entities {
		if images := e.Claims["P18"]; len(images) > 0 {
			json.Unmarshal(images[0].Mainsnak.Datavalue.Value, &name)
		}
	}
	if name == "" {
		return "", "", nil
	}
	q := url.Values{"action": {"query"}, "format": {"json"}, "prop": {"imageinfo"}, "iiprop": {"url|extmetadata"},
		"iiurlwidth": {"1000"}, "titles": {"File:" + name}}
	var info struct {
		Query struct {
			Pages map[string]struct {
				ImageInfo []struct {
					ThumbURL string `json:"thumburl"`
					Meta     map[string]struct {
						Value json.RawMessage `json:"value"` // text, or for some fields a number
					} `json:"extmetadata"`
				} `json:"imageinfo"`
			} `json:"pages"`
		} `json:"query"`
	}
	if _, err := getJSON(ctx, commonsAPI+"?"+q.Encode(), &info); err != nil {
		return "", "", fmt.Errorf("Wikimedia Commons: %w", err)
	}
	for _, p := range info.Query.Pages {
		if len(p.ImageInfo) == 0 || p.ImageInfo[0].ThumbURL == "" {
			continue
		}
		ii := p.ImageInfo[0]
		text := func(field string) string {
			var s string
			json.Unmarshal(ii.Meta[field].Value, &s)
			return plainText(s)
		}
		return ii.ThumbURL, commonsCredit(text("Artist"), text("LicenseShortName")), nil
	}
	return "", "", nil
}

// commonsCredit is a Commons photo's credit line: "Photo: Jane Doe, CC BY-SA 4.0, Wikimedia Commons".
func commonsCredit(author, licence string) string {
	parts := []string{}
	if author != "" {
		parts = append(parts, author)
	}
	if licence != "" {
		parts = append(parts, licence)
	}
	parts = append(parts, "Wikimedia Commons")
	return "Photo: " + strings.Join(parts, ", ")
}

var tags = regexp.MustCompile(`<[^>]*>`)

// plainText is Commons' HTML metadata as one line of text.
func plainText(s string) string {
	return strings.Join(strings.Fields(html.UnescapeString(tags.ReplaceAllString(s, " "))), " ")
}

// getJSON reads a JSON reply into out, giving the status. Errors never carry the address (fanart.tv's has the key).
func getJSON(ctx context.Context, address string, out any) (int, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, address, nil)
	if err != nil {
		return 0, errors.New("bad address")
	}
	req.Header.Set("User-Agent", mbAgent)
	req.Header.Set("Accept", "application/json")
	resp, err := photoHTTP.Do(req)
	if err != nil {
		return 0, withoutURL(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return resp.StatusCode, errors.New(resp.Status)
	}
	return resp.StatusCode, json.NewDecoder(io.LimitReader(resp.Body, 8<<20)).Decode(out)
}

// downloadPhoto saves an image from fanart.tv or Wikimedia to path.
func downloadPhoto(ctx context.Context, address, path string) error {
	u, err := url.Parse(address)
	if err != nil || (u.Host != "assets.fanart.tv" && !strings.HasSuffix(u.Host, ".wikimedia.org")) {
		return fmt.Errorf("not a fanart.tv or Wikimedia image: %s", address)
	}
	u.Scheme = "https"
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u.String(), nil)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", mbAgent)
	resp, err := photoHTTP.Do(req)
	if err != nil {
		return withoutURL(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("%s: %s", u.Host, resp.Status)
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	part := path + ".part"
	f, err := fileio.Create(part)
	if err != nil {
		return err
	}
	_, err = io.Copy(f, io.LimitReader(resp.Body, 32<<20))
	if cerr := f.Close(); err == nil {
		err = cerr
	}
	if err != nil {
		os.Remove(part)
		return withoutURL(err)
	}
	return fileio.Rename(part, path)
}

// withoutURL is a request's error without the address Go's client puts in it.
func withoutURL(err error) error {
	var u *url.Error
	if errors.As(err, &u) {
		return u.Err
	}
	return err
}
