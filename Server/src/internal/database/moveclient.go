package database

import (
	"strings"
	"unicode/utf8"
)

// MoveClientPaths gives what's stored by client path in the library libID (progress, Recently Added
// removals, intros and credits, subtitle timing, disc titles, title folders, episode matches, the
// Guide's slots) the new client path move returns (false: it stays), when a library's folder is
// shown differently (merged into the library, or as a folder of its own). It returns how many paths
// moved.
func (db *DB) MoveClientPaths(libID string, move func(old string) (string, bool)) (int, error) {
	return db.moveClientPaths(libID, move, false)
}

// MoveClientPathsAcross is MoveClientPaths for files now in another library (one inside the library's
// folder): what belongs to the library itself (its title folders, its Guide channel's slots) stays.
func (db *DB) MoveClientPathsAcross(libID string, move func(old string) (string, bool)) (int, error) {
	return db.moveClientPaths(libID, move, true)
}

func (db *DB) moveClientPaths(libID string, move func(old string) (string, bool), across bool) (int, error) {
	if libID == "" || strings.Contains(libID, "/") {
		return 0, ErrNotClientPath
	}
	lo, hi := libID+"/", libID+"0" // '0' follows '/'
	tables := []struct {
		users        bool
		table, field string
	}{
		{true, "playback", "path"},
		{true, "added_hidden", "path"},
		{true, "music_plays", "path"},
		{true, "playlist_tracks", "path"},
		{true, "my_playlist", "path"},
		{true, "slideshow_items", "path"},
		{false, "segments", "path"},
		{false, "actor_scenes", "path"},
		{false, "subtitle_offsets", "path"},
		{false, "dvd_discs", "path"},
		{false, "metadata_folders", "folder_path"},
		{false, "music_matches", "folder"},
		{false, "episode_overrides", "file_path"},
		{false, "guide_slots", "path"},
	}
	moved := map[string]bool{}
	for _, t := range tables {
		if across && (t.table == "metadata_folders" || t.table == "guide_slots") {
			continue
		}
		conn := db.mediaConn
		if t.users {
			conn = db.userConn
		}
		rows, err := conn.Query(`SELECT DISTINCT `+t.field+` FROM `+t.table+` WHERE `+t.field+` = ? OR (`+t.field+` > ? AND `+t.field+` < ?)`, libID, lo, hi)
		if err != nil {
			return 0, err
		}
		var olds []string
		for rows.Next() {
			var p string
			if err := rows.Scan(&p); err != nil {
				rows.Close()
				return 0, err
			}
			olds = append(olds, p)
		}
		rows.Close()
		if err := rows.Err(); err != nil {
			return 0, err
		}
		tx, err := conn.Begin()
		if err != nil {
			return 0, err
		}
		verb := "UPDATE OR REPLACE"
		if t.table == "guide_slots" {
			verb = "UPDATE" // its key is the channel and start
		}
		for _, old := range olds {
			to, ok := move(old)
			if !ok || to == old || checkKey(to) != nil {
				continue
			}
			if t.table == "playback" {
				// Where the user has progress at the new path too, the newer of the two stays.
				if _, err := tx.Exec(`DELETE FROM playback WHERE path = ? AND EXISTS (SELECT 1 FROM playback t
					WHERE t.user_id = playback.user_id AND t.path = ? AND t.updated_at >= playback.updated_at)`, old, to); err != nil {
					tx.Rollback()
					return 0, err
				}
			}
			if _, err := tx.Exec(verb+` `+t.table+` SET `+t.field+` = ? WHERE `+t.field+` = ?`, to, old); err != nil {
				tx.Rollback()
				return 0, err
			}
			moved[old] = true
		}
		if err := tx.Commit(); err != nil {
			return 0, err
		}
	}
	return len(moved), nil
}

// ItemKey is a media item's cache key before and after a change of its client path.
type ItemKey struct {
	Path, Old, New string
}

