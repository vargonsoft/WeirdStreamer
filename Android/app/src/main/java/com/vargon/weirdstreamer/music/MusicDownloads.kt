package com.vargon.weirdstreamer.music

import android.content.Context
import com.google.gson.Gson
import com.vargon.weirdstreamer.api.models.MusicTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

/**
 * A track downloaded (or being downloaded) for offline listening (docs/MUSIC.md, Phase 7). One per server,
 * account and track, however many albums and playlists hold it. [query] is the stream's conversion it was
 * fetched with ("" the original).
 */
data class MusicDownload(
    val id: String = UUID.randomUUID().toString(),
    val serverAddress: String,
    val account: String?,
    val track: MusicTrack,
    val quality: String,
    val query: String,
    val state: State = State.QUEUED,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val localFile: String? = null,
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis()
) {
    enum class State { QUEUED, DOWNLOADING, DONE, FAILED }

    val path: String get() = track.path
    val isActive get() = state == State.QUEUED || state == State.DOWNLOADING
}

/**
 * What was downloaded: an album, an artist or a playlist, its tracks in its order (by path). A track goes when
 * no group holds it any more.
 */
data class MusicDownloadGroup(
    val id: String, // album:<lib>:<id>, artist:<lib>:<id>, playlist:<id>
    val serverAddress: String,
    val account: String?,
    val kind: String, // album, artist, playlist
    val name: String,
    val detail: String, // the album's artist, "Playlist"…
    val library: String?, // the music library (none for a playlist)
    val cover: String?, // the server's cover address, fetched into coverFile
    val coverFile: String? = null,
    val paths: List<String>,
    val quality: String,
    val createdAt: Long = System.currentTimeMillis()
)

/** A play made offline, sent with the next downloads' run. */
data class MusicPendingPlay(val serverAddress: String, val account: String?, val path: String)

private data class MusicDownloadIndex(
    val tracks: List<MusicDownload> = emptyList(),
    val groups: List<MusicDownloadGroup> = emptyList(),
    val plays: List<MusicPendingPlay> = emptyList()
)

/** Music downloads on this phone: app storage (music/), a JSON index, observed by the screens. */
object MusicDownloads {
    /** Stream qualities to download in: "original", or an AAC bitrate. */
    val QUALITIES = listOf(
        "original" to "Original",
        "256k" to "High (AAC 256 kb/s)",
        "128k" to "Low (AAC 128 kb/s)"
    )

