package media

import (
	"fmt"
	"path/filepath"
	"strings"

	"github.com/weirdstreamer/server/internal/cdimage"
	"github.com/weirdstreamer/server/internal/models"
)

// CDCodec is a CD image's tracks' codec: 16-bit stereo at 44.1 kHz, read out of the image and sent as
// FLAC (docs/MUSIC.md, "CD images").
const CDCodec = "cdda"

// CDTracks are a CD image's tracks as the scanner stores them, each at cdimage.TrackPath. Images have
// no tags (no CD-TEXT seen yet): a cue's TITLE and PERFORMER are used, else the sheet's name ("Artist -
// Album", "Artist - Album - Disc 2"), and the tracks are "Track 1"… until MusicBrainz names them by the
// disc's ID.
func CDTracks(sheet string) ([]*models.MusicTrack, *cdimage.Disc, error) {
	d, err := cdimage.Load(sheet)
	if err != nil {
		return nil, nil, err
	}
	if _, err := d.BigEndian(); err != nil { // read now, so the first play doesn't wait for it
		return nil, nil, err
	}
	artist, album := cdNames(sheet)
	if d.Title != "" {
		album = d.Title
	}
	if d.Performer != "" {
		artist = d.Performer
	}
	out := make([]*models.MusicTrack, 0, len(d.Tracks))
	for _, t := range d.Tracks {
		tr := &models.MusicTrack{
			Path:        cdimage.TrackPath(sheet, t.Number),
			Title:       t.Title,
			Artist:      t.Performer,
			Album:       album,
			AlbumArtist: artist,
			Track:       t.Number,
			TrackTotal:  len(d.Tracks),
			ISRC:        t.ISRC,
			Barcode:     d.Catalog,
			Codec:       CDCodec,
			SampleRate:  cdimage.SampleRate,
			Bits:        16,
			Channels:    2,
			Bitrate:     cdimage.BytesPerSecond * 8,
			Duration:    t.Seconds(),
		}
		if tr.Title == "" {
			tr.Title = fmt.Sprintf("Track %d", t.Number)
		}
		if tr.Artist == "" {
			tr.Artist = artist
		}
		out = append(out, tr)
	}
	return out, d, nil
}

// cdExt is a CD image's sheet's extension, "" for anything else: an image stands for an album's folder,
// named without it.
func cdExt(path string) string {
	if cdimage.IsSheet(path) {
		return filepath.Ext(path)
	}
	return ""
}

// cdNames reads an image's artist and album from its sheet's name: "Air Supply - Greatest Hits" is
// both, "Animaniacs" only the album. A disc's suffix stays on the album ("Substance - Disc 1"): the
// music index joins the discs.
func cdNames(sheet string) (string, string) {
	name := strings.TrimSpace(strings.TrimSuffix(filepath.Base(sheet), filepath.Ext(sheet)))
	artist, album, ok := strings.Cut(name, " - ")
	if !ok {
		return "", name
	}
	if _, _, disc := discOf(name); disc && !strings.Contains(album, " - ") {
		return "", name // "Album - Disc 2": no artist
	}
	artist = strings.TrimSpace(artist)
	if strings.EqualFold(artist, "Various") {
		artist = VariousArtists
	}
	return artist, strings.TrimSpace(album)
}
