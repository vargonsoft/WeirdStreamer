package metadata

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestFanartPhoto(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.URL.Query().Get("api_key") != "k":
			w.WriteHeader(http.StatusUnauthorized)
		case strings.HasSuffix(r.URL.Path, "/none"):
			w.WriteHeader(http.StatusNotFound)
		default:
			w.Write([]byte(`{"artistthumb":[{"url":"https://assets.fanart.tv/a.jpg","likes":"2"},{"url":"https://assets.fanart.tv/b.jpg","likes":"7"}]}`))
		}
	}))
	defer srv.Close()
	prev := fanartAPI
	fanartAPI = srv.URL + "/"
	t.Cleanup(func() { fanartAPI = prev })
	ctx := context.Background()
	if u, err := fanartPhoto(ctx, "k", "some"); err != nil || u != "https://assets.fanart.tv/b.jpg" {
		t.Errorf("best liked: %q %v", u, err)
	}
	if u, err := fanartPhoto(ctx, "k", "none"); err != nil || u != "" {
		t.Errorf("none: %q %v", u, err)
	}
	_, err := fanartPhoto(ctx, "wrong", "some")
	if err == nil || strings.Contains(err.Error(), "wrong") {
		t.Errorf("refused key: %v (the key must not show)", err)
	}
}

func TestCommonsCredit(t *testing.T) {
	author := plainText(`<a href="//commons.wikimedia.org/wiki/User:Jane">Jane&nbsp;Doe</a>`)
	if got := commonsCredit(author, "CC BY-SA 4.0"); got != "Photo: Jane Doe, CC BY-SA 4.0, Wikimedia Commons" {
		t.Errorf("credit: %q", got)
	}
	if got := commonsCredit("", "Public domain"); got != "Photo: Public domain, Wikimedia Commons" {
		t.Errorf("no author: %q", got)
	}
}
