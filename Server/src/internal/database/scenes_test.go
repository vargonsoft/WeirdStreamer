package database

import (
	"reflect"
	"testing"
)

// Who's on screen is kept by client path, and moves and goes with its file.
func TestActorScenes(t *testing.T) {
	db := testDB(t)
	if err := db.SaveActorScenes("/disk/a.mkv", "s", nil); err == nil {
		t.Error("a disk path was stored")
	}
	want := map[int][]int{31: {10, 20}, 7: {300}}
	if err := db.SaveActorScenes("lib/a.mkv", "s1", want); err != nil {
		t.Fatal(err)
	}
	if got, err := db.ActorScenes("lib/a.mkv"); err != nil || !reflect.DeepEqual(got, want) {
		t.Fatalf("%v %v", got, err)
	}
	if err := db.MoveFile("/disk/a.mkv", "lib/a.mkv", "lib/b.mkv"); err != nil {
		t.Fatal(err)
	}
	if _, err := db.MoveClientPaths("lib", func(string) (string, bool) { return "lib/New/b.mkv", true }); err != nil {
		t.Fatal(err)
	}
	if got, _ := db.ActorSceneSources(); !reflect.DeepEqual(got, map[string]string{"lib/New/b.mkv": "s1"}) {
		t.Errorf("after the moves: %v", got)
	}
	if err := db.ForgetMedia([]GoneFile{{Path: "/disk/New/b.mkv", Key: "lib/New/b.mkv"}}); err != nil {
		t.Fatal(err)
	}
	if got, err := db.ActorScenes("lib/New/b.mkv"); got != nil || err != nil {
		t.Errorf("still there: %v %v", got, err)
	}
}
