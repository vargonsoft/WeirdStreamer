package media

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strings"

	"github.com/weirdstreamer/server/internal/config"
)

// scaledPicture writes src's first picture (an image file, or an audio file's embedded picture: its
// attached_pic stream) to out as a JPEG at most size pixels across.
func scaledPicture(src, out string, size int) error {
	scale := fmt.Sprintf("scale='min(%d,iw)':'min(%d,ih)':force_original_aspect_ratio=decrease", size, size)
	cmd := backgroundCommand(context.Background(), "ffmpeg", "-v", "error", "-y", "-i", src, "-an", "-map", "0:v:0",
		"-frames:v", "1", "-vf", scale, "-q:v", "3", "-f", "image2", "-c:v", "mjpeg", out)
	if msg, err := cmd.CombinedOutput(); err != nil {
		return fmt.Errorf("no picture: %v %s", err, strings.TrimSpace(string(msg)))
	}
	if info, err := os.Stat(out); err != nil || info.Size() < 512 {
		return fmt.Errorf("no picture")
	}
	return nil
}

// embeddedPicture is an audio file's embedded picture as a JPEG (its thumbnail).
func embeddedPicture(src, out string, size int) error { return scaledPicture(src, out, size) }

// coverNames are an album folder's picture files, best first (by name without extension, any case).
var coverNames = []string{"cover", "folder", "front", "album", "albumart", "thumbnail"}

// CoverRank says how good an image file is as its folder's album cover (lower is better), -1 when its
// name isn't a cover's. Windows Media Player's AlbumArt_{…}_Large.jpg counts after the others.
func CoverRank(path string) int {
	name := strings.ToLower(strings.TrimSuffix(filepath.Base(path), filepath.Ext(path)))
	if r := slices.Index(coverNames, name); r >= 0 {
		return r
	}
	if strings.HasPrefix(name, "albumart_") && strings.HasSuffix(name, "_large") {
		return len(coverNames)
	}
	return -1
}

// CoverSizes are the sizes album covers are made in: grids, and the album page and player.
var CoverSizes = []int{300, 600, 1200}

// MusicCover is the album's cover at size pixels across (one of CoverSizes), made once from its
// picture into the artwork folder (music/<id[:2]>/<id>-<version>-<size>.jpg).
func MusicCover(a *MusicAlbum, size int) (string, error) {
	if a.Cover == "" {
		return "", os.ErrNotExist
	}
	return sizedMusicPicture(a.Cover, a.ID, a.CoverVersion, size)
}

// MusicArtistPhoto is the artist's photo at size pixels across, made as album covers are.
func MusicArtistPhoto(ar *MusicArtist, size int) (string, error) {
	if ar.Photo == "" {
		return "", os.ErrNotExist
	}
	return sizedMusicPicture(ar.Photo, ar.ID, ar.PhotoVersion, size)
}

// ArtistPhotoFile is where a photo found online for the artist with this MusicBrainz ID is kept ("" without an
// artwork folder).
func ArtistPhotoFile(mbid string) string {
	dir := config.GlobalConfig.Media.ArtworkPath
	if dir == "" || !isMBID(mbid) {
		return ""
	}
	return filepath.Join(dir, "music", "artist", mbid+".jpg")
}

// sizedMusicPicture is picture (an album's cover or an artist's photo, id) at size pixels across, made once.
func sizedMusicPicture(picture, id, version string, size int) (string, error) {
	if !slices.Contains(CoverSizes, size) {
		size = CoverSizes[0]
	}
	out := filepath.Join(config.GlobalConfig.Media.ArtworkPath, "music", id[:2],
		fmt.Sprintf("%s-%s-%d.jpg", id, version, size))
	if info, err := os.Stat(out); err == nil && info.Size() > 0 {
		return out, nil
	}
	if !Answers(picture) {
		return "", ErrNotAnswering
	}
	if err := os.MkdirAll(filepath.Dir(out), 0o700); err != nil {
		return "", err
	}
	part := partPath(out)
	if err := scaledPicture(picture, part, size); err != nil {
		os.Remove(part)
		return "", err
	}
	return out, finishPart(out)
}
