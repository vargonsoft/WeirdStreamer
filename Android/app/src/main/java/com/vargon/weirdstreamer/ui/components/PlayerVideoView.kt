package com.vargon.weirdstreamer.ui.components

import android.util.Log
import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.annotation.OptIn
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.vargon.weirdstreamer.R
import kotlinx.coroutines.delay

/**
 * The players' picture (TV and phone). It's a SurfaceView, the only kind of view whose frames reach the display
 * as they are: HDR10, HLG and Dolby Vision need it for the TV to switch into its HDR or Dolby Vision mode. A
 * TextureView's frames are composed as SDR graphics, so HDR video in it came out dark.
 *
 * A SurfaceView follows the modifier's scaling and moving (zoom, pan, fill, aspect) but not its rotation, so
 * while the picture is turned ([rotated]) it's drawn in a TextureView instead, where HDR looks dim again.
 *
 * The decoder is made again for the new view each time it changes: the video track is turned off, the view
 * swapped, and the track turned back on. Only handing the running decoder the new surface (what the player does
 * by itself) broke on the onn 4K Plus: a Dolby Vision decoder made for the SurfaceView puts its frames where
 * only the display reads them, and drawing them in the TextureView flooded the GPU with page faults, which froze
 * the app's own drawing (the toolbar's focus flickered and keys went unanswered). Back in a SurfaceView, a
 * decoder made for the TextureView wouldn't switch the TV into Dolby Vision mode either.
 *
 * With [matchDisplay] the display follows the video ([DisplayMatch]): the SurfaceView asks for [frameRate]
 * (the server's, 0 unknown), and closing after HDR resets the TV's display.
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerVideoView(player: Player, rotated: Boolean, frameRate: Double, matchDisplay: Boolean, modifier: Modifier = Modifier,
                    keepPicture: Boolean = false) { // the last picture stays while another stream loads
    var shown by remember { mutableStateOf(rotated) }
    val context = LocalContext.current
    val matching = DisplayMatch.FRAME_RATE && matchDisplay
    // The frame rate comes from the server's figure only: ExoPlayer's own requests follow frame timings.
    LaunchedEffect(player, matching) {
        (player as? ExoPlayer)?.videoChangeFrameRateStrategy =
            if (matching) C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
    }
    val requestedRate = if (matching) DisplayMatch.contentRate(frameRate) else null
    // Whether this viewing showed HDR, and whether the display's mode changed during it (going back to its
    // own then is a reset already). For the whole viewing: a player that falls back to a transcode (SDR) after
    // the original's HDR still leaves the TV needing the reset.
    val viewing = remember { Viewing() }
    val resetWanted by rememberUpdatedState(matchDisplay && DisplayMatch.HDR_RESET)
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val startMode = activity?.let { DisplayMatch.modeId(it) }
        viewing.changed = { activity != null && DisplayMatch.modeId(activity) != startMode }
        DisplayMatch.playing++
        onDispose {
            DisplayMatch.playing--
            if (viewing.changed()) viewing.modeChanged = true
            Log.i("DisplayMatch", "Player closed: HDR ${viewing.hdr}, display mode changed ${viewing.modeChanged}")
            if (viewing.hdr && !viewing.modeChanged && resetWanted) DisplayMatch.resetAfterHdr(context)
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                if (DisplayMatch.isHdr(tracks)) viewing.hdr = true
            }
            override fun onRenderedFirstFrame() {
                if (viewing.changed()) viewing.modeChanged = true
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(rotated, player) {
        if (rotated == shown) return@LaunchedEffect
        try {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
            delay(VIEW_SWAP_MS) // the playback thread releases the decoder
            shown = rotated
            delay(VIEW_SWAP_MS) // the new view is attached and has its surface
        } finally { // also when another turn cancels this one: never left without video
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false).build()
        }
    }
    key(shown) {
        AndroidView(
            factory = { ctx ->
                val layout = if (shown) R.layout.texture_video_view else R.layout.surface_video_view
                (LayoutInflater.from(ctx).inflate(layout, null) as PlayerView).apply {
                    this.player = player
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                }
            },
            // A new player (another transcode mode) gets the view.
            update = { view ->
                view.setKeepContentOnPlayerReset(keepPicture)
                view.player = player
                frameRateRequest(view)?.rate = if (shown) null else requestedRate
            },
            // The view switched away from lets go of the player (which keeps the new view's surface).
            onRelease = { view ->
                view.player = null
                (view.getTag(R.id.frame_rate_request) as? FrameRateRequest)?.release()
            },
            modifier = modifier,
        )
    }
}

/** What a viewing (a PlayerVideoView's life, through every player it shows) did to the display. */
private class Viewing {
    var hdr = false
    var modeChanged = false
    var changed: () -> Boolean = { false }
}

/** The SurfaceView's frame rate request, made the first time (none for a TextureView). */
private fun frameRateRequest(view: PlayerView): FrameRateRequest? {
    (view.getTag(R.id.frame_rate_request) as? FrameRateRequest)?.let { return it }
    val surface = view.videoSurfaceView as? SurfaceView ?: return null
    return FrameRateRequest(surface).also { view.setTag(R.id.frame_rate_request, it) }
}

/** How long each step of a view swap waits: the decoder's release, then the new view's surface. */
private const val VIEW_SWAP_MS = 150L
