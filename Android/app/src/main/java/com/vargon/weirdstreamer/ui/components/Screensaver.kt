package com.vargon.weirdstreamer.ui.components

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import com.vargon.weirdstreamer.CredentialManager
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.ScreensaverLibrary
import com.vargon.weirdstreamer.api.models.ScreensaverPicture
import com.vargon.weirdstreamer.music.MusicPlayer
import com.vargon.weirdstreamer.repository.ServerRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

// The screensaver (TV and phone; the same in the web's js/screensaver.js and the iPhone's Screensaver.swift): after the
// minutes this device's Settings say without a press or touch, and with nothing playing, pictures of the open server's
// libraries pan and zoom over whatever is on screen, each with its title and year. The press or touch that ends it does
// nothing else. The server gives the pictures (GET /api/screensaver), from the libraries an admin lets it show and this
// device doesn't leave out; with none there's no screensaver, and the device's own does as it always did.

/** The minutes to choose from; 0 is off. */
val SCREENSAVER_MINUTES = listOf(0, 1, 2, 3, 5, 10, 15, 20, 30, 45, 60)
const val SCREENSAVER_DEFAULT = 10

fun screensaverLabel(minutes: Int) = when (minutes) { 0 -> "Off"; 1 -> "1 minute"; else -> "$minutes minutes" }

private const val PICTURE_MS = 14_000L // each picture's time alone
private const val FADE_MS = 1_500

/** The screen is kept on for the screensaver this long, then left to the device's own sleep. */
private const val TV_AWAKE_MS = 60 * 60_000L
private const val PHONE_AWAKE_MS = 15 * 60_000L

class ScreensaverModel(private val settings: CredentialManager, private val isTv: Boolean) {
    /** Minutes without a press before it starts, 0 when off. A phone's is off until turned on: it keeps the screen on. */
    var minutes by mutableIntStateOf(settings.getScreensaverMinutes() ?: if (isTv) SCREENSAVER_DEFAULT else 0)
        private set
    /** Libraries this device leaves out, by ID. */
    var skipped by mutableStateOf(settings.getScreensaverSkipped())
        private set
    /** Libraries an admin lets screensavers show, that the account can open. */
    var libraries by mutableStateOf<List<ScreensaverLibrary>>(emptyList())
        private set
    var pictures by mutableStateOf<List<ScreensaverPicture>>(emptyList())
        private set
    var showing by mutableStateOf(false)
        private set
    /** It has run its time: the device may sleep. */
    var rested by mutableStateOf(false)
        private set
    /** The app's window has the focus: no dialog, whose keys the activity never sees, is over it. */
    var focused by mutableStateOf(true)
        private set
    private val playing = mutableStateListOf<Any>()
    val busy get() = playing.isNotEmpty() || MusicPlayer.playing

    private var last = SystemClock.elapsedRealtime()
    private var swallowing = false // the rest of the press or touch that ended it

    fun updateMinutes(m: Int) { minutes = m; settings.setScreensaverMinutes(m) }

    fun toggleLibrary(id: String) {
        skipped = if (id in skipped) skipped - id else skipped + id
        settings.setScreensaverSkipped(skipped)
    }

    fun setPlaying(what: Any, on: Boolean) {
        playing.remove(what)
        if (on) playing.add(what)
    }

    fun touched() {
        last = SystemClock.elapsedRealtime()
        rested = false
    }

    fun stop() { touched(); showing = false }

    fun onFocus(has: Boolean) { focused = has; stop() }

    /** Milliseconds until it's due. */
    fun due() = last + minutes * 60_000L - SystemClock.elapsedRealtime()

    fun start() { if (pictures.isNotEmpty()) showing = true }

    fun rest() { rested = true }

    suspend fun load(server: ServerRepository?) {
        val r = server?.screensaver(skipped)
        libraries = r?.libraries.orEmpty()
        pictures = r?.pictures.orEmpty()
    }

    /** A key on its way to the app: true when it only ends the screensaver. The volume keys do their work and leave it. */
    fun onKey(e: KeyEvent): Boolean {
        if (e.keyCode in VOLUME_KEYS) return false
        return onInput(down = e.action == KeyEvent.ACTION_DOWN, up = e.action == KeyEvent.ACTION_UP)
    }

    fun onTouch(e: MotionEvent) = onInput(e.actionMasked == MotionEvent.ACTION_DOWN,
        e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL)

    private fun onInput(down: Boolean, up: Boolean): Boolean {
        touched()
        if (showing) {
            showing = false
            swallowing = !up
            endedAt = SystemClock.elapsedRealtime()
            return true
        }
        if (!swallowing) return false
        if (up) swallowing = false
        // A new press: the end of the one before went elsewhere
        else if (down && SystemClock.elapsedRealtime() - endedAt > 2_000) { swallowing = false; return false }
        return true
    }

    private var endedAt = 0L

