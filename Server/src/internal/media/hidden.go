package media

import (
	"sync"

	"github.com/weirdstreamer/server/internal/config"
)

// HiddenFile is a file in a library of several folders that an earlier folder has too, at the same
// place below it: only the earlier one is shown (config.ShadowedBy). Both are disk paths, for admins'
// Settings only.
type HiddenFile struct {
	Path string `json:"path"`
	By   string `json:"by"`
}

// hiddenFiles holds what the last scan found, by library ID.
var hiddenFiles = struct {
	sync.Mutex
	byLib map[string][]HiddenFile
	next  map[string][]HiddenFile // the scan running
}{byLib: map[string][]HiddenFile{}}

func beginHidden() {
	hiddenFiles.Lock()
	hiddenFiles.next = map[string][]HiddenFile{}
	hiddenFiles.Unlock()
}

func recordHidden(lib config.MediaPath, path, by string) {
	hiddenFiles.Lock()
	if hiddenFiles.next != nil {
		hiddenFiles.next[lib.ID] = append(hiddenFiles.next[lib.ID], HiddenFile{Path: path, By: by})
	}
	hiddenFiles.Unlock()
}

func endHidden() {
	hiddenFiles.Lock()
	if hiddenFiles.next != nil {
		hiddenFiles.byLib, hiddenFiles.next = hiddenFiles.next, nil
	}
	hiddenFiles.Unlock()
}

// HiddenFiles is a library's files the last scan found hidden by an earlier folder's.
func HiddenFiles(libID string) []HiddenFile {
	hiddenFiles.Lock()
	defer hiddenFiles.Unlock()
	return append([]HiddenFile(nil), hiddenFiles.byLib[libID]...)
}
