package com.vargon.weirdstreamer.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Slideshows' icon, a picture with a play badge: the web's MATERIAL_ICONS.slideshow and the iPhone's Slideshow image. */
val SlideshowIcon: ImageVector by lazy {
    ImageVector.Builder("Slideshow", 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes(
        "M4.5 3.6 H19.5 A2.4 2.4 0 0 1 21.9 6 V10.5 A0.9 0.9 0 0 1 20.1 10.5 V6 A0.6 0.6 0 0 0 19.5 5.4 H4.5 A0.6 0.6 0 0 0 3.9 6 V17.5 A0.6 0.6 0 0 0 4.5 18.1 H11 A0.9 0.9 0 0 1 11 19.9 H4.5 A2.4 2.4 0 0 1 2.1 17.5 V6 A2.4 2.4 0 0 1 4.5 3.6 Z " +
        "M5 16.6 L9 10.5 L11.3 13.5 L12.9 12 L11.3 16.6 Z " +
        "M14.4 8.3 A1.4 1.4 0 1 0 17.2 8.3 A1.4 1.4 0 1 0 14.4 8.3 Z " +
        "M13.2 17 A4.8 4.8 0 1 0 22.8 17 A4.8 4.8 0 1 0 13.2 17 Z " +
        "M16.6 14.5 L20.7 17 L16.6 19.5 Z"
    ), fill = SolidColor(Color.Black)).build()
}
