package database

import (
	"path/filepath"
	"slices"
	"testing"
)

// A playlist is its account's own, keeps its order through changes, refuses disk paths and follows its
// tracks' client paths when they move.
func TestPlaylists(t *testing.T) {
	dir := t.TempDir()
	db, err := New(filepath.Join(dir, "users.db"), filepath.Join(dir, "media.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if _, err := db.CreatePlaylist(1, "Bad", "", []string{"/disk/a.flac"}); err == nil {
		t.Fatal("a disk path was stored")
	}
	id, err := db.CreatePlaylist(1, "Road trip", "", []string{"lib1/A/1.flac", "lib1/A/2.flac", "lib1/A/1.flac"})
	if err != nil {
		t.Fatal(err)
	}
	p, err := db.Playlist(1, id)
	if err != nil || p.Name != "Road trip" || !slices.Equal(p.Paths, []string{"lib1/A/1.flac", "lib1/A/2.flac", "lib1/A/1.flac"}) {
		t.Fatalf("got %+v, %v", p, err)
	}
	if _, err := db.Playlist(2, id); err != ErrNoPlaylist {
		t.Fatalf("another account's playlist: %v", err)
	}
	if err := db.ChangePlaylist(2, id, PlaylistChange{Paths: []string{}}); err != ErrNoPlaylist {
		t.Fatalf("another account changed it: %v", err)
	}
	name := "Long drive"
	if err := db.ChangePlaylist(1, id, PlaylistChange{Name: &name, Paths: []string{"lib1/A/2.flac", "lib1/A/1.flac"}}); err != nil {
		t.Fatal(err)
	}
	p, _ = db.Playlist(1, id)
	if p.Name != "Long drive" || !slices.Equal(p.Paths, []string{"lib1/A/2.flac", "lib1/A/1.flac"}) {
		t.Fatalf("after the change: %+v", p)
	}
	// The album folder renamed
	if _, err := db.MoveClientPaths("lib1", func(old string) (string, bool) {
		return "lib1/B/" + filepath.Base(old), true
	}); err != nil {
		t.Fatal(err)
	}
	p, _ = db.Playlist(1, id)
	if !slices.Equal(p.Paths, []string{"lib1/B/2.flac", "lib1/B/1.flac"}) {
		t.Fatalf("after the move: %v", p.Paths)
	}
	if err := db.DeletePlaylist(1, id); err != nil {
		t.Fatal(err)
	}
	if list, _ := db.Playlists(1); len(list) != 0 {
		t.Fatalf("left after deleting: %+v", list)
	}
}
