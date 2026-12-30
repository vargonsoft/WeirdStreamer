package handlers

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"slices"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/gorilla/mux"
	"github.com/weirdstreamer/server/internal/auth"
	"github.com/weirdstreamer/server/internal/cdimage"
	"github.com/weirdstreamer/server/internal/config"
	"github.com/weirdstreamer/server/internal/database"
	"github.com/weirdstreamer/server/internal/fileio"
	"github.com/weirdstreamer/server/internal/jobs"
	"github.com/weirdstreamer/server/internal/media"
	"github.com/weirdstreamer/server/internal/metadata"
	"github.com/weirdstreamer/server/internal/models"
)

// SSE client for thumbnail notifications
type MediaHandler struct {
	db                 *database.DB
	streamer           *media.Streamer
	scanner            *media.Scanner
	thumbnailGenerator *media.ThumbnailGenerator
	thumbnailHub       *thumbnailHub
	authService        *auth.Service
	meta               *metadata.Service // nil until SetMetadata
	streams            *media.StreamTracker
	downloads          *media.DownloadManager // nil until SetDownloads
	segments           *media.SegmentAnalyzer // nil until StartSegmentAnalysis
	pruner             *media.Pruner          // nil until StartCleanup
	trickplay          *media.TrickplayJob    // nil until StartTrickplay
	assCache           *media.AssJob          // nil until StartAssCache
	faces              *media.FacesJob        // nil until StartFaces
	musicMatcher       *metadata.MusicMatcher // nil until StartMusicMatching
	repairs            *media.RepairJob       // nil until StartRepairs
	afterScan          []func()               // run after each scan (the Guide's planner)
	thumbnails         *thumbnailQueue        // missing thumbnails pages asked for
	music              *media.MusicIndexes    // music libraries' albums, artists and genres
	lyrics             *metadata.LRCLib       // LRCLIB, for tracks without lyrics of their own
}

// StartTrickplay makes missing trickplay frames in the background until ctx ends.
func (h *MediaHandler) StartTrickplay(ctx context.Context) {
	h.trickplay = media.NewTrickplayJob(h.db, h.streams, func(path string) bool {
		_, found := libraryForPath(path)
		return found
	})
	go h.trickplay.Run(ctx)
}

// StartAssCache copies videos' ASS/SSA tracks out of them in the background, until ctx ends.
func (h *MediaHandler) StartAssCache(ctx context.Context) {
	h.assCache = media.NewAssJob(h.db, h.streams, func(path string) bool {
		_, found := libraryForPath(path)
		return found
	})
	go h.assCache.Run(ctx)
}

// StartMusicMatching matches music albums with MusicBrainz in the background, until ctx ends.
func (h *MediaHandler) StartMusicMatching(ctx context.Context) {
	h.musicMatcher = metadata.NewMusicMatcher(h.db, h.music, h.streams)
	go h.musicMatcher.Run(ctx)
}

// StartCleanup forgets files that are gone, in the background until ctx ends.
func (h *MediaHandler) StartCleanup(ctx context.Context) {
	h.pruner = media.NewPruner(h.db)
	go h.pruner.Run(ctx)
}

// shareProbes names the biggest video of each library whose files are on a network share (by where
// that video really is, so symlinks count; a library inside another is that library's), for the
// load monitor to time reads from.
func (h *MediaHandler) shareProbes() []media.ShareProbe {
	libs := config.GlobalConfig.Media.Paths
	var out []media.ShareProbe
	for _, lib := range libs {
		for _, root := range lib.Roots() {
			nested := false
			for _, other := range libs {
				for _, o := range other.Roots() {
					if o != root && config.InDir(root, o) {
						nested = true
					}
				}
			}
			if nested || !media.Answers(root) {
				continue
			}
			p, err := h.db.LargestVideo(root)
			if err != nil || p == "" {
				continue
			}
			if real, err := filepath.EvalSymlinks(p); err == nil && media.IsTimedMount(filepath.Dir(real)) {
				name := lib.Name
				if len(lib.Folders) > 1 {
					name += " (" + filepath.Base(root) + ")"
				}
				out = append(out, media.ShareProbe{Library: name, Path: real})
			}
		}
	}
	return out
}

// StartSegmentAnalysis finds videos' intros and credits in the background until ctx ends. It and
// the other background jobs run while the machine has room to spare (CPU and disk use, and how
// long reads from network shares take).
func (h *MediaHandler) StartSegmentAnalysis(ctx context.Context) {
	media.SetLoadMonitor(media.NewLoadMonitor(ctx, h.shareProbes))
	h.segments = media.NewSegmentAnalyzer(h.db, h.streams, func(path string) (string, bool) {
		lib, found := libraryForPath(path)
		return lib.Type, found
	})
	go h.segments.Run(ctx)
}

// SetMetadata enables TMDB metadata for movie and tv libraries.
func (h *MediaHandler) SetMetadata(meta *metadata.Service) {
	h.meta = meta
}

// NotifyMetadataReady tells SSE clients that may access path that its metadata changed. Sent as
// a named "metadata" event so clients that only handle thumbnail messages ignore it.
func (h *MediaHandler) NotifyMetadataReady(path string) {
	data, err := json.Marshal(map[string]string{"path": clientPath(path)})
	if err == nil {
		h.thumbnailHub.broadcast(path, sseEvent{name: "metadata", data: string(data)})
	}
}

func NewMediaHandler(db *database.DB, authService *auth.Service) *MediaHandler {
	h := &MediaHandler{
		db:                 db,
		streamer:           media.NewStreamer(),
		scanner:            media.NewScanner(db),
		thumbnailGenerator: media.NewThumbnailGenerator(),
		thumbnailHub:       newThumbnailHub(),
		authService:        authService,
		streams:            media.NewStreamTracker(),
		music:              media.NewMusicIndexes(db),
		lyrics:             metadata.NewLRCLib(db),
	}
	h.thumbnails = newThumbnailQueue(h.makeThumbnail)
	if j := jobs.Get("scan"); j != nil {
		j.OnRunNow(h.startScan)
	}
	return h
}

