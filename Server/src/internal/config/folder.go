package config

import (
	"path/filepath"
	"strings"

	"gopkg.in/yaml.v3"
)

// LibraryFolder is one of a library's folders on disk. Merged (AsFolder false), its contents are the
// library's own; shown as a folder, it's a folder at the library's top level, named Name or, without
// one, by its own name. In config.yml a merged folder is a plain line (its path) and one shown as a
// folder a mapping: {path, asFolder: true, name}.
type LibraryFolder struct {
	Path     string `json:"path" yaml:"path"`
	AsFolder bool   `json:"asFolder" yaml:"asFolder,omitempty"`
	Name     string `json:"name" yaml:"name,omitempty"`
}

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
	return filepath.Base(filepath.Clean(strings.TrimSpace(f.Path)))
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
		return f.Path, nil
	}
	type plain LibraryFolder
	return plain(f), nil
}
