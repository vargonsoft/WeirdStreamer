package handlers

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/models"
)

// Slideshows: the account's own named lists of photos, videos and songs, each played as a whole from the home
// screen's Slideshows row. Items are added as My Playlist's are (playlistTarget: files, a title, a season, an
// album, a folder), photos too, and stay once shown. Playing one changes no video's progress.

// slideshowSeconds is how long a photo without a time of its own (0) is shown. Clients take it from the replies
// (default_seconds) and keep 0 as 0, so changing it here changes every such photo.
const slideshowSeconds = 5

// maxSlideshowSeconds is the longest a photo can be shown.
const maxSlideshowSeconds = 3600

type slideshowItemJSON struct {
	playlistItem
	Seconds int `json:"seconds"` // a photo's own time, 0 the default
}

type slideshowSummary struct {
	ID       int64    `json:"id"`
	Name     string   `json:"name"`
	Count    int      `json:"count"`
	Pictures []string `json:"pictures,omitempty"` // its first four items', for its card
}

// Slideshows lists the account's slideshows by name: GET /api/slideshows → {"slideshows", "default_seconds"}
func (h *MediaHandler) Slideshows(w http.ResponseWriter, r *http.Request) {
	uid, ok := userID(r)
	if !ok {
		respondError(w, http.StatusUnauthorized, "Not signed in")
		return
	}
	shows, err := h.db.Slideshows(uid)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to list the slideshows")
		return
	}
	p := h.slideshowReader(r, uid)
	out := make([]slideshowSummary, 0, len(shows))
	for _, s := range shows {
		sum := slideshowSummary{ID: s.ID, Name: s.Name}
		for _, it := range s.Items {
			item, _ := p.find(it.Path)
			if item == nil {
				continue
			}
			sum.Count++
			if len(sum.Pictures) < 4 {
				if e := p.entry(it.Path); e != nil && picture(e) != "" {
					sum.Pictures = append(sum.Pictures, picture(e))
				}
			}
		}
		out = append(out, sum)
	}
	respondJSON(w, http.StatusOK, map[string]any{"slideshows": out, "default_seconds": slideshowSeconds})
}

// picture is an entry's: a song's cover, an episode's still, a movie's backdrop, else its thumbnail.
func picture(e *playlistItem) string {
	if e.Track != nil {
		return e.Track.Cover
	}
	if m := e.Metadata; m != nil {
		if m.Still != "" {
			return m.Still
		}
		if m.Backdrop != "" {
			return m.Backdrop
		}
	}
	return e.ThumbnailURL
}

func (h *MediaHandler) slideshowReader(r *http.Request, uid int64) *playlistReader {
	p := h.playlistReader(r, uid)
	p.photos = true
	return p
}

// Slideshow is one of the account's slideshows: GET /api/slideshow?id= → {"id", "name", "items",
// "default_seconds"}. An item is as My Playlist's, a photo's with its type image, and has its seconds.
func (h *MediaHandler) Slideshow(w http.ResponseWriter, r *http.Request) {
	id, _ := strconv.ParseInt(r.URL.Query().Get("id"), 10, 64)
	h.respondSlideshow(w, r, id)
}

func (h *MediaHandler) respondSlideshow(w http.ResponseWriter, r *http.Request, id int64) {
	uid, ok := userID(r)
	if !ok {
		respondError(w, http.StatusUnauthorized, "Not signed in")
		return
	}
	s, err := h.db.Slideshow(uid, id)
	if err != nil {
		slideshowFailed(w, err)
		return
	}
	p := h.slideshowReader(r, uid)
	items := make([]slideshowItemJSON, 0, len(s.Items))
	for _, it := range s.Items {
		if e := p.entry(it.Path); e != nil {
			e.Playback = nil // it's shown whole, from its start
			items = append(items, slideshowItemJSON{playlistItem: *e, Seconds: it.Seconds})
		}
	}
	respondJSON(w, http.StatusOK, map[string]any{"id": s.ID, "name": s.Name, "items": items, "default_seconds": slideshowSeconds})
}

func slideshowFailed(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, database.ErrNoSlideshow):
		respondError(w, http.StatusNotFound, "Slideshow not found")
	case errors.Is(err, database.ErrSlideshowFull):
		respondError(w, http.StatusConflict, "A slideshow holds up to "+strconv.Itoa(database.MaxSlideshow)+" items")
	default:
		respondError(w, http.StatusInternalServerError, "Failed to save the slideshow")
	}
}