// ListMedia godoc
// @Summary List media items
// @Description Get list of all media items, optionally filtered by type
// @Tags media
// @Produce json
// @Param type query string false "Media type filter (video, image, document)"
// @Success 200 {array} models.MediaItem
// @Failure 500 {object} models.ErrorResponse
// @Security BearerAuth
// @Router /api/media [get]
func (h *MediaHandler) ListMedia(w http.ResponseWriter, r *http.Request) {
	if userGroup(r) == "" {
		respondJSON(w, http.StatusOK, []models.MediaItem{})
		return
	}

	mediaType := r.URL.Query().Get("type")

	items, err := h.db.ListMediaItems(mediaType)
	if err != nil {
		respondError(w, http.StatusInternalServerError, "Failed to list media")
		return
	}

	// Filter items based on library access
	filteredItems := []models.MediaItem{}
	for _, item := range items {
		if h.canAccessPath(r, item.Path) {
			filteredItems = append(filteredItems, item)
		}
	}
	clientItems(filteredItems)

	respondJSON(w, http.StatusOK, filteredItems)
}

// GetMediaInfo godoc
// @Summary Get media item info
// @Description Get detailed information about a specific media item
// @Tags media
// @Produce json
// @Param id path string true "Media ID"
// @Success 200 {object} models.MediaItem
// @Failure 404 {object} models.ErrorResponse
// @Security BearerAuth
// @Router /api/media/{id} [get]
func (h *MediaHandler) GetMediaInfo(w http.ResponseWriter, r *http.Request) {
	path, ok := h.decodeMediaPath(w, r, mux.Vars(r)["path"])
	if !ok {
		return
	}

	item, err := h.db.GetMediaItem(path)
	if err != nil {
		respondError(w, http.StatusNotFound, "Media not found")
		return
	}

	respondJSON(w, http.StatusOK, clientItem(item))
}

// GetTrickplayInfo godoc
// @Summary Get trickplay frames
// @Description Get URLs for trickplay frames for a given media ID
// @Tags media
// @Produce json
// @Param id path int true "Media ID"
// @Success 200 {object} models.TrickplayInfo
// @Failure 404 {object} models.ErrorResponse
// @Security BearerAuth
// @Router /api/media/trickplay/{id} [get]
func (h *MediaHandler) GetTrickplayInfo(w http.ResponseWriter, r *http.Request) {
	vars := mux.Vars(r)
	idStr := vars["id"]

	id, err := strconv.ParseInt(idStr, 10, 64)
	if err != nil {
		log.Printf("[TRICKPLAY] Invalid ID: %s", idStr)
		respondError(w, http.StatusBadRequest, "Invalid media ID")
		return
	}

	// Get media item from database
	item, err := h.db.GetMediaItemByID(id)
	if err != nil {
		log.Printf("[TRICKPLAY] Media ID %d not found in DB", id)
		respondError(w, http.StatusNotFound, "Media not found")
		return
	}

	// Check access
	if !h.canAccessPath(r, item.Path) {
		respondError(w, http.StatusForbidden, "Access denied")
		return
	}

	log.Printf("[TRICKPLAY] Request for media ID %d: %s", id, item.Name)
	h.respondTrickplay(w, item.Path, item.Name)
}

// GetTrickplayInfoByPath is GetTrickplayInfo for a file by its path, for a download (which keeps
// the path, not the ID): GET /api/media/trickplay?path=<base64>
func (h *MediaHandler) GetTrickplayInfoByPath(w http.ResponseWriter, r *http.Request) {
	path, ok := h.decodeMediaPath(w, r, r.URL.Query().Get("path"))
	if !ok {
		return
	}
	h.respondTrickplay(w, path, filepath.Base(path))
}

// respondTrickplay answers with a video's trickplay frames, by time.
func (h *MediaHandler) respondTrickplay(w http.ResponseWriter, path, name string) {

	trickplayDir := config.GlobalConfig.Media.TrickplayPath
	if trickplayDir == "" {
		log.Printf("[TRICKPLAY] Error: Trickplay path not configured in config.yml")
		respondError(w, http.StatusInternalServerError, "Trickplay path not configured")
		return
	}

	hash := media.GenerateThumbnailHash(path)
	trickplayVideoDir := filepath.Join(trickplayDir, hash)

	files, err := os.ReadDir(trickplayVideoDir)
	if err != nil {
		log.Printf("[TRICKPLAY] No frames found for %s (hash: %s) in directory: %s", name, hash, trickplayVideoDir)
		respondError(w, http.StatusNotFound, "Trickplay frames not found")
		return
	}

	var frames []models.TrickplayFrame
	for _, file := range files {
		if !file.IsDir() {
			name := file.Name()
			if strings.HasPrefix(name, "frame-") && strings.HasSuffix(name, ".jpg") {
				timeStr := strings.TrimPrefix(strings.TrimSuffix(name, ".jpg"), "frame-")
				timeSec, err := strconv.Atoi(timeStr)
				if err == nil {
					url := filepath.ToSlash(filepath.Join("/trickplay", hash, name))
					frames = append(frames, models.TrickplayFrame{
						Time: timeSec,
						URL:  url,
					})
				}
			}
		}
	}

	// Sort frames by time
	sort.Slice(frames, func(i, j int) bool {
		return frames[i].Time < frames[j].Time
	})

	log.Printf("[TRICKPLAY] Returning %d frames for %s", len(frames), name)

	info := models.TrickplayInfo{
		Frames: frames,
		Title:  media.TrickplayTitle(path), // a disc image's: the title they're for
	}

	respondJSON(w, http.StatusOK, info)
}

