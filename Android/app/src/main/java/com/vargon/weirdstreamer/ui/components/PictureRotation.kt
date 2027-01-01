package com.vargon.weirdstreamer.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.ui.geometry.Size
import coil.imageLoader
import coil.request.ImageRequest
import com.vargon.weirdstreamer.api.models.TrickplayFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Black bars that are part of a video's picture: each side's share of its width ([x]) and height ([y]). */
data class BlackBars(val x: Float = 0f, val y: Float = 0f) {
    val any get() = x > 0f || y > 0f
}

/**
 * How much a picture shown fitted in [box] must be scaled to fit again once turned [rotation] degrees:
 * a quarter turn swaps its width and height. [aspect] is the picture's width over its height (0 when
 * not known yet: the box's own). Its [bars] may go past the box's edges.
 */
fun rotationFit(box: Size, aspect: Float, rotation: Float, bars: BlackBars = BlackBars()): Float {
    val turned = ((rotation / 90f).toInt() % 2) != 0
    if (!turned && !bars.any || box.width <= 0f || box.height <= 0f) return 1f
    val ratio = if (aspect > 0f) aspect else box.width / box.height
    val shownWidth = minOf(box.width, box.height * ratio)
    val width = shownWidth * (1f - 2 * bars.x)
    val height = shownWidth / ratio * (1f - 2 * bars.y)
    return if (turned) minOf(box.width / height, box.height / width) else minOf(box.width / width, box.height / height)
}

/**
 * The black bars in a video, from its preview frames: the narrowest any of 16 across it has, so a dark scene or one
 * that fills the picture doesn't count as bars. The iPhone's `BlackBars.find` is the same.
 */
suspend fun findBlackBars(context: Context, frames: List<TrickplayFrame>): BlackBars = withContext(Dispatchers.IO) {
    var x = 0.5f
    var y = 0.5f
    var read = 0
    for (i in 0 until BAR_FRAMES) {
        val frame = frames.getOrNull((frames.size * (0.1 + 0.8 * i / (BAR_FRAMES - 1))).toInt()) ?: continue
        val request = ImageRequest.Builder(context).data(frame.url).allowHardware(false).build()
        val bitmap = (context.imageLoader.execute(request).drawable as? BitmapDrawable)?.bitmap ?: continue
        val bars = barsOf(bitmap)
        x = minOf(x, bars.x)
        y = minOf(y, bars.y)
        read++
        if (x < BAR_LEAST && y < BAR_LEAST) break
    }
    fun real(share: Float) = if (read >= 4 && share >= BAR_LEAST && share <= BAR_MOST) share else 0f
    BlackBars(real(x), real(y))
}

private fun barsOf(bitmap: Bitmap): BlackBars {
    val w = bitmap.width
    val h = bitmap.height
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    fun lit(p: Int) = ((p shr 16 and 255) * 3 + (p shr 8 and 255) * 6 + (p and 255)) / 10 > 28
    // A few lit pixels are the picture compression's
    fun darkRow(r: Int) = (0 until w).count { lit(pixels[r * w + it]) } <= w / 50
    fun darkColumn(c: Int) = (0 until h).count { lit(pixels[it * w + c]) } <= h / 50
    val rows = (0 until h / 2).firstOrNull { !darkRow(it) || !darkRow(h - 1 - it) } ?: (h / 2)
    val columns = (0 until w / 2).firstOrNull { !darkColumn(it) || !darkColumn(w - 1 - it) } ?: (w / 2)
    return BlackBars(columns.toFloat() / w, rows.toFloat() / h)
}

private const val BAR_FRAMES = 16
private const val BAR_LEAST = 0.03f // a thinner bar isn't worth it
private const val BAR_MOST = 0.3f
