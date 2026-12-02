package media

import (
	"errors"
	"fmt"
	"io"
	"os"
	"sync"
	"time"

	"github.com/weirdstreamer/server/internal/fileio"
)

// A disc title's timeline is its video's: the time ffmpeg's dvdvideo demuxer labels the pictures
// with when it plays the title from its start, from the presentation times in the disc's
// navigation packs (each VOBU's vobu_s_ptm and vobu_e_ptm, carried on across cells). The disc's
// tables count time differently: a cell's playback time is NTSC timecode, 30 frames a second
// for 29.97, so 0.1% short (3 s at 50 minutes), and libdvdnav and ffmpeg's chapters and length
// use it. So the title's chapters and length are worked out here from each cell's presentation
// times (readPGCCells), and seeks are planned (planDiscSeek).
//
// Seeking: ffmpeg's demuxer seeks with libdvdnav's dvdnav_time_search, which takes the time in the
// tables' count, guesses a sector by the time's share of its cell (as if the bitrate were
// constant), goes back to the VOBU (a half second with a navigation pack) starting at or before
// it, and labels the first keyframe there as the time asked for: on a feature 2 to 15 s from the
// truth, either way. The cells' sectors and the title set's VOBU address map say beforehand which
// VOBU a seek lands on, and its navigation pack where that is on the timeline. planDiscSeek asks
// the seek that lands nearest before the time wanted and says where it lands, and the stream cuts
// the difference after decoding (InputArgs' trim: a fraction of a second, rarely more).

// ticks are 90 kHz clock ticks, as DVDs count time.
const ticksPerSecond = 90000

// discSeekPlan is a seek into a title: request is the time to give ffmpeg's -ss (what it labels
// the landing as), landing where on the title's timeline that is (at or before the target), in
// seconds.
type discSeekPlan struct {
	request, landing float64
}

// planDiscSeek plans a seek to target seconds into title (as ffmpeg plays it, -title).
func planDiscSeek(path string, title int, target float64) (discSeekPlan, error) {
	m, err := discSeekMapFor(path, title)
	if err != nil {
		return discSeekPlan{}, err
	}
	return m.plan(target)
}

// discSeekMap is what landing on a time takes, for one title: its first PGC's cells, the title
// set's VOBU address map and its navigation packs.
type discSeekMap struct {
	cells  []seekCell
	admap  []uint32 // the title set's VOBU start sectors, ascending
	lead   int64    // where the title's time 0 is on its PGC's timeline (ticks)
	angles int
	vobs   *discVOBs
}

// seekCell is a cell of a PGC.
type seekCell struct {
	length      int64  // the tables' playback time, as libdvdnav counts it (dvdnav_convert_time), ticks
	real        int64  // its pictures' time (the last VOBU's end less the first's start), ticks
	first, last uint32 // sectors in the title VOBs
	lastVOBU    uint32
	otherAngle  bool // a later cell of an angle block: the same stretch of time again
	padding     bool // under a second: ffmpeg skips these at the start of a title
}

// landing is where a seek asked for request (ticks, the tables' count) lands on the title's
// timeline, in seconds, following libdvdnav's dvdnav_time_search and dvdnav_scan_admap and
// ffmpeg's dvdvideo_read_seek.
func (m *discSeekMap) landing(request int64) (float64, error) {
	target := request
	var realStart int64
	for _, c := range m.cells {
		if c.otherAngle {
			continue
		}
		if target >= c.length {
			target -= c.length
			realStart += c.real
			continue
		}
		sector := uint32(uint64(target)*uint64(c.last-c.first+1)/uint64(c.length)) + c.first
		vobu := scanAdmap(m.admap, sector)
		if vobu < c.first || vobu > c.last {
			return 0, fmt.Errorf("VOBU %d is outside its cell (%d-%d)", vobu, c.first, c.last)
		}
		first, err := m.vobs.nav(c.first)
		if err != nil {
			return 0, err
		}
		nav, err := m.vobs.nav(vobu)
		if err != nil {
			return 0, err
		}
		start, end := navPTM(nav)
		cellStart, _ := navPTM(first)
		at := realStart + start - cellStart
		if m.angles > 1 {
			// ffmpeg reads angle 1 for the seek and then skips 3 VOBUs (dvdnav is at the wrong
			// angle until then): about three of this one's length later.
			at += 3 * (end - start)
		}
		return float64(at-m.lead) / ticksPerSecond, nil
	}
	return 0, errors.New("past the title's end")
}

