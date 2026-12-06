package shares

import (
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
