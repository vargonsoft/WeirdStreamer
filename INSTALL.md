# Installing Weird Streamer

How to install the server and the apps, what the server needs beside itself, and how to build it all
from source. What it does is in the [README](README.md).

- [Server](#server)
  - [Linux](#linux)
  - [macOS](#macos)
  - [Windows](#windows)
  - [Hardware encoding](#hardware-encoding)
  - [ffmpeg](#ffmpeg)
  - [CJK subtitle font](#cjk-subtitle-font)
  - [The Guide's voice-overs and music](#the-guides-voice-overs-and-music)
  - [HEIC photos](#heic-photos)
- [Android app](#android-app)
- [iPhone and iPad app](#iphone-and-ipad-app)
- [Build from source](#build-from-source)
- [Repository layout](#repository-layout)

## Server

Each [release](https://github.com/vargonsoft/WeirdStreamer/releases/latest) has a server package
for each platform:

| Package | For |
| --- | --- |
| `weirdstreamer-server-<version>-linux-amd64.tar.gz` | Linux on x86-64 (most PCs and servers) |
| `weirdstreamer-server-<version>-linux-arm64.tar.gz` | Linux on ARM64 (Raspberry Pi 4 and 5 with a 64-bit OS, ARM servers) |
| `weirdstreamer-server-<version>-darwin-arm64.tar.gz` | Macs with Apple Silicon (M1 and later) |
| `weirdstreamer-server-<version>-windows-amd64.zip` | Windows on x86-64 |

`SHA256SUMS` in the release lists each file's checksum.

Unpack the package where the server should live and run its setup. The server keeps its data in a
`var` folder beside it. Setup:
- on Debian and Ubuntu, offers to install ffmpeg, and the optional tools for HEIC photos and CJK
  subtitles, when they're missing;
- can set up your graphics card for [hardware encoding](#hardware-encoding);
- asks for the server's name, its port (9000 unless you pick another) and whether to use HTTPS;
- writes `config.yml` and creates the admin user;
- offers the [Guide's voice-overs and music](#the-guides-voice-overs-and-music);
- can install a service that starts the server at boot;
- then opens the web UI.

Sign in as the admin: Settings opens where you add your libraries (Browse… picks each one's folder on
the server) and, for movie and TV libraries, a TMDB API token. Every setting is explained in
`config.example.yml`.

Every night at 4:00, the server backs up its databases and `config.yml` into `var/backups`, keeping
the newest 7. The databases hold accounts, watch progress, matches, and marked intros and credits.
Settings (Server › Backups) changes when and how many, and has Back up now. To keep the backups off
the machine, point `config.yml`'s `database.backupPath` at another disk or a share.

An upgrade installs the latest release over the one you have. Your `config.yml`, data and service
stay. Before it installs, it backs up the databases. The files it replaces are kept in `.previous`,
one upgrade back. If someone is watching, it asks before restarting the server.

### Linux

#### Install

```bash
tar xzf weirdstreamer-server-*-linux-amd64.tar.gz
cd weirdstreamer-*/
./setup.sh
```

On ARM, use the `linux-arm64` package. The Linux packages need glibc 2.34 or later: Debian 12, Ubuntu
22.04, RHEL 9, Raspberry Pi OS 12 (64-bit) or newer. The server needs `ffmpeg` and `ffprobe` (see
[ffmpeg](#ffmpeg)), and HEIC photos need `heif-convert` (see [HEIC photos](#heic-photos)).

The service is a systemd one. `./setup.sh service` installs it later, and `./setup.sh
remove-service` removes it. Without it, run `./bin/weird-streamer` from the server's folder.

Setup asks which user and group the service runs as. Each can be a name or a number, and the
default is you. Another account needs the server's folder, so setup offers to give it the folder. If
you're in the `video` and `render` groups for hardware encoding, setup offers to add that account
too. That account also needs to read your libraries. From then on, run setup's other steps as that
account, for example `sudo -u media ./setup.sh upgrade`.

<details>
<summary>A sample run of setup</summary>

This run is on Ubuntu with an NVIDIA card. The answers are typed after each `:`, and an empty answer
takes the default in brackets.

```
== Programs the server uses
ffmpeg has everything Weird Streamer needs: ffmpeg version 8.0.1-3ubuntu2 Copyright (c) 2000-2025 the FFmpeg developers
Optional: pyftsubset (fontTools) isn't installed; styled subtitles in Chinese, Japanese or Korean show as boxes
Noto Sans CJK is there (/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc)
Optional, everything else works without them:
  fonttools: styled subtitles in Chinese, Japanese or Korean show their characters, not boxes
Install fonttools (asks for sudo)? [y]: n
== Hardware encoding
Found NVIDIA graphics: NVENC can encode with NVIDIA's driver (not nouveau).
  Nothing to change: choose the encoder in Settings (Server › Streaming).
== Settings (written to config.yml; config.example.yml explains them all)
Server name, which the apps show [mediabox]: Home Media
Port to listen on [9000]:
Use HTTPS (with HTTP/2)? [n]: y
Folder for the certificate and key [var/config]:
Generate a self-signed certificate and key there? [y]:
Wrote var/config/cert.pem and var/config/key.pem (valid for a year).
Wrote ./config.yml
config.yml is owner-only: it holds the JWT secret.
== Admin user
Create an admin user now? [y]:
Admin username [admin]:
Enter password:
Confirm password:
User created: admin (ID: 1, Admin: true, Group: parents)
== The Guide's voice-overs and music (optional)
Set up the Guide's voice-overs ("Stay tuned for…" over the credits): Piper and two voices, about 180 MB? [y]: n
Download the Guide's music (Kevin MacLeod's smooth jazz, CC BY: 20 tracks, about 140 MB)? [y]: n
== Starting
Install a systemd service, so the server starts at boot? [n]: y
Run the server as user (a name or a UID) [media]:
And group (a name or a GID) [media]:
media also needs to read your libraries' folders.
== Installing /etc/systemd/system/weirdstreamer.service (asks for sudo)
[sudo] password for media:
Created symlink /etc/systemd/system/multi-user.target.wants/weirdstreamer.service → /etc/systemd/system/weirdstreamer.service.
The server is now running and will auto-start at boot.
Read server logs with: journalctl -u weirdstreamer -f
Auth and access logs are in the folder server.logsPath names in config.yml
Stop the server with: sudo systemctl stop weirdstreamer
Remove the service with: ./setup.sh remove-service
Restart the server (no sudo needed) with: bin/wscli server restart

The web UI: https://localhost:9000 (from other devices: https://192.168.1.20:9000)
With a self-signed certificate, the browser asks you to accept it first.
Sign in as the admin user: Settings opens to add a library (and the TMDB token
for movie and TV libraries) while there are none.
Open it in a browser now and sign in as admin? [y]:
```

</details>

#### Upgrade

In the server's folder:

```bash
./setup.sh upgrade
```

`./setup.sh upgrade --check` only says whether there's a newer release.

### macOS

#### Install

On a Mac with Apple Silicon, with [Homebrew](https://brew.sh) installed:

```bash
tar xzf weirdstreamer-server-*-darwin-arm64.tar.gz
cd weirdstreamer-*/
./setup.sh
```

Homebrew's ffmpeg lacks three things the server uses: the DVD reader, Chromaprint and libass (see
[ffmpeg](#ffmpeg)). So setup offers to build the server's own into the package's `ffmpeg` folder,
with Homebrew's libraries. It takes a few minutes, and the server uses that one first. Hardware
encoding needs nothing installed: VideoToolbox is part of macOS. For HEIC photos, `brew install
libheif`.

The service is a launchd one (`/Library/LaunchDaemons/com.weirdstreamer.server.plist`), started at
boot before anyone logs in. Setup asks which user and group it runs as, as on Linux.

macOS doesn't let a service read Desktop, Documents, Downloads, or external and network drives until
it's allowed. If a library is in one of those, add the package's `bin/weird-streamer` to System Settings ›
Privacy & Security › Full Disk Access, then restart the server. Shares you mount in Finder when you
log in aren't there at boot, so their libraries stay empty until they're mounted.

#### Upgrade

In the server's folder:

```bash
./setup.sh upgrade
```

`./setup.sh upgrade --check` only says whether there's a newer release. The `ffmpeg` folder setup
built stays.

### Windows

#### Install

Unzip `weirdstreamer-server-*-windows-amd64.zip` where the server should live, and run `setup.cmd`
in it. Double-click it, or run it from PowerShell. Setup:
- offers to install ffmpeg with winget (Gyan's "full" build, which has everything the server uses);
- asks for the server's name, its port and whether to use HTTPS, with a self-signed certificate if
  you like;
- creates the admin user;
- offers the [Guide's voice-overs and music](#the-guides-voice-overs-and-music);
- offers the service.

The Windows service starts the server at boot. It runs as your user, so the server can reach your
drives and network shares, and Windows Firewall lets it through.

Installing the service needs an administrator PowerShell. If you ran `setup.cmd` from one, setup has
already installed it. Otherwise, open an administrator PowerShell in the server's folder and run:

```powershell
.\bin\wscli.exe service install
```

It asks for your Windows password once, to give to the service. To remove the service:

```powershell
.\bin\wscli.exe service remove
```

To run the server without the service, run `.\bin\weird-streamer.exe` from the server's folder.

To set up the Guide's voice-overs and music later, run `.\setup.cmd guide`.

#### Upgrade

In the server's folder:

```powershell
.\setup.cmd upgrade
```

`.\setup.cmd upgrade -Check` only says whether there's a newer release. The upgrade needs no
administrator rights: the service restarts on the new version by itself.

### Hardware encoding

The server encodes video for transcodes (streams the client can't decode) and for re-encoded
downloads. By default that's libx264 on the CPU. A GPU encoder offloads most of that work, and in
tests on a film it matched x264 veryfast's quality (SSIM) at the same bitrate:

| GPU | Encoder | What it needs |
| --- | --- | --- |
| NVIDIA | NVENC | NVIDIA's own driver (not nouveau) |
| Intel | Quick Sync, or VA-API | Intel's media driver (and its VPL GPU runtime for Quick Sync); the server's user in the `video` and `render` groups |
| AMD | VA-API | Mesa's VA-API driver; the server's user in the `video` and `render` groups (untested on an AMD card) |
| Apple Silicon Mac | VideoToolbox | Nothing |

On Linux, `./setup.sh gpu` finds your graphics card and lists what's missing. On Debian and Ubuntu
it offers to install the packages and add the groups (`./setup.sh gpu --check` only reports). The
server tests each encoder at startup and logs what it found. Turn it on in Settings › Server ›
Streaming. You can also set how many encodes may run on the GPU at once there; the rest use the CPU.
NVIDIA's GeForce drivers allow only a few at once (8 or 12, depending on the version): the server
measures that at startup and never goes past it.

### ffmpeg

The server runs `ffmpeg` and `ffprobe` (both come with ffmpeg) for thumbnails, seek-bar previews,
transcoding, subtitles and finding intros. Not every ffmpeg build has all it uses:

| What it needs | For | Without it |
| --- | --- | --- |
| The H.264 encoder, libx264 | Transcoding video | Required |
| libass (the `subtitles` filter) | Burning subtitles into a transcode | Required |
| The DVD reader, `dvdvideo` (ffmpeg 7.0 or later) | Playing disc images (`.iso`) | Discs don't play |
| Chromaprint | Intro and credits detection by audio fingerprinting across a season | Only chapters named for them, and black-frame credits, are detected |

The rest (the AAC encoder, MP4 and WebVTT output, the `scale`, `overlay` and `blackdetect`
filters) is in every ffmpeg.

**The easy way:** your system's package. Debian's and Ubuntu's `ffmpeg` has all four, so
`sudo apt install ffmpeg` is enough; with a version older than 7.0 (`ffmpeg -version` shows it),
everything but disc images works. On a Mac, Homebrew's lacks the last three: the macOS package's
setup builds one that has them (see [macOS](#macos)).

**Checking an ffmpeg you have:** each of these prints a line when that part is there. They check
libx264, libass, the DVD reader and Chromaprint, in that order:

```bash
ffmpeg -hide_banner -encoders | grep -w libx264
```

```bash
ffmpeg -hide_banner -filters | grep -w subtitles
```

```bash
ffmpeg -hide_banner -demuxers | grep -w dvdvideo
```

```bash
ffmpeg -hide_banner -muxers | grep -w chromaprint
```

The release package's `check-ffmpeg.sh` does all of this at once (`setup.sh` runs it), and so does
`Server/scripts/check-ffmpeg.sh` in the repository.

**Building ffmpeg yourself,** where no package has what's needed: get its source from
[ffmpeg.org](https://ffmpeg.org/download.html) (7.0 or later) and the libraries it builds with (on
Debian or Ubuntu):

```bash
sudo apt install build-essential nasm pkg-config libx264-dev libass-dev libchromaprint-dev libdvdread-dev libdvdnav-dev zlib1g-dev
```

Then, in ffmpeg's folder, configure it with those libraries switched on (libx264 and the DVD
reader need `--enable-gpl`):

```bash
./configure --enable-gpl --enable-version3 --enable-libx264 --enable-libass --enable-chromaprint --enable-libdvdread --enable-libdvdnav --enable-zlib --disable-debug --disable-doc --disable-ffplay
```

```bash
make -j"$(nproc)" && sudo make install
```

That installs `ffmpeg` and `ffprobe` in `/usr/local/bin`, which comes before the system's on the
usual `PATH`; the systemd service finds them there too.

### CJK subtitle font

Styled (ASS/SSA) subtitles are drawn with libass, which needs a font for every character. The web
player, the Android apps and the iPhone and iPad app each draw from the fonts they can reach: a browser or a
phone's own fonts rarely include Chinese, Japanese or Korean characters, and a complete CJK font is
20 MB or more. So for the web and the apps the server makes a small subset of one, holding
just the characters a subtitle uses (and basic Latin), which takes a few kilobytes. The iPhone and iPad app
fetches one too, since its system fonts lack some Chinese characters.

It needs two things, both optional:

- **Noto Sans CJK:** found in the usual places (`/usr/share/fonts/opentype/noto/`, Debian's
  `fonts-noto-cjk` package; `/usr/share/fonts/noto/`, Alpine's `font-noto-cjk`), or set
  `media.cjkFontPath` in `config.yml`. The players use its family
  name ("Noto Sans CJK JP"), so other CJK fonts won't be matched.
- **fontTools' `pyftsubset`**, which makes the subsets. On Debian and Ubuntu, install the `fonttools`
  package:

  ```bash
  sudo apt install fonttools
  ```

  Or in a virtualenv, then set `media.subsetCommand` in `config.yml` to the `pyftsubset` it makes
  (the default is `pyftsubset` on the `PATH`):

  ```bash
  python3 -m venv ~/fonttools
  ~/fonttools/bin/pip install fonttools brotli
  ```

Without them, those characters show as boxes; nothing else changes. The iPhone and iPad app's system fonts have
Japanese and Korean, but not simplified Chinese, so it needs them too for those lines.
`Server/scripts/check-ffmpeg.sh` reports both. The Docker image has both (the font adds 19 MB, Python
and fontTools about 60 MB). Otherwise, install them yourself if you want that support: fontTools from
your system's packages, and the Noto Sans CJK font from yours (`fonts-noto-cjk` on Debian and Ubuntu,
`google-noto-sans-cjk-ttc-fonts` on Fedora):

```bash
sudo apt install fonts-noto-cjk
```

### The Guide's voice-overs and music

Two extras make the Guide sound like TV, and both are optional: an announcer who says what's on next
over the credits ([Piper](https://github.com/rhasspy/piper), in its own Python environment, with two
voices), and music under the Weather channel and the Guide channel's listings (20 tracks by Kevin
MacLeod, about 140 MB). `./setup.sh guide` (on Windows, `.\setup.cmd guide`) asks about each,
downloads them into `var`, checks their checksums and sets `config.yml`; `--check` (`-Check` on
Windows) only says what's there. Without them the Guide works the same, only quieter.

### HEIC photos

Phones save photos as HEIC (`.heic`, `.heif`). The server uses `heif-convert`, from libheif's
tools, to make their thumbnails and to send them to browsers as JPEG (`autoConvertImages`).
Without it, these photos still list but have no thumbnails, and most browsers can't show them.
On Debian or Ubuntu:

```bash
sudo apt install libheif-examples
```

## Android app

The server offers the app to its signed-in users: sign in to the web UI on the device and use the
link in Settings under My Account. The same APK is attached to each release, which the sign-in page
links to. It needs Android 10 or
later, and the same app works on Android TV and on phones. Install it from the file
(sideloading), then add your server by its name or address. Without a port, the app looks for it on
9000, 443, 80 and 8080, over HTTPS or HTTP, and saves the address it found.

Its own README, [Android/README.md](Android/README.md), covers building and testing it.

## iPhone and iPad app

The iPhone and iPad app isn't on the App Store. It runs on iOS 17 or later, and installs with
[AltStore](https://altstore.io) or [SideStore](https://sidestore.io): add this source in it once
(Browse › Sources, +), then install Weird Streamer from it:

```
https://github.com/vargonsoft/WeirdStreamer/releases/latest/download/altstore-source.json
```

Each new release then shows as an update. AltStore signs the app with your Apple ID; with a free
one, the app must be refreshed every 7 days (AltServer on your computer does it, or SideStore on
the phone). Each release also has the IPA itself. Keep the app and the server at the same release.
Add your server by its name or address. The app's README, [iOS/README.md](iOS/README.md), covers
what it does and how to build it yourself.

## Build from source

- **Server:** Go 1.26 with a C compiler (for SQLite), and [ffmpeg](#ffmpeg). `Server/start-server.sh` builds
  it, walks through the configuration and runs it. See [Server/README.md](Server/README.md),
  which also covers Docker.
- **Android app:** a JDK 17 or later, the Android SDK and NDK r29 (`ANDROID_NDK_HOME`, or
  `~/Android/Sdk/ndk/29.0.14206865`), with cmake, make, pkg-config and curl. The build compiles the
  ASS subtitle renderer with them (`Android/native/build-libass.sh`, run by Gradle), then
  `./gradlew assembleDebug` in `Android/`.
- **iPhone and iPad app:** Xcode 26 or later, and cmake and pkg-config (Homebrew). Run
  `iOS/native/build-libass.sh` once, then open `iOS/WeirdStreamer/WeirdStreamer.xcodeproj`. Its
  README has the details and the simulator build.
- **A release:** `./release.sh` checks the tools, runs the server tests and builds everything in
  `dist/<version>/`: the server packages, the APK, the IPA with its AltStore source,
  and their checksums. The ARM64 server is cross-compiled with `gcc-aarch64-linux-gnu`. The Mac's
  server and the iPhone app are built on a Mac over SSH, and the Windows server on a Windows machine.
  `--publish` puts them on GitHub as a release.

Server tests run from `Server/src`:

```bash
go vet ./internal/... ./cmd/... && go test ./internal/...
```

## Repository layout

| Folder | What's in it |
| --- | --- |
| `Server/src` | The Go server and its CLI (`cmd/weird-streamer`, `cmd/wscli`, `internal/…`) |
| `Server/web` | The web UI (HTML, CSS and JavaScript, no build step) |
| `Server/scripts`, `Server/package` | Building, running and setting up the server |
| `Server/docker` | Running the server in a container |
| `Android` | The Android TV and phone app (Kotlin, Jetpack Compose, ExoPlayer), with [its README](Android/README.md) |
| `iOS` | The iPhone and iPad app (SwiftUI, SwiftData), with [its README](iOS/README.md) |
| `Logo` | The app icon and wordmark |
