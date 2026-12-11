package media

import (
	"os"
	"path/filepath"
	"testing"
)

func TestParseLRC(t *testing.T) {
	l := ParseLRC("\ufeff[ar:Air Supply]\r\n[ti:Lost in Love]\n[offset:+500]\n[00:12.50]I realize the best part of love\n" +
		"[00:20.00][01:05.25]Lost in love <00:21.00>and I don't know\n[Chorus]\n[00:30]\n[01:10.00]\n")
	want := []LyricLine{{12, "I realize the best part of love"}, {19.5, "Lost in love and I don't know"}, {29.5, ""}, {64.75, "Lost in love and I don't know"}}
	if len(l.Lines) != len(want) || l.Plain != "" {
		t.Fatalf("lines %+v plain %q", l.Lines, l.Plain)
	}
	for i, w := range want {
		if l.Lines[i] != w {
			t.Errorf("line %d: %+v, want %+v", i, l.Lines[i], w)
		}
	}
	// No stamps: plain, with its stanzas and a bracket in the words kept
	p := ParseLRC("[ti:Song]\nFirst line\n\n[Chorus]\nSecond line\n")
	if len(p.Lines) != 0 || p.Plain != "First line\n\n[Chorus]\nSecond line" {
		t.Errorf("plain %+v", p)
	}
	if (&Lyrics{}).Found() || func() bool { l := ParseLRC("[ar:X]\n\n"); return l.Found() }() {
		t.Error("nothing should be found")
	}
	if at, ok := lrcTime("103:04:5"); !ok || at != 103*60+4.5 {
		t.Errorf("lrcTime = %v %v", at, ok)
	}
	for _, bad := range []string{"ar:x", "1:234", ":12", "a:12"} {
		if _, ok := lrcTime(bad); ok {
			t.Errorf("lrcTime(%q) read a time", bad)
		}
	}
}

func TestLyricsBeside(t *testing.T) {
	dir := t.TempDir()
	song := filepath.Join(dir, "01 Song.flac")
	if LyricsBeside(song) != nil {
		t.Fatal("found lyrics with no file")
	}
	// Latin-1, as older files are
	if err := os.WriteFile(filepath.Join(dir, "01 Song.LRC"), []byte("[00:01.00]Caf\xe9\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	l := LyricsBeside(song)
	if l == nil || l.Source != "file" || len(l.Lines) != 1 || l.Lines[0].Text != "Café" {
		t.Fatalf("got %+v", l)
	}
	if got := textOf([]byte{0xff, 0xfe, 'h', 0, 'i', 0}); got != "hi" {
		t.Errorf("UTF-16: %q", got)
	}
}
