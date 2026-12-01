package guide

import (
	"fmt"
	"math"
	"os"
	"path/filepath"
	"strings"
	"unicode"

	"golang.org/x/image/font/sfnt"
)

// The logo designer (run by cmd/logoart, not by the server): draws each logo's artwork with the
// display fonts in a folder (Google Fonts' families under the SIL Open Font License, which stay on
// the machine that runs it; only the outlines drawn with them are kept, as artwork). Logos are one
// color, as stations' were: a symbol with the name beside or below it, and the number in a holder.
// Every logo has a font of its own, so no two channels look alike.

// design is one logo: its name (a genre's or a call sign), font, symbol (logosymbols.go; "" for
// none: the number's holder is the mark), layout and number holder.
type design struct {
	name, font, symbol string
	layout             string // "beside": the mark left, the name right; "below": the mark over the name
	holder             string // numberHolder's kinds
	keepCase           bool   // the name as written (script fonts), not in capitals
}

// The genre channels' logos (channels.go's bucket labels).
var genreDesigns = []design{
	{"Kids", "TitanOne-Regular", "star", "beside", "disc", false},
	{"Cartoons", "Bangers-Regular", "bubble", "beside", "square", false},
	{"Comedy", "Shrikhand-Regular", "smile", "below", "ring", true},
	{"Family Movies", "LilitaOne-Regular", "house", "beside", "block", false},
	{"Comedy Movies", "Lobster-Regular", "heart", "beside", "ring", true},
	{"Variety", "Monoton-Regular", "sunburst", "below", "rect", false},
	{"Sci-Fi", "Orbitron[wght]", "planet", "beside", "triangle", false},
	{"Sci-Fi Movies", "Audiowide-Regular", "rocket", "beside", "bar", false},
	{"Fright Night", "Creepster-Regular", "bat", "below", "triangle", false},
	{"Drama", "AbrilFatface-Regular", "curtains", "beside", "square", false},
	{"Drama Movies", "Cinzel[wght]", "reel", "beside", "ring", false},
	{"Real Life", "ArchivoBlack-Regular", "globe", "beside", "block", false},
	{"Action Movies", "RacingSansOne-Regular", "bolt", "beside", "bar", false},
	{"Movies", "AlfaSlabOne-Regular", "clapper", "below", "disc", false},
}

// The pool of made-up stations network channels are named after.
var stationDesigns = []design{
	{"WKBT", "Anton-Regular", "", "beside", "disc", false},
	{"KZXM", "Staatliches-Regular", "chevrons", "beside", "square", false},
	{"WLVR", "Teko[wght]", "waves", "below", "bar", false},
	{"KQTV", "BowlbyOneSC-Regular", "", "beside", "triangle", false},
	{"WPLN", "Pacifico-Regular", "sunset", "beside", "ring", true},
	{"KBRX", "Bungee-Regular", "diamond", "below", "block", false},
	{"WMTX", "Michroma-Regular", "", "beside", "ring", false},
	{"KJRV", "RussoOne-Regular", "arrow", "beside", "rect", false},
	{"WDXB", "BlackOpsOne-Regular", "starring", "below", "square", false},
	{"KPXL", "PressStart2P-Regular", "", "beside", "block", false},
	{"WZGT", "BungeeShade-Regular", "bars", "below", "disc", false},
	{"KVRN", "FasterOne-Regular", "", "beside", "bar", false},
	{"WQRP", "Wallpoet-Regular", "atom", "beside", "triangle", false},
	{"KTLX", "RubikMonoOne-Regular", "", "beside", "square", false},
	{"WGHB", "PassionOne-Black", "mountains", "below", "ring", false},
	{"KCVD", "Graduate-Regular", "", "below", "rect", false},
	{"WRNG", "Rye-Regular", "crown", "beside", "disc", false},
	{"KDMF", "SquadaOne-Regular", "tower", "beside", "block", false},
	{"WVXA", "ChangaOne-Italic", "", "beside", "rect", false},
	{"KFBZ", "Fascinate-Regular", "eye-less burst", "below", "triangle", false},
	{"WBNQ", "BebasNeue-Regular", "hexagon", "beside", "square", false},
	{"KWPD", "BubblegumSans-Regular", "crescent", "beside", "disc", false},
	{"WTJM", "Fredoka[wdth,wght]", "", "below", "ring", false},
	{"KRGL", "Righteous-Regular", "star", "below", "bar", false},
	{"WNSF", "Nosifer-Regular", "", "beside", "triangle", false},
}

