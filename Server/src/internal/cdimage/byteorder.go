package cdimage

import (
	"encoding/binary"
	"io"
	"os"
	"sync"
	"time"
)

// An image's samples are big-endian or little-endian, whatever its sheet says (cdrdao writes either,
// and a cue's BINARY doesn't promise little-endian): read both ways, music runs smoothly and the wrong
// order is noise. Read a second at a few places and keep the order whose samples change least from one
// to the next, for their size.

type orderKey struct {
	path string
	size int64
	mod  time.Time
}

var (
	ordersMu sync.Mutex
	orders   = map[orderKey]bool{}
)

// BigEndian says whether the disc's samples are big-endian, read once for its .bin as it is.
func (d *Disc) BigEndian() (bool, error) {
	info, err := os.Stat(d.Bin)
	if err != nil {
		return false, err
	}
	key := orderKey{d.Bin, info.Size(), info.ModTime()}
	ordersMu.Lock()
	big, ok := orders[key]
	ordersMu.Unlock()
	if ok {
		return big, nil
	}
	f, err := os.Open(d.Bin)
	if err != nil {
		return false, err
	}
	defer f.Close()
	big, err = readOrder(f, info.Size())
	if err != nil {
		return false, err
	}
	ordersMu.Lock()
	orders[key] = big
	ordersMu.Unlock()
	return big, nil
}

// readOrder reads a second at 5 places of size bytes and says which order is smoother: big-endian
// only when it clearly is.
func readOrder(r io.ReaderAt, size int64) (bool, error) {
	buf := make([]byte, BytesPerSecond)
	var little, big float64
	for i := int64(1); i <= 5; i++ {
		at := size * i / 6 / 4 * 4
		n, err := r.ReadAt(buf, at)
		if n < 4 {
			if err != nil && err != io.EOF {
				return false, err
			}
			continue
		}
		little += roughness(buf[:n], binary.LittleEndian)
		big += roughness(buf[:n], binary.BigEndian)
	}
	return big*2 < little, nil
}

// roughness is how much the left channel's samples change from one to the next against their size:
// about 0.01 to 0.3 for music, near 2 for noise. Silence is 0 either way.
func roughness(b []byte, order binary.ByteOrder) float64 {
	var diff, power float64
	prev := 0.0
	for i := 0; i+4 <= len(b); i += 4 {
		s := float64(int16(order.Uint16(b[i:])))
		if i > 0 {
			d := s - prev
			diff += d * d
		}
		power += s * s
		prev = s
	}
	if power == 0 {
		return 0
	}
	return diff / power
}
