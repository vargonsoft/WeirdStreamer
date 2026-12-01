package guide

import (
	"strconv"
	"strings"
	"testing"

	"github.com/weirdstreamer/server/internal/database"
)

func TestRenumberIntoBlocks(t *testing.T) {
	// the live server's lineup before the blocks: networks 2-9, genres from 14, Weather after them
	var chans []database.GuideChannel
	add := func(key string, n int, name, kind string) {
		chans = append(chans, database.GuideChannel{Key: key, Number: n, Name: name, Kind: kind, Active: true})
	}
	add(GuideChannelKey, 1, "Guide", KindGuideChannel)
	for i, station := range []string{"WGHB", "WLVR", "KFBZ", "WKBT", "WZGT", "KZXM", "WNSF", "KRGL"} {
		add("net"+station, 2+i, station, ChannelShows)
	}
	for i, genre := range []string{"Kids", "Cartoons", "Comedy", "Sci-Fi", "Drama", "Real Life", "Variety"} {
		add("tv"+genre, 14+i, genre, ChannelShows)
	}
	for i, genre := range []string{"Family Movies", "Fright Night", "Sci-Fi Movies", "Action Movies", "Comedy Movies", "Drama Movies"} {
		add("mov"+genre, 21+i, genre, ChannelMovies)
	}
	add(WeatherChannelKey, 27, "Weather", KindWeather)

	moves := Renumber(chans, nil)
	// networks and Weather (27, already between them and the genre channels) stay
	if _, ok := moves["netWGHB"]; ok || len(moves) != 13 {
		t.Fatalf("moves %v", moves)
	}
	if _, ok := moves[WeatherChannelKey]; ok || moves["tvKids"] != 30 || moves["tvVariety"] != 36 ||
		moves["movFamily Movies"] != 50 || moves["movDrama Movies"] != 55 {
		t.Fatalf("moves %v", moves)
	}
	// applied, the lineup is where it belongs, and a second pass moves nothing
	for i := range chans {
		if n, ok := moves[chans[i].Key]; ok {
			chans[i].Number = n
		}
	}
	if again := Renumber(chans, nil); len(again) != 0 {
		t.Fatalf("moved again: %v", again)
	}
	// a new genre channel takes the next number of its block
	existing := map[string]database.GuideChannel{}
	for _, c := range chans {
		existing[c.Key] = c
	}
	if n := nextNumber(database.GuideChannel{Name: "Westerns", Kind: ChannelShows}, existing, nil); n != 37 {
		t.Fatalf("new genre channel %d", n)
	}
	if n := nextNumber(database.GuideChannel{Name: "WTJM", Kind: ChannelShows}, existing, nil); n != 10 {
		t.Fatalf("new network channel %d", n)
	}
}

func TestFullBlockOverflows(t *testing.T) {
	var chans []database.GuideChannel
	existing := map[string]database.GuideChannel{}
	for n := 50; n <= 69; n++ {
		c := database.GuideChannel{Key: string(rune('a' + n - 50)), Number: n, Kind: ChannelMovies}
		chans = append(chans, c)
		existing[c.Key] = c
	}
	if n := nextNumber(database.GuideChannel{Kind: ChannelMovies}, existing, nil); n != 200 {
		t.Fatalf("overflow %d", n)
	}
	if moves := Renumber(chans, nil); len(moves) != 0 {
		t.Fatalf("moved %v", moves)
	}
}

