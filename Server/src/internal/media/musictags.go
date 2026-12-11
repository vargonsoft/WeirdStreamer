package media

import (
	"encoding/json"
	"fmt"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"

	"github.com/weirdstreamer/server/internal/models"
)

// ProbeAudio reads an audio file's tags and stream with ffprobe (docs/MUSIC.md): the scanner stores
// them in music_tracks.
func ProbeAudio(path string) (*models.MusicTrack, error) {
	out, err := exec.Command("ffprobe", "-v", "error", "-show_format", "-show_streams", "-of", "json", path).Output()
	if err != nil {
		return nil, fmt.Errorf("ffprobe: %w", err)
	}
	return parseAudioProbe(path, out)
}

type audioProbe struct {
	Format struct {
		Duration string            `json:"duration"`
		BitRate  string            `json:"bit_rate"`
		Tags     map[string]string `json:"tags"`
	} `json:"format"`
	Streams []struct {
		CodecType        string            `json:"codec_type"`
		CodecName        string            `json:"codec_name"`
		SampleRate       string            `json:"sample_rate"`
		Channels         int               `json:"channels"`
		BitsPerRawSample string            `json:"bits_per_raw_sample"`
		BitsPerSample    int               `json:"bits_per_sample"`
		SampleFmt        string            `json:"sample_fmt"`
		BitRate          string            `json:"bit_rate"`
		Duration         string            `json:"duration"`
		Tags             map[string]string `json:"tags"`
		Disposition      struct {
			AttachedPic int `json:"attached_pic"`
		} `json:"disposition"`
	} `json:"streams"`
}

