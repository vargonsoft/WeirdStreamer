// Package cdimage reads audio CD images (docs/MUSIC.md, "CD images"): a cdrdao .toc or a .cue sheet
// beside the one .bin of raw 2352-byte sectors it names, every track audio. A track's audio is its
// sectors from its INDEX 01 to the next track's INDEX 00 (a pregap belongs to the track after it, which
// players skip). A track is <the sheet's path>/<its number>, for the scanner, the client paths and the
// stream.
package cdimage

import (
	"bufio"
	"crypto/sha1"
	"encoding/base64"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
)

const (
	SectorBytes    = 2352 // a sector of CD audio: 588 stereo 16-bit samples
	SectorsPerSec  = 75
	SampleRate     = 44100
	BytesPerSecond = SampleRate * 4
)

// Disc is an image's sheet: its .bin and tracks.
type Disc struct {
	Sheet     string // the .toc or .cue
	Bin       string // the .bin it names, beside it
	Catalog   string // the barcode (CATALOG), "" none
	Title     string // the cue's TITLE, "" none
	Performer string
	Sectors   int64 // the .bin's, which ends the last track
	Tracks    []Track
}

// Track is one of a disc's tracks, in sectors from the start of the .bin.
type Track struct {
	Number      int
	Index0      int64 // its pregap's start (Index1 when it has none)
	Index1      int64 // where it starts playing
	End         int64 // the next track's Index0, or the end of the .bin
	ISRC        string
	PreEmphasis bool
	Title       string // the cue's TITLE, "" none
	Performer   string
}

// Seconds is how long the track plays.
func (t Track) Seconds() float64 { return float64(t.End-t.Index1) / SectorsPerSec }

// Bytes are the track's bytes in the .bin: where they start and how many.
func (t Track) Bytes() (int64, int64) { return t.Index1 * SectorBytes, (t.End - t.Index1) * SectorBytes }

// ErrNotAudioCD is a sheet that isn't an audio CD this reads: data tracks, several files, keywords not
// known (another program's).
var ErrNotAudioCD = errors.New("not an audio CD image")

// IsSheet says whether a name is a .toc or .cue (by its extension only).
func IsSheet(path string) bool {
	switch strings.ToLower(filepath.Ext(path)) {
	case ".toc", ".cue":
		return true
	}
	return false
}

// TrackPath is a track's path: the sheet's and its number.
func TrackPath(sheet string, n int) string { return sheet + string(filepath.Separator) + strconv.Itoa(n) }

// SplitTrack says whether a path is a CD image's track, and gives the sheet and the number. It reads
// nothing.
func SplitTrack(path string) (string, int, bool) {
	dir, base := filepath.Dir(path), filepath.Base(path)
	if !IsSheet(dir) || base == "" || len(base) > 2 {
		return "", 0, false
	}
	n, err := strconv.Atoi(base)
	if err != nil || n < 1 || n > 99 || strconv.Itoa(n) != base {
		return "", 0, false
	}
	return dir, n, true
}

// Track is the disc's track numbered n.
func (d *Disc) Track(n int) (Track, bool) {
	for _, t := range d.Tracks {
		if t.Number == n {
			return t, true
		}
	}
	return Track{}, false
}

// Seconds is how long the disc plays, from the first track's INDEX 01.
func (d *Disc) Seconds() float64 {
	if len(d.Tracks) == 0 {
		return 0
	}
	return float64(d.Sectors-d.Tracks[0].Index1) / SectorsPerSec
}

// Load reads a sheet and checks its .bin is there and the size it says.
func Load(sheet string) (*Disc, error) {
	data, err := os.ReadFile(sheet)
	if err != nil {
		return nil, err
	}
	if len(data) > 256<<10 {
		return nil, ErrNotAudioCD
	}
	var d *Disc
	if strings.EqualFold(filepath.Ext(sheet), ".toc") {
		d, err = parseTOC(string(data))
	} else {
		d, err = parseCue(string(data))
	}
	if err != nil {
		return nil, err
	}
	d.Sheet = sheet
	d.Bin = filepath.Join(filepath.Dir(sheet), d.Bin)
	info, err := os.Stat(d.Bin)
	if err != nil {
		return nil, err
	}
	if info.Size()%SectorBytes != 0 {
		return nil, fmt.Errorf("%w: %s isn't whole sectors", ErrNotAudioCD, filepath.Base(d.Bin))
	}
	d.Sectors = info.Size() / SectorBytes
	if err := d.finish(); err != nil {
		return nil, err
	}
	return d, nil
}