// The typed channels' logos (typed.go's TypedChannelNames, in order).
var typedDesigns = []design{
	{"After Dark", "Limelight-Regular", "crescent", "beside", "ring", false},
	{"Nightcap", "Damion-Regular", "martini", "beside", "disc", true},
	{"Velvet Room", "Italiana-Regular", "diamond", "below", "rect", false},
	{"Moonlight", "Parisienne-Regular", "moonstar", "beside", "square", true},
	{"Kid Zone", "RammettoOne-Regular", "star", "beside", "block", false},
	{"Playground", "Chicle-Regular", "kite", "beside", "disc", false},
	{"Toy Box", "Sniglet-ExtraBold", "balloon", "below", "square", false},
	{"Jamboree", "Boogaloo-Regular", "sunburst", "beside", "triangle", false},
	{"Toon Time", "CherryBombOne-Regular", "bubble", "beside", "ring", false},
	{"Doodle", "PatrickHand-Regular", "pencil", "beside", "bar", true},
	{"Funnybones", "SigmarOne-Regular", "bone", "below", "disc", false},
	{"Inkwell", "SpicyRice-Regular", "inkdrop", "beside", "square", false},
	{"Laugh Track", "CarterOne", "mic", "beside", "rect", false},
	{"Chuckles", "Galindo-Regular", "smile", "beside", "disc", false},
	{"Punchline", "Bevan-Regular", "eye-less burst", "beside", "block", false},
	{"Giggles", "EmilysCandy-Regular", "heart", "below", "ring", true},
	{"Star Port", "Goldman-Bold", "starring", "beside", "square", false},
	{"Nebula", "Quantico-Bold", "planet", "below", "triangle", false},
	{"Warp Drive", "ZenDots-Regular", "rocket", "beside", "bar", false},
	{"Orbit", "Aldrich-Regular", "atom", "beside", "disc", false},
	{"Spotlight", "PlayfairDisplaySC-Black", "spotlight", "below", "ring", false},
	{"Stage Door", "Federo-Regular", "door", "beside", "rect", false},
	{"Curtain Call", "RozhaOne-Regular", "curtains", "below", "square", false},
	{"Marquee", "YesevaOne-Regular", "reel", "beside", "block", false},
	{"True Story", "Oswald[wght]", "book", "beside", "square", false},
	{"Field Trip", "PatuaOne-Regular", "mountains", "beside", "disc", false},
	{"Lookout", "FjallaOne-Regular", "eye", "beside", "bar", false},
	{"Almanac", "OldStandard-Bold", "globe", "below", "ring", false},
	{"Adrenaline", "BlackHanSans-Regular", "bolt", "beside", "triangle", false},
	{"Blast Zone", "SairaStencilOne-Regular", "flame", "beside", "block", false},
	{"Rapid Fire", "Iceberg-Regular", "chevrons", "beside", "bar", false},
	{"Stunt Show", "SansitaOne-Regular", "arrow", "below", "rect", false},
	{"Graveyard Shift", "Butcherman-Regular", "tombstone", "beside", "square", false},
	{"Creature Feature", "Eater-Regular", "claw", "below", "ring", false},
	{"Spook House", "Frijole-Regular", "ghost", "beside", "disc", false},
	{"Haunt", "MetalMania-Regular", "bat", "below", "triangle", false},
	// the further names (2026-12-01)
	{"Rendezvous", "MarcellusSC-Regular", "champagne", "below", "rect", false},
	{"Secrets", "PoiretOne-Regular", "keyhole", "below", "disc", false},
	{"Hot Nights", "Yellowtail-Regular", "candle", "beside", "ring", true},
	{"Silk", "Tangerine-Bold", "ribbon", "beside", "square", true},
	{"Dreams", "GreatVibes-Regular", "cloudmoon", "below", "ring", true},
	{"Soft Touch", "Satisfy-Regular", "feather", "beside", "disc", true},
	{"Masquerade", "CinzelDecorative-Bold", "mask", "below", "rect", false},
	{"Sandbox", "LuckiestGuy-Regular", "bucket", "beside", "square", false},
	{"Lollipop", "Chewy-Regular", "lollipop", "beside", "disc", true},
	{"Treehouse", "FingerPaint-Regular", "tree", "below", "triangle", false},
	{"Sunny Side", "Coiny-Regular", "sun", "beside", "ring", false},
	{"Squiggle", "GochiHand-Regular", "squiggle", "beside", "rect", true},
	{"Paintbox", "Knewave-Regular", "brush", "beside", "block", false},
	{"Wiggle Room", "Shojumaru-Regular", "spring", "below", "square", false},
	{"Anvil Drop", "Ranchers-Regular", "anvil", "beside", "disc", false},
	{"Knee Slapper", "Kavoon-Regular", "jester", "beside", "ring", false},
	{"Gag Reel", "LondrinaSolid-Black", "pie", "beside", "rect", false},
	{"Wisecrack", "Lemon-Regular", "zigzag", "below", "bar", false},
	{"Belly Laugh", "Modak-Regular", "laughface", "below", "disc", false},
	{"Quasar", "Oxanium[wght]", "quasar", "beside", "ring", false},
	{"Hyperspace", "BakbakOne-Regular", "streaks", "below", "bar", false},
	{"Starfield", "Syncopate-Bold", "stars3", "below", "rect", false},
	{"Cosmos", "Electrolize-Regular", "galaxy", "beside", "disc", false},
	{"Encore", "Prata-Regular", "rose", "beside", "ring", false},
	{"Footlights", "Forum-Regular", "lamps", "below", "rect", false},
	{"Center Stage", "DMSerifDisplay-Regular", "masks", "below", "square", false},
	{"Premiere", "Bellefair-Regular", "ticket", "beside", "block", false},
	{"Dispatch", "SpecialElite-Regular", "envelope", "beside", "rect", false},
	{"Odyssey", "Philosopher-Bold", "compass", "beside", "disc", false},
	{"Close Up", "Alata-Regular", "magnifier", "beside", "square", false},
	{"Chronicle", "UnifrakturMaguntia-Book", "newspaper", "below", "ring", true},
	{"Full Throttle", "SairaCondensed-ExtraBold", "gauge", "beside", "bar", false},
	{"Showdown", "Smokum-Regular", "target", "below", "disc", false},
	{"Ricochet", "TurretRoad-ExtraBold", "ricochet", "beside", "triangle", false},
	{"High Octane", "Sarpanch-Black", "fuelcan", "below", "rect", false},
	{"Nightmare", "Griffy-Regular", "spider", "below", "ring", false},
	{"Shriek", "JollyLodger-Regular", "skull", "below", "disc", false},
	{"Crypt", "NewRocker-Regular", "coffin", "beside", "square", false},
	{"Witching Hour", "PirataOne-Regular", "clock", "beside", "rect", false},
}

