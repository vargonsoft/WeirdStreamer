package config

import (
	"encoding/json"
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
	GlobalConfig = &Config{Media: MediaConfig{Paths: []MediaPath{{ID: "tv", Name: "TV", Folders: Merged(a, b)}}}}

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
		{[]MediaPath{{Name: "A", Folders: Merged("/m", "/m/")}}, "twice"},
		{[]MediaPath{{Name: "A", Folders: Merged("/m", "/m/x")}}, "inside"},
		{[]MediaPath{{Name: "A", Folders: Merged("/m")}, {Name: "B", Folders: Merged("/n", "/m")}}, "both"},
		{[]MediaPath{{Name: "A", Folders: Merged("/m", " ")}, {Name: "B", Folders: Merged("/m/kids")}}, ""},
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
	if f := GlobalConfig.Media.Paths[0].Folders; len(f) != 1 || f[0] != (LibraryFolder{Path: "/m"}) {
		t.Errorf("folders %v", f)
	}
	data, _ := os.ReadFile(path)
	if want := "    # Films\n    - name: Movies\n      paths: # the NAS\n        - /m\n      groups: [a]\n"; !strings.Contains(string(data), want) {
		t.Errorf("converted:\n%s\nwant it to have:\n%s", data, want)
	}
}

// A folder shown as a folder is at the library's top level by its name (its own, or the one given),
// merging with a merged folder's subfolder of that name.
func TestFolderShownAsFolder(t *testing.T) {
	saved := GlobalConfig
	t.Cleanup(func() { GlobalConfig = saved })
	root := t.TempDir()
	a, newer, other := filepath.Join(root, "a"), filepath.Join(root, "x", "Newer"), filepath.Join(root, "y", "stuff")
	for _, f := range []string{"a/Old.mkv", "a/Newer/In A.mkv", "x/Newer/New.mkv", "x/Newer/Old.mkv", "y/stuff/Show/E1.mkv"} {
		p := filepath.Join(root, filepath.FromSlash(f))
		os.MkdirAll(filepath.Dir(p), 0o755)
		os.WriteFile(p, nil, 0o644)
	}
	GlobalConfig = &Config{Media: MediaConfig{Paths: []MediaPath{{ID: "pm", Name: "PM", Folders: []LibraryFolder{
		{Path: a}, {Path: newer, AsFolder: true}, {Path: other, AsFolder: true, Name: "Other"}}}}}}
	if err := GlobalConfig.validateFolders(); err != nil {
		t.Fatal(err)
	}
	for disk, client := range map[string]string{
		a: "pm", newer: "pm/Newer", filepath.Join(newer, "Old.mkv"): "pm/Newer/Old.mkv",
		filepath.Join(other, "Show", "E1.mkv"): "pm/Other/Show/E1.mkv", filepath.Join(a, "Old.mkv"): "pm/Old.mkv",
	} {
		if got, ok := ClientPath(disk); !ok || got != client {
			t.Errorf("ClientPath(%s) = %q %v, want %q", disk, got, ok, client)
		}
	}
	for client, disk := range map[string]string{
		"pm/Old.mkv":           filepath.Join(a, "Old.mkv"),
		"pm/Newer/Old.mkv":     filepath.Join(newer, "Old.mkv"),
		"pm/Newer/In A.mkv":    filepath.Join(a, "Newer", "In A.mkv"), // a's own Newer merges with it
		"pm/Other/Show/E1.mkv": filepath.Join(other, "Show", "E1.mkv"),
		"pm":                   a,
	} {
		if got, _, ok := DiskPath(client); !ok || got != disk {
			t.Errorf("DiskPath(%s) = %q %v, want %q", client, got, ok, disk)
		}
	}
	if paths, _, ok := DiskPaths("pm"); !ok || len(paths) != 1 {
		t.Errorf("DiskPaths(pm) = %v: only the merged folder", paths)
	}
	if paths, _, ok := DiskPaths("pm/Newer"); !ok || len(paths) != 2 || paths[1] != newer {
		t.Errorf("DiskPaths(pm/Newer) = %v", paths)
	}
	if got, _, _ := DiskPath("pm/stuff/Show/E1.mkv"); got == filepath.Join(other, "Show", "E1.mkv") {
		t.Error("a folder shown by another name was reached by its own")
	}
	if !IsLibraryRoot(newer) || IsLibraryRoot(filepath.Join(other, "Show")) {
		t.Error("IsLibraryRoot")
	}
	if got := GlobalConfig.Media.Paths[0].ShownFolders(); len(got) != 2 || got[0] != "Newer" || got[1] != "Other" {
		t.Errorf("ShownFolders = %v", got)
	}
	if CacheKey(filepath.Join(newer, "Old.mkv")) == CacheKey(filepath.Join(a, "Old.mkv")) {
		t.Error("two files shown apart share a cache key")
	}

	// Only folders shown as folders: the top level has no disk path, and lists just them.
	GlobalConfig.Media.Paths[0].Folders = []LibraryFolder{{Path: newer, AsFolder: true}}
	if paths, _, ok := DiskPaths("pm"); !ok || len(paths) != 0 {
		t.Errorf("DiskPaths(pm) = %v %v", paths, ok)
	}
	if _, _, ok := DiskPath("pm/Old.mkv"); ok {
		t.Error("pm/Old.mkv is in no folder")
	}
}

