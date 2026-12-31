package com.vargon.weirdstreamer.ui.components

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaCodecList
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.audio.AudioCapabilities
import com.vargon.weirdstreamer.api.ApiService
import com.vargon.weirdstreamer.api.models.AudioTrackInfo
import com.vargon.weirdstreamer.api.models.CodecsInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** What a stream does with the audio, best first: each is what's left when the last one failed. */
enum class AudioStep(val query: String, val label: String) {
    KEEP("&audiocodec=copy", "original"),
    AC3("&audiocodec=ac3", "AC-3 5.1"),
    EAC3("&audiocodec=eac3", "E-AC-3 5.1"),
    AAC_SURROUND("&audiocodec=aac", "AAC 5.1"),
    STEREO("&audiocodec=aac&channels=2", "stereo"),
}

/** Which side of a video failed to play; an error that doesn't say (a parse error) is neither. */
enum class FailedSide { VIDEO, AUDIO, UNKNOWN }

@OptIn(UnstableApi::class)
fun failedSide(error: PlaybackException): FailedSide {
    if (error.errorCode in PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED..
        PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED) return FailedSide.AUDIO
    val mime = (error as? ExoPlaybackException)?.rendererFormat?.sampleMimeType
    return when {
        MimeTypes.isAudio(mime) -> FailedSide.AUDIO
        MimeTypes.isVideo(mime) -> FailedSide.VIDEO
        else -> FailedSide.UNKNOWN
    }
}

/**
 * The server's reason when it can't read the video at all (gone, or a share refusing it), from its
 * answer marked `X-Stream-Error: unreadable`; null for any other error. No other stream would help.
 */
@OptIn(UnstableApi::class)
fun unreadableReason(error: PlaybackException): String? {
    var cause: Throwable? = error.cause
    while (cause != null && cause !is HttpDataSource.InvalidResponseCodeException) cause = cause.cause
    val http = cause as? HttpDataSource.InvalidResponseCodeException ?: return null
    val marked = http.headerFields.any { (name, values) ->
        name.equals("X-Stream-Error", ignoreCase = true) && "unreadable" in values
    }
    if (!marked) return null
    return runCatching { org.json.JSONObject(String(http.responseBody)).optString("message") }
        .getOrNull()?.takeIf { it.isNotBlank() } ?: "The server can't read this file."
}

/** Whether [error] is a server stream lost partway (ResumingDataSource couldn't pick it up again: the server no longer
 *  has it, or restarted). The same stream started where the player is goes on. */
fun streamGone(error: PlaybackException): Boolean =
    generateSequence<Throwable>(error.cause) { it.cause }.any { it is StreamLostException }

/** What the device can do with audio right now: asked at each playback, as outputs come and go. */
@OptIn(UnstableApi::class)
class AudioOutput private constructor(
    private val plays: (String, Int) -> Boolean,
    val ac3: Boolean,
    val eac3: Boolean,
    val aacSurround: Boolean,
) {
    fun plays(track: AudioTrackInfo): Boolean = AUDIO_MIME[track.codec]?.let { plays(it, track.channels) } == true

    companion object {
        // What a stream can carry untouched. TrueHD is only experimental in MP4; others get converted.
        private val AUDIO_MIME = mapOf(
            "aac" to MimeTypes.AUDIO_AAC, "ac3" to MimeTypes.AUDIO_AC3, "eac3" to MimeTypes.AUDIO_E_AC3,
            "mp3" to MimeTypes.AUDIO_MPEG, "opus" to MimeTypes.AUDIO_OPUS, "flac" to MimeTypes.AUDIO_FLAC,
            "dts" to MimeTypes.AUDIO_DTS,
        )

        fun current(context: Context): AudioOutput {
            val attributes = androidx.media3.common.AudioAttributes.DEFAULT
            val capabilities = AudioCapabilities.getCapabilities(context, attributes, null)
            // Sent as it is to whatever is on HDMI: a receiver, a soundbar, the TV.
            fun passedThrough(mime: String, channels: Int) = capabilities.isPassthroughPlaybackSupported(
                Format.Builder().setSampleMimeType(mime).setChannelCount(channels).setSampleRate(48000).build(), attributes)
            val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder }.flatMap { it.supportedTypes.asList() }.map { it.lowercase(Locale.US) }.toSet()
            val manager = context.getSystemService(AudioManager::class.java)
            val multichannel = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
                device.type in listOf(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC) &&
                    (device.channelCounts.maxOrNull() ?: 0) >= 6
            }
            return AudioOutput(
                plays = { mime, channels -> passedThrough(mime, channels) || mime.lowercase(Locale.US) in decoders },
                ac3 = passedThrough(MimeTypes.AUDIO_AC3, 6),
                eac3 = passedThrough(MimeTypes.AUDIO_E_AC3, 6),
                aacSurround = multichannel && MimeTypes.AUDIO_AAC in decoders,
            )
        }
    }
}

