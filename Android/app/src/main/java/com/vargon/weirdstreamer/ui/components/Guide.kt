package com.vargon.weirdstreamer.ui.components

import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import android.content.Context
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.vargon.weirdstreamer.R
import com.vargon.weirdstreamer.WeirdStreamerApplication
import com.vargon.weirdstreamer.api.models.GuideChannel
import com.vargon.weirdstreamer.api.models.GuideListing
import com.vargon.weirdstreamer.api.models.GuideListings
import com.vargon.weirdstreamer.api.models.GuideNow
import com.vargon.weirdstreamer.downloads.OfflinePlayback
import com.vargon.weirdstreamer.repository.ServerRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/*
 * The Guide (docs/GUIDE.md): live channels the server plans, the TV's and the phone's alike. A
 * channel plays only what's on now, from where it is: no seeking, and pausing mutes instead. The
 * TV (TvGuide.kt) and the phone (PhoneGuide.kt) draw their screens on GuideModel and GuidePlayer.
 */

/** What the player plays: a file from [seekMs] (the original) or a stream from where the channel is. */
data class GuideStream(val url: String, val seekMs: Long, val key: String, val fileStartMs: Long = 0, // fileStartMs: where a stream starts in the file
                       val original: Boolean = false, val audioTrack: Int = -1, // an original plays audioTrack itself (the server's index, -1 its default)
                       val rate: Long = 0, // the bits a second it takes, 0 not known
                       val copies: Boolean = false) // the file's video as it is: it starts at a keyframe

/** How long the TV's full-screen channel banner stays without a key. */
const val BANNER_MS = 6000L

/** The Guide channel's clips fade out over their last second, and what follows fades in over this. */
const val CLIP_FADE_MS = 1000L
const val CLIP_FADE_IN_MS = 300

/**
 * The Guide's state: the grid, the channel tuned, what it airs and how it plays. [library] is the
 * library whose own Guide it is, null the home screen's.
 */
