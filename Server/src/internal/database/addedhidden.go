package database

import "time"

// Videos a user took off Recently Added: theirs alone, the others still see them. Keyed by user and
// the video's client path (keys.go), in the users database, apart from playback so a removal never
// changes progress or which episode was played last.

const addedHiddenSchema = `
CREATE TABLE IF NOT EXISTS added_hidden (
	user_id INTEGER NOT NULL,
	path TEXT NOT NULL,
	hidden_at INTEGER NOT NULL,
	PRIMARY KEY (user_id, path)
);`

func (db *DB) initAddedHiddenSchema() error {
	_, err := db.userConn.Exec(addedHiddenSchema)
	return err
}

// HideFromAdded takes a video off a user's Recently Added.
func (db *DB) HideFromAdded(userID int64, path string) error {
	if err := checkKey(path); err != nil {
		return err
	}
	_, err := db.userConn.Exec(`INSERT OR IGNORE INTO added_hidden (user_id, path, hidden_at) VALUES (?, ?, ?)`,
		userID, path, time.Now().UnixMilli())
	return err
}

// HiddenFromAdded lists the client paths a user took off Recently Added.
func (db *DB) HiddenFromAdded(userID int64) (map[string]bool, error) {
	rows, err := db.userConn.Query(`SELECT path FROM added_hidden WHERE user_id = ?`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]bool{}
	for rows.Next() {
		var p string
		if err := rows.Scan(&p); err != nil {
			return nil, err
		}
		out[p] = true
	}
	return out, rows.Err()
}
