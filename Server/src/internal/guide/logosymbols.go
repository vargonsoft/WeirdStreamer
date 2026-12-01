package guide

import (
	"math"
	"slices"
	"strconv"
)

// Symbols for the logos: plain one-color marks like a station's (a star, a bolt, a ringed planet…),
// each drawn in a unit square (y down) and then placed. Holes are shapes running the other way
// (counterclockwise), as glyphs' outlines do, so a digit added to a solid shape cuts it out.

// arcPoints are n+1 points on a circle from angle a0 to a1 (radians, clockwise on screen).
func arcPoints(c pt, r, a0, a1 float64, n int) []pt {
	out := make([]pt, 0, n+1)
	for i := 0; i <= n; i++ {
		a := a0 + (a1-a0)*float64(i)/float64(n)
		out = append(out, pt{c.x + r*math.Cos(a), c.y + r*math.Sin(a)})
	}
	return out
}

// reversed is a polygon's points the other way round (a hole).
func reversed(ps []pt) []pt {
	out := slices.Clone(ps)
	slices.Reverse(out)
	return out
}

// sector is the band between radii r0 and r1 from angle a0 to a1 (a whole ring when they're a
// full turn apart).
func sector(c pt, r0, r1, a0, a1 float64) path {
	outer := arcPoints(c, r1, a0, a1, 48)
	inner := reversed(arcPoints(c, r0, a0, a1, 48))
	return polygon(append(outer, inner...)...)
}

func ring(c pt, r0, r1 float64) path { return sector(c, r0, r1, 0, 2*math.Pi) }

// ellipse is an ellipse rotated by a, clockwise (counterclockwise with hole).
func ellipse(c pt, rx, ry, a float64, hole bool) path {
	var ps []pt
	for i := range 64 {
		t := 2 * math.Pi * float64(i) / 64
		x, y := rx*math.Cos(t), ry*math.Sin(t)
		ps = append(ps, pt{c.x + x*math.Cos(a) - y*math.Sin(a), c.y + x*math.Sin(a) + y*math.Cos(a)})
	}
	if hole {
		ps = reversed(ps)
	}
	return polygon(ps...)
}

// ellipseRing is the band between two ellipses.
func ellipseRing(c pt, rx, ry, w, a float64) path {
	p := ellipse(c, rx, ry, a, false)
	p.add(ellipse(c, rx-w, ry-w, a, true))
	return p
}

func circleHole(c pt, r float64) path {
	return polygon(reversed(arcPoints(c, r, 0, 2*math.Pi, 64)[:64])...)
}

// starPoints are a star's n points between radii ro and ri, the first straight up.
func starPoints(c pt, ro, ri float64, n int) []pt {
	var ps []pt
	for i := range 2 * n {
		r := ro
		if i%2 == 1 {
			r = ri
		}
		a := -math.Pi/2 + math.Pi*float64(i)/float64(n)
		ps = append(ps, pt{c.x + r*math.Cos(a), c.y + r*math.Sin(a)})
	}
	return ps
}

