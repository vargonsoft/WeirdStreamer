package com.vargon.weirdstreamer.ui.components

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.media3.common.Player
import com.vargon.weirdstreamer.WeirdStreamerApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/*
 * Slow connections: a video that keeps stopping to load goes on as a smaller stream (transcodeModes' sizes,
 * each held to a bitrate), and for a while what's opened next starts as one that fits. While one plays, the
 * connection is measured now and then, and once it's fast enough again the video goes back up. The web (bandwidth.js)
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

/** What each server's connection managed when it was last too slow, which size fits, and when to go back up. */
object Bandwidth {
    private const val KEPT_MS = 30 * 60_000L // then the full quality is tried again
    private const val SHARE = 0.8 // of the speed measured: it goes up and down
    private const val UP_SHARE = 0.65 // going back up asks for more to spare, so it doesn't go up and down
    private const val UNKNOWN_RATE = 10_000_000L // what a file whose rate isn't known is taken to need

    /** The least video that has to have arrived ahead for the connection to be measured beside it. */
    const val SPARE_MS = 15_000L
    /** Nothing goes up with less than this left to play. */
    const val WORTH_MS = 60_000L

    private class Known(var speed: Long, var until: Long) {
        var downAt = 0L
        var wait = 0L // how long after going down the connection is first measured
        var tryAt = 0L
        var good = 0L // the last measurement, when it was enough to go up: a second one has to agree
        var rose = false
        var roseAt = 0L
    }
    private val servers = mutableMapOf<String, Known>()

    fun server(url: String) = url.substringBefore("/api/")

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

    /** What a change of size says: the size's name, but a video smaller than that keeps its own size at another
     *  bitrate (a cropped film counts by its width). */
    fun note(up: Boolean, mode: Int, video: com.vargon.weirdstreamer.api.models.VideoCodec?): String {
        val m = transcodeModes[mode]
        val own = if (video == null) 0 else maxOf(video.height, video.width * 9 / 16)
        val to = if (m.rate > 0 && own > 0 && own < (m.resolution?.toIntOrNull() ?: 0)) "a ${if (up) "higher" else "lower"} bitrate" else m.name
        return "${if (up) "Faster" else "Slow"} connection. Switching to $to."
    }

    /** What size [current] can go back up to with [speed]: [full] (the mode before it was made smaller) when the
     *  file's [rate] (0: not known) fits, else the largest size that does; null when none is larger. */
    fun larger(current: Int, full: Int, rate: Long, speed: Long): Int? {
        val room = speed * UP_SHARE
        if ((if (rate > 0) rate else UNKNOWN_RATE) <= room) return full
        return (0 until current).firstOrNull { i ->
            val r = transcodeModes[i].rate
            r > 0 && r <= room && (rate <= 0 || r < rate * SHARE)
        }
    }

    /** The size a file of [rate] bits a second (0: not known) from [url]'s server starts as; null: as it is. */
    fun startSize(url: String, rate: Long, now: Long = SystemClock.elapsedRealtime()): Int? {
        val known = servers[server(url)]?.takeIf { now <= it.until } ?: return null
        return if ((if (rate > 0) rate else UNKNOWN_RATE) <= known.speed * SHARE) null else smaller(0, rate, known.speed)
    }

    /**
     * A stream from [url]'s server was too slow, and goes on as [size]: [speed] is what the connection managed, if
     * known, and [played] how long the stream had played. One that played well for a while is likely to be only
     * briefly slow, so it's measured again after a minute, others after 3; one that had just gone up waits longer
     * each time.
     */
    fun remember(url: String, size: Int, speed: Long?, played: Long = 0, now: Long = SystemClock.elapsedRealtime()) {
        val was = servers[server(url)]
        val k = Known(speed ?: (transcodeModes[size].rate / SHARE).toLong() + 1, now + KEPT_MS)
        k.wait = when {
            was != null && was.rose && now - was.roseAt < 10 * 60_000 -> (was.wait * 2).coerceIn(5 * 60_000L, 30 * 60_000L)
            was != null && now - was.downAt < 2 * 60_000 -> was.wait // another step down
            played >= 5 * 60_000 -> 60_000
            else -> 3 * 60_000
        }
        k.downAt = now
        k.tryAt = now + k.wait
        servers[server(url)] = k
    }

    /** Whether it's time to measure the connection to [url]'s server again. */
    fun due(url: String, now: Long = SystemClock.elapsedRealtime()): Boolean = servers[server(url)]?.let { now >= it.tryAt } == true

    /** The connection to [url]'s server managed [speed] (null: it couldn't be measured) beside a stream of size
     *  [current]: what to go up to (as [larger]), once two measurements in a row agree; else null. */
    fun measured(url: String, current: Int, full: Int, rate: Long, speed: Long?, now: Long = SystemClock.elapsedRealtime()): Int? {
        val k = servers[server(url)] ?: return null
        if (speed != null) { k.speed = speed; k.until = now + KEPT_MS }
        val first = k.good
        k.good = 0
        k.tryAt = now + 2 * 60_000
        val size = speed?.let { larger(current, full, rate, if (first > 0) minOf(first, it) else it) } ?: return null
        if (first == 0L) { k.good = speed; k.tryAt = now + 15_000; return null }
        k.rose = true
        k.roseAt = now
        k.tryAt = now + k.wait
        return size
    }

