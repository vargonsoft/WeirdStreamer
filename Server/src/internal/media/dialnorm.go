package media

import (
	"log"
	"os/exec"
	"strconv"
)

// Dolby audio says how loud its dialogue is (dialnorm, -31 to -1 dB), and what decodes it (a TV, a receiver) turns it
// down by that. ffmpeg marks what it encodes -31, which nothing turns down: a stream converted from a track marked -27
// plays 4 dB louder than the track itself. So converted AC-3 and E-AC-3 get their source's mark.

// withDialogueLevel gives t the mark of the audio track it converts, when both are Dolby's.
func (t TrackOptions) withDialogueLevel(path string, c *Codecs) TrackOptions {
	if t.AudioCodec != "ac3" && t.AudioCodec != "eac3" || c == nil || len(c.Audio) == 0 {
		return t
	}
	n := t.audioIndex(c)
	codec := c.Audio[n].Codec
	if codec != "ac3" && codec != "eac3" {
		return t
	}
	out, err := exec.Command("ffmpeg", "-v", "error", "-i", path, "-map", "0:a:"+strconv.Itoa(n),
		"-frames:a", "1", "-c", "copy", "-f", codec, "pipe:1").Output()
	if err != nil {
		log.Printf("[TRANSCODE] Can't read the dialogue level of %s: %v", path, err)
		return t
	}
	t.DialogueLevel = dialogueLevel(out)
	return t
}

// dialogueLevel reads dialnorm from the start of an AC-3 or E-AC-3 frame; 0 when it isn't one.
func dialogueLevel(frame []byte) int {
	if len(frame) < 10 || frame[0] != 0x0b || frame[1] != 0x77 {
		return 0
	}
	at := 0
	bits := func(n int) int {
		v := 0
		for ; n > 0; n-- {
			v = v<<1 | int(frame[at/8]>>(7-at%8)&1)
			at++
		}
		return v
	}
	at = 40 // both have bsid here
	if bsid := bits(5); bsid > 10 {
		// E-AC-3: right after it
	} else {
		bits(3) // bsmod
		acmod := bits(3)
		if acmod&1 != 0 && acmod != 1 {
			bits(2) // the center's mix level
		}
		if acmod&4 != 0 {
			bits(2) // the surrounds'
		}
		if acmod == 2 {
			bits(2) // Dolby Surround
		}
		bits(1) // LFE
	}
	if level := bits(5); level > 0 {
		return -level
	}
	return -31 // 0 is reserved, and means that
}
