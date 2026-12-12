package metadata

import (
	"context"
	"fmt"
	"log"
	"math"
	"os"
	"sort"
	"time"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/jobs"
	"github.com/weirdstreamer/server/internal/media"
	"github.com/weirdstreamer/server/internal/models"
)

// The "Music matching" job (docs/MUSIC.md, Matching): each music album is matched with a MusicBrainz
// release by the release ID in its tags, else by searching its album and artist and scoring the
// results against its tracks (media.ScoreRelease), else by its tracks' fingerprints on AcoustID
// (FingerprintCandidates). The release is stored and its front cover saved
// from the Cover Art Archive. Albums not found are looked at again after 30 days, releases refreshed
// after 90; matches made in the Fix dialog are left alone (only their releases refreshed).

const (
	musicRetry   = 30 * 24 * time.Hour
	musicRefresh = 90 * 24 * time.Hour
)

// MusicMatcher runs the job.
type MusicMatcher struct {
	db       *database.DB
	indexes  *media.MusicIndexes
	streams  *media.StreamTracker
	mb       *MBClient
	acoustID *AcoustIDClient
	job      *jobs.Job
	wake     chan struct{}
	covers   chan *models.MBRelease // releases whose covers the job downloads in the background

	keyRefused bool // this run: AcoustID refused the key, so no more fingerprint lookups
}

func NewMusicMatcher(db *database.DB, indexes *media.MusicIndexes, streams *media.StreamTracker) *MusicMatcher {
	m := &MusicMatcher{db: db, indexes: indexes, streams: streams, mb: MusicBrainz, acoustID: AcoustID,
		wake: make(chan struct{}, 1), covers: make(chan *models.MBRelease, 64),
		job: jobs.Register("musicmatch", "Music matching",
			"Matches Music Library albums to MusicBrainz releases using MusicBrainz IDs from tags, album, artist, or AcoustID track fingerprints. Covers are saved from the Cover Art Archive and artist photos from fanart.tv or Wikimedia Commons.")}
	m.job.OnRunNow(m.Wake)
	return m
}

// Wake has the job look for new albums now (after a scan).
func (m *MusicMatcher) Wake() {
	select {
	case m.wake <- struct{}{}:
	default:
	}
}

// Run matches albums until ctx ends: 2 minutes after start, after scans and every 6 hours.
func (m *MusicMatcher) Run(ctx context.Context) {
	go m.saveCovers(ctx)
	m.job.Schedule("After each scan and every 6 hours")
	m.job.NextIn(2 * time.Minute)
	select {
	case <-ctx.Done():
		return
	case <-m.wake:
	case <-time.After(2 * time.Minute):
	}
	for {
		result := m.runOnce(ctx)
		if ctx.Err() != nil {
			return
		}
		m.job.End(result)
		m.job.NextIn(6 * time.Hour)
		select {
		case <-ctx.Done():
			return
		case <-m.wake:
		case <-time.After(6 * time.Hour):
		}
	}
}

type musicWork struct {
	lib   config.MediaPath
	album *media.MusicAlbum
	match *database.MusicMatch // nil: never looked up
}