// plan finds the request that lands nearest at or before target (seconds): the landing never
// goes back as the request goes on, so a search from three minutes before to one after.
func (m *discSeekMap) plan(target float64) (discSeekPlan, error) {
	var total int64
	for _, c := range m.cells {
		if !c.otherAngle {
			total += c.length
		}
	}
	want := int64(target * ticksPerSecond)
	lo := max(want-180*ticksPerSecond, 0)
	hi := min(want+60*ticksPerSecond, total-ticksPerSecond)
	if hi <= lo {
		return discSeekPlan{}, errors.New("the title is too short to seek in")
	}
	landLo, err := m.landing(lo)
	if err != nil {
		return discSeekPlan{}, err
	}
	if landLo > target {
		return discSeekPlan{}, fmt.Errorf("no seek lands before %.3f s", target)
	}
	if landHi, err := m.landing(hi); err == nil && landHi <= target {
		return discSeekPlan{request: float64(hi) / ticksPerSecond, landing: landHi}, nil
	}
	// landing(lo) <= target < landing(hi): narrow down to a tenth of a second.
	for hi-lo > ticksPerSecond/10 {
		mid := lo + (hi-lo)/2
		l, err := m.landing(mid)
		if err == nil && l <= target {
			lo, landLo = mid, l
		} else {
			hi = mid
		}
	}
	return discSeekPlan{request: float64(lo) / ticksPerSecond, landing: landLo}, nil
}

// scanAdmap is the VOBU starting at or before sector, as dvdnav_scan_admap finds it (including
// its skipping of out-of-order entries that some discs have in cells never played).
func scanAdmap(admap []uint32, sector uint32) uint32 {
	const endOfCell = 0x3fffffff
	vobuStart, next := uint32(endOfCell), uint32(0)
	for addr := 0; addr < len(admap); addr++ {
		next = admap[addr]
		if vobuStart <= sector && next > sector {
			oooAddr, oooVobu := 0, uint32(endOfCell)
			for check := 1; check <= 32 && addr+check < len(admap); check++ {
				if v := admap[addr+check]; v < next && v < oooVobu {
					oooAddr, oooVobu = addr+check, v
				}
			}
			if oooVobu < next {
				addr, next = oooAddr, oooVobu
			} else {
				break
			}
		}
		vobuStart = next
	}
	return vobuStart
}

// dvdTicks is a DVD time (BCD hours, minutes, seconds, frames) in ticks, as dvdnav_convert_time
// counts it: 3000 ticks a frame at 30 fps (the top bits 11), 3600 at 25.
func dvdTicks(b []byte) int64 {
	bcd := func(v byte) int64 { return int64(v>>4)*10 + int64(v&0x0f) }
	t := (bcd(b[0])*3600 + bcd(b[1])*60 + bcd(b[2])) * ticksPerSecond
	frames := int64((b[3]&0x30)>>4)*10 + int64(b[3]&0x0f)
	if b[3]&0x80 != 0 {
		return t + frames*3000
	}
	return t + frames*3600
}

// A navigation pack: the pack header, the system header, the PCI packet and the DSI packet.
const (
	navPCI      = 0x2D        // the PCI's data (after its substream byte, 0x00)
	navDSI      = 0x407       // the DSI's data (after its substream byte, 0x01)
	navStartPTM = navPCI + 12 // vobu_s_ptm
	navEndPTM   = navPCI + 16 // vobu_e_ptm
)

