package media

import (
	"fmt"
	"math"
	"math/rand"
	"strings"
	"testing"

	"github.com/weirdstreamer/server/internal/database"
)

func randomPoints(r *rand.Rand, n int) []uint32 {
	out := make([]uint32, n)
	for i := range out {
		out[i] = r.Uint32()
	}
	return out
}

// noisy flips a few bits of each point, as a re-encode of the same audio would.
func noisy(r *rand.Rand, points []uint32) []uint32 {
	out := make([]uint32, len(points))
	for i, p := range points {
		for k := 0; k < r.Intn(4); k++ {
			p ^= 1 << r.Intn(32)
		}
		out[i] = p
	}
	return out
}

func TestSharedSegmentFindsTheCommonTheme(t *testing.T) {
	r := rand.New(rand.NewSource(1))
	theme := randomPoints(r, 300) // about 37 seconds
	// Episode A: the theme 100 points in; episode B: 250 points in, slightly different audio.
	a := append(append(randomPoints(r, 100), theme...), randomPoints(r, 400)...)
	b := append(append(randomPoints(r, 250), noisy(r, theme)...), randomPoints(r, 300)...)

	inA, inB := SharedSegment(a, b, 0, 10, 15, 150)
	if inA == nil || inB == nil {
		t.Fatal("no shared segment found")
	}
	near := func(got, want float64) bool { return math.Abs(got-want) < 1.0 }
	if !near(inA.Start, 100*fingerprintStep) || !near(inA.End, 400*fingerprintStep) {
		t.Errorf("in A: %.1f–%.1f, want %.1f–%.1f", inA.Start, inA.End, 100*fingerprintStep, 400*fingerprintStep)
	}
	if !near(inB.Start, 10+250*fingerprintStep) || !near(inB.End, 10+550*fingerprintStep) {
		t.Errorf("in B: %.1f–%.1f, want %.1f–%.1f", inB.Start, inB.End, 10+250*fingerprintStep, 10+550*fingerprintStep)
	}
}

func TestSharedSegmentNeedsEnough(t *testing.T) {
	r := rand.New(rand.NewSource(2))
	theme := randomPoints(r, 60) // about 7 seconds: too short for an intro
	a := append(append(randomPoints(r, 100), theme...), randomPoints(r, 100)...)
	b := append(append(randomPoints(r, 50), theme...), randomPoints(r, 100)...)
	if inA, _ := SharedSegment(a, b, 0, 0, 15, 150); inA != nil {
		t.Errorf("found %v in unrelated audio", inA)
	}
	if inA, _ := SharedSegment(randomPoints(r, 500), randomPoints(r, 500), 0, 0, 15, 150); inA != nil {
		t.Errorf("found %v in random audio", inA)
	}
}

func TestChapterNames(t *testing.T) {
	for _, s := range []string{"Intro", "Opening", "OP", "Opening Credits", "title sequence"} {
		if !introChapter.MatchString(s) {
			t.Errorf("%q should be an intro", s)
		}
	}
	for _, s := range []string{"Credits", "End Credits", "ED", "Ending", "Outro"} {
		if !creditsChapter.MatchString(s) {
			t.Errorf("%q should be credits", s)
		}
	}
	for _, s := range []string{"Chapter 1", "The Opening Night", "Credits Roll Over The City Skyline At Dusk"} {
		if introChapter.MatchString(s) || creditsChapter.MatchString(s) {
			t.Errorf("%q should be neither", s)
		}
	}
}

// Suits S07E02's ending: about 16 seconds of credits on black, a company card, black to the end.
func TestBlackCreditsShortRun(t *testing.T) {
	out := `[blackdetect @ 0x1] black_start:148.5 black_end:149.5 black_duration:1
[blackdetect @ 0x1] black_start:276 black_end:292.5 black_duration:16.5
[blackdetect @ 0x1] black_start:294 black_end:294.5 black_duration:0.5
[blackdetect @ 0x1] black_start:298 black_end:299.5 black_duration:1.5`
	got := blackCredits(out, 2196, 2496)
	if got == nil || got.Start != 2472 || got.End != 2496 {
		t.Fatalf("got %+v, want credits 2472–2496", got)
	}
	// Suits S06E04: a scene fades out, one more shot, then the credits.
	if got := blackCredits(`black_start:39 black_end:41.5
black_start:46.5 black_end:72
black_start:79 black_end:79.5`, 2441, 2521); got == nil || got.Start != 2487.5 {
		t.Fatalf("got %+v, want credits from 2487.5", got)
	}
	// A short fade to black near the end isn't credits.
	if got := blackCredits(`black_start:290 black_end:299.5`, 2196, 2496); got != nil {
		t.Fatalf("a 9.5-second fade became credits: %+v", got)
	}
	// Nor is black that ends long before the end.
	if got := blackCredits(`black_start:100 black_end:160`, 2196, 2496); got != nil {
		t.Fatalf("black far from the end became credits: %+v", got)
	}
}