func TestShownFoldersValidated(t *testing.T) {
	for _, c := range []struct {
		folders []LibraryFolder
		want    string
	}{
		{[]LibraryFolder{{Path: "/m/a/X", AsFolder: true}, {Path: "/m/b/x", AsFolder: true}}, "both shown"},
		{[]LibraryFolder{{Path: "/m/a", AsFolder: true, Name: "C"}, {Path: "/m/b", AsFolder: true}}, ""},
		{[]LibraryFolder{{Path: "/m/a", AsFolder: true, Name: "a/b"}}, "can't be"},
		{[]LibraryFolder{{Path: "/m/a", AsFolder: true, Name: ".."}}, "can't be"},
		{[]LibraryFolder{{Path: "/m/a", Name: "ignored"}}, ""},
	} {
		cfg := &Config{Media: MediaConfig{Paths: []MediaPath{{Name: "A", Folders: c.folders}}}}
		err := cfg.validateFolders()
		if (c.want == "") != (err == nil) || (err != nil && !strings.Contains(err.Error(), c.want)) {
			t.Errorf("%+v: %v, want %q", c.folders, err, c.want)
		}
	}
}

// config.yml keeps a merged folder as a plain line and one shown as a folder as a mapping.
func TestShownFolderYAML(t *testing.T) {
	saved := GlobalConfig
	t.Cleanup(func() { GlobalConfig = saved })
	path := filepath.Join(t.TempDir(), "config.yml")
	old := "media:\n  paths:\n    - name: PM\n      paths:\n        - /m # main\n        - path: /n/Newer\n          asFolder: true\ngroups: [a]\nauth:\n  jwtSecret: x\n"
	if err := os.WriteFile(path, []byte(old), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := Load(path); err != nil {
		t.Fatal(err)
	}
	f := GlobalConfig.Media.Paths[0].Folders
	if len(f) != 2 || f[0] != (LibraryFolder{Path: "/m"}) || f[1] != (LibraryFolder{Path: "/n/Newer", AsFolder: true}) {
		t.Fatalf("folders %+v", f)
	}
	c := *GlobalConfig
	c.Media.Paths = []MediaPath{GlobalConfig.Media.Paths[0]}
	c.Media.Paths[0].Folders = []LibraryFolder{{Path: "/m"}, {Path: "/n/Newer", AsFolder: true, Name: "Recent"}, {Path: "/o"}}
	if err := Save(path, &c); err != nil {
		t.Fatal(err)
	}
	data, _ := os.ReadFile(path)
	want := "        - /m # main\n        - path: /n/Newer\n          asFolder: true\n          name: Recent\n        - /o\n"
	if !strings.Contains(string(data), want) {
		t.Errorf("saved:\n%s\nwant it to have:\n%s", data, want)
	}
}

// A folder written through a symlink is read where the link leads, so a library written as the link's
// target inside it holds its files, as any library inside another's folder does. config.yml and
// Settings keep the path as written.
func TestLinkedFolders(t *testing.T) {
	saved := GlobalConfig
	t.Cleanup(func() { GlobalConfig = saved })
	root, _ := filepath.EvalSymlinks(t.TempDir())
	real := filepath.Join(root, "nfs", "files")
	for _, f := range []string{"Show/E1.mkv", "Movies/M.mkv"} {
		p := filepath.Join(real, filepath.FromSlash(f))
		os.MkdirAll(filepath.Dir(p), 0o755)
		os.WriteFile(p, nil, 0o644)
	}
	if err := os.Symlink(filepath.Join(root, "nfs"), filepath.Join(root, "home")); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(filepath.Join(real, "Show"), filepath.Join(root, "Alias")); err != nil {
		t.Fatal(err)
	}
	linked := filepath.Join(root, "home", "files")
	path := filepath.Join(root, "config.yml")
	yml := "media:\n  paths:\n    - name: P\n      id: p\n      paths:\n        - " + linked + "\n" +
		"    - name: PM\n      id: pm\n      paths:\n        - " + filepath.Join(real, "Movies") + "\n" +
		"    - name: A\n      id: a\n      paths:\n        - path: " + filepath.Join(root, "Alias") + "\n          asFolder: true\n" +
		"groups: [a]\nauth:\n  jwtSecret: x\n"
	if err := os.WriteFile(path, []byte(yml), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := Load(path); err != nil {
		t.Fatal(err)
	}
	f := GlobalConfig.Media.Paths[0].Folders[0]
	if f.Path != real || f.AsWritten() != linked || !f.Linked() {
		t.Errorf("folder %+v, written %q", f, f.AsWritten())
	}
	for disk, client := range map[string]string{
		filepath.Join(real, "Movies", "M.mkv"): "pm/M.mkv", // PM's, inside P's folder
		filepath.Join(real, "Show", "E1.mkv"):  "a/Alias/E1.mkv",
		filepath.Join(real, "Show"):            "a/Alias",
	} {
		if got, ok := ClientPath(disk); !ok || got != client {
			t.Errorf("ClientPath(%s) = %q %v, want %q", disk, got, ok, client)
		}
	}
	if got := GlobalConfig.Media.Paths[2].ShownFolders(); len(got) != 1 || got[0] != "Alias" {
		t.Errorf("shown as %v, want the link's name", got)
	}
	if js, _ := json.Marshal(GlobalConfig.Media.Paths[0]); !strings.Contains(string(js), `"path":"`+linked+`"`) {
		t.Errorf("JSON %s", js)
	}
	// Saving keeps the paths as written, and so does validating again (Settings' save).
	c := *GlobalConfig
	if err := c.Validate(); err != nil || c.Media.Paths[0].Folders[0] != f {
		t.Errorf("validated again: %v, %+v", err, c.Media.Paths[0].Folders[0])
	}
	c.Server.Name = "renamed"
	if err := Save(path, &c); err != nil {
		t.Fatal(err)
	}
	data, _ := os.ReadFile(path)
	if !strings.Contains(string(data), "- "+linked+"\n") || strings.Contains(string(data), "nfs/files\n") ||
		!strings.Contains(string(data), "path: "+filepath.Join(root, "Alias")+"\n") {
		t.Errorf("saved:\n%s", data)
	}
}
