package media

import (
	"os"
	"path/filepath"
	"testing"

	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/models"
)

func TestParseAudioProbe(t *testing.T) {
	out := []byte(`{"streams":[
		{"codec_type":"audio","codec_name":"flac","sample_rate":"96000","channels":2,"bits_per_raw_sample":"24","sample_fmt":"s32"},
		{"codec_type":"video","codec_name":"mjpeg","disposition":{"attached_pic":1}}],
	 "format":{"duration":"201.5","bit_rate":"2500000","tags":{
		"TITLE":"Lost in Love","ARTIST":"Air Supply","ALBUM":"Greatest Hits","album_artist":"Air Supply",
		"track":"1/12","disc":"1/2","DATE":"1983-08-01T07:00:00Z","GENRE":"Pop; Soft Rock",
		"MUSICBRAINZ_ALBUMID":"abc","MusicBrainz Artist Id":"a1;a2","REPLAYGAIN_TRACK_GAIN":"-6.54 dB",
		"UNSYNCEDLYRICS":"la la"}}}`)
	tr, err := parseAudioProbe("/m/Air Supply/Greatest Hits/01 - Lost in Love.flac", out)
	if err != nil {
		t.Fatal(err)
	}
	if tr.Title != "Lost in Love" || tr.Artist != "Air Supply" || tr.Album != "Greatest Hits" || tr.AlbumArtist != "Air Supply" {
		t.Errorf("names: %+v", tr)
	}
	if tr.Track != 1 || tr.TrackTotal != 12 || tr.Disc != 1 || tr.DiscTotal != 2 || tr.Date != "1983-08-01" {
		t.Errorf("numbers: %+v", tr)
	}
	if tr.MBAlbumID != "abc" || tr.MBArtistID != "a1" || tr.TrackGain == nil || *tr.TrackGain != -6.54 {
		t.Errorf("ids: %+v", tr)
	}
	if !tr.HasArt || !tr.HasLyrics || tr.Bits != 24 || tr.SampleRate != 96000 {
		t.Errorf("stream: %+v", tr)
	}
	if f := AudioFormat(tr); f != "FLAC · 24/96" {
		t.Errorf("format %q", f)
	}
	if g := SplitGenres(tr.Genre); len(g) != 2 || g[1] != "Soft Rock" {
		t.Errorf("genres %q", g)
	}
}

func TestFillFromName(t *testing.T) {
	for _, c := range []struct {
		path, title, artist, album string
		track                      int
	}{
		{"/m/Dan Fogelberg/Greatest Hits/Dan Fogelberg - Greatest Hits - 09 - Run For The Roses.wma", "Run For The Roses", "Dan Fogelberg", "Greatest Hits", 9},
		{"/m/x/Best of Roberta Flack/Roberta Flack-05-Will You Still Love Me Tomorrow.mp3", "Will You Still Love Me Tomorrow", "Roberta Flack", "Best of Roberta Flack", 5},
		{"/m/Depeche Mode/Violator/04 - Personal Jesus.mp3", "Personal Jesus", "", "Violator", 4},
		{"/m/Depeche Mode/Violator/CD2/04. Personal Jesus.mp3", "Personal Jesus", "", "Violator", 4},
		{"/m/Misc/They Might Be Giants - We Want A Rock.mp3", "We Want A Rock", "They Might Be Giants", "Misc", 0},
		{"/m/Pure 80's/Pure 80's-01-The Buggles-Video Killed the Radio Star.wma", "Video Killed the Radio Star", "The Buggles", "Pure 80's", 1},
	} {
		tr := &models.MusicTrack{Path: c.path}
		fillFromName(tr)
		if tr.Title != c.title || tr.Artist != c.artist || tr.Album != c.album || tr.Track != c.track {
			t.Errorf("%s: got %q / %q / %q #%d", c.path, tr.Title, tr.Artist, tr.Album, tr.Track)
		}
	}
}

func TestDiscOf(t *testing.T) {
	for _, c := range []struct {
		in, name string
		disc     int
	}{
		{"1962-1966 (Disc 2)", "1962-1966", 2}, {"Believe in Your Faith (CD1)", "Believe in Your Faith", 1},
		{"Depeche Mode 101 (Disc B)", "Depeche Mode 101", 2}, {"Concert In the Park - Disc 1", "Concert In the Park", 1},
		{"The Wall (disc 2)", "The Wall", 2}, {"Greatest Hits", "Greatest Hits", 0}, {"CD1", "CD1", 0},
	} {
		if name, disc, _ := discOf(c.in); name != c.name || disc != c.disc {
			t.Errorf("%q: %q %d", c.in, name, disc)
		}
	}
}

