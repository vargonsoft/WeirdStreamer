package handlers

import (
	"encoding/base64"
	"encoding/json"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/weirdstreamer/server/internal/auth"
	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/models"
)

func TestScreensaver(t *testing.T) {
	photos, private := setupConfig(t)
	dir := t.TempDir()
	db, err := database.New(filepath.Join(dir, "users.db"), filepath.Join(dir, "media.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	save := func(path, kind string) {
		os.MkdirAll(filepath.Dir(path), 0755)
		os.WriteFile(path, []byte("x"), 0644)
		if err := db.SaveMediaItem(&models.MediaItem{Path: path, Name: filepath.Base(path), Type: kind, ThumbnailURL: "/thumbnails/" + filepath.Base(path) + ".jpg"}); err != nil {
			t.Fatal(err)
		}
	}
	save(filepath.Join(photos, "Lake 2019", "IMG_1.jpg"), "image")
	save(filepath.Join(photos, "Lake 2019", "thumbnail.jpg"), "image") // the folder's icon
	save(filepath.Join(photos, "IMG_2.jpg"), "image")
	save(filepath.Join(photos, "Swim.mp4"), "video")
	save(filepath.Join(private, "Secret.mp4"), "video")
	h := &MediaHandler{db: db}
	ask := func(query, group string) (libs []string, pictures map[string]screensaverPicture) {
		t.Helper()
		r := httptest.NewRequest("GET", "/api/screensaver?"+query, nil)
		r = r.WithContext(auth.WithUser(r.Context(), &models.User{Group: group}))
		w := httptest.NewRecorder()
		h.Screensaver(w, r)
		var reply struct {
			Libraries []screensaverLibrary
			Pictures  []screensaverPicture
		}
		if err := json.Unmarshal(w.Body.Bytes(), &reply); err != nil {
			t.Fatal(err, w.Body.String())
		}
		if strings.Contains(w.Body.String(), filepath.Dir(photos)) {
			t.Error("a disk path in the reply")
		}
		for _, l := range reply.Libraries {
			libs = append(libs, l.ID)
		}
		pictures = map[string]screensaverPicture{}
		for _, p := range reply.Pictures {
			pictures[p.Title] = p
		}
		return libs, pictures
	}
	if libs, pictures := ask("", "adults"); len(libs) != 0 || len(pictures) != 0 {
		t.Errorf("no library lets it: %v %v", libs, pictures)
	}
	for i := range config.GlobalConfig.Media.Paths {
		config.GlobalConfig.Media.Paths[i].ShowInScreensaver = true
	}
	libs, pictures := ask("", "normal") // can't open Private
	if len(libs) != 1 || libs[0] != "movies" || len(pictures) != 3 {
		t.Fatalf("%v %v", libs, pictures)
	}
	want := "/api/media/stream?path=" + url.QueryEscape(base64.StdEncoding.EncodeToString([]byte("movies/Lake 2019/IMG_1.jpg")))
	if p := pictures["Lake 2019"]; p.Image != want || p.Small {
		t.Errorf("a photo: %+v, want %s", p, want)
	}
	if p := pictures["Swim"]; p.Image != "/thumbnails/Swim.mp4.jpg" || !p.Small {
		t.Errorf("a video: %+v", p)
	}
	if _, ok := pictures["Movies"]; !ok {
		t.Error("a photo in no folder is named for the library")
	}
	if libs, pictures := ask("skip=movies", "adults"); len(libs) != 2 || len(pictures) != 1 || pictures["Secret"].Title == "" {
		t.Errorf("with one left out: %v %v", libs, pictures)
	}
}
