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

Weird Streamer is a self-hosted media server for movies, TV shows, music, photos and documents. It has
apps for Android TV, Android, iPhone and iPad, plus a web UI. It can also turn your library into live TV
channels, with a program guide.

The server runs on Linux, macOS and Windows. To get started, see [INSTALL.md](INSTALL.md).

<p align="center">
  <img src="docs/images/guide-tv.png" alt="The Guide on Android TV: the Weather channel playing above a grid of channels" width="800">
</p>
<p align="center">
  <img src="docs/images/player-tv.jpg" alt="The Android TV player with preview frames above the seek bar" width="560">
  <img src="docs/images/library-phone.png" alt="A movie library on an Android phone" width="150">
</p>

## Features

- **The Guide**: network, genre and music channels made from your own files, with prime-time lineups,
  filler between shows, voice-overs on the credits and a local weather channel (US only)
- **Direct play** where the device supports it. Otherwise only the audio or video that needs it is
  transcoded, with NVENC, Quick Sync, VA-API or VideoToolbox
- **Automatic quality** on slow connections, up and down, usually without rebuffering
- **Actors on screen**: pause a movie or episode to see who's in the scene, or jump to an actor's other
  scenes (optional, runs on your server)
- **Subtitles** drawn by the player, so turning them on doesn't cause a transcode: SRT, WebVTT, styled
  ASS/SSA, PGS and VobSub, plus OpenSubtitles search
- **DVD ISOs** and `VIDEO_TS` folders, with titles, chapters and angles
- **Music** matched on MusicBrainz, with synced lyrics, playlists and artist photos
- **Skip Intro** and **Skip Credits**, by button or automatically
- **Downloads** on Android and iPhone, with the next episodes fetched while you watch
- **Extras**, collections, slideshows, and a playlist for each user
- **Multi-user**, with per-library access and progress synced across devices
- **Settings in every app**, so you can run the server from the couch

### The Guide

- Network and genre channels, each with its own logo
- Shows in episode order, with a weekly prime-time lineup
- Music channels: whole albums, or a mix by genre
- Filler clips between programs, from a library you choose
- "Up next" voice-overs over the credits (Piper)
- A Guide channel with previews
- A Weather channel: local, regional and national forecasts, radar and music (National Weather Service)
- Jump to Original: from a program to the video itself

### Movies and TV

- Matched on TMDB: posters, backdrops, seasons, episodes, cast. Fix Match for admins, from any app
- Library view with posters and progress, or browse by folder
- Extras (featurettes, deleted scenes, trailers) listed with their movie or show
- Collections: make your own, or use TMDB's film series, with the ones you're missing indicated
- Cast pages with biography and filmography
- Actors on screen matches faces with the title's cast photos. It's off by default and needs OpenCV
  (`./setup.sh faces`)
- Theme music on title pages
- Format details per video (4K · HEVC · Dolby Vision · TrueHD Atmos 7.1)
- Continue Watching and Recently Added, per user and across devices
- My Playlist: each user's own list of videos, seasons, albums and songs to play next

### Playback

- Transcode menu with compatibility and quality presets
- Quality drops when the connection is too slow and goes back up when it recovers. Discs, and converted
  video in the browser, pause for a moment when it drops
- Skips respond at once, with a preview frame when the new position has to load
- Trickplay (seek-bar previews)
- Resume on any device. A server restart usually doesn't interrupt what's playing
- Skip Intro and Skip Credits, detected from chapters, audio fingerprinting (Chromaprint) or black frames
- Preferred audio and subtitle languages per account
- Rotate, zoom and pan
- TV: frame rate and HDR display matching, with an optional delay so you don't miss the start; fill,
  aspect ratio and playback speed
- Phone: swipe to seek, brightness and volume gestures, pinch to zoom, picture-in-picture

### Subtitles

- SRT and WebVTT, styled ASS/SSA (libass), PGS and VobSub, embedded or beside the video. DVB and XSUB are
  burned in
- Font, size, color, background, outline and opacity
- Search and download from OpenSubtitles, with timing correction
- Forced subtitles, and subtitles on by default if you want them

### Music

- MP3, FLAC, AAC, Opus and more, converted only when the device can't play the file
- Albums identified by tags, disc ID or audio fingerprint (AcoustID)
- CD images (`.cue` or `.toc` with `.bin`) as albums, without splitting them
- Lyrics from `.lrc` files, tags or LRCLIB, following the song when they're timed
- Playlists, shuffle, repeat and a queue
- Background playback with lock screen and Bluetooth controls on Android and iPhone

### Downloads (Android and iPhone)

- Original, compatibility transcode or compressed
- Subtitles, intro and credits markers and trickplay saved with each download
- Download Ahead: the next episodes download while you watch
- Albums, artists and playlists
- Offline mode when the server can't be reached

### Photos and documents

- Photo viewer with swipe, zoom, pan and rotate
- Slideshows of photos, videos and songs, each photo shown for a time you choose
- Apple Live Photos, and Samsung and Google Motion Photos
- HEIC and HEIF
- PDF viewer with page thumbnails, and a two-page spread on TV

### Server

- Precompiled binaries for Linux (x86-64 and ARM64), macOS (Apple Silicon) and Windows (64-bit)
- Several folders merged into one library, and plain folder libraries for home videos and anything else
- Users and groups, with per-library access
- Streams page: who's watching what
- HDR to SDR tone mapping, on the GPU where possible
- Background jobs that back off while the disk is busy
- Damaged-video detection and repair (remux to an indexed MKV), keeping the original until you replace it
- Unresponsive NFS and SMB shares skipped instead of hanging the server
- Nightly backups, and restore
- In-place upgrades (`./setup.sh upgrade`)
- HTTPS and HTTP/2, reverse proxy support, sign-in and access logs
- Separate storage locations for thumbnails, trickplay, logs and the rest
- Your own keys for TMDB and OpenSubtitles

### Apps

- Android TV and Android phones and tablets (one app)
- iPhone and iPad, through AltStore or SideStore
- Web UI
- 21 themes
- Account PINs on shared devices
- SMB shares without a server (Android)

## Development

See the READMEs for the [server](Server/README.md), [Android app](Android/README.md) and
[iPhone app](iOS/README.md).

## Screenshots

The movies and shows pictured are made up. The space footage is from NASA, whose use here isn't an
endorsement. The Weather channel's music is by Kevin MacLeod (incompetech.com), CC BY 4.0.

## License

Copyright (C) 2026 Ash Gandhi.

Weird Streamer is free software under the GNU Affero General Public License, version 3 or (at
your option) any later version: see [LICENSE](LICENSE) and [NOTICE](NOTICE). If you run a
modified version for other people over a network, the AGPL asks you to offer them its source.
