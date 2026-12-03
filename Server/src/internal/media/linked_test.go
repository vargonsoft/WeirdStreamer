package media

import (
	"os"
	"path/filepath"
	"testing"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/models"
)

// Library P written through a symlink, PM written as the link's target inside it: at startup P's
// records move to the real path, and its files now PM's take their thumbnails and progress along.
func TestFollowLibraries(t *testing.T) {
	saved := config.GlobalConfig
	t.Cleanup(func() { config.GlobalConfig = saved })
	root, _ := filepath.EvalSymlinks(t.TempDir())
	real := filepath.Join(root, "nfs", "files")
	for _, f := range []string{"Show/E1.mkv", "Movies/M.mkv"} {
		p := filepath.Join(real, filepath.FromSlash(f))
		os.MkdirAll(filepath.Dir(p), 0o755)
		os.WriteFile(p, nil, 0o644)
	}
	os.Symlink(filepath.Join(root, "nfs"), filepath.Join(root, "home"))
	linked := filepath.Join(root, "home", "files")
	thumbs := filepath.Join(root, "thumbs")
	db, err := database.New(filepath.Join(root, "users.db"), filepath.Join(root, "media.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()

	// Before: P's folder as written, no link followed, and no PM.
	config.GlobalConfig = &config.Config{Media: config.MediaConfig{ThumbnailPath: thumbs, Paths: []config.MediaPath{
		{ID: "p", Name: "P", Folders: config.Merged(linked)}}}}
	movie, show := filepath.Join(linked, "Movies", "M.mkv"), filepath.Join(linked, "Show", "E1.mkv")
	oldKey, showKey := config.CacheKey(movie), config.CacheKey(show)
	for _, p := range []string{movie, show} {
		if err := db.SaveMediaItem(&models.MediaItem{Path: p, Name: filepath.Base(p), Type: "video"}); err != nil {
			t.Fatal(err)
		}
	}
	thumb, _ := GetThumbnailPath(thumbs, oldKey, ".jpg")
	os.MkdirAll(filepath.Dir(thumb), 0o700)
	os.WriteFile(thumb, []byte("jpg"), 0o600)
	db.SavePlayback(1, "p/Movies/M.mkv", database.PlaybackUpdate{Position: 42, Duration: 100}, false)
	db.SavePlayback(1, "p/Show/E1.mkv", database.PlaybackUpdate{Position: 7, Duration: 100}, false)

	// After: links followed, and PM inside P's folder.
	c := &config.Config{Media: config.MediaConfig{ThumbnailPath: thumbs, Paths: []config.MediaPath{
		{ID: "p", Name: "P", Folders: config.Merged(linked)},
		{ID: "pm", Name: "PM", Folders: config.Merged(filepath.Join(real, "Movies"))}}}, Groups: []string{"a"}, Auth: config.AuthConfig{JWTSecret: "x"}}
	if err := c.Validate(); err != nil {
		t.Fatal(err)
	}
	config.GlobalConfig = c
	FollowLibraries(db)
	FollowLibraries(db) // again: nothing more to do

	realMovie := filepath.Join(real, "Movies", "M.mkv")
	if _, err := db.GetMediaItem(realMovie); err != nil {
		t.Errorf("the movie's record wasn't moved: %v", err)
	}
	if _, err := db.GetMediaItem(movie); err == nil {
		t.Error("the record under the link is still there")
	}
	newThumb, _ := GetThumbnailPath(thumbs, config.CacheKey(realMovie), ".jpg")
	if _, err := os.Stat(newThumb); err != nil || config.CacheKey(realMovie) == oldKey {
		t.Errorf("thumbnail not moved to PM's key: %v", err)
	}
	if config.CacheKey(filepath.Join(real, "Show", "E1.mkv")) != showKey {
		t.Error("P's own file changed key")
	}
	progress, _ := db.UserPlayback(1)
	if pb := progress["pm/M.mkv"]; pb == nil || pb.Position != 42 {
		t.Errorf("progress %v", progress)
	}
	if progress["p/Movies/M.mkv"] != nil || progress["p/Show/E1.mkv"] == nil {
		t.Errorf("progress %v", progress)
	}
}
