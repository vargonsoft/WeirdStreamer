package config

import (
	"os"
	"path/filepath"
	"slices"
	"strings"
)

// A media file or folder is known, to clients and in the databases, by its client path: its
// library's ID and its path below the library, with forward slashes ("01c6653f/EAC3 Test/EAC3
// Test.mkv"; a library's own folder is just its ID). Moving a library's folder on disk changes
// no client path, so nothing stored by one needs changing. ClientPath and DiskPath are the one
// place disk paths and client paths are turned into each other.

// ClientPath is the client path of a disk path, or false for one outside every library (which
// has none: nothing is stored or shown for it).
func ClientPath(path string) (string, bool) {
	if GlobalConfig == nil {
		return "", false
	}
	return ClientPathIn(GlobalConfig.Media.Paths, path)
}

// DiskPath is the disk path a client path names, and its library. A path that isn't a library's
// ID and a path within it (a disk path, or one that climbs out with "..") names nothing.
func DiskPath(client string) (string, MediaPath, bool) {
	if GlobalConfig == nil {
		return "", MediaPath{}, false
	}
	return DiskPathIn(GlobalConfig.Media.Paths, client)
}

// Roots are the library's folders as clean absolute paths, in its order (empty ones left out).
func (p MediaPath) Roots() []string {
	roots := make([]string, 0, len(p.Folders))
	for _, r := range p.rootFolders() {
		roots = append(roots, r.path)
	}
	return roots
}

// rootFolder is a library's folder: its clean absolute path, and its name at the library's top level
// ("" when merged).
type rootFolder struct {
	path, shown string
}

func (p MediaPath) rootFolders() []rootFolder {
	roots := make([]rootFolder, 0, len(p.Folders))
	for _, f := range p.Folders {
		if strings.TrimSpace(f.Path) == "" {
			continue
		}
		if abs, err := filepath.Abs(f.Path); err == nil {
			roots = append(roots, rootFolder{abs, f.Shown()})
		}
	}
	return roots
}

// ShownFolders are the names of the library's folders shown as folders at its top level, in its order.
func (p MediaPath) ShownFolders() []string {
	var out []string
	for _, r := range p.rootFolders() {
		if r.shown != "" {
			out = append(out, r.shown)
		}
	}
	return out
}

// Root is the library's first folder ("" with none): where its ID is made from, and what a
// one-folder library's callers mean by its folder.
func (p MediaPath) Root() string {
	if roots := p.Roots(); len(roots) > 0 {
		return roots[0]
	}
	return ""
}

// LibraryOf returns the library of libs that holds a disk path, compared by directory boundary, so
// "/media/movies-private/x" isn't in "/media/movies". A library inside another's folder holds its
// own files (the innermost folder wins, whatever the order): they're never reached through the outer one.
func LibraryOf(libs []MediaPath, path string) (MediaPath, bool) {
	lib, _, ok := libraryRootOf(libs, path)
	return lib, ok
}

// libraryRootOf is LibraryOf with the library's folder that holds the path.
func libraryRootOf(libs []MediaPath, path string) (MediaPath, string, bool) {
	lib, root, ok := libraryFolderOf(libs, path)
	return lib, root.path, ok
}

// libraryFolderOf is libraryRootOf with the folder's name at the library's top level.
func libraryFolderOf(libs []MediaPath, path string) (MediaPath, rootFolder, bool) {
	abs, err := filepath.Abs(path)
	if err != nil {
		return MediaPath{}, rootFolder{}, false
	}
	var found MediaPath
	var at rootFolder
	deepest := -1
	for _, lib := range libs {
		for _, root := range lib.rootFolders() {
			if InDir(abs, root.path) && len(root.path) > deepest {
				found, at, deepest = lib, root, len(root.path)
			}
		}
	}
	return found, at, deepest >= 0
}

