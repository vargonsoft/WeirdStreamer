package com.vargon.weirdstreamer.ui.components

import android.os.Handler
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.ClippingMediaPeriod
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.upstream.Allocator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.delay

/*
 * Changing a video's size without a break (Bandwidth.kt decides when): the stream that plays gets an end some seconds
 * ahead, and the new one, which starts right there, is the playlist's next item. ExoPlayer loads it while the first
 * plays on and goes over to it with the same decoder, as it does between the songs of an album.
 */

/** A stream to go over to: transcodeModes' [mode] as [plan] says (null: the original), asked to start at [askMs] and
 *  beginning at [beginsMs] of the file (they differ when it starts at a keyframe). */
@OptIn(UnstableApi::class)
class StreamSwitch(val up: Boolean, val mode: Int, val plan: StreamChoice.Plan?, val url: String, val askMs: Long, val beginsMs: Long,
                   val original: Boolean = plan == null, val guide: GuideStream? = null, // guide: the Guide's, which has no plan
                   val rate: Long = 0, // the bits a second it takes, 0 not known
                   val sound: Long = 0, // what the file's Dolby track takes where a small size keeps it (dolbyRate)
                   val again: Boolean = false) // the same stream further on, for one the server lost: nothing else changes

/** A player's streams of one video: [play] starts one, [queue] has the next follow it without a break. [keeps]: the player
 *  keeps what it played for a while (KeepingPeriod), so [holds] can tell what a skip needn't ask the server for. */
