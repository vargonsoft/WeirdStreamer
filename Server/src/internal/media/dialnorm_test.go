package media

import (
	"os/exec"
	"path/filepath"
	"testing"
)

func TestDialogueLevel(t *testing.T) {
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("no ffmpeg")
	}
	for _, codec := range []string{"ac3", "eac3"} {
		for _, layout := range []string{"5.1", "stereo", "mono"} {
			path := filepath.Join(t.TempDir(), "a.mkv")
			if out, err := exec.Command("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "anullsrc=r=48000:cl="+layout, "-t", "1",
				"-c:a", codec, "-dialnorm", "-24", path).CombinedOutput(); err != nil {
				t.Fatalf("%v: %s", err, out)
			}
			c, err := ProbeCodecs(path)
			if err != nil {
				t.Fatal(err)
			}
			if got := (TrackOptions{Audio: -1, AudioCodec: "ac3"}).withDialogueLevel(path, c).DialogueLevel; got != -24 {
				t.Errorf("%s %s: %d", codec, layout, got)
			}
			if got := (TrackOptions{Audio: -1, AudioCodec: "aac"}).withDialogueLevel(path, c).DialogueLevel; got != 0 {
				t.Errorf("%s %s to AAC: %d", codec, layout, got)
			}
		}
	}
	if got := dialogueLevel([]byte("not a frame")); got != 0 {
		t.Errorf("not a frame: %d", got)
	}
}