class GuideModel(
    private val repo: ServerRepository,
    val library: String?,
    private val context: Context,
    private val scope: CoroutineScope,
    /** Settings' "Mark Guide shows watched": a show that plays to its end on the tuned channel is marked watched. */
    private val marksWatched: () -> Boolean = { false },
    /** Settings' "Automatically adjust for low bandwidth", for the Guide (Bandwidth.kt). */
    private val adjusts: () -> Boolean = { false },
) {
    /** The quality chosen in the menu, a place in transcodeModes (0 the original, else a size), for every channel
     *  until the Guide closes; null: automatic. */
    var quality by mutableStateOf<Int?>(null)
        private set
    /** The size a slow connection brought the item down to by itself; 0 none. */
    private var slowSize by mutableStateOf(0)
    /** The size the item plays in (a place in transcodeModes), 0 when it isn't made smaller. */
    val size: Int get() = quality ?: slowSize
    val qualityName: String get() = when {
        quality == null && slowSize > 0 -> "Auto (${transcodeModes[slowSize].name})"
        quality == null -> "Automatic"
        else -> transcodeModes[size].name
    }
    /** Whether the menu's Quality applies: a video plays (not a music channel's track). */
    val hasQuality: Boolean get() = stream != null && now?.channel?.kind != "music"

    fun chooseQuality(q: Int?) {
        if (q == quality) return
        quality = q
        fellBack = false
        scope.launch {
            val n = now ?: return@launch
            startSize(n)
            restartStream()
        }
    }

    /** What the item's audio takes where a small size keeps it (dolbyRate). */
    private fun sound(codecs: com.vargon.weirdstreamer.api.models.CodecsInfo?): Long =
        dolbyRate(context, codecs?.audio?.let { list -> list.firstOrNull { it.index == audioTrack } ?: list.firstOrNull { it.isDefault } ?: list.firstOrNull() })

    /** What the item starts as: smaller at once when the connection was too slow for it a while ago. */
    private suspend fun startSize(n: GuideNow) {
        slowSize = 0
        val path = n.path?.takeIf { quality == null && adjusts() && n.channel.kind != "music" } ?: return
        slowSize = codecsFor(path).let { Bandwidth.startSize(repo.streamUrlFor(path), it?.bitrate ?: 0, sound(it)) } ?: 0
    }

    /** The Guide's player and its streams (GuidePlayer's), for changing size without a break. */
    var streams: SeamlessStreams? = null
    private var leaving: GuideStream? = null // the stream playing when the one queued behind it was asked for
    private var turn = 0 // makes a stream's key new, for starting it although the player has it

    /** The connection can't keep up with what plays: on in a smaller size, unless the quality was chosen, nothing
     *  smaller helps, or the item is about to end. */
    fun tooSlow(slow: SlowWatch.Slow) {
        val coming = streams?.pending
        if (coming != null) { // it stopped before the new size could take over: that size from here, or this one again
            if (coming.up) restartStream() else switchNow(coming.mode, up = false)
            return
        }
        val n = now ?: return
        val s = stream ?: return
        val left = n.end - serverNow()
        if (quality != null || !adjusts() || n.channel.kind == "music" || left < 20_000) return
        val speed = slow.speed(s.rate)
        val smaller = slow.size(slowSize, s.rate, sound(codecs)) ?: return
        Bandwidth.remember(s.url, smaller, speed, slow.played, sound(codecs))
        // still playing, and what's arrived lasts nearly to the item's end: only the next one starts smaller
        val player = streams?.player
        if (player?.playbackState == Player.STATE_READY && left < player.bufferedPosition - player.currentPosition + 10_000) return
        goTo(smaller, up = false, orElseNow = !slow.early) // one that still plays isn't stopped for it
    }

    /** Plays the item in size [mode] because of the connection: without a break when it can be done (as far behind the
     *  channel as it is by then), else from where the channel is ([orElseNow]). */
    private fun goTo(mode: Int, up: Boolean, orElseNow: Boolean = true) {
        val n = now ?: return
        val before = stream ?: return
        scope.launch {
            fun same() = now === n && stream === before && quality == null
            if (streams?.goOver(before.fileStartMs) { position, buffered ->
                    switchFor(n, mode, up, position, buffered)?.takeIf { same() }?.also { leaving = before }
                } == true) return@launch
            if (same() && orElseNow) switchNow(mode, up)
        }
    }

    /** The item in size [mode] as a stream that can take over from the one playing; null: none can. */
    private suspend fun switchFor(n: GuideNow, mode: Int, up: Boolean, position: () -> Long, buffered: () -> Long): StreamSwitch? {
        val path = n.path ?: return null
        val whole = fellBack && !up
        val kind = streamFor(n, path, whole, mode)
        // (an original starts with its default audio track by itself)
        if (kind.original && (!SwitchPoint.indexed(codecs?.container) ||
                audioTrack >= 0 && audioTrack != (audioTracks.firstOrNull { it.isDefault } ?: audioTracks.firstOrNull())?.index)) return null
        val (ask, begins) = (if (up) SwitchPoint.up(StreamChoice.forStream(kind.url), position(), kind.original || kind.copies)
            else SwitchPoint.down(position(), buffered())?.let { it to it }) ?: return null
        val s = streamFor(n, path, whole, mode, at = ask).let { if (it.original) it else it.copy(fileStartMs = begins) }
        return StreamSwitch(up, mode, null, s.url, ask, begins, original = s.original, guide = s, rate = s.rate, sound = sound(codecs))
    }

    /** Size [mode] from where the channel is, with the break that takes. */
    fun switchNow(mode: Int, up: Boolean) {
        slowSize = mode
        if (up) fellBack = false
        restartStream()
        sayChanged(mode, up)
    }

    /** The server lost the stream (it restarted): the same one goes on where what has arrived ends, unless that lasts to
     *  the item's end. */
    suspend fun goOnFromServer() {
        val n = now ?: return
        val s = stream ?: return
        val all = streams ?: return
        if (s.original || n.path == null || n.channel.kind == "music") return
        if (n.end - serverNow() < all.player.bufferedPosition - all.player.currentPosition) return
        all.goOver(s.fileStartMs) { position, buffered ->
            val ask = SwitchPoint.down(position(), buffered()) ?: return@goOver null
            // asked for either way: it tells that the server is there
            val keyframe = StreamChoice.forStream(s.url)?.keyframeBefore(ask) ?: return@goOver null
            val begins = if (s.copies) keyframe else ask
            turn++
            val next = streamFor(n, n.path, fellBack, at = ask).copy(fileStartMs = begins)
            if (now !== n || stream !== s || next.original) return@goOver null
            leaving = s
            StreamSwitch(false, size, null, next.url, ask, begins, original = false, guide = next, rate = next.rate, sound = sound(codecs), again = true)
        }
    }

    /** The stream queued has taken over in the player. */
    fun tookOver(switch: StreamSwitch) {
        val s = switch.guide ?: return
        val n = now ?: return
        // another item or choice came meanwhile: that starts now
        if (stream !== leaving || !s.key.startsWith("${n.channel.number}|${n.start}|")) return
        if (switch.again) { stream = s; return }
        slowSize = switch.mode
        if (switch.up) fellBack = false
        stream = s
        sayChanged(switch.mode, switch.up)
    }

    private fun sayChanged(mode: Int, up: Boolean) =
        android.widget.Toast.makeText(context, Bandwidth.note(up, mode, codecs?.takeIf { codecsPath == now?.path }?.video),
            android.widget.Toast.LENGTH_SHORT).show()

    /** What plays when a slow connection made it smaller, for going back up; null when it didn't. */
    fun smallerStream(): Smaller? {
        val n = now ?: return null
        val s = stream ?: return null
        if (quality != null || slowSize == 0 || !adjusts() || n.channel.kind == "music") return null
        return Smaller(s.url, slowSize, 0, codecs?.takeIf { codecsPath == n.path }?.bitrate ?: 0, n.end - serverNow(), sound(codecs))
    }

    /** The connection is fast enough again for [mode]. */
    fun faster(mode: Int) = goTo(mode, up = true)

    var data by mutableStateOf<GuideListings?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var channel by mutableStateOf<Int?>(null)
        private set
    var now by mutableStateOf<GuideNow?>(null)
        private set
    /** The program whose details show: the one chosen in the grid, else the channel's. */
    var selected by mutableStateOf<Pair<GuideChannel, GuideListing>?>(null)
    var stream by mutableStateOf<GuideStream?>(null)
        private set
    var muted by mutableStateOf(false)
    /** Full screen. On the TV, going full screen clears [previousChannel]: Back's channel is one tuned in the grid. */
    var fullscreen by mutableStateOf(false)
        private set
    fun showFullscreen(on: Boolean) {
        if (on) { previousChannel = null; previousName = null }
        fullscreen = on
    }
    /** A hint shown for a few seconds over the TV's full screen ("Hold Back to leave the Guide"). */
    var hint by mutableStateOf<String?>(null)
        private set
    private var hintJob: Job? = null
    fun showHint(text: String) {
        hint = text
        hintJob?.cancel()
        hintJob = scope.launch { delay(4000); hint = null }
    }
    /** Shown for a few seconds after tuning: the channel's number (or the digits being typed). */
    var osd by mutableStateOf<String?>(null)
    var osdLogo by mutableStateOf<GuideChannel?>(null)
    /** The TV's full-screen channel banner: the channel whose logo, number and program on now it shows (the tuned
     *  one when it opens; Up and Down move it through the channels, OK tunes to it), null while hidden. It hides
     *  after [BANNER_MS] untouched. */
    var banner by mutableStateOf<Int?>(null)
        private set
    /** The time whose program the banner shows (null: the one on now). Right and Left step it through the channel's
     *  programs; Up and Down keep it, showing the next channel's program at that time. */
    var bannerAt by mutableStateOf<Long?>(null)
        private set
    private var bannerJob: Job? = null
    /** The channel tuned in the TV grid before this one, for its Back (null: none, Back already went to it, or full
     *  screen since). Its name too, so a channel renumbered by a planning isn't taken for it. */
    var previousChannel by mutableStateOf<Int?>(null)
        private set
    private var previousName: String? = null
    /** [previousChannel] while the Guide still has it under that number and name. */
    fun previousStillThere(): Int? = previousChannel?.takeIf { n ->
        data?.channels.orEmpty().any { it.number == n && it.name == previousName }
    }

    /** The item playing's tracks (the codecs report), its audio track chosen (the server's index; -1 the default) and
     *  its subtitles (the server's, drawn over the picture): chosen in the TV's menu, for this item only. */
    var codecs by mutableStateOf<com.vargon.weirdstreamer.api.models.CodecsInfo?>(null)
        private set
    var audioTrack by mutableIntStateOf(-1)
        private set
    var subtitles by mutableStateOf<ServerSubtitles?>(null)
        private set
    private var codecsPath: String? = null
    private var itemKey: String? = null

    /** Full screen's picture on the TV, as its menu sets it (the normal player's): the aspect ratio and fill, kept while
     *  the Guide is open; zoom, pan and rotation, for the item playing. */
    var aspectIndex by mutableIntStateOf(0)
    var fillSteps by mutableIntStateOf(0)
    var zoom by mutableFloatStateOf(1f)
    var panX by mutableFloatStateOf(0f)
    var panY by mutableFloatStateOf(0f)
    var rotation by mutableFloatStateOf(0f)
    var zoomMode by mutableStateOf(false)
    /** Bumped each second, for the time line. */
    var clock by mutableStateOf(0L)
        private set
    /** The program's voice-over while it plays (the program is lowered under it), for a report. */
    var voiceOverOn by mutableStateOf<com.vargon.weirdstreamer.api.models.GuideVoiceOver?>(null)
        private set
    /** The credits squeezed into the corner beside what's next. */
    var squeezed by mutableStateOf(false)
        private set
    private var voiceJob: Job? = null
    /** Where the player is in the file now, ms (GuidePlayer's), or null before it has the item. */
    var playerPosition: (() -> Long?)? = null
    /** The Weather channel's forecast, while it's tuned. */
    var weather by mutableStateOf<com.vargon.weirdstreamer.api.models.GuideWeather?>(null)
        private set
    private var weatherAt = 0L
    /** The music under the Weather channel and the Guide channel's cards (its own player). */
    val music: ExoPlayer by lazy { guideExoPlayer(context).also { it.volume = if (muted) 0f else 1f } }
    private var musicUsed = false

    private var skew = 0L // the server's clock less this one's
    private var nowJob: Job? = null
    private var osdJob: Job? = null
    private var digits = ""
    private var digitJob: Job? = null
    private var fellBack = false
    private val prefs = context.getSharedPreferences("guide", Context.MODE_PRIVATE)
    private val lastKey = "channel:" + repo.address + ":" + (library ?: "")

    fun serverNow(): Long = System.currentTimeMillis() + skew

    /** Loads the grid and tunes to the last channel watched here (else the first); keeps the grid current. */
    fun start() {
        scope.launch {
            loadGrid()
            val channels = data?.channels.orEmpty()
            if (channels.isNotEmpty() && channel == null) {
                val last = prefs.getInt(lastKey, -1)
                tune((channels.firstOrNull { it.number == last } ?: channels.first()).number)
            }
            while (isActive) {
                delay(1000)
                clock = serverNow()
                val from = data?.from ?: continue
                if (serverNow() >= from + HALF_HOUR) loadGrid() // keeps the hours loaded
            }
        }
    }

    /** Loads the grid from the current half hour, keeping as many hours as were loaded (at least 3½). */
    suspend fun loadGrid() {
        val from = serverNow() / HALF_HOUR * HALF_HOUR
        val hours = maxOf(3.5, ((data?.to ?: 0L) - from) / 3_600_000.0)
        repo.guideListings(library, hours).onSuccess {
            skew = it.now - System.currentTimeMillis()
            data = it
            error = null
        }.onFailure { if (data == null) error = it.message }
    }

    private var extending = false

    /** Loads the next 3 hours onto the grid (scrolled near its end), up to as far as the plan reaches. */
    fun extendGrid() {
        val d = data ?: return
        if (extending || d.until in 1..d.to) return
        extending = true
        scope.launch {
            repo.guideListings(library, 3.0, d.to).onSuccess { more ->
                val current = data ?: return@onSuccess
                if (current.to != d.to) return@onSuccess // reloaded meanwhile
                val byNumber = more.channels.associateBy { it.number }
                data = current.copy(to = more.to, until = more.until, channels = current.channels.map { c ->
                    val add = byNumber[c.number]?.listings.orEmpty()
                    val have = c.listings.orEmpty()
                    // a program across the boundary comes in both: kept once
                    c.copy(listings = have + add.filter { a -> have.none { it.start == a.start } })
                })
            }
            extending = false
        }
    }

    fun logoUrl(c: GuideChannel, width: Int, color: String = "ffffff") = repo.guideLogoUrl(c, width, color)

    fun posterUrl(poster: String?) = repo.absoluteUrl(poster)

    /** Tunes to a channel: plays what it airs now, from where it is. In the TV grid the channel left is kept for its
     *  Back, unless this is that Back ([back]): then there's none, and the next Back goes full screen. Full screen
     *  keeps none. */
    fun tune(number: Int, back: Boolean = false) {
        val changed = channel != number
        if (back || fullscreen) { previousChannel = null; previousName = null }
        else if (changed && channel != null) {
            previousChannel = channel
            previousName = data?.channels?.firstOrNull { it.number == channel }?.name
        }
        channel = number
        prefs.edit().putInt(lastKey, number).apply()
        if (changed) showOsd("$number", data?.channels?.firstOrNull { it.number == number })
        nowJob?.cancel()
        nowJob = scope.launch { follow(number) }
    }

    /** The next or previous channel in the grid's order. */
    fun surf(step: Int) {
        val channels = data?.channels.orEmpty()
        if (channels.isEmpty()) return
        val i = channels.indexOfFirst { it.number == channel }
        tune(channels[((i + step) % channels.size + channels.size) % channels.size].number)
    }

    /** Shows the banner on channel [number] (or keeps it there), hiding it after [BANNER_MS] untouched. */
    fun showBanner(number: Int) {
        banner = number
        bannerJob?.cancel()
        bannerJob = scope.launch {
            delay(BANNER_MS)
            banner = null
            bannerAt = null
        }
    }

    /** The program the banner shows on [c]: the one at [bannerAt], else on now. */
    fun bannerListing(c: GuideChannel): GuideListing? = listingAt(c, bannerAt?.takeIf { it > serverNow() } ?: serverNow())

    /** Whether the banner shows a program on now (OK tunes to it) rather than a later one (OK does nothing). */
    val bannerOnNow: Boolean get() = bannerAt.let { it == null || it <= serverNow() }

    /** Steps the banner through its channel's programs: [step] 1 the next, -1 back toward the one on now. */
    fun stepBanner(step: Int) {
        val n = banner ?: return
        val c = data?.channels?.firstOrNull { it.number == n } ?: return
        val now = serverNow()
        val at = bannerAt?.takeIf { it > now } ?: now
        val list = c.listings.orEmpty()
        val shown = listingAt(c, at)
        if (step > 0) {
            val next = list.firstOrNull { it.start >= (shown?.end ?: at) && it.start > at }
            if (next != null) {
                bannerAt = next.start
                if (next.end > (data?.to ?: 0L) - 2 * HALF_HOUR) extendGrid() // the next hours, as the grid loads them
            } else extendGrid()
        } else if (bannerAt != null) {
            val prev = list.lastOrNull { it.end <= (shown?.start ?: at) && it.start < at }
            bannerAt = if (prev == null || prev.start <= now) null else prev.start
        }
        showBanner(n)
    }

    /** Moves the banner to the next or previous channel in the grid's order, without tuning. */
    fun moveBanner(step: Int) {
        val channels = data?.channels.orEmpty()
        if (channels.isEmpty()) return
        val i = channels.indexOfFirst { it.number == (banner ?: channel) }
        showBanner(channels[((i + step) % channels.size + channels.size) % channels.size].number)
    }

    fun hideBanner() {
        bannerJob?.cancel()
        banner = null
        bannerAt = null
    }

    /** What [c] airs now, from the grid. */
    fun listingNow(c: GuideChannel): GuideListing? = listingAt(c, serverNow())

    /** What [c] airs at [t], from the grid. */
    fun listingAt(c: GuideChannel, t: Long): GuideListing? = c.listings?.firstOrNull { it.start <= t && t < it.end }

    /** The file playing and where in it (ms), when it's a library's program (not filler, a bumper or a channel of its
     *  own's): what "Jump to Original" opens in the normal player. */
    fun originalAt(): Pair<String, Long>? {
        val n = now ?: return null
        if (n.kind != "program" || n.channel.kind.isNotEmpty()) return null
        val path = n.path ?: return null
        val at = playerPosition?.invoke() ?: ((n.offset * 1000).toLong() + serverNow() - n.serverTime)
        return path to at.coerceAtLeast(0)
    }

    /** A digit of a channel's number typed: tunes once the typing stops. */
    fun typeDigit(d: Int) {
        digits = (digits + d).takeLast(3)
        osd = digits
        osdLogo = null
        digitJob?.cancel()
        digitJob = scope.launch {
            delay(1500)
            val n = digits.toIntOrNull()
            digits = ""
            if (n != null && data?.channels.orEmpty().any { it.number == n }) tune(n) else osd = null
        }
    }

    private fun showOsd(text: String, c: GuideChannel?) {
        osd = text
        osdLogo = c
        osdJob?.cancel()
        osdJob = scope.launch {
            delay(4000)
            osd = null
            osdLogo = null
        }
    }

    // Follows the channel: what it airs, and when that ends, what's next.
    private suspend fun follow(number: Int) {
        while (scope.isActive && channel == number) {
            val r = repo.guideNow(number, library)
            val n = r.getOrNull()
            if (n == null) {
                now = null
                stream = null
                error = r.exceptionOrNull()?.message
                delay(30_000)
                continue
            }
            skew = n.serverTime - System.currentTimeMillis()
            // A show that just played to its end on this channel, with the setting on: marked watched
            val ended = now
            if (ended != null && ended.kind == "program" && ended.channel.number == number && ended.channel.kind.isEmpty() &&
                n.start >= ended.end && marksWatched()) {
                scope.launch { repo.guideWatched(number, library, ended.start) }
            }
            now = n
            fellBack = false
            if (n.channel.kind == "weather") scope.launch { loadWeather() }
            // the details follow the channel unless something else on it was picked
            val c = data?.channels?.firstOrNull { it.number == number }
            val l = c?.listings?.firstOrNull { it.start <= n.start && n.start < it.end }
            if (c != null && l != null && (selected?.first?.number != number || (selected?.second?.end ?: 0) <= serverNow())) {
                selected = c to l
            }
            // The Weather channel and the Guide channel's cards are drawn, with music; the rest plays
            if (n.channel.kind == "weather" || n.channel.kind == "guide" && n.kind == "promo") {
                stream = null
                playMusic(n)
            } else {
                stopMusic()
                newItem(n)
                startSize(n)
                play(n.path?.takeIf { n.kind != "bumper" }?.let { streamFor(n, it, transcode = false) })
            }
            scheduleVoiceOver(n)
            delay((n.end - serverNow()).coerceAtLeast(0) + 50)
        }
    }

    /** A new item on the channel: its tracks and choices start over, its subtitles as every player starts them (the
     *  account's subtitle language when subtitles are on, else forced lines). Going on with the same item keeps them. */
    private fun newItem(n: GuideNow) {
        val key = "${n.channel.number}|${n.start}|${n.path}"
        if (key == itemKey) return
        itemKey = key
        audioTrack = -1
        zoom = 1f; panX = 0f; panY = 0f; rotation = 0f; zoomMode = false
        val path = n.path?.takeIf { n.kind != "bumper" && n.channel.kind != "guide" && n.channel.kind != "music" }
        if (path == null) { codecs = null; codecsPath = null } // a bumper has no tracks: no Audio button from the last item
        val subs = path?.let { ServerSubtitles.forStream(repo.streamUrlFor(it)) }
        subtitles = subs
        if (subs != null) scope.launch {
            subs.load()
            if (subtitles !== subs) return@launch
            val start = subs.preferred.takeIf { it >= 0 && subs.tracks.getOrNull(it)?.let { t -> t.text || drawnAsPgs(t) } == true }
                ?: subs.tracks.indexOfFirst { it.forced && it.text }
            if (start >= 0) subs.select(start)
            val c = codecsFor(path)
            subs.useForcedLanguage((c?.audio?.firstOrNull { it.isDefault } ?: c?.audio?.firstOrNull())?.language)
        }
    }

    private suspend fun codecsFor(path: String): com.vargon.weirdstreamer.api.models.CodecsInfo? {
        if (codecsPath == path && codecs != null) return codecs
        val c = repo.codecs(path)
        codecsPath = path
        codecs = c
        return c
    }

    /** How the item plays: the file itself, seeked, where this device plays it (and the audio track chosen); else the
     *  server's stream from where the channel is (the video copied when it can be, the audio as it plays), with the
     *  chosen audio track and a picture subtitle burned in. In size [size]; [at]: from there in the file instead, to
     *  follow what plays. */
    private suspend fun streamFor(n: GuideNow, path: String, transcode: Boolean, size: Int = this.size, at: Long? = null): GuideStream {
        // where the server said it is in the file, plus the time since
        val offset = at ?: ((n.offset * 1000).toLong() + serverNow() - n.serverTime).coerceAtLeast(0)
        if (n.channel.kind == "music") {
            // a music channel's track: as the music player plays it (the original, else converted from here)
            val t = n.track ?: com.vargon.weirdstreamer.api.models.MusicTrack(path = path)
            val query = if (transcode) "&audiocodec=aac&bitrate=256k" else com.vargon.weirdstreamer.music.MusicPlayer.queryFor(t, "original")
            val key = "${n.channel.number}|${n.start}|$transcode"
            if (query.isEmpty()) return GuideStream(repo.streamUrlFor(path), offset, key, original = true)
            val start = if (offset > 1000) "&start=" + String.format(Locale.US, "%.3f", offset / 1000.0) else ""
            return GuideStream(repo.streamUrlFor(path, "$query$start"), 0, key,
                fileStartMs = if (offset > 1000) offset else 0)
        }
        val codecs = codecsFor(path)
        if (streams?.pending != null) turn++ // what plays was given an end: started anew even if it stays the same
        val burnIn = subtitles?.burnIn ?: -1
        val mode = transcodeModes[size]
        val whole = transcode || mode.rate > 0 // all of it transcoded
        if (!whole && burnIn < 0 && codecs != null && OfflinePlayback.of(context, codecs, 0, 0, audioTrack).plays) {
            return GuideStream(repo.streamUrlFor(path), offset, "${n.channel.number}|${n.start}|original|$turn", original = true, audioTrack = audioTrack,
                rate = codecs.bitrate)
        }
        val video = codecs?.video
        val copy = !whole && burnIn < 0 && video?.codec == "h264" && video.pixFmt in listOf("yuv420p", "yuvj420p")
        val track = codecs?.audio?.let { list -> list.firstOrNull { it.index == audioTrack } ?: list.firstOrNull { it.isDefault } ?: list.firstOrNull() }
        val audio = if (transcode) AudioStep.STEREO // what's left after a failure
            else audioLadder(track, AudioOutput.current(context), mode).first()
        val start = offset
        val query = buildString {
            append(if (copy) "&transcode=audio" else "&transcode=1")
            append(audio.query)
            if (audioTrack >= 0) append("&audio=$audioTrack")
            if (burnIn >= 0) append("&subtitle=$burnIn")
            if (!copy) append(transcodeQuery(mode))
            if (start > 1000) append("&start=" + String.format(Locale.US, "%.2f", start / 1000.0))
        }
        val key = "${n.channel.number}|${n.start}|$transcode|$audioTrack|$burnIn|$size|$turn"
        return GuideStream(repo.streamUrlFor(path, query), 0, key, fileStartMs = if (start > 1000) start else 0,
            rate = if (copy) codecs?.bitrate ?: 0 else mode.takes(sound(codecs)), copies = copy)
    }

    /** The audio tracks of the item playing, for the menu's Audio (more than one). */
    val audioTracks: List<com.vargon.weirdstreamer.api.models.AudioTrackInfo> get() = codecs?.audio.orEmpty()

    /** The audio track playing (the server's index): the one chosen, else the file's default. */
    val shownAudioTrack: Int get() = audioTrack.takeIf { it >= 0 } ?: (audioTracks.firstOrNull { it.isDefault } ?: audioTracks.firstOrNull())?.index ?: -1

    /** Plays audio track [index] (the server's) of the item: an original plays it itself where the device decodes it,
     *  else the server's stream from where the channel is. */
    fun chooseAudio(index: Int) {
        val n = now ?: return
        val path = n.path ?: return
        if (index == shownAudioTrack && audioTrack >= 0) return
        audioTrack = index
        subtitles?.useForcedLanguage(audioTracks.firstOrNull { it.index == index }?.language)
        scope.launch { play(streamFor(n, path, transcode = fellBack)) }
    }

    /** Shows subtitle track [index] (a place in the subtitles' tracks; -1 none). Drawn over the picture, so only a
     *  picture track that can't be drawn (burned into a stream) restarts it. */
    fun chooseSubtitle(index: Int) {
        val subs = subtitles ?: return
        val before = subs.burnIn
        subs.select(index)
        if (subs.burnIn != before) restartStream()
    }

    /** A downloaded subtitle selected itself: a burned-in track before it ends. */
    fun subtitleDownloaded(burnedBefore: Int) {
        if (burnedBefore >= 0) restartStream()
    }

    /** Has the player play [s]. A copied video begins at the keyframe before where it was asked to: where that is, for the
     *  position in the file (subtitles, voice-overs, a change of size), comes a moment after. */
    private fun play(s: GuideStream?) {
        stream = s
        if (s?.copies == true) scope.launch {
            val begins = StreamChoice.forStream(s.url)?.startOf(s.fileStartMs) ?: return@launch
            if (stream === s) stream = s.copy(fileStartMs = begins)
        }
    }

    private fun restartStream() {
        val n = now ?: return
        val path = n.path ?: return
        scope.launch { play(streamFor(n, path, transcode = fellBack)) }
    }

    /** The player failed on what it was given: a full transcode from where the channel is, once. Or the stream is
     *  [gone] from the server: the same again from where the channel is. */
    fun playerFailed(gone: Boolean = false) {
        val n = now ?: return
        val path = n.path ?: return
        if (gone && stream?.original == false) { restartStream(); return }
        if (fellBack) return
        fellBack = true
        scope.launch { play(streamFor(n, path, transcode = true)) }
    }

    /** The program's voice-over when the player reaches its place in the file (the player's own
     *  position, so it lines up with the picture even after a stall): the squeeze, then the announcer
     *  (on the music's player, which is quiet during programs), then back. */
    private fun scheduleVoiceOver(n: GuideNow) {
        endVoiceOver()
        val vo = n.voiceOver ?: return
        if (n.kind != "program") return
        fun filePos() = playerPosition?.invoke()?.let { it / 1000.0 } ?: (n.offset + (serverNow() - n.serverTime) / 1000.0)
        val end = vo.at + vo.seconds
        if (filePos() >= end) return
        voiceJob = scope.launch {
            suspend fun until(secs: Double) {
                while (filePos() < secs) delay(250)
            }
            if (vo.squeezeAt > 0) {
                until(vo.squeezeAt)
                squeezed = true
            }
            until(vo.at)
            val url = repo.absoluteUrl(vo.url) ?: return@launch
            val into = ((filePos() - vo.at) * 1000).toLong().coerceAtLeast(0)
            musicUsed = true
            music.volume = if (muted) 0f else 1f
            music.setMediaItem(MediaItem.Builder().setUri(url).setMediaId(url).build(), into)
            music.prepare()
            music.playWhenReady = true
            voiceOverOn = vo
            until(end + 0.3)
            voiceOverOn = null
        }
    }

    private fun endVoiceOver() {
        voiceJob?.cancel()
        voiceJob = null
        if (voiceOverOn != null) stopMusic()
        voiceOverOn = null
        squeezed = false
    }

    /** Reports the voice-over playing, heard said wrong. */
    suspend fun reportVoiceOver(): Result<Unit> {
        val vo = voiceOverOn ?: return Result.failure(Exception("No voice-over"))
        return repo.reportVoiceOver(channel ?: 0, vo.line, vo.announcer)
    }

    /** Plays the item's music from where the clock says (going on if it's already that track). */
    private fun playMusic(n: GuideNow) {
        val m = n.music ?: return stopMusic()
        val url = repo.absoluteUrl(m.url) ?: return
        val at = ((m.offset * 1000).toLong() + serverNow() - n.serverTime).coerceAtLeast(0)
        musicUsed = true
        music.volume = if (muted) 0f else 1f
        if (music.currentMediaItem?.mediaId == url && music.playbackState != Player.STATE_IDLE) {
            if (kotlin.math.abs(music.currentPosition - at) > 3000) music.seekTo(at)
        } else {
            music.setMediaItem(MediaItem.Builder().setUri(url).setMediaId(url).build(), at)
            music.prepare()
        }
        music.playWhenReady = true
    }

    private fun stopMusic() {
        if (!musicUsed) return
        music.stop()
        music.clearMediaItems()
    }

    /** The music's credit line while it plays ("♪ …"), else null. */
    fun musicCredit(): String? = now?.music?.let { m -> (m.credit.ifBlank { m.title }).takeIf { it.isNotBlank() }?.let { "♪ $it" } }

    /** Reads the forecast (the server keeps it 10 minutes; asked again after 5). */
    suspend fun loadWeather() {
        // after 5 minutes, or 30 seconds while the regional and national pages aren't in yet (the server reads them
        // in the background)
        val fresh = if (weather?.national != null) 5 * 60_000 else 30_000
        if (weather != null && System.currentTimeMillis() - weatherAt < fresh) return
        repo.guideWeather().onSuccess {
            weather = it
            weatherAt = System.currentTimeMillis()
        }.onFailure { if (weather == null) weather = com.vargon.weirdstreamer.api.models.GuideWeather(error = it.message) }
    }

    fun weatherIconUrl(name: String) = repo.weatherIconUrl(name)

    fun weatherMapUrl(path: String) = repo.weatherMapUrl(path)

    fun weatherRadarUrl() = repo.weatherRadarUrl(serverNow())

    fun stop() {
        endVoiceOver()
        subtitles = null
        nowJob?.cancel()
        stream = null
        now = null
        if (musicUsed) music.release()
    }

    companion object {
        const val HALF_HOUR = 30 * 60 * 1000L
    }
}

