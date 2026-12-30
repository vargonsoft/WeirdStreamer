package database

import (
	"database/sql"
	"errors"
	"time"
)

// Slideshows: each account's own named lists of photos, videos and songs, in the order the user gave them, by
// client path (keys.go), in the users database. Unlike My Playlist's, their entries stay once shown. A photo's
// seconds are 0 for the default time (handlers.slideshowSeconds), so changing the default changes them all.
const slideshowsSchema = `
CREATE TABLE IF NOT EXISTS slideshows (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	created INTEGER NOT NULL,
	updated INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_slideshows_user ON slideshows(user_id);
CREATE TABLE IF NOT EXISTS slideshow_items (
	slideshow_id INTEGER NOT NULL,
	path TEXT NOT NULL,
	position INTEGER NOT NULL,
	seconds INTEGER NOT NULL DEFAULT 0,
	PRIMARY KEY (slideshow_id, path)
);
CREATE INDEX IF NOT EXISTS idx_slideshow_items_order ON slideshow_items(slideshow_id, position);`

// MaxSlideshow is the most items a slideshow holds.
const MaxSlideshow = 5000

var (
	// ErrNoSlideshow: no such slideshow of the account's.
	ErrNoSlideshow = errors.New("no such slideshow")
	// ErrSlideshowFull: the slideshow can't hold what's being added.
	ErrSlideshowFull = errors.New("the slideshow is full")
)

// SlideshowItem is a slideshow's entry: a client path, and how long it's shown when it's a photo (0: the default).
type SlideshowItem struct {
	Path    string
	Seconds int
}

// Slideshow is a slideshow and its items, in order.
type Slideshow struct {
	ID    int64
	Name  string
	Items []SlideshowItem
}

func (db *DB) initSlideshowsSchema() error {
	_, err := db.userConn.Exec(slideshowsSchema)
	return err
}

// Slideshows lists an account's slideshows with their items, by name.
func (db *DB) Slideshows(userID int64) ([]Slideshow, error) {
	rows, err := db.userConn.Query(`SELECT id, name FROM slideshows WHERE user_id = ? ORDER BY name COLLATE NOCASE, id`, userID)
	if err != nil {
		return nil, err
	}
	var out []Slideshow
	for rows.Next() {
		var s Slideshow
		if err := rows.Scan(&s.ID, &s.Name); err != nil {
			rows.Close()
			return nil, err
		}
		out = append(out, s)
	}
	err = rows.Err()
	rows.Close()
	if err != nil {
		return nil, err
	}
	for i := range out {
		if out[i].Items, err = db.slideshowItems(out[i].ID); err != nil {
			return nil, err
		}
	}
	return out, nil
}

// Slideshow is one of an account's slideshows (ErrNoSlideshow when it has none of that ID).
func (db *DB) Slideshow(userID, id int64) (*Slideshow, error) {
	s := &Slideshow{ID: id}
	err := db.userConn.QueryRow(`SELECT name FROM slideshows WHERE id = ? AND user_id = ?`, id, userID).Scan(&s.Name)
	if err == sql.ErrNoRows {
		return nil, ErrNoSlideshow
	}
	if err != nil {
		return nil, err
	}
	s.Items, err = db.slideshowItems(id)
	return s, err
}

func (db *DB) slideshowItems(id int64) ([]SlideshowItem, error) {
	rows, err := db.userConn.Query(`SELECT path, seconds FROM slideshow_items WHERE slideshow_id = ? ORDER BY position, path`, id)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	items := []SlideshowItem{}
	for rows.Next() {
		var it SlideshowItem
		if err := rows.Scan(&it.Path, &it.Seconds); err != nil {
			return nil, err
		}
		items = append(items, it)
	}
	return items, rows.Err()
}

// CreateSlideshow makes an account an empty slideshow, giving its ID.
func (db *DB) CreateSlideshow(userID int64, name string) (int64, error) {
	now := time.Now().Unix()
	res, err := db.userConn.Exec(`INSERT INTO slideshows (user_id, name, created, updated) VALUES (?, ?, ?, ?)`, userID, name, now, now)
	if err != nil {
		return 0, err
	}
	return res.LastInsertId()
}

// RenameSlideshow gives one of an account's slideshows another name.
func (db *DB) RenameSlideshow(userID, id int64, name string) error {
	return ownRow(db.userConn.Exec(`UPDATE slideshows SET name = ?, updated = ? WHERE id = ? AND user_id = ?`, name, time.Now().Unix(), id, userID))
}

func ownRow(res sql.Result, err error) error {
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrNoSlideshow
	}
	return nil
}

// DeleteSlideshow deletes one of an account's slideshows.
func (db *DB) DeleteSlideshow(userID, id int64) error {
	if err := ownRow(db.userConn.Exec(`DELETE FROM slideshows WHERE id = ? AND user_id = ?`, id, userID)); err != nil {
		return err
	}
	_, err := db.userConn.Exec(`DELETE FROM slideshow_items WHERE slideshow_id = ?`, id)
	return err
}

// AddToSlideshow puts paths at the end of one of an account's slideshows, in order, and says how many were
// added: one in it already stays where it is.
func (db *DB) AddToSlideshow(userID, id int64, paths []string) (int, error) {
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
	if err := ownRow(tx.Exec(`UPDATE slideshows SET updated = ? WHERE id = ? AND user_id = ?`, time.Now().Unix(), id, userID)); err != nil {
		return 0, err
	}
	var last, count int
	if err := tx.QueryRow(`SELECT COALESCE(MAX(position), 0), COUNT(*) FROM slideshow_items WHERE slideshow_id = ?`, id).Scan(&last, &count); err != nil {
		return 0, err
	}
	added := 0
	for _, p := range paths {
		res, err := tx.Exec(`INSERT OR IGNORE INTO slideshow_items (slideshow_id, path, position) VALUES (?, ?, ?)`, id, p, last+added+1)
		if err != nil {
			return 0, err
		}
		if n, _ := res.RowsAffected(); n > 0 {
			added++
		}
	}
	if count+added > MaxSlideshow {
		return 0, ErrSlideshowFull
	}
	return added, tx.Commit()
}

// SetSlideshowItems makes items one of an account's slideshow's, in that order with those times. Only paths in
// it already count, and those `keep` says stay (in a library the user can't open now) follow when left out.
func (db *DB) SetSlideshowItems(userID, id int64, items []SlideshowItem, keep func(path string) bool) error {
	now, err := db.Slideshow(userID, id)
	if err != nil {
		return err
	}
	in := map[string]bool{}
	for _, it := range now.Items {
		in[it.Path] = true
	}
	var out []SlideshowItem
	for _, it := range items {
		if in[it.Path] {
			delete(in, it.Path) // once
			out = append(out, it)
		}
	}
	for _, it := range now.Items {
		if in[it.Path] && keep(it.Path) {
			out = append(out, it)
		}
	}
	tx, err := db.userConn.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.Exec(`DELETE FROM slideshow_items WHERE slideshow_id = ?`, id); err != nil {
		return err
	}
	for i, it := range out {
		if _, err := tx.Exec(`INSERT INTO slideshow_items (slideshow_id, path, position, seconds) VALUES (?, ?, ?, ?)`, id, it.Path, i+1, it.Seconds); err != nil {
			return err
		}
	}
	if _, err := tx.Exec(`UPDATE slideshows SET updated = ? WHERE id = ?`, time.Now().Unix(), id); err != nil {
		return err
	}
	return tx.Commit()
}