@OptIn(UnstableApi::class)
class SeamlessStreams(val player: ExoPlayer, private val sources: MediaSource.Factory, private val keeps: Boolean = false,
                      val connections: StreamConnections? = null) {
    private var current: EndableSource? = null
    private var next: EndableSource? = null

    /** The stream that follows the one playing; null: none. */
    var pending: StreamSwitch? = null
        private set

    /** The last stream that took over. */
    var last: StreamSwitch? = null
        private set

    private val failed = mutableSetOf<String>() // the streams that can't load any more, by URL

    init {
        HangWatch(player) { again }
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onLoadError(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData,
                                     error: java.io.IOException, wasCanceled: Boolean) {
                if (wasCanceled) failed.add(loadEventInfo.dataSpec.uri.toString()) // it isn't tried again
            }
        })
    }

    /** Plays the server's stream anew from where the player is; null while the file itself plays. */
    internal var again: (() -> Unit)? = null

    /** Whether the rest of the stream playing is lost (the server restarted, or dropped it) while the player still has some. */
    val lost: Boolean get() = pending == null && player.playbackState == androidx.media3.common.Player.STATE_READY &&
        player.currentMediaItem?.localConfiguration?.uri.toString() in failed

    /** Whether the stream queued failed to load. */
    val pendingLost: Boolean get() = pending?.let { it.url in failed } == true

    /** Has the stream playing, lost, go on where what has arrived of it ends, without a break: [url] gives it from a place
     *  in the file. [copies]: it copies the video, so it starts at a keyframe. False when it can't now: the server doesn't
     *  answer yet, or too little is left to play. */
    suspend fun goOnFromServer(choice: StreamChoice?, offsetMs: Long, copies: Boolean, mode: Int, rate: Long, sound: Long,
                               url: (Long) -> String): Boolean {
        val c = choice ?: return false
        return goOver(offsetMs) { position, buffered ->
            val ask = SwitchPoint.down(position(), buffered()) ?: return@goOver null
            val keyframe = c.keyframeBefore(ask) ?: return@goOver null // asked for either way: it tells that the server is there
            StreamSwitch(false, mode, null, url(ask), ask, if (copies) keyframe else ask, original = false, rate = rate, sound = sound, again = true)
        }
    }

    private fun item(url: String, id: String) =
        MediaItem.Builder().setUri(url).apply { if (id.isNotEmpty()) setMediaId(id) }.build()

    /** Has the player hold nothing. */
    fun stop() {
        pending = null
        next = null
        current = null
        failed.clear()
        player.stop()
        player.clearMediaItems()
    }

    /** Plays [url] from [startMs] in place of what the player has, as the media item [id] (the Guide's). */
    fun play(url: String, startMs: Long = 0, id: String = "") {
        pending = null
        next = null
        failed.clear()
        val source = EndableSource(sources.createMediaSource(item(url, id)), 0, keeps)
        current = source
        player.setMediaSource(source, startMs)
    }

    private var finding = false

    /**
     * Has the stream of mode [mode] take over ahead of what plays, going [up] or down. [offsetMs] is where the stream
     * playing starts in the file; [url] gives the new one's URL (a null plan: the original's). Returns false when it
     * can't be done without a break: too little video in hand, or no keyframe near enough.
     */
    suspend fun goOver(context: android.content.Context, choice: StreamChoice?, mode: Int, up: Boolean, mayCopy: Boolean, offsetMs: Long,
                       url: (StreamChoice.Plan?, Long) -> String): Boolean {
        val c = choice ?: return false
        return goOver(offsetMs) { position, buffered ->
            val original = transcodeModes[mode].isOriginal
            if (original && !c.originalJoins()) return@goOver null
            val plan = if (original) null else c.plan(context, transcodeModes[mode], mayCopy)
            val (ask, begins) = (if (up) SwitchPoint.up(c, position(), original || plan?.copiesVideo == true)
                else SwitchPoint.down(position(), buffered())?.let { it to it }) ?: return@goOver null
            StreamSwitch(up, mode, plan, url(plan, ask), ask, begins,
                rate = if (original || plan?.copiesVideo == true) c.fileRate else transcodeModes[mode].takes(c.sound(context)), sound = c.sound(context))
        }
    }

    /** Has the stream that [find] gives take over; it's told where the player is and up to where video has arrived (the
     *  file's times), and gives null when there's none. */
    suspend fun goOver(offsetMs: Long, find: suspend (position: () -> Long, buffered: () -> Long) -> StreamSwitch?): Boolean {
        if (pending != null || finding) return true
        if (player.playbackState != androidx.media3.common.Player.STATE_READY) return false
        finding = true
        try {
            val playing = current
            val position = { player.currentPosition + offsetMs }
            val switch = find(position) { player.bufferedPosition + offsetMs }
            // finding it took a moment: the player may have moved on
            if (switch == null || current !== playing || switch.beginsMs - position() < (if (switch.up) SwitchPoint.LOAD_MS - 1_000 else SwitchPoint.LEAST_MS / 2)) return false
            queue(switch, switch.beginsMs - offsetMs)
            return true
        } finally {
            finding = false
        }
    }

    /** Ends the stream playing at [endMs] (its own time), where [switch] goes on. */
    private fun queue(switch: StreamSwitch, endMs: Long) {
        val playing = current ?: return
        Log.i("SeamlessStreams", "To ${transcodeModes[switch.mode].name} at ${switch.beginsMs} ms, playing ${endMs - player.currentPosition} ms before it")
        // an original keeps the file's time and starts partway; a millisecond on, to be past its keyframe's own time
        val startUs = if (switch.original) (switch.beginsMs + 1) * 1000 else 0
        val source = EndableSource(sources.createMediaSource(item(switch.url, switch.guide?.key.orEmpty())), startUs, keeps)
        failed.remove(switch.url)
        pending = switch
        next = source
        player.addMediaSource(source)
        Handler(player.playbackLooper).post { playing.endAt(endMs * 1000) }
    }

    /** The milliseconds until the stream queued takes over. */
    fun untilNext(): Long = player.duration.let { if (it == C.TIME_UNSET) 0 else it - player.currentPosition }

    /** Closes the connection of the stream playing once the player reads only the one queued. */
    fun hangUp() {
        if (pending != null) player.currentMediaItem?.localConfiguration?.uri?.let { connections?.hangUp(it) }
    }

    /** Gives up the stream queued: the one playing goes on, past the end it was given. */
    fun unqueue() {
        pending ?: return
        Log.i("SeamlessStreams", "Not to ${transcodeModes[pending!!.mode].name} after all")
        pending = null
        next = null
        val playing = current ?: return
        if (player.mediaItemCount > player.currentMediaItemIndex + 1) player.removeMediaItems(player.currentMediaItemIndex + 1, player.mediaItemCount)
        Handler(player.playbackLooper).post { playing.goOn() }
    }

    /** The player went over to its next item: what was [pending] now plays. */
    fun switched(): StreamSwitch? {
        val switch = pending ?: return null
        Log.i("SeamlessStreams", "Now ${transcodeModes[switch.mode].name}")
        pending = null
        last = switch
        current = next
        next = null
        if (player.currentMediaItemIndex > 0) player.removeMediaItems(0, player.currentMediaItemIndex)
        return switch
    }

    /** Whether the player has [ms] of the stream playing: a seek there needs nothing from the server. */
    fun holds(ms: Long): Boolean {
        val state = player.playbackState
        if (state != androidx.media3.common.Player.STATE_READY && state != androidx.media3.common.Player.STATE_BUFFERING) return false
        val from = current?.keptFromMs() ?: return false
        return ms >= from && ms <= player.bufferedPosition - 1_000
    }

    /** Seeks in the stream playing; an original that was given an end is opened again without it, unless the player has
     *  the place. */
    fun seekTo(ms: Long) {
        val uri = player.currentMediaItem?.localConfiguration?.uri
        if (pending != null && !holds(ms) && uri != null) play(uri.toString(), ms) else player.seekTo(ms)
    }
}

/** While [on], has [goOn] ask for the rest of a stream the server lost as soon as the player finds out, with what it has
 *  still playing; again every 2 seconds until it can (a server restarting takes a few). [again] plays it anew from where
 *  the player is, for one that hangs (HangWatch). */
@Composable
fun KeepLostStreams(streams: SeamlessStreams, on: Boolean, again: () -> Unit, goOn: suspend () -> Unit) {
    val anew by rememberUpdatedState(again)
    DisposableEffect(streams, on) {
        streams.again = if (on) ({ anew() }) else null
        onDispose { streams.again = null }
    }
    val now by rememberUpdatedState(goOn)
    LaunchedEffect(streams, on) {
        while (on) {
            delay(500)
            if (streams.pendingLost) streams.unqueue()
            if (!streams.lost) continue
            now()
            delay(1_500)
        }
    }
}

