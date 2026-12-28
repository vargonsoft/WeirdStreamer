package media

import (
	"cmp"
	"encoding/json"
	"fmt"
	"log"
	"math"
	"net/http"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
)

// Codecs describes a file's container and streams, for players that decide for themselves what
// they can play (the web UI asks its browser).
type Codecs struct {
	Container string  `json:"container"` // ffprobe's format name, such as "matroska,webm"
	Duration  float64 `json:"duration"`  // seconds
	// Bitrate is the whole file's, in bits a second (0 unknown): what playing the original takes of the connection.
	Bitrate   int64           `json:"bitrate,omitempty"`
	Video     *VideoCodec     `json:"video,omitempty"`
	Audio     []AudioCodec    `json:"audio"`
	Subtitles []SubtitleCodec `json:"subtitles"`
	// Fonts embedded in the file (Matroska attachments), which its ASS/SSA tracks may name: the
	// players' ASS renderers fetch them with GET /api/media/font.
	Fonts []FontAttachment `json:"fonts"`
	// The tracks to start with for the account's languages (PreferredTracks; -1: the file's default).
	// Only GET /api/media/codecs fills them in.
	PreferredAudio    int `json:"preferred_audio"`
	PreferredSubtitle int `json:"preferred_subtitle"`
}

// FontAttachment is a font embedded in a video: Index is its place among the file's attachments
// (the font= param), Name its file name there.
type FontAttachment struct {
	Index int    `json:"index"`
	Name  string `json:"name"`
}

type VideoCodec struct {
	Codec   string `json:"codec"` // ffprobe's codec name: h264, hevc, mpeg2video…
	Profile string `json:"profile,omitempty"`
	Level   int    `json:"level,omitempty"` // as ffprobe gives it: 51 for H.264 5.1, 153 for HEVC 5.1
	PixFmt  string `json:"pix_fmt,omitempty"`
	Width   int    `json:"width,omitempty"`
	Height  int    `json:"height,omitempty"`
	// ffprobe's color_transfer: smpte2084 (PQ) and arib-std-b67 (HLG) are HDR (HDR, tonemap.go).
	ColorTransfer  string `json:"color_transfer,omitempty"`
	ColorSpace     string `json:"color_space,omitempty"`     // the matrix: bt2020nc, bt709…
	ColorPrimaries string `json:"color_primaries,omitempty"` // bt2020, bt709…
	DolbyVision    int    `json:"dolby_vision,omitempty"`    // its profile (5, 7, 8…); 0 none
	// FrameRate is the video's frames per second when it's constant (ffprobe's r_frame_rate and
	// avg_frame_rate agree), else 0: the TV and phone players switch the display to it.
	FrameRate float64 `json:"frame_rate,omitempty"`
}

type AudioCodec struct {
	Index    int    `json:"index"` // among the file's audio tracks: the stream's audio= param
	Codec    string `json:"codec"` // aac, ac3, eac3, dts, truehd, opus…
	Channels int    `json:"channels"`
	Language string `json:"language,omitempty"`
	Title    string `json:"title,omitempty"`
	Default  bool   `json:"default"`
}

type SubtitleCodec struct {
	Index    int    `json:"index"` // among the file's subtitle tracks
	Codec    string `json:"codec"` // subrip, ass, mov_text, hdmv_pgs_subtitle, dvd_subtitle…
	Language string `json:"language,omitempty"`
	Title    string `json:"title,omitempty"`
	Default  bool   `json:"default"`
	Forced   bool   `json:"forced"`
	// Text tracks are sent to players as WebVTT (ServeSubtitles); picture ones (PGS, DVD, DVB)
	// can only be burned into a transcode.
	Text bool `json:"text"`
	// Subtitle files outside the video, listed after its own tracks: "file" (beside it) or
	// "opensubtitles" (downloaded). Always text.
	External        string `json:"external,omitempty"`
	HearingImpaired bool   `json:"hearing_impaired,omitempty"`
	// Key names the track whatever its place in the list: "stream:N" for the video's own, "file:…"
	// for a subtitle file. OffsetMs is its timing correction, for every player: positive shows the
	// lines later, negative earlier.
	Key      string `json:"key,omitempty"`
	OffsetMs int    `json:"offset_ms,omitempty"`
}

