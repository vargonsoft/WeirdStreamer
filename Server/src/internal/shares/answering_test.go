package shares

import (
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestAnswersSkipsAHungMount(t *testing.T) {
	release := make(chan struct{})
	defer func(w, f time.Duration, m func(string) string, a func(string)) {
		answerWait, answerFresh, mountOf, askMount = w, f, m, a
	}(answerWait, answerFresh, mountOf, askMount)
	answerWait, answerFresh = 100*time.Millisecond, time.Hour
	mountOf = func(path string) string {
		if path == "/local/file" {
			return ""
		}
		return "/share"
	}
	askMount = func(string) { <-release } // hangs until released

	if !Answers("/local/file") {
		t.Fatal("a local disk always answers")
	}
	start := time.Now()
	if Answers("/share/a") {
		t.Fatal("a hung share answered")
	}
	if waited := time.Since(start); waited > time.Second {
		t.Fatalf("waited %v for a hung share", waited)
	}
	start = time.Now()
	if Answers("/share/b") || NotAnswering("open", "/share/b") == nil {
		t.Fatal("a share still hung answered")
	}
	if waited := time.Since(start); waited > 50*time.Millisecond {
		t.Fatalf("asked a share known to hang again (%v)", waited)
	}

	close(release) // its probe returns
	deadline := time.Now().Add(time.Second)
	for !Answers("/share/a") {
		if time.Now().After(deadline) {
			t.Fatal("the share didn't answer again once its probe returned")
		}
		time.Sleep(10 * time.Millisecond)
	}
}

// A file in a library on a local disk, linked to one on a share: the share's answer is the file's, so
// whatever checks before reading it doesn't wait on a share that's gone.
func TestAnswersFollowsLinksToAHungShare(t *testing.T) {
	release := make(chan struct{})
	defer close(release)
	defer func(w, f time.Duration, m func(string) string, a func(string)) {
		answerWait, answerFresh, mountOf, askMount = w, f, m, a
	}(answerWait, answerFresh, mountOf, askMount)
	answerWait, answerFresh = 100*time.Millisecond, time.Hour
	share := "/linked-share-test"
	mountOf = func(path string) string {
		if path == share || len(path) > len(share) && path[:len(share)+1] == share+"/" {
			return share
		}
		return ""
	}
	askMount = func(string) { <-release } // hangs

	dir := t.TempDir()
	local := filepath.Join(dir, "local.mkv")
	os.WriteFile(local, nil, 0o644)
	for name, target := range map[string]string{
		"to-share.mkv": share + "/Movies/A.mkv", // absolute
		"to-local.mkv": "local.mkv",             // relative, on this disk
		"via-link.mkv": "to-share.mkv",          // a link to the link
	} {
		if err := os.Symlink(target, filepath.Join(dir, name)); err != nil {
			t.Fatal(err)
		}
	}
	for name, want := range map[string]bool{"local.mkv": true, "to-local.mkv": true, "to-share.mkv": false, "via-link.mkv": false} {
		start := time.Now()
		if got := Answers(filepath.Join(dir, name)); got != want {
			t.Errorf("Answers(%s) = %v, want %v", name, got, want)
		}
		if waited := time.Since(start); waited > time.Second {
			t.Errorf("Answers(%s) waited %v", name, waited)
		}
	}
}
