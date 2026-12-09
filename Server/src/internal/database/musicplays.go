package database

import "time"

// music_plays counts each account's plays of each track (users database, by client path; keys.go):
// a play is reported once a track has played half its length or 4 minutes (docs/MUSIC.md).
const musicPlaysSchema = `
CREATE TABLE IF NOT EXISTS music_plays (
	user_id INTEGER NOT NULL,
	path TEXT NOT NULL,
	count INTEGER NOT NULL DEFAULT 0,
	last_played INTEGER NOT NULL,
	PRIMARY KEY (user_id, path)
);
CREATE INDEX IF NOT EXISTS idx_music_plays_recent ON music_plays(user_id, last_played);`

func (db *DB) initMusicPlaysSchema() error {
	_, err := db.userConn.Exec(musicPlaysSchema)
	return err
}

// RecordMusicPlay counts a play of the track at client path.
func (db *DB) RecordMusicPlay(userID int64, path string) error {
	if err := checkKey(path); err != nil {
		return err
	}
	_, err := db.userConn.Exec(`INSERT INTO music_plays (user_id, path, count, last_played) VALUES (?, ?, 1, ?)
		ON CONFLICT(user_id, path) DO UPDATE SET count = count + 1, last_played = excluded.last_played`,
		userID, path, time.Now().Unix())
	return err
}

// MusicPlay is a track's plays by one account.
type MusicPlay struct {
	Count      int
	LastPlayed int64
}

// MusicPlays is an account's plays of the tracks in library libID, by client path.
func (db *DB) MusicPlays(userID int64, libID string) (map[string]MusicPlay, error) {
	rows, err := db.userConn.Query(`SELECT path, count, last_played FROM music_plays
		WHERE user_id = ? AND path > ? AND path < ?`, userID, libID+"/", libID+"0")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]MusicPlay{}
	for rows.Next() {
		var p string
		var m MusicPlay
		if err := rows.Scan(&p, &m.Count, &m.LastPlayed); err != nil {
			return nil, err
		}
		out[p] = m
	}
	return out, rows.Err()
}

// RecentMusic is an account's most recently played tracks (client paths), newest first.
func (db *DB) RecentMusic(userID int64, limit int) ([]string, error) {
	rows, err := db.userConn.Query(`SELECT path FROM music_plays WHERE user_id = ? ORDER BY last_played DESC LIMIT ?`,
		userID, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []string
	for rows.Next() {
		var p string
		if err := rows.Scan(&p); err != nil {
			return nil, err
		}
		out = append(out, p)
	}
	return out, rows.Err()
}
