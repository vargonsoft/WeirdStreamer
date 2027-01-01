package metadata

import (
	"context"
	"log"
	"time"

	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/models"
)

// EpisodeCast lists who's in an episode: its season's regulars (seen ones first), its guests and who
// directed and wrote it. TMDB doesn't say which regulars are in which episode; seen (the people recognised
// in its files, media/faces.go) does for those it has. Read from TMDB when first asked for and kept as long as
// the other details; without TMDB, the stored credits are used: the show's whole cast and its guests.
func (s *Service) EpisodeCast(ctx context.Context, show, season, episode int, seen map[int]bool) (*models.EpisodeCast, error) {
	stored := &models.MediaDetails{}
	if err := s.addCredits(stored, database.ShowOwner(show), "cast"); err != nil {
		return nil, err
	}
	if err := s.addCredits(stored, database.EpisodeOwner(show, season, episode)); err != nil {
		return nil, err
	}
	people, at, err := s.db.EpisodeCast(show, season, episode)
	if err != nil {
		return nil, err
	}
	imageBase := tmdbImageBase
	if client := s.tmdb(); client != nil {
		imageBase = client.imageBase
		if people == nil || time.Since(at) >= refreshDetails {
			if c, err := client.EpisodeCredits(ctx, show, season, episode); err != nil {
				log.Printf("[METADATA] Cast of show %d S%02dE%02d: %v", show, season, episode, err)
			} else {
				people = episodePeople(c)
				if err := s.db.SaveEpisodeCast(show, season, episode, people, time.Now()); err != nil {
					return nil, err
				}
			}
		}
	}

	regulars, guests := stored.Cast, stored.GuestStars
	out := &models.EpisodeCast{Directors: stored.Directors, Writers: stored.Writers, Groups: []models.CastGroup{}}
	if len(people) > 0 {
		byRole := map[string][]models.CreditInfo{}
		for _, p := range people {
			c := models.CreditInfo{TMDBID: p.ID, Name: p.Name, Character: p.Character}
			if rel, err := s.db.PersonProfile(p.ID); err == nil && rel != "" {
				c.Profile = "/artwork/" + rel
			} else if p.Photo != "" {
				c.Profile = imageBase + "w185" + p.Photo
			}
			byRole[p.Role] = append(byRole[p.Role], c)
		}
		if len(byRole["cast"]) > 0 {
			regulars = byRole["cast"]
		}
		guests, out.Directors, out.Writers = byRole["guest"], byRole["director"], byRole["writer"]
	}

	out.Groups = castGroups(regulars, guests, seen, season == 0)
	return out, nil
}

// castGroups sorts an episode's people under headings. With any regular recognised in it, those not are
// apart, last: they may not be in it. So are a special's, whose regulars are the whole show's.
func castGroups(regulars, guests []models.CreditInfo, seen map[int]bool, special bool) []models.CastGroup {
	guest := map[int]bool{}
	for _, g := range guests {
		guest[g.TMDBID] = true
	}
	var here, others []models.CreditInfo
	for _, c := range regulars {
		if guest[c.TMDBID] {
			continue
		}
		if seen[c.TMDBID] {
			here = append(here, c)
		} else {
			others = append(others, c)
		}
	}
	groups := []models.CastGroup{}
	add := func(heading string, people []models.CreditInfo) {
		if len(people) > 0 {
			groups = append(groups, models.CastGroup{Heading: heading, People: people})
		}
	}
	if len(here) == 0 && !special {
		add("Regular cast", others)
		add("Guest stars", guests)
		return groups
	}
	add("Seen in this episode", here)
	add("Guest stars", guests)
	add("Other regular cast", others)
	return groups
}

// episodePeople are an episode's credits worth showing, each person once per role.
func episodePeople(c *EpisodeCredits) []database.EpisodePerson {
	out := []database.EpisodePerson{}
	type key struct {
		role string
		id   int
	}
	had := map[key]bool{}
	add := func(role string, p Person) {
		if k := (key{role, p.ID}); !had[k] {
			had[k] = true
			out = append(out, database.EpisodePerson{ID: p.ID, Name: p.Name, Character: p.Character, Photo: p.ProfilePath, Role: role})
		}
	}
	for _, p := range c.Cast {
		add("cast", p)
	}
	for _, p := range c.GuestStars {
		add("guest", p)
	}
	for _, cr := range crewCredits(c.Crew) {
		add(cr.Role, Person{ID: cr.Person.TMDBID, Name: cr.Person.Name})
	}
	return out
}
