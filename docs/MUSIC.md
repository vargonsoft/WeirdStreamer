# Music libraries

A third library type, `music`, beside `movie` and `tv`: albums, artists and genres with their art, a
music player with a queue on every client, matching to MusicBrainz (by tags or by audio fingerprint)
with a Fix dialog, per-account playlists, offline downloads on the phones, lyrics, and music channels
in the Guide. Keep this file up to date as the work goes, and follow its decisions.

## Decisions (2026-12-09)

- **Clients:** web, Android phone, Android TV and iPhone, all in the first version. The phones play in the
  background with lock-screen and Bluetooth controls.
- **Views of a music library:** Albums, Artists, Genres, Songs, Playlists and Folders.
- **Names on screen:** a matched album shows MusicBrainz's names, track order, dates and art; an
  unmatched one shows its tags. Fix can match an album to another MusicBrainz release, or use the files'
  own tags instead of MusicBrainz's names (keeping the match for art and IDs, or with no match at all).
- **Playlists:** each account's own, made, ordered and edited by it. The play queue can be saved as one.
- **Offline:** the phone and iPhone download albums, artists and playlists, as originals or smaller
  copies, and play them offline.
- **Formats:** MP3, AAC/M4A, FLAC, ALAC, Opus, Ogg Vorbis, WAV, AIFF, WMA, APE and DSD (DSF/DFF). Played
  as they are where the device can; otherwise transcoded as they play, to AAC (lossy sources) or FLAC
  (lossless ones). Each device has a Stream quality setting: Original, High (256k AAC), Low (128k AAC).
- **Gapless playback** on every player.
- **No scrobbling** for now: play counts and last played stay on the server.
- **Home screen and the library's page:** Recently Added (albums, through the existing Recently Added
  setting) and Recently Played (albums and playlists). Music never goes on Continue Watching.
- **Lyrics:** from the tags or a `.lrc` beside the track, else LRCLIB; timed ones scroll with the song.
- **TV:** music plays on while browsing, with a mini player; it stops when a video starts or the app is left.
- **The Guide:** music channels, a channel per genre playing the library's tracks with their album art.

## Sources

