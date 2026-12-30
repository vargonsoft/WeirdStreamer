package handlers

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http"
	"path"
	"path/filepath"
	"slices"
	"sort"
	"strconv"
	"strings"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/media"
	"github.com/weirdstreamer/server/internal/models"
)

// My Playlist: the account's one list of anything playable, shown below Continue Watching on the home screen.
// Videos and songs of any library, each an entry of its own: a season, a show, an album or a folder adds its
// files. An entry leaves the list when it's finished, and playing goes on to the next in it (GetSegments with
// playlist=1 for a video, MyPlaylistRun for songs). An entry the user can't open now, or gone from its library,
// is left out of every reply and stays on the list.

// playlistItem is an entry: a video as Continue Watching describes it, or a song (Track, as the music pages
// give it).
type playlistItem struct {
	continueItem
	Track *musicTrackJSON `json:"track,omitempty"`
}

// playlistRunLimit is the most songs a run is played as at once.
const playlistRunLimit = 500

// playlistReader resolves an account's entries, reading each music library's index and the progress once.
type playlistReader struct {
	h     *MediaHandler
	r     *http.Request
	uid   int64
	music map[string]*musicRequest
	pb    map[string]*models.Playback
	// photos: a slideshow's entries, which can be photos
	photos bool
}

func (h *MediaHandler) playlistReader(r *http.Request, uid int64) *playlistReader {
	pb, _ := h.db.UserPlayback(uid)
	return &playlistReader{h: h, r: r, uid: uid, music: map[string]*musicRequest{}, pb: pb}
}

// find is the entry's media item and library, or nil when the user can't open it or it's gone.
func (p *playlistReader) find(client string) (*models.MediaItem, config.MediaPath) {
	disk, _, ok := diskPath(client)
	if !ok {
		return nil, config.MediaPath{}
	}
	lib, ok := libraryForPath(disk)
	if !ok || !p.h.canAccessLibrary(p.r, lib) {
		return nil, lib
	}
	item, err := p.h.db.GetMediaItem(disk)
	if err != nil || (item.Type != "video" && item.Type != "audio" && !(p.photos && item.Type == "image")) {
		return nil, lib
	}
	return item, lib
}

// entry is an entry as clients get it, or nil (find).
func (p *playlistReader) entry(client string) *playlistItem {
	item, lib := p.find(client)
	if item == nil {
		return nil
	}
	if item.Type == "image" {
		return p.photoEntry(lib, item)
	}
	out := &playlistItem{}
	if item.Type == "audio" {
		one := []models.MediaItem{*item}
		p.h.addAudioTags(one)
		item = &one[0]
		out.Track = p.track(lib, item)
		if out.Track.Cover != "" {
			item.ThumbnailURL = out.Track.Cover
		}
	} else if full := p.h.continueEntry(lib, item.Path); full != nil {
		item = full
		item.Playback = p.pb[client]
	}
	out.continueItem = continueItem{MediaItem: *clientItem(item), LibraryID: lib.ID, LibraryType: lib.Type}
	return out
}

func (p *playlistReader) track(lib config.MediaPath, item *models.MediaItem) *musicTrackJSON {
	if lib.Music() {
		m, ok := p.music[lib.ID]
		if !ok {
			if x, err := p.h.music.For(lib); err == nil {
				m = &musicRequest{lib: lib, index: x}
				m.plays, _ = p.h.db.MusicPlays(p.uid, lib.ID)
			}
			p.music[lib.ID] = m
		}
		if m != nil {
			if t := m.index.Track(item.Path); t != nil {
				j := m.track(t)
				return &j
			}
		}
	}
	j := &musicTrackJSON{Path: clientPath(item.Path), Title: strings.TrimSuffix(item.Name, path.Ext(item.Name)), Duration: item.Duration,
		Format: shownFormat(item.Format), Cover: item.ThumbnailURL}
	if t := item.Music; t != nil {
		if t.Title != "" {
			j.Title = t.Title
		}
		j.Artist, j.Album, j.Codec, j.TrackGain, j.AlbumGain = t.Artist, t.Album, t.Codec, t.TrackGain, t.AlbumGain
	}
	return j
}

// visible is the entries the user can open now, in order.
func (p *playlistReader) visible(paths []string) []string {
	out := make([]string, 0, len(paths))
	for _, c := range paths {
		if item, _ := p.find(c); item != nil {
			out = append(out, c)
		}
	}
	return out
}

