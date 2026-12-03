package config

import (
	"bytes"
	"strings"

	"gopkg.in/yaml.v3"

	"github.com/weirdstreamer/server/internal/fileio"
)

// Tidy rewrites the config file at path in block style: a mapping or list written on one line
// ({name: Movies, paths: [...]}) becomes a setting a line, and a list one item a line. Lists of
// plain names (groups: [users, admins], the file types) stay on their line; a list of folders doesn't.
// Comments, the order of settings and their values are kept. It returns the file as tidied and
// whether that differs from what's there; with write, the file is replaced by it (keeping its
// permissions) and the original kept beside it as <name>.before-tidy.
func Tidy(path string, write bool) ([]byte, bool, error) {
	data, err := fileio.ReadFile(path)
	if err != nil {
		return nil, false, err
	}
	var doc yaml.Node
	if err := parseKeepingLayout(data, &doc); err != nil {
		return nil, false, err
	}
	unflow(&doc)
	var buf bytes.Buffer
	enc := yaml.NewEncoder(&buf)
	enc.SetIndent(2)
	if err := enc.Encode(&doc); err != nil {
		return nil, false, err
	}
	if err := enc.Close(); err != nil {
		return nil, false, err
	}
	out := blankIndent.ReplaceAll(buf.Bytes(), []byte("\n"))
	changed := !bytes.Equal(out, data)
	if write && changed {
		if err := writeFileKeepingMode(path+".before-tidy", data); err != nil {
			return nil, false, err
		}
		if err := writeFileKeepingMode(path, out); err != nil {
			return nil, false, err
		}
	}
	return out, changed, nil
}

// unflow turns n's one-line mappings and lists into blocks, but for lists of plain names.
func unflow(n *yaml.Node) {
	if (n.Kind == yaml.MappingNode || n.Kind == yaml.SequenceNode) && n.Style&yaml.FlowStyle != 0 && !inlineNames(n) {
		n.Style &^= yaml.FlowStyle
	}
	for _, c := range n.Content {
		unflow(c)
	}
}

// inlineNames reports whether n is a list that reads well on one line: of plain names (no folders,
// which are one a line wherever the server writes them, and nothing with a comment).
func inlineNames(n *yaml.Node) bool {
	if n.Kind != yaml.SequenceNode || len(n.Content) == 0 {
		return false
	}
	for _, c := range n.Content {
		if c.Kind != yaml.ScalarNode || strings.ContainsAny(c.Value, "/\\\n") || c.HeadComment+c.LineComment+c.FootComment != "" {
			return false
		}
	}
	return true
}
