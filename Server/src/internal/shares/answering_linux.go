//go:build linux

package shares

import (
	"os"
	"strings"
	"sync"
	"time"

	"golang.org/x/sys/unix"
)

// Mounts that can stop answering: network file systems and FUSE ones (sshfs, rclone, a mergerfs pool).
func slowFS(fstype string) bool {
	switch {
	case strings.HasPrefix(fstype, "nfs"), fstype == "cifs", strings.HasPrefix(fstype, "smb"),
		strings.HasPrefix(fstype, "fuse"), fstype == "9p", fstype == "ceph", strings.HasPrefix(fstype, "glusterfs"),
		fstype == "afs", fstype == "davfs":
		return fstype != "fusectl"
	}
	return false
}

var mountTable struct {
	mu     sync.Mutex
	read   time.Time
	mounts map[string]bool // mount point → whether it can stop answering
}

// probedMountOf is the mount path is on, when it's one that can stop answering ("" otherwise). From
// /proc/self/mounts (which never waits on a share), read again every 30 seconds.
func probedMountOf(path string) string {
	mountTable.mu.Lock()
	defer mountTable.mu.Unlock()
	if mountTable.mounts == nil || time.Since(mountTable.read) > 30*time.Second {
		if b, err := os.ReadFile("/proc/self/mounts"); err == nil {
			mountTable.mounts = parseMounts(string(b))
		}
		mountTable.read = time.Now()
	}
	best, slow := "", false
	for m, s := range mountTable.mounts {
		if len(m) > len(best) && (path == m || m == "/" || strings.HasPrefix(path, m+"/")) {
			best, slow = m, s
		}
	}
	if !slow {
		return ""
	}
	return best
}

func parseMounts(table string) map[string]bool {
	out := map[string]bool{}
	for _, line := range strings.Split(table, "\n") {
		f := strings.Fields(line)
		if len(f) < 3 {
			continue
		}
		out[unescapeMount(f[1])] = slowFS(f[2])
	}
	return out
}

// unescapeMount turns /proc/mounts' octal escapes (\040 for a space) back into characters.
func unescapeMount(s string) string {
	if !strings.Contains(s, `\`) {
		return s
	}
	var b strings.Builder
	for i := 0; i < len(s); i++ {
		if s[i] == '\\' && i+4 <= len(s) {
			if v, ok := octal(s[i+1 : i+4]); ok {
				b.WriteByte(v)
				i += 3
				continue
			}
		}
		b.WriteByte(s[i])
	}
	return b.String()
}

func octal(s string) (byte, bool) {
	if len(s) != 3 {
		return 0, false
	}
	v := 0
	for _, c := range s {
		if c < '0' || c > '7' {
			return 0, false
		}
		v = v*8 + int(c-'0')
	}
	return byte(v), v < 256
}

// probe asks the mount's server something it has to answer itself: statfs isn't cached as attributes are.
func probe(mount string) {
	var st unix.Statfs_t
	unix.Statfs(mount, &st)
}
