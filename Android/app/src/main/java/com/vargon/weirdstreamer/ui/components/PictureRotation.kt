package com.vargon.weirdstreamer.ui.components

import androidx.compose.ui.geometry.Size

/**
 * How much a picture shown fitted in [box] must shrink to fit again once turned [rotation] degrees:
 * a quarter turn swaps its width and height. [aspect] is the picture's width over its height (0 when
 * not known yet: the box's own).
 */
fun rotationFit(box: Size, aspect: Float, rotation: Float): Float {
    if (((rotation / 90f).toInt() % 2) == 0 || box.width <= 0f || box.height <= 0f) return 1f
    val ratio = if (aspect > 0f) aspect else box.width / box.height
    val shownWidth = minOf(box.width, box.height * ratio)
    val shownHeight = shownWidth / ratio
    return minOf(box.width / shownHeight, box.height / shownWidth)
}
