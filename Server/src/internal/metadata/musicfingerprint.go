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
	if AcoustIDKey() == "" {
		return nil, ErrAcoustIDKey
	}
	album := *a // with its own tracks, to hold the recordings found
	album.Tracks = make([]*models.MusicTrack, len(a.Tracks))
	votes := map[string]float64{}
	counts := map[string]int{}
	changed := false
	for i, orig := range a.Tracks {
		t := *orig
		album.Tracks[i] = &t
		fp, _, _, err := m.db.MusicFingerprint(t.Path)
		if err != nil {
			return nil, err
		}
		if fp == "" {
			if wait != nil && !wait(t.Path) {
				return nil, ctx.Err()
			}
			if fp, err = media.AcoustIDFingerprint(ctx, t.Path); err != nil {
				if ctx.Err() != nil {
					return nil, ctx.Err()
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
			return nil, err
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
				}
			}
		}
		for id, s := range best {
			votes[id] += s
		}
		t.Recordings = recordings
		if err := m.db.SaveMusicFingerprint(t.Path, fp, recordings); err != nil {
			return nil, err
		}
		changed = true
	}
	if changed {
		m.db.MusicChanged() // the index pairs tracks by their recordings
	}
	type vote struct {
		id string
		v  float64
	}
	var ranked []vote
	n := len(album.Tracks)
	for id, v := range votes {
		if counts[id] == n {
			v += 0.5
		}
		ranked = append(ranked, vote{id, v})
	}
	sort.Slice(ranked, func(i, j int) bool {
		if ranked[i].v != ranked[j].v {
			return ranked[i].v > ranked[j].v
		}
		return ranked[i].id < ranked[j].id // the same order every time
	})
	var out []Candidate
	for _, v := range ranked {
		if len(out) >= full {
			break
		}
		r, err := m.mb.Release(ctx, v.id)
		if err == errMBNotFound {
			continue // merged or removed since AcoustID learned of it
		}
		if err != nil {
			return nil, err
		}
		out = append(out, Candidate{r, media.FingerprintScore(&album, r)})
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].Score > out[j].Score })
	return out, nil
}
