package handlers

import (
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"net/http"
	"os"
	"slices"
	"strings"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/media"
)

// Settings' libraries (admins; Server tab: a list, each opened in its own dialog): GET, POST, PUT and
// DELETE /api/admin/libraries and POST /api/admin/libraries/order. Each saves config.yml at once. A
// library's folders are disk paths: only admins see them.

// maxHiddenListed is how many hidden files a library's reply names (all are counted).
const maxHiddenListed = 20

type adminLibrary struct {
	config.MediaPath
	Typed       bool               `json:"typed"`        // a typed channel of the Guide uses it
	Missing     []missingFolder    `json:"missing"`      // its folders that can't be read
	Hidden      int                `json:"hidden"`       // files an earlier folder has too (the last scan's)
	HiddenFiles []media.HiddenFile `json:"hidden_files"` // the first maxHiddenListed of them
}

type missingFolder struct {
	Folder string `json:"folder"`
	Reason string `json:"reason"`
}

type adminLibraries struct {
	Libraries []adminLibrary `json:"libraries"`
	Groups    []string       `json:"groups"`
}

func librariesReply() adminLibraries {
	cfg := config.GlobalConfig
	out := adminLibraries{Libraries: []adminLibrary{}, Groups: append([]string{}, cfg.Groups...)}
	for _, p := range cfg.Media.Paths {
		a := adminLibrary{MediaPath: p, Typed: cfg.InTypedChannel(p.ID), Missing: []missingFolder{}}
		if a.Groups == nil {
			a.Groups = []string{}
		}
		if a.Folders == nil {
			a.Folders = []string{}
		}
		for _, root := range p.Roots() {
			if reason := folderProblem(root); reason != "" {
				a.Missing = append(a.Missing, missingFolder{Folder: root, Reason: reason})
			}
		}
		hidden := media.HiddenFiles(p.ID)
		a.Hidden = len(hidden)
		a.HiddenFiles = hidden[:min(len(hidden), maxHiddenListed)]
		if a.HiddenFiles == nil {
			a.HiddenFiles = []media.HiddenFile{}
		}
		out.Libraries = append(out.Libraries, a)
	}
	return out
}

// folderProblem says why a library's folder can't be used ("" when it can).
func folderProblem(folder string) string {
	info, err := os.Stat(folder)
	switch {
	case errors.Is(err, fs.ErrNotExist):
		return "It isn't there (a disk or share not mounted?)"
	case errors.Is(err, fs.ErrPermission):
		return "The server isn't allowed to read it"
	case err != nil:
		return "It can't be read: " + err.Error()
	case !info.IsDir():
		return "It isn't a folder"
	}
	f, err := os.Open(folder)
	if err == nil {
		_, err = f.ReadDir(1)
		f.Close()
	}
	switch {
	case err == nil || errors.Is(err, io.EOF):
		return ""
	case errors.Is(err, fs.ErrPermission):
		return "The server isn't allowed to read it"
	}
	return "It can't be read: " + err.Error()
}

// Libraries lists the libraries with their problems: GET /api/admin/libraries.
func (h *ConfigHandler) Libraries(w http.ResponseWriter, r *http.Request) {
	if !h.requireAdmin(w, r) {
		return
	}
	respondJSON(w, http.StatusOK, librariesReply())
}

// libraryBody is a library as Settings sends it.
type libraryBody struct {
	ID                   string   `json:"id"`
	Name                 string   `json:"name"`
	Paths                []string `json:"paths"`
	Type                 string   `json:"type"`
	Groups               []string `json:"groups"`
	ContinueWatchingMode string   `json:"continueWatchingMode"`
	ShowNewAdditions     string   `json:"showNewAdditions"`
	ShowInGuide          string   `json:"showInGuide"`
	GuideFiller          bool     `json:"guideFiller"`
}

func (b libraryBody) into(p *config.MediaPath) error {
	p.Name = strings.TrimSpace(b.Name)
	if p.Name == "" {
		return errors.New("A library needs a name")
	}
	p.Folders = nil
	for _, f := range b.Paths {
		if f = strings.TrimSpace(f); f != "" {
			p.Folders = append(p.Folders, f)
		}
	}
	if len(p.Folders) == 0 {
		return errors.New("A library needs a folder")
	}
	p.Type, p.Groups = b.Type, append([]string{}, b.Groups...)
	p.ContinueWatchingMode, p.ShowNewAdditions = b.ContinueWatchingMode, b.ShowNewAdditions
	p.ShowInGuide, p.GuideFiller = b.ShowInGuide, b.GuideFiller
	return nil
}