// IsTextSubtitle reports whether ffmpeg can turn a subtitle codec into WebVTT.
func IsTextSubtitle(codec string) bool {
	switch codec {
	case "subrip", "srt", "ass", "ssa", "webvtt", "mov_text", "text", "microdvd", "subviewer",
		"subviewer1", "sami", "realtext", "jacosub", "mpl2", "pjs", "vplayer", "stl":
		return true
	}
	return false
}

// IsAssSubtitle reports whether a subtitle codec is ASS/SSA, which players draw styled from the
// track's own script (format=ass) rather than its WebVTT lines.
func IsAssSubtitle(codec string) bool { return codec == "ass" || codec == "ssa" }

// isFont reports whether an attachment is a font, by its MIME type or else its file name.
func isFont(mimetype, name string) bool {
	m := strings.ToLower(mimetype)
	if strings.HasPrefix(m, "font/") || strings.Contains(m, "truetype") || strings.Contains(m, "opentype") ||
		strings.Contains(m, "font-sfnt") || strings.Contains(m, "x-font") {
		return true
	}
	switch strings.ToLower(filepath.Ext(name)) {
	case ".ttf", ".otf", ".ttc", ".otc", ".woff", ".woff2":
		return true
	}
	return false
}

// ProbeCodecs reads the codecs of a file's first video stream and of all its audio streams.
func ProbeCodecs(path string) (*Codecs, error) {
	out, err := exec.Command("ffprobe", "-v", "error",
		"-show_entries", "format=format_name,duration,bit_rate:stream=codec_type,codec_name,profile,level,pix_fmt,width,height,color_transfer,color_space,color_primaries,r_frame_rate,avg_frame_rate,channels:stream_tags=language,title,filename,mimetype:stream_disposition=default,forced,attached_pic:stream_side_data=dv_profile",
		"-of", "json", path).Output()
	if err != nil {
		return nil, err
	}
	var probe struct {
		Format struct {
			FormatName string `json:"format_name"`
			Duration   string `json:"duration"`
			BitRate    string `json:"bit_rate"`
		} `json:"format"`
		Streams []struct {
			CodecType string `json:"codec_type"`
			CodecName string `json:"codec_name"`
			Profile   string `json:"profile"`
			Level     int    `json:"level"`
			PixFmt    string `json:"pix_fmt"`
			Width     int    `json:"width"`
			Height    int    `json:"height"`
			Transfer  string `json:"color_transfer"`
			Matrix    string `json:"color_space"`
			Primaries string `json:"color_primaries"`
			Rate      string `json:"r_frame_rate"`
			AvgRate   string `json:"avg_frame_rate"`
			SideData  []struct {
				DVProfile int `json:"dv_profile"`
			} `json:"side_data_list"`
			Channels    int               `json:"channels"`
			Tags        map[string]string `json:"tags"`
			Disposition map[string]int    `json:"disposition"`
		} `json:"streams"`
	}
	if err := json.Unmarshal(out, &probe); err != nil {
		return nil, err
	}
	c := &Codecs{Container: probe.Format.FormatName, Audio: []AudioCodec{}, Subtitles: []SubtitleCodec{}, Fonts: []FontAttachment{}}
	attachments := 0
	c.Duration, _ = strconv.ParseFloat(probe.Format.Duration, 64)
	c.Bitrate, _ = strconv.ParseInt(probe.Format.BitRate, 10, 64)
	c.Duration = orPackets(path, c.Duration)
	for _, s := range probe.Streams {
		switch s.CodecType {
		case "video":
			if c.Video == nil && s.Disposition["attached_pic"] == 0 { // not cover art
				c.Video = &VideoCodec{Codec: s.CodecName, Profile: s.Profile, Level: max(s.Level, 0), PixFmt: s.PixFmt,
					Width: s.Width, Height: s.Height, ColorTransfer: s.Transfer, ColorSpace: s.Matrix, ColorPrimaries: s.Primaries,
					FrameRate: constantRate(s.Rate, s.AvgRate)}
				for _, d := range s.SideData {
					if d.DVProfile > 0 {
						c.Video.DolbyVision = d.DVProfile
					}
				}
			}
		case "audio":
			c.Audio = append(c.Audio, AudioCodec{Index: len(c.Audio), Codec: s.CodecName, Channels: s.Channels,
				Language: s.Tags["language"], Title: s.Tags["title"], Default: s.Disposition["default"] == 1})
		case "subtitle":
			c.Subtitles = append(c.Subtitles, SubtitleCodec{Index: len(c.Subtitles), Codec: s.CodecName,
				Language: s.Tags["language"], Title: s.Tags["title"], Default: s.Disposition["default"] == 1,
				Forced: s.Disposition["forced"] == 1, Text: IsTextSubtitle(s.CodecName)})
		case "attachment":
			if isFont(s.Tags["mimetype"], s.Tags["filename"]) {
				c.Fonts = append(c.Fonts, FontAttachment{Index: attachments, Name: filepath.Base(s.Tags["filename"])})
			}
			attachments++
		}
	}
	return c, nil
}

