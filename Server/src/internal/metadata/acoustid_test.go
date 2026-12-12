package metadata

import (
	"context"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/weirdstreamer/server/internal/config"
)

// A fingerprint AcoustID turns down is that track's problem, told apart from a refused key.
func TestAcoustIDInvalidFingerprint(t *testing.T) {
	prev := config.GlobalConfig
	t.Cleanup(func() { config.GlobalConfig = prev })
	config.GlobalConfig = &config.Config{}
	config.GlobalConfig.Metadata.AcoustIDKey = "key"
	code := "3"
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusBadRequest)
		w.Write([]byte(`{"error": {"code": ` + code + `, "message": "x"}, "status": "error"}`))
	}))
	defer srv.Close()
	c := &AcoustIDClient{http: srv.Client(), base: srv.URL}
	if _, err := c.Lookup(context.Background(), "AQAA", 100); err != errAcoustIDFingerprint {
		t.Errorf("code 3: %v", err)
	}
	code = "4"
	if _, err := c.Lookup(context.Background(), "AQAA", 100); err != ErrAcoustIDKey {
		t.Errorf("code 4: %v", err)
	}
}
