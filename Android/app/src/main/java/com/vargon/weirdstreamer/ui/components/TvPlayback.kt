package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.PlaylistRemove
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.vargon.weirdstreamer.MediaViewModel
import androidx.compose.material.icons.automirrored.filled.List

private const val GUIDE_ROW = "guide" // the Guide's button, as the row focus was last on
private const val EDIT_TILE = "edit" // My Playlist's last tile, as a card's path

/** Progress lines and checks on TV: white reads on every theme's dark backgrounds. */
/**
 * TV: the rows above a folder or library grid: Continue Watching, the videos in progress, and
 * Recently Added, the last to arrive (the library's, or a row per library on the home screen). Up
 * goes to the row above, and from the top row to the toolbar ([up]); Down to the row below, and
 * from the last row hands focus to the grid ([onDown]). [topRequester] focuses the top row and
 * [bottomRequester] the bottom one (the grid's Up), each on the card last focused there, or its first.
 */
@Composable
fun TvContinueRow(
    viewModel: MediaViewModel,
    topRequester: FocusRequester,
    bottomRequester: FocusRequester,
    up: FocusRequester,
    onDown: () -> Boolean,
    modifier: Modifier = Modifier,
    // Focuses the row focus was last on (else the top one), for coming back to the page
    startRequester: FocusRequester? = null
) {
    val wanted = buildList {
        if (viewModel.continueItems.isNotEmpty()) add("Continue Watching" to viewModel.continueItems)
        if (viewModel.atFrontPage && viewModel.playlistItems.isNotEmpty()) add(PLAYLIST_HEADING to viewModel.playlistItems)
        if (viewModel.atFrontPage && viewModel.slideshows.list.isNotEmpty()) add(SLIDESHOWS_HEADING to viewModel.slideshows.list.map { it.asCard() })
        addAll(viewModel.newRows)
    }
    // A focused card that's to go (its video finished) stays until focus is on the one after it: taking it away
    // first sends focus to the page's first card, and the page scrolls there.
    val hasFocus = remember { booleanArrayOf(false) }
    val focused = remember { arrayOfNulls<Pair<String, String>>(1) } // the card's row and path
    val entries = remember { HashMap<String, FocusRequester>() } // each row's card that focus goes to
    var settled by remember(viewModel.rowsPage) { mutableStateOf(wanted) }
    val leaving = focused[0]?.takeIf { card ->
        fun List<Pair<String, List<com.vargon.weirdstreamer.api.models.ContinueItem>>>.has() =
            any { (heading, items) -> heading == card.first && (card.second == EDIT_TILE || items.any { it.path == card.second }) }
        hasFocus[0] && settled.has() && !wanted.has()
    }
    val rows = if (leaving != null) settled else wanted
    // A library's own Guide's row last, just above the folders (the home screen's is a tile among its libraries)
    val guide = viewModel.guideRow?.takeIf { it.isNotEmpty() }
    val count = rows.size + if (guide != null) 1 else 0
    // Each row's own requester: the top and bottom ones are the caller's (one row is both).
    val middle = remember(count) { List(count) { FocusRequester() } }
    fun requestersOf(i: Int) = buildList {
        if (i == 0) add(topRequester)
        if (i == count - 1) add(bottomRequester)
        if (isEmpty()) add(middle[i])
    }
    val page = viewModel.rowsPage
    val onGuide = guide != null && (rows.isEmpty() || viewModel.lastRow[page] == GUIDE_ROW)
    val startRow = if (onGuide) -1 else rows.indexOfFirst { it.first == viewModel.lastRow[page] }.coerceAtLeast(0)
    // A row that comes in above the focused one (the playlist's, its first entry added) pushes it down: kept in view
    val inView = remember { HashMap<String, androidx.compose.foundation.relocation.BringIntoViewRequester>() }
    LaunchedEffect(rows.map { it.first }) {
        val heading = focused[0]?.first ?: return@LaunchedEffect
        if (!hasFocus[0]) return@LaunchedEffect
        withFrameNanos { }
        inView[heading]?.bringIntoView()
    }
    LaunchedEffect(wanted) {
        if (leaving != null) {
            val (heading, path) = leaving
            val old = settled.first { it.first == heading }.second
            val at = old.indexOfFirst { it.path == path }
            val left = wanted.firstOrNull { it.first == heading }?.second.orEmpty().mapTo(HashSet()) { it.path }
            val near = (old.drop(at + 1) + old.take(at.coerceAtLeast(0)).reversed()).firstOrNull { it.path in left }
            // In its row, else in the next one, else the one before
            val row = rows.indexOfFirst { it.first == heading }
            val headings = wanted.map { it.first }
            val to = if (near != null) row else (row + 1 until rows.size).firstOrNull { rows[it].first in headings }
                ?: (row - 1 downTo 0).firstOrNull { rows[it].first in headings }
            if (near != null) viewModel.rowFocus[viewModel.rowKey(heading)] = near.path
            withFrameNanos { }
            if (to != null) entries[rows[to].first]?.tryFocus() // the row's own does nothing with focus already in it
            withFrameNanos { }
        }
        settled = wanted
    }
    // A card removed from Recently Added: focus stays in its row (on the card that took its place).
    LaunchedEffect(viewModel.continueRemovals) {
        val heading = viewModel.removedFromRow ?: return@LaunchedEffect
        withFrameNanos { }
        val i = rows.indexOfFirst { it.first == heading }
        if (i >= 0) requestersOf(i).first().tryFocus()
    }
    Column(modifier = modifier.onFocusChanged { hasFocus[0] = it.hasFocus }) {
        rows.forEachIndexed { i, (heading, items) -> androidx.compose.runtime.key(heading) {
            TvVideoRow(viewModel, heading, items, requestersOf(i) + listOfNotNull(startRequester.takeIf { i == startRow }),
                up = if (i == 0) up else requestersOf(i - 1).first(),
                onDown = { if (i < count - 1) requestersOf(i + 1).first().tryFocus() else onDown() },
                modifier = (if (i > 0) Modifier.padding(top = 16.dp) else Modifier)
                    .bringIntoViewRequester(inView.getOrPut(heading) { androidx.compose.foundation.relocation.BringIntoViewRequester() }), entry = entries.getOrPut(heading) { FocusRequester() }, onFocused = { focused[0] = heading to it })
        }
        }
        if (guide != null) {
            val i = rows.size
            TvGuideButton(requestersOf(i) + listOfNotNull(startRequester.takeIf { onGuide }), up = if (i == 0) up else requestersOf(i - 1).first(), onDown = onDown,
                modifier = (if (i > 0) Modifier.padding(top = 16.dp) else Modifier)
                    .onFocusChanged { if (it.hasFocus) viewModel.lastRow[page] = GUIDE_ROW }) { viewModel.openGuide(guide) }
        }
    }
}