// StreamMedia godoc
// @Summary Stream media file
// @Description Stream video or image file with range request support
// @Tags media
// @Produce application/octet-stream
// @Param path query string true "File path"
// @Success 200
// @Success 206
// @Failure 404 {object} models.ErrorResponse
// @Security BearerAuth
// @Router /api/media/stream [get]
func (h *MediaHandler) StreamMedia(w http.ResponseWriter, r *http.Request) {
	encodedPath := r.URL.Query().Get("path")
	if encodedPath == "" {
		respondError(w, http.StatusBadRequest, "Missing path parameter")
		return
	}

	path, ok := h.decodeMediaPath(w, r, encodedPath)
	if !ok {
		return
	}

	// Log the request for debugging
	log.Printf("Stream request - Path: %s, User-Agent: %s", path, r.Header.Get("User-Agent"))

	// Check if user wants to force transcoding
	forceTranscode := r.URL.Query().Get("transcode") == "1"
	// transcode=audio: copy the video, encode the audio to AAC (the browser can't play the audio)
	audioTranscode := r.URL.Query().Get("transcode") == "audio"

	// Check if client wants to disable auto-transcoding (enabled by default)
	// WebUI can set auto-transcode=0 to let browser attempt native playback first
	autoTranscode := r.URL.Query().Get("auto-transcode") != "0"

	// Get start time for seeking in transcoded streams
	startTime := r.URL.Query().Get("start")

	// Get bitrate and resolution for custom transcoding
	bitrate := r.URL.Query().Get("bitrate")
	resolution := r.URL.Query().Get("resolution")
	// A height in pixels: it goes into ffmpeg's filter text, where anything else could add filters.
	if resolution != "" {
		if n, err := strconv.Atoi(resolution); err != nil || n <= 0 {
			respondError(w, http.StatusBadRequest, "resolution must be a height in pixels")
			return
		}
	}

	item, err := h.db.GetMediaItem(path)
	if err != nil {
		respondError(w, http.StatusNotFound, "Media not found")
		return
	}
	if respondUnreadable(w, path) {
		return
	}

	sess := h.beginStream(r, item)
	defer sess.End()

	// A damaged video plays from its fixed copy (unless original=1). The type goes by the file's
	// extension (the stored one is as of its scan).
	src := h.playable(r, path)
	mimeType := media.MimeType(src)
	if err := h.streamer.ServeContent(w, r, src, mimeType, forceTranscode, audioTranscode, autoTranscode, startTime, config.GlobalConfig.Streaming.AutoConvertImages, bitrate, resolution, sess); err != nil {
		log.Printf("[STREAM] Failed to stream %s: %v", path, err)
		if respondDiscBusy(w, err) {
			return
		}
		if errors.Is(err, media.ErrFFmpegStalled) {
			w.Header().Set(unreadableHeader, "unreadable")
			respondError(w, http.StatusServiceUnavailable, "Can't play this title: "+err.Error())
			return
		}
		respondError(w, http.StatusInternalServerError, "Failed to stream media")
		return
	}
}

// respondDiscBusy answers a request that didn't wait for a disc still being read (503 with
// Retry-After), if that's what err says.
func respondDiscBusy(w http.ResponseWriter, err error) bool {
	if !errors.Is(err, media.ErrDiscReading) {
		return false
	}
	w.Header().Set("Retry-After", "30")
	respondError(w, http.StatusServiceUnavailable, "The server is still reading this disc. Try again in a minute.")
	return true
}

// unreadableHeader marks a response for a video the server can't read, so players stop trying
// other ways to play it and show the message instead.
const unreadableHeader = "X-Stream-Error"

// respondUnreadable answers with why path can't be read, if it can't, and logs it.
func respondUnreadable(w http.ResponseWriter, path string) bool {
	problem := media.CheckReadable(path)
	if problem == nil {
		return false
	}
	reason := problem.Err
	var pathErr *os.PathError
	if errors.As(reason, &pathErr) {
		reason = pathErr.Err // the path is in the line already
	}
	log.Printf("[STREAM] Can't read %s: %v", path, reason)
	w.Header().Set(unreadableHeader, "unreadable")
	respondError(w, problem.Status, problem.Message+".")
	return true
}

// GetMediaMetadata godoc
// @Summary Get media metadata
// @Description Get metadata (duration, dimensions, etc.) for a media file
// @Tags media
// @Produce json
// @Param path query string true "Base64-encoded file path"
// @Success 200 {object} models.MediaItem
// @Failure 400 {object} models.ErrorResponse
// @Failure 404 {object} models.ErrorResponse
// @Security BearerAuth
// @Router /api/media/metadata [get]
func (h *MediaHandler) GetMediaMetadata(w http.ResponseWriter, r *http.Request) {
	encodedPath := r.URL.Query().Get("path")
	if encodedPath == "" {
		respondError(w, http.StatusBadRequest, "Missing path parameter")
		return
	}

	path, ok := h.decodeMediaPath(w, r, encodedPath)
	if !ok {
		return
	}

	log.Printf("[METADATA] Request for path: %s", path)

	// Try to get from database first
	item, err := h.db.GetMediaItem(path)
	if err != nil || item.Duration == 0 {
		// Not in database or no duration - get metadata in real-time
		log.Printf("[METADATA] Fetching in real-time for: %s", path)
		metadata, err := h.scanner.GetFileMetadata(path)
		if err != nil {
			log.Printf("[METADATA] Failed to get real-time metadata for %s: %v", path, err)
			respondError(w, http.StatusInternalServerError, "Failed to get metadata")
			return
		}
		// If we got real-time metadata but the file is in the database, preserve the ID
		if err == nil && item != nil {
			metadata.ID = item.ID
		}
		respondJSON(w, http.StatusOK, clientItem(metadata))
		return
	}

	log.Printf("[METADATA] Returning cached metadata for: %s (Duration: %.2fs)", item.Name, item.Duration)
	respondJSON(w, http.StatusOK, clientItem(item))
}