// parseAudioProbe turns ffprobe's JSON into a track. Tags are matched by name without case, spaces,
// underscores or hyphens, so Vorbis comments (MUSICBRAINZ_ALBUMID), ID3 frames as ffprobe names them
// (TXXX "MusicBrainz Album Id", album_artist, TSRC) and MP4's freeform atoms all read the same.
// Ogg and Opus keep their tags on the stream: those count too, the container's first.
func parseAudioProbe(path string, out []byte) (*models.MusicTrack, error) {
	var p audioProbe
	if err := json.Unmarshal(out, &p); err != nil {
		return nil, err
	}
	tags := map[string]string{}
	add := func(m map[string]string) {
		for k, v := range m {
			k = tagKey(k)
			if _, ok := tags[k]; !ok && strings.TrimSpace(v) != "" {
				tags[k] = strings.TrimSpace(v)
			}
		}
	}
	add(p.Format.Tags)
	t := &models.MusicTrack{Path: path}
	audio := -1
	for i, s := range p.Streams {
		if s.Disposition.AttachedPic == 1 || (s.CodecType == "video" && audio >= 0) {
			t.HasArt = t.HasArt || s.Disposition.AttachedPic == 1
			continue
		}
		if s.CodecType == "audio" && audio < 0 {
			audio = i
			add(s.Tags)
		}
	}
	if audio < 0 {
		return nil, fmt.Errorf("no audio stream")
	}
	s := p.Streams[audio]
	t.Codec = s.CodecName
	t.SampleRate, _ = strconv.Atoi(s.SampleRate)
	t.Channels = s.Channels
	if lossless(s.CodecName) {
		if b, _ := strconv.Atoi(s.BitsPerRawSample); b > 0 {
			t.Bits = b
		} else if s.BitsPerSample > 0 {
			t.Bits = s.BitsPerSample
		} else if strings.HasPrefix(s.SampleFmt, "s16") {
			t.Bits = 16
		} else if strings.HasPrefix(s.SampleFmt, "s32") {
			t.Bits = 24 // FLAC and ALAC decode 24-bit audio as 32-bit samples
		}
	}
	t.Bitrate, _ = strconv.Atoi(s.BitRate)
	if t.Bitrate == 0 {
		t.Bitrate, _ = strconv.Atoi(p.Format.BitRate)
	}
	t.Duration, _ = strconv.ParseFloat(p.Format.Duration, 64)
	if t.Duration == 0 {
		t.Duration, _ = strconv.ParseFloat(s.Duration, 64)
	}

	first := func(keys ...string) string {
		for _, k := range keys {
			if v := tags[k]; v != "" && !placeholderTag(v) {
				return v
			}
		}
		return ""
	}
	t.Title = first("title")
	t.Artist = first("artist", "artists")
	t.Album = first("album", "wm/albumtitle")
	t.AlbumArtist = first("albumartist", "albumartists", "band", "wm/albumartist")
	t.Track, t.TrackTotal = numberOf(first("track", "tracknumber", "wm/tracknumber", "wm/track"))
	if n := atoi(first("tracktotal", "totaltracks")); n > 0 {
		t.TrackTotal = n
	}
	t.Disc, t.DiscTotal = numberOf(first("disc", "discnumber", "tpos", "wm/partofset"))
	if n := atoi(first("disctotal", "totaldiscs")); n > 0 {
		t.DiscTotal = n
	}
	t.Date = tagDate(first("date", "year", "wm/year", "originalyear", "tyer"))
	t.OriginalDate = tagDate(first("originaldate", "originalyear", "tdor", "wm/originalreleaseyear"))
	t.Genre = first("genre", "wm/genre")
	t.Composer = first("composer", "wm/composer")
	switch strings.ToLower(first("compilation", "tcmp", "cpil", "itunescompilation")) {
	case "1", "true", "yes":
		t.Compilation = true
	}
	t.MBAlbumID = first("musicbrainzalbumid", "wm/musicbrainzalbumid")
	t.MBTrackID = first("musicbrainztrackid", "musicbrainzrecordingid", "wm/musicbrainztrackid")
	t.MBReleaseTrackID = first("musicbrainzreleasetrackid")
	t.MBReleaseGroupID = first("musicbrainzreleasegroupid", "wm/musicbrainzreleasegroupid")
	t.MBArtistID = firstID(first("musicbrainzartistid", "wm/musicbrainzartistid"))
	t.MBAlbumArtistID = firstID(first("musicbrainzalbumartistid", "wm/musicbrainzalbumartistid"))
	t.ISRC = first("isrc", "tsrc")
	t.Barcode = first("barcode", "upc", "ean", "catalog")
	t.TrackGain = gainOf(first("replaygaintrackgain"))
	t.AlbumGain = gainOf(first("replaygainalbumgain"))
	for k := range tags {
		if k == "lyrics" || k == "unsyncedlyrics" || k == "uslt" || strings.HasPrefix(k, "lyrics") {
			t.HasLyrics = true
		}
	}
	fillFromName(t)
	return t, nil
}

// tagDate keeps a tagged date's date: "2009-08-12T07:00:00Z" (iTunes) is 2009-08-12.
func tagDate(s string) string {
	if len(s) > 10 && s[4] == '-' && s[7] == '-' {
		return s[:10]
	}
	return s
}