- **MusicBrainz** (`musicbrainz.org/ws/2`, JSON): releases, release groups, recordings, artists, genres.
  No key. One request a second, and a User-Agent naming the app and a contact URL (the project's GitHub,
  never the user's address).
- **Cover Art Archive** (`coverartarchive.org/release/<mbid>`): front and back covers in 250, 500 and
  1200 px. No key.
- **AcoustID** (`api.acoustid.org/v2/lookup`): a fingerprint and length in, recordings with scores out
  (`meta=recordings releases`). Two keys, sent in headers (`Acoustid-App-Key`, `Acoustid-User-Key`): the
  application key, Weird Streamer's, registered at acoustid.org/new-application and shipped in
  config.example.yml's `metadata.acoustidKey` (2026-12-10); and from 1 January 2027 the
  server owner's user key (acoustid.org/api-key), `metadata.acoustidUserKey`, never shipped. Both are set in Settings' Metadata on every client. An application
  key not yet approved is refused as a wrong one (error 4). 3 requests a second.
- **LRCLIB** (`lrclib.net/api/get`): plain and timed lyrics by artist, title, album and length. No key.
- Lookups go out from the server, as TMDB's do; Settings says so where the library's type is chosen.

## Server

### Config and library type

- `config.LibraryTypeMusic = "music"`. The library dialogs (web, phone, TV, iPhone) offer it.
- `supportedAudioFormats` in config.yml (`.mp3 .m4a .aac .flac .alac .opus .ogg .oga .wav .aif .aiff .wma
  .ape .dsf .dff .mka`), `config.MediaType` gives `audio`, `config.IsAudio`. A music library lists only
  audio, images and `.lrc` files; other libraries keep showing audio as files as today.
- `metadata.acoustidKey` and `acoustidUserKey` (above): with an application key, albums the tags don't
  find are matched by fingerprint.

### Scanning: tags (`media/musicscan.go`)

- The scanner reads each audio file's tags and stream with ffprobe (`-show_format -show_streams`): title,
  artist, album, album artist, track and disc numbers and totals, date, original date, genre, composer,
  compilation, ReplayGain, the MusicBrainz IDs Picard writes (`MUSICBRAINZ_ALBUMID`, `…TRACKID`,
  `…RELEASEGROUPID`, `…ARTISTID`, `…ALBUMARTISTID`; ID3's `TXXX:MusicBrainz Album Id` and so on), lyrics
  (`LYRICS`, `UNSYNCEDLYRICS`, ID3 `USLT`), codec, sample rate, bit depth, channels, bitrate, length, and
  whether it has embedded art (an `attached_pic` stream).
- Stored in the media database's `music_tracks`, the scanner's own record (disk path, like `media_items`;
  `models.MusicTrack`). Changed files are read again, as videos are.
- **Album grouping before any match:** a folder's tracks with the same album and album artist (else the
  same album and a "Various Artists" or compilation flag) are one album; disc folders (`CD1`, `Disc 2`)
  under an album folder join it. `music_albums` holds the grouping (an ID, its folder, its tracks).
- **Art:** `cover.*`, `folder.*`, `front.*`, `album.*` in the album's folder, else the first track's
  embedded picture (ffmpeg `-map 0:v -c copy`), else the Cover Art Archive's once matched. Kept in
  `artwork/music/<album>/`, served through the same thumbnail URLs with `?v=`.
- Format line (`media/format.go`): "FLAC · 24/96 · 2.0", "AAC · 256k", "MP3 · 320k".

### Matching (`metadata/music*.go`, a job like the TMDB lookups)

1. **IDs in the tags:** every track carries a MusicBrainz release ID, so the album is that release. One
   lookup (`/release/<id>?inc=recordings+artist-credits+genres+release-groups+media`).
2. **Tags:** search releases by album and artist (`/release?query=…`); score each candidate by track
   count, track titles and lengths (within 3 s), disc count, date; take the best above a threshold.
3. **Fingerprints** for albums still unmatched (and every track with no usable tags): ffmpeg's
   chromaprint muxer (`-f chromaprint -fp_format base64`, the first 120 s), then AcoustID. A recording is
   on many releases, so the album's release is the one its tracks' results vote for most, preferring the
   track count and the release group already guessed (Picard's way). Fingerprints are kept, so a Fix
   search can use them again.
4. Store the release (`music_releases`: title, artist credit, date, original date, label, country,
   genres, its media and tracks), artists (`music_artists`: name, sort name, MBID, disambiguation), each
   track's recording, and the cover from the Cover Art Archive (front 1200 px, and 500 px for grids).
   Refreshed after 90 days like the titles' data.
5. Albums that stay unmatched keep their tags and are listed as Unmatched, as videos are.

The job waits for busy disks and for ffmpeg as the other jobs do, keeps to MusicBrainz's one request a
second across the server, and shows its progress on the Jobs page ("Music matching").

### Fix dialog (admins; `handlers/musicmatch.go`)

For an album (or a single track):
- The current match and the files' own tags side by side.
- **Search MusicBrainz:** release search by album and artist (editable), results with cover, date, country,
  label, format (CD, vinyl, digital) and track count; also "Releases of this album" (the release group's
  other releases: a remaster, a deluxe edition).
- **Match by fingerprint:** what AcoustID's votes found, ranked.
- **Match a release:** the album's tracks lined up with the release's (by disc and track number, else by
  title and length), the pairing shown and adjustable before saving.
- **Use the files' tags:** names from the tags; the match kept only for art and IDs, or no match at all.
- **Pick a cover:** the Cover Art Archive's images for the release, or the folder's and embedded pictures.
- Reset.
Stored by client path (`music_overrides`: album folder or track, the release or "tags", the cover choice),
in `MoveClientPaths`, `MoveFile` and `DeleteUser`'s lists where they apply, as every client-path key is.

### Browse API (`handlers/music.go`)

- `GET /api/music/albums?lib=&sort=artist|title|year|added&genre=&artist=`: covers, title, artist, year,
  track count, `added_at`.
- `GET /api/music/album?lib=&id=`: the album page: cover, artists, date, label, genres, discs and tracks
  (title, artists, length, format, `path`, play count), the other albums in its release group here.
- `GET /api/music/artists?lib=` and `/artist?lib=&id=`: album artists (compilations under Various Artists);
  an artist's albums by date and the tracks they appear on elsewhere. An artist's `cover` is their photo (Artist
  photos, below), else their newest album's cover, and `photo_credit` the line a Wikimedia Commons photo needs.
- `GET /api/music/genres?lib=` and their albums.
- `GET /api/music/songs?lib=&sort=&offset=&limit=`: every track, paged.
- Folders: the folder view as today, with audio files listed and playable.
- `GET /api/music/shuffle?lib=&scope=library|artist|genre&id=&count=`: a shuffled set for "Shuffle all".
- Recently Added albums: `GET /api/library/new` gives a music library's arrivals by album (the newest
  track's date).
- Every reply's paths are client paths, as everywhere.

### Playback and play counts

- `GET /api/media/stream?path=` serves an audio original as it is (range requests). With
  `audiocodec=aac&bitrate=256k` or `audiocodec=flac` it transcodes audio-only (no video stream; MP4 for
  AAC, FLAC as itself), through the transcode cache like video. DSD is converted to 24-bit FLAC, 88.2 kHz.
- `GET /api/media/codecs` already describes audio files; the players decide play-as-is or transcode from
  it, as `OfflinePlayback` and `originalProblem` do for video.
- **Gapless needs the encoder delay and padding:** originals carry them (LAME/iTunSMPB headers, which
  ExoPlayer, AVFoundation and browsers read); our AAC transcodes must keep them too (fMP4's edit list),
  checked on every player.
- `POST /api/music/played {path}` when a track has played half its length or 4 minutes: `music_plays`
  in the users database (account, client path, count, last played). Recently Played is the albums and
  playlists of the newest plays: `GET /api/music/recent`.
- ReplayGain: sent with each track; the players apply track or album gain (a Settings choice per device,
  off by default). (Open question below.)

### Playlists (users database)

- `playlists` (account, name, created, updated) and `playlist_tracks` (playlist, position, client path).
  `GET|POST|PUT|DELETE /api/music/playlists`, `PUT` taking a new order, additions and removals.
- A playlist only holds tracks the account can still open; a track gone from the library shows as missing
  until the cleanup removes it.
- Keyed by client path, so they join `MoveClientPaths`, `MoveFile` and `DeleteUser`.

### Lyrics

`GET /api/music/lyrics?path=`: the `.lrc` beside the track, else the tags', else LRCLIB (by artist, title,
album and length), cached in `music_lyrics`; timed lines as `lines: [{at, text}]`, else `plain` text; none
remembered for 30 days. See "Phase 8 as built".

### CD images

Audio CD images (Red Book audio on a CD-R, Orange Book; the user's are loaded with cdemu) are albums whose
tracks come out of the image. What the user's are (`/smb/basestar/Audio/CDs`, 81 discs, looked at
2026-12-09: only the sheets and a minute's statistics, nothing played):
- **Formats:** 70 cdrdao `.toc` + `.bin`, 11 `.cue` + `.bin`. One `.bin` per sheet, every track audio
  (`CD_DA`, `TRACK AUDIO`, cue `FILE … BINARY`, `INDEX 00`/`01`), no data tracks, no CD-TEXT. The `.bin` is
  raw 2352-byte sectors with nothing else: its size is the sectors the sheet lists, exactly.
- **toc keywords used:** `CD_DA`, `CATALOG` (the barcode, in 45), `TRACK AUDIO`, `ISRC` (every track),
  `[NO] COPY`, `[NO] PRE_EMPHASIS` (26 tracks have it), `TWO_CHANNEL_AUDIO`, `FILE "x.bin" <start>
  <length>`, `START <pregap>`. Times are `mm:ss:ff` (75 frames a second) or `0`. A track's INDEX 01 is its
  FILE start plus its START.
- **Byte order:** the user's `.toc` images are big-endian and the `.cue` ones little-endian (first thought to
  differ per image: Dan Fogelberg's `.cue` was wrongly read as big-endian, phase 4a found). The sheets don't say
  it reliably, so it's detected from the audio: read a few seconds at a
  few places both ways and keep the order whose samples run smoothly (the wrong one is noise at about
  -4.8 dBFS RMS against -15 to -25 for music), stored with the disc. cdrdao's own `SWAP` keyword isn't used.
- **Pre-emphasis:** tracks marked `PRE_EMPHASIS` play through ffmpeg's `aemphasis=mode=reproduction:type=cd`
  (de-emphasis); without it they sound too bright.
- **Other formats** (Alcohol's mds/mdf, Nero's nrg, CloneCD's ccd/img/sub, mixed-mode discs, CD-TEXT) only
  if they turn up.

How it works:
- **Reading:** a pure-Go reader for `.toc` and `.cue` (like `media/dvd.go` for DVDs) gives each track's
  sector range, pregap, ISRC, pre-emphasis, and the disc's barcode. A track's audio is its sectors from
  INDEX 01 to the next track's INDEX 00 (pregaps belong to the track after them, which players skip),
  handed to ffmpeg as `-f s16be|s16le -ar 44100 -ac 2` and sent as FLAC (or the stream's transcode),
  with no copy on disk. The scanner lists the image as an album (`media.IsCDImage`: a `.toc` or `.cue`
  whose tracks are all audio; the `.bin` beside it is never listed alone).
- **Matching:** the TOC gives the MusicBrainz disc ID (SHA-1 of the first and last track numbers, the
  lead-out and each track's INDEX 01 plus 150, as libdiscid): tried on Air Supply's Greatest Hits, whose
  `/discid/W5JiTKBosm33kIr9M.sVO5VjvR4-` gave the 1988 US and 1991 Mexican releases of the same disc. The
  barcode (`CATALOG`, `/release?query=barcode:`) chooses between them, then ISRCs (`/isrc/<code>`), else
  the US or earliest release (the open question below). Fingerprints only for discs MusicBrainz doesn't know.
- **Client paths:** a track is `<image's client path>/<track number>`, as a disc's title is today, so
  playlists, play counts and downloads keep working.
- Gapless across tracks comes free: the tracks are consecutive sectors of one image.

### Downloads

No server job: a track is fetched through the stream endpoint, as its original or converted as it's sent
(`audiocodec=flac`, or `audiocodec=aac&bitrate=256k|128k`, the transcode cache's), so a download takes no
more of the server than playing it. A download of an album, artist or playlist is a group of track
downloads; the phones keep the group's cover and each track's lyrics with them. See "Phase 7 as built".

### The Guide's music channels

A typed channel type, Music, whose libraries are music libraries: a channel per genre with a day of music
(the rest on one Music channel), whose programs are whole albums and half-hour mixes of the loose tracks,
with other tracks between them. The grid shows the album and its artist; the screen shows the track's cover,
the artist, album and track, how far it's played, what's next and the time. Planned with the Guide's typed
channels. See "Phase 9 as built".

## Clients

All four share one design: a **mini player** (cover, title, artist, play/pause, next; a progress line)
docked at the bottom of every screen while music plays, opening the **now-playing screen** (large
cover, seek bar, previous / play / next, shuffle, repeat off/all/one, the queue, lyrics, Add to playlist,
Go to album / artist). The **queue** can be reordered, cleared after the current track, and saved as a
playlist; Play next and Add to queue are on every track's menu. Starting a video stops the music.

- **Web** (`js/music.js`): the views as library screens (`?view=albums|artists|genres|songs|playlists`),
  album and artist pages, the mini player in the page's footer, the now-playing screen as a panel.
  Gapless with two `<audio>` elements, the next one started at the first's end (`ended` is late by up to
  250 ms: schedule on `timeupdate` near the end), or Web Audio when that isn't tight enough (tested on
  live albums). `navigator.mediaSession` gives the browser's and the OS's media keys and lock screen.
- **Android, shared:** a `MusicService` (Media3 `MediaSessionService`, an ExoPlayer with the queue as its
  playlist: gapless natively, shuffle and repeat its own) used by the phone and the TV; the notification,
  lock screen, Bluetooth and headphone buttons come with the session. Its `MediaLibraryService` browse tree
  is the start of Android Auto, which can come later (audio only).
- **Phone:** the views as the Library view's tabs, long-press menus as elsewhere, downloads in Settings ›
  Downloads beside the videos.
- **TV:** the views in the library's row of view buttons, D-pad grids; the mini player as a row above the
  content, focusable; hold OK on a track or album for its menu (Play next, Add to queue, Add to playlist,
  Fix).
- **iPhone:** `MusicPlayer` (`AVQueuePlayer`: gapless for originals), `MPNowPlayingInfoCenter` and
  `MPRemoteCommandCenter` for the lock screen and Control Center, the audio background mode (no paid
  entitlement needed), downloads as the video ones.

## Phases

Each phase ends working on every client it touches, with its tests, CLAUDE.md notes and a commit.

1. **Foundation (server):** library type, audio formats, tag scanning, albums by folder and tags, art
   from folders and tags, the browse API, audio streams and transcodes, play counts. Sample music for the
   e2e server (below). *Built on the `music` branch (2026-12-09); see "Phase 1 as built".*
2. **Web player and views:** every view, album and artist pages, the mini player and now-playing screen,
   the queue, shuffle, repeat, gapless, Recently Added albums and Recently Played. *Built (2026-12-10);
   see "Phase 2 as built".*
3. **Matching:** MusicBrainz, the Cover Art Archive, AcoustID fingerprints, the job, the Fix dialog on the
   web. *Built (2026-12-10); see "Phase 3 as built".*
4. **Playlists:** API and web. *Built (2026-12-10); see "Phase 4 as built".*
4a. **CD images:** the TOC readers, tracks streamed from the image, disc ID matching (after phase 3).
   *Built (2026-12-11); see "Phase 4a as built".*
5. **Android:** `MusicService`, the phone and TV screens, Fix and playlists there. *Built (2026-12-11); see
   "Phase 5 as built".*
6. **iPhone:** the same. *Built (2026-12-11); see "Phase 6 as built".*
7. **Downloads:** phone and iPhone. *Built (2026-12-11); see "Phase 7 as built".*
8. **Lyrics:** server and every client. *Built (2026-12-11); see "Phase 8 as built".*
9. **The Guide's music channels.** *Built (2026-12-11); see "Phase 9 as built".*

## Phase 1 as built

Where it differs from the plan above:
- **No `music_albums` table.** Albums, artists and genres are grouped in memory per library
  (`media/musicindex.go`, `MusicIndexes.For`) from `music_tracks` and the scanner's image files, and
  built again when either changes (`database.MusicVersion`, bumped on every save and delete) or the
  library's folders do. IDs are hashes of what they group by (the album folder's client path and the
  album's name; the artist's name; the genre's), so they survive rebuilds and restarts.
- **Grouping from real rips** (tried on `/smb/basestar/Audio/Archived/Albums (Full)`: 810 tracks,
  63 albums):
  - A folder's tracks with the same album name are an album; a disc folder (`CD1`, `Disc 2`) joins
    its parent.
  - An album named with its disc ("1962-1966 (Disc 2)", "(CD1)", "- Disc B") in a folder named the
    same way joins its siblings (`discOf`), the disc taken from the name when untagged.
  - The album artist is the tag, else the tracks' one artist, else Various Artists. With no artist at
    all it's the album folder's parent ("Artist/Album" rips), unless that's the library's own folder.
  - Untagged files take their title, track number, artist and album from the file name
    (`fillFromName`: "Artist - Album - 09 - Title", "Artist-05-Title", "04 - Title") and the folder.
  - Windows Media's `WM/` tags are read. All-lowercase genres are capitalized.
- **Covers** are made on request (`GET /api/music/cover?lib=&id=&size=300|600|1200`, `media.MusicCover`)
  into `artwork/music/<id[:2]>/<id>-<version>-<size>.jpg` from `cover`, `folder`, `front`, `album`,
  `albumart`, `thumbnail` images (any case and image type; WMP's `AlbumArt_{…}_Large` last), else a
  track's embedded picture. The album's `cover` URL carries the version. An audio file's thumbnail
  (folder view) is its embedded picture.
- **Streams:** an audio file's original is served as it is, typed by extension (the stream handler now
  always types by extension). `audiocodec=flac` gives FLAC; `audiocodec=aac`, `transcode=1` or `bitrate=`
  AAC (64k to 320k, 256k by default, stereo) in fragmented MP4 with a fragment a second: a fragment per
  packet, as video's, came out undecodable from WMA sources. Both go through the transcode cache.
- **API:** as planned, plus `more_by_artist` on the album page, `appears_on` on the artist page,
  `sort=plays` for songs, `scope=album` for shuffle and `GET /api/music/recent`. Each track carries its
  `format`, `plays`, `last_played` and ReplayGain.
- **Not yet:** the e2e sample music.

## Phase 2 as built

- **Views** (`js/music.js`, `showMusic(lib, view, id)`): `?view=musicalbums|musicartists|musicgenres|musicsongs`
  and `musicalbum|musicartist|musicgenre&id=`, switched by the library's view buttons (Albums, Artists, Genres,
  Songs, Folders; `createViewToggle`). Albums has Recently Played (`/api/music/recent`) and Recently Added
  rows, Shuffle all, a sort (kept per browser, `musicSort:<view>`) and A–Z; Songs loads 500 at a time. A
  track's ⋮ has Play next, Add to queue and Go to album. Folder view plays an audio file with its folder's
  after it (`playFolderAudio`). No separate now-playing screen yet: the bar has the controls, the queue is a
  panel over the page.
- **Player:** a bar along the page's bottom (`#music-bar`: cover and titles opening the album, shuffle,
  previous, play, next, repeat off/all/one, the seek bar, the queue, volume, close) and `#music-queue`
  (jump, remove, clear what's next). Two `<audio>` elements: the next track loads in the other during the
  last 20 s and starts by a timer set in the last second (`player.handoff`), not on `ended`, which comes up
  to 250 ms late; measured in Chromium on MP3s, it starts about 40 ms before `ended` fires. Web Audio, for
  a sample-exact join, only if that's heard on live albums. Originals play where `canPlayType` takes the
  track's `codec`; otherwise, or after an error, AAC at 256k. Settings › My Account › Playback has Music
  stream quality (original, 320k, 256k, 128k; `localStorage.musicQuality`). A transcode's seek past what
  has arrived restarts it with `start=`. A play counts (`POST /api/music/played`) at half the track or 4
  minutes. `navigator.mediaSession` gives the media keys and the system's controls. The video player and
  the Guide pause it.
- **Home screen:** `/api/library/new?by=library` gives a music library's entry `library_type` and `albums`
  (its 10 newest, `newAlbums`) instead of `items`; the web draws them as album cards.
- **Tags:** placeholder values ("artist", "Unknown Album", "Track 01": `placeholderTag`) count as missing,
  in the scan and in the index for tracks stored before. `fillFromName` reads "Album-05-Artist-Title"
  (a compilation's, the album's name before the number) and takes the artist off a title tag that repeats
  it.

## Phase 3 as built

- **Fingerprints** (`media/fingerprint.go`, `metadata/acoustid.go`, `metadata/musicfingerprint.go`): for an
  album its tags don't find (or with no album tag), each track's fingerprint (ffmpeg's chromaprint muxer, the
  first 120 s, at low priority after the disk check) goes to AcoustID; results 0.5 or surer count. Each release
  gets a vote per track it holds, at AcoustID's certainty, plus 0.5 for the album's track count; the 3 likeliest
  are read from MusicBrainz and scored by `FingerprintScore` (60% the share of the album's tracks found on it, 40%
  the share of its tracks that are the album's, so a folder of one song doesn't match a compilation; 0.8 at least
  when every track is on the release its tags' album name matches; otherwise tags count for nothing), 0.75 or more
  taken (source `fingerprint`). Matches made before that score (it was 80% the tracks found, 20% the same count)
  are scored again by each run and dropped below 0.75 (`dropWeakMatch`). MusicBrainz's refusals (503 when it's
  busy) are tried again after 2 to 8 s (`mbRetryDelays`, or its Retry-After): doubling to 32 s cost a minute each.
  At one MusicBrainz request a second, the job spends few: a search's results are read in full likeliest first
  and no more once one matches; fingerprint candidates are scored from AcoustID's reply first (its releases'
  track counts and titles, `media.FingerprintShare`), and only those that can match are read (`fingerprintMatch`:
  none for most albums fingerprints don't match); a release stored in the last week is used as it is
  (`release`); covers download in the background (`saveCovers`). About 14 s an album before, mostly requests.
  A search result whose title, artist and track count can't reach the match score is not read (`media.ScoreBound`).
  MusicBrainz refused about a third of the requests at one every 1.1 s, each refusal costing a 2 to 8 s wait, with
  nothing else on the network asking it, and a fifth with requests 2 s apart for a minute after a refusal. So requests
  are 1.5 s apart (`mbGap`), and 3 s apart for a minute after a refusal (`mbSlowGap`). The job
  logs its MusicBrainz and AcoustID requests, refusals and answer times every 25 albums (`RequestStats`). Fingerprints and the
  recordings found are kept in `music_tracks` (`fingerprint`, `recordings`, `fingerprint_at`; a changed file's
  save clears them), and `PairTracks` pairs by recording first (the tags' MusicBrainz track ID or AcoustID's)
  when that pairs half the tracks or more. The Fix dialog's Match by fingerprint
  (`GET /api/music/match/fingerprint?lib=&id=`, shown when there's an application key). A refused key stops
  fingerprinting for the run and the job's result says so. Untried against AcoustID: no application key yet.
- **Storage** (`database/musicmatch.go`, media DB): `music_matches` by the album folder's client path and
  its tags' album name folded (`MusicAlbum.MatchKey`; in `MoveClientPaths`), with the state (`matched`,
  `none`, `tags`), `by_hand`, how it was found (`ids`, `tags`, `fix`), the score and a chosen cover; and
  `music_releases` (each release's JSON as MusicBrainz gave it, `models.MBRelease`). No `music_artists`:
  artists are the releases' credits. Unused releases are removed after each run.
- **The index shows the match** (`media/musicmatch.go`, `applyMatch`): a matched album takes the release's
  title, artist credit, year (the release group's first release), genres (up to 3, most voted), and each
  paired track's title, artist, disc and number (`PairTracks`: by disc and track number when the lengths
  agree, else in order when the counts are equal, else by title). `tags` keeps the files' names. Either
  takes the release's Cover Art Archive picture where it was saved (`artwork/music/caa/<release>[-<image>].jpg`).
  Album IDs don't change: they come from the tags' grouping.
- **The job** ("Music matching", `metadata/musicmatch.go`): 2 minutes after start, after scans and every 6
  hours. The release ID in the tags, else a search by the album's and the artist's words (not phrases: tags
  differ, "Depeche Mode 101" is "101" there, and an album name led by the artist's loses it; the album alone
  when that finds nothing), the 3 likeliest read in full and scored (`ScoreRelease`: track titles 30%, lengths within 3 s
  25%, track count 20%, album title 15%, artist 10%; `Similarity` folds case, accents, punctuation, "&" and a
  leading "The", and bracketed notes count nearly the same). 0.75 or more is taken. Not found: looked at
  again after 30 days; releases refreshed after 90. MusicBrainz (`metadata/musicbrainz.go`, one client for
  the server) gets a request every 1.5 s and, when it answers 503, 502 or 504 (it does for minutes when busy), five
  retries 2 to 8 s apart.
- **Fix** (admins; `handlers/musicmatch.go`, web `openMusicFix` from the album page's Fix match):
  `GET /api/music/match?lib=&id=` (the match with its release, the files' own tags paired with the release's
  titles, and what to search for), `/match/search?album=&artist=` (scored candidates first),
  `/match/group?group=` (the release group's editions), `/match/covers?release=` (the Cover Art Archive's
  pictures), and `POST /api/music/match {lib, id, action: release|cover|tags|none|reset, release, cover}`.
  The web's policy allows images from `coverartarchive.org` and `archive.org` for its pictures.

## Phase 4 as built

- **Storage** (`database/playlists.go`, users DB): `playlists` (id, account, name, description, created,
  updated) and `playlist_tracks` (playlist, position, client path). A playlist is its account's alone and holds
  tracks of any music library. Its tracks follow their client paths (`MoveClientPaths`, `MoveFile`) and go with
  the account (`DeleteUser`). Nothing removes a track gone from its library: it stays, listed as missing, until
  the owner removes it.
- **API** (`handlers/playlists.go`): `GET /api/music/playlists` (the latest changed first, each with its track
  count, length and its first four albums' covers), `GET /api/music/playlist?id=` (its tracks as the other
  views' track JSON plus `library_id`; one the account can't open now, or gone, is `missing` with only its
  name from the path), `POST /api/music/playlists {name, description, paths}`, `PUT {id, name?, description?,
  order?, add?, at?}` (`order`: the tracks to keep by their positions now, in their new order; `add`: tracks
  inserted at `at`, else at the end; added tracks must be a music library's audio the account can open), and
  `DELETE ?id=`.
- **Web** (`music.js`): the Playlists view after Songs (a collage card per playlist, New playlist), a
  playlist's page (Play, Shuffle, Add to queue, Rename, Delete; rows dragged to reorder; the ⋮'s Move up, Move
  down and Remove from playlist; missing tracks dimmed and skipped), Add to playlist on album pages and in
  every track's ⋮ (`openAddToPlaylist`: the account's playlists or a new one).

## Phase 4a as built

- **Reading** (`internal/cdimage`): `Load` reads a `.toc` (cdrdao: `FILE "x.bin" <start> [<length>]` and
  `START` per track, `CATALOG`, `ISRC`, `[NO] PRE_EMPHASIS`, CD-TEXT blocks skipped) or a `.cue` (one `FILE …
  BINARY` or `MOTOROLA`, `TRACK nn AUDIO`, `INDEX 00`/`01`, `ISRC`, `FLAGS PRE`, `CATALOG`, `TITLE`, `PERFORMER`)
  and checks the `.bin` is whole sectors. Anything else (data tracks, a WAVE or FLAC sheet, `PREGAP`, `SILENCE`,
  several files) isn't an audio CD, and the sheet isn't listed. All 81 of the user's sheets read.
  `DiscID` is MusicBrainz's (Air Supply's gives `W5JiTKBosm33kIr9M.sVO5VjvR4-`, as the plan found).
  `BigEndian` reads a second at 5 places both ways and keeps the smoother: by the samples' change from one to
  the next against their size, remembered per `.bin` size and time. The cue images all read little-endian and the
  toc images big-endian; volumedetect agreed on Dan Fogelberg (-17.8 dB little-endian, the noise -4.8 dB the
  other way: the plan's "big-endian" was wrong) and Animaniacs.
- **Paths:** a track is `<sheet>/<n>` (`cdimage.TrackPath`, `SplitTrack`), on disk and as a client path.
  `config.MediaType` takes a track for audio, and a sheet for audio when `config.IsAudioCD` (remembered per
  sheet size and time). `config.DiskPath` takes a track as there when its sheet is (`onDisk`).
- **Scanning:** the sheet gets a `media_items` row (its length, format "CD"), and each track a `music_tracks`
  row (`media.CDTracks`, `ReplaceDiscTracks`), codec `cdda` ("CD · 16/44.1"), with the column `image` naming
  the sheet. Tracks join the sheet's row for their arrival (`MusicTracksUnder`), go with it (`DeleteMediaItem`,
  `ForgetMedia`) and move with it (`MoveDiskPaths`). `GetMediaItem` gives a track a record made from its sheet's
  and its row, so the stream, the Streams page and playback reports need nothing else. Names: the cue's
  TITLE and PERFORMER, else the sheet's name ("Artist - Album", "Artist - Album - Disc 2"), tracks "Track 1"…
  (`CleanTags` leaves them: "Track 1" is otherwise a placeholder). The index joins disc images as it joins disc
  folders (the sheet's name without its extension).
- **Streaming** (`media/musicstream.go`): the track's bytes of the `.bin` as ffmpeg's raw input
  (`-f s16be|s16le -ar 44100 -ac 2 -skip_initial_bytes <offset> -t <length>`, checked byte for byte against the
  image), `start=` added to the offset, de-emphasis (`aemphasis=mode=reproduction:type=cd`) for pre-emphasised
  tracks (The Wall's), sent as FLAC unless AAC is asked for. `CheckReadable` reads the `.bin`. Fingerprints read the
  same way. The web asks for `audiocodec=flac` (codec `cdda`) and seeks by restarting at `start=`.
- **Folder view:** a sheet is listed as a folder (its album's cover inside the icon), which opens to its tracks
  ("01 Title", the index's names, so MusicBrainz's once matched).
- **Matching** (`metadata/musicdisc.go`): before the tags, an album of CD images is looked up by its first
  disc's ID (`/discid/<id>?inc=recordings artist-credits labels release-groups isrcs&cdstubs=no`; the media's
  disc IDs come with it, and `discids` is refused there). `ChooseDiscRelease` ranks the releases: those with
  more of the album's disc IDs, then the disc's barcode (`CATALOG`, leading zeros aside), then the most ISRCs in
  common, then a US release, then the earliest dated. Source `disc ID`, score 1. Discs MusicBrainz doesn't know
  go on to the tags (the sheet's name) and fingerprints. Tracks pair by number (`PairTracks`).
- **Tried on the user's 81 images** (2026-12-11, test server): 74 albums (the "Disc 1"/"Disc 2" pairs joined); 66
  matched by disc ID and 4 by fingerprint (Drop Nineteens, Nightlife, the Starlite Orchestra, Whiskey in the Jar),
  3 not found (Believe in Your Faith Part 1, Drew's Famous Christmas Party Music, Savannah's Cryin'), and Believe in
  Your Faith Part 2 left for the next run after MusicBrainz answered 503. Played and seeked in the web.
- **Not done:** a single disc image of a several-disc release with no disc in its name pairs with the first
  medium. CD-TEXT, mixed-mode discs and the other image formats aren't read (none seen).

## Phase 5 as built

- **Playing** (`music/MusicService.kt`, `music/MusicPlayer.kt`): `MusicService` is a Media3 `MediaSessionService`
  with one ExoPlayer (music audio attributes and focus, pause on unplugging headphones, a network wake lock), its
  data through the app's OkHttp client (signed in, the server's certificate trusted as elsewhere) and covers
  through a cached `DataSourceBitmapLoader`; the notification, lock screen and Bluetooth buttons come with the
  session. It stops when the app's task is swiped away with nothing playing. `MusicPlayer` is the app's side: a
  `MediaController` and Compose state (the queue, the index, playing, position, shuffle, repeat), the queue as
  ExoPlayer's playlist. A track plays as it is where the device decodes it (`playsAsIs`: MP3, AAC, FLAC, Opus,
  Vorbis and PCM always; ALAC, AC-3 and E-AC-3 when `MediaCodecList` has a decoder), else lossless ones (`cdda`
  among them) as FLAC and the rest as AAC 256k; a seek in a converted track replaces its item with one from
  `start=`. Shuffle reorders the playlist around the track playing and keeps the order to go back to; repeat is
  ExoPlayer's. A play is reported (`POST /api/music/played`) after half the track or 4 minutes. A track that fails
  shows its error and goes on to the next. Starting a video or the Guide pauses the music.
- **Browsing** (`music/MusicBrowser.kt`): a music library's Library view is a `MusicBrowser` (`MediaViewModel.music`):
  the tab (kept per library), the sorts, each view's list, a stack of pages (album, artist, genre, playlist; Back
  pops them) and the playlist and Fix actions. `goToMusic(lib) { … }` opens the library's view from anywhere (now
  playing's Album and Artist). In folder view a tapped audio file plays its folder's audio files (`playAudioFile`;
  a CD image's tracks as FLAC).
- **Phone** (`PhoneMusic.kt`, `PhoneMusicPlayer.kt`, `PhoneMusicDialogs.kt`): the views as tabs, album and artist
  tiles in grids, the songs list with its sort, playlists; long press on an album or track for its menu (Play,
  Shuffle, Play next, Add to queue, Add to playlist, Go to artist or album, Fix match for admins); the mini
  player as the screen's bottom bar; now playing as a full-screen dialog (the cover or the queue, a seek slider,
  shuffle, repeat, Add to playlist, Album, Artist); the queue's menu (Move up and down, Play next, Remove), Clear
  and Save as playlist; the Fix sheet as the web's dialog.
- **TV** (`TvMusic.kt`, `TvMusicPlayer.kt`, `TvMusicFix.kt`): the views as a row of buttons over a six-column
  grid (albums, artists, genres, playlists as tiles; songs as rows), each view's Shuffle and sort; pages with
  their cover, details and buttons; hold OK on an album or a track for its menu (a playlist's tracks also Move up,
  Move down, Remove). The mini player is a row between the header and the content while there's music (Down
  from the header reaches it, Down again the content). Now playing is full screen: the cover or the queue
  (OK plays a track, hold OK moves or removes it), the seek bar (Left and Right: 10 s), the controls, and Add to
  playlist, Album, Artist, Stop. Fix is a dialog of rows: the album and artist to search for, the searches,
  results (OK matches, Right shows other editions) and covers.
- **Server fixes found on the way:** config.yml's `supportedAudioFormats: []` (written by the config saver) turned
  every audio file off, so a WMA took the video transcode path: the setting is left out when empty
  (`omitempty`) and an empty list means the defaults. The Cover Art Archive sends some releases' picture IDs as
  numbers (`CAAImageID` takes both). MusicBrainz can take more than OkHttp's 30 s: the apps' match calls carry
  `X-Timeout-Seconds: 180`, which `ApiClient`'s interceptor turns into that call's read timeout.
- **Tried** on the emulators against the test server: albums, album pages, playing (WMA converted, seeking in it),
  CD image tracks from folder view, the queue, shuffle and back, Save as playlist, playlists' pages, Add to
  playlist, Fix's search, match and covers, the notification. Not tried: Bluetooth and the lock screen on a
  real phone, a video stopping the music on the TV.
- **Not done:** Android Auto (`MediaLibraryService`'s browse tree); offline music (phase 7).

## Phase 6 as built

- **Playing** (`Session/MusicPlayer.swift`): `MusicPlayer.shared`, one `AVQueuePlayer` holding the track playing and
  the one after it (made again whenever the queue, shuffle or repeat changes), so the next starts without a gap. The
  queue, shuffle (the queue reordered around the track playing, the order kept to go back to), repeat (off, all, one)
  and play reports (half the track or 4 minutes) work as Android's. The lock screen and Control Center show the track
  and its cover (`MPNowPlayingInfoCenter`) and work it (`MPRemoteCommandCenter`: play, pause, next, previous, seek);
  the app's audio background mode keeps it playing, and a call's end resumes it. Originals stream through
  `OriginalLoader` (the server's certificate trusted as for videos) where AVPlayer decodes them (`playsAsIs`: MP3, AAC,
  ALAC, FLAC, AC-3, E-AC-3, PCM); the rest are converted, lossless ones (`cdda` among them) to FLAC and the others to
  AAC 256k. AVPlayer can't stream a transcode, whose length isn't known while it's made, so a converted track is
  fetched whole into `Caches/music` first (`MusicCache`: named by a hash of the server, path and conversion, kept under
  1 GB, the next track fetched while this one plays) and then seeks as a file. A conversion that fails partway has its
  connection cut by the server (`runTranscodeAs`, audio only), so a short file is never kept as whole. An original that
  fails is tried once converted (`fallback`: by codec, else the name's extension; Android's `onPlayerError` too, for a
  folder's file whose codec isn't known). A call, Siri or unplugged headphones pause it as paused, and the end of a call
  resumes it only if it was playing. Starting a video or the Guide pauses the music, and a title page's theme music
  doesn't start over music playing (on Android too). Adding to the queue from another account starts a new queue, and
  each listen of a track (Repeat one included) counts as a play.
- **Browsing** (`Session/MusicBrowser.swift`): `MusicBrowser` as Android's (tabs kept per library, sorts, the page
  stack, playlist changes), `AppModel.music` while a music library is in Library view; `goToMusic` for now playing's
  Album and Artist; Back (the edge swipe) pops pages. `MusicFix` is the Fix sheet's model (MusicBrainz calls wait up to
  180 s, `ServerClient.call`'s and `data`'s `timeout`). In folder view a tapped audio file plays its folder's audio files
  (`playAudioFile`).
- **Screens** (`Views/MusicViews.swift`, `MusicPlayerViews.swift`, `MusicFixSheet.swift`): the views as tabs, album,
  artist, genre and playlist pages, each album's and track's menu (a long press or its ⋮); the mini player under every
  screen (`MiniPlayer` in `RootView`); now playing as a full-screen cover (cover or queue, seek slider, shuffle, repeat,
  Add to playlist, Album, Artist), the queue's menu (Move up and down, Play next, Remove; a swipe removes), Clear and
  Save as playlist; the Fix sheet. Cover Art Archive pictures (Fix's results and covers) load without the server's
  sign-in (`WebImage`), so the token never goes to a third party.
- **Tried:** compiled and unit-tested (`MusicTests`: the JSON, the conversion choice, cache names, the text) through
  `mac-ios`. Not yet run on a simulator or phone.

## Phase 7 as built

- **What's downloaded:** an album, an artist (every album's songs) or a playlist, from its page's download button
  (Android beside Add to playlist, Shuffle and ⋮; the iPhone's the same) or an album's menu, in one of three
  qualities: Original (the files as they are; a song the phone can't play is converted, lossless ones to FLAC and the
  rest to AAC 256k, the player's own choice: Android `MusicPlayer.queryFor`, iPhone `MusicPlayer.conversion`), High
  (AAC 256 kb/s) or Low (128 kb/s). The last choice is the next one's default. A group is a list of tracks by path
  (`MusicDownloadGroup`), each track a download of its own per server and account (`MusicDownload`), fetched once
  however many groups hold it and deleted when none does. Downloading a group again takes its current songs (a
  playlist's changes), keeps those already there and tries failed ones again. Each account sees only its own.
- **Storage:** Android `files/music/` and the iPhone's `Documents/Music/`, each with `index.json` (the tracks, the
  groups and plays made offline) and `covers/` (each group's cover at 600 px). A file is named by its download's ID and
  the conversion's extension (`.flac`; AAC `.m4a` on Android, `.mp4` on the iPhone, as `MusicCache`; else the
  original's). R8 keep rules cover the Gson-stored classes.
- **Fetching:** Android's `MusicDownloadWorker` (WorkManager, unique work "music-downloads", a foreground
  notification, Wi-Fi only per Settings › Downloads, the account's own token, `.part` files renamed when whole; a
  network error retries the work, anything else fails the track). The iPhone's `MusicDownloads` hands each queued track
  to a background `URLSession` of its own (`com.vargon.WeirdStreamer.music`, one connection to the server at a time,
  cellular per the same setting), so downloads carry on while the app is away; tracks it lost track of are queued
  again at launch. Tracks wait until their account's server is opened (its sign-in fetches them).
- **Playing:** the player plays a downloaded track from its file (Android `MusicPlayer.Entry.local` through
  `DefaultDataSource`, which opens `file://`; iPhone `Entry.local`) with its group's saved cover, wherever it's started:
  the library, a download list or the offline screen. A downloaded file that won't play is fetched from the server
  instead (iPhone). A play report that can't reach the server is kept (`MusicPendingPlay`) and sent when it can:
  Android's worker, the iPhone when the server is opened or the app returns.
- **Screens:** downloaded songs have a mark before their length. Settings › Downloads lists the account's downloaded
  music under the videos (Music: cover, name, songs and size; a tap plays it; Remove, Try again), and its storage line
  counts videos and songs. Android's offline screen (the server unreachable) shows a "Downloaded music" row beside the
  downloaded videos; the iPhone's error screen offers Downloads when there's music downloaded too.
- **Tried:** on the Android phone emulator against the music test server: a WMA album downloaded as AAC (9 songs and
  the cover), played in airplane mode from its files on the offline screen, its play queued and sent once back online,
  and removed from Settings › Downloads (files and cover gone). The iPhone's compiled and unit-tested (`MusicTests`:
  the index's round trip, file names, the state's text) through `mac-ios`; not yet run on a simulator or phone.
- **Not done:** downloads on the TV (it has no offline use); an artist's download doesn't follow albums added later
  until it's downloaded again.

## Phase 8 as built

- **Server** (`media/lyrics.go`, `metadata/lrclib.go`, `MusicLyrics` in `handlers/music.go`): `GET /api/music/lyrics?path=`
  gives `{lines: [{at, text}]}` timed, else `{plain}`, `{instrumental: true}`, or `{}` for none, with `source` (file,
  tags or lrclib); 503 when LRCLIB can't be reached. In order: the `.lrc` beside the track (its name with `.lrc`, any
  case; UTF-8, UTF-16 with a byte order mark, else Latin-1), the tags when the scan found lyrics in them (`has_lyrics`;
  ffprobe reads `LYRICS`, `UNSYNCEDLYRICS`, ID3's `USLT`, which may hold timed LRC), else LRCLIB. `ParseLRC` reads
  `[mm:ss.xx]` stamps (several on a line repeat it), `[offset:±ms]`, drops the ID tags and enhanced LRC's word stamps,
  keeps a bracket in the words ("[Chorus]") and takes text without stamps for plain lyrics.
- **LRCLIB** (`LRCLib`): by the names the library shows (MusicBrainz's where matched) and the length: `/api/get` with
  the album, else `/api/search` by artist and title, the result within 3 s of the length, timed lyrics first. Two
  requests at a time, the same track asked twice at once waits for one answer, and a client that gives up still leaves
  the answer stored. Kept in the media database's `music_lyrics` by those names and the whole seconds (no path): found
  ones for good, none for 30 days, failures not at all.
- **Clients:** the lyrics replace the cover: the web's Lyrics panel in the queue's place (a button on the bar; its
  heading stays while it scrolls), the phone's and iPhone's now-playing Lyrics button (the track's names above the seek
  bar), the TV's Lyrics button beside Queue. Timed lines follow the song (the line sung in the accent color a third of
  the way down, those sung dimmed); a tap or click on a line jumps there (not on the TV); a scroll by hand holds the
  following for 4 seconds. Plain lyrics scroll by hand. LRCLIB's say so at the end. Android `MusicLyricsView`, iPhone
  `MusicLyricsView`, web `renderLyrics` / `followLyrics`; each keeps the last tracks' lyrics.
- **Downloads:** each downloaded track's lyrics are saved beside it (`lyrics/<id>.json`, `{}` for none; Android's
  worker, the iPhone's `MusicDownloads.fetchLyrics` after each track and at each run) and shown offline; a track whose
  lyrics the server couldn't give is asked again at the next run.
- **Tried:** the web against the music test server: a CD image's track got LRCLIB's timed lyrics, a click jumped and the
  sung line followed. The phone emulator: timed lyrics followed the song and a tap jumped. The TV's view, Android's saved
  lyrics and the iPhone (compiled and unit-tested through `mac-ios`) aren't tried yet.

## Phase 9 as built

- **The type** (`config.TypedChannelTypes`' `music`, `guide.TypedMusic`): a typed channel definition (Settings › Guide, every
  client: the types come from the server) whose libraries are music libraries; others in it are ignored. Its libraries
  are in no other channel, and only groups that can open every one of them see it, as with every typed channel.
- **Programs** (`guide/musicchannels.go`, pure; `Service.musicContent` reads the music index, shared with the handlers:
  `SetMusic`): an album of 3 tracks or more lasting 15 minutes or more is a program (`KindAlbum`, key `album:<id>`,
  `Title.Album`): aired whole, its tracks in order (the first the program slot, the rest its filler slots, `planner.album`),
  in whole quarter hours. Smaller albums' tracks are their genre's mix (`KindMix`, "Rock Mix", a block title of half an
  hour, which the planner fills with the tracks aired longest ago), once they hold an hour; less only fills. The time
  after a program is filled with the channel's own tracks (`MusicClips`: near the album's year first, none again within
  2 hours), then a bumper. Picked by share (`pickShare`, any title at any time), so every album comes round in turn.
  No voice-overs (the program info's `block`). An album's genre is its first.
- **Channels** (`MusicChannels`): up to the definition's max, one per genre with a day of music, largest first, and a
  Music channel for the rest (genres without a day, albums without a genre); the smallest genres join it when there's no
  room. Genres spelled alike but for case and punctuation ("Hip-Hop", "hip hop") are one, named as the first seen, and a
  genre named "Music" is the catch-all's (`musicGenres`). Kind `music` (`guide.ChannelMusic`), key
  `typed:<def>/music:<genre's slug>` (the Music channel's `music:*`), a mix's `mix:<library>:<genre's slug>`, so no two
  share one; named after the genre (the Music channel "Music"; `TypedLineup` leaves their names), all with the Music logo (`channel-music`, genre "Music") and their number.
- **API:** the channel's `kind` is `music`; `/api/guide/now` adds `track` and `next_track` (as the music views list them:
  names, album, cover, codec, length); the program info is the album (`kind` album, `title`, `overview` its artist,
  `poster` its cover, `year`, `genres`, `tracks`) or the mix. Music channels aren't previewed on the Guide channel (its
  listings show them) and aren't marked watched (`POST /api/guide/watched` refuses).
- **Clients:** the music screen over the player (web `showTuneScreen` in `#guide-tune`, Android `MusicChannelScreen` in
  `GuideChannels.kt`, iPhone `MusicChannelScreen`): the cover over a blur of it, the logo, title, artist, album and
  year, a progress bar by the channel's clock, the next track, the time. The track plays as the music player plays it:
  the original seeked where the device plays it, else converted from the channel's place (web `musicTrackUrl`, Android
  `MusicPlayer.queryFor` with `start=`), the iPhone's conversions whole into `MusicCache` first, then seeked; a failed
  original is converted. The grid's second line and the details name the album's artist and its songs; a genre the
  channel is named for isn't said twice. The TV's full-screen menu has no buttons on it, like the channels of their own.
- **Tried:** the music test server's library (2 channels: Electronic and Music), on the web, the phone and the TV
  emulators: albums whole in the grid, the screen following the tracks, WMA converted from the channel's place.
  The iPhone compiled and unit-tested through `mac-ios` only.
- **Fixed on the way:** Android's shared HTTP client was made only with the first picture (`newImageLoader`), so a
  Guide opened before any picture crashed the app; it's made on first use now.

## Testing

- **Sample music for the e2e server** (`Server/e2e/sample/Music/`): albums made with ffmpeg (sine and noise
  tones, a few seconds a track) in each format, tagged with ffmpeg's `-metadata` (some with MusicBrainz IDs
  of real releases, some with plain tags, some with none), cover files and embedded covers, a multi-disc
  album, a compilation, a gapless pair (one tone across the track boundary, to hear a gap), and a `.lrc`.
  Kevin MacLeod's tracks already in `e2e/guide-music` (CC BY) give real music for fingerprint matching
  (they're on AcoustID and MusicBrainz).
- Unit tests for tag parsing, album grouping, release scoring, the fingerprint vote and the playlists'
  storage; the iPhone's JSON models in `WeirdStreamerTests`.

## Open questions

- **ReplayGain:** off, track or album gain by default? And should the server compute it (ffmpeg's
  `ebur128`) for files without it?
- **Classical music:** composer, work and movement (MusicBrainz has them). Show composers as artists?
- **Artist photos** (settled, 2026-12-11): an `artist.*` picture in the artist's folder (the album's, or its
  parent named as the artist), else fanart.tv's best-liked artist thumbnail (with the server owner's key,
  `metadata.fanartKey`, in Settings' Metadata on every client; config.example.yml ships it empty), else the image
  of the Wikidata entry MusicBrainz links the artist to, from Wikimedia Commons, shown with its credit line
  ("Photo: author, licence, Wikimedia Commons") on the artist page. The artist's MusicBrainz ID is the one most of
  their albums give: a matched release's one credited artist, else the tags' album artist (or track artist) ID.
  The Music matching job looks after matching (`metadata/artistphotos.go`): found photos are kept in
  `artwork/music/artist/<mbid>.jpg` and fetched again only if the file goes, artists with none are looked at
  again after 30 days (`music_artist_photos`, media DB). They're served sized as covers are
  (`/api/music/cover?lib=&artist=&size=`). On the test library fanart.tv had 34 of 40, Commons 2 more.
- **Which release to prefer** when nothing decides (several with the same tracks): the earliest, the one in
  the user's country, or the release group's first?
- **Music in other libraries:** a TV or movie library's soundtrack folders: leave as files (current plan).
