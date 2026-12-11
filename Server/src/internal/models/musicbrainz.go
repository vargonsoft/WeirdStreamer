package models

import (
	"strconv"
	"strings"
)

// MusicBrainz's release as its web service gives it (JSON, ws/2), with what the music libraries use.

type MBRelease struct {
	ID              string         `json:"id"`
	Title           string         `json:"title"`
	Date            string         `json:"date,omitempty"`
	Country         string         `json:"country,omitempty"`
	Status          string         `json:"status,omitempty"`
	Disambiguation  string         `json:"disambiguation,omitempty"`
	ArtistCredit    []MBCredit     `json:"artist-credit,omitempty"`
	ReleaseGroup    MBReleaseGroup `json:"release-group"`
	Genres          []MBGenre      `json:"genres,omitempty"`
	Media           []MBMedium     `json:"media,omitempty"`
	LabelInfo       []MBLabelInfo  `json:"label-info,omitempty"`
	Barcode         string         `json:"barcode,omitempty"`
	CoverArtArchive struct {
		Front bool `json:"front"`
		Count int  `json:"count"`
	} `json:"cover-art-archive"`
	TrackCount int `json:"track-count,omitempty"` // search results
	Score      int `json:"score,omitempty"`       // search results: MusicBrainz's own, 0 to 100
}

type MBReleaseGroup struct {
	ID               string    `json:"id"`
	Title            string    `json:"title,omitempty"`
	PrimaryType      string    `json:"primary-type,omitempty"`
	FirstReleaseDate string    `json:"first-release-date,omitempty"`
	Genres           []MBGenre `json:"genres,omitempty"`
}

type MBCredit struct {
	Name       string `json:"name"`
	JoinPhrase string `json:"joinphrase,omitempty"`
	Artist     struct {
		ID       string `json:"id"`
		Name     string `json:"name"`
		SortName string `json:"sort-name,omitempty"`
	} `json:"artist"`
}

type MBGenre struct {
	Name  string `json:"name"`
	Count int    `json:"count"`
}

type MBLabelInfo struct {
	CatalogNumber string `json:"catalog-number,omitempty"`
	Label         *struct {
		Name string `json:"name"`
	} `json:"label,omitempty"`
}

type MBMedium struct {
	Position   int       `json:"position"`
	Format     string    `json:"format,omitempty"`
	Title      string    `json:"title,omitempty"`
	TrackCount int       `json:"track-count"`
	Tracks     []MBTrack `json:"tracks,omitempty"`
	Discs      []struct {
		ID string `json:"id"`
	} `json:"discs,omitempty"` // the disc IDs read from copies of it
}

type MBTrack struct {
	ID           string     `json:"id"`
	Number       string     `json:"number,omitempty"`
	Position     int        `json:"position"`
	Title        string     `json:"title"`
	Length       int        `json:"length,omitempty"` // milliseconds
	ArtistCredit []MBCredit `json:"artist-credit,omitempty"`
	Recording    struct {
		ID     string   `json:"id"`
		Title  string   `json:"title,omitempty"`
		Length int      `json:"length,omitempty"`
		ISRCs  []string `json:"isrcs,omitempty"`
	} `json:"recording"`
}

// Credit is an artist credit as written: "Simon & Garfunkel", "Queen feat. David Bowie".
func Credit(c []MBCredit) string {
	var b strings.Builder
	for _, a := range c {
		b.WriteString(a.Name)
		b.WriteString(a.JoinPhrase)
	}
	return strings.TrimSpace(b.String())
}

// Year is a MusicBrainz date's year ("1987-03-09", "1987"), 0 when it has none.
func (r *MBRelease) Year() int {
	for _, d := range []string{r.ReleaseGroup.FirstReleaseDate, r.Date} {
		if len(d) >= 4 {
			y := 0
			for _, c := range d[:4] {
				if c < '0' || c > '9' {
					y = -1
					break
				}
				y = y*10 + int(c-'0')
			}
			if y > 0 {
				return y
			}
		}
	}
	return 0
}

// TrackTotal is the release's number of tracks on every medium.
func (r *MBRelease) TrackTotal() int {
	n := 0
	for _, m := range r.Media {
		n += m.TrackCount
	}
	if n == 0 {
		n = r.TrackCount
	}
	return n
}

// Formats is its media's formats, joined: "CD", "2×CD", "Digital Media".
func (r *MBRelease) Formats() string {
	counts, order := map[string]int{}, []string{}
	for _, m := range r.Media {
		f := m.Format
		if f == "" {
			f = "Unknown"
		}
		if counts[f] == 0 {
			order = append(order, f)
		}
		counts[f]++
	}
	parts := make([]string, 0, len(order))
	for _, f := range order {
		if counts[f] > 1 {
			parts = append(parts, strconv.Itoa(counts[f])+"×"+f)
		} else {
			parts = append(parts, f)
		}
	}
	return strings.Join(parts, " + ")
}

// Label is the release's first label.
func (r *MBRelease) Label() string {
	for _, l := range r.LabelInfo {
		if l.Label != nil && l.Label.Name != "" {
			return l.Label.Name
		}
	}
	return ""
}

// GenreNames is the release's genres (its group's when it has none), most voted first, up to 3.
func (r *MBRelease) GenreNames() []string {
	g := r.Genres
	if len(g) == 0 {
		g = r.ReleaseGroup.Genres
	}
	best := append([]MBGenre{}, g...)
	for i := 1; i < len(best); i++ {
		for j := i; j > 0 && best[j].Count > best[j-1].Count; j-- {
			best[j], best[j-1] = best[j-1], best[j]
		}
	}
	out := []string{}
	for _, x := range best {
		if len(out) == 3 {
			break
		}
		out = append(out, strings.ToUpper(x.Name[:1])+x.Name[1:])
	}
	return out
}