/** The Guide's row: one button that opens it. */
@Composable
private fun TvGuideButton(requesters: List<FocusRequester>, up: FocusRequester, onDown: () -> Boolean,
                          modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.focusBleed()) {
        androidx.tv.material3.Button(
            onClick = onClick,
            shape = tvButtonShape(),
            colors = tvButtonColors(),
            modifier = requesters.fold(Modifier.padding(FocusBleed)) { m, r -> m.focusRequester(r) }
                .focusProperties { this.up = up }
                .onPreviewKeyEvent { e -> e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown && onDown() }
        ) {
            Icon(androidx.compose.material.icons.Icons.Filled.LiveTv, contentDescription = null)
            Text("Guide", modifier = Modifier.padding(start = 8.dp))
        }
    }
}

/** Focuses what this requester is on; false when nothing is (not composed, or can't take focus). */
fun FocusRequester.tryFocus(): Boolean = runCatching { requestFocus() }.getOrDefault(false)

@Composable
private fun TvVideoRow(
    viewModel: MediaViewModel,
    heading: String,
    items: List<com.vargon.weirdstreamer.api.models.ContinueItem>,
    requesters: List<FocusRequester>,
    up: FocusRequester,
    onDown: () -> Boolean,
    modifier: Modifier = Modifier,
    entry: FocusRequester,
    onFocused: (String) -> Unit
) {
    Column(modifier = modifier) {
        Text(heading, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 10.dp))
        // The requesters are on the row, not its first card, which scrolls away (and out of
        // composition) along the row: focusing the row goes to the card last focused in it, or
        // the first. The view model keeps that card, as the grid scrolls the whole row out of
        // composition too (Compose's focusRestorer then lost track of it and picked another).
        val rowKey = viewModel.rowKey(heading)
        val playlist = heading == PLAYLIST_HEADING
        val last = viewModel.rowFocus[rowKey]
        val entryIndex = items.indexOfFirst { it.path == last }.coerceAtLeast(0)
        val rowState = rememberLazyListState(initialFirstVisibleItemIndex = entryIndex)
        LazyRow(
            state = rowState,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(horizontal = FocusBleed, vertical = 8.dp),
            modifier = requesters.fold(Modifier.focusBleed()) { m, r -> m.focusRequester(r) }
                .focusProperties { onEnter = { entry.tryFocus() } }
                .onPreviewKeyEvent { e ->
                    e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown && onDown()
                }
        ) {
            itemsIndexed(items, key = { _, it -> it.path }) { index, item ->
                val show = viewModel.slideshows.ofCard(item)
                val (title, subtitle) = if (show != null) show.name to itemsText(show.count) else item.titleLines
                Column(modifier = Modifier.width(260.dp)) {
                    // A press resumes; holding OK opens the card's menu (Resume, Play from start, Jump to
                    // Episode, Remove from Continue Watching or Recently Added). The key
                    // repeats while held: the first repeat opens the menu, and the release that
                    // follows is swallowed so it doesn't also play.
                    var held by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .then(if (index == entryIndex) Modifier.focusRequester(entry) else Modifier)
                            .onFocusChanged { if (it.isFocused) {
                                viewModel.rowFocus[rowKey] = item.path
                                viewModel.lastRow[viewModel.rowsPage] = heading
                                onFocused(item.path)
                            } }
                            .focusProperties { this.up = up }
                            .onPreviewKeyEvent { e ->
                                val select = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                                when {
                                    !select -> false
                                    e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount > 0 -> {
                                        if (!held) {
                                            held = true
                                            if (show != null) viewModel.openActions(show.name, slideshowActions(viewModel, show))
                                            else viewModel.openContinueMenu(item, playlist)
                                        }
                                        true
                                    }
                                    e.type == KeyEventType.KeyUp && held -> {
                                        held = false
                                        true
                                    }
                                    else -> false
                                }
                            }
                            .tvClickable(shape = MaterialTheme.shapes.medium, focusedScale = 1.06f, borderWidth = 3.dp,
                                onClick = {
                                    if (show != null) viewModel.slideshows.play(show.id)
                                    else if (playlist) viewModel.playPlaylistItem(item) else viewModel.playContinue(item)
                                })
                            .clip(MaterialTheme.shapes.medium)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        if (show?.pictures.isNullOrEmpty()) Icon(if (show != null) Icons.Default.Slideshow else if (item.track != null) Icons.Default.MusicNote else Icons.Default.Movie, contentDescription = null, modifier = Modifier.size(40.dp))
                        if (show != null) SlideshowCollage(viewModel, show) else ContinueImage(viewModel, item, Modifier.fillMaxSize())
                        PlaybackOverlay(item.playback, item.duration, barHeight = 5.dp)
                    }
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp))
                    listOfNotNull(subtitle, continueNote(item)).forEach {
                        Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            // The row's last tile: the whole playlist, to reorder and remove from (also in a card's menu)
            if (playlist) item(key = "edit") {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.width(150.dp).aspectRatio(150f / 146f)
                    .focusProperties { this.up = up }
                    .onFocusChanged { if (it.isFocused) { viewModel.lastRow[viewModel.rowsPage] = heading; onFocused(EDIT_TILE) } }
                    .tvClickable(shape = MaterialTheme.shapes.medium, focusedScale = 1.06f, borderWidth = 3.dp, onClick = { viewModel.editPlaylist() })
                    .clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(32.dp))
                        Text(if (viewModel.playlistPaths.size > items.size) "Edit all ${viewModel.playlistPaths.size}" else "Edit",
                            style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
        }
    }
}

