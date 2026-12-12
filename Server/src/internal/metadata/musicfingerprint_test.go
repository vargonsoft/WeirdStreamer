package metadata

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/media"
	"github.com/weirdstreamer/server/internal/models"
)

// The job reads from MusicBrainz only releases whose score from AcoustID's reply can match: a folder of one
// song on two compilations needs no MusicBrainz request; an album whose every track is on its release reads it once.
func TestFingerprintMatchReads(t *testing.T) {
	prev := config.GlobalConfig
	t.Cleanup(func() { config.GlobalConfig = prev })
	root := t.TempDir()
	config.GlobalConfig = &config.Config{}
	config.GlobalConfig.Metadata.AcoustIDKey = "key"
	db, err := database.New(filepath.Join(root, "u.db"), filepath.Join(root, "m.db"))
	if err != nil {
		t.Fatal(err)
	}
	var releaseOf = map[string]string{} // fingerprint: the release AcoustID names
	var tracksOf = map[string]int{}     // release: its track count
	acoustID := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		r.ParseForm()
		fp := r.Form.Get("fingerprint")
		rel := releaseOf[fp]
		fmt.Fprintf(w, `{"status":"ok","results":[{"id":"x","score":0.95,"recordings":[{"id":"rec-%s","releases":[{"id":"%s","title":"T","track_count":%d}]}]}]}`,
			fp, rel, tracksOf[rel])
	}))
	defer acoustID.Close()
	var reads atomic.Int32
	mb := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		reads.Add(1)
		id := strings.TrimPrefix(r.URL.Path, "/release/")
		var tracks []string
		for i := 0; i < tracksOf[id]; i++ {
			tracks = append(tracks, fmt.Sprintf(`{"position":%d,"title":"t","recording":{"id":"rec-%s-%d"}}`, i+1, id, i))
		}
		fmt.Fprintf(w, `{"id":"%s","title":"T","media":[{"position":1,"tracks":[%s]}]}`, id, strings.Join(tracks, ","))
	}))
	defer mb.Close()
	m := &MusicMatcher{db: db, acoustID: &AcoustIDClient{http: acoustID.Client(), base: acoustID.URL},
		mb: &MBClient{http: mb.Client(), base: mb.URL}}
	album := func(fps ...string) *media.MusicAlbum {
		a := &media.MusicAlbum{}
		for i, fp := range fps {
			tr := &models.MusicTrack{Path: fmt.Sprintf("/m/%s/%d.mp3", fps[0], i), Duration: 200}
			if err := db.SaveMusicTrack(tr); err != nil {
				t.Fatal(err)
			}
			db.SaveMusicFingerprint(tr.Path, fp, nil)
			a.Tracks = append(a.Tracks, tr)
		}
		return a
	}
	// One song on a 20-track compilation: no read, no match
	releaseOf["solo"], tracksOf["comp"] = "comp", 20
	c, best, err := m.fingerprintMatch(context.Background(), album("solo"), nil)
	if err != nil || c != nil || best == nil || best.id != "comp" || reads.Load() != 0 {
		t.Errorf("one song on a compilation: %v %+v %v, %d reads", c, best, err, reads.Load())
	}
	// Both tracks of a 2-track release: it's read once
	releaseOf["a"], releaseOf["b"], tracksOf["single"] = "single", "single", 2
	m.fingerprintMatch(context.Background(), album("a", "b"), nil)
	if reads.Load() != 1 {
		t.Errorf("a release that can match: %d reads, want 1", reads.Load())
	}
}
