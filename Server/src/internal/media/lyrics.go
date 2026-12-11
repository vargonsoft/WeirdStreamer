package media

import (
	"context"
	"encoding/json"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/weirdstreamer/server/internal/fileio"
)

// Lyrics (docs/MUSIC.md, Lyrics): a track's own, from a .lrc file beside it or its tags. LRCLIB's
// (metadata.LRCLib) are asked for the rest by the handler.

// LyricLine is a timed line: `At` seconds into the track.
type LyricLine struct {
	At   float64 `json:"at"`
	Text string  `json:"text"`
}

// Lyrics are timed lines, else plain text; an instrumental has neither.
type Lyrics struct {
	Lines        []LyricLine `json:"lines,omitempty"`
	Plain        string      `json:"plain,omitempty"`
	Instrumental bool        `json:"instrumental,omitempty"`
	Source       string      `json:"source,omitempty"` // file, tags or lrclib
}

// Found says whether there's anything to show (an instrumental counts: it says so).
func (l *Lyrics) Found() bool {
	return l != nil && (len(l.Lines) > 0 || l.Plain != "" || l.Instrumental)
}

// ParseLRC reads lyrics in LRC: lines stamped [mm:ss.xx] (several stamps repeat a line), [offset:±ms]
// moving them all (positive: shown sooner), the ID tags ([ar:], [ti:], [length:]…) left out and word
// stamps (<mm:ss.xx>, enhanced LRC) dropped. Text with no stamps at all is plain lyrics.
func ParseLRC(text string) Lyrics {
	text = strings.TrimPrefix(text, "\ufeff")
	var lines []LyricLine
	var plain []string
	offset := 0.0
	for _, raw := range strings.Split(strings.ReplaceAll(text, "\r\n", "\n"), "\n") {
		line := strings.TrimSpace(strings.ReplaceAll(raw, "\r", ""))
		var stamps []float64
		tagOnly := false
		for strings.HasPrefix(line, "[") {
			end := strings.IndexByte(line, ']')
			if end < 0 {
				break
			}
			inside := line[1:end]
			if at, ok := lrcTime(inside); ok {
				stamps = append(stamps, at)
			} else if k, v, ok := strings.Cut(inside, ":"); ok && isLRCTag(k) {
				if strings.EqualFold(strings.TrimSpace(k), "offset") {
					if ms, err := strconv.ParseFloat(strings.TrimSpace(v), 64); err == nil {
						offset = ms / 1000
					}
				}
				tagOnly = len(stamps) == 0
			} else {
				break // a bracket in the words: "[Chorus]"
			}
			line = strings.TrimSpace(line[end+1:])
		}
		line = strings.TrimSpace(dropWordStamps(line))
		switch {
		case len(stamps) > 0:
			for _, at := range stamps {
				lines = append(lines, LyricLine{At: at, Text: line})
			}
		case tagOnly && line == "":
		default:
			plain = append(plain, line)
		}
	}
	if len(lines) > 0 {
		for i := range lines {
			lines[i].At = max(0, lines[i].At-offset)
		}
		sort.SliceStable(lines, func(i, j int) bool { return lines[i].At < lines[j].At })
		// An empty last line only says when the song's words end
		for len(lines) > 0 && lines[len(lines)-1].Text == "" {
			lines = lines[:len(lines)-1]
		}
		return Lyrics{Lines: lines}
	}
	return Lyrics{Plain: strings.TrimSpace(strings.Join(plain, "\n"))}
}

// lrcTime reads mm:ss, mm:ss.xx or mm:ss:xx (minutes may pass 59) as seconds.
func lrcTime(s string) (float64, bool) {
	m, rest, ok := strings.Cut(s, ":")
	if !ok || m == "" || !allDigits(m) {
		return 0, false
	}
	sec, frac := rest, ""
	if i := strings.IndexAny(rest, ".:"); i >= 0 {
		sec, frac = rest[:i], rest[i+1:]
	}
	if len(sec) == 0 || len(sec) > 2 || !allDigits(sec) || !allDigits(frac) {
		return 0, false
	}
	minutes, _ := strconv.Atoi(m)
	seconds, _ := strconv.Atoi(sec)
	at := float64(minutes*60 + seconds)
	if frac != "" {
		f, _ := strconv.ParseFloat("0."+frac, 64)
		at += f
	}
	return at, true
}

