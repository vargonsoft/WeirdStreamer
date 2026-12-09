package database

import (
	"path/filepath"
	"strings"
	"testing"
)

// A video taken off Recently Added is off for that user only, and the removal follows the file's
// client path when it moves.
func TestHiddenFromAdded(t *testing.T) {
	dir := t.TempDir()
	db, err := New(filepath.Join(dir, "users.db"), filepath.Join(dir, "media.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if err := db.HideFromAdded(1, "/disk/path.mkv"); err == nil {
		t.Fatal("a disk path was stored")
	}
	for range 2 { // twice: no error the second time
		if err := db.HideFromAdded(1, "8838533a/Show/E1.mkv"); err != nil {
			t.Fatal(err)
		}
	}
	hidden := func(user int64) map[string]bool {
		h, err := db.HiddenFromAdded(user)
		if err != nil {
			t.Fatal(err)
		}
		return h
	}
	if !hidden(1)["8838533a/Show/E1.mkv"] || len(hidden(2)) != 0 {
		t.Fatalf("user 1 %v, user 2 %v", hidden(1), hidden(2))
	}
	if _, err := db.MoveClientPaths("8838533a", func(old string) (string, bool) {
		return strings.Replace(old, "/Show/", "/Shown/Show/", 1), true
	}); err != nil {
		t.Fatal(err)
	}
	if !hidden(1)["8838533a/Shown/Show/E1.mkv"] {
		t.Fatalf("not moved with its folder: %v", hidden(1))
	}
	if err := db.MoveFile("/disk/E1.avi", "8838533a/Shown/Show/E1.mkv", "8838533a/Shown/Show/E1 fixed.mkv"); err != nil {
		t.Fatal(err)
	}
	if !hidden(1)["8838533a/Shown/Show/E1 fixed.mkv"] || len(hidden(1)) != 1 {
		t.Fatalf("not moved with its file: %v", hidden(1))
	}
}
