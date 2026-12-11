package database

import (
	"database/sql"
	"strings"
	"time"

	"github.com/weirdstreamer/server/internal/cdimage"
	"github.com/weirdstreamer/server/internal/models"
)

// music_tracks is the scanner's record of each audio file's tags and stream (docs/MUSIC.md), by disk
// path like media_items, whose rows it goes with: saved after the file's media_items row, deleted and
// moved with it (DeleteMediaItem, ForgetGoneFiles, MoveFile, MoveDiskPaths).
const musicSchema = `
CREATE TABLE IF NOT EXISTS music_tracks (
	path TEXT PRIMARY KEY,
	title TEXT NOT NULL DEFAULT '',
	artist TEXT NOT NULL DEFAULT '',
	album TEXT NOT NULL DEFAULT '',
	album_artist TEXT NOT NULL DEFAULT '',
	track INTEGER NOT NULL DEFAULT 0,
	track_total INTEGER NOT NULL DEFAULT 0,
	disc INTEGER NOT NULL DEFAULT 0,
	disc_total INTEGER NOT NULL DEFAULT 0,
	date TEXT NOT NULL DEFAULT '',
	original_date TEXT NOT NULL DEFAULT '',
	genre TEXT NOT NULL DEFAULT '',
	composer TEXT NOT NULL DEFAULT '',
	compilation INTEGER NOT NULL DEFAULT 0,
	mb_album_id TEXT NOT NULL DEFAULT '',
	mb_track_id TEXT NOT NULL DEFAULT '',
	mb_release_track_id TEXT NOT NULL DEFAULT '',
	mb_release_group_id TEXT NOT NULL DEFAULT '',
	mb_artist_id TEXT NOT NULL DEFAULT '',
	mb_album_artist_id TEXT NOT NULL DEFAULT '',
	isrc TEXT NOT NULL DEFAULT '',
	barcode TEXT NOT NULL DEFAULT '',
	codec TEXT NOT NULL DEFAULT '',
	sample_rate INTEGER NOT NULL DEFAULT 0,
	bits INTEGER NOT NULL DEFAULT 0,
	channels INTEGER NOT NULL DEFAULT 0,
	bitrate INTEGER NOT NULL DEFAULT 0,
	duration REAL NOT NULL DEFAULT 0,
	has_art INTEGER NOT NULL DEFAULT 0,
	has_lyrics INTEGER NOT NULL DEFAULT 0,
	track_gain REAL,
	album_gain REAL,
	fingerprint TEXT NOT NULL DEFAULT '',
	recordings TEXT NOT NULL DEFAULT '',
	fingerprint_at INTEGER NOT NULL DEFAULT 0,
	image TEXT NOT NULL DEFAULT ''
);`

// image is a CD image's track's sheet (cdimage.SplitTrack), whose media_items row stands for the
// disc's tracks: they join it, and go with it. "" for a file.

// fingerprint, recordings and fingerprint_at are the matcher's (SaveMusicFingerprint): the file's
// Chromaprint fingerprint, the MusicBrainz recordings AcoustID gave for it (space-separated) and when it
// asked. The scanner's save of a changed file leaves them empty again.

func (db *DB) initMusicSchema() error {
	if _, err := db.mediaConn.Exec(musicSchema); err != nil {
		return err
	}
	_, _ = db.mediaConn.Exec("ALTER TABLE music_tracks ADD COLUMN fingerprint TEXT NOT NULL DEFAULT ''")
	_, _ = db.mediaConn.Exec("ALTER TABLE music_tracks ADD COLUMN recordings TEXT NOT NULL DEFAULT ''")
	_, _ = db.mediaConn.Exec("ALTER TABLE music_tracks ADD COLUMN fingerprint_at INTEGER NOT NULL DEFAULT 0")
	_, _ = db.mediaConn.Exec("ALTER TABLE music_tracks ADD COLUMN image TEXT NOT NULL DEFAULT ''")
	if _, err := db.mediaConn.Exec("CREATE INDEX IF NOT EXISTS music_tracks_image ON music_tracks(image) WHERE image != ''"); err != nil {
		return err
	}
	_, err := db.mediaConn.Exec(musicLyricsSchema)
	return err
}

