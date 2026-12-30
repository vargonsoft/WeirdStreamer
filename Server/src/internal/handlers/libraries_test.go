package handlers

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"

	"github.com/weirdstreamer/server/internal/auth"
	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/media"
	"github.com/weirdstreamer/server/internal/models"
)

func adminRequest(method, target string, body any) *http.Request {
	var data []byte
	if body != nil {
		data, _ = json.Marshal(body)
	}
	r := httptest.NewRequest(method, target, bytes.NewReader(data))
	return r.WithContext(auth.WithClaims(r.Context(), &auth.Claims{IsAdmin: true}))
}

// A library's folders are listed merged, a name once, the first folder's file shown.
func TestBrowseMergesFolders(t *testing.T) {
	dir := t.TempDir()
	db, err := database.New(filepath.Join(dir, "users.db"), filepath.Join(dir, "media.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	root := t.TempDir()
	a, b := filepath.Join(root, "a"), filepath.Join(root, "b")
	for _, f := range []string{"a/Show/S01E01.mkv", "a/Same.mkv", "b/Show/S01E02.mkv", "b/Same.mkv", "b/Only B/x.mkv", "b/b.mkv"} {
		p := filepath.Join(root, filepath.FromSlash(f))
		os.MkdirAll(filepath.Dir(p), 0o755)
		os.WriteFile(p, []byte("x"), 0o644)
	}
	saved := config.GlobalConfig
	t.Cleanup(func() { config.GlobalConfig = saved })
	config.GlobalConfig = &config.Config{
		Media: config.MediaConfig{Paths: []config.MediaPath{{ID: "tv", Name: "TV", Folders: config.Merged(a, b), Groups: []string{"g"}}},
			SupportedVideoFormats: []string{".mkv"}},
		Auth: config.AuthConfig{JWTSecret: "s", TokenExpiryHours: 1},
	}
	h := NewMediaHandler(db, nil)
	browse := func(client string) models.Directory {
		r := adminRequest(http.MethodGet, "/api/media/browse?path="+client, nil)
		r = r.WithContext(auth.WithUser(r.Context(), &models.User{Username: "u", Group: "g"}))
		w := httptest.NewRecorder()
		h.BrowseDirectory(w, r)
		var d models.Directory
		if w.Code != 200 {
			t.Fatalf("browse %s: %d %s", client, w.Code, w.Body)
		}
		json.Unmarshal(w.Body.Bytes(), &d)
		return d
	}
	// A folder's own picture may be a .jpg too (Only B's, in b only).
	os.WriteFile(filepath.Join(b, "Only B", "thumbnail.jpg"), []byte("jpg"), 0o644)
	db.SaveMediaItem(&models.MediaItem{Path: filepath.Join(b, "Only B", "thumbnail.jpg"), Name: "thumbnail.jpg", Type: "image", ThumbnailURL: "/thumbnails/o/b/ob.jpg?v=1"})
	top := browse("tv")
	for _, d := range top.Dirs {
		if d.Path == "tv/Only B" && d.ThumbnailURL != "/thumbnails/o/b/ob.jpg?v=1" {
			t.Errorf("Only B's picture %q, want its thumbnail.jpg's", d.ThumbnailURL)
		}
	}
	var dirs, files []string
	for _, d := range top.Dirs {
		dirs = append(dirs, d.Path)
	}
	for _, i := range top.Items {
		files = append(files, i.Path)
	}
	if len(dirs) != 2 || len(files) != 2 {
		t.Errorf("tv lists folders %v and files %v; want Show and Only B, Same.mkv and b.mkv once each", dirs, files)
	}
	show := browse("tv/Show")
	if len(show.Items) != 2 {
		t.Errorf("tv/Show has %d videos, want both folders' 2", len(show.Items))
	}

	// A library's picture renamed away: its record stays until the cleanup, but it's no longer shown.
	db.SaveMediaItem(&models.MediaItem{Path: filepath.Join(a, "thumbnail.jpg"), Name: "thumbnail.jpg", Type: "image", ThumbnailURL: "/thumbnails/g/o/gone.jpg?v=1"})
	home := browse("").Dirs
	if len(home) != 1 || home[0].Path != "tv" || home[0].ThumbnailURL != "" {
		t.Errorf("home lists %+v; want tv without its gone picture", home)
	}
}

func TestLibraryEndpoints(t *testing.T) {
	root := t.TempDir()
	a, b := filepath.Join(root, "a"), filepath.Join(root, "b")
	os.MkdirAll(a, 0o755)
	path := filepath.Join(root, "config.yml")
	os.WriteFile(path, []byte("groups: [g]\nauth:\n  jwtSecret: s\nmedia:\n  paths:\n    - name: Movies\n      id: m\n      paths: ["+a+"]\n      groups: [g]\n"), 0o600)
	saved := config.GlobalConfig
	t.Cleanup(func() { config.GlobalConfig = saved })
	if err := config.Load(path); err != nil {
		t.Fatal(err)
	}
	h := NewConfigHandler(nil)
	scans := 0
	h.OnFoldersChanged(func() { scans++ })
	call := func(f http.HandlerFunc, method, target string, body any) adminLibraries {
		w := httptest.NewRecorder()
		f(w, adminRequest(method, target, body))
		var out adminLibraries
		if w.Code != 200 {
			t.Fatalf("%s %s: %d %s", method, target, w.Code, w.Body)
		}
		json.Unmarshal(w.Body.Bytes(), &out)
		return out
	}
	out := call(h.UpdateLibrary, http.MethodPut, "/api/admin/libraries", map[string]any{"id": "m", "name": "Films",
		"paths": config.Merged(a, b), "groups": []string{"g"}, "showInGuide": "on", "guideFiller": true})
	l := out.Libraries[0]
	if l.Name != "Films" || len(l.Folders) != 2 || !l.GuideFiller || l.ShowInGuide != "on" || scans != 1 {
		t.Errorf("updated %+v (scans %d)", l, scans)
	}
	if len(l.Missing) != 1 || l.Missing[0].Folder != b {
		t.Errorf("missing %+v, want %s", l.Missing, b)
	}
	// Recognize actors: for movie and TV libraries only, and a change wakes the job
	woken := 0
	h.OnRecognizeChanged(func() { woken++ })
	recognize := func(kind string) bool {
		return call(h.UpdateLibrary, http.MethodPut, "/api/admin/libraries", map[string]any{"id": "m", "name": "Films",
			"paths": config.Merged(a, b), "type": kind, "recognizeActors": true}).Libraries[0].RecognizeActors
	}
	if recognize("") || woken != 0 || !recognize("movie") || woken != 1 || !recognize("movie") || woken != 1 {
		t.Errorf("recognize actors: woken %d", woken)
	}
	out = call(h.AddLibrary, http.MethodPost, "/api/admin/libraries", map[string]any{"name": "TV", "paths": config.Merged(filepath.Join(root, "tv")), "type": "tv"})
	if len(out.Libraries) != 2 || out.Libraries[1].ID == "" || scans != 2 {
		t.Fatalf("added %+v", out.Libraries)
	}
	tv := out.Libraries[1].ID
	out = call(h.OrderLibraries, http.MethodPost, "/api/admin/libraries/order", map[string]any{"ids": []string{tv, "m"}})
	if out.Libraries[0].ID != tv {
		t.Errorf("order %+v", out.Libraries)
	}
	// A folder that's another library's is refused.
	w := httptest.NewRecorder()
	h.AddLibrary(w, adminRequest(http.MethodPost, "/api/admin/libraries", map[string]any{"name": "X", "paths": config.Merged(a)}))
	if w.Code != http.StatusBadRequest {
		t.Errorf("a folder in two libraries: %d", w.Code)
	}
	out = call(h.DeleteLibrary, http.MethodDelete, "/api/admin/libraries?id="+tv, nil)
	if len(out.Libraries) != 1 || out.Libraries[0].ID != "m" {
		t.Errorf("after delete %+v", out.Libraries)
	}
}

// A folder shown as a folder is at the library's top level; changing how it's shown moves its
// progress and thumbnails to its files' new client paths.
func TestFolderShownAsFolder(t *testing.T) {
	dir := t.TempDir()
	db, err := database.New(filepath.Join(dir, "users.db"), filepath.Join(dir, "media.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	root := t.TempDir()
	a, newer := filepath.Join(root, "a"), filepath.Join(root, "x", "Newer")
	for _, f := range []string{"a/Old.mkv", "x/Newer/New.mkv"} {
		p := filepath.Join(root, filepath.FromSlash(f))
		os.MkdirAll(filepath.Dir(p), 0o755)
		os.WriteFile(p, []byte("x"), 0o644)
	}
	thumbs := filepath.Join(dir, "thumbs")
	path := filepath.Join(root, "config.yml")
	os.WriteFile(path, []byte("groups: [g]\nauth:\n  jwtSecret: s\nmedia:\n  thumbnailPath: "+thumbs+
		"\n  supportedVideoFormats: [.mkv]\n  paths:\n    - name: PM\n      id: pm\n      paths: ["+a+", "+newer+"]\n      groups: [g]\n"), 0o600)
	saved := config.GlobalConfig
	t.Cleanup(func() { config.GlobalConfig = saved })
	if err := config.Load(path); err != nil {
		t.Fatal(err)
	}

	// Merged: New.mkv is pm/New.mkv, watched, with a thumbnail.
	video := filepath.Join(newer, "New.mkv")
	oldKey := media.GenerateThumbnailHash(video)
	thumb, url := media.GetThumbnailPath(thumbs, oldKey, ".jpg")
	os.MkdirAll(filepath.Dir(thumb), 0o700)
	os.WriteFile(thumb, []byte("jpg"), 0o600)
	if err := db.SaveMediaItem(&models.MediaItem{Path: video, Name: "New.mkv", Type: "video", ThumbnailURL: url + "?v=1"}); err != nil {
		t.Fatal(err)
	}
	if err := db.SetWatched(1, []string{"pm/New.mkv"}, true); err != nil {
		t.Fatal(err)
	}

	h := NewConfigHandler(db)
	w := httptest.NewRecorder()
	h.UpdateLibrary(w, adminRequest(http.MethodPut, "/api/admin/libraries", map[string]any{"id": "pm", "name": "PM",
		"paths": []config.LibraryFolder{{Path: a}, {Path: newer, AsFolder: true}}, "groups": []string{"g"}}))
	if w.Code != 200 {
		t.Fatalf("update: %d %s", w.Code, w.Body)
	}
	if p, _ := db.UserPlayback(1); p["pm/Newer/New.mkv"] == nil || p["pm/New.mkv"] != nil {
		t.Errorf("progress not moved: %v", p)
	}
	newKey := media.GenerateThumbnailHash(video)
	moved, newURL := media.GetThumbnailPath(thumbs, newKey, ".jpg")
	if _, err := os.Stat(moved); err != nil || newKey == oldKey {
		t.Errorf("thumbnail not moved: %v", err)
	}
	if item, _ := db.GetMediaItem(video); item == nil || item.ThumbnailURL != newURL+"?v=1" {
		t.Errorf("thumbnail address %+v, want %s", item, newURL)
	}

	// Old.mkv has one too (else the listing queues one, and this handler has no scanner to make it).
	db.SaveMediaItem(&models.MediaItem{Path: filepath.Join(a, "Old.mkv"), Name: "Old.mkv", Type: "video", ThumbnailURL: newURL + "?v=1"})
	h2 := NewMediaHandler(db, nil)
	r := adminRequest(http.MethodGet, "/api/media/browse?path=pm", nil)
	r = r.WithContext(auth.WithUser(r.Context(), &models.User{Username: "u", Group: "g"}))
	w = httptest.NewRecorder()
	h2.BrowseDirectory(w, r)
	var d models.Directory
	json.Unmarshal(w.Body.Bytes(), &d)
	if len(d.Dirs) != 1 || d.Dirs[0].Path != "pm/Newer" || len(d.Items) != 1 {
		t.Errorf("pm lists %+v and %d files; want the folder Newer and Old.mkv", d.Dirs, len(d.Items))
	}

	// A library P holding Newer's parent lists Newer as PM's folder, with its picture.
	config.GlobalConfig.Media.Paths = append(config.GlobalConfig.Media.Paths, config.MediaPath{ID: "p", Name: "P",
		Folders: config.Merged(filepath.Join(root, "x")), Groups: []string{"g"}})
	r = adminRequest(http.MethodGet, "/api/media/browse?path=p", nil)
	r = r.WithContext(auth.WithUser(r.Context(), &models.User{Username: "u", Group: "g"}))
	w = httptest.NewRecorder()
	h2.BrowseDirectory(w, r)
	d = models.Directory{}
	json.Unmarshal(w.Body.Bytes(), &d)
	if len(d.Dirs) != 1 || d.Dirs[0].Path != "pm/Newer" || d.Dirs[0].ThumbnailURL == "" {
		t.Errorf("p lists %+v; want PM's folder Newer with a picture", d.Dirs)
	}
}
