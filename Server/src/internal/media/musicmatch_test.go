package media

import (
	"testing"

	"github.com/weirdstreamer/server/internal/models"
)

func TestSimilarity(t *testing.T) {
	for _, c := range []struct {
		a, b string
		min  float64
		max  float64
	}{
		{"Don't Stop Me Now", "Dont Stop Me Now", 1, 1},
		{"The Wall", "Wall", 1, 1},
		{"Simon & Garfunkel", "Simon and Garfunkel", 1, 1},
		{"Comfortably Numb (2011 Remaster)", "Comfortably Numb", 0.95, 0.95},
		{"Beyoncé", "Beyonce", 1, 1},
		{"Hey You", "Mother", 0, 0},
		{"Another Brick in the Wall, Part 1", "Another Brick in the Wall, Part 2", 0.8, 0.9},
	} {
		if s := Similarity(c.a, c.b); s < c.min || s > c.max {
			t.Errorf("Similarity(%q, %q) = %.2f, want %.2f to %.2f", c.a, c.b, s, c.min, c.max)
		}
	}
}

func release(titles []string, lengths []int) *models.MBRelease {
	m := models.MBMedium{Position: 1, TrackCount: len(titles)}
	for i, title := range titles {
		m.Tracks = append(m.Tracks, models.MBTrack{Position: i + 1, Title: title, Length: lengths[i] * 1000})
	}
	r := &models.MBRelease{Title: "Album", Media: []models.MBMedium{m}}
	r.ArtistCredit = []models.MBCredit{{Name: "Band"}}
	return r
}

func TestPairAndScore(t *testing.T) {
	tracks := []*models.MusicTrack{
		{Title: "One", Track: 1, Duration: 200},
		{Title: "Two", Track: 2, Duration: 180},
		{Title: "Three", Track: 3, Duration: 240},
	}
	r := release([]string{"One", "Two", "Three"}, []int{201, 179, 240})
	if p := PairTracks(tracks, r); p[0] != 0 || p[1] != 1 || p[2] != 2 {
		t.Errorf("by number: %v", p)
	}
	// Untagged numbers, shuffled order: by title
	shuffled := []*models.MusicTrack{{Title: "Three", Duration: 240}, {Title: "One", Duration: 200}}
	if p := PairTracks(shuffled, r); p[0] != 2 || p[1] != 0 {
		t.Errorf("by title: %v", p)
	}
	a := &MusicAlbum{TagTitle: "Album", Artist: "Band", Tracks: tracks}
	if s := ScoreRelease(a, r); s < 0.95 {
		t.Errorf("the same album scores %.2f", s)
	}
	other := release([]string{"Uno", "Dos", "Tres", "Cuatro"}, []int{100, 300, 120, 400})
	other.Title = "Otro"
	if s := ScoreRelease(a, other); s >= MatchScore {
		t.Errorf("another album scores %.2f", s)
	}
}

func TestFingerprintPairAndScore(t *testing.T) {
	r := release([]string{"One", "Two", "Three"}, []int{200, 180, 240})
	for i := range r.Media[0].Tracks {
		r.Media[0].Tracks[i].Recording.ID = []string{"rec-a", "rec-b", "rec-c"}[i]
	}
	// Untagged files named nothing like the release, out of order: paired by their recordings
	tracks := []*models.MusicTrack{
		{Title: "track03", Recordings: []string{"rec-x", "rec-c"}},
		{Title: "track01", Recordings: []string{"rec-a"}},
		{Title: "track02"},
	}
	if p := PairTracks(tracks, r); p[0] != 2 || p[1] != 0 || p[2] != -1 {
		t.Errorf("by recording: %v", p)
	}
	a := &MusicAlbum{Tracks: tracks}
	if s := FingerprintScore(a, r); s < 0.73 || s > 0.74 { // two of three found, the count right
		t.Errorf("two of three: %.2f", s)
	}
	tracks[2].Recordings = []string{"rec-b"}
	if s := FingerprintScore(a, r); s < 0.999 {
		t.Errorf("all found: %.2f", s)
	}
	if p := PairTracks(tracks, r); p[2] != 1 {
		t.Errorf("all by recording: %v", p)
	}
}