// fillFromName fills what the tags leave out from the file's name and its folder's, as untagged rips
// are named: "05 - Title", "05. Title", "Artist - Album - 05 - Title", "Artist-05-Title",
// "Artist - Title". Only what's missing: tags always win.
func fillFromName(t *models.MusicTrack) {
	name := strings.TrimSuffix(filepath.Base(t.Path), filepath.Ext(t.Path))
	parts := splitName(name)
	// The track number: the last part that's only a number (not the first of several, a year, say,
	// unless it's all there is before the title)
	num, at := 0, -1
	for i, p := range parts {
		if n := atoi(p); n > 0 && n < 200 && len(p) <= 3 && strings.Trim(p, "0123456789") == "" && i < len(parts)-1 {
			num, at = n, i
		}
	}
	if at < 0 && len(parts) > 0 {
		// "05 Title", "05. Title": a number leading the only part
		if m := leadingNumber.FindStringSubmatch(parts[0]); m != nil && len(parts) == 1 {
			num, parts = atoi(m[1]), []string{m[2]}
			at = -1
		}
	}
	if t.Track == 0 {
		t.Track = num
	}
	title := parts[len(parts)-1]
	if at >= 0 {
		title = strings.Join(parts[at+1:], " - ")
	}
	before := parts[:max(at, 0)]
	if at < 0 && len(parts) > 1 {
		before = parts[:len(parts)-1]
	}
	// "Album-05-Artist-Title" (a compilation's): the album's name before the number, the artist after it
	folder := albumFolderName(filepath.Dir(t.Path))
	if at == 1 && len(parts) >= 4 && strings.EqualFold(parts[0], folder) {
		artist := parts[2]
		title = strings.Join(parts[3:], " - ")
		before = []string{artist, parts[0]}
		// A title tag holding the artist too: "The Buggles-Video Killed the Radio Star"
		if t.Artist == "" {
			for _, sep := range []string{" - ", "-"} {
				if rest, ok := strings.CutPrefix(t.Title, artist+sep); ok && rest != "" {
					t.Title = strings.TrimSpace(rest)
					break
				}
			}
		}
	}
	if t.Title == "" {
		t.Title = strings.TrimSpace(title)
	}
	if t.Artist == "" && len(before) > 0 {
		t.Artist = before[0]
	}
	if t.Album == "" && len(before) > 1 {
		t.Album = before[1]
	}
	if t.Album == "" {
		t.Album = folder
	}
}

var leadingNumber = regexp.MustCompile(`^(\d{1,3})[.)]?\s+(.+)$`)

