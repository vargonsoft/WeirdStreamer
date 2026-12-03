package media

import (
	"log"
	"path/filepath"
	"strings"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
)

// FollowLibraries brings what's stored up to the libraries as they are: at startup and after a change
// of libraries in Settings.
//
//   - A folder written through a symlink is read where the link leads (config.LibraryFolder.resolve):
//     the scanner's records of its files under the written path move to the real one, so they aren't
//     taken for files that are gone.
//   - A file whose library changed (a library inside another's folder, perhaps seen only now that links
//     are followed) gets its new cache key, its thumbnail and trickplay frames moved to it, and the
//     progress, intros and credits, subtitle timing and matches stored by its old client path move to
//     the new one (the newer progress where both have some).
func FollowLibraries(db *database.DB) {
	if db == nil || config.GlobalConfig == nil {
		return
	}
	libs := config.GlobalConfig.Media.Paths
	records := 0
	for _, lib := range libs {
		for _, f := range lib.Folders {
			if !f.Linked() {
				continue
			}
			from, err := filepath.Abs(f.AsWritten())
			if err != nil {
				continue
			}
			n, err := db.MoveDiskPaths(from, f.Path)
			if err != nil {
				log.Printf("[LIBRARIES] Moving the records under %s to %s: %v", from, f.Path, err)
			}
			records += n
		}
	}

	keys, err := db.RekeyItems(func(path string) string {
		if _, ok := config.ClientPath(path); !ok {
			return "" // in no library: the cleanup forgets it
		}
		return config.CacheKey(path)
	})
	if err != nil {
		log.Printf("[LIBRARIES] Giving files their new cache keys: %v", err)
	}
	files := 0
	for _, k := range keys {
		files += MoveCacheFiles(k.Old, k.New)
	}

	moved := 0
	for _, lib := range libs {
		n, err := db.MoveClientPathsAcross(lib.ID, func(old string) (string, bool) {
			disk, ok := config.FormerDiskPath(old)
			if !ok {
				return "", false
			}
			now, ok := config.ClientPath(disk)
			if !ok || now == lib.ID || strings.HasPrefix(now, lib.ID+"/") {
				return "", false // still the library's
			}
			return now, true
		})
		if err != nil {
			log.Printf("[LIBRARIES] Moving what's stored for %s's files now in another library: %v", lib.Name, err)
		}
		moved += n
	}
	if records+len(keys)+moved > 0 {
		log.Printf("[LIBRARIES] %d records moved to their folders' real paths; %d files in another library now (%d thumbnails and trickplay sets moved); %d stored paths moved",
			records, len(keys), files, moved)
	}
}
