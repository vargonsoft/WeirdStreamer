package media

import (
	"context"
	"errors"
	"io/fs"
	"log"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/jobs"
)

// Pruner removes the records of media files that are gone: rows outside every library (one
// removed or moved), files no longer on disk and a Mac's leftovers (when those are ignored), with
// their thumbnails, trickplay frames, intros and credits, and disc info. A library whose folder
// can't be read (a share not mounted) is left alone, as is one that would lose more than half its
// files at once (a share half there).
type Pruner struct {
	db   *database.DB
	wake chan struct{}
	job  *jobs.Job
}

func NewPruner(db *database.DB) *Pruner {
	p := &Pruner{db: db, wake: make(chan struct{}, 1),
		job: jobs.Register("cleanup", "Cleanup", "Removes records, thumbnails, trickplay frames, intros and credits of deleted files.")}
	p.job.OnRunNow(p.Wake)
	return p
}

// Wake has the pruner look now (after a scan).
func (p *Pruner) Wake() {
	select {
	case p.wake <- struct{}{}:
	default:
	}
}

// Run prunes a few minutes after starting, when woken, and daily, until ctx ends.
func (p *Pruner) Run(ctx context.Context) {
	p.job.NextIn(5 * time.Minute)
	select {
	case <-ctx.Done():
		return
	case <-p.wake:
	case <-time.After(5 * time.Minute):
	}
	for {
		p.job.Begin(libraryFolderCount())
		if n, err := p.Prune(ctx, false); err != nil {
			log.Printf("cleanup: %v", err)
			p.job.End("Failed: " + err.Error())
		} else {
			if n > 0 {
				log.Printf("cleanup: forgot %d file(s) that are gone", n)
			}
			p.job.End(plural(n, "gone file") + " forgotten")
		}
		p.job.NextIn(24 * time.Hour)
		select {
		case <-ctx.Done():
			return
		case <-p.wake:
		case <-time.After(24 * time.Hour):
		}
	}
}

// Prune forgets the files that are gone, returning how many. force forgets them even from a
// library that would lose more than half its files (one reorganised or moved to another kind of
// share, so most of its old paths are gone); a library that can't be read is still left alone.
func (p *Pruner) Prune(ctx context.Context, force bool) (int, error) {
	records, err := p.db.MediaRecords()
	if err != nil {
		return 0, err
	}
	libraries := config.GlobalConfig.Media.Paths
	if len(libraries) == 0 {
		return 0, nil // nothing to judge by
	}
	// Judged per folder of each library: a folder that can't be read (a disk not mounted) keeps its files.
	type folder struct {
		lib  config.MediaPath
		root string
	}
	var folders []folder
	at := map[string]int{}
	for _, lib := range libraries {
		for _, root := range lib.Roots() {
			at[root] = len(folders)
			folders = append(folders, folder{lib, root})
		}
	}
	byFolder := make([][]database.MediaRecord, len(folders))
	var gone []database.MediaRecord
	shadowed := map[string]bool{}
	for _, r := range records {
		if IgnoredMacFile(r.Path) {
			gone = append(gone, r) // a Mac's leftover, which scans now skip
			continue
		}
		if IsNonDiscISO(r.Path) {
			gone = append(gone, r) // an installer or data disc image, which scans now skip
			continue
		}
		if config.ShadowedBy(r.Path) != "" {
			// An earlier folder of its library has a file at the same place, which is the one
			// shown: this one's record goes, but not what's stored by its client path (the shown one's).
			gone = append(gone, r)
			shadowed[r.Path] = true
			continue
		}
		if i, ok := at[config.LibraryRootOf(r.Path)]; ok {
			byFolder[i] = append(byFolder[i], r)
		} else {
			gone = append(gone, r) // in no library
		}
	}
	for i, f := range folders {
		if !p.job.Wait(ctx, nil) { // held while paused
			return 0, ctx.Err()
		}
		p.job.Step(1)
		name := f.lib.Name
		if len(f.lib.Folders) > 1 {
			name += " (" + f.root + ")"
		}
		if !Answers(f.root) {
			if len(byFolder[i]) > 0 {
				log.Printf("cleanup: %s isn't answering; leaving its %d files", name, len(byFolder[i]))
			}
			continue
		}
		if entries, err := os.ReadDir(f.root); err != nil || len(entries) == 0 {
			if len(byFolder[i]) > 0 {
				log.Printf("cleanup: %s can't be read (not mounted?); leaving its %d files", name, len(byFolder[i]))
			}
			continue
		}
		var missing []database.MediaRecord
		for _, r := range byFolder[i] {
			if !Answers(r.Path) {
				continue // a link to a file on a share that isn't answering: left as it is
			}
			if _, err := os.Stat(r.Path); errors.Is(err, fs.ErrNotExist) {
				missing = append(missing, r)
			}
		}
		if len(missing) > 20 && len(missing)*2 > len(byFolder[i]) {
			if force {
				log.Printf("cleanup: %s loses %d of %d files (forced)", name, len(missing), len(byFolder[i]))
				gone = append(gone, missing...)
				continue
			}
			log.Printf("cleanup: %s would lose %d of %d files; leaving them (part of it not mounted?)",
				name, len(missing), len(byFolder[i]))
			continue
		}
		gone = append(gone, missing...)
	}
	if len(gone) == 0 {
		return 0, nil
	}
	files := make([]database.GoneFile, len(gone))
	for i, r := range gone {
		key, _ := config.ClientPath(r.Path) // none in no library: its client-path rows are left
		if shadowed[r.Path] {
			key = ""
		}
		files[i] = database.GoneFile{Path: r.Path, Key: key}
	}
	if err := p.db.ForgetMedia(files); err != nil {
		return 0, err
	}
	// A thumbnail or trickplay folder is named by the library and the path inside it, so a library
	// whose folder moved has its old records gone and new ones using the same files: keep those.
	forgotten := make(map[string]bool, len(gone))
	for _, r := range gone {
		forgotten[r.Path] = true
	}
	inUse := map[string]bool{}
	for _, r := range records {
		if !forgotten[r.Path] {
			inUse[ThumbnailFile(r.ThumbnailURL)] = true
			inUse[GenerateThumbnailHash(r.Path)] = true
		}
	}
	for _, r := range gone {
		removeGenerated(r, inUse)
	}
	return len(gone), nil
}

// removeGenerated deletes a forgotten file's thumbnail and trickplay frames, unless inUse names
// them (another file's record still uses them).
func removeGenerated(r database.MediaRecord, inUse map[string]bool) {
	if file := ThumbnailFile(r.ThumbnailURL); config.GlobalConfig.Media.ThumbnailPath != "" && strings.HasPrefix(file, "/thumbnails/") && !inUse[file] {
		dir := config.GlobalConfig.Media.ThumbnailPath
		rel := filepath.FromSlash(strings.TrimPrefix(file, "/thumbnails/"))
		if !strings.Contains(rel, "..") {
			os.Remove(filepath.Join(dir, rel))
		}
	}
	if hash := GenerateThumbnailHash(r.Path); config.GlobalConfig.Media.TrickplayPath != "" && !inUse[hash] {
		frames := filepath.Join(config.GlobalConfig.Media.TrickplayPath, hash)
		size := dirSize(frames)
		if os.RemoveAll(frames) == nil {
			trickplayBytes.Add(-size) // the Jobs page's count of frames
		}
	}
}

// libraryFolderCount is how many folders the libraries have together.
func libraryFolderCount() int {
	n := 0
	for _, lib := range config.GlobalConfig.Media.Paths {
		n += len(lib.Roots())
	}
	return n
}
