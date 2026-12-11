package guide

import (
	"slices"
	"sort"
	"strconv"
	"strings"

	"github.com/weirdstreamer/server/internal/database"
)

// Channel numbers come in blocks, with gaps to grow into (up to 3 digits): the Guide channel 1,
// network stations 2–19, Weather (and channels like it) 20–29, TV genre channels 30–49, movie
// channels 50–69, each typed definition its block of ten from 100 (its Number); a full block goes on
// from 200. A channel keeps its number while it's in its block; one outside it (numbered before the
// blocks, or a typed channel's definition given another block) moves into it once.

type numberBlock struct{ lo, hi int }

const overflowFrom = 200

// Typed is each typed definition's first number, by its ID.
type Typed map[string]int

// blockFor is the block a channel's number belongs in.
func blockFor(c database.GuideChannel, typed Typed) numberBlock {
	if def := TypedDefinition(c.LibraryID); def != "" {
		if first, ok := typed[def]; ok {
			return numberBlock{first, first + 9}
		}
		return numberBlock{overflowFrom, 999}
	}
	switch {
	case c.Key == GuideChannelKey:
		return numberBlock{GuideChannelNum, GuideChannelNum}
	case c.Kind == KindWeather:
		return numberBlock{20, 29}
	case c.Kind == ChannelShows && IsStation(c.Name):
		return numberBlock{2, 19}
	case c.Kind == ChannelShows:
		return numberBlock{30, 49}
	case c.Kind == ChannelMovies:
		return numberBlock{50, 69}
	}
	return numberBlock{overflowFrom, 999}
}

func (b numberBlock) holds(n int) bool { return n >= b.lo && n <= b.hi }

// nextFree is the first number of the block nobody has, else the first free from 200.
func (b numberBlock) nextFree(taken map[int]bool) int {
	for n := b.lo; n <= b.hi; n++ {
		if !taken[n] {
			return n
		}
	}
	n := overflowFrom
	for taken[n] {
		n++
	}
	return n
}

// Renumber is the channels that move into their blocks, by key, with their new numbers. Those in
// their block stay; the rest move in by block from the highest (so a low number one of them held is
// free for the block it belongs to), each to the first free number there.
func Renumber(chans []database.GuideChannel, typed Typed) map[string]int {
	taken := map[int]bool{}
	var movers []database.GuideChannel
	for _, c := range chans {
		if TypedDefinition(c.LibraryID) != "" { // numbered by TypedLineup
			taken[c.Number] = true
			continue
		}
		if b := blockFor(c, typed); b.holds(c.Number) || c.Number >= overflowFrom && b.lo < overflowFrom && TypedDefinition(c.LibraryID) == "" {
			taken[c.Number] = true
		} else {
			movers = append(movers, c)
		}
	}
	sort.SliceStable(movers, func(i, j int) bool {
		bi, bj := blockFor(movers[i], typed), blockFor(movers[j], typed)
		if bi.lo != bj.lo {
			return bi.lo > bj.lo
		}
		return movers[i].Number < movers[j].Number
	})
	out := map[string]int{}
	for _, c := range movers {
		n := blockFor(c, typed).nextFree(taken)
		taken[n] = true
		out[c.Key] = n
	}
	return out
}

// TypedDef is a typed definition as TypedLineup numbers and names its channels.
type TypedDef struct {
	ID, Type string
	First    int // its block's first number
}

// TypedLineup is each typed channel's number and name. A definition's active channels are numbered in
// their order (by kind, then part) from its block's first, so they're always in order with no gaps (past
// ten, from the first free from 200); the inactive ones step aside to numbers below 0, which no one sees.
// Names go in the same order through each type's names, definition after definition: After Dark,
// Nightcap, Velvet Room, Moonlight, then After Dark 2, Nightcap 2… (TypedNameAt). Only the channels whose
// number or name changes are in the maps.
func TypedLineup(chans []database.GuideChannel, defs []TypedDef) (numbers map[string]int, names map[string]string) {
	numbers, names = map[string]int{}, map[string]string{}
	taken := map[int]bool{}
	for _, c := range chans {
		if TypedDefinition(c.LibraryID) == "" {
			taken[c.Number] = true
		}
	}
	byDef := map[string][]database.GuideChannel{}
	for _, c := range chans {
		if d := TypedDefinition(c.LibraryID); d != "" {
			byDef[d] = append(byDef[d], c)
		}
	}
	nameIndex := map[string]int{} // by type: the next name's place
	inactive := -1
	for _, d := range defs {
		cs := byDef[d.ID]
		delete(byDef, d.ID)
		sort.SliceStable(cs, func(i, j int) bool { return typedOrder(cs[i].Key, cs[j].Key) })
		n := d.First
		for _, c := range cs {
			if !c.Active {
				continue
			}
			num := n
			if d.First <= 0 || num > d.First+9 {
				num = overflowFrom
				for taken[num] {
					num++
				}
			} else {
				n++
			}
			taken[num] = true
			if num != c.Number {
				numbers[c.Key] = num
			}
			if d.Type == TypedMusic {
				continue // a music channel keeps its genre's name
			}
			name := TypedNameAt(d.Type, nameIndex[d.Type])
			nameIndex[d.Type]++
			if name != c.Name {
				names[c.Key] = name
			}
		}
		for _, c := range cs {
			if !c.Active {
				if c.Number != inactive {
					numbers[c.Key] = inactive
				}
				inactive--
			}
		}
	}
	// a removed definition's channels: aside too
	var rest []database.GuideChannel
	for _, cs := range byDef {
		rest = append(rest, cs...)
	}
	sort.Slice(rest, func(i, j int) bool { return rest[i].Key < rest[j].Key })
	for _, c := range rest {
		if c.Number != inactive {
			numbers[c.Key] = inactive
		}
		inactive--
	}
	return numbers, names
}

// typedOrder says whether a typed channel's key comes before another's: by kind (typedGroupOrder), then part.
func typedOrder(a, b string) bool {
	ga, pa := typedKeyPlace(a)
	gb, pb := typedKeyPlace(b)
	if ga != gb {
		return ga < gb
	}
	if pa != pb {
		return pa < pb
	}
	return a < b
}

func typedKeyPlace(key string) (group, part int) {
	_, rest, _ := strings.Cut(key, "/")
	g, p, _ := strings.Cut(rest, ":")
	group = slices.Index(typedGroupOrder, g)
	if group < 0 {
		group = len(typedGroupOrder)
	}
	part, _ = strconv.Atoi(p)
	return group, part
}

// nextNumber is the number a new channel takes: the first free one of its block.
func nextNumber(c database.GuideChannel, existing map[string]database.GuideChannel, typed Typed) int {
	taken := map[int]bool{}
	for _, e := range existing {
		taken[e.Number] = true
	}
	return blockFor(c, typed).nextFree(taken)
}
