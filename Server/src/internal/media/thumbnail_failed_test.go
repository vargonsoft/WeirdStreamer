package media

import (
	"errors"
	"os"
	"path/filepath"
	"testing"

	"github.com/weirdstreamer/server/internal/config"
)

// A file whose thumbnail fails isn't tried again until it changes or is forgotten: browsing its
// folder retried (and logged) every one of them each time.
func TestThumbnailFailureRemembered(t *testing.T) {
	dir := t.TempDir()
	old := config.GlobalConfig
	defer func() { config.GlobalConfig = old }()
	config.GlobalConfig = &config.Config{Media: config.MediaConfig{ThumbnailPath: filepath.Join(dir, "thumbs")}}
	video := filepath.Join(dir, "broken.mkv")
	if err := os.WriteFile(video, []byte("not a video"), 0644); err != nil {
		t.Fatal(err)
	}
	tg := NewThumbnailGenerator()
	if _, err := tg.GenerateThumbnail(video); err == nil || errors.Is(err, ErrThumbnailFailedBefore) {
		t.Fatalf("first try: %v, want a real failure", err)
	}
	if _, err := tg.GenerateThumbnail(video); !errors.Is(err, ErrThumbnailFailedBefore) {
		t.Fatalf("second try: %v, want ErrThumbnailFailedBefore", err)
	}
	tg.Forget(video)
	if _, err := tg.GenerateThumbnail(video); errors.Is(err, ErrThumbnailFailedBefore) {
		t.Fatal("tried again after Forget: still skipped")
	}
	if err := os.WriteFile(video, []byte("not a video, longer"), 0644); err != nil {
		t.Fatal(err)
	}
	if _, err := tg.GenerateThumbnail(video); errors.Is(err, ErrThumbnailFailedBefore) {
		t.Fatal("tried again after the file changed: still skipped")
	}
}

// A file the server isn't allowed to read is looked at again each time (logged once): fixing its permissions
// changes neither its size nor its time, so remembering it by those kept its thumbnail away until a restart.
func TestThumbnailUnreadableTriedAgain(t *testing.T) {
	if os.Getuid() == 0 {
		t.Skip("root reads every file")
	}
	dir := t.TempDir()
	old := config.GlobalConfig
	defer func() { config.GlobalConfig = old }()
	config.GlobalConfig = &config.Config{Media: config.MediaConfig{ThumbnailPath: filepath.Join(dir, "thumbs")}}
	video := filepath.Join(dir, "locked.mkv")
	if err := os.WriteFile(video, []byte("not a video"), 0); err != nil {
		t.Fatal(err)
	}
	tg := NewThumbnailGenerator()
	_, err := tg.GenerateThumbnail(video)
	var bad *UnreadableFile
	if !errors.As(err, &bad) || errors.Is(err, ErrThumbnailFailedBefore) {
		t.Fatalf("first try: %v, want unreadable", err)
	}
	if _, err := tg.GenerateThumbnail(video); !errors.Is(err, ErrThumbnailFailedBefore) {
		t.Fatalf("second try: %v, want it quiet (failed before)", err)
	}
	if err := os.Chmod(video, 0644); err != nil {
		t.Fatal(err)
	}
	// readable now: it's tried (and fails as not a video), not skipped
	if _, err := tg.GenerateThumbnail(video); err == nil || errors.Is(err, ErrThumbnailFailedBefore) || errors.As(err, &bad) {
		t.Fatalf("after chmod: %v, want a real try", err)
	}
}
