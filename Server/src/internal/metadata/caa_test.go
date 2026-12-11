package metadata

import (
	"encoding/json"
	"testing"
)

// The Cover Art Archive sends a picture's ID as a number for some releases and a string for others.
func TestCAAImageIDNumberOrString(t *testing.T) {
	var reply struct {
		Images []CAAImage `json:"images"`
	}
	if err := json.Unmarshal([]byte(`{"images":[{"id":12345678901},{"id":"42"}]}`), &reply); err != nil {
		t.Fatal(err)
	}
	if reply.Images[0].ID != "12345678901" || reply.Images[1].ID != "42" {
		t.Fatalf("IDs %q, %q", reply.Images[0].ID, reply.Images[1].ID)
	}
}
