package handlers

import (
	"encoding/json"
	"errors"
	"math/rand/v2"
	"net/http"
	"sort"
	"strconv"
	"strings"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/fileio"
	"github.com/weirdstreamer/server/internal/media"
	"github.com/weirdstreamer/server/internal/models"
)

// Music libraries' browse API (docs/MUSIC.md): albums, artists, genres and songs from the library's
// index (media.MusicIndexes), covers, shuffles and play counts. Every path is a client path.

type musicAlbumJSON struct {
	ID          string   `json:"id"`
	Title       string   `json:"title"`
	Artist      string   `json:"artist"`
	ArtistID    string   `json:"artist_id"`
	Year        int      `json:"year,omitempty"`
	Genres      []string `json:"genres,omitempty"`
	Compilation bool     `json:"compilation,omitempty"`
	TrackCount  int      `json:"track_count"`
	Duration    float64  `json:"duration"`
	AddedAt     int64    `json:"added_at,omitempty"`
	Cover       string   `json:"cover,omitempty"` // add &size=300|600|1200
	Match       string   `json:"match,omitempty"` // its MusicBrainz match: matched, none, tags; "" not looked up yet
	ReleaseID   string   `json:"release_id,omitempty"`
}

type musicTrackJSON struct {
	Path       string   `json:"path"`
	Title      string   `json:"title"`
	Artist     string   `json:"artist"`
	Album      string   `json:"album"`
	AlbumID    string   `json:"album_id"`
	Disc       int      `json:"disc,omitempty"`
	Track      int      `json:"track,omitempty"`
	Duration   float64  `json:"duration"`
	Format     string   `json:"format"`
	Codec      string   `json:"codec"` // ffprobe's name: the players decide from it whether to play the original
	Cover      string   `json:"cover,omitempty"`
	Plays      int      `json:"plays,omitempty"`
	LastPlayed int64    `json:"last_played,omitempty"`
	TrackGain  *float64 `json:"track_gain,omitempty"`
	AlbumGain  *float64 `json:"album_gain,omitempty"`
}

type musicArtistJSON struct {
	ID         string `json:"id"`
	Name       string `json:"name"`
	AlbumCount int    `json:"album_count"`
	Cover      string `json:"cover,omitempty"`        // their photo, else their newest album's cover
	Credit     string `json:"photo_credit,omitempty"` // the credit line their photo needs (Wikimedia Commons')
}

type musicGenreJSON struct {
	ID         string `json:"id"`
	Name       string `json:"name"`
	AlbumCount int    `json:"album_count"`
	Cover      string `json:"cover,omitempty"`
}

// musicRequest is a request about a music library: the library and its index.
type musicRequest struct {
	lib   config.MediaPath
	index *media.MusicIndex
	plays map[string]database.MusicPlay
}

// musicLibrary finds the request's music library (lib=) and its index.
func (h *MediaHandler) musicLibrary(w http.ResponseWriter, r *http.Request) (*musicRequest, bool) {
	id := r.URL.Query().Get("lib")
	for _, lib := range config.GlobalConfig.Media.Paths {
		if lib.ID != id || !h.canAccessLibrary(r, lib) {
			continue
		}
		if !lib.Music() {
			respondError(w, http.StatusBadRequest, "Not a music library")
			return nil, false
		}
		x, err := h.music.For(lib)
		if err != nil {
			respondError(w, http.StatusInternalServerError, "Failed to list the library")
			return nil, false
		}
		m := &musicRequest{lib: lib, index: x}
		if uid, ok := userID(r); ok {
			m.plays, _ = h.db.MusicPlays(uid, lib.ID)
		}
		return m, true
	}
	respondError(w, http.StatusNotFound, "Library not found")
	return nil, false
}

// reply sends a reply about the library, with its name and ID.
func (m *musicRequest) reply(w http.ResponseWriter, body map[string]any) {
	body["library_id"], body["library_name"] = m.lib.ID, m.lib.Name
	respondJSON(w, http.StatusOK, body)
}

func (m *musicRequest) artist(ar *media.MusicArtist) musicArtistJSON {
	j := musicArtistJSON{ID: ar.ID, Name: ar.Name, AlbumCount: len(ar.Albums), Cover: m.coverURL(newestWithCover(ar.Albums))}
	if ar.Photo != "" {
		j.Cover, j.Credit = media.MusicArtistPhotoURL(m.lib.ID, ar), ar.PhotoCredit
	}
	return j
}