// splitName splits a file name at " - " (or "-" between words with no spaces, "Artist-05-Title").
func splitName(name string) []string {
	var parts []string
	if strings.Contains(name, " - ") {
		parts = strings.Split(name, " - ")
	} else if strings.Count(name, "-") >= 2 {
		parts = strings.Split(name, "-")
	} else {
		parts = []string{name}
	}
	out := parts[:0]
	for _, p := range parts {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	if len(out) == 0 {
		return []string{name}
	}
	return out
}

// albumFolderName is the album a folder stands for: its name, or its parent's for a disc folder
// ("CD1", "Disc 2").
func albumFolderName(dir string) string {
	if discFolder.MatchString(filepath.Base(dir)) {
		dir = filepath.Dir(dir)
	}
	return filepath.Base(dir)
}

// discFolder matches a disc's folder inside an album's: "CD1", "CD 2", "Disc 1", "Disk2".
var discFolder = regexp.MustCompile(`(?i)^(cd|dis[ck])\s*\d+$`)

// placeholderTag: a value tagging tools leave in an empty field ("artist", "Unknown Album", "Track 01"),
// read as no tag so the file's name and folder fill it instead.
func placeholderTag(v string) bool {
	v = strings.ToLower(strings.TrimSpace(v))
	switch v {
	case "artist", "album", "title", "genre", "unknown", "unknown artist", "unknown album", "unknown title",
		"unknown genre", "<unknown>", "[unknown]", "untitled", "none", "n/a", "-":
		return true
	}
	if rest, ok := strings.CutPrefix(v, "track"); ok {
		rest = strings.TrimSpace(rest)
		return rest != "" && strings.Trim(rest, "0123456789") == ""
	}
	return false
}

// CleanTags reads a stored track's placeholder tags as missing, filling them from its file's name
// (tracks stored before placeholders were known).
// A CD image's tracks have no tags: their names are the scanner's (CDTracks), kept.
func CleanTags(t *models.MusicTrack) {
	if t.Codec == CDCodec {
		return
	}
	if clearPlaceholders(t) {
		fillFromName(t)
	}
}

// clearPlaceholders empties a track's placeholder tags, saying whether it found any.
func clearPlaceholders(t *models.MusicTrack) bool {
	cleared := false
	for _, f := range []*string{&t.Title, &t.Artist, &t.Album, &t.AlbumArtist, &t.Genre} {
		if *f != "" && placeholderTag(*f) {
			*f, cleared = "", true
		}
	}
	return cleared
}

// tagKey is a tag's name for matching: lower case, without spaces, underscores and hyphens.
func tagKey(k string) string {
	return strings.Map(func(r rune) rune {
		switch r {
		case ' ', '_', '-':
			return -1
		}
		return r
	}, strings.ToLower(k))
}

// numberOf reads "3", "3/12" or "03 of 12" as a number and its total.
func numberOf(s string) (n, total int) {
	s = strings.TrimSpace(s)
	if i := strings.IndexAny(s, "/"); i >= 0 {
		return atoi(s[:i]), atoi(s[i+1:])
	}
	return atoi(s), 0
}

func atoi(s string) int {
	s = strings.TrimSpace(s)
	end := 0
	for end < len(s) && s[end] >= '0' && s[end] <= '9' {
		end++
	}
	n, _ := strconv.Atoi(s[:end])
	return n
}

// firstID is the first of several MusicBrainz IDs (a credit of several artists: "id1;id2" or "id1/id2").
func firstID(s string) string {
	if i := strings.IndexAny(s, ";/ "); i >= 0 {
		return s[:i]
	}
	return s
}

// gainOf reads a ReplayGain tag ("-6.54 dB").
func gainOf(s string) *float64 {
	s = strings.TrimSpace(strings.TrimSuffix(strings.TrimSpace(s), "dB"))
	if s == "" {
		return nil
	}
	g, err := strconv.ParseFloat(s, 64)
	if err != nil {
		return nil
	}
	return &g
}

// lossless says whether a codec keeps every sample (its bit depth is worth showing).
func lossless(codec string) bool {
	return codec == "flac" || codec == "alac" || codec == CDCodec || codec == "ape" || codec == "wavpack" || codec == "tta" ||
		strings.HasPrefix(codec, "pcm_") || strings.HasPrefix(codec, "dsd_") || codec == "mlp" || codec == "truehd"
}

// AudioFormat is a track's format line: "FLAC · 24/96 · 2.0", "AAC · 256k", "MP3 · 320k · 1.0".
func AudioFormat(t *models.MusicTrack) string {
	name := codecLabel(t.Codec)
	parts := []string{name}
	if lossless(t.Codec) && !strings.HasPrefix(t.Codec, "dsd_") {
		if t.Bits > 0 && t.SampleRate > 0 {
			parts = append(parts, fmt.Sprintf("%d/%s", t.Bits, khz(t.SampleRate)))
		}
	} else if strings.HasPrefix(t.Codec, "dsd_") {
		if t.SampleRate > 0 {
			parts = append(parts, fmt.Sprintf("DSD%d", t.SampleRate*8/44100))
		}
	} else if t.Bitrate > 0 {
		parts = append(parts, fmt.Sprintf("%dk", (t.Bitrate+500)/1000))
	}
	if t.Channels > 0 && t.Channels != 2 {
		parts = append(parts, channelLabel(t.Channels))
	}
	return strings.Join(parts, " · ")
}

// khz is a sample rate in kHz as people write it: 44.1, 48, 96, 192.
func khz(rate int) string {
	if rate%1000 == 0 {
		return strconv.Itoa(rate / 1000)
	}
	return strconv.FormatFloat(float64(rate)/1000, 'f', 1, 64)
}

func channelLabel(n int) string {
	switch n {
	case 1:
		return "1.0"
	case 6:
		return "5.1"
	case 8:
		return "7.1"
	}
	return fmt.Sprintf("%dch", n)
}

func codecLabel(codec string) string {
	switch {
	case codec == "flac":
		return "FLAC"
	case codec == "alac":
		return "ALAC"
	case codec == CDCodec:
		return "CD"
	case codec == "mp3":
		return "MP3"
	case codec == "aac":
		return "AAC"
	case codec == "opus":
		return "Opus"
	case codec == "vorbis":
		return "Vorbis"
	case codec == "ape":
		return "APE"
	case codec == "wavpack":
		return "WavPack"
	case strings.HasPrefix(codec, "wma"):
		return "WMA"
	case strings.HasPrefix(codec, "pcm_"):
		return "PCM"
	case strings.HasPrefix(codec, "dsd_"):
		return "DSD"
	case codec == "":
		return "Audio"
	}
	return strings.ToUpper(codec)
}
