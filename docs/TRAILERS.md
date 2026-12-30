# Trailers and pre-movie promos

Two ideas: a trailer to watch for every movie, and several trailers plus a promo clip (Dolby's, for example)
before a movie starts.

Status: researched on 2026-12-29, nothing built, nothing settled. The open questions are at the end.

## What was asked

- A source of movie trailers, to add a virtual trailer to every movie, in its folder.
- An option to play several trailers before a movie, with promo videos such as those for Dolby audio or video.

## Sources

### Trailers

- **TMDB**, which the server already uses, lists trailers: `GET /3/movie/<id>/videos` (each with `type`, `site`,
  `key`, `official`, `size`). They are links, nearly all to YouTube and a few to Vimeo, not video files.
- Eight well-known films were tried (2026-12-29), and each had at least one: Casablanca 4, Jaws 8, The Matrix 4,
  Aladdin 2, Inception 3, Superbad 3, Annie (1982) 1, Office Space 1. Not all are marked official.
- **YouTube's rules don't let an app download its videos**
  ([Complying with YouTube's Developer Policies](https://developers.google.com/youtube/terms/developer-policies-guide),
  read through a search summary: read the policies themselves before building).
- No free, licensed source of trailer files was found. A forum named internetvideoarchive.com as a trailer
  API; its terms and price weren't checked.
- Other servers play a trailer file kept beside the movie, `<movie>-trailer.<ext>`
  ([Jellyfin forum](https://forum.jellyfin.org/printthread.php?tid=6846)).

### Promos

- Dolby has [a support page for downloading its Atmos trailers](https://dolby.com/ja/about/support/guide/downloadable-dolby-atmos-trailers)
  as MP4 files. The clips on TechSpot are described there as for non-commercial, testing and demonstration use.
- We'd ship none of them: the owner downloads their own.

## Proposal

### 1. A Trailer button

On a movie's title page, playing TMDB's trailer in YouTube's own player.

- The server picks the trailer: official ones first, in the metadata language, and stores it with the movie's TMDB data.
- Web and iPhone: YouTube's embedded player. The web's Content-Security-Policy has to allow YouTube's frame.
- TV and phone: the YouTube app, or an embedded player if one proves reliable. Not tried.
- It needs the internet, and some trailers will be missing, blocked or removed.
- A trailer file beside the movie plays instead, in our own player, when there is one.

Not virtual files in the folders: they'd look like the owner's files but couldn't be converted, downloaded or
added to a playlist or slideshow.

### 2. Before the movie

Only from local files. YouTube's clips can have ads, and can't lead into the movie without a break.

- **Trailers:** files beside movies (`<movie>-trailer.<ext>`), or a library or folder of trailers.
- **Promos:** a folder of short clips. One that suits the movie is picked: an Atmos clip only before an Atmos film,
  a Dolby Vision clip only before a Dolby Vision one (the format line already tells them apart).
- **Settings:** the number of trailers (0 to 5), promo on or off, trailers of a similar genre and age rating, and of
  movies not yet watched first.
- It plays only when a movie starts from its beginning, never on a resume, and one button skips to the movie.
- Neither trailers nor promos save progress or show on Continue Watching.

### Order

The button first: it works for nearly every movie with nothing to collect. Then the promo clip, and trailers before
the movie if there will be trailer files.

## To know when building

- `metadata/resolve.go` already skips files with "trailer" or "sample" in their name when matching. Check that a
  trailer file beside a movie also stays out of Recently Added, the folder's play order and the Guide's programs.
- The Guide's filler libraries (docs/GUIDE.md) already hold trailers and other short videos. The pre-movie
  trailers could come from the same libraries.

## Open questions

1. Are there trailer files already, or will some be collected? If not, only the button and the promo clip are worth
   building.
2. Do the trailers and promo play before every movie by default, or only when asked for (a "Play with trailers" choice)?
3. Are the settings each device's, each account's or the server's?
4. Do episodes get a promo clip too, or only movies?
