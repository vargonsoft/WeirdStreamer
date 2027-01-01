package metadata

import (
	"context"
	"errors"
	"fmt"
	"io/fs"
	"log"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	bgjobs "github.com/weirdstreamer/server/internal/jobs"
	"github.com/weirdstreamer/server/internal/media"
)

const (
	workerCount         = 3
	retryNotFound       = 7 * 24 * time.Hour
	retryError          = time.Hour
	refreshDetails      = 30 * 24 * time.Hour
	headshotsPerCredits = 20 // the whole cast's: actors are recognised by them too (media/faces.go)
	castPerTitle        = 20
	guestsPerEpisode    = 30
)

// Service matches files in "movie" and "tv" libraries to TMDB in the background and stores
// the results and artwork. Lookups never block callers: Enqueue only schedules work.
type Service struct {
	db     *database.DB
	notify func(path string) // called with a file/folder path when its metadata is ready

	mu       sync.Mutex
	client   *Client
	clientID string          // token+language the client was built with
	pending  map[string]bool // job IDs queued or running
	running  map[string]bool // job IDs being run now
	again    map[string]job  // jobs asked for again while running: run once more after
	lookupMu sync.Mutex      // orders hand changes to a lookup against a running lookup's saves
	changed  map[string]int  // lookup job IDs: how often a match was set or reset by hand
	active   map[string]bool // "movie:123"/"tv:123" being written, protected from cleanup
	// Folders a discovery found not to be a single movie or a show with episodes, so browsing
	// doesn't list them again on every request.
	notTitleFolders map[string]time.Time
	// Per-library file index for Library view, built by each sync; stale after a discovery.
	indexes    map[string]*libraryIndex
	staleIndex map[string]bool
	jobs       chan job
	syncing    atomic.Bool
	syncJob    *bgjobs.Job  // the sync's status on the Jobs page
	syncQueued atomic.Int64 // lookups the sync running has queued

	newClient func(token, language string) *Client // replaceable in tests
}

type job struct {
	lookup  *database.Lookup // set for title lookups
	seasons []int            // tv lookups: seasons on disk to fetch once the show is matched
	// folder lookups: a title from the video files' own names, tried when the folder name finds
	// nothing
	fallback   *Ref
	showID     int // set for season fetches
	season     int
	notifyPath string
	// asked for because the match was set or reset by hand: if this lookup is running, it runs
	// once more after (the running one read the row from before, and saves nothing)
	rerun bool
	// set for folder discovery: list folder to see whether it holds one movie or a show
	discoverLib    *config.MediaPath
	discoverFolder string
}

func (j job) id() string {
	if j.lookup != nil {
		return "lookup:" + j.lookup.Kind + ":" + j.lookup.LibraryID + ":" + j.lookup.QueryKey
	}
	if j.discoverLib != nil {
		return "folder:" + j.discoverLib.ID + ":" + j.discoverFolder
	}
	return fmt.Sprintf("season:%d:%d", j.showID, j.season)
}

func NewService(db *database.DB, notify func(path string)) *Service {
	return &Service{
		db:      db,
		notify:  notify,
		pending: map[string]bool{},
		running: map[string]bool{},
		again:   map[string]job{},
		changed: map[string]int{},
		active:  map[string]bool{},

		notTitleFolders: map[string]time.Time{},
		indexes:         map[string]*libraryIndex{},
		staleIndex:      map[string]bool{},
		jobs:            make(chan job, 16384),
		syncJob: bgjobs.Register("metadata", "TMDB lookups",
			"Matches new Movies and TV library titles to TMDB. Removes unused artwork."),

		newClient: NewClient,
	}
}

// Start runs the lookup workers until ctx is done.
func (s *Service) Start(ctx context.Context) {
	// Opening a folder also looks up its new titles, one by one (not counted as a run here).
	s.syncJob.Schedule("At server start, on Scan Media and when settings change. New titles in a folder are also looked up when the folder opens.")
	s.syncJob.OnRunNow(func() { go s.SyncAll(ctx) })
	for i := 0; i < workerCount; i++ {
		go func() {
			for {
				select {
				case j := <-s.jobs:
					s.run(ctx, j)
				case <-ctx.Done():
					return
				}
			}
		}()
	}
}

