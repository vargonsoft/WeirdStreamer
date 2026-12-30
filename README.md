<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="Logo/wordmark-transparent.png">
    <img src="Logo/wordmark.png" alt="Weird Streamer" width="440">
  </picture>
</p>

<p align="center">
  <a href="https://github.com/vargonsoft/WeirdStreamer/releases/latest"><b>Download the latest release</b></a>
  · <a href="INSTALL.md">Install</a>
</p>

Weird Streamer is a self-hosted media server for your videos, photos and documents.

The server is available for Linux, macOS, and Windows, while clients are available for browsers, Android TV, Android phones and tablets, and iPhone and iPad.

To get started, see [INSTALL.md](INSTALL.md). For development, see the READMEs for the
[server](Server/README.md), [Android app](Android/README.md) and [iPhone app](iOS/README.md).

## Features

### Standout Features
- All subtitles are streamed in a side-channel and rendered on the client (except DVB and XSUB which are burned-in)
- Multiple subtitle fonts, sizes, colors, backgrounds/outline, and opacity
- Easily auto-enable subtitles and preferred language for all content
- Rotate, zoom, and pan on photos, videos, and PDFs
- Optional auto-skip for intros and credits
- Can attempt to fix corrupt or damaged videos, allowing optional replacement of the original
- Bring Your Own keys for TMDB and OpenSubtitles.com
- Optionally delay the start of playback during frame-rate changes or entering HDR or Dolby Vision modes on TV, so you don't miss anything
- Guide mode takes your content and constructs an old-school Programming Guide, complete with Guide and Weather channels and voice-overs on credits. Supply your own content for fillers between time slots
- Almost all settings are available in all apps so you don't have to run to the web client to change things
- In Folder view, video playback automatically moves on to the next video
- Specify individual storage locations for thumbnails, trickplay images, logs, etc.

### Libraries

- Movie and TV libraries matched on TMDB: posters, backdrops, seasons, episodes, cast
- Folder libraries for everything else: home videos, photos, documents
- Several folders merged into one library
- Library view with posters and progress, or browse by folder
- Format details per video (4K · HEVC · Dolby Vision · TrueHD Atmos 7.1)
- Collections: create your own or use TMDB's film series with the ones you're missing indicated
- Cast pages with biography and filmography
- Theme music on title pages
- Continue Watching and Recently Added, per user and across devices
- My Playlist: each account's own list of videos, seasons, albums and songs to play next
- Slideshows: named lists of photos, videos and songs, each photo shown for a time you choose
- Fix Match for admins, from any app

### Playback

- Direct play where the device supports it; otherwise the server transcodes only the streams it
  can't decode (often just the audio)
- Transcode menu with compatibility and quality presets
- DVD ISOs and `VIDEO_TS` folders, with titles, chapters, angles and audio tracks
- Subtitles: SRT and WebVTT, styled ASS/SSA (libass), PGS, VobSub, external files
- Subtitle search and download from OpenSubtitles, with timing correction
- Forced subtitles
- Preferred audio and subtitle languages per account
- Skip Intro and Skip Credits, detected from chapters, audio fingerprinting (Chromaprint) or
  black frames, with Auto Skip per show
- Trickplay (seek-bar previews)
- Resume on any device
- TV: frame rate and HDR display matching, zoom, fill, aspect ratio, rotation, playback speed
- Phone: swipe to seek, brightness and volume gestures, pinch to zoom, picture-in-picture

### The Guide

Live TV channels made from your libraries:

- Network and genre channels, each with its own logo
- Shows in episode order, with a weekly prime-time lineup
- Filler clips between programs
- "Up next" voice-overs over the credits (Piper)
- A Guide channel with previews
- A Weather channel: local forecast, radar and music (National Weather Service)
- Jump to Original: from a program to the video itself

### Downloads (Android and iPhone)

- Original, compatibility transcode or compressed
- Subtitles, intro and credits markers and trickplay saved with each download
- Download Ahead: the next episodes download while you watch
- Offline mode when the server can't be reached

### Photos and documents

- Photo viewer with swipe, pinch to zoom and pan
- Apple Live Photos
- Samsung and Google Motion Photos
- HEIC and HEIF
- PDF viewer with page thumbnails, and a two-page spread on TV

### Server

- Precompiled binaries for Linux (x86-64 and ARM64), macOS (Apple Silicon) and Windows (64-bit)
- Users and groups, with per-library access
- Admin settings from the web or any app
- Streams page: who's watching what
- Hardware encoding: NVENC, Quick Sync, VA-API, VideoToolbox
- HDR to SDR tone mapping, on the GPU where possible
- Background jobs that back off while the disk is busy
- Damaged-video detection and repair (remux to an indexed MKV)
- Unresponsive NFS and SMB shares skipped instead of hanging the server
- Nightly backups, and restore
- In-place upgrades (`./setup.sh upgrade`)
- HTTPS and HTTP/2, reverse proxy support, sign-in and access logs

### Apps

- Android TV and Android phones and tablets (one app)
- iPhone and iPad, through AltStore or SideStore
- Web UI
- 21 themes
- Account PINs on shared devices
- SMB shares without a server (Android)

## License

Copyright (C) 2026 Ash Gandhi.

Weird Streamer is free software under the GNU Affero General Public License, version 3 or (at
your option) any later version: see [LICENSE](LICENSE) and [NOTICE](NOTICE). If you run a
modified version for other people over a network, the AGPL asks you to offer them its source.