func TestBuildMusicIndex(t *testing.T) {
	tracks := []models.MusicTrack{
		{Path: "/m/AS/GH/CD1/01.flac", Title: "a", Artist: "Air Supply", Album: "Greatest Hits", Disc: 1, Track: 1, Date: "1983", HasArt: true},
		{Path: "/m/AS/GH/CD2/01.flac", Title: "b", Artist: "Air Supply", Album: "Greatest Hits", Disc: 2, Track: 1, Genre: "Pop"},
		{Path: "/m/AS/GH/CD1/02.flac", Title: "c", Artist: "Air Supply", Album: "Greatest Hits", Disc: 1, Track: 2},
		{Path: "/m/Mix/1.mp3", Title: "x", Artist: "A", Album: "Mix", Genre: "Pop"},
		{Path: "/m/Mix/2.mp3", Title: "y", Artist: "B", Album: "Mix"},
		{Path: "/m/The Beatles/Help/1.mp3", Title: "Help", Artist: "The Beatles", Album: "Help!", OriginalDate: "1965"},
	}
	x := BuildMusicIndex(tracks, []database.PathSize{{Path: "/m/AS/GH/folder.jpg", Size: 10}, {Path: "/m/AS/GH/CD1/Cover.JPG", Size: 20}, {Path: "/m/Mix/back.jpg"}}, nil, nil)
	if len(x.Albums) != 3 {
		t.Fatalf("%d albums", len(x.Albums))
	}
	gh := x.AlbumOf("/m/AS/GH/CD2/01.flac")
	if gh == nil || len(gh.Tracks) != 3 || gh.Tracks[1].Title != "c" || gh.Tracks[2].Title != "b" {
		t.Fatalf("disc folders: %+v", gh)
	}
	if gh.Cover != "/m/AS/GH/CD1/Cover.JPG" || gh.Year != 1983 || gh.Artist != "Air Supply" {
		t.Errorf("album: %+v", gh)
	}
	mix := x.AlbumOf("/m/Mix/1.mp3")
	if mix.Artist != VariousArtists || !mix.Compilation || mix.Cover != "" {
		t.Errorf("mix: %+v", mix)
	}
	// Artists sort without "The"; Various Artists among them
	if len(x.Artists) != 3 || x.Artists[0].Name != "Air Supply" || x.Artists[1].Name != "The Beatles" {
		t.Errorf("artists %v %v", x.Artists[0].Name, x.Artists[1].Name)
	}
	if len(x.Genres) != 1 || len(x.Genres[0].Albums) != 2 {
		t.Errorf("genres %+v", x.Genres)
	}
	if x.Album(gh.ID) != gh || BuildMusicIndex(tracks, nil, nil, nil).AlbumOf("/m/AS/GH/CD1/01.flac").ID != gh.ID {
		t.Error("IDs aren't stable")
	}
}

func TestPlaceholderTag(t *testing.T) {
	for v, want := range map[string]bool{"artist": true, "Unknown Artist": true, "Track 01": true, "track": false,
		"Tracks": false, "The Artist": false, "Various Artists": false, "-": true} {
		if got := placeholderTag(v); got != want {
			t.Errorf("placeholderTag(%q) = %v, want %v", v, got, want)
		}
	}
}

func TestSortName(t *testing.T) {
	for name, want := range map[string]string{
		"“Weird Al” Yankovic": "weird al” yankovic",
		"'Weird Al'":          "weird al'",
		"The Beatles":         "beatles",
		"A Flock of Seagulls": "flock of seagulls",
		"An Evening With":     "evening with",
		"The 'Burbs":          "burbs",
		"(What's the Story)":  "what's the story)",
		"A-ha":                "a-ha",
		"...":                 "...",
		"10,000 Maniacs":      "10,000 maniacs",
		"Theatre of Tragedy":  "theatre of tragedy",
	} {
		if got := SortName(name); got != want {
			t.Errorf("%q: %q, want %q", name, got, want)
		}
	}
}

// An artist's MusicBrainz ID comes from their albums' tags; their photo from an artist.jpg in their folder,
// else the one found online for that ID.
func TestArtistPhotos(t *testing.T) {
	const depeche = "8538e728-ca0b-4321-b7e5-cff6565dd4c0"
	dir := t.TempDir()
	found := filepath.Join(dir, depeche+".jpg")
	os.WriteFile(found, []byte("jpeg"), 0o600)
	tracks := []models.MusicTrack{
		{Path: "/m/Depeche Mode/Violator/01.flac", Album: "Violator", AlbumArtist: "Depeche Mode", MBAlbumArtistID: depeche},
		{Path: "/m/Depeche Mode/101/01.flac", Album: "101", AlbumArtist: "Depeche Mode", MBAlbumArtistID: depeche},
		{Path: "/m/Erasure/Wild/01.flac", Album: "Wild!", AlbumArtist: "Erasure", MBAlbumArtistID: "x/y"},
		{Path: "/m/Yazoo/Upstairs/01.flac", Album: "Upstairs", AlbumArtist: "Yazoo"},
	}
	images := []database.PathSize{{Path: "/m/Yazoo/artist.jpg", Size: 5}}
	photos := map[string]database.ArtistPhoto{depeche: {MBID: depeche, Source: "commons", File: found, Credit: "Photo: x"}}
	x := BuildMusicIndex(tracks, images, nil, photos)
	byName := map[string]*MusicArtist{}
	for _, ar := range x.Artists {
		byName[ar.Name] = ar
	}
	if ar := byName["Depeche Mode"]; ar.MBID != depeche || ar.Photo != found || ar.PhotoCredit != "Photo: x" {
		t.Errorf("Depeche Mode: %+v", ar)
	}
	if ar := byName["Erasure"]; ar.MBID != "" || ar.Photo != "" {
		t.Errorf("Erasure (two IDs in a tag): %+v", ar)
	}
	if ar := byName["Yazoo"]; ar.Photo != "/m/Yazoo/artist.jpg" {
		t.Errorf("Yazoo's folder picture: %+v", ar)
	}
}
