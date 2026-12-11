package metadata

import (
	"context"
	"log"
	"net/url"
	"sort"
	"strings"

	"github.com/weirdstreamer/server/internal/cdimage"
	"github.com/weirdstreamer/server/internal/media"
	"github.com/weirdstreamer/server/internal/models"
)

// DiscReleases are the releases MusicBrainz has a disc ID on, with their media's disc IDs and their
// recordings' ISRCs (none when it doesn't know the disc).
func (c *MBClient) DiscReleases(ctx context.Context, discID string) ([]models.MBRelease, error) {
	var out struct {
		Releases []models.MBRelease `json:"releases"`
	}
	q := url.Values{"inc": {"recordings artist-credits labels release-groups isrcs"}, "cdstubs": {"no"}}
	if err := c.get(ctx, "/discid/"+url.PathEscape(discID), q, &out); err != nil {
		if err == errMBNotFound {
			return nil, nil
		}
		return nil, err
	}
	return out.Releases, nil
}

// albumDiscs are the CD images an album's tracks come from, in their order ("" none: files).
func albumDiscs(a *media.MusicAlbum) []*cdimage.Disc {
	var out []*cdimage.Disc
	seen := map[string]bool{}
	for _, t := range a.Tracks {
		sheet, _, ok := cdimage.SplitTrack(t.Path)
		if !ok || seen[sheet] {
			continue
		}
		seen[sheet] = true
		d, err := cdimage.Load(sheet)
		if err != nil {
			log.Printf("[MUSIC] Can't read %s: %v", sheet, err)
			continue
		}
		out = append(out, d)
	}
	return out
}

// byDiscID finds an album of CD images by their disc IDs (docs/MUSIC.md): the releases MusicBrainz has
// the first disc on, those with the album's other discs too first, then the one whose barcode is the
// disc's, then the most ISRCs in common, then a US release, then the earliest. nil when MusicBrainz
// doesn't know the disc.
func (m *MusicMatcher) byDiscID(ctx context.Context, a *media.MusicAlbum) (*models.MBRelease, error) {
	discs := albumDiscs(a)
	if len(discs) == 0 {
		return nil, nil
	}
	releases, err := m.mb.DiscReleases(ctx, discs[0].DiscID())
	if err != nil || len(releases) == 0 {
		return nil, err
	}
	best := ChooseDiscRelease(releases, discs)
	log.Printf("[MUSIC] %q: disc ID %s is on %d release(s), choosing %s (%s %s)", a.TagTitle, discs[0].DiscID(),
		len(releases), best.ID, best.Country, best.Date)
	return m.mb.Release(ctx, best.ID) // in full: genres and the rest
}

// ChooseDiscRelease picks the release of a disc's (see byDiscID).
func ChooseDiscRelease(releases []models.MBRelease, discs []*cdimage.Disc) *models.MBRelease {
	ids := map[string]bool{}
	isrcs := map[string]bool{}
	catalog := ""
	for _, d := range discs {
		ids[d.DiscID()] = true
		if catalog == "" {
			catalog = strings.TrimLeft(d.Catalog, "0")
		}
		for _, t := range d.Tracks {
			if t.ISRC != "" {
				isrcs[t.ISRC] = true
			}
		}
	}
	type scored struct {
		r                    *models.MBRelease
		discs, isrcs         int
		barcode, us, undated bool
	}
	list := make([]scored, len(releases))
	for i := range releases {
		r := &releases[i]
		s := scored{r: r, us: r.Country == "US", undated: r.Date == ""}
		s.barcode = catalog != "" && strings.TrimLeft(r.Barcode, "0") == catalog
		for _, md := range r.Media {
			for _, d := range md.Discs {
				if ids[d.ID] {
					s.discs++
				}
			}
			for _, t := range md.Tracks {
				for _, code := range t.Recording.ISRCs {
					if isrcs[code] {
						s.isrcs++
					}
				}
			}
		}
		list[i] = s
	}
	sort.SliceStable(list, func(i, j int) bool {
		a, b := list[i], list[j]
		switch {
		case a.discs != b.discs:
			return a.discs > b.discs
		case a.barcode != b.barcode:
			return a.barcode
		case a.isrcs != b.isrcs:
			return a.isrcs > b.isrcs
		case a.us != b.us:
			return a.us
		case a.undated != b.undated:
			return !a.undated
		}
		return a.r.Date < b.r.Date
	})
	return list[0].r
}
