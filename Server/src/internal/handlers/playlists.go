package handlers

import (
	"encoding/json"
	"net/http"
	"path"
	"strconv"
	"strings"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
)

// Playlists (docs/MUSIC.md, Playlists): each account's own, of tracks from any music library it can
// open. A track it can't open now, or gone from its library, is listed as missing (its name from its
// path), never with anything from the library.

type playlistJSON struct {
	ID          int64    `json:"id"`
	Name        string   `json:"name"`
	Description string   `json:"description,omitempty"`
	TrackCount  int      `json:"track_count"`
	Duration    float64  `json:"duration"`
	Covers      []string `json:"covers"` // its first four albums' covers, for its collage
	Created     int64    `json:"created"`
	Updated     int64    `json:"updated"`
}

type playlistTrackJSON struct {
	musicTrackJSON
	LibraryID string `json:"library_id,omitempty"`
	Missing   bool   `json:"missing,omitempty"`
}

// playlistTracks resolves a playlist's client paths into tracks, each library's index read once.
func (h *MediaHandler) playlistTracks(r *http.Request, paths []string) []playlistTrackJSON {
	reqs := map[string]*musicRequest{}
	uid, _ := userID(r)
	out := make([]playlistTrackJSON, 0, len(paths))
	for _, client := range paths {
		missing := playlistTrackJSON{musicTrackJSON: musicTrackJSON{Path: client,
			Title: strings.TrimSuffix(path.Base(client), path.Ext(client))}, Missing: true}
		disk, _, ok := config.DiskPath(client)
		if !ok {
			out = append(out, missing)
			continue
		}
		lib, ok := libraryForPath(disk)
		if !ok || !lib.Music() || !h.canAccessLibrary(r, lib) {
			out = append(out, missing)
			continue
		}
		m, ok := reqs[lib.ID]
		if !ok {
			if x, err := h.music.For(lib); err == nil {
				m = &musicRequest{lib: lib, index: x}
				m.plays, _ = h.db.MusicPlays(uid, lib.ID)
			}
			reqs[lib.ID] = m
		}
		if m == nil {
			out = append(out, missing)
			continue
		}
		t := m.index.Track(disk)
		if t == nil {
			out = append(out, missing)
			continue
		}
		out = append(out, playlistTrackJSON{musicTrackJSON: m.track(t), LibraryID: lib.ID})
	}
	return out
}

func playlistSummary(p database.Playlist, tracks []playlistTrackJSON) playlistJSON {
	j := playlistJSON{ID: p.ID, Name: p.Name, Description: p.Description, TrackCount: len(tracks),
		Covers: []string{}, Created: p.Created, Updated: p.Updated}
	seen := map[string]bool{}
	for _, t := range tracks {
		j.Duration += t.Duration
		if t.Cover != "" && !seen[t.AlbumID] && len(j.Covers) < 4 {
			seen[t.AlbumID] = true
			j.Covers = append(j.Covers, t.Cover)
		}
	}
	return j
}

// MusicPlaylists lists the account's playlists, the latest changed first: GET /api/music/playlists
func (h *MediaHandler) MusicPlaylists(w http.ResponseWriter, r *http.Request) {
	uid, ok := userID(r)
	if !ok {
		respondError(w, http.StatusUnauthorized, "Not signed in")
		return
	}
	list, err := h.db.Playlists(uid)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to list the playlists")
		return
	}
	out := make([]playlistJSON, 0, len(list))
	for _, p := range list {
		out = append(out, playlistSummary(p, h.playlistTracks(r, p.Paths)))
	}
	respondJSON(w, http.StatusOK, map[string]any{"playlists": out})
}

// MusicPlaylist is one of the account's playlists with its tracks: GET /api/music/playlist?id=
func (h *MediaHandler) MusicPlaylist(w http.ResponseWriter, r *http.Request) {
	p, ok := h.ownPlaylist(w, r, r.URL.Query().Get("id"))
	if !ok {
		return
	}
	tracks := h.playlistTracks(r, p.Paths)
	respondJSON(w, http.StatusOK, map[string]any{"playlist": playlistSummary(*p, tracks), "tracks": tracks})
}

func (h *MediaHandler) ownPlaylist(w http.ResponseWriter, r *http.Request, idText string) (*database.Playlist, bool) {
	uid, ok := userID(r)
	if !ok {
		respondError(w, http.StatusUnauthorized, "Not signed in")
		return nil, false
	}
	id, err := strconv.ParseInt(idText, 10, 64)
	if err != nil {
		respondError(w, http.StatusBadRequest, "Invalid playlist")
		return nil, false
	}
	p, err := h.db.Playlist(uid, id)
	if err == database.ErrNoPlaylist {
		respondError(w, http.StatusNotFound, "Playlist not found")
		return nil, false
	}
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to read the playlist")
		return nil, false
	}
	return p, true
}

