package database

import "errors"

// My Playlist: each account's one list of anything playable (movies, episodes, other videos, songs), in the
// order the user gave it, by client path (keys.go), in the users database. It's what they mean to watch or
// hear: an entry leaves the list once it's finished (dropFinished). Music playlists are playlists.go's.
const myPlaylistSchema = `
CREATE TABLE IF NOT EXISTS my_playlist (
	user_id INTEGER NOT NULL,
	path TEXT NOT NULL,
	position INTEGER NOT NULL,
	PRIMARY KEY (user_id, path)
);
CREATE INDEX IF NOT EXISTS idx_my_playlist_order ON my_playlist(user_id, position);`

// MaxMyPlaylist is the most entries an account's playlist holds.
const MaxMyPlaylist = 5000

// ErrPlaylistFull: the playlist can't hold what's being added.
var ErrPlaylistFull = errors.New("the playlist is full")

func (db *DB) initMyPlaylistSchema() error {
	_, err := db.userConn.Exec(myPlaylistSchema)
	return err
}

// MyPlaylist lists the client paths on an account's playlist, in order.
func (db *DB) MyPlaylist(userID int64) ([]string, error) {
	rows, err := db.userConn.Query(`SELECT path FROM my_playlist WHERE user_id = ? ORDER BY position, path`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	paths := []string{}
	for rows.Next() {
		var p string
		if err := rows.Scan(&p); err != nil {
			return nil, err
		}
		paths = append(paths, p)
	}
	return paths, rows.Err()
}

// AddToMyPlaylist puts paths at the end of an account's playlist, in order, and says how many were added:
// one on it already stays where it is.
func (db *DB) AddToMyPlaylist(userID int64, paths []string) (int, error) {
	for _, p := range paths {
		if err := checkKey(p); err != nil {
			return 0, err
		}
	}
	tx, err := db.userConn.Begin()
	if err != nil {
		return 0, err
	}
	defer tx.Rollback()
	var last, count int
	if err := tx.QueryRow(`SELECT COALESCE(MAX(position), 0), COUNT(*) FROM my_playlist WHERE user_id = ?`, userID).Scan(&last, &count); err != nil {
		return 0, err
	}
	added := 0
	for _, p := range paths {
		res, err := tx.Exec(`INSERT OR IGNORE INTO my_playlist (user_id, path, position) VALUES (?, ?, ?)`, userID, p, last+added+1)
		if err != nil {
			return 0, err
		}
		if n, _ := res.RowsAffected(); n > 0 {
			added++
		}
	}
	if count+added > MaxMyPlaylist {
		return 0, ErrPlaylistFull
	}
	return added, tx.Commit()
}

// RemoveFromMyPlaylist takes paths off an account's playlist.
func (db *DB) RemoveFromMyPlaylist(userID int64, paths []string) error {
	tx, err := db.userConn.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for _, p := range paths {
		if _, err := tx.Exec(`DELETE FROM my_playlist WHERE user_id = ? AND path = ?`, userID, p); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// OrderMyPlaylist puts an account's playlist in the order given. Paths not on it are ignored, and entries left
// out (added meanwhile on another device, or in a library the user can't open now) follow, in their order.
func (db *DB) OrderMyPlaylist(userID int64, order []string) error {
	now, err := db.MyPlaylist(userID)
	if err != nil {
		return err
	}
	tx, err := db.userConn.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	done := map[string]bool{}
	position := 0
	for _, p := range append(append([]string{}, order...), now...) {
		if done[p] {
			continue
		}
		done[p] = true
		position++
		if _, err := tx.Exec(`UPDATE my_playlist SET position = ? WHERE user_id = ? AND path = ?`, position, userID, p); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// PlayableUnder lists the videos and songs under dirs (disk paths), as the scanner recorded them: a CD image
// as its tracks; with photos, the photos too.
func (db *DB) PlayableUnder(dirs []string, photos bool) ([]string, error) {
	var out []string
	for _, dir := range dirs {
		lo, hi := under(dir)
		rows, err := db.mediaConn.Query(`SELECT path FROM media_items WHERE (type = 'video' OR (? AND type = 'image')) AND path >= ? AND path < ?
			UNION SELECT path FROM music_tracks WHERE path >= ? AND path < ?`, photos, lo, hi, lo, hi)
		if err != nil {
			return nil, err
		}
		for rows.Next() {
			var p string
			if err := rows.Scan(&p); err != nil {
				rows.Close()
				return nil, err
			}
			out = append(out, p)
		}
		err = rows.Err()
		rows.Close()
		if err != nil {
			return nil, err
		}
	}
	return out, nil
}
