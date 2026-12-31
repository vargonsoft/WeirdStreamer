package com.vargon.weirdstreamer.ui.components

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink

/**
 * ExoPlayer's renderers, keeping one sound output through a change of size. For sound sent as it is over HDMI (Dolby, DTS)
 * ExoPlayer sizes the output's buffer by the bitrate, and opens another output when the size differs: a stream whose AC-3
 * has another bitrate (640k, 192k) did that, and opening one while the last is closing can hang a TV box's sound, and the
 * video with it, for good. Without the bitrate the size is the format's largest, the same for all of them.
 */
@OptIn(UnstableApi::class)
class SteadySoundRenderers(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
        DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
            .setAudioTrackBufferSizeProvider { minSize, encoding, mode, frameSize, sampleRate, bitrate, maxSpeed ->
                DefaultAudioSink.AudioTrackBufferSizeProvider.DEFAULT.getBufferSizeInBytes(minSize, encoding, mode, frameSize, sampleRate,
                    if (mode == DefaultAudioSink.OUTPUT_MODE_PASSTHROUGH) Format.NO_VALUE else bitrate, maxSpeed)
            }
            .build()
}

/**
 * Starts a player again where it is when it stands still with plenty of video in hand: that's no slow connection but an
 * output that hangs (another format of sound sent over HDMI, above all), which nothing reports. Twice in a row at most.
 * [again] has the server's stream begin anew there (starting one again in place only hangs too); null: the file itself plays.
 */
internal class HangWatch(private val player: ExoPlayer, private val again: () -> (() -> Unit)?) {
    private val handler = Handler(player.applicationLooper)
    private var at = C.TIME_UNSET
    private var since = 0L
    private var tries = 0
    private val look = Runnable { look() }

    init {
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = watch()
            override fun onPlaybackStateChanged(state: Int) = watch()
        })
    }

    private fun wanted() = player.playWhenReady && player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
        (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)

    private fun watch() {
        handler.removeCallbacks(look)
        if (wanted()) handler.postDelayed(look, LOOK_MS) else at = C.TIME_UNSET
    }

    private fun look() {
        if (!wanted()) return
        val now = SystemClock.elapsedRealtime()
        val position = player.currentPosition
        if (position != at || player.totalBufferedDuration < IN_HAND_MS) {
            moving = if (position != at) moving + 1 else 0
            if (moving > 10) tries = 0 // it plays
            at = position
            since = now
        } else if (now - since >= HANG_MS && tries < 2) {
            tries++
            at = C.TIME_UNSET
            Log.w("SeamlessStreams", "Stood still at $position ms with ${player.totalBufferedDuration} ms in hand: starting again there")
            player.stop() // keeps the video, the position and whether it's playing
            handler.postDelayed({
                if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) again()?.invoke() ?: player.prepare()
            }, OUTPUT_CLOSE_MS)
            return
        }
        handler.postDelayed(look, LOOK_MS)
    }

    private var moving = 0

    private companion object {
        const val LOOK_MS = 500L
        const val HANG_MS = 3_000L // (a slow connection is told after 6)
        const val IN_HAND_MS = 4_000L // more than the player needs to go on
    }
}