// next is the entry after client on the account's playlist, or nil at its end (or when client isn't on it).
func (p *playlistReader) next(client string) *playlistItem {
	paths, err := p.h.db.MyPlaylist(p.uid)
	if err != nil {
		return nil
	}
	found := false
	for _, c := range paths {
		if found {
			if e := p.entry(c); e != nil {
				return e
			}
		}
		found = found || c == client
	}
	return nil
}

// MyPlaylist lists the account's playlist: GET /api/playlist?limit=<n> → {"items": the first n (all without a
// limit), "paths": every entry's client path, in order}. The clients keep paths to know what's on it.
func (h *MediaHandler) MyPlaylist(w http.ResponseWriter, r *http.Request) {
	uid, ok := userID(r)
	if !ok {
		respondError(w, http.StatusUnauthorized, "Not signed in")
		return
	}
	stored, err := h.db.MyPlaylist(uid)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to load the playlist")
		return
	}
	p := h.playlistReader(r, uid)
	paths := p.visible(stored)
	limit := len(paths)
	if n, err := strconv.Atoi(r.URL.Query().Get("limit")); err == nil && n >= 0 && n < limit {
		limit = n
	}
	items := make([]*playlistItem, 0, limit)
	for _, c := range paths[:limit] {
		if e := p.entry(c); e != nil {
			items = append(items, e)
		}
	}
	respondJSON(w, http.StatusOK, map[string]any{"items": items, "paths": paths})
}

// MyPlaylistRun is the songs to play from an entry on: GET /api/playlist/run?path=<base64 client path> →
// {"items": the songs from it to the next video, "next": that video}.
func (h *MediaHandler) MyPlaylistRun(w http.ResponseWriter, r *http.Request) {
	uid, ok := userID(r)
	if !ok {
		respondError(w, http.StatusUnauthorized, "Not signed in")
		return
	}
	disk, ok := h.decodeMediaPath(w, r, r.URL.Query().Get("path"))
	if !ok {
		return
	}
	stored, err := h.db.MyPlaylist(uid)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to load the playlist")
		return
	}
	from := clientPath(disk)
	p := h.playlistReader(r, uid)
	items := []*playlistItem{}
	var next *playlistItem
	started := false
	for _, c := range stored {
		if started = started || c == from; !started {
			continue
		}
		e := p.entry(c)
		if e == nil {
			continue
		}
		if e.Track == nil || len(items) == playlistRunLimit {
			next = e
			break
		}
		items = append(items, e)
	}
	respondJSON(w, http.StatusOK, map[string]any{"items": items, "next": next})
}

// playlistTarget names what to add or remove: files, a title (or one of its seasons), an album, or a folder.
type playlistTarget struct {
	Paths   []string `json:"paths"` // base64 client paths
	Library string   `json:"library"`
	Kind    string   `json:"kind"` // movie or show, with tmdb_id
	TMDBID  int      `json:"tmdb_id"`
	Season  *int     `json:"season"`
	Album   string   `json:"album"` // an album's ID, in library
	Dir     string   `json:"dir"`   // a folder's client path
	All     bool     `json:"all"`   // removing: everything
}