// music_lyrics keeps LRCLIB's answers (metadata.LRCLib) by what it was asked (artist, title, album and
// length), not by a file: JSON of media.Lyrics, "" when it had none.
const musicLyricsSchema = `
CREATE TABLE IF NOT EXISTS music_lyrics (
	key TEXT PRIMARY KEY,
	lyrics TEXT NOT NULL DEFAULT '',
	fetched_at INTEGER NOT NULL DEFAULT 0
);`

// MusicLyrics is LRCLIB's stored answer for key and when it came; ok false when it was never asked.
func (db *DB) MusicLyrics(key string) (lyrics string, fetchedAt int64, ok bool, err error) {
	err = db.mediaConn.QueryRow("SELECT lyrics, fetched_at FROM music_lyrics WHERE key = ?", key).Scan(&lyrics, &fetchedAt)
	if err == sql.ErrNoRows {
		return "", 0, false, nil
	}
	return lyrics, fetchedAt, err == nil, err
}

// SaveMusicLyrics stores LRCLIB's answer for key ("" none).
func (db *DB) SaveMusicLyrics(key, lyrics string) error {
	_, err := db.mediaConn.Exec(`INSERT INTO music_lyrics (key, lyrics, fetched_at) VALUES (?, ?, ?)
		ON CONFLICT(key) DO UPDATE SET lyrics = excluded.lyrics, fetched_at = excluded.fetched_at`, key, lyrics, time.Now().Unix())
	return err
}

// SaveMusicFingerprint stores an audio file's fingerprint and the recordings AcoustID found for it.
// The music index isn't told (MusicChanged): the matcher does that once an album is done.
func (db *DB) SaveMusicFingerprint(path, fingerprint string, recordings []string) error {
	_, err := db.mediaConn.Exec(`UPDATE music_tracks SET fingerprint = ?, recordings = ?, fingerprint_at = ?
		WHERE path = ?`, fingerprint, strings.Join(recordings, " "), time.Now().Unix(), path)
	return err
}

// MusicFingerprint is an audio file's stored fingerprint, its recordings and when AcoustID was asked
// (0: never).
func (db *DB) MusicFingerprint(path string) (string, []string, int64, error) {
	var fp, recordings string
	var at int64
	err := db.mediaConn.QueryRow(`SELECT fingerprint, recordings, fingerprint_at FROM music_tracks WHERE path = ?`,
		path).Scan(&fp, &recordings, &at)
	return fp, strings.Fields(recordings), at, err
}

const musicColumns = `path, title, artist, album, album_artist, track, track_total, disc, disc_total, date,
	original_date, genre, composer, compilation, mb_album_id, mb_track_id, mb_release_track_id,
	mb_release_group_id, mb_artist_id, mb_album_artist_id, isrc, barcode, codec, sample_rate, bits,
	channels, bitrate, duration, has_art, has_lyrics, track_gain, album_gain`

