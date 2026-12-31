package com.vargon.weirdstreamer.ui.components

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.ContinueItem
import com.vargon.weirdstreamer.api.models.sizedCover
import com.vargon.weirdstreamer.downloads.OfflinePlayback
import com.vargon.weirdstreamer.music.MusicPlayer
import com.vargon.weirdstreamer.repository.ServerRepository
import kotlinx.coroutines.delay
import kotlin.math.abs

/** How long the bars stay after the last press or touch. */
private const val CONTROLS_MS = 3_000L

/**
 * A slideshow playing (TV and phone): each item in turn, a photo for its time, a video or song to its end; it closes
 * after the last. Left and Right (a swipe on the phone) go to the previous or next item, OK (a tap) pauses, Back
 * leaves. Nothing skips within a video, no progress is saved, and nothing leaves the slideshow.
 */
@OptIn(UnstableApi::class)
@Composable
fun SlideshowScreen(viewModel: MediaViewModel, isTv: Boolean) {
    val show = viewModel.slideshows.playing ?: return
    val repo = viewModel.guideServer ?: return
    val items = show.items.orEmpty()
    val context = LocalContext.current
    val player = remember {
        guideExoPlayer(context).apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        }
    }
    var at by remember { mutableIntStateOf(0) }
    var way by remember { mutableIntStateOf(1) } // the way it last moved: an item that can't be shown is passed over
    var turn by remember { mutableIntStateOf(0) } // each showing of an item, for going to the same one again
    var paused by remember { mutableStateOf(false) }
    var failures by remember { mutableIntStateOf(0) }
    var ready by remember { mutableStateOf(false) } // the item is on screen
    var touched by remember { mutableLongStateOf(0L) }
    var controls by remember { mutableStateOf(true) }
    val close = { viewModel.slideshows.stop() }

    fun go(to: Int) {
        if (to >= items.size) { close(); return }
        way = if (to < at) -1 else 1
        at = to.coerceAtLeast(0)
        ready = false
        turn++
    }
    fun failed() {
        failures++
        if (failures >= items.size) {
            Toast.makeText(context, "Nothing in ${show.name} can be shown", Toast.LENGTH_SHORT).show()
            close()
        } else go(if (at + way < 0) 1.also { way = 1 } else at + way)
    }
    fun shown() { ready = true; failures = 0 }
    fun move(by: Int) { failures = 0; touched++; go(at + by) }
    fun toggle() { paused = !paused; touched++ }

    val item = items.getOrNull(at) ?: return
    val image: ContinueItem? = item.takeIf { it.isPhoto }

    // A video or song: its streams in turn, each tried when the one before fails
    LaunchedEffect(turn) {
        player.stop()
        player.clearMediaItems()
        if (item.isPhoto) return@LaunchedEffect
        val urls = streamsOf(context, repo, item)
        if (item.track != null) shown() // its card doesn't wait for the sound
        var next = 0
        val listener = object : Player.Listener {
            fun load() {
                val url = urls.getOrNull(next++)
                if (url == null) { failed(); return }
                player.setMediaItem(MediaItem.fromUri(url))
                player.prepare()
            }
            override fun onPlayerError(error: PlaybackException) = load()
            override fun onRenderedFirstFrame() = shown()
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) go(at + 1)
            }
        }
        player.addListener(listener)
        try {
            listener.load()
            kotlinx.coroutines.awaitCancellation()
        } finally {
            player.removeListener(listener)
        }
    }
    LaunchedEffect(paused) { player.playWhenReady = !paused }
    KeepsScreensaverAway(viewModel, !paused)

    // A photo's time, which stands still while paused
    var left by remember(turn) { mutableLongStateOf((image?.seconds?.takeIf { it > 0 } ?: show.defaultSeconds).coerceAtLeast(1) * 1000L) }
    LaunchedEffect(turn, ready, paused) {
        if (image == null || !ready || paused) return@LaunchedEffect
        val from = android.os.SystemClock.elapsedRealtime()
        try {
            delay(left)
        } finally {
            left = (left - (android.os.SystemClock.elapsedRealtime() - from)).coerceAtLeast(0)
        }
        go(at + 1)
    }
    // The next photo is fetched ahead
    LaunchedEffect(at) {
        items.getOrNull(at + 1)?.takeIf { it.isPhoto }?.let {
            context.imageLoader.enqueue(ImageRequest.Builder(context).data(repo.streamUrlFor(it.path)).build())
        }
    }
    LaunchedEffect(touched, paused) {
        controls = true
        if (!paused) { delay(CONTROLS_MS); controls = false }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) paused = true }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(Unit) { onDispose { player.release() } }
    if (!isTv) ImmersiveScreen()

    BackHandler { close() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.tryFocus() }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .onPreviewKeyEvent { e ->
                val action: (() -> Unit)? = when (e.key) {
                    Key.DirectionLeft, Key.MediaPrevious, Key.MediaRewind -> ({ move(-1) })
                    Key.DirectionRight, Key.MediaNext, Key.MediaFastForward -> ({ move(1) })
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.MediaPlayPause, Key.Spacebar -> ({ toggle() })
                    Key.MediaPlay -> ({ if (paused) toggle() })
                    Key.MediaPause -> ({ if (!paused) toggle() })
                    Key.DirectionUp, Key.DirectionDown -> ({ touched++ })
                    else -> null
                }
                if (action != null && e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) action()
                action != null
            }
            .focusRequester(focus).focusable()
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var end = down.position
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                        end = change.position
                        if (change.changedToUp()) break
                    }
                    val dx = end.x - down.position.x
                    val dy = end.y - down.position.y
                    when {
                        abs(dx) > 48.dp.toPx() && abs(dx) > abs(dy) -> move(if (dx < 0) 1 else -1)
                        abs(dx) < 12.dp.toPx() && abs(dy) < 12.dp.toPx() -> toggle()
                    }
                }
            }
    ) {
        // The video's surface stays (one made anew would show black first), covered by a photo or song
        PlayerVideoView(player, rotated = false, frameRate = 0.0, matchDisplay = false, modifier = Modifier.fillMaxSize())
        if (image != null || item.track != null || !ready) Box(Modifier.fillMaxSize().background(Color.Black))
        // The photo before stays until this one is there
        var last by remember { mutableStateOf<ContinueItem?>(null) }
        if (image != null) {
            last?.takeIf { !ready && it.path != image.path }?.let { Photo(repo, it, Modifier.fillMaxSize()) }
            androidx.compose.runtime.key(turn) {
                val alpha by animateFloatAsState(if (ready) 1f else 0f, tween(350), label = "photo")
                Photo(repo, image, Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }, onShown = { last = image; shown() }, onFailed = { failed() })
            }
        } else LaunchedEffect(turn) { last = null }
        item.track?.let { t ->
            Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
                val cover = viewModel.serverUrl(t.cover?.let { sizedCover(it, 600) })
                if (cover != null) AsyncImage(cover, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.weight(1f, fill = false).fillMaxHeight(0.6f))
                else Icon(Icons.Default.MusicNote, contentDescription = null, tint = Color.White, modifier = Modifier.size(120.dp))
                Text(t.title.ifEmpty { item.name }, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                item.titleLines.second?.let { Text(it, color = Color.White.copy(alpha = 0.75f), fontSize = 16.sp, textAlign = TextAlign.Center) }
            }
        }
        var waiting by remember { mutableStateOf(false) } // for more than a moment
        LaunchedEffect(turn, ready) { waiting = false; if (!ready) { delay(700); waiting = true } }
        if (waiting && !paused) androidx.compose.material3.CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
        if (controls) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
                    .safeDrawingPadding().padding(horizontal = if (isTv) 40.dp else 16.dp, vertical = if (isTv) 24.dp else 8.dp)) {
                Text(item.titleLines.first, color = Color.White, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("${at + 1} of ${items.size}", color = Color.White, fontSize = 16.sp)
                if (!isTv) IconButton(onClick = close) { Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White) }
            }
            if (!isTv) Row(horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)))).safeDrawingPadding().padding(vertical = 8.dp)) {
                IconButton(onClick = { move(-1) }) { Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = Color.White) }
                IconButton(onClick = { toggle() }) { Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, contentDescription = if (paused) "Play" else "Pause", tint = Color.White) }
                IconButton(onClick = { move(1) }) { Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = Color.White) }
            }
        }
        if (paused) Box(Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(18.dp)) {
            Icon(Icons.Default.Pause, contentDescription = "Paused", tint = Color.White, modifier = Modifier.size(44.dp))
        }
    }
}

