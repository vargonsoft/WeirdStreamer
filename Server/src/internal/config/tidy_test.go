package config

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// A config written on one line (as an older tool wrote the libraries) is tidied into blocks, keeping
// its comments, values and lists of names, however long.
func TestTidy(t *testing.T) {
	path := filepath.Join(t.TempDir(), "config.yml")
	in := "# The server\nmedia:\n  # The libraries\n  paths: [{name: Movies, paths: [/Content/Video/1/Movies], groups: [users, admins], type: movie, id: 94bab5cb, showNewAdditions: \"on\"}, {name: Commercials, paths: [/c/Commercials, /d/Commercials], groups: [users, admins], continueWatchingMode: \"off\", guideFiller: true, id: 4adef321}]\n  thumbnailPath: ./thumbs # made here\n  supportedVideoFormats: [\".mp4\", \".mkv\", \".avi\", \".mov\", \".wmv\", \".flv\", \".webm\", \".m4v\", \".mpg\", \".mpeg\", \".ts\", \".iso\"]\n"
	if err := os.WriteFile(path, []byte(in), 0o600); err != nil {
		t.Fatal(err)
	}
	out, changed, err := Tidy(path, true)
	if err != nil || !changed {
		t.Fatalf("tidy: %v, changed %v", err, changed)
	}
	want := `# The server
media:
  # The libraries
  paths:
    - name: Movies
      paths:
        - /Content/Video/1/Movies
      groups: [users, admins]
      type: movie
      id: 94bab5cb
      showNewAdditions: "on"
    - name: Commercials
      paths:
        - /c/Commercials
        - /d/Commercials
      groups: [users, admins]
      continueWatchingMode: "off"
      guideFiller: true
      id: 4adef321
  thumbnailPath: ./thumbs # made here
  supportedVideoFormats: [".mp4", ".mkv", ".avi", ".mov", ".wmv", ".flv", ".webm", ".m4v", ".mpg", ".mpeg", ".ts", ".iso"]
`
	if string(out) != want {
		t.Errorf("tidied:\n%s\nwant:\n%s", out, want)
	}
	if saved, _ := os.ReadFile(path); string(saved) != want {
		t.Errorf("file:\n%s", saved)
	}
	if before, _ := os.ReadFile(path + ".before-tidy"); string(before) != in {
		t.Error("the original wasn't kept")
	}
	if info, _ := os.Stat(path); info.Mode().Perm() != 0o600 {
		t.Errorf("mode %v", info.Mode().Perm())
	}
	// Tidy again: nothing to change.
	if _, changed, err := Tidy(path, true); err != nil || changed {
		t.Errorf("second tidy: %v, changed %v", err, changed)
	}
	// What it writes still loads.
	saved := GlobalConfig
	t.Cleanup(func() { GlobalConfig = saved })
	os.WriteFile(path, []byte(want+"groups: [users, admins]\nauth:\n  jwtSecret: x\n"), 0o600)
	if err := Load(path); err != nil || len(GlobalConfig.Media.Paths) != 2 || !strings.HasSuffix(GlobalConfig.Media.Paths[1].Folders[1].Path, "/d/Commercials") {
		t.Errorf("load: %v", err)
	}
}