// SaveMusicTrack stores (or replaces) an audio file's tags.
func (db *DB) SaveMusicTrack(t *models.MusicTrack) error {
	image, _, _ := cdimage.SplitTrack(t.Path)
	_, err := db.mediaConn.Exec(`INSERT OR REPLACE INTO music_tracks (image, `+musicColumns+`)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		image, t.Path, t.Title, t.Artist, t.Album, t.AlbumArtist, t.Track, t.TrackTotal, t.Disc, t.DiscTotal, t.Date,
		t.OriginalDate, t.Genre, t.Composer, t.Compilation, t.MBAlbumID, t.MBTrackID, t.MBReleaseTrackID,
		t.MBReleaseGroupID, t.MBArtistID, t.MBAlbumArtistID, t.ISRC, t.Barcode, t.Codec, t.SampleRate, t.Bits,
		t.Channels, t.Bitrate, t.Duration, t.HasArt, t.HasLyrics, t.TrackGain, t.AlbumGain)
	db.musicVersion.Add(1)
	return err
}

func scanMusicTrack(row interface{ Scan(...any) error }) (*models.MusicTrack, error) {
	t := &models.MusicTrack{}
	var trackGain, albumGain sql.NullFloat64
	err := row.Scan(&t.Path, &t.Title, &t.Artist, &t.Album, &t.AlbumArtist, &t.Track, &t.TrackTotal, &t.Disc,
		&t.DiscTotal, &t.Date, &t.OriginalDate, &t.Genre, &t.Composer, &t.Compilation, &t.MBAlbumID, &t.MBTrackID,
		&t.MBReleaseTrackID, &t.MBReleaseGroupID, &t.MBArtistID, &t.MBAlbumArtistID, &t.ISRC, &t.Barcode, &t.Codec,
		&t.SampleRate, &t.Bits, &t.Channels, &t.Bitrate, &t.Duration, &t.HasArt, &t.HasLyrics, &trackGain, &albumGain)
	if trackGain.Valid {
		t.TrackGain = &trackGain.Float64
	}
	if albumGain.Valid {
		t.AlbumGain = &albumGain.Float64
	}
	return t, err
}

// MusicTrack is an audio file's stored tags (sql.ErrNoRows when it has none).
func (db *DB) MusicTrack(path string) (*models.MusicTrack, error) {
	return scanMusicTrack(db.mediaConn.QueryRow(`SELECT `+musicColumns+` FROM music_tracks WHERE path = ?`, path))
}

// ReplaceDiscTracks stores a CD image's tracks in place of those stored before (a sheet that changed
// may have fewer).
func (db *DB) ReplaceDiscTracks(sheet string, tracks []*models.MusicTrack) error {
	if _, err := db.mediaConn.Exec(`DELETE FROM music_tracks WHERE image = ?`, sheet); err != nil {
		return err
	}
	for _, t := range tracks {
		if err := db.SaveMusicTrack(t); err != nil {
			return err
		}
	}
	return nil
}

// MusicTracksUnder lists the tracks whose disk paths are under each of roots (a library's folders),
// with each file's media_items size and when it arrived (media_added), in path order. A CD image's
// tracks take its sheet's arrival, and their size is their audio's.
func (db *DB) MusicTracksUnder(roots []string) ([]models.MusicTrack, error) {
	var out []models.MusicTrack
	for _, root := range roots {
		lo, hi := under(root)
		rows, err := db.mediaConn.Query(`SELECT `+prefixed("t.", musicColumns)+`, t.recordings, t.image, COALESCE(m.size, 0),
			COALESCE(a.added_at, 0) FROM music_tracks t
			JOIN media_items m ON m.path = (CASE t.image WHEN '' THEN t.path ELSE t.image END)
			LEFT JOIN media_added a ON a.path = m.path WHERE t.path >= ? AND t.path < ? ORDER BY t.path`, lo, hi)
		if err != nil {
			return nil, err
		}
		for rows.Next() {
			var size, added int64
			var recordings, image string
			t, err := scanMusicTrack(scanAlso{rows, []any{&recordings, &image, &size, &added}})
			if err != nil {
				rows.Close()
				return nil, err
			}
			t.Size, t.AddedAt, t.Recordings = size, added, strings.Fields(recordings)
			if image != "" {
				t.Size = int64(t.Duration * cdimage.BytesPerSecond)
			}
			out = append(out, *t)
		}
		err = rows.Err()
		rows.Close()
		if err != nil {
			return nil, err
		}
	}
	return out, nil
}

// MusicVersion changes whenever music_tracks does (a save or a delete), so the music index can tell its
// cache is stale without reading the table.
func (db *DB) MusicVersion() int64 { return db.musicVersion.Load() }

// prefixed puts p before each column of a comma-separated list.
func prefixed(p, columns string) string {
	parts := strings.Split(columns, ",")
	for i, c := range parts {
		parts[i] = p + strings.TrimSpace(c)
	}
	return strings.Join(parts, ", ")
}

// scanAlso scans a row's leading columns into Scan's arguments and the rest into also.
type scanAlso struct {
	rows *sql.Rows
	also []any
}

func (s scanAlso) Scan(dest ...any) error { return s.rows.Scan(append(dest, s.also...)...) }

// PathSize is a file's disk path and size.
type PathSize struct {
	Path string
	Size int64
}

// ImagesUnder lists the image files the scanner recorded under each of roots (album covers).
func (db *DB) ImagesUnder(roots []string) ([]PathSize, error) {
	var out []PathSize
	for _, root := range roots {
		lo, hi := under(root)
		rows, err := db.mediaConn.Query(`SELECT path, size FROM media_items WHERE type = 'image' AND path >= ? AND path < ?`, lo, hi)
		if err != nil {
			return nil, err
		}
		for rows.Next() {
			var p PathSize
			if err := rows.Scan(&p.Path, &p.Size); err != nil {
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
