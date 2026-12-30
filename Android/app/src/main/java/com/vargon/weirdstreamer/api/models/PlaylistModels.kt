package com.vargon.weirdstreamer.api.models

import com.google.gson.annotations.SerializedName

// My Playlist (/api/playlist)

/** What to add or remove: files (client paths in base64), a title or one of its seasons, an album, or a folder. */
data class PlaylistTarget(
    @SerializedName("paths") val paths: List<String>? = null,
    @SerializedName("library") val library: String? = null,
    @SerializedName("kind") val kind: String? = null,
    @SerializedName("tmdb_id") val tmdbId: Int? = null,
    @SerializedName("season") val season: Int? = null,
    @SerializedName("album") val album: String? = null,
    @SerializedName("dir") val dir: String? = null,
    @SerializedName("all") val all: Boolean? = null
)

/** The playlist: its first entries, and every entry's client path (what a menu goes by for Add or Remove). */
data class MyPlaylistReply(
    @SerializedName("items") val items: List<ContinueItem>? = null,
    @SerializedName("paths") val paths: List<String>? = null,
    @SerializedName("added") val added: Int = 0,
    /** Only what isn't watched yet was added (a show watched in part). */
    @SerializedName("unwatched") val unwatched: Boolean = false
)

/** The songs from an entry on, up to the video after them. */
data class PlaylistRun(
    @SerializedName("items") val items: List<ContinueItem>? = null,
    @SerializedName("next") val next: ContinueItem? = null
)

// Slideshows (/api/slideshow): the account's own named lists of photos, videos and songs

data class SlideshowList(
    @SerializedName("slideshows") val slideshows: List<SlideshowSummary>? = null,
    /** How long a photo without a time of its own is shown. */
    @SerializedName("default_seconds") val defaultSeconds: Int = 0
)

data class SlideshowSummary(
    @SerializedName("id") val id: Long,
    @SerializedName("name") val name: String,
    @SerializedName("count") val count: Int = 0,
    /** Its first four items', for its card. */
    @SerializedName("pictures") val pictures: List<String>? = null
)

data class Slideshow(
    @SerializedName("id") val id: Long,
    @SerializedName("name") val name: String,
    /** As My Playlist's entries, and photos (type image) with their seconds, 0 the default. */
    @SerializedName("items") val items: List<ContinueItem>? = null,
    @SerializedName("default_seconds") val defaultSeconds: Int = 0
)

/** What to add ([PlaylistTarget]'s fields), and where: slideshow [id], or a new one called [name]. */
data class SlideshowAddition(
    @SerializedName("id") val id: Long? = null,
    @SerializedName("name") val name: String? = null,
    @SerializedName("paths") val paths: List<String>? = null,
    @SerializedName("library") val library: String? = null,
    @SerializedName("kind") val kind: String? = null,
    @SerializedName("tmdb_id") val tmdbId: Int? = null,
    @SerializedName("season") val season: Int? = null,
    @SerializedName("album") val album: String? = null,
    @SerializedName("dir") val dir: String? = null
)

data class SlideshowAdded(
    @SerializedName("name") val name: String,
    @SerializedName("added") val added: Int = 0
)

/** A slideshow's new name, or its items in order (one left out leaves it), each path in base64. */
data class SlideshowChange(
    @SerializedName("id") val id: Long,
    @SerializedName("name") val name: String? = null,
    @SerializedName("items") val items: List<Item>? = null
) {
    data class Item(@SerializedName("path") val path: String, @SerializedName("seconds") val seconds: Int)
}
