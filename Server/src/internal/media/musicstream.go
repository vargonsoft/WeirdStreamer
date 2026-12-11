package media

import (
	"fmt"
	"math"
	"net/http"
	"regexp"
	"strconv"
	"strings"

	"github.com/weirdstreamer/server/internal/cdimage"
)

// cdTrackInput is ffmpeg's input for a CD image's track from start seconds in: its bytes of the .bin
// as raw samples in the disc's byte order (skip_initial_bytes and -t: exactly those bytes, measured).
func cdTrackInput(path string, start float64) ([]string, error) {
	d, t, err := loadCDTrack(path)
	if err != nil {
		return nil, err
	}
	big, err := d.BigEndian()
	if err != nil {
		return nil, err
	}
	format := "s16le"
	if big {
		format = "s16be"
	}
	offset, length := t.Bytes()
	skip := int64(math.Round(min(max(start, 0), t.Seconds())*cdimage.SampleRate)) * 4
	seconds := float64(length-skip) / cdimage.BytesPerSecond
	return []string{"-f", format, "-ar", fmt.Sprint(cdimage.SampleRate), "-ac", "2",
		"-skip_initial_bytes", fmt.Sprint(offset + skip), "-t", strconv.FormatFloat(seconds, 'f', 6, 64),
		"-i", d.Bin}, nil
}

// cdTrackFilters undo a track's pre-emphasis (the sheet's PRE_EMPHASIS or FLAGS PRE): without it the
// track sounds too bright.
func cdTrackFilters(path string) []string {
	if _, t, err := loadCDTrack(path); err == nil && t.PreEmphasis {
		return []string{"-af", "aemphasis=mode=reproduction:type=cd"}
	}
	return nil
}

// loadCDTrack reads a CD image's track's sheet.
func loadCDTrack(path string) (*cdimage.Disc, cdimage.Track, error) {
	sheet, n, ok := cdimage.SplitTrack(path)
	if !ok {
		return nil, cdimage.Track{}, fmt.Errorf("%s isn't a CD image's track", path)
	}
	d, err := cdimage.Load(sheet)
	if err != nil {
		return nil, cdimage.Track{}, err
	}
	t, ok := d.Track(n)
	if !ok {
		return nil, cdimage.Track{}, fmt.Errorf("the disc has no track %d", n)
	}
	return d, t, nil
}

// An audio file's stream (docs/MUSIC.md): the original as it is, or an audio-only transcode through
// the transcode cache:
//   - audiocodec=flac: FLAC (lossless; DSD becomes 24-bit at 88.2 kHz).
//   - audiocodec=aac, transcode=1 or bitrate=: AAC in fragmented MP4, at bitrate= ("256k", 64k to
//     320k; 256k by default), stereo. A fragment a second: a fragment per packet (frag_keyframe, as
//     video's) came out undecodable from WMA sources.
// start= seeks (seconds), exactly: audio has no keyframes to land on.

type musicStream struct {
	args        []string
	contentType string
	info        TranscodeInfo
}

var musicBitrate = regexp.MustCompile(`^(\d{2,3})k$`)

// musicTranscode is the transcode an audio file's request asks for, nil for the original.
// A CD image's track has no file of its own: it's always sent as FLAC unless AAC is asked for.
func musicTranscode(r *http.Request, filePath, startTime string, transcode bool) (*musicStream, error) {
	q := r.URL.Query()
	codec := q.Get("audiocodec")
	_, _, cd := cdimage.SplitTrack(filePath)
	if codec != "flac" && codec != "aac" && !transcode {
		if !cd {
			return nil, nil
		}
		codec = "flac"
	}
	var args []string
	start, _ := strconv.ParseFloat(startTime, 64)
	if cd {
		in, err := cdTrackInput(filePath, start)
		if err != nil {
			return nil, err
		}
		args = in
	} else {
		if start > 0 {
			args = append(args, "-ss", strconv.FormatFloat(start, 'f', 3, 64))
		}
		args = append(args, "-i", filePath)
	}
	args = append(args, "-map", "0:a:0", "-vn", "-sn", "-map_metadata", "-1")
	if cd {
		args = append(args, cdTrackFilters(filePath)...)
	}
	m := &musicStream{info: TranscodeInfo{Start: start, Video: "None"}}
	if codec == "flac" {
		if dsd := strings.HasPrefix(ProbedAudioCodec(filePath), "dsd_"); dsd {
			args = append(args, "-sample_fmt", "s32", "-ar", "88200")
		}
		m.args = append(args, "-c:a", "flac", "-f", "flac", "pipe:1")
		m.contentType = "audio/flac"
		m.info.Container, m.info.Audio, m.info.Reason = "FLAC", "FLAC", "The player asked for FLAC"
		if cd && q.Get("audiocodec") != "flac" {
			m.info.Reason = "A CD image's track is sent as FLAC"
		}
		return m, nil
	}
	bitrate := "256k"
	if b := musicBitrate.FindStringSubmatch(q.Get("bitrate")); b != nil {
		if n, _ := strconv.Atoi(b[1]); n >= 64 && n <= 320 {
			bitrate = b[0]
		}
	}
	m.args = append(args, "-c:a", "aac", "-b:a", bitrate, "-ac", "2",
		"-movflags", "empty_moov+default_base_moof", "-frag_duration", "1000000", "-f", "mp4", "pipe:1")
	m.contentType = "audio/mp4"
	m.info.Container, m.info.Audio, m.info.Bitrate = "Fragmented MP4", "AAC "+bitrate+" stereo", bitrate
	m.info.Reason = "The player asked for AAC " + bitrate
	return m, nil
}

// ProbedAudioCodec is the codec of a file's first audio stream ("" when it can't be read).
func ProbedAudioCodec(path string) string {
	c, err := ProbeCodecs(path)
	if err != nil || len(c.Audio) == 0 {
		return ""
	}
	return c.Audio[0].Codec
}