// tmdb returns a client for the current configuration, or nil when no token is configured.
// Built lazily so a token added through Settings takes effect without a restart.
func (s *Service) tmdb() *Client {
	cfg := config.GlobalConfig.Metadata
	if cfg.TMDBAccessToken == "" {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if id := cfg.TMDBAccessToken + "|" + cfg.Language; s.client == nil || s.clientID != id {
		s.client, s.clientID = s.newClient(cfg.TMDBAccessToken, cfg.Language), id
	}
	return s.client
}

func artworkDir() string {
	return config.GlobalConfig.Media.ArtworkPath
}

// EnqueueRef schedules a lookup for ref's title (and its season, for episodes) if needed.
func (s *Service) EnqueueRef(ref Ref, notifyPath string) {
	s.enqueueRef(ref, notifyPath, false)
}

func (s *Service) enqueueRef(ref Ref, notifyPath string, rerun bool) {
	l := &database.Lookup{Kind: ref.Kind, LibraryID: ref.LibraryID, QueryKey: ref.Key,
		QueryTitle: ref.Title, QueryYear: ref.Year, QueryCountry: ref.Country}
	var seasons []int
	if ref.Kind == config.LibraryTypeTV && (ref.IsEpisode || ref.Season > 0) {
		seasons = []int{ref.Season}
	}
	s.enqueue(job{lookup: l, seasons: seasons, notifyPath: notifyPath, rerun: rerun})
}

func (s *Service) enqueue(j job) {
	if s.tmdb() == nil {
		return
	}
	id := j.id()
	s.mu.Lock()
	if s.pending[id] {
		if s.running[id] && j.rerun {
			// The running lookup read the row from before this hand change: run it once more after.
			s.again[id] = j
		}
		s.mu.Unlock()
		return
	}
	s.pending[id] = true
	s.mu.Unlock()
	select {
	case s.jobs <- j:
	default:
		// Queue full: drop it; the next browse or sync schedules it again.
		s.mu.Lock()
		delete(s.pending, id)
		s.mu.Unlock()
	}
}

func lookupID(l *database.Lookup) string { return job{lookup: l}.id() }

// changeByHand runs a hand change to a lookup's row (Fix dialog: set or reset a match), counted so
// a lookup running for it meanwhile saves nothing over it.
func (s *Service) changeByHand(l *database.Lookup, change func() error) error {
	s.lookupMu.Lock()
	defer s.lookupMu.Unlock()
	s.changed[lookupID(l)]++
	return change()
}

// lookupGeneration is how often l's match has been changed by hand, read when a lookup starts.
func (s *Service) lookupGeneration(l *database.Lookup) int {
	s.lookupMu.Lock()
	defer s.lookupMu.Unlock()
	return s.changed[lookupID(l)]
}

// saveLookup saves a lookup's result unless its match was set or reset by hand since gen: then the
// result is from the row before, and it saves nothing and returns false.
func (s *Service) saveLookup(l *database.Lookup, gen int) (bool, error) {
	s.lookupMu.Lock()
	defer s.lookupMu.Unlock()
	if s.changed[lookupID(l)] != gen {
		return false, nil
	}
	return true, s.db.SaveLookup(l)
}

func (s *Service) run(ctx context.Context, j job) {
	id := j.id()
	s.mu.Lock()
	s.running[id] = true
	s.mu.Unlock()
	defer func() {
		s.mu.Lock()
		delete(s.running, id)
		delete(s.pending, id)
		next, rerun := s.again[id]
		delete(s.again, id)
		s.mu.Unlock()
		if rerun {
			s.enqueue(next)
		}
	}()
	client := s.tmdb()
	if client == nil {
		return
	}
	var err error
	if j.lookup != nil {
		err = s.runLookup(ctx, client, j)
	} else if j.discoverLib != nil {
		err = s.runDiscover(*j.discoverLib, j.discoverFolder)
	} else {
		err = s.runSeason(ctx, client, j.showID, j.season, j.notifyPath)
	}
	if err != nil && !errors.Is(err, context.Canceled) {
		log.Printf("[METADATA] %s: %v", j.id(), err)
	}
}

// due reports whether a previous attempt with this status should be retried now.
func due(status string, at time.Time) bool {
	switch status {
	case "not_found":
		return time.Since(at) > retryNotFound
	case "error":
		return time.Since(at) > retryError
	}
	return true
}

func (s *Service) runLookup(ctx context.Context, client *Client, j job) error {
	l := j.lookup
	gen := s.lookupGeneration(l)
	existing, err := s.db.GetLookup(l.Kind, l.LibraryID, l.QueryKey)
	if err != nil {
		return err
	}
	if existing != nil && existing.Status != "matched" && (existing.Manual || !due(existing.Status, existing.AttemptedAt)) {
		return nil
	}

	tmdbID, kind := 0, l.Kind
	if existing != nil && existing.Status == "matched" {
		tmdbID, kind = existing.TMDBID, existing.MatchKind()
	} else {
		tmdbID, err = s.search(ctx, client, l)
		if err == nil && tmdbID == 0 && j.fallback != nil {
			alt := *l
			alt.QueryTitle, alt.QueryYear = j.fallback.Title, j.fallback.Year
			tmdbID, err = s.search(ctx, client, &alt)
		}
		l.AttemptedAt = time.Now()
		switch {
		case err != nil:
			l.Status = "error"
			s.saveLookup(l, gen)
			return err
		case tmdbID == 0:
			l.Status = "not_found"
			if saved, err := s.saveLookup(l, gen); !saved || err != nil {
				return err
			}
			log.Printf("[METADATA] No TMDB match for %s %q (%d)", l.Kind, l.QueryTitle, l.QueryYear)
			return nil
		}
		l.TMDBID, l.Status = tmdbID, "matched"
		if saved, err := s.saveLookup(l, gen); err != nil || !saved {
			return err
		}
	}

	changed := false
	if kind == config.LibraryTypeMovie {
		changed, err = s.ensureMovie(ctx, client, tmdbID)
	} else {
		changed, err = s.ensureShow(ctx, client, tmdbID)
	}
	if errors.Is(err, ErrNotFound) && !l.Manual {
		// The search result has no details record (removed from TMDB): treat as no match.
		// A manual match is kept as chosen.
		l.TMDBID, l.Status, l.AttemptedAt = 0, "not_found", time.Now()
		_, err = s.saveLookup(l, gen)
		return err
	}
	if err != nil {
		return err
	}
	for _, season := range j.seasons {
		s.enqueue(job{showID: tmdbID, season: season, notifyPath: j.notifyPath})
	}
	if changed && s.notify != nil && j.notifyPath != "" {
		s.notify(j.notifyPath)
	}
	return nil
}

// search finds the best TMDB match for a lookup, or 0 if there is none.
func (s *Service) search(ctx context.Context, client *Client, l *database.Lookup) (int, error) {
	isTV := l.Kind == config.LibraryTypeTV
	find := func(year int) ([]SearchResult, error) {
		if isTV {
			return client.SearchTV(ctx, l.QueryTitle, year)
		}
		return client.SearchMovie(ctx, l.QueryTitle, year)
	}
	results, err := find(l.QueryYear)
	if err == nil && len(results) == 0 && l.QueryYear > 0 {
		// The folder's year may be off (re-release, festival date); try the title alone.
		results, err = find(0)
	}
	if err != nil {
		return 0, err
	}
	return pickResult(results, l.QueryTitle, l.QueryYear, l.QueryCountry, isTV), nil
}

// pickResult scores search results by title match, year and country. It requires a full or
// partial title match, except that TMDB's top result is accepted when its year matches exactly:
// TMDB's search also matches alternate titles ("Sorcerer's Stone" finds "Philosopher's Stone").
func pickResult(results []SearchResult, title string, year int, country string, isTV bool) int {
	want := NormalizeTitle(title)
	best, bestScore := 0, -100
	for i, r := range results {
		if i >= 10 {
			break
		}
		names, date := []string{r.Title, r.OriginalTitle}, r.ReleaseDate
		if isTV {
			names, date = []string{r.Name, r.OriginalName}, r.FirstAirDate
		}
		titleScore := 0
		for _, n := range names {
			titleScore = max(titleScore, titleSimilarity(want, NormalizeTitle(n)))
		}
		if titleScore == 0 {
			if i != 0 || year == 0 || yearOf(date) != year {
				continue
			}
		}
		score := titleScore * 10
		if ry := yearOf(date); year > 0 && ry > 0 {
			switch d := ry - year; {
			case d == 0:
				score += 6
			case d == 1 || d == -1:
				score += 3
			default:
				score -= 6
			}
		}
		if country != "" {
			for _, c := range r.OriginCountry {
				if c == country {
					score += 5
				}
			}
		}
		score -= i // earlier results are more relevant/popular
		if score > bestScore {
			best, bestScore = r.ID, score
		}
	}
	return best
}

// titleSimilarity scores two normalized titles: 3 for the same title (ignoring spaces, so
// "Tinkerbell" matches "Tinker Bell"), 1 for a partial match, 0 for unrelated titles.
func titleSimilarity(want, got string) int {
	switch {
	case want == "" || got == "":
		return 0
	case want == got || strings.ReplaceAll(want, " ", "") == strings.ReplaceAll(got, " ", ""):
		return 3
	case strings.Contains(got, want) || strings.Contains(want, got):
		return 1
	}
	// Same words apart from at most two extras: "Transformers 3 Dark of the Moon" vs
	// "Transformers: Dark of the Moon".
	a, b := strings.Fields(want), strings.Fields(got)
	if len(a) > len(b) {
		a, b = b, a
	}
	words := map[string]bool{}
	for _, w := range b {
		words[w] = true
	}
	for _, w := range a {
		if !words[w] {
			return 0
		}
	}
	if len(a) >= 2 && len(b)-len(a) <= 2 {
		return 1
	}
	return 0
}

func yearOf(date string) int {
	if len(date) >= 4 {
		y, _ := strconv.Atoi(date[:4])
		return y
	}
	return 0
}

// markActive protects an artwork folder from cleanup while it is being written.
func (s *Service) markActive(key string, on bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if on {
		s.active[key] = true
	} else {
		delete(s.active, key)
	}
}

// ensureMovie fetches and stores a movie's details and artwork unless they are fresh.
func (s *Service) ensureMovie(ctx context.Context, client *Client, id int) (bool, error) {
	existing, err := s.db.GetMovie(id)
	if err != nil {
		return false, err
	}
	if movieFresh(existing) {
		return s.ensureMovieCollection(ctx, client, existing)
	}
	s.markActive(fmt.Sprintf("movie:%d", id), true)
	defer s.markActive(fmt.Sprintf("movie:%d", id), false)

	d, err := client.Movie(ctx, id)
	if err != nil {
		return false, err
	}
	dir := fmt.Sprintf("movie/%d", id)
	posterSource, posterManual := d.PosterPath, false
	if existing != nil && existing.PosterManual {
		posterSource, posterManual = existing.PosterSource, true
	}
	m := &database.Movie{
		TMDBID: d.ID, Title: d.Title, OriginalTitle: d.OriginalTitle, Year: yearOf(d.ReleaseDate),
		ReleaseDate: d.ReleaseDate, Overview: d.Overview, Tagline: d.Tagline, Runtime: d.Runtime,
		Genres: genreList(d.Genres), IMDBID: d.IMDBID,
		PosterSource: posterSource, PosterManual: posterManual,
		Poster:   s.download(ctx, client, "w500", posterSource, dir+"/poster"),
		Backdrop: s.download(ctx, client, "w1280", d.BackdropPath, dir+"/backdrop"),
		Logo:     s.download(ctx, client, "w500", pickLogo(d.Images.Logos, client.language), dir+"/logo"),
		Rating:   d.Rating(), GuideInfo: true,
		UpdatedAt: time.Now(),
	}
	if d.BelongsToCollection != nil && d.BelongsToCollection.ID > 0 {
		m.CollectionID = d.BelongsToCollection.ID
		if err := s.ensureCollection(ctx, client, m.CollectionID); err != nil {
			log.Printf("[METADATA] Collection %d of movie %d: %v", m.CollectionID, id, err)
		}
	}

	var credits []database.Credit
	for i, c := range d.Credits.Cast {
		if i >= castPerTitle {
			break
		}
		credits = append(credits, database.Credit{Person: s.person(ctx, client, c, i < headshotsPerCredits),
			Role: "cast", Character: c.Character, Order: c.Order})
	}
	credits = append(credits, crewCredits(d.Credits.Crew)...)
	return true, s.db.SaveMovie(m, credits)
}

// ensureShow fetches and stores a show's details and artwork unless they are fresh.
func (s *Service) ensureShow(ctx context.Context, client *Client, id int) (bool, error) {
	sh, err := s.db.GetShow(id)
	if err != nil || showFresh(sh) {
		return false, err
	}
	if sh != nil && !artworkPresent(sh.Poster, sh.Backdrop) {
		// Its artwork folder is gone, episode stills included: fetch the seasons again too.
		if err := s.db.DeleteSeasons(id); err != nil {
			return false, err
		}
	}
	s.markActive(fmt.Sprintf("tv:%d", id), true)
	defer s.markActive(fmt.Sprintf("tv:%d", id), false)

	d, err := client.TV(ctx, id)
	if err != nil {
		return false, err
	}
	dir := fmt.Sprintf("tv/%d", id)
	posterSource, posterManual := d.PosterPath, false
	if sh != nil && sh.PosterManual {
		posterSource, posterManual = sh.PosterSource, true
	}
	runtime := 0
	if len(d.EpisodeRunTime) > 0 {
		runtime = d.EpisodeRunTime[0]
	}
	sh = &database.Show{
		TMDBID: d.ID, Name: d.Name, OriginalName: d.OriginalName, Year: yearOf(d.FirstAirDate),
		FirstAirDate: d.FirstAirDate, Overview: d.Overview, Tagline: d.Tagline, Genres: genreList(d.Genres),
		IMDBID: d.ExternalIDs.IMDBID, Runtime: runtime,
		PosterSource: posterSource, PosterManual: posterManual,
		Poster:   s.download(ctx, client, "w500", posterSource, dir+"/poster"),
		Backdrop: s.download(ctx, client, "w1280", d.BackdropPath, dir+"/backdrop"),
		Logo:     s.download(ctx, client, "w500", pickLogo(d.Images.Logos, client.language), dir+"/logo"),
		Rating:   d.Rating(), GuideInfo: true,
		UpdatedAt: time.Now(),
	}
	if len(d.Networks) > 0 {
		sh.NetworkID, sh.Network = d.Networks[0].ID, d.Networks[0].Name
	}

	var credits []database.Credit
	for i, c := range d.AggregateCredits.Cast {
		if i >= castPerTitle {
			break
		}
		character := ""
		if len(c.Roles) > 0 {
			character = c.Roles[0].Character
		}
		p := Person{ID: c.ID, Name: c.Name, ProfilePath: c.ProfilePath}
		credits = append(credits, database.Credit{Person: s.person(ctx, client, p, i < headshotsPerCredits),
			Role: "cast", Character: character, Order: c.Order})
	}
	for i, c := range d.CreatedBy {
		credits = append(credits, database.Credit{Person: s.person(ctx, client, c, false), Role: "creator", Order: i})
	}
	return true, s.db.SaveShow(sh, credits)
}

// recognized reports whether a show is in a library that recognizes actors: its guest stars' photos are
// downloaded too, to recognize them by.
func (s *Service) recognized(showID int) bool {
	ids, err := s.db.LibrariesForTMDB(config.LibraryTypeTV, showID)
	if err != nil {
		return false
	}
	for _, id := range ids {
		if recognizesActors(id) {
			return true
		}
	}
	return false
}

// recognizesActors reports whether the library recognizes its titles' actors.
func recognizesActors(libraryID string) bool {
	if config.GlobalConfig == nil {
		return false
	}
	for _, lib := range config.GlobalConfig.Media.Paths {
		if lib.ID == libraryID {
			return lib.RecognizeActors && lib.TMDB()
		}
	}
	return false
}

func (s *Service) runSeason(ctx context.Context, client *Client, showID, number int, notifyPath string) error {
	photos := s.recognized(showID)
	if existing, err := s.db.GetSeason(showID, number); err != nil {
		return err
	} else if existing != nil {
		fresh := existing.Status == "fetched" && time.Since(existing.FetchedAt) < refreshDetails && (existing.GuestPhotos || !photos)
		if fresh || (existing.Status != "fetched" && !due(existing.Status, existing.FetchedAt)) {
			return nil
		}
	}
	s.markActive(fmt.Sprintf("tv:%d", showID), true)
	defer s.markActive(fmt.Sprintf("tv:%d", showID), false)

	d, err := client.Season(ctx, showID, number)
	if errors.Is(err, ErrNotFound) {
		return s.db.SaveSeasonStatus(showID, number, "not_found", time.Now())
	}
	if err != nil {
		s.db.SaveSeasonStatus(showID, number, "error", time.Now())
		return err
	}

	dir := fmt.Sprintf("tv/%d", showID)
	season := &database.Season{ShowID: showID, SeasonNumber: number, Name: d.Name, Overview: d.Overview,
		Poster:    s.download(ctx, client, "w500", d.PosterPath, fmt.Sprintf("%s/season%02d", dir, number)),
		Status:    "fetched",
		FetchedAt: time.Now(), GuestPhotos: photos,
	}
	var episodes []database.Episode
	credits := map[int][]database.Credit{}
	for _, e := range d.Episodes {
		episodes = append(episodes, database.Episode{
			ShowID: showID, SeasonNumber: number, EpisodeNumber: e.EpisodeNumber, TMDBID: e.ID,
			Name: e.Name, Overview: e.Overview, AirDate: e.AirDate, Runtime: e.Runtime,
			Still:     s.download(ctx, client, "w300", e.StillPath, fmt.Sprintf("%s/s%02de%02d", dir, number, e.EpisodeNumber)),
			UpdatedAt: time.Now(),
		})
		c := crewCredits(e.Crew)
		for i, g := range e.GuestStars {
			if i >= guestsPerEpisode {
				break
			}
			c = append(c, database.Credit{Person: s.person(ctx, client, g, photos), Role: "guest", Character: g.Character, Order: g.Order})
		}
		credits[e.EpisodeNumber] = c
	}
	if err := s.db.SaveSeason(season, episodes, credits); err != nil {
		return err
	}
	if s.notify != nil && notifyPath != "" {
		s.notify(notifyPath)
	}
	return nil
}

// ensureMovieCollection fills in the collection of a movie stored before collections were (a light
// details request), and refreshes its collection when that's due.
func (s *Service) ensureMovieCollection(ctx context.Context, client *Client, m *database.Movie) (bool, error) {
	changed := false
	if m.CollectionID < 0 {
		ref, err := client.MovieCollection(ctx, m.TMDBID)
		if err != nil {
			return false, err
		}
		m.CollectionID = 0
		if ref != nil && ref.ID > 0 {
			m.CollectionID = ref.ID
		}
		if err := s.db.SetMovieCollection(m.TMDBID, m.CollectionID); err != nil {
			return false, err
		}
		changed = m.CollectionID > 0
	}
	if m.CollectionID > 0 {
		c, err := s.db.GetCollection(m.CollectionID)
		if err != nil {
			return changed, err
		}
		if !collectionFresh(c) {
			if err := s.ensureCollection(ctx, client, m.CollectionID); err != nil {
				return changed, err
			}
			changed = true
		}
	}
	return changed, nil
}

// ensureCollection fetches and stores a collection (its name, poster, backdrop and films with their
// posters) unless it's fresh.
func (s *Service) ensureCollection(ctx context.Context, client *Client, id int) error {
	existing, err := s.db.GetCollection(id)
	if err != nil || collectionFresh(existing) {
		return err
	}
	s.markActive(fmt.Sprintf("collection:%d", id), true)
	defer s.markActive(fmt.Sprintf("collection:%d", id), false)
	d, err := client.Collection(ctx, id)
	if err != nil {
		return err
	}
	dir := fmt.Sprintf("collection/%d", id)
	c := &database.Collection{TMDBID: id, Name: d.Name, Overview: d.Overview,
		Poster:    s.download(ctx, client, "w500", d.PosterPath, dir+"/poster"),
		Backdrop:  s.download(ctx, client, "w1280", d.BackdropPath, dir+"/backdrop"),
		UpdatedAt: time.Now()}
	for _, p := range d.Parts {
		c.Parts = append(c.Parts, database.CollectionPart{TMDBID: p.ID, Title: p.Title, ReleaseDate: p.ReleaseDate,
			Poster: s.download(ctx, client, "w342", p.PosterPath, fmt.Sprintf("%s/%d", dir, p.ID))})
	}
	return s.db.SaveCollection(c)
}

// collectionFresh reports whether a stored collection needs no refresh.
func collectionFresh(c *database.Collection) bool {
	return c != nil && time.Since(c.UpdatedAt) < refreshDetails && (c.Poster == "" || artworkPresent(c.Poster))
}

// movieFresh reports whether a stored movie needs no refresh: recent, with the Guide's rating looked
// up and its artwork on disk.
func movieFresh(m *database.Movie) bool {
	return m != nil && m.GuideInfo && time.Since(m.UpdatedAt) < refreshDetails && artworkPresent(m.Poster, m.Backdrop)
}

// showFresh is movieFresh for a show (the Guide's network and rating).
func showFresh(sh *database.Show) bool {
	return sh != nil && sh.GuideInfo && time.Since(sh.UpdatedAt) < refreshDetails && artworkPresent(sh.Poster, sh.Backdrop)
}

// artworkPresent reports whether every given (non-empty) artwork file exists.
func artworkPresent(rels ...string) bool {
	for _, rel := range rels {
		if rel == "" {
			continue
		}
		if _, err := os.Stat(filepath.Join(artworkDir(), filepath.FromSlash(rel))); err != nil {
			return false
		}
	}
	return true
}

// crewCredits keeps directors and writers, once per person and role.
func crewCredits(crew []Person) []database.Credit {
	var credits []database.Credit
	seen := map[string]bool{}
	for _, c := range crew {
		role := ""
		switch c.Job {
		case "Director":
			role = "director"
		case "Screenplay", "Writer", "Teleplay", "Story", "Novel", "Author":
			role = "writer"
		}
		key := role + ":" + strconv.Itoa(c.ID)
		if role == "" || seen[key] {
			continue
		}
		seen[key] = true
		credits = append(credits, database.Credit{Person: database.Person{TMDBID: c.ID, Name: c.Name}, Role: role, Order: len(credits)})
	}
	return credits
}

// person builds a credit's person, downloading their headshot when wanted and not yet stored.
func (s *Service) person(ctx context.Context, client *Client, p Person, headshot bool) database.Person {
	out := database.Person{TMDBID: p.ID, Name: p.Name}
	if !headshot || p.ProfilePath == "" {
		return out
	}
	if existing, err := s.db.PersonProfile(p.ID); err == nil && existing != "" {
		out.Profile = existing
		return out
	}
	out.Profile = s.download(ctx, client, "w185", p.ProfilePath, fmt.Sprintf("person/%d", p.ID))
	return out
}

// download saves a TMDB image under the artwork directory and returns its relative path, or ""
// if there is no image or it couldn't be fetched (metadata is still saved without it).
func (s *Service) download(ctx context.Context, client *Client, size, imagePath, relBase string) string {
	if imagePath == "" {
		return ""
	}
	rel := relBase + strings.ToLower(filepath.Ext(imagePath))
	if err := client.DownloadImage(ctx, size, imagePath, filepath.Join(artworkDir(), filepath.FromSlash(rel))); err != nil {
		log.Printf("[METADATA] Failed to download %s: %v", imagePath, err)
		return ""
	}
	return rel
}

// pickLogo chooses the best-rated logo in the configured language, else a language-neutral one.
func pickLogo(logos []Image, language string) string {
	lang := strings.SplitN(language, "-", 2)[0]
	best, bestScore := "", -1.0
	for _, l := range logos {
		score := l.VoteAverage
		switch {
		case l.Language != nil && *l.Language == lang:
			score += 100
		case l.Language == nil:
			score += 50
		default:
			continue
		}
		if score > bestScore {
			best, bestScore = l.FilePath, score
		}
	}
	return best
}

func genreList(genres []Genre) string {
	names := make([]string, 0, len(genres))
	for _, g := range genres {
		names = append(names, g.Name)
	}
	return strings.Join(names, ", ")
}

// SyncAll walks every typed library, schedules lookups for titles not yet matched, and removes
// metadata and artwork that no file uses any more. Only one sync runs at a time.
func (s *Service) SyncAll(ctx context.Context) {
	if s.tmdb() == nil || !s.syncing.CompareAndSwap(false, true) {
		return
	}
	defer s.syncing.Store(false)

	start := time.Now()
	complete := true
	var typed []config.MediaPath
	for _, lib := range config.GlobalConfig.Media.Paths {
		if lib.TMDB() {
			typed = append(typed, lib)
		}
	}
	s.syncJob.Begin(len(typed))
	s.syncQueued.Store(0)
	failed := 0
	for _, lib := range typed {
		if !s.syncJob.Wait(ctx, nil) { // held while paused
			complete = false
			break
		}
		if err := s.syncLibrary(ctx, lib); err != nil {
			complete = false
			failed++
			log.Printf("[METADATA] Sync of %q failed: %v", lib.Name, err)
		}
		s.syncJob.Step(1)
	}
	// Only prune artwork after every library was walked, or titles in an unreadable library
	// would lose theirs.
	if complete {
		s.cleanupArtwork()
	}
	log.Printf("[METADATA] Library sync finished in %s", time.Since(start).Round(time.Second))
	result := fmt.Sprintf("%d title(s) queued for lookup", s.syncQueued.Load())
	if failed > 0 {
		result += fmt.Sprintf("; %d library(ies) couldn't be read", failed)
	}
	s.syncJob.End(result)
}

func (s *Service) syncLibrary(ctx context.Context, lib config.MediaPath) error {
	// Files by folder, a folder on several of the library's disks counted as one (config.MergedPath).
	filesByFolder := map[string][]string{}
	read := 0
	var readErr error
	several := len(lib.Folders) > 1
	for _, root := range lib.Roots() {
		if _, err := media.StatWaking(root); err != nil {
			readErr = err
			continue // one of several folders missing: the library has the others'
		}
		read++
		if err := s.walkLibraryFolder(ctx, lib, root, several, filesByFolder); err != nil {
			return err
		}
	}
	if read == 0 {
		if readErr == nil {
			readErr = fmt.Errorf("%s has no folder", lib.Name)
		}
		return readErr
	}
	return s.syncFolders(lib, filesByFolder)
}

// walkLibraryFolder adds the videos in one of lib's folders to filesByFolder.
func (s *Service) walkLibraryFolder(ctx context.Context, lib config.MediaPath, root string, several bool, filesByFolder map[string][]string) error {
	return filepath.WalkDir(root, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return nil // unreadable entries are skipped, not fatal
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if path != root && skipEntry(d) {
			if d.IsDir() {
				return filepath.SkipDir
			}
			return nil
		}
		if d.IsDir() && path != root {
			if _, other := config.OtherLibrary(path, lib); other {
				return filepath.SkipDir // a library of its own inside this one's folder: its titles are its own
			}
		}
		if !d.IsDir() && config.IsVideo(path) {
			if several && config.ShadowedBy(path) != "" {
				return nil // an earlier folder has this file: that one's the library's
			}
			folder := filepath.Dir(path)
			if several {
				folder = config.MergedPath(folder)
			}
			filesByFolder[folder] = append(filesByFolder[folder], path)
		}
		return nil
	})
}