/** How the players load a server's stream: always near two minutes ahead, so a connection can be slow for a while
 *  before anything has to change (and a proxy never closes one that nothing is read from). */
@OptIn(UnstableApi::class)
fun streamLoadControl(): DefaultLoadControl.Builder = DefaultLoadControl.Builder().setBufferDurationsMs(100_000, 120_000, 2_000, 2_500)

/** A stream that can be given an end while it plays ([endAt], on the player's own thread), and that begins at
 *  [startUs] when the player comes to it from the one before. */
@OptIn(UnstableApi::class)
private class EndableSource(source: MediaSource, private val startUs: Long, private val keeps: Boolean) : WrappingMediaSource(source) {
    private val periods = mutableListOf<ClippingMediaPeriod>()
    private var endUs = C.TIME_END_OF_SOURCE
    private var known: Timeline? = null
    @Volatile private var keeping: KeepingPeriod? = null

    /** The earliest time of it the player still has, null when it doesn't tell. */
    fun keptFromMs(): Long? = keeping?.let { it.fromUs / 1000 + if (it.trimmed) 300 else 0 } // it moves on as it plays

    fun endAt(us: Long) {
        endUs = us
        periods.forEach { it.updateClipping(0, us) }
        known?.let { refreshSourceInfo(Bounded(it, startUs, endUs)) }
    }

    /** Takes the end back. The player takes it to be loading already and wouldn't ask it for more by itself. */
    fun goOn() {
        endAt(C.TIME_END_OF_SOURCE)
        periods.lastOrNull()?.let { it.onContinueLoadingRequested(it.mediaPeriod) }
    }

    // Before the file's length is known: where it starts already counts, for loading it ahead.
    override fun getInitialTimeline(): Timeline? =
        if (startUs == 0L) super.getInitialTimeline()
        else Bounded(SinglePeriodTimeline(C.TIME_UNSET, true, true, false, null, mediaItem), startUs, C.TIME_END_OF_SOURCE)

    override fun onChildSourceInfoRefreshed(newTimeline: Timeline) {
        known = newTimeline
        refreshSourceInfo(Bounded(newTimeline, startUs, endUs))
    }

    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        super.createPeriod(id, allocator, startPositionUs).let { if (keeps) KeepingPeriod(it, allocator).also { k -> keeping = k } else it }
            .let { ClippingMediaPeriod(it, false, 0, endUs) }.also { periods.add(it) }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        val period = mediaPeriod as ClippingMediaPeriod
        periods.remove(period)
        val inner = period.mediaPeriod
        if (inner === keeping) keeping = null
        super.releasePeriod((inner as? KeepingPeriod)?.inner ?: inner)
    }

    private class Bounded(timeline: Timeline, private val startUs: Long, private val endUs: Long) : ForwardingTimeline(timeline) {
        private fun length(us: Long) = if (endUs != C.TIME_END_OF_SOURCE) endUs else if (us >= NO_LENGTH_US) C.TIME_UNSET else us

        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
            super.getWindow(windowIndex, window, defaultPositionProjectionUs)
            if (startUs > 0) window.defaultPositionUs = startUs
            window.durationUs = length(window.durationUs)
            return window
        }

        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
            super.getPeriod(periodIndex, period, setIds)
            period.durationUs = length(period.durationUs)
            return period
        }
    }
}

/** Where a stream can take over from one playing at [posMs] with video up to [bufferedMs] (the file's times). */
object SwitchPoint {
    const val LOAD_MS = 5_000L // the least the new stream gets to load in
    const val LEAST_MS = 1_500L // going down: one that comes too late stops the video no longer than starting it anew would
    private const val UP_MS = 15_000L // going up needn't wait for the end of what's arrived
    private const val LATEST_MS = 45_000L // keyframes further apart than this: not worth waiting for
    // whose index leads the player straight to a keyframe
    private val INDEXED = setOf("mp4", "mov", "matroska", "webm")

    /** Going down: at the end of what has arrived, so nothing more of the large stream is needed. Null: too little. */
    fun down(posMs: Long, bufferedMs: Long): Long? = (bufferedMs - 300).takeIf { it - posMs >= LEAST_MS }

    /** Going up to a stream of [choice] that [atKeyframe]s only starts: what to ask for and where it begins. */
    suspend fun up(choice: StreamChoice?, posMs: Long, atKeyframe: Boolean): Pair<Long, Long>? {
        val target = posMs + UP_MS
        if (!atKeyframe) return target to target
        val c = choice ?: return null
        val begins = c.startOf(target)
        if (begins - posMs >= LOAD_MS + 3_000) return target to begins
        return c.startAfter(target)?.takeIf { it.second - posMs in LOAD_MS + 3_000..LATEST_MS }
    }

    /** Whether the original can take over at a keyframe: its container has an index. */
    fun indexed(container: String?): Boolean = container.orEmpty().lowercase().split(',').any { it.trim() in INDEXED }
}