/**
 * The audio for a stream in the order to try it: the track as it is if the device plays it, the
 * best 5.1 its output takes, then stereo. A small stream ([mode]) keeps only audio that stays small. The smallest convert
 * surround too, decoded by what decodes the original (AAC stays AAC): anything else plays it louder or quieter, and the
 * sound would stop for the output to change. They keep a Dolby track, though: even as Dolby of a lower rate, a TV or
 * receiver may play it at another level (it's no longer Atmos). Only the last size converts it (smallDolby).
 */
fun audioLadder(track: AudioTrackInfo?, output: AudioOutput, mode: TranscodeMode): List<AudioStep> = buildList {
    val surround = track != null && track.channels > 2
    val small = mode.bitrate != null || mode.resolution != null
    val smallest = mode.smallAudio && (mode.smallDolby || track == null || track.codec !in DOLBY || !output.plays(track))
    if (track != null && output.plays(track) && !(small && track.codec in setOf("flac", "dts")) && !(smallest && surround)) add(AudioStep.KEEP)
    if (track != null && surround) {
        // Decoded here as the original was: as Dolby the TV or receiver would decode it, at a level of its own
        val decodedHere = smallest && track.codec in setOf("aac", "opus", "flac") && output.plays(track) && !AudioFallback.stereo
        if (decodedHere) add(AudioStep.AAC_SURROUND)
        if (smallest && output.eac3 && track.codec == "eac3") add(AudioStep.EAC3)
        if (output.ac3 && (smallest || track.codec != "ac3")) add(AudioStep.AC3)
        if (output.eac3 && track.codec != "eac3") add(AudioStep.EAC3)
        if (!decodedHere && output.aacSurround && !AudioFallback.stereo) add(AudioStep.AAC_SURROUND)
    }
    add(AudioStep.STEREO)
}

/**
 * How a video from the server is streamed when it isn't the original, deciding the video and the
 * audio apart, as the web does. Compatibility (Auto) keeps what the device plays: it copies 8-bit
 * 4:2:0 H.264 (transcode=audio) and takes the audio from [audioLadder]. Compatibility (Safe) keeps
 * nothing. What fails steps down: a copied video gets a transcode, audio the next on its ladder.
 */
class StreamChoice(private val api: ApiService, private val encodedPath: String) {
    /** A decision for a stream, applied once the player knows where the stream will start.
     *  [track] is the audio track it plays (the server's index; -1: the file's default). */
    class Plan(val copiesVideo: Boolean, val audio: AudioStep?, val ladder: List<AudioStep>, val track: Int)

    var copiesVideo by mutableStateOf(false)
        private set
    var audio by mutableStateOf<AudioStep?>(null)
        private set
    /** The audio track chosen (the server's index among the file's audio tracks), -1 for the default. */
    var audioTrack by mutableStateOf(-1)
        private set
    /** The file's audio tracks, once the server has said. */
    var audioTracks by mutableStateOf<List<AudioTrackInfo>>(emptyList())
        private set
    /** The video's constant frame rate, once the server has said (0: unknown or variable). */
    var frameRate by mutableStateOf(0.0)
        private set
    private var ladder = emptyList<AudioStep>()
    private var videoFailed = false
    private var codecs: CodecsInfo? = null

    private suspend fun codecs(): CodecsInfo? = codecs ?: withContext(Dispatchers.IO) {
        runCatching { api.getCodecs(encodedPath).body() }.getOrNull()
    }?.also { codecs = it; audioTracks = it.audio.orEmpty(); frameRate = it.video?.frameRate ?: 0.0 }

    /** The audio track in the account's audio language, if the file has one (the server's pick), else -1. */
    val preferredTrack: Int get() = codecs?.preferredAudio ?: -1

    /** The file's video, once the server has said. */
    val video: com.vargon.weirdstreamer.api.models.VideoCodec? get() = codecs?.video

    /** The whole file's bits a second, once the server has said (0: unknown). */
    val fileRate: Long get() = codecs?.bitrate ?: 0