// syncFolders records lib's titles from its videos by folder and queues their lookups.
func (s *Service) syncFolders(lib config.MediaPath, filesByFolder map[string][]string) error {
	keepKeys, keepFolders := map[string]bool{}, map[string]bool{}
	keepFiles := map[string]bool{}
	mappings := s.loadEpisodeMappings(lib.ID)
	refs := map[string]Ref{}
	fallbacks := map[string]*Ref{}
	seasons := map[string]map[int]bool{}
	notifyPaths := map[string]string{}

	showKeyCounts := map[string]map[string]int{} // tv: show folder -> episode key -> count
	index := newLibraryIndex()
	otherByShowFolder := map[string][]string{} // tv: non-episode files, by show folder
	folderKeys := map[string]string{}          // movies: a folder (client path) whose videos are all one movie -> its key
	setMovieFolder := func(folder string, files []string) error {
		key := movieFolderKey(lib, files)
		if key == "" || config.IsLibraryRoot(folder) {
			return nil
		}
		folderKeys[clientPath(folder)], keepFolders[clientPath(folder)] = key, true
		return s.setFolderKey(lib, folder, lib.Type, key)
	}
	if lib.Type == config.LibraryTypeMovie { // first, for the extras to find theirs
		for folder, files := range filesByFolder {
			if err := setMovieFolder(folder, withoutExtras(files)); err != nil {
				return err
			}
		}
	}
	for folder, files := range filesByFolder {
		if lib.Type == config.LibraryTypeMovie {
			var titles []string
			for _, f := range files {
				if within, ok := looksLikeExtra(f); ok {
					if owner, key := extraOwner(within, folderKeys); key != "" {
						if !isSample(f) { // (samples show only in folder view)
							index.other[key] = append(index.other[key], f)
							index.groups[f] = extraGroup(owner, f)
						}
						continue
					}
					if isTrailer(f) {
						continue // of nothing here
					}
				}
				titles = append(titles, f)
			}
			if len(titles) > 0 && len(withoutExtras(files)) == 0 { // named like extras, but there's nothing they go with
				if err := setMovieFolder(folder, titles); err != nil {
					return err
				}
			}
			files = titles
		}
		for _, f := range files {
			ref, ok := ResolveFile(lib, f)
			// Only episodes name a show; other TV files (extras, "Week 3" recordings) don't.
			if !ok || (lib.Type == config.LibraryTypeTV && !ref.IsEpisode) {
				if extra, ok := ExtraRef(lib, f); ok {
					keepKeys[extra.Key] = true // keeps a manual fix of this file
				}
				if show := ShowFolderOf(lib, f); lib.Type == config.LibraryTypeTV && show != "" && show != f {
					if isSample(f) {
						continue
					}
					otherByShowFolder[show] = append(otherByShowFolder[show], f)
				} else {
					index.unmatched = append(index.unmatched, f)
				}
				continue
			}
			index.files[ref.Key] = append(index.files[ref.Key], f)
			keepKeys[ref.Key] = true
			if _, seen := refs[ref.Key]; !seen {
				refs[ref.Key] = ref
				notifyPaths[ref.Key] = f
				if alt, ok := fallbackFor(lib, f, ref); ok {
					fallbacks[ref.Key] = &alt
				}
			}
			if ref.IsEpisode {
				if seasons[ref.Key] == nil {
					seasons[ref.Key] = map[int]bool{}
				}
				keepFiles[clientPath(f)] = true
				// Fetch the TMDB season the file is shown as (manual fixes included).
				mappedSeason, _, _ := mappings.apply(ref, f)
				seasons[ref.Key][mappedSeason] = true
				if show := ShowFolderOf(lib, f); show != "" && show != f {
					if showKeyCounts[show] == nil {
						showKeyCounts[show] = map[string]int{}
					}
					showKeyCounts[show][ref.Key]++
				}
			}
		}
	}
	// Each TV show folder stands for the show most of its episodes name.
	for show, counts := range showKeyCounts {
		keepFolders[clientPath(show)] = true
		key := mostCommonKey(counts)
		if err := s.setFolderKey(lib, show, lib.Type, key); err != nil {
			return err
		}
		index.other[key] = append(index.other[key], otherByShowFolder[show]...)
		for _, f := range otherByShowFolder[show] {
			index.groups[f] = extraGroup(clientPath(show), f)
		}
		delete(otherByShowFolder, show)
	}
	for _, files := range otherByShowFolder { // show folders without any episodes
		index.unmatched = append(index.unmatched, files...)
	}
	s.mu.Lock()
	s.indexes[lib.ID], s.staleIndex[lib.ID] = index, false
	s.mu.Unlock()

	if err := s.db.PruneLibraryMetadata(lib.Type, lib.ID, keepKeys, keepFolders); err != nil {
		return err
	}
	if lib.Type == config.LibraryTypeTV {
		if err := s.db.PruneEpisodeOverrides(lib.ID, keepFiles); err != nil {
			return err
		}
	}

	queued := 0
	for key, ref := range refs {
		l := &database.Lookup{Kind: ref.Kind, LibraryID: lib.ID, QueryKey: key, QueryTitle: ref.Title,
			QueryYear: ref.Year, QueryCountry: ref.Country}
		var seasonList []int
		for n := range seasons[key] {
			seasonList = append(seasonList, n)
		}
		if !s.needsWork(l, seasonList) {
			continue
		}
		s.enqueue(job{lookup: l, seasons: seasonList, notifyPath: notifyPaths[key], fallback: fallbacks[key]})
		queued++
	}
	log.Printf("[METADATA] %s: %d titles on disk, %d queued for lookup", lib.Name, len(refs), queued)
	s.syncQueued.Add(int64(queued))
	return nil
}

