# The Guide: live pseudo-channels

What we're working toward: a cable or satellite style TV guide made from the libraries. Its channels play
the libraries' shows and movies on a schedule, and you can watch only what's on now. The programming
works the way 80s and 90s TV did, not the way modern TV does.

Status: on the `guide` branch, phase 1 (the server: channels, the planner, filler, the API), phase 2
(the web: `js/guide.js`), phases 3 and 4 (Android TV and phone) and phase 5 (the iPhone; compiled and
unit-tested, not yet tried on a simulator or phone) are built, and so are the Guide and Weather channels (the
iPhone's again only compiled and unit-tested), voice-overs, typed channels and the Guide tab (web, Android
and iPhone; the iPhone's compiled and unit-tested only). The Music channel needs its plan. Decisions are marked as settled; open questions are at the end.

## Decisions (settled)

- **Where it opens.** On the home screen, a folder-sized **Guide** tile after the TV Shows and Movies
  libraries, which come first; the other libraries start the next row (settled 2026-11-26). A library's own
  page (Library Only) has a Guide button above its folders. With no Guide, there's no tile or button.
- **Library setting "Show in Guide":** On (Home Screen and Library), Library Only, or Off, like Continue
  Watching and Recently Added. **Off by default.** Library Only puts a Guide button on that library's own
  page, showing only its channels.
- **Library setting "Use for Guide Filler"** (off by default): the library's short videos can fill the gaps
  between programs. The library stays a normal library and its videos show everywhere as usual. The Guide
  only borrows from it, picking what suits the time of day.
- **Channels have our own names and logos.** Never the real networks' names or logos. TMDB's network is
  used only to group similar shows.
- **Live only.** A channel plays what's on now, from the current second. There's no seeking and **no
  pause**: the player's pause control mutes instead. Leaving the Guide (or the full-screen channel) stops it.
- **Progress isn't recorded.** Watching a channel adds no resume point and nothing on Continue Watching.
  A setting, **Mark Guide shows watched** (off by default, each device's), marks a show watched when it plays
  to its end while its channel is on (settled 2026-11-26; the Mark watched button is gone).
- **Credits stay in.** Programs play whole. Filler goes after the credits.
- **Prime time is a server setting:** 7–10 pm or 8–11 pm, with the news hour after.
- **News, for now:** no news source. The news hour is a late-night block (reruns or a late movie). A real
  source (an antenna tuner such as an HDHomeRun, or a stream address an admin enters) can come later.
- **The 80s and 90s feel is about how programming works.** It's not about which titles air, and not a
  visual theme. See the next section.

## How programming works (the 80s and 90s way)

- **No binge blocks.** A channel doesn't run the same show for hours. A show airs once in a day part, at
  most twice (an episode in the afternoon and again at night counts as two). Back-to-back episodes of one
  show are the exception, not the rule.
- **Prime time airs weekly.** Each show in prime time has a night and a time slot, and its next episode
  airs once a week: *Thursday 8:30* is that show's time. Episodes air in order.
  - **A show keeps its slot for one season** (its season's episodes, one a week). Then another series takes
    the slot for one of its seasons, like a mid-season replacement. After that the first show returns
    with its next season. Shows sharing a slot take turns this way, season by season.
  - A channel without enough shows to fill a week of prime time falls back to the next point, then to a
    movie.
  - Optional later touch: summer reruns (June to August) replay the season's episodes.
- **Daytime and late night are syndication.** These are reruns stripped across weekdays: the same show
  every weekday at 5:00, its next episode each day. Several such shows rotate through the afternoon.
- **Weekends differ.** Saturday morning is for kids (by rating), the afternoons get movies and
  long-form shows, and Sunday night has a movie.
- **Movie night.** Movie channels have a weekly feature slot in prime time. Other movies fill
  afternoons and late nights.
- **Times of day follow the ratings.** Kids' ratings (TV-Y, TV-G, G) run mornings and afternoons. TV-MA
  and R run only from the news hour on. Everything else runs anywhere.

## Channels

- Built from the libraries with Show in Guide on. Each user sees only the channels made from libraries
  their group can see. A channel mixing libraries shows a user only what they can see, and a channel
  left empty for them is hidden.
- **TV shows are grouped by network** (TMDB's): a network with enough shows (for example four or more,
  or enough episodes for a week without repeats) gets a channel of its own, under our own name.
  Shows from smaller networks go into **genre channels**: sitcoms, drama, sci-fi and fantasy,
  animation, kids, documentary and reality.
- **Movies get genre and decade channels:** action, family, horror, comedy, 80s movies, and so on.
- **Channel numbers come in blocks, and stay put** (settled 2026-11-26). Up to 3 digits, with gaps to grow
  into: the Guide channel 1, network stations 2–19, Weather (and channels like it, later Music) 20–29, TV
  genre channels 30–49, movie channels 50–69, typed channels 100–199 (below); a full block goes on from 200. Numbers are stored in the
  `guide_channels` table: a new channel takes the next free number of its block, a channel keeps its number
  while it's in its block, and one numbered outside it (before the blocks) moves in once. Later, an admin
  may rename, renumber or hide channels, and give them their own logos.
- **Names and logos.**
  - Genre channels are named for their genre. Network channels take the call sign of one of a pool of
    made-up stations (WKBT, KZXM…).
  - Every channel has its own logo in its own font, in one color as real stations' were: a symbol
    (a star, a bolt, a ringed planet, a bat…) or the number's holder, with the name beside or below
    it. The number is in a ring, square or rectangle, or cut out of a disc, block, bar or triangle.
  - The logos are artwork made once (`cmd/logoart`) with display fonts that aren't shipped. The server
    stamps each channel's number into its logo, and serves it as SVG or as PNG at any size, for the
    grid, the cards and filler.

## The schedule

- **Everyone sees the same schedule, and it's stored.** The server plans each channel a few days ahead
  into `guide_slots` (channel, start, end, the item, what kind it is: program, filler or bumper). So the
  guide doesn't shift on reload, and two people on one channel see the same frame. Planning continues
  from where it left off: each show remembers its next episode (per show and per slot type: weekly or
  strip).
- **Programs snap to the quarter hour, a half hour at least.** A 22-minute episode takes a half-hour slot,
  a 36-minute one 45 minutes, a 44-minute one 45, a 1h36 movie 1h45. So programs can start at a quarter past
  or to the hour; the grid's times stay on half hours (ticks mark the quarters), and a program starting at a
  quarter shows its start, "(7:15 PM)", above its title. The rest of the slot is filler. File durations come from
  `media_items.duration`.
- **Rebuilding.** When libraries change (new episodes, a library turned on or off), only the time from a
  few hours ahead onward is re-planned. What's on now and soon never changes under a viewer.

## Filler

The gap after each program (after its credits), packed to the second, in this order:

1. **Filler libraries' short videos** (Use for Guide Filler): shorts, cartoons, music videos, trailers,
   a folder of commercials. Clips are chosen whose lengths add up to the gap, suited to the time of day
   (by rating), not repeated soon on the same channel. The last one may be cut short.
2. **Bumpers:** "Up next on Channel 7: *Title* at 8:30" with the poster, the channel's badge and a
   clock, or "We'll be right back". They fill whatever is left, so a gap is never empty. A bumper is a
   slot with no file: the player draws the card from `/api/guide/now`'s `next` (sharp at any size, no
   encoding). The voice-overs may make some of them videos later.
3. **Commercials are the admin's to add**, as a filler library. Two sources: the Internet Archive's
   *Classic TV Commercials* (about 8,500 user uploads, mostly 50s to 80s) and the *Prelinger Archives*.
   They're labeled public domain by their uploaders, but not checked, so the server neither bundles nor
   downloads them. A helper script that fetches a chosen set into a folder may come later.

Other free sources for filler libraries. All of them are downloaded into a folder once, not streamed
live, so a gap never waits on someone else's site:

- **NASA's videos:** US government work, public domain (except NASA's logos used as endorsements).
- **Blender's open films** (*Big Buck Bunny*, *Sintel*, *Tears of Steel*, *Spring*, *Charge*): CC BY,
  shown with their credit.
- **Wikimedia Commons:** public domain and CC videos, each file with its own license.
- **Public domain cartoons and newsreels** on the Internet Archive. Check each one, as with the
  commercials.
- **Stock footage** from Pexels or Pixabay (their own free licenses), for scenic interludes.
- **Music for bumpers:** Kevin MacLeod's (incompetech, CC BY), or the Free Music Archive's tracks by
  their licenses.
- **Generated segments**, made by the server and needing no source:
  - a "local weather" interlude from the US National Weather Service's free API (`api.weather.gov`,
    public domain), very 80s cable;
  - a "tonight on Channel 7" promo card.

