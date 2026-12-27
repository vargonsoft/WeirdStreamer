package com.vargon.weirdstreamer.ui.components

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.text.SubtitleParser
import coil.compose.AsyncImage
import com.vargon.weirdstreamer.api.models.TrickplayInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Skipping in the TV's and phone's players. A skip to video the player still has (the last minute played, and what's
 * arrived ahead) is there at once. Any other stops the picture and sound with the press, shows where it's going
 * (SkipHoldOverlay), and asks for that place once the presses stop.
 */

/** A player's skips; what it works on is set at each composition, since a player can be replaced. */
@OptIn(UnstableApi::class)
class Skipper(private val scope: CoroutineScope) {
    /** A skip on its way: [from] is what its amount counts from, [at] where the picture stopped. */
    data class Hold(val from: Long, val at: Long, val target: Long, val plays: Boolean, val started: Boolean = false)

    var hold by mutableStateOf<Hold?>(null)
        private set
    private var job: Job? = null

    lateinit var streams: SeamlessStreams
    /** Where the stream playing starts in the file. */
    var offset: () -> Long = { 0 }
    /** Starts the video at a place (from where it stopped, to where). */
    var restart: suspend (at: Long, target: Long) -> Unit = { _, _ -> }
    /** Another stream is being chosen: the player's state isn't its yet. */
    var busy: () -> Boolean = { false }
    var failed: () -> Boolean = { false }
    /** The video's length, 0 while unknown: a skip stops a second short of it, since a stream from the end itself is empty. */
    var length: () -> Long = { 0 }
    /** Told each target, for the seek bar. */
    var moved: (Long) -> Unit = {}

    /** Where the video is, or is going. */
    fun position(): Long = hold?.target ?: (streams.player.currentPosition + offset())

    /** Goes to [to]; [from] is where a run of presses began. */
    fun seek(to: Long, from: Long? = null) {
        val target = length().let { if (it > 0) to.coerceAtMost(maxOf(it - 1000, 0)) else to }
        val h = hold
        val player = streams.player
        moved(target)
        if (streams.holds(target - offset())) {
            cancel()
            player.seekTo(target - offset())
            if (h != null) player.playWhenReady = h.plays
            return
        }
        val at = h?.at ?: (player.currentPosition + offset())
        hold = Hold(h?.from ?: from ?: at, at, target, h?.plays ?: player.playWhenReady)
        player.playWhenReady = false
        job?.cancel()
        job = scope.launch {
            delay(SETTLE_MS)
            restart(at, target)
            hold = hold?.copy(started = true)
            streams.player.playWhenReady = hold?.plays != false
            while (!failed()) {
                delay(50)
                val state = streams.player.playbackState
                if (!busy() && (state == Player.STATE_READY || state == Player.STATE_ENDED)) break
            }
            if (hold?.plays == false) streams.player.playWhenReady = false
            hold = null
        }
    }

    /** Whether the video plays once it's there; false when no skip is on its way. */
    fun play(on: Boolean): Boolean {
        val h = hold ?: return false
        hold = h.copy(plays = on)
        if (h.started) streams.player.playWhenReady = on
        return true
    }

    fun cancel() {
        job?.cancel()
        hold = null
    }

    private companion object {
        const val SETTLE_MS = 500L // after the last press
    }
}

/** Where a skip on its way is going, over the stopped picture: its preview frame, how far and the time. [aside]: in a
 *  low row near the top, clear of the phone's buttons in the middle. */