// needsWork reports whether a title (or one of its seasons) is missing or due for a retry, so a
// sync doesn't queue thousands of no-op jobs.
func (s *Service) needsWork(l *database.Lookup, seasons []int) bool {
	existing, err := s.db.GetLookup(l.Kind, l.LibraryID, l.QueryKey)
	if err != nil || existing == nil {
		return true
	}
	if existing.Status != "matched" {
		return !existing.Manual && due(existing.Status, existing.AttemptedAt)
	}
	if existing.MatchKind() == config.LibraryTypeMovie {
		m, err := s.db.GetMovie(existing.TMDBID)
		if err != nil || !movieFresh(m) || m.CollectionID < 0 {
			return true
		}
		if m.CollectionID > 0 {
			c, err := s.db.GetCollection(m.CollectionID)
			return err != nil || !collectionFresh(c)
		}
		return false
	}
	if sh, err := s.db.GetShow(existing.TMDBID); err != nil || !showFresh(sh) {
		return true
	}
	for _, n := range seasons {
		season, err := s.db.GetSeason(existing.TMDBID, n)
		if err != nil || season == nil {
			return true
		}
		if season.Status == "fetched" && (time.Since(season.FetchedAt) > refreshDetails || !season.GuestPhotos && recognizesActors(l.LibraryID)) {
			return true
		}
		if season.Status != "fetched" && due(season.Status, season.FetchedAt) {
			return true
		}
	}
	return false
}

