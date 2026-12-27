package com.vargon.weirdstreamer.ui.components

import android.os.Handler
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ClippingMediaPeriod
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.upstream.Allocator

/*
 * Changing a video's size without a break (Bandwidth.kt decides when): the stream that plays gets an end some seconds
 * ahead, and the new one, which starts right there, is the playlist's next item. ExoPlayer loads it while the first
 * plays on and goes over to it with the same decoder, as it does between the songs of an album.
 */

/** A stream to go over to: transcodeModes' [mode] as [plan] says (null: the original), asked to start at [askMs] and
 *  beginning at [beginsMs] of the file (they differ when it starts at a keyframe). */
@OptIn(UnstableApi::class)
class StreamSwitch(val up: Boolean, val mode: Int, val plan: StreamChoice.Plan?, val url: String, val askMs: Long, val beginsMs: Long)

/** A player's streams of one video: [play] starts one, [queue] has the next follow it without a break. */
@OptIn(UnstableApi::class)
class SeamlessStreams(val player: ExoPlayer, private val sources: MediaSource.Factory) {
    private var current: EndableSource? = null
    private var next: EndableSource? = null

    /** The stream that follows the one playing; null: none. */
    var pending: StreamSwitch? = null
        private set

    /** Plays [url] from [startMs] in place of what the player has. */
    fun play(url: String, startMs: Long = 0) {
        pending = null
        next = null
        val source = EndableSource(sources.createMediaSource(MediaItem.fromUri(url)), 0)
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
        if (pending != null || finding) return true
        val c = choice ?: return false
        if (player.playbackState != androidx.media3.common.Player.STATE_READY) return false
        finding = true
        try {
            val playing = current
            val original = transcodeModes[mode].isOriginal
            if (original && !c.originalJoins()) return false
            val plan = if (original) null else c.plan(context, transcodeModes[mode], mayCopy)
            fun position() = player.currentPosition + offsetMs
            val point = if (up) SwitchPoint.up(c, position(), original || plan?.copiesVideo == true)
                else SwitchPoint.down(position(), player.bufferedPosition + offsetMs)?.let { it to it }
            // finding it took a moment: the player may have moved on
            if (point == null || current !== playing || point.second - position() < SwitchPoint.LOAD_MS - 1_000) return false
            queue(StreamSwitch(up, mode, plan, url(plan, point.first), point.first, point.second), point.second - offsetMs)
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
        val startUs = if (switch.plan == null) (switch.beginsMs + 1) * 1000 else 0
        val source = EndableSource(sources.createMediaSource(MediaItem.fromUri(switch.url)), startUs)
        pending = switch
        next = source
        player.addMediaSource(source)
        Handler(player.playbackLooper).post { playing.endAt(endMs * 1000) }
    }

    /** The player went over to its next item: what was [pending] now plays. */
    fun switched(): StreamSwitch? {
        val switch = pending ?: return null
        Log.i("SeamlessStreams", "Now ${transcodeModes[switch.mode].name}")
        pending = null
        current = next
        next = null
        if (player.currentMediaItemIndex > 0) player.removeMediaItems(0, player.currentMediaItemIndex)
        return switch
    }

    /** Seeks in an original; one that was given an end is opened again without it. */
    fun seekTo(ms: Long) {
        val uri = player.currentMediaItem?.localConfiguration?.uri
        if (pending != null && uri != null) play(uri.toString(), ms) else player.seekTo(ms)
    }
}

/** A stream that can be given an end while it plays ([endAt], on the player's own thread), and that begins at
 *  [startUs] when the player comes to it from the one before. */
@OptIn(UnstableApi::class)
private class EndableSource(source: MediaSource, private val startUs: Long) : WrappingMediaSource(source) {
    private val periods = mutableListOf<ClippingMediaPeriod>()
    private var endUs = C.TIME_END_OF_SOURCE
    private var known: Timeline? = null

    fun endAt(us: Long) {
        endUs = us
        periods.forEach { it.updateClipping(0, us) }
        known?.let { refreshSourceInfo(Bounded(it, startUs, endUs)) }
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
        ClippingMediaPeriod(super.createPeriod(id, allocator, startPositionUs), false, 0, endUs).also { periods.add(it) }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        val period = mediaPeriod as ClippingMediaPeriod
        periods.remove(period)
        super.releasePeriod(period.mediaPeriod)
    }

    private class Bounded(timeline: Timeline, private val startUs: Long, private val endUs: Long) : ForwardingTimeline(timeline) {
        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
            super.getWindow(windowIndex, window, defaultPositionProjectionUs)
            if (startUs > 0) window.defaultPositionUs = startUs
            if (endUs != C.TIME_END_OF_SOURCE) window.durationUs = endUs
            return window
        }

        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
            super.getPeriod(periodIndex, period, setIds)
            if (endUs != C.TIME_END_OF_SOURCE) period.durationUs = endUs
            return period
        }
    }
}

/** Where a stream can take over from one playing at [posMs] with video up to [bufferedMs] (the file's times). */
object SwitchPoint {
    const val LOAD_MS = 5_000L // the least the new stream gets to load in
    private const val UP_MS = 15_000L // going up needn't wait for the end of what's arrived
    private const val LATEST_MS = 45_000L // keyframes further apart than this: not worth waiting for
    // whose index leads the player straight to a keyframe
    private val INDEXED = setOf("mp4", "mov", "matroska", "webm")

    /** Going down: at the end of what has arrived, so nothing more of the large stream is needed. Null: too little. */
    fun down(posMs: Long, bufferedMs: Long): Long? = (bufferedMs - 300).takeIf { it - posMs >= LOAD_MS }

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
