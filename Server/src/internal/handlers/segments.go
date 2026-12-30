package handlers

import (
	"encoding/json"
	"net/http"

	"github.com/weirdstreamer/server/internal/auth"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/models"
)

// Intros and credits, for the players' Skip buttons, and each user's shows to skip them in by
// themselves.

type segmentJSON struct {
	Start  float64 `json:"start"`
	End    float64 `json:"end"`
	Source string  `json:"source"` // "chapters", "fingerprint", "black" or "manual"
	// Credits: the video goes on for more than a minute after them (a mid-credits scene), so Skip
	// Credits jumps to their end instead of finishing the video.
	SceneAfter bool `json:"scene_after,omitempty"`
}

// sceneAfterCredits is how long a video must go on after its credits for Skip Credits to stay in it: a
// short preview after an episode's credits still goes on to the next episode.
const sceneAfterCredits = 60.0

type segmentsResponse struct {
	Intro   *segmentJSON `json:"intro,omitempty"`
	Credits *segmentJSON `json:"credits,omitempty"`
	// The credits' later stretches, in order: a film's credits on after a mid-credits scene. Skip Credits works
	// in each as in the credits.
	MoreCredits []*segmentJSON `json:"more_credits,omitempty"`
	AutoSkip    bool           `json:"auto_skip"`         // the user skips this show's intros and credits by themselves
	ShowID      int            `json:"show_id,omitempty"` // the show an episode belongs to
	// What plays after this one: the episode after it (on into the next season), or with playlist=1 what follows
	// it on My Playlist, a video or a song
	Next *playlistItem `json:"next,omitempty"`
	// What this video is, for the players' title
	Metadata *models.ItemMetadata `json:"metadata,omitempty"`
}

func toSegmentJSON(s *database.Span) *segmentJSON {
	if s == nil {
		return nil
	}
	return &segmentJSON{Start: s.Start, End: s.End, Source: s.Source}
}

// GetSegments returns a video's intro and credits, and whether the user skips them by
// themselves: GET /api/media/segments?path=<base64>&playlist=1 (playing from My Playlist)
func (h *MediaHandler) GetSegments(w http.ResponseWriter, r *http.Request) {
	path, ok := h.decodeMediaPath(w, r, r.URL.Query().Get("path"))
	if !ok {
		return
	}
	segs, err := h.db.GetSegments(clientPath(path))
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to load segments")
		return
	}
	resp := segmentsResponse{Intro: toSegmentJSON(segs.Intro), Credits: toSegmentJSON(segs.Credits)}
	if resp.Credits != nil {
		for i := range segs.MoreCredits {
			resp.MoreCredits = append(resp.MoreCredits, toSegmentJSON(&segs.MoreCredits[i]))
		}
		if item, err := h.db.GetMediaItem(path); err == nil {
			for _, c := range append([]*segmentJSON{resp.Credits}, resp.MoreCredits...) {
				c.SceneAfter = item.Duration-c.End > sceneAfterCredits
			}
		}
	}
	if lib, found := libraryForPath(path); found {
		if item := h.continueEntry(lib, path); item != nil {
			resp.ShowID = episodeShow(item)
			resp.Metadata = item.Metadata
		}
		if resp.ShowID != 0 && r.URL.Query().Get("playlist") != "1" {
			if after := h.episodesAfter(r.Context(), lib, resp.ShowID, path); len(after) > 0 {
				if next := clientItem(h.continueEntry(lib, after[0])); next != nil {
					resp.Next = &playlistItem{continueItem: continueItem{MediaItem: *next, LibraryID: lib.ID, LibraryType: lib.Type}}
				}
			}
		}
	}
	if uid, ok := userID(r); ok && r.URL.Query().Get("playlist") == "1" {
		resp.Next = h.playlistReader(r, uid).next(clientPath(path))
	}
	if uid, ok := userID(r); ok && resp.ShowID != 0 {
		resp.AutoSkip = h.db.AutoSkip(uid, resp.ShowID)
	}
	respondJSON(w, http.StatusOK, resp)
}

// SetSegment sets (or, with clear, forgets) a video's intro or credits by hand, for admins:
// PUT /api/media/segments {path, kind: "intro"|"credits", start, end, clear}
func (h *MediaHandler) SetSegment(w http.ResponseWriter, r *http.Request) {
	claims := auth.GetClaims(r.Context())
	if claims == nil || !claims.IsAdmin {
		respondError(w, http.StatusForbidden, "Admin access required")
		return
	}
	var req struct {
		Path  string  `json:"path"`
		Kind  string  `json:"kind"`
		Start float64 `json:"start"`
		End   float64 `json:"end"`
		Clear bool    `json:"clear"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		respondError(w, http.StatusBadRequest, "Invalid request body")
		return
	}
	path, ok := h.decodeMediaPath(w, r, req.Path)
	if !ok {
		return
	}
	if req.Kind != "intro" && req.Kind != "credits" {
		respondError(w, http.StatusBadRequest, "kind must be intro or credits")
		return
	}
	var span *database.Span
	if !req.Clear {
		if req.Start < 0 || req.End <= req.Start {
			respondError(w, http.StatusBadRequest, "end must come after start")
			return
		}
		span = &database.Span{Start: req.Start, End: req.End, Source: "manual"}
	}
	if err := h.db.SetManualSegment(clientPath(path), req.Kind, span); err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to save")
		return
	}
	if req.Clear && h.segments != nil {
		h.segments.Wake() // look at it again
	}
	h.GetSegments(w, withQuery(r, "path", req.Path))
}

// SetAutoSkip turns skipping a show's intros and credits by themselves on or off for the user:
// PUT /api/library/autoskip {tmdb_id, on}
func (h *MediaHandler) SetAutoSkip(w http.ResponseWriter, r *http.Request) {
	uid, ok := userID(r)
	if !ok {
		respondError(w, http.StatusUnauthorized, "Not signed in")
		return
	}
	var req struct {
		TMDBID int  `json:"tmdb_id"`
		On     bool `json:"on"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || req.TMDBID <= 0 {
		respondError(w, http.StatusBadRequest, "tmdb_id is required")
		return
	}
	if err := h.db.SetAutoSkip(uid, req.TMDBID, req.On); err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to save")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// withQuery is r with one query parameter set (to answer a PUT with what a GET would return).
func withQuery(r *http.Request, key, value string) *http.Request {
	q := r.URL.Query()
	q.Set(key, value)
	r2 := r.Clone(r.Context())
	r2.URL.RawQuery = q.Encode()
	return r2
}
