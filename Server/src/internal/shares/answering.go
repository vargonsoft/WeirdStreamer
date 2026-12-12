// Package shares tells when a share has stopped answering.
//
// A network share whose server has gone (an NFS server switched off, an SMB share's machine asleep for
// good) doesn't answer: anything asked of a file on it waits, minutes or for good (a hard NFS mount),
// and so did whatever asked: a home screen listing every library waited on the one that's gone, and the
// apps gave up with a timeout instead of showing the others. Answers tells first. Each such mount (on
// Linux: an NFS, SMB or FUSE mount; elsewhere: the library's folder) is asked by a probe of its own that
// has answerWait to answer; one slower is taken for not answering until that probe returns, and meanwhile
// everything skips it at once (its libraries' folders aren't listed, its files can't be read, jobs wait).
package shares

import (
	"errors"
	"log"
	"os"
	"path/filepath"
	"sync"
	"time"

	"github.com/weirdstreamer/server/internal/config"
)

func init() { config.Answers = Answers }

// ErrNotAnswering is the error for a file on a share that isn't answering.
var ErrNotAnswering = errors.New("the disk or share isn't answering")

var (
	answerWait  = 2 * time.Second  // how long a probe has
	answerFresh = 10 * time.Second // how long an answer counts before the next probe

	mountOf  = probedMountOf // the platform's, swapped in tests
	askMount = probe
)

type mountProbe struct {
	answered time.Time     // the last probe's return
	started  time.Time     // the probe in flight's start
	done     chan struct{} // closed when the probe in flight returns (nil: none)
	down     bool          // the probe in flight took longer than answerWait
}

var answering struct {
	mu     sync.Mutex
	mounts map[string]*mountProbe
}

// Answers reports whether the share or slow mount path is on answers (true for a local disk, and for a
// path outside every library on systems where shares are told by library), and so do those its symlinks
// lead to (linksAnswer). It waits at most answerWait.
func Answers(path string) bool {
	if path == "" {
		return true
	}
	abs, err := filepath.Abs(path)
	if err != nil {
		return true
	}
	mount := mountOf(abs)
	if dir := config.UnresolvedFolderOf(abs); dir != "" {
		mount = dir // a folder whose link leads into a share: probed through the link
	}
	if mount != "" && !mountAnswers(mount) {
		return false
	}
	return linksAnswer(abs)
}

// linksAnswer follows path while it's a symlink (a file in a library linked to one on a share), and
// reports whether each mount the links lead to answers. Only the links are read (Lstat, Readlink: from
// the disk the link is on, which answers), never the file they lead to, which would wait on its share.
func linksAnswer(path string) bool {
	for hops := 0; hops < 40; hops++ {
		info, err := os.Lstat(path)
		if err != nil || info.Mode()&os.ModeSymlink == 0 {
			return true
		}
		target, err := os.Readlink(path)
		if err != nil {
			return true
		}
		if !filepath.IsAbs(target) {
			target = filepath.Join(filepath.Dir(path), target)
		}
		if mount := mountOf(target); mount != "" && !mountAnswers(mount) {
			return false
		}
		path = target
	}
	return true
}

// MountOf is the share or slow mount path is on ("" for a local disk, and on systems where shares are told
// by library), found without asking the share: from the mount table, so a share that isn't answering can
// still be named.
func MountOf(path string) string {
	abs, err := filepath.Abs(path)
	if err != nil {
		return ""
	}
	return mountOf(abs)
}

// NotAnswering is a PathError with ErrNotAnswering for path when its share isn't answering, else nil.
func NotAnswering(op, path string) error {
	if Answers(path) {
		return nil
	}
	return &os.PathError{Op: op, Path: path, Err: ErrNotAnswering}
}

func mountAnswers(mount string) bool {
	answering.mu.Lock()
	if answering.mounts == nil {
		answering.mounts = map[string]*mountProbe{}
	}
	p := answering.mounts[mount]
	if p == nil {
		p = &mountProbe{}
		answering.mounts[mount] = p
	}
	if p.done == nil && time.Since(p.answered) < answerFresh {
		answering.mu.Unlock()
		return true
	}
	if p.down {
		answering.mu.Unlock()
		return false
	}
	if p.done == nil {
		p.done, p.started = make(chan struct{}), time.Now()
		go probeMount(mount, p, p.done)
	}
	done, wait := p.done, answerWait-time.Since(p.started)
	answering.mu.Unlock()

	timer := time.NewTimer(wait)
	defer timer.Stop()
	select {
	case <-done:
		return true
	case <-timer.C:
	}
	answering.mu.Lock()
	defer answering.mu.Unlock()
	if p.done != done { // it returned meanwhile
		return true
	}
	if !p.down {
		p.down = true
		log.Printf("[LIBRARY] %s isn't answering: its libraries' folders are left out until it does", mount)
	}
	return false
}

func probeMount(mount string, p *mountProbe, done chan struct{}) {
	askMount(mount)
	answering.mu.Lock()
	if p.down {
		log.Printf("[LIBRARY] %s answers again (after %s)", mount, time.Since(p.started).Round(time.Second))
	}
	p.down, p.done, p.answered = false, nil, time.Now()
	answering.mu.Unlock()
	close(done)
}
