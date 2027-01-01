package handlers

import (
	"net/http"
	"strconv"
)

// GetEpisodeCast says who's in an episode: GET /api/media/cast?path=<base64>&season=<n>&episode=<n>, path
// one of its files (which may hold more than one episode, so the season and episode are named).
func (h *MediaHandler) GetEpisodeCast(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	path, ok := h.decodeMediaPath(w, r, q.Get("path"))
	if !ok {
		return
	}
	season, err1 := strconv.Atoi(q.Get("season"))
	episode, err2 := strconv.Atoi(q.Get("episode"))
	if err1 != nil || err2 != nil || season < 0 || episode < 0 {
		respondError(w, http.StatusBadRequest, "season and episode are required")
		return
	}
	lib, found := libraryForPath(path)
	if !found || h.meta == nil {
		respondError(w, http.StatusNotFound, "Not an episode")
		return
	}
	d, err := h.meta.Details(lib, path, false)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to load the cast")
		return
	}
	if d == nil || d.Kind != "episode" {
		respondError(w, http.StatusNotFound, "Not an episode")
		return
	}
	seen := map[int]bool{}
	if lib.RecognizeActors {
		scenes, err := h.db.ActorScenes(clientPath(path))
		if err != nil {
			respondError(w, http.StatusInternalServerError, "Failed to load the scenes")
			return
		}
		for id, at := range scenes {
			seen[id] = len(at) > 0
		}
	}
	cast, err := h.meta.EpisodeCast(r.Context(), d.TMDBID, season, episode, seen)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to load the cast")
		return
	}
	respondJSON(w, http.StatusOK, cast)
}
