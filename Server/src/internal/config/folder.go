package config

import (
	"encoding/json"
	"log"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"

	"gopkg.in/yaml.v3"
)

// LibraryFolder is one of a library's folders on disk. Merged (AsFolder false), its contents are the
// library's own; shown as a folder, it's a folder at the library's top level, named Name or, without
// one, by its own name. In config.yml a merged folder is a plain line (its path) and one shown as a
// folder a mapping: {path, asFolder: true, name}.
//
// Path is where the folder really is, its symlinks followed (resolve, in Validate), so a library
// written through a link and one written as the link's target are seen as the same tree: config.yml
// and Settings keep the path as it was written (AsWritten).
type LibraryFolder struct {
	Path     string `json:"path" yaml:"path"`
	AsFolder bool   `json:"asFolder" yaml:"asFolder,omitempty"`
	Name     string `json:"name" yaml:"name,omitempty"`

	asWritten string // the path as config.yml has it, when that isn't Path (it goes through a link)
}

// AsWritten is the folder's path as config.yml and Settings have it.
func (f LibraryFolder) AsWritten() string {
	if f.asWritten != "" {
		return f.asWritten
	}
	return f.Path
}

// Linked reports whether the folder was written through a symlink (AsWritten isn't Path).
func (f LibraryFolder) Linked() bool { return f.asWritten != "" }

// resolve trims the folder's path and follows its symlinks into Path, keeping the path as written.
// A folder that can't be read stays as written. Not on Windows, where following a mapped drive gives
// its share's UNC name.
func (f *LibraryFolder) resolve() {
	f.Path, f.asWritten = strings.TrimSpace(f.AsWritten()), ""
	if f.Path == "" || runtime.GOOS == "windows" {
		return
	}
	abs, err := filepath.Abs(f.Path)
	if err != nil {
		return
	}
	if !Answers(abs) {
		return // a share that isn't answering: as written (a restart resolves it)
	}
	real, ok := evalSymlinksWithin(abs, resolveWait)
	if !ok { // a link into a share that isn't answering
		log.Printf("[LIBRARY] %s leads to a share that isn't answering: used as written until it answers (a restart follows its links)", abs)
		unresolved.Store(abs, true)
		return
	}
	if real != "" && real != abs {
		f.asWritten, f.Path = f.Path, real
	}
}

// resolveWait is how long following a folder's symlinks may take.
var resolveWait = 2 * time.Second

// unresolved holds the library folders whose links couldn't be followed (they lead into a share that
// wasn't answering): the shares check probes each as a share of its own.
var unresolved sync.Map

// UnresolvedFolderOf is the library folder holding path whose links couldn't be followed, or "".
func UnresolvedFolderOf(path string) string {
	found := ""
	unresolved.Range(func(k, _ any) bool {
		if dir := k.(string); InDir(path, dir) && len(dir) > len(found) {
			found = dir
		}
		return true
	})
	return found
}

// evalSymlinksWithin is filepath.EvalSymlinks ("" when it fails), or false when it takes longer than
// wait: then it's left waiting on its own.
func evalSymlinksWithin(path string, wait time.Duration) (string, bool) {
	done := make(chan string, 1)
	go func() {
		real, err := filepath.EvalSymlinks(path)
		if err != nil {
			real = ""
		}
		done <- real
	}()
	select {
	case real := <-done:
		return real, true
	case <-time.After(wait):
		return "", false
	}
}

// Answers says whether the share or mount path is on answers (the shares package's check, which sets it;
// config can't import it). Asking a share that has stopped answering waits for good.
var Answers = func(path string) bool { return true }

// Merged is folders merged into their library, one per path: a library as its folders were written
// before a folder could be shown as one.
func Merged(paths ...string) []LibraryFolder {
	out := make([]LibraryFolder, len(paths))
	for i, p := range paths {
		out[i] = LibraryFolder{Path: p}
	}
	return out
}

// Shown is the folder's name at its library's top level: "" for a merged folder.
func (f LibraryFolder) Shown() string {
	if !f.AsFolder {
		return ""
	}
	if f.Name != "" {
		return f.Name
	}
	return filepath.Base(filepath.Clean(strings.TrimSpace(f.AsWritten())))
}

// validFolderName reports whether a name can be a folder's at a library's top level: one part of a
// client path.
func validFolderName(name string) bool {
	return name != "" && name != "." && name != ".." && !strings.ContainsAny(name, "/\\\x00") &&
		strings.TrimSpace(name) == name
}

func (f *LibraryFolder) UnmarshalYAML(n *yaml.Node) error {
	if n.Kind == yaml.ScalarNode {
		*f = LibraryFolder{Path: n.Value}
		return nil
	}
	type plain LibraryFolder
	return n.Decode((*plain)(f))
}

func (f LibraryFolder) MarshalYAML() (any, error) {
	if !f.AsFolder {
		return f.AsWritten(), nil
	}
	type plain LibraryFolder
	return plain{Path: f.AsWritten(), AsFolder: f.AsFolder, Name: f.Name}, nil
}

// MarshalJSON gives Settings the path as written.
func (f LibraryFolder) MarshalJSON() ([]byte, error) {
	type plain LibraryFolder
	return json.Marshal(plain{Path: f.AsWritten(), AsFolder: f.AsFolder, Name: f.Name})
}
