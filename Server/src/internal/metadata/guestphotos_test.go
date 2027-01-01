package metadata

import (
	"context"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
)

// Guest stars' photos are downloaded only for a library that recognizes actors; turned on later, a season
// fetched without them is due again.
func TestGuestPhotos(t *testing.T) {
	root := t.TempDir()
	srv := fakeTMDB(t)
	old := config.GlobalConfig
	t.Cleanup(func() { config.GlobalConfig = old })
	config.GlobalConfig = &config.Config{}
	config.GlobalConfig.Media.ArtworkPath = filepath.Join(root, "artwork")
	config.GlobalConfig.Media.Paths = []config.MediaPath{{ID: "t", Name: "TV", Type: config.LibraryTypeTV}}
	db, err := database.New(filepath.Join(root, "users.db"), filepath.Join(root, "media.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	l := &database.Lookup{Kind: config.LibraryTypeTV, LibraryID: "t", QueryKey: "1923", QueryTitle: "1923", TMDBID: 157744, Status: "matched", AttemptedAt: time.Now()}
	if err := db.SaveLookup(l); err != nil {
		t.Fatal(err)
	}
	client := NewClient("token", "en-US")
	client.apiBase, client.imageBase = srv.URL+"/3", srv.URL+"/t/p/"
	s := NewService(db, nil)
	photo := filepath.Join(root, "artwork", "person", "9.jpg")
	fetch := func() {
		t.Helper()
		if _, err := s.ensureShow(context.Background(), client, 157744); err != nil {
			t.Fatal(err)
		}
		if err := s.runSeason(context.Background(), client, 157744, 1, ""); err != nil {
			t.Fatal(err)
		}
	}

	fetch()
	if _, err := os.Stat(photo); err == nil {
		t.Error("a guest's photo was downloaded for a library that recognizes nobody")
	}
	if s.needsWork(l, []int{1}) {
		t.Error("the season is due though nothing is missing")
	}
	config.GlobalConfig.Media.Paths[0].RecognizeActors = true
	if !s.needsWork(l, []int{1}) {
		t.Error("the season isn't due though its guests' photos are missing")
	}
	fetch()
	if _, err := os.Stat(photo); err != nil {
		t.Errorf("no photo of the guest: %v", err)
	}
	if rel, _ := db.PersonProfile(9); rel != "person/9.jpg" {
		t.Errorf("the guest's photo is stored as %q", rel)
	}
	if s.needsWork(l, []int{1}) {
		t.Error("the season is due again")
	}
}