func (m *MusicMatcher) runOnce(ctx context.Context) string {
	m.job.Begin(0)
	var work []musicWork
	albums, dropped := 0, 0
	for _, lib := range config.GlobalConfig.Media.Paths {
		if !lib.Music() {
			continue
		}
		x, err := m.indexes.For(lib)
		if err != nil {
			log.Printf("[MUSIC] Matching %s: %v", lib.Name, err)
			continue
		}
		matches, err := m.db.MusicMatches(lib.ID)
		if err != nil {
			log.Printf("[MUSIC] Matching %s: %v", lib.Name, err)
			continue
		}
		for _, a := range x.Albums {
			albums++
			if row, ok := matches[a.MatchKey()]; ok {
				if m.dropWeakMatch(a, row) {
					dropped++
					continue
				}
				if m.due(row) {
					work = append(work, musicWork{lib, a, &row})
				}
				continue
			}
			work = append(work, musicWork{lib, a, nil})
		}
	}
	droppedNote := ""
	if dropped > 0 {
		droppedNote = fmt.Sprintf("; %d fingerprint matches dropped as too weak", dropped)
	}
	if len(work) == 0 {
		result := fmt.Sprintf("%d albums, none due", albums) + droppedNote
		if photos := m.artistPhotos(ctx); photos != "" {
			result += "; " + photos
		}
		return result
	}
	m.job.SetTotal(len(work))
	m.keyRefused = false
	matched, missed, failed := 0, 0, 0
	runStart, runMB, runAID := time.Now(), m.mb.Stats(), m.acoustID.Stats()
	batchStart, batchMB, batchAID := runStart, runMB, runAID
	for i, w := range work {
		if i > 0 && i%25 == 0 { // where the time goes
			log.Printf("[MUSIC] 25 albums in %.0f s: %s; %s", time.Since(batchStart).Seconds(),
				m.mb.Stats().Less(batchMB), m.acoustID.Stats().Less(batchAID))
			batchStart, batchMB, batchAID = time.Now(), m.mb.Stats(), m.acoustID.Stats()
		}
		if !m.job.Wait(ctx, nil) {
			return ""
		}
		m.job.SetDetail(w.album.Title)
		ok, err := m.matchOne(ctx, w)
		switch {
		case ctx.Err() != nil:
			return ""
		case err != nil:
			failed++
			log.Printf("[MUSIC] Matching %q: %v", w.album.Title, err)
		case ok:
			matched++
		default:
			missed++
		}
		m.job.Step(1)
	}
	if err := m.db.UnusedMusicReleases(); err != nil {
		log.Printf("[MUSIC] Removing unused releases: %v", err)
	}
	result := fmt.Sprintf("%d albums looked up: %d matched, %d not found", len(work), matched, missed)
	if failed > 0 {
		result += fmt.Sprintf(", %d failed (MusicBrainz or AcoustID didn't answer)", failed)
	}
	result += fmt.Sprintf("; %.1f s an album: %s; %s", time.Since(runStart).Seconds()/float64(len(work)),
		m.mb.Stats().Less(runMB), m.acoustID.Stats().Less(runAID))
	result += droppedNote
	if photos := m.artistPhotos(ctx); photos != "" {
		result += "; " + photos
	}
	switch {
	case m.keyRefused:
		result += "; AcoustID refused the keys (metadata.acoustidKey and acoustidUserKey in config.yml), so none by fingerprint"
	case AcoustIDKey() == "":
		result += "; no AcoustID key (metadata.acoustidKey in config.yml), so none by fingerprint"
	}
	return result
}

// dropWeakMatch scores a match made by fingerprint again, as FingerprintScore does now, and drops it
// when it's under media.MatchScore (one made before the score counted how much of the release the
// folder holds: a folder of one song matched to a compilation). Says whether it did.
func (m *MusicMatcher) dropWeakMatch(a *media.MusicAlbum, row database.MusicMatch) bool {
	if row.ByHand || row.Source != "fingerprint" || row.ReleaseID == "" {
		return false
	}
	r, _, err := m.db.MusicRelease(row.ReleaseID)
	if err != nil {
		return false
	}
	score := media.FingerprintScore(a, r)
	if score >= media.MatchScore {
		return false
	}
	log.Printf("[MUSIC] %q no longer matched to %q by %s: its fingerprints score %.2f", a.Title, r.Title, models.Credit(r.ArtistCredit), score)
	if err := m.db.SaveMusicMatch(database.MusicMatch{Folder: row.Folder, Album: row.Album, State: database.MusicNone}); err != nil {
		log.Printf("[MUSIC] Dropping the match of %q: %v", a.Title, err)
		return false
	}
	return true
}

// due: an album to look at again: not found 30 days ago, or its release fetched 90 days ago.
func (m *MusicMatcher) due(row database.MusicMatch) bool {
	if row.ReleaseID != "" {
		_, at, err := m.db.MusicRelease(row.ReleaseID)
		return err == nil && time.Since(at) > musicRefresh
	}
	return !row.ByHand && row.State == database.MusicNone && time.Since(time.Unix(row.CheckedAt, 0)) > musicRetry
}

