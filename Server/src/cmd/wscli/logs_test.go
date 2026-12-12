package main

import (
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"
)

func TestParseServerTime(t *testing.T) {
	want := time.Date(2026, 12, 12, 9, 30, 5, 0, time.Local)
	for _, line := range []string{
		"2026/12/12 09:30:05 [TRANSCODE] Started",
		"[AUTH] 2026/12/12 09:30:05 sign-in ok",
		"[AUTH] [x] 2026/12/12 09:30:05 sign-in ok",
	} {
		if got := parseServerTime(line); !got.Equal(want) {
			t.Errorf("parseServerTime(%q) = %v, want %v", line, got, want)
		}
	}
	for _, line := range []string{"", "frame=  100 fps=25", "[AUTH] no time here"} {
		if got := parseServerTime(line); !got.IsZero() {
			t.Errorf("parseServerTime(%q) = %v, want zero", line, got)
		}
	}
}

func TestParseAccessTime(t *testing.T) {
	line := `10.0.0.2 - ann [12/Dec/2026:09:30:05 +0100] "GET /api/media HTTP/2.0" 200 512 "-" "ExoPlayer" 12ms`
	want := time.Date(2026, 12, 12, 8, 30, 5, 0, time.UTC)
	if got := parseAccessTime(line); !got.Equal(want) {
		t.Errorf("parseAccessTime = %v, want %v", got, want)
	}
	if got := parseAccessTime("garbage"); !got.IsZero() {
		t.Errorf("parseAccessTime(garbage) = %v, want zero", got)
	}
}

func stamp(t time.Time) string { return t.Format("2006/01/02 15:04:05") }

func writeLog(t *testing.T, path string, mod time.Time, lines ...string) {
	t.Helper()
	if err := os.WriteFile(path, []byte(strings.Join(lines, "\n")+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.Chtimes(path, mod, mod); err != nil {
		t.Fatal(err)
	}
}

func TestCollectLogs(t *testing.T) {
	dir := t.TempDir()
	now := time.Now().Truncate(time.Second)
	old, recent := now.Add(-5*time.Hour), now.Add(-30*time.Minute)

	// Two starts: an old one, and one with lines before and after the cutoff.
	first := filepath.Join(dir, "server-"+old.Add(-time.Minute).Format("2006-01-02_150405")+".log")
	writeLog(t, first, old,
		stamp(old.Add(-time.Minute))+" start 1",
		"no time: the start's",
		stamp(old)+" end 1")
	second := filepath.Join(dir, "server-"+now.Add(-2*time.Hour).Format("2006-01-02_150405")+".log")
	writeLog(t, second, now,
		stamp(now.Add(-2*time.Hour))+" start 2",
		stamp(recent)+" recent",
		"ffmpeg line after recent",
		stamp(now)+" last")
	files := []string{first, second}

	got, err := collectLogs(files, parseServerTime, time.Time{}, 3)
	if err != nil {
		t.Fatal(err)
	}
	want := []string{stamp(recent) + " recent", "ffmpeg line after recent", stamp(now) + " last"}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("last 3 lines = %q, want %q", got, want)
	}

	got, _ = collectLogs(files, parseServerTime, time.Time{}, 6)
	if len(got) != 6 || got[0] != "no time: the start's" {
		t.Errorf("last 6 lines span both files = %q", got)
	}

	got, _ = collectLogs(files, parseServerTime, now.Add(-time.Hour), 0)
	if !reflect.DeepEqual(got, want) {
		t.Errorf("last hour = %q, want %q", got, want)
	}

	got, _ = collectLogs(files, parseServerTime, now.Add(-time.Hour), 2)
	if !reflect.DeepEqual(got, want[1:]) {
		t.Errorf("last hour, 2 lines = %q, want %q", got, want[1:])
	}

	got, _ = collectLogs(files, parseServerTime, now.Add(-6*time.Hour), 0)
	if len(got) != 7 {
		t.Errorf("last 6 hours = %d lines, want all 7: %q", len(got), got)
	}
}

func TestRotatedFiles(t *testing.T) {
	dir := t.TempDir()
	base := filepath.Join(dir, "auth.log")
	for _, n := range []string{base, base + ".1", base + ".2"} {
		os.WriteFile(n, nil, 0o600)
	}
	got := rotatedFiles(base)
	want := []string{base + ".2", base + ".1", base}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("rotatedFiles = %q, want %q", got, want)
	}
}
