package com.vargon.weirdstreamer.music

import android.content.Context
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vargon.weirdstreamer.api.models.MusicAlbum
import com.vargon.weirdstreamer.api.models.MusicAlbumPage
import com.vargon.weirdstreamer.api.models.MusicArtist
import com.vargon.weirdstreamer.api.models.MusicArtistPage
import com.vargon.weirdstreamer.api.models.MusicGenre
import com.vargon.weirdstreamer.api.models.MusicPlaylist
import com.vargon.weirdstreamer.api.models.MusicPlaylistPage
import com.vargon.weirdstreamer.api.models.MusicTrack
import com.vargon.weirdstreamer.api.models.PlaylistChange
import com.vargon.weirdstreamer.api.models.PlaylistCreate
import com.vargon.weirdstreamer.repository.ServerRepository
import com.vargon.weirdstreamer.ui.components.attempt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** A music library's views (Library view's tabs on the phone, its view buttons on the TV). */
enum class MusicTab(val label: String) { ALBUMS("Albums"), ARTISTS("Artists"), GENRES("Genres"), SONGS("Songs"), PLAYLISTS("Playlists") }

/** A page opened over a view: an album, an artist, a genre's albums or a playlist, each loaded when opened. */
sealed class MusicPage {
    class Album(val id: String) : MusicPage() { var data by mutableStateOf<MusicAlbumPage?>(null) }
    class Artist(val id: String) : MusicPage() { var data by mutableStateOf<MusicArtistPage?>(null) }
    class Genre(val genre: MusicGenre) : MusicPage() { var albums by mutableStateOf<List<MusicAlbum>?>(null) }
    class Playlist(val id: Long) : MusicPage() { var data by mutableStateOf<MusicPlaylistPage?>(null) }
}

/** The album sorts the server offers. */
val ALBUM_SORTS = listOf("title" to "Title", "artist" to "Artist", "year" to "Year", "added" to "Recently added")
val SONG_SORTS = listOf("title" to "Title", "artist" to "Artist", "album" to "Album", "added" to "Recently added", "plays" to "Most played")

/**
 * A music library's browsing state (docs/MUSIC.md, Clients), drawn by the phone's and the TV's screens:
 * the view shown, its lists, the pages opened over it, and the playlist changes. [admin] can fix matches.
 */
