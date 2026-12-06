package shares

import "testing"

func TestParseMountsUnescapes(t *testing.T) {
	m := parseMounts("server:/v /nfs/my\\040video nfs4 rw 0 0\n/dev/sda1 / ext4 rw 0 0\n")
	if !m["/nfs/my video"] || m["/"] {
		t.Fatalf("got %v", m)
	}
}
