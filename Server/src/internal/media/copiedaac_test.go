package media

import (
	"os/exec"
	"path/filepath"
	"testing"
)

func TestCopiedAAC(t *testing.T) {
	aac := &Codecs{Audio: []AudioCodec{{Codec: "ac3"}, {Codec: "aac"}}}
	if got := (TrackOptions{AudioCodec: "copy", Audio: 1}).copiedAAC(aac); len(got) != 2 {
		t.Errorf("AAC copied: got %v", got)
	}
	for _, o := range []TrackOptions{{AudioCodec: "copy", Audio: 0}, {AudioCodec: "aac", Audio: 1}, {Audio: 1}} {
		if got := o.copiedAAC(aac); got != nil {
			t.Errorf("%+v: got %v", o, got)
		}
	}
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("no ffmpeg")
	}
	// An MPEG-TS file's AAC goes into the stream's fragmented MP4.
	ts := filepath.Join(t.TempDir(), "a.ts")
	if out, err := exec.Command("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=s=64x64:r=10", "-f", "lavfi", "-i", "sine",
		"-t", "2", "-c:v", "mpeg2video", "-c:a", "aac", ts).CombinedOutput(); err != nil {
		t.Skipf("couldn't make the test file: %s", out)
	}
	o := TrackOptions{AudioCodec: "copy", Audio: -1}
	args := append([]string{"-v", "error", "-i", ts, "-map", "0:a:0", "-c:a", "copy"}, o.copiedAAC(&Codecs{Audio: []AudioCodec{{Codec: "aac"}}})...)
	if out, err := exec.Command("ffmpeg", append(args, "-movflags", o.movFlags(), "-f", "mp4", "-y", ts+".mp4")...).CombinedOutput(); err != nil {
		t.Fatalf("%v: %s", err, out)
	}
}
