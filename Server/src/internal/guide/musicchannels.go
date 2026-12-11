package guide

import (
	"slices"
	"sort"
	"strings"
	"time"
)

// Music channels (docs/MUSIC.md, "The Guide's music channels"): a typed channel type whose libraries are
// music libraries. Its programs are albums, aired whole with their tracks in order, and half-hour mixes of
// the tracks no album program holds; other tracks fill the time between programs. Like the other typed
// channels they're planned by share (any title at any time). This file is pure: the service reads the
// albums from the music index.

// TypedMusic is the type whose channels air music libraries.
const TypedMusic = "music"

// ChannelMusic is a music channel's kind: its items are audio tracks, drawn by the apps' music screen.
const ChannelMusic = "music"

// Music titles' kinds
const (
	KindAlbum = "album" // an album aired whole
	KindMix   = "mix"   // a half hour of loose tracks
)

// MusicGenreAll is the genre of the channel that airs every genre without one of its own.
const MusicGenreAll = "Music"

// Music programs' limits
const (
	minAlbumTracks = 3                // an album with fewer is loose tracks
	minAlbumLength = 15 * time.Minute // likewise one shorter
	minMixLength   = time.Hour        // a genre's loose tracks shorter than this only fill
	musicGenreDay  = 24 * time.Hour   // a genre with this much music gets a channel of its own
)

// MusicAlbumIn is an album as the planner takes it.
type MusicAlbumIn struct {
	ID     string
	Title  string
	Artist string
	Year   int
	Genre  string // its main genre, "" none
	Cover  string // its picture's URL, "" none
	Tracks []Item // in order: client path, length and title (Name)
}

// musicGenres gives each genre one name: those spelled alike but for case and punctuation ("Hip-Hop", "hip hop")
// take the first one's, and a genre named MusicGenreAll (or with no letters) is "", the catch-all's, so no two
// channels or mixes share a key.
type musicGenres map[string]string

func (g musicGenres) name(genre string) string {
	key := slug(genre)
	if strings.Trim(key, "-") == "" || key == slug(MusicGenreAll) {
		return ""
	}
	if n, ok := g[key]; ok {
		return n
	}
	g[key] = genre
	return genre
}

// musicKey is a genre's part of a key: its slug, "*" for the catch-all (no slug is).
func musicKey(genre string) string {
	if genre == "" {
		return "*"
	}
	return slug(genre)
}

// MusicTitles are a music library's albums as titles, by genre: an album of minAlbumTracks or more lasting
// minAlbumLength or more is a program of its own; the other albums' tracks join their genre's mix (a block
// title, keyed by the library and genre), which airs when it holds minMixLength.
func MusicTitles(lib string, albums []MusicAlbumIn) map[string][]*Title {
	out := map[string][]*Title{}
	loose := map[string][]Item{}
	genres := musicGenres{}
	for _, a := range albums {
		a.Genre = genres.name(a.Genre)
		var tracks []Item
		var length time.Duration
		for _, it := range a.Tracks {
			if it.Duration > 0 {
				it.Poster = a.Cover
				tracks = append(tracks, it)
				length += it.Duration
			}
		}
		if len(tracks) == 0 {
			continue
		}
		if len(tracks) < minAlbumTracks || length < minAlbumLength {
			loose[a.Genre] = append(loose[a.Genre], tracks...)
			continue
		}
		var genres []string
		if a.Genre != "" {
			genres = []string{a.Genre}
		}
		out[a.Genre] = append(out[a.Genre], &Title{Key: KindAlbum + ":" + a.ID, Kind: KindAlbum, Name: a.Title,
			Year: a.Year, Genres: genres, Overview: a.Artist, Poster: a.Cover, Items: tracks, Album: true})
	}
	for genre, tracks := range loose {
		var length time.Duration
		for _, it := range tracks {
			length += it.Duration
		}
		if length < minMixLength {
			continue // only filler
		}
		name := genre
		if name == "" {
			name = MusicGenreAll
		}
		var genres []string
		if genre != "" {
			genres = []string{genre}
		}
		sort.SliceStable(tracks, func(i, j int) bool { return tracks[i].Path < tracks[j].Path })
		out[genre] = append(out[genre], &Title{Key: KindMix + ":" + lib + ":" + musicKey(genre), Kind: KindMix, Name: name + " Mix",
			Genres: genres, Items: tracks, Block: true, BlockLength: halfHour})
	}
	return out
}

// MusicChannels are a music definition's channels from its titles by genre: up to max, one for each genre
// with a day of music (the largest first), and one MusicGenreAll channel for the rest; when no genre has a
// day, that one alone. A genre left out for want of room joins it.
func MusicChannels(def string, max int, byGenre map[string][]*Title) []Channel {
	type genre struct {
		name   string
		titles []*Title
		length time.Duration
	}
	// one genre for names alike (several libraries' spellings), in a steady order
	names := make([]string, 0, len(byGenre))
	for name := range byGenre {
		names = append(names, name)
	}
	sort.Strings(names)
	genres := musicGenres{}
	index := map[string]int{}
	var gs []genre
	for _, name := range names {
		ts := byGenre[name]
		if len(ts) == 0 {
			continue
		}
		name = genres.name(name)
		i, ok := index[name]
		if !ok {
			i = len(gs)
			index[name] = i
			gs = append(gs, genre{name: name})
		}
		gs[i].titles = append(gs[i].titles, ts...)
		for _, t := range ts {
			for _, it := range t.Items {
				gs[i].length += it.Duration
			}
		}
	}
	if len(gs) == 0 || max <= 0 {
		return nil
	}
	sort.Slice(gs, func(i, j int) bool {
		if gs[i].length != gs[j].length {
			return gs[i].length > gs[j].length
		}
		return gs[i].name < gs[j].name
	})
	var own []genre
	var rest []*Title
	for _, g := range gs {
		if g.name != "" && g.length >= musicGenreDay {
			own = append(own, g)
		} else {
			rest = append(rest, g.titles...)
		}
	}
	// room for the rest's channel: the smallest of the genres' own go into it
	for len(own) > 0 && len(own)+min(len(rest), 1) > max {
		last := own[len(own)-1]
		own = own[:len(own)-1]
		rest = append(rest, last.titles...)
	}
	var out []Channel
	add := func(genre string, titles []*Title) {
		sort.SliceStable(titles, func(i, j int) bool { return titles[i].Key < titles[j].Key })
		name := genre
		if name == "" {
			name = MusicGenreAll
		}
		out = append(out, Channel{Key: TypedLibraryID(def) + "/" + TypedMusic + ":" + musicKey(genre),
			LibraryID: TypedLibraryID(def), Kind: ChannelMusic, Genre: MusicGenreAll, Name: name, Type: TypedMusic,
			AnyTime: true, Titles: titles})
	}
	for _, g := range own {
		add(g.name, slices.Clone(g.titles))
	}
	if len(rest) > 0 {
		add("", rest)
	}
	return out
}

// MusicClips are the tracks a music channel fills its gaps with: its own, each once.
func MusicClips(ch Channel) []Clip {
	seen := map[string]bool{}
	var out []Clip
	for _, t := range ch.Titles {
		for _, it := range t.Items {
			if it.Duration > 0 && it.Duration <= MaxClip && !seen[it.Path] {
				seen[it.Path] = true
				out = append(out, Clip{Path: it.Path, Duration: it.Duration, Year: t.Year, Poster: it.Poster, Name: it.Name})
			}
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Path < out[j].Path })
	return out
}