// AddLibrary adds a library: POST /api/admin/libraries {"name", "paths", "type", "groups", …}. It
// answers with the libraries, and a scan starts.
func (h *ConfigHandler) AddLibrary(w http.ResponseWriter, r *http.Request) {
	var body libraryBody
	if !h.requireAdmin(w, r) || !decodeBody(w, r, &body) {
		return
	}
	var lib config.MediaPath
	if err := body.into(&lib); err != nil {
		respondError(w, http.StatusBadRequest, err.Error())
		return
	}
	c := currentConfig()
	c.Media.Paths = append(c.Media.Paths, lib)
	h.saveLibraries(w, &c, true)
}

// UpdateLibrary changes a library: PUT /api/admin/libraries {"id", …} (every field, as AddLibrary's).
func (h *ConfigHandler) UpdateLibrary(w http.ResponseWriter, r *http.Request) {
	var body libraryBody
	if !h.requireAdmin(w, r) || !decodeBody(w, r, &body) {
		return
	}
	c := currentConfig()
	i := slices.IndexFunc(c.Media.Paths, func(p config.MediaPath) bool { return p.ID == body.ID && body.ID != "" })
	if i < 0 {
		respondError(w, http.StatusNotFound, "No such library")
		return
	}
	before := slices.Clone(c.Media.Paths[i].Folders)
	if err := body.into(&c.Media.Paths[i]); err != nil {
		respondError(w, http.StatusBadRequest, err.Error())
		return
	}
	h.saveLibraries(w, &c, !slices.Equal(before, c.Media.Paths[i].Folders))
}

// DeleteLibrary removes a library: DELETE /api/admin/libraries?id=. Its files stay on disk, and what's
// stored by their client paths (progress, matches) stays for a library with that ID again.
func (h *ConfigHandler) DeleteLibrary(w http.ResponseWriter, r *http.Request) {
	if !h.requireAdmin(w, r) {
		return
	}
	id := r.URL.Query().Get("id")
	c := currentConfig()
	i := slices.IndexFunc(c.Media.Paths, func(p config.MediaPath) bool { return p.ID == id && id != "" })
	if i < 0 {
		respondError(w, http.StatusNotFound, "No such library")
		return
	}
	c.Media.Paths = slices.Delete(c.Media.Paths, i, i+1)
	h.saveLibraries(w, &c, false)
}

// OrderLibraries puts the libraries in the order given: POST /api/admin/libraries/order {"ids": […]}
// (every library's ID once). The home screen lists them in that order.
func (h *ConfigHandler) OrderLibraries(w http.ResponseWriter, r *http.Request) {
	var body struct {
		IDs []string `json:"ids"`
	}
	if !h.requireAdmin(w, r) || !decodeBody(w, r, &body) {
		return
	}
	c := currentConfig()
	if len(body.IDs) != len(c.Media.Paths) {
		respondError(w, http.StatusBadRequest, "Every library must be listed once")
		return
	}
	ordered := make([]config.MediaPath, 0, len(body.IDs))
	for _, id := range body.IDs {
		i := slices.IndexFunc(c.Media.Paths, func(p config.MediaPath) bool { return p.ID == id })
		if i < 0 || slices.ContainsFunc(ordered, func(p config.MediaPath) bool { return p.ID == id }) {
			respondError(w, http.StatusBadRequest, "Every library must be listed once")
			return
		}
		ordered = append(ordered, c.Media.Paths[i])
	}
	c.Media.Paths = ordered
	h.saveLibraries(w, &c, false)
}

func (h *ConfigHandler) saveLibraries(w http.ResponseWriter, c *config.Config, foldersChanged bool) {
	if status, err := h.saveConfig(c); err != nil {
		respondError(w, status, err.Error())
		return
	}
	if foldersChanged && h.scan != nil {
		h.scan()
	}
	respondJSON(w, http.StatusOK, librariesReply())
}

// OnFoldersChanged registers what runs when a library's folders change (a scan).
func (h *ConfigHandler) OnFoldersChanged(fn func()) { h.scan = fn }

func decodeBody(w http.ResponseWriter, r *http.Request, v any) bool {
	if err := json.NewDecoder(r.Body).Decode(v); err != nil {
		respondError(w, http.StatusBadRequest, "Invalid request body")
		return false
	}
	return true
}
