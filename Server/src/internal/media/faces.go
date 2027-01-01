package media

// Who's on screen: the actors of a movie or episode, recognised in its trickplay frames (no video is
// read). faces.py, run with the Python environment setup.sh's faces step makes (OpenCV and its two
// face models: media.facesCommand, facesModels), compares the faces only with the title's cast
// photos from TMDB, on this machine. Only names and times are stored (database/scenes.go), and only
// for movie and TV libraries with Recognize actors on.

import (
	"bytes"
	"context"
	"crypto/sha256"
	_ "embed"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/jobs"
)

//go:embed faces.py
var facesScript string

// facesVersion changes when faces.py finds more or better: every video is looked at again.
const facesVersion = "1"

// FacePhoto is a cast member's photo on disk.
type FacePhoto struct {
	ID   int
	File string
}

// FacesReady says whether the server can recognise actors (setup.sh faces).
func FacesReady() bool {
	c := config.GlobalConfig
	return c != nil && strings.TrimSpace(c.Media.FacesCommand) != "" && c.Media.FacesModels != ""
}

// FacesJob looks through the frames of the videos in libraries that recognise actors, after each scan
// and every few hours, once each (again when their frames or cast photos change).
type FacesJob struct {
	db      *database.DB
	streams *StreamTracker
	// cast gives a video's cast photos (none: nothing is known of it).
	cast func(path string) []FacePhoto
	wake chan struct{}
	job  *jobs.Job
}

func NewFacesJob(db *database.DB, streams *StreamTracker, cast func(string) []FacePhoto) *FacesJob {
	j := &FacesJob{db: db, streams: streams, cast: cast, wake: make(chan struct{}, 1),
		job: jobs.Register("faces", "Actors on screen", "Recognizes a movie's or episode's cast in its preview frames, for who's in a scene. Only for libraries with Recognize actors on.")}
	j.job.OnRunNow(j.Wake)
	return j
}

// Wake has the job look for new videos now.
func (j *FacesJob) Wake() {
	select {
	case j.wake <- struct{}{}:
	default:
	}
}

// Run looks through videos until ctx ends.
func (j *FacesJob) Run(ctx context.Context) {
	if !FacesReady() {
		j.job.Schedule("Off: face matching isn't installed. The server's setup has a step for it (setup.sh faces).")
		return
	}
	next := 5 * time.Minute // after the trickplay job has started
	for {
		j.job.NextIn(next)
		select {
		case <-ctx.Done():
			return
		case <-j.wake:
		case <-time.After(next):
		}
		result := j.runOnce(ctx)
		if ctx.Err() != nil {
			return
		}
		j.job.End(result)
		next = 6 * time.Hour
	}
}

func (j *FacesJob) runOnce(ctx context.Context) string {
	j.job.Begin(0)
	paths, err := j.db.VideoPaths()
	if err != nil {
		log.Printf("faces: listing videos: %v", err)
		return "The videos couldn't be listed"
	}
	stored, err := j.db.ActorSceneSources()
	if err != nil {
		log.Printf("faces: %v", err)
		return "What's stored couldn't be read"
	}
	type todo struct {
		path, key, source string
		photos            []FacePhoto
		frames            []trickplayAt
	}
	var work []todo
	wanted := map[string]bool{}
	total, without := 0, 0
	for _, p := range paths {
		if ctx.Err() != nil {
			return ""
		}
		key, ok := config.ClientPath(p)
		if !ok || !config.RecognizesActors(p) {
			continue
		}
		wanted[key] = true
		photos := j.cast(p)
		if len(photos) == 0 {
			continue
		}
		frames := trickplayFrames(p)
		if len(frames) == 0 {
			without++
			continue
		}
		total++
		if source := facesSource(p, photos, frames); stored[key] != source {
			work = append(work, todo{p, key, source, photos, frames})
		}
	}
	for key := range stored { // turned off for its library, or gone from it: nothing is kept
		if !wanted[key] {
			if err := j.db.DeleteActorScenes(key); err != nil {
				log.Printf("faces: forgetting %s: %v", key, err)
			}
		}
	}
	j.job.SetTotal(total)
	j.job.Step(total - len(work))
	done, named, failures := 0, 0, 0
	for _, w := range work {
		dir := filepath.Dir(w.frames[0].file)
		if !j.job.Wait(ctx, func() (bool, string) { return busyFor(dir, j.streams) }) {
			break
		}
		// As they are by now: guest stars' photos may have come since the list was made
		if photos := j.cast(w.path); len(photos) > 0 {
			w.photos, w.source = photos, facesSource(w.path, photos, w.frames)
		}
		j.job.SetRunner(0, filepath.Base(w.path))
		people, err := findFaces(ctx, w.photos, w.frames)
		j.job.SetRunner(0, "")
		j.job.Step(1)
		if ctx.Err() != nil {
			break
		}
		if err == nil {
			err = j.db.SaveActorScenes(w.key, w.source, people)
		}
		if err != nil {
			log.Printf("faces: %s: %v (looked at again on the next run)", w.path, err)
			if failures++; failures >= 3 && done == 0 {
				return "Face matching doesn't work here: " + err.Error()
			}
			continue
		}
		done++
		if len(people) > 0 {
			named++
		}
	}
	result := fmt.Sprintf("Looked at %s, actors found in %d", plural(done, "video"), named)
	if failures > 0 {
		result += fmt.Sprintf("; %d failed (the server's log says why)", failures)
	}
	if without > 0 {
		result += fmt.Sprintf("; %s without preview frames yet", plural(without, "video"))
	}
	return result
}

