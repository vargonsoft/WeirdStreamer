package metadata

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/weirdstreamer/server/internal/config"
)

// AcoustID's lookup (docs/MUSIC.md, Sources): a file's fingerprint and length in, the MusicBrainz
// recordings it's of (and their releases) out. Its application key is config.yml's metadata.acoustidKey
// (config.example.yml has Weird Streamer's), and from 2027 it also wants the server owner's user key,
// metadata.acoustidUserKey. Both go in headers, which don't end up in logs as URLs do. Three requests a
// second.

const acoustIDAPI = "https://api.acoustid.org/v2/lookup"

// AcoustIDClient asks AcoustID, keeping to its rate.
type AcoustIDClient struct {
	http  *http.Client
	base  string
	mu    sync.Mutex
	next  time.Time
	stats RequestStats
}

// Stats is the client's counts so far.
func (c *AcoustIDClient) Stats() RequestStats {
	c.mu.Lock()
	defer c.mu.Unlock()
	st := c.stats
	st.Service = "AcoustID"
	return st
}

// AcoustID is the server's one client, so its requests share the rate.
var AcoustID = &AcoustIDClient{http: &http.Client{Timeout: 60 * time.Second}, base: acoustIDAPI}

// ErrAcoustIDKey: AcoustID refused the application key (wrong or not approved yet), or there's none.
var ErrAcoustIDKey = errors.New("AcoustID refused the application key (config.yml's metadata.acoustidKey): wrong, or not approved yet")

// ErrAcoustIDUserKey: AcoustID wants a user key (from 2027), or refused the one given.
var ErrAcoustIDUserKey = errors.New("AcoustID wants your user key, from acoustid.org/api-key, in config.yml's metadata.acoustidUserKey")

// errAcoustIDFingerprint: AcoustID turned the fingerprint down (error 3: a file of silence or too short).
var errAcoustIDFingerprint = errors.New("AcoustID: invalid fingerprint")

// AcoustIDResult is one fingerprint match: how sure AcoustID is (0 to 1) and the recordings it's of.
type AcoustIDResult struct {
	ID         string  `json:"id"`
	Score      float64 `json:"score"`
	Recordings []struct {
		ID       string `json:"id"`
		Title    string `json:"title,omitempty"`
		Releases []struct {
			ID          string `json:"id"`
			Title       string `json:"title,omitempty"`
			TrackCount  int    `json:"track_count,omitempty"`
			MediumCount int    `json:"medium_count,omitempty"`
		} `json:"releases,omitempty"`
	} `json:"recordings,omitempty"`
}

// AcoustIDKey is the key in use ("" when none is set).
func AcoustIDKey() string {
	if config.GlobalConfig == nil {
		return ""
	}
	return strings.TrimSpace(config.GlobalConfig.Metadata.AcoustIDKey)
}

func acoustIDUserKey() string {
	if config.GlobalConfig == nil {
		return ""
	}
	return strings.TrimSpace(config.GlobalConfig.Metadata.AcoustIDUserKey)
}

func (c *AcoustIDClient) wait(ctx context.Context) error {
	c.mu.Lock()
	at := time.Now()
	if c.next.After(at) {
		at = c.next
	}
	c.next = at.Add(400 * time.Millisecond) // a little under three a second
	c.mu.Unlock()
	select {
	case <-time.After(time.Until(at)):
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

// Lookup asks AcoustID which recordings a fingerprint (compressed, base64) of a file seconds long is
// of, with each recording's releases.
func (c *AcoustIDClient) Lookup(ctx context.Context, fingerprint string, seconds float64) ([]AcoustIDResult, error) {
	key := AcoustIDKey()
	if key == "" {
		return nil, ErrAcoustIDKey
	}
	form := url.Values{"format": {"json"}, "meta": {"recordings releases"},
		"duration": {strconv.Itoa(int(seconds + 0.5))}, "fingerprint": {fingerprint}}
	for try := 0; ; try++ {
		if err := c.wait(ctx); err != nil {
			return nil, err
		}
		req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.base, strings.NewReader(form.Encode()))
		if err != nil {
			return nil, err
		}
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		req.Header.Set("User-Agent", mbAgent)
		req.Header.Set("Acoustid-App-Key", key)
		if user := acoustIDUserKey(); user != "" {
			req.Header.Set("Acoustid-User-Key", user)
		}
		sent := time.Now()
		resp, err := c.http.Do(req)
		if err != nil {
			c.count(time.Since(sent), false)
			return nil, err
		}
		body, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
		resp.Body.Close()
		c.count(time.Since(sent), resp.StatusCode != http.StatusOK)
		if err != nil {
			return nil, err
		}
		var reply struct {
			Status  string           `json:"status"`
			Results []AcoustIDResult `json:"results"`
			Error   struct {
				Code    int    `json:"code"`
				Message string `json:"message"`
			} `json:"error"`
		}
		jsonErr := json.Unmarshal(body, &reply)
		switch {
		case resp.StatusCode == http.StatusOK && jsonErr == nil && reply.Status == "ok":
			return reply.Results, nil
		case reply.Error.Code == 3:
			return nil, errAcoustIDFingerprint
		case reply.Error.Code == 4 || reply.Error.Code == 5: // invalid or missing key
			return nil, ErrAcoustIDKey
		case reply.Error.Code == 21 || reply.Error.Code == 6: // user key required, or invalid
			return nil, ErrAcoustIDUserKey
		case (resp.StatusCode == http.StatusServiceUnavailable || resp.StatusCode == http.StatusTooManyRequests ||
			resp.StatusCode == http.StatusBadGateway || resp.StatusCode == http.StatusGatewayTimeout ||
			reply.Error.Code == 14) && try < 5:
			c.mu.Lock()
			c.next = time.Now().Add(time.Duration(2<<try) * time.Second)
			c.mu.Unlock()
			continue
		case reply.Error.Message != "":
			return nil, fmt.Errorf("AcoustID: %s", reply.Error.Message)
		default:
			return nil, fmt.Errorf("AcoustID: %s", resp.Status)
		}
	}
}

// count adds a request and its answer time to the counts.
func (c *AcoustIDClient) count(took time.Duration, refused bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.stats.add(took, refused)
}
