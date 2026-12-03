package media

import (
	"os"
	"path/filepath"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/fileio"
)

// MoveCacheFiles renames a file's thumbnail and trickplay frames from its old cache key to its new
// one (a library's folder now shown differently gives its files new client paths, and so new keys),
// so they aren't made again. The other caches (styled subtitles, theme music, the damaged-video
// check) are cheap to remake and are left to their jobs. It returns how many were moved.
func MoveCacheFiles(oldKey, newKey string) int {
	moved := 0
	if dir := config.GlobalConfig.Media.ThumbnailPath; dir != "" {
		for _, ext := range []string{".jpg", ".png"} {
			from, _ := GetThumbnailPath(dir, oldKey, ext)
			to, _ := GetThumbnailPath(dir, newKey, ext)
			if moveCacheEntry(from, to) {
				moved++
			}
		}
	}
	if dir := config.GlobalConfig.Media.TrickplayPath; dir != "" {
		if moveCacheEntry(filepath.Join(dir, oldKey), filepath.Join(dir, newKey)) {
			moved++
		}
	}
	return moved
}

// moveCacheEntry renames from to to, unless to is there already (made under the new key meanwhile:
// from is removed then).
func moveCacheEntry(from, to string) bool {
	if _, err := os.Lstat(from); err != nil {
		return false
	}
	if _, err := os.Lstat(to); err == nil {
		os.RemoveAll(from)
		return false
	}
	if err := os.MkdirAll(filepath.Dir(to), 0o700); err != nil {
		return false
	}
	return fileio.Rename(from, to) == nil
}
