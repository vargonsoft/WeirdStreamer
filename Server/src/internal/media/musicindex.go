package media

import (
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"unicode"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/models"
)

// A music library's albums, artists and genres, grouped from its tracks' tags (docs/MUSIC.md). Kept
// in memory per library and built again when music_tracks changes (database.MusicVersion) or the
// library's folders do. IDs are hashes of what they're grouped by, so they stay the same across builds
// and restarts.

// MusicAlbum is an album: a folder's tracks (its disc folders' too) with the same album name.
type MusicAlbum struct {
	ID           string
	Title        string
	Artist       string // the album artist: the tag, else the tracks' one artist, else Various Artists
	ArtistID     string
	Year         int
	Genres       []string
	Compilation  bool
	Dir          string // disk path of the album's folder
	Tracks       []*models.MusicTrack
	AddedAt      int64 // the newest track's arrival
	Duration     float64
	MBAlbumID    string
	MBGroupID    string
	ArtistMBID   string // its artist's MusicBrainz ID: the release's one credited artist, else the tags'
	Cover        string // disk path of its picture: a cover image, else a track with one embedded; "" none
	CoverVersion string // changes when the picture does (for ?v=)

	Folder     string // client path of its folder, and its tags' album name: how its match is stored
	TagTitle   string
	MatchState string // its match's state (database.MusicMatched…), "" not looked up yet
	ReleaseID  string // its MusicBrainz release, when matched
}

// MatchKey is how the album's match is stored (database.MusicMatch's Folder and Album).
func (a *MusicAlbum) MatchKey() [2]string { return [2]string{a.Folder, fold(a.TagTitle)} }

// MusicArtist is an album artist and their albums, oldest first.
type MusicArtist struct {
	ID     string
	Name   string
	Albums []*MusicAlbum
	MBID   string // their MusicBrainz ID, the one most of their albums give; "" none
	// Their photo (ArtistPhotos): an artist.* picture in their folder, else the one found online; "" none
	Photo        string // disk path
	PhotoVersion string // changes when the photo does (for ?v=)
	PhotoCredit  string // the credit line a Wikimedia Commons photo needs
}

// MusicGenre is a genre and its albums.
type MusicGenre struct {
	ID     string
	Name   string
	Albums []*MusicAlbum
}

// MusicIndex is one music library's grouping.
type MusicIndex struct {
	Albums  []*MusicAlbum  // by artist, year and title
	Artists []*MusicArtist // by name
	Genres  []*MusicGenre  // by name
	Tracks  []*models.MusicTrack

	albums  map[string]*MusicAlbum
	artists map[string]*MusicArtist
	genres  map[string]*MusicGenre
	albumOf map[string]*MusicAlbum // by track disk path
}

// Album is the album with id, nil when there's none.
func (x *MusicIndex) Album(id string) *MusicAlbum { return x.albums[id] }

// Artist is the artist with id, nil when there's none.
func (x *MusicIndex) Artist(id string) *MusicArtist { return x.artists[id] }

// Genre is the genre with id, nil when there's none.
func (x *MusicIndex) Genre(id string) *MusicGenre { return x.genres[id] }

// AlbumOf is the album holding the track at disk path, nil when it's not in this library.
func (x *MusicIndex) AlbumOf(path string) *MusicAlbum { return x.albumOf[path] }

// Track is the track at disk path, nil when it's not in this library.
func (x *MusicIndex) Track(path string) *models.MusicTrack {
	if a := x.albumOf[path]; a != nil {
		for _, t := range a.Tracks {
			if t.Path == path {
				return t
			}
		}
	}
	return nil
}

// MusicCoverURL is the address of an album's picture (GET /api/music/cover), which changes with it.
func MusicCoverURL(libraryID string, a *MusicAlbum) string {
	return "/api/music/cover?lib=" + url.QueryEscape(libraryID) + "&id=" + a.ID + "&v=" + a.CoverVersion
}

