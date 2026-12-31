package com.vargon.weirdstreamer.ui.components

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.GuideChannel
import com.vargon.weirdstreamer.api.models.GuideListing
import kotlinx.coroutines.launch

/**
 * TV: the Guide. The channel plays top left (OK makes it full screen), the program's details beside
 * it, and the grid below: channels down, half hours across, moved through with the D-pad. A program
 * shows its details when focused; OK on one on now tunes to its channel. Back goes to the tuned channel's
 * program on now, then from there to the channel tuned in the grid before (once), else full screen. Holding Back
 * leaves the Guide.
 * Full screen, Up and Down change channel, Right shows the channel banner (the channel and its program;
 * Right and Left then step through its later programs, Up and Down show the other channels' at that time
 * without tuning, OK tunes to the one shown when it's on now, Back hides it), OK opens the menu (Jump to
 * Original, audio, subtitles, aspect ratio, zoom, fill, rotation, as the normal player's toolbar), the number
 * keys tune, Play/Pause mutes (live TV doesn't pause), Back returns.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TvGuideScreen(viewModel: MediaViewModel) {
    val context = LocalContext.current
    val repo = viewModel.guideServer ?: run { viewModel.closeGuide(); return }
    val scope = rememberCoroutineScope()
    val model = remember { GuideModel(repo, viewModel.guideOpen?.ifEmpty { null }, context.applicationContext, scope,
        { viewModel.guideMarksWatched }, { viewModel.adjustBandwidth.guide }) }
    val streams = remember { guideStreams(context).also { model.streams = it } }
    val player = streams.player
    LaunchedEffect(Unit) { model.start() }
    DisposableEffect(Unit) {
        onDispose {
            model.stop()
            player.release()
        }
    }
    val playerFocus = remember { FocusRequester() }

    // Keys anywhere in the Guide: holding Back leaves it (Android 12 and before; later ones: GuideBackHandler), the
    // number keys tune, Play/Pause and Mute mute. Holding Back leaves when it's let go: its release would otherwise go
    // to the screen behind as a Back.
    var backHeld by remember { mutableStateOf(false) }
    val keys = Modifier.onPreviewKeyEvent { e ->
        if (e.key == Key.Back) { // Android 12 and before (see GuideBackHandler)
            return@onPreviewKeyEvent when {
                e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount > 0 -> { backHeld = true; true }
                e.type == KeyEventType.KeyUp && backHeld -> { backHeld = false; viewModel.closeGuide(); true }
                else -> false
            }
        }
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val digit = e.key.nativeKeyCode - android.view.KeyEvent.KEYCODE_0
        when {
            digit in 0..9 -> { model.typeDigit(digit); true }
            e.key == Key.MediaPlayPause || e.key == Key.MediaPause || e.key == Key.MediaPlay || e.key == Key.VolumeMute ->
                { model.muted = !model.muted; true }
            e.key == Key.ChannelUp -> { model.surf(1); true }
            e.key == Key.ChannelDown -> { model.surf(-1); true }
            else -> false
        }
    }

    if (model.fullscreen) {
        TvGuideFullScreen(viewModel, model, streams, keys)
        return
    }
    // Back: to the tuned channel's program on now; from there to the channel tuned in the grid before (once, so
    // never a chain); else full screen. Only holding Back leaves the Guide, which the hint says.
    var focusOnTuned by remember { mutableStateOf(true) }
    var backToNow by remember { mutableIntStateOf(0) }
    GuideBackHandler(onHold = { viewModel.closeGuide() }) {
        val numbers = model.data?.channels.orEmpty().map { it.number }
        val prev = model.previousStillThere()
        when {
            !focusOnTuned && model.channel in numbers -> backToNow++
            prev != null -> { model.tune(prev, back = true); backToNow++ }
            model.channel != null -> { model.showFullscreen(true); model.showHint("Hold Back to leave the Guide") }
            else -> viewModel.closeGuide() // nothing tuned (no channels)
        }
    }

    val textColor = MaterialTheme.colorScheme.onSurface
    val logoColor = remember(textColor) { guideLogoColor(textColor) }
    Column(keys.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = TvMarginX, vertical = TvMarginY)) {
        Row(Modifier.fillMaxWidth().fillMaxHeight(0.44f), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            var playerFocused by remember { mutableStateOf(false) }
            GuidePlayer(model, streams, Modifier.fillMaxHeight().aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp))
                .focusRequester(playerFocus)
                .onFocusChanged { playerFocused = it.isFocused; if (it.isFocused) focusOnTuned = true }
                .tvClickable(RoundedCornerShape(8.dp), 1f, 3.dp) { model.showFullscreen(true) })
            TvGuideDetails(model, Modifier.weight(1f).fillMaxHeight())
        }
        Spacer(Modifier.height(14.dp))
        TvGuideGrid(model, logoColor, playerFocus, backToNow, { focusOnTuned = it }, Modifier.weight(1f))
    }
}


/** How long Back is held to leave the Guide. */
private const val HOLD_BACK_MS = 600L

