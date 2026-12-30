package handlers

import (
	"context"
	"net/http"
	"path/filepath"
	"sort"
	"strings"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/media"
	"github.com/weirdstreamer/server/internal/models"
)

// StartFaces finds who's on screen in the videos of libraries that recognise actors, until ctx ends.
func (h *MediaHandler) StartFaces(ctx context.Context) {
	h.faces = media.NewFacesJob(h.db, h.streams, func(path string) []media.FacePhoto {
		var out []media.FacePhoto
		for _, c := range h.castOf(path) {
			if rel, ok := strings.CutPrefix(c.Profile, "/artwork/"); ok {
				out = append(out, media.FacePhoto{ID: c.TMDBID, File: filepath.Join(config.GlobalConfig.Media.ArtworkPath, filepath.FromSlash(rel))})
			}
		}
		return out
	})
	go h.faces.Run(ctx)
}

// WakeFaces has the job look again (a library's setting changed).
func (h *MediaHandler) WakeFaces() {
	if h.faces != nil {
		h.faces.Wake()
	}
}

// castOf is a matched video's cast (an episode's: the show's regulars, then its guests), each once.
func (h *MediaHandler) castOf(path string) []models.CreditInfo {
	lib, ok := libraryForPath(path)
	if !ok || h.meta == nil {
		return nil
	}
	d, err := h.meta.Details(lib, path, false)
	if err != nil || d == nil {
		return nil
	}
	seen := map[int]bool{}
	var out []models.CreditInfo
	for _, c := range append(append([]models.CreditInfo{}, d.Cast...), d.GuestStars...) {
		if !seen[c.TMDBID] {
			seen[c.TMDBID] = true
			out = append(out, c)
		}
	}
	return out
}

type scenePerson struct {
	ID        int    `json:"id"`
	Name      string `json:"name"`
	Character string `json:"character,omitempty"`
	Photo     string `json:"photo,omitempty"`
	Times     []int  `json:"times"`  // seconds of the preview frames they were recognised in
	Scenes    []int  `json:"scenes"` // where each of their scenes starts
}

// sceneGap: recognised again after this long unseen, a person is in another scene.
const sceneGap = 60

// sceneStarts gives the first of each run of times (sorted) closer than sceneGap.
func sceneStarts(times []int) []int {
	var out []int
	for i, t := range times {
		if i == 0 || t-times[i-1] > sceneGap {
			out = append(out, t)
		}
	}
	return out
}

// GetScenes says who's on screen when in a video: GET /api/media/scenes?path=<base64>. No people when
// its library doesn't recognise actors, or it hasn't been looked at yet.
func (h *MediaHandler) GetScenes(w http.ResponseWriter, r *http.Request) {
	path, ok := h.decodeMediaPath(w, r, r.URL.Query().Get("path"))
	if !ok {
		return
	}
	resp := struct {
		LibraryID string        `json:"library_id"`
		Title     int           `json:"title,omitempty"` // a disc's: the title they're in (its frames')
		People    []scenePerson `json:"people"`          // in the cast's order
	}{People: []scenePerson{}}
	lib, found := libraryForPath(path)
	if found && lib.RecognizeActors && lib.TMDB() {
		resp.LibraryID = lib.ID
		scenes, err := h.db.ActorScenes(clientPath(path))
		if err != nil {
			respondError(w, http.StatusInternalServerError, "Failed to load the scenes")
			return
		}
		if len(scenes) > 0 {
			resp.Title = media.TrickplayTitle(path)
			for _, c := range h.castOf(path) {
				if at := scenes[c.TMDBID]; len(at) > 0 {
					sort.Ints(at)
					resp.People = append(resp.People, scenePerson{c.TMDBID, c.Name, c.Character, c.Profile, at, sceneStarts(at)})
				}
			}
		}
	}
	respondJSON(w, http.StatusOK, resp)
}