// playlistAdditions turns the tracks to add (base64 client paths, as every request sends them) into
// client paths, refusing any the account can't open or that aren't a music library's audio.
func (h *MediaHandler) playlistAdditions(w http.ResponseWriter, r *http.Request, encoded []string) ([]string, bool) {
	out := make([]string, 0, len(encoded))
	for _, e := range encoded {
		disk, ok := h.decodeMediaPath(w, r, e)
		if !ok {
			return nil, false
		}
		lib, found := libraryForPath(disk)
		if !found || !lib.Music() || !config.IsAudio(disk) {
			respondError(w, http.StatusBadRequest, "Not a music library's track")
			return nil, false
		}
		out = append(out, clientPath(disk))
	}
	return out, true
}

func cleanPlaylistName(name string) (string, bool) {
	name = strings.TrimSpace(name)
	return name, name != "" && len(name) <= 200
}

// CreatePlaylist makes the account a playlist:
// POST /api/music/playlists {"name", "description", "paths": [base64 client paths]} → {"id"}
func (h *MediaHandler) CreatePlaylist(w http.ResponseWriter, r *http.Request) {
	uid, ok := userID(r)
	if !ok {
		respondError(w, http.StatusUnauthorized, "Not signed in")
		return
	}
	var body struct {
		Name        string   `json:"name"`
		Description string   `json:"description"`
		Paths       []string `json:"paths"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		respondError(w, http.StatusBadRequest, "Invalid request")
		return
	}
	name, ok := cleanPlaylistName(body.Name)
	if !ok {
		respondError(w, http.StatusBadRequest, "A playlist needs a name (up to 200 characters)")
		return
	}
	paths, ok := h.playlistAdditions(w, r, body.Paths)
	if !ok {
		return
	}
	id, err := h.db.CreatePlaylist(uid, name, strings.TrimSpace(body.Description), paths)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to save the playlist")
		return
	}
	respondJSON(w, http.StatusOK, map[string]any{"id": id})
}

// ChangePlaylist changes one of the account's playlists:
// PUT /api/music/playlists {"id", "name"?, "description"?, "order"?, "add"?, "at"?}
// order: the tracks to keep, by their positions now, in their new order (those left out are removed);
// add: tracks to add (base64 client paths), at position at of the list after order (default: the end).
func (h *MediaHandler) ChangePlaylist(w http.ResponseWriter, r *http.Request) {
	var body struct {
		ID          int64    `json:"id"`
		Name        *string  `json:"name"`
		Description *string  `json:"description"`
		Order       []int    `json:"order"`
		Add         []string `json:"add"`
		At          *int     `json:"at"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		respondError(w, http.StatusBadRequest, "Invalid request")
		return
	}
	p, ok := h.ownPlaylist(w, r, strconv.FormatInt(body.ID, 10))
	if !ok {
		return
	}
	change := database.PlaylistChange{Description: body.Description}
	if body.Name != nil {
		name, ok := cleanPlaylistName(*body.Name)
		if !ok {
			respondError(w, http.StatusBadRequest, "A playlist needs a name (up to 200 characters)")
			return
		}
		change.Name = &name
	}
	if body.Order != nil || len(body.Add) > 0 {
		paths := p.Paths
		if body.Order != nil {
			paths = make([]string, 0, len(body.Order))
			for _, i := range body.Order {
				if i < 0 || i >= len(p.Paths) {
					respondError(w, http.StatusConflict, "The playlist has changed: load it again")
					return
				}
				paths = append(paths, p.Paths[i])
			}
		}
		added, ok := h.playlistAdditions(w, r, body.Add)
		if !ok {
			return
		}
		at := len(paths)
		if body.At != nil && *body.At >= 0 && *body.At < at {
			at = *body.At
		}
		change.Paths = append(append(append([]string{}, paths[:at]...), added...), paths[at:]...)
	}
	uid, _ := userID(r)
	if err := h.db.ChangePlaylist(uid, p.ID, change); err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to save the playlist")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// DeletePlaylist deletes one of the account's playlists: DELETE /api/music/playlists?id=
func (h *MediaHandler) DeletePlaylist(w http.ResponseWriter, r *http.Request) {
	p, ok := h.ownPlaylist(w, r, r.URL.Query().Get("id"))
	if !ok {
		return
	}
	uid, _ := userID(r)
	if err := h.db.DeletePlaylist(uid, p.ID); err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to delete the playlist")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
