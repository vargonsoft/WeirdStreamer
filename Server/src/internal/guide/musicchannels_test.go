package guide

import (
	"fmt"
	"testing"
	"time"
)

// album makes an album of n tracks of length d.
func album(id, genre string, year, n int, d time.Duration) MusicAlbumIn {
	a := MusicAlbumIn{ID: id, Title: "Album " + id, Artist: "Artist " + id, Year: year, Genre: genre, Cover: "/cover/" + id}
	for i := range n {
		a.Tracks = append(a.Tracks, Item{Path: fmt.Sprintf("music/%s/%02d.flac", id, i+1), Duration: d,
			Name: fmt.Sprintf("Track %d", i+1)})
	}
	return a
}

// Albums long enough are programs; the rest are their genre's mix, which airs once it holds an hour.
func TestMusicTitles(t *testing.T) {
	albums := []MusicAlbumIn{
		album("a", "Rock", 1984, 10, 4*time.Minute), // a program
		album("b", "Rock", 1985, 2, 4*time.Minute),  // too few tracks: Rock's mix
		album("c", "Rock", 1986, 5, 2*time.Minute),  // too short: Rock's mix
		album("d", "Jazz", 1960, 3, 5*time.Minute),  // a program
		album("e", "Jazz", 1961, 1, 10*time.Minute), // Jazz's loose tracks: only 10 minutes, only filler
	}
	for i := range 14 {
		albums = append(albums, album(fmt.Sprintf("s%d", i), "Rock", 1990, 1, 4*time.Minute)) // singles
	}
	byGenre := MusicTitles("lib", albums)
	keys := func(ts []*Title) []string {
		var out []string
		for _, t := range ts {
			out = append(out, t.Key)
		}
		return out
	}
	if got := fmt.Sprint(keys(byGenre["Rock"])); got != "[album:a mix:lib:rock]" {
		t.Fatalf("Rock = %s", got)
	}
	if got := fmt.Sprint(keys(byGenre["Jazz"])); got != "[album:d]" {
		t.Fatalf("Jazz = %s", got)
	}
	a := byGenre["Rock"][0]
	if !a.Album || a.Kind != KindAlbum || a.Overview != "Artist a" || a.Poster != "/cover/a" || len(a.Items) != 10 ||
		a.Items[0].Name != "Track 1" || a.typicalSlot() != 45*time.Minute {
		t.Fatalf("album = %+v, slot %v", a, a.typicalSlot())
	}
	mix := byGenre["Rock"][1]
	if !mix.Block || mix.Name != "Rock Mix" || len(mix.Items) != 2+5+14 || mix.Items[0].Poster == "" || mix.typicalSlot() != halfHour {
		t.Fatalf("mix = %+v", mix)
	}
}

// Genres spelled alike (in one library or two) are one channel, and a genre named Music is the catch-all's:
// no two channels or mixes share a key.
func TestMusicGenresAlike(t *testing.T) {
	day := func(lib string, genres ...string) []MusicAlbumIn {
		var albums []MusicAlbumIn
		for _, genre := range genres {
			for i := range 13 {
				albums = append(albums, album(fmt.Sprintf("%s%s%d", lib, genre, i), genre, 1990, 12, 5*time.Minute))
			}
			albums = append(albums, album(lib+genre+"single", genre, 1990, 1, 61*time.Minute)) // a mix
		}
		return albums
	}
	byGenre := map[string][]*Title{}
	a := MusicTitles("a", day("a", "Hip-Hop", "hip hop", "Music"))
	if len(a) != 2 || len(a["Hip-Hop"]) != 27 || len(a[""]) != 14 {
		t.Fatalf("library a's genres: %d, %d Hip-Hop, %d catch-all", len(a), len(a["Hip-Hop"]), len(a[""]))
	}
	for _, m := range []map[string][]*Title{a, MusicTitles("b", day("b", "Hip Hop", ""))} {
		for g, ts := range m {
			byGenre[g] = append(byGenre[g], ts...)
		}
	}
	keys := map[string]bool{}
	for _, c := range MusicChannels("m", 4, byGenre) {
		if keys[c.Key] {
			t.Fatalf("two channels keyed %s", c.Key)
		}
		keys[c.Key] = true
		titles := map[string]bool{}
		for _, ti := range c.Titles {
			if titles[ti.Key] {
				t.Fatalf("two titles keyed %s on %s", ti.Key, c.Name)
			}
			titles[ti.Key] = true
		}
	}
	if !keys["typed:m/music:hip-hop"] || !keys["typed:m/music:*"] || len(keys) != 2 {
		t.Fatalf("channels = %v", keys)
	}
}