// matchOne looks an album up (or refreshes its release), saying whether it has a release.
func (m *MusicMatcher) matchOne(ctx context.Context, w musicWork) (bool, error) {
	if w.match != nil && w.match.ReleaseID != "" {
		// Refresh the release; the match stays
		r, err := m.mb.Release(ctx, w.match.ReleaseID)
		if err != nil {
			return false, err
		}
		return true, m.saveRelease(ctx, r)
	}
	r, source, score, err := m.find(ctx, w.album)
	if err != nil {
		return false, err
	}
	row := database.MusicMatch{Folder: w.album.Folder, Album: w.album.MatchKey()[1], State: database.MusicNone}
	if r != nil {
		if err := m.saveRelease(ctx, r); err != nil {
			return false, err
		}
		row.ReleaseID, row.State, row.Source, row.Score = r.ID, database.MusicMatched, source, score
		log.Printf("[MUSIC] %q matched to %q by %s (%s, %.2f)", w.album.Title, r.Title, models.Credit(r.ArtistCredit), source, score)
	}
	return r != nil, m.db.SaveMusicMatch(row)
}

// find looks for an album's release: by the release ID in its tags, else by a search.
func (m *MusicMatcher) find(ctx context.Context, a *media.MusicAlbum) (*models.MBRelease, string, float64, error) {
	if id := a.MBAlbumID; id != "" {
		r, err := m.mb.Release(ctx, id)
		if err == nil {
			return r, "ids", 1, nil
		}
		if err != errMBNotFound {
			return nil, "", 0, err
		}
	}
	if r, err := m.byDiscID(ctx, a); err != nil || r != nil {
		return r, "disc ID", 1, err
	}
	var candidates []Candidate
	if a.TagTitle != "" {
		var err error
		if candidates, err = m.candidates(ctx, a, a.TagTitle, a.Artist, 3, true); err != nil {
			return nil, "", 0, err
		}
	}
	if len(candidates) > 0 {
		c := candidates[0]
		if c.Score >= media.MatchScore {
			return c.Release, "tags", c.Score, nil
		}
		if c.Score >= 0 {
			log.Printf("[MUSIC] %q not matched by its tags: the best, %q by %s, scored %.2f", a.TagTitle, c.Release.Title, models.Credit(c.Release.ArtistCredit), c.Score)
		}
	}
	if m.keyRefused || AcoustIDKey() == "" {
		return nil, "", 0, nil
	}
	c, best, err := m.fingerprintMatch(ctx, a, func(path string) bool {
		return m.job.Wait(ctx, func() (bool, string) { return media.BusyFor(path, m.streams) })
	})
	if err == ErrAcoustIDKey || err == ErrAcoustIDUserKey {
		if !m.keyRefused {
			log.Printf("[MUSIC] %v: matching by tags only", err)
		}
		m.keyRefused = true
		return nil, "", 0, nil
	}
	switch {
	case err != nil:
		return nil, "", 0, err
	case c != nil:
		return c.Release, "fingerprint", c.Score, nil
	case best != nil:
		log.Printf("[MUSIC] %q not matched by fingerprints: the best, %q (%d of its %d tracks), scored %.2f", a.TagTitle, best.title, best.found, best.total, best.share)
	}
	return nil, "", 0, nil
}

// Candidate is a release scored against an album.
type Candidate struct {
	Release *models.MBRelease
	Score   float64
}

// Candidates searches MusicBrainz for an album's release by album and artist, reads the most likely
// results in full (up to full) and scores them, best first. The rest come back unscored, as searched.
func (m *MusicMatcher) Candidates(ctx context.Context, a *media.MusicAlbum, album, artist string, full int) ([]Candidate, error) {
	return m.candidates(ctx, a, album, artist, full, false)
}

