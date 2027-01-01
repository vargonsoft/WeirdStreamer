package com.vargon.weirdstreamer.ui.components

import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.tv.material3.*
import com.vargon.weirdstreamer.api.models.DiscInfo
import com.vargon.weirdstreamer.SmbDataSourceFactory
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.SubtitleHit
import com.vargon.weirdstreamer.WeirdStreamerApplication
import com.vargon.weirdstreamer.api.ApiService
import com.vargon.weirdstreamer.api.models.TrickplayInfo
import com.vargon.weirdstreamer.api.models.forDiscTitle
import com.vargon.weirdstreamer.api.models.progressTitle
import com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.File

/** How long after a skip one the other way goes back to where the skipping started. */
private const val SKIP_REVERSAL_WINDOW_MS = 2000L

@OptIn(UnstableApi::class)
@Composable
fun VideoPlayer(viewModel: MediaViewModel, path: String, onBack: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Determine if this is an SMB or Server source
    val isSmbSource = remember(path) { path.startsWith("smb://") }

    // DVD disc images (.iso) are always transcoded by the server, one title at a time, with the
    // chosen angle and tracks; the disc dialog changes them.
    val isDisc = remember(path) {
        viewModel.getFileItemForPath(path)?.let { item ->
            isDiscPath(item.name) || isDiscPath(item.originalPath ?: "")
        } ?: false
    }
    var discInfo by remember { mutableStateOf<DiscInfo?>(null) }
    var discTitle by remember { mutableIntStateOf(0) } // 0: the main title
    var discAngle by remember { mutableIntStateOf(1) }
    var discAudio by remember { mutableIntStateOf(0) }
    var discSubtitle by remember { mutableIntStateOf(-1) }
    var showDiscDialog by remember { mutableStateOf(false) }
    val discQuery = if (isDisc) "&title=$discTitle&angle=$discAngle&audio=$discAudio" else ""

    // Subtitles from the server, as on the web: the video's own tracks, then files beside it and
    // downloads, drawn over the video whatever the stream (SubtitleOverlay). A picture track other
    // than PGS or DVD is burned into a transcode. A disc's are its title's DVD tracks, drawn the
    // same (chosen in the disc dialog). SMB files keep the player's own tracks.
    val serverSubs = remember(path) { if (isSmbSource) null else ServerSubtitles.forStream(path, forDisc = isDisc) }
    val burnIn = serverSubs?.burnIn ?: -1
    // Stereo audio in transcodes, once a surround one has failed to decode (AudioFallback)
    var stereoAudio by remember(path) { mutableStateOf(AudioFallback.stereo) }

    // Transcode state
    // A video too big for this box's hardware decoder (4K on a 1080p box) starts transcoded,
    // like a disc; it's decided per video, so the next one starts on its own terms.
    val tooBigToDecode = remember(path) {
        val item = viewModel.getFileItemForPath(path)
        !isSmbSource && !VideoDecoders.canPlay(item?.width, item?.height)
    }
    var selectedTranscodeModeIndex by remember(path) { mutableIntStateOf(if (isDisc || tooBigToDecode) 1 else 0) }
    // (read when used: a player goes on through a change of size, and so do its listeners)
    val currentTranscodeMode by remember(path) { derivedStateOf { transcodeModes[selectedTranscodeModeIndex] } }

    // Where the user stopped last time (0 to start over), as the view model says.
    val startAtMs = remember(path) { viewModel.playbackStartMs }
    var resumePending by remember(path) { mutableStateOf(startAtMs > 0) }
    var ended by remember(path) { mutableStateOf(false) }

    // Where the original starts when it's gone back to from a transcode (its player is a new one)
    var originalStartMs by remember(path) { mutableLongStateOf(0L) }

    // Track the start offset for transcoded streams (discs start their stream at the resume point)
    var transcodeStartOffset by remember(path) { mutableLongStateOf(if (isDisc && !isSmbSource) startAtMs else 0L) }

    // Store the original full duration (before any transcoding)
    var fullDuration by remember { mutableLongStateOf(0L) }

    // How a transcode treats the video and the audio (StreamChoice): copyStartMs is the start
    // asked for when it copies the video, transcodeStartOffset where the stream really begins.
    val choice = remember(path) { if (isSmbSource || isDisc) null else StreamChoice.forStream(path) }
    val copiesVideo = choice?.copiesVideo == true
    val audioStep = choice?.audio
    var copyStartMs by remember(path) { mutableLongStateOf(0L) }
    var restartJob by remember(path) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var originalByHand by remember(path) { mutableStateOf(false) } // plays as it is, even silent
    var modeByHand by remember(path) { mutableStateOf(false) } // a transcode mode picked: a slow connection doesn't change it
    var switching by remember(path) { mutableStateOf(false) }
    var fullMode by remember(path) { mutableIntStateOf(if (isDisc || tooBigToDecode) 1 else 0) } // before a slow connection made it smaller

    /** The stream from [startMs]: as it's playing, or in another [mode] as [plan] says. */
    fun transcodedUrl(startMs: Long, mode: TranscodeMode = currentTranscodeMode, plan: StreamChoice.Plan? = null): String {
        var url = path + (if (path.contains("?")) "&" else "?")
        url += choice?.videoQuery(mode, plan?.copiesVideo ?: choice.copiesVideo)
            ?: ("transcode=1" + transcodeQuery(mode)) // no taller than the hardware decodes
        url += choice?.trackQuery(plan?.track ?: choice.audioTrack).orEmpty()
        url += discQuery
        if (burnIn >= 0) url += "&subtitle=$burnIn"
        val audio = if (plan != null) plan.audio else choice?.audio
        if (audio != null) url += audio.query else if (stereoAudio) url += "&channels=2"
        if (startMs > 0) url += "&start=${StreamChoice.streamStart(startMs)}"
        return url
    }

    // The audio track a stream from the server carries (the original plays the chosen one itself)
    val streamAudioTrack = if (currentTranscodeMode.isOriginal) -1 else choice?.audioTrack ?: -1

    // Build the actual video URL with transcode parameters
    val videoUrl = remember(path, selectedTranscodeModeIndex, discQuery, burnIn, stereoAudio, copiesVideo, audioStep, streamAudioTrack) {
        if (!isSmbSource && !currentTranscodeMode.isOriginal) {
            transcodedUrl(if (copiesVideo) copyStartMs else transcodeStartOffset)
        } else {
            path
        }
    }

    // The start is held while the TV changes its display mode for the video or goes into HDR (Settings'
    // start delays): the TV shows nothing for a few seconds then, and the video would play on unseen.
    // Every player made meanwhile (another transcode mode) starts paused too.
    var startHold by remember(path) { mutableStateOf(viewModel.switchStartDelay > 0 || viewModel.hdrStartDelay > 0) }
    // Whether the first frame shown was HDR or Dolby Vision (null: none shown yet).
    var firstFrameHdr by remember(path) { mutableStateOf<Boolean?>(null) }

    // A stream that took over without a break (SeamlessStreams) plays in the same player; any other gets a new one.
    var tookOver by remember(path) { mutableStateOf<Pair<String, Any>?>(null) }
    val playerKey = remember(videoUrl) { tookOver?.takeIf { it.first == videoUrl }?.second ?: Any() }

    val streams = remember(playerKey) {
        val loadControl = streamLoadControl().setBackBuffer(KEPT_MS, true).build()
        val connections = StreamConnections()

        val sources = if (isSmbSource) {
            DefaultMediaSourceFactory(context, KeepingExtractors())
                .setDataSourceFactory(SmbDataSourceFactory(viewModel.credentialManager, viewModel.baseContext))
        } else {
            DefaultMediaSourceFactory(context, KeepingExtractors()).setServerStreams(connections)
        }
        val made = SeamlessStreams(ExoPlayer.Builder(context, SteadySoundRenderers(context)).setLoadControl(loadControl).setMediaSourceFactory(sources).build(), sources, keeps = true, connections = connections)

        made.player.apply {
            // The server's subtitles are drawn over the video, so the stream's own stay off.
            trackSelectionParameters = if (serverSubs != null) trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            else subtitlesOffByDefault(trackSelectionParameters)
            // A direct stream seeks to the resume point; a transcoded one starts there.
            val startMs = if (resumePending) startAtMs else originalStartMs
            made.play(videoUrl, if (currentTranscodeMode.isOriginal) startMs else 0)
            resumePending = false
            prepare()
            playWhenReady = !startHold
        }
        made
    }
    val exoPlayer = streams.player

    val skipper = remember(path) { Skipper(scope) }
    DisposableEffect(skipper) { onDispose { skipper.cancel() } }

    var isPlaying by remember { mutableStateOf(true) }
    var isPaused by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(true) }
    var playbackFailed by remember { mutableStateOf(false) }
    var failureReason by remember { mutableStateOf<String?>(null) }
    KeepsScreensaverAway(viewModel, isPlaying || isBuffering && !isPaused && !playbackFailed)
    var showControls by remember { mutableStateOf(false) }
    var lastInteractionTime by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var lastControlsHideTime by remember { mutableLongStateOf(0L) }

    // Trickplay state
    var loadedTrickplay by remember { mutableStateOf<TrickplayInfo?>(null) }
    // A disc's frames are for its main feature: none while another title plays.
    val trickplayInfo = loadedTrickplay?.forDiscTitle(discTitle, discInfo?.mainTitle)
    var isTrickplayVisible by remember { mutableStateOf(false) }
    var selectedTrickplayIndex by remember { mutableIntStateOf(-1) }
    var trickplayScrollRequest by remember { mutableIntStateOf(-1) }
    var lastConfirmEventTime by remember { mutableLongStateOf(0L) }

    // Zoom state
    var zoomLevel by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }
    var isZoomMode by remember { mutableStateOf(false) }
    var showZoomToolbar by remember { mutableStateOf(false) }
    var rotation by remember { mutableFloatStateOf(0f) }

    // Aspect ratio
    val aspectRatios = listOf("Original", "16:9", "21:9", "4:3", "5:4", "1:1")
    val aspectRatioValues = listOf(null, 16f / 9f, 21f / 9f, 4f / 3f, 5f / 4f, 1f)
    var currentAspectRatioIndex by remember { mutableIntStateOf(0) }
    var currentAspectRatio by remember { mutableStateOf<Float?>(null) }
    var toolbarFocus by remember { mutableIntStateOf(-1) } // the button last used while this player is open; -1 none yet
    val hasAudioChoice = (choice?.audioTracks?.size ?: 0) > 1
    // Who's on screen: shown while paused, and the toolbar's In this scene opens them
    val scenes = if (isSmbSource) null else rememberVideoScenes(viewModel, path)?.forDiscTitle(discTitle, discInfo?.mainTitle)
    var showSceneDialog by remember { mutableStateOf(false) }
    var openedInPause by remember { mutableStateOf(false) } // the toolbar, since the video was paused
    var scenePerson by remember { mutableStateOf<com.vargon.weirdstreamer.api.models.ScenePerson?>(null) }
    val toolbarIds = toolbarButtons(isSmbSource, isDisc, hasAudioChoice, scenes != null)
    // The first button until another is used, and in place of one that's gone (another title of a disc has no scenes)
    val toolbarFocusedButton = toolbarFocus.takeIf { it in toolbarIds } ?: toolbarIds.first()
    var videoAspectRatio by remember { mutableFloatStateOf(16f / 9f) }
    var videoPaddingPx by remember { mutableIntStateOf(0) }
    
    // Dialog states
    var showSubtitleDialog by remember { mutableStateOf(false) }
    var showTimingDialog by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showTranscodeDialog by remember { mutableStateOf(false) }
    var showAudioDialog by remember { mutableStateOf(false) }

    // A toolbar button pressed, by OK or a click.
    fun pressToolbarButton(id: Int) {
        when (id) {
            0 -> showTranscodeDialog = true
            1 -> { isZoomMode = true; zoomLevel = 1f; panX = 0f; panY = 0f; showZoomToolbar = false }
            2 -> showSpeedDialog = true
            3 -> videoPaddingPx += 1
            4 -> if (videoPaddingPx > 0) videoPaddingPx -= 1
            5 -> { currentAspectRatioIndex = (currentAspectRatioIndex + 1) % aspectRatios.size; currentAspectRatio = aspectRatioValues[currentAspectRatioIndex] }
            6 -> showSubtitleDialog = true
            7 -> rotation = (rotation + 90f) % 360f
            8 -> showDiscDialog = true
            9 -> showAudioDialog = true
            SCENE_BUTTON -> showSceneDialog = true
        }
    }
    var showDownloadDialog by remember { mutableStateOf(false) }
    
    var availableSubtitles by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectedSubtitleIndex by remember { mutableIntStateOf(-1) }
    var subtitleResults by remember { mutableStateOf<List<SubtitleHit>>(emptyList()) }
    var subtitleSearchNote by remember { mutableStateOf<String?>(null) }
    var isSearchingSubtitles by remember { mutableStateOf(false) }
    var downloadStatus by remember { mutableStateOf<String?>(null) }

    // This video's remembered subtitle choice is applied once per player (a transcode switch
    // makes a new player, whose tracks arrive again).
    val subtitleVideo = remember(path) { viewModel.getFileItemForPath(path)?.originalPath ?: path.substringBefore("&") }
    var subtitlesRestoredFor by remember { mutableStateOf<Any?>(null) }

    fun selectSubtitleTrack(index: Int) {
        selectedSubtitleIndex = index
        val tracks = exoPlayer.currentTracks
        var subtitleCount = 0

        for (group in tracks.groups) {
            if (group.type == C.TRACK_TYPE_TEXT) {
                if (index == -1) {
                    // Off: back to no subtitles (forced ones aside), not the file's default track.
                    exoPlayer.trackSelectionParameters = subtitlesOffByDefault(
                        exoPlayer.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).build())
                    return
                }

                for (i in 0 until group.length) {
                    if (subtitleCount == index) {
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i)).build()
                        return
                    }
                    subtitleCount++
                }
            }
        }
    }

    // Fetch metadata
    LaunchedEffect(path) {
        if (!isSmbSource) {
            try {
                val encodedPath = path.substringAfter("path=").substringBefore("&")
                val okHttpClient = WeirdStreamerApplication.getOkHttpClient()
                val retrofit = Retrofit.Builder().baseUrl(path.substringBefore("/api"))
                    .client(okHttpClient).addConverterFactory(GsonConverterFactory.create()).build()
                val api = retrofit.create(ApiService::class.java)
                val response = api.getMetadata(encodedPath)
                if (response.isSuccessful) {
                    response.body()?.let { metadata ->
                        metadata.duration?.let { fullDuration = (it * 1000).toLong() }
                        if (isDisc) {
                            api.getDisc(encodedPath).body()?.let { disc ->
                                discInfo = disc
                                disc.title(discTitle)?.let { fullDuration = (it.duration * 1000).toLong() }
                            }
                        }
                        viewModel.getFileItemForPath(path)?.let { viewModel.fetchTrickplayInfo(it) }?.let { loadedTrickplay = it }
                    }
                }
            } catch (e: Exception) { Log.e("VideoPlayer", "Failed to load metadata", e) }
        }
    }

    LaunchedEffect(isPaused) { if (!isPaused) openedInPause = false }
    var isSeekingSlider by remember { mutableStateOf(false) }
    var playbackPosition by remember(path) { mutableLongStateOf(startAtMs) }

    /** Back to the original file, from where the player is. */
    fun playOriginal() {
        choice?.clear()
        originalStartMs = playbackPosition
        selectedTranscodeModeIndex = 0
    }

    /** Starts [plan] at [atMs] in mode [index]: all at once, for one new stream. */
    suspend fun startPlan(plan: StreamChoice.Plan?, index: Int, atMs: Long) {
        val begins = if (plan?.copiesVideo == true) choice?.startOf(atMs) ?: atMs else atMs
        copyStartMs = atMs
        transcodeStartOffset = begins
        if (plan != null) choice?.apply(plan)
        selectedTranscodeModeIndex = index
        switching = false
    }

    /** Switches to transcode mode [index] at [atMs]; [failed] is what the original failed on, if it
     *  did; [track] is the audio track to play (else the one playing). */
    fun chooseTranscode(index: Int, atMs: Long, failed: FailedSide? = null, track: Int? = null) {
        scope.launch {
            val mayCopy = (serverSubs?.burnIn ?: -1) < 0 && !tooBigToDecode
            val plan = choice?.let { it.plan(context, transcodeModes[index], mayCopy, failed, track ?: it.audioTrack) }
            startPlan(plan, index, atMs)
        }
    }

    // The audio track chosen for this video last time. A video too big for the hardware starts
    // transcoded (and its audio can still be kept); the original plays a track the device decodes
    // itself, and the server converts one it doesn't (Compatibility (Auto)).
    LaunchedEffect(path) {
        val c = choice ?: return@LaunchedEffect
        c.load()
        val saved = AudioMemory.get(context, subtitleVideo)?.let { AudioMemory.resolve(it, audioLabels(c.audioTracks)) } ?: c.preferredTrack
        // a connection too slow for the file a while ago: a size that fits
        val size = if (viewModel.adjustBandwidth.videos) Bandwidth.startSize(path, c.fileRate, c.sound(context, saved)) else null
        when {
            size != null -> { if (saved >= 0 && !c.originalPlays(context, saved)) fullMode = 1; chooseTranscode(size, if (playbackPosition > 0) playbackPosition else startAtMs, track = saved) }
            tooBigToDecode -> chooseTranscode(1, startAtMs, track = saved)
            saved < 0 -> {}
            c.originalPlays(context, saved) -> c.chooseForOriginal(saved)
            else -> chooseTranscode(1, playbackPosition, track = saved)
        }
    }

    // The start delays. The box switches the display's mode (frame rate) and goes into HDR only once frames
    // flow: a paused first frame changes nothing. So a held start plays muted until the switch begins
    // (the display's mode changes; for HDR, the video is playing), then goes back to where it started,
    // paused, for the delay (each counted from its own event), and plays from there.
    val playerNow by rememberUpdatedState(exoPlayer)
    LaunchedEffect(path) {
        if (!startHold) return@LaunchedEffect
        val activity = context.findActivity()
        val startMode = activity?.let { DisplayMatch.modeId(it) }
        val switchWait = viewModel.switchStartDelay.takeIf { activity != null && viewModel.matchDisplay && DisplayMatch.FRAME_RATE } ?: 0
        val hdrWait = viewModel.hdrStartDelay
        // What the video needs: a display switch (its frame rate), HDR (its first frame).
        var needsSwitch = false
        var hdr = false
        coroutineScope {
            launch {
                if (switchWait <= 0) return@launch
                choice?.load()
                val rate = DisplayMatch.contentRate(choice?.frameRate ?: 0.0) ?: return@launch
                needsSwitch = DisplayMatch.modeId(activity!!) != startMode || DisplayMatch.willSwitch(activity, rate)
                if (needsSwitch) Log.i("DisplayMatch", "Start held for the display's switch to $rate fps")
            }
            launch {
                if (hdrWait <= 0) return@launch
                hdr = withTimeoutOrNull(30_000) { snapshotFlow { firstFrameHdr }.filterNotNull().first() } ?: false
                if (hdr) Log.i("DisplayMatch", "Start held for HDR")
            }
        }
        if (startHold && (needsSwitch || hdr)) {
            val player = playerNow
            val from = player.currentPosition
            var switchedAt = 0L
            var hdrAt = 0L
            player.volume = 0f
            player.playWhenReady = true
            coroutineScope {
                launch {
                    if (!needsSwitch) return@launch
                    val switched = withTimeoutOrNull(5_000) {
                        while (DisplayMatch.modeId(activity!!) == startMode) delay(100)
                    } != null
                    if (switched) switchedAt = SystemClock.elapsedRealtime()
                    Log.i("DisplayMatch", "Display switched: $switched")
                }
                launch {
                    if (!hdr) return@launch
                    withTimeoutOrNull(5_000) { while (!player.isPlaying) delay(50) }
                    hdrAt = SystemClock.elapsedRealtime()
                    delay(300) // a few frames out, for the box to start its switch
                }
            }
            if (startHold && playerNow === player) { // not started by hand, nor another player made, meanwhile
                player.playWhenReady = false
                player.seekTo(from)
                player.volume = 1f
                val until = maxOf(
                    if (switchedAt > 0) switchedAt + switchWait * 1000L else 0L,
                    if (hdrAt > 0) hdrAt + hdrWait * 1000L else 0L,
                )
                delay(until - SystemClock.elapsedRealtime())
            }
        }
        if (startHold) { // not started by hand meanwhile
            startHold = false
            playerNow.volume = 1f
            playerNow.playWhenReady = true
        }
    }

    // The original plays the chosen audio track itself, once the player has the file's tracks.
    var audioAppliedFor by remember { mutableStateOf<Triple<Any, Any?, Int>?>(null) }
    fun applyOriginalAudio() {
        val c = choice ?: return
        if (!currentTranscodeMode.isOriginal || exoPlayer.currentTracks.groups.none { it.type == C.TRACK_TYPE_AUDIO }) return
        val key = Triple(exoPlayer, exoPlayer.currentMediaItem, c.audioTrack)
        if (audioAppliedFor == key) return
        audioAppliedFor = key
        val plays = c.audioTrack < 0 || c.originalPlays(context, c.audioTrack)
        if (plays && selectAudioTrack(exoPlayer, c.audioTrack, c.audioTracks.size)) return
        // The device can't decode it, or the player's tracks aren't the server's: the server plays it.
        if (!originalByHand && !switching) { switching = true; chooseTranscode(1, playbackPosition) }
    }
    LaunchedEffect(exoPlayer, choice?.audioTrack) { applyOriginalAudio() }

    /** Chooses audio track [index] (the server's) from the Audio dialog, and keeps it for next time. */
    fun chooseAudio(index: Int) {
        val c = choice ?: return
        AudioMemory.set(context, subtitleVideo, index, audioLabels(c.audioTracks).getOrNull(index))
        if (index == c.shownTrack && c.audioTrack >= 0) return
        when {
            !currentTranscodeMode.isOriginal -> chooseTranscode(selectedTranscodeModeIndex, playbackPosition, track = index)
            c.originalPlays(context, index) -> c.chooseForOriginal(index)
            else -> { originalByHand = false; chooseTranscode(1, playbackPosition, track = index) }
        }
    }

    var restartNow by remember { mutableStateOf<(Long) -> Unit>({}) } // restartStream, declared further down

    /** Plays mode [index] from here at once, with the break that takes. */
    fun switchNow(index: Int) {
        if (transcodeModes[index].isOriginal) playOriginal()
        else { switching = true; chooseTranscode(index, playbackPosition) }
    }

    fun sayChanged(up: Boolean, mode: Int) =
        android.widget.Toast.makeText(context, Bandwidth.note(up, mode, choice?.video),
            android.widget.Toast.LENGTH_SHORT).show()

    /** Goes to mode [index] because of the connection: without a break when it can be done, else at once ([orElseNow]). */
    fun goTo(index: Int, up: Boolean, orElseNow: Boolean = true) {
        scope.launch {
            val offset = if (currentTranscodeMode.isOriginal) 0 else transcodeStartOffset
            val mayCopy = burnIn < 0 && !tooBigToDecode
            if (streams.goOver(context, choice, index, up, mayCopy, offset) { plan, ask ->
                    if (plan == null) path else transcodedUrl(ask, transcodeModes[index], plan) }) return@launch
            if (switching || !orElseNow) return@launch
            switchNow(index)
            sayChanged(up, index)
        }
    }

    /** The stream queued has taken over: what the player's position and the menus go by. */
    fun tookOver(switch: StreamSwitch) {
        if (switch.again) { copyStartMs = switch.askMs; transcodeStartOffset = switch.beginsMs; return }
        val track = choice?.audioTrack ?: -1
        tookOver = switch.url to playerKey
        if (switch.plan != null) choice?.apply(switch.plan) else choice?.clear()
        copyStartMs = switch.askMs
        transcodeStartOffset = if (switch.plan == null) 0 else switch.beginsMs
        selectedTranscodeModeIndex = switch.mode
        sayChanged(switch.up, switch.mode)
        // another audio track was chosen meanwhile
        if (switch.plan != null && switch.plan.track != track) chooseTranscode(switch.mode, switch.beginsMs, track = track)
    }

    // A connection that can't keep up: on from here in a size that fits, unless the mode was picked by hand; and back
    // up once it can.
    WatchBandwidth(exoPlayer, viewModel.adjustBandwidth.videos && !isSmbSource && !modeByHand, smaller = {
        if (currentTranscodeMode.rate <= 0 || switching) null
        else Smaller(path, selectedTranscodeModeIndex, if (burnIn >= 0) maxOf(fullMode, 1) else fullMode, choice?.fileRate ?: 0,
            (fullDuration - playbackPosition).takeIf { fullDuration > 0 }, choice?.sound(context) ?: 0)
    }, onFaster = { mode ->
        if (!switching) goTo(mode, up = true)
    }, streams = streams) { slow ->
        val coming = streams.pending
        if (coming != null) { // it stopped before the new size could take over: that size from here, or this one again
            if (!switching) { if (coming.up) restartNow(playbackPosition) else switchNow(coming.mode) }
            return@WatchBandwidth
        }
        val sound = choice?.sound(context) ?: 0
        val rate = when {
            currentTranscodeMode.isOriginal || copiesVideo -> choice?.fileRate ?: 0
            else -> currentTranscodeMode.takes(sound)
        }
        val speed = slow.speed(rate)
        val size = slow.size(selectedTranscodeModeIndex, rate, sound)
        if (size != null && !switching) {
            Bandwidth.remember(path, size, speed, slow.played, sound)
            if (currentTranscodeMode.rate <= 0) fullMode = selectedTranscodeModeIndex
            goTo(size, up = false, orElseNow = !slow.early) // one that still plays isn't stopped for it
        }
    }

    /** Chooses a server subtitle track: a picture one is burned into a transcode, from here. */
    fun chooseServerSubtitle(index: Int, atMs: Long = playbackPosition) {
        val subs = serverSubs ?: return
        val before = subs.burnIn
        subs.select(index)
        if (subs.burnIn == before) return
        if (subs.burnIn >= 0) choice?.stopCopying()
        if (currentTranscodeMode.isOriginal) {
            if (subs.burnIn < 0) return
            transcodeStartOffset = atMs
            chooseTranscode(1, atMs) // Compatibility (Auto)
        } else {
            transcodeStartOffset = atMs
            if (subs.burnIn >= 0) chooseTranscode(selectedTranscodeModeIndex, atMs)
        }
    }

    fun searchSubtitlesOnline() {
        val subs = serverSubs ?: return
        isSearchingSubtitles = true
        downloadStatus = null
        subtitleResults = emptyList()
        scope.launch {
            try {
                val found = subs.search(deviceSubtitleLanguages())
                subtitleResults = found.results
                val q = found.query
                val what = listOfNotNull(q?.title, q?.year?.takeIf { it > 0 }?.toString(),
                    if ((q?.season ?: 0) > 0 || (q?.episode ?: 0) > 0) "S%02dE%02d".format(q?.season, q?.episode) else null).joinToString(" ")
                subtitleSearchNote = if (found.results.isEmpty()) "Nothing found for $what in ${q?.languages?.joinToString(", ")}."
                    else "${found.results.size} found for $what${if (q?.tmdb == true) " (by the current TMDB match)" else ""}. Best matches first."
            } catch (e: Exception) {
                downloadStatus = e.message ?: "Search failed"
            } finally {
                isSearchingSubtitles = false
            }
        }
    }

    fun downloadSubtitle(hit: SubtitleHit) {
        val subs = serverSubs ?: return
        downloadStatus = if (hit.downloaded) "Loading…" else "Downloading…"
        scope.launch {
            try {
                val before = subs.burnIn
                val index = subs.download(hit)
                // The download selected itself; a burned-in picture track before it ends here.
                if (before >= 0 && !currentTranscodeMode.isOriginal) transcodeStartOffset = playbackPosition
                SubtitleMemory.set(context, subtitleVideo, index, subs.labels.getOrNull(index))
                showDownloadDialog = false
                subtitleResults = emptyList()
                downloadStatus = null
            } catch (e: Exception) {
                downloadStatus = e.message ?: "Download failed"
            }
        }
    }

    // The server's subtitle tracks, and the one chosen for this video last time (or its forced
    // subtitles, as the web player does).
    LaunchedEffect(serverSubs) {
        val subs = serverSubs ?: return@LaunchedEffect
        if (isDisc) return@LaunchedEffect // a disc's tracks come with its title (below)
        subs.load()
        val labels = subs.labels
        val index = SubtitleMemory.get(context, subtitleVideo)?.let { SubtitleMemory.resolve(it, labels) }
            ?: subs.preferred.takeIf { it >= 0 } ?: subs.tracks.indexOfFirst { it.forced && it.text }
        if (index >= 0) chooseServerSubtitle(index, if (playbackPosition > 0) playbackPosition else startAtMs)
    }

    // A disc's subtitles go with its stream: the title's tracks, read as the stream reads the disc
    // from where it started; with none chosen, the forced lines of the audio's language.
    LaunchedEffect(discInfo, discTitle, discAngle, discAudio, transcodeStartOffset) {
        val title = discInfo?.title(discTitle) ?: return@LaunchedEffect
        serverSubs?.useDisc(title, discAngle, transcodeStartOffset, discAudio)
    }
    // A file's DVD track's forced lines, with none chosen: the one in the audio's language.
    LaunchedEffect(choice?.audioTracks, choice?.shownTrack) {
        val c = choice ?: return@LaunchedEffect
        serverSubs?.useForcedLanguage(c.audioTracks.firstOrNull { it.index == c.shownTrack }?.language)
    }

    var duration by remember { mutableLongStateOf(0L) }
    var skipFeedback by remember { mutableStateOf<Pair<Int, Boolean>?>(null) }
    var speedFeedback by remember { mutableStateOf<Float?>(null) }
    var frameFeedback by remember { mutableStateOf<Pair<Boolean, Long>?>(null) }

    // Skip sequence state
    var skipIndex by remember { mutableIntStateOf(0) }
    var lastSkipDirection by remember { mutableStateOf<Int?>(null) }
    var lastSkipTime by remember { mutableLongStateOf(0L) }
    var lastSkipAmount by remember { mutableIntStateOf(0) }
    var skipReversalStep by remember { mutableIntStateOf(0) }
    var basePlaybackPositionBeforeSkip by remember { mutableLongStateOf(0L) }

    val skipIntervals = listOf(5, 15, 30, 60, 120, 300, 600, 1800)
    val speedIntervals = listOf(0.1f, 0.25f, 0.5f, 1f, 2f, 4f, 6f, 8f, 10f, 12f, 16f, 32f, 64f)
    var currentSpeedIndex by remember { mutableIntStateOf(speedIntervals.indexOf(1f)) }

    val focusRequester = remember { FocusRequester() }
    val filename = remember(path) { viewModel.getDisplayName(path) }
    val playerTitle by produceState<String?>(null, path) { value = viewModel.playerTitleFor(path) }

    /** Starts the server's stream again where the player is: the server no longer has the rest of this one. */
    fun resumeLostStream() {
        val at = exoPlayer.currentPosition + transcodeStartOffset
        restartJob?.cancel()
        restartJob = scope.launch {
            transcodeStartOffset = if (choice?.copiesVideo == true) choice.startOf(at) else at
            streams.play(transcodedUrl(at))
            exoPlayer.prepare()
        }
    }

    // The server lost the stream (it restarted): the same one goes on where what has arrived ends.
    KeepLostStreams(streams, !isSmbSource && !isDisc && !currentTranscodeMode.isOriginal && !switching, again = { resumeLostStream() }) {
        val sound = choice?.sound(context) ?: 0
        streams.goOnFromServer(choice, transcodeStartOffset, copiesVideo, selectedTranscodeModeIndex,
            if (copiesVideo) choice?.fileRate ?: 0 else currentTranscodeMode.takes(sound), sound, { transcodedUrl(it) })
    }

    // Sync playback state
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlayingChanged: Boolean) {
                isPlaying = isPlayingChanged
                if (isPlaying) isPaused = false
            }
            // The box can't decode the original (too big, or a codec it lacks): have the server
            // transcode it instead, from the same place.
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                unreadableReason(error)?.let { reason ->
                    // The server can't read the file: no transcode would help either.
                    playbackFailed = true
                    failureReason = reason
                    android.widget.Toast.makeText(context, reason, android.widget.Toast.LENGTH_LONG).show()
                    return
                }
                streams.pending?.let { switchNow(it.mode); return } // it couldn't take over: played by itself
                if (!currentTranscodeMode.isOriginal && !isSmbSource && streamGone(error)) {
                    resumeLostStream()
                    return
                }
                val next = if (currentTranscodeMode.isOriginal) null else choice?.nextAfter(failedSide(error))
                if (next != null) {
                    scope.launch {
                        startPlan(next, selectedTranscodeModeIndex, playbackPosition)
                        android.widget.Toast.makeText(context, choice?.status(currentTranscodeMode), android.widget.Toast.LENGTH_SHORT).show()
                    }
                } else if (AudioFallback.isAudioDecoderFailure(error) && !currentTranscodeMode.isOriginal && !isSmbSource && !stereoAudio) {
                    // The transcode's surround audio didn't decode: again from here, in stereo.
                    AudioFallback.stereo = true
                    transcodeStartOffset = playbackPosition
                    stereoAudio = true
                    android.widget.Toast.makeText(context, "This device can't play the surround audio. Switching to stereo.",
                        android.widget.Toast.LENGTH_SHORT).show()
                } else if (currentTranscodeMode.isOriginal && !isSmbSource) {
                    // Whatever failed (decoder, container, audio output), the server may manage it.
                    chooseTranscode(1, playbackPosition, failedSide(error))
                    android.widget.Toast.makeText(context, "This device can't play the original. Switching to Compatibility.",
                        android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    playbackFailed = true
                    android.widget.Toast.makeText(context, "Playback failed: ${error.errorCodeName}",
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) streams.switched()?.let { tookOver(it) }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_IDLE) { playbackFailed = false; failureReason = null }
                if (state == Player.STATE_READY) {
                    val currentDuration = exoPlayer.duration
                    if (fullDuration > 0) duration = fullDuration
                    else if (!currentTranscodeMode.isOriginal) {
                        val calculated = currentDuration + transcodeStartOffset
                        if (calculated > fullDuration) fullDuration = calculated
                        duration = fullDuration
                    } else { fullDuration = currentDuration; duration = currentDuration }
                } else if (state == Player.STATE_ENDED) {
                    if (!isSmbSource && !ended) {
                        ended = true
                        viewModel.reportPlayback(path, playbackPosition, paused = true, ended = true, discTitle = discInfo.progressTitle(discTitle))
                    }
                    viewModel.playNextAfterEnd(path, replay = { skipper.seek(0); skipper.play(true) }, close = { onBack(path) })
                }
                isBuffering = state == Player.STATE_BUFFERING || state == Player.STATE_IDLE
                val videoSize = exoPlayer.videoSize
                if (videoSize.width > 0 && videoSize.height > 0) videoAspectRatio = videoSize.width.toFloat() / videoSize.height.toFloat()
            }
            override fun onRenderedFirstFrame() {
                if (firstFrameHdr == null) firstFrameHdr = DisplayMatch.isHdr(exoPlayer.currentTracks)
            }
            override fun onTracksChanged(tracks: Tracks) {
                applyOriginalAudio()
                // A track with no decoder gives no error, only silence or no picture.
                val missing = unplayableSide(tracks)
                if (missing != null && !switching && !isSmbSource && !originalByHand) {
                    if (currentTranscodeMode.isOriginal) { switching = true; chooseTranscode(1, playbackPosition, missing) }
                    else choice?.nextAfter(missing)?.let { next ->
                        switching = true
                        scope.launch { startPlan(next, selectedTranscodeModeIndex, playbackPosition) }
                    }
                }
                if (serverSubs != null) return // the server's subtitles, not the stream's
                val formats = mutableListOf<androidx.media3.common.Format>()
                for (group in tracks.groups) {
                    if (group.type == C.TRACK_TYPE_TEXT) {
                        for (i in 0 until group.length) formats.add(group.getTrackFormat(i))
                    }
                }
                val subtitleTracks = subtitleLabels(formats)
                availableSubtitles = subtitleTracks
                if (subtitleTracks.isNotEmpty() && subtitlesRestoredFor !== exoPlayer && !isDisc) {
                    subtitlesRestoredFor = exoPlayer
                    val choice = SubtitleMemory.get(context, subtitleVideo)
                    val index = choice?.let { SubtitleMemory.resolve(it, subtitleTracks) } ?: -1
                    if (index >= 0) selectSubtitleTrack(index) else selectedSubtitleIndex = -1
                }
                if (subtitleTracks.isEmpty()) selectedSubtitleIndex = -1
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            // Where the user stopped, so it resumes from there (the end was already reported).
            // (playbackPosition, kept current twice a second, is already absolute for transcodes.)
            if (!isSmbSource && !ended && exoPlayer.playbackState != Player.STATE_IDLE) {
                viewModel.reportPlayback(path, playbackPosition, paused = true, discTitle = discInfo.progressTitle(discTitle))
            }
            exoPlayer.release()
        }
    }

    LaunchedEffect(exoPlayer, transcodeStartOffset) {
        while (true) {
            playbackPosition = skipper.hold?.target ?: if (!currentTranscodeMode.isOriginal) exoPlayer.currentPosition + transcodeStartOffset
                               else exoPlayer.currentPosition
            delay(500)
        }
    }

    // Where the player is, for the server's admin Streams page: every few seconds, and on
    // play/pause (isPlaying restarts the effect).
    val isPlayingNow = isPlaying
    LaunchedEffect(exoPlayer, path, isPlayingNow) {
        if (isSmbSource) return@LaunchedEffect
        while (!ended) { // a report after the end would undo "watched"
            viewModel.reportPlayback(path, playbackPosition, !exoPlayer.isPlaying, discTitle = discInfo.progressTitle(discTitle))
            delay(5000)
        }
    }

    LaunchedEffect(showControls, lastInteractionTime, isZoomMode) {
        if (showControls && !isZoomMode) {
            val wait = 3000L - (System.currentTimeMillis() - lastInteractionTime)
            if (wait > 0) delay(wait)
            if (!isTrickplayVisible) {
                showControls = false
                lastControlsHideTime = System.currentTimeMillis()
                isSeekingSlider = false
            }
        }
    }

    LaunchedEffect(skipFeedback) { if (skipFeedback != null) { delay(2000); skipFeedback = null } }
    LaunchedEffect(speedFeedback) { if (speedFeedback != null) { delay(2000); speedFeedback = null } }
    LaunchedEffect(frameFeedback) { if (frameFeedback != null) { delay(500); frameFeedback = null } }

    val updateInteraction = {
        lastInteractionTime = System.currentTimeMillis()
        if (!showControls && !isZoomMode) showControls = true
    }

    fun showTrickplayAtCurrentPosition() {
        val frames = trickplayInfo?.frames ?: return
        selectedTrickplayIndex = frames.indexOfFirst {
            it.time * 1000 >= playbackPosition
        }.coerceAtLeast(0)
        trickplayScrollRequest = selectedTrickplayIndex
        isTrickplayVisible = true
        isSeekingSlider = false
        updateInteraction()
    }

    fun calculatePanLimits(screenWidth: Float, screenHeight: Float): Pair<Float, Float> {
        val videoRatio = 16f / 9f
        val screenRatio = screenWidth / screenHeight
        val fittedWidth = if (videoRatio > screenRatio) screenWidth else screenHeight * videoRatio
        val fittedHeight = if (videoRatio > screenRatio) screenWidth / videoRatio else screenHeight
        val scaledWidth = fittedWidth * zoomLevel
        val scaledHeight = fittedHeight * zoomLevel
        val maxPX = (scaledWidth - screenWidth).coerceAtLeast(0f) / 2f
        val maxPY = (scaledHeight - screenHeight).coerceAtLeast(0f) / 2f
        return maxPX to maxPY
    }

    /** Restarts a server stream at [targetMs]; a copied video begins at the keyframe before it. */
    fun restartStream(targetMs: Long) {
        fun play(askMs: Long, beginsMs: Long) {
            transcodeStartOffset = beginsMs
            streams.play(transcodedUrl(askMs))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        }
        restartJob?.cancel()
        val from = playbackPosition
        if (choice?.copiesVideo == true) restartJob = scope.launch {
            val (ask, begins) = choice?.jump(from, targetMs) ?: (targetMs to targetMs)
            play(ask, begins)
        }
        else play(targetMs, targetMs)
    }

    androidx.compose.runtime.SideEffect { restartNow = ::restartStream }

    /** Seeks in the original; about to give way to a smaller stream, it's that one from there. */
    fun seekOriginal(targetMs: Long) {
        val coming = streams.pending
        if (coming == null || coming.up) { streams.seekTo(targetMs); return }
        if (switching) return
        switching = true
        chooseTranscode(coming.mode, targetMs)
        sayChanged(false, coming.mode)
    }

    skipper.streams = streams
    skipper.offset = { if (!isSmbSource && !currentTranscodeMode.isOriginal) transcodeStartOffset else 0 }
    skipper.length = { fullDuration }
    skipper.moved = { playbackPosition = it }
    skipper.busy = { switching }
    skipper.failed = { playbackFailed }
    skipper.restart = { at, target ->
        if (!isSmbSource && !currentTranscodeMode.isOriginal) {
            restartJob?.cancel()
            val (ask, begins) = choice?.takeIf { it.copiesVideo }?.jump(at, target) ?: (target to target)
            transcodeStartOffset = begins
            streams.play(transcodedUrl(ask))
            exoPlayer.prepare()
        } else seekOriginal(target)
    }

    fun performSkip(amount: Int, showControlsAfter: Boolean, useAbsoluteAmount: Boolean = false) {
        if (amount == 0 && !useAbsoluteAmount) { skipFeedback = null; return }
        val currentDuration = if (streams.pending != null) C.TIME_UNSET else exoPlayer.duration // not the end it was given
        val end = if (fullDuration > 0) fullDuration else if (currentDuration != C.TIME_UNSET) currentDuration + skipper.offset() else Long.MAX_VALUE
        val from = if (useAbsoluteAmount) basePlaybackPositionBeforeSkip else skipper.position()
        skipper.seek((from + amount * 1000L).coerceIn(0L, end), from)
        skipFeedback = amount to (amount > 0)
        if (showControlsAfter) updateInteraction()
    }

    // Unpausing: with Settings' "Rewind 5 seconds when resuming", go back up to 5 seconds first,
    // shown like a skip back.
    fun resume() {
        if (startHold) { // started by hand during the start delays: from where it is
            startHold = false
            exoPlayer.volume = 1f // muted while the display switched
            exoPlayer.play(); isPaused = false
            return
        }
        if (viewModel.rewindOnResume && !exoPlayer.playWhenReady) { // paused, not just buffering
            val at = if (!isSmbSource && !currentTranscodeMode.isOriginal) exoPlayer.currentPosition + transcodeStartOffset else exoPlayer.currentPosition
            val back = minOf(RESUME_REWIND_S, at / 1000).toInt()
            if (back > 0) performSkip(-back, false)
        }
        if (!skipper.play(true)) exoPlayer.play()
        isPaused = false
    }

    /** Play or pause; while a skip is on its way, for when it's there. */
    fun togglePlay() {
        val h = skipper.hold
        if (h != null) { skipper.play(!h.plays); isPaused = h.plays }
        else if (isPlaying) { exoPlayer.pause(); isPaused = true } else resume()
    }

    fun seekToTrickplayTarget(target: Long) {
        skipper.seek(target)
        updateInteraction()
    }

    // Skip Intro / Skip Credits (SkipSegments.kt): the intro to its end, the credits to the next video (to
    // their end when a scene follows them).
    fun seekAbsolute(target: Long) = skipper.seek(target)
    val doSkip: (SkipPrompt, com.vargon.weirdstreamer.api.models.MediaSegments) -> Unit = { prompt, segments ->
        // the intro, or credits with a scene after them (a film's mid-credits scene): on to their end
        if (!prompt.credits || prompt.segment.sceneAfter) seekAbsolute((prompt.segment.end * 1000).toLong())
        else {
            ended = true // reported as finished just below; no report after it
            if (!viewModel.playAfterCredits(path, playbackPosition, segments.next)) onBack(path)
        }
    }
    val skip = if (isSmbSource || isDisc) null else rememberSkipPrompt(viewModel, path, playbackPosition, showControls, doSkip)

    val handleBackAction = {
        val now = System.currentTimeMillis()
        if (isTrickplayVisible) {
            isTrickplayVisible = false
            selectedTrickplayIndex = -1
            trickplayScrollRequest = -1
            updateInteraction()
        }
        else if (showControls) { showControls = false; lastControlsHideTime = now; isSeekingSlider = false }
        else if (now - lastControlsHideTime > 1000) onBack(path)
    }

    BackHandler {
        if (showZoomToolbar && !isZoomMode) showZoomToolbar = false
        else if (isZoomMode) {
            if (zoomLevel > 1f) {
                val old = zoomLevel
                zoomLevel = if (zoomLevel <= 2f) 1f else zoomLevel / 2f
                panX *= (zoomLevel / old); panY *= (zoomLevel / old)
            } else { isZoomMode = false; showZoomToolbar = false; panX = 0f; panY = 0f }
        } else handleBackAction()
    }


    val videoShape = { exoPlayer.videoSize.let { if (it.height > 0) it.width * it.pixelWidthHeightRatio / it.height else 0f } }
    // The whole screen's size, which a turned picture fits
    var screen by remember { mutableStateOf(androidx.compose.ui.geometry.Size.Zero) }
    // The picture's transform (rotation, the aspect's stretch, fill, zoom and pan), for the video
    // and the ASS subtitles placed on it.
    val videoTransform: androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit = {
        rotationZ = rotation
        // A turned picture is sized to fit the screen again
        val rotationScale = rotationFit(screen, currentAspectRatio ?: videoShape().takeIf { it > 0f } ?: videoAspectRatio, rotation)
        val stretchX = if (currentAspectRatio != null && currentAspectRatio!! > videoAspectRatio) currentAspectRatio!! / videoAspectRatio else 1f
        val stretchY = if (currentAspectRatio != null && currentAspectRatio!! <= videoAspectRatio) videoAspectRatio / currentAspectRatio!! else 1f
        val commonScale = (1f + (videoPaddingPx * 0.005f)) * zoomLevel * rotationScale
        scaleX = commonScale * stretchX; scaleY = commonScale * stretchY
        translationX = panX; translationY = panY
    }
    val subtitlePosition = { if (!currentTranscodeMode.isOriginal) exoPlayer.currentPosition + transcodeStartOffset else exoPlayer.currentPosition }

    Box(
        modifier = Modifier.fillMaxSize().onSizeChanged { screen = androidx.compose.ui.geometry.Size(it.width.toFloat(), it.height.toFloat()) }.background(Color.Black)
            .then(if (isZoomMode) Modifier.border(2.dp, Color.White) else Modifier)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) {
                    when (event.key) {
                        Key.MediaPlayPause -> {
                            updateInteraction()
                            togglePlay()
                            true
                        }
                        Key.MediaPlay -> { updateInteraction(); if (skipper.play(true)) isPaused = false else if (!isPlaying) resume(); true }
                        Key.MediaPause -> { updateInteraction(); if (skipper.play(false)) isPaused = true else if (isPlaying) { exoPlayer.pause(); isPaused = true }; true }
                        Key.MediaFastForward -> { performSkip(30, true); true }
                        Key.MediaRewind -> { performSkip(-30, true); true }
                        Key.MediaNext -> {
                            val videos = viewModel.getVideosInCurrentFolder()
                            val idx = videos.indexOf(path)
                            if (idx != -1 && idx < videos.size - 1) viewModel.playVideo(videos[idx + 1])
                            true
                        }
                        Key.MediaPrevious -> {
                            val videos = viewModel.getVideosInCurrentFolder()
                            val idx = videos.indexOf(path)
                            if (idx > 0) viewModel.playVideo(videos[idx - 1])
                            true
                        }
                        Key.DirectionUp -> {
                            if (showZoomToolbar && !isZoomMode) { showZoomToolbar = false; showControls = true; updateInteraction(); true }
                            else if (isZoomMode && zoomLevel > 1f) {
                                val (_, maxPY) = calculatePanLimits(1920f, 1080f)
                                panY = (panY + 100f).coerceIn(-maxPY, maxPY); updateInteraction(); true
                            }                             else if (isTrickplayVisible) { isTrickplayVisible = false; selectedTrickplayIndex = -1; updateInteraction(); true }
                            else if (isSeekingSlider) {
                                if (trickplayInfo != null) showTrickplayAtCurrentPosition()
                                else updateInteraction()
                                true
                            } else if (showControls && !isSeekingSlider) { isSeekingSlider = true; updateInteraction(); true }
                            else if (trickplayInfo != null) {
                                showTrickplayAtCurrentPosition()
                                true
                            } else { updateInteraction(); false }
                        }
                        Key.DirectionDown -> {
                            if (isZoomMode && zoomLevel > 1f) {
                                val (_, maxPY) = calculatePanLimits(1920f, 1080f)
                                panY = (panY - 100f).coerceIn(-maxPY, maxPY); updateInteraction(); true
                            } else if (isZoomMode) { showZoomToolbar = !showZoomToolbar; true }
                            else if (showZoomToolbar) { showZoomToolbar = false; true }
                            else if (isTrickplayVisible) { isTrickplayVisible = false; selectedTrickplayIndex = -1; isSeekingSlider = true; updateInteraction(); true }
                            else if (isSeekingSlider) { isSeekingSlider = false; updateInteraction(); true }
                            else if (showControls) { showControls = false; lastControlsHideTime = System.currentTimeMillis(); true }
                            else if (!showControls && !showZoomToolbar && !isZoomMode) {
                                // The first time after a pause, with people in the scene listed: on them
                                if (isPaused && !openedInPause && scenes?.at(playbackPosition)?.isNotEmpty() == true) toolbarFocus = SCENE_BUTTON
                                openedInPause = isPaused
                                showZoomToolbar = true; isSeekingSlider = false; true
                            }
                            else false
                        }
                        Key.DirectionCenter, Key.Enter -> {
                            val now = System.currentTimeMillis()
                            if (now - lastConfirmEventTime < 300L) {
                                true
                            } else {
                                lastConfirmEventTime = now
                            if (skip != null && !showControls && !showZoomToolbar && !isTrickplayVisible && !isZoomMode) {
                                doSkip(skip.first, skip.second) // the Skip button shows as focused
                                true
                            } else if (isTrickplayVisible) {
                                val frames = trickplayInfo?.frames
                                if (frames != null && selectedTrickplayIndex >= 0 && selectedTrickplayIndex < frames.size) {
                                    val target = frames[selectedTrickplayIndex].time.toLong() * 1000
                                    seekToTrickplayTarget(target)
                                }
                                true
                            } else if (showZoomToolbar && !isZoomMode) {
                                pressToolbarButton(toolbarFocusedButton)
                                true
                            } else if (isZoomMode) {
                                if (zoomLevel < 64f) {
                                    val old = zoomLevel; zoomLevel = if (zoomLevel == 1f) 2f else zoomLevel * 2f
                                    panX *= (zoomLevel / old); panY *= (zoomLevel / old)
                                }
                                true
                            } else if (isTrickplayVisible) {
                                if (selectedTrickplayIndex != -1) {
                                    val target = trickplayInfo!!.frames[selectedTrickplayIndex].time.toLong() * 1000
                                    seekToTrickplayTarget(target)
                                }
                                true
                            } else {
                                if (showControls) updateInteraction()
                                togglePlay()
                                true
                            }
                            }
                        }
                        Key.DirectionLeft -> {
                            if (showZoomToolbar && !isZoomMode) { toolbarFocus = toolbarStep(toolbarIds, toolbarFocusedButton, -1); true }
                            else if (isZoomMode && zoomLevel > 1f) {
                                val (maxPX, _) = calculatePanLimits(1920f, 1080f)
                                panX = (panX + 100f).coerceIn(-maxPX, maxPX); updateInteraction(); true
                            } else if (isTrickplayVisible) {
                                if (selectedTrickplayIndex > 0) {
                                    selectedTrickplayIndex--
                                    trickplayScrollRequest = selectedTrickplayIndex
                                }
                                true
                            }
                            else if (!isPlaying && isPaused && skipper.hold == null) { skipper.seek((skipper.position() - 40L).coerceAtLeast(0L)); frameFeedback = false to System.currentTimeMillis(); updateInteraction(); true }
                            else if (showControls) { updateInteraction(); performSkip(-30, true); true }
                            else {
                                val now = System.currentTimeMillis(); val dir = -1
                                val within = (now - lastSkipTime) <= 1000 && lastSkipDirection == dir && skipReversalStep == 0
                                val opp = (now - lastSkipTime) <= SKIP_REVERSAL_WINDOW_MS && lastSkipDirection == 1 && skipReversalStep == 0
                                if (!within && !opp) basePlaybackPositionBeforeSkip = skipper.position()
                                var amount: Int
                                if (opp) {
                                    skipReversalStep++
                                    amount = when (skipReversalStep) { 1, 2 -> 0; else -> { skipReversalStep = 0; skipIndex = 0; -skipIntervals[skipIndex] } }
                                } else { skipReversalStep = 0; skipIndex = if (within) (skipIndex + 1).coerceAtMost(skipIntervals.lastIndex) else 0; amount = -skipIntervals[skipIndex] }
                                if (showControls) isSeekingSlider = true
                                performSkip(amount, showControls, useAbsoluteAmount = true)
                                lastSkipAmount = amount; lastSkipDirection = dir; lastSkipTime = now; true
                            }
                        }
                        Key.DirectionRight -> {
                            if (showZoomToolbar && !isZoomMode) { toolbarFocus = toolbarStep(toolbarIds, toolbarFocusedButton, 1); true }
                            else if (isZoomMode && zoomLevel > 1f) {
                                val (maxPX, _) = calculatePanLimits(1920f, 1080f)
                                panX = (panX - 100f).coerceIn(-maxPX, maxPX); updateInteraction(); true
                            } else if (isTrickplayVisible) {
                                if (selectedTrickplayIndex < trickplayInfo!!.frames.size - 1) {
                                    selectedTrickplayIndex++
                                    trickplayScrollRequest = selectedTrickplayIndex
                                }
                                true
                            }
                            else if (!isPlaying && isPaused && skipper.hold == null) { skipper.seek(skipper.position() + 40L); frameFeedback = true to System.currentTimeMillis(); updateInteraction(); true }
                            else if (showControls) { updateInteraction(); performSkip(30, true); true }
                            else {
                                val now = System.currentTimeMillis(); val dir = 1
                                val within = (now - lastSkipTime) <= 1000 && lastSkipDirection == dir && skipReversalStep == 0
                                val opp = (now - lastSkipTime) <= SKIP_REVERSAL_WINDOW_MS && lastSkipDirection == -1 && skipReversalStep == 0
                                if (!within && !opp) basePlaybackPositionBeforeSkip = skipper.position()
                                var amount: Int
                                if (opp) {
                                    skipReversalStep++
                                    amount = when (skipReversalStep) { 1, 2 -> 0; else -> { skipReversalStep = 0; skipIndex = 0; skipIntervals[skipIndex] } }
                                } else { skipReversalStep = 0; skipIndex = if (within) (skipIndex + 1).coerceAtMost(skipIntervals.lastIndex) else 0; amount = skipIntervals[skipIndex] }
                                if (showControls) isSeekingSlider = true
                                performSkip(amount, showControls, useAbsoluteAmount = true)
                                lastSkipAmount = amount; lastSkipDirection = dir; lastSkipTime = now; true
                            }
                        }
                        Key.Backspace -> {
                            if (showZoomToolbar && !isZoomMode) { showZoomToolbar = false; true }
                            else if (isZoomMode) {
                                if (zoomLevel > 1f) {
                                    val old = zoomLevel; zoomLevel = if (zoomLevel <= 2f) 1f else zoomLevel / 2f
                                    panX *= (zoomLevel / old); panY *= (zoomLevel / old)
                                } else { isZoomMode = false; showZoomToolbar = false; panX = 0f; panY = 0f }
                                true
                            } else { handleBackAction(); true }
                        }
                        else -> false
                    }
                }
                false
            }.focusRequester(focusRequester).focusable()
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Box(modifier = Modifier.then(if (currentAspectRatio != null) Modifier.aspectRatio(currentAspectRatio!!) else Modifier.fillMaxSize()), contentAlignment = Alignment.Center) {
                PlayerVideoView(exoPlayer, rotated = rotation % 360f != 0f, frameRate = choice?.frameRate ?: 0.0,
                    matchDisplay = viewModel.matchDisplay, modifier = Modifier.fillMaxSize().graphicsLayer(videoTransform),
                    keepPicture = skipper.hold != null)
                // ASS subtitles are placed on the picture: drawn here, moved with it (zoom, fill, rotation).
                serverSubs?.takeIf { it.styled }?.let { subs ->
                    AssSubtitle(subs, position = subtitlePosition, videoAspect = videoShape,
                        modifier = Modifier.fillMaxSize().graphicsLayer(videoTransform))
                }
            }
        }

        if (playbackFailed) PlaybackFailedMessage(Modifier.align(Alignment.Center), failureReason)
        else if (skipper.hold != null) skipper.hold?.let { SkipHoldOverlay(it, trickplayInfo, 320.dp, 40.sp, WeirdStreamerTheme.spec.spinnerColor.takeOrElse { MaterialTheme.colorScheme.primary }) }
        else if (isBuffering) CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = WeirdStreamerTheme.spec.spinnerColor.takeOrElse { MaterialTheme.colorScheme.primary })

        FilenameOverlay(show = showControls, filename = filename, title = playerTitle, modifier = Modifier.align(Alignment.TopStart))
        skip?.let { (prompt, _) ->
            TvSkipButton(prompt, Modifier.align(Alignment.BottomEnd)
                .padding(end = 56.dp, bottom = if (showControls || showZoomToolbar) 210.dp else 64.dp))
        }
        if (scenes != null) {
            val here = scenes.at(playbackPosition)
            if (isPaused && !isPlaying && skipper.hold == null && !isZoomMode && !isTrickplayVisible && here.isNotEmpty())
                TvScenePanel(viewModel, here, Modifier.align(Alignment.TopEnd).padding(top = 40.dp, end = 48.dp))
            if (showSceneDialog) TvSceneDialog(viewModel, here, onDismiss = { showSceneDialog = false }) {
                showSceneDialog = false
                scenePerson = it
            }
            scenePerson?.let { person ->
                TvPersonDialog(viewModel, person.credit(), playerScenes(viewModel, path, scenes, person, trickplayInfo?.frames.orEmpty(), onBack) {
                    showZoomToolbar = false
                    seekToTrickplayTarget(it * 1000L)
                    if (!skipper.play(true)) exoPlayer.play()
                    isPaused = false
                }, onDismiss = { scenePerson = null })
            }
        }
        SkipFeedbackOverlay(feedback = skipFeedback.takeIf { skipper.hold == null })
        SpeedFeedbackOverlay(speed = speedFeedback)
        SubtitleOverlay(serverSubs, position = subtitlePosition, fontSize = 26.sp,
            bottomPadding = if (showControls || showZoomToolbar) 190.dp else 48.dp, videoAspect = videoShape, drawsStyled = false)

        FrameFeedbackOverlay(feedback = frameFeedback)

        TrickplayOverlay(
            visible = isTrickplayVisible,
            trickplayInfo = trickplayInfo,
            playbackPosition = playbackPosition,
            selectedTrickplayIndex = selectedTrickplayIndex,
            scrollRequestIndex = trickplayScrollRequest,
            updateInteraction = updateInteraction,
            modifier = Modifier.align(Alignment.BottomCenter)
        )

        PlayerControls(
            show = showControls,
            isPlaying = isPlaying,
            playbackPosition = playbackPosition,
            duration = duration,
            isSeekingSlider = isSeekingSlider,
            isTrickplayVisible = isTrickplayVisible,
            modifier = Modifier.align(Alignment.BottomCenter)
        )

        PlayerZoomToolbar(
            visible = showZoomToolbar,
            isZoomMode = isZoomMode,
            toolbarFocusedButton = toolbarFocusedButton,
            currentTranscodeModeName = currentTranscodeMode.name,
            currentAspectRatioName = aspectRatios[currentAspectRatioIndex],
            isSmbSource = isSmbSource,
            isDisc = isDisc,
            hasAudioChoice = hasAudioChoice,
            hasScenes = scenes != null,
            onButtonFocused = { toolbarFocus = it },
            onButtonClicked = { pressToolbarButton(it) },
            modifier = Modifier.align(Alignment.BottomCenter)
        )

        SpeedDialog(show = showSpeedDialog, currentSpeedIndex = currentSpeedIndex, speedIntervals = speedIntervals, onDismiss = { showSpeedDialog = false }, onSpeedSelected = { idx, speed -> exoPlayer.playbackParameters = PlaybackParameters(speed); speedFeedback = speed; currentSpeedIndex = idx; showSpeedDialog = false })
        TranscodeDialog(show = showTranscodeDialog, selectedModeIndex = selectedTranscodeModeIndex, transcodeModes = transcodeModes, status = choice?.status(currentTranscodeMode), onDismiss = { showTranscodeDialog = false }, onModeSelected = { idx -> modeByHand = true; if (selectedTranscodeModeIndex != idx && !((isDisc || tooBigToDecode) && transcodeModes[idx].isOriginal)) { if (transcodeModes[idx].isOriginal) { originalByHand = true; playOriginal() } else chooseTranscode(idx, playbackPosition) }; showTranscodeDialog = false })
        choice?.let { c ->
            AudioDialog(show = showAudioDialog, labels = audioLabels(c.audioTracks),
                selected = c.audioTracks.indexOfFirst { it.index == c.shownTrack },
                note = c.status(currentTranscodeMode),
                onDismiss = { showAudioDialog = false },
                onSelected = { i -> showAudioDialog = false; c.audioTracks.getOrNull(i)?.let { chooseAudio(it.index) } })
        }
        DiscDialog(
            show = showDiscDialog,
            info = discInfo,
            titleNumber = discTitle,
            angle = discAngle,
            audio = discAudio,
            subtitle = discSubtitle,
            positionMs = playbackPosition,
            onTitle = { n ->
                showDiscDialog = false
                if (n != (discInfo?.title(discTitle)?.number ?: n)) {
                    transcodeStartOffset = 0
                    discInfo?.title(n)?.let { fullDuration = (it.duration * 1000).toLong(); duration = fullDuration }
                    discAngle = 1; discAudio = 0; discSubtitle = -1
                    serverSubs?.select(-1)
                    discTitle = n
                }
            },
            onChapter = { ms -> showDiscDialog = false; seekToTrickplayTarget(ms) },
            onAngle = { a -> showDiscDialog = false; if (a != discAngle) { transcodeStartOffset = playbackPosition; discAngle = a } },
            onAudio = { a -> showDiscDialog = false; if (a != discAudio) { transcodeStartOffset = playbackPosition; discAudio = a } },
            // Drawn over the stream: no restart
            onSubtitle = { s -> showDiscDialog = false; if (s != discSubtitle) { discSubtitle = s; serverSubs?.select(s) } },
            onDismiss = { showDiscDialog = false }
        )
        val subtitleLabels = serverSubs?.labels ?: availableSubtitles
        SubtitleDialog(show = showSubtitleDialog, availableSubtitles = subtitleLabels,
            selectedSubtitleIndex = serverSubs?.selected ?: selectedSubtitleIndex, onDismiss = { showSubtitleDialog = false }, onSubtitleSelected = {
            when {
                isDisc -> { discSubtitle = it; serverSubs?.select(it) } // as in the disc dialog
                serverSubs != null -> chooseServerSubtitle(it)
                else -> selectSubtitleTrack(it)
            }
            if (!isDisc) SubtitleMemory.set(context, subtitleVideo, it, subtitleLabels.getOrNull(it))
        }, onDownloadRequested = if (serverSubs == null || isDisc) null else ({ showSubtitleDialog = false; showDownloadDialog = true; searchSubtitlesOnline() }),
            timing = serverSubs?.takeIf { it.selectedTrack?.text == true }?.let { subtitleOffsetText(it.offsetMs) },
            onTiming = { showSubtitleDialog = false; showTimingDialog = true },
            canDelete = { serverSubs?.canDelete(it) == true && !isDisc },
            onDelete = { index -> serverSubs?.let { subs -> scope.launch { subs.deleteFor(context, subtitleVideo, index) } } })
        SubtitleTimingDialog(show = showTimingDialog && serverSubs != null, offsetMs = serverSubs?.offsetMs ?: 0,
            onShift = { serverSubs?.shift(it) }, onDismiss = { showTimingDialog = false })
        OnlineSubtitlesDialog(show = showDownloadDialog, isSearching = isSearchingSubtitles, status = downloadStatus,
            note = subtitleSearchNote, results = subtitleResults,
            onDismiss = { showDownloadDialog = false; subtitleResults = emptyList(); downloadStatus = null; subtitleSearchNote = null },
            onChosen = { downloadSubtitle(it) })
    }
}
