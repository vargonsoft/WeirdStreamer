package media

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"math/bits"
	"regexp"
	"strconv"
	"strings"
)

// Intros and credits, for the players' Skip buttons, found three ways: chapters named for them,
// a season's shared audio (Chromaprint fingerprints of each episode's opening and ending,
// compared episode to episode, as Jellyfin's Intro Skipper does), and, for credits, the picture
// going dark near the end (ffmpeg's blackdetect, for rolling credits on black).

// Segment is a span of a video, in seconds.
type Segment struct {
	Start float64 `json:"start"`
	End   float64 `json:"end"`
}

// Length is the segment's duration.
func (s Segment) Length() float64 { return s.End - s.Start }

var (
	introChapter   = regexp.MustCompile(`(?i)^\s*(intro|introduction|opening( credits| titles| theme)?|op|title sequence|theme song)\s*$`)
	creditsChapter = regexp.MustCompile(`(?i)^\s*(credits|end credits|closing credits|ending( credits| theme)?|ed|outro|end titles)\s*$`)
)

// ChapterSegments returns a file's chapters named like an intro or credits (nil for none), and the credits'
// later stretches.
func ChapterSegments(ctx context.Context, path string) (intro, credits *Segment, more []Segment, err error) {
	out, err := backgroundCommand(ctx, "ffprobe", "-v", "error", "-print_format", "json", "-show_chapters", Playable(path)).Output()
	if err != nil {
		return nil, nil, nil, err
	}
	var probe struct {
		Chapters []struct {
			Start string            `json:"start_time"`
			End   string            `json:"end_time"`
			Tags  map[string]string `json:"tags"`
		} `json:"chapters"`
	}
	if err := json.Unmarshal(out, &probe); err != nil {
		return nil, nil, nil, err
	}
	var chapters []chapter
	for _, c := range probe.Chapters {
		start, err1 := strconv.ParseFloat(c.Start, 64)
		end, err2 := strconv.ParseFloat(c.End, 64)
		if err1 != nil || err2 != nil || end <= start {
			continue
		}
		chapters = append(chapters, chapter{start, end, c.Tags["title"]})
	}
	intro, credits, more = chapterSegments(chapters)
	return intro, credits, more, nil
}

type chapter struct {
	start, end float64
	title      string
}

// chapterSegments picks the intro and credits from chapters in order.
//   - Credits are stretches of chapters: a credits chapter, and the chapters after it that are part of the credits
//     (more credits, or a title card: a film's "Title Sequence" at the end of its opening-style end credits), up to
//     the next scene. The first is the credits; later ones (after a mid-credits scene) are more.
//   - An intro is an intro chapter before the credits, in the first half: a title card among the credits isn't
//     one (Thunderbolts*' "Title Sequence", 9 s after its first credits, showed Skip Intro there).
func chapterSegments(chapters []chapter) (intro, credits *Segment, more []Segment) {
	if len(chapters) == 0 {
		return nil, nil, nil
	}
	half := chapters[len(chapters)-1].end / 2
	var stretches []Segment
	for i := 0; i < len(chapters); i++ {
		c := chapters[i]
		if creditsChapter.MatchString(c.title) {
			seg := Segment{Start: c.start, End: c.end}
			for i+1 < len(chapters) {
				next := chapters[i+1]
				if next.start-seg.End > 1 || !creditsChapter.MatchString(next.title) && !introChapter.MatchString(next.title) {
					break
				}
				seg.End = next.end
				i++
			}
			stretches = append(stretches, seg)
			continue
		}
		if intro == nil && len(stretches) == 0 && c.start < half && introChapter.MatchString(c.title) {
			intro = &Segment{Start: c.start, End: c.end}
		}
	}
	if len(stretches) == 0 {
		return intro, nil, nil
	}
	return intro, &stretches[0], stretches[1:]
}

// fingerprintStep is how much audio each Chromaprint point stands for, at its default settings.
const fingerprintStep = 0.1238

