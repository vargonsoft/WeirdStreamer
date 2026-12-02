package media

import (
	"encoding/binary"
	"math"
	"os"
	"path/filepath"
	"reflect"
	"testing"
)

// seekTestDisc writes a VIDEO_TS folder of one title: one PGC of two chapters, a cell each, each
// cell 5 s by the tables (NTSC timecode) and ten VOBUs of 0.5005 s (45045 ticks) by its pictures.
// The first cell's VOBUs are small and then big (sectors 0, 2, 4…, 10, 40, 70…), so a seek by
// the time's share of the cell's sectors lands well off; the second's are even, and its
// presentation times start again (a new VOB), as the timeline must carry on across.
func seekTestDisc(t *testing.T) string {
	t.Helper()
	dir := filepath.Join(t.TempDir(), "VIDEO_TS")
	if err := os.Mkdir(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	put16 := func(b []byte, off int, v int) { binary.BigEndian.PutUint16(b[off:], uint16(v)) }
	put32 := func(b []byte, off int, v int) { binary.BigEndian.PutUint32(b[off:], uint32(v)) }

	vmg := make([]byte, 2*sectorSize)
	copy(vmg, "DVDVIDEO-VMG")
	put32(vmg, 0xC4, 1) // title table at sector 1
	put16(vmg, sectorSize, 1)
	vmg[sectorSize+8+1], vmg[sectorSize+8+6], vmg[sectorSize+8+7] = 1, 1, 1 // angles, VTS 1, its title 1

	vobus := [][]int{{0, 2, 4, 6, 8, 10, 40, 70, 85, 95}, {100, 110, 120, 130, 140, 150, 160, 170, 180, 190}}
	vts := make([]byte, 4*sectorSize)
	copy(vts, "DVDVIDEO-VTS")
	put32(vts, 0xC8, 1) // chapters
	put32(vts, 0xCC, 2) // PGCs
	put32(vts, 0xE4, 3) // VOBU address map
	p := sectorSize
	put16(vts, p, 1)
	put32(vts, p+4, 8+4+8-1)
	put32(vts, p+8, 12)
	put16(vts, p+12, 1)
	put16(vts, p+14, 1) // chapter 1: PGC 1, program 1
	put16(vts, p+16, 1)
	put16(vts, p+18, 2) // chapter 2: program 2
	g := 2 * sectorSize
	put16(vts, g, 1)
	put32(vts, g+12, 16)
	pgc := g + 16
	vts[pgc+2], vts[pgc+3] = 2, 2
	copy(vts[pgc+4:], []byte{0, 0, 0x10, 0xC0})
	put16(vts, pgc+0xE6, 0xEC)
	put16(vts, pgc+0xE8, 0xF0)
	vts[pgc+0xEC], vts[pgc+0xED] = 1, 2
	for i, v := range vobus {
		c := pgc + 0xF0 + 24*i
		copy(vts[c+4:], []byte{0, 0, 0x05, 0xC0})
		put32(vts, c+8, v[0])
		put32(vts, c+16, v[len(v)-1])
		put32(vts, c+20, v[0]+99)
	}
	a := 3 * sectorSize
	put32(vts, a, 4*20+4-1)
	vob := make([]byte, 200*sectorSize)
	for i, cell := range vobus {
		for j, s := range cell {
			put32(vts, a+4+4*(10*i+j), s)
			n := vob[s*sectorSize:]
			put32(n, 0, 0x000001BA)
			put32(n, 0x26, 0x000001BF)
			put32(n, 0x400, 0x000001BF)
			n[navDSI-1] = 1
			start := 1000 + 45045*j // each cell's VOB starts its clock again
			put32(n, navStartPTM, start)
			put32(n, navEndPTM, start+45045)
		}
	}
	for name, b := range map[string][]byte{"VIDEO_TS.IFO": vmg, "VTS_01_0.IFO": vts, "VTS_01_1.VOB": vob} {
		if err := os.WriteFile(filepath.Join(dir, name), b, 0o644); err != nil {
			t.Fatal(err)
		}
	}
	return dir
}

func TestDiscSeekLanding(t *testing.T) {
	disc := seekTestDisc(t)
	m, err := readDiscSeekMap(disc, 1)
	if err != nil {
		t.Fatal(err)
	}
	vobu := 45045.0 / ticksPerSecond
	for _, c := range []struct {
		request, landing float64
	}{
		{0, 0},
		// 3 s of the first cell's 5 is sector 60, in the VOBU from sector 40: its 7th.
		{3, 6 * vobu},
		// 0.35 s is sector 7, in the 4th VOBU (from sector 6).
		{0.35, 3 * vobu},
		// 7 s is 2 s into the second cell: sector 140, its 5th VOBU, after the first cell's 10.
		{7, 14 * vobu},
	} {
		got, err := m.landing(int64(c.request * ticksPerSecond))
		if err != nil || math.Abs(got-c.landing) > 1e-6 {
			t.Errorf("request %v lands at %v (%v), want %v", c.request, got, err, c.landing)
		}
	}

	// Planned: the request that lands at the last VOBU starting at or before the time, which the
	// stream then cuts to.
	plan, err := planDiscSeek(disc, 1, 2)
	if err != nil {
		t.Fatal(err)
	}
	if math.Abs(plan.landing-3*vobu) > 1e-6 || plan.request < 0.3 || plan.request >= 0.4 {
		t.Errorf("plan for 2 s = %+v, want a request in [0.3, 0.4) landing at %v", plan, 3*vobu)
	}
	if plan, err = planDiscSeek(disc, 1, 7.5); err != nil || math.Abs(plan.landing-14*vobu) > 1e-6 {
		t.Errorf("plan for 7.5 s = %+v (%v), want a landing at %v", plan, err, 14*vobu)
	}
	whole := DiscTitle{Number: 1, Angles: 1, Duration: 10.01, Segments: []DiscSegment{{Duration: 10.01}}}
	args, trim := whole.InputArgs(disc, 0, 1, 2)
	if len(args) < 6 || args[4] != "-ss" || math.Abs(trim-(2-3*vobu)) > 1e-6 {
		t.Errorf("input for 2 s = %v, trim %v; want the planned request and a trim to 2 s", args, trim)
	}
}

// The title's length and chapters are its pictures' time, not the tables' NTSC count.
func TestDiscTablesTimedByPictures(t *testing.T) {
	disc := seekTestDisc(t)
	tables, err := readDVDTables(disc)
	if err != nil {
		t.Fatal(err)
	}
	tt := tables[0]
	segs := tt.segments()
	if want := []DiscSegment{{PGC: 1, PG: 1, Duration: 20 * 45045.0 / ticksPerSecond}}; !reflect.DeepEqual(segs, want) {
		t.Errorf("segments = %+v, want %+v", segs, want)
	}
	if got := tt.chapters(segs); !reflect.DeepEqual(got, []float64{0, 10 * 45045.0 / ticksPerSecond}) {
		t.Errorf("chapters = %v, want [0 5.005]", got)
	}
	// Without the packs: the tables' times, NTSC's made 0.1% longer.
	vts, err := os.ReadFile(filepath.Join(disc, "VTS_01_0.IFO"))
	if err != nil {
		t.Fatal(err)
	}
	durations, _ := readPGCs(vts, []int{1}, nil)
	if math.Abs(durations[1]-10.01) > 1e-9 {
		t.Errorf("length without the packs = %v, want 10.01", durations[1])
	}
}

func TestScanAdmap(t *testing.T) {
	admap := []uint32{0, 10, 20, 30}
	for sector, want := range map[uint32]uint32{0: 0, 9: 0, 10: 10, 25: 20, 99: 30} {
		if got := scanAdmap(admap, sector); got != want {
			t.Errorf("sector %d: VOBU %d, want %d", sector, got, want)
		}
	}
	// An entry out of order among the next ones (a cell never played) makes libdvdnav jump to it
	// and search on from there, odd as the result is: what matters is landing where it does.
	if got := scanAdmap([]uint32{0, 10, 50, 12, 60}, 11); got != 60 {
		t.Errorf("out of order: VOBU %d, want 60 as libdvdnav finds", got)
	}
}