/**
 * Back in the TV Guide: a press does [onPress], and one held [HOLD_BACK_MS] or more does [onHold] when it's let go.
 * The app takes predictive back (Android 13 and later), so the Back key never reaches the views there: only back
 * callbacks, which start at the key's press and finish at its release. Before, a press starts and finishes at its
 * release, and the Guide's key handler tells a hold by the key's repeats.
 */
@Composable
private fun GuideBackHandler(onHold: () -> Unit, onPress: () -> Unit) {
    androidx.activity.compose.PredictiveBackHandler { progress ->
        val start = android.os.SystemClock.elapsedRealtime()
        progress.collect {}
        if (android.os.SystemClock.elapsedRealtime() - start >= HOLD_BACK_MS) onHold() else onPress()
    }
}

/** The full-screen menu's buttons, in order: Jump to Original (a library's program only), Subtitles
 *  (a server file), Audio (more than one track), Quality, then the picture's, as the player's. Ids as the normal player's toolbar ([ToolbarButton]). */
private fun guideMenuButtons(model: GuideModel): List<Int> = buildList {
    if (model.now?.channel?.kind?.isNotEmpty() == true) return@buildList // the Guide and Weather channels draw their own screens
    if (model.originalAt() != null) add(JUMP_TO_ORIGINAL)
    if (model.subtitles != null && model.stream != null) add(6)
    if (model.audioTracks.size > 1) add(9)
    if (model.hasQuality) add(0)
    addAll(listOf(5, 1, 7, 3, 4))
}

