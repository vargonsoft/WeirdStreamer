package handlers

import (
	"encoding/json"
	"net/http"
	"strings"

	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/media"
	"github.com/weirdstreamer/server/internal/metadata"
	"github.com/weirdstreamer/server/internal/models"
)

// The music Fix dialog (admins; docs/MUSIC.md, Fix dialog): an album's match and its files' own tags,
// MusicBrainz searches, a release group's other releases, the Cover Art Archive's pictures, and
// saving a match by hand.

type musicReleaseJSON struct {
	ID         string  `json:"id"`
	Title      string  `json:"title"`
	Artist     string  `json:"artist"`
	Date       string  `json:"date,omitempty"`
	Country    string  `json:"country,omitempty"`
	Label      string  `json:"label,omitempty"`
	Formats    string  `json:"formats,omitempty"`
	TrackCount int     `json:"track_count"`
	Status     string  `json:"status,omitempty"`
	Note       string  `json:"note,omitempty"` // MusicBrainz's disambiguation ("deluxe edition")
	GroupID    string  `json:"group_id,omitempty"`
	Score      float64 `json:"score"` // against the album's files, 0 to 1; -1 not scored
	Cover      string  `json:"cover,omitempty"`
}

func releaseJSON(r *models.MBRelease, score float64) musicReleaseJSON {
	j := musicReleaseJSON{ID: r.ID, Title: r.Title, Artist: models.Credit(r.ArtistCredit), Date: r.Date,
		Country: r.Country, Label: r.Label(), Formats: r.Formats(), TrackCount: r.TrackTotal(), Status: r.Status,
		Note: r.Disambiguation, GroupID: r.ReleaseGroup.ID, Score: score}
	if r.CoverArtArchive.Front || r.CoverArtArchive.Count > 0 || r.Media == nil {
		// Search results don't say whether there's art: the picture is tried, and hidden if missing
		j.Cover = "https://coverartarchive.org/release/" + r.ID + "/front-250"
	}
	return j
}

// musicMatchAlbum finds the request's album (lib=, id=) for an admin.
func (h *MediaHandler) musicMatchAlbum(w http.ResponseWriter, r *http.Request) (*musicRequest, *media.MusicAlbum, bool) {
	if !isAdmin(w, r) {
		return nil, nil, false
	}
	m, ok := h.musicLibrary(w, r)
	if !ok {
		return nil, nil, false
	}
	a := m.index.Album(r.URL.Query().Get("id"))
	if a == nil {
		respondError(w, http.StatusNotFound, "Album not found")
		return nil, nil, false
	}
	return m, a, true
}

// MusicMatch is an album's match and its files' own tags: GET /api/music/match?lib=&id=
func (h *MediaHandler) MusicMatch(w http.ResponseWriter, r *http.Request) {
	m, a, ok := h.musicMatchAlbum(w, r)
	if !ok {
		return
	}
	type tagTrack struct {
		Path     string  `json:"path"`
		Title    string  `json:"title"`
		Artist   string  `json:"artist,omitempty"`
		Disc     int     `json:"disc,omitempty"`
		Track    int     `json:"track,omitempty"`
		Duration float64 `json:"duration"`
		Release  string  `json:"release_title,omitempty"` // the release track it's paired with
	}
	body := map[string]any{"album": m.album(a), "search_album": a.TagTitle, "search_artist": ""}
	// The files' own tags, as stored (the index shows a matched album with the release's)
	tags := []tagTrack{}
	artists := map[string]int{}
	for _, t := range a.Tracks {
		stored, err := h.db.MusicTrack(t.Path)
		if err != nil || stored == nil {
			continue
		}
		media.CleanTags(stored)
		tags = append(tags, tagTrack{Path: clientPath(t.Path), Title: stored.Title, Artist: stored.Artist,
			Disc: stored.Disc, Track: stored.Track, Duration: stored.Duration})
		name := stored.AlbumArtist
		if name == "" {
			name = stored.Artist
		}
		if name != "" {
			artists[name]++
		}
	}
	best := 0
	for name, n := range artists {
		if n > best {
			body["search_artist"], best = name, n
		}
	}
	body["tags"] = tags
	matches, err := h.db.MusicMatches(m.lib.ID)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to read the match")
		return
	}
	if row, ok := matches[a.MatchKey()]; ok {
		match := map[string]any{"state": row.State, "by_hand": row.ByHand, "source": row.Source, "score": row.Score, "cover": row.Cover}
		if row.ReleaseID != "" {
			if rel, _, err := h.db.MusicRelease(row.ReleaseID); err == nil && rel != nil {
				match["release"] = releaseJSON(rel, row.Score)
				// Which release track each file is paired with
				all := media.ReleaseTracks(rel)
				stored := make([]*models.MusicTrack, len(a.Tracks))
				for i, t := range a.Tracks {
					stored[i], _ = h.db.MusicTrack(t.Path)
					if stored[i] == nil {
						stored[i] = t
					}
					media.CleanTags(stored[i])
				}
				for i, j := range media.PairTracks(stored, rel) {
					if j >= 0 && i < len(tags) {
						tags[i].Release = all[j].Title
					}
				}
			}
		}
		body["match"] = match
	}
	body["fingerprint"] = metadata.AcoustIDKey() != "" // Match by fingerprint is offered
	m.reply(w, body)
}