## The Guide, Weather and Music channels (settled 2026-11-26)

Channels of their own, not made from one library's titles: they're on the home screen's Guide (not a
library's own) whenever it has channels, and the apps draw them from data the server gives. Nothing is
encoded for them, and their text is sharp at any size.

- **Numbers.** The Guide channel is 1, and Weather is in the block between the network stations and the genre
  channels (20–29; the live server's stayed 27). Their logos are artwork like the others' (`channel-guide`,
  `channel-weather`, `channel-music`, each in a font of its own).
- **The Guide channel** (the 80s listings channel):
  - The bottom half is every channel the viewer sees, scrolling slowly: its logo, number and name,
    and what's on now and in the next two half hours.
  - The top half runs a cycle of 30-second blocks by the server's clock: a preview (30 seconds from
    the middle of a program airing in the next few hours, with "Tonight at 8:00 on 15" over it), a
    promo card for one ("Tonight at 8:00 · Channel 15 · Spartacus", poster and logo, with music), a
    second preview, and a commercial from the filler libraries. It's worked out per request from the
    channels and filler the viewer may see, so nothing is stored for it.
- **The Weather channel** ("Local on the 8s"):
  - Pages cycle every 10 seconds by the server's clock, so every screen shows the same one: current
    conditions (temperature, sky, wind, humidity, pressure, visibility), today and tonight, the
    extended forecast, and the radar. Warnings scroll in a red bar along the bottom.
  - Data from the US National Weather Service (`api.weather.gov`, public domain; US only for now), for
    the server's ZIP code (`guide.weatherZip`, default 10001, New York City; Settings › Server). The
    ZIP code's position comes from the Census Bureau's ZIP code table (public domain), built into the
    server. The server asks the Weather Service at most every 10 minutes, sending a generic
    `User-Agent`, and serves `GET /api/guide/weather`.
  - The radar is the Weather Service's latest image for the area's radar station, through
    `/api/guide/weather/radar`. Condition icons are drawn by the server like the logos' symbols
    (`/api/guide/weather/icon?name=`), so every app shows the same ones.