// BrowseDirectory godoc
// @Summary Browse directory
// @Description Browse media directory structure
// @Tags media
// @Produce json
// @Param path query string true "Folder (base64 client path)"
// @Success 200 {object} models.Directory
// @Failure 500 {object} models.ErrorResponse
// @Security BearerAuth
// @Router /api/media/browse [get]
func (h *MediaHandler) BrowseDirectory(w http.ResponseWriter, r *http.Request) {
	relativePath := r.URL.Query().Get("path")

	var dirs []models.Directory
	var items []models.MediaItem

	// If no path specified, show root media directories
	if relativePath == "" {
		for _, mediaPath := range config.GlobalConfig.Media.Paths {
			if root := readableRoot(mediaPath); root != "" {
				// Check access
				if !h.canAccessLibrary(r, mediaPath) {
					continue
				}

				// Use configured name if available, otherwise fall back to base path
				displayName := mediaPath.Name
				if displayName == "" {
					displayName = filepath.Base(root)
				}
				// Expose stable ID as the directory path at root so clients can reference it
				dirPath := mediaPath.ID
				if dirPath == "" {
					dirPath = filepath.Base(root)
				}
				picture := ""
				for _, f := range mediaPath.Folders { // the first merged folder's own picture
					if f.AsFolder {
						continue
					}
					folder, _ := filepath.Abs(f.Path)
					if picture = h.folderImage(folder, true); picture != "" {
						break
					}
				}
				dirs = append(dirs, models.Directory{
					Path:         dirPath,
					Name:         displayName,
					LibraryType:  mediaPath.Type,
					ThumbnailURL: picture,
				})
			}
		}

		result := models.Directory{
			Path:  "",
			Name:  "Media",
			Dirs:  dirs,
			Items: []models.MediaItem{},
		}
		respondJSON(w, http.StatusOK, result)
		return
	}

	// Browse within a library: its ID and the path below it (diskPath keeps it inside that library)
	relativePath = strings.Trim(relativePath, "/")
	targetPath, targetLib, found := diskPath(relativePath)
	if !found {
		respondError(w, http.StatusNotFound, "Path not found")
		return
	}

	// Check access
	if !h.canAccessLibrary(r, targetLib) {
		respondError(w, http.StatusForbidden, "Access denied")
		return
	}

	if config.IsAudioCD(targetPath) { // a CD image opens as a folder of its tracks
		h.browseCDImage(w, r, relativePath, targetPath, targetLib)
		return
	}

	entries, err := mergedEntries(relativePath, targetPath)
	if errors.Is(err, media.ErrNotAnswering) {
		respondError(w, http.StatusServiceUnavailable, "The disk or share this folder is on isn't answering")
		return
	}
	if err != nil {
		respondError(w, http.StatusNotFound, "Directory not found")
		return
	}

	for _, at := range entries {
		entry, entryPath := at.entry, at.path
		relPath := relativePath + "/" + entry.Name() // a client path: always "/"

		// Skip Mac-specific files if configured to ignore them
		if media.IgnoredMacFile(entry.Name()) {
			continue
		}

		// A symlink is listed as what it points to: its size, and a folder as a folder. One leading to a
		// share that isn't answering is left out, as that share's own files are.
		isDir := entry.IsDir()
		var linked os.FileInfo
		if entry.Type()&os.ModeSymlink != 0 {
			if !media.Answers(entryPath) {
				continue
			}
			if info, err := os.Stat(entryPath); err == nil {
				linked = info
				isDir = info.IsDir()
			}
		}

		// An unpacked DVD (a VIDEO_TS folder) is listed as one video, named after this folder.
		dvd := isDir && media.DVDFolder(entryPath)
		if isDir && !dvd {
			// A folder that's another library's holds that library's files: it opens as that library's
			// folder (its client path there: the library's ID for a folder merged into it, the folder's
			// own for one shown as a folder), and only for those who can see it.
			if inner, ok := config.OtherLibrary(entryPath, targetLib); ok {
				if h.canAccessLibrary(r, inner) && inner.ID != "" {
					path := inner.ID
					if client, ok := config.ClientPath(entryPath); ok && strings.HasPrefix(client, inner.ID+"/") {
						path = client
					}
					dirs = append(dirs, models.Directory{Path: path, Name: entry.Name(), LibraryType: inner.Type})
				}
				continue
			}
			dirs = append(dirs, models.Directory{
				Path: relPath,
				Name: entry.Name(),
			})
		} else {
			// Get file info
			fileInfo, err := entry.Info()
			if linked != nil {
				fileInfo, err = linked, nil
			}
			if err != nil {
				log.Printf("Failed to get file info for %s: %v", entryPath, err)
				continue
			}
			size, name := fileInfo.Size(), entry.Name()
			if dvd {
				size, name = media.DiscSize(entryPath, fileInfo), media.DiscName(entryPath)
			}

			// Determine media type based on extension
			ext := strings.ToLower(filepath.Ext(entry.Name()))
			mediaType := config.MediaType(entryPath)

			// Only include supported media files
			if mediaType == "" {
				continue
			}
			if mediaType == "audio" && cdimage.IsSheet(entryPath) { // a CD image: a folder of its tracks
				dirs = append(dirs, models.Directory{Path: relPath, Name: strings.TrimSuffix(name, filepath.Ext(name)),
					ThumbnailURL: h.cdCover(targetLib, entryPath)})
				continue
			}
			// An installer or data disc image isn't a video: scans leave it out, and so does this.
			if media.IsNonDiscISOWithin(entryPath, 0) {
				continue
			}

			// Try to get from database first (for cached metadata/thumbnails)
			item, err := h.db.GetMediaItem(entryPath)
			if err != nil {
				// Not in database - create item with basic info
				item = &models.MediaItem{
					Path:     entryPath,
					Name:     name,
					Type:     mediaType,
					Size:     size,
					MimeType: media.MimeType(ext),
				}

				// Its thumbnail is made in the background (images and videos); browsing doesn't wait
				if mediaType == "image" || mediaType == "video" {
					h.thumbnails.add(*item, true)
				} else {
					// Save non-media items immediately
					go h.db.SaveMediaItem(item)
				}
			} else {
				// Item found in database. A size that's out of date (the file changed, or a
				// symlink's own size was stored) is corrected.
				if item.Size != size {
					item.Size = size
					fixed := *item // a copy: the thumbnail goroutine below may change item
					go h.db.SaveMediaItem(&fixed)
				}
				// If thumbnail URL is empty, regenerate it in background
				if item.ThumbnailURL == "" && (mediaType == "image" || mediaType == "video") {
					h.thumbnails.add(*item, false)
				}
			}

			items = append(items, *item)
		}
	}
	items = media.PairLivePhotos(items)
	h.addAudioTags(items)

	if h.meta != nil {
		if absTarget, err := filepath.Abs(targetPath); err == nil {
			h.meta.Annotate(targetLib, absTarget, dirs, items)
		}
	}
	if !strings.Contains(relativePath, "/") { // the library's top level: its folders shown as folders
		dirs = withShownFolders(dirs, targetLib)
	}
	// Every folder's picture for inside its icon: its own (thumbnail.png, .jpg…), else one from inside it, else
	// (a movie's, show's or season's with nothing thumbnailed yet) its poster.
	for i := range dirs {
		if dirs[i].ThumbnailURL != "" {
			continue // a CD image's album cover
		}
		if dirs[i].ThumbnailURL = h.mergedFolderImage(dirs[i].Path); dirs[i].ThumbnailURL == "" {
			dirs[i].ThumbnailURL = h.mergedFolderPreview(dirs[i].Path)
		}
		if dirs[i].ThumbnailURL == "" && dirs[i].Metadata != nil {
			dirs[i].ThumbnailURL = dirs[i].Metadata.Poster
		}
	}
	annotateItems(items, h.requestPlayback(r))
	clientItems(items)

	result := models.Directory{
		Path:        relativePath,
		Name:        filepath.Base(relativePath),
		Dirs:        dirs,
		Items:       items,
		LibraryType: targetLib.Type,
	}

	respondJSON(w, http.StatusOK, result)
}

