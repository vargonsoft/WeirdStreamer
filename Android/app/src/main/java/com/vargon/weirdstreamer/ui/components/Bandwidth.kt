package com.vargon.weirdstreamer.ui.components

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.media3.common.Player
import kotlinx.coroutines.delay

/*
 * Slow connections: a video that keeps stopping to load goes on as a smaller stream (transcodeModes' sizes,
 * each held to a bitrate), and for a while what's opened next starts as one that fits. The web (bandwidth.js)
 * and the iPhone (Bandwidth.swift) do the same with the same numbers: a change goes in all three.
 */

/** Settings' "Automatically adjust for low bandwidth". */
enum class AdjustBandwidth(val id: String, val label: String) {
    OFF("off", "Off"), VIDEOS("videos", "Videos only"), GUIDE("guide", "Guide only"), BOTH("both", "Guide and videos");

    val videos: Boolean get() = this == VIDEOS || this == BOTH
    val guide: Boolean get() = this == GUIDE || this == BOTH

    companion object {
        fun of(id: String?): AdjustBandwidth = entries.firstOrNull { it.id == id } ?: BOTH
    }
}

/** What each server's connection managed when it was last too slow, and which size fits. */
object Bandwidth {
    private const val KEPT_MS = 30 * 60_000L // then the full quality is tried again
    private const val SHARE = 0.8 // of the speed measured: it goes up and down

    private val slow = mutableMapOf<String, Pair<Long, Long>>() // server -> bits a second, and until when it counts

    private fun server(url: String) = url.substringBefore("/api/")

    /**
     * The size (its place in transcodeModes) to go down to from mode [current], for a connection of [speed] bits a
     * second (null: not known). [rate] is what the stream now takes (0: not known): only a size well under it
     * helps. Null when there's none.
     */
    fun smaller(current: Int, rate: Long, speed: Long?): Int? {
        val sizes = transcodeModes.indices.filter { i ->
            val r = transcodeModes[i].rate
            r > 0 && (transcodeModes[current].rate == 0L || i > current) && (rate <= 0 || r < rate * SHARE)
        }
        if (speed != null) return sizes.firstOrNull { transcodeModes[it].rate <= speed * SHARE } ?: sizes.lastOrNull()
        return sizes.firstOrNull { transcodeModes[current].rate > 0 || transcodeModes[it].name != "1080p" }
    }

    /** The size a file of [rate] bits a second (0: not known) from [url]'s server starts as; null: as it is. */
    fun startSize(url: String, rate: Long): Int? {
        val (speed, until) = slow[server(url)] ?: return null
        if (SystemClock.elapsedRealtime() > until) { slow.remove(server(url)); return null }
        return if (rate > 0 && rate <= speed * SHARE) null else smaller(0, rate, speed)
    }

    /** A stream from [url]'s server was too slow, and goes on as [size]: [speed] is what the connection managed, if known. */
    fun remember(url: String, size: Int, speed: Long?) {
        slow[server(url)] = (speed ?: (transcodeModes[size].rate / SHARE).toLong() + 1) to SystemClock.elapsedRealtime() + KEPT_MS
    }
}

/** Watches a player for a connection that can't keep up. */
class SlowWatch {
    /** [ratio]: seconds of video that arrived each second while it waited, null when none did. */
    class Slow(val ratio: Double?)

    private var key: Any? = null
    private var lastAt = 0L
    private var lastPos = 0L
    private var started = false // it has played since it was opened or sought in
    private var waitingSince = 0L // 0: not waiting
    private var arrivingSince = 0L // while waiting, when video first arrived; 0: not yet
    private var bufferedThen = 0L
    private val stops = ArrayDeque<Long>()

    private fun startOver() { started = false; waitingSince = 0; stops.clear() }

    /**
     * Called about twice a second. [stream] names what plays (another one starts over), [wanted] whether it should be
     * playing, [waiting] whether it's stopped to load; [pos] and [buffered] are where it plays and what has arrived,
     * in milliseconds. Returns the answer once, when it's too slow: it took 15 seconds to start or stopped for 6
     * (6 to start too, when what arrives is clearly too little), or stopped 3 times in 2 minutes.
     */
    fun tick(now: Long, stream: Any?, wanted: Boolean, waiting: Boolean, pos: Long, buffered: Long): Slow? {
        val since = now - lastAt
        if (stream != key || pos < lastPos - 1500 || pos > lastPos + since + 3000) startOver() // another stream, or a jump
        key = stream
        lastAt = now
        lastPos = pos
        if (!wanted) { waitingSince = 0; return null }
        if (!waiting) { started = true; waitingSince = 0; return null }
        if (waitingSince == 0L) {
            waitingSince = now
            bufferedThen = buffered
            arrivingSince = 0
            if (started) stops.addLast(now)
        }
        while (stops.isNotEmpty() && now - stops.first() > 120_000) stops.removeFirst()
        val waited = now - waitingSince
        // measured from when video first arrives: opening the stream isn't the connection's speed
        if (arrivingSince == 0L && buffered > bufferedThen) {
            arrivingSince = now
            bufferedThen = buffered
        }
        val arriving = if (arrivingSince > 0) now - arrivingSince else 0
        val ratio = if (arriving >= 3000 && buffered > bufferedThen) (buffered - bufferedThen).toDouble() / arriving else null
        val slow = if (started) waited >= 6000 || stops.size >= 3 && waited >= 3000
            else waited >= 15_000 || waited >= 6000 && ratio != null && ratio < 0.6
        if (!slow) return null
        startOver()
        return Slow(ratio)
    }
}

/** Has [onSlow] called when [player] can't keep up with what it plays, while [on]. */
@Composable
fun WatchBandwidth(player: Player, on: Boolean, onSlow: (SlowWatch.Slow) -> Unit) {
    val slowNow by rememberUpdatedState(onSlow)
    LaunchedEffect(player, on) {
        if (!on) return@LaunchedEffect
        val watch = SlowWatch()
        while (true) {
            delay(500)
            val state = player.playbackState
            // sped up, it needs more than the connection was asked for: not the connection's doing
            val wanted = player.playWhenReady && (state == Player.STATE_BUFFERING || state == Player.STATE_READY) &&
                player.playbackParameters.speed <= 1f
            watch.tick(SystemClock.elapsedRealtime(), player.currentMediaItem, wanted, state == Player.STATE_BUFFERING,
                player.currentPosition, player.bufferedPosition)?.let { slowNow(it) }
        }
    }
}
