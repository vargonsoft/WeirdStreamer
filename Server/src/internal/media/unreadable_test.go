package media

import (
	"errors"
	"strings"
	"testing"

	"github.com/weirdstreamer/server/internal/config"
)

func TestUnreadableSummary(t *testing.T) {
	old := config.GlobalConfig
	defer func() { config.GlobalConfig = old }()
	config.GlobalConfig = &config.Config{}
	config.GlobalConfig.Media.Paths = []config.MediaPath{{Name: "TV Shows", Folders: config.Merged("/srv/tv"), ID: "aa"}}

	var u unreadableList
	if u.summary() != "" {
		t.Errorf("empty summary = %q", u.summary())
	}
	u.add("/srv/tv/Show/S01E01.mkv", errors.New("open /srv/tv/Show/S01E01.mkv: input/output error"))
	// ffprobe's reason, as ws logged it: the path goes, the cause stays
	var p unreadableList
	long := "/srv/tv/Show/Specials/" + strings.Repeat("Long Name ", 12) + ".mkv"
	p.add(long, errors.New("failed to get video info: not readable as a video: ffprobe failed: "+long+": Permission denied"))
	if s := p.summary(); !strings.HasSuffix(s, "(failed to get video info: not readable as a video: ffprobe failed: Permission denied)") {
		t.Errorf("ffprobe's reason: %q", s)
	}
	got := u.summary()
	want := ", 1 unreadable: TV Shows/Show/S01E01.mkv (open input/output error)"
	if got != want {
		t.Errorf("summary = %q, want %q", got, want)
	}
	for i := 0; i < 4; i++ {
		u.add("/elsewhere/x.mkv", errors.New("ffprobe failed: /elsewhere/x.mkv: Invalid data"))
	}
	got = u.summary()
	if !strings.HasPrefix(got, ", 5 unreadable: ") || !strings.HasSuffix(got, "; and 2 more (in the log)") ||
		strings.Contains(got, "/srv") || strings.Contains(got, "/elsewhere") {
		t.Errorf("summary = %q", got)
	}
}