func isNavPack(b []byte) bool {
	return len(b) >= sectorSize && be32(b, 0) == 0x000001BA && be32(b, 0x26) == 0x000001BF &&
		b[navPCI-1] == 0x00 && be32(b, 0x400) == 0x000001BF && b[navDSI-1] == 0x01
}

// navPTM is a navigation pack's VOBU's presentation start and end (ticks).
func navPTM(nav []byte) (start, end int64) {
	return int64(be32(nav, navStartPTM)), int64(be32(nav, navEndPTM))
}

// discVOBs reads the navigation packs of a title set's title VOBs: in an image, from the sectors
// after its IFO; in a VIDEO_TS folder, from VTS_nn_1.VOB to VTS_nn_9.VOB one after another.
type discVOBs struct {
	read func(sector uint32) ([]byte, error)
	mu   sync.Mutex
	navs map[uint32][]byte
}

func openDiscVOBs(path string, iso *iso9660, vtsn int, vts []byte) (*discVOBs, error) {
	if len(vts) < 0xC8 {
		return nil, errors.New("not a title set IFO")
	}
	vobs := int64(be32(vts, 0xC4)) // the title VOBs' first sector, from the IFO's
	v := &discVOBs{navs: map[uint32][]byte{}}
	if iso != nil {
		lba, _, err := iso.locate("VIDEO_TS", fmt.Sprintf("VTS_%02d_0.IFO", vtsn))
		if err != nil {
			return nil, err
		}
		start := (int64(lba) + vobs) * sectorSize
		v.read = func(sector uint32) ([]byte, error) {
			f, err := fileio.Open(path)
			if err != nil {
				return nil, err
			}
			defer f.Close()
			return readNavAt(f, start+int64(sector)*sectorSize)
		}
		return v, nil
	}
	v.read = func(sector uint32) ([]byte, error) {
		at := int64(sector) * sectorSize
		for i := 1; i <= 9; i++ {
			name, err := findInFolder(path, fmt.Sprintf("VTS_%02d_%d.VOB", vtsn, i))
			if err != nil {
				return nil, err
			}
			info, err := os.Stat(name)
			if err != nil {
				return nil, err
			}
			if at < info.Size() {
				f, err := fileio.Open(name)
				if err != nil {
					return nil, err
				}
				defer f.Close()
				return readNavAt(f, at)
			}
			at -= info.Size()
		}
		return nil, fmt.Errorf("sector %d is past the title's VOB files", sector)
	}
	return v, nil
}

// nav is the navigation pack at a sector (kept: a seek's search reads the same ones again).
func (v *discVOBs) nav(sector uint32) ([]byte, error) {
	v.mu.Lock()
	b, ok := v.navs[sector]
	v.mu.Unlock()
	if ok {
		return b, nil
	}
	b, err := v.read(sector)
	if err != nil {
		return nil, err
	}
	v.mu.Lock()
	if len(v.navs) > 4096 {
		clear(v.navs)
	}
	v.navs[sector] = b
	v.mu.Unlock()
	return b, nil
}

func readNavAt(r io.ReaderAt, at int64) ([]byte, error) {
	b := make([]byte, sectorSize)
	if _, err := r.ReadAt(b, at); err != nil {
		return nil, err
	}
	if !isNavPack(b) {
		return nil, errors.New("no navigation pack where the disc's tables say")
	}
	return b, nil
}

// pgcCells is a PGC's cells, and where each of its programs starts (a cell index).
type pgcCells struct {
	cells    []seekCell
	programs []int
}

