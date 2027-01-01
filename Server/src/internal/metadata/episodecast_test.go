package metadata

import (
	"testing"

	"github.com/weirdstreamer/server/internal/models"
)

func TestCastGroups(t *testing.T) {
	regulars := []models.CreditInfo{{TMDBID: 1}, {TMDBID: 2}, {TMDBID: 3}}
	guests := []models.CreditInfo{{TMDBID: 9}, {TMDBID: 3}} // 3 is billed as a guest here: once
	check := func(name string, got []models.CastGroup, want ...any) {
		t.Helper()
		if len(got)*2 != len(want) {
			t.Fatalf("%s: %+v", name, got)
		}
		for i, g := range got {
			ids := want[i*2+1].([]int)
			ok := g.Heading == want[i*2] && len(g.People) == len(ids)
			for j := 0; ok && j < len(ids); j++ {
				ok = g.People[j].TMDBID == ids[j]
			}
			if !ok {
				t.Errorf("%s: group %d is %+v", name, i, g)
			}
		}
	}
	check("nobody recognised", castGroups(regulars, guests, nil, false), "Regular cast", []int{1, 2}, "Guest stars", []int{9, 3})
	check("one recognised", castGroups(regulars, guests, map[int]bool{2: true}, false),
		"Seen in this episode", []int{2}, "Guest stars", []int{9, 3}, "Other regular cast", []int{1})
	check("a special", castGroups(regulars, guests, nil, true), "Guest stars", []int{9, 3}, "Other regular cast", []int{1, 2})
	check("no cast", castGroups(nil, nil, map[int]bool{2: true}, false))
}

func TestEpisodePeople(t *testing.T) {
	got := episodePeople(&EpisodeCredits{
		Cast:       []Person{{ID: 1, Name: "A", Character: "X"}, {ID: 1, Name: "A", Character: "Y"}},
		GuestStars: []Person{{ID: 2, Name: "B", ProfilePath: "/b.jpg"}},
		Crew:       []Person{{ID: 3, Name: "C", Job: "Director"}, {ID: 4, Name: "D", Job: "Gaffer"}},
	})
	if len(got) != 3 || got[0].Character != "X" || got[1].Role != "guest" || got[1].Photo != "/b.jpg" || got[2].Role != "director" {
		t.Errorf("people %+v", got)
	}
}
