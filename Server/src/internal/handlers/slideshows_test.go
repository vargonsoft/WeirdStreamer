package handlers

import (
	"errors"
	"path/filepath"
	"reflect"
	"testing"

	"github.com/weirdstreamer/server/internal/database"
)

func TestSlideshowStore(t *testing.T) {
	dir := t.TempDir()
	db, err := database.New(filepath.Join(dir, "users.db"), filepath.Join(dir, "media.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	id, err := db.CreateSlideshow(1, "Trip")
	if err != nil {
		t.Fatal(err)
	}
	want := func(items ...database.SlideshowItem) {
		t.Helper()
		s, err := db.Slideshow(1, id)
		if err != nil || !reflect.DeepEqual(s.Items, items) {
			t.Errorf("%v %v, want %v", s, err, items)
		}
	}
	if n, err := db.AddToSlideshow(1, id, []string{"lib/a", "lib/b", "lib/c", "lib/a"}); n != 3 || err != nil {
		t.Fatalf("added %d, %v", n, err)
	}
	want(database.SlideshowItem{Path: "lib/a"}, database.SlideshowItem{Path: "lib/b"}, database.SlideshowItem{Path: "lib/c"})
	// Its items as given: b leaves, x isn't in it, and c, in a library the user can't open now, stays.
	if err := db.SetSlideshowItems(1, id, []database.SlideshowItem{{Path: "lib/x"}, {Path: "lib/a", Seconds: 12}},
		func(p string) bool { return p == "lib/c" }); err != nil {
		t.Fatal(err)
	}
	want(database.SlideshowItem{Path: "lib/a", Seconds: 12}, database.SlideshowItem{Path: "lib/c"})
	// Finishing a video leaves it in.
	db.SetWatched(1, []string{"lib/a"}, true)
	want(database.SlideshowItem{Path: "lib/a", Seconds: 12}, database.SlideshowItem{Path: "lib/c"})
	// Another account's can't be read or changed.
	if _, err := db.Slideshow(2, id); !errors.Is(err, database.ErrNoSlideshow) {
		t.Error("another account read it")
	}
	if _, err := db.AddToSlideshow(2, id, []string{"lib/z"}); !errors.Is(err, database.ErrNoSlideshow) {
		t.Error("another account added to it")
	}
	if err := db.DeleteSlideshow(2, id); !errors.Is(err, database.ErrNoSlideshow) {
		t.Error("another account deleted it")
	}
	if err := db.MoveFile("/disk/a", "lib/a", "lib/a2"); err != nil {
		t.Fatal(err)
	}
	want(database.SlideshowItem{Path: "lib/a2", Seconds: 12}, database.SlideshowItem{Path: "lib/c"})
	if err := db.DeleteSlideshow(1, id); err != nil {
		t.Fatal(err)
	}
	if all, _ := db.Slideshows(1); len(all) != 0 {
		t.Error("it's still there")
	}
}
