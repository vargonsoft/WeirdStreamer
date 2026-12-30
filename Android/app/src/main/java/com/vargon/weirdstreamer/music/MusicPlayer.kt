package com.vargon.weirdstreamer.music

import android.content.ComponentName
import android.content.Context
import android.media.MediaCodecList
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.vargon.weirdstreamer.api.models.MusicPlayed
import com.vargon.weirdstreamer.api.models.MusicTrack
import com.vargon.weirdstreamer.repository.ServerRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The music queue, as the app sees it (docs/MUSIC.md, Clients): [MusicService]'s player through a
 * MediaController, with Compose state for the screens. Its playlist is the queue in [queue]'s order (shuffle
 * reorders the queue, as the web does, so the queue shows what plays next).
 *
 * A track plays as it is where the device decodes its codec; otherwise (or at a lower quality, [quality]) it's
 * a transcode, which can't seek past what has arrived: seeking in one restarts it there (`start=`), and
 * [Entry.offset] is where in the track it starts.
 */
object MusicPlayer {
    /**
     * A track in the queue. [key] is its place's own (a track can be queued twice). [query] is the stream's
     * conversion ("" plays the original), chosen when it's queued and changed when the original fails.
     */
    class Entry(val key: Long, val track: MusicTrack, var query: String, var offset: Double = 0.0, val local: java.io.File? = null) {
        val transcoded: Boolean get() = local == null && query.isNotEmpty()
    }