// constantRate is the frame rate ffprobe gives as r_frame_rate (the stream's base rate) and
// avg_frame_rate ("24000/1001"), when they agree within 0.1%; else 0. They differ for variable
// frame rates (the base rate is then a common multiple, as 120 or 1000) and for interlaced
// video, whose base rate counts fields.
func constantRate(base, avg string) float64 {
	b, a := ratio(base), ratio(avg)
	if b <= 0 || a <= 0 || math.Abs(b-a) > a/1000 {
		return 0
	}
	return math.Round(a*1000) / 1000
}

// ratio reads ffprobe's "num/den" (0 for "0/0" or anything else).
func ratio(s string) float64 {
	num, den, ok := strings.Cut(s, "/")
	n, err1 := strconv.ParseFloat(num, 64)
	d, err2 := strconv.ParseFloat(den, 64)
	if !ok || err1 != nil || err2 != nil || d == 0 {
		return 0
	}
	return n / d
}

// DefaultAudio is the audio track a player picks on its own: the first one marked default, or
// else the first one.
func (c *Codecs) DefaultAudio() int {
	for i, a := range c.Audio {
		if a.Default {
			return i
		}
	}
	return 0
}

// BrowserVideo reports whether browsers decode the video as it is: 8-bit 4:2:0 H.264.
func (c *Codecs) BrowserVideo() bool {
	return c.Video != nil && c.Video.Codec == "h264" &&
		(c.Video.PixFmt == "yuv420p" || c.Video.PixFmt == "yuvj420p")
}

// TrackOptions picks a file's tracks for a transcode: Audio is an index among its audio tracks
// (-1: the default one), Subtitle one among its subtitle tracks to burn in (-1: none). Stereo
// downmixes the audio (channels=2): for players whose decoder fails on surround AAC. AudioCodec
// (audiocodec=) is what a player that knows its output wants done with the audio: "copy" keeps
// it, "ac3", "eac3" and "aac" convert it to 5.1 (aac with channels=2: to stereo); "" is the
// stream's own default. SmallAudio is the bitrate of 5.1 in a stream for a slow connection ("": not one), and
// DialogueLevel the source's mark for converted Dolby audio (0: none; dialnorm.go).
type TrackOptions struct {
	Audio, Subtitle int
	Stereo          bool
	AudioCodec      string
	SmallAudio      string
	DialogueLevel   int
}

// StereoRequested reports whether a stream request asks for stereo audio (channels=2).
func StereoRequested(r *http.Request) bool { return r.URL.Query().Get("channels") == "2" }

// ParseTrackOptions reads the audio=, subtitle= and channels= params of a stream request.
func ParseTrackOptions(r *http.Request) TrackOptions {
	q := r.URL.Query()
	num := func(key string) int {
		if n, err := strconv.Atoi(q.Get(key)); err == nil && n >= 0 {
			return n
		}
		return -1
	}
	codec := q.Get("audiocodec")
	switch codec {
	case "copy", "ac3", "eac3", "aac":
	default:
		codec = ""
	}
	return TrackOptions{Audio: num("audio"), Subtitle: num("subtitle"), Stereo: StereoRequested(r), AudioCodec: codec,
		SmallAudio: smallAudio(q.Get("bitrate"))}
}

