package media

import (
	"fmt"
	"path/filepath"
	"strings"

	"github.com/weirdstreamer/server/internal/config"
)

// unreadableList keeps the videos a background job couldn't read, so its result names them and says why
// (the Jobs page shows it to admins): each by its library's name and its path below the library, never its
// disk path.
type unreadableList struct {
	names []string
}

// unreadableShown is how many the result names; the rest are counted.
const unreadableShown = 3

func (u *unreadableList) add(path string, err error) {
	if len(u.names) >= unreadableShown {
		u.names = append(u.names, "")
		return
	}
	why := ""
	if err != nil {
		// The file is named already: its path goes from the reason (ffprobe's "<path>: Permission denied"),
		// and no disk path stays in it. A long reason keeps its end, where the cause is.
		why = err.Error()
		why = strings.ReplaceAll(why, path+": ", "")
		why = strings.ReplaceAll(why, path, filepath.Base(path))
		if dir := filepath.Dir(path); dir != "." && dir != string(filepath.Separator) {
			why = strings.ReplaceAll(why, dir, "…")
		}
		if r := []rune(why); len(r) > 160 {
			why = "…" + string(r[len(r)-159:])
		}
	}
	name := jobFileName(path)
	if why != "" {
		name += " (" + why + ")"
	}
	u.names = append(u.names, name)
}

func (u *unreadableList) count() int { return len(u.names) }

// summary is ", 1 unreadable: TV Shows/Show/S01E01.mkv (why)" for a job's result, "" with none.
func (u *unreadableList) summary() string {
	if len(u.names) == 0 {
		return ""
	}
	var shown []string
	for _, n := range u.names {
		if n != "" {
			shown = append(shown, n)
		}
	}
	out := fmt.Sprintf(", %d unreadable: %s", len(u.names), strings.Join(shown, "; "))
	if more := len(u.names) - len(shown); more > 0 {
		out += fmt.Sprintf("; and %d more (in the log)", more)
	}
	return out
}

// jobFileName is how a job names a file to people: its library's name and its path below the library
// ("TV Shows/Show/S01E01.mkv"), else only its name.
func jobFileName(path string) string {
	if config.GlobalConfig != nil {
		if lib, ok := config.LibraryOf(config.GlobalConfig.Media.Paths, path); ok {
			if rel, err := filepath.Rel(config.LibraryRootOf(path), path); err == nil && !strings.HasPrefix(rel, "..") {
				name := lib.Name
				if name == "" {
					name = filepath.Base(lib.Root())
				}
				return name + "/" + filepath.ToSlash(rel)
			}
		}
	}
	return filepath.Base(path)
}