// finish sets each track's end and checks the tracks are in order and inside the .bin.
func (d *Disc) finish() error {
	if len(d.Tracks) == 0 {
		return ErrNotAudioCD
	}
	for i := range d.Tracks {
		t := &d.Tracks[i]
		end := d.Sectors
		if i+1 < len(d.Tracks) {
			end = d.Tracks[i+1].Index0
		}
		if t.End == 0 || t.End > end {
			t.End = end
		}
		if t.Index0 > t.Index1 || t.Index1 >= t.End || (i > 0 && t.Number <= d.Tracks[i-1].Number) {
			return fmt.Errorf("%w: track %d's times are out of order", ErrNotAudioCD, t.Number)
		}
	}
	return nil
}

// DiscID is the disc's MusicBrainz disc ID, as libdiscid reads it from the disc: the first and last
// track numbers, the lead-out and each track's INDEX 01, in sectors from the disc's start (150 before
// the .bin's), SHA-1, in MusicBrainz's base64.
func (d *Disc) DiscID() string {
	if len(d.Tracks) == 0 {
		return ""
	}
	var b strings.Builder
	fmt.Fprintf(&b, "%02X%02X", d.Tracks[0].Number, d.Tracks[len(d.Tracks)-1].Number)
	offsets := make([]int64, 100)
	offsets[0] = d.Sectors + 150
	for _, t := range d.Tracks {
		offsets[t.Number] = t.Index1 + 150
	}
	for _, o := range offsets {
		fmt.Fprintf(&b, "%08X", o)
	}
	sum := sha1.Sum([]byte(b.String()))
	id := base64.StdEncoding.EncodeToString(sum[:])
	return strings.NewReplacer("+", ".", "/", "_", "=", "-").Replace(id)
}

// msf reads a time as mm:ss:ff (75 frames a second) or a plain number of frames, in sectors.
func msf(s string) (int64, bool) {
	parts := strings.Split(s, ":")
	if len(parts) == 1 {
		n, err := strconv.ParseInt(s, 10, 64)
		return n, err == nil && n >= 0
	}
	if len(parts) != 3 {
		return 0, false
	}
	var v [3]int64
	for i, p := range parts {
		n, err := strconv.ParseInt(p, 10, 64)
		if err != nil || n < 0 {
			return 0, false
		}
		v[i] = n
	}
	if v[1] >= 60 || v[2] >= SectorsPerSec {
		return 0, false
	}
	return (v[0]*60+v[1])*SectorsPerSec + v[2], true
}

// fields splits a sheet's line into words, a quoted string being one (without its quotes).
func fields(line string) []string {
	var out []string
	for line = strings.TrimSpace(line); line != ""; line = strings.TrimSpace(line) {
		if line[0] == '"' {
			end := strings.IndexByte(line[1:], '"')
			if end < 0 {
				out = append(out, line[1:])
				break
			}
			out = append(out, line[1:end+1])
			line = line[end+2:]
			continue
		}
		end := strings.IndexAny(line, " \t")
		if end < 0 {
			out = append(out, line)
			break
		}
		out = append(out, line[:end])
		line = line[end:]
	}
	return out
}

// parseTOC reads a cdrdao .toc: FILE "x.bin" <start> [<length>] and START <pregap> per track (INDEX 01
// is the start plus the pregap), CATALOG, ISRC and [NO] PRE_EMPHASIS. CD-TEXT blocks are skipped.
func parseTOC(text string) (*Disc, error) {
	d := &Disc{}
	var t *Track
	depth := 0 // inside CD_TEXT { … }
	sc := bufio.NewScanner(strings.NewReader(text))
	for sc.Scan() {
		line := sc.Text()
		if i := strings.Index(line, "//"); i >= 0 {
			line = line[:i]
		}
		f := fields(line)
		if depth > 0 || (len(f) > 0 && f[0] == "CD_TEXT") {
			depth += strings.Count(line, "{") - strings.Count(line, "}")
			continue
		}
		if len(f) == 0 {
			continue
		}
		switch f[0] {
		case "CD_DA":
		case "CATALOG":
			if len(f) > 1 {
				d.Catalog = f[1]
			}
		case "TRACK":
			if len(f) < 2 || f[1] != "AUDIO" {
				return nil, ErrNotAudioCD
			}
			d.Tracks = append(d.Tracks, Track{Number: len(d.Tracks) + 1, Index0: -1})
			t = &d.Tracks[len(d.Tracks)-1]
		case "COPY", "PRE_EMPHASIS", "TWO_CHANNEL_AUDIO", "NO", "ISRC", "FILE", "AUDIOFILE", "START":
			if t == nil {
				return nil, ErrNotAudioCD
			}
			switch f[0] {
			case "PRE_EMPHASIS":
				t.PreEmphasis = true
			case "NO":
				if len(f) < 2 || (f[1] != "COPY" && f[1] != "PRE_EMPHASIS") {
					return nil, ErrNotAudioCD
				}
			case "ISRC":
				if len(f) > 1 {
					t.ISRC = f[1]
				}
			case "FILE", "AUDIOFILE":
				if len(f) < 3 || (d.Bin != "" && d.Bin != f[1]) || t.Index0 >= 0 {
					return nil, ErrNotAudioCD // one .bin, one FILE a track
				}
				start, ok := msf(f[2])
				if !ok {
					return nil, ErrNotAudioCD
				}
				d.Bin, t.Index0, t.Index1 = f[1], start, start
				if len(f) > 3 {
					n, ok := msf(f[3])
					if !ok {
						return nil, ErrNotAudioCD
					}
					t.End = start + n
				}
			case "START":
				pregap := int64(0)
				if len(f) > 1 {
					var ok bool
					if pregap, ok = msf(f[1]); !ok {
						return nil, ErrNotAudioCD
					}
				}
				if t.Index0 < 0 {
					return nil, ErrNotAudioCD
				}
				t.Index1 = t.Index0 + pregap
			}
		default: // SILENCE, ZERO, PREGAP, DATAFILE, FOUR_CHANNEL_AUDIO, CD_ROM…: not one of these
			return nil, ErrNotAudioCD
		}
	}
	for _, t := range d.Tracks {
		if t.Index0 < 0 {
			return nil, ErrNotAudioCD
		}
	}
	if d.Bin == "" {
		return nil, ErrNotAudioCD
	}
	return d, nil
}

