package com.vargon.weirdstreamer.api.models

import com.google.gson.annotations.SerializedName

// Music libraries (docs/MUSIC.md): the server's /api/music replies. Paths are client paths, covers
// server-relative URLs (add &size=300|600|1200).

data class MusicAlbum(
    @SerializedName("id") val id: String = "",
    @SerializedName("title") val title: String = "",
    @SerializedName("artist") val artist: String = "",
    @SerializedName("artist_id") val artistId: String = "",
    @SerializedName("year") val year: Int = 0,
    @SerializedName("genres") val genres: List<String>? = null,
    @SerializedName("compilation") val compilation: Boolean = false,
    @SerializedName("track_count") val trackCount: Int = 0,
    @SerializedName("duration") val duration: Double = 0.0,
    @SerializedName("added_at") val addedAt: Long = 0,
    @SerializedName("cover") val cover: String? = null,
    @SerializedName("match") val match: String? = null, // matched, none, tags; null not looked up yet
    @SerializedName("release_id") val releaseId: String? = null
)

data class MusicTrack(
    @SerializedName("path") val path: String = "",
    @SerializedName("title") val title: String = "",
    @SerializedName("artist") val artist: String = "",
    @SerializedName("album") val album: String = "",
    @SerializedName("album_id") val albumId: String = "",
    @SerializedName("disc") val disc: Int = 0,
    @SerializedName("track") val track: Int = 0,
    @SerializedName("duration") val duration: Double = 0.0,
    @SerializedName("format") val format: String = "",
    @SerializedName("codec") val codec: String = "",
    @SerializedName("cover") val cover: String? = null,
    @SerializedName("plays") val plays: Int = 0,
    @SerializedName("last_played") val lastPlayed: Long = 0,
    @SerializedName("track_gain") val trackGain: Double? = null,
    @SerializedName("album_gain") val albumGain: Double? = null,
    // A playlist's: the library the track is in, and whether it's gone (or can't be opened now)
    @SerializedName("library_id") val libraryId: String? = null,
    @SerializedName("missing") val missing: Boolean = false
)

data class MusicArtist(
    @SerializedName("id") val id: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("album_count") val albumCount: Int = 0,
    @SerializedName("cover") val cover: String? = null, // their photo, else their newest album's cover
    @SerializedName("photo_credit") val photoCredit: String? = null // the credit line a Wikimedia Commons photo needs
)

data class MusicGenre(
    @SerializedName("id") val id: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("album_count") val albumCount: Int = 0,
    @SerializedName("cover") val cover: String? = null
)

data class MusicAlbumList(@SerializedName("albums") val albums: List<MusicAlbum>? = null)

data class MusicAlbumPage(
    @SerializedName("album") val album: MusicAlbum = MusicAlbum(),
    @SerializedName("tracks") val tracks: List<MusicTrack>? = null,
    @SerializedName("more_by_artist") val moreByArtist: List<MusicAlbum>? = null
)

data class MusicArtistList(@SerializedName("artists") val artists: List<MusicArtist>? = null)

data class MusicArtistPage(
    @SerializedName("artist") val artist: MusicArtist = MusicArtist(),
    @SerializedName("albums") val albums: List<MusicAlbum>? = null,
    @SerializedName("appears_on") val appearsOn: List<MusicTrack>? = null
)

data class MusicGenreList(@SerializedName("genres") val genres: List<MusicGenre>? = null)

data class MusicTrackList(
    @SerializedName("tracks") val tracks: List<MusicTrack>? = null,
    @SerializedName("total") val total: Int = 0,
    @SerializedName("offset") val offset: Int = 0
)

data class MusicPlayed(@SerializedName("path") val path: String)

/** A track's lyrics (GET /api/music/lyrics): timed lines, else plain text; none of them when there are none. */
data class MusicLyrics(
    @SerializedName("lines") val lines: List<LyricLine>? = null,
    @SerializedName("plain") val plain: String? = null,
    @SerializedName("instrumental") val instrumental: Boolean = false,
    @SerializedName("source") val source: String? = null
)

data class LyricLine(@SerializedName("at") val at: Double = 0.0, @SerializedName("text") val text: String = "")

// ---- Playlists: each account's own ----

