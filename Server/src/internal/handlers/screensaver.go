package handlers

import (
	"context"
	"encoding/base64"
	"log"
	"math/rand/v2"
	"net/http"
	"net/url"
	"path/filepath"
	"slices"
	"strings"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/media"
)

// screensaverPerLibrary is how many of a library's pictures one reply holds at most, so that a library of
// thousands of photos doesn't crowd out the movies.
const screensaverPerLibrary = 40

type screensaverPicture struct {
	Title string `json:"title"`
	Year  int    `json:"year,omitempty"`
	Image string `json:"image"`
	Small bool   `json:"small,omitempty"` // a thumbnail or an album's cover: too small to fill a screen
}

type screensaverLibrary struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

// Screensaver gives a device pictures for its screensaver, picked at random and shuffled: GET
// /api/screensaver?skip=<library IDs, comma separated>. They're from the libraries with showInScreensaver the
// account can open, all listed in libraries, without those the device skips.
func (h *MediaHandler) Screensaver(w http.ResponseWriter, r *http.Request) {
	skip := strings.Split(r.URL.Query().Get("skip"), ",")
	resp := struct {
		Libraries []screensaverLibrary `json:"libraries"`
		Pictures  []screensaverPicture `json:"pictures"`
	}{[]screensaverLibrary{}, []screensaverPicture{}}
	for _, lib := range config.GlobalConfig.Media.Paths {
		if !lib.ShowInScreensaver || !h.canAccessLibrary(r, lib) {
			continue
		}
		resp.Libraries = append(resp.Libraries, screensaverLibrary{lib.ID, lib.Name})
		if slices.Contains(skip, lib.ID) {
			continue
		}
		pictures, err := h.libraryPictures(r.Context(), lib)
		if err != nil {
			log.Printf("[SCREENSAVER] %s: %v", lib.Name, err)
		}
		resp.Pictures = append(resp.Pictures, pickPictures(pictures)...)
	}
	shuffle(resp.Pictures)
	respondJSON(w, http.StatusOK, resp)
}

func shuffle[T any](list []T) {
	rand.Shuffle(len(list), func(i, j int) { list[i], list[j] = list[j], list[i] })
}

func pickPictures(list []screensaverPicture) []screensaverPicture {
	shuffle(list)
	return list[:min(len(list), screensaverPerLibrary)]
}

// libraryPictures are a library's: movies' and shows' backgrounds, and the thumbnails of what has no match;
// albums' covers; or its photos themselves and videos' thumbnails.
func (h *MediaHandler) libraryPictures(ctx context.Context, lib config.MediaPath) ([]screensaverPicture, error) {
	var out []screensaverPicture
	if lib.Music() {
		x, err := h.music.For(lib)
		if err != nil {
			return nil, err
		}
		for _, a := range (&musicRequest{lib: lib, index: x}).albums(x.Albums) {
			if a.Cover != "" {
				out = append(out, screensaverPicture{Title: a.Title, Year: a.Year, Image: a.Cover + "&size=600", Small: true})
			}
		}
		return out, nil
	}
	if lib.TMDB() && h.meta != nil {
		titles, unmatched, err := h.meta.Backdrops(ctx, lib)
		if err != nil {
			return nil, err
		}
		for _, t := range titles {
			out = append(out, screensaverPicture{Title: t.Title, Year: t.Year, Image: t.URL})
		}
		shuffle(unmatched)
		for _, path := range unmatched[:min(len(unmatched), screensaverPerLibrary)] {
			if item, err := h.db.GetMediaItem(path); err == nil && item.ThumbnailURL != "" {
				out = append(out, screensaverPicture{Title: pictureTitle(lib, path, false), Image: item.ThumbnailURL, Small: true})
			}
		}
		return out, nil
	}
	for _, root := range lib.Roots() {
		items, err := h.db.RandomPictures(root, screensaverPerLibrary*2) // some may be another library's, inside it
		if err != nil {
			return out, err
		}
		for _, item := range items {
			if !config.InLibrary(item.Path, lib) || !media.Answers(item.Path) {
				continue
			}
			p := screensaverPicture{Title: pictureTitle(lib, item.Path, item.Type == "image"), Image: item.ThumbnailURL, Small: true}
			if item.Type == "image" {
				p.Small = false
				p.Image = "/api/media/stream?path=" + url.QueryEscape(base64.StdEncoding.EncodeToString([]byte(clientPath(item.Path))))
			} else if media.IsLivePhotoPartner(item.Path) {
				continue
			}
			out = append(out, p)
		}
	}
	return out, nil
}

// pictureTitle names a file with no title of its own: a photo by its folder (the library when it's in no
// folder), a video by its name.
func pictureTitle(lib config.MediaPath, path string, photo bool) string {
	if !photo {
		return strings.TrimSuffix(filepath.Base(path), filepath.Ext(path))
	}
	if parts := strings.Split(clientPath(path), "/"); len(parts) > 2 {
		return parts[len(parts)-2]
	}
	return lib.Name
}