// x2Ending is X2's last 15 minutes as BlackCredits reads them (from 7127.478 of 8027.478): the film
// until 383 s, 133.5 s of credits on black, then 6½ minutes of credits over a dark background with
// stretches on black. luma gives a frame's brightness at a time.
func x2Ending(luma func(at float64) float64) string {
	var b strings.Builder
	for _, s := range [][2]float64{{97, 99}, {383.5, 517}, {517.5, 519}, {526.5, 539}, {551.5, 561.5}, {572, 591.5},
		{596, 610.5}, {613.5, 614}, {616.5, 617.5}, {632.5, 633}, {634, 635.5}, {636, 636.5}, {650, 652},
		{653.5, 660}, {661, 678}, {678.5, 687.5}, {688.5, 689}, {689.5, 713}, {715, 716}, {735.5, 736.5},
		{738.5, 739.5}, {743.5, 745}, {745.5, 750}, {806, 813}, {815, 819.5}, {825.5, 832}, {846.5, 855},
		{867.5, 882}, {886.5, 899.5}} {
		fmt.Fprintf(&b, "[blackdetect @ 0x1] black_start:%g black_end:%g black_duration:%g\n", s[0], s[1], s[1]-s[0])
	}
	for at := 0.0; at < 900; at += 0.5 {
		fmt.Fprintf(&b, "[Parsed_metadata_4 @ 0x2] frame:%d    pts:%d       pts_time:%g\n", int(at*2), int(at*2), at)
		fmt.Fprintf(&b, "[Parsed_metadata_4 @ 0x2] lavfi.signalstats.YAVG=%.4f\n", 16+219*luma(at))
	}
	return b.String()
}

// X2's credits start on black and go on over a dark background: they start where the black does.
func TestBlackCreditsThroughDimPicture(t *testing.T) {
	const from, duration = 7127.478, 8027.478
	measured := func(at float64) float64 { // X2's brightness, measured
		switch {
		case at < 383:
			return 0.30
		case at >= 383.5 && at < 517:
			return 0.0
		case int(at)%37 < 2: // a brighter credit card now and then
			return 0.25
		}
		return 0.10
	}
	got := blackCredits(x2Ending(measured), from, duration)
	if got == nil || math.Abs(got.Start-(from+383.5)) > 0.01 || got.End != duration {
		t.Fatalf("got %+v, want credits from %.3f", got, from+383.5)
	}
	// Film between the stretches (5 s of a lit scene) keeps the credits to the last part.
	lit := func(at float64) float64 {
		if at >= 790 && at < 795 {
			return 0.35
		}
		return measured(at)
	}
	if got := blackCredits(x2Ending(lit), from, duration); got == nil || got.Start < from+795 {
		t.Fatalf("credits went back past a lit scene: %+v", got)
	}
	// Without the frames' brightness only the last stretch counts, as before.
	out := x2Ending(measured)
	out = out[:strings.Index(out, "[Parsed_metadata")]
	if got := blackCredits(out, from, duration); got == nil || math.Abs(got.Start-(from+867.5)) > 0.01 {
		t.Fatalf("got %+v without brightness, want %.3f", got, from+867.5)
	}
}

// A dark last scene before credits on black isn't credits: no long stretch on black comes before it.
func TestBlackCreditsDarkSceneBefore(t *testing.T) {
	out := "black_start:250 black_end:299.5\n"
	for at := 0.0; at < 300; at += 0.5 {
		out += fmt.Sprintf("pts_time:%g\nlavfi.signalstats.YAVG=%.4f\n", at, 16+219*0.05)
	}
	if got := blackCredits(out, 2196, 2496); got == nil || got.Start != 2446 {
		t.Fatalf("got %+v, want credits from 2446", got)
	}
}