// symbols draw in the unit square.
var symbols = map[string]func() path{
	"star": func() path { return polygon(starPoints(pt{.5, .53}, .5, .2, 5)...) },
	"starring": func() path {
		p := ring(pt{.5, .5}, .42, .5)
		p.add(polygon(starPoints(pt{.5, .53}, .34, .14, 5)...))
		return p
	},
	"bolt": func() path {
		return polygon(pt{.62, 0}, pt{.16, .58}, pt{.45, .58}, pt{.34, 1}, pt{.84, .38}, pt{.55, .38}, pt{.72, 0})
	},
	"planet": func() path {
		p := circle(pt{.5, .5}, .27)
		p.add(ellipseRing(pt{.5, .5}, .5, .17, .07, -0.35))
		return p
	},
	"sunburst": func() path {
		p := circle(pt{.5, .5}, .22)
		for i := range 12 {
			a := 2 * math.Pi * float64(i) / 12
			w := 0.09
			p.add(polygon(pt{.5 + .29*math.Cos(a-w), .5 + .29*math.Sin(a-w)}, pt{.5 + .5*math.Cos(a), .5 + .5*math.Sin(a)},
				pt{.5 + .29*math.Cos(a+w), .5 + .29*math.Sin(a+w)}))
		}
		return p
	},
	"globe": func() path {
		p := ring(pt{.5, .5}, .43, .5)
		p.add(ellipseRing(pt{.5, .5}, .2, .46, .06, 0))
		p.add(rect(.05, .46, .9, .08, 0))
		p.add(rect(.13, .25, .74, .06, 0))
		p.add(rect(.13, .69, .74, .06, 0))
		return p
	},
	"tower": func() path {
		p := polygon(pt{.5, .3}, pt{.62, 1}, pt{.38, 1})
		p.add(polygon(reversed([]pt{{.5, .52}, {.56, .88}, {.44, .88}})...))
		for _, r := range [][2]float64{{.12, .18}, {.26, .32}, {.40, .46}} {
			p.add(sector(pt{.5, .3}, r[0], r[1], -math.Pi*0.85, -math.Pi*0.15))
		}
		return p
	},
	"chevrons": func() path {
		var p path
		for i := range 3 {
			y := .08 + float64(i)*.3
			p.add(polygon(pt{.5, y}, pt{1, y + .28}, pt{1, y + .44}, pt{.5, y + .16}, pt{0, y + .44}, pt{0, y + .28}))
		}
		return p
	},
	"diamond": func() path {
		p := polygon(pt{.5, 0}, pt{1, .5}, pt{.5, 1}, pt{0, .5})
		p.add(polygon(reversed([]pt{{.5, .14}, {.86, .5}, {.5, .86}, {.14, .5}})...))
		p.add(polygon(pt{.5, .3}, pt{.7, .5}, pt{.5, .7}, pt{.3, .5}))
		return p
	},
	"waves": func() path {
		var p path
		for i := range 3 {
			y0 := .2 + float64(i)*.25
			var top, bottom []pt
			for k := 0; k <= 32; k++ {
				x := float64(k) / 32
				y := y0 + .07*math.Sin(x*2*math.Pi*1.5)
				top = append(top, pt{x, y})
				bottom = append(bottom, pt{x, y + .12})
			}
			p.add(polygon(append(top, reversed(bottom)...)...))
		}
		return p
	},
	"mountains": func() path {
		p := polygon(pt{0, 1}, pt{.36, .25}, pt{.56, .62}, pt{.72, .42}, pt{1, 1})
		p.add(polygon(reversed([]pt{{.36, .25}, {.47, .48}, {.4, .43}, {.36, .5}, {.31, .42}, {.25, .48}})...))
		return p
	},
	"bars": func() path {
		var p path
		for i, h := range []float64{.4, .7, 1, .7, .4} {
			p.add(rect(float64(i)*.21, 1-h, .16, h, .03))
		}
		return p
	},
	"hexagon": func() path {
		var outer, inner []pt
		for i := range 6 {
			a := math.Pi/6 + math.Pi*float64(i)/3
			outer = append(outer, pt{.5 + .5*math.Cos(a), .5 + .5*math.Sin(a)})
			inner = append(inner, pt{.5 + .38*math.Cos(a), .5 + .38*math.Sin(a)})
		}
		p := polygon(outer...)
		p.add(polygon(reversed(inner)...))
		p.add(circle(pt{.5, .5}, .16))
		return p
	},
	"crescent": func() path {
		outer := arcPoints(pt{.5, .5}, .5, math.Pi*0.3, math.Pi*1.7, 48)
		inner := reversed(arcPoints(pt{.68, .42}, .4, math.Pi*0.55, math.Pi*1.45, 48))
		return polygon(append(outer, inner...)...)
	},
	"sunset": func() path {
		var p path
		c, r := pt{.5, .62}, .5
		for i, b := range [][2]float64{{.12, .5}, {.55, .66}, {.71, .8}, {.85, .92}} {
			_ = i
			var left, right []pt
			for k := 0; k <= 16; k++ {
				y := b[0] + (b[1]-b[0])*float64(k)/16
				dy := y - c.y
				if math.Abs(dy) >= r {
					continue
				}
				dx := math.Sqrt(r*r - dy*dy)
				left = append(left, pt{c.x - dx, y})
				right = append(right, pt{c.x + dx, y})
			}
			if len(left) > 1 {
				p.add(polygon(append(right, reversed(left)...)...))
			}
		}
		return p
	},
	"crown": func() path {
		return polygon(pt{0, .2}, pt{.25, .55}, pt{.5, .1}, pt{.75, .55}, pt{1, .2}, pt{.88, .85}, pt{.12, .85})
	},
	"heart": func() path {
		p := circle(pt{.29, .33}, .26)
		p.add(circle(pt{.71, .33}, .26))
		p.add(polygon(pt{.05, .45}, pt{.95, .45}, pt{.5, .95}))
		return p
	},
	"bubble": func() path {
		p := rect(0, .05, 1, .7, .2)
		p.add(polygon(pt{.2, .7}, pt{.42, .7}, pt{.12, .98}))
		p.add(circleHole(pt{.28, .4}, .07))
		p.add(circleHole(pt{.5, .4}, .07))
		p.add(circleHole(pt{.72, .4}, .07))
		return p
	},
	"reel": func() path {
		p := circle(pt{.5, .5}, .5)
		for i := range 5 {
			a := -math.Pi/2 + 2*math.Pi*float64(i)/5
			p.add(circleHole(pt{.5 + .27*math.Cos(a), .5 + .27*math.Sin(a)}, .12))
		}
		p.add(circleHole(pt{.5, .5}, .05))
		return p
	},
	"clapper": func() path {
		p := rect(0, .42, 1, .55, .04)
		p.add(polygon(reversed([]pt{{.08, .5}, {.92, .5}, {.92, .56}, {.08, .56}})...))
		// the clapper, open, its stripes cut out
		arm := []pt{{0, .3}, {.95, .05}, {.99, .2}, {.04, .45}}
		p.add(polygon(arm...))
		for i := range 3 {
			x := .18 + float64(i)*.28
			p.add(polygon(reversed([]pt{{x, .27 - x*.26}, {x + .12, .24 - (x+.12)*.26}, {x + .08, .39 - (x+.08)*.26}, {x - .04, .42 - (x-.04)*.26}})...))
		}
		return p
	},
	"curtains": func() path {
		// two drapes swagged back under a scalloped valance
		var p path
		var valance []pt
		valance = append(valance, pt{0, 0}, pt{1, 0})
		for k := 0; k <= 40; k++ {
			x := 1 - float64(k)/40
			valance = append(valance, pt{x, .14 + .04*math.Abs(math.Sin(x*math.Pi*4))})
		}
		p.add(polygon(valance...))
		drape := func(flip bool) path {
			var ps []pt
			fx := func(x float64) float64 {
				if flip {
					return 1 - x
				}
				return x
			}
			ps = append(ps, pt{fx(0), .14}, pt{fx(.47), .14})
			for k := 1; k <= 16; k++ { // down and in to the tie-back
				t := float64(k) / 16
				ps = append(ps, pt{fx(.47 - .29*math.Sin(t*math.Pi/2)), .14 + .5*t})
			}
			for k := 1; k <= 8; k++ { // then out to the floor
				t := float64(k) / 8
				ps = append(ps, pt{fx(.18 + .1*t), .64 + .36*t})
			}
			ps = append(ps, pt{fx(0), 1})
			if flip {
				ps = reversed(ps)
			}
			return polygon(ps...)
		}
		p.add(drape(false))
		p.add(drape(true))
		return p
	},
	"rocket": func() path {
		p := polygon(pt{.5, 0}, pt{.66, .2}, pt{.66, .7}, pt{.34, .7}, pt{.34, .2})
		p.add(circleHole(pt{.5, .3}, .07))
		p.add(polygon(pt{.34, .45}, pt{.18, .8}, pt{.34, .7}))
		p.add(polygon(pt{.66, .45}, pt{.66, .7}, pt{.82, .8}))
		p.add(polygon(pt{.4, .74}, pt{.6, .74}, pt{.5, 1}))
		return p
	},
	"bat": func() path {
		return polygon(pt{.5, .3}, pt{.56, .2}, pt{.6, .32}, pt{.75, .18}, pt{1, .25}, pt{.92, .45}, pt{.82, .42}, pt{.76, .58},
			pt{.64, .5}, pt{.5, .72}, pt{.36, .5}, pt{.24, .58}, pt{.18, .42}, pt{.08, .45}, pt{0, .25}, pt{.25, .18},
			pt{.4, .32}, pt{.44, .2})
	},
	"house": func() path {
		p := polygon(pt{.5, .05}, pt{1, .5}, pt{.86, .5}, pt{.86, 1}, pt{.14, 1}, pt{.14, .5}, pt{0, .5})
		p.add(polygon(reversed([]pt{{.42, .66}, {.58, .66}, {.58, 1.01}, {.42, 1.01}})...))
		return p
	},
	"smile": func() path {
		p := ring(pt{.5, .5}, .43, .5)
		p.add(ellipse(pt{.36, .38}, .06, .09, 0, false))
		p.add(ellipse(pt{.64, .38}, .06, .09, 0, false))
		p.add(sector(pt{.5, .5}, .22, .3, math.Pi*0.15, math.Pi*0.85))
		return p
	},
	"arrow": func() path {
		return polygon(pt{0, .35}, pt{.55, .35}, pt{.55, .1}, pt{1, .5}, pt{.55, .9}, pt{.55, .65}, pt{0, .65})
	},
	"atom": func() path {
		p := circle(pt{.5, .5}, .1)
		for i := range 3 {
			p.add(ellipseRing(pt{.5, .5}, .5, .18, .05, math.Pi*float64(i)/3))
		}
		return p
	},
	"tv": func() path { // a set with rabbit ears, the listings on its screen
		p := polygon(pt{.25, 0}, pt{.31, 0}, pt{.5, .24}, pt{.69, 0}, pt{.75, 0}, pt{.53, .3}, pt{.47, .3})
		p.add(rect(0, .28, 1, .66, .08))
		p.add(polygon(reversed(rectPoints(.07, .36, .68, .5))...))
		for i := range 3 {
			p.add(rect(.13, .43+float64(i)*.14, .56-float64(i%2)*.16, .08, 0))
		}
		p.add(circleHole(pt{.875, .5}, .045))
		p.add(circleHole(pt{.875, .7}, .045))
		p.add(rect(.12, .94, .14, .06, 0))
		p.add(rect(.74, .94, .14, .06, 0))
		return p
	},
	"cloudsun": func() path { // the sun behind a cloud, its rays on the side the cloud leaves open
		p := circle(pt{.36, .38}, .2)
		for _, deg := range []float64{135, 180, 225, 270, 315} {
			a := deg * math.Pi / 180
			w := 0.15
			p.add(polygon(pt{.36 + .25*math.Cos(a-w), .38 + .25*math.Sin(a-w)}, pt{.36 + .36*math.Cos(a), .38 + .36*math.Sin(a)},
				pt{.36 + .25*math.Cos(a+w), .38 + .25*math.Sin(a+w)}))
		}
		p.add(circle(pt{.41, .7}, .18))
		p.add(circle(pt{.64, .55}, .24))
		p.add(circle(pt{.86, .72}, .14))
		p.add(rect(.25, .68, .75, .22, .11))
		return p
	},
	"notes": func() path { // two beamed eighth notes
		p := ellipse(pt{.25, .8}, .15, .1, -0.35, false)
		p.add(ellipse(pt{.76, .68}, .15, .1, -0.35, false))
		p.add(rect(.33, .2, .07, .6, 0))
		p.add(rect(.84, .08, .07, .6, 0))
		p.add(polygon(pt{.33, .16}, pt{.91, .04}, pt{.91, .18}, pt{.33, .3}))
		return p
	},
	// The typed channels' symbols (logodesign.go's typedDesigns)
	"martini": func() path { // a cocktail glass, an olive cut out of it
		p := polygon(pt{.08, .06}, pt{.92, .06}, pt{.53, .5}, pt{.53, .86}, pt{.74, .9}, pt{.74, .97}, pt{.26, .97}, pt{.26, .9},
			pt{.47, .86}, pt{.47, .5})
		p.add(circleHole(pt{.4, .2}, .07))
		return p
	},
	"moonstar": func() path { // a crescent and a star beside it
		outer := arcPoints(pt{.42, .56}, .42, math.Pi*0.3, math.Pi*1.7, 48)
		inner := reversed(arcPoints(pt{.58, .49}, .34, math.Pi*0.55, math.Pi*1.45, 48))
		p := polygon(append(outer, inner...)...)
		p.add(polygon(starPoints(pt{.82, .2}, .17, .07, 5)...))
		return p
	},
	"kite": func() path { // a diamond kite, its tail of bows
		p := polygon(pt{.5, 0}, pt{.86, .34}, pt{.5, .76}, pt{.14, .34})
		p.add(polygon(pt{.49, .75}, pt{.52, .75}, pt{.6, 1}, pt{.57, 1}))
		p.add(polygon(pt{.44, .82}, pt{.62, .9}, pt{.62, .8}, pt{.44, .92}))
		return p
	},
	"balloon": func() path { // a balloon on its string, a shine cut out
		p := ellipse(pt{.5, .37}, .3, .36, 0, false)
		p.add(polygon(pt{.44, .78}, pt{.56, .78}, pt{.5, .7}))
		p.add(polygon(pt{.49, .78}, pt{.51, .78}, pt{.58, 1}, pt{.56, 1}))
		p.add(ellipse(pt{.39, .25}, .05, .1, .5, true))
		return p
	},
	"pencil": func() path { // a pencil on a slant, its ferrule a cut line
		d, n, w := pt{.7071, -.7071}, pt{.7071, .7071}, .11
		at := func(o pt, dd, nn float64) pt { return pt{o.x + d.x*dd + n.x*nn, o.y + d.y*dd + n.y*nn} }
		a, b := pt{.1, .9}, pt{.72, .28}
		p := polygon(at(a, 0, -w), at(b, 0, -w), pt{.94, .06}, at(b, 0, w), at(a, 0, w))
		c := at(a, .14, 0)
		p.add(polygon(reversed([]pt{at(c, 0, -w*.8), at(c, .045, -w*.8), at(c, .045, w*.8), at(c, 0, w*.8)})...))
		return p
	},
	"bone": func() path {
		p := rect(.16, .41, .68, .18, 0)
		for _, c := range []pt{{.17, .37}, {.17, .63}, {.83, .37}, {.83, .63}} {
			p.add(circle(c, .14))
		}
		return p
	},
	"inkdrop": func() path { // a drop, a shine cut out
		p := circle(pt{.5, .66}, .32)
		p.add(polygon(pt{.5, 0}, pt{.79, .52}, pt{.21, .52}))
		p.add(ellipse(pt{.39, .68}, .05, .11, .3, true))
		return p
	},
	"mic": func() path { // a stand microphone, its grille cut in lines
		p := rect(.33, 0, .34, .56, .17)
		for _, y := range []float64{.14, .24, .34} {
			p.add(polygon(reversed(rectPoints(.38, y, .24, .035))...))
		}
		p.add(sector(pt{.5, .36}, .23, .29, 0, math.Pi))
		p.add(rect(.47, .64, .06, .26, 0))
		p.add(rect(.28, .9, .44, .08, .03))
		return p
	},
	"spotlight": func() path { // a lamp, its beam and the pool of light on the floor
		p := rect(.36, 0, .28, .17, .04)
		p.add(polygon(pt{.42, .17}, pt{.58, .17}, pt{.93, .8}, pt{.07, .8}))
		p.add(polygon(reversed([]pt{{.47, .27}, {.53, .27}, {.8, .74}, {.2, .74}})...))
		p.add(ellipse(pt{.5, .87}, .46, .12, 0, false))
		return p
	},
	"door": func() path { // a stage door, a star cut out of it and its knob
		p := rect(.2, 0, .6, 1, .03)
		p.add(polygon(reversed(starPoints(pt{.5, .33}, .18, .075, 5))...))
		p.add(circleHole(pt{.69, .6}, .045))
		return p
	},
	"book": func() path { // an open book
		p := polygon(pt{0, .14}, pt{.47, .22}, pt{.47, .96}, pt{0, .86})
		p.add(polygon(pt{.53, .22}, pt{1, .14}, pt{1, .86}, pt{.53, .96}))
		return p
	},
	"eye": func() path { // an almond eye, its iris and pupil
		var top, bottom []pt
		for k := 0; k <= 32; k++ {
			t := float64(k) / 32
			top = append(top, pt{t, .5 - .36*math.Sin(math.Pi*t)})
			bottom = append(bottom, pt{1 - t, .5 + .36*math.Sin(math.Pi*(1-t))})
		}
		p := polygon(append(top, bottom[1:len(bottom)-1]...)...)
		p.add(circleHole(pt{.5, .5}, .22))
		p.add(circle(pt{.5, .5}, .11))
		return p
	},
	"tombstone": func() path { // a rounded stone on the ground, a cross cut out
		p := circle(pt{.5, .42}, .32)
		p.add(rect(.18, .42, .64, .48, 0))
		p.add(polygon(reversed([]pt{{.46, .26}, {.54, .26}, {.54, .38}, {.64, .38}, {.64, .46}, {.54, .46}, {.54, .68},
			{.46, .68}, {.46, .46}, {.36, .46}, {.36, .38}, {.46, .38}})...))
		p.add(rect(0, .9, 1, .1, 0))
		return p
	},
	"ghost": func() path { // a sheet ghost, its eyes cut out
		ps := arcPoints(pt{.5, .4}, .34, math.Pi, 2*math.Pi, 32)
		ps = append(ps, pt{.84, 1}, pt{.73, .88}, pt{.61, 1}, pt{.5, .88}, pt{.39, 1}, pt{.27, .88}, pt{.16, 1})
		p := polygon(ps...)
		p.add(ellipse(pt{.39, .4}, .06, .09, 0, true))
		p.add(ellipse(pt{.61, .4}, .06, .09, 0, true))
		return p
	},
	"flame": func() path { // a flame, a smaller one cut out of it
		p := polygon(pt{.5, 0}, pt{.64, .2}, pt{.82, .4}, pt{.86, .66}, pt{.73, .9}, pt{.5, 1}, pt{.27, .9}, pt{.14, .66},
			pt{.2, .42}, pt{.32, .52}, pt{.34, .28})
		p.add(polygon(reversed([]pt{{.5, .44}, {.62, .64}, {.58, .86}, {.42, .86}, {.38, .64}})...))
		return p
	},
	"claw": func() path { // three claw marks
		var p path
		for i := range 3 {
			x := .08 + .28*float64(i)
			p.add(polygon(pt{x, .04}, pt{x + .13, 0}, pt{x + .34, .94}, pt{x + .27, 1}))
		}
		return p
	},
	"eye-less burst": func() path { // an eight-point burst, a hole in the middle
		p := polygon(starPoints(pt{.5, .5}, .5, .32, 8)...)
		p.add(circleHole(pt{.5, .5}, .18))
		return p
	},
	// The typed channels' further names' symbols
	"champagne": func() path { // two flutes clinking, a sparkle where they meet
		var p path
		for _, side := range []float64{-1, 1} {
			c := pt{.5 + side*.2, .98}
			p.add(turned(c, side*.22, polygon(pt{c.x - .09, c.y - .9}, pt{c.x + .09, c.y - .9}, pt{c.x + .06, c.y - .45},
				pt{c.x + .015, c.y - .4}, pt{c.x + .015, c.y - .06}, pt{c.x + .08, c.y - .03}, pt{c.x + .08, c.y},
				pt{c.x - .08, c.y}, pt{c.x - .08, c.y - .03}, pt{c.x - .015, c.y - .06}, pt{c.x - .015, c.y - .4},
				pt{c.x - .06, c.y - .45})))
		}
		p.add(polygon(starPoints(pt{.5, .1}, .1, .035, 4)...))
		return p
	},
	"keyhole": func() path { // a round plate, a keyhole cut out
		p := circle(pt{.5, .5}, .48)
		ps := arcPoints(pt{.5, .4}, .13, 2.1, 2*math.Pi+1.04, 40)
		ps = append(ps, pt{.6, .78}, pt{.4, .78})
		p.add(polygon(reversed(ps)...))
		return p
	},
	"candle": func() path { // a candle, its flame and a drip
		p := rect(.34, .42, .32, .56, .02)
		p.add(polygon(pt{.5, 0}, pt{.6, .2}, pt{.6, .28}, pt{.5, .36}, pt{.4, .28}, pt{.4, .2}))
		p.add(rect(.6, .42, .07, .2, .035))
		return p
	},
	"ribbon": func() path { // a band of silk in an S
		var top, bottom []pt
		for k := 0; k <= 48; k++ {
			t := float64(k) / 48
			x, y := .04+.92*t, .5-.3*math.Sin(2*math.Pi*t)
			w := .03 + .1*math.Sin(math.Pi*t)
			top = append(top, pt{x, y - w})
			bottom = append(bottom, pt{x, y + w})
		}
		return polygon(append(top, reversed(bottom)...)...)
	},
	"cloudmoon": func() path { // a crescent moon over a cloud
		p := circle(pt{.3, .72}, .16)
		p.add(circle(pt{.52, .63}, .21))
		p.add(circle(pt{.74, .73}, .15))
		p.add(rect(.14, .72, .75, .17, .08))
		outer := arcPoints(pt{.36, .3}, .27, math.Pi*0.3, math.Pi*1.7, 48)
		inner := reversed(arcPoints(pt{.47, .24}, .22, math.Pi*0.55, math.Pi*1.45, 48))
		p.add(polygon(append(outer, inner...)...))
		return p
	},
	"feather": func() path { // a feather on a slant, its shaft cut out, the quill below
		p := ellipse(pt{.57, .43}, .44, .15, -math.Pi/4, false)
		p.add(turned(pt{.57, .43}, -math.Pi/4, polygon(reversed(rectPoints(.2, .42, .72, .02))...)))
		p.add(stroke(pt{.08, .92}, pt{.3, .7}, .035))
		return p
	},
	"mask": func() path { // a masquerade mask on its stick, its eyes cut out
		p := ellipse(pt{.3, .42}, .27, .19, .18, false)
		p.add(ellipse(pt{.7, .42}, .27, .19, -.18, false))
		p.add(ellipse(pt{.29, .4}, .1, .055, .3, true))
		p.add(ellipse(pt{.71, .4}, .1, .055, -.3, true))
		p.add(stroke(pt{.8, .55}, pt{.92, 1}, .045))
		return p
	},
	"bucket": func() path { // a sand pail and its handle
		p := polygon(pt{.16, .38}, pt{.84, .38}, pt{.74, .98}, pt{.26, .98})
		p.add(polygon(reversed(rectPoints(.21, .5, .58, .06))...))
		p.add(sector(pt{.5, .38}, .27, .33, math.Pi, 2*math.Pi))
		return p
	},
	"lollipop": func() path { // a swirled lollipop on its stick
		p := circle(pt{.5, .36}, .34)
		p.add(circleHole(pt{.5, .36}, .24))
		p.add(circle(pt{.5, .36}, .16))
		p.add(circleHole(pt{.5, .36}, .07))
		p.add(rect(.465, .7, .07, .3, .02))
		return p
	},
	"tree": func() path { // a tree with a little house in its branches
		p := circle(pt{.5, .3}, .3)
		p.add(circle(pt{.24, .48}, .18))
		p.add(circle(pt{.76, .48}, .18))
		p.add(polygon(reversed([]pt{{.43, .5}, {.43, .38}, {.5, .3}, {.57, .38}, {.57, .5}})...))
		p.add(rect(.44, .6, .12, .4, 0))
		return p
	},
	"sun": func() path { // a sun, its rays around it
		p := circle(pt{.5, .5}, .24)
		for i := range 10 {
			a := 2 * math.Pi * float64(i) / 10
			c, s := math.Cos(a), math.Sin(a)
			p.add(stroke(pt{.5 + .32*c, .5 + .32*s}, pt{.5 + .48*c, .5 + .48*s}, .06))
		}
		return p
	},
	"squiggle": func() path { // a doodled line of loops
		var ps []pt
		for k := 0; k <= 160; k++ {
			t := float64(k) / 160
			ps = append(ps, pt{.12 + .76*t - .1*math.Sin(6*math.Pi*t), .5 - .22*math.Cos(6*math.Pi*t)*(1-.3*t)})
		}
		var p path
		for k := 1; k < len(ps); k++ {
			p.add(stroke(ps[k-1], ps[k], .08))
			p.add(circle(ps[k], .04))
		}
		return p
	},
	"brush": func() path { // a paintbrush on a slant, a drop of paint below
		p := stroke(pt{.92, .06}, pt{.46, .52}, .09)
		p.add(turned(pt{.38, .6}, math.Pi/4, polygon(pt{.32, .52}, pt{.44, .52}, pt{.46, .64}, pt{.38, .8}, pt{.3, .64})))
		p.add(circle(pt{.18, .86}, .08))
		p.add(polygon(pt{.18, .7}, pt{.25, .83}, pt{.11, .83}))
		return p
	},
	"spring": func() path { // a coiled spring
		var p path
		for i := range 5 {
			y := .12 + .19*float64(i)
			p.add(ellipseRing(pt{.5, y}, .4, .1, .05, 0))
		}
		return p
	},
	"anvil": func() path {
		return polygon(pt{0, .2}, pt{.86, .2}, pt{1, .28}, pt{.84, .36}, pt{.7, .44}, pt{.64, .66}, pt{.82, .78}, pt{.82, .9},
			pt{.18, .9}, pt{.18, .78}, pt{.36, .66}, pt{.32, .44}, pt{.2, .4}, pt{.04, .34})
	},
	"jester": func() path { // a jester's cap: three points, a bell on each
		p := polygon(pt{.14, .9}, pt{.86, .9}, pt{.86, .78}, pt{.94, .26}, pt{.66, .56}, pt{.5, .1}, pt{.34, .56}, pt{.06, .26},
			pt{.14, .78})
		p.add(polygon(reversed(rectPoints(.14, .76, .72, .04))...))
		for _, c := range []pt{{.94, .2}, {.5, .06}, {.06, .2}} {
			p.add(circle(c, .065))
		}
		return p
	},
	"pie": func() path { // a cream pie: its dish, a heap of cream, a cherry
		p := polygon(pt{0, .62}, pt{1, .62}, pt{.88, .82}, pt{.12, .82})
		for i, x := range []float64{.24, .5, .76} {
			p.add(circle(pt{x, .54 - .04*float64(i%2)}, .17))
		}
		p.add(circle(pt{.5, .22}, .1))
		p.add(stroke(pt{.52, .14}, pt{.62, .02}, .03))
		return p
	},
	"zigzag": func() path { // a crack down the middle
		return polygon(pt{.42, 0}, pt{.62, 0}, pt{.5, .3}, pt{.7, .42}, pt{.44, .72}, pt{.6, .78}, pt{.3, 1}, pt{.38, .74},
			pt{.24, .68}, pt{.46, .44}, pt{.3, .34})
	},
	"laughface": func() path { // a face laughing, its eyes shut, its mouth wide open
		p := circle(pt{.5, .5}, .48)
		p.add(polygon(reversed(append(arcPoints(pt{.5, .55}, .28, 0, math.Pi, 32), pt{.22, .55}))...))
		for _, x := range []float64{.33, .67} {
			p.add(polygon(reversed(append(arcPoints(pt{x, .38}, .1, math.Pi, 2*math.Pi, 16),
				reversed(arcPoints(pt{x, .38}, .05, math.Pi, 2*math.Pi, 16))...))...))
		}
		return p
	},
	"quasar": func() path { // a bright core, its jets out both ways, its disk across
		p := polygon(starPoints(pt{.5, .5}, .2, .08, 8)...)
		p.add(polygon(pt{.47, .5}, pt{.5, 0}, pt{.53, .5}, pt{.5, 1}))
		p.add(ellipseRing(pt{.5, .5}, .46, .14, .05, -.35))
		return p
	},
	"streaks": func() path { // stars stretched into streaks, toward a point
		var p path
		for i := range 7 {
			a := -math.Pi/2 + math.Pi*2*float64(i)/7 + .2
			c, s := math.Cos(a), math.Sin(a)
			p.add(polygon(pt{.5 + .14*c, .5 + .14*s}, pt{.5 + .5*c - .05*s, .5 + .5*s + .05*c}, pt{.5 + .5*c + .05*s, .5 + .5*s - .05*c}))
		}
		p.add(circle(pt{.5, .5}, .07))
		return p
	},
	"stars3": func() path { // three stars, big to small
		p := polygon(starPoints(pt{.32, .62}, .32, .13, 5)...)
		p.add(polygon(starPoints(pt{.78, .32}, .2, .08, 5)...))
		p.add(polygon(starPoints(pt{.82, .84}, .13, .05, 5)...))
		return p
	},
	"galaxy": func() path { // a spiral galaxy: its core and two arms
		p := circle(pt{.5, .5}, .13)
		for _, a0 := range []float64{0, math.Pi} {
			var out, in []pt
			for k := 0; k <= 40; k++ {
				t := float64(k) / 40
				a := a0 + 3.4*t
				r := .1 + .38*t
				w := .1*(1-t) + .015
				out = append(out, pt{.5 + (r+w)*math.Cos(a), .5 + (r+w)*math.Sin(a)})
				in = append(in, pt{.5 + (r-w)*math.Cos(a), .5 + (r-w)*math.Sin(a)})
			}
			p.add(polygon(append(out, reversed(in)...)...))
		}
		return p
	},
	"rose": func() path { // a rose's bloom on its stem, a leaf
		p := polygon(append([]pt{{.22, .08}, {.36, .2}, {.5, .04}, {.64, .2}, {.78, .08}},
			arcPoints(pt{.5, .28}, .28, 0, math.Pi, 24)...)...)
		p.add(polygon(reversed([]pt{{.5, .22}, {.58, .32}, {.5, .44}, {.42, .32}})...))
		p.add(stroke(pt{.5, .55}, pt{.5, 1}, .05))
		p.add(ellipse(pt{.65, .76}, .14, .06, -.6, false))
		return p
	},
	"lamps": func() path { // a row of footlights shining up
		p := rect(0, .82, 1, .14, .02)
		for _, x := range []float64{.17, .5, .83} {
			p.add(sector(pt{x, .82}, 0, .11, math.Pi, 2*math.Pi))
			for _, a := range []float64{-.35, 0, .35} {
				d := pt{math.Sin(a), -math.Cos(a)}
				p.add(stroke(pt{x + .18*d.x, .78 + .18*d.y}, pt{x + .38*d.x, .78 + .38*d.y}, .04))
			}
		}
		return p
	},
	"masks": func() path { // the masks of comedy and tragedy
		p := ellipse(pt{.34, .42}, .26, .32, -.2, false)
		p.add(ellipse(pt{.25, .34}, .06, .04, -.2, true))
		p.add(ellipse(pt{.42, .31}, .06, .04, -.2, true))
		p.add(polygon(reversed(append(arcPoints(pt{.35, .52}, .12, .2, math.Pi-.2, 16), pt{.23, .54}))...))
		p.add(ellipse(pt{.73, .64}, .22, .3, .2, false))
		p.add(ellipse(pt{.68, .56}, .05, .035, .5, true))
		p.add(ellipse(pt{.84, .6}, .05, .035, -.1, true))
		p.add(polygon(append(reversed(arcPoints(pt{.75, .86}, .1, math.Pi+.3, 2*math.Pi-.3, 16)), pt{.85, .83}, pt{.66, .8})...))
		return p
	},
	"ticket": func() path { // an admission ticket, notched at its sides, a star cut out
		p := polygon(pt{0, .22}, pt{1, .22}, pt{1, .4}, pt{.94, .5}, pt{1, .6}, pt{1, .78}, pt{0, .78}, pt{0, .6}, pt{.06, .5}, pt{0, .4})
		p.add(polygon(reversed(starPoints(pt{.5, .5}, .17, .07, 5))...))
		return p
	},
	"envelope": func() path { // an envelope, its flap a cut line
		p := rect(0, .18, 1, .64, .03)
		p.add(polygon(reversed([]pt{{.06, .24}, {.94, .24}, {.5, .56}})...))
		return p
	},
	"compass": func() path { // a compass rose in its ring
		p := ring(pt{.5, .5}, .4, .48)
		p.add(polygon(pt{.5, .04}, pt{.58, .42}, pt{.96, .5}, pt{.58, .58}, pt{.5, .96}, pt{.42, .58}, pt{.04, .5}, pt{.42, .42}))
		return p
	},
	"magnifier": func() path { // a magnifying glass
		p := ring(pt{.4, .4}, .25, .36)
		p.add(stroke(pt{.65, .65}, pt{.94, .94}, .11))
		return p
	},
	"newspaper": func() path { // a folded newspaper, its columns cut out
		p := rect(.06, .1, .88, .8, .02)
		p.add(polygon(reversed(rectPoints(.13, .17, .74, .14))...))
		for _, x := range []float64{.13, .52} {
			for _, y := range []float64{.38, .5, .62, .74} {
				p.add(polygon(reversed(rectPoints(x, y, .35, .05))...))
			}
		}
		return p
	},
	"gauge": func() path { // a speedometer, its needle at the top of the dial
		p := sector(pt{.5, .64}, .36, .46, math.Pi, 2*math.Pi)
		for i := range 5 {
			a := math.Pi + math.Pi*float64(i)/4
			c, s := math.Cos(a), math.Sin(a)
			p.add(stroke(pt{.5 + .26*c, .64 + .26*s}, pt{.5 + .34*c, .64 + .34*s}, .035))
		}
		p.add(stroke(pt{.5, .64}, pt{.78, .36}, .05))
		p.add(circle(pt{.5, .64}, .07))
		return p
	},
	"target": func() path { // a bullseye
		p := ring(pt{.5, .5}, .34, .48)
		p.add(ring(pt{.5, .5}, .14, .26))
		p.add(circle(pt{.5, .5}, .07))
		return p
	},
	"ricochet": func() path { // an arrow that bounced
		p := stroke(pt{.04, .14}, pt{.48, .86}, .07)
		p.add(stroke(pt{.48, .86}, pt{.84, .26}, .07))
		p.add(polygon(pt{.98, .04}, pt{.92, .4}, pt{.7, .2}))
		return p
	},
	"fuelcan": func() path { // a fuel can, its spout and handle cut out
		p := polygon(pt{.18, .26}, pt{.66, .26}, pt{.84, .42}, pt{.84, 1}, pt{.18, 1})
		p.add(polygon(reversed(rectPoints(.28, .34, .26, .08))...))
		p.add(polygon(pt{.7, .26}, pt{.78, .2}, pt{.92, .02}, pt{.98, .08}, pt{.84, .3}))
		return p
	},
	"spider": func() path { // a spider on its thread
		p := circle(pt{.5, .6}, .14)
		p.add(circle(pt{.5, .4}, .09))
		p.add(stroke(pt{.5, 0}, pt{.5, .34}, .025))
		for _, side := range []float64{-1, 1} {
			for i, y := range []float64{.5, .58, .66, .74} {
				knee := pt{.5 + side*.3, y - .12 + .04*float64(i)}
				p.add(stroke(pt{.5, y}, knee, .035))
				p.add(stroke(knee, pt{.5 + side*.44, y + .1 + .04*float64(i)}, .035))
			}
		}
		return p
	},
	"skull": func() path { // a skull, its eyes and nose cut out
		p := circle(pt{.5, .42}, .38)
		p.add(rect(.3, .62, .4, .3, .06))
		p.add(circleHole(pt{.36, .45}, .1))
		p.add(circleHole(pt{.64, .45}, .1))
		p.add(polygon(reversed([]pt{{.5, .58}, {.55, .7}, {.45, .7}})...))
		return p
	},
	"coffin": func() path { // a coffin, a cross cut out
		p := polygon(pt{.36, 0}, pt{.64, 0}, pt{.8, .26}, pt{.68, 1}, pt{.32, 1}, pt{.2, .26})
		p.add(polygon(reversed([]pt{{.46, .2}, {.54, .2}, {.54, .32}, {.64, .32}, {.64, .4}, {.54, .4}, {.54, .66},
			{.46, .66}, {.46, .4}, {.36, .4}, {.36, .32}, {.46, .32}})...))
		return p
	},
	"clock": func() path { // a clock at midnight
		p := ring(pt{.5, .5}, .4, .48)
		for i := range 12 {
			a := 2 * math.Pi * float64(i) / 12
			c, s := math.Cos(a), math.Sin(a)
			p.add(stroke(pt{.5 + .32*c, .5 + .32*s}, pt{.5 + .38*c, .5 + .38*s}, .03))
		}
		p.add(stroke(pt{.5, .5}, pt{.5, .14}, .05))
		p.add(stroke(pt{.5, .5}, pt{.5, .24}, .08))
		return p
	},
}