    /** What the audio track playing takes where a small size keeps it (dolbyRate). */
    fun sound(context: Context, index: Int = audioTrack): Long = dolbyRate(context, track(index))

    /** Whether the original can take over partway without a break (SeamlessStreams): its container leads the player
     *  straight to a keyframe, and it starts with the audio track wanted by itself. */
    fun originalJoins(): Boolean = SwitchPoint.indexed(codecs?.container) && (audioTrack < 0 || track() === defaultTrack())

    /** Asks the server for the file's tracks (once). */
    suspend fun load() { codecs() }

    private fun defaultTrack() = codecs?.audio?.let { list -> list.firstOrNull { it.isDefault } ?: list.firstOrNull() }

    private fun track(index: Int = audioTrack) = codecs?.audio?.getOrNull(index) ?: defaultTrack()

    /** The track the list shows as playing: the one chosen, else the default. */
    val shownTrack: Int get() = if (audioTrack >= 0) audioTrack else defaultTrack()?.index ?: -1

    /** Whether the original file can play audio track [index] on this device: the player switches to it itself. */
    fun originalPlays(context: Context, index: Int): Boolean {
        val track = codecs?.audio?.getOrNull(index) ?: return true
        return track === defaultTrack() || AudioOutput.current(context).plays(track)
    }

    /** Chooses audio track [index] for the original file, which plays it itself (no new stream). */
    fun chooseForOriginal(index: Int) { audioTrack = index }

    /** The stream for [mode]; [failed] is what the original just failed on, if it did. */
    suspend fun plan(context: Context, mode: TranscodeMode, mayCopy: Boolean, failed: FailedSide? = null, track: Int = audioTrack): Plan {
        val info = codecs()
        if (failed == FailedSide.VIDEO) videoFailed = true
        val video = info?.video
        val copy = mode.auto && mayCopy && !videoFailed && video != null && video.codec == "h264" &&
            video.pixFmt in listOf("yuv420p", "yuvj420p")
        val all = when {
            info == null -> emptyList()
            mode.safe -> listOf(AudioStep.STEREO)
            else -> audioLadder(track(track), AudioOutput.current(context), mode)
        }
        val steps = if (failed == FailedSide.AUDIO) all - AudioStep.KEEP else all
        return Plan(copy, steps.firstOrNull(), steps, track)
    }

    /** The next thing to try after [failed]; null when nothing is left. */
    fun nextAfter(failed: FailedSide): Plan? {
        if (failed != FailedSide.AUDIO && copiesVideo) {
            videoFailed = true
            return Plan(false, audio, ladder, audioTrack)
        }
        if (failed == FailedSide.VIDEO) return null
        val next = ladder.getOrNull(ladder.indexOf(audio) + 1) ?: return null
        if (audio == AudioStep.AAC_SURROUND) AudioFallback.stereo = true
        return Plan(copiesVideo, next, ladder, audioTrack)
    }

    fun apply(plan: Plan) {
        copiesVideo = plan.copiesVideo
        audio = plan.audio
        ladder = plan.ladder
        audioTrack = plan.track
    }

    /** Back to the original file, keeping the audio track chosen. */
    fun clear() = apply(Plan(false, null, emptyList(), audioTrack))

    /** The stream's audio track parameter (audio=N), after the video's. */
    fun trackQuery(track: Int = audioTrack): String = if (track >= 0) "&audio=$track" else ""

    /** Stops copying, for burned-in subtitles: the stream restarts with a new plan. */
    fun stopCopying() { copiesVideo = false }

    /** The URL parameters for the stream's video, after the mode's own. */
    fun videoQuery(mode: TranscodeMode, copies: Boolean = copiesVideo): String =
        if (copies) "transcode=audio" else "transcode=1" + transcodeQuery(mode)

    /** What the stream does, for the Transcode menu and the toast when it changes by itself. */
    fun status(mode: TranscodeMode): String? {
        val track = track()
        val original = track?.let { t -> t.codec.uppercase(Locale.US) + if (t.channels > 2) " ${channelsName(t.channels)}" else "" }
        val keptAudio = "original" + (original?.let { " ($it)" } ?: "")
        return when {
            mode.isOriginal -> if (codecs == null) null else "Video: original · Audio: $keptAudio"
            else -> "Video: " + (if (copiesVideo) "copied" else "transcoded to H.264") + " · Audio: " + when (audio) {
                null -> "converted to AAC"
                AudioStep.KEEP -> keptAudio
                else -> "converted to ${audio?.label}"
            }
        }
    }

