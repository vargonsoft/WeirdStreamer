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
		Media: config.MediaConfig{Paths: []config.MediaPath{{ID: "tv", Name: "TV", Folders: []string{a, b}, Groups: []string{"g"}}},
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
	top := browse("tv")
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
		"paths": []string{a, b}, "groups": []string{"g"}, "showInGuide": "on", "guideFiller": true})
	l := out.Libraries[0]
	if l.Name != "Films" || len(l.Folders) != 2 || !l.GuideFiller || l.ShowInGuide != "on" || scans != 1 {
		t.Errorf("updated %+v (scans %d)", l, scans)
	}
	if len(l.Missing) != 1 || l.Missing[0].Folder != b {
		t.Errorf("missing %+v, want %s", l.Missing, b)
	}
	out = call(h.AddLibrary, http.MethodPost, "/api/admin/libraries", map[string]any{"name": "TV", "paths": []string{filepath.Join(root, "tv")}, "type": "tv"})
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
	h.AddLibrary(w, adminRequest(http.MethodPost, "/api/admin/libraries", map[string]any{"name": "X", "paths": []string{a}}))
	if w.Code != http.StatusBadRequest {
		t.Errorf("a folder in two libraries: %d", w.Code)
	}
	out = call(h.DeleteLibrary, http.MethodDelete, "/api/admin/libraries?id="+tv, nil)
	if len(out.Libraries) != 1 || out.Libraries[0].ID != "m" {
		t.Errorf("after delete %+v", out.Libraries)
	}
}