func (m *musicRequest) coverURL(a *media.MusicAlbum) string {
	if a == nil || a.Cover == "" {
		return ""
	}
	return media.MusicCoverURL(m.lib.ID, a)
}

func (m *musicRequest) album(a *media.MusicAlbum) musicAlbumJSON {
	return musicAlbumJSON{ID: a.ID, Title: a.Title, Artist: a.Artist, ArtistID: a.ArtistID, Year: a.Year,
		Genres: a.Genres, Compilation: a.Compilation, TrackCount: len(a.Tracks), Duration: a.Duration,
		AddedAt: a.AddedAt, Cover: m.coverURL(a), Match: a.MatchState, ReleaseID: a.ReleaseID}
}

func (m *musicRequest) albums(list []*media.MusicAlbum) []musicAlbumJSON {
	out := make([]musicAlbumJSON, 0, len(list))
	for _, a := range list {
		out = append(out, m.album(a))
	}
	return out
}

func (m *musicRequest) track(t *models.MusicTrack) musicTrackJSON {
	a := m.index.AlbumOf(t.Path)
	j := musicTrackJSON{Path: clientPath(t.Path), Title: t.Title, Artist: t.Artist, Disc: t.Disc, Track: t.Track,
		Duration: t.Duration, Format: media.AudioFormat(t), Codec: t.Codec, TrackGain: t.TrackGain, AlbumGain: t.AlbumGain}
	if a != nil {
		j.Album, j.AlbumID, j.Cover = a.Title, a.ID, m.coverURL(a)
	}
	if j.Artist == "" && a != nil {
		j.Artist = a.Artist
	}
	if p, ok := m.plays[j.Path]; ok {
		j.Plays, j.LastPlayed = p.Count, p.LastPlayed
	}
	return j
}

func (m *musicRequest) tracks(list []*models.MusicTrack) []musicTrackJSON {
	out := make([]musicTrackJSON, 0, len(list))
	for _, t := range list {
		if j := m.track(t); j.Path != "" {
			out = append(out, j)
		}
	}
	return out
}

// MusicAlbums lists a music library's albums: GET /api/music/albums?lib=&sort=artist|title|year|added&genre=&artist=
func (h *MediaHandler) MusicAlbums(w http.ResponseWriter, r *http.Request) {
	m, ok := h.musicLibrary(w, r)
	if !ok {
		return
	}
	q := r.URL.Query()
	list := m.index.Albums
	if id := q.Get("artist"); id != "" {
		if ar := m.index.Artist(id); ar != nil {
			list = ar.Albums
		} else {
			list = nil
		}
	}
	if id := q.Get("genre"); id != "" {
		g := m.index.Genre(id)
		var in []*media.MusicAlbum
		for _, a := range list {
			if g != nil && containsAlbum(g.Albums, a) {
				in = append(in, a)
			}
		}
		list = in
	}
	list = sortAlbums(list, q.Get("sort"))
	m.reply(w, map[string]any{"albums": m.albums(list)})
}

func containsAlbum(list []*media.MusicAlbum, a *media.MusicAlbum) bool {
	for _, b := range list {
		if b == a {
			return true
		}
	}
	return false
}

// sortAlbums orders albums by artist (the index's order), title, year (newest first) or arrival (newest first).
// newAlbums lists a music library's last albums to arrive, for the home screen's Recently Added.
func (h *MediaHandler) newAlbums(lib config.MediaPath) ([]musicAlbumJSON, error) {
	x, err := h.music.For(lib)
	if err != nil {
		return nil, err
	}
	m := &musicRequest{lib: lib, index: x}
	list := sortAlbums(x.Albums, "added")
	return m.albums(list[:min(len(list), newAdditionsLimit)]), nil
}

func sortAlbums(list []*media.MusicAlbum, by string) []*media.MusicAlbum {
	out := append([]*media.MusicAlbum{}, list...)
	switch by {
	case "title":
		sort.SliceStable(out, func(i, j int) bool { return media.SortName(out[i].Title) < media.SortName(out[j].Title) })
	case "year":
		sort.SliceStable(out, func(i, j int) bool { return out[i].Year > out[j].Year })
	case "added":
		sort.SliceStable(out, func(i, j int) bool { return out[i].AddedAt > out[j].AddedAt })
	}
	return out
}

