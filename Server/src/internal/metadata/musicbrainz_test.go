package metadata

import "testing"

func TestLuceneEscape(t *testing.T) {
	for in, want := range map[string]string{
		"20th Century Masters - The Millennium Collection: The Best of ABBA": "20th Century Masters The Millennium Collection The Best of ABBA",
		`AC/DC "Live"`: "AC DC Live",
		"Violator":     "Violator",
		"LOVE AND WAR": "LOVE and WAR",
	} {
		if got := luceneEscape(in); got != want {
			t.Errorf("luceneEscape(%q) = %q, want %q", in, got, want)
		}
	}
}