- **Music** under the Weather channel and the Guide channel's promo cards: a playlist of the tracks in
  `guide.musicPath` (default `guide-music` beside the thumbnails), shuffled each day and played by the
  clock, so it's the same on every screen, like a station. Seeded with Kevin MacLeod's smooth jazz and
  easy listening (incompetech.com, CC BY 4.0), each credited on screen while it plays (a `<track>.txt`
  beside it holds the credit line).
- **Music channels** are typed channels of the Music type, made from music libraries: albums aired whole (`docs/MUSIC.md`,
  "Phase 9 as built"). They wear the Music logo with their number.

## Typed channels (settled 2026-11-26)

Channels an admin defines: a **type** and the **libraries** they're made from, instead of every Show in
Guide library grouped by network and genre. For example a Kids type from two libraries, or Late Night
(late night content) from a library only some groups see.

- **Who sees them.** Only the groups that can open every one of the channel's libraries; to anyone else
  they don't exist (the grid, Now, logos, the Guide channel's listings). They're on the home screen's
  Guide, not a library's own.
- **Their libraries are theirs.** A library a typed channel uses isn't in the regular channels, whatever
  its Show in Guide says.
- **Types.** Late Night airs everything in its libraries, all day, with no time-of-day rules. The genre
  types (Kids, Cartoons, Comedy, Sci-Fi, Drama, Real Life, Action, Horror) take the libraries' TMDB
  titles of that genre, shows and movies, by the regular channels' rules. Music airs its music libraries'
  albums, a channel per genre with a day of music (`docs/MUSIC.md`, "Phase 9 as built").