// readPGCCells reads a PGC's cells from a title set IFO, each with the time its pictures take
// from its navigation packs (vobs; nil, or a pack that can't be read: its playback time, NTSC's
// made 0.1% longer).
func readPGCCells(vts []byte, pgcN int, vobs *discVOBs) (*pgcCells, error) {
	if len(vts) < 0xD0 || string(vts[:12]) != "DVDVIDEO-VTS" {
		return nil, errors.New("not a title set IFO")
	}
	off := int(be32(vts, 0xCC)) * sectorSize
	if off+8 > len(vts) || pgcN < 1 || pgcN > int(be16(vts, off)) || off+8+8*pgcN > len(vts) {
		return nil, fmt.Errorf("no PGC %d", pgcN)
	}
	pgc := off + int(be32(vts, off+8+8*(pgcN-1)+4))
	if pgc+0xEC > len(vts) {
		return nil, fmt.Errorf("PGC %d is cut short", pgcN)
	}
	nPrograms, nCells := int(vts[pgc+2]), int(vts[pgc+3])
	programMap, cellTable := pgc+int(be16(vts, pgc+0xE6)), pgc+int(be16(vts, pgc+0xE8))
	if nCells == 0 || programMap+nPrograms > len(vts) || cellTable+24*nCells > len(vts) {
		return nil, fmt.Errorf("PGC %d has no cells", pgcN)
	}
	out := &pgcCells{cells: make([]seekCell, nCells)}
	for i := range out.cells {
		c := vts[cellTable+24*i:]
		blockMode, blockType := c[0]>>6, (c[0]>>4)&3
		cell := seekCell{
			length:     dvdTicks(c[4:8]),
			first:      be32(c, 8),
			lastVOBU:   be32(c, 16),
			last:       be32(c, 20),
			otherAngle: blockType == 1 && blockMode != 1,
			padding:    c[4] == 0 && c[5] == 0 && c[6] == 0,
		}
		cell.real = cell.length
		if c[7]&0xC0 == 0xC0 { // 30 frames a second: NTSC timecode, 29.97 really
			cell.real = cell.length * 1001 / 1000
		}
		if vobs != nil && !cell.otherAngle && cell.lastVOBU >= cell.first {
			if first, err := vobs.nav(cell.first); err == nil {
				if last, err := vobs.nav(cell.lastVOBU); err == nil {
					start, _ := navPTM(first)
					_, end := navPTM(last)
					if end > start {
						cell.real = end - start
					}
				}
			}
		}
		out.cells[i] = cell
	}
	for p := 0; p < nPrograms; p++ {
		out.programs = append(out.programs, max(int(vts[programMap+p])-1, 0))
	}
	return out, nil
}

// duration is the PGC's time, each angle block counted once (ticks).
func (p *pgcCells) duration() int64 {
	var d int64
	for _, c := range p.cells {
		if !c.otherAngle {
			d += c.real
		}
	}
	return d
}

// programStarts is where each program starts on the PGC's timeline (ticks).
func (p *pgcCells) programStarts() []int64 {
	starts := make([]int64, len(p.programs))
	for i, first := range p.programs {
		for j := 0; j < first && j < len(p.cells); j++ {
			if !p.cells[j].otherAngle {
				starts[i] += p.cells[j].real
			}
		}
	}
	return starts
}

// discSeekMaps keeps each title's map while its disc is unchanged.
var discSeekMaps = struct {
	sync.Mutex
	m map[string]discSeekEntry
}{m: map[string]discSeekEntry{}}

type discSeekEntry struct {
	size    int64
	modTime time.Time
	m       *discSeekMap
}

func discSeekMapFor(path string, title int) (*discSeekMap, error) {
	info, err := os.Stat(path)
	if err != nil {
		return nil, err
	}
	size := DiscSize(path, info)
	key := fmt.Sprintf("%s\x00%d", path, title)
	discSeekMaps.Lock()
	e, ok := discSeekMaps.m[key]
	discSeekMaps.Unlock()
	if ok && e.size == size && e.modTime.Equal(info.ModTime()) {
		return e.m, nil
	}
	m, err := readDiscSeekMap(path, title)
	if err != nil {
		return nil, err
	}
	discSeekMaps.Lock()
	if len(discSeekMaps.m) >= 32 {
		clear(discSeekMaps.m)
	}
	discSeekMaps.m[key] = discSeekEntry{size: size, modTime: info.ModTime(), m: m}
	discSeekMaps.Unlock()
	return m, nil
}