// rememberNotTitle is how long a folder found to hold no movie or show is skipped by
// browse-time discovery. A sync re-checks every folder regardless.
const rememberNotTitle = 10 * time.Minute

// DiscoverFolder schedules a background check of a folder no sync has recorded (new or renamed
// since): a movie folder holding videos of one title, or a TV show folder whose season folders
// hold episodes. If it qualifies, it is looked up. Browsing never waits for it.
func (s *Service) DiscoverFolder(lib config.MediaPath, folder string) {
	s.mu.Lock()
	checked, seen := s.notTitleFolders[folder]
	s.mu.Unlock()
	if seen && time.Since(checked) < rememberNotTitle {
		return
	}
	s.enqueue(job{discoverLib: &lib, discoverFolder: folder})
}

func (s *Service) runDiscover(lib config.MediaPath, folder string) error {
	var jobs []job
	var err error
	if lib.Type == config.LibraryTypeTV {
		jobs, err = s.discoverShow(lib, folder)
	} else {
		jobs, err = s.discoverMovies(lib, folder)
	}
	if err != nil {
		return err
	}
	s.mu.Lock()
	if len(jobs) == 0 {
		s.notTitleFolders[folder] = time.Now()
	} else {
		s.staleIndex[lib.ID] = true // new files: Library view rebuilds its index
	}
	s.mu.Unlock()
	for _, j := range jobs {
		s.enqueue(j)
	}
	return nil
}