// MusicAlbum is an album's page: GET /api/music/album?lib=&id=
func (h *MediaHandler) MusicAlbum(w http.ResponseWriter, r *http.Request) {
	m, ok := h.musicLibrary(w, r)
	if !ok {
		return
	}
	a := m.index.Album(r.URL.Query().Get("id"))
	if a == nil {
		respondError(w, http.StatusNotFound, "Album not found")
		return
	}
	var more []*media.MusicAlbum // the artist's other albums here
	if ar := m.index.Artist(a.ArtistID); ar != nil && a.Artist != media.VariousArtists {
		for _, b := range ar.Albums {
			if b != a {
				more = append(more, b)
			}
		}
	}
	m.reply(w, map[string]any{"album": m.album(a), "tracks": m.tracks(a.Tracks),
		"more_by_artist": m.albums(more)})
}

// MusicArtists lists the album artists: GET /api/music/artists?lib=
func (h *MediaHandler) MusicArtists(w http.ResponseWriter, r *http.Request) {
	m, ok := h.musicLibrary(w, r)
	if !ok {
		return
	}
	out := make([]musicArtistJSON, 0, len(m.index.Artists))
	for _, ar := range m.index.Artists {
		out = append(out, m.artist(ar))
	}
	m.reply(w, map[string]any{"artists": out})
}

func newestWithCover(list []*media.MusicAlbum) *media.MusicAlbum {
	for i := len(list) - 1; i >= 0; i-- {
		if list[i].Cover != "" {
			return list[i]
		}
	}
	return nil
}

// MusicArtist is an artist's page: their albums and the tracks they're on in others' (compilations):
// GET /api/music/artist?lib=&id=
func (h *MediaHandler) MusicArtist(w http.ResponseWriter, r *http.Request) {
	m, ok := h.musicLibrary(w, r)
	if !ok {
		return
	}
	ar := m.index.Artist(r.URL.Query().Get("id"))
	if ar == nil {
		respondError(w, http.StatusNotFound, "Artist not found")
		return
	}
	var appears []*models.MusicTrack
	for _, t := range m.index.Tracks {
		if a := m.index.AlbumOf(t.Path); a != nil && a.ArtistID != ar.ID && strings.EqualFold(strings.TrimSpace(t.Artist), ar.Name) {
			appears = append(appears, t)
		}
	}
	m.reply(w, map[string]any{
		"artist":     m.artist(ar),
		"albums":     m.albums(ar.Albums),
		"appears_on": m.tracks(appears),
	})
}

// MusicGenres lists the genres: GET /api/music/genres?lib=
func (h *MediaHandler) MusicGenres(w http.ResponseWriter, r *http.Request) {
	m, ok := h.musicLibrary(w, r)
	if !ok {
		return
	}
	out := make([]musicGenreJSON, 0, len(m.index.Genres))
	for _, g := range m.index.Genres {
		out = append(out, musicGenreJSON{ID: g.ID, Name: g.Name, AlbumCount: len(g.Albums), Cover: m.coverURL(newestWithCover(g.Albums))})
	}
	m.reply(w, map[string]any{"genres": out})
}