// parseCue reads a .cue sheet of one FILE … BINARY (or MOTOROLA) and AUDIO tracks: INDEX 00 and 01,
// ISRC, FLAGS PRE, CATALOG, TITLE and PERFORMER.
func parseCue(text string) (*Disc, error) {
	d := &Disc{}
	var t *Track
	sc := bufio.NewScanner(strings.NewReader(strings.TrimPrefix(text, "\ufeff")))
	for sc.Scan() {
		f := fields(sc.Text())
		if len(f) == 0 {
			continue
		}
		switch strings.ToUpper(f[0]) {
		case "REM", "SONGWRITER", "CDTEXTFILE":
		case "CATALOG":
			if len(f) > 1 {
				d.Catalog = f[1]
			}
		case "TITLE", "PERFORMER":
			if len(f) < 2 {
				continue
			}
			title := strings.EqualFold(f[0], "TITLE")
			switch {
			case t != nil && title:
				t.Title = f[1]
			case t != nil:
				t.Performer = f[1]
			case title:
				d.Title = f[1]
			default:
				d.Performer = f[1]
			}
		case "FILE":
			if len(f) < 3 || d.Bin != "" {
				return nil, ErrNotAudioCD // one file a sheet
			}
			if kind := strings.ToUpper(f[2]); kind != "BINARY" && kind != "MOTOROLA" {
				return nil, ErrNotAudioCD // a WAVE, FLAC or MP3 sheet: its file plays as it is
			}
			d.Bin = f[1]
		case "TRACK":
			if len(f) < 3 || !strings.EqualFold(f[2], "AUDIO") || d.Bin == "" {
				return nil, ErrNotAudioCD
			}
			n, err := strconv.Atoi(f[1])
			if err != nil || n < 1 || n > 99 {
				return nil, ErrNotAudioCD
			}
			d.Tracks = append(d.Tracks, Track{Number: n, Index0: -1, Index1: -1})
			t = &d.Tracks[len(d.Tracks)-1]
		case "INDEX":
			if t == nil || len(f) < 3 {
				return nil, ErrNotAudioCD
			}
			at, ok := msf(f[2])
			if !ok {
				return nil, ErrNotAudioCD
			}
			switch f[1] {
			case "00":
				t.Index0 = at
			case "01":
				t.Index1 = at
			}
		case "ISRC":
			if t != nil && len(f) > 1 {
				t.ISRC = f[1]
			}
		case "FLAGS":
			if t != nil {
				for _, flag := range f[1:] {
					t.PreEmphasis = t.PreEmphasis || strings.EqualFold(flag, "PRE")
				}
			}
		case "PREGAP", "POSTGAP":
			return nil, ErrNotAudioCD // silence not in the file: not seen yet
		default:
			return nil, ErrNotAudioCD
		}
	}
	for i := range d.Tracks {
		t := &d.Tracks[i]
		if t.Index1 < 0 {
			return nil, ErrNotAudioCD
		}
		if t.Index0 < 0 {
			t.Index0 = t.Index1
		}
	}
	if d.Bin == "" {
		return nil, ErrNotAudioCD
	}
	return d, nil
}