/** A time of day as the device shows them ("8:30 PM"). */
fun guideTime(context: Context, ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))

/**
 * A grid row's programs, each with where it's drawn from. The program on now that began after the grid's left edge
 * (at the quarter past or to the hour) fills the grid from that edge once the one before it has ended: its "(7:15)"
 * says when it began, and the ended program, a sliver of the past, isn't drawn. As the web's guideRowListings.
 */
fun gridRow(listings: List<GuideListing>, from: Long, now: Long): List<Pair<GuideListing, Long>> {
    val on = listings.firstOrNull { it.start <= now && now < it.end }
    if (on == null || on.start <= from || on.start >= from + GuideModel.HALF_HOUR) return listings.map { it to it.start }
    return listings.filter { it === on || it.end > on.start }.map { it to if (it === on) from else it.start }
}

/** [gridRow] for a row of the grid starting at [from], drawn again when the clock passes its quarter hour (programs
 *  start on quarters, so the quarter is the only time inside the first half hour it can change). */
@androidx.compose.runtime.Composable
fun rememberGridRow(model: GuideModel, listings: List<GuideListing>, from: Long): List<Pair<GuideListing, Long>> {
    val at by androidx.compose.runtime.remember(from) {
        androidx.compose.runtime.derivedStateOf {
            val quarter = from + GuideModel.HALF_HOUR / 2
            if ((model.clock.takeIf { it > 0 } ?: model.serverNow()) >= quarter) quarter else from
        }
    }
    return androidx.compose.runtime.remember(listings, from, at) { gridRow(listings, from, at) }
}

