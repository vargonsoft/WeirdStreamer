package media

import (
	"math"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"unicode"

	"golang.org/x/text/unicode/norm"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/models"
)

// An album's MusicBrainz match (docs/MUSIC.md, Matching): pairing its files with a release's tracks,
// scoring a release against it, and showing a matched album with the release's names.

// AlbumMatch is what the index needs of an album's match.
type AlbumMatch struct {
	database.MusicMatch
	Release *models.MBRelease // nil when it isn't stored
}

// MatchScore is the least score a searched release needs to be taken.
const MatchScore = 0.75

// ReleaseTrack is one of a release's tracks, with its medium.
type ReleaseTrack struct {
	Disc, Position int
	models.MBTrack
}

// ReleaseTracks lists a release's tracks in order.
func ReleaseTracks(r *models.MBRelease) []ReleaseTrack {
	var out []ReleaseTrack
	for _, m := range r.Media {
		for _, t := range m.Tracks {
			out = append(out, ReleaseTrack{m.Position, t.Position, t})
		}
	}
	return out
}

// PairTracks pairs an album's tracks with a release's: for each of tracks, the index of its release
// track in ReleaseTracks(r), or -1. By recording (the tags' or AcoustID's) when that pairs half of them
// or more, the rest by title; else by disc and track number when the tags number them and the lengths
// agree, else in order when the counts are equal, else by title.
func PairTracks(tracks []*models.MusicTrack, r *models.MBRelease) []int {
	rel := ReleaseTracks(r)
	out := make([]int, len(tracks))
	for i := range out {
		out[i] = -1
	}
	if len(rel) == 0 {
		return out
	}
	if byRec, n := pairByRecording(tracks, rel); n*2 >= len(tracks) {
		return pairByTitle(tracks, rel, byRec)
	}
	lengthsAgree := func(pairs []int) bool {
		agree, known := 0, 0
		for i, j := range pairs {
			if j < 0 || rel[j].Length == 0 || tracks[i].Duration == 0 {
				continue
			}
			known++
			if math.Abs(float64(rel[j].Length)/1000-tracks[i].Duration) <= 10 {
				agree++
			}
		}
		return known == 0 || agree*2 > known
	}
	// By number
	byNumber := map[[2]int]int{}
	for j, t := range rel {
		byNumber[[2]int{t.Disc, t.Position}] = j
	}
	numbered := make([]int, len(tracks))
	ok := true
	used := map[int]bool{}
	for i, t := range tracks {
		disc := max(t.Disc, 1)
		if len(r.Media) == 1 {
			disc = r.Media[0].Position
		}
		j, found := byNumber[[2]int{disc, t.Track}]
		if t.Track == 0 || !found || used[j] {
			ok = false
			break
		}
		numbered[i], used[j] = j, true
	}
	if ok && lengthsAgree(numbered) {
		return numbered
	}
	// In order
	if len(tracks) == len(rel) {
		ordered := make([]int, len(tracks))
		for i := range ordered {
			ordered[i] = i
		}
		if lengthsAgree(ordered) {
			return ordered
		}
	}
	return pairByTitle(tracks, rel, out)
}

// pairByRecording pairs the tracks whose recordings (the tags' MusicBrainz track ID, AcoustID's
// recordings) are on the release, saying how many.
func pairByRecording(tracks []*models.MusicTrack, rel []ReleaseTrack) ([]int, int) {
	at := map[string][]int{}
	for j, t := range rel {
		at[t.Recording.ID] = append(at[t.Recording.ID], j)
	}
	out := make([]int, len(tracks))
	used := map[int]bool{}
	n := 0
	for i, t := range tracks {
		out[i] = -1
		for _, id := range trackRecordings(t) {
			for _, j := range at[id] {
				if !used[j] && out[i] < 0 {
					out[i], used[j] = j, true
					n++
				}
			}
		}
	}
	return out, n
}

func trackRecordings(t *models.MusicTrack) []string {
	if t.MBTrackID != "" {
		return append([]string{t.MBTrackID}, t.Recordings...)
	}
	return t.Recordings
}

// pairByTitle pairs the tracks out leaves unpaired with the release's tracks not yet taken, by title
// (and length): each track's best, the best pairs first.
func pairByTitle(tracks []*models.MusicTrack, rel []ReleaseTrack, out []int) []int {
	used := map[int]bool{}
	for _, j := range out {
		if j >= 0 {
			used[j] = true
		}
	}
	type cand struct {
		i, j int
		s    float64
	}
	var cands []cand
	for i, t := range tracks {
		for j, rt := range rel {
			s := Similarity(t.Title, rt.Title)
			if rt.Length > 0 && t.Duration > 0 && math.Abs(float64(rt.Length)/1000-t.Duration) <= 3 {
				s += 0.2
			}
			if s >= 0.6 {
				cands = append(cands, cand{i, j, s})
			}
		}
	}
	sort.SliceStable(cands, func(a, b int) bool { return cands[a].s > cands[b].s })
	for _, c := range cands {
		if out[c.i] < 0 && !used[c.j] {
			out[c.i], used[c.j] = c.j, true
		}
	}
	return out
}

