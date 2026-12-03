package config

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// A library of two folders: a path below it is both folders' merged, the first folder's file wins.
func TestLibraryOfSeveralFolders(t *testing.T) {
	saved := GlobalConfig
	t.Cleanup(func() { GlobalConfig = saved })
	root := t.TempDir()
	a, b := filepath.Join(root, "a"), filepath.Join(root, "b")
	for _, f := range []string{"a/Show/S01E01.mkv", "a/Same.mkv", "b/Show/S01E02.mkv", "b/Same.mkv", "b/Only B/x.mkv"} {
		p := filepath.Join(root, filepath.FromSlash(f))
		os.MkdirAll(filepath.Dir(p), 0o755)
		os.WriteFile(p, nil, 0o644)
	}
	GlobalConfig = &Config{Media: MediaConfig{Paths: []MediaPath{{ID: "tv", Name: "TV", Folders: []string{a, b}}}}}

	for disk, client := range map[string]string{
		a: "tv", b: "tv", filepath.Join(b, "Show", "S01E02.mkv"): "tv/Show/S01E02.mkv",
	} {
		if got, ok := ClientPath(disk); !ok || got != client {
			t.Errorf("ClientPath(%s) = %q %v, want %q", disk, got, ok, client)
		}
	}
	for client, disk := range map[string]string{
		"tv/Show/S01E02.mkv": filepath.Join(b, "Show", "S01E02.mkv"), // only in b
		"tv/Show/S01E01.mkv": filepath.Join(a, "Show", "S01E01.mkv"),
		"tv/Same.mkv":        filepath.Join(a, "Same.mkv"), // in both: the first folder's
		"tv/Gone.mkv":        filepath.Join(a, "Gone.mkv"), // in neither: the first's
		"tv/Only B":          filepath.Join(b, "Only B"),
		"tv/Show":            filepath.Join(a, "Show"),
	} {
		if got, _, ok := DiskPath(client); !ok || got != disk {
			t.Errorf("DiskPath(%s) = %q %v, want %q", client, got, ok, disk)
		}
	}
	if paths, _, ok := DiskPaths("tv/Show"); !ok || len(paths) != 2 || paths[1] != filepath.Join(b, "Show") {
		t.Errorf("DiskPaths(tv/Show) = %v", paths)
	}
	if by := ShadowedBy(filepath.Join(b, "Same.mkv")); by != filepath.Join(a, "Same.mkv") {
		t.Errorf("b's Same.mkv hidden by %q", by)
	}
	for _, p := range []string{filepath.Join(a, "Same.mkv"), filepath.Join(b, "Show"), filepath.Join(b, "Show", "S01E02.mkv")} {
		if by := ShadowedBy(p); by != "" {
			t.Errorf("%s hidden by %q", p, by)
		}
	}
	if got := MergedPath(filepath.Join(b, "Show")); got != filepath.Join(a, "Show") {
		t.Errorf("MergedPath(b/Show) = %q", got)
	}
	if !IsLibraryRoot(b) || IsLibraryRoot(filepath.Join(b, "Show")) {
		t.Error("IsLibraryRoot")
	}
	// Climbing out of one folder into the other isn't a way in.
	if _, _, ok := DiskPath("tv/../b/Same.mkv"); ok {
		t.Error("tv/../b/Same.mkv was accepted")
	}
}

func TestFoldersValidated(t *testing.T) {
	for _, c := range []struct {
		libs []MediaPath
		want string
	}{
		{[]MediaPath{{Name: "A", Folders: []string{"/m", "/m/"}}}, "twice"},
		{[]MediaPath{{Name: "A", Folders: []string{"/m", "/m/x"}}}, "inside"},
		{[]MediaPath{{Name: "A", Folders: []string{"/m"}}, {Name: "B", Folders: []string{"/n", "/m"}}}, "both"},
		{[]MediaPath{{Name: "A", Folders: []string{"/m", " "}}, {Name: "B", Folders: []string{"/m/kids"}}}, ""},
	} {
		cfg := &Config{Media: MediaConfig{Paths: c.libs}}
		err := cfg.validateFolders()
		if (c.want == "") != (err == nil) || (err != nil && !strings.Contains(err.Error(), c.want)) {
			t.Errorf("%+v: %v, want %q", c.libs, err, c.want)
		}
	}
}

// A config written before libraries had several folders is rewritten once, keeping its comments.
func TestLibraryPathConverted(t *testing.T) {
	saved := GlobalConfig
	t.Cleanup(func() { GlobalConfig = saved })
	path := filepath.Join(t.TempDir(), "config.yml")
	old := "media:\n  paths:\n    # Films\n    - name: Movies\n      path: /m # the NAS\n      groups: [a]\ngroups: [a]\nauth:\n  jwtSecret: x\n"
	if err := os.WriteFile(path, []byte(old), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := Load(path); err != nil {
		t.Fatal(err)
	}
	if f := GlobalConfig.Media.Paths[0].Folders; len(f) != 1 || f[0] != "/m" {
		t.Errorf("folders %v", f)
	}
	data, _ := os.ReadFile(path)
	if want := "    # Films\n    - name: Movies\n      paths: # the NAS\n        - /m\n      groups: [a]\n"; !strings.Contains(string(data), want) {
		t.Errorf("converted:\n%s\nwant it to have:\n%s", data, want)
	}
}