// stroke is a straight band of width w from a to b.
func stroke(a, b pt, w float64) path {
	dx, dy := b.x-a.x, b.y-a.y
	l := math.Hypot(dx, dy)
	nx, ny := -dy/l*w/2, dx/l*w/2
	return polygon(pt{a.x + nx, a.y + ny}, pt{b.x + nx, b.y + ny}, pt{b.x - nx, b.y - ny}, pt{a.x - nx, a.y - ny})
}

// turned is p rotated by a (radians, clockwise on screen) about c.
func turned(c pt, a float64, p path) path {
	return p.transform(translate(c.x, c.y).mul(rotate(a)).mul(translate(-c.x, -c.y)))
}

// symbol is a symbol filling the square at x, y of side s (centered, its shape kept).
func symbol(name string, x, y, s float64) path { return symbolIn(name, x, y, s, s) }

// symbolIn is a symbol as large as fits the box at x, y of w × h (centered, its shape kept).
func symbolIn(name string, x, y, bw, bh float64) path {
	f := symbols[name]
	if f == nil {
		f = symbols["star"]
	}
	return fitPath(f(), x, y, bw, bh)
}

// fitPath places a path in the box (x, y, bw, bh): centered, as big as fits, its shape kept.
func fitPath(p path, x, y, bw, bh float64) path {
	minX, minY, maxX, maxY := math.Inf(1), math.Inf(1), math.Inf(-1), math.Inf(-1)
	for _, sg := range p {
		for _, q := range sg.p {
			if sg.op == opClose {
				continue
			}
			minX, maxX = math.Min(minX, q.x), math.Max(maxX, q.x)
			minY, maxY = math.Min(minY, q.y), math.Max(maxY, q.y)
		}
	}
	w, h := maxX-minX, maxY-minY
	if w <= 0 || h <= 0 {
		return p.transform(matrix{a: bw, d: bh, e: x, f: y})
	}
	k := math.Min(bw/w, bh/h)
	return p.transform(matrix{a: k, d: k, e: x + (bw-w*k)/2 - minX*k, f: y + (bh-h*k)/2 - minY*k})
}