// smallAudio is the bitrate of 5.1 audio beside video of an absolute bitrate ("600k") too small for the usual one.
func smallAudio(video string) string {
	kilo, ok := strings.CutSuffix(strings.ToLower(video), "k")
	n, err := strconv.Atoi(kilo)
	switch {
	case !ok || err != nil || n <= 0 || n >= 2000:
		return ""
	case n >= 1000:
		return "256k"
	}
	return "192k"
}

// audioArgs are ffmpeg's audio arguments and what they do, for the Streams page. stereo is the
// stream's default when the player asks for nothing: a copied video's audio is always stereo.
func (t TrackOptions) audioArgs(stereo bool) ([]string, string) {
	switch t.AudioCodec {
	case "copy":
		return []string{"-c:a", "copy"}, "Copied"
	case "ac3", "eac3":
		rate := cmp.Or(t.SmallAudio, "640k")
		args := []string{"-c:a", t.AudioCodec, "-ac", "6", "-b:a", rate}
		if t.DialogueLevel != 0 {
			args = append(args, "-dialnorm", strconv.Itoa(t.DialogueLevel))
		}
		return args, strings.ToUpper(t.AudioCodec) + " " + strings.TrimSuffix(rate, "k") + " kb/s 5.1"
	case "aac":
		if !t.Stereo {
			rate := cmp.Or(t.SmallAudio, "384k")
			return []string{"-c:a", "aac", "-ac", "6", "-b:a", rate}, "AAC " + strings.TrimSuffix(rate, "k") + " kb/s 5.1"
		}
	}
	if stereo || t.Stereo {
		return []string{"-c:a", "aac", "-ac", "2", "-b:a", "192k"}, "AAC 192 kb/s stereo"
	}
	return []string{"-c:a", "aac", "-b:a", "192k"}, "AAC 192 kb/s"
}

// copiedAAC is what ffmpeg needs besides -c:a copy for AAC: from an MPEG-TS file each packet carries an ADTS header,
// which a fragmented MP4 can't take (ffmpeg stops at the first; AAC without one passes unchanged).
func (t TrackOptions) copiedAAC(c *Codecs) []string {
	if t.AudioCodec != "copy" || c == nil || len(c.Audio) == 0 || c.Audio[t.audioIndex(c)].Codec != "aac" {
		return nil
	}
	return []string{"-bsf:a", "aac_adtstoasc"}
}

// movFlags are the stream's MP4 flags. ffmpeg can only write the header of copied audio, AC-3 and
// E-AC-3 once it has seen their first packets, which delay_moov lets it do.
func (t TrackOptions) movFlags() string {
	switch t.AudioCodec {
	case "copy", "ac3", "eac3":
		return "frag_keyframe+empty_moov+delay_moov"
	}
	return "frag_keyframe+empty_moov"
}

// audioIndex is the audio track to play: the chosen one if the file has it, else the default.
func (t TrackOptions) audioIndex(c *Codecs) int {
	if t.Audio >= 0 && t.Audio < len(c.Audio) {
		return t.Audio
	}
	return c.DefaultAudio()
}

// mapArgs maps the first video stream (through the video filter vf, if any, then with the chosen
// subtitles burned in, scaled to it) and the chosen audio track. vf comes first so that the
// subtitles keep their colors (it may tone map) and are drawn at the video's final size.
func (t TrackOptions) mapArgs(filePath, vf string) []string {
	c, err := ProbeCodecs(filePath)
	if err != nil {
		c = &Codecs{}
	}
	var args []string
	if t.Subtitle >= 0 && t.Subtitle < len(c.Subtitles) {
		// Subtitle pictures are drawn for their own canvas (1080p on 4K discs): scaled to the video.
		video := "[0:v:0]"
		if vf != "" {
			video += vf + ","
		}
		graph := video + fmt.Sprintf("split[v][ref];[0:s:%d][ref]scale=rw:rh[s];[v][s]overlay", t.Subtitle)
		args = append(args, "-filter_complex", graph+"[vout]", "-map", "[vout]")
	} else {
		args = append(args, "-map", "0:v:0")
		if vf != "" {
			args = append(args, "-vf", vf)
		}
	}
	if len(c.Audio) > 0 {
		args = append(args, "-map", "0:a:"+strconv.Itoa(t.audioIndex(c)))
	}
	return args
}