// Thunderbolts*' chapters at its end: the first credits, a title card, a mid-credits scene, the crawl.
func TestChapterSegmentsTitleCardInCredits(t *testing.T) {
	chapters := []chapter{{0, 40, "Studio Logo"}, {40, 108, "Scene 2"}, {6680, 6836, "Scene 82"},
		{6836, 6944, "End Credits"}, {6944, 6953, "Title Sequence"}, {6953, 6989, "Scene 85"},
		{6989, 7407, "End Credits"}, {7407, 7504, "Scene 87"}, {7593, 7604, "Studio Logo"}, {7604, 7670.784, "End Credits"}}
	intro, credits, more := chapterSegments(chapters)
	if intro != nil {
		t.Errorf("intro = %+v, want none (the title card is in the credits)", intro)
	}
	if credits == nil || credits.Start != 6836 || credits.End != 6953 {
		t.Errorf("credits = %+v, want 6836 to 6953 (on to the mid-credits scene)", credits)
	}
	if len(more) != 2 || more[0] != (Segment{6989, 7407}) || more[1] != (Segment{7604, 7670.784}) {
		t.Errorf("more credits = %+v, want the crawl and the last credits", more)
	}
	// an episode's: an intro early on, credits at the end
	intro, credits, more = chapterSegments([]chapter{{0, 90, "Cold Open"}, {90, 120, "Opening"}, {120, 1300, "Episode"},
		{1300, 1380, "Credits"}, {1380, 1400, "Preview"}})
	if intro == nil || intro.Start != 90 || credits == nil || credits.Start != 1300 || credits.End != 1380 || len(more) != 0 {
		t.Errorf("episode: intro %+v, credits %+v", intro, credits)
	}
}

func TestOpeningLength(t *testing.T) {
	for _, c := range []struct{ duration, want float64 }{
		{120, 120},   // shorter than 3 minutes: all of it
		{600, 180},   // at least 3 minutes
		{2400, 600},  // a quarter
		{4955, 1200}, // For All Mankind's season 3 finale (an 11-minute cold open): 20 minutes at most
	} {
		if got := openingLength(c.duration); got != c.want {
			t.Errorf("openingLength(%v) = %v, want %v", c.duration, got, c.want)
		}
	}
}

func TestStaleLooksAgainAtIntros(t *testing.T) {
	kind := "tv"
	a := &SegmentAnalyzer{LibraryKind: func(string) (string, bool) { return kind, true }}
	black := database.Analysis{Version: 7, Credits: true, CreditsSource: "black"}
	withIntro := func(d database.Analysis, source string) database.Analysis { d.IntroSource = source; return d }
	for _, c := range []struct {
		kind     string
		duration float64
		done     database.Analysis
		want     bool
	}{
		{"tv", 4955, black, true},                            // no intro, and its opening is now compared further
		{"tv", 3000, black, true},                            // a quarter is 12½ minutes, past the old 10
		{"tv", 2400, black, false},                           // 40 minutes: compared as before
		{"tv", 1300, black, false},                           // a half-hour show: nothing new to find
		{"tv", 0, black, true},                               // length unknown: looked at
		{"tv", 3157, withIntro(black, "chapters"), true},     // an Intro chapter: shared audio may beat it
		{"tv", 3157, withIntro(black, "fingerprint"), false}, // found by fingerprint already
		{"tv", 1300, withIntro(black, "manual"), false},      // marked by hand
		{"movie", 4955, black, false},                        // movies have no intros
		{"tv", 4955, database.Analysis{Version: 6, Credits: true, CreditsSource: "chapters"}, true},
		{"tv", 1300, database.Analysis{Version: 6, Credits: true, CreditsSource: "chapters", IntroSource: "fingerprint"}, false},
		{"tv", 4955, database.Analysis{Version: SegmentAnalysisVersion}, false},
	} {
		kind = c.kind
		if got := a.stale("x.mkv", c.duration, c.done); got != c.want {
			t.Errorf("stale(%s, %v, %+v) = %v, want %v", c.kind, c.duration, c.done, got, c.want)
		}
	}
}
