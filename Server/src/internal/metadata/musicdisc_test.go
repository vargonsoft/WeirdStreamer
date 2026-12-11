package metadata

import (
	"testing"

	"github.com/weirdstreamer/server/internal/cdimage"
	"github.com/weirdstreamer/server/internal/models"
)

func TestChooseDiscRelease(t *testing.T) {
	disc := &cdimage.Disc{Sectors: 1000, Tracks: []cdimage.Track{{Number: 1, ISRC: "USAAA0000001"}}}
	release := func(id, country, date, barcode string, isrc bool) models.MBRelease {
		r := models.MBRelease{ID: id, Country: country, Date: date, Barcode: barcode}
		var tr models.MBTrack
		if isrc {
			tr.Recording.ISRCs = []string{"USAAA0000001"}
		}
		r.Media = []models.MBMedium{{Position: 1, Tracks: []models.MBTrack{tr}}}
		return r
	}
	pick := func(rs ...models.MBRelease) string { return ChooseDiscRelease(rs, []*cdimage.Disc{disc}).ID }

	// Earliest without anything else; a US one before it
	if id := pick(release("later", "GB", "1995", "", false), release("early", "GB", "1988", "", false)); id != "early" {
		t.Errorf("chose %s, not the earliest", id)
	}
	if id := pick(release("gb", "GB", "1988", "", false), release("us", "US", "1991", "", false)); id != "us" {
		t.Errorf("chose %s, not the US release", id)
	}
	// ISRCs before the country, the barcode before ISRCs
	if id := pick(release("us", "US", "1988", "", false), release("isrc", "MX", "1991", "", true)); id != "isrc" {
		t.Errorf("chose %s, not the one with the ISRC", id)
	}
	disc.Catalog = "0078221802420"
	if id := pick(release("isrc", "US", "1988", "", true), release("barcode", "MX", "1991", "078221802420", false)); id != "barcode" {
		t.Errorf("chose %s, not the barcode's", id)
	}
}
