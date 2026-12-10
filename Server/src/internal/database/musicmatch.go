package database

import (
	"database/sql"
	"encoding/json"
	"strings"
	"time"

	"github.com/weirdstreamer/server/internal/models"
)

// Music albums' MusicBrainz matches (docs/MUSIC.md, Matching), in the media database:
//   - music_matches: an album's match, by its folder's client path and its tags' album name (folded),
//     as the music index groups it. state is "matched" (a release), "none" (looked, nothing found),
//     or by hand "tags" (the files' own names; release_id, when kept, gives the art and IDs).
//     by_hand marks a Fix: the matching job never changes those.
//   - music_releases: each release as MusicBrainz gave it (JSON), refreshed after 90 days.
const musicMatchSchema = `
CREATE TABLE IF NOT EXISTS music_matches (
	folder TEXT NOT NULL,
	album TEXT NOT NULL,
	release_id TEXT NOT NULL DEFAULT '',
	state TEXT NOT NULL,
	by_hand INTEGER NOT NULL DEFAULT 0,
	source TEXT NOT NULL DEFAULT '',
	score REAL NOT NULL DEFAULT 0,
	cover TEXT NOT NULL DEFAULT '',
	checked_at INTEGER NOT NULL,
	PRIMARY KEY (folder, album)
);
CREATE TABLE IF NOT EXISTS music_releases (
	id TEXT PRIMARY KEY,
	data TEXT NOT NULL,
	fetched_at INTEGER NOT NULL
);`

// Match states.
const (
	MusicMatched = "matched"
	MusicNone    = "none"
	MusicTags    = "tags"
)

// MusicMatch is an album's match.
type MusicMatch struct {
	Folder    string  // the album folder's client path
	Album     string  // its tags' album name, folded
	ReleaseID string  // MusicBrainz release
	State     string  // MusicMatched, MusicNone, MusicTags
	ByHand    bool    // set in the Fix dialog
	Source    string  // how it was found: "ids" (the tags' MusicBrainz IDs), "tags" (a search), "fix"
	Score     float64 // the search's score, 0 to 1
	Cover     string  // a cover chosen by hand: a Cover Art Archive image's ID, "" the default
	CheckedAt int64
}

func (db *DB) initMusicMatchSchema() error {
	_, err := db.mediaConn.Exec(musicMatchSchema)
	return err
}

// SaveMusicMatch stores an album's match.
func (db *DB) SaveMusicMatch(m MusicMatch) error {
	if err := checkKey(m.Folder); err != nil {
		return err
	}
	if m.CheckedAt == 0 {
		m.CheckedAt = time.Now().Unix()
	}
	_, err := db.mediaConn.Exec(`INSERT OR REPLACE INTO music_matches
		(folder, album, release_id, state, by_hand, source, score, cover, checked_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		m.Folder, m.Album, m.ReleaseID, m.State, m.ByHand, m.Source, m.Score, m.Cover, m.CheckedAt)
	if err == nil {
		db.musicVersion.Add(1)
	}
	return err
}

// DeleteMusicMatch forgets an album's match (Reset), so the job looks again.
func (db *DB) DeleteMusicMatch(folder, album string) error {
	_, err := db.mediaConn.Exec(`DELETE FROM music_matches WHERE folder = ? AND album = ?`, folder, album)
	if err == nil {
		db.musicVersion.Add(1)
	}
	return err
}

// MusicMatches is the matches of albums in a library (by its ID, the client paths' first part), by
// folder and album.
func (db *DB) MusicMatches(libID string) (map[[2]string]MusicMatch, error) {
	rows, err := db.mediaConn.Query(`SELECT folder, album, release_id, state, by_hand, source, score, cover, checked_at
		FROM music_matches WHERE folder = ? OR (folder > ? AND folder < ?)`, libID, libID+"/", libID+"0")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[[2]string]MusicMatch{}
	for rows.Next() {
		var m MusicMatch
		if err := rows.Scan(&m.Folder, &m.Album, &m.ReleaseID, &m.State, &m.ByHand, &m.Source, &m.Score, &m.Cover, &m.CheckedAt); err != nil {
			return nil, err
		}
		out[[2]string{m.Folder, m.Album}] = m
	}
	return out, rows.Err()
}

// SaveMusicRelease stores a release as MusicBrainz gave it.
func (db *DB) SaveMusicRelease(r *models.MBRelease) error {
	data, err := json.Marshal(r)
	if err != nil {
		return err
	}
	_, err = db.mediaConn.Exec(`INSERT OR REPLACE INTO music_releases (id, data, fetched_at) VALUES (?, ?, ?)`,
		r.ID, string(data), time.Now().Unix())
	if err == nil {
		db.musicVersion.Add(1)
	}
	return err
}

// MusicRelease is a stored release and when it was fetched; nil when it isn't stored.
func (db *DB) MusicRelease(id string) (*models.MBRelease, time.Time, error) {
	var data string
	var at int64
	err := db.mediaConn.QueryRow(`SELECT data, fetched_at FROM music_releases WHERE id = ?`, id).Scan(&data, &at)
	if err == sql.ErrNoRows {
		return nil, time.Time{}, nil
	}
	if err != nil {
		return nil, time.Time{}, err
	}
	var r models.MBRelease
	if err := json.Unmarshal([]byte(data), &r); err != nil {
		return nil, time.Time{}, err
	}
	return &r, time.Unix(at, 0), nil
}

// MusicReleases is the stored releases of ids.
func (db *DB) MusicReleases(ids []string) (map[string]*models.MBRelease, error) {
	out := map[string]*models.MBRelease{}
	for len(ids) > 0 {
		chunk := ids[:min(len(ids), 500)]
		ids = ids[len(chunk):]
		rows, err := db.mediaConn.Query(`SELECT id, data FROM music_releases WHERE id IN (?`+
			strings.Repeat(", ?", len(chunk)-1)+`)`, anySlice(chunk)...)
		if err != nil {
			return nil, err
		}
		for rows.Next() {
			var id, data string
			if err := rows.Scan(&id, &data); err != nil {
				rows.Close()
				return nil, err
			}
			var r models.MBRelease
			if json.Unmarshal([]byte(data), &r) == nil {
				out[id] = &r
			}
		}
		rows.Close()
		if err := rows.Err(); err != nil {
			return nil, err
		}
	}
	return out, nil
}

// MusicChanged has the music indexes built again (a cover saved).
func (db *DB) MusicChanged() { db.musicVersion.Add(1) }

// UnusedMusicReleases deletes the releases no match names.
func (db *DB) UnusedMusicReleases() error {
	_, err := db.mediaConn.Exec(`DELETE FROM music_releases WHERE id NOT IN (SELECT release_id FROM music_matches)`)
	return err
}

func anySlice(s []string) []any {
	out := make([]any, len(s))
	for i, v := range s {
		out[i] = v
	}
	return out
}