// browseCDImage lists a CD image's tracks, as a folder's audio files: by their names in the music index
// (MusicBrainz's once matched), "01 Title".
func (h *MediaHandler) browseCDImage(w http.ResponseWriter, r *http.Request, client, sheet string, lib config.MediaPath) {
	tracks, _, err := media.CDTracks(sheet)
	if err != nil {
		respondError(w, http.StatusServiceUnavailable, "The server can't read this CD image")
		return
	}
	var index *media.MusicIndex
	if lib.Music() {
		index, _ = h.music.For(lib)
	}
	items := make([]models.MediaItem, 0, len(tracks))
	for _, t := range tracks {
		if index != nil {
			if known := index.Track(t.Path); known != nil {
				t = known
			}
		}
		items = append(items, models.MediaItem{Path: t.Path, Name: fmt.Sprintf("%02d %s", t.Track, t.Title),
			Type: "audio", Size: int64(t.Duration * cdimage.BytesPerSecond), Duration: t.Duration,
			Format: media.AudioFormat(t), MimeType: "audio/flac"})
	}
	annotateItems(items, h.requestPlayback(r))
	clientItems(items)
	respondJSON(w, http.StatusOK, models.Directory{Path: client, Name: strings.TrimSuffix(filepath.Base(sheet),
		filepath.Ext(sheet)), Items: items, Dirs: []models.Directory{}, LibraryType: lib.Type})
}

// cdCover is the cover of a CD image's album in a music library ("" none).
func (h *MediaHandler) cdCover(lib config.MediaPath, sheet string) string {
	if !lib.Music() {
		return ""
	}
	index, err := h.music.For(lib)
	if err != nil {
		return ""
	}
	a := index.AlbumOf(cdimage.TrackPath(sheet, 1))
	if a == nil || a.Cover == "" {
		return ""
	}
	return "/api/music/cover?lib=" + url.QueryEscape(lib.ID) + "&id=" + a.ID + "&v=" + a.CoverVersion
}

// readableRoot is the first of a library's folders that can be read ("" when none can: the library
// isn't listed, as a one-folder library whose disk is gone never was).
func readableRoot(lib config.MediaPath) string {
	for _, root := range lib.Roots() {
		if stat, err := media.StatWaking(root); err == nil && stat.IsDir() {
			return root
		}
	}
	return ""
}

// listedEntry is a folder listing's entry, with the disk path it's at.
type listedEntry struct {
	entry os.DirEntry
	path  string
}

// mergedEntries lists a folder (a client path; first its disk path) as its library's folders have it
// merged: every folder's entries in their order, a name once (an earlier folder's file hides a later
// one's; folders of one name are one, opened through the client path).
func mergedEntries(client, first string) ([]listedEntry, error) {
	paths, _, ok := config.DiskPaths(client)
	if !ok {
		paths = []string{first}
	}
	if len(paths) == 0 { // a library's top level when every folder is shown as one: those alone
		return nil, nil
	}
	var out []listedEntry
	seen := map[string]bool{}
	var firstErr error
	read := 0
	for _, dir := range paths {
		if err := media.NotAnswering("open", dir); err != nil {
			if firstErr == nil {
				firstErr = err
			}
			continue
		}
		entries, err := os.ReadDir(dir)
		if err != nil && media.Wake(dir, err) {
			entries, err = os.ReadDir(dir)
		}
		if err != nil {
			if firstErr == nil {
				firstErr = err
			}
			continue
		}
		read++
		for _, e := range entries {
			key := e.Name()
			if runtime.GOOS == "windows" || runtime.GOOS == "darwin" {
				key = strings.ToLower(key) // as those file systems compare names
			}
			if seen[key] {
				continue
			}
			seen[key] = true
			out = append(out, listedEntry{e, filepath.Join(dir, e.Name())})
		}
	}
	if read == 0 {
		return nil, firstErr
	}
	if len(paths) > 1 { // in name order, as one folder's are
		sort.SliceStable(out, func(i, j int) bool { return out[i].entry.Name() < out[j].entry.Name() })
	}
	return out, nil
}

