package database

import (
	"strings"
	"testing"
	"time"
)

// Records under a folder written through a symlink move to where it leads; one recorded at both
// keeps the record there, and a neighbour with the same start isn't touched.
func TestMoveDiskPaths(t *testing.T) {
	db := testDB(t)
	for _, p := range []string{"/w/a.mkv", "/w/b.mkv", "/r/b.mkv", "/wx/c.mkv"} {
		saveVideo(t, db, p)
		recordAdded(db.mediaConn, p, time.Now()) // the files aren't on disk to be dated
	}
	n, err := db.MoveDiskPaths("/w", "/r")
	if err != nil || n != 1 {
		t.Fatalf("moved %d: %v", n, err)
	}
	for p, want := range map[string]bool{"/r/a.mkv": true, "/r/b.mkv": true, "/wx/c.mkv": true, "/w/a.mkv": false, "/w/b.mkv": false} {
		if _, err := db.GetMediaItem(p); (err == nil) != want {
			t.Errorf("%s recorded: %v, want %v", p, err == nil, want)
		}
		var added int
		db.mediaConn.QueryRow(`SELECT COUNT(*) FROM media_added WHERE path = ?`, p).Scan(&added)
		if (added == 1) != want {
			t.Errorf("%s in media_added: %d", p, added)
		}
	}
}

func TestRekeyItems(t *testing.T) {
	db := testDB(t)
	saveVideo(t, db, "/r/a.mkv")
	saveVideo(t, db, "/r/b.mkv")
	saveVideo(t, db, "/gone/c.mkv")
	hash := func(path string) (h, thumb string) {
		db.mediaConn.QueryRow(`SELECT path_hash, COALESCE(thumbnail_url, '') FROM media_items WHERE path = ?`, path).Scan(&h, &thumb)
		return
	}
	oldKey, _ := hash("/r/a.mkv")
	db.mediaConn.Exec(`UPDATE media_items SET thumbnail_url = ? WHERE path = ?`,
		"/thumbnails/"+oldKey[:1]+"/"+oldKey[1:2]+"/"+oldKey+".jpg?v=1", "/r/a.mkv")
	newKey := strings.Repeat("ab", 32)
	keys, err := db.RekeyItems(func(path string) string {
		switch path {
		case "/r/a.mkv":
			return newKey
		case "/gone/c.mkv":
			return "" // in no library
		}
		h, _ := hash(path)
		return h
	})
	if err != nil || len(keys) != 1 || keys[0].Old != oldKey || keys[0].New != newKey {
		t.Fatalf("keys %+v: %v", keys, err)
	}
	if h, thumb := hash("/r/a.mkv"); h != newKey || thumb != "/thumbnails/a/b/"+newKey+".jpg?v=1" {
		t.Errorf("item %q %q", h, thumb)
	}
}

// Progress moved to a path the user has progress at too keeps the newer of the two; what belongs to
// the library itself stays when the files moved to another library.
func TestMoveClientPathsAcross(t *testing.T) {
	db := testDB(t)
	for _, r := range []struct {
		user     int64
		path     string
		position float64
		at       int64
	}{{1, "p/x.mkv", 10, 100}, {1, "pm/x.mkv", 20, 200}, {2, "p/x.mkv", 30, 300}, {2, "pm/x.mkv", 40, 50}, {3, "p/x.mkv", 50, 100}} {
		if _, err := db.userConn.Exec(`INSERT INTO playback (user_id, path, position, updated_at) VALUES (?, ?, ?, ?)`, r.user, r.path, r.position, r.at); err != nil {
			t.Fatal(err)
		}
	}
	db.mediaConn.Exec(`INSERT INTO metadata_folders (library_id, folder_path, kind, query_key) VALUES ('p', 'p/x.mkv', 'movie', 'x')`)
	n, err := db.MoveClientPathsAcross("p", func(old string) (string, bool) { return "pm" + old[1:], true })
	if err != nil || n != 1 {
		t.Fatalf("moved %d: %v", n, err)
	}
	for user, want := range map[int64]float64{1: 20, 2: 30, 3: 50} {
		var pos float64
		if err := db.userConn.QueryRow(`SELECT position FROM playback WHERE user_id = ? AND path = 'pm/x.mkv'`, user).Scan(&pos); err != nil || pos != want {
			t.Errorf("user %d at %v (%v), want %v", user, pos, err, want)
		}
	}
	var left int
	db.userConn.QueryRow(`SELECT COUNT(*) FROM playback WHERE path = 'p/x.mkv'`).Scan(&left)
	db.mediaConn.QueryRow(`SELECT COUNT(*) FROM metadata_folders WHERE folder_path = 'p/x.mkv'`).Scan(&n)
	if left != 0 || n != 1 {
		t.Errorf("%d progress left at p/x.mkv, %d title folders (want 0, 1)", left, n)
	}
}