func allDigits(s string) bool {
	for _, r := range s {
		if r < '0' || r > '9' {
			return false
		}
	}
	return true
}

// isLRCTag says whether a bracket's name is one of LRC's ID tags.
func isLRCTag(k string) bool {
	switch strings.ToLower(strings.TrimSpace(k)) {
	case "ar", "al", "ti", "au", "by", "re", "ve", "length", "offset", "la", "#", "tool", "id", "lr", "cr":
		return true
	}
	return false
}

// dropWordStamps takes enhanced LRC's <mm:ss.xx> word stamps out of a line.
func dropWordStamps(s string) string {
	if !strings.Contains(s, "<") {
		return s
	}
	var b strings.Builder
	for {
		i := strings.IndexByte(s, '<')
		if i < 0 {
			b.WriteString(s)
			break
		}
		end := strings.IndexByte(s[i:], '>')
		if end < 0 {
			b.WriteString(s)
			break
		}
		if _, ok := lrcTime(s[i+1 : i+end]); ok {
			b.WriteString(s[:i])
		} else {
			b.WriteString(s[:i+end+1])
		}
		s = s[i+end+1:]
	}
	return strings.Join(strings.Fields(b.String()), " ")
}

// LyricsBeside reads the .lrc file beside an audio file (its name with .lrc, any case); nil when there's none.
func LyricsBeside(path string) *Lyrics {
	base := strings.TrimSuffix(path, filepath.Ext(path))
	for _, ext := range []string{".lrc", ".LRC", ".Lrc"} {
		data, err := fileio.ReadFile(base + ext)
		if err != nil || len(data) > 1<<20 {
			continue
		}
		l := ParseLRC(textOf(data))
		if !l.Found() {
			return nil
		}
		l.Source = "file"
		return &l
	}
	return nil
}

// textOf is a file's text: UTF-8 (or UTF-16 with its byte order mark), else Latin-1, as older .lrc files are.
func textOf(data []byte) string {
	if len(data) >= 2 && (data[0] == 0xff && data[1] == 0xfe || data[0] == 0xfe && data[1] == 0xff) {
		little := data[0] == 0xff
		var runes []rune
		for i := 2; i+1 < len(data); i += 2 {
			u := uint16(data[i])<<8 | uint16(data[i+1])
			if little {
				u = uint16(data[i+1])<<8 | uint16(data[i])
			}
			runes = append(runes, rune(u))
		}
		return string(runes) // surrogate pairs come out as U+FFFD: lyrics are rarely outside the BMP
	}
	if utf8.Valid(data) {
		return string(data)
	}
	runes := make([]rune, len(data))
	for i, b := range data {
		runes[i] = rune(b)
	}
	return string(runes)
}

// TagLyrics reads the lyrics in an audio file's tags (LYRICS, UNSYNCEDLYRICS, ID3's USLT); nil when it has none.
// Some taggers keep timed LRC there: those come back timed.
func TagLyrics(path string) *Lyrics {
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	out, err := exec.CommandContext(ctx, "ffprobe", "-v", "error", "-show_entries", "format_tags:stream_tags", "-of", "json", path).Output()
	if err != nil {
		return nil
	}
	var p struct {
		Format struct {
			Tags map[string]string `json:"tags"`
		} `json:"format"`
		Streams []struct {
			Tags map[string]string `json:"tags"`
		} `json:"streams"`
	}
	if json.Unmarshal(out, &p) != nil {
		return nil
	}
	maps := []map[string]string{p.Format.Tags}
	for _, s := range p.Streams {
		maps = append(maps, s.Tags)
	}
	for _, m := range maps {
		keys := make([]string, 0, len(m))
		for k := range m {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		for _, k := range keys {
			t := tagKey(k)
			if t != "lyrics" && t != "unsyncedlyrics" && t != "uslt" && !strings.HasPrefix(t, "lyrics") {
				continue
			}
			if l := ParseLRC(m[k]); l.Found() {
				l.Source = "tags"
				return &l
			}
		}
	}
	return nil
}