// withShownFolders adds a library's folders shown as folders to its top level's listing, in name order
// with the others (one merging with a merged folder's subfolder of its name is listed once).
func withShownFolders(dirs []models.Directory, lib config.MediaPath) []models.Directory {
	shown := lib.ShownFolders()
	if len(shown) == 0 {
		return dirs
	}
	for _, name := range shown {
		path := lib.ID + "/" + name
		if !slices.ContainsFunc(dirs, func(d models.Directory) bool { return d.Path == path }) {
			dirs = append(dirs, models.Directory{Path: path, Name: name})
		}
	}
	sort.SliceStable(dirs, func(i, j int) bool { return dirs[i].Name < dirs[j].Name })
	return dirs
}

// mergedFolderImage is folderImage for a folder (a client path) in every folder of its library
// that has it, the first that has a picture.
func (h *MediaHandler) mergedFolderImage(client string) string {
	paths, _, _ := config.DiskPaths(client)
	for _, dir := range paths {
		if url := h.folderImage(dir, false); url != "" {
			return url
		}
	}
	return ""
}

// mergedFolderPreview is the database's FolderPreview for a folder (a client path) on each of its
// library's disks, the first that has one.
func (h *MediaHandler) mergedFolderPreview(client string) string {
	paths, _, _ := config.DiskPaths(client)
	for _, dir := range paths {
		if url := h.db.FolderPreview(dir); url != "" {
			return url
		}
	}
	return ""
}

// regenerateThumbnail makes a file's thumbnail again and saves its new URL (the thumbnail's file
// time is in it, so caches don't keep the old picture in any listing that uses it, folder icons
// too). Pages showing the file are told. "" when no thumbnail could be made.
func (h *MediaHandler) regenerateThumbnail(path string) string {
	mediaType := config.MediaType(path)
	thumbExt := ".jpg"
	if mediaType == "image" && strings.ToLower(filepath.Ext(path)) == ".png" {
		thumbExt = ".png"
	}
	thumbPath, _ := media.GetThumbnailPath(config.GlobalConfig.Media.ThumbnailPath, media.GenerateThumbnailHash(path), thumbExt)
	os.Remove(thumbPath)
	h.scanner.ForgetThumbnailFailure(path)
	var url string
	if mediaType == "image" {
		url = h.scanner.GenerateImageThumbnail(path)
	} else {
		url = h.scanner.GenerateVideoThumbnail(path)
	}
	if url == "" {
		return ""
	}
	if item, err := h.db.GetMediaItem(path); err == nil {
		item.ThumbnailURL = url
		h.db.SaveMediaItem(item)
	}
	h.notifyThumbnailReady(path, url)
	return url
}

// folderPictureFile is the file whose thumbnail a folder (a disk path) shows in its icon: its
// own picture (folderPictureNames), else the one FolderPreview picks; "" when it has none.
func (h *MediaHandler) folderPictureFile(dir string) string {
	dirs := mergedDirs(dir) // the folder on each of its library's disks
	for _, d := range dirs {
		if own := ownFolderPicture(d); own != "" {
			return own
		}
	}
	for _, d := range dirs {
		if _, path := h.db.FolderPreviewItem(d); path != "" {
			return path
		}
	}
	return ""
}

// folderPictureNames are the pictures a folder can have of its own for its icon, the first there wins.
var folderPictureNames = []string{"thumbnail.png", "thumbnail.jpg", "thumbnail.jpeg", "thumbnail.webp"}

// folderImage gives the thumbnail of the picture directly in dir (a disk path) chosen for the folder
// (folderPictureNames), or "" while there's none (it's queued if it's missing). look also checks the
// disk for one the scan hasn't seen yet (a library's: subfolders aren't checked, a stat a name).
func (h *MediaHandler) folderImage(dir string, look bool) string {
	for _, name := range folderPictureNames {
		if item, err := h.db.GetMediaItem(filepath.Join(dir, name)); err == nil {
			if !isRegularFile(item.Path) {
				continue // renamed or removed: its record stays until the cleanup
			}
			if item.ThumbnailURL == "" {
				h.thumbnails.add(*item, false)
			}
			return item.ThumbnailURL
		}
	}
	if !look || !media.Answers(dir) {
		return ""
	}
	for _, name := range folderPictureNames {
		path := filepath.Join(dir, name)
		if info, err := os.Stat(path); err == nil && info.Mode().IsRegular() {
			h.thumbnails.add(models.MediaItem{Path: path, Name: name, Type: "image",
				Size: info.Size(), MimeType: media.MimeType(filepath.Ext(name))}, true)
			break
		}
	}
	return ""
}

// ownFolderPicture is the folder's own picture on disk (the first of folderPictureNames there), or "".
func ownFolderPicture(dir string) string {
	for _, name := range folderPictureNames {
		if path := filepath.Join(dir, name); isRegularFile(path) {
			return path
		}
	}
	return ""
}

func isRegularFile(path string) bool {
	if !media.Answers(path) {
		return false
	}
	info, err := os.Stat(path)
	return err == nil && info.Mode().IsRegular()
}

// ScanMedia godoc
// @Summary Scan media directories
// @Description Trigger a scan of configured media directories (admin only)
// @Tags media
// @Produce json
// @Success 200 {object} map[string]string
// @Failure 500 {object} models.ErrorResponse
// @Security BearerAuth
// @Router /api/media/scan [post]
func (h *MediaHandler) ScanMedia(w http.ResponseWriter, r *http.Request) {
	// Check if user is admin
	claims := auth.GetClaims(r.Context())
	if claims == nil || !claims.IsAdmin {
		respondError(w, http.StatusForbidden, "Admin access required")
		return
	}

	h.startScan()
	respondJSON(w, http.StatusOK, map[string]string{"status": "scan started"})
}

// scanInterval is how often the libraries are scanned for new files on their own, so they reach
// Recently Added, the Library view and the other jobs without anyone pressing Scan Media.
const scanInterval = time.Hour

// StartScans scans the libraries every scanInterval until ctx ends (the first soon after start,
// once the server's own startup work is done).
func (h *MediaHandler) StartScans(ctx context.Context) {
	j := jobs.Get("scan")
	wait := 10 * time.Minute
	for {
		if j != nil {
			j.NextIn(wait)
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(wait):
		}
		h.scan()
		if h.meta != nil {
			h.meta.SyncAll(ctx)
		}
		wait = scanInterval
	}
}