// numberHolder draws a channel's number in a holder filling the box (x, y, w, h): outlined (ring,
// square, rect) with the number inside, or solid (disc, block, bar, triangle) with the number cut
// out of it. One path, in one color.
func numberHolder(kind string, number int, x, y, w, h float64) (path, error) {
	f, err := digitFont()
	if err != nil {
		return nil, err
	}
	n := strconv.Itoa(number)
	st := textStyle{font: f, sx: 0.86}
	c := pt{x + w/2, y + h/2}
	s := math.Min(w, h)
	var p path
	room := 0.0 // how much of the holder the number may fill
	switch kind {
	case "ring":
		p = ring(c, s/2*0.86, s/2)
		room = 0.62 * s
	case "disc":
		p = circle(c, s/2)
		room = 0.66 * s
	case "square":
		p = rect(c.x-s/2, c.y-s/2, s, s, s*0.08)
		p.add(polygon(reversed(rectPoints(c.x-s/2*0.86, c.y-s/2*0.86, s*0.86, s*0.86))...))
		room = 0.66 * s
	case "block":
		p = rect(c.x-s/2, c.y-s/2, s, s, s*0.08)
		room = 0.7 * s
	case "rect":
		p = rect(x, y, w, h, h*0.12)
		p.add(polygon(reversed(rectPoints(x+h*0.08, y+h*0.08, w-h*0.16, h*0.84))...))
		room = 0.8 * math.Min(w, h*1.4)
	case "bar":
		p = rect(x, y, w, h, h*0.18)
		room = 0.8 * math.Min(w, h*1.4)
	case "triangle":
		top, base := pt{c.x, y}, y+h
		p = polygon(top, pt{c.x + w/2, base}, pt{c.x - w/2, base})
		// the number low in the triangle, where it's wide
		st = st.fit(n, w*0.42, h*0.42/capHeight(f))
		p.add(reversePath(st.centered(n, pt{c.x, y + h*0.68})))
		return p, nil
	}
	st = st.fit(n, room, room/capHeight(f))
	switch kind {
	case "rect", "bar":
		st = st.fit(n, w*0.78, h*0.62/capHeight(f))
	}
	digits := st.centered(n, c)
	if kind == "disc" || kind == "block" || kind == "bar" {
		digits = reversePath(digits) // cut out of the solid holder
	}
	p.add(digits)
	return p, nil
}