- **How many.** Up to the number the admin sets (1 to 4), as the content allows: one per kind of content
  with at least a day of it (series; long videos; short clips), the rest joining the largest, then the
  kind with the most hours per channel is split in two while it has more than three days for each (two
  weeks, at first, left a library of 440 hours one channel). Each channel's key is its kind and its part.
- **Numbers.** Each typed definition has a block of ten from 100 (100–109, 110–119…, 190–199), given when
  it's added and kept. The overflow of the regular blocks goes on from 200. Its channels are always numbered in
  order from the block's first, with no gaps (2026-12-01: channels gone kept 100, 101 and 103, so the new ones
  started at 102 out of order); a channel gone steps aside to a number no one sees.
- **Names and logos** (settled 2026-11-26; more 2026-12-01). Each type has its channel names, each with a logo of
  its own (a symbol suited to it, in its own font), given in order to its channels: Late Night After Dark, Nightcap,
  Velvet Room, Moonlight, Rendezvous, Secrets, Hot Nights, Silk, Dreams, Soft Touch, Masquerade; Kids Kid Zone,
  Playground, Toy Box, Jamboree, Sandbox, Lollipop, Treehouse, Sunny Side; Cartoons Toon Time, Doodle, Funnybones,
  Inkwell, Squiggle, Paintbox, Wiggle Room, Anvil Drop; Comedy Laugh Track, Chuckles, Punchline, Giggles, Knee Slapper,
  Gag Reel, Wisecrack, Belly Laugh; Sci-Fi Star Port, Nebula, Warp Drive, Orbit, Quasar, Hyperspace, Starfield,
  Cosmos; Drama Spotlight, Stage Door, Curtain Call, Marquee, Encore, Footlights, Center Stage, Premiere; Real Life
  True Story, Field Trip, Lookout, Almanac, Dispatch, Odyssey, Close Up, Chronicle; Action Adrenaline, Blast Zone,
  Rapid Fire, Stunt Show, Full Throttle, Showdown, Ricochet, High Octane; Horror Graveyard Shift, Creature Feature,
  Spook House, Haunt, Nightmare, Shriek, Crypt, Witching Hour. Names follow the channels' order, definition after
  definition of a type, every planning; past the list they go round again with a number (After Dark 2…), each with
  its name's logo.
- **Libraries without TMDB** (plain folder libraries) are read from their files:
  - A folder is a **series** when most of its videos share a name apart from their numbers ("Show
    S01E05", "Episode 5", "1987"), with `Season N` and `Specials` folders read as its seasons. Its
    episodes air in order (SnnEnn, else the numbers), specials last.
  - Any other folder is a **collection**: each of its long videos is a program of its own, aired mixed
    with every other folder's. A folder with fewer than five videos joins its parent's collection (the
    library's own loose files are one). A series whose episodes are mostly 15 minutes or less is a
    collection of clips.
  - A collection's **short clips** (15 minutes or less) air in half-hour blocks (an hour when they're
    long) named for their folder. Each block is filled when it's scheduled, with the collection's clips aired
    longest ago, and its last minutes with the definition's other clips; the clips fill every channel's gaps,
    none again within 2 hours (so a block channel's gaps aren't bumpers).
    Typed channels take no other filler: without clips of their own the gaps are bumpers.
  - A program's picture is its video's own thumbnail. Its title is the folder's and the file's: "Folder - The
    Pier" (an episode's own title where its file name has one, else the file name without the series' name, its
    extension and tags like 1080p, with _ as spaces; when that leaves only its SnnEnn, the title is the folder's
    alone, as the guide shows the season and episode); a block's is its first clip's "and 3 more".
- **Scheduling** of the genre types is a network channel's: prime-time positions weekly, strips through
  the day, the rest as the regular channels do. Collections and blocks are titles like shows, so they rotate
  too. **Late Night** (any time) instead gives each title a share of the channel's time as large as its
  share of the hours (2026-12-01: rotating by title aired a 155-hour folder as often as a handful of clips):
  a title is due again the channel's hours over its airings after it last started, the one due first goes
  next, and one never aired before any.