/** Full screen: the channel, with its banner (Right) and its menu (OK). */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TvGuideFullScreen(viewModel: MediaViewModel, model: GuideModel, streams: SeamlessStreams, keys: Modifier) {
    val player = streams.player
    val scope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }
    var menuFocus by remember { mutableIntStateOf(JUMP_TO_ORIGINAL) }
    var showAudio by remember { mutableStateOf(false) }
    var showQuality by remember { mutableStateOf(false) }
    var showSubtitles by remember { mutableStateOf(false) }
    var showTiming by remember { mutableStateOf(false) }
    var showOnline by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<com.vargon.weirdstreamer.api.models.SubtitleHit>>(emptyList()) }
    var searchNote by remember { mutableStateOf<String?>(null) }
    var downloadStatus by remember { mutableStateOf<String?>(null) }
    val buttons = guideMenuButtons(model)
    val focused = menuFocus.takeIf { it in buttons } ?: buttons.firstOrNull() ?: 0
    LaunchedEffect(buttons.isEmpty()) { if (buttons.isEmpty()) menuOpen = false }

    fun jump() {
        val (path, at) = model.originalAt() ?: return
        menuOpen = false
        viewModel.jumpToOriginal(path, at, model.now?.program)
    }
    fun press(id: Int) {
        when (id) {
            JUMP_TO_ORIGINAL -> jump()
            0 -> showQuality = true
            9 -> showAudio = true
            6 -> showSubtitles = true
            5 -> model.aspectIndex = (model.aspectIndex + 1) % GUIDE_ASPECTS.size
            1 -> { model.zoomMode = true; model.zoom = 1f; model.panX = 0f; model.panY = 0f; menuOpen = false }
            3 -> model.fillSteps += 1
            4 -> if (model.fillSteps > 0) model.fillSteps -= 1
            7 -> model.rotation = (model.rotation + 90f) % 360f
        }
    }
    fun zoomOut() {
        if (model.zoom > 1f) {
            val old = model.zoom
            model.zoom = if (model.zoom <= 2f) 1f else model.zoom / 2f
            model.panX *= model.zoom / old; model.panY *= model.zoom / old
        } else { model.zoomMode = false; model.panX = 0f; model.panY = 0f }
    }
    fun pan(dx: Float, dy: Float) {
        if (model.zoom <= 1f) return
        // as the normal player: the picture fitted to a 1920x1080 screen, zoomed
        val maxX = (1920f * model.zoom - 1920f).coerceAtLeast(0f) / 2f
        val maxY = (1080f * model.zoom - 1080f).coerceAtLeast(0f) / 2f
        model.panX = (model.panX + dx).coerceIn(-maxX, maxX)
        model.panY = (model.panY + dy).coerceIn(-maxY, maxY)
    }

    // Back zooms out, else closes the menu, else hides the banner, else returns to the listings
    GuideBackHandler(onHold = { viewModel.closeGuide() }) {
        when {
            model.zoomMode -> zoomOut()
            menuOpen -> menuOpen = false
            model.banner != null -> model.hideBanner()
            else -> model.showFullscreen(false)
        }
    }
    val focus = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().then(if (model.zoomMode) Modifier.border(2.dp, Color.White) else Modifier)) {
        GuidePlayer(model, streams, keys.fillMaxSize().focusRequester(focus).focusable()
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                val banner = model.banner
                val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                when {
                    // zooming: OK zooms in, the arrows pan, Back zooms out
                    model.zoomMode -> when {
                        ok -> { if (model.zoom < 64f) { val old = model.zoom; model.zoom = if (old == 1f) 2f else old * 2f
                            model.panX *= model.zoom / old; model.panY *= model.zoom / old }; true }
                        e.key == Key.DirectionUp -> { pan(0f, 100f); true }
                        e.key == Key.DirectionDown -> { pan(0f, -100f); true }
                        e.key == Key.DirectionLeft -> { pan(100f, 0f); true }
                        e.key == Key.DirectionRight -> { pan(-100f, 0f); true }
                        else -> false
                    }
                    // the menu: Left and Right move along it, OK presses, Up and Down close it
                    menuOpen -> when {
                        ok -> { press(focused); true }
                        e.key == Key.DirectionLeft -> { menuFocus = toolbarStep(buttons, focused, -1); true }
                        e.key == Key.DirectionRight -> { menuFocus = toolbarStep(buttons, focused, 1); true }
                        e.key == Key.DirectionUp || e.key == Key.DirectionDown -> { menuOpen = false; true }
                        else -> false
                    }
                    // the banner: Up and Down the other channels, Right and Left the channel's later programs,
                    // OK tunes to a program on now (a later one does nothing)
                    banner != null -> when {
                        e.key == Key.DirectionUp -> { model.moveBanner(-1); true }
                        e.key == Key.DirectionDown -> { model.moveBanner(1); true }
                        e.key == Key.DirectionRight -> { model.stepBanner(1); true }
                        e.key == Key.DirectionLeft -> { model.stepBanner(-1); true }
                        ok -> {
                            if (model.bannerOnNow) {
                                model.hideBanner()
                                if (banner != model.channel) model.tune(banner)
                            }
                            true
                        }
                        else -> false
                    }
                    e.key == Key.DirectionUp -> { model.surf(-1); true }
                    e.key == Key.DirectionDown -> { model.surf(1); true }
                    e.key == Key.DirectionRight -> { model.channel?.let { model.showBanner(it) }; true }
                    ok -> { if (buttons.isNotEmpty()) { menuFocus = buttons.first(); menuOpen = true }; true }
                    else -> false
                }
            }, fullScreen = true)
        model.banner?.let { n ->
            model.data?.channels?.firstOrNull { it.number == n }?.let { c ->
                TvChannelBanner(model, c, Modifier.align(Alignment.BottomCenter))
            }
        }
        model.hint?.let {
            Text(it, color = Color.White, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 32.dp)
                    .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp))
        }
        androidx.compose.animation.AnimatedVisibility(visible = menuOpen && !model.zoomMode,
            enter = androidx.compose.animation.slideInVertically { it } + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.slideOutVertically { it } + androidx.compose.animation.fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)) {
            Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.6f)).padding(16.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                buttons.forEach { id ->
                    ToolbarButton(id = id, isFocused = id == focused, currentTranscodeModeName = model.qualityName,
                        currentAspectRatioName = GUIDE_ASPECTS.getOrNull(model.aspectIndex)?.first ?: "Original",
                        onFocused = {}, onClick = { press(id) }, width = if (id == JUMP_TO_ORIGINAL) 150.dp else 92.dp)
                    if (id != buttons.last()) Spacer(Modifier.width(8.dp))
                }
            }
        }
    }
    // the menu's dialogs, as the normal player's
    TranscodeDialog(show = showQuality, selectedModeIndex = GUIDE_QUALITIES.indexOf(model.quality),
        transcodeModes = GUIDE_QUALITIES.map { q -> q?.let { transcodeModes[it] } ?: TranscodeMode("Automatic") },
        title = "Quality", onDismiss = { showQuality = false },
        onModeSelected = { showQuality = false; model.chooseQuality(GUIDE_QUALITIES[it]) })
    AudioDialog(show = showAudio, labels = audioLabels(model.audioTracks),
        selected = model.audioTracks.indexOfFirst { it.index == model.shownAudioTrack }, note = null,
        onDismiss = { showAudio = false },
        onSelected = { i -> showAudio = false; model.audioTracks.getOrNull(i)?.let { model.chooseAudio(it.index) } })
    val subs = model.subtitles
    val appContext = LocalContext.current
    SubtitleDialog(show = showSubtitles && subs != null, availableSubtitles = subs?.labels.orEmpty(),
        selectedSubtitleIndex = subs?.selected ?: -1, onDismiss = { showSubtitles = false },
        onSubtitleSelected = { model.chooseSubtitle(it) },
        onDownloadRequested = {
            val s = subs ?: return@SubtitleDialog
            showSubtitles = false; showOnline = true
            searching = true; downloadStatus = null; results = emptyList()
            scope.launch {
                try {
                    val found = s.search(deviceSubtitleLanguages())
                    results = found.results
                    val q = found.query
                    val what = listOfNotNull(q?.title, q?.year?.takeIf { it > 0 }?.toString(),
                        if ((q?.season ?: 0) > 0 || (q?.episode ?: 0) > 0) "S%02dE%02d".format(q?.season, q?.episode) else null).joinToString(" ")
                    searchNote = if (found.results.isEmpty()) "Nothing found for $what in ${q?.languages?.joinToString(", ")}."
                        else "${found.results.size} found for $what${if (q?.tmdb == true) " (by the current TMDB match)" else ""}. Best matches first."
                } catch (e: Exception) {
                    downloadStatus = e.message ?: "Search failed"
                } finally {
                    searching = false
                }
            }
        },
        timing = subs?.takeIf { it.selectedTrack?.text == true }?.let { subtitleOffsetText(it.offsetMs) },
        onTiming = { showSubtitles = false; showTiming = true },
        canDelete = { subs?.canDelete(it) == true },
        onDelete = { index -> subs?.let { s -> scope.launch { s.deleteFor(appContext, null, index) } } })
    SubtitleTimingDialog(show = showTiming && subs != null, offsetMs = subs?.offsetMs ?: 0,
        onShift = { subs?.shift(it) }, onDismiss = { showTiming = false })
    OnlineSubtitlesDialog(show = showOnline, isSearching = searching, status = downloadStatus,
        note = searchNote, results = results,
        onDismiss = { showOnline = false; results = emptyList(); downloadStatus = null; searchNote = null },
        onChosen = { hit ->
            val s = subs ?: return@OnlineSubtitlesDialog
            downloadStatus = if (hit.downloaded) "Loading…" else "Downloading…"
            scope.launch {
                try {
                    val before = s.burnIn
                    s.download(hit) // selects itself
                    model.subtitleDownloaded(before)
                    showOnline = false; results = emptyList(); downloadStatus = null
                } catch (e: Exception) {
                    downloadStatus = e.message ?: "Download failed"
                }
            }
        })
    // focus back on the picture when a dialog closes
    val dialogOpen = showAudio || showQuality || showSubtitles || showTiming || showOnline
    LaunchedEffect(dialogOpen) { if (!dialogOpen) focus.tryFocus() }
}