// trickplayAt is a frame of a video and its time in seconds.
type trickplayAt struct {
	at   int
	file string
}

// trickplayFrames lists a video's frames in order (a disc's are its main title's, TrickplayTitle); none until
// all of them are made.
func trickplayFrames(path string) []trickplayAt {
	root := config.GlobalConfig.Media.TrickplayPath
	if root == "" || !HasTrickplay(path) {
		return nil
	}
	files, _ := filepath.Glob(filepath.Join(root, GenerateThumbnailHash(path), "frame-*.jpg"))
	var out []trickplayAt
	for _, f := range files {
		if at, err := strconv.Atoi(strings.TrimSuffix(strings.TrimPrefix(filepath.Base(f), "frame-"), ".jpg")); err == nil {
			out = append(out, trickplayAt{at, f})
		}
	}
	sort.Slice(out, func(a, b int) bool { return out[a].at < out[b].at })
	return out
}

// facesSource names what a video's actors are found from: the script, the photos and the frames.
func facesSource(path string, photos []FacePhoto, frames []trickplayAt) string {
	h := sha256.New()
	fmt.Fprintf(h, "%s|%d|%d", facesVersion, len(frames), frames[len(frames)-1].at)
	if info, err := os.Stat(filepath.Join(filepath.Dir(frames[0].file), trickplayDone)); err == nil {
		fmt.Fprintf(h, "|%d", info.ModTime().Unix())
	}
	ids := make([]int, len(photos))
	for i, p := range photos {
		ids[i] = p.ID
	}
	sort.Ints(ids)
	fmt.Fprint(h, ids)
	return hex.EncodeToString(h.Sum(nil))[:16]
}

// findFaces runs faces.py: the seconds each person was recognised at.
func findFaces(ctx context.Context, photos []FacePhoto, frames []trickplayAt) (map[int][]int, error) {
	abs := func(p string) string {
		if a, err := filepath.Abs(p); err == nil {
			return a
		}
		return p
	}
	in := struct {
		Models string   `json:"models"`
		Photos [][2]any `json:"photos"`
		Frames [][2]any `json:"frames"`
	}{Models: abs(config.GlobalConfig.Media.FacesModels)}
	for _, p := range photos {
		in.Photos = append(in.Photos, [2]any{p.ID, abs(p.File)})
	}
	for _, f := range frames {
		in.Frames = append(in.Frames, [2]any{f.at, abs(f.file)})
	}
	body, err := json.Marshal(in)
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithTimeout(ctx, 20*time.Minute)
	defer cancel()
	cmd := backgroundCommand(ctx, config.GlobalConfig.Media.FacesCommand, "-I", "-c", facesScript)
	var stdout, stderr bytes.Buffer
	cmd.Stdin, cmd.Stdout, cmd.Stderr = bytes.NewReader(body), &stdout, &stderr
	if err := cmd.Run(); err != nil {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		if why := strings.TrimSpace(stderr.String()); why != "" {
			return nil, errors.New(lastLines(why, 1))
		}
		return nil, err
	}
	people := map[int][]int{}
	if err := json.Unmarshal(stdout.Bytes(), &people); err != nil {
		return nil, fmt.Errorf("its answer can't be read: %w", err)
	}
	return people, nil
}