// MusicArtistPhotoURL is the address of an artist's photo, through the cover endpoint (so the apps size it alike).
func MusicArtistPhotoURL(libraryID string, ar *MusicArtist) string {
	return "/api/music/cover?lib=" + url.QueryEscape(libraryID) + "&artist=" + ar.ID + "&v=" + ar.PhotoVersion
}

// VariousArtists is the album artist of an album whose tracks have different artists and no album
// artist tag.
const VariousArtists = "Various Artists"

// MusicIndexes keeps each music library's index.
type MusicIndexes struct {
	db    *database.DB
	mu    sync.Mutex
	cache map[string]cachedMusicIndex
}

type cachedMusicIndex struct {
	version int64
	folders string
	index   *MusicIndex
}

// NewMusicIndexes keeps music libraries' indexes from db.
func NewMusicIndexes(db *database.DB) *MusicIndexes {
	return &MusicIndexes{db: db, cache: map[string]cachedMusicIndex{}}
}

// For is lib's index, built again when its tracks or folders changed.
func (m *MusicIndexes) For(lib config.MediaPath) (*MusicIndex, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	version, folders := m.db.MusicVersion(), strings.Join(lib.Roots(), "\x00")
	if c, ok := m.cache[lib.ID]; ok && c.version == version && c.folders == folders {
		return c.index, nil
	}
	tracks, err := m.db.MusicTracksUnder(lib.Roots())
	if err != nil {
		return nil, err
	}
	images, err := m.db.ImagesUnder(lib.Roots())
	if err != nil {
		return nil, err
	}
	keep := tracks[:0]
	for _, t := range tracks {
		if config.InLibrary(t.Path, lib) { // not a library inside this one's folder
			keep = append(keep, t)
		}
	}
	matches, err := m.matchesFor(lib)
	if err != nil {
		return nil, err
	}
	photos, err := m.db.MusicArtistPhotos()
	if err != nil {
		return nil, err
	}
	x := BuildMusicIndex(keep, images, matches, photos)
	m.cache[lib.ID] = cachedMusicIndex{version, folders, x}
	return x, nil
}

// matchesFor loads the matches of lib's albums, with their releases.
func (m *MusicIndexes) matchesFor(lib config.MediaPath) (map[[2]string]AlbumMatch, error) {
	rows, err := m.db.MusicMatches(lib.ID)
	if err != nil || len(rows) == 0 {
		return nil, err
	}
	var ids []string
	for _, r := range rows {
		if r.ReleaseID != "" {
			ids = append(ids, r.ReleaseID)
		}
	}
	releases, err := m.db.MusicReleases(ids)
	if err != nil {
		return nil, err
	}
	out := make(map[[2]string]AlbumMatch, len(rows))
	for k, r := range rows {
		out[k] = AlbumMatch{r, releases[r.ReleaseID]}
	}
	return out, nil
}