@OptIn(ExperimentalTvMaterial3Api::class)
/** Full screen's channel banner, along the bottom: the channel's logo, number and name, and the program it shows
 *  (on now, or a later one stepped to with Right: its title, episode, times and description; the tuned channel's on
 *  now from what plays, the rest from the grid), and the time at its lower right. */
@Composable
private fun TvChannelBanner(model: GuideModel, c: GuideChannel, modifier: Modifier) {
    val context = LocalContext.current
    val tuned = c.number == model.channel
    val onNow = model.bannerOnNow
    val listing = model.bannerListing(c)
    val info = (if (tuned && onNow) model.now?.program else null) ?: listing?.info
    Row(modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, 0.25f to Color(0xE6000000), 1f to Color(0xF2000000)))
        .padding(start = 48.dp, end = 48.dp, top = 96.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.width(220.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AsyncImage(model = model.logoUrl(c, 512), contentDescription = null, modifier = Modifier.fillMaxWidth())
            GuideText("${c.number}  ${c.name}", fontSize = 22.sp, color = Color(0xFF7CFC00), mono = true)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!onNow) GuideText(if (listing != null && model.listingNow(c)?.end == listing.start) "NEXT" else "LATER",
                fontSize = 16.sp, color = Color(0xFF7CFC00), mono = true)
            GuideText((info?.title ?: "Off the air") + (info?.year?.let { " ($it)" } ?: ""), fontSize = 30.sp, color = Color(0xFFFFD23F))
            info?.episodeLabel?.let { GuideText(it, fontSize = 20.sp) }
            if (listing != null) GuideText(guideFacts(context, c, listing), fontSize = 18.sp, color = Color(0xFFDDDDDD))
            info?.about?.let {
                androidx.compose.material3.Text(it, color = Color.White, fontSize = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            // the hints, and the time at the lower right: the banner grows upward with its program's text, so the
            // bottom line stays put as Up and Down go through the channels
            Row(verticalAlignment = Alignment.CenterVertically) {
                GuideText(listOfNotNull(if (!tuned && onNow) "OK to watch" else null, if (onNow) "▶ later" else "◀▶ earlier or later",
                    "▲▼ other channels", "Back to close").joinToString(" · "),
                    Modifier.weight(1f), fontSize = 15.sp, color = Color(0xFFAAAAAA))
                GuideText(guideTime(context, model.clock.takeIf { it > 0 } ?: model.serverNow()), fontSize = 26.sp, mono = true) // clock ticks each second
            }
        }
    }
}

