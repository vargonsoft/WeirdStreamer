package metadata

import (
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/models"
)

// ArtworkURL turns an artwork-relative path into the URL clients load it from. The ?v= changes
// when the record is refreshed, so client image caches pick up new artwork.
func ArtworkURL(rel string, updated time.Time) string {
	if rel == "" {
		return ""
	}
	return "/artwork/" + rel + "?v=" + strconv.FormatInt(updated.Unix(), 36)
}

// describer resolves refs to metadata, caching records for the duration of one request.
type describer struct {
	s        *Service
	shows    map[int]*database.Show
	lookups  map[string]*database.Lookup
	mappings map[string]episodeMappings // by library ID
}

func (s *Service) newDescriber() *describer {
	return &describer{s: s, shows: map[int]*database.Show{}, lookups: map[string]*database.Lookup{},
		mappings: map[string]episodeMappings{}}
}

// mapped applies manual episode fixes to a TV ref (episode file or season folder).
func (d *describer) mapped(ref Ref, path string) (season, episode int) {
	m, ok := d.mappings[ref.LibraryID]
	if !ok {
		m = d.s.loadEpisodeMappings(ref.LibraryID)
		d.mappings[ref.LibraryID] = m
	}
	season, episode, _ = m.apply(ref, path)
	return season, episode
}

// Annotate attaches metadata to a browse listing of folder (an absolute path in lib), and
// schedules lookups for anything not looked up yet.
func (s *Service) Annotate(lib config.MediaPath, folder string, dirs []models.Directory, items []models.MediaItem) {
	if !lib.TMDB() {
		return
	}
	folders := []string{folder}
	for _, d := range dirs {
		folders = append(folders, filepath.Join(folder, d.Name))
	}
	if lib.Type == config.LibraryTypeTV {
		folders = append(folders, ShowFolderOf(lib, folder))
	}
	folderKeys, err := s.folderKeys(lib, folders)
	if err != nil {
		return
	}

	d := s.newDescriber()
	for i := range dirs {
		path := filepath.Join(folder, dirs[i].Name)
		key := folderKeyFor(lib, path, folderKeys)
		if s.needsDiscovery(lib, path, key) {
			// New or renamed since the last sync: check its contents in the background.
			s.DiscoverFolder(lib, path)
			continue
		}
		if ref, ok := ResolveFolder(lib, path, key); ok {
			dirs[i].Metadata = d.summary(ref, path, true)
			dirs[i].Fixable = true
		}
	}
	for i := range items {
		if items[i].Type != "video" {
			continue
		}
		if md := d.extraSummary(lib, items[i].Path); md != nil {
			items[i].Metadata = md
		} else if _, extra := s.extraRef(lib, items[i].Path); extra {
			items[i].Metadata = d.extraOf(lib, items[i].Path)
		} else if ref, ok := ResolveFile(lib, items[i].Path); ok {
			items[i].Metadata = d.summary(ref, items[i].Path, false)
		}
	}
}

