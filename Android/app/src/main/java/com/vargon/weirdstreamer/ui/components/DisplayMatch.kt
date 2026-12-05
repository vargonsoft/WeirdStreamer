package com.vargon.weirdstreamer.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * The display follows the video playing (TV and phone players, through [PlayerVideoView]), while the
 * device's "Match the display to the video" setting is on (`MediaViewModel.matchDisplay`, on by default):
 *
 * - **Frame rate.** A video with a constant, usual frame rate (the server's codecs report: 23.976, 24, 25,
 *   29.97, 30, 48, 50, 59.94, 60) asks the display for it (`Surface.setFrameRate`, with switches that blank
 *   the screen allowed), once, from the server's figure. Android picks a display mode at that rate or a
 *   multiple, and only as the box's own "Match content frame rate" setting allows (Never, Seamless only,
 *   Always): over HDMI nearly every switch blanks the screen, so in practice only Always switches.
 *   ExoPlayer's own requests (from frame timings, which a variable frame rate changes as it plays, each
 *   change blanking the TV) are off. Other rates (15, 12.5, 18, variable ones) leave the display alone.
 * - **A reset after HDR.** On the onn 4K Plus, after an HDR10 video the box goes back to SDR (one empty HDR
 *   packet, then none) but the TV's colors stay wrong until the display mode changes (by hand: another
 *   resolution, or the HDR settings toggled). So when the player closes after HDR on a TV, the display is
 *   reset: switched to its neighbouring refresh rate and back ([HdrReset.MODE_BOUNCE], about a second of
 *   blank screen), which put it right there. [HdrReset.COLOR_MODE] (the window's color mode to HDR and
 *   back, no blanking) changed nothing at the onn's HDMI output. Not when the
 *   frame rate switched the display: going back to its own mode at the end already is a mode change.
 *
 * The switches below turn either part off in code, whatever the setting says.
 */
object DisplayMatch {
    const val FRAME_RATE = true
    const val HDR_RESET = true
    // COLOR_MODE changed nothing at the onn's HDMI output (2026-12-03): after HDR10 the TV kept its colors.
    // A display mode change is what puts them right.
    val HDR_RESET_METHOD = HdrReset.MODE_BOUNCE

    enum class HdrReset { COLOR_MODE, MODE_BOUNCE }

    private const val TAG = "DisplayMatch"

    /** Frame rates the display is switched to; a video at another rate keeps the display's mode. */
    private val RATES = floatArrayOf(24000f / 1001, 24f, 25f, 30000f / 1001, 30f, 48000f / 1001, 48f, 50f, 60000f / 1001, 60f)

    /** The rate to ask the display for, for a video at [fps] (the server's, rounded to 3 places), or null. */
    fun contentRate(fps: Double): Float? = RATES.firstOrNull { abs(it - fps) < 0.01 }

    /** Whether the video track playing is HDR (PQ or HLG) or Dolby Vision. */
    fun isHdr(tracks: Tracks): Boolean = tracks.groups.any { group ->
        group.type == C.TRACK_TYPE_VIDEO && (0 until group.length).any { i ->
            val f = group.getTrackFormat(i)
            group.isTrackSelected(i) && (f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION ||
                f.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 || f.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG)
        }
    }

    /**
     * Whether asking the display for [rate] will switch its mode: the box matches content frame rates Always
     * (Seamless only never blanks the screen, Never doesn't switch), its refresh rate now isn't already a
     * multiple of [rate], and it has a mode at this resolution that is.
     */
    fun willSwitch(activity: Activity, rate: Float): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        val manager = activity.getSystemService(DisplayManager::class.java) ?: return false
        if (manager.matchContentFrameRateUserPreference != DisplayManager.MATCH_CONTENT_FRAMERATE_ALWAYS) return false
        val display = display(activity) ?: return false
        val now = display.mode
        fun fits(hz: Float): Boolean {
            val times = Math.round(hz / rate)
            return times >= 1 && abs(hz - times * rate) < 0.01f
        }
        if (fits(now.refreshRate)) return false
        return display.supportedModes.any {
            it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight && fits(it.refreshRate)
        }
    }

    /** Players showing now: a reset waits for none, so it never changes the display under a video. */
    var playing = 0

    /** The display mode now, for telling whether playing changed it. */
    fun modeId(activity: Activity): Int? = display(activity)?.mode?.modeId

    private fun display(activity: Activity): Display? =
        if (Build.VERSION.SDK_INT >= 30) activity.display else @Suppress("DEPRECATION") activity.windowManager.defaultDisplay

    /** Resets the display after an HDR video, on a TV, once the box has gone back to SDR. */
    fun resetAfterHdr(context: Context) {
        val activity = context.findActivity() as? ComponentActivity ?: return
        if (!activity.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return
        activity.lifecycleScope.launch {
            delay(2_000) // the box's HDR to SDR switch, and its empty HDR packet stopped 1.5 s after
            if (playing > 0) return@launch
            Log.i(TAG, "Resetting the display after HDR: $HDR_RESET_METHOD")
            when (HDR_RESET_METHOD) {
                HdrReset.COLOR_MODE -> {
                    activity.window.colorMode = ActivityInfo.COLOR_MODE_HDR
                    delay(1_000)
                    activity.window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT
                }
                HdrReset.MODE_BOUNCE -> bounce(activity)
            }
        }
    }

    /** Switches the display to the same resolution at the nearest other refresh rate, then back to its own. */
    private suspend fun bounce(activity: Activity) {
        val display = display(activity) ?: return
        val now = display.mode
        val other = display.supportedModes
            .filter { it.modeId != now.modeId && it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
            .minByOrNull { abs(it.refreshRate - now.refreshRate) }
        if (other == null) {
            Log.i(TAG, "No other mode at ${now.physicalWidth}x${now.physicalHeight} to reset through")
            return
        }
        val window = activity.window
        try {
            window.attributes = window.attributes.also { it.preferredDisplayModeId = other.modeId }
            val switched = withTimeoutOrNull(5_000) {
                while (display.mode.modeId != other.modeId) delay(100)
            } != null
            Log.i(TAG, "Through ${other.refreshRate} Hz and back to ${now.refreshRate} Hz (switched: $switched)")
            if (switched) delay(500)
        } finally {
            window.attributes = window.attributes.also { it.preferredDisplayModeId = 0 }
        }
    }
}

/**
 * A SurfaceView's frame rate request: [rate] (null: none) is asked of its surface whenever there is
 * one, with switches that aren't seamless allowed (the box's own setting still decides).
 */
internal class FrameRateRequest(private val view: SurfaceView) : SurfaceHolder.Callback {
    var rate: Float? = null
        set(value) {
            if (field != value) {
                field = value
                apply()
            }
        }

    init {
        view.holder.addCallback(this)
    }

    private fun apply() {
        if (Build.VERSION.SDK_INT < 31) return // Android 12's switches that aren't seamless
        val surface = view.holder.surface?.takeIf { it.isValid } ?: return
        val r = rate
        runCatching {
            if (r == null) surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, Surface.CHANGE_FRAME_RATE_ALWAYS)
            else surface.setFrameRate(r, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
        }.onSuccess { if (r != null) Log.i("DisplayMatch", "Asked the display for $r fps") }
    }

    override fun surfaceCreated(holder: SurfaceHolder) = apply()
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) {}

    fun release() = view.holder.removeCallback(this)
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