// discoverMovies looks up every video directly in a movie-library folder (each by its own file
// name), and records the folder as a movie folder when they are all the same title.
func (s *Service) discoverMovies(lib config.MediaPath, folder string) ([]job, error) {
	videos, err := videosIn(folder)
	if err != nil || len(videos) == 0 {
		return nil, err
	}
	if titles := withoutExtras(videos); len(titles) > 0 {
		videos = titles // its extras go with it
	} else if _, extra := s.extraRef(lib, videos[0]); extra {
		return nil, nil // a movie's extras
	}
	if key := movieFolderKey(lib, videos); key != "" {
		if err := s.setFolderKey(lib, folder, lib.Type, key); err != nil {
			return nil, err
		}
	}
	var jobs []job
	seen := map[string]bool{}
	for _, v := range videos {
		ref, ok := ResolveFile(lib, v)
		if !ok || seen[ref.Key] {
			continue
		}
		seen[ref.Key] = true
		j := lookupJob(ref, v, nil)
		if alt, ok := fallbackFor(lib, v, ref); ok {
			j.fallback = &alt
		}
		jobs = append(jobs, j)
	}
	return jobs, nil
}

// discoverShow checks a TV show folder, and its immediate subfolders (season folders), for
// episode files.
// discoverShow looks up the shows named by the episode files in a TV show folder and its
// immediate subfolders (season folders), and records the folder as the most common one.
func (s *Service) discoverShow(lib config.MediaPath, folder string) ([]job, error) {
	// The show's folder on each of the library's disks that has it.
	var folders []string
	read := false
	var readErr error
	for _, dir := range sameFolders(folder) {
		if err := media.NotAnswering("open", dir); err != nil {
			readErr = err
			continue
		}
		entries, err := os.ReadDir(dir)
		if err != nil {
			readErr = err
			continue
		}
		read = true
		folders = append(folders, dir)
		for _, e := range entries {
			if e.IsDir() && !skipEntry(e) {
				folders = append(folders, filepath.Join(dir, e.Name()))
			}
		}
	}
	if !read {
		return nil, readErr
	}
	shows := newShowCollector()
	for _, f := range folders {
		videos, _ := videosIn(f)
		for _, v := range videos {
			if ref, ok := ResolveFile(lib, v); ok && ref.IsEpisode {
				shows.add(lib, v, ref)
			}
		}
	}
	if len(shows.refs) == 0 {
		return nil, nil
	}
	if err := s.setFolderKey(lib, folder, lib.Type, mostCommonKey(shows.counts)); err != nil {
		return nil, err
	}
	return shows.jobs(), nil
}