// Details returns the full metadata for a file or folder in lib, or nil if none is known.
func (s *Service) Details(lib config.MediaPath, path string, isDir bool) (*models.MediaDetails, error) {
	keys, err := s.folderKeys(lib, []string{path, ShowFolderOf(lib, path)})
	if err != nil {
		return nil, err
	}
	var ref Ref
	var ok, isExtra bool
	if isDir {
		ref, ok = ResolveFolder(lib, path, folderKeyFor(lib, path, keys))
	} else {
		ref, ok = ResolveFile(lib, path)
		if owner, found := s.extraRef(lib, path); found {
			ref, ok, isExtra = owner, true, true
		}
		if extra, found := ExtraRef(lib, path); found {
			if l, err := s.db.GetLookup(extra.Kind, extra.LibraryID, extra.Key); err == nil && l != nil && l.Status == "matched" {
				ref, ok, isExtra = extra, true, false // a TV-library file matched by hand to a movie
			}
		}
	}
	if !ok {
		return nil, nil
	}
	d := s.newDescriber()
	var summary *models.ItemMetadata
	if isExtra {
		summary = d.extraOf(lib, path) // with its title's credits
	} else {
		summary = d.summary(ref, path, isDir)
	}
	if summary == nil {
		return nil, nil
	}
	details := &models.MediaDetails{ItemMetadata: *summary}

	var owner string
	switch summary.Kind {
	case "movie":
		m, err := s.db.GetMovie(summary.TMDBID)
		if err != nil || m == nil {
			return details, err
		}
		details.Tagline, details.Genres, details.ReleaseDate, details.IMDBID = m.Tagline, splitGenres(m.Genres), m.ReleaseDate, m.IMDBID
		owner = database.MovieOwner(m.TMDBID)
	case "show", "season":
		sh := d.show(summary.TMDBID)
		if sh == nil {
			return details, nil
		}
		details.Tagline, details.Genres, details.ReleaseDate, details.IMDBID = sh.Tagline, splitGenres(sh.Genres), sh.FirstAirDate, sh.IMDBID
		owner = database.ShowOwner(sh.TMDBID)
	case "episode":
		owner = database.EpisodeOwner(summary.TMDBID, *summary.Season, *summary.Episode)
		if sh := d.show(summary.TMDBID); sh != nil {
			details.Genres, details.IMDBID = splitGenres(sh.Genres), sh.IMDBID
			// Episodes list guest stars; the regular cast and creators come from the show.
			if err := s.addCredits(details, database.ShowOwner(sh.TMDBID), "cast", "creator"); err != nil {
				return nil, err
			}
		}
	}
	return details, s.addCredits(details, owner)
}

// addCredits appends owner's credits to details, optionally limited to some roles.
func (s *Service) addCredits(details *models.MediaDetails, owner string, roles ...string) error {
	credits, err := s.db.Credits(owner)
	if err != nil {
		return err
	}
	for _, c := range credits {
		if len(roles) > 0 && !contains(roles, c.Role) {
			continue
		}
		info := models.CreditInfo{TMDBID: c.Person.TMDBID, Name: c.Person.Name, Character: c.Character}
		if c.Person.Profile != "" {
			info.Profile = "/artwork/" + c.Person.Profile
		}
		switch c.Role {
		case "cast":
			details.Cast = append(details.Cast, info)
		case "guest":
			details.GuestStars = append(details.GuestStars, info)
		case "director":
			details.Directors = append(details.Directors, info)
		case "writer":
			details.Writers = append(details.Writers, info)
		case "creator":
			details.Creators = append(details.Creators, info)
		}
	}
	return nil
}

// summary returns ref's metadata, scheduling a lookup (or season fetch) when it is missing.
func (d *describer) summary(ref Ref, path string, isDir bool) *models.ItemMetadata {
	l := d.lookup(ref)
	if l == nil || (l.Status != "matched" && !l.Manual && due(l.Status, l.AttemptedAt)) {
		// Folders are looked up through their files (sync or discovery), which name the title.
		if !isDir {
			d.s.EnqueueRef(ref, path)
		}
		return nil
	}
	if l.Status != "matched" {
		return nil
	}

	if l.MatchKind() == config.LibraryTypeMovie {
		m, err := d.s.db.GetMovie(l.TMDBID)
		if err != nil || m == nil {
			d.s.EnqueueRef(ref, path)
			return nil
		}
		return &models.ItemMetadata{Kind: "movie", TMDBID: m.TMDBID, Title: m.Title, Year: m.Year,
			Overview: m.Overview, Runtime: m.Runtime,
			Poster: ArtworkURL(m.Poster, m.UpdatedAt), Backdrop: ArtworkURL(m.Backdrop, m.UpdatedAt), Logo: ArtworkURL(m.Logo, m.UpdatedAt)}
	}

	sh := d.show(l.TMDBID)
	if sh == nil {
		d.s.EnqueueRef(ref, path)
		return nil
	}
	show := &models.ItemMetadata{Kind: "show", TMDBID: sh.TMDBID, Title: sh.Name, Year: sh.Year,
		Overview: sh.Overview, Runtime: sh.Runtime,
		Poster: ArtworkURL(sh.Poster, sh.UpdatedAt), Backdrop: ArtworkURL(sh.Backdrop, sh.UpdatedAt), Logo: ArtworkURL(sh.Logo, sh.UpdatedAt)}
	if ref.Kind == config.LibraryTypeMovie {
		return show // a movie library's title matched to a TV show (a TV movie): the show as a whole
	}

	switch {
	case isDir && !isSeasonDir(path):
		return show
	case isDir:
		season, _ := d.mapped(ref, path)
		show.Kind, show.ShowTitle, show.Season = "season", sh.Name, &season
		if s, err := d.s.db.GetSeason(sh.TMDBID, season); err == nil && s != nil && s.Status == "fetched" {
			if s.Name != "" {
				show.Title = s.Name
			}
			if s.Overview != "" {
				show.Overview = s.Overview
			}
			if s.Poster != "" {
				show.Poster = ArtworkURL(s.Poster, s.FetchedAt)
			}
		} else {
			d.s.enqueueSeason(sh.TMDBID, season, path)
		}
		return show
	case !ref.IsEpisode:
		return nil
	}

	season, episode := d.mapped(ref, path)
	e, err := d.s.db.GetEpisode(sh.TMDBID, season, episode)
	if err != nil || e == nil {
		d.s.enqueueSeason(sh.TMDBID, season, path)
		return nil
	}
	return &models.ItemMetadata{Kind: "episode", TMDBID: sh.TMDBID, Title: e.Name, Year: sh.Year,
		Overview: e.Overview, Runtime: e.Runtime, AirDate: e.AirDate, ShowTitle: sh.Name,
		Season: &season, Episode: &episode,
		Poster: show.Poster, Backdrop: show.Backdrop, Logo: show.Logo, Still: ArtworkURL(e.Still, e.UpdatedAt)}
}