// SeekPoint is where a stream that copies the video starts when asked to start at start (seconds,
// as given to ffmpeg's -ss): the keyframe ffmpeg's seek lands on, up to several seconds earlier,
// as the file's index (an MKV's cues) goes. ffmpeg itself finds it, seeking as the stream does
// (ffprobe's seek differs near keyframes), and prints that first frame's time.
func SeekPoint(filePath, start string) (float64, error) {
	out, err := exec.Command("ffmpeg", "-v", "error", "-noaccurate_seek", "-ss", start, "-i", filePath,
		"-map", "0:v:0", "-c", "copy", "-copyts", "-start_at_zero", "-frames:v", "1", "-f", "framecrc", "-").Output()
	if err != nil {
		return 0, err
	}
	return parseFrameTime(string(out))
}

// NextStart is where to ask a copied stream to start (as -ss, two decimals) so that it begins at
// the first keyframe at or after start, and where it then begins: for a short jump forward in a
// video with sparse keyframes, which the keyframe before start would undo. ffmpeg's seek lands on
// a keyframe only some way past it (it goes by decode times), so a few times after it are tried.
func NextStart(filePath string, start float64) (ask string, begins float64, err error) {
	key, err := nextKeyframe(filePath, start)
	if err != nil {
		return "", 0, err
	}
	for _, past := range []float64{0.01, 0.1, 0.25, 0.5, 1, 2} {
		ask = fmt.Sprintf("%.2f", key+past)
		if begins, err = SeekPoint(filePath, ask); err == nil && begins > key-0.05 {
			return ask, begins, nil
		}
	}
	return "", 0, fmt.Errorf("no seek lands on the keyframe at %v", key)
}

// nextKeyframe is the first video keyframe at or after start (seconds from the file's start, as
// ffmpeg's -ss counts), within a minute.
func nextKeyframe(filePath string, start float64) (float64, error) {
	out, err := exec.Command("ffprobe", "-v", "error", "-select_streams", "v:0",
		"-read_intervals", fmt.Sprintf("%.3f%%+60", start),
		"-show_entries", "packet=pts_time,dts_time,flags:format=start_time", "-of", "json", filePath).Output()
	if err != nil {
		return 0, err
	}
	return parseNextKeyframe(out, start)
}

func parseNextKeyframe(out []byte, start float64) (float64, error) {
	var probe struct {
		Packets []struct {
			Pts   string `json:"pts_time"`
			Dts   string `json:"dts_time"`
			Flags string `json:"flags"`
		} `json:"packets"`
		Format struct {
			StartTime string `json:"start_time"`
		} `json:"format"`
	}
	if err := json.Unmarshal(out, &probe); err != nil {
		return 0, err
	}
	offset, _ := strconv.ParseFloat(probe.Format.StartTime, 64)
	for _, p := range probe.Packets {
		if !strings.Contains(p.Flags, "K") {
			continue
		}
		t, err := strconv.ParseFloat(p.Pts, 64)
		if err != nil { // an AVI's packets have only a dts
			if t, err = strconv.ParseFloat(p.Dts, 64); err != nil {
				continue
			}
		}
		if t -= offset; t >= start {
			return t, nil
		}
	}
	return 0, fmt.Errorf("no keyframe within a minute after %v", start)
}

// noTimestamp is what framecrc prints for a packet without one (AV_NOPTS_VALUE): an AVI's
// packets have no pts, only a dts.
const noTimestamp = "-9223372036854775808"

// parseFrameTime reads the first frame's time from ffmpeg's framecrc output: a "#tb 0: 1/1000"
// time base line, then "stream, dts, pts, duration, size, crc" lines. The pts, or the dts when
// the packet has none (a keyframe's are the same).
func parseFrameTime(out string) (float64, error) {
	num, den := 0.0, 0.0
	for _, line := range strings.Split(out, "\n") {
		if strings.HasPrefix(line, "#tb 0:") {
			fmt.Sscanf(strings.TrimSpace(strings.TrimPrefix(line, "#tb 0:")), "%g/%g", &num, &den)
			continue
		}
		fields := strings.Split(line, ",")
		if strings.HasPrefix(line, "#") || len(fields) < 3 || den == 0 {
			continue
		}
		stamp := strings.TrimSpace(fields[2])
		if stamp == noTimestamp {
			stamp = strings.TrimSpace(fields[1])
		}
		if stamp == noTimestamp {
			return 0, fmt.Errorf("the first frame has no time")
		}
		pts, err := strconv.ParseFloat(stamp, 64)
		if err != nil {
			return 0, err
		}
		return pts * num / den, nil
	}
	return 0, fmt.Errorf("no frame in ffmpeg's output")
}

