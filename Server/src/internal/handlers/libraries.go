package handlers

import (
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"log"
	"net/http"
	"os"
	"path/filepath"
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
	Libraries  []adminLibrary `json:"libraries"`
	Groups     []string       `json:"groups"`
	FacesReady bool           `json:"faces_ready"` // face matching is installed (recognizeActors works)
}

func librariesReply() adminLibraries {
	cfg := config.GlobalConfig
	out := adminLibraries{Libraries: []adminLibrary{}, Groups: append([]string{}, cfg.Groups...), FacesReady: media.FacesReady()}
	for _, p := range cfg.Media.Paths {
		a := adminLibrary{MediaPath: p, Typed: cfg.InTypedChannel(p.ID), Missing: []missingFolder{}}
		if a.Groups == nil {
			a.Groups = []string{}
		}
		if a.Folders == nil {
			a.Folders = []config.LibraryFolder{}
		}
		for _, f := range p.Folders {
			if root, err := filepath.Abs(f.Path); err == nil && strings.TrimSpace(f.Path) != "" {
				if reason := folderProblem(root); reason != "" {
					a.Missing = append(a.Missing, missingFolder{Folder: f.AsWritten(), Reason: reason})
				}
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
	if !media.Answers(folder) {
		return "The disk or share isn't answering"
	}
	info, err := os.Stat(folder)
	switch {
	case errors.Is(err, fs.ErrNotExist):
		return "Folder not found. Is the disk or share mounted?"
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
	ID                   string                 `json:"id"`
	Name                 string                 `json:"name"`
	Paths                []config.LibraryFolder `json:"paths"`
	Type                 string                 `json:"type"`
	Groups               []string               `json:"groups"`
	ContinueWatchingMode string                 `json:"continueWatchingMode"`
	ShowNewAdditions     string                 `json:"showNewAdditions"`
	ShowInGuide          string                 `json:"showInGuide"`
	GuideFiller          bool                   `json:"guideFiller"`
	RecognizeActors      bool                   `json:"recognizeActors"`
	ShowInScreensaver    bool                   `json:"showInScreensaver"`
}

func (b libraryBody) into(p *config.MediaPath) error {
	p.Name = strings.TrimSpace(b.Name)
	if p.Name == "" {
		return errors.New("A library needs a name")
	}
	p.Folders = nil
	for _, f := range b.Paths {
		if f.Path = strings.TrimSpace(f.Path); f.Path != "" {
			p.Folders = append(p.Folders, f)
		}
	}
	if len(p.Folders) == 0 {
		return errors.New("A library needs a folder")
	}
	p.Type, p.Groups = b.Type, append([]string{}, b.Groups...)
	p.ContinueWatchingMode, p.ShowNewAdditions = b.ContinueWatchingMode, b.ShowNewAdditions
	p.ShowInGuide, p.GuideFiller = b.ShowInGuide, b.GuideFiller
	p.RecognizeActors = b.RecognizeActors && p.TMDB()
	p.ShowInScreensaver = b.ShowInScreensaver
	return nil
}

// AddLibrary adds a library: POST /api/admin/libraries {"name", "paths": [{"path", "asFolder", "name"}],
// "type", "groups", …}. It answers with the libraries, and a scan starts.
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
	recognized := c.Media.Paths[i].RecognizeActors
	if err := body.into(&c.Media.Paths[i]); err != nil {
		respondError(w, http.StatusBadRequest, err.Error())
		return
	}
	old := currentConfig().Media.Paths
	if status, err := h.saveConfig(&c); err != nil {
		respondError(w, status, err.Error())
		return
	}
	if changed := shownChanged(before, c.Media.Paths[i].Folders); len(changed) > 0 {
		h.moveShownFolders(old, config.GlobalConfig.Media.Paths, body.ID, changed)
	}
	media.FollowLibraries(h.db)
	if !slices.Equal(before, c.Media.Paths[i].Folders) && h.scan != nil {
		h.scan()
	}
	if recognized != c.Media.Paths[i].RecognizeActors && h.faces != nil {
		h.faces()
	}
	respondJSON(w, http.StatusOK, librariesReply())
}

// shownChanged are the folders (clean absolute paths) of a library that it had before and shows
// differently now: merged before and a folder now, the other way round, or a folder by another name.
func shownChanged(before, after []config.LibraryFolder) []string {
	was := map[string]string{}
	for _, f := range before {
		if abs, err := filepath.Abs(f.Path); err == nil {
			was[abs] = f.Shown()
		}
	}
	var out []string
	for _, f := range after {
		abs, err := filepath.Abs(f.Path)
		if shown, ok := was[abs]; err == nil && ok && shown != f.Shown() {
			out = append(out, abs)
		}
	}
	return out
}

// moveShownFolders moves what's stored for the files of a library's folders now shown differently
// (their client paths changed: before and after are the libraries then and now) to their new client
// paths: progress, intros and credits, matches and the rest (database.MoveClientPaths), and their
// thumbnails and trickplay frames (named by the paths' cache keys).
func (h *ConfigHandler) moveShownFolders(before, after []config.MediaPath, libID string, folders []string) {
	if h.db == nil {
		return
	}
	inChanged := func(disk string) bool {
		return slices.ContainsFunc(folders, func(f string) bool { return config.InDir(disk, f) })
	}
	moved, err := h.db.MoveClientPaths(libID, func(old string) (string, bool) {
		disk, _, ok := config.DiskPathIn(before, old)
		if !ok || !inChanged(disk) {
			return "", false
		}
		return config.ClientPathIn(after, disk)
	})
	if err != nil {
		log.Printf("[LIBRARIES] Moving what's stored for the folders now shown differently: %v", err)
	}
	files := 0
	for _, folder := range folders {
		keys, err := h.db.MoveItemKeys(folder, func(p string) (string, string) {
			return config.CacheKeyIn(before, p), config.CacheKeyIn(after, p)
		})
		if err != nil {
			log.Printf("[LIBRARIES] Moving the cache keys under %s: %v", folder, err)
		}
		for _, k := range keys {
			files += media.MoveCacheFiles(k.Old, k.New)
		}
	}
	log.Printf("[LIBRARIES] %d folders shown differently: %d stored paths and %d thumbnails and trickplay sets moved", len(folders), moved, files)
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
	if foldersChanged {
		media.FollowLibraries(h.db) // a new library inside another's folder takes its files
	}
	if foldersChanged && h.scan != nil {
		h.scan()
	}
	respondJSON(w, http.StatusOK, librariesReply())
}

// OnFoldersChanged registers what runs when a library's folders change (a scan).
func (h *ConfigHandler) OnFoldersChanged(fn func()) { h.scan = fn }

// OnRecognizeChanged registers what runs when a library starts or stops recognizing actors.
func (h *ConfigHandler) OnRecognizeChanged(fn func()) { h.faces = fn }

func decodeBody(w http.ResponseWriter, r *http.Request, v any) bool {
	if err := json.NewDecoder(r.Body).Decode(v); err != nil {
		respondError(w, http.StatusBadRequest, "Invalid request body")
		return false
	}
	return true
}