// targetGroups lists a target's files (client paths) in playing order: a group is one thing in several files
// (a movie's or an episode's versions), of which the first is added. A folder's photos count with photos. It answers the request itself when it fails.
func (h *MediaHandler) targetGroups(w http.ResponseWriter, r *http.Request, t playlistTarget, photos bool) ([][]string, bool) {
	var out [][]string
	add := func(disks ...string) {
		var group []string
		for _, d := range disks {
			if c := clientPath(d); c != "" {
				group = append(group, c)
			}
		}
		if len(group) > 0 {
			out = append(out, group)
		}
	}
	for _, encoded := range t.Paths {
		disk, ok := h.decodeMediaPath(w, r, encoded)
		if !ok {
			return nil, false
		}
		add(disk)
	}
	if t.Dir != "" {
		if !strings.Contains(strings.Trim(t.Dir, "/"), "/") {
			respondError(w, http.StatusBadRequest, "A whole library can't be added")
			return nil, false
		}
		if _, ok := h.decodeMediaPath(w, r, base64.StdEncoding.EncodeToString([]byte(t.Dir))); !ok {
			return nil, false
		}
		dirs, _, _ := config.DiskPaths(t.Dir)
		files, err := h.db.PlayableUnder(dirs, photos)
		if err != nil {
			respondError(w, http.StatusInternalServerError, "Failed to list the folder")
			return nil, false
		}
		var clients []string
		for _, f := range leaveOutPartners(files) {
			if lib, ok := libraryForPath(f); ok && h.canAccessLibrary(r, lib) {
				clients = append(clients, clientPath(f))
			}
		}
		sort.SliceStable(clients, func(i, j int) bool { return naturalLess(clients[i], clients[j]) })
		for _, c := range clients {
			out = append(out, []string{c})
		}
	}
	if t.Library == "" {
		return out, true
	}
	lib, found := libraryByID(t.Library)
	if !found || !h.canAccessLibrary(r, lib) {
		respondError(w, http.StatusForbidden, "Access denied")
		return nil, false
	}
	if t.Album != "" {
		if !lib.Music() {
			respondError(w, http.StatusBadRequest, "Not a music library")
			return nil, false
		}
		x, err := h.music.For(lib)
		if err != nil {
			respondError(w, http.StatusInternalServerError, "Failed to list the library")
			return nil, false
		}
		a := x.Album(t.Album)
		if a == nil {
			respondError(w, http.StatusNotFound, "Album not found")
			return nil, false
		}
		for _, track := range a.Tracks {
			add(track.Path)
		}
		return out, true
	}
	if h.meta == nil {
		respondError(w, http.StatusNotFound, "Title not found")
		return nil, false
	}
	detail, err := h.meta.Title(r.Context(), lib, t.Kind, t.TMDBID, func(path string) models.LibraryFile {
		return models.LibraryFile{Path: path}
	})
	if err != nil {
		respondError(w, http.StatusNotFound, "Title not found")
		return nil, false
	}
	files := func(list []models.LibraryFile) {
		var disks []string
		for _, f := range list {
			disks = append(disks, f.Path)
		}
		add(disks...)
	}
	files(detail.Files)
	// Specials after the seasons
	seasons := append([]models.LibrarySeason{}, detail.Seasons...)
	sort.SliceStable(seasons, func(i, j int) bool { return seasons[i].Season != 0 && seasons[j].Season == 0 })
	for _, s := range seasons {
		if t.Season != nil && s.Season != *t.Season {
			continue
		}
		for _, e := range s.Episodes {
			files(e.Files)
		}
	}
	return out, true
}

// leaveOutPartners drops what a folder holds for its other files: a Live Photo's .MOV, a folder's own picture and
// an album's cover beside its songs.
func leaveOutPartners(files []string) []string {
	songs := map[string]bool{}
	for _, f := range files {
		if config.IsAudio(f) {
			songs[filepath.Dir(f)] = true
		}
	}
	out := files[:0:0]
	for _, f := range files {
		if strings.EqualFold(filepath.Ext(f), ".mov") && media.IsLivePhotoPartner(f) {
			continue
		}
		if config.MediaType(f) == "image" && (slices.Contains(folderPictureNames, strings.ToLower(filepath.Base(f))) ||
			songs[filepath.Dir(f)] && media.CoverRank(f) >= 0) {
			continue
		}
		out = append(out, f)
	}
	return out
}

// AddToMyPlaylist adds a target's files at the end of the account's playlist: POST /api/playlist
// (playlistTarget) → {"added", "unwatched", "paths"}. Of a show, season or folder watched in part, only what
// isn't watched yet is added (unwatched: true), since the playlist drops what's finished.
func (h *MediaHandler) AddToMyPlaylist(w http.ResponseWriter, r *http.Request) {
	uid, t, ok := h.playlistRequest(w, r)
	if !ok {
		return
	}
	groups, ok := h.targetGroups(w, r, t, false)
	if !ok {
		return
	}
	p := h.playlistReader(r, uid)
	var all, unwatched []string
	for _, g := range groups {
		if item, _ := p.find(g[0]); item == nil {
			continue
		}
		all = append(all, g[0])
		seen := false
		for _, c := range g {
			seen = seen || (p.pb[c] != nil && p.pb[c].Watched)
		}
		if !seen {
			unwatched = append(unwatched, g[0])
		}
	}
	if len(all) == 0 {
		respondError(w, http.StatusBadRequest, "There's nothing to play in it")
		return
	}
	add, partly := all, false
	if len(t.Paths) == 0 && len(unwatched) > 0 && len(unwatched) < len(all) {
		add, partly = unwatched, true
	}
	added, err := h.db.AddToMyPlaylist(uid, add)
	if errors.Is(err, database.ErrPlaylistFull) {
		respondError(w, http.StatusConflict, "The playlist holds up to "+strconv.Itoa(database.MaxMyPlaylist)+" videos and songs")
		return
	}
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to save the playlist")
		return
	}
	h.respondPlaylistPaths(w, p, map[string]any{"added": added, "unwatched": partly})
}