// The channels of their own (not a library's titles): the Guide's listings, the weather and music.
var channelDesigns = []design{
	{"Guide", "Kanit-BlackItalic", "tv", "beside", "rect", false},
	{"Weather", "DaysOne-Regular", "cloudsun", "beside", "disc", false},
	{"Music", "SedgwickAveDisplay-Regular", "notes", "beside", "square", false},
}

// Design draws the logos' artwork with the fonts in fontDir (their .ttf files, by the names above): every
// logo, or with skip those it doesn't skip (by artwork ID).
func Design(fontDir string, skip func(id string) bool) ([]Artwork, error) {
	fonts := map[string]*sfnt.Font{}
	load := func(name string) (*sfnt.Font, error) {
		if f := fonts[name]; f != nil {
			return f, nil
		}
		b, err := os.ReadFile(filepath.Join(fontDir, name+".ttf"))
		if err != nil {
			return nil, err
		}
		f, err := sfnt.Parse(b)
		if err != nil {
			return nil, fmt.Errorf("%s: %w", name, err)
		}
		fonts[name] = f
		return f, nil
	}
	var out []Artwork
	for i, ds := range [][]design{genreDesigns, stationDesigns, channelDesigns, typedDesigns} {
		for _, d := range ds {
			id := "genre-" + slug(d.name)
			switch i {
			case 1:
				id = "station-" + strings.ToLower(d.name)
			case 2:
				id = "channel-" + slug(d.name)
			case 3:
				id = "typed-" + slug(d.name)
			}
			if skip != nil && skip(id) {
				continue
			}
			f, err := load(d.font)
			if err != nil {
				return nil, err
			}
			p, bug := d.draw(f)
			out = append(out, Artwork{ID: id, Name: d.name, Font: d.font, Bug: bug, Shapes: []artShape{{D: pathData(p)}}})
		}
	}
	return out, nil
}

func slug(s string) string {
	return strings.Map(func(r rune) rune {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			return unicode.ToLower(r)
		}
		return '-'
	}, s)
}

// holderWidth is how wide a holder of height h is.
func holderWidth(kind string, h float64) float64 {
	switch kind {
	case "rect", "bar":
		return h * 1.45
	case "triangle":
		return h * 1.15
	}
	return h
}

const logoMargin = 24.0