    private companion object {
        val VOLUME_KEYS = setOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)
    }
}

/** Keeps the screensaver away while [on]: something here is playing. */
@Composable
fun KeepsScreensaverAway(viewModel: MediaViewModel, on: Boolean) {
    val token = remember { Any() }
    DisposableEffect(on) {
        viewModel.screensaver.setPlaying(token, on)
        onDispose { viewModel.screensaver.setPlaying(token, false) }
    }
}

/** The screensaver may keep the screen on now: it's on, has pictures to show, and hasn't run its time. */
fun ScreensaverModel.keepsAwake() = minutes > 0 && pictures.isNotEmpty() && focused && !rested

/** Watches for the time to start, and shows it over everything else in the window (the last thing in it). */
@Composable
fun Screensaver(viewModel: MediaViewModel, isTv: Boolean, reload: Any?) {
    val saver = viewModel.screensaver
    // The Guide always has something on
    KeepsScreensaverAway(viewModel, viewModel.guideOpen != null)
    LaunchedEffect(viewModel.currentSource, viewModel.authStateRefreshTrigger, viewModel.locked, reload, saver.minutes > 0, saver.skipped) {
        if (viewModel.locked || saver.minutes == 0) saver.stop()
        while (true) {
            val server = viewModel.connectedServer?.takeIf { !viewModel.locked && saver.minutes > 0 }
            saver.load(server)
            if (viewModel.currentSource == null || viewModel.locked || saver.minutes == 0 || saver.pictures.isNotEmpty()) break
            // The server isn't connected yet, or has no library for it: asked again
            delay(if (server == null) 1_000 else 60_000)
        }
    }
    LaunchedEffect(saver.busy) { saver.stop() } // counted from when it was paused
    val mayStart = saver.minutes > 0 && saver.pictures.isNotEmpty() && saver.focused && !saver.busy && !viewModel.inPictureInPicture
    LaunchedEffect(mayStart, saver.minutes, saver.showing) {
        if (!mayStart || saver.showing) return@LaunchedEffect
        while (true) {
            val wait = saver.due()
            if (wait <= 0) { saver.start(); return@LaunchedEffect }
            delay(wait)
        }
    }
    if (!saver.showing) return
    BackHandler { saver.stop() } // the system may take Back before the activity sees the key
    LaunchedEffect(Unit) { delay(if (isTv) TV_AWAKE_MS else PHONE_AWAKE_MS); saver.rest() }
    if (!isTv) HiddenBars()
    Pictures(viewModel, isTv)
}

private class Shown(val turn: Int, val picture: ScreensaverPicture, val image: ImageBitmap)

@Composable
private fun Pictures(viewModel: MediaViewModel, isTv: Boolean) {
    val context = LocalContext.current
    val saver = viewModel.screensaver
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).clipToBounds()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        var before by remember { mutableStateOf<Shown?>(null) }
        var now by remember { mutableStateOf<Shown?>(null) }
        LaunchedEffect(width, height) {
            var list = saver.pictures
            var at = 0
            var turn = 0
            var failures = 0
            while (true) {
                if (at >= list.size) { // all seen: others
                    viewModel.connectedServer?.screensaver(saver.skipped)?.pictures?.takeIf { it.isNotEmpty() }?.let { list = it }
                    at = 0
                }
                val picture = list[at++]
                val shownAt = SystemClock.elapsedRealtime()
                val image = load(context, viewModel.serverUrl(picture.image), width, height)
                if (image == null) {
                    if (++failures >= min(list.size, 10)) { saver.stop(); return@LaunchedEffect } // the server's gone
                    continue
                }
                failures = 0
                if (now != null) delay((PICTURE_MS - (SystemClock.elapsedRealtime() - shownAt)).coerceAtLeast(0)) // loaded during the one before
                before = now
                now = Shown(turn++, picture, image)
                delay(FADE_MS.toLong())
                before = null
            }
        }
        listOfNotNull(before, now).forEach { key(it.turn) { Picture(it, width, height, isTv) } }
    }
}

private suspend fun load(context: Context, url: String?, width: Float, height: Float): ImageBitmap? {
    val request = ImageRequest.Builder(context).data(url ?: return null)
        .size((width * ZOOM).toInt(), (height * ZOOM).toInt()).scale(Scale.FILL).precision(Precision.INEXACT).build()
    return (context.imageLoader.execute(request).drawable as? BitmapDrawable)?.bitmap?.asImageBitmap()
}

/** How far a picture is zoomed, and the least room it has to pan in. */
private const val ZOOM = 1.18f

/** A picture's scale and corner (pixels) at one end of its move. */
internal class DriftEnd(val scale: Float, val x: Float, val y: Float)

/** How a picture moves in its time: its largest size, and where it is at the start and the end. */
internal class Drift(val width: Float, val height: Float, val from: DriftEnd, val to: DriftEnd)