// RemoveFromMyPlaylist takes a target's files off the account's playlist:
// POST /api/playlist/remove (playlistTarget) → {"paths"}
func (h *MediaHandler) RemoveFromMyPlaylist(w http.ResponseWriter, r *http.Request) {
	uid, t, ok := h.playlistRequest(w, r)
	if !ok {
		return
	}
	var paths []string
	if t.All {
		var err error
		if paths, err = h.db.MyPlaylist(uid); err != nil {
			respondError(w, http.StatusInternalServerError, "Failed to load the playlist")
			return
		}
	} else {
		groups, ok := h.targetGroups(w, r, t, false)
		if !ok {
			return
		}
		for _, g := range groups {
			paths = append(paths, g...)
		}
	}
	if err := h.db.RemoveFromMyPlaylist(uid, paths); err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to save the playlist")
		return
	}
	h.respondPlaylistPaths(w, h.playlistReader(r, uid), map[string]any{})
}

// OrderMyPlaylist puts the account's playlist in a new order: PUT /api/playlist {"paths": [base64 client
// paths]} → {"paths"}. Entries left out follow those given; nothing is added or removed.
func (h *MediaHandler) OrderMyPlaylist(w http.ResponseWriter, r *http.Request) {
	uid, t, ok := h.playlistRequest(w, r)
	if !ok {
		return
	}
	order := make([]string, 0, len(t.Paths))
	for _, encoded := range t.Paths {
		disk, ok := h.decodeMediaPath(w, r, encoded)
		if !ok {
			return
		}
		order = append(order, clientPath(disk))
	}
	if err := h.db.OrderMyPlaylist(uid, order); err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to save the playlist")
		return
	}
	h.respondPlaylistPaths(w, h.playlistReader(r, uid), map[string]any{})
}

func (h *MediaHandler) playlistRequest(w http.ResponseWriter, r *http.Request) (int64, playlistTarget, bool) {
	var t playlistTarget
	uid, ok := userID(r)
	if !ok {
		respondError(w, http.StatusUnauthorized, "Not signed in")
		return 0, t, false
	}
	if err := json.NewDecoder(r.Body).Decode(&t); err != nil {
		respondError(w, http.StatusBadRequest, "Invalid request")
		return 0, t, false
	}
	return uid, t, true
}

func (h *MediaHandler) respondPlaylistPaths(w http.ResponseWriter, p *playlistReader, body map[string]any) {
	paths, err := h.db.MyPlaylist(p.uid)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to load the playlist")
		return
	}
	body["paths"] = p.visible(paths)
	respondJSON(w, http.StatusOK, body)
}

// naturalLess orders paths as clients order a folder's files: numbers by value, letters whatever their case.
func naturalLess(a, b string) bool {
	x, y := strings.ToLower(a), strings.ToLower(b)
	for x != "" && y != "" {
		nx, ny := leadingDigits(x), leadingDigits(y)
		if nx > 0 && ny > 0 {
			dx, dy := strings.TrimLeft(x[:nx], "0"), strings.TrimLeft(y[:ny], "0")
			if len(dx) != len(dy) {
				return len(dx) < len(dy)
			}
			if dx != dy {
				return dx < dy
			}
			x, y = x[nx:], y[ny:]
			continue
		}
		if x[0] != y[0] {
			// A folder's files before the next folder's
			if x[0] == '/' || y[0] == '/' {
				return x[0] == '/'
			}
			return x[0] < y[0]
		}
		x, y = x[1:], y[1:]
	}
	return len(x) < len(y)
}

func leadingDigits(s string) int {
	n := 0
	for n < len(s) && s[n] >= '0' && s[n] <= '9' {
		n++
	}
	return n
}