// ScoreRelease scores a release against an album's tags, 0 to 1: its track titles, lengths (within
// 3 s), track count, album title and artist.
func ScoreRelease(a *MusicAlbum, r *models.MBRelease) float64 {
	tracks := a.Tracks
	if len(tracks) == 0 {
		return 0
	}
	rel := ReleaseTracks(r)
	pairs := PairTracks(tracks, r)
	var titles, lengths float64
	for i, j := range pairs {
		if j < 0 {
			continue
		}
		titles += Similarity(tracks[i].Title, rel[j].Title)
		switch d := math.Abs(float64(rel[j].Length)/1000 - tracks[i].Duration); {
		case rel[j].Length == 0 || tracks[i].Duration == 0:
			lengths += 0.5
		case d <= 3:
			lengths++
		case d <= 10:
			lengths += 0.5
		}
	}
	n := float64(len(tracks))
	total := float64(r.TrackTotal())
	count := math.Max(0, 1-math.Abs(total-n)/n)
	album := Similarity(a.TagTitle, r.Title)
	artist := Similarity(a.Artist, models.Credit(r.ArtistCredit))
	if a.Compilation && strings.EqualFold(models.Credit(r.ArtistCredit), VariousArtists) {
		artist = 1
	}
	return 0.3*titles/n + 0.25*lengths/n + 0.2*count + 0.15*album + 0.1*artist
}

// ScoreBound is the most ScoreRelease could give a release known only from a search result (its title,
// artist and track count): the track titles and lengths taken as matching. A release whose bound is under
// MatchScore can't match, so the matching job doesn't read it in full.
func ScoreBound(a *MusicAlbum, r *models.MBRelease) float64 {
	n := float64(len(a.Tracks))
	if n == 0 {
		return 0
	}
	count := 1.0 // unknown track count: no limit
	if total := float64(r.TrackTotal()); total > 0 {
		count = math.Max(0, 1-math.Abs(total-n)/n)
	}
	album := Similarity(a.TagTitle, r.Title)
	artist := Similarity(a.Artist, models.Credit(r.ArtistCredit))
	if a.Compilation && strings.EqualFold(models.Credit(r.ArtistCredit), VariousArtists) {
		artist = 1
	}
	return 0.55 + 0.2*count + 0.15*album + 0.1*artist
}

// FingerprintScore scores a release found by fingerprints, 0 to 1: the share of the album's tracks
// whose recordings (AcoustID's, Track.Recordings) are on it, and the share of its tracks that are the
// album's. The second keeps a folder of one or two songs off the compilations they're on ("Eddie Murphy"
// matched "Best of 80's Hits"): every song of it being on a release isn't enough, unless the release is
// the album its tags name ("In 3D", one song of "In 3-D"). Otherwise tags count for nothing: the files'
// may be missing or wrong.
func FingerprintScore(a *MusicAlbum, r *models.MBRelease) float64 {
	if len(a.Tracks) == 0 {
		return 0
	}
	on := map[string]bool{}
	for _, t := range ReleaseTracks(r) {
		on[t.Recording.ID] = true
	}
	found := 0
	for _, t := range a.Tracks {
		for _, id := range t.Recordings {
			if on[id] {
				found++
				break
			}
		}
	}
	return FingerprintShare(found, len(a.Tracks), r.TrackTotal(), a.TagTitle, r.Title)
}

// FingerprintShare is FingerprintScore from its counts: found of the album's tracks on a release of total
// tracks titled title. The matching job works it out from AcoustID's reply first, to read from MusicBrainz
// only the releases that can match.
func FingerprintShare(found, tracks, total int, tagTitle, title string) float64 {
	if tracks == 0 {
		return 0
	}
	held := 0.0
	if total > 0 {
		held = min(float64(found)/float64(total), 1)
	}
	score := 0.6*float64(found)/float64(tracks) + 0.4*held
	if found == tracks && tagTitle != "" && Similarity(tagTitle, title) >= 0.8 {
		score = max(score, 0.8)
	}
	return score
}

