package metadata

import (
	"context"
	"log"
	"sort"

	"github.com/weirdstreamer/server/internal/media"
	"github.com/weirdstreamer/server/internal/models"
)

// Matching by fingerprint (docs/MUSIC.md, Matching, step 3): for an album its tags don't find, each
// track's Chromaprint fingerprint (made once and kept with the track) goes to AcoustID, which names the
// recordings it's of and their releases. A recording is on many releases, so each release gets a vote
// from every track it has, weighted by AcoustID's certainty, and one with the album's track count counts
// a little more (Picard's way). The likeliest are read from MusicBrainz and scored by the share of the
// album's tracks they hold (media.FingerprintScore).

// acoustIDMinScore is the least certainty of AcoustID's that counts.
const acoustIDMinScore = 0.5

// FingerprintCandidates fingerprints an album's tracks (those not done before), asks AcoustID about
// each and scores the releases they vote for most, up to full read from MusicBrainz, best first. wait,
// when given, is called before each fingerprint is made (the job's disk check); false stops.
func (m *MusicMatcher) FingerprintCandidates(ctx context.Context, a *media.MusicAlbum, full int,
	wait func(path string) bool) ([]Candidate, error) {
	album, ranked, err := m.fingerprintVotes(ctx, a, wait)
	if err != nil {
		return nil, err
	}
	var out []Candidate
	for _, v := range ranked {
		if len(out) >= full {
			break
		}
		r, err := m.release(ctx, v.id)
		if err == errMBNotFound {
			continue // merged or removed since AcoustID learned of it
		}
		if err != nil {
			return nil, err
		}
		out = append(out, Candidate{r, media.FingerprintScore(album, r)})
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].Score > out[j].Score })
	return out, nil
}

// fingerprintMatch is the job's FingerprintCandidates: only releases whose score from AcoustID's reply
// (media.FingerprintShare) reaches media.MatchScore are read from MusicBrainz, up to 3, stopping at the
// first that matches. Most albums fingerprints don't match need no MusicBrainz request at all.
func (m *MusicMatcher) fingerprintMatch(ctx context.Context, a *media.MusicAlbum,
	wait func(path string) bool) (*Candidate, *fpVote, error) {
	album, ranked, err := m.fingerprintVotes(ctx, a, wait)
	if err != nil || len(ranked) == 0 {
		return nil, nil, err
	}
	read := 0
	for i := range ranked {
		v := &ranked[i]
		if v.share < media.MatchScore || read == 3 {
			break
		}
		read++
		r, err := m.release(ctx, v.id)
		if err == errMBNotFound {
			continue
		}
		if err != nil {
			return nil, nil, err
		}
		if c := (Candidate{r, media.FingerprintScore(album, r)}); c.Score >= media.MatchScore {
			return &c, nil, nil
		}
	}
	return nil, &ranked[0], nil
}

// fpVote is a release AcoustID's reply names: how many of the album's tracks are on it, its votes
// (AcoustID's certainty, plus 0.5 when its track count is the album's) and its score from those.
type fpVote struct {
	id, title    string
	found, total int
	votes, share float64
}

// fingerprintVotes fingerprints the album's tracks, asks AcoustID about each and ranks the releases they're
// on, likeliest first: by their score from AcoustID's reply, then their votes. The album comes back with its
// tracks' recordings.
func (m *MusicMatcher) fingerprintVotes(ctx context.Context, a *media.MusicAlbum,
	wait func(path string) bool) (*media.MusicAlbum, []fpVote, error) {
	if AcoustIDKey() == "" {
		return nil, nil, ErrAcoustIDKey
	}
	album := *a // with its own tracks, to hold the recordings found
	album.Tracks = make([]*models.MusicTrack, len(a.Tracks))
	votes := map[string]float64{}
	counts := map[string]int{}
	found := map[string]int{}
	titles := map[string]string{}
	changed := false
	for i, orig := range a.Tracks {
		t := *orig
		album.Tracks[i] = &t
		fp, _, _, err := m.db.MusicFingerprint(t.Path)
		if err != nil {
			return nil, nil, err
		}
		if fp == "" {
			if wait != nil && !wait(t.Path) {
				return nil, nil, ctx.Err()
			}
			if fp, err = media.AcoustIDFingerprint(ctx, t.Path); err != nil {
				if ctx.Err() != nil {
					return nil, nil, ctx.Err()
				}
				log.Printf("[MUSIC] Can't fingerprint %s: %v", t.Path, err)
				continue
			}
		}
		results, err := m.acoustID.Lookup(ctx, fp, t.Duration)
		if err == errAcoustIDFingerprint { // this track only: the album's others still count
			log.Printf("[MUSIC] AcoustID turned down the fingerprint of %s", t.Path)
			continue
		}
		if err != nil {
			return nil, nil, err
		}
		// Each release once per track, at its best certainty
		best := map[string]float64{}
		var recordings []string
		seen := map[string]bool{}
		for _, r := range results {
			if r.Score < acoustIDMinScore {
				continue
			}
			for _, rec := range r.Recordings {
				if !seen[rec.ID] {
					seen[rec.ID] = true
					recordings = append(recordings, rec.ID)
				}
				for _, rel := range rec.Releases {
					best[rel.ID] = max(best[rel.ID], r.Score)
					if rel.TrackCount > 0 {
						counts[rel.ID] = rel.TrackCount
					}
					if rel.Title != "" {
						titles[rel.ID] = rel.Title
					}
				}
			}
		}
		for id, s := range best {
			votes[id] += s
			found[id]++
		}
		t.Recordings = recordings
		if err := m.db.SaveMusicFingerprint(t.Path, fp, recordings); err != nil {
			return nil, nil, err
		}
		changed = true
	}
	if changed {
		m.db.MusicChanged() // the index pairs tracks by their recordings
	}
	n := len(album.Tracks)
	ranked := make([]fpVote, 0, len(votes))
	for id, v := range votes {
		if counts[id] == n {
			v += 0.5
		}
		ranked = append(ranked, fpVote{id: id, title: titles[id], found: found[id], total: counts[id], votes: v,
			share: media.FingerprintShare(found[id], n, counts[id], album.TagTitle, titles[id])})
	}
	sort.Slice(ranked, func(i, j int) bool {
		if ranked[i].share != ranked[j].share {
			return ranked[i].share > ranked[j].share
		}
		if ranked[i].votes != ranked[j].votes {
			return ranked[i].votes > ranked[j].votes
		}
		return ranked[i].id < ranked[j].id // the same order every time
	})
	return &album, ranked, nil
}
