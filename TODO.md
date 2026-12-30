# TODO

Requests saved for later, newest last.

## Playback

- [x] **Web: a 4K film with E-AC-3 audio plays with no audio.** Find out why (likely an audio codec the browser
      can't decode, such as DTS, TrueHD or E-AC-3) and fix it.
- [x] **Audio track selection on TV, phone and web.** Choose among a file's audio tracks
      (languages, commentary, formats) the way subtitles can be chosen on TV. Also on the iPhone.
- [x] **Web: transcode automatically when the browser can't play a file**, as Android does when
      the device can't decode it (check the video and audio codecs and the container against what
      the browser supports, or fall back when playback fails).
- [x] **Web: a custom player for all videos** that looks and works more like the TV's player,
      replacing the browser's built-in controls (discs already use custom controls).
- [x] **Phone player gestures**, as in popular video players:
  - [x] Swipe left or right to seek back or forward.
  - [x] Swipe up or down on the left side for brightness.
  - [x] Swipe up or down on the right side for volume.
- [x] **Styled ASS/SSA subtitles.** Drawn by libass everywhere: JASSUB on the web, native on the
      Android TV and phone and the iPhone, from the server's `format=ass` script and the video's
      embedded fonts, on originals and transcodes alike, and files beside the video too. The
      "Styled subtitles" job copies the tracks out after scans, so a start or jump shows lines
      already on screen. Phone downloads keep them styled offline.

## Transcoding

- [x] **GPU encoding for downloads.** Download encodes (Compatibility and Compressed) use the GPU
      Settings chose, sharing its limit with streams, and x264 when it's full or fails. Measured
      first: at the same size the GPUs matched x264 in both modes, once x264's CRF was translated
      per encoder (which also fixed streaming transcodes' bitrates).

- [ ] **Rotate a Dolby Vision video and keep Dolby Vision.** Rotating now draws the picture in a
      TextureView, where HDR and Dolby Vision show as dim SDR. Options, checked 2026-11-27 (notes in
      CLAUDE.md, "Rotating Dolby Vision"):
  - [ ] Client: the decoder's rotation (`MediaFormat.KEY_ROTATION`), applied by the display hardware
        on the SurfaceView. Free if the onn's video plane can rotate; if not, the GPU falls back and
        faults. Try first, at night, with a Dolby Vision clip marked rotated.
  - [ ] Server: turn and re-encode with libx265 `-dolbyvision 1`, keeping Dolby Vision. Works
        (profiles 8.1 and 5), but x265 only and heavy: too slow for 4K on ws.
  - [ ] Server: turn and re-encode as HDR10 with Quick Sync HEVC (ws's GPU): HDR10 mode instead of
        Dolby Vision, cheap. Profile 5 through libplacebo to HDR10 first.

## DVD discs

- [x] **Send a disc image's DVD subtitles beside the stream instead of burning them in.** Every
      player draws them as PGS over the transcode (`media/dvddiscsub.go`), switching without a
      restart, and with subtitles off shows a DVD track's forced lines (files' too). Drawn
      subtitles don't show in the iPhone's picture-in-picture or AirPlay, as for files.
- [x] **Disc seeks land where they say.** ffmpeg's dvdvideo demuxer landed a seek up to 15 s from its
      target and labelled it as the target. The server now works out from the disc's tables where a seek
      lands, asks the one landing just before and trims to the time; titles' chapters and lengths come
      from the pictures' times (the tables run 0.1% short for NTSC). See CLAUDE.md, "Disc timelines and seeks".
- [x] **Subtitles in downloads of a disc's titles.** A disc's codecs report is its main title's
      (`media.DiscCodecs`), so phone and iPhone downloads save its DVD tracks as PGS (.sup) and keep the
      chosen audio track, as for a file.

## The Guide

- [x] **A live TV guide of pseudo-channels** made from the libraries, programmed the 80s/90s way, on
      the web, Android TV and phone and the iPhone: network and genre channels, the Guide, Weather and
      music channels, typed channels, voice-overs on the credits and Settings' Guide tab. The plan and
      its decisions are in [docs/GUIDE.md](docs/GUIDE.md).
- [ ] **The Guide's later phase** (docs/GUIDE.md, phase 7): admin channel editing (names, numbers,
      logos, hiding), summer reruns, a news source (an antenna tuner or a stream address) and a script
      that fetches commercials.

## Music

- [x] **Music libraries:** a `music` library type with albums, artists, genres, songs, playlists and
      folders, a player with a queue, shuffle and gapless playback on every client, MusicBrainz matching
      (tags, fingerprints, CD images' disc IDs) with a Fix dialog, downloads, lyrics and Guide music
      channels. The plan and its decisions are in [docs/MUSIC.md](docs/MUSIC.md); its open questions
      (ReplayGain, classical music, which release to prefer) are still to be decided.

## Trailers

- [ ] **Trailers for movies, and trailers and a promo clip before a movie.** Researched, not started: the
      sources, a proposal and the open questions are in [docs/TRAILERS.md](docs/TRAILERS.md).

## Platforms

- [x] **Server packages for Linux arm64 and macOS (Apple Silicon)**, beside Linux amd64:
      `release.sh` builds all three (`--platforms`); the Mac's setup builds ffmpeg and installs a
      launchd service. Intel Macs are left out (current macOS runs only on Apple Silicon).
- [x] **Server package for Windows x64.** `release.sh` builds it (`windows-amd64`, a .zip) on the
      Windows machine; `setup.cmd` installs ffmpeg, config.yml, the admin user and a Windows service,
      and upgrades and restores. Tried on the test VM. Notes in CLAUDE.md ("More server platforms").