class MusicBrowser(val repo: ServerRepository, val lib: String, val admin: Boolean, private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val api get() = repo.api

    var tab by mutableStateOf(MusicTab.ALBUMS)
        private set
    var albumSort by mutableStateOf("title") // Artists lists them by artist
        private set
    var songSort by mutableStateOf("title")
        private set
    var albums by mutableStateOf<List<MusicAlbum>?>(null)
        private set
    var artists by mutableStateOf<List<MusicArtist>?>(null)
        private set
    var genres by mutableStateOf<List<MusicGenre>?>(null)
        private set
    var songs by mutableStateOf<List<MusicTrack>?>(null)
        private set
    var songsTotal by mutableStateOf(0)
        private set
    var playlists by mutableStateOf<List<MusicPlaylist>?>(null)
        private set
    /** The last load or change that failed. */
    var error by mutableStateOf<String?>(null)
    /** A short message to show once ("Added to Road trip"). */
    var notice by mutableStateOf<String?>(null)
    /** The album whose match is being fixed (admins). */
    var fixing by mutableStateOf<MusicAlbum?>(null)

    val pages = mutableStateListOf<MusicPage>()
    val page: MusicPage? get() = pages.lastOrNull()

    init {
        val prefs = context.getSharedPreferences("music", Context.MODE_PRIVATE)
        tab = runCatching { MusicTab.valueOf(prefs.getString("tab:$lib", "ALBUMS")!!) }.getOrDefault(MusicTab.ALBUMS)
        albumSort = prefs.getString("albumSort", "title") ?: "title"
        songSort = prefs.getString("songSort", "title") ?: "title"
        load(tab)
    }

    fun close() = scope.cancel()

    fun selectTab(t: MusicTab) {
        tab = t
        pages.clear()
        context.getSharedPreferences("music", Context.MODE_PRIVATE).edit().putString("tab:$lib", t.name).apply()
        load(t)
    }

    fun sortAlbums(sort: String) {
        albumSort = sort
        context.getSharedPreferences("music", Context.MODE_PRIVATE).edit().putString("albumSort", sort).apply()
        albums = null
        load(MusicTab.ALBUMS)
    }

    fun sortSongs(sort: String) {
        songSort = sort
        context.getSharedPreferences("music", Context.MODE_PRIVATE).edit().putString("songSort", sort).apply()
        songs = null
        load(MusicTab.SONGS)
    }

    /** Loads a view's list (again). */
    fun load(t: MusicTab = tab) {
        scope.launch {
            error = null
            when (t) {
                MusicTab.ALBUMS -> attempt { api.musicAlbums(lib, albumSort) }.let { (r, e) -> albums = r?.albums.orEmpty(); error = e }
                MusicTab.ARTISTS -> attempt { api.musicArtists(lib) }.let { (r, e) -> artists = r?.artists.orEmpty(); error = e }
                MusicTab.GENRES -> attempt { api.musicGenres(lib) }.let { (r, e) -> genres = r?.genres.orEmpty(); error = e }
                MusicTab.SONGS -> attempt { api.musicSongs(lib, songSort, 0, 2000) }.let { (r, e) ->
                    songs = r?.tracks.orEmpty(); songsTotal = r?.total ?: 0; error = e
                }
                MusicTab.PLAYLISTS -> loadPlaylists()
            }
        }
    }

    private suspend fun loadPlaylists() {
        val (r, e) = attempt { api.musicPlaylists() }
        playlists = r?.playlists.orEmpty()
        error = e
    }

    // ---- Pages ----

    private fun open(p: MusicPage) {
        pages.add(p)
        reload(p)
    }

    fun openAlbum(id: String) = open(MusicPage.Album(id))
    fun openArtist(id: String) = open(MusicPage.Artist(id))
    fun openGenre(g: MusicGenre) = open(MusicPage.Genre(g))
    fun openPlaylist(id: Long) = open(MusicPage.Playlist(id))

    /** An album's artist's page (now playing's Go to artist: a track knows its album, not its artist's ID). */
    fun openArtistOfAlbum(albumId: String) {
        scope.launch {
            val (r, e) = attempt { api.musicAlbum(lib, albumId) }
            val id = r?.album?.artistId
            if (!id.isNullOrEmpty()) openArtist(id) else error = e ?: "No artist"
        }
    }

    /** Closes the page on top; false when there's none. */
    fun back(): Boolean {
        if (pages.isEmpty()) return false
        pages.removeAt(pages.size - 1)
        return true
    }

    fun reload(p: MusicPage) {
        scope.launch {
            when (p) {
                is MusicPage.Album -> attempt { api.musicAlbum(lib, p.id) }.let { (r, e) -> p.data = r; error = e }
                is MusicPage.Artist -> attempt { api.musicArtist(lib, p.id) }.let { (r, e) -> p.data = r; error = e }
                is MusicPage.Genre -> attempt { api.musicAlbums(lib, "artist", genre = p.genre.id) }.let { (r, e) -> p.albums = r?.albums.orEmpty(); error = e }
                is MusicPage.Playlist -> attempt { api.musicPlaylist(p.id) }.let { (r, e) -> p.data = r; error = e }
            }
        }
    }

    // ---- Playing ----

    fun play(tracks: List<MusicTrack>, start: Int = 0) = MusicPlayer.play(context, repo, lib, tracks, start)
    fun shuffle(tracks: List<MusicTrack>) = MusicPlayer.shuffle(context, repo, lib, tracks)
    fun playNext(tracks: List<MusicTrack>) { MusicPlayer.playNext(context, repo, lib, tracks); notice = "Playing next" }
    fun addToQueue(tracks: List<MusicTrack>) { MusicPlayer.addToQueue(context, repo, lib, tracks); notice = "Added to the queue" }

    /** An album's tracks, then [then] with them (an album's menu: play, queue, add to a playlist). */
    fun withAlbumTracks(album: MusicAlbum, then: (List<MusicTrack>) -> Unit) {
        scope.launch {
            val (r, e) = attempt { api.musicAlbum(lib, album.id) }
            if (r != null) then(r.tracks.orEmpty()) else error = e
        }
    }

    /** Shuffles the library, an artist ("artist"), a genre ("genre") or an album: the server picks up to 200. */
    fun shuffleFrom(scopeName: String? = null, id: String? = null) {
        scope.launch {
            val (r, e) = attempt { api.musicShuffle(lib, scopeName, id, 200) }
            val tracks = r?.tracks.orEmpty()
            if (tracks.isNotEmpty()) play(tracks) else error = e ?: "Nothing to play"
        }
    }

    // ---- Downloads (phone; docs/MUSIC.md, Phase 7) ----

    /** An album, artist or playlist waiting for its download's quality: its group and how to get its tracks. */
    class DownloadAsk(val group: MusicDownloadGroup, val tracks: suspend () -> Pair<List<MusicTrack>?, String?>)

    /** The download whose quality is being chosen (the dialog shows while it's set). */
    var downloadAsk by mutableStateOf<DownloadAsk?>(null)

    /** The account the server is used as: downloads are each account's own. */
    val account: String? get() = com.vargon.weirdstreamer.downloads.DownloadStore.accountOf(repo.address)

    private fun group(id: String, kind: String, name: String, detail: String, library: String?, cover: String?) =
        MusicDownloadGroup(id, repo.address, account, kind, name, detail, library, cover, paths = emptyList(), quality = "")

    fun albumGroup(a: MusicAlbum) = group("album:$lib:${a.id}", "album", a.title, a.artist, lib, a.cover)
    fun artistGroup(a: MusicArtist) = group("artist:$lib:${a.id}", "artist", a.name, "Artist", lib, a.cover)
    fun playlistGroup(p: MusicPlaylist) = group("playlist:${p.id}", "playlist", p.name, "Playlist", null, p.covers?.firstOrNull())

    fun askDownload(a: MusicAlbum, tracks: List<MusicTrack>? = null) {
        downloadAsk = DownloadAsk(albumGroup(a)) {
            if (tracks != null) tracks to null else attempt { api.musicAlbum(lib, a.id) }.let { (r, e) -> r?.tracks to e }
        }
    }

    fun askDownload(a: MusicArtist) {
        downloadAsk = DownloadAsk(artistGroup(a)) { artistTracks(a.id) }
    }

    fun askDownload(p: MusicPlaylist, tracks: List<MusicTrack>? = null) {
        downloadAsk = DownloadAsk(playlistGroup(p)) {
            if (tracks != null) tracks to null else attempt { api.musicPlaylist(p.id) }.let { (r, e) -> r?.tracks to e }
        }
    }

    // An artist's albums' tracks, album after album
    private suspend fun artistTracks(id: String): Pair<List<MusicTrack>?, String?> {
        val (artist, e) = attempt { api.musicArtist(lib, id) }
        if (artist == null) return null to e
        val all = mutableListOf<MusicTrack>()
        for (a in artist.albums.orEmpty()) {
            val (page, e2) = attempt { api.musicAlbum(lib, a.id) }
            if (page == null) return null to e2
            all += page.tracks.orEmpty()
        }
        return all to null
    }

    /** Downloads what [ask] names at [quality] ("original" or an AAC bitrate). */
    fun download(ask: DownloadAsk, quality: String) {
        downloadAsk = null
        MusicDownloads.lastQuality = quality
        scope.launch {
            val (tracks, e) = ask.tracks()
            if (tracks == null) { error = e ?: "Couldn't list its songs"; return@launch }
            MusicDownloads.add(ask.group.copy(quality = quality), tracks) { MusicPlayer.queryFor(it, quality) }
            MusicDownloadWorker.schedule(context)
            notice = "Downloading ${ask.group.name}"
        }
    }

    // ---- Playlists ----

    private fun encode(path: String) = Base64.encodeToString(path.toByteArray(), Base64.NO_WRAP)

    /** The playlists to add to (loaded for the Add to playlist dialog). */
    fun loadPlaylistsForPicker() {
        scope.launch { loadPlaylists() }
    }

    fun createPlaylist(name: String, tracks: List<MusicTrack> = emptyList(), open: Boolean = false) {
        scope.launch {
            val (r, e) = attempt { api.createPlaylist(PlaylistCreate(name.trim(), "", tracks.map { encode(it.path) })) }
            if (r == null) { error = e; return@launch }
            notice = if (tracks.isEmpty()) "Made $name" else "Added to $name"
            loadPlaylists()
            if (open) openPlaylist(r.id)
        }
    }

    fun addToPlaylist(playlist: MusicPlaylist, tracks: List<MusicTrack>) {
        scope.launch {
            val (_, e) = attempt { api.changePlaylist(PlaylistChange(playlist.id, add = tracks.map { encode(it.path) })) }
            if (e != null) { error = e; return@launch }
            notice = "Added to ${playlist.name}"
            loadPlaylists()
            pages.filterIsInstance<MusicPage.Playlist>().filter { it.id == playlist.id }.forEach { reload(it) }
        }
    }

    fun renamePlaylist(p: MusicPage.Playlist, name: String, description: String? = null) =
        changePlaylist(p, PlaylistChange(p.id, name = name.trim(), description = description))

    /** Keeps the tracks in [order] (positions in the playlist now): reorders and removes. */
    fun reorderPlaylist(p: MusicPage.Playlist, order: List<Int>) = changePlaylist(p, PlaylistChange(p.id, order = order))

    fun removeFromPlaylist(p: MusicPage.Playlist, index: Int) {
        val n = p.data?.tracks?.size ?: return
        reorderPlaylist(p, (0 until n).filter { it != index })
    }

    fun movePlaylistTrack(p: MusicPage.Playlist, from: Int, to: Int) {
        val n = p.data?.tracks?.size ?: return
        if (to !in 0 until n) return
        val order = (0 until n).toMutableList()
        order.add(to, order.removeAt(from))
        reorderPlaylist(p, order)
    }

    private fun changePlaylist(p: MusicPage.Playlist, change: PlaylistChange) {
        scope.launch {
            val (_, e) = attempt { api.changePlaylist(change) }
            if (e != null) error = e
            reload(p)
            loadPlaylists()
        }
    }

    fun deletePlaylist(p: MusicPage.Playlist) {
        scope.launch {
            val (_, e) = attempt { api.deletePlaylist(p.id) }
            if (e != null) { error = e; return@launch }
            pages.remove(p)
            loadPlaylists()
        }
    }

    /** After a match was fixed: the album's page and the lists show the new names and cover. */
    fun matchChanged(newAlbumId: String?) {
        val old = fixing?.id
        fixing = null
        albums = null
        load(tab)
        if (tab != MusicTab.ALBUMS) albums = null
        pages.forEachIndexed { i, p ->
            if (p is MusicPage.Album && p.id == old && newAlbumId != null && newAlbumId != old) {
                pages[i] = MusicPage.Album(newAlbumId).also { reload(it) }
            } else reload(p)
        }
    }
}

/** "3:07", "1:02:45". */
fun musicTime(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** "12 songs · 48 min". */
fun musicLength(tracks: Int, seconds: Double): String {
    val min = (seconds / 60).toInt()
    val length = if (min >= 60) "${min / 60} hr ${min % 60} min" else "$min min"
    return "$tracks song${if (tracks == 1) "" else "s"} · $length"
}