/** A program's start, "(8:15 PM)", when it's at a quarter past or to the hour (the grid's times are half hours); else null. */
fun quarterStart(context: Context, ms: Long): String? =
    if (java.util.Calendar.getInstance().apply { timeInMillis = ms }.get(java.util.Calendar.MINUTE) % 30 != 0)
        "(${guideTime(context, ms)})" else null

/** A day other than today as "Fri, Nov 27 " (before a time), else "". */
fun guideDay(ms: Long): String {
    val day = java.text.SimpleDateFormat("yyyyMMdd", Locale.getDefault())
    if (day.format(Date(ms)) == day.format(Date())) return ""
    return java.text.SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(ms)) + " "
}

/** A half hour's label in the grid: its time, or the day at midnight ("Fri, Nov 27"). */
fun guideTimeOrDay(context: Context, ms: Long): String {
    val c = java.util.Calendar.getInstance().apply { timeInMillis = ms }
    return if (c.get(java.util.Calendar.HOUR_OF_DAY) == 0 && c.get(java.util.Calendar.MINUTE) == 0)
        java.text.SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(ms)) else guideTime(context, ms)
}

/**
 * The Guide's player: what the channel airs, or the card between programs. One [player] for the
 * small window and full screen alike, so switching keeps playing.
 */
