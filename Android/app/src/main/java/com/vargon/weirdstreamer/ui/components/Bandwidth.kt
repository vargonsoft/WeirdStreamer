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
    const val SHARE = 0.8 // of the speed measured: it goes up and down
    /** Of a speed that has just dropped, while the video still plays: the new stream has to arrive faster than it plays. */
    const val EARLY_SHARE = 0.6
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
     * helps. [sound] is what a Dolby track the small sizes keep takes (dolbyRate). Null when there's none.
     */
    fun smaller(current: Int, rate: Long, speed: Long?, share: Double = SHARE, sound: Long = 0): Int? {
        val sizes = transcodeModes.indices.filter { i ->
            val r = transcodeModes[i].takes(sound)
            r > 0 && (sound > 0 || !transcodeModes[i].smallDolby) && (transcodeModes[current].rate == 0L || i > current) && (rate <= 0 || r < rate * SHARE)
        }
        if (speed != null) return sizes.firstOrNull { transcodeModes[it].takes(sound) <= speed * share } ?: sizes.lastOrNull()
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
    fun larger(current: Int, full: Int, rate: Long, speed: Long, sound: Long = 0): Int? {
        val room = speed * UP_SHARE
        if ((if (rate > 0) rate else UNKNOWN_RATE) <= room) return full
        return (0 until current).firstOrNull { i ->
            val r = transcodeModes[i].takes(sound)
            r > 0 && r <= room && (rate <= 0 || r < rate * SHARE)
        }
    }

    /** The size a file of [rate] bits a second (0: not known) from [url]'s server starts as; null: as it is. */
    fun startSize(url: String, rate: Long, sound: Long, now: Long = SystemClock.elapsedRealtime()): Int? {
        val known = servers[server(url)]?.takeIf { now <= it.until } ?: return null
        return if ((if (rate > 0) rate else UNKNOWN_RATE) <= known.speed * SHARE) null else smaller(0, rate, known.speed, sound = sound)
    }

    /**
     * A stream from [url]'s server was too slow, and goes on as [size]: [speed] is what the connection managed, if
     * known, and [played] how long the stream had played. One that played well for a while is likely to be only
     * briefly slow, so it's measured again after a minute, others after 3; one that had just gone up waits longer
     * each time.
     */
    fun remember(url: String, size: Int, speed: Long?, played: Long = 0, sound: Long = 0, now: Long = SystemClock.elapsedRealtime()) {
        val was = servers[server(url)]
        val k = Known(speed ?: (transcodeModes[size].takes(sound) / SHARE).toLong() + 1, now + KEPT_MS)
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
    fun measured(url: String, current: Int, full: Int, rate: Long, speed: Long?, sound: Long, now: Long = SystemClock.elapsedRealtime()): Int? {
        val k = servers[server(url)] ?: return null
        if (speed != null) { k.speed = speed; k.until = now + KEPT_MS }
        val first = k.good
        k.good = 0
        k.tryAt = now + 2 * 60_000
        val size = speed?.let { larger(current, full, rate, if (first > 0) minOf(first, it) else it, sound) } ?: return null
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
     *  stream had played, in milliseconds. [speed]: the bits a second that arrived, when that was counted. [early]: the
     *  video still plays. [from]: the size (its place in transcodeModes) that was queued and is too large as well. */
    class Slow(private val ratio: Double?, val played: Long, private val speed: Long? = null, val early: Boolean = false, val from: Int? = null) {
        /** What the connection manages for a stream of [rate] bits a second, null when it can't be told. */
        fun speed(rate: Long): Long? = (speed ?: ratio?.let { (it * rate).toLong() })?.takeIf { it > 0 }

        /** The size to go down to from [current], whose stream takes [rate] bits a second. */
        fun size(current: Int, rate: Long, sound: Long): Int? =
            Bandwidth.smaller(from ?: current, if (from != null) 0 else rate, speed(rate), if (early) Bandwidth.EARLY_SHARE else Bandwidth.SHARE, sound)
    }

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
     * (6 to start too, when what arrives is clearly too little), or stopped 3 times in 2 minutes. [joined]: this stream
     * took over from the one before without a break, so it counts as started. [speed]: the bits a second arriving now.
     */
    fun tick(now: Long, stream: Any?, wanted: Boolean, waiting: Boolean, pos: Long, buffered: Long,
             joined: Boolean = false, speed: Long? = null): Slow? {
        val since = now - lastAt
        if (joined) { key = stream; lastPos = pos; played = 0; waitingSince = 0 }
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
        // while a stream opens, the server's start is in it too: only the video's own time counts then
        val measured = speed.takeIf { started }
        startOver()
        return Slow(ratio, played, measured)
    }
}

/** The bits a second that arrive while a player loads without a pause: over the last [LONG_MS], or the last
 *  [SHORT_MS] when those were slower, since a connection that drops is as slow as it is now. */
class ArrivalSpeed {
    private class At(val time: Long, val bytes: Long)
    private val seen = ArrayDeque<At>()

    fun clear() = seen.clear()

    fun tick(now: Long, bytes: Long) {
        seen.addLast(At(now, bytes))
        while (seen.size > 2 && now - seen[1].time >= LONG_MS) seen.removeFirst()
    }

    /** Null when it hasn't loaded for long enough to tell. */
    val now: Long? get() {
        val last = seen.lastOrNull() ?: return null
        fun since(ms: Long): Long? = seen.lastOrNull { last.time - it.time >= ms }?.let { (last.bytes - it.bytes) * 8000 / (last.time - it.time) }
        val short = since(SHORT_MS) ?: return null
        return minOf(short, (last.bytes - seen.first().bytes) * 8000 / (last.time - seen.first().time))
    }

    companion object {
        const val SHORT_MS = 4_000L
        const val LONG_MS = 8_000L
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

    /** As [SlowWatch.tick]; [loading]: the player has read all the time since the last tick. Returns the seconds of video
     *  that arrive each second once what's in hand would run out within a minute and is down to 40 seconds. */
    fun tick(now: Long, stream: Any?, loading: Boolean, pos: Long, buffered: Long): Double? {
        if (stream != key || !loading || seen.isNotEmpty() && buffered < seen.last().buffered) seen.clear() // another, full, or a jump
        key = stream
        if (!loading) return null
        seen.addLast(At(now, buffered))
        while (seen.size > 2 && now - seen[1].time >= 8_000) seen.removeFirst()
        val span = now - seen.first().time
        val ahead = buffered - pos
        if (span < 8_000 || ahead > 40_000) return null
        val ratio = (buffered - seen.first().buffered).toDouble() / span
        if (ratio >= 0.9 || ahead / (1 - ratio) > 60_000) return null
        seen.clear()
        return ratio
    }
}

/**
 * Watches the stream queued to take over (SeamlessStreams.pending): one that arrives slower than it plays would stop
 * the video soon after it took over, so it's given up while the one before it still plays.
 */
class JoinWatch {
    private var key: Any? = null
    private var since = 0L
    private var first = 0L
    private val speed = ArrivalSpeed()

    /** [bytes] have arrived in all, [loading] as for [DrainWatch], and [left] ms are left until it takes over. Returns the
     *  bits a second it gets when that's less than its [rate] (0: not known) needs; else null. */
    fun tick(now: Long, stream: Any, loading: Boolean, bytes: Long, rate: Long, left: Long): Long? {
        if (stream !== key) { key = stream; since = now; first = 0; speed.clear() }
        if (!loading) { speed.clear(); return null } // it has enough
        // opening it isn't the connection's speed, nor is the end of what the one before it had asked for
        if (now - since < 1_000) { first = bytes; return null }
        if (first >= 0) { if (bytes == first && now - since < 5_000) return null; first = -1 }
        speed.tick(now, bytes)
        if (rate <= 0 || left < 4_000) return null
        return speed.now?.takeIf { it < rate * 1.1 }
    }
}

/** What a stream made smaller by itself could go back up to: its size [current] and the mode before it, [full] (places
 *  in transcodeModes), the file's bits a second (0: not known), how much is left to play (null: not known) and what the
 *  sound kept takes (dolbyRate). */
class Smaller(val url: String, val current: Int, val full: Int, val fileRate: Long, val left: Long?, val sound: Long)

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
        val join = JoinWatch()
        val arriving = ArrivalSpeed()
        var measuring: Job? = null
        var coming: StreamSwitch? = null
        var paused = false // it stopped reading for a moment: it has all it wants
        val listener = object : Player.Listener {
            override fun onIsLoadingChanged(isLoading: Boolean) { if (!isLoading) paused = true }
        }
        player.addListener(listener)
        try { while (true) {
            delay(500)
            val now = SystemClock.elapsedRealtime()
            val loading = player.isLoading && !paused
            paused = false
            val bytes = streams?.connections?.arrived ?: 0
            if (loading && bytes > 0) arriving.tick(now, bytes) else arriving.clear()
            val joined = coming != null && streams?.pending == null && streams?.last === coming
            coming = streams?.pending
            val state = player.playbackState
            // sped up, it needs more than the connection was asked for: not the connection's doing
            val wanted = player.playWhenReady && (state == Player.STATE_BUFFERING || state == Player.STATE_READY) &&
                player.playbackParameters.speed <= 1f
            val slow = watch.tick(now, player.currentMediaItem, wanted, state == Player.STATE_BUFFERING,
                player.currentPosition, player.bufferedPosition, joined, arriving.now)
            if (slow != null) { measuring?.cancel(); slowNow(slow); continue }
            val next = coming
            if (streams != null && next != null) { // on its way to another size
                streams.hangUp()
                val speed = join.tick(now, next, loading, bytes, next.rate, streams.untilNext()) ?: continue
                if (next.up) { // not after all: this one goes on
                    val small = smallerNow()
                    streams.unqueue()
                    if (small != null) Bandwidth.remember(small.url, small.current, speed)
                } else if (Bandwidth.smaller(next.mode, 0, speed, Bandwidth.EARLY_SHARE, next.sound) != null) {
                    streams.unqueue()
                    slowNow(SlowWatch.Slow(null, watch.played, speed, early = true, from = next.mode))
                }
                continue
            }
            if (streams != null && wanted && state == Player.STATE_READY) {
                val ratio = drain.tick(now, player.currentMediaItem, loading, player.currentPosition, player.bufferedPosition)
                if (ratio != null) { measuring?.cancel(); slowNow(SlowWatch.Slow(ratio, watch.played, arriving.now, early = true)); continue }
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
                Bandwidth.measured(still.url, still.current, still.full, still.fileRate, speed, still.sound)?.let { fasterNow(it) }
            }
        } } finally { player.removeListener(listener) }
    }
}
