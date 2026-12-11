package metadata

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"sync/atomic"
	"testing"

	"github.com/weirdstreamer/server/internal/database"
)

func TestLRCLib(t *testing.T) {
	var asked atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		asked.Add(1)
		q := r.URL.Query()
		switch {
		case r.URL.Path == "/get" && q.Get("album_name") == "Greatest Hits" && q.Get("duration") == "234":
			json.NewEncoder(w).Encode(lrclibTrack{Duration: 234, SyncedLyrics: "[00:01.00]One\n[00:02.00]Two"})
		case r.URL.Path == "/get":
			http.NotFound(w, r)
		case r.URL.Path == "/search" && q.Get("track_name") == "Edition":
			json.NewEncoder(w).Encode([]lrclibTrack{
				{Duration: 300, SyncedLyrics: "[00:01.00]Too long"},
				{Duration: 199, PlainLyrics: "Plain words"},
				{Duration: 201, SyncedLyrics: "[00:01.00]Timed words"},
			})
		default:
			json.NewEncoder(w).Encode([]lrclibTrack{})
		}
	}))
	defer srv.Close()
	root := t.TempDir()
	db, err := database.New(filepath.Join(root, "users.db"), filepath.Join(root, "media.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	c := NewLRCLib(db)
	c.base = srv.URL
	ctx := context.Background()

	l, err := c.Get(ctx, "Air Supply", "Lost in Love", "Greatest Hits", 233.6)
	if err != nil || len(l.Lines) != 2 || l.Source != "lrclib" {
		t.Fatalf("get: %+v %v", l, err)
	}
	// Stored: asked again, the server isn't
	n := asked.Load()
	if l, _ := c.Get(ctx, "air supply", "Lost  in Love", "Greatest Hits", 234.2); len(l.Lines) != 2 || asked.Load() != n {
		t.Errorf("not from the database: %+v, %d requests", l, asked.Load()-n)
	}
	// Another album's name: searched, the timed one near the length
	l, err = c.Get(ctx, "Air Supply", "Edition", "Deluxe", 200)
	if err != nil || len(l.Lines) != 1 || l.Lines[0].Text != "Timed words" {
		t.Errorf("search: %+v %v", l, err)
	}
	// None: remembered as none
	l, err = c.Get(ctx, "Nobody", "Nothing", "", 100)
	n = asked.Load()
	if err != nil || l.Found() {
		t.Errorf("none: %+v %v", l, err)
	}
	if l, _ := c.Get(ctx, "Nobody", "Nothing", "", 100); l.Found() || asked.Load() != n {
		t.Error("a miss should be remembered")
	}
	// LRCLIB down: an error, nothing stored
	srv.Close()
	if _, err := c.Get(ctx, "Down", "Song", "", 100); err == nil {
		t.Error("no error with LRCLIB down")
	}
	if _, _, ok, _ := db.MusicLyrics(lyricsKey("Down", "Song", "", 100)); ok {
		t.Error("a failure was stored")
	}
}