@Composable
private fun TvGuideDetails(model: GuideModel, modifier: Modifier) {
    val context = LocalContext.current
    val (c, l) = model.selected ?: run {
        Box(modifier) {
            Text(model.error ?: if (model.data == null) "Loading the Guide…" else "", style = MaterialTheme.typography.titleMedium)
        }
        return
    }
    val info = l.info
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        info?.poster?.let {
            AsyncImage(model = model.posterUrl(it), contentDescription = null,
                modifier = Modifier.fillMaxHeight().aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)))
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text((info?.title ?: "Off the air") + (info?.year?.let { " ($it)" } ?: ""),
                style = MaterialTheme.typography.headlineSmall, color = guideAccent(MaterialTheme.colorScheme.primary),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            info?.episodeLabel?.let { Text(it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
            Text(guideFacts(context, c, l), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            ReportVoiceOver(model, c.number) { label, onClick -> TvSecondaryButton(onClick = onClick) { Text(label) } }
            info?.about?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The menu's Jump to Original button: the normal player's toolbar ids end at 9. */
const val JUMP_TO_ORIGINAL = 10

private val ChannelWidth = 210.dp
private val RowHeight = 56.dp

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TvGuideGrid(model: GuideModel, logoColor: String, playerFocus: FocusRequester, backToNow: Int,
                        onTunedFocus: (Boolean) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val data = model.data ?: return
    val channels = data.channels
    if (channels.isEmpty()) {
        Text("There are no channels yet: the Guide is planned a minute after the server starts.", modifier = modifier)
        return
    }
    // the tuned channel's program on now takes focus first
    val entry = remember { FocusRequester() }
    var focusedOnce by remember { mutableStateOf(false) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex =
        channels.indexOfFirst { it.number == model.channel }.coerceAtLeast(0))
    val across = rememberScrollState() // every row's half hours (and the times over them) scroll together
    BoxWithConstraints(modifier) {
    // 3½ hours fit across; the rest scrolls in as focus moves right, loaded as it gets near the end
    val halfHour = (maxWidth - ChannelWidth - 4.dp) / 7
    val width = halfHour * ((data.to - data.from).toFloat() / GuideModel.HALF_HOUR)
    fun x(ms: Long) = halfHour * ((ms - data.from).toFloat() / GuideModel.HALF_HOUR)
    Column(Modifier.fillMaxSize()) {
        // the half hours across the top (the day at midnight)
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            // the day at the grid's left edge, as it scrolls, and the time now
            val density = androidx.compose.ui.platform.LocalDensity.current
            val leftEdge = data.from + (across.value / with(density) { halfHour.toPx() } * GuideModel.HALF_HOUR).toLong()
            Column(Modifier.width(ChannelWidth).padding(start = 8.dp)) {
                Text(DateFormatHelper.day(leftEdge), style = MaterialTheme.typography.labelLarge)
                Text(guideTime(context, model.clock.takeIf { it > 0 } ?: model.serverNow()),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black)
            }
            Box(Modifier.weight(1f).fillMaxHeight().padding(start = 4.dp).horizontalScroll(across, enabled = false)) {
                Box(Modifier.width(width).fillMaxHeight()) {
                    var t = data.from
                    while (t < data.to) {
                        // on the row's bottom, beside the time now
                        Text(guideTimeOrDay(context, t), Modifier.align(Alignment.BottomStart).offset(x = x(t))
                            .padding(start = 6.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge)
                        // a tick at the quarter past and to the hour: programs can start there
                        if (t + GuideModel.HALF_HOUR / 2 < data.to)
                            Box(Modifier.align(Alignment.BottomStart).offset(x = x(t + GuideModel.HALF_HOUR / 2)).width(1.dp).height(8.dp)
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)))
                        t += GuideModel.HALF_HOUR
                    }
                }
            }
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            items(channels, key = { it.number }) { c ->
                TvGuideRow(model, c, data.from, data.to, logoColor, across, width, ::x,
                    entry = if (c.number == model.channel) entry else null,
                    up = if (c == channels.first()) playerFocus else null, onTunedFocus = onTunedFocus)
            }
        }
    }
    // the time line: one line from the half hours down to the last channel, over the programs; it
    // moves with their scroll and hides behind the channels' column
    val now = model.clock.takeIf { it > 0 } ?: model.serverNow()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val lineX = with(density) { (ChannelWidth + 4.dp + x(now)).roundToPx() } - across.value
    if (now in data.from..data.to && lineX >= with(density) { (ChannelWidth + 4.dp).roundToPx() })
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(lineX, 0) }.width(2.dp)
            .height(minOf(maxHeight, 30.dp + RowHeight * channels.size))
            .background(guideAccent(MaterialTheme.colorScheme.primary)))
    }
    LaunchedEffect(model.channel, data) {
        if (!focusedOnce && model.channel != null) {
            kotlinx.coroutines.delay(100)
            focusedOnce = entry.tryFocus()
        }
    }
    // Back: the tuned channel's program on now, scrolled to
    LaunchedEffect(backToNow) {
        if (backToNow == 0) return@LaunchedEffect
        val i = channels.indexOfFirst { it.number == model.channel }
        if (i < 0) return@LaunchedEffect
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == i }) listState.scrollToItem(i)
        across.scrollTo(0)
        kotlinx.coroutines.delay(50)
        entry.tryFocus()
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TvGuideRow(model: GuideModel, c: GuideChannel, from: Long, to: Long, logoColor: String,
                       across: androidx.compose.foundation.ScrollState, width: androidx.compose.ui.unit.Dp,
                       x: (Long) -> androidx.compose.ui.unit.Dp, entry: FocusRequester?, up: FocusRequester?,
                       onTunedFocus: (Boolean) -> Unit) {
    val context = LocalContext.current
    val tuned = model.channel == c.number
    Row(Modifier.fillMaxWidth().height(RowHeight).padding(vertical = 3.dp)) {
        // its logo, number and name
        Row(Modifier.width(ChannelWidth).fillMaxHeight()
            .background(if (tuned) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surface,
                RoundedCornerShape(6.dp))
            .onFocusChanged { if (it.isFocused) onTunedFocus(tuned) }
            // OK on the tuned channel goes full screen (the picture is hard to reach with the arrows)
            .tvClickable(RoundedCornerShape(6.dp), 1f, 2.dp) { if (tuned) model.showFullscreen(true) else { model.tune(c.number); onTunedFocus(true) } }
            .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AsyncImage(model = model.logoUrl(c, 256, logoColor), contentDescription = c.name,
                modifier = Modifier.size(width = 88.dp, height = 44.dp))
            Column {
                Text("${c.number}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black)
                Text(c.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight().padding(start = 4.dp).horizontalScroll(across)) {
            Box(Modifier.width(width).fillMaxHeight()) {
                val now = model.serverNow()
                rememberGridRow(model, c.listings.orEmpty(), from).forEach { (l, shownFrom) ->
                    val start = maxOf(shownFrom, from)
                    val end = minOf(l.end, to)
                    if (end <= start) return@forEach
                    val onNow = l.start <= now && now < l.end
                    val quarter = quarterStart(context, l.start)
                    var m = Modifier.offset(x = x(start)).width(x(end) - x(start) - 3.dp).fillMaxHeight()
                    if (onNow && entry != null) m = m.focusRequester(entry)
                    if (up != null) m = m.focusProperties { this.up = up }
                    Box(m
                        .background(if (onNow) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                            RoundedCornerShape(6.dp))
                        // a line round each program, as the web's grid, so where one ends and the next starts shows
                        .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f), RoundedCornerShape(6.dp))
                        .onFocusChanged {
                            if (it.isFocused) {
                                onTunedFocus(tuned && l.start <= model.serverNow() && model.serverNow() < l.end)
                                model.selected = c to l
                                // near the end of what's loaded: the next hours
                                if (l.end > to - 2 * GuideModel.HALF_HOUR) model.extendGrid()
                            }
                        }
                        .tvClickable(RoundedCornerShape(6.dp), 1f, 2.dp) {
                            // tuned under the focus: the focus is on the tuned channel's program on now
                            if (onNow && model.channel != c.number) { model.tune(c.number); onTunedFocus(true) }
                            else if (onNow) model.showFullscreen(true)
                        }
                        .padding(horizontal = 8.dp, vertical = if (quarter != null) 1.dp else 4.dp),
                        contentAlignment = Alignment.CenterStart) {
                        val density = LocalDensity.current
                        GridProgramText(l.info?.title ?: "Off the air",
                            l.info?.episodeLabel ?: l.info?.takeIf { it.kind == "movie" }?.year?.toString(), across,
                            with(density) { (x(start) + 8.dp).toPx() }, with(density) { (x(end) - 11.dp).toPx() },
                            (l.start < from), (l.end > to), MaterialTheme.typography.titleSmall, MaterialTheme.typography.labelSmall,
                            MaterialTheme.colorScheme.onSurface, quarter)
                    }
                }
            }
        }
    }
}

/** The grid's corner: the day ("Thu, Nov 26"). */
private object DateFormatHelper {
    fun day(ms: Long): String = java.text.SimpleDateFormat("EEE, MMM d", java.util.Locale.getDefault()).format(java.util.Date(ms))
}
