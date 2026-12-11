package cdimage

import (
	"encoding/binary"
	"math"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const toc = `CD_DA
CATALOG "0078221862826"

// Track 1
TRACK AUDIO
NO COPY
NO PRE_EMPHASIS
TWO_CHANNEL_AUDIO
ISRC "USAR19900001"
FILE "disc.bin" 0 00:02:00

// Track 2
TRACK AUDIO
NO COPY
PRE_EMPHASIS
TWO_CHANNEL_AUDIO
FILE "disc.bin" 00:02:00 00:03:00
START 00:00:30
`

const cue = `REM GENRE Pop
PERFORMER "The Band"
TITLE "The Album"
FILE "disc.bin" BINARY
  TRACK 01 AUDIO
    TITLE "One"
    INDEX 00 00:00:00
    INDEX 01 00:00:32
  TRACK 02 AUDIO
    FLAGS DCP PRE
    INDEX 00 00:01:70
    INDEX 01 00:02:00
`

func write(t *testing.T, dir, name, text string, sectors int) string {
	t.Helper()
	p := filepath.Join(dir, name)
	if err := os.WriteFile(p, []byte(text), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "disc.bin"), make([]byte, sectors*SectorBytes), 0o600); err != nil {
		t.Fatal(err)
	}
	return p
}

func TestTOC(t *testing.T) {
	dir := t.TempDir()
	d, err := Load(write(t, dir, "disc.toc", toc, 5*75))
	if err != nil {
		t.Fatal(err)
	}
	if d.Catalog != "0078221862826" || len(d.Tracks) != 2 || d.Bin != filepath.Join(dir, "disc.bin") {
		t.Fatalf("disc %+v", d)
	}
	one, two := d.Tracks[0], d.Tracks[1]
	if one.Index1 != 0 || one.End != 150 || one.ISRC != "USAR19900001" || one.PreEmphasis {
		t.Errorf("track 1 %+v", one)
	}
	if two.Index0 != 150 || two.Index1 != 180 || two.End != 375 || !two.PreEmphasis {
		t.Errorf("track 2 %+v", two)
	}
	if s := two.Seconds(); s != 2.6 {
		t.Errorf("track 2 plays %v s", s)
	}
}

func TestCue(t *testing.T) {
	dir := t.TempDir()
	d, err := Load(write(t, dir, "disc.cue", cue, 4*75))
	if err != nil {
		t.Fatal(err)
	}
	if d.Title != "The Album" || d.Performer != "The Band" || len(d.Tracks) != 2 {
		t.Fatalf("disc %+v", d)
	}
	one, two := d.Tracks[0], d.Tracks[1]
	if one.Title != "One" || one.Index0 != 0 || one.Index1 != 32 || one.End != 145 {
		t.Errorf("track 1 %+v", one)
	}
	if two.Index1 != 150 || two.End != 300 || !two.PreEmphasis {
		t.Errorf("track 2 %+v", two)
	}
}

func TestNotAudioCD(t *testing.T) {
	for name, text := range map[string]string{
		"wave.cue": "FILE \"a.wav\" WAVE\n  TRACK 01 AUDIO\n    INDEX 01 00:00:00\n",
		"data.cue": "FILE \"disc.bin\" BINARY\n  TRACK 01 MODE1/2352\n    INDEX 01 00:00:00\n",
		"data.toc": "CD_ROM\nTRACK MODE1\nDATAFILE \"disc.bin\"\n",
		"two.cue":  "FILE \"disc.bin\" BINARY\n  TRACK 01 AUDIO\n    INDEX 01 00:00:00\nFILE \"b.bin\" BINARY\n",
	} {
		if _, err := Load(write(t, t.TempDir(), name, text, 75)); err == nil {
			t.Errorf("%s read as an audio CD", name)
		}
	}
}

func TestSplitTrack(t *testing.T) {
	sheet := filepath.Join("music", "CDs", "Air Supply.toc")
	if s, n, ok := SplitTrack(TrackPath(sheet, 7)); !ok || s != sheet || n != 7 {
		t.Errorf("SplitTrack gave %q %d %v", s, n, ok)
	}
	for _, p := range []string{filepath.Join("a", "b.flac", "3"), filepath.Join("a.toc", "03"), filepath.Join("a.cue", "0"), sheet} {
		if _, _, ok := SplitTrack(p); ok {
			t.Errorf("%s taken for a track", p)
		}
	}
}

// The disc ID of Air Supply's Greatest Hits (docs/MUSIC.md), from its TOC's sectors.
func TestDiscID(t *testing.T) {
	starts := []int64{0, 17519, 35714, 55185, 71132, 88264, 104843, 121659, 140136, 160147, 175697, 194225, 213062, 228898}
	d := &Disc{Sectors: 247143}
	for i, s := range starts {
		d.Tracks = append(d.Tracks, Track{Number: i + 1, Index1: s})
	}
	if id := d.DiscID(); len(id) != 28 || strings.ContainsAny(id, "+/=") {
		t.Errorf("disc ID %q", id)
	}
}

func TestByteOrder(t *testing.T) {
	// A second of a 440 Hz tone, stored each way
	n := BytesPerSecond * 6
	little, big := make([]byte, n), make([]byte, n)
	for i := 0; i+4 <= n; i += 4 {
		s := uint16(int16(8000 * math.Sin(2*math.Pi*440*float64(i/4)/SampleRate)))
		binary.LittleEndian.PutUint16(little[i:], s)
		binary.LittleEndian.PutUint16(little[i+2:], s)
		binary.BigEndian.PutUint16(big[i:], s)
		binary.BigEndian.PutUint16(big[i+2:], s)
	}
	if b, _ := readOrder(strings.NewReader(string(little)), int64(n)); b {
		t.Error("little-endian read as big")
	}
	if b, _ := readOrder(strings.NewReader(string(big)), int64(n)); !b {
		t.Error("big-endian read as little")
	}
}

// The user's discs, when CDIMAGE_DIR names their folder: every sheet read, with its disc ID and byte order.
func TestRealDiscs(t *testing.T) {
	dir := os.Getenv("CDIMAGE_DIR")
	if dir == "" {
		t.Skip("CDIMAGE_DIR not set")
	}
	entries, _ := os.ReadDir(dir)
	for _, e := range entries {
		if !IsSheet(e.Name()) {
			continue
		}
		d, err := Load(filepath.Join(dir, e.Name()))
		if err != nil {
			t.Errorf("%s: %v", e.Name(), err)
			continue
		}
		big, err := d.BigEndian()
		pre := 0
		for _, tr := range d.Tracks {
			if tr.PreEmphasis {
				pre++
			}
		}
		t.Logf("%-70s %2d tracks %5.1f min big=%v (%v) pre=%d %s", e.Name(), len(d.Tracks), d.Seconds()/60, big, err, pre, d.DiscID())
	}
}
