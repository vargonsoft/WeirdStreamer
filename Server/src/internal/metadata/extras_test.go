package metadata

import (
	"path/filepath"
	"testing"

	"github.com/weirdstreamer/server/internal/config"
)

func TestExtraNames(t *testing.T) {
	root, _ := filepath.Abs(filepath.FromSlash("/media/movies"))
	old := config.GlobalConfig
	defer func() { config.GlobalConfig = old }()
	config.GlobalConfig = &config.Config{Media: config.MediaConfig{Paths: []config.MediaPath{
		{Name: "Movies", Folders: config.Merged(root), ID: "m", Type: config.LibraryTypeMovie}}}}
	for _, c := range []struct{ path, within, group, name string }{
		{"Alien/Extras/Focus Point/Magical Tents!.mkv", "m/Alien", "Focus Point", "Magical Tents!"},
		{"Alien/Alien-trailer2.mkv", "m/Alien", "Trailers", "Alien"},
		{"Alien/Alien.1979.Trailer.mkv", "m/Alien", "Trailers", "Alien 1979"},
		{"Alien/Featurettes/The_Eighth_Passenger.mkv", "m/Alien", "Featurettes", "The Eighth Passenger"},
		{"Alien/Alien Cast-interview.mkv", "m/Alien", "Interviews", "Alien Cast"},
		// Not extras: the library's own folder, a title that only ends in such a word, a loose file
		{"Extras/Alien.mkv", "", "", ""},
		{"The Interview/The Interview.mkv", "", "", ""},
		{"The Big Short/The Big Short.mkv", "", "", ""},
		{"Alien-trailer.mkv", "", "", ""},
	} {
		path := filepath.Join(root, filepath.FromSlash(c.path))
		within, ok := looksLikeExtra(path)
		if within != c.within || ok != (c.within != "") {
			t.Errorf("%s: within %q (%v), want %q", c.path, within, ok, c.within)
		} else if ok && (extraGroup(within, path) != c.group || extraName(path) != c.name) {
			t.Errorf("%s: group %q, name %q, want %q, %q", c.path, extraGroup(within, path), extraName(path), c.group, c.name)
		}
	}
}