// AddToSlideshow adds a target's files (playlistTarget, photos too) at the end of a slideshow, or of a new one:
// POST /api/slideshow {"id" or "name", …the target} → {"id", "name", "added"}
func (h *MediaHandler) AddToSlideshow(w http.ResponseWriter, r *http.Request) {
	uid, ok := userID(r)
	if !ok {
		respondError(w, http.StatusUnauthorized, "Not signed in")
		return
	}
	var body struct {
		playlistTarget
		ID   int64  `json:"id"`
		Name string `json:"name"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		respondError(w, http.StatusBadRequest, "Invalid request")
		return
	}
	name, named := cleanPlaylistName(body.Name)
	if body.ID == 0 && !named {
		respondError(w, http.StatusBadRequest, "A slideshow needs a name (up to 200 characters)")
		return
	}
	groups, ok := h.targetGroups(w, r, body.playlistTarget, true)
	if !ok {
		return
	}
	p := h.slideshowReader(r, uid)
	var paths []string
	for _, g := range groups {
		if item, _ := p.find(g[0]); item != nil {
			paths = append(paths, g[0])
		}
	}
	if len(paths) == 0 {
		respondError(w, http.StatusBadRequest, "There's nothing to show in it")
		return
	}
	if len(paths) > database.MaxSlideshow {
		slideshowFailed(w, database.ErrSlideshowFull)
		return
	}
	id := body.ID
	if id == 0 {
		var err error
		if id, err = h.db.CreateSlideshow(uid, name); err != nil {
			slideshowFailed(w, err)
			return
		}
	} else {
		s, err := h.db.Slideshow(uid, id)
		if err != nil {
			slideshowFailed(w, err)
			return
		}
		name = s.Name
	}
	added, err := h.db.AddToSlideshow(uid, id, paths)
	if err != nil {
		slideshowFailed(w, err)
		return
	}
	respondJSON(w, http.StatusOK, map[string]any{"id": id, "name": name, "added": added})
}

// ChangeSlideshow renames a slideshow, or makes its items those given, in that order with those times (one left
// out leaves it): PUT /api/slideshow {"id", "name"?, "items"?: [{"path": base64 client path, "seconds"}]} → the
// slideshow
func (h *MediaHandler) ChangeSlideshow(w http.ResponseWriter, r *http.Request) {
	uid, ok := userID(r)
	if !ok {
		respondError(w, http.StatusUnauthorized, "Not signed in")
		return
	}
	var body struct {
		ID    int64   `json:"id"`
		Name  *string `json:"name"`
		Items *[]struct {
			Path    string `json:"path"`
			Seconds int    `json:"seconds"`
		} `json:"items"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		respondError(w, http.StatusBadRequest, "Invalid request")
		return
	}
	var name string
	if body.Name != nil {
		if name, ok = cleanPlaylistName(*body.Name); !ok {
			respondError(w, http.StatusBadRequest, "A slideshow needs a name (up to 200 characters)")
			return
		}
	}
	if body.Items != nil {
		items := make([]database.SlideshowItem, 0, len(*body.Items))
		for _, it := range *body.Items {
			raw, err := base64.StdEncoding.DecodeString(it.Path)
			if err != nil || it.Seconds < 0 || it.Seconds > maxSlideshowSeconds {
				respondError(w, http.StatusBadRequest, "Invalid request")
				return
			}
			items = append(items, database.SlideshowItem{Path: string(raw), Seconds: it.Seconds}) // only ones in it already count
		}
		p := h.slideshowReader(r, uid)
		hidden := func(path string) bool { item, _ := p.find(path); return item == nil }
		if err := h.db.SetSlideshowItems(uid, body.ID, items, hidden); err != nil {
			slideshowFailed(w, err)
			return
		}
	}
	if body.Name != nil {
		if err := h.db.RenameSlideshow(uid, body.ID, name); err != nil {
			slideshowFailed(w, err)
			return
		}
	}
	h.respondSlideshow(w, r, body.ID)
}

// DeleteSlideshow deletes one of the account's slideshows: DELETE /api/slideshow?id=
func (h *MediaHandler) DeleteSlideshow(w http.ResponseWriter, r *http.Request) {
	uid, ok := userID(r)
	if !ok {
		respondError(w, http.StatusUnauthorized, "Not signed in")
		return
	}
	id, _ := strconv.ParseInt(r.URL.Query().Get("id"), 10, 64)
	if err := h.db.DeleteSlideshow(uid, id); err != nil {
		slideshowFailed(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// photoEntry is a photo as a slideshow gives it.
func (p *playlistReader) photoEntry(lib config.MediaPath, item *models.MediaItem) *playlistItem {
	return &playlistItem{continueItem: continueItem{MediaItem: *clientItem(item), LibraryID: lib.ID, LibraryType: lib.Type}}
}