/**
 * TV folder view: Resume or Play from start, for a partly watched video. Held on a Continue Watching or Recently
 * Added card, also Jump to Episode (or Movie, or Video) and Remove from the card's row; Play alone when it isn't
 * started.
 */
@Composable
fun TvResumeDialog(viewModel: MediaViewModel) {
    val item = viewModel.resumeChoice ?: return
    val resumeAt = viewModel.resumeSeconds(item.path)
    val resumeRequester = androidx.compose.runtime.remember { FocusRequester() }
    // Opened by holding OK, the button is still down: its repeats and its release would press
    // Resume. OK counts only after a fresh press (a new key down that isn't a repeat).
    var armed by androidx.compose.runtime.remember(item.path) { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.ui.window.Dialog(onDismissRequest = { viewModel.chooseResume(null) }) {
        androidx.tv.material3.Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.onPreviewKeyEvent { e ->
            val select = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
            if (!select || armed) return@onPreviewKeyEvent false
            if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) {
                armed = true
                false
            } else true // a held key's repeat or release: swallowed
        }) {
            Column(modifier = Modifier.padding(28.dp).width(420.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // From Continue Watching: its title ("Example Show" and the episode); else the file name.
                val (title, subtitle) = viewModel.continueChoice?.titleLines ?: (item.name to null)
                Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                subtitle?.let { Text(it, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                timeLeftText(viewModel.playbackFor(item.path), item.duration)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                androidx.tv.material3.Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = { viewModel.chooseResume(false) },
                    modifier = Modifier.fillMaxWidth().focusRequester(resumeRequester)) {
                    Icon(androidx.compose.material.icons.Icons.Default.PlayArrow, contentDescription = null)
                    androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                    Text(if (resumeAt > 0) "Resume from ${clockText(resumeAt)}" else "Play")
                }
                if (resumeAt > 0) {
                    androidx.tv.material3.Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = { viewModel.chooseResume(true) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(androidx.compose.material.icons.Icons.Default.Replay, contentDescription = null)
                        androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                        Text("Play from start")
                    }
                }
                viewModel.continueChoice?.let { card ->
                    androidx.tv.material3.Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = { viewModel.jumpToContinue(card) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.List, contentDescription = null)
                        androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                        Text(card.jumpLabel)
                    }
                    if (!viewModel.choiceOnPlaylist) TvChoiceButton(playlistAction(viewModel, card.path),
                        if (card.path in viewModel.playlistPaths) Icons.Default.PlaylistRemove else Icons.AutoMirrored.Filled.PlaylistAdd) { viewModel.chooseResume(null) }
                    TvChoiceButton(slideshowAction(viewModel, card.path, title), Icons.Default.Slideshow) { viewModel.chooseResume(null) }
                    androidx.tv.material3.Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = { viewModel.removeChoice() }, modifier = Modifier.fillMaxWidth()) {
                        Icon(androidx.compose.material.icons.Icons.Default.Close, contentDescription = null)
                        androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                        Text(when {
                            viewModel.choiceOnPlaylist -> "Remove from My Playlist"
                            card.addedAt != null -> "Remove from Recently Added"
                            else -> "Remove from Continue Watching"
                        })
                    }
                    if (viewModel.choiceOnPlaylist) TvChoiceButton(MenuAction("Edit My Playlist") { viewModel.editPlaylist() }, Icons.Default.Edit) { viewModel.chooseResume(null) }
                }
            }
        }
    }
    androidx.compose.runtime.LaunchedEffect(item.path) {
        androidx.compose.runtime.withFrameNanos { }
        runCatching { resumeRequester.requestFocus() }
    }
}

/** A button of the card menu: closes the menu, then does its action. */
@Composable
private fun TvChoiceButton(action: MenuAction, icon: androidx.compose.ui.graphics.vector.ImageVector, close: () -> Unit) {
    androidx.tv.material3.Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = { close(); action.run() }, modifier = Modifier.fillMaxWidth()) {
        Icon(icon, contentDescription = null)
        androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
        Text(action.label)
    }
}

/**
 * Whether a page with a Continue Watching row can show: once the row has loaded (or after a few
 * seconds without an answer), so focus starts on the row instead of jumping there from the folders.
 */
@Composable
fun continueSettled(viewModel: MediaViewModel, page: Any?): Boolean {
    var waited by remember(page) { mutableStateOf(false) }
    LaunchedEffect(page) { delay(3_000); waited = true }
    return viewModel.continueReady || waited
}
