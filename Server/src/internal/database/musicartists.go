package database

import "time"

// Music artists' photos (docs/MUSIC.md, Artist photos), in the media database: music_artist_photos holds,
// by MusicBrainz artist ID, where the artist's photo was found ("fanart", "commons"; "" none), its file in
// the artwork folder, the credit line a Wikimedia Commons photo needs ("" for fanart.tv's), and when it
// was looked for.
const musicArtistSchema = `
CREATE TABLE IF NOT EXISTS music_artist_photos (
	mbid TEXT PRIMARY KEY,
	source TEXT NOT NULL DEFAULT '',
	file TEXT NOT NULL DEFAULT '',
	credit TEXT NOT NULL DEFAULT '',
	checked_at INTEGER NOT NULL
);`

// ArtistPhoto is what was found for an artist.
type ArtistPhoto struct {
	MBID      string
	Source    string // "fanart", "commons", "" none found
	File      string // disk path of the saved photo
	Credit    string
	CheckedAt int64
}

func (db *DB) initMusicArtistSchema() error {
	_, err := db.mediaConn.Exec(musicArtistSchema)
	return err
}

// MusicArtistPhotos is every artist's photo row, by MusicBrainz artist ID.
func (db *DB) MusicArtistPhotos() (map[string]ArtistPhoto, error) {
	rows, err := db.mediaConn.Query(`SELECT mbid, source, file, credit, checked_at FROM music_artist_photos`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]ArtistPhoto{}
	for rows.Next() {
		var p ArtistPhoto
		if err := rows.Scan(&p.MBID, &p.Source, &p.File, &p.Credit, &p.CheckedAt); err != nil {
			return nil, err
		}
		out[p.MBID] = p
	}
	return out, rows.Err()
}

// SaveMusicArtistPhoto stores what was found for an artist; the music index is built again with it.
func (db *DB) SaveMusicArtistPhoto(p ArtistPhoto) error {
	if p.CheckedAt == 0 {
		p.CheckedAt = time.Now().Unix()
	}
	_, err := db.mediaConn.Exec(`INSERT OR REPLACE INTO music_artist_photos (mbid, source, file, credit, checked_at)
		VALUES (?, ?, ?, ?, ?)`, p.MBID, p.Source, p.File, p.Credit, p.CheckedAt)
	if err == nil {
		db.musicVersion.Add(1)
	}
	return err
}
