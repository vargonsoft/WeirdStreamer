package metadata

import (
	"path/filepath"
	"testing"

	"github.com/weirdstreamer/server/internal/config"
)

func TestCommonFolder(t *testing.T) {
	root := t.TempDir()
	was := config.GlobalConfig
	t.Cleanup(func() { config.GlobalConfig = was })
	c := &config.Config{}
	c.Media.Paths = []config.MediaPath{{ID: "tv", Name: "TV", Type: config.LibraryTypeTV, Folders: []config.LibraryFolder{{Path: root}}}}
	config.GlobalConfig = c
	at := func(parts ...string) string { return filepath.Join(append([]string{root}, parts...)...) }
	for _, c := range []struct {
		want  string
		files []string
	}{
		{"tv/Show", []string{at("Show", "Season 1", "1.mkv"), at("Show", "Season 2", "1.mkv")}},
		{"tv/Show/Season 1", []string{at("Show", "Season 1", "1.mkv"), at("Show", "Season 1", "2.mkv")}},
		{"tv/Show", []string{at("Show", "1.mkv")}},
		{"", []string{at("Show 1.mkv"), at("Show 2.mkv")}},         // loose in the library
		{"", []string{at("Show", "1.mkv"), at("Show A", "2.mkv")}}, // alike by letters, not by folder
	} {
		if got := commonFolder(c.files); got != c.want {
			t.Errorf("commonFolder(%v) = %q, want %q", c.files, got, c.want)
		}
	}
}