// BuildMusicIndex groups tracks into albums, artists and genres; images are the image files beside
// them, for covers and artists' pictures, and photos the artists' photos found online.
func BuildMusicIndex(tracks []models.MusicTrack, images []database.PathSize, matches map[[2]string]AlbumMatch,
	photos map[string]database.ArtistPhoto) *MusicIndex {
	x := &MusicIndex{albums: map[string]*MusicAlbum{}, artists: map[string]*MusicArtist{},
		genres: map[string]*MusicGenre{}, albumOf: map[string]*MusicAlbum{}}
	for i := range tracks {
		t := &tracks[i]
		CleanTags(t) // tracks stored before placeholder values were read as missing
		x.Tracks = append(x.Tracks, t)
		dir := albumDir(filepath.Dir(t.Path))
		title := t.Album
		// "1962-1966 (Disc 2)" in its own folder beside "(Disc 1)"'s: one album of two discs
		if name, disc, ok := discOf(title); ok {
			title = name
			if t.Disc == 0 {
				t.Disc = disc
			}
			if _, _, ok := discOf(strings.TrimSuffix(filepath.Base(dir), cdExt(dir))); ok {
				dir = filepath.Dir(dir)
			}
		}
		key := dir + "\x00" + fold(title)
		a := x.albums[key]
		if a == nil {
			a = &MusicAlbum{ID: musicID("album", clientOr(dir), fold(title)), Title: title, Dir: dir,
				Folder: clientOr(dir), TagTitle: title}
			x.albums[key] = a
			x.Albums = append(x.Albums, a)
		}
		a.Tracks = append(a.Tracks, t)
		x.albumOf[t.Path] = a
	}

	// Covers: the best-named image in the album's folder (or a disc folder's), else a track's embedded one
	covers := map[string]database.PathSize{}
	artistPictures := map[string]database.PathSize{} // artist.jpg and the like, by folder
	for _, img := range images {
		if isArtistPicture(img.Path) {
			artistPictures[filepath.Dir(img.Path)] = img
		}
		r := CoverRank(img.Path)
		if r < 0 {
			continue
		}
		dir := albumDir(filepath.Dir(img.Path))
		if c, ok := covers[dir]; !ok || r < CoverRank(c.Path) || (r == CoverRank(c.Path) && img.Path < c.Path) {
			covers[dir] = img
		}
	}

	x.albums = map[string]*MusicAlbum{} // by ID from here on
	for _, a := range x.Albums {
		finishAlbum(a)
		if c, ok := covers[a.Dir]; ok {
			a.Cover, a.CoverVersion = c.Path, version(c.Path, c.Size)
		} else {
			for _, t := range a.Tracks {
				if t.HasArt {
					a.Cover, a.CoverVersion = t.Path, version(t.Path, t.Size)
					break
				}
			}
		}
		if m, ok := matches[a.MatchKey()]; ok {
			applyMatch(a, m)
		}
		x.albums[a.ID] = a

		ar := x.artists[a.ArtistID]
		if ar == nil {
			ar = &MusicArtist{ID: a.ArtistID, Name: a.Artist}
			x.artists[a.ArtistID] = ar
			x.Artists = append(x.Artists, ar)
		}
		ar.Albums = append(ar.Albums, a)
		if p, ok := artistPictures[a.Dir]; ok && ar.Photo == "" {
			ar.Photo, ar.PhotoVersion = p.Path, version(p.Path, p.Size)
		} else if parent := filepath.Dir(a.Dir); ar.Photo == "" && !config.IsLibraryRoot(parent) &&
			SortName(filepath.Base(parent)) == SortName(ar.Name) { // Artist/Album folders: the artist's folder
			if p, ok := artistPictures[parent]; ok {
				ar.Photo, ar.PhotoVersion = p.Path, version(p.Path, p.Size)
			}
		}
		for _, g := range a.Genres {
			id := musicID("genre", fold(g))
			gr := x.genres[id]
			if gr == nil {
				gr = &MusicGenre{ID: id, Name: g}
				x.genres[id] = gr
				x.Genres = append(x.Genres, gr)
			}
			gr.Albums = append(gr.Albums, a)
		}
	}
	for _, ar := range x.Artists {
		setArtistPhoto(ar, photos)
	}
	sort.SliceStable(x.Albums, func(i, j int) bool { return albumLess(x.Albums[i], x.Albums[j]) })
	sort.SliceStable(x.Artists, func(i, j int) bool { return SortName(x.Artists[i].Name) < SortName(x.Artists[j].Name) })
	sort.SliceStable(x.Genres, func(i, j int) bool { return fold(x.Genres[i].Name) < fold(x.Genres[j].Name) })
	for _, ar := range x.Artists {
		sort.SliceStable(ar.Albums, func(i, j int) bool { return albumLess(ar.Albums[i], ar.Albums[j]) })
	}
	for _, g := range x.Genres {
		sort.SliceStable(g.Albums, func(i, j int) bool { return albumLess(g.Albums[i], g.Albums[j]) })
	}
	return x
}

