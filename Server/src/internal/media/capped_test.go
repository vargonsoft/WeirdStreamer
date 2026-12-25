package media

import (
	"slices"
	"strings"
	"testing"
)

func TestCappedVideo(t *testing.T) {
	source := func(n int64) func(string) int64 { return func(string) int64 { return n } }
	for _, c := range []struct {
		bitrate string
		source  int64
		want    string // the bitrate held to; "" no cap
	}{
		{"1200k", 15_000_000, "1200000"},
		{"1200K", 0, "1200000"},      // the source's isn't known
		{"2500k", 900_000, "900000"}, // never more than the source's
		{"800000", 0, "800000"},
		{"80%", 5_000_000, ""},
		{"", 5_000_000, ""},
		{"-1k", 0, ""},
		{"fast", 0, ""},
	} {
		got := cappedVideo(c.bitrate, source(c.source), "")
		if c.want == "" {
			if got != nil {
				t.Errorf("%q: got %v, want no cap", c.bitrate, got)
			}
			continue
		}
		if len(got) < 4 || got[1] != c.want || got[3] != c.want {
			t.Errorf("%q of %d: got %v, want %s", c.bitrate, c.source, got, c.want)
		}
	}
	// a GPU's encoder keeps the cap
	args := append([]string{"-i", "x", "-c:v", "libx264", "-preset", "veryfast"}, cappedVideo("600k", source(0), "")...)
	for _, id := range []string{"nvenc", "qsv", "vaapi", "videotoolbox"} {
		got := strings.Join(hardwareArgs(slices.Clone(args), id, "/dev/dri/renderD128"), " ")
		if !strings.Contains(got, "-b:v 600000 -maxrate 600000 -bufsize 1200000") {
			t.Errorf("%s lost the cap: %s", id, got)
		}
	}
}
