package database

import (
	"testing"
	"time"
)

func TestEpisodeCast(t *testing.T) {
	db := testDB(t)
	if people, _, err := db.EpisodeCast(1, 2, 3); err != nil || people != nil {
		t.Fatalf("before: %v %v", people, err)
	}
	at := time.Unix(1700000000, 0)
	if err := db.SaveEpisodeCast(1, 2, 3, []EpisodePerson{{ID: 7, Name: "G", Role: "guest"}}, at); err != nil {
		t.Fatal(err)
	}
	people, when, err := db.EpisodeCast(1, 2, 3)
	if err != nil || len(people) != 1 || people[0].ID != 7 || !when.Equal(at) {
		t.Errorf("stored %v %v %v", people, when, err)
	}
	if ok, err := db.PersonCredited(7); err != nil || !ok {
		t.Errorf("a guest's window doesn't open: %v %v", ok, err)
	}
	// An episode TMDB has nobody for is stored too, not asked for again
	if err := db.SaveEpisodeCast(1, 2, 4, []EpisodePerson{}, at); err != nil {
		t.Fatal(err)
	}
	if people, _, _ := db.EpisodeCast(1, 2, 4); people == nil {
		t.Error("an empty cast reads as not stored")
	}
}