func TestTypedBlocks(t *testing.T) {
	typed := Typed{"d1": 100, "d2": 110}
	existing := map[string]database.GuideChannel{
		"a": {Key: "a", Number: 100, LibraryID: TypedLibraryID("d1"), Kind: ChannelShows, Active: true},
	}
	if n := nextNumber(database.GuideChannel{LibraryID: TypedLibraryID("d1"), Kind: ChannelShows}, existing, typed); n != 101 {
		t.Errorf("d1's next %d, want 101", n)
	}
	if n := nextNumber(database.GuideChannel{LibraryID: TypedLibraryID("d2"), Kind: ChannelMovies}, existing, typed); n != 110 {
		t.Errorf("d2's first %d, want 110", n)
	}
	chans := []database.GuideChannel{
		{Key: "a", Number: 100, LibraryID: TypedLibraryID("d1"), Kind: ChannelShows, Active: true},
		{Key: "b", Number: 103, LibraryID: TypedLibraryID("d2"), Kind: ChannelShows, Active: true}, // d2's block moved: 110 on
		{Key: "c", Number: 105, LibraryID: "lib", Kind: ChannelMovies},                             // an old overflow: back to its block
		{Key: "d", Number: 230, LibraryID: "lib", Kind: ChannelShows},                              // overflow stays
	}
	moves := Renumber(chans, typed) // typed channels are TypedLineup's
	if moves["c"] != 50 || len(moves) != 1 {
		t.Errorf("moves %v", moves)
	}
	numbers, _ := TypedLineup(chans, []TypedDef{{"d1", TypedLateNight, 100}, {"d2", TypedLateNight, 110}})
	if numbers["b"] != 110 || len(numbers) != 1 {
		t.Errorf("typed moves %v", numbers)
	}
}

// Typed channels are numbered and named in their order, and the ones gone step aside: the live server's
// lineup once a change of kinds left the old channels holding 100, 101 and 103 and the first names.
func TestTypedLineup(t *testing.T) {
	ch := func(key string, n int, name string, active bool) database.GuideChannel {
		lib, _, _ := strings.Cut(key, "/")
		return database.GuideChannel{Key: key, LibraryID: lib, Number: n, Name: name, Kind: "shows", Active: active}
	}
	chans := []database.GuideChannel{
		ch("typed:a/series:1", 100, "After Dark", false),
		ch("typed:a/series:2", 101, "Nightcap", false),
		ch("typed:a/long:1", 102, "Velvet Room", true),
		ch("typed:a/clips:1", 103, "Moonlight", false),
		ch("typed:a/long:2", 104, "After Dark 3", true),
		ch("typed:a/long:3", 105, "After Dark 4", true),
		ch("typed:a/long:10", 106, "After Dark 5", true),
		ch("typed:b/long:1", 110, "After Dark 2", true),
		ch("typed:b/long:2", 111, "After Dark 6", true),
		ch("typed:gone/long:1", 120, "Kid Zone", true),
		{Key: "lib/shows:comedy", LibraryID: "lib", Number: 30, Name: "Comedy", Kind: "shows", Active: true},
	}
	numbers, names := TypedLineup(chans, []TypedDef{{"a", TypedLateNight, 100}, {"b", TypedLateNight, 110}})
	final := map[string]string{}
	for _, c := range chans {
		n, name := c.Number, c.Name
		if v, ok := numbers[c.Key]; ok {
			n = v
		}
		if v, ok := names[c.Key]; ok {
			name = v
		}
		final[c.Key] = strconv.Itoa(n) + " " + name
	}
	want := map[string]string{
		"typed:a/long:1":   "100 After Dark",
		"typed:a/long:2":   "101 Nightcap",
		"typed:a/long:3":   "102 Velvet Room",
		"typed:a/long:10":  "103 Moonlight",
		"typed:b/long:1":   "110 Rendezvous",
		"typed:b/long:2":   "111 Secrets",
		"lib/shows:comedy": "30 Comedy",
	}
	for k, w := range want {
		if final[k] != w {
			t.Errorf("%s: %s, want %s", k, final[k], w)
		}
	}
	seen := map[string]bool{}
	for _, k := range []string{"typed:a/series:1", "typed:a/series:2", "typed:a/clips:1", "typed:gone/long:1"} {
		n, _ := strconv.Atoi(strings.Fields(final[k])[0])
		if n >= 0 || seen[final[k]] {
			t.Errorf("%s: %s, want a number of its own below 0", k, final[k])
		}
		seen[final[k]] = true
	}
	if _, ok := names["typed:a/series:1"]; ok {
		t.Error("an inactive channel renamed")
	}
}
