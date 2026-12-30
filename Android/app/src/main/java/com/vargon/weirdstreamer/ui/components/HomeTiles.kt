package com.vargon.weirdstreamer.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LiveTv
import com.vargon.weirdstreamer.repository.FileItem

/**
 * The server's home screen's libraries: the typed libraries (TV Shows, Movies and Music) first (by name), the Guide's
 * tile after them when there's a Guide, the Slideshows tile, then the others (by name) from the next row. Those
 * tiles and the row's end are items of their own here, which the browsers draw (the web's renderMedia, the iPhone's
 * HomeTiles do the same).
 */
object HomeTiles {
    const val GUIDE = "\u0001guide"
    const val SLIDESHOWS = "\u0001slideshows"
    private const val END = "\u0001end:" // what's left of the typed row: empty cells (the TV) or one row break (the phone)

    fun isGuide(item: FileItem) = item.path == GUIDE
    fun isSlideshows(item: FileItem) = item.path == SLIDESHOWS
    /** The Guide's or the Slideshows tile's own icon; null for anything else. */
    fun icon(item: FileItem): androidx.compose.ui.graphics.vector.ImageVector? = when {
        isGuide(item) -> Icons.Default.LiveTv
        isSlideshows(item) -> SlideshowIcon
        else -> null
    }
    /** Opens the section [item] is the tile of. */
    fun open(viewModel: com.vargon.weirdstreamer.MediaViewModel, item: FileItem) {
        viewModel.leavingFrom(item.path)
        if (isGuide(item)) viewModel.openGuide("") else {
            viewModel.screenScroll.remove("slideshows") // from the top
            viewModel.slideshows.show()
        }
    }
    fun isRowEnd(item: FileItem) = item.path.startsWith(END)
    /** The Guide's or Slideshows tile, or the row's end: not a library (no metadata, no A–Z letter, no Fix). */
    fun isTile(item: FileItem) = item.path.startsWith("\u0001")

    /**
     * [items] arranged for the home screen. [columns]: the grid's columns, so the typed row ends with
     * empty cells (the TV's grid moves focus by index); 0 for one row-break item (the phone's grid, which
     * spans it across the row); null for none (lists).
     */
    fun arrange(items: List<FileItem>, guide: Boolean, columns: Int?): List<FileItem> {
        val up = items.filter { it.name == ".." || it.path == "UP" } // the phone's way back to the sources stays first
        val typed = items.filter { !it.libraryType.isNullOrEmpty() }.sortedBy { it.libraryOrder } // as config.yml lists them
        val rest = items.filter { it !in typed && it !in up }.sortedBy { it.libraryOrder } // as config.yml lists them too
        val first = typed + (if (guide) listOf(FileItem(name = "Guide", path = GUIDE, isDirectory = true)) else emptyList()) +
            FileItem(name = SLIDESHOWS_HEADING, path = SLIDESHOWS, isDirectory = true)
        val ends = when {
            columns == null || rest.isEmpty() -> emptyList()
            columns == 0 -> listOf(FileItem(name = "", path = END + "0", isDirectory = false))
            else -> List((columns - (up.size + first.size) % columns) % columns) { FileItem(name = "", path = "$END$it", isDirectory = false) }
        }
        return up + first + ends + rest
    }
}