// extraSummary returns the movie a TV-library file that isn't an episode was matched to by hand,
// or nil.
func (d *describer) extraSummary(lib config.MediaPath, path string) *models.ItemMetadata {
	ref, ok := ExtraRef(lib, path)
	if !ok {
		return nil
	}
	if l := d.lookup(ref); l == nil || l.Status != "matched" {
		return nil
	}
	return d.summary(ref, path, false)
}

func isSeasonDir(path string) bool {
	_, ok := ParseSeasonFolder(filepath.Base(path))
	return ok
}

func (d *describer) lookup(ref Ref) *database.Lookup {
	key := ref.Kind + "|" + ref.Key
	if l, ok := d.lookups[key]; ok {
		return l
	}
	l, err := d.s.db.GetLookup(ref.Kind, ref.LibraryID, ref.Key)
	if err != nil {
		return nil
	}
	d.lookups[key] = l
	return l
}

func (d *describer) show(id int) *database.Show {
	if sh, ok := d.shows[id]; ok {
		return sh
	}
	sh, _ := d.s.db.GetShow(id)
	d.shows[id] = sh
	return sh
}

// folderKeyFor picks the recorded key that applies to a folder: its own for movie folders, its
// show folder's for TV folders.
func folderKeyFor(lib config.MediaPath, path string, keys map[string]string) string {
	if lib.Type == config.LibraryTypeTV {
		return keys[ShowFolderOf(lib, path)]
	}
	return keys[path]
}

// needsDiscovery reports whether a folder in a browse listing is unknown: a movie folder or TV
// show folder no sync or discovery has recorded (new or renamed since).
func (s *Service) needsDiscovery(lib config.MediaPath, path, folderKey string) bool {
	if folderKey != "" {
		return false
	}
	if lib.Type == config.LibraryTypeTV {
		// Season folders belong to their show folder, which is discovered as a whole.
		return ShowFolderOf(lib, path) == path
	}
	return true
}

// enqueueSeason schedules a season fetch unless one was tried recently.
func (s *Service) enqueueSeason(showID, season int, path string) {
	if existing, err := s.db.GetSeason(showID, season); err == nil && existing != nil && existing.Status != "fetched" &&
		!due(existing.Status, existing.FetchedAt) {
		return
	}
	s.enqueue(job{showID: showID, season: season, notifyPath: path})
}

func splitGenres(genres string) []string {
	if genres == "" {
		return nil
	}
	return strings.Split(genres, ", ")
}

func contains(list []string, v string) bool {
	for _, s := range list {
		if s == v {
			return true
		}
	}
	return false
}
