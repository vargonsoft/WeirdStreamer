//go:build !linux

package shares

import (
	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/fileio"
)

// probedMountOf is the library folder path is in, probed as a whole (a share there can't be told from
// a local disk without asking it, which is what may wait); "" outside every library.
func probedMountOf(path string) string { return config.LibraryRootOf(path) }

// probe lists one name in the folder, which a share's server has to answer.
func probe(mount string) {
	if f, err := fileio.Open(mount); err == nil {
		f.Readdirnames(1)
		f.Close()
	}
}
