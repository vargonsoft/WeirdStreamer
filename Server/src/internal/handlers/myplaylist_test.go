package handlers

import (
	"path/filepath"
	"slices"
	"testing"
	"time"

	"github.com/weirdstreamer/server/internal/database"

	"github.com/weirdstreamer/server/internal/config"
)

func TestMyPlaylistStore(t *testing.T) {
	dir := t.TempDir()
	db, err := database.New(filepath.Join(dir, "users.db"), filepath.Join(dir, "media.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	want := func(user int64, paths ...string) {
		t.Helper()
		got, err := db.MyPlaylist(user)
		if err != nil {
			t.Fatal(err)
		}
		if !slices.Equal(got, append([]string{}, paths...)) {
			t.Errorf("playlist of %d: %v, want %v", user, got, paths)
		}
	}
	if n, err := db.AddToMyPlaylist(1, []string{"lib/a", "lib/b", "lib/c"}); err != nil || n != 3 {
		t.Fatalf("added %d, %v", n, err)
	}
	// One on it already keeps its place; another account's is its own.
	if n, _ := db.AddToMyPlaylist(1, []string{"lib/a", "lib/d"}); n != 1 {
		t.Errorf("added %d of a and d, want 1", n)
	}
	db.AddToMyPlaylist(2, []string{"lib/a"})
	want(1, "lib/a", "lib/b", "lib/c", "lib/d")
	if _, err := db.AddToMyPlaylist(1, []string{"/disk/x"}); err == nil {
		t.Error("a disk path was stored")
	}
	// An order: what it leaves out follows, and what isn't on the list isn't added.
	if err := db.OrderMyPlaylist(1, []string{"lib/d", "lib/x", "lib/b"}); err != nil {
		t.Fatal(err)
	}
	want(1, "lib/d", "lib/b", "lib/a", "lib/c")
	// Progress leaves it, finishing or marking watched takes it off, for that account only.
	db.SavePlayback(1, "lib/a", database.PlaybackUpdate{Position: 100, Duration: 3600, UpdatedAt: time.Now()}, false)
	want(1, "lib/d", "lib/b", "lib/a", "lib/c")
	db.SavePlayback(1, "lib/a", database.PlaybackUpdate{Position: 3590, Duration: 3600, Finished: true, UpdatedAt: time.Now()}, false)
	db.SetWatched(1, []string{"lib/d"}, true)
	want(1, "lib/b", "lib/c")
	want(2, "lib/a")
	// Credits found where the viewing stopped finish it too.
	db.SavePlayback(1, "lib/b", database.PlaybackUpdate{Position: 3000, Duration: 3600, UpdatedAt: time.Now()}, false)
	if err := db.SetManualSegment("lib/b", "credits", &database.Span{Start: 2900, End: 3600}); err != nil {
		t.Fatal(err)
	}
	want(1, "lib/c")
	if _, err := db.MoveClientPaths("lib", func(old string) (string, bool) { return old + "2", true }); err != nil {
		t.Fatal(err)
	}
	want(1, "lib/c2")
	db.RemoveFromMyPlaylist(1, []string{"lib/c2"})
	want(1)
}

func TestNaturalLess(t *testing.T) {
	want := []string{"l/show/e2.mkv", "l/show/E10.mkv", "l/show/season 2/1.mkv", "l/show/season 10/1.mkv", "l/zoo.mkv"}
	got := []string{want[4], want[3], want[1], want[2], want[0]}
	slices.SortFunc(got, func(a, b string) int {
		if config.NaturalLess(a, b) {
			return -1
		}
		return 1
	})
	if !slices.Equal(got, want) {
		t.Errorf("order: %v", got)
	}
}
