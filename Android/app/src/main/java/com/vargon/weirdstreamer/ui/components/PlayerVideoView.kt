package com.vargon.weirdstreamer.ui.components

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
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
 */
@Composable
fun PlayerVideoView(player: Player, rotated: Boolean, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(rotated) }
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
            update = { view -> view.player = player },
            // The view switched away from lets go of the player (which keeps the new view's surface).
            onRelease = { view -> view.player = null },
            modifier = modifier,
        )
    }
}

/** How long each step of a view swap waits: the decoder's release, then the new view's surface. */
private const val VIEW_SWAP_MS = 150L
