# WeirdStreamer Server

The Go server behind WeirdStreamer. It indexes media folders, matches movies and TV shows on
TMDB, streams video (as-is or transcoded with ffmpeg), plays DVD ISOs, encodes offline downloads,
and serves the web UI. The Android TV and phone app talks to the same API.

## Requirements

- Go 1.26 with CGO (SQLite is `mattn/go-sqlite3`), so a C compiler too.
- `ffmpeg` and `ffprobe` on `PATH`, for thumbnails, trickplay, transcoding and disc playback.
- Python 3 with PyYAML (`python3-yaml`), for the scripts that read `config.yml`.
- Optional: fontTools' `pyftsubset` and a CJK font (Noto Sans CJK), for styled subtitles in Chinese,
  Japanese or Korean (the web, Android and iPhone apps all fetch subsets from the server). See [INSTALL.md](../INSTALL.md#cjk-subtitle-font).
- Optional: a TMDB API read access token for movie and TV metadata.

## Build and run

Without Docker, `./start-server.sh` does everything:

- If `bin/` is missing, it runs `scripts/build.sh`, which builds `bin/weird-streamer` and `bin/wscli`.
- The first time, there's no `config.yml`, so it runs `scripts/create-config.sh`. That checks the
  tools (Go, gcc, ffmpeg, PyYAML, and openssl for a certificate), asks for the port, the libraries
  and whether to use HTTPS, generates a self-signed certificate if you want one, and writes
  `config.yml` from `config.example.yml` (with its comments) and a fresh JWT secret. It can also
  create the admin user.
- Then it runs `scripts/live.sh`, which keeps the server in this terminal and logs to
  `server.logsPath`.

You can also build with `make build` or `scripts/build.sh`, and create `config.yml` with
`scripts/create-config.sh` or by copying `config.example.yml` and editing it. The server reads
`./config.yml`, or the file named by `CONFIG_PATH`. It serves the web UI from `./web`, so run it from
this directory. Create the admin user with `./bin/wscli user create <name> --admin --group parents`.

If `streaming.enableHTTP2` is on and the certificate and key files (`server.certFile` and
`server.keyFile`, default `cert.pem` and `key.pem`) exist, the server uses HTTPS (with HTTP/2).
Otherwise it falls back to plain HTTP.

## Release package

`./release.sh` at the top of the repository builds a release into `dist/<version>/`: a server
package per platform (`weirdstreamer-server-<version>-<platform>.tar.gz`: `linux-amd64`,
`linux-arm64` and `darwin-arm64`, Macs with Apple Silicon) with the binaries, the web UI with the
Android app to download, `setup.sh` and `config.example.yml`, plus the APK, the iPhone app's IPA with
its AltStore source (see `iOS/README.md`) and `SHA256SUMS`. The
ARM Linux one is cross-compiled (`gcc-aarch64-linux-gnu`); the Mac one is built on the Mac named in
`iOS/remote/remote.local` over SSH. `--platforms` builds only some.

To install the package, unpack it and run `./setup.sh` in it. It asks for the server's name, port
and HTTPS and writes `config.yml`, can create the admin user, and can install a service that starts
the server at boot: systemd, or on macOS a launchd daemon (later: `./setup.sh service`; to undo it,
`./setup.sh remove-service`). On a Mac it first offers to build the server's own ffmpeg into the
package (`build-ffmpeg.sh`, about 10 minutes with Homebrew), since Homebrew's lacks the DVD reader,
chromaprint and libass; the server uses `ffmpeg/bin` beside its `bin` folder first. A Mac's
service can't read Desktop, Documents, Downloads or removable and network volumes until
`bin/weird-streamer` has Full Disk Access (System Settings › Privacy & Security).
Where it finds Intel, AMD or NVIDIA graphics, it lists what hardware encoding needs and offers to
set it up: on Debian and Ubuntu it installs the missing packages (Intel's media driver and Quick
Sync runtime, Mesa's VA-API drivers, NVIDIA's encode library or a kernel module for the running
kernel) and adds the user to the `video` and `render` groups. Elsewhere it says what to install.
`./setup.sh gpu` does that step alone (`--check` only reports). Setup also offers the Guide's
extras: voice-overs on the credits (Piper and two voices, about 180 MB, in `var/piper` and
`var/piper-voices`; it needs Python 3.9 or later) and its music (20 tracks, about 140 MB, in
`var/guide-music`), each file checked against its checksum; `./setup.sh guide` does that step alone
(`setup.cmd guide` on Windows). Backups of the databases and
config.yml are made on Settings' schedule (Server › Backups; nightly by default) into
`database.backupPath`; `./setup.sh restore` (or `bin/wscli backup restore <file>`, with the server
stopped) puts one back. `./setup.sh upgrade` installs the
latest GitHub release over the package (keeping config.yml, the data and the service, and the files
it replaced in `.previous/`) and restarts the service; `--check` only says whether there's a newer one. AMD's needs are assumed (Mesa's
VA-API), not tested on a card.
Then it prints the web UI's address and offers to start the server and open it. Sign in as the
admin: while there are no libraries, Settings opens at Media Paths to add them (and the TMDB token).
Otherwise run `./bin/weird-streamer` from that folder. It needs ffmpeg, nothing else.

## Docker

Files are in `docker/`. Copy `config.example.yml` to `config.yml` and edit it, then run
`make docker-compose-up`. That writes `docker/docker-compose.override.yml` (one read-only mount per
library, at the same path inside the container) and `docker/config.container.yml` (the config the
container runs with, its data under `var/`), then builds and starts the server on port 9000.

`make docker-config` asks which user the container runs as: you (the default, so it can read the
libraries and write `var/`), root, or another uid:gid. Pass `DOCKER_USER=current|root|uid:gid` to
choose without the prompt. Run it again after changing the libraries. For your own mounts (a folder outside the libraries, say),
copy `docker/docker-compose.extra.example.yml` to `docker/docker-compose.extra.yml` and add them there.
The generated files are rewritten, so don't edit them. The generated files are git-ignored,
and the container config holds the secrets. Create the admin user with
`docker compose -f docker/docker-compose.yml -f docker/docker-compose.override.yml exec weirdstreamer /app/wscli user create admin --admin`.

## Configuration

See `config.example.yml`, which explains each setting in its comments. The main sections:

- `server`: `host`, `port`, and the TLS `certFile` and `keyFile` for HTTPS.
- `database`: paths for the users database (accounts, playback progress) and the media database
  (index, TMDB data, discs).
- `groups`: the access groups. Every user is in one of them, and each library lists those that
  may see it; nothing else may name a group. Settings → Groups (web) and the phone's Server tab
  add, rename (its users and libraries follow) and remove them (refused while still in use).
- `media.paths`: the libraries. Each has a `name`, a `path`, the `groups` allowed to see it, and
  an optional `type` of `movie` or `tv` (typed libraries get TMDB matching and the Library view).
  `continueWatchingMode` says where its videos in progress show on Continue Watching: `on` (the
  default: the home screen's list and the library's own), `libraryOnly` (only the library's own)
  or `off`. Settings → Media Paths edits it too.
- `media`: where thumbnails, trickplay frames, artwork and download encodes go, and which file
  extensions count as video, image and document.
- `auth`: the JWT secret and token lifetime. Change the secret.
- `metadata`: `tmdbAccessToken` and `language`.

Admins can also change libraries, groups and the TMDB token from the web UI's Settings. A change
there starts a metadata sync without a restart.

The server saves the file too (Settings, the Jobs page, `wscli config add-path`). A save changes
only the values that changed: your comments, blank lines, the order of settings and anything the
server doesn't know stay as you wrote them.

`config.yml` holds secrets and is git-ignored.

## Behind a reverse proxy (nginx)

The server can face the internet itself, but it also works behind a reverse proxy such as nginx
that holds the public certificate. The proxy must say who the client is and how it connected,
and must not get in the way of long video streams.

**Trust the proxy.** Put the proxy's address (or network) in `server.trustedProxies`. The
forwarding headers below are believed only from those addresses, since any client could send
them. If the proxy runs on the same machine, that's `127.0.0.1`:

```yaml
server:
  trustedProxies: ["127.0.0.1"]
```

**Headers the proxy must send:**

| Header | nginx | What the server uses it for |
|---|---|---|
| `X-Forwarded-For` | `$proxy_add_x_forwarded_for` | The client's address, for the logs, sign-in limits and the Streams page. |
| `X-Real-IP` | `$remote_addr` | The same, if `X-Forwarded-For` is missing. |
| `X-Forwarded-Proto` | `$scheme` | Whether the client used HTTPS. The web UI's sign-in cookie is marked `Secure` only then. Without it, the cookie works over plain HTTP too. |
| `Host` | `$host` | Not used by the server, but keep it for the logs. |

The proxy must also pass these on unchanged, which nginx does by default:
- `Authorization`: the apps' sign-in.
- `Cookie`: the web UI's sign-in.
- `X-WeirdStreamer-Web`: without it, the web UI's changes are refused.
- `Range`: seeking and resuming.

**Headers the proxy doesn't need to add.** Every response already has a Content-Security-Policy,
`X-Content-Type-Options: nosniff`, `Referrer-Policy: same-origin` and `X-Frame-Options: DENY`.
If the proxy adds its own `Content-Security-Policy`, the browser applies both, and the web player
breaks unless the proxy's allows what the server's does (WebAssembly, and `'unsafe-eval'` under
`/vendor/jassub/`). `Strict-Transport-Security` is the proxy's to add, if you want it.

**Streaming.** Turn off response buffering and allow long reads. A transcode is produced while it
plays, and a paused video sends nothing for minutes. Don't turn on `proxy_cache` for the server.
Nothing is uploaded (requests are limited to 8 MB), so `client_max_body_size` can stay at its default.

An example, with the server on this machine on port 9000 with its own (possibly self-signed)
certificate:

```nginx
server {
    listen 443 ssl;
    http2 on;
    server_name media.example.com;
    ssl_certificate     /etc/letsencrypt/live/media.example.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/media.example.com/privkey.pem;

    location / {
        proxy_pass https://127.0.0.1:9000;   # http:// if the server runs without TLS
        proxy_http_version 1.1;

        proxy_set_header Host              $host;
        proxy_set_header X-Real-IP         $remote_addr;
        proxy_set_header X-Forwarded-For   $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;

        proxy_buffering off;          # send video as it comes
        proxy_request_buffering off;
        proxy_read_timeout 1h;        # paused and long-running streams
        proxy_send_timeout 1h;
    }
}
```

`proxy_pass` to `https://` doesn't check the server's certificate by default (`proxy_ssl_verify off`),
so a self-signed one works. If the proxy is the only way in, set `server.host` to `127.0.0.1` so the
server can't be reached around it.

## Users and access

Each user has one group, and sees a library only if that group is in the library's `groups`.

```bash
./bin/wscli user create <name> [--admin] [--group <group>]
./bin/wscli user list
./bin/wscli user set-group <name> <group>
./bin/wscli user change-password <name>
./bin/wscli user delete <name>
```

The CLI can also scan libraries (`./bin/wscli scan`) and generate trickplay frames ahead of time
(`./bin/wscli trickplay [--video P | --dir P | --library NAME]`, `./bin/wscli trickplay clean`).

## Code layout

- `src/cmd/weird-streamer/main.go`: startup and all routes. `src/cmd/wscli`: the admin CLI.
- `src/internal/handlers`: the HTTP API. Browse and stream, library and title pages, playback
  progress and Continue Watching, the admin Streams page, downloads, TMDB match fixing, users,
  config and access checks.
- `src/internal/media`: direct serving and ffmpeg transcoding, ISO9660/IFO parsing and disc
  streaming, download encodes, the active-stream tracker, thumbnails and trickplay.
- `src/internal/metadata`: TMDB matching and the library index.
- `src/internal/database`: SQLite. `src/internal/auth`: logins and JWTs.
- `web/`: the web UI (vanilla JS, no build step). Changes show up on a page reload.

## API overview

Everything under `/api` except login needs `Authorization: Bearer <token>` from
`POST /api/auth/login`. Paths are passed base64-encoded.

- `GET /api/media/browse`, `/api/media/stream`, `/api/media/details`: folders, streaming and
  file info. `stream` takes `transcode=1`, `start=`, `bitrate=`, `resolution=` and
  `auto-transcode=0`; discs also take `title`, `angle`, `audio` and `subtitle`.
- `GET /api/library`, `/api/library/title`: the Library view and title pages.
- `/api/playback/...`: progress sync, watched flags and Continue Watching.
- `GET /api/media/segments`, `/api/media/upcoming`, `/api/media/trickplay`: a video's intro and
  credits (and the next episode), the episodes after it (for the phone's Download ahead), and its
  seek-bar previews.
- `/api/downloads...`: offline-download encodes (`audio=` picks the audio track kept).
- `GET`/`PUT /api/account`: the signed-in user's audio and subtitle languages and whether subtitles start on; the codecs report's
  `preferred_audio` and `preferred_subtitle` are their tracks in a file.
- `/api/media/match...`: the Fix dialog (TMDB search, posters, episode mapping).
- `/api/config` (and `/api/config/folders`, the folder picker), `/api/users`, `/api/admin/streams`,
  `/api/admin/hardware` (the GPUs and the transcode encoders that work on them): admin only.
- `/thumbnails/`, `/trickplay/`, `/artwork/`: images.
- `GET /health`, and `GET /local/streams` (active streams, from localhost only, with the key the server writes to `local.key` beside its config.yml at each start as `X-Local-Key`).

`src/api/openapi.yaml` is from an early version and doesn't cover most of this.

## Tests

```bash
cd src
go vet ./internal/... ./cmd/...
go test ./internal/...
```

Use `./internal/...`, not `./...`: the stray `main` files in `src/` (`test_auth.go`,
`test_login.go`) break the build.

`./scripts/run-e2e.sh` builds the server and runs a test instance from `e2e/` (git-ignored, with its own
config, accounts and sample media) on http://localhost:9100.

## License

Copyright (C) 2026 Ash Gandhi. Weird Streamer is free software under the GNU Affero General Public
License, version 3 or (at your option) any later version: see `LICENSE` and `NOTICE` at the top of
the repository. If you run a modified version for others over a network, the AGPL asks you to offer
them its source.