// MoveItemKeys gives the media items under dir (a disk path) their new cache keys (key gives a
// path's old and new one), in path_hash and their thumbnail's address. It returns the keys that
// changed, for moving the cache files named by them.
func (db *DB) MoveItemKeys(dir string, key func(path string) (old, new string)) ([]ItemKey, error) {
	lo, hi := under(dir)
	rows, err := db.mediaConn.Query(`SELECT id, path, thumbnail_url FROM media_items WHERE path > ? AND path < ?`, lo, hi)
	if err != nil {
		return nil, err
	}
	type item struct {
		id          int64
		path, thumb string
	}
	var items []item
	for rows.Next() {
		var it item
		if err := rows.Scan(&it.id, &it.path, &it.thumb); err != nil {
			rows.Close()
			return nil, err
		}
		items = append(items, it)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}
	tx, err := db.mediaConn.Begin()
	if err != nil {
		return nil, err
	}
	var out []ItemKey
	for _, it := range items {
		old, new := key(it.path)
		if old == new {
			continue
		}
		// The thumbnail's address is named by the key: "/thumbnails/a/b/<key>.jpg?v=…".
		thumb := strings.Replace(it.thumb, "/"+old[:1]+"/"+old[1:2]+"/"+old, "/"+new[:1]+"/"+new[1:2]+"/"+new, 1)
		if _, err := tx.Exec(`UPDATE media_items SET path_hash = ?, thumbnail_url = ? WHERE id = ?`, new, thumb, it.id); err != nil {
			tx.Rollback()
			return nil, err
		}
		out = append(out, ItemKey{it.path, old, new})
	}
	return out, tx.Commit()
}

// MoveDiskPaths gives the scanner's records of the files under from (a disk path) the same paths under
// to: a library's folder written through a symlink is read where the link leads. A file recorded at
// both (another library had the target already) keeps the record at to. It returns how many moved.
func (db *DB) MoveDiskPaths(from, to string) (int, error) {
	lo, hi := under(from)
	tx, err := db.mediaConn.Begin()
	if err != nil {
		return 0, err
	}
	n := 0
	for _, table := range []string{"media_items", "media_added", "music_tracks"} {
		res, err := tx.Exec(`UPDATE OR IGNORE `+table+` SET path = ? || substr(path, ?) WHERE path = ? OR (path > ? AND path < ?)`,
			to, utf8.RuneCountInString(from)+1, from, lo, hi) // substr counts characters
		if err != nil {
			tx.Rollback()
			return 0, err
		}
		if table == "media_items" {
			moved, _ := res.RowsAffected()
			n = int(moved)
		}
		if table == "music_tracks" { // a CD image's tracks name its sheet
			if _, err := tx.Exec(`UPDATE music_tracks SET image = ? || substr(image, ?) WHERE image > ? AND image < ?`,
				to, utf8.RuneCountInString(from)+1, lo, hi); err != nil {
				tx.Rollback()
				return 0, err
			}
		}
		if _, err := tx.Exec(`DELETE FROM `+table+` WHERE path = ? OR (path > ? AND path < ?)`, from, lo, hi); err != nil {
			tx.Rollback()
			return 0, err
		}
	}
	defer db.musicVersion.Add(1)
	return n, tx.Commit()
}

// RekeyItems gives every media item whose cache key (key: its path's now, "" to leave it) isn't the one stored the
// new one, in path_hash and its thumbnail's address: files whose library changed (one now inside
// another's folder). It returns the keys that changed, for moving the cache files named by them.
func (db *DB) RekeyItems(key func(path string) string) ([]ItemKey, error) {
	rows, err := db.mediaConn.Query(`SELECT id, path, COALESCE(path_hash, ''), COALESCE(thumbnail_url, '') FROM media_items`)
	if err != nil {
		return nil, err
	}
	type item struct {
		id                int64
		path, hash, thumb string
	}
	var items []item
	for rows.Next() {
		var it item
		if err := rows.Scan(&it.id, &it.path, &it.hash, &it.thumb); err != nil {
			rows.Close()
			return nil, err
		}
		if k := key(it.path); k != "" && k != it.hash && it.hash != "" {
			items = append(items, it)
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil || len(items) == 0 {
		return nil, err
	}
	tx, err := db.mediaConn.Begin()
	if err != nil {
		return nil, err
	}
	var out []ItemKey
	for _, it := range items {
		old, new := it.hash, key(it.path)
		thumb := strings.Replace(it.thumb, "/"+old[:1]+"/"+old[1:2]+"/"+old, "/"+new[:1]+"/"+new[1:2]+"/"+new, 1)
		if _, err := tx.Exec(`UPDATE media_items SET path_hash = ?, thumbnail_url = ? WHERE id = ?`, new, thumb, it.id); err != nil {
			tx.Rollback()
			return nil, err
		}
		out = append(out, ItemKey{it.path, old, new})
	}
	return out, tx.Commit()
}