    private fun channelsName(channels: Int) = if (channels >= 8) "7.1" else if (channels >= 6) "5.1" else "$channels.0"

    /** Where a stream asked to start at [ms] begins: the keyframe the server's seek lands on, up to seconds earlier. */
    suspend fun startOf(ms: Long): Long = if (ms <= 0) 0 else keyframeBefore(ms) ?: ms

    /** The same, null when the server doesn't answer. */
    suspend fun keyframeBefore(ms: Long): Long? {
        val point = withContext(Dispatchers.IO) {
            runCatching { api.getSeekPoint(encodedPath, streamStart(ms)).body() }.getOrNull()
        }
        // Below 0 is no time at all (an older server reading an AVI's missing timestamp).
        return point?.let { (it.start * 1000).toLong() }?.takeIf { it >= 0 }
    }

    /** Where to ask a stream to start for a jump from [fromMs] to [targetMs], and where it then begins.
     *  A jump forward that the keyframe before [targetMs] would undo (keyframes far apart, a short
     *  jump) goes on to the next keyframe instead, further than asked: otherwise it never moves. */
    suspend fun jump(fromMs: Long, targetMs: Long): Pair<Long, Long> {
        val begins = startOf(targetMs)
        if (targetMs <= fromMs || begins > fromMs) return targetMs to begins
        return startAfter(targetMs)?.takeIf { it.second > fromMs } ?: (targetMs to begins)
    }

    /** The keyframe after [ms]: where to ask a stream to start for it, and where it is. */
    suspend fun startAfter(ms: Long): Pair<Long, Long>? {
        val next = withContext(Dispatchers.IO) {
            runCatching { api.getSeekPoint(encodedPath, streamStart(ms), next = 1).body() }.getOrNull()
        } ?: return null
        val ask = next.ask?.toDoubleOrNull()?.let { Math.round(it * 1000) } ?: return null
        return ask to (next.start * 1000).toLong()
    }

    companion object {
        /** For a stream URL from the server: null for other sources. */
        fun forStream(streamUrl: String): StreamChoice? =
            ServerSubtitles.streamApi(streamUrl)?.let { (api, encoded) -> StreamChoice(api, encoded) }

        /** A stream's start= param; the seek point is asked for with the same value. */
        fun streamStart(ms: Long): String = String.format(Locale.US, "%.2f", ms / 1000.0)
    }
}

/** Whether tracks of [type] are in the stream but none can be played: no error, just silence or no picture. */
fun unplayable(tracks: androidx.media3.common.Tracks, type: Int): Boolean =
    tracks.containsType(type) && !tracks.isTypeSupported(type, true)

/** What the player can't play in [tracks] although no error says so; null: nothing. */
fun unplayableSide(tracks: androidx.media3.common.Tracks): FailedSide? = when {
    unplayable(tracks, C.TRACK_TYPE_VIDEO) -> FailedSide.VIDEO
    unplayable(tracks, C.TRACK_TYPE_AUDIO) -> FailedSide.AUDIO
    else -> null
}

/**
 * Has the player play the original file's audio track [index] (the server's index among the file's
 * audio tracks; -1: the player's own choice). The player lists a file's audio tracks in the order
 * the server does; when it sees another number of them, nothing changes and this returns false.
 *
 * Another track chosen while one is playing starts the player again at the same place. Changing it in
 * place, ExoPlayer opens the new sound output while the old one is still closing, and with audio sent
 * as it is over HDMI (AC-3) that can leave the player waiting for the output for good, with no error.
 */
fun selectAudioTrack(player: androidx.media3.common.Player, index: Int, serverCount: Int): Boolean {
    val params = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO)
    if (index < 0) {
        player.trackSelectionParameters = params.build()
        return true
    }
    val groups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    if (groups.size != serverCount || index >= groups.size) return false
    val restart = player.playbackState == androidx.media3.common.Player.STATE_READY && !groups[index].isSelected
    if (restart) player.stop() // keeps the video, the position and whether it's playing
    player.trackSelectionParameters = params
        .setOverrideForType(androidx.media3.common.TrackSelectionOverride(groups[index].mediaTrackGroup, 0)).build()
    if (restart) android.os.Handler(player.applicationLooper).postDelayed({
        if (player.playbackState == androidx.media3.common.Player.STATE_IDLE && player.mediaItemCount > 0) player.prepare()
    }, OUTPUT_CLOSE_MS)
    return true
}

/** How long the old sound output gets to close before the player starts again with another audio track. */
internal const val OUTPUT_CLOSE_MS = 300L