// A genre with a day of music has a channel of its own; the rest share the Music channel, which a genre
// left without room joins.
func TestMusicChannels(t *testing.T) {
	day := func(genre string, n int) []MusicAlbumIn {
		var out []MusicAlbumIn
		for i := range n {
			out = append(out, album(fmt.Sprintf("%s%d", genre, i), genre, 1980, 12, 5*time.Minute)) // an hour each
		}
		return out
	}
	var albums []MusicAlbumIn
	albums = append(albums, day("Rock", 30)...)
	albums = append(albums, day("Jazz", 25)...)
	albums = append(albums, day("Pop", 24)...)
	albums = append(albums, day("Folk", 3)...)
	albums = append(albums, album("x", "", 1970, 4, 5*time.Minute))
	byGenre := MusicTitles("lib", albums)

	names := func(chs []Channel) string {
		out := ""
		for _, c := range chs {
			out += fmt.Sprintf("%s(%d) ", c.Name, len(c.Titles))
		}
		return out
	}
	if got := names(MusicChannels("m", 4, byGenre)); got != "Rock(30) Jazz(25) Pop(24) Music(4) " {
		t.Fatalf("4 channels: %s", got)
	}
	if got := names(MusicChannels("m", 2, byGenre)); got != "Rock(30) Music(53) " {
		t.Fatalf("2 channels: %s", got)
	}
	if got := names(MusicChannels("m", 1, byGenre)); got != "Music(83) " {
		t.Fatalf("1 channel: %s", got)
	}
	small := MusicTitles("lib", day("Folk", 3))
	chs := MusicChannels("m", 4, small)
	if names(chs) != "Music(3) " {
		t.Fatalf("small: %s", names(chs))
	}
	c := chs[0]
	if c.Key != "typed:m/music:*" || c.Kind != ChannelMusic || c.Genre != MusicGenreAll || !c.AnyTime || c.Type != TypedMusic {
		t.Fatalf("channel = %+v", c)
	}
	if clips := MusicClips(c); len(clips) != 36 || clips[0].Year != 1980 || clips[0].Name == "" {
		t.Fatalf("clips = %d %+v", len(clips), clips[0])
	}
}

// An album airs whole, its tracks in order (the first the program), and its slot's rest is other tracks.
func TestPlanAlbums(t *testing.T) {
	byGenre := MusicTitles("lib", []MusicAlbumIn{
		album("a", "Rock", 1984, 10, 4*time.Minute+10*time.Second), // 41:40: a 45-minute slot
		album("b", "Rock", 1985, 8, 3*time.Minute),
		album("c", "Rock", 1986, 4, 5*time.Minute),
	})
	ch := MusicChannels("m", 1, byGenre)[0]
	set := testSettings()
	from := time.Date(2026, 12, 7, 9, 0, 0, 0, chicago)
	to := from.Add(6 * time.Hour)
	st := NewState(set)
	slots := Plan(ch, from, to, st, MusicClips(ch))
	checkContiguous(t, slots, from, to)
	aired := map[string]int{}
	for i, s := range slots {
		if s.Kind != SlotProgram {
			continue
		}
		aired[s.Title]++
		var title *Title
		for _, x := range ch.Titles {
			if x.Key == s.Title {
				title = x
			}
		}
		if s.Parts != len(title.Items) || s.Item != 0 {
			t.Fatalf("%s: parts %d item %d", s.Title, s.Parts, s.Item)
		}
		for j, it := range title.Items {
			if slots[i+j].Path != it.Path {
				t.Fatalf("%s's track %d is %s", s.Title, j+1, slots[i+j].Path)
			}
		}
		if s.Title == "album:a" && slots[i+10].Kind == SlotProgram {
			t.Fatalf("album a's slot has no filler after it: %+v", slots[i+10])
		}
	}
	if aired["album:a"] < 2 || aired["album:b"] < 2 || aired["album:c"] < 2 {
		t.Fatalf("aired %v", aired)
	}
	info := programInfo("lib", ch.Titles[0], 0, 10)
	if info != `{"kind":"album","tmdb_id":0,"library":"lib","title":"Album a","year":1984,"genres":["Rock"],"overview":"Artist a","poster":"/cover/a","block":true,"tracks":10}` {
		t.Fatalf("info = %s", info)
	}
}