    /** The bits a second [url]'s server sends this device now: up to 5 seconds of /api/media/speed, without the first
     *  (a connection starts slowly). Null when it can't be told. */
    suspend fun measure(url: String): Long? = withContext(Dispatchers.IO) {
        val call = WeirdStreamerApplication.getOkHttpClient()
            .newCall(okhttp3.Request.Builder().url(server(url) + "/api/media/speed").build())
        val stop = coroutineContext.job.invokeOnCompletion { call.cancel() }
        try {
            call.execute().use { reply ->
                if (!reply.isSuccessful) return@use null
                val body = reply.body?.byteStream() ?: return@use null
                val buffer = ByteArray(64 * 1024)
                val began = SystemClock.elapsedRealtime()
                var bytes = 0L; var skipped = 0L; var from = began; var now = began
                while (now - began < 5000) {
                    val n = body.read(buffer)
                    now = SystemClock.elapsedRealtime()
                    if (n < 0) break
                    bytes += n
                    if (from == began && now - began >= 1000) { from = now; skipped = bytes }
                }
                call.cancel()
                if (now - from < 500) { from = began; skipped = 0 } // all of it came at once
                if (bytes > skipped) (bytes - skipped) * 8000 / (now - from).coerceAtLeast(1) else null
            }
        } catch (_: java.io.IOException) {
            null
        } finally {
            stop.dispose()
        }
    }
}

/** Watches a player for a connection that can't keep up. */
class SlowWatch {
    /** [ratio]: seconds of video that arrived each second while it waited, null when none did. [played]: how long the
     *  stream had played, in milliseconds. */
    class Slow(val ratio: Double?, val played: Long)

    var played = 0L
        private set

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
        if (stream != key) played = 0
        key = stream
        lastAt = now
        lastPos = pos
        if (!wanted) { waitingSince = 0; return null }
        if (!waiting) { started = true; waitingSince = 0; played += since.coerceIn(0, 2000); return null }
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
        return Slow(ratio, played)
    }
}

/**
 * Sees a connection that can't keep up before the video stops: what's arrived ahead runs down while more is loading.
 * For players that can change size without a break (SeamlessStreams), which takes some video in hand.
 */
class DrainWatch {
    private class At(val time: Long, val buffered: Long)
    private var key: Any? = null
    private val seen = ArrayDeque<At>()

    /** As [SlowWatch.tick]; [loading]: the player is reading more. Returns the seconds of video that arrive each second once
     *  what's in hand would run out within 40 seconds and is down to 25. */
    fun tick(now: Long, stream: Any?, loading: Boolean, pos: Long, buffered: Long): Double? {
        if (stream != key || !loading || seen.isNotEmpty() && buffered < seen.last().buffered) seen.clear() // another, full, or a jump
        key = stream
        if (!loading) return null
        seen.addLast(At(now, buffered))
        while (seen.size > 2 && now - seen[1].time >= 8_000) seen.removeFirst()
        val span = now - seen.first().time
        val ahead = buffered - pos
        if (span < 8_000 || ahead > 25_000) return null
        val ratio = (buffered - seen.first().buffered).toDouble() / span
        if (ratio >= 0.9 || ahead / (1 - ratio) > 40_000) return null
        seen.clear()
        return ratio
    }
}

/** What a stream made smaller by itself could go back up to: its size [current] and the mode before it, [full] (places
 *  in transcodeModes), the file's bits a second (0: not known) and how much is left to play (null: not known). */
class Smaller(val url: String, val current: Int, val full: Int, val fileRate: Long, val left: Long?)

/** Has [onSlow] called when [player] can't keep up with what it plays, while [on] (with [streams], which can change
 *  size without a break, already when it's about to); and, while what plays is a
 *  [smaller] stream (null: it isn't), [onFaster] with the mode to go up to once the connection allows it. */
@Composable
fun WatchBandwidth(player: Player, on: Boolean, smaller: () -> Smaller?, onFaster: (Int) -> Unit, streams: SeamlessStreams? = null, onSlow: (SlowWatch.Slow) -> Unit) {
    val slowNow by rememberUpdatedState(onSlow)
    val smallerNow by rememberUpdatedState(smaller)
    val fasterNow by rememberUpdatedState(onFaster)
    LaunchedEffect(player, on) {
        if (!on) return@LaunchedEffect
        val watch = SlowWatch()
        val drain = DrainWatch()
        var measuring: Job? = null
        while (true) {
            delay(500)
            val state = player.playbackState
            // sped up, it needs more than the connection was asked for: not the connection's doing
            val wanted = player.playWhenReady && (state == Player.STATE_BUFFERING || state == Player.STATE_READY) &&
                player.playbackParameters.speed <= 1f
            val slow = watch.tick(SystemClock.elapsedRealtime(), player.currentMediaItem, wanted, state == Player.STATE_BUFFERING,
                player.currentPosition, player.bufferedPosition)
            if (slow != null) { measuring?.cancel(); slowNow(slow); continue }
            if (streams?.pending != null) continue // on its way to another size
            if (streams != null && wanted && state == Player.STATE_READY) {
                val ratio = drain.tick(SystemClock.elapsedRealtime(), player.currentMediaItem, player.isLoading,
                    player.currentPosition, player.bufferedPosition)
                if (ratio != null) { measuring?.cancel(); slowNow(SlowWatch.Slow(ratio, watch.played)); continue }
            }
            if (!wanted || state != Player.STATE_READY || measuring?.isActive == true) continue
            if (player.bufferedPosition - player.currentPosition < Bandwidth.SPARE_MS) continue
            val small = smallerNow() ?: continue
            if ((small.left ?: Long.MAX_VALUE) < Bandwidth.WORTH_MS || !Bandwidth.due(small.url)) continue
            val item = player.currentMediaItem
            measuring = launch {
                val speed = Bandwidth.measure(small.url)
                val still = smallerNow()
                if (player.currentMediaItem != item || still == null || still.current != small.current) return@launch
                Bandwidth.measured(still.url, still.current, still.full, still.fileRate, speed)?.let { fasterNow(it) }
            }
        }
    }
}