// candidates is Candidates; with stopAtMatch it reads no more once one scores media.MatchScore, and none
// whose search result can't reach it (media.ScoreBound). That's the job's way: most matches are the likeliest
// result, and each read is a second of MusicBrainz's rate.
func (m *MusicMatcher) candidates(ctx context.Context, a *media.MusicAlbum, album, artist string, full int,
	stopAtMatch bool) ([]Candidate, error) {
	found, err := m.mb.SearchReleases(ctx, album, artist, 15)
	if err != nil {
		return nil, err
	}
	if len(found) == 0 && artist != "" {
		// The artist as tagged may be off ("The Beatles" as "Beatles, The"): the album alone
		if found, err = m.mb.SearchReleases(ctx, album, "", 15); err != nil {
			return nil, err
		}
	}
	// The likeliest first: MusicBrainz's own score, then the track count nearest the album's
	n := len(a.Tracks)
	sort.SliceStable(found, func(i, j int) bool {
		si, sj := found[i].Score-5*int(math.Abs(float64(found[i].TrackTotal()-n))), found[j].Score-5*int(math.Abs(float64(found[j].TrackTotal()-n)))
		return si > sj
	})
	var out []Candidate
	matched := false
	for i := range found {
		r := &found[i]
		if i < full && r.Score >= 50 && !matched && (!stopAtMatch || media.ScoreBound(a, r) >= media.MatchScore) {
			fullRelease, err := m.release(ctx, r.ID)
			if err != nil {
				return nil, err
			}
			c := Candidate{fullRelease, media.ScoreRelease(a, fullRelease)}
			out = append(out, c)
			matched = stopAtMatch && c.Score >= media.MatchScore
			continue
		}
		out = append(out, Candidate{Release: r, Score: -1})
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].Score > out[j].Score })
	return out, nil
}

// saveRelease stores a release and has its front cover saved from the Cover Art Archive, if it has one
// and it isn't saved yet: in the background, so the next album needn't wait for the download (a second
// or several), unless the queue is full.
func (m *MusicMatcher) saveRelease(ctx context.Context, r *models.MBRelease) error {
	if err := m.db.SaveMusicRelease(r); err != nil {
		return err
	}
	select {
	case m.covers <- r:
		return nil
	default:
		return m.SaveCover(ctx, r, "")
	}
}

// saveCovers downloads the covers saveRelease queues, one at a time, until ctx ends.
func (m *MusicMatcher) saveCovers(ctx context.Context) {
	for {
		select {
		case <-ctx.Done():
			return
		case r := <-m.covers:
			m.SaveCover(ctx, r, "")
		}
	}
}

// releaseReuse: a release stored this recently is used as it is rather than read again (an album
// in two folders, one release several albums' fingerprints point to).
const releaseReuse = 7 * 24 * time.Hour

// release is a release in full: the one stored, when it was read in the last week, else MusicBrainz's.
func (m *MusicMatcher) release(ctx context.Context, id string) (*models.MBRelease, error) {
	if r, at, err := m.db.MusicRelease(id); err == nil && r != nil && time.Since(at) < releaseReuse {
		return r, nil
	}
	return m.mb.Release(ctx, id)
}

// SaveCover saves a release's front cover, or the image imageID, where media.CoverArtFile says.
func (m *MusicMatcher) SaveCover(ctx context.Context, r *models.MBRelease, imageID string) error {
	path := media.CoverArtFile(r.ID, imageID)
	if path == "" || (imageID == "" && !r.CoverArtArchive.Front) {
		return nil
	}
	if _, err := os.Stat(path); err == nil {
		return nil
	}
	url := caaAPI + "/release/" + r.ID + "/front-1200"
	if imageID != "" {
		url = caaAPI + "/release/" + r.ID + "/" + imageID + "-1200"
	}
	if err := m.mb.DownloadCover(ctx, url, path); err != nil {
		log.Printf("[MUSIC] Cover for %q: %v", r.Title, err)
		return nil // the match stands without it
	}
	m.db.MusicChanged() // the index is built again with the cover
	return nil
}