/** The Guide's Quality choices: automatic (null), then the original (0) and the sizes in transcodeModes. */
val GUIDE_QUALITIES: List<Int?> = listOf(null, 0) + transcodeModes.indices.filter { transcodeModes[it].rate > 0 }

/** Full screen's aspect ratios (TV menu): its own, then those the normal player offers. */
val GUIDE_ASPECTS = listOf<Pair<String, Float?>>("Original" to null, "16:9" to 16f / 9f, "21:9" to 21f / 9f, "4:3" to 4f / 3f, "5:4" to 5f / 4f, "1:1" to 1f)

@OptIn(UnstableApi::class)
@Composable
fun GuidePlayer(model: GuideModel, streams: SeamlessStreams, modifier: Modifier = Modifier,
                /** Full screen: the picture as the TV menu sets it (aspect, fill, zoom, rotation), and the subtitles at this size. */
                fullScreen: Boolean = false, subtitleSize: TextUnit = 26.sp) {
    val stream = model.stream
    val player = streams.player
    LaunchedEffect(stream?.key, stream?.url) {
        if (stream == null) {
            streams.stop()
            return@LaunchedEffect
        }
        // Going full screen (or back) places this anew with the same player: what it already plays goes on, as does a
        // stream that took over by itself.
        if (player.currentMediaItem?.mediaId == stream.key && player.playbackState != Player.STATE_IDLE) return@LaunchedEffect
        streams.play(stream.url, stream.seekMs, stream.key)
        player.prepare()
        player.playWhenReady = true
    }
    // The Guide channel's clips (its previews and commercials) fade out, picture and sound, over their last
    // CLIP_FADE_MS, by the server's clock; the next item fades in once its first frame shows (so the last one's
    // last frame doesn't flash back first).
    val fade = remember { Animatable(1f) }
    val playing = model.now
    LaunchedEffect(playing?.start, playing?.channel?.number, playing?.path) {
        val n = playing ?: return@LaunchedEffect
        if (n.channel.kind != "guide" || n.path == null) return@LaunchedEffect
        val left = n.end - model.serverNow()
        if (left > CLIP_FADE_MS) delay(left - CLIP_FADE_MS)
        fade.animateTo(0f, tween(minOf(left, CLIP_FADE_MS).toInt().coerceAtLeast(1), easing = LinearEasing))
    }
    val fadeScope = rememberCoroutineScope()
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                fadeScope.launch { fade.animateTo(1f, tween(CLIP_FADE_IN_MS)) }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    // muted, or lowered under the announcer, and faded with the picture
    LaunchedEffect(player) {
        snapshotFlow { Triple(model.muted, model.voiceOverOn, fade.value) }.collect { (muted, voice, f) ->
            player.volume = (if (muted) 0f else if (voice != null) 0.3f else 1f) * f
            model.music.volume = if (muted) 0f else 1f
        }
    }
    // where the player is in the file: its position plus where its stream started
    DisposableEffect(player, stream?.key) {
        model.playerPosition = {
            val s = model.stream
            if (s != null && player.currentMediaItem?.mediaId == s.key &&
                (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING))
                player.currentPosition + s.fileStartMs else null
        }
        onDispose { }
    }
    // An original plays the audio track chosen itself, once the player has the file's tracks.
    val currentStream by androidx.compose.runtime.rememberUpdatedState(stream)
    fun applyAudio() {
        val s = currentStream ?: return
        if (!s.original || player.currentMediaItem?.mediaId != s.key) return
        selectAudioTrack(player, s.audioTrack, model.audioTracks.size)
    }
    LaunchedEffect(stream) { applyAudio() }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) = applyAudio()
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) streams.switched()?.let { model.tookOver(it) }
            }
            override fun onPlayerError(error: PlaybackException) {
                val coming = streams.pending
                if (coming != null) model.switchNow(coming.mode, coming.up) // it couldn't take over: played by itself
                else model.playerFailed(streamGone(error))
            }
            // Live TV doesn't pause: a pause from outside (a headset's button) mutes instead.
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && model.stream != null && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                    model.muted = true
                    player.playWhenReady = true
                }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    KeepLostStreams(streams, stream?.original == false, again = { model.playerFailed(gone = true) }) { model.goOnFromServer() }
    WatchBandwidth(player, stream != null, smaller = { model.smallerStream() }, onFaster = { model.faster(it) }, streams = streams) {
        model.tooSlow(it)
    }
    val now = model.now
    // A channel of its own: the Guide channel's picture on top with every channel's listings below;
    // the Weather channel's pages over it all
    val kind = now?.channel?.kind ?: model.data?.channels?.firstOrNull { it.number == model.channel }?.kind ?: ""
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        // a voice-over's squeeze: the credits shrink into the corner beside what's next
        val squeeze by androidx.compose.animation.core.animateFloatAsState(if (model.squeezed && kind.isEmpty()) 1f else 0f,
            androidx.compose.animation.core.tween(600), label = "squeeze")
        if (squeeze > 0f) UpNextCard(model, now, squeeze, Modifier.fillMaxSize())
        Box(when {
            kind == "guide" -> Modifier.fillMaxWidth().fillMaxHeight(0.58f).align(Alignment.TopCenter)
            squeeze > 0f -> Modifier.align(Alignment.TopStart).fillMaxWidth(1f - 0.48f * squeeze).fillMaxHeight(1f - 0.48f * squeeze)
                .padding(start = (16 * squeeze).dp, top = (12 * squeeze).dp)
            else -> Modifier.fillMaxSize()
        }) {
            val videoShape = { player.videoSize.let { if (it.height > 0) it.width * it.pixelWidthHeightRatio / it.height else 0f } }
            // the picture's transform, as the normal player's: rotation, the aspect's stretch, fill, zoom and pan
            val aspect = if (fullScreen) GUIDE_ASPECTS.getOrNull(model.aspectIndex)?.second else null
            var screen by remember { mutableStateOf(androidx.compose.ui.geometry.Size.Zero) }
            val transform: androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit = {
                if (fullScreen) {
                    rotationZ = model.rotation
                    val shape = videoShape().takeIf { it > 0f } ?: (16f / 9f)
                    val turnScale = rotationFit(screen, aspect ?: shape, model.rotation)
                    val stretchX = if (aspect != null && aspect > shape) aspect / shape else 1f
                    val stretchY = if (aspect != null && aspect <= shape) shape / aspect else 1f
                    val common = (1f + model.fillSteps * 0.005f) * model.zoom * turnScale
                    scaleX = common * stretchX; scaleY = common * stretchY
                    translationX = model.panX; translationY = model.panY
                }
            }
            Box(Modifier.fillMaxSize().onSizeChanged { screen = androidx.compose.ui.geometry.Size(it.width.toFloat(), it.height.toFloat()) }, contentAlignment = Alignment.Center) {
                Box(if (aspect != null) Modifier.aspectRatio(aspect) else Modifier.fillMaxSize()) {
                    AndroidView(
                        factory = { ctx ->
                            (LayoutInflater.from(ctx).inflate(R.layout.texture_video_view, null) as PlayerView).apply {
                                useController = false
                                this.player = player
                            }
                        },
                        update = { it.player = player },
                        // the view going (to full screen or back) lets go of the picture, so the new one gets it
                        onRelease = { it.player = null },
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }.graphicsLayer(transform)
                    )
                    // ASS subtitles are placed on the picture, moved with it
                    model.subtitles?.takeIf { fullScreen && stream != null && it.styled }?.let { subs ->
                        AssSubtitle(subs, position = { model.playerPosition?.invoke() ?: 0L }, videoAspect = videoShape,
                            modifier = Modifier.fillMaxSize().graphicsLayer(transform))
                    }
                }
            }
            if (fullScreen && stream != null && !model.squeezed)
                SubtitleOverlay(model.subtitles, position = { model.playerPosition?.invoke() ?: 0L }, fontSize = subtitleSize,
                    bottomPadding = 48.dp, videoAspect = videoShape, drawsStyled = false)
            when {
                kind == "weather" -> {}
                kind == "guide" && stream == null -> GuidePromo(model, now)
                stream == null -> GuideCard(model, now)
                kind == "guide" && now?.kind == "preview" -> PreviewCaption(now, Modifier.align(Alignment.BottomStart))
            }
        }
        if (kind == "guide") GuideListings(model, Modifier.fillMaxWidth().fillMaxHeight(0.42f).align(Alignment.BottomCenter))
        if (kind == "weather") WeatherScreen(model, Modifier.fillMaxSize())
        if (kind == "music" && stream != null) MusicChannelScreen(model, now, Modifier.fillMaxSize())
        // the channel's number and logo for a few seconds after tuning, as a cable box shows them
        model.osd?.let {
            GuideText(it, Modifier.align(Alignment.TopEnd).padding(12.dp), 28.sp, Color(0xFF7CFC00), mono = true)
        }
        model.osdLogo?.let { c ->
            AsyncImage(model = model.logoUrl(c, 512), contentDescription = null,
                modifier = Modifier.align(Alignment.TopStart).padding(12.dp).fillMaxWidth(0.22f))
        }
    }
}