// MusicMatchSearch searches MusicBrainz for an album's release, scoring the likeliest against its files:
// GET /api/music/match/search?lib=&id=&album=&artist=
func (h *MediaHandler) MusicMatchSearch(w http.ResponseWriter, r *http.Request) {
	m, a, ok := h.musicMatchAlbum(w, r)
	if !ok {
		return
	}
	q := r.URL.Query()
	album, artist := strings.TrimSpace(q.Get("album")), strings.TrimSpace(q.Get("artist"))
	if album == "" {
		album = a.TagTitle
	}
	found, err := h.musicMatcher.Candidates(r.Context(), h.taggedAlbum(a), album, artist, 4)
	if err != nil {
		respondError(w, http.StatusBadGateway, "MusicBrainz didn't answer: "+err.Error())
		return
	}
	out := make([]musicReleaseJSON, 0, len(found))
	for _, c := range found {
		out = append(out, releaseJSON(c.Release, c.Score))
	}
	m.reply(w, map[string]any{"releases": out})
}

// MusicMatchFingerprint finds an album's release by its tracks' fingerprints on AcoustID, the releases
// they vote for scored by the share of the tracks they hold: GET /api/music/match/fingerprint?lib=&id=
// Tracks not fingerprinted yet are now (a second or so each).
func (h *MediaHandler) MusicMatchFingerprint(w http.ResponseWriter, r *http.Request) {
	m, a, ok := h.musicMatchAlbum(w, r)
	if !ok {
		return
	}
	found, err := h.musicMatcher.FingerprintCandidates(r.Context(), h.taggedAlbum(a), 5, nil)
	switch {
	case err == metadata.ErrAcoustIDKey || err == metadata.ErrAcoustIDUserKey:
		respondError(w, http.StatusServiceUnavailable, err.Error())
		return
	case err != nil:
		respondError(w, http.StatusBadGateway, "AcoustID or MusicBrainz didn't answer: "+err.Error())
		return
	}
	out := make([]musicReleaseJSON, 0, len(found))
	for _, c := range found {
		out = append(out, releaseJSON(c.Release, c.Score))
	}
	m.reply(w, map[string]any{"releases": out})
}

// MusicMatchGroup lists a release group's releases (other editions of the album):
// GET /api/music/match/group?lib=&id=&group=
func (h *MediaHandler) MusicMatchGroup(w http.ResponseWriter, r *http.Request) {
	m, _, ok := h.musicMatchAlbum(w, r)
	if !ok {
		return
	}
	found, err := metadata.MusicBrainz.GroupReleases(r.Context(), r.URL.Query().Get("group"))
	if err != nil {
		respondError(w, http.StatusBadGateway, "MusicBrainz didn't answer: "+err.Error())
		return
	}
	out := make([]musicReleaseJSON, 0, len(found))
	for i := range found {
		out = append(out, releaseJSON(&found[i], -1))
	}
	m.reply(w, map[string]any{"releases": out})
}