// finishAlbum orders an album's tracks and works out its artist, year, genres and arrival.
func finishAlbum(a *MusicAlbum) {
	sort.SliceStable(a.Tracks, func(i, j int) bool {
		ti, tj := a.Tracks[i], a.Tracks[j]
		if ti.Disc != tj.Disc {
			return ti.Disc < tj.Disc
		}
		if ti.Track != tj.Track {
			return ti.Track < tj.Track
		}
		return ti.Path < tj.Path
	})
	albumArtists, artists := map[string]int{}, map[string]bool{}
	seenGenre := map[string]bool{}
	for _, t := range a.Tracks {
		if t.AlbumArtist != "" {
			albumArtists[t.AlbumArtist]++
		}
		if t.Artist != "" {
			artists[fold(t.Artist)] = true
		}
		a.Compilation = a.Compilation || t.Compilation
		if y := yearOf(t.OriginalDate); y > 0 && (a.Year == 0 || y < a.Year) {
			a.Year = y
		} else if y := yearOf(t.Date); y > 0 && (a.Year == 0 || y < a.Year) {
			a.Year = y
		}
		a.AddedAt = max(a.AddedAt, t.AddedAt)
		a.Duration += t.Duration
		if a.MBAlbumID == "" {
			a.MBAlbumID, a.MBGroupID = t.MBAlbumID, t.MBReleaseGroupID
		}
		for _, g := range SplitGenres(t.Genre) {
			if !seenGenre[fold(g)] {
				seenGenre[fold(g)] = true
				if g == strings.ToLower(g) {
					g = strings.ToUpper(g[:1]) + g[1:] // "rock" beside "Rock"
				}
				a.Genres = append(a.Genres, g)
			}
		}
	}
	switch {
	case len(albumArtists) > 0:
		best := 0
		for name, n := range albumArtists {
			if n > best || (n == best && name < a.Artist) {
				a.Artist, best = name, n
			}
		}
	case len(artists) == 1:
		a.Artist = a.Tracks[0].Artist
		for _, t := range a.Tracks {
			if t.Artist != "" {
				a.Artist = t.Artist
				break
			}
		}
	case len(artists) > 1:
		a.Artist = VariousArtists
	case !config.IsLibraryRoot(filepath.Dir(a.Dir)):
		a.Artist = filepath.Base(filepath.Dir(a.Dir)) // Artist/Album folders
	default:
		a.Artist = "Unknown Artist"
	}
	if fold(a.Artist) == fold(VariousArtists) || fold(a.Artist) == "va" {
		a.Artist, a.Compilation = VariousArtists, true
	}
	if a.Title == "" {
		a.Title = filepath.Base(a.Dir)
	}
	a.ArtistID = musicID("artist", fold(a.Artist))
	if !a.Compilation {
		a.ArtistMBID = tagArtistMBID(a.Tracks)
	}
}

// tagArtistMBID is the album artist's MusicBrainz ID the tracks' tags agree on (the album artist's,
// else the track artist's), "" when they give none, several, or differ.
func tagArtistMBID(tracks []*models.MusicTrack) string {
	id := ""
	for _, t := range tracks {
		tag := t.MBAlbumArtistID
		if tag == "" {
			tag = t.MBArtistID
		}
		tag = strings.TrimSpace(tag)
		switch {
		case tag == "":
			continue
		case !isMBID(tag) || (id != "" && id != tag):
			return ""
		}
		id = tag
	}
	return id
}

// isMBID: a MusicBrainz ID, one UUID (tags of several artists join theirs with "/" or ";").
func isMBID(s string) bool {
	if len(s) != 36 {
		return false
	}
	for i, r := range s {
		if i == 8 || i == 13 || i == 18 || i == 23 {
			if r != '-' {
				return false
			}
		} else if !strings.ContainsRune("0123456789abcdef", r) {
			return false
		}
	}
	return true
}

// isArtistPicture: an image named artist (artist.jpg, Artist.png), as Kodi, Jellyfin and Plex read them.
func isArtistPicture(path string) bool {
	return strings.EqualFold(strings.TrimSuffix(filepath.Base(path), filepath.Ext(path)), "artist")
}