// reversePath is p with each of its outlines running the other way (a filled shape becomes a hole).
func reversePath(p path) path {
	var out path
	start := 0
	for start < len(p) {
		end := start + 1
		for end < len(p) && p[end].op != opMove {
			end++
		}
		sub := p[start:end]
		// the points each segment ends at; a closing segment adds none
		var ends []pt
		var segs []seg
		for _, s := range sub {
			switch s.op {
			case opMove, opLine:
				ends = append(ends, s.p[0])
				segs = append(segs, s)
			case opQuad:
				ends = append(ends, s.p[1])
				segs = append(segs, s)
			case opCube:
				ends = append(ends, s.p[2])
				segs = append(segs, s)
			}
		}
		if len(ends) > 0 {
			out.moveTo(ends[len(ends)-1])
			for i := len(segs) - 1; i >= 1; i-- {
				s, to := segs[i], ends[i-1]
				switch s.op {
				case opLine:
					out.lineTo(to)
				case opQuad:
					out.quadTo(s.p[0], to)
				case opCube:
					out.cubeTo(s.p[1], s.p[0], to)
				}
			}
			out.close()
		}
		start = end
	}
	return out
}

// rectPoints are a rectangle's corners, clockwise.
func rectPoints(x, y, w, h float64) []pt {
	return []pt{{x, y}, {x + w, y}, {x + w, y + h}, {x, y + h}}
}