// MusicSongs lists every track, a page at a time: GET /api/music/songs?lib=&sort=title|artist|album|added|plays&offset=&limit=
func (h *MediaHandler) MusicSongs(w http.ResponseWriter, r *http.Request) {
	m, ok := h.musicLibrary(w, r)
	if !ok {
		return
	}
	q := r.URL.Query()
	list := append([]*models.MusicTrack{}, m.index.Tracks...)
	albumOf := func(t *models.MusicTrack) *media.MusicAlbum {
		if a := m.index.AlbumOf(t.Path); a != nil {
			return a
		}
		return &media.MusicAlbum{}
	}
	switch q.Get("sort") {
	case "artist":
		sort.SliceStable(list, func(i, j int) bool {
			return media.SortName(list[i].Artist) < media.SortName(list[j].Artist)
		})
	case "album":
		sort.SliceStable(list, func(i, j int) bool {
			ai, aj := albumOf(list[i]), albumOf(list[j])
			if ai != aj {
				return media.SortName(ai.Title) < media.SortName(aj.Title)
			}
			return list[i].Disc*1000+list[i].Track < list[j].Disc*1000+list[j].Track
		})
	case "added":
		sort.SliceStable(list, func(i, j int) bool { return list[i].AddedAt > list[j].AddedAt })
	case "plays":
		sort.SliceStable(list, func(i, j int) bool {
			return m.plays[clientPath(list[i].Path)].Count > m.plays[clientPath(list[j].Path)].Count
		})
	default:
		sort.SliceStable(list, func(i, j int) bool { return media.SortName(list[i].Title) < media.SortName(list[j].Title) })
	}
	offset, _ := strconv.Atoi(q.Get("offset"))
	limit, _ := strconv.Atoi(q.Get("limit"))
	if limit <= 0 || limit > 2000 {
		limit = 500
	}
	offset = max(0, min(offset, len(list)))
	end := min(offset+limit, len(list))
	m.reply(w, map[string]any{"total": len(list), "offset": offset, "tracks": m.tracks(list[offset:end])})
}

// MusicShuffle is a shuffled set of tracks: GET /api/music/shuffle?lib=&scope=library|artist|genre|album&id=&count=
func (h *MediaHandler) MusicShuffle(w http.ResponseWriter, r *http.Request) {
	m, ok := h.musicLibrary(w, r)
	if !ok {
		return
	}
	q := r.URL.Query()
	var pool []*models.MusicTrack
	fromAlbums := func(list []*media.MusicAlbum) {
		for _, a := range list {
			pool = append(pool, a.Tracks...)
		}
	}
	switch q.Get("scope") {
	case "artist":
		if ar := m.index.Artist(q.Get("id")); ar != nil {
			fromAlbums(ar.Albums)
		}
	case "genre":
		if g := m.index.Genre(q.Get("id")); g != nil {
			fromAlbums(g.Albums)
		}
	case "album":
		if a := m.index.Album(q.Get("id")); a != nil {
			pool = append(pool, a.Tracks...)
		}
	default:
		pool = append(pool, m.index.Tracks...)
	}
	count, _ := strconv.Atoi(q.Get("count"))
	if count <= 0 || count > 500 {
		count = 100
	}
	rand.Shuffle(len(pool), func(i, j int) { pool[i], pool[j] = pool[j], pool[i] })
	m.reply(w, map[string]any{"tracks": m.tracks(pool[:min(count, len(pool))])})
}

// MusicCover serves an album's cover, or an artist's photo: GET /api/music/cover?lib=&id=|artist=&size=300|600|1200
func (h *MediaHandler) MusicCover(w http.ResponseWriter, r *http.Request) {
	m, ok := h.musicLibrary(w, r)
	if !ok {
		return
	}
	size, _ := strconv.Atoi(r.URL.Query().Get("size"))
	var path string
	var err error
	if id := r.URL.Query().Get("artist"); id != "" {
		ar := m.index.Artist(id)
		if ar == nil || ar.Photo == "" {
			respondError(w, http.StatusNotFound, "No photo")
			return
		}
		path, err = media.MusicArtistPhoto(ar, size)
	} else {
		a := m.index.Album(r.URL.Query().Get("id"))
		if a == nil || a.Cover == "" {
			respondError(w, http.StatusNotFound, "No cover")
			return
		}
		path, err = media.MusicCover(a, size)
	}
	if err != nil {
		if errors.Is(err, media.ErrNotAnswering) {
			respondError(w, http.StatusServiceUnavailable, "The library share isn't responding")
			return
		}
		respondError(w, http.StatusNotFound, "No cover")
		return
	}
	w.Header().Set("Cache-Control", "private, max-age=604800")
	fileio.ServeFile(w, r, path)
}