    var queue by mutableStateOf<List<Entry>>(emptyList())
        private set
    var index by mutableIntStateOf(-1)
        private set
    var playing by mutableStateOf(false)
        private set
    /** Seconds into the current track. */
    var position by mutableDoubleStateOf(0.0)
        private set
    var buffering by mutableStateOf(false)
        private set
    var shuffled by mutableStateOf(false)
        private set
    /** Player.REPEAT_MODE_OFF, _ALL or _ONE. */
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)
        private set
    /** The library the queue was started from (Go to album and artist open there). */
    var libraryId by mutableStateOf<String?>(null)
        private set
    /** The now-playing screen is open. */
    var nowPlayingOpen by mutableStateOf(false)
    /** A failure to show (a track that wouldn't play). */
    var error by mutableStateOf<String?>(null)

    val current: Entry? get() = queue.getOrNull(index)

    /** What plays once the queue has played to its end (My Playlist's next video): a new queue or a stop drops it. */
    var then: (() -> Unit)? = null
    /** Told a track's client path once it counts as played (which takes it off My Playlist). */
    var onPlayed: ((String) -> Unit)? = null

    /** The server the queue plays from. */
    var server: ServerRepository? = null
        private set
    private var controller: MediaController? = null
    private var connecting = false
    private val pending = mutableListOf<(MediaController) -> Unit>()
    private var unshuffled: List<Entry>? = null
    private var nextKey = 1L
    private var reported = mutableSetOf<Long>()
    private val retried = mutableSetOf<Long>() // entries whose original failed, tried converted
    private var lastKey: Long? = null // the entry the player was on
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var ticker: Job? = null
    private lateinit var appContext: Context

    // ---- Quality and what plays as it is ----

    /** "original", or an AAC bitrate ("256k", "128k"): this device's choice (Settings). */
    fun quality(context: Context): String =
        context.getSharedPreferences("music", Context.MODE_PRIVATE).getString("quality", "original") ?: "original"

    fun setQuality(context: Context, value: String) {
        context.getSharedPreferences("music", Context.MODE_PRIVATE).edit().putString("quality", value).apply()
    }

    private val decoders: Set<String> by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
            .flatMap { it.supportedTypes.toList() }.map { it.lowercase() }.toSet()
    }

    // ffprobe's codec names this device plays as they are (ExoPlayer reads them; a MediaCodec decodes them)
    private fun playsAsIs(codec: String): Boolean = when (codec) {
        "" -> true // not known (a folder's file): tried
        "mp3" -> true
        "aac" -> true
        "flac" -> true
        "opus" -> true
        "vorbis" -> true
        "pcm_s16le", "pcm_s24le", "pcm_u8", "pcm_f32le", "pcm_s32le" -> true
        "alac" -> "audio/alac" in decoders
        "ac3" -> "audio/ac3" in decoders
        "eac3" -> "audio/eac3" in decoders
        else -> false
    }

    private fun lossless(codec: String) = codec in setOf("flac", "alac", "ape", "wavpack", "tta", "cdda", "mlp", "truehd") ||
        codec.startsWith("pcm_") || codec.startsWith("dsd_")

    /** The stream's query for a track: "" for the original. */
    private fun transcodeQuery(t: MusicTrack): String = queryFor(t, quality(appContext))

    /** The stream's query for a track at quality [q] ("original" or an AAC bitrate): "" for the original. Downloads too. */
    fun queryFor(t: MusicTrack, q: String): String {
        return when {
            q != "original" -> "&audiocodec=aac&bitrate=$q"
            playsAsIs(t.codec) -> ""
            lossless(t.codec) -> "&audiocodec=flac" // a CD image's track, ALAC, WavPack, DSD…
            else -> "&audiocodec=aac&bitrate=256k" // WMA…
        }
    }

    /** The conversion for a track whose original wouldn't play: by its codec, else its name's extension. */
    private fun fallback(t: MusicTrack): String {
        val ext = t.path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        val lossless = lossless(t.codec) ||
            (t.codec.isEmpty() && ext in setOf("flac", "wav", "aif", "aiff", "ape", "wv", "tta", "dsf", "dff", "m4a", "alac"))
        return if (lossless) "&audiocodec=flac" else "&audiocodec=aac&bitrate=256k"
    }

    private fun encode(path: String) = Base64.encodeToString(path.toByteArray(), Base64.NO_WRAP)

    private fun mediaItem(e: Entry): MediaItem {
        val repo = server
        val t = e.track
        var url = repo?.absoluteUrl("/api/media/stream?path=${Uri.encode(encode(t.path))}&auto-transcode=0") ?: ""
        url += e.query
        if (e.transcoded && e.offset > 0) url += "&start=" + String.format(java.util.Locale.US, "%.3f", e.offset)
        // A downloaded track plays from its file, with its download's cover (offline too)
        val local = e.local?.takeIf { it.exists() }
        if (local != null) url = Uri.fromFile(local).toString()
        val cover = (if (local != null) repo?.let { MusicDownloads.localCover(it.address, account(it), t.path) } else null)
            ?.let { Uri.fromFile(it).toString() }
            ?: t.cover?.let { repo?.absoluteUrl(com.vargon.weirdstreamer.api.models.sizedCover(it, 600)) }
        return MediaItem.Builder()
            .setMediaId(e.key.toString())
            .setUri(url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artist)
                    .setAlbumTitle(t.album)
                    .setArtworkUri(cover?.let { Uri.parse(it) })
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build()
            )
            .build()
    }

    private fun entries(tracks: List<MusicTrack>, repo: ServerRepository): List<Entry> {
        MusicDownloads.init(appContext)
        val account = account(repo)
        return tracks.filter { !it.missing }.map {
            Entry(nextKey++, it, query = transcodeQuery(it), local = MusicDownloads.localFile(repo.address, account, it.path))
        }
    }

    // The account the queue's server is used as (downloads are each account's own)
    private fun account(repo: ServerRepository) = com.vargon.weirdstreamer.downloads.DownloadStore.accountOf(repo.address)

    // ---- The controller ----

    /** Connects to the service (once); [then] runs with the controller. */
    private fun withController(then: (MediaController) -> Unit) {
        controller?.let { then(it); return }
        pending += then
        if (connecting) return
        connecting = true
        val token = SessionToken(appContext, ComponentName(appContext, MusicService::class.java))
        val future = MediaController.Builder(appContext, token).buildAsync()
        future.addListener({
            connecting = false
            val c = runCatching { future.get() }.getOrNull()
            if (c == null) {
                pending.clear()
                error = "The music player didn't start"
                return@addListener
            }
            controller = c
            c.addListener(listener)
            pending.toList().forEach { it(c) }
            pending.clear()
            sync(c)
        }, MoreExecutors.directExecutor())
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            sync(player)
        }

        override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return // a seek's new item, a reorder
            val c = controller ?: return
            val key = item?.mediaId?.toLongOrNull()
            // A converted track sought in starts from its beginning when it plays again
            val left = queue.firstOrNull { it.key == lastKey }
            val again = reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            val reset = if (again) queue.firstOrNull { it.key == key } else left?.takeIf { it.key != key }
            if (reset != null && reset.offset > 0) {
                reset.offset = 0.0
                val i = queue.indexOf(reset)
                if (i in 0 until c.mediaItemCount) c.replaceMediaItem(i, mediaItem(reset))
            }
            lastKey = key
            key?.let { reported -= it } // each listen counts
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state != Player.STATE_ENDED) return
            val next = then ?: return
            stop()
            next()
        }

        override fun onPlayerError(e: androidx.media3.common.PlaybackException) {
            val c = controller ?: return
            val now = current
            // An original that won't play is tried once converted (a folder's WMA or APE, whose codec isn't known)
            if (now != null && !now.transcoded && retried.add(now.key) && index in 0 until c.mediaItemCount) {
                now.query = fallback(now.track)
                c.replaceMediaItem(index, mediaItem(now))
                c.prepare()
                c.play()
                return
            }
            error = "Couldn't play ${now?.track?.title ?: "the track"}: ${e.errorCodeName}"
            // Go on with the next one, as a CD player skips a bad track
            if (c.hasNextMediaItem()) {
                c.seekToNextMediaItem()
                c.prepare()
                c.play()
            }
        }
    }

    private fun sync(p: Player) {
        val id = p.currentMediaItem?.mediaId?.toLongOrNull()
        index = queue.indexOfFirst { it.key == id }
        playing = p.isPlaying
        buffering = p.playbackState == Player.STATE_BUFFERING
        repeat = p.repeatMode
        updatePosition(p)
        if (p.mediaItemCount == 0 && queue.isNotEmpty()) { // stopped from the notification
            queue = emptyList()
            index = -1
        }
        if (queue.isNotEmpty() && ticker?.isActive != true) startTicker()
    }

    private fun updatePosition(p: Player) {
        val e = current ?: run { position = 0.0; return }
        position = (if (e.transcoded) e.offset else 0.0) + p.currentPosition / 1000.0
    }

    // Position every half second; a play counts once half the track (or 4 minutes) has played
    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive && queue.isNotEmpty()) {
                controller?.let { updatePosition(it) }
                val e = current
                if (e != null && playing && e.key !in reported) {
                    val length = e.track.duration
                    if (length > 0 && position >= minOf(length / 2, 240.0)) {
                        reported += e.key
                        val repo = server
                        val track = e.track.path
                        if (repo != null) launch(Dispatchers.IO) {
                            try {
                                repo.api.musicPlayed(MusicPlayed(encode(track)))
                                scope.launch { onPlayed?.invoke(track) }
                            } catch (_: java.io.IOException) {
                                // Offline (a download playing): sent once the server can be reached
                                MusicDownloads.addPlay(MusicPendingPlay(repo.address, account(repo), track))
                                MusicDownloadWorker.sendPlays(appContext)
                            }
                        }
                    }
                }
                delay(500)
            }
        }
    }

    // ---- What the screens do ----

    /** Plays [tracks] from [start], replacing the queue. */
    fun play(context: Context, repo: ServerRepository, library: String?, tracks: List<MusicTrack>, start: Int = 0) {
        appContext = context.applicationContext
        val list = entries(tracks, repo)
        if (list.isEmpty()) return
        val first = tracks.getOrNull(start)?.let { t -> list.indexOfFirst { it.track === t } }?.takeIf { it >= 0 } ?: 0
        server = repo
        then = null
        libraryId = library
        unshuffled = null
        shuffled = false
        reported.clear()
        retried.clear()
        lastKey = list[first].key
        queue = list
        index = first
        error = null
        withController { c ->
            c.setMediaItems(list.map { mediaItem(it) }, first, 0)
            c.prepare()
            c.play()
        }
    }

    /** Plays [tracks] in a random order. */
    fun shuffle(context: Context, repo: ServerRepository, library: String?, tracks: List<MusicTrack>) {
        play(context, repo, library, tracks.shuffled())
    }

    /** Puts [tracks] after the current one (else plays them). */
    fun playNext(context: Context, repo: ServerRepository, library: String?, tracks: List<MusicTrack>) {
        insert(context, repo, library, tracks, next = true)
    }

    /** Adds [tracks] at the end of the queue (else plays them). */
    fun addToQueue(context: Context, repo: ServerRepository, library: String?, tracks: List<MusicTrack>) {
        insert(context, repo, library, tracks, next = false)
    }

    private fun insert(context: Context, repo: ServerRepository, library: String?, tracks: List<MusicTrack>, next: Boolean) {
        appContext = context.applicationContext
        // Another server or account starts a new queue (its sign-in and play reports are the queue's)
        if (queue.isEmpty() || server?.absoluteUrl("/") != repo.absoluteUrl("/") || server?.signedInAs()?.first != repo.signedInAs().first) {
            play(context, repo, library, tracks)
            return
        }
        val list = entries(tracks, repo)
        if (list.isEmpty()) return
        val at = if (next) index + 1 else queue.size
        queue = queue.take(at) + list + queue.drop(at)
        unshuffled = unshuffled?.let { if (next) it + list else it + list }
        withController { c -> c.addMediaItems(at, list.map { mediaItem(it) }) }
    }

    fun toggle() {
        withController { c ->
            if (c.isPlaying) c.pause() else {
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition(0)
                c.play()
            }
        }
    }

    fun pause() {
        controller?.takeIf { it.isPlaying }?.pause()
    }

    fun next() = withController { c -> if (c.hasNextMediaItem()) c.seekToNextMediaItem() }

    /** The track before, or this one from its start when it's past 3 seconds. */
    fun previous() = withController { c ->
        if (position > 3 || !c.hasPreviousMediaItem()) seekTo(0.0) else c.seekToPreviousMediaItem()
    }

    /** Plays the queue's track at [i]. */
    fun skipTo(i: Int) = withController { c ->
        if (i in queue.indices) {
            c.seekToDefaultPosition(i)
            c.play()
        }
    }

    /** Seconds into the current track. A transcode starts again there. */
    fun seekTo(seconds: Double) = withController { c ->
        val e = current ?: return@withController
        val at = seconds.coerceIn(0.0, maxOf(0.0, e.track.duration - 1))
        if (!e.transcoded) {
            c.seekTo((at * 1000).toLong())
            return@withController
        }
        e.offset = at
        val i = index
        c.replaceMediaItem(i, mediaItem(e))
        c.seekTo(i, 0)
        position = at
    }

    fun cycleRepeat() = withController { c ->
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** Shuffles the queue after the current track (it goes first), or puts it back in its order. */
    fun toggleShuffle() = withController { c ->
        val now = current ?: return@withController
        if (!shuffled) {
            unshuffled = queue
            val rest = queue.filter { it !== now }.shuffled()
            reorder(c, listOf(now) + rest, now)
            shuffled = true
        } else {
            val order = unshuffled?.filter { e -> queue.any { it.key == e.key } }.orEmpty()
            val added = queue.filter { e -> order.none { it.key == e.key } }
            reorder(c, order + added, now)
            unshuffled = null
            shuffled = false
        }
    }

    // Puts the queue in [order] around the current track [now], which keeps playing
    private fun reorder(c: MediaController, order: List<Entry>, now: Entry) {
        val i = queue.indexOf(now)
        val j = order.indexOf(now)
        if (i < 0 || j < 0) return
        c.removeMediaItems(i + 1, queue.size)
        c.removeMediaItems(0, i)
        c.addMediaItems(0, order.take(j).map { mediaItem(it) })
        c.addMediaItems(j + 1, order.drop(j + 1).map { mediaItem(it) })
        queue = order
        index = j
    }

    /** Moves the queue's track at [from] to [to]. */
    fun move(from: Int, to: Int) {
        if (from !in queue.indices || to !in queue.indices || from == to) return
        val list = queue.toMutableList()
        list.add(to, list.removeAt(from))
        queue = list
        index = queue.indexOfFirst { it.key == controller?.currentMediaItem?.mediaId?.toLongOrNull() }
        controller?.moveMediaItem(from, to)
    }

    /** Takes the queue's track at [i] out (the current one: the next plays). */
    fun remove(i: Int) {
        if (i !in queue.indices) return
        val gone = queue[i]
        queue = queue.filterIndexed { j, _ -> j != i }
        unshuffled = unshuffled?.filter { it.key != gone.key }
        controller?.removeMediaItem(i)
        if (queue.isEmpty()) stop()
    }

    /** Empties the queue after the current track. */
    fun clearAfterCurrent() {
        val i = index
        if (i < 0 || i >= queue.size - 1) return
        val keep = queue.take(i + 1)
        controller?.removeMediaItems(i + 1, queue.size)
        queue = keep
        unshuffled = unshuffled?.filter { e -> keep.any { it.key == e.key } }
    }

    /** Stops and empties the queue (the notification goes). */
    fun stop() {
        then = null
        controller?.run {
            stop()
            clearMediaItems()
        }
        queue = emptyList()
        index = -1
        playing = false
        position = 0.0
        unshuffled = null
        shuffled = false
        nowPlayingOpen = false
        ticker?.cancel()
    }
}