// startScan scans the libraries in the background; the TMDB sync runs alongside. (Scan Media,
// and the scan's Run now on the Jobs page.)
func (h *MediaHandler) startScan() {
	go h.scan()
	if h.meta != nil {
		go h.meta.SyncAll(context.Background())
	}
}

// ScanSoon scans the libraries in the background (a library's folders changed in Settings).
func (h *MediaHandler) ScanSoon() { go h.scan() }

// scan adds new and changed files, then has the other jobs pick up what changed.
func (h *MediaHandler) scan() {
	if err := h.scanner.ScanMediaPaths(); errors.Is(err, media.ErrScanRunning) {
		return // the scan running wakes them when it's done
	} else if err != nil {
		log.Printf("[SCAN] %v", err)
	}
	if h.segments != nil {
		h.segments.Wake() // new videos' intros and credits
	}
	if h.pruner != nil {
		h.pruner.Wake() // and forget those gone
	}
	if h.trickplay != nil {
		h.trickplay.Wake() // and new videos' seek-bar pictures
	}
	if h.assCache != nil {
		h.assCache.Wake() // and their styled subtitle tracks
	}
	h.WakeFaces() // and who's on screen
	if h.repairs != nil {
		h.repairs.Wake() // and whether they're damaged
	}
	if h.musicMatcher != nil {
		h.musicMatcher.Wake() // and new albums' MusicBrainz matches
	}
	for _, f := range h.afterScan {
		f() // the Guide plans with what the scan found (new videos, lengths read)
	}
}

// AfterScan runs f after each scan (and its other jobs are woken).
func (h *MediaHandler) AfterScan(f func()) { h.afterScan = append(h.afterScan, f) }

// RegenerateThumbnails godoc
// @Summary Regenerate thumbnails for a directory
// @Description Force regeneration of all thumbnails in the specified directory (admin only)
// @Tags media
// @Produce json
// @Param path query string true "Folder (base64 client path)"
// @Success 200 {object} map[string]interface{}
// @Failure 403 {object} models.ErrorResponse
// @Failure 500 {object} models.ErrorResponse
// @Security BearerAuth
// @Router /api/media/regenerate-thumbnails [post]
func (h *MediaHandler) RegenerateThumbnails(w http.ResponseWriter, r *http.Request) {
	// Check if user is admin
	claims := auth.GetClaims(r.Context())
	if claims == nil || !claims.IsAdmin {
		respondError(w, http.StatusForbidden, "Admin access required")
		return
	}

	if r.URL.Query().Get("path") == "" { // the home screen: the libraries' own pictures
		go h.regenerateLibraryPictures()
		respondJSON(w, http.StatusOK, map[string]interface{}{"status": "regeneration started", "path": ""})
		return
	}

	// A folder as every path is given: its client path in base64, checked like any other.
	targetPath, ok := h.decodeMediaPath(w, r, r.URL.Query().Get("path"))
	if !ok {
		return
	}
	if info, err := os.Stat(targetPath); err != nil || !info.IsDir() {
		respondError(w, http.StatusNotFound, "Folder not found")
		return
	}

	// Start regeneration in background: the folder's photos and videos, and the picture each of
	// its subfolders shows in its icon.
	go func() {
		count := 0
		client, _ := config.ClientPath(targetPath)
		entries, err := mergedEntries(client, targetPath) // every folder of the library that has it
		if err != nil {
			log.Printf("Failed to read directory for thumbnail regeneration: %v", err)
			return
		}
		for _, at := range entries {
			entry, entryPath := at.entry, at.path
			if entry.IsDir() {
				if file := h.folderPictureFile(entryPath); file != "" {
					if url := h.regenerateThumbnail(file); url != "" {
						h.notifyThumbnailReady(entryPath, url) // the folder's icon, in open listings
						count++
					}
				}
				continue
			}
			if mediaType := config.MediaType(entryPath); mediaType == "image" || mediaType == "video" {
				if h.regenerateThumbnail(entryPath) != "" {
					count++
				}
			}
		}
		log.Printf("Regenerated %d thumbnails in %s", count, targetPath)
	}()

	respondJSON(w, http.StatusOK, map[string]interface{}{
		"status": "regeneration started",
		"path":   clientPath(targetPath),
	})
}

// regenerateLibraryPictures makes each library's own picture again (its first merged folder's that has
// one, as the home screen shows: folderImage), telling open listings.
func (h *MediaHandler) regenerateLibraryPictures() {
	count := 0
	for _, lib := range config.GlobalConfig.Media.Paths {
		for _, f := range lib.Folders {
			if f.AsFolder {
				continue
			}
			root, err := filepath.Abs(f.Path)
			if err != nil {
				continue
			}
			picture := ownFolderPicture(root)
			if picture == "" {
				continue
			}
			if _, err := h.db.GetMediaItem(picture); err != nil { // not scanned yet: recorded now, as listings would
				info, err := os.Stat(picture)
				if err != nil {
					continue
				}
				h.db.SaveMediaItem(&models.MediaItem{Path: picture, Name: filepath.Base(picture), Type: "image",
					Size: info.Size(), MimeType: media.MimeType(filepath.Ext(picture))})
			}
			if url := h.regenerateThumbnail(picture); url != "" {
				h.notifyThumbnailReady(root, url) // the library's tile
				count++
			}
			break
		}
	}
	log.Printf("Regenerated %d libraries' pictures", count)
}