// LibraryRootOf is the folder of the library holding path that path is in ("" outside every library).
func LibraryRootOf(path string) string {
	if GlobalConfig == nil {
		return ""
	}
	_, root, _ := libraryRootOf(GlobalConfig.Media.Paths, path)
	return root
}

// OtherLibrary is the library one of whose own folders dir is, when that isn't lib: a library inside
// another's folder holds its files, so a walk of the outer library leaves its folder out (the inner
// library's own walk reads it), and a listing of the outer one shows that folder as the inner library.
func OtherLibrary(dir string, lib MediaPath) (MediaPath, bool) {
	if GlobalConfig == nil {
		return MediaPath{}, false
	}
	abs, err := filepath.Abs(dir)
	if err != nil {
		return MediaPath{}, false
	}
	for _, l := range GlobalConfig.Media.Paths {
		if l.ID == lib.ID {
			continue
		}
		for _, root := range l.Roots() {
			if SamePath(root, abs) {
				return l, true
			}
		}
	}
	return MediaPath{}, false
}

// InLibrary reports whether a disk path's files belong to lib: inside one of its folders and not in
// another library's inside it.
func InLibrary(path string, lib MediaPath) bool {
	if GlobalConfig == nil || len(lib.Folders) == 0 {
		return false
	}
	in, ok := LibraryOf(GlobalConfig.Media.Paths, path)
	return ok && in.ID == lib.ID
}

// ClientPathIn is ClientPath with the given libraries (the conversion tool's, from a config file).
func ClientPathIn(libs []MediaPath, path string) (string, bool) {
	if path == "" {
		return "", false
	}
	lib, root, ok := libraryFolderOf(libs, path)
	if !ok || lib.ID == "" {
		return "", false
	}
	abs, _ := filepath.Abs(path)
	rel, err := filepath.Rel(root.path, abs)
	if err != nil {
		return "", false
	}
	client := lib.ID
	if root.shown != "" { // a folder shown as one: its files are in that folder of the library
		client += "/" + root.shown
	}
	if rel == "." {
		return client, true
	}
	return client + "/" + filepath.ToSlash(rel), true
}

// DiskPathIn is DiskPath with the given libraries. In a library of several folders it's the first
// folder holding the path; when none does (a file being made, or one that's gone), the first
// folder's.
func DiskPathIn(libs []MediaPath, client string) (string, MediaPath, bool) {
	paths, lib, ok := diskPathsIn(libs, client)
	if !ok {
		return "", MediaPath{}, false
	}
	if len(paths) == 0 { // the top level of a library whose every folder is shown as one
		return lib.Root(), lib, true
	}
	if len(paths) > 1 {
		for _, p := range paths {
			if !Answers(p) {
				continue
			}
			if _, err := os.Lstat(p); err == nil {
				return p, lib, true
			}
		}
	}
	return paths[0], lib, true
}

// DiskPaths is every disk path a client path names, one per folder of its library that could hold it
// (in the library's order, existing or not): a folder's listing merges them.
func DiskPaths(client string) ([]string, MediaPath, bool) {
	if GlobalConfig == nil {
		return nil, MediaPath{}, false
	}
	return diskPathsIn(GlobalConfig.Media.Paths, client)
}

func diskPathsIn(libs []MediaPath, client string) ([]string, MediaPath, bool) {
	return diskPathsThrough(libs, client, false)
}

// FormerDiskPath is where a client path stored before leads now, even into another library inside
// its library's folder (which DiskPath refuses): a file whose library changed (FollowLibraries).
func FormerDiskPath(client string) (string, bool) {
	if GlobalConfig == nil {
		return "", false
	}
	paths, _, ok := diskPathsThrough(GlobalConfig.Media.Paths, client, true)
	if !ok || len(paths) == 0 {
		return "", false
	}
	for _, p := range paths {
		if !Answers(p) {
			continue
		}
		if _, err := os.Lstat(p); err == nil {
			return p, true
		}
	}
	return paths[0], true
}

