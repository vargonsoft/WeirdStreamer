package config

import (
	"io"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/weirdstreamer/server/internal/cdimage"
	"github.com/weirdstreamer/server/internal/fileio"
)

// MediaType is what a file is by its extension and the configured formats (media's
// supportedVideoFormats, supportedImageFormats, supportedDocFormats and supportedAudioFormats):
// "video", "image", "document", "audio", or "" for a file the server doesn't serve.
func MediaType(path string) string {
	if GlobalConfig == nil {
		return ""
	}
	if IsDVDFolder(path) {
		return "video" // a DVD's VIDEO_TS folder, played as a disc
	}
	if _, _, ok := cdimage.SplitTrack(path); ok {
		return "audio" // a CD image's track
	}
	if cdimage.IsSheet(path) {
		if IsAudioCD(path) {
			return "audio" // a CD image, listed as an album of its tracks
		}
		return ""
	}
	m := GlobalConfig.Media
	ext := strings.ToLower(filepath.Ext(path))
	switch {
	case ext == "":
		return ""
	case slices.Contains(m.SupportedVideoFormats, ext):
		if transportStreamExts[ext] && !looksLikeTransportStream(path) {
			return "" // a TypeScript .ts file, say
		}
		return "video"
	case slices.Contains(m.SupportedImageFormats, ext):
		return "image"
	case slices.Contains(m.SupportedDocFormats, ext):
		return "document"
	case slices.Contains(m.AudioFormats(), ext):
		return "audio"
	}
	return ""
}

// DefaultAudioFormats are the audio extensions served when config.yml doesn't list its own.
var DefaultAudioFormats = []string{".mp3", ".m4a", ".aac", ".flac", ".alac", ".opus", ".ogg", ".oga", ".wav",
	".aif", ".aiff", ".wma", ".ape", ".dsf", ".dff", ".mka", ".wv"}

// AudioFormats is supportedAudioFormats, else (none, or an empty list) DefaultAudioFormats.
func (m MediaConfig) AudioFormats() []string {
	if len(m.SupportedAudioFormats) > 0 {
		return m.SupportedAudioFormats
	}
	return DefaultAudioFormats
}

// onDisk says whether a disk path is there: a CD image's track is when its sheet is.
func onDisk(p string) bool {
	if sheet, _, ok := cdimage.SplitTrack(p); ok {
		p = sheet
	}
	_, err := os.Lstat(p)
	return err == nil
}

type sheetCheck struct {
	size    int64
	modTime time.Time
	ok      bool
}

var sheetChecks sync.Map // path → sheetCheck

// IsAudioCD reports whether a .toc or .cue is an audio CD image the server plays (cdimage.Load: one
// .bin beside it, every track audio). A bare name isn't. Remembered per path until the sheet changes.
func IsAudioCD(path string) bool {
	if !cdimage.IsSheet(path) || !filepath.IsAbs(path) {
		return false
	}
	info, err := os.Stat(path)
	if err != nil || info.IsDir() {
		return false
	}
	if c, ok := sheetChecks.Load(path); ok {
		if c := c.(sheetCheck); c.size == info.Size() && c.modTime.Equal(info.ModTime()) {
			return c.ok
		}
	}
	_, err = cdimage.Load(path)
	sheetChecks.Store(path, sheetCheck{info.Size(), info.ModTime(), err == nil})
	return err == nil
}

// IsAudio reports whether a file has one of the audio extensions.
func IsAudio(path string) bool { return MediaType(path) == "audio" }

// IsVideo reports whether a file has one of the configured video extensions.
func IsVideo(path string) bool { return MediaType(path) == "video" }

// MPEG-TS extensions, which other files share (TypeScript's .ts). A file of one counts as a video
// only if it starts like a transport stream.
var transportStreamExts = map[string]bool{".ts": true, ".m2ts": true, ".mts": true}

type tsCheck struct {
	size    int64
	modTime time.Time
	ok      bool
}

var tsChecks sync.Map // path → tsCheck

// looksLikeTransportStream reports whether the file at path starts with MPEG-TS packets: the sync
// byte 0x47 every 188 bytes (TS), or every 192 bytes after a 4-byte timestamp (M2TS, Blu-ray). A
// bare name (callers that only have the name) or a file that can't be read counts as one, as its
// extension says; a file that reads and doesn't is something else. Remembered per path until the
// file changes, so listings read each file once.
func looksLikeTransportStream(path string) bool {
	if !strings.ContainsRune(path, filepath.Separator) {
		return true
	}
	if !Answers(path) {
		return true
	}
	info, err := os.Stat(path)
	if err != nil {
		return true
	}
	if c, ok := tsChecks.Load(path); ok {
		if c := c.(tsCheck); c.size == info.Size() && c.modTime.Equal(info.ModTime()) {
			return c.ok
		}
	}
	f, err := fileio.Open(path)
	if err != nil {
		return true
	}
	defer f.Close()
	head := make([]byte, 2*192+4)
	n, err := io.ReadFull(f, head)
	if err != nil && err != io.ErrUnexpectedEOF && err != io.EOF {
		return true
	}
	ok := syncBytes(head[:n], 0, 188) || syncBytes(head[:n], 4, 192)
	tsChecks.Store(path, tsCheck{info.Size(), info.ModTime(), ok})
	return ok
}

// syncBytes reports whether head has 0x47 at offset and, if it's long enough, a packet later.
func syncBytes(head []byte, offset, packet int) bool {
	if len(head) <= offset || head[offset] != 0x47 {
		return false
	}
	return len(head) <= offset+packet || head[offset+packet] == 0x47
}

// IsDVDFolder says whether path names a DVD's VIDEO_TS folder (an unpacked disc), by its name:
// it's played as a disc, as an ISO is. media.DVDFolder also checks that it holds VIDEO_TS.IFO.
func IsDVDFolder(path string) bool {
	return strings.EqualFold(filepath.Base(path), "VIDEO_TS")
}