// Fingerprint returns the Chromaprint points of a file's first audio track over [start, start+length).
func Fingerprint(ctx context.Context, path string, start, length float64) ([]uint32, error) {
	cmd := backgroundCommand(ctx, "ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin",
		"-ss", fmt.Sprintf("%.3f", start), "-t", fmt.Sprintf("%.3f", length), "-i", Playable(path),
		"-map", "0:a:0", "-ac", "1", "-f", "chromaprint", "-fp_format", "raw", "-")
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	out, err := cmd.Output()
	if err != nil {
		return nil, fmt.Errorf("fingerprint %s: %w (%s)", path, err, strings.TrimSpace(stderr.String()))
	}
	points := make([]uint32, len(out)/4)
	for i := range points {
		points[i] = binary.LittleEndian.Uint32(out[i*4:])
	}
	return points, nil
}

// Matching: two points match when at most this many of their 32 bits differ, and a run of
// matches may skip over this many unmatched points (a sound effect over the theme, say).
const (
	maxBitDiff  = 6
	maxGapPoint = 28 // about 3.5 seconds
)

// commonRun finds the longest stretch two fingerprints share, at any alignment: the matching
// points' indices in a and in b, as half-open ranges, and ok when it's at least minPoints long.
// Every alignment is tried (the same audio a fraction of a point apart rarely gives equal points,
// so exact matches can't pick them): a few million comparisons for ten minutes of each.
func commonRun(a, b []uint32, minPoints int) (aStart, aEnd, bStart, bEnd int, ok bool) {
	best := 0
	for shift := -(len(a) - minPoints); shift <= len(b)-minPoints; shift++ {
		// Over the overlap of a[i] and b[i+shift], the longest run of matches with short gaps.
		from := max(0, -shift)
		to := min(len(a), len(b)-shift)
		if to-from <= best {
			continue
		}
		runStart, lastMatch := -1, -1
		for i := from; i < to; i++ {
			if bits.OnesCount32(a[i]^b[i+shift]) > maxBitDiff {
				continue
			}
			if runStart < 0 || i-lastMatch > maxGapPoint {
				runStart = i
			}
			lastMatch = i
			if n := lastMatch + 1 - runStart; n > best {
				best = n
				aStart, aEnd = runStart, lastMatch+1
				bStart, bEnd = runStart+shift, lastMatch+1+shift
			}
		}
	}
	return aStart, aEnd, bStart, bEnd, best >= minPoints
}

// SharedSegment compares the same stretch of two episodes (fingerprints taken from fromA and
// fromB seconds into each) and returns the audio they share, in each file's own time, when it
// lasts between minLen and maxLen seconds.
func SharedSegment(a, b []uint32, fromA, fromB, minLen, maxLen float64) (inA, inB *Segment) {
	as, ae, bs, be, ok := commonRun(a, b, int(minLen/fingerprintStep))
	if !ok {
		return nil, nil
	}
	length := float64(ae-as) * fingerprintStep
	if length > maxLen {
		return nil, nil
	}
	return &Segment{Start: fromA + float64(as)*fingerprintStep, End: fromA + float64(ae)*fingerprintStep},
		&Segment{Start: fromB + float64(bs)*fingerprintStep, End: fromB + float64(be)*fingerprintStep}
}

var (
	blackLine = regexp.MustCompile(`black_start:([\d.]+) black_end:([\d.]+)`)
	frameTime = regexp.MustCompile(`pts_time:([\d.]+)`)
	frameLuma = regexp.MustCompile(`lavfi\.signalstats\.YAVG=([\d.]+)`)
)

// Credits on black: stretches at least this long, joined across gaps (a title card, a logo) of
// up to blackGap seconds, and reaching to within blackEnd seconds of the end. A stretch shorter
// than blackLead seconds (a scene fading out) doesn't start them, only joins them.
const (
	blackMinCredits = 12.0
	blackGap        = 12.0
	blackEnd        = 30.0
	blackLead       = 4.0
)

// Credits often go on over a dim picture after their first stretch on black (X2: 2 minutes on black,
// then 6½ over a dark background): from credits on black reaching the end, they're followed back
// through dim frames (an average brightness under dimLuma of the range; a film's picture is well
// above it) to an earlier stretch on black at least blackMinCredits long, as long as no more than
// dimBreak seconds in a row aren't dim (a logo, a lit title card). A dark last scene doesn't join
// them: it has no long stretch on black before it.
const (
	dimLuma  = 0.18
	dimBreak = 3.0
)