// MusicPlayed counts a play of a track (once it has played half its length or 4 minutes), any library's audio file,
// and takes it off My Playlist:
// POST /api/music/played {"path": <base64 client path>}
func (h *MediaHandler) MusicPlayed(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Path string `json:"path"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		respondError(w, http.StatusBadRequest, "Invalid request")
		return
	}
	path, ok := h.decodeMediaPath(w, r, body.Path)
	if !ok {
		return
	}
	uid, ok := userID(r)
	lib, found := libraryForPath(path)
	if !ok || !found || (!lib.Music() && !config.IsAudio(path)) {
		respondError(w, http.StatusBadRequest, "Not an audio file")
		return
	}
	if err := h.db.RemoveFromMyPlaylist(uid, []string{clientPath(path)}); err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to record the play")
		return
	}
	if !lib.Music() {
		w.WriteHeader(http.StatusNoContent) // plays are counted for music libraries
		return
	}
	if err := h.db.RecordMusicPlay(uid, clientPath(path)); err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to record the play")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// MusicLyrics is a track's lyrics: GET /api/music/lyrics?path=<base64 client path>. Its .lrc file, else its
// tags', else LRCLIB's (by its names as the library shows them). {} when there are none; 503 when LRCLIB
// couldn't be asked.
func (h *MediaHandler) MusicLyrics(w http.ResponseWriter, r *http.Request) {
	path, ok := h.decodeMediaPath(w, r, r.URL.Query().Get("path"))
	if !ok {
		return
	}
	lib, found := libraryForPath(path)
	if !found || !lib.Music() {
		respondError(w, http.StatusBadRequest, "Not a music library's track")
		return
	}
	x, err := h.music.For(lib)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to list the library")
		return
	}
	t := x.Track(path)
	if t == nil {
		respondError(w, http.StatusNotFound, "Track not found")
		return
	}
	if media.Answers(path) {
		if l := media.LyricsBeside(path); l != nil {
			respondJSON(w, http.StatusOK, l)
			return
		}
		if t.HasLyrics {
			if l := media.TagLyrics(path); l != nil {
				respondJSON(w, http.StatusOK, l)
				return
			}
		}
	}
	artist, album := t.Artist, ""
	if a := x.AlbumOf(path); a != nil {
		album = a.Title
		if artist == "" {
			artist = a.Artist
		}
	}
	l, err := h.lyrics.Get(r.Context(), artist, t.Title, album, t.Duration)
	if err != nil {
		respondError(w, http.StatusServiceUnavailable, "Couldn't reach LRCLIB for the lyrics")
		return
	}
	respondJSON(w, http.StatusOK, l)
}

// MusicRecent is the albums of the account's newest plays in the library: GET /api/music/recent?lib=
func (h *MediaHandler) MusicRecent(w http.ResponseWriter, r *http.Request) {
	m, ok := h.musicLibrary(w, r)
	if !ok {
		return
	}
	uid, _ := userID(r)
	recent, err := h.db.RecentMusic(uid, 1000)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to list recent plays")
		return
	}
	var list []*media.MusicAlbum
	seen := map[*media.MusicAlbum]bool{}
	for _, client := range recent {
		if !strings.HasPrefix(client, m.lib.ID+"/") {
			continue
		}
		disk, _, ok := config.DiskPath(client)
		if !ok {
			continue
		}
		if a := m.index.AlbumOf(disk); a != nil && !seen[a] {
			seen[a] = true
			list = append(list, a)
			if len(list) == 20 {
				break
			}
		}
	}
	m.reply(w, map[string]any{"albums": m.albums(list)})
}

// addAudioTags gives a folder listing's audio files (disk paths, any library's) their tags as the scan read
// them, and those without a picture of their own the folder's cover image (cover.jpg, folder.jpg…, as an
// album's: media.CoverRank).
func (h *MediaHandler) addAudioTags(items []models.MediaItem) {
	cover, best := "", -1
	for _, it := range items {
		if it.Type != "image" || it.ThumbnailURL == "" {
			continue
		}
		if r := media.CoverRank(it.Path); r >= 0 && (best < 0 || r < best) {
			cover, best = it.ThumbnailURL, r
		}
	}
	for i := range items {
		it := &items[i]
		if it.Type != "audio" {
			continue
		}
		if t, err := h.db.MusicTrack(it.Path); err == nil {
			artist := t.Artist
			if artist == "" {
				artist = t.AlbumArtist
			}
			it.Music = &models.AudioTags{Title: t.Title, Artist: artist, Album: t.Album, Codec: t.Codec,
				TrackGain: t.TrackGain, AlbumGain: t.AlbumGain}
		}
		if it.ThumbnailURL == "" {
			it.ThumbnailURL = cover
		}
	}
}