    private val gson = Gson()
    private lateinit var dir: File
    private lateinit var index: File
    private lateinit var prefs: android.content.SharedPreferences
    private val lock = Any()
    private val _tracks = MutableStateFlow<List<MusicDownload>>(emptyList())
    private val _groups = MutableStateFlow<List<MusicDownloadGroup>>(emptyList())
    private var plays: List<MusicPendingPlay> = emptyList()
    val tracks: StateFlow<List<MusicDownload>> = _tracks.asStateFlow()
    val groups: StateFlow<List<MusicDownloadGroup>> = _groups.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (::dir.isInitialized) return
            dir = File(context.filesDir, "music").apply { mkdirs() }
            File(dir, "covers").mkdirs()
            index = File(dir, "index.json")
            prefs = context.getSharedPreferences("music", Context.MODE_PRIVATE)
            val saved = runCatching { gson.fromJson(index.readText(), MusicDownloadIndex::class.java) }.getOrNull()
                ?: MusicDownloadIndex()
            // One cut off by the app being killed starts again
            _tracks.value = saved.tracks.orEmpty().map { if (it.state == MusicDownload.State.DOWNLOADING) it.copy(state = MusicDownload.State.QUEUED) else it }
            _groups.value = saved.groups.orEmpty()
            plays = saved.plays.orEmpty()
        }
    }

    val directory: File get() = dir

    /** The quality last chosen in the download dialog. */
    var lastQuality: String
        get() = prefs.getString("download_quality", "original") ?: "original"
        set(value) { prefs.edit().putString("download_quality", value).apply() }

    private fun owned(serverAddress: String, account: String?, s: String, a: String?) = s == serverAddress && a == account

    /** The groups [account] downloaded from [serverAddress]. */
    fun groupsOf(serverAddress: String, account: String?, all: List<MusicDownloadGroup> = _groups.value) =
        all.filter { owned(serverAddress, account, it.serverAddress, it.account) }

    fun tracksOf(serverAddress: String, account: String?, all: List<MusicDownload> = _tracks.value) =
        all.filter { owned(serverAddress, account, it.serverAddress, it.account) }

    fun group(id: String, serverAddress: String, account: String?) =
        _groups.value.firstOrNull { it.id == id && owned(serverAddress, account, it.serverAddress, it.account) }

    /** The account's track download of [path] (any state). */
    fun find(serverAddress: String, account: String?, path: String): MusicDownload? =
        _tracks.value.firstOrNull { it.path == path && owned(serverAddress, account, it.serverAddress, it.account) }

    /** The file a finished download of [path] plays from, if there is one. */
    fun localFile(serverAddress: String, account: String?, path: String): File? =
        find(serverAddress, account, path)?.takeIf { it.state == MusicDownload.State.DONE }?.localFile?.let(::File)?.takeIf { it.exists() }

    /** A downloaded track's cover: its album's download's, else a group's that holds it. */
    fun localCover(serverAddress: String, account: String?, path: String): File? =
        groupsOf(serverAddress, account).filter { path in it.paths && it.coverFile != null }
            .sortedBy { if (it.kind == "album") 0 else 1 }
            .firstNotNullOfOrNull { g -> g.coverFile?.let(::File)?.takeIf { it.exists() } }

    /** A group's tracks in its order (those downloaded and those still to come). */
    fun tracksIn(g: MusicDownloadGroup, all: List<MusicDownload> = _tracks.value): List<MusicDownload> {
        val mine = tracksOf(g.serverAddress, g.account, all).associateBy { it.path }
        return g.paths.mapNotNull { mine[it] }
    }

    /**
     * Downloads [g]'s tracks ([tracks], in its order): a group downloaded before takes the new list (tracks it no
     * longer has go, unless another group holds them), and tracks already downloaded aren't fetched again.
     * [query] is the stream's conversion for a track at the group's quality.
     */
    fun add(g: MusicDownloadGroup, tracks: List<MusicTrack>, query: (MusicTrack) -> String) = synchronized(lock) {
        val playable = tracks.filter { !it.missing }
        val group = g.copy(paths = playable.map { it.path }.distinct(),
            createdAt = group(g.id, g.serverAddress, g.account)?.createdAt ?: g.createdAt,
            coverFile = group(g.id, g.serverAddress, g.account)?.coverFile)
        val groups = _groups.value.filterNot { it.id == g.id && owned(g.serverAddress, g.account, it.serverAddress, it.account) } + group
        val have = tracksOf(g.serverAddress, g.account).map { it.path }.toSet()
        val fresh = playable.distinctBy { it.path }.filter { it.path !in have }.map {
            MusicDownload(serverAddress = g.serverAddress, account = g.account, track = it, quality = g.quality, query = query(it))
        }
        // A failed track is tried again
        val tracks0 = _tracks.value.map {
            if (it.state == MusicDownload.State.FAILED && owned(g.serverAddress, g.account, it.serverAddress, it.account) && it.path in group.paths)
                it.copy(state = MusicDownload.State.QUEUED, error = null) else it
        }
        save(prune(tracks0 + fresh, groups), groups)
    }

    /** Removes a group, and its tracks no other group holds. */
    fun remove(g: MusicDownloadGroup) = synchronized(lock) {
        val groups = _groups.value.filterNot { it.id == g.id && owned(g.serverAddress, g.account, it.serverAddress, it.account) }
        g.coverFile?.let { f -> if (groups.none { it.coverFile == f }) File(f).delete() }
        save(prune(_tracks.value, groups), groups)
    }

    // The tracks some group holds; the files of the rest are deleted
    private fun prune(tracks: List<MusicDownload>, groups: List<MusicDownloadGroup>): List<MusicDownload> {
        val held = groups.flatMap { g -> g.paths.map { Triple(g.serverAddress, g.account, it) } }.toSet()
        val (keep, gone) = tracks.partition { Triple(it.serverAddress, it.account, it.path) in held }
        gone.forEach { d -> d.localFile?.let { File(it).delete() }; partFile(d).delete(); lyricsFile(d).delete() }
        return keep
    }

    fun nextQueued(): MusicDownload? =
        _tracks.value.filter { it.state == MusicDownload.State.QUEUED }.minByOrNull { it.createdAt }

    fun get(id: String) = _tracks.value.firstOrNull { it.id == id }

    fun update(id: String, change: (MusicDownload) -> MusicDownload): MusicDownload? = synchronized(lock) {
        var updated: MusicDownload? = null
        save(_tracks.value.map { if (it.id == id) change(it).also { u -> updated = u } else it }, _groups.value)
        updated
    }

    fun setCover(groupId: String, serverAddress: String, account: String?, file: String) = synchronized(lock) {
        save(_tracks.value, _groups.value.map {
            if (it.id == groupId && owned(serverAddress, account, it.serverAddress, it.account)) it.copy(coverFile = file) else it
        })
    }

    /** Groups whose cover is still to fetch. */
    fun coversToFetch() = _groups.value.filter { it.cover != null && (it.coverFile == null || !File(it.coverFile).exists()) }

    fun partFile(d: MusicDownload) = File(dir, d.id + ".part")

    /** A downloaded track's lyrics, as the server gave them ({} for none), saved by the worker. */
    fun lyricsFile(d: MusicDownload) = File(File(dir, "lyrics"), d.id + ".json")

    /** Downloaded tracks whose lyrics aren't saved yet. */
    fun lyricsToFetch() = _tracks.value.filter { it.state == MusicDownload.State.DONE && !lyricsFile(it).exists() }

    /** The saved lyrics of a downloaded track, null when there are none saved. */
    fun localLyrics(server: String, account: String?, path: String): com.vargon.weirdstreamer.api.models.MusicLyrics? {
        val d = find(server, account, path) ?: return null
        val f = lyricsFile(d).takeIf { it.exists() } ?: return null
        return runCatching { gson.fromJson(f.readText(), com.vargon.weirdstreamer.api.models.MusicLyrics::class.java) }.getOrNull()
    }

    fun saveLyrics(d: MusicDownload, lyrics: com.vargon.weirdstreamer.api.models.MusicLyrics) {
        val f = lyricsFile(d)
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeText(gson.toJson(lyrics))
        tmp.renameTo(f)
    }

    /** The file a track is kept in: FLAC and AAC conversions by their format, an original by its name. */
    fun finalFile(d: MusicDownload): File {
        val ext = when {
            d.query.contains("audiocodec=flac") -> "flac"
            d.query.contains("audiocodec=aac") -> "m4a"
            else -> d.path.substringAfterLast('/').substringAfterLast('.', "").lowercase().ifEmpty { "audio" }
        }
        return File(dir, "${d.id}.$ext")
    }

    fun coverFile(g: MusicDownloadGroup) = File(File(dir, "covers"), UUID.nameUUIDFromBytes("${g.serverAddress}|${g.account}|${g.id}".toByteArray()).toString() + ".jpg")

    /** What [tracks] take on disk. */
    fun bytes(tracks: List<MusicDownload>) = tracks.sumOf { d -> d.localFile?.let { File(it).length() } ?: 0L }

    // ---- Plays made offline ----

    fun addPlay(play: MusicPendingPlay) = synchronized(lock) {
        plays = plays + play
        save(_tracks.value, _groups.value)
    }

    fun takePlays(): List<MusicPendingPlay> = synchronized(lock) {
        val list = plays
        plays = emptyList()
        if (list.isNotEmpty()) save(_tracks.value, _groups.value)
        list
    }

    private fun save(tracks: List<MusicDownload>, groups: List<MusicDownloadGroup>) {
        _tracks.value = tracks
        _groups.value = groups
        runCatching {
            val tmp = File(dir, "index.json.tmp")
            tmp.writeText(gson.toJson(MusicDownloadIndex(tracks, groups, plays)))
            tmp.renameTo(index)
        }
    }
}