- **Late Night mixes its folders** (2026-12-01): its series and long videos are one pool, dealt across its
  channels, so each channel is a mix of every folder, not a folder per channel. A folder isn't a show: its long
  videos are programs of their own, and its short clips (and a "series" of clips) only filler. Blocks of clips
  are only for a Late Night definition with nothing else.
- **Voice-overs** are made for series and long videos, not for blocks of clips.

## The Guide tab (settled 2026-11-26)

The Guide's settings leave Settings › Server for a Guide tab of their own (admins; web, phone, iPhone,
TV), saved apart from the rest (`GET/PUT /api/admin/guide`):
- **Typed channels:** each with its type, libraries and "up to" count, and the numbers it has now.
- **Libraries:** every library's Show in Guide (movie and TV libraries) and Use for Guide Filler. They
  left Media Paths for this tab, and on 2026-12-03 moved again, into each library's own dialog on the
  Server tab (`/api/admin/libraries`), with its folders.
- **Schedule:** prime time, the weather ZIP code, the music folder in use and its tracks, and whether
  voice-overs are set up. The voice-over tester stays on the web.
- **Plan again from now** (asked first, only by hand): every channel is planned again from its next program,
  the next 6 hours too, so a change (new names, titles, libraries) shows at once. What each channel airs now
  stays, so no one watching is cut off mid-program.

## Voice-overs on the credits (later phase)

As old shows did, while the credits roll: "Stay tuned for *Title*, next on Channel 7. And at 9, *Title*."

- The text comes from the schedule: what's next and what's later tonight.
- **Piper** (free, local, offline) makes the audio. The server runs it as a command, like
  `subsetCommand`, so another synthesizer could stand in later.
- **Each channel has its own announcer:** one voice from a pool, picked by the channel's number and
  kept with it, so a channel always sounds the same. The pool, chosen by listening to samples:
  - `en_US-ryan-high`: male, deep and steady.
  - `en_US-hfc_female-medium`: female, lively.
  - More can be added later (`en_US-libritts_r-medium` has 904 speakers to pick from).
- **Pronunciation:** Piper's words come out right, but its stress can drift with the sentence ("next on
  Channel 7" put the stress on the wrong syllable of "Channel", where "Only on Channel 7" got it right).
  The script's lines are written and tested to read well, and Piper's `[[ phonemes ]]` syntax can fix a
  word where wording doesn't.
  - Each voice has its own fixes, with the phonemes picked by listening. For "Channel" in "next on
    Channel 7", the "a" is lengthened:
    - Ryan: `[[ tʃˈæːnəl ]]`;
    - HFC Female: `[[ tʃˈæːːnəl ]]`.
  - A line that ends "Only on Channel 7" reads right as plain text in both voices.
