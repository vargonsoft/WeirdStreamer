package handlers

import (
	"net/http/httptest"
	"testing"
)

func TestSpeedTest(t *testing.T) {
	w := httptest.NewRecorder()
	SpeedTest(w, httptest.NewRequest("GET", "/api/media/speed", nil))
	if w.Code != 200 || w.Body.Len() != speedTestSize || w.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("got %d, %d bytes, %v", w.Code, w.Body.Len(), w.Header())
	}
}