// transcodeAudioAndServe streams the file with its video copied and its default audio track
// encoded to AAC, for players that can decode the video but not the audio (browsers and E-AC-3,
// AC-3, DTS or TrueHD). Video that can't simply be copied gets a full transcode instead.
func (s *Streamer) transcodeAudioAndServe(w http.ResponseWriter, r *http.Request, filePath string, startTime string, tracks TrackOptions, sess *StreamSession) error {
	codecs, err := ProbeCodecs(filePath)
	if err != nil || !codecs.BrowserVideo() {
		return s.transcodeAndServe(w, r, filePath, startTime, "", "",
			"The player can't play the audio, and the video can't be copied unchanged", tracks, sess)
	}
	args := []string{}
	if startTime != "" {
		// The copied video starts at the keyframe the seek lands on (SeekPoint). Without
		// -noaccurate_seek the audio would start at startTime exactly, after seconds of silence.
		args = append(args, "-noaccurate_seek", "-ss", startTime)
	}
	args = append(args, "-i", filePath, "-map", "0:v:0")
	reason := "The player can't play the audio"
	if len(codecs.Audio) > 0 {
		n := tracks.audioIndex(codecs)
		args = append(args, "-map", "0:a:"+strconv.Itoa(n))
		reason = fmt.Sprintf("The player can't play %s audio", strings.ToUpper(codecs.Audio[n].Codec))
		if tracks.Audio >= 0 {
			reason = fmt.Sprintf("The player asked for audio track %d (%s)", n+1, codecs.Audio[n].Codec)
		}
	}
	audio, audioInfo := tracks.withDialogueLevel(filePath, codecs).audioArgs(true) // browsers play surround as stereo anyway
	args = append(args, "-c:v", "copy")
	args = append(args, audio...)
	args = append(args, tracks.copiedAAC(codecs)...)
	args = append(args,
		"-avoid_negative_ts", "make_zero",
		"-movflags", tracks.movFlags(),
		"-f", "mp4",
		"pipe:1",
	)
	log.Printf("Transcoding audio only for: %s\n", filePath)
	info := TranscodeInfo{Reason: reason, Args: args, Container: "Fragmented MP4",
		Video: "Copied (H.264)", Audio: audioInfo}
	info.Start, _ = strconv.ParseFloat(startTime, 64)
	sess.StartTranscode(info)
	return s.runTranscode(w, r, filePath, args, sess)
}

// SubtitleArgs are the ffmpeg arguments for ServeSubtitles: the cues from about start (where the
// seek lands) to start+duration (duration 0: to the end), at their times in the file. Subtitles
// are spread through the whole file, so a player asks for them a few minutes at a time rather
// than have all of it read at once.
func SubtitleArgs(filePath string, track int, start, duration float64) []string {
	args := []string{"-v", "error"}
	if start > 0 {
		args = append(args, "-ss", strconv.FormatFloat(start, 'f', 3, 64))
	}
	args = append(args, "-i", filePath, "-copyts", "-start_at_zero")
	if duration > 0 {
		args = append(args, "-to", strconv.FormatFloat(start+duration, 'f', 3, 64))
	}
	return append(args, "-map", "0:s:"+strconv.Itoa(track), "-c:s", "webvtt", "-f", "webvtt", "pipe:1")
}

// PictureSubtitleArgs are ffmpeg's arguments for a PGS track's pictures, as SubtitleArgs has its
// lines: a raw .sup stream for the players to decode and draw over the video.
func PictureSubtitleArgs(filePath string, track int, start, duration float64) []string {
	args := SubtitleArgs(filePath, track, start, duration)
	return append(args[:len(args)-5], "-c:s", "copy", "-f", "sup", "pipe:1")
}

