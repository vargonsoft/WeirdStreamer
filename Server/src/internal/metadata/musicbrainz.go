package metadata

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/weirdstreamer/server/internal/fileio"
	"github.com/weirdstreamer/server/internal/models"
)

// MusicBrainz's web service and the Cover Art Archive (docs/MUSIC.md, Sources): no key, one request a
// second to MusicBrainz across the server, and a User-Agent naming the program and the project's page
// (never the user's address).

const (
	mbAPI   = "https://musicbrainz.org/ws/2"
	caaAPI  = "https://coverartarchive.org"
	mbAgent = "WeirdStreamer/1.0 ( https://github.com/vargonsoft/WeirdStreamer )"
)

// MBClient asks MusicBrainz, keeping to its rate.
type MBClient struct {
	http  *http.Client
	base  string
	caa   string
	mu    sync.Mutex
	next  time.Time
	slow  time.Time // until then, requests are 2 s apart: MusicBrainz refused one
	stats RequestStats
}

// RequestStats counts a service's requests: those sent, those refused (and tried again), and the time
// spent waiting for answers. The matching job logs them, to show where its time goes.
type RequestStats struct {
	Service           string
	Requests, Refused int
	Answering         time.Duration
}

// Less is the counts since before.
func (s RequestStats) Less(before RequestStats) RequestStats {
	return RequestStats{s.Service, s.Requests - before.Requests, s.Refused - before.Refused, s.Answering - before.Answering}
}

func (s RequestStats) String() string {
	if s.Requests == 0 {
		return "no " + s.Service + " requests"
	}
	return fmt.Sprintf("%d %s requests, %d refused, %.1f s each to answer", s.Requests, s.Service, s.Refused,
		s.Answering.Seconds()/float64(s.Requests))
}

// add counts a request and its answer time.
func (s *RequestStats) add(took time.Duration, refused bool) {
	s.Requests++
	s.Answering += took
	if refused {
		s.Refused++
	}
}

// Stats is the client's counts so far.
func (c *MBClient) Stats() RequestStats {
	c.mu.Lock()
	defer c.mu.Unlock()
	st := c.stats
	st.Service = "MusicBrainz"
	return st
}

// count adds a request and its answer time to the counts.
func (c *MBClient) count(took time.Duration, refused bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.stats.add(took, refused)
}

// MusicBrainz is the server's one client, so its requests share the rate.
var MusicBrainz = &MBClient{http: &http.Client{Timeout: 60 * time.Second}, base: mbAPI, caa: caaAPI}

var errMBNotFound = errors.New("not found on MusicBrainz")

