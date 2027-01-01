package database

import (
	"database/sql"
	"encoding/json"
	"errors"
	"time"
)

// An episode's cast and crew from TMDB, read when it's first opened (metadata/episodecast.go): the season's
// regulars, its guests, directors and writers. people is JSON; episode_cast_people names everyone in them, so
// their window opens (PersonCredited).
const episodeCastSchema = `
CREATE TABLE IF NOT EXISTS episode_cast (
	show_id INTEGER NOT NULL,
	season INTEGER NOT NULL,
	episode INTEGER NOT NULL,
	people TEXT NOT NULL,
	updated_at INTEGER NOT NULL,
	PRIMARY KEY (show_id, season, episode)
);
CREATE TABLE IF NOT EXISTS episode_cast_people (person_id INTEGER PRIMARY KEY);`

func (db *DB) initEpisodeCastSchema() error {
	_, err := db.mediaConn.Exec(episodeCastSchema)
	return err
}

// EpisodePerson is one of an episode's credits: Role as in credits ("cast", "guest", "director", "writer"),
// Photo TMDB's path of their picture ("/abc.jpg").
type EpisodePerson struct {
	ID        int    `json:"id"`
	Name      string `json:"name"`
	Character string `json:"character,omitempty"`
	Photo     string `json:"photo,omitempty"`
	Role      string `json:"role"`
}

// EpisodeCast gives an episode's stored cast and when it was read (nil: not yet).
func (db *DB) EpisodeCast(show, season, episode int) ([]EpisodePerson, time.Time, error) {
	var people string
	var at int64
	err := db.mediaConn.QueryRow(`SELECT people, updated_at FROM episode_cast WHERE show_id = ? AND season = ? AND episode = ?`,
		show, season, episode).Scan(&people, &at)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, time.Time{}, nil
	}
	if err != nil {
		return nil, time.Time{}, err
	}
	out := []EpisodePerson{}
	return out, time.Unix(at, 0), json.Unmarshal([]byte(people), &out)
}

// SaveEpisodeCast stores an episode's.
func (db *DB) SaveEpisodeCast(show, season, episode int, people []EpisodePerson, at time.Time) error {
	b, err := json.Marshal(people)
	if err != nil {
		return err
	}
	tx, err := db.mediaConn.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.Exec(`INSERT OR REPLACE INTO episode_cast (show_id, season, episode, people, updated_at) VALUES (?, ?, ?, ?, ?)`,
		show, season, episode, string(b), at.Unix()); err != nil {
		return err
	}
	for _, p := range people {
		if _, err := tx.Exec(`INSERT OR IGNORE INTO episode_cast_people (person_id) VALUES (?)`, p.ID); err != nil {
			return err
		}
	}
	return tx.Commit()
}
