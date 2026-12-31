package metadata

import (
	"context"

	"github.com/weirdstreamer/server/internal/config"
)

// Backdrop is a title's background picture.
type Backdrop struct {
	Title string
	Year  int
	URL   string
}

// Backdrops lists a movie or TV library's titles that have a background picture, and a file of each it has no
// match for (extras left out).
func (s *Service) Backdrops(ctx context.Context, lib config.MediaPath) ([]Backdrop, []string, error) {
	idx, err := s.libraryIndexFor(ctx, lib)
	if err != nil {
		return nil, nil, err
	}
	var out []Backdrop
	byTitle, unmatched := s.matchedTitles(lib, idx)
	for tk := range byTitle {
		b := Backdrop{}
		if tk.kind == "movie" {
			if m, err := s.db.GetMovie(tk.id); err == nil && m != nil {
				b = Backdrop{m.Title, m.Year, ArtworkURL(m.Backdrop, m.UpdatedAt)}
			}
		} else if sh, err := s.db.GetShow(tk.id); err == nil && sh != nil {
			b = Backdrop{sh.Name, sh.Year, ArtworkURL(sh.Backdrop, sh.UpdatedAt)}
		}
		if b.URL != "" {
			out = append(out, b)
		}
	}
	var files []string
	for _, key := range unmatched {
		if f := idx.files[key]; len(f) > 0 {
			files = append(files, f[0])
		}
	}
	return out, files, nil
}