// AssSubtitleArgs are ffmpeg's arguments for an ASS/SSA track as ASS (format=ass), as SubtitleArgs
// has its WebVTT lines: each window is a whole script, its header (styles) and the Dialogue lines
// from about start to start+duration, at their times in the file.
func AssSubtitleArgs(filePath string, track int, start, duration float64) []string {
	args := SubtitleArgs(filePath, track, start, duration)
	return append(args[:len(args)-5], "-c:s", "ass", "-f", "ass", "pipe:1")
}

// SubtitleFileArgs are SubtitleArgs for a subtitle file (beside the video, or downloaded), read in
// charset. A subtitle file can't seek: the cues before start are dropped as they're read instead.
func SubtitleFileArgs(filePath, charset string, start, duration float64) []string {
	args := []string{"-v", "error", "-sub_charenc", charset, "-i", filePath, "-copyts"}
	if start > 0 {
		args = append(args, "-ss", strconv.FormatFloat(start, 'f', 3, 64))
	}
	if duration > 0 {
		args = append(args, "-to", strconv.FormatFloat(start+duration, 'f', 3, 64))
	}
	return append(args, "-map", "0:s:0", "-c:s", "webvtt", "-f", "webvtt", "pipe:1")
}

// ServeSubtitles streams a text subtitle track as WebVTT (see SubtitleArgs), cue by cue as ffmpeg
// reads them.
func ServeSubtitles(w http.ResponseWriter, r *http.Request, filePath string, track int, start, duration float64) error {
	return serveSubtitleStream(w, r, SubtitleArgs(filePath, track, start, duration), "text/vtt; charset=utf-8")
}

// ServePictureSubtitles streams a PGS track as raw .sup data.
func ServePictureSubtitles(w http.ResponseWriter, r *http.Request, filePath string, track int, start, duration float64) error {
	return serveSubtitleStream(w, r, PictureSubtitleArgs(filePath, track, start, duration), "application/octet-stream")
}

// ServeAssSubtitles streams an ASS/SSA track as an ASS script (see AssSubtitleArgs).
func ServeAssSubtitles(w http.ResponseWriter, r *http.Request, filePath string, track int, start, duration float64) error {
	return serveSubtitleStream(w, r, AssSubtitleArgs(filePath, track, start, duration), "text/x-ssa; charset=utf-8")
}

// ReadFont reads a font embedded in a video (index among its attachments, as Codecs.Fonts gives
// it). ffmpeg writes it out and then complains that nothing else is written, so its exit status
// is ignored: no bytes means no such attachment.
func ReadFont(filePath string, index int) ([]byte, error) {
	out, _ := exec.Command("ffmpeg", "-v", "quiet", "-y", "-dump_attachment:t:"+strconv.Itoa(index), "pipe:1",
		"-i", filePath).Output()
	if len(out) == 0 {
		return nil, fmt.Errorf("no attachment %d", index)
	}
	return out, nil
}

// FontMimeType is the Content-Type for a font file, by its name.
func FontMimeType(name string) string {
	switch strings.ToLower(filepath.Ext(name)) {
	case ".otf":
		return "font/otf"
	case ".ttc", ".otc":
		return "font/collection"
	case ".woff":
		return "font/woff"
	case ".woff2":
		return "font/woff2"
	}
	return "font/ttf"
}

// ServeSubtitleFile streams a subtitle file as WebVTT, as ServeSubtitles does a video's track.
func ServeSubtitleFile(w http.ResponseWriter, r *http.Request, filePath, charset string, start, duration float64) error {
	return serveSubtitleStream(w, r, SubtitleFileArgs(filePath, charset, start, duration), "text/vtt; charset=utf-8")
}

func serveSubtitleStream(w http.ResponseWriter, r *http.Request, args []string, contentType string) error {
	cmd := exec.CommandContext(r.Context(), "ffmpeg", args...)
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return err
	}
	if err := cmd.Start(); err != nil {
		return err
	}
	w.Header().Set("Content-Type", contentType)
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusOK)
	flusher, _ := w.(http.Flusher)
	buf := make([]byte, 16*1024)
	for {
		n, err := stdout.Read(buf)
		if n > 0 {
			if _, werr := w.Write(buf[:n]); werr != nil {
				break
			}
			if flusher != nil {
				flusher.Flush()
			}
		}
		if err != nil {
			break
		}
	}
	cmd.Wait()
	return nil
}