/** The card between programs: "We'll be right back" or "Up next", with the channel's logo. */
@Composable
private fun GuideCard(model: GuideModel, now: GuideNow?) {
    val context = LocalContext.current
    val color = runCatching { Color(android.graphics.Color.parseColor(now?.channel?.color ?: "#6A3A62")) }
        .getOrDefault(Color(0xFF6A3A62))
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Brush.radialGradient(listOf(color, Color(0xFF0B0B1E)))),
        contentAlignment = Alignment.Center
    ) {
        val w = maxWidth.value
        val next = now?.next
        Row(Modifier.fillMaxSize().padding((w * 0.05f).dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((w * 0.04f).dp)) {
            next?.poster?.let {
                AsyncImage(model = model.posterUrl(it), contentDescription = null, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxHeight(0.8f).width((w * 0.22f).dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy((w * 0.01f).dp)) {
                now?.channel?.let { c ->
                    AsyncImage(model = model.logoUrl(c, 512), contentDescription = null,
                        modifier = Modifier.width((w * 0.28f).dp))
                }
                when {
                    now == null -> GuideText("Please stand by", fontSize = (w * 0.05f).sp)
                    next == null -> GuideText("Programming will resume shortly", fontSize = (w * 0.04f).sp)
                    else -> {
                        val long = now.nextStart - model.serverNow() > 90_000
                        GuideText(if (long) "WE'LL BE RIGHT BACK" else "UP NEXT ON ${now.channel.number} ${now.channel.name.uppercase()}",
                            fontSize = (w * 0.032f).sp, color = Color(0xFFFFD23F))
                        GuideText(next.title, fontSize = (w * 0.055f).sp)
                        GuideText(listOfNotNull(next.episodeLabel, "at " + guideTime(context, now.nextStart)).joinToString(" · "),
                            fontSize = (w * 0.028f).sp)
                    }
                }
            }
        }
    }
}

/** Text over the picture: white (or [color]) with a dark shadow, for any background. */
@Composable
fun GuideText(text: String, modifier: Modifier = Modifier, fontSize: TextUnit = 16.sp, color: Color = Color.White, mono: Boolean = false) {
    androidx.compose.material3.Text(
        text, modifier = modifier, maxLines = 2, overflow = TextOverflow.Ellipsis,
        style = TextStyle(color = color, fontSize = fontSize, fontWeight = FontWeight.Bold,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            shadow = Shadow(Color.Black.copy(alpha = 0.7f), androidx.compose.ui.geometry.Offset(3f, 3f), 2f))
    )
}

/** The Guide's ExoPlayer, signed in to the server. */
@OptIn(UnstableApi::class)
fun guideExoPlayer(context: Context): ExoPlayer = guideStreams(context).player

/** The same with its streams, which can change size without a break. */
@OptIn(UnstableApi::class)
fun guideStreams(context: Context): SeamlessStreams {
    val connections = StreamConnections()
    val sources = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context)
        .setServerStreams(connections)
    return SeamlessStreams(ExoPlayer.Builder(context, SteadySoundRenderers(context)).setLoadControl(streamLoadControl().build()).setMediaSourceFactory(sources).build(), sources, connections = connections)
}

/** A program's time slot, its rating and genres, for the details ("8:00 – 8:30 PM · TV-PG · Comedy"). */
fun guideFacts(context: Context, c: GuideChannel, l: GuideListing): String = listOfNotNull(
    guideDay(l.start) + guideTime(context, l.start) + " – " + guideTime(context, l.end),
    "Channel ${c.number} · ${c.name}",
    l.info?.rating?.takeIf { it.isNotBlank() },
    l.info?.genres?.filter { it != c.name }?.takeIf { it.isNotEmpty() }?.joinToString(", "), // a music channel is its genre's
    l.info?.takeIf { it.kind == "album" && it.tracks > 0 }?.let { "${it.tracks} songs" },
).joinToString(" · ")

/** The Guide's accent (titles, the time line): the theme's heading color, else [fallback]. */
@Composable
fun guideAccent(fallback: Color): Color =
    com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme.spec.headingColor.let { if (it == Color.Unspecified) fallback else it }

/** A channel's logo color for the theme's text: "rrggbb". */
fun guideLogoColor(c: Color): String = String.format(Locale.US, "%02x%02x%02x",
    (c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())

/** While the channel's voice-over plays, "Report voice-over" (one said wrong, for the tester's list). */
@Composable
fun ReportVoiceOver(model: GuideModel, channel: Int, button: @Composable (String, () -> Unit) -> Unit) {
    val vo = model.voiceOverOn ?: return
    if (model.channel != channel) return
    var label by remember(vo) { mutableStateOf("Report voice-over") }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    button(label) {
        scope.launch { label = if (model.reportVoiceOver().isSuccess) "Reported" else "Couldn't report it" }
    }
}

/**
 * A program's title and second line in the main grid (TV and phone), kept within the part of its cell the row
 * shows: a program that started before what's shown (or before the grid, in the past) has ◀ before its title, one
 * that ends after it ▶ after. [left] and [right] are the cell's edges in the scrolled row (px), [cutStart] and
 * [cutEnd] whether the grid itself cuts the program off. The scroll is read at layout, so scrolling doesn't
 * recompose the rows.
 */
@Composable
internal fun GridProgramText(title: String, second: String?, across: androidx.compose.foundation.ScrollState,
                             left: Float, right: Float, cutStart: Boolean, cutEnd: Boolean,
                             titleStyle: androidx.compose.ui.text.TextStyle, secondStyle: androidx.compose.ui.text.TextStyle,
                             color: Color, start: String? = null) {
    val before = { cutStart || across.value > left + 1 }
    val after = { cutEnd || right > across.value + across.viewportSize + 1 }
    Row(Modifier.keepInView(across, left, right), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.Text("◀", Modifier.shownWhen(before).padding(end = 4.dp), style = titleStyle, color = color)
        Column(Modifier.weight(1f, fill = false)) {
            // a start at a quarter hour, above the title, small
            start?.let {
                androidx.compose.material3.Text(it, style = secondStyle.copy(fontSize = 10.sp, lineHeight = 11.sp), maxLines = 1,
                    color = color.copy(alpha = 0.85f))
            }
            androidx.compose.material3.Text(title, style = titleStyle, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = color)
            second?.let { androidx.compose.material3.Text(it, style = secondStyle, maxLines = 1, overflow = TextOverflow.Ellipsis, color = color) }
        }
        androidx.compose.material3.Text("▶", Modifier.shownWhen(after).padding(start = 4.dp), style = titleStyle, color = color)
    }
}

/** Lays the content out within the part of its cell ([left] to [right] in the scrolled row, px) that [across] shows; none
 *  when less than 48 dp of it shows. */
private fun Modifier.keepInView(across: androidx.compose.foundation.ScrollState, left: Float, right: Float) =
    layout { measurable, constraints ->
        val shiftStart = (across.value - left).coerceAtLeast(0f)
        val shiftEnd = (right - (across.value + across.viewportSize)).coerceAtLeast(0f)
        val width = (constraints.maxWidth - shiftStart - shiftEnd).toInt().coerceIn(0, constraints.maxWidth)
        // a sliver of a cell (a program ending just past the left edge) shows no text, not a lone arrow
        if (width < 48.dp.roundToPx()) return@layout layout(constraints.maxWidth, 0) {}
        val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = width))
        layout(constraints.maxWidth, placeable.height) { placeable.place(shiftStart.toInt().coerceAtMost(constraints.maxWidth - placeable.width).coerceAtLeast(0), 0) }
    }

/** Takes no room unless [show] (read at layout). */
private fun Modifier.shownWhen(show: () -> Boolean) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    if (show()) layout(placeable.width, placeable.height) { placeable.place(0, 0) } else layout(0, 0) {}
}