// BlackCredits looks for credits on black in the last `span` seconds of a file: the start of the
// stretch, reaching to near the end, where the picture is mostly black: at least 80% (a crawl of
// white text on black is 85-90%, a title card on black more). Two frames a second are looked at: a still black screen has few keyframes, so
// keyframes alone miss most of it. Each frame's average brightness is read too, for credits that go
// on over a dim picture.
func BlackCredits(ctx context.Context, path string, duration, span float64) (*Segment, error) {
	from := max(0, duration-span)
	src := Playable(path)
	args := append([]string{"-hide_banner", "-nostdin", "-skip_frame", "noref"}, inputFilters(src, "")...)
	args = append(args, "-ss", fmt.Sprintf("%.3f", from), "-i", src, "-an", "-sn", "-map", "0:v:0",
		"-vf", "fps=2,scale=320:-2,format=yuv420p,signalstats,metadata=print:key=lavfi.signalstats.YAVG,"+
			"blackdetect=d=0:pic_th=0.80:pix_th=0.03", "-f", "null", "-")
	cmd := backgroundCommand(ctx, "ffmpeg", args...)
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil {
		return nil, fmt.Errorf("blackdetect %s: %w", path, err)
	}
	return blackCredits(stderr.String(), from, duration), nil
}

// blackCredits reads blackdetect's and the frames' brightness output (times from `from` seconds into
// the file).
func blackCredits(output string, from, duration float64) *Segment {
	type stretch struct{ start, end float64 }
	var spans []stretch
	for _, m := range blackLine.FindAllStringSubmatch(output, -1) {
		s, _ := strconv.ParseFloat(m[1], 64)
		e, _ := strconv.ParseFloat(m[2], 64)
		s, e = from+s, from+e
		if n := len(spans); n > 0 && s-spans[n-1].end <= blackGap && spans[n-1].end-spans[n-1].start >= blackLead {
			spans[n-1].end = e
		} else {
			spans = append(spans, stretch{s, e})
		}
	}
	frames := frameBrightness(output, from)
	for i, s := range spans {
		if s.end-s.start < blackMinCredits || duration-s.end > blackEnd {
			continue
		}
		start := s.start
		for j := i - 1; j >= 0; j-- {
			p := spans[j]
			if p.end-p.start < blackMinCredits {
				continue // dim frames between are checked with the next long one
			}
			if !allDim(frames, p.end, start) {
				break
			}
			start = p.start
		}
		return &Segment{Start: start, End: duration}
	}
	return nil
}

// frame is a frame's time in the file and its average brightness (0 black, 1 white).
type frame struct{ at, luma float64 }

// frameBrightness reads the frames' times and signalstats' YAVG (8-bit limited range) from the output.
func frameBrightness(output string, from float64) []frame {
	var frames []frame
	at := -1.0
	for _, line := range strings.Split(output, "\n") {
		if m := frameTime.FindStringSubmatch(line); m != nil {
			at, _ = strconv.ParseFloat(m[1], 64)
		} else if m := frameLuma.FindStringSubmatch(line); m != nil && at >= 0 {
			y, _ := strconv.ParseFloat(m[1], 64)
			frames = append(frames, frame{from + at, max(0, (y-16)/219)})
			at = -1
		}
	}
	return frames
}

// allDim reports whether the frames from `from` to `to` are dim: none brighter than dimLuma for
// more than dimBreak seconds in a row. Without frames there (an ffmpeg that didn't print them) a gap
// of a second or more isn't.
func allDim(frames []frame, from, to float64) bool {
	seen, brightFrom := false, -1.0
	for _, f := range frames {
		if f.at < from || f.at >= to {
			continue
		}
		seen = true
		if f.luma <= dimLuma {
			brightFrom = -1
			continue
		}
		if brightFrom < 0 {
			brightFrom = f.at
		}
		if f.at-brightFrom >= dimBreak {
			return false
		}
	}
	return seen || to-from < 1
}