// ServeThumbnail serves a thumbnail, generating it on the fly if missing. Thumbnails are named
// by the hash of their media file's path, which identifies the item and therefore its library,
// so access follows the same group rules as streaming the file.
func (h *MediaHandler) ServeThumbnail(w http.ResponseWriter, r *http.Request) {
	name := filepath.Base(mux.Vars(r)["filename"])
	ext := strings.ToLower(filepath.Ext(name))
	hash := strings.TrimSuffix(name, filepath.Ext(name))
	if (ext != ".jpg" && ext != ".png") || !isPathHash(hash) {
		respondError(w, http.StatusBadRequest, "Invalid thumbnail name")
		return
	}

	item, ok := h.itemForHash(w, r, hash)
	if !ok {
		return
	}

	thumbnailPath, _ := media.GetThumbnailPath(config.GlobalConfig.Media.ThumbnailPath, hash, ext)
	if _, err := os.Stat(thumbnailPath); err != nil {
		log.Printf("Generating thumbnail on-the-fly for: %s", item.Path)
		generatedPath, err := h.thumbnailGenerator.GenerateThumbnail(item.Path)
		if err != nil {
			log.Printf("Failed to generate thumbnail for %s: %v", item.Path, err)
			respondError(w, http.StatusNotFound, "Thumbnail not available")
			return
		}
		thumbnailPath = generatedPath
	}

	// URLs are per-file and change (?v= / ?t=) when a thumbnail is regenerated.
	w.Header().Set("Cache-Control", "private, max-age=604800")
	fileio.ServeFile(w, r, thumbnailPath)
}

// ServeTrickplayFrame serves one trickplay frame, with the same access rules as thumbnails.
func (h *MediaHandler) ServeTrickplayFrame(w http.ResponseWriter, r *http.Request) {
	vars := mux.Vars(r)
	hash, frame := vars["hash"], vars["frame"]
	if !isPathHash(hash) || !trickplayFramePattern.MatchString(frame) {
		respondError(w, http.StatusBadRequest, "Invalid trickplay frame")
		return
	}
	trickplayDir := config.GlobalConfig.Media.TrickplayPath
	if trickplayDir == "" {
		respondError(w, http.StatusNotFound, "Trickplay not configured")
		return
	}

	if _, ok := h.itemForHash(w, r, hash); !ok {
		return
	}

	w.Header().Set("Cache-Control", "private, max-age=604800")
	fileio.ServeFile(w, r, filepath.Join(trickplayDir, hash, frame))
}

// itemForHash looks up the media item a thumbnail/trickplay hash belongs to and checks the
// requester may access it, writing the error response if not.
func (h *MediaHandler) itemForHash(w http.ResponseWriter, r *http.Request, hash string) (*models.MediaItem, bool) {
	item, err := h.db.GetMediaItemByPathHash(hash)
	if err != nil {
		respondError(w, http.StatusNotFound, "Not found")
		return nil, false
	}
	if !h.canAccessPath(r, item.Path) {
		// Same response as a missing item, so hashes can't be probed.
		respondError(w, http.StatusNotFound, "Not found")
		return nil, false
	}
	return item, true
}

var trickplayFramePattern = regexp.MustCompile(`^frame-\d+\.jpg$`)

func isPathHash(s string) bool {
	if len(s) != 64 {
		return false
	}
	for _, c := range s {
		if !(c >= '0' && c <= '9' || c >= 'a' && c <= 'f') {
			return false
		}
	}
	return true
}

func (h *MediaHandler) isValidMediaPath(path string) bool {
	_, ok := libraryForPath(path)
	return ok
}

// ThumbnailUpdates streams thumbnail-ready events over SSE. It sits behind AuthMiddleware, and
// each client only receives events for files its group can access.
func (h *MediaHandler) ThumbnailUpdates(w http.ResponseWriter, r *http.Request) {
	flusher, ok := w.(http.Flusher)
	if !ok {
		http.Error(w, "Streaming not supported", http.StatusInternalServerError)
		return
	}

	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-cache")
	w.Header().Set("Connection", "keep-alive")

	id, events := h.thumbnailHub.register(userGroup(r))
	defer h.thumbnailHub.unregister(id)

	// Send initial connection message to trigger onopen event
	fmt.Fprintf(w, ": connected\n\n")
	flusher.Flush()

	ticker := time.NewTicker(30 * time.Second)
	defer ticker.Stop()

	for {
		select {
		case ev := <-events:
			if ev.name != "" {
				fmt.Fprintf(w, "event: %s\n", ev.name)
			}
			fmt.Fprintf(w, "data: %s\n\n", ev.data)
			flusher.Flush()
		case <-ticker.C:
			fmt.Fprintf(w, ": keepalive\n\n")
			flusher.Flush()
		case <-r.Context().Done():
			return
		}
	}
}

// makeThumbnail makes a queued thumbnail, saves it with the file and tells the pages showing it.
func (h *MediaHandler) makeThumbnail(job thumbnailJob) {
	item := job.item
	if item.Type == "image" {
		item.ThumbnailURL = h.scanner.GenerateImageThumbnail(item.Path)
	} else {
		item.ThumbnailURL = h.scanner.GenerateVideoThumbnail(item.Path)
	}
	if job.probe || item.Type == "video" && item.Duration <= 0 {
		// Its length and size, for a file new to the database, or a video whose length wasn't read
		// (it couldn't be read when it was scanned, and the scan doesn't look at it again; the
		// trickplay job fills it in too, later). This also keeps a length trickplay saved meanwhile
		// from being written over with the 0 this item was queued with.
		if probed, err := h.scanner.GetFileMetadata(item.Path); err == nil {
			item.Duration, item.Width, item.Height = probed.Duration, probed.Width, probed.Height
		}
	}
	h.db.SaveMediaItem(&item)
	h.notifyThumbnailReady(item.Path, item.ThumbnailURL)
}

// notifyThumbnailReady tells SSE clients that may access filePath about its new thumbnail
func (h *MediaHandler) notifyThumbnailReady(filePath, thumbnailURL string) {
	if thumbnailURL == "" {
		return
	}
	jsonData, err := json.Marshal(map[string]string{
		"path":         clientPath(filePath),
		"thumbnailURL": thumbnailURL,
	})
	if err != nil {
		return
	}
	h.thumbnailHub.broadcast(filePath, sseEvent{data: string(jsonData)})
}

// MusicIndexes are the music libraries' indexes, which the Guide's music channels share.
func (h *MediaHandler) MusicIndexes() *media.MusicIndexes { return h.music }