// MusicMatchCovers lists a release's pictures on the Cover Art Archive:
// GET /api/music/match/covers?lib=&id=&release=
func (h *MediaHandler) MusicMatchCovers(w http.ResponseWriter, r *http.Request) {
	m, _, ok := h.musicMatchAlbum(w, r)
	if !ok {
		return
	}
	images, err := metadata.MusicBrainz.CoverArt(r.Context(), r.URL.Query().Get("release"))
	if err != nil {
		respondError(w, http.StatusBadGateway, "The Cover Art Archive didn't answer: "+err.Error())
		return
	}
	type cover struct {
		ID    string   `json:"id"`
		Thumb string   `json:"thumb"`
		Front bool     `json:"front,omitempty"`
		Types []string `json:"types,omitempty"`
	}
	out := []cover{}
	for _, i := range images {
		out = append(out, cover{string(i.ID), i.Thumbnails.Large, i.Front, i.Types})
	}
	m.reply(w, map[string]any{"covers": out})
}

// SetMusicMatch saves an album's match by hand: POST /api/music/match {lib, id, action, release, cover}.
// action "release" matches it to release (cover: a Cover Art Archive image's ID, "" the front),
// "tags" shows its files' tags (keeping the release, if any, for the art), "none" leaves it unmatched,
// "cover" picks another picture of its release, "reset" forgets the match for the job to look again.
func (h *MediaHandler) SetMusicMatch(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Lib     string `json:"lib"`
		ID      string `json:"id"`
		Action  string `json:"action"`
		Release string `json:"release"`
		Cover   string `json:"cover"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		respondError(w, http.StatusBadRequest, "Invalid request")
		return
	}
	q := r.URL.Query()
	q.Set("lib", req.Lib)
	q.Set("id", req.ID)
	r.URL.RawQuery = q.Encode()
	m, a, ok := h.musicMatchAlbum(w, r)
	if !ok {
		return
	}
	key := a.MatchKey()
	matches, err := h.db.MusicMatches(m.lib.ID)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to read the match")
		return
	}
	current, had := matches[key]
	row := database.MusicMatch{Folder: key[0], Album: key[1], ByHand: true, Source: "fix"}
	switch req.Action {
	case "release":
		rel, err := metadata.MusicBrainz.Release(r.Context(), req.Release)
		if err != nil {
			respondError(w, http.StatusBadGateway, "MusicBrainz didn't answer: "+err.Error())
			return
		}
		if err := h.db.SaveMusicRelease(rel); err != nil {
			respondError(w, http.StatusInternalServerError, "Failed to save")
			return
		}
		h.musicMatcher.SaveCover(r.Context(), rel, req.Cover)
		row.ReleaseID, row.State, row.Cover = rel.ID, database.MusicMatched, req.Cover
		row.Score = media.ScoreRelease(h.taggedAlbum(a), rel)
	case "cover":
		if !had || current.ReleaseID == "" {
			respondError(w, http.StatusBadRequest, "The album has no release")
			return
		}
		rel, _, err := h.db.MusicRelease(current.ReleaseID)
		if err != nil || rel == nil {
			respondError(w, http.StatusInternalServerError, "Failed to read the release")
			return
		}
		h.musicMatcher.SaveCover(r.Context(), rel, req.Cover)
		row = current
		row.Cover = req.Cover
	case "tags":
		row.State = database.MusicTags
		if had {
			row.ReleaseID, row.Cover = current.ReleaseID, current.Cover
		}
	case "none":
		row.State = database.MusicNone
	case "reset":
		if err := h.db.DeleteMusicMatch(key[0], key[1]); err != nil {
			respondError(w, http.StatusInternalServerError, "Failed to save")
			return
		}
		h.musicMatcher.Wake()
		m.reply(w, map[string]any{"album_id": a.ID})
		return
	default:
		respondError(w, http.StatusBadRequest, "Unknown action")
		return
	}
	if err := h.db.SaveMusicMatch(row); err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to save")
		return
	}
	m.reply(w, map[string]any{"album_id": a.ID})
}

// taggedAlbum is an album as its files' tags have it (the index shows a matched one with its release's
// names), for scoring releases against it.
func (h *MediaHandler) taggedAlbum(a *media.MusicAlbum) *media.MusicAlbum {
	out := *a
	out.Tracks = make([]*models.MusicTrack, 0, len(a.Tracks))
	for _, t := range a.Tracks {
		if stored, err := h.db.MusicTrack(t.Path); err == nil && stored != nil {
			media.CleanTags(stored)
			out.Tracks = append(out.Tracks, stored)
		} else {
			out.Tracks = append(out.Tracks, t)
		}
	}
	return &out
}