// draw lays the logo out on the canvas: one path in the logo's color, and where the number goes.
func (d design) draw(f *sfnt.Font) (path, Bug) {
	name := d.name
	if !d.keepCase {
		name = strings.ToUpper(name)
	}
	st := textStyle{font: f, sx: 1}
	if d.layout == "below" {
		return d.drawBelow(name, st)
	}
	return d.drawBeside(name, st)
}

// drawBelow: the mark over the name; with a symbol, the number's holder follows the name.
func (d design) drawBelow(name string, st textStyle) (path, Bug) {
	var p path
	f := st.font
	baseline := LogoHeight - logoMargin - 10.0
	if d.symbol == "" {
		// the holder is the mark, the name under it alone
		s := st.fit(name, LogoWidth-2*logoMargin, 170/capHeight(f))
		p.add(s.text(name, (LogoWidth-s.width(name))/2, baseline))
		hh := baseline - s.cap() - 40 - logoMargin
		hw := holderWidth(d.holder, hh)
		return p, Bug{Kind: d.holder, X: (LogoWidth - hw) / 2, Y: logoMargin, W: hw, H: hh}
	}
	holderH := 140.0
	holderW := holderWidth(d.holder, holderH)
	s := st.fit(name, LogoWidth-2*logoMargin-holderW-30, 170/capHeight(f))
	holderH = math.Min(holderH, s.cap()*1.3)
	if d.holder == "triangle" {
		holderH *= 1.4
	}
	holderW = holderWidth(d.holder, holderH)
	w := s.width(name)
	x := (LogoWidth - (w + 30 + holderW)) / 2
	p.add(s.text(name, x, baseline))
	markSize := baseline - s.cap() - 40 - logoMargin
	markW := markSize * 1.8 // room for a wide symbol (a bat, a planet's ring)
	p.add(symbolIn(d.symbol, (LogoWidth-markW)/2, logoMargin, markW, markSize))
	mid := baseline - s.cap()/2
	return p, Bug{Kind: d.holder, X: x + w + 30, Y: mid - holderH/2, W: holderW, H: holderH}
}

// drawBeside: the mark left (the symbol, or the number's holder), the name right; with a symbol,
// the holder follows the name's last line.
func (d design) drawBeside(name string, st textStyle) (path, Bug) {
	var p path
	f := st.font
	markH := LogoHeight - 2*logoMargin - 100
	markY := (LogoHeight - markH) / 2
	textX := logoMargin
	if d.symbol == "" {
		hw := holderWidth(d.holder, markH)
		textX += hw + 40
		s := st.fit(name, LogoWidth-logoMargin-textX, markH*0.8/capHeight(f))
		p.add(s.text(name, textX, LogoHeight/2+s.cap()/2))
		return p, Bug{Kind: d.holder, X: logoMargin, Y: markY, W: hw, H: markH}
	}
	p.add(symbol(d.symbol, logoMargin, markY, markH))
	textX += markH + 40
	holderH := 120.0
	room := LogoWidth - logoMargin - textX - holderWidth(d.holder, holderH) - 26
	ls := lines(name)
	gap := 30.0
	// one size for the lines (the smallest that fits), so they read as one name
	s := st
	s.size = math.Inf(1)
	for _, line := range ls {
		max := (LogoHeight - 2*logoMargin - gap*float64(len(ls)-1)) / float64(len(ls)) * 0.8 / capHeight(f)
		if fit := st.fit(line, room, max); fit.size < s.size {
			s = fit
		}
	}
	total := s.cap()*float64(len(ls)) + gap*float64(len(ls)-1)
	y := (LogoHeight-total)/2 + s.cap()
	end := 0.0
	for i, line := range ls {
		p.add(s.text(line, textX, y))
		end = textX + s.width(line)
		if i < len(ls)-1 {
			y += s.cap() + gap
		}
	}
	holderH = math.Min(holderH, s.cap()*1.3)
	if d.holder == "triangle" {
		holderH *= 1.4 // its number sits low in it, smaller
	}
	return p, Bug{Kind: d.holder, X: end + 26, Y: y - s.cap()/2 - holderH/2, W: holderWidth(d.holder, holderH), H: holderH}
}

// lines splits a name into one or two lines, the halves as even as can be.
func lines(name string) []string {
	ws := strings.Fields(name)
	if len(ws) < 2 || len([]rune(name)) <= 8 {
		return []string{name}
	}
	best, bestDiff := 1, math.MaxInt
	for i := 1; i < len(ws); i++ {
		d := len(strings.Join(ws[:i], " ")) - len(strings.Join(ws[i:], " "))
		if d < 0 {
			d = -d
		}
		if d < bestDiff {
			best, bestDiff = i, d
		}
	}
	return []string{strings.Join(ws[:best], " "), strings.Join(ws[best:], " ")}
}