@Composable
fun SkipHoldOverlay(hold: Skipper.Hold, frames: TrickplayInfo?, frameWidth: Dp, textSize: TextUnit, spinner: Color, aside: Boolean = false) {
    val s = (hold.target - hold.from) / 1000
    val amount = kotlin.math.abs(s).let { if (it < 60) "$it" else "%d:%02d".format(it / 60, it % 60) }
    val frame = frames?.frames?.let { list -> list.lastOrNull { it.time * 1000 <= hold.target } ?: list.firstOrNull() }
    val content = @Composable {
        if (frame != null) AsyncImage(model = frame.url, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.width(if (aside) 104.dp else frameWidth).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)))
        Text((if (s < 0) "-" else "+") + amount + " · " + clockText(hold.target), color = Color.White,
            fontSize = textSize, fontWeight = FontWeight.Medium)
        CircularProgressIndicator(Modifier.size(if (aside) 24.dp else 36.dp), color = spinner)
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), contentAlignment = if (aside) Alignment.TopCenter else Alignment.Center) {
        if (aside) Row(Modifier.padding(top = 76.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) { content() }
        else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

/** How much of what was played the player keeps, for skipping back: up to this long, and this many bytes (they come out
 *  of what it may load ahead). */
const val KEPT_MS = 60_000
private const val KEPT_BYTES = 40_000_000.0

/** A period that keeps what was played ([KEPT_MS], less of a video of a high bitrate) and knows from where it has it. */
@OptIn(UnstableApi::class)
class KeepingPeriod(val inner: MediaPeriod, private val allocator: Allocator) : MediaPeriod by inner {
    /** The earliest time still there. */
    @Volatile var fromUs = 0L
        private set
    /** Whether anything before it was let go (else it's where the stream began). */
    @Volatile var trimmed = false
        private set
    private var rate = 0.0 // bytes a second

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        fromUs = positionUs
        inner.prepare(callback, positionUs)
    }

    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {
        val end = inner.bufferedPositionUs
        if (end != C.TIME_END_OF_SOURCE && end - fromUs > 2_000_000) rate = allocator.totalBytesAllocated * 1e6 / (end - fromUs)
        val keep = if (rate > 0) minOf(KEPT_MS * 1000.0, KEPT_BYTES / rate * 1e6).toLong() else KEPT_MS * 1000L
        val to = positionUs + KEPT_MS * 1000L - keep // the player already leaves KEPT_MS
        if (to > fromUs) { fromUs = to; trimmed = true }
        inner.discardBuffer(to, toKeyframe)
    }

    override fun seekToUs(positionUs: Long): Long {
        val end = inner.bufferedPositionUs
        if (positionUs < fromUs || end != C.TIME_END_OF_SOURCE && positionUs > end) { fromUs = positionUs; trimmed = false }
        return inner.seekToUs(positionUs)
    }
}

/** The length given to a converted stream, which has none (see [KeepingExtractors]). */
const val NO_LENGTH_US = 1_000_000_000_000L

/**
 * ExoPlayer's extractors, with a converted stream made seekable. ExoPlayer takes a stream without an index or a length
 * for a live one and seeks in none of it, not even in what it has. Such a seek is only made to what it has
 * (SeamlessStreams.holds); one that misses it reads the stream from its beginning.
 */
@OptIn(UnstableApi::class)
class KeepingExtractors : ExtractorsFactory {
    private val factory = DefaultExtractorsFactory()

    override fun setSubtitleParserFactory(parsers: SubtitleParser.Factory): ExtractorsFactory = apply { factory.setSubtitleParserFactory(parsers) }
    @Deprecated("ExoPlayer's")
    override fun experimentalSetTextTrackTranscodingEnabled(enabled: Boolean): ExtractorsFactory =
        apply { @Suppress("DEPRECATION") factory.experimentalSetTextTrackTranscodingEnabled(enabled) }
    override fun createExtractors(): Array<Extractor> = factory.createExtractors()
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val all = factory.createExtractors(uri, responseHeaders)
        if ("transcode=" !in uri.query.orEmpty().replace("auto-transcode=", "")) return all
        return Array(all.size) { Seekable(all[it]) }
    }

    private class Seekable(private val inner: Extractor) : Extractor by inner {
        override fun getUnderlyingImplementation(): Extractor = inner.underlyingImplementation
        override fun getSniffFailureDetails() = inner.sniffFailureDetails
        override fun init(output: ExtractorOutput) = inner.init(object : ExtractorOutput by output {
            override fun seekMap(seekMap: SeekMap) = output.seekMap(if (seekMap.isSeekable) seekMap else FromStart)
        })
    }

    private object FromStart : SeekMap {
        override fun isSeekable() = true
        override fun getDurationUs() = NO_LENGTH_US
        override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint.START)
    }
}