- **Changing inflection must stay easy.** Fixes will come from hearing real voice-overs, so none of this is
  in code:
  - **A file of its own.** Voices and their fixes live in `guide-voices.yml` beside config.yml,
    commented like config.example.yml. Each voice has:
    - its Piper model;
    - its pace, variation and pauses (`length_scale`, `noise_scale`, `noise_w`, `sentence_silence`);
    - its audio processing;
    - its word fixes.
  - **Fixes can be narrow or broad.** A fix can be a single word ("Channel"), or a phrase, so it applies
    only in that spot ("next on Channel"). Either way it gives phonemes, or a slower pace for that piece,
    spoken on its own and joined back in as in sample I. Edits are read again without a restart.
  - **A tester in Settings** (admins, the Guide's settings):
    - type a line or pick one of the real templates, pick a voice, and hear it, with and without the fixes;
    - try phonemes and pace, then save them as a fix.
    - It shows how Piper spelled the line (its phonemes), so you can see what to change.
  - **Fixes reach what's already made.** The cached voice-overs are keyed by the line, the voice and a hash
    of its settings and fixes, so changing a fix remakes only the ones it touches, before they air.
  - **Report a bad one while watching.** While a voice-over plays, the channel's info has "Report
    voice-over". It saves the line, the voice and the time to a list in the tester, so a bad one heard
    on air can be found and fixed later.
- **Sounding like broadcast:** a little slower than Piper's default (`--length-scale` about 1.1), then
  ffmpeg's compressor, a high-pass filter and a slight presence boost, so the voice sits over the music
  like a 1980s announce booth.
- **The players mix it** (settled 2026-11-26, instead of ffmpeg remaking the program's end): the server makes
  the voice-over as a short audio file and `/now` says when it plays, a second into the credits (from the
  segments table: the intros and credits analyzer, or marked by hand). The player starts it when it reaches
  that point by its own position in the file (not the clock, so it lines up with the picture after a stall),
  and plays it over the program, its sound lowered to 30% under it, and squeezes the picture into the top left beside an "Up next"
  card from then to the program's end. Nothing is encoded, it works on originals, and the card is sharp.
- **Never over filler** (settled 2026-11-26). It's always over the program itself, and always finishes
  speaking at least 5 seconds before the video ends (credits too short start it earlier). A program whose
  credits aren't known gets it at the end of its video, timed so the voice finishes 5 seconds before the
  video ends, and isn't squeezed (what's on screen may not be credits).
- It's made ahead: a job ("Guide voice-overs" on the Jobs page) makes those of the next 4 hours after each
  planning and every 10 minutes, cached by a hash of the line and the announcer's settings and fixes.
- **Built** (2026-11-26): the server (`guide/voices.go`, `voiceovers.go`), the players on the web, Android
  and the iPhone, the tester in the web's Settings › Server › Guide, and Report voice-over on all three.

## Playing a channel

- `GET /api/guide?from=&hours=` gives the channels (number, name, badge) and their slots from the
  current half hour to +3 hours, with each program's info: title, episode (S2E5 and its name), times,
  rating, genres, description and poster.
- `GET /api/guide/now?channel=` gives what's on now and how far into it, as a client path plus a start
  offset. The player plays it through the usual stream URL with `start=`, so transcode modes, tracks and
  subtitles all work. When the item ends, the player asks again for the next one (filler, a bumper, the
  next program).
- `POST /api/guide/watched?channel=&start=` marks the program that started at start watched (the only thing
  a channel writes): the apps send it when a show plays to its end, with the setting on.
- Disc images (`.iso`, `VIDEO_TS`) are left out at first.

## The Guide screen

- **Top left:** the channel being watched, **with sound**. Going back to the guide from full screen keeps
  it playing in this window until a new channel is chosen. When the guide first opens it tunes to the
  last channel watched (kept on the device), or else the first channel. OK or a click on the window
  makes it full screen. Back returns to the guide.
- **Top right:** the selected program's info: title, episode, time slot, rating, genres, description.
- **Below:** the grid. Rows are channels (number, badge, name). Columns are half hours from the
  current half hour to +3 hours, with a line at the current time. Cells are as wide as their programs.
  Moving onto a cell shows its info. Only a cell on now can be watched; later ones show info only.
- TV: D-pad over the grid, as cable boxes do. Phone: the same layout, scrolling. Web: mouse and keys.

## Phases

1. **Server:**
   - TMDB networks and ratings stored (below);
   - library settings;
   - channels, the planner and the slots table;
   - filler packing and generated bumpers;
   - the API;
   - tests.
2. **Web:** the Guide row, the Guide screen, the channel player and the library settings.
3. **Android TV.**
4. **Android phone.**
5. **iPhone** (follows Android).
6. **Voice-overs on the credits.**
7. Later: admin channel editing (names, numbers, logos, hiding), summer reruns, a news source (antenna
   tuner or stream address), the commercials fetch script.

## Data from TMDB

- **Networks:** `/tv/{id}` already returns `networks`. We'll keep the first one's ID and name in a new
  `shows.network` column, used for grouping only; network logos aren't kept.
- **Ratings:** `content_ratings` (TV) and `release_dates` (movies) are added to the existing requests'
  `append_to_response`. We'll keep the US rating: TV-Y…TV-MA, G…NC-17.
- **No new button:** the TMDB lookups job on the Jobs page refreshes a title after 30 days, and at server
  start, on Scan Media and on Run now. A title stored without the new fields counts as due, the way
  movies without a looked-up collection do, so the first run after the update fills them all in.

## Open questions

None at the moment.