// diskPathsThrough is diskPathsIn, and with intoOthers also the paths now in another library.
func diskPathsThrough(libs []MediaPath, client string, intoOthers bool) ([]string, MediaPath, bool) {
	if strings.HasPrefix(client, "/") {
		return nil, MediaPath{}, false
	}
	parts := strings.SplitN(strings.Trim(client, "/"), "/", 2)
	if parts[0] == "" {
		return nil, MediaPath{}, false
	}
	var lib MediaPath
	found := false
	for _, l := range libs {
		if l.ID == parts[0] {
			lib, found = l, true
			break
		}
	}
	if !found {
		return nil, MediaPath{}, false
	}
	if len(parts) == 2 && slices.Contains(strings.Split(parts[1], "/"), "..") {
		return nil, MediaPath{}, false // a client path never climbs (and across folders it could land in another)
	}
	paths := []string{}
	for _, root := range lib.rootFolders() {
		rest := "" // the path below this folder
		if len(parts) == 2 {
			rest = parts[1]
		}
		if root.shown != "" { // only paths in its folder of the library are in it
			switch {
			case len(parts) == 1:
				continue
			case rest == root.shown:
				rest = ""
			case strings.HasPrefix(rest, root.shown+"/"):
				rest = rest[len(root.shown)+1:]
			default:
				continue
			}
		}
		path := root.path
		if rest != "" {
			if !clientPartsOK(root.path, rest) {
				continue
			}
			path = filepath.Join(root.path, filepath.FromSlash(rest))
		}
		// It must stay inside the library it was addressed through, and in this folder of it.
		if in, at, ok := libraryRootOf(libs, path); !intoOthers && (!ok || in.ID != lib.ID || !SamePath(at, root.path)) {
			continue
		}
		paths = append(paths, path)
	}
	if len(paths) == 0 && len(parts) == 2 {
		return nil, MediaPath{}, false
	}
	// The library's own top level has no disk path when every folder is shown as one: it lists
	// only those.
	return paths, lib, true
}

// ShadowedBy is, for a file in a library of several folders that an earlier folder also has at the
// same place below it, that earlier folder's file (which is the one shown and played): "" for any
// other path. Walks of a library's folders leave shadowed files out.
func ShadowedBy(path string) string {
	if GlobalConfig == nil {
		return ""
	}
	lib, ok := LibraryOf(GlobalConfig.Media.Paths, path)
	if !ok || len(lib.Folders) < 2 {
		return ""
	}
	client, ok := ClientPath(path)
	if !ok {
		return ""
	}
	shown, _, ok := DiskPath(client)
	abs, _ := filepath.Abs(path)
	if !ok || SamePath(shown, abs) {
		return ""
	}
	if !Answers(shown) || !Answers(abs) {
		return ""
	}
	if a, err := os.Stat(shown); err == nil && a.IsDir() {
		if b, err := os.Stat(abs); err == nil && b.IsDir() {
			return "" // folders merge
		}
	}
	return shown
}

// MergedPath is the disk path standing for a file or folder in its library: in a library of several
// folders, the first folder's that has it at that place (what DiskPath gives for its client path), so a
// show folder on two disks is one folder to whatever groups by folder. Any other path is itself.
func MergedPath(path string) string {
	if GlobalConfig == nil {
		return path
	}
	lib, ok := LibraryOf(GlobalConfig.Media.Paths, path)
	if !ok || len(lib.Folders) < 2 {
		return path
	}
	client, ok := ClientPath(path)
	if !ok {
		return path
	}
	if merged, _, ok := DiskPath(client); ok {
		return merged
	}
	return path
}

// IsLibraryRoot reports whether path is one of its library's own folders.
func IsLibraryRoot(path string) bool {
	if GlobalConfig == nil {
		return false
	}
	_, root, ok := libraryRootOf(GlobalConfig.Media.Paths, path)
	abs, _ := filepath.Abs(path)
	return ok && SamePath(abs, root)
}