// showCollector gathers the shows, seasons and fallbacks seen among a folder's episodes.
type showCollector struct {
	refs      map[string]Ref
	seasons   map[string]map[int]bool
	counts    map[string]int
	files     map[string]string
	fallbacks map[string]*Ref
}

func newShowCollector() *showCollector {
	return &showCollector{refs: map[string]Ref{}, seasons: map[string]map[int]bool{}, counts: map[string]int{},
		files: map[string]string{}, fallbacks: map[string]*Ref{}}
}

func (c *showCollector) add(lib config.MediaPath, file string, ref Ref) {
	if _, seen := c.refs[ref.Key]; !seen {
		c.refs[ref.Key], c.files[ref.Key] = ref, file
		c.seasons[ref.Key] = map[int]bool{}
		if alt, ok := fallbackFor(lib, file, ref); ok {
			c.fallbacks[ref.Key] = &alt
		}
	}
	c.seasons[ref.Key][ref.Season] = true
	c.counts[ref.Key]++
}

func (c *showCollector) jobs() []job {
	var jobs []job
	for key, ref := range c.refs {
		var seasons []int
		for n := range c.seasons[key] {
			seasons = append(seasons, n)
		}
		j := lookupJob(ref, c.files[key], seasons)
		j.fallback = c.fallbacks[key]
		jobs = append(jobs, j)
	}
	return jobs
}

