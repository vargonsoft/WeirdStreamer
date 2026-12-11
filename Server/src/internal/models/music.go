package models

// MusicTrack is an audio file's tags and stream as the scanner read them (database's music_tracks;
// docs/MUSIC.md). Path is the disk path; Size and AddedAt come from media_items and media_added.
type MusicTrack struct {
	Path             string
	Title            string
	Artist           string
	Album            string
	AlbumArtist      string
	Track            int
	TrackTotal       int
	Disc             int
	DiscTotal        int
	Date             string // as tagged: "1988", "1988-06-14"
	OriginalDate     string
	Genre            string // the tag as it is; several are split by ";" or "/" where they're used
	Composer         string
	Compilation      bool
	MBAlbumID        string // MusicBrainz release
	MBTrackID        string // MusicBrainz recording
	MBReleaseTrackID string
	MBReleaseGroupID string
	MBArtistID       string
	MBAlbumArtistID  string
	ISRC             string
	Barcode          string
	Codec            string // ffprobe's codec_name: "flac", "mp3", "aac", "alac", "opus"…
	SampleRate       int
	Bits             int // bits per sample of lossless formats; 0 for lossy
	Channels         int
	Bitrate          int // bits a second
	Duration         float64
	Recordings       []string // MusicBrainz recordings AcoustID found for the file's fingerprint (not a tag)
	HasArt           bool     // an embedded picture (an attached_pic stream)
	HasLyrics        bool     // lyrics in the tags
	TrackGain        *float64
	AlbumGain        *float64

	Size    int64
	AddedAt int64
}
