package database

import (
	"database/sql"
	"errors"
	"time"
)

// Playlists (docs/MUSIC.md, Playlists): each account's own, in the users database. A playlist holds
// tracks of any music library by client path (keys.go), in order; a track the account can no longer
// open, or gone from its library, stays in it and is shown as missing.
const playlistsSchema = `
CREATE TABLE IF NOT EXISTS playlists (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	description TEXT NOT NULL DEFAULT '',
	created INTEGER NOT NULL,
	updated INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_playlists_user ON playlists(user_id);
CREATE TABLE IF NOT EXISTS playlist_tracks (
	playlist_id INTEGER NOT NULL,
	position INTEGER NOT NULL,
	path TEXT NOT NULL,
	PRIMARY KEY (playlist_id, position)
);
CREATE INDEX IF NOT EXISTS idx_playlist_tracks_path ON playlist_tracks(path);`

func (db *DB) initPlaylistsSchema() error {
	_, err := db.userConn.Exec(playlistsSchema)
	return err
}

// ErrNoPlaylist: no such playlist of the account's.
var ErrNoPlaylist = errors.New("no such playlist")

// Playlist is a playlist and its tracks' client paths, in order.
type Playlist struct {
	ID          int64
	Name        string
	Description string
	Created     int64
	Updated     int64
	Paths       []string
}

// Playlists lists an account's playlists with their tracks, the latest changed first.
func (db *DB) Playlists(userID int64) ([]Playlist, error) {
	rows, err := db.userConn.Query(`SELECT id, name, description, created, updated FROM playlists
		WHERE user_id = ? ORDER BY updated DESC, id DESC`, userID)
	if err != nil {
		return nil, err
	}
	var out []Playlist
	for rows.Next() {
		var p Playlist
		if err := rows.Scan(&p.ID, &p.Name, &p.Description, &p.Created, &p.Updated); err != nil {
			rows.Close()
			return nil, err
		}
		out = append(out, p)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}
	for i := range out {
		if out[i].Paths, err = db.playlistPaths(db.userConn, out[i].ID); err != nil {
			return nil, err
		}
	}
	return out, nil
}

// Playlist is one of an account's playlists (ErrNoPlaylist when it has none of that ID).
func (db *DB) Playlist(userID, id int64) (*Playlist, error) {
	p := &Playlist{ID: id}
	err := db.userConn.QueryRow(`SELECT name, description, created, updated FROM playlists WHERE id = ? AND user_id = ?`,
		id, userID).Scan(&p.Name, &p.Description, &p.Created, &p.Updated)
	if err == sql.ErrNoRows {
		return nil, ErrNoPlaylist
	}
	if err != nil {
		return nil, err
	}
	if p.Paths, err = db.playlistPaths(db.userConn, id); err != nil {
		return nil, err
	}
	return p, nil
}

type querier interface {
	Query(string, ...any) (*sql.Rows, error)
}

func (db *DB) playlistPaths(q querier, id int64) ([]string, error) {
	rows, err := q.Query(`SELECT path FROM playlist_tracks WHERE playlist_id = ? ORDER BY position`, id)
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

// CreatePlaylist makes an account a playlist of the tracks at paths (client paths), giving its ID.
func (db *DB) CreatePlaylist(userID int64, name, description string, paths []string) (int64, error) {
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
	now := time.Now().Unix()
	res, err := tx.Exec(`INSERT INTO playlists (user_id, name, description, created, updated) VALUES (?, ?, ?, ?, ?)`,
		userID, name, description, now, now)
	if err != nil {
		return 0, err
	}
	id, err := res.LastInsertId()
	if err != nil {
		return 0, err
	}
	if err := writePlaylistPaths(tx, id, paths); err != nil {
		return 0, err
	}
	return id, tx.Commit()
}

func writePlaylistPaths(tx *sql.Tx, id int64, paths []string) error {
	if _, err := tx.Exec(`DELETE FROM playlist_tracks WHERE playlist_id = ?`, id); err != nil {
		return err
	}
	for i, p := range paths {
		if _, err := tx.Exec(`INSERT INTO playlist_tracks (playlist_id, position, path) VALUES (?, ?, ?)`, id, i, p); err != nil {
			return err
		}
	}
	return nil
}

// PlaylistChange changes a playlist: nil fields stay as they are. Paths, when given, is its whole new
// list of tracks (client paths, in order).
type PlaylistChange struct {
	Name        *string
	Description *string
	Paths       []string
}

// ChangePlaylist changes one of an account's playlists (ErrNoPlaylist when it has none of that ID).
func (db *DB) ChangePlaylist(userID, id int64, c PlaylistChange) error {
	for _, p := range c.Paths {
		if err := checkKey(p); err != nil {
			return err
		}
	}
	tx, err := db.userConn.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	res, err := tx.Exec(`UPDATE playlists SET name = COALESCE(?, name), description = COALESCE(?, description),
		updated = ? WHERE id = ? AND user_id = ?`, c.Name, c.Description, time.Now().Unix(), id, userID)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrNoPlaylist
	}
	if c.Paths != nil {
		if err := writePlaylistPaths(tx, id, c.Paths); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// DeletePlaylist deletes one of an account's playlists (ErrNoPlaylist when it has none of that ID).
func (db *DB) DeletePlaylist(userID, id int64) error {
	res, err := db.userConn.Exec(`DELETE FROM playlists WHERE id = ? AND user_id = ?`, id, userID)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrNoPlaylist
	}
	_, err = db.userConn.Exec(`DELETE FROM playlist_tracks WHERE playlist_id = ?`, id)
	return err
}