// Similarity compares two names, 0 to 1: the share of their words in common, after folding case,
// accents and punctuation ("&" is "and"), leaving out a leading "The" and a bracketed note
// ("(Remastered)") when only one has it.
func Similarity(a, b string) float64 {
	wa, wb := nameWords(a), nameWords(b)
	if len(wa) == 0 || len(wb) == 0 {
		if len(wa) == len(wb) {
			return 1
		}
		return 0
	}
	if strings.Join(wa, " ") == strings.Join(wb, " ") {
		return 1
	}
	if s := dice(wa, wb); s < 1 {
		// "Song (Remastered 2009)" and "Song": compare without the brackets
		if ba, bb := nameWords(unbracketed(a)), nameWords(unbracketed(b)); len(ba) > 0 && len(bb) > 0 &&
			strings.Join(ba, " ") == strings.Join(bb, " ") {
			return 0.95
		}
		return s
	}
	return 1
}

func dice(a, b []string) float64 {
	counts := map[string]int{}
	for _, w := range a {
		counts[w]++
	}
	common := 0
	for _, w := range b {
		if counts[w] > 0 {
			counts[w]--
			common++
		}
	}
	return 2 * float64(common) / float64(len(a)+len(b))
}

func unbracketed(s string) string {
	var b strings.Builder
	depth := 0
	for _, r := range s {
		switch r {
		case '(', '[':
			depth++
		case ')', ']':
			depth = max(0, depth-1)
		default:
			if depth == 0 {
				b.WriteRune(r)
			}
		}
	}
	return b.String()
}

func nameWords(s string) []string {
	s = strings.ToLower(norm.NFKD.String(s))
	s = strings.ReplaceAll(s, "&", " and ")
	var b strings.Builder
	for _, r := range s {
		switch {
		case unicode.Is(unicode.Mn, r), r == '\'', r == '’', r == '.':
			// accents and apostrophes go ("don't", "dont"; "R.E.M.", "rem")
		case unicode.IsLetter(r) || unicode.IsDigit(r):
			b.WriteRune(r)
		default:
			b.WriteByte(' ')
		}
	}
	words := strings.Fields(b.String())
	if len(words) > 1 && words[0] == "the" {
		words = words[1:]
	}
	return words
}

// applyMatch shows a matched album with its release's names, numbers, year and genres (not one Fix
// set to the files' tags), and the release's cover from the Cover Art Archive where it's been saved.
func applyMatch(a *MusicAlbum, m AlbumMatch) {
	a.MatchState, a.ReleaseID = m.State, m.ReleaseID
	r := m.Release
	if r == nil {
		return
	}
	a.MBGroupID = r.ReleaseGroup.ID
	if cover := CoverArtFile(r.ID, m.Cover); cover != "" {
		if info, err := os.Stat(cover); err == nil {
			a.Cover, a.CoverVersion = cover, version(cover, info.Size())
		}
	}
	if m.State != database.MusicMatched {
		return
	}
	a.Title = r.Title
	if credit := models.Credit(r.ArtistCredit); credit != "" {
		a.Artist = credit
		a.Compilation = strings.EqualFold(credit, VariousArtists)
	}
	a.ArtistMBID = ""
	if len(r.ArtistCredit) == 1 && !a.Compilation {
		a.ArtistMBID = r.ArtistCredit[0].Artist.ID
	}
	if y := r.Year(); y > 0 {
		a.Year = y
	}
	if g := r.GenreNames(); len(g) > 0 {
		a.Genres = g
	}
	rel := ReleaseTracks(r)
	for i, j := range PairTracks(a.Tracks, r) {
		if j < 0 {
			continue
		}
		t := a.Tracks[i]
		t.Title, t.Track, t.Disc = rel[j].Title, rel[j].Position, rel[j].Disc
		if credit := models.Credit(rel[j].ArtistCredit); credit != "" {
			t.Artist = credit
		}
		if rel[j].Length > 0 && t.Duration == 0 {
			t.Duration = float64(rel[j].Length) / 1000
		}
	}
	sort.SliceStable(a.Tracks, func(i, j int) bool {
		if a.Tracks[i].Disc != a.Tracks[j].Disc {
			return a.Tracks[i].Disc < a.Tracks[j].Disc
		}
		return a.Tracks[i].Track < a.Tracks[j].Track
	})
	a.ArtistID = musicID("artist", fold(a.Artist))
}

// CoverArtFile is where a release's Cover Art Archive picture is kept: the front, or the image chosen
// in the Fix dialog. "" without an artwork folder.
func CoverArtFile(releaseID, imageID string) string {
	dir := config.GlobalConfig.Media.ArtworkPath
	if dir == "" || releaseID == "" {
		return ""
	}
	name := releaseID
	if imageID != "" {
		name += "-" + imageID
	}
	return filepath.Join(dir, "music", "caa", name+".jpg")
}
