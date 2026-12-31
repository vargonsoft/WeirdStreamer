package database

import "github.com/weirdstreamer/server/internal/models"

// RandomPictures gives up to limit photos and videos with a thumbnail under root, picked at random (path, name,
// type and thumbnail only). Pictures named for their folder's icon or an album's cover aren't photos.
func (db *DB) RandomPictures(root string, limit int) ([]models.MediaItem, error) {
	lo, hi := under(root)
	rows, err := db.mediaConn.Query(`SELECT path, name, type, thumbnail_url FROM media_items
		WHERE path >= ? AND path < ? AND +type IN ('image', 'video') AND thumbnail_url != ''
			AND NOT (type = 'image' AND (lower(name) LIKE 'thumbnail.%' OR lower(name) LIKE 'cover.%'
				OR lower(name) LIKE 'folder.%' OR lower(name) LIKE 'poster.%'))
		ORDER BY random() LIMIT ?`, lo, hi, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []models.MediaItem
	for rows.Next() {
		var m models.MediaItem
		if err := rows.Scan(&m.Path, &m.Name, &m.Type, &m.ThumbnailURL); err != nil {
			return nil, err
		}
		out = append(out, m)
	}
	return out, rows.Err()
}