// wait holds a request until its turn: mbGap after the one before (mbSlowGap for a while after a refusal).
func (c *MBClient) wait(ctx context.Context) error {
	c.mu.Lock()
	at := time.Now()
	if c.next.After(at) {
		at = c.next
	}
	gap := mbGap
	if at.Before(c.slow) {
		gap = mbSlowGap
	}
	c.next = at.Add(gap)
	c.mu.Unlock()
	select {
	case <-time.After(time.Until(at)):
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

func (c *MBClient) get(ctx context.Context, path string, q url.Values, out any) error {
	q.Set("fmt", "json")
	for try := 0; ; try++ {
		if err := c.wait(ctx); err != nil {
			return err
		}
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.base+path+"?"+q.Encode(), nil)
		if err != nil {
			return err
		}
		req.Header.Set("User-Agent", mbAgent)
		req.Header.Set("Accept", "application/json")
		sent := time.Now()
		resp, err := c.http.Do(req)
		if err != nil {
			c.count(time.Since(sent), false)
			return err
		}
		body, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
		resp.Body.Close()
		refused := resp.StatusCode == http.StatusServiceUnavailable || resp.StatusCode == http.StatusTooManyRequests ||
			resp.StatusCode == http.StatusBadGateway || resp.StatusCode == http.StatusGatewayTimeout
		c.count(time.Since(sent), refused)
		if err != nil {
			return err
		}
		switch {
		case resp.StatusCode == http.StatusOK:
			return json.Unmarshal(body, out)
		case resp.StatusCode == http.StatusNotFound:
			return errMBNotFound
		case refused && try < len(mbRetryDelays):
			// Over the rate, or MusicBrainz is busy (it turns some requests away whenever it's loaded): a few
			// seconds' wait is enough. Doubling to 32 s made each refusal cost a minute, and albums took one each.
			// After a refusal, requests go slower for a minute.
			c.mu.Lock()
			c.next = time.Now().Add(max(mbRetryDelays[try], retryAfter(resp.Header.Get("Retry-After"))))
			c.slow = time.Now().Add(mbSlowFor)
			c.mu.Unlock()
			continue
		default:
			return fmt.Errorf("MusicBrainz: %s", resp.Status)
		}
	}
}

// The gap between requests' starts, and after a refusal the gap and for how long. MusicBrainz allows one a
// second, but at 1.1 s a third were refused, and with 2 s only after a refusal still a fifth (2026-12-12).
const (
	mbGap     = 1500 * time.Millisecond
	mbSlowGap = 3 * time.Second
	mbSlowFor = time.Minute
)

// mbRetryDelays: the waits before trying a refused request again (36 s in all).
var mbRetryDelays = []time.Duration{2 * time.Second, 3 * time.Second, 4 * time.Second, 5 * time.Second,
	6 * time.Second, 8 * time.Second, 8 * time.Second}

// retryAfter is a Retry-After header's seconds (0 for none, or a date).
func retryAfter(h string) time.Duration {
	n, err := strconv.Atoi(strings.TrimSpace(h))
	if err != nil || n <= 0 {
		return 0
	}
	return min(time.Duration(n)*time.Second, time.Minute)
}

// Release is a release with its media, tracks, artists, genres and release group.
func (c *MBClient) Release(ctx context.Context, id string) (*models.MBRelease, error) {
	var r models.MBRelease
	q := url.Values{"inc": {"recordings artist-credits genres release-groups media labels"}}
	if err := c.get(ctx, "/release/"+url.PathEscape(id), q, &r); err != nil {
		return nil, err
	}
	return &r, nil
}

// SearchReleases finds releases by album title and artist (either may be empty), best first: by their
// words, any of them (tags differ from MusicBrainz: "Depeche Mode 101" is "101", a hyphen an en dash), so
// MusicBrainz ranks them and ScoreRelease decides.
func (c *MBClient) SearchReleases(ctx context.Context, album, artist string, limit int) ([]models.MBRelease, error) {
	var parts []string
	// "Depeche Mode 101" is "101" there: the artist's name leading the album's would rank every album
	// named with it first
	if rest, ok := cutPrefixFold(album, artist); ok && strings.TrimSpace(rest) != "" && artist != "" {
		album = rest
	}
	if album != "" {
		parts = append(parts, `release:(`+luceneEscape(album)+`)`)
	}
	if artist != "" && !strings.EqualFold(artist, "Various Artists") {
		parts = append(parts, `artist:(`+luceneEscape(artist)+`)`)
	}
	if len(parts) == 0 {
		return nil, nil
	}
	var out struct {
		Releases []models.MBRelease `json:"releases"`
	}
	q := url.Values{"query": {strings.Join(parts, " AND ")}, "limit": {fmt.Sprint(limit)}}
	if err := c.get(ctx, "/release", q, &out); err != nil {
		return nil, err
	}
	return out.Releases, nil
}

// GroupReleases is a release group's releases (a remaster, a deluxe edition…), with their media.
func (c *MBClient) GroupReleases(ctx context.Context, groupID string) ([]models.MBRelease, error) {
	var out struct {
		Releases []models.MBRelease `json:"releases"`
	}
	q := url.Values{"release-group": {groupID}, "inc": {"media artist-credits labels"}, "limit": {"100"}}
	if err := c.get(ctx, "/release", q, &out); err != nil {
		return nil, err
	}
	return out.Releases, nil
}

// cutPrefixFold cuts prefix (any case, then a space, "-" or ":") off s.
func cutPrefixFold(s, prefix string) (string, bool) {
	if prefix == "" || len(s) <= len(prefix) || !strings.EqualFold(s[:len(prefix)], prefix) {
		return s, false
	}
	rest := s[len(prefix):]
	if !strings.ContainsAny(rest[:1], " -:") {
		return s, false
	}
	return strings.TrimLeft(rest, " -:"), true
}

// luceneEscape makes a phrase safe for MusicBrainz's search syntax: its special characters become
// spaces (escaped with backslashes, MusicBrainz answered such searches with 503s; the phrase's words
// match the same either way).
func luceneEscape(s string) string {
	words := strings.Fields(strings.Map(func(r rune) rune {
		if strings.ContainsRune(`+-&|!(){}[]^"~*?:\/`, r) {
			return ' '
		}
		return r
	}, s))
	for i, w := range words {
		if w == "AND" || w == "OR" || w == "NOT" { // operators, upper case only
			words[i] = strings.ToLower(w)
		}
	}
	return strings.Join(words, " ")
}

// CAAImageID is a picture's ID, which the Cover Art Archive sends as a string for some releases and a
// number for others.
type CAAImageID string

func (id *CAAImageID) UnmarshalJSON(b []byte) error {
	var n json.Number
	if err := json.Unmarshal(b, &n); err != nil {
		return err
	}
	*id = CAAImageID(n)
	return nil
}

// CAAImage is one of a release's pictures on the Cover Art Archive.
type CAAImage struct {
	ID         CAAImageID `json:"id"`
	Image      string     `json:"image"`
	Front      bool       `json:"front"`
	Back       bool       `json:"back"`
	Types      []string   `json:"types"`
	Thumbnails struct {
		Small string `json:"250"`
		Large string `json:"500"`
		Huge  string `json:"1200"`
	} `json:"thumbnails"`
}

// CoverArt lists a release's pictures (none: an empty list).
func (c *MBClient) CoverArt(ctx context.Context, releaseID string) ([]CAAImage, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.caa+"/release/"+url.PathEscape(releaseID), nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", mbAgent)
	resp, err := c.http.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusNotFound {
		return nil, nil
	}
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("Cover Art Archive: %s", resp.Status)
	}
	var out struct {
		Images []CAAImage `json:"images"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 4<<20)).Decode(&out); err != nil {
		return nil, err
	}
	return out.Images, nil
}

// Best is the picture's largest size the archive has (1200 px, else the original).
func (i CAAImage) Best() string {
	if i.Thumbnails.Huge != "" {
		return i.Thumbnails.Huge
	}
	return i.Image
}

// DownloadCover saves a Cover Art Archive picture to path (made through a part file).
func (c *MBClient) DownloadCover(ctx context.Context, imageURL, path string) error {
	u, err := url.Parse(imageURL)
	if err != nil || (u.Host != "coverartarchive.org" && !strings.HasSuffix(u.Host, ".archive.org")) {
		return fmt.Errorf("not a Cover Art Archive address: %s", imageURL)
	}
	u.Scheme = "https"
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u.String(), nil)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", mbAgent)
	resp, err := c.http.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("Cover Art Archive: %s", resp.Status)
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
		return err
	}
	return fileio.Rename(part, path)
}
