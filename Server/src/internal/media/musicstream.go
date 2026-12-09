package media

import (
	"net/http"
	"regexp"
	"strconv"
	"strings"
)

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
func musicTranscode(r *http.Request, filePath, startTime string, transcode bool) *musicStream {
	q := r.URL.Query()
	codec := q.Get("audiocodec")
	if codec != "flac" && codec != "aac" && !transcode {
		return nil
	}
	var args []string
	start, _ := strconv.ParseFloat(startTime, 64)
	if start > 0 {
		args = append(args, "-ss", strconv.FormatFloat(start, 'f', 3, 64))
	}
	args = append(args, "-i", filePath, "-map", "0:a:0", "-vn", "-sn", "-map_metadata", "-1")
	m := &musicStream{info: TranscodeInfo{Start: start, Video: "None"}}
	if codec == "flac" {
		if dsd := strings.HasPrefix(ProbedAudioCodec(filePath), "dsd_"); dsd {
			args = append(args, "-sample_fmt", "s32", "-ar", "88200")
		}
		m.args = append(args, "-c:a", "flac", "-f", "flac", "pipe:1")
		m.contentType = "audio/flac"
		m.info.Container, m.info.Audio, m.info.Reason = "FLAC", "FLAC", "The player asked for FLAC"
		return m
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
	return m
}

// ProbedAudioCodec is the codec of a file's first audio stream ("" when it can't be read).
func ProbedAudioCodec(path string) string {
	c, err := ProbeCodecs(path)
	if err != nil || len(c.Audio) == 0 {
		return ""
	}
	return c.Audio[0].Codec
}
