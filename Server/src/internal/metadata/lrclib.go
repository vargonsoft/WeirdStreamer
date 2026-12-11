package metadata

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/media"
)

// LRCLIB (lrclib.net, no key) has timed and plain lyrics, found by artist, title, album and length
// (docs/MUSIC.md, Lyrics). Asked only when a track's lyrics are wanted and it has none of its own; its
// answers are kept in the media database's music_lyrics, an answer of none for 30 days.

const (
	lrclibAPI      = "https://lrclib.net/api"
	lyricsMissDays = 30
)

// LRCLib asks LRCLIB, two requests at a time, and keeps what it says.
type LRCLib struct {
	db    *database.DB
	http  *http.Client
	base  string
	slots chan struct{}

	mu      sync.Mutex
	pending map[string]*lyricsCall // the same track asked twice at once waits for one answer
}

type lyricsCall struct {
	done   chan struct{}
	lyrics *media.Lyrics
	err    error
}

func NewLRCLib(db *database.DB) *LRCLib {
	return &LRCLib{db: db, http: &http.Client{Timeout: 20 * time.Second}, base: lrclibAPI,
		slots: make(chan struct{}, 2), pending: map[string]*lyricsCall{}}
}

// lyricsKey is how an answer is stored: the names as compared (case and spacing aside) and the whole seconds.
func lyricsKey(artist, title, album string, duration float64) string {
	f := func(s string) string { return strings.Join(strings.Fields(strings.ToLower(s)), " ") }
	return fmt.Sprintf("%s\x1f%s\x1f%s\x1f%d", f(artist), f(title), f(album), int(math.Round(duration)))
}

// Get gives LRCLIB's lyrics for the track (an empty Lyrics when it has none), from the database when asked
// before. An error means LRCLIB couldn't be asked now.
func (c *LRCLib) Get(ctx context.Context, artist, title, album string, duration float64) (*media.Lyrics, error) {
	if strings.TrimSpace(title) == "" || strings.TrimSpace(artist) == "" {
		return &media.Lyrics{}, nil
	}
	key := lyricsKey(artist, title, album, duration)
	if text, at, ok, err := c.db.MusicLyrics(key); err == nil && ok {
		if text != "" {
			var l media.Lyrics
			if json.Unmarshal([]byte(text), &l) == nil {
				return &l, nil
			}
		} else if time.Since(time.Unix(at, 0)) < lyricsMissDays*24*time.Hour {
			return &media.Lyrics{}, nil
		}
	}

	c.mu.Lock()
	if call := c.pending[key]; call != nil {
		c.mu.Unlock()
		select {
		case <-call.done:
			return call.lyrics, call.err
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
	call := &lyricsCall{done: make(chan struct{})}
	c.pending[key] = call
	c.mu.Unlock()
	defer func() {
		c.mu.Lock()
		delete(c.pending, key)
		c.mu.Unlock()
		close(call.done)
	}()

	// Not the request's context: a client that gives up still leaves the answer stored for the next
	fetch, cancel := context.WithTimeout(context.Background(), 45*time.Second)
	defer cancel()
	call.lyrics, call.err = c.lookup(fetch, artist, title, album, duration)
	if call.err != nil {
		return nil, call.err
	}
	text := ""
	if call.lyrics.Found() {
		data, _ := json.Marshal(call.lyrics)
		text = string(data)
	}
	_ = c.db.SaveMusicLyrics(key, text)
	return call.lyrics, nil
}

// lrclibTrack is LRCLIB's record of a track.
type lrclibTrack struct {
	Duration     float64 `json:"duration"`
	Instrumental bool    `json:"instrumental"`
	PlainLyrics  string  `json:"plainLyrics"`
	SyncedLyrics string  `json:"syncedLyrics"`
}

var errLRCLibNotFound = errors.New("not on LRCLIB")

// lookup asks for the track by its names and length (LRCLIB allows 2 s either way), else searches by artist and
// title for one of about its length (a different album name, or an edition's), timed lyrics first.
func (c *LRCLib) lookup(ctx context.Context, artist, title, album string, duration float64) (*media.Lyrics, error) {
	if album != "" && duration > 0 {
		var t lrclibTrack
		q := url.Values{"artist_name": {artist}, "track_name": {title}, "album_name": {album}, "duration": {fmt.Sprint(int(math.Round(duration)))}}
		err := c.get(ctx, "/get", q, &t)
		if err == nil {
			return lyricsOf(t), nil
		}
		if !errors.Is(err, errLRCLibNotFound) {
			return nil, err
		}
	}
	var found []lrclibTrack
	if err := c.get(ctx, "/search", url.Values{"artist_name": {artist}, "track_name": {title}}, &found); err != nil {
		if errors.Is(err, errLRCLibNotFound) {
			return &media.Lyrics{}, nil
		}
		return nil, err
	}
	return lyricsOf(pickLRCLib(found, duration)), nil
}

// pickLRCLib chooses among search results: within 3 s of the length when it's known (closest first), timed
// lyrics over plain ones.
func pickLRCLib(found []lrclibTrack, duration float64) lrclibTrack {
	best, score := lrclibTrack{}, math.Inf(1)
	for _, t := range found {
		off := 0.0
		if duration > 0 {
			off = math.Abs(t.Duration - duration)
			if off > 3 {
				continue
			}
		}
		s := off
		if t.SyncedLyrics == "" {
			s += 10
		}
		if t.SyncedLyrics == "" && t.PlainLyrics == "" && !t.Instrumental {
			continue
		}
		if s < score {
			best, score = t, s
		}
	}
	return best
}

func lyricsOf(t lrclibTrack) *media.Lyrics {
	var l media.Lyrics
	switch {
	case t.SyncedLyrics != "":
		l = media.ParseLRC(t.SyncedLyrics)
	case t.PlainLyrics != "":
		l = media.ParseLRC(t.PlainLyrics)
	}
	l.Instrumental = t.Instrumental && !l.Found()
	if l.Found() {
		l.Source = "lrclib"
	}
	return &l
}

func (c *LRCLib) get(ctx context.Context, path string, q url.Values, out any) error {
	select {
	case c.slots <- struct{}{}:
		defer func() { <-c.slots }()
	case <-ctx.Done():
		return ctx.Err()
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.base+path+"?"+q.Encode(), nil)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", mbAgent)
	resp, err := c.http.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusNotFound {
		return errLRCLibNotFound
	}
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("LRCLIB answered %s", resp.Status)
	}
	return json.NewDecoder(resp.Body).Decode(out)
}
