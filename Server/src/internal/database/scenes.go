package database

import (
	"database/sql"
	"encoding/json"
	"errors"
)

// Which actors are on screen when (media/faces.go), by the video's client path: people maps a
// person's TMDB ID to the seconds of the trickplay frames they were recognised in, source names what
// it was made from (the cast's photos and the frames), so a change is looked at again.
const scenesSchema = `
CREATE TABLE IF NOT EXISTS actor_scenes (
	path TEXT PRIMARY KEY,
	source TEXT NOT NULL,
	people TEXT NOT NULL
);`

func (db *DB) initScenesSchema() error {
	_, err := db.mediaConn.Exec(scenesSchema)
	return err
}

// ActorScenes are a video's (nil when it hasn't been looked at).
func (db *DB) ActorScenes(path string) (map[int][]int, error) {
	var people string
	err := db.mediaConn.QueryRow(`SELECT people FROM actor_scenes WHERE path = ?`, path).Scan(&people)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	out := map[int][]int{}
	return out, json.Unmarshal([]byte(people), &out)
}

// SaveActorScenes stores a video's.
func (db *DB) SaveActorScenes(path, source string, people map[int][]int) error {
	if err := checkKey(path); err != nil {
		return err
	}
	b, err := json.Marshal(people)
	if err != nil {
		return err
	}
	_, err = db.mediaConn.Exec(`INSERT OR REPLACE INTO actor_scenes (path, source, people) VALUES (?, ?, ?)`, path, source, string(b))
	return err
}

// ActorSceneSources gives each stored video's source, by client path.
func (db *DB) ActorSceneSources() (map[string]string, error) {
	rows, err := db.mediaConn.Query(`SELECT path, source FROM actor_scenes`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]string{}
	for rows.Next() {
		var p, s string
		if err := rows.Scan(&p, &s); err != nil {
			return nil, err
		}
		out[p] = s
	}
	return out, rows.Err()
}

// DeleteActorScenes forgets a video's.
func (db *DB) DeleteActorScenes(path string) error {
	_, err := db.mediaConn.Exec(`DELETE FROM actor_scenes WHERE path = ?`, path)
	return err
}