data class MusicPlaylist(
    @SerializedName("id") val id: Long = 0,
    @SerializedName("name") val name: String = "",
    @SerializedName("description") val description: String? = null,
    @SerializedName("track_count") val trackCount: Int = 0,
    @SerializedName("duration") val duration: Double = 0.0,
    @SerializedName("covers") val covers: List<String>? = null, // its first four albums' covers, for its collage
    @SerializedName("created") val created: Long = 0,
    @SerializedName("updated") val updated: Long = 0
)

data class MusicPlaylistList(@SerializedName("playlists") val playlists: List<MusicPlaylist>? = null)

data class MusicPlaylistPage(
    @SerializedName("playlist") val playlist: MusicPlaylist = MusicPlaylist(),
    @SerializedName("tracks") val tracks: List<MusicTrack>? = null
)

data class PlaylistCreate(
    @SerializedName("name") val name: String,
    @SerializedName("description") val description: String = "",
    @SerializedName("paths") val paths: List<String> = emptyList()
)

data class PlaylistCreated(@SerializedName("id") val id: Long = 0)

/** A change to a playlist: [order] keeps the tracks at those positions, in that order; [add] inserts at [at], else at the end. */
data class PlaylistChange(
    @SerializedName("id") val id: Long,
    @SerializedName("name") val name: String? = null,
    @SerializedName("description") val description: String? = null,
    @SerializedName("order") val order: List<Int>? = null,
    @SerializedName("add") val add: List<String>? = null,
    @SerializedName("at") val at: Int? = null
)

// ---- Fixing an album's match (admins) ----

data class MusicRelease(
    @SerializedName("id") val id: String = "",
    @SerializedName("title") val title: String = "",
    @SerializedName("artist") val artist: String = "",
    @SerializedName("date") val date: String? = null,
    @SerializedName("country") val country: String? = null,
    @SerializedName("label") val label: String? = null,
    @SerializedName("formats") val formats: String? = null,
    @SerializedName("track_count") val trackCount: Int = 0,
    @SerializedName("status") val status: String? = null,
    @SerializedName("note") val note: String? = null,
    @SerializedName("group_id") val groupId: String? = null,
    @SerializedName("score") val score: Double = -1.0,
    @SerializedName("cover") val cover: String? = null
)

data class MusicTagTrack(
    @SerializedName("path") val path: String = "",
    @SerializedName("title") val title: String = "",
    @SerializedName("artist") val artist: String? = null,
    @SerializedName("disc") val disc: Int = 0,
    @SerializedName("track") val track: Int = 0,
    @SerializedName("duration") val duration: Double = 0.0,
    @SerializedName("release_title") val releaseTitle: String? = null
)

data class MusicMatchState(
    @SerializedName("state") val state: String = "",
    @SerializedName("by_hand") val byHand: Boolean = false,
    @SerializedName("source") val source: String? = null,
    @SerializedName("score") val score: Double = 0.0,
    @SerializedName("cover") val cover: String? = null,
    @SerializedName("release") val release: MusicRelease? = null
)

data class MusicMatchInfo(
    @SerializedName("album") val album: MusicAlbum = MusicAlbum(),
    @SerializedName("search_album") val searchAlbum: String = "",
    @SerializedName("search_artist") val searchArtist: String = "",
    @SerializedName("tags") val tags: List<MusicTagTrack>? = null,
    @SerializedName("match") val match: MusicMatchState? = null,
    @SerializedName("fingerprint") val fingerprint: Boolean = false
)

data class MusicReleaseList(@SerializedName("releases") val releases: List<MusicRelease>? = null)

data class MusicCoverChoice(
    @SerializedName("id") val id: String = "",
    @SerializedName("thumb") val thumb: String = "",
    @SerializedName("front") val front: Boolean = false,
    @SerializedName("types") val types: List<String>? = null
)

data class MusicCoverList(@SerializedName("covers") val covers: List<MusicCoverChoice>? = null)

/** action: release (with [release] and [cover]), cover, tags, none or reset. */
data class MusicMatchSave(
    @SerializedName("lib") val lib: String,
    @SerializedName("id") val id: String,
    @SerializedName("action") val action: String,
    @SerializedName("release") val release: String = "",
    @SerializedName("cover") val cover: String = ""
)

data class MusicMatchSaved(@SerializedName("album_id") val albumId: String = "")

/** A cover at size pixels across: a music cover (/api/music/cover…) takes &size=; a track played from a folder has
 *  its file's thumbnail (its embedded picture, or its folder's cover.jpg), as it is. */
fun sizedCover(cover: String, size: Int): String = if (cover.startsWith("/api/music/cover")) "$cover&size=$size" else cover