// setArtistPhoto works out an artist's MusicBrainz ID (the one most of their albums give) and, without a
// picture in their folder, takes the photo found online for it.
func setArtistPhoto(ar *MusicArtist, photos map[string]database.ArtistPhoto) {
	if ar.Name == VariousArtists {
		return
	}
	votes := map[string]int{}
	for _, a := range ar.Albums {
		if a.ArtistMBID != "" {
			votes[a.ArtistMBID]++
		}
	}
	for id, n := range votes {
		if n > votes[ar.MBID] || (n == votes[ar.MBID] && id < ar.MBID) {
			ar.MBID = id
		}
	}
	if ar.Photo != "" || ar.MBID == "" {
		return
	}
	if p, ok := photos[ar.MBID]; ok && p.File != "" {
		if info, err := os.Stat(p.File); err == nil {
			ar.Photo, ar.PhotoVersion, ar.PhotoCredit = p.File, version(p.File, info.Size()), p.Credit
		}
	}
}

func albumLess(a, b *MusicAlbum) bool {
	if sa, sb := SortName(a.Artist), SortName(b.Artist); sa != sb {
		return sa < sb
	}
	if a.Year != b.Year {
		return a.Year < b.Year
	}
	return fold(a.Title) < fold(b.Title)
}

// SortName is how a name sorts: without case, leading quotes and punctuation (“Weird Al” Yankovic, 'Til
// Tuesday, (What's the Story) Morning Glory?) and a leading "The", "A" or "An", as the web's A–Z bar labels it.
// A name of nothing else sorts as it is.
func SortName(name string) string {
	n := strings.TrimLeftFunc(fold(name), func(r rune) bool { return !unicode.IsLetter(r) && !unicode.IsDigit(r) })
	for _, article := range []string{"the ", "a ", "an "} {
		if rest := strings.TrimSpace(strings.TrimPrefix(n, article)); rest != n && rest != "" {
			n = strings.TrimLeftFunc(rest, func(r rune) bool { return !unicode.IsLetter(r) && !unicode.IsDigit(r) })
			break
		}
	}
	if n == "" {
		return fold(name)
	}
	return n
}

// SplitGenres splits a genre tag of several ("Rock; Pop", "Rock/Pop").
func SplitGenres(tag string) []string {
	var out []string
	for _, g := range strings.FieldsFunc(tag, func(r rune) bool { return r == ';' || r == '/' || r == '\x00' }) {
		if g = strings.TrimSpace(g); g != "" && !strings.EqualFold(g, "unknown") && !strings.EqualFold(g, "other") {
			out = append(out, g)
		}
	}
	return out
}

// discSuffix is a disc's part of an album or folder name: "(Disc 2)", "[CD 1]", "- Disc A", "(disc 2)".
var discSuffix = regexp.MustCompile(`(?i)^(.*?)\s*(?:[-,:]\s*|[(\[]\s*)(?:dis[ck]|cd)\s*([0-9]{1,2}|[a-f])\s*[)\]]?$`)

// discOf splits a disc's suffix off a name: the name without it and the disc's number (A is 1).
func discOf(name string) (string, int, bool) {
	m := discSuffix.FindStringSubmatch(strings.TrimSpace(name))
	if m == nil || m[1] == "" {
		return name, 0, false
	}
	n := atoi(m[2])
	if n == 0 {
		n = int(strings.ToLower(m[2])[0]-'a') + 1
	}
	return m[1], n, true
}

// albumDir is the folder an album stands for: a disc folder's ("CD1", "Disc 2") parent.
func albumDir(dir string) string {
	if discFolder.MatchString(filepath.Base(dir)) {
		return filepath.Dir(dir)
	}
	return dir
}

func fold(s string) string { return strings.ToLower(strings.TrimSpace(s)) }

func yearOf(date string) int {
	if len(date) >= 4 {
		if y := atoi(date[:4]); y > 1000 {
			return y
		}
	}
	return 0
}

// clientOr is a folder's client path (so IDs survive the library's folder moving), else the disk path.
func clientOr(dir string) string {
	if c, ok := config.ClientPath(dir); ok {
		return c
	}
	return dir
}

// musicID is a short stable ID from its parts.
func musicID(parts ...string) string {
	h := sha256.Sum256([]byte(strings.Join(parts, "\x00")))
	return hex.EncodeToString(h[:8])
}

func version(path string, size int64) string { return musicID(path, fmt.Sprint(size))[:8] }