/**
 * The move of a picture of [iw] × [ih] on a screen of [w] × [h], one plain move each: zoomed in, panned, zoomed out, panned,
 * by [turn]. It always covers the screen. A pan is straight across or straight up or down: along a picture longer than
 * the screen, else each in turn. One much longer is only panned, as a zoom would leave most of it out. A [small] one
 * does the same in the middle, at half the screen's height.
 */
internal fun drift(iw: Float, ih: Float, w: Float, h: Float, small: Boolean, turn: Int): Drift {
    val fit = if (small) min(w * 0.6f / iw, h * 0.5f / ih) else max(w / iw, h / ih)
    val overX = iw * fit / w
    val overY = ih * fit / h
    val wide = overX > 1.05f
    val tall = overY > 1.05f
    val long = max(overX, overY) > 1.5f
    val pan = turn / 2
    val across = wide || (!tall && pan % 2 == 0)
    val zooms = turn % 2 == 0 && !long
    val scale = fit * (if (small) 1f else if (zooms) ZOOM else max(1f, ZOOM / (if (across) overX else overY)))
    val pw = iw * scale
    val ph = ih * scale
    val middle = if (tall) 0.4f else 0.5f // a tall photo's subject is mostly above its middle
    if (zooms) {
        fun at(s: Float) = DriftEnd(s, (w - pw * s) / 2, (h - ph * s) * middle)
        return if (turn % 4 == 0) Drift(pw, ph, at(1 / ZOOM), at(1f)) else Drift(pw, ph, at(1f), at(1 / ZOOM))
    }
    val travel = if (across) (if (small) w * 0.16f else min(pw - w, w * 0.4f)) else if (small) h * 0.12f else min(ph - h, h * 0.4f)
    val back = (if (long) turn else if (wide || tall) pan else pan / 2) % 2 == 1
    val half = if (back) -travel / 2 else travel / 2
    val x = (w - pw) / 2
    var y = (h - ph) * middle
    if (!across && !small) y = min(max(y, h - ph + travel / 2), -travel / 2)
    fun at(d: Float) = DriftEnd(1f, if (across) x + d else x, if (across) y else y + d)
    return Drift(pw, ph, at(half), at(-half))
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.Picture(shown: Shown, width: Float, height: Float, isTv: Boolean) {
    val d = remember(width, height) {
        drift(shown.image.width.toFloat(), shown.image.height.toFloat(), width, height, shown.picture.small, shown.turn)
    }
    val moved = remember { Animatable(0f) }
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        launch { alpha.animateTo(1f, tween(FADE_MS)) }
        moved.animateTo(1f, tween((PICTURE_MS + 2 * FADE_MS).toInt(), easing = LinearEasing))
    }
    val density = LocalDensity.current
    // A small one doesn't hide the one before
    if (shown.picture.small) androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }.background(Color.Black))
    Image(shown.image, contentDescription = null, contentScale = ContentScale.FillBounds,
        modifier = Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
            .requiredSize(with(density) { d.width.toDp() }, with(density) { d.height.toDp() })
            .graphicsLayer {
                this.alpha = alpha.value
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = d.from.scale + (d.to.scale - d.from.scale) * moved.value
                scaleY = scaleX
                translationX = d.from.x + (d.to.x - d.from.x) * moved.value
                translationY = d.from.y + (d.to.y - d.from.y) * moved.value
            })
    // The title takes turns at the bottom corners, so that nothing stays in one place
    val right = shown.turn % 2 == 1
    val shadow = Shadow(Color.Black, Offset(0f, 2f), 12f)
    Column(horizontalAlignment = if (right) Alignment.End else Alignment.Start,
        modifier = Modifier.align(if (right) Alignment.BottomEnd else Alignment.BottomStart).fillMaxWidth(0.7f)
            .graphicsLayer { this.alpha = alpha.value }.padding(horizontal = if (isTv) 48.dp else 24.dp, vertical = if (isTv) 36.dp else 28.dp)) {
        Text(shown.picture.title, color = Color.White, fontSize = if (isTv) 34.sp else 24.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = if (right) TextAlign.End else TextAlign.Start,
            lineHeight = if (isTv) 40.sp else 29.sp, style = TextStyle(shadow = shadow))
        if (shown.picture.year > 0) Text("${shown.picture.year}", color = Color.White.copy(alpha = 0.85f),
            fontSize = if (isTv) 22.sp else 17.sp, style = TextStyle(shadow = shadow))
    }
}

/** Phone: the system's bars away while it shows, and back after if they were there. */
@Composable
private fun HiddenBars() {
    val window = (LocalContext.current as? android.app.Activity)?.window ?: return
    DisposableEffect(window) {
        val were = ViewCompat.getRootWindowInsets(window.decorView)?.isVisible(WindowInsetsCompat.Type.statusBars()) != false
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { if (were) bars.show(WindowInsetsCompat.Type.systemBars()) }
    }
}