func lookupJob(ref Ref, notifyPath string, seasons []int) job {
	l := &database.Lookup{Kind: ref.Kind, LibraryID: ref.LibraryID, QueryKey: ref.Key,
		QueryTitle: ref.Title, QueryYear: ref.Year, QueryCountry: ref.Country}
	return job{lookup: l, seasons: seasons, notifyPath: notifyPath}
}

// sameFolders is a folder as it is on each of its library's disks (the same place below each folder of
// the library), the first first; just folder for a library of one folder.
func sameFolders(folder string) []string {
	client, ok := config.ClientPath(folder)
	if !ok {
		return []string{folder}
	}
	if paths, _, ok := config.DiskPaths(client); ok && len(paths) > 1 {
		return paths
	}
	return []string{folder}
}

// videosIn lists the video files directly inside folder.
func videosIn(folder string) ([]string, error) {
	if err := media.NotAnswering("open", folder); err != nil {
		return nil, err
	}
	entries, err := os.ReadDir(folder)
	if err != nil {
		return nil, err
	}
	var videos []string
	for _, e := range entries {
		if !e.IsDir() && !skipEntry(e) && config.IsVideo(filepath.Join(folder, e.Name())) && config.ShadowedBy(filepath.Join(folder, e.Name())) == "" {
			videos = append(videos, filepath.Join(folder, e.Name()))
		}
	}
	return videos, nil
}

// fallbackFor returns a second title to search when the primary one finds nothing:
//   - movies: the file's folder name (files are matched by their own name first)
//   - tv: whichever of the episode file's show name and its folder's show name the lookup
//     didn't use
func fallbackFor(lib config.MediaPath, file string, ref Ref) (Ref, bool) {
	root := libraryRoot(lib, file)
	var alt Ref
	switch lib.Type {
	case config.LibraryTypeMovie:
		parent := filepath.Dir(file)
		if parent == root {
			return Ref{}, false
		}
		title, year := ParseTitleYear(filepath.Base(parent))
		alt = Ref{Kind: lib.Type, LibraryID: lib.ID, Key: LookupKey(title, year), Title: title, Year: year}
	case config.LibraryTypeTV:
		primary, fallback, ok := episodeShow(lib, root, file)
		switch {
		case !ok:
			return Ref{}, false
		case primary.Key != ref.Key:
			// ref came from the show folder (discovery): the episode's own resolution is the fallback
			alt = *primary
		case fallback != nil:
			alt = *fallback
		default:
			return Ref{}, false
		}
	default:
		return Ref{}, false
	}
	if alt.Title == "" || NormalizeTitle(alt.Title) == NormalizeTitle(ref.Title) {
		return Ref{}, false
	}
	return alt, true
}

// movieFolderKey returns the lookup key of a folder whose videos are all the same title (by file
// name), so the folder can show that movie. Folders of different titles return "".
func movieFolderKey(lib config.MediaPath, files []string) string {
	key := ""
	for _, f := range files {
		ref, ok := ResolveFile(lib, f)
		if !ok || (key != "" && ref.Key != key) {
			return ""
		}
		key = ref.Key
	}
	return key
}

// cleanupArtwork removes movies and shows no file is matched to any more: their artwork folders
// and their records (so matching one again later re-downloads everything).
func (s *Service) cleanupArtwork() {
	for _, kind := range []string{config.LibraryTypeMovie, config.LibraryTypeTV} {
		matched, err := s.db.MatchedTMDBIDs(kind)
		if err != nil {
			log.Printf("[METADATA] Artwork cleanup skipped: %v", err)
			return
		}
		// Candidates: artwork folders on disk and stored records.
		unused := map[int]bool{}
		dir := filepath.Join(artworkDir(), kind)
		if entries, err := os.ReadDir(dir); err == nil {
			for _, e := range entries {
				if id, err := strconv.Atoi(e.Name()); err == nil && e.IsDir() && !matched[id] {
					unused[id] = true
				}
			}
		}
		if ids, err := s.db.TitleIDs(kind); err == nil {
			for _, id := range ids {
				if !matched[id] {
					unused[id] = true
				}
			}
		}

		removed := 0
		for id := range unused {
			s.mu.Lock()
			busy := s.active[fmt.Sprintf("%s:%d", kind, id)]
			s.mu.Unlock()
			if busy {
				continue
			}
			if err := os.RemoveAll(filepath.Join(dir, strconv.Itoa(id))); err != nil {
				continue
			}
			if err := s.db.DeleteTitle(kind, id); err != nil {
				log.Printf("[METADATA] Failed to remove %s %d: %v", kind, id, err)
				continue
			}
			removed++
		}
		if removed > 0 {
			log.Printf("[METADATA] Removed %d unused %s titles and their artwork", removed, kind)
		}
	}
	// Collections no stored movie belongs to any more
	if ids, err := s.db.UnusedCollections(); err == nil {
		for _, id := range ids {
			s.mu.Lock()
			busy := s.active[fmt.Sprintf("collection:%d", id)]
			s.mu.Unlock()
			if busy {
				continue
			}
			if err := os.RemoveAll(filepath.Join(artworkDir(), "collection", strconv.Itoa(id))); err == nil {
				s.db.DeleteCollection(id)
			}
		}
	}
}