@Composable
private fun Photo(repo: ServerRepository, item: ContinueItem, modifier: Modifier, onShown: () -> Unit = {}, onFailed: () -> Unit = {}) {
    AsyncImage(model = repo.streamUrlFor(item.path), contentDescription = item.name, contentScale = ContentScale.Fit, modifier = modifier,
        onSuccess = { onShown() }, onError = { onFailed() })
}

/** A video's or song's streams, best first: the file itself where this device plays it, else converted; a song as the
 *  music player plays it. The last converts everything (H.264 and stereo AAC). */
private suspend fun streamsOf(context: Context, repo: ServerRepository, item: ContinueItem): List<String> {
    item.track?.let { t -> return listOf(MusicPlayer.queryFor(t, "original"), "&audiocodec=aac&bitrate=256k").distinct().map { repo.streamUrlFor(item.path, it) } }
    val last = "&transcode=1&audiocodec=aac&channels=2"
    if (item.path.endsWith(".iso", ignoreCase = true) || item.path.endsWith("VIDEO_TS", ignoreCase = true)) return listOf(repo.streamUrlFor(item.path, last))
    val codecs = repo.codecs(item.path)
    val url = repo.streamUrlFor(item.path)
    // A connection too slow for the file a while ago: a size that fits
    val mode = transcodeModes[Bandwidth.startSize(url, codecs?.bitrate ?: 0, dolbyRate(context, codecs?.audio?.let { list -> list.firstOrNull { it.isDefault } ?: list.firstOrNull() })) ?: 0]
    return buildList {
        if (mode.rate == 0L && codecs != null && OfflinePlayback.of(context, codecs, 0, 0).plays) add(url)
        val video = codecs?.video
        val copy = mode.rate == 0L && video?.codec == "h264" && video.pixFmt in listOf("yuv420p", "yuvj420p")
        val track = codecs?.audio?.let { list -> list.firstOrNull { it.isDefault } ?: list.firstOrNull() }
        val audio = audioLadder(track, AudioOutput.current(context), mode).first()
        add(url + (if (copy) "&transcode=audio" else "&transcode=1" + transcodeQuery(mode)) + audio.query)
        add(url + last + if (mode.rate > 0) transcodeQuery(mode) else "")
    }.distinct()
}

/** Phone: the system's bars away while this shows. */
@Composable
private fun ImmersiveScreen() {
    val window = (LocalContext.current as? android.app.Activity)?.window ?: return
    DisposableEffect(window) {
        val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose { bars.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
}
