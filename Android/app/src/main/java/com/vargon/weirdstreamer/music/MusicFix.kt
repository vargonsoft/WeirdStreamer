package com.vargon.weirdstreamer.music

import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vargon.weirdstreamer.api.models.MusicAlbum
import com.vargon.weirdstreamer.api.models.MusicCoverChoice
import com.vargon.weirdstreamer.api.models.MusicMatchInfo
import com.vargon.weirdstreamer.api.models.MusicMatchSave
import com.vargon.weirdstreamer.api.models.MusicPlaylist
import com.vargon.weirdstreamer.api.models.MusicRelease
import com.vargon.weirdstreamer.api.models.MusicTrack
import com.vargon.weirdstreamer.api.models.PlaylistChange
import com.vargon.weirdstreamer.api.models.PlaylistCreate
import com.vargon.weirdstreamer.repository.ServerRepository
import com.vargon.weirdstreamer.ui.components.attempt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Adding to playlists, from anywhere a track is (the pages, now playing, the queue). */
object MusicPlaylists {
    private val scope = MainScope()

    private fun encode(path: String) = Base64.encodeToString(path.toByteArray(), Base64.NO_WRAP)

    fun list(repo: ServerRepository, then: (List<MusicPlaylist>?, String?) -> Unit) {
        scope.launch {
            val (r, e) = attempt { repo.api.musicPlaylists() }
            then(r?.playlists, e)
        }
    }

    /** Adds [tracks] to [playlist]; [then] gets the message to show. */
    fun add(repo: ServerRepository, playlist: MusicPlaylist, tracks: List<MusicTrack>, then: (String) -> Unit) {
        scope.launch {
            val (_, e) = attempt { repo.api.changePlaylist(PlaylistChange(playlist.id, add = tracks.map { encode(it.path) })) }
            then(e ?: "Added to ${playlist.name}")
        }
    }

    /** Makes a playlist of [tracks]. */
    fun create(repo: ServerRepository, name: String, tracks: List<MusicTrack>, then: (String) -> Unit) {
        scope.launch {
            val (r, e) = attempt { repo.api.createPlaylist(PlaylistCreate(name.trim(), "", tracks.map { encode(it.path) })) }
            then(if (r != null) "Saved as ${name.trim()}" else e ?: "Couldn't make the playlist")
        }
    }
}

/**
 * Fixing an album's MusicBrainz match (admins; the web's openMusicFix): its match and tags, a search by album
 * and artist or by fingerprint, a release's other editions, and its covers. [onChanged] gets the album's ID
 * after a change (it changes when the match changes the album's name).
 */
class MusicFix(val repo: ServerRepository, val lib: String, val album: MusicAlbum, private val onChanged: (String?) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val api get() = repo.api

    var info by mutableStateOf<MusicMatchInfo?>(null)
        private set
    var albumQuery by mutableStateOf(album.title)
    var artistQuery by mutableStateOf(album.artist)
    /** Releases found, and what they are ("Search results", "Other editions"). */
    var results by mutableStateOf<List<MusicRelease>?>(null)
        private set
    var resultsTitle by mutableStateOf("")
        private set
    /** The matched release's pictures, to choose its cover. */
    var covers by mutableStateOf<List<MusicCoverChoice>?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    init {
        scope.launch {
            val (r, e) = attempt { api.musicMatch(lib, album.id) }
            info = r
            error = e
            r?.let {
                if (it.searchAlbum.isNotEmpty()) albumQuery = it.searchAlbum
                if (it.searchArtist.isNotEmpty()) artistQuery = it.searchArtist
            }
        }
    }

    fun close() = scope.cancel()

    private fun releases(title: String, call: suspend () -> retrofit2.Response<com.vargon.weirdstreamer.api.models.MusicReleaseList>) {
        scope.launch {
            busy = true
            error = null
            covers = null
            val (r, e) = attempt { call() }
            busy = false
            if (r == null) { error = e; return@launch }
            results = r.releases.orEmpty()
            resultsTitle = title
        }
    }

    fun search() = releases("Search results") { api.musicMatchSearch(lib, album.id, albumQuery.trim(), artistQuery.trim()) }
    fun fingerprint() = releases("By fingerprint") { api.musicMatchFingerprint(lib, album.id) }
    fun editions(r: MusicRelease) = releases("Other editions of ${r.title}") { api.musicMatchGroup(lib, album.id, r.groupId ?: "") }

    fun loadCovers() {
        val release = info?.match?.release ?: return
        scope.launch {
            busy = true
            error = null
            val (r, e) = attempt { api.musicMatchCovers(lib, album.id, release.id) }
            busy = false
            if (r == null) error = e else covers = r.covers.orEmpty()
        }
    }

    /** Saves: "release" (with [release]), "cover" (with [cover]), "tags", "none" or "reset". */
    fun save(action: String, release: String = "", cover: String = "") {
        scope.launch {
            busy = true
            error = null
            val (r, e) = attempt { api.saveMusicMatch(MusicMatchSave(lib, album.id, action, release, cover)) }
            busy = false
            if (r == null) { error = e; return@launch }
            close()
            onChanged(r.albumId.ifEmpty { null })
        }
    }
}