// openDiscFiles opens a disc's files: an image's filesystem (iso, closed by the returned func), or
// a VIDEO_TS folder.
func openDiscFiles(path string) (dvdFiles, *iso9660, func(), error) {
	if info, err := os.Stat(path); err == nil && info.IsDir() {
		return folderDisc(path), nil, func() {}, nil
	}
	f, err := fileio.Open(path)
	if err != nil {
		return nil, nil, nil, err
	}
	iso, err := openISO9660(f)
	if err != nil {
		f.Close()
		return nil, nil, nil, err
	}
	return iso, iso, func() { f.Close() }, nil
}

// readDiscSeekMap reads what seeking in a title takes from the disc: the cells of the PGC its
// first chapter is in, and its title set's VOBU address map.
func readDiscSeekMap(path string, title int) (*discSeekMap, error) {
	files, iso, closeFiles, err := openDiscFiles(path)
	if err != nil {
		return nil, err
	}
	defer closeFiles()
	vmg, err := files.readFile("VIDEO_TS", "VIDEO_TS.IFO")
	if err != nil {
		return nil, err
	}
	if len(vmg) < 0xC8 || string(vmg[:12]) != "DVDVIDEO-VMG" {
		return nil, errors.New("VIDEO_TS.IFO is not a DVD video manager")
	}
	srpt := int(be32(vmg, 0xC4)) * sectorSize
	if title < 1 || srpt+8 > len(vmg) || title > int(be16(vmg, srpt)) || srpt+8+12*title > len(vmg) {
		return nil, fmt.Errorf("no title %d", title)
	}
	e := srpt + 8 + 12*(title-1)
	angles, vtsn, ttn := int(vmg[e+1]), int(vmg[e+6]), int(vmg[e+7])
	vts, err := files.readFile("VIDEO_TS", fmt.Sprintf("VTS_%02d_0.IFO", vtsn))
	if err != nil {
		return nil, err
	}
	ptts := readPTTs(vts, ttn)
	if len(ptts) == 0 {
		return nil, fmt.Errorf("title %d has no chapters", title)
	}
	vobs, err := openDiscVOBs(path, iso, vtsn, vts)
	if err != nil {
		return nil, err
	}
	pc, err := readPGCCells(vts, ptts[0].pgc, vobs)
	if err != nil {
		return nil, err
	}
	m := &discSeekMap{cells: pc.cells, angles: max(angles, 1), vobs: vobs}
	// The title's time 0: the first keyframe where it starts playing (its first chapter's
	// program), after the padding cells ffmpeg skips there.
	programStart := 0
	if pg := ptts[0].pg; pg >= 1 && pg <= len(pc.programs) {
		programStart = pc.programs[pg-1]
	}
	for i, c := range pc.cells {
		if c.otherAngle {
			continue
		}
		if i >= programStart && !c.padding {
			break
		}
		m.lead += c.real
	}
	if m.admap, err = readAdmap(vts); err != nil {
		return nil, err
	}
	return m, nil
}

// readAdmap reads a title set's VOBU address map (VTS_VOBU_ADMAP): each VOBU's first sector.
func readAdmap(vts []byte) ([]uint32, error) {
	off := int(be32(vts, 0xE4)) * sectorSize
	if off == 0 || off+4 > len(vts) {
		return nil, errors.New("no VOBU address map")
	}
	end := off + int(be32(vts, off)) + 1
	if end > len(vts) {
		return nil, errors.New("the VOBU address map is cut short")
	}
	var admap []uint32
	for p := off + 4; p+4 <= end; p += 4 {
		admap = append(admap, be32(vts, p))
	}
	return admap, nil
}
