package metadata

// Extras: the videos that come with a movie or show (featurettes, deleted scenes, trailers, samples), by the
// folder they're in or how their name ends. They're listed on its title page, never looked up as titles.
//
// In a movie library one is an extra only when there's a movie for it to go with: the nearest folder above
// whose videos are one movie (its folder key). So "Pixar/Shorts/Luxo Jr.mkv" is a movie of its own. In a TV
// library every file in a show's folder that isn't an episode goes with the show.

import (
	"path/filepath"
	"regexp"
	"strings"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/models"
)

var (
	// Folders of any kind of extra: their name says nothing more, so it isn't shown.
	plainExtraFolder = regexp.MustCompile(`(?i)^(extras?|bonus( (features?|materials?|discs?|content))?|special features?)$`)
	extraFolder      = regexp.MustCompile(`(?i)^(featurettes?|behind the scenes|(the )?making of|deleted( (and|&) extended)? scenes|scenes|interviews?|trailers?|shorts|other|bloopers|gag reels?|samples?)$`)
	sampleFolder     = regexp.MustCompile(`(?i)^samples?$`)
	extraSuffix      = regexp.MustCompile(`(?i)[^\s-]-(trailer|featurette|behindthescenes|deleted|interview|scene|short|other)\d*$|.[ ._-](trailer)\d*$`)
	sampleSuffix     = regexp.MustCompile(`(?i)(^|[ ._-])sample$`)
)

var suffixGroups = map[string]string{"trailer": "Trailers", "featurette": "Featurettes", "behindthescenes": "Behind the Scenes",
	"deleted": "Deleted Scenes", "interview": "Interviews", "scene": "Scenes", "short": "Shorts", "other": "Other"}

func baseName(path string) string { return strings.TrimSuffix(filepath.Base(path), filepath.Ext(path)) }

// looksLikeExtra says whether a file is in an extras folder or named as an extra, and the folder (a client
// path) its movie's files would be in or below.
func looksLikeExtra(path string) (within string, ok bool) {
	client := clientPath(path)
	parts := strings.Split(client, "/")
	for i := 2; i < len(parts)-1; i++ { // the library, at least one folder, then the extras folder
		if plainExtraFolder.MatchString(parts[i]) || extraFolder.MatchString(parts[i]) {
			return strings.Join(parts[:i], "/"), true
		}
	}
	if name := baseName(path); len(parts) > 2 && (extraSuffix.MatchString(name) || sampleSuffix.MatchString(name)) {
		return strings.Join(parts[:len(parts)-1], "/"), true
	}
	return "", false
}

// withoutExtras is files but those that look like extras.
func withoutExtras(files []string) []string {
	var out []string
	for _, f := range files {
		if _, extra := looksLikeExtra(f); !extra {
			out = append(out, f)
		}
	}
	return out
}

// isTrailer says whether a file is named as a trailer.
func isTrailer(path string) bool {
	return strings.Contains(strings.ToLower(extraSuffix.FindString(baseName(path))), "trailer")
}

func isSample(path string) bool {
	return sampleSuffix.MatchString(baseName(path)) || sampleFolder.MatchString(filepath.Base(filepath.Dir(path)))
}

// extraOwner is the movie an extra goes with: the nearest folder (a client path) from within up that has a
// folder key.
func extraOwner(within string, keys map[string]string) (folder, key string) {
	for folder = within; strings.Contains(folder, "/"); folder = folder[:strings.LastIndex(folder, "/")] {
		if k := keys[folder]; k != "" {
			return folder, k
		}
	}
	return "", ""
}

// extraGroup is what an extra is listed under: the folders between its title's folder and it ("Focus Point",
// "Season 1 · Scenes"), else what its name ends in ("Trailers"); "" for the plain ones.
func extraGroup(folder, path string) string {
	rel := strings.TrimPrefix(strings.TrimPrefix(clientPath(filepath.Dir(path)), folder), "/")
	var parts []string
	for _, p := range strings.Split(rel, "/") {
		if p != "" && !plainExtraFolder.MatchString(p) {
			parts = append(parts, p)
		}
	}
	if m := extraSuffix.FindStringSubmatch(baseName(path)); m != nil && len(parts) == 0 {
		return suffixGroups[strings.ToLower(m[1]+m[2])]
	}
	return strings.Join(parts, " · ")
}

// extraName is an extra's name: its file's, without what marks it as one.
func extraName(path string) string {
	name := baseName(path)
	if m := extraSuffix.FindStringSubmatchIndex(name); m != nil {
		name = strings.TrimRight(name[:max(m[2], m[4])-1], " -._")
	}
	if !strings.Contains(name, " ") {
		name = strings.TrimSpace(strings.NewReplacer(".", " ", "_", " ").Replace(name))
	}
	return name
}

// extraRef is the title an extra goes with; ok is false for any other file.
func (s *Service) extraRef(lib config.MediaPath, path string) (Ref, bool) {
	if lib.Type == config.LibraryTypeTV {
		if ref, ok := ResolveFile(lib, path); ok && ref.IsEpisode {
			return Ref{}, false
		}
		show := ShowFolderOf(lib, path)
		if show == "" || show == path {
			return Ref{}, false
		}
		keys, err := s.folderKeys(lib, []string{show})
		if err != nil || keys[show] == "" {
			return Ref{}, false
		}
		return Ref{Kind: lib.Type, LibraryID: lib.ID, Key: keys[show]}, true
	}
	within, ok := looksLikeExtra(path)
	if !ok || lib.Type != config.LibraryTypeMovie {
		return Ref{}, false
	}
	var folders []string
	for f := within; strings.Contains(f, "/"); f = f[:strings.LastIndex(f, "/")] {
		folders = append(folders, f)
	}
	keys, err := s.db.FolderKeys(lib.ID, folders)
	if err != nil {
		return Ref{}, false
	}
	_, key := extraOwner(within, keys)
	return Ref{Kind: lib.Type, LibraryID: lib.ID, Key: key}, key != ""
}

// extraOf describes an extra by its own name, with its title's (ShowTitle) and poster; nil for any other file,
// or while its title isn't matched.
func (d *describer) extraOf(lib config.MediaPath, path string) *models.ItemMetadata {
	ref, ok := d.s.extraRef(lib, path)
	if !ok {
		return nil
	}
	md := d.summary(ref, "", true)
	if md == nil {
		return nil
	}
	_, marked := looksLikeExtra(path) // (a show's other files may be recordings of it)
	return &models.ItemMetadata{Kind: md.Kind, TMDBID: md.TMDBID, Title: extraName(path), ShowTitle: md.Title, Extra: marked,
		Poster: md.Poster} // (no backdrop: cards show its own thumbnail)
}
