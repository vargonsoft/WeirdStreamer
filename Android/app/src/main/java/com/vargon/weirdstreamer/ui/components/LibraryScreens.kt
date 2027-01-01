package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vargon.weirdstreamer.LibraryReturn
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.CreditInfo
import com.vargon.weirdstreamer.api.models.LibraryEpisode
import com.vargon.weirdstreamer.api.models.LibraryFile
import com.vargon.weirdstreamer.api.models.LibrarySeason
import com.vargon.weirdstreamer.api.models.PlaylistTarget
import com.vargon.weirdstreamer.api.models.TitleDetail
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.PlaylistRemove
import kotlinx.coroutines.android.awaitFrame
import java.util.Locale

internal const val POSTER_COLUMNS = 6

/**
 * Library view: a movie or TV library as posters (sorted by title), with an Unmatched section
 * for files that weren't matched to a title.
 */
@Composable
fun LibraryScreen(viewModel: MediaViewModel, toolbarFocusRequester: FocusRequester, contentEntry: ContentEntry) {
    val listing = viewModel.libraryListing
    TvResumeDialog(viewModel) // held Continue Watching cards
    // Shown once its rows are there (at once when it's been shown before), so nothing moves under focus.
    val settled = continueSettled(viewModel, viewModel.currentLibraryId)
    when {
        listing == null && viewModel.libraryError != null -> CenteredMessage("Error: ${viewModel.libraryError}")
        listing == null || !settled -> CenteredMessage("Loading…")
        listing.titles.isEmpty() && listing.unmatched.isEmpty() ->
            CenteredMessage("Nothing matched yet. Titles appear here as they are looked up.")
        else -> {
            val firstRequester = remember { FocusRequester() }
            // Coming back from a title page, scroll to and re-focus the poster that was opened. This
            // lives in the view model because the grid leaves composition while the title is shown.
            // Focus last on one of the rows above goes back there instead.
            val toRows = remember(listing.libraryId) { viewModel.hasTopRows && viewModel.lastRow[viewModel.rowsPage] != null }
            val returnTo = remember(listing.libraryId) {
                viewModel.libraryReturn?.takeIf { it.libraryId == listing.libraryId && !toRows }
            }
            val hadContinue = remember(listing.libraryId) { viewModel.hasTopRows }
            val gridState = rememberLazyGridState(returnTo?.index ?: 0, returnTo?.offset ?: 0)
            val lastRequester = remember { FocusRequester() }
            val isTv = listing.libraryType == "tv"
            val hasContinue = viewModel.hasTopRows
            // Requesters of the composed tiles by key, for Down from the toolbar.
            val requesters = remember(listing.libraryId) { HashMap<Any, FocusRequester>() }
            DisposableEffect(contentEntry, listing.libraryId) {
                val focusTop = {
                    val key = gridState.topRowKey { it == UNMATCHED_HEADER }
                    key != null && runCatching { requesters[key]?.requestFocus() }.getOrNull() != null
                }
                contentEntry.focusTop = focusTop
                onDispose { if (contentEntry.focusTop === focusTop) contentEntry.focusTop = null }
            }

            LaunchedEffect(listing.libraryId) {
                if (viewModel.toolbarKeepsFocus) return@LaunchedEffect
                awaitFrame()
                val restored = returnTo != null && lastRequester.tryFocus()
                // Start on Continue Watching when there is one: it's the top row.
                if (!restored) repeat(3) {
                    if ((requesters[CONTINUE_START] ?: firstRequester).tryFocus()) return@LaunchedEffect
                    awaitFrame()
                }
            }
            // A card removed from Continue Watching took focus with it: onto the next, or the posters.
            LaunchedEffect(viewModel.continueRemovals) {
                if (viewModel.continueRemovals == 0 || viewModel.removedFromRow != null) return@LaunchedEffect
                awaitFrame()
                val onRow = hasContinue && runCatching { requesters[CONTINUE_ROW]?.requestFocus() }.getOrNull() != null
                if (!onRow) runCatching { firstRequester.requestFocus() }
            }
            // Continue Watching usually arrives just after the titles: show it and move onto it,
            // unless the user has already moved on or came back to a title.
            LaunchedEffect(listing.libraryId, hasContinue) {
                if (!hasContinue || hadContinue || returnTo != null || viewModel.toolbarKeepsFocus) return@LaunchedEffect
                if (gridState.firstVisibleItemIndex > 1) return@LaunchedEffect
                gridState.scrollToItem(0)
                awaitFrame()
                runCatching { requesters[CONTINUE_ROW]?.requestFocus() }
            }

            // The A–Z bar: the titles' letters (as the server sorts them, without "The"), then the
            // unmatched files'. Positions count titles, then unmatched files.
            val letters = remember(listing) {
                buildIndex(listing.titles.map { indexLabel(it.title, skipArticles = true) to 0 } +
                    listing.unmatched.map { indexLabel(it.name, skipArticles = true) to 1 },
                    { it.first }, { it.second })
            }
            val showBar = letters.size > 1
            val barRequester = remember { FocusRequester() }
            val scope = rememberCoroutineScope()
            val continueCount = if (hasContinue) 1 else 0
            fun lazyIndex(position: Int) =
                if (position < listing.titles.size) position + continueCount else position + continueCount + 1
            fun keyAt(position: Int): Any =
                if (position < listing.titles.size) listing.titles[position].let { "${it.kind}:${it.tmdbId}" }
                else "file:${listing.unmatched[position - listing.titles.size].path}"
            val focusedPosition = remember(listing.libraryId) { mutableIntStateOf(0) } // -1 on the rows above the posters
            var barFocused by remember { mutableStateOf(false) }
            var barLetter by remember(listing.libraryId) { mutableIntStateOf(0) }
            val scrollBefore = remember(listing.libraryId) { intArrayOf(0, 0) }
            // The focused title's letter, or with focus above the posters the one at the top of the screen
            val shownLetter by remember(letters, continueCount, focusedPosition) {
                derivedStateOf {
                    if (focusedPosition.intValue >= 0) return@derivedStateOf letters.entryFor(focusedPosition.intValue)
                    val first = gridState.firstVisibleItemIndex - continueCount
                    letters.entryFor(if (first > listing.titles.size) first - 1 else first.coerceAtLeast(0))
                }
            }

            /**
             * Moves focus exactly one row, staying in the same column, across from the titles to
             * the unmatched files too. Compose's own focus search can't be used here: when a held
             * key outruns the scroll, the next row isn't composed yet, and focus lands on some
             * other tile of it. Off the posters (the rows above them), it's left to Compose.
             */
            fun moveVertically(rows: Int): Boolean {
                val from = focusedPosition.intValue
                if (from < 0) return false
                val titles = listing.titles.size
                val inTitles = from < titles
                val start = if (inTitles) 0 else titles
                val size = if (inTitles) titles else listing.unmatched.size
                val place = from - start
                val column = place % POSTER_COLUMNS
                val target = place + rows * POSTER_COLUMNS
                val position = when {
                    target < 0 -> {
                        if (inTitles && hasContinue) {
                            // Up to the row just above, scrolled out of composition if need be.
                            if (requesters[CONTINUE_BOTTOM]?.tryFocus() != true) scope.launch {
                                gridState.scrollToItem(0)
                                awaitFrame()
                                requesters[CONTINUE_BOTTOM]?.tryFocus()
                            }
                            return true
                        }
                        if (inTitles) return false // the top row: the toolbar
                        minOf((titles - 1) / POSTER_COLUMNS * POSTER_COLUMNS + column, titles - 1)
                    }
                    target < size -> start + target
                    place / POSTER_COLUMNS != (size - 1) / POSTER_COLUMNS -> start + size - 1
                    inTitles && listing.unmatched.isNotEmpty() -> titles + minOf(column, listing.unmatched.lastIndex)
                    else -> return true // already on the last row
                }
                val key = keyAt(position)
                val focused = requesters[key]?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
                if (!focused && !gridState.isScrollInProgress) {
                    // Not composed and nothing in flight to bring it in: scroll to it.
                    scope.launch {
                        gridState.scrollToItem(lazyIndex(position))
                        awaitFrame()
                        runCatching { requesters[key]?.requestFocus() }
                    }
                }
                // While a scroll is still catching up, the key is dropped; the next repeat retries.
                return true
            }

            Row(Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(POSTER_COLUMNS),
                state = gridState,
                modifier = Modifier.weight(1f).fillMaxHeight().onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionDown -> moveVertically(1)
                        Key.DirectionUp -> moveVertically(-1)
                        else -> false
                    }
                },
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (hasContinue) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = CONTINUE_ROW) {
                        val continueRequester = remember { FocusRequester() }
                        val bottomRequester = remember { FocusRequester() }
                        val startRequester = remember { FocusRequester() }
                        DisposableEffect(Unit) {
                            requesters[CONTINUE_ROW] = continueRequester
                            requesters[CONTINUE_BOTTOM] = bottomRequester
                            requesters[CONTINUE_START] = startRequester
                            onDispose {
                                if (requesters[CONTINUE_ROW] === continueRequester) requesters.remove(CONTINUE_ROW)
                                if (requesters[CONTINUE_BOTTOM] === bottomRequester) requesters.remove(CONTINUE_BOTTOM)
                                if (requesters[CONTINUE_START] === startRequester) requesters.remove(CONTINUE_START)
                            }
                        }
                        // While these rows have focus, Up and Down are theirs (moveVertically).
                        Box(Modifier.onFocusChanged { if (it.hasFocus) focusedPosition.intValue = -1 }) {
                            TvContinueRow(viewModel, continueRequester, bottomRequester, up = toolbarFocusRequester,
                                onDown = { firstRequester.tryFocus() }, startRequester = startRequester)
                        }
                    }
                }
                itemsIndexed(listing.titles, key = { _, t -> "${t.kind}:${t.tmdbId}" }) { index, t ->
                    val key = "${t.kind}:${t.tmdbId}"
                    // A movie's place in it; a show's share of episodes watched.
                    val showPart = t.kind == "show" && t.watched > 0 && !t.allWatched
                    PosterTile(
                        title = t.title,
                        subtitle = listOfNotNull(t.year?.toString(),
                            if (showPart) "${t.watched} of ${t.fileCount} watched" else null).joinToString(" · "),
                        posterUrl = viewModel.serverUrl(t.poster),
                        placeholder = if (t.kind == "show") Icons.Default.Tv else Icons.Default.Movie,
                        progress = if (t.kind == "movie") t.progress.toFloat()
                            else if (showPart) t.watched.toFloat() / t.fileCount else 0f,
                        watched = t.allWatched,
                        onHold = { viewModel.openActions(t.title, posterActions(viewModel,
                            PlaylistTarget(library = listing.libraryId, kind = t.kind, tmdbId = t.tmdbId), t.title)) },
                        modifier = Modifier
                            .gridEdges(index, toolbarFocusRequester, firstRow = !hasContinue,
                                last = listing.titles.lastIndex, bar = barRequester.takeIf { showBar })
                            .onFocusChanged { if (it.hasFocus) { focusedPosition.intValue = index; viewModel.lastRow.remove(viewModel.rowsPage) } }
                            .registered(key, requesters)
                            .then(if (index == 0) Modifier.focusRequester(firstRequester) else Modifier)
                            .then(if (key == returnTo?.titleKey) Modifier.focusRequester(lastRequester) else Modifier),
                        onClick = {
                            viewModel.libraryReturn = LibraryReturn(listing.libraryId, key,
                                gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
                            viewModel.openLibraryTitle(t.kind, t.tmdbId)
                        }
                    )
                }
                if (listing.unmatched.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = UNMATCHED_HEADER) {
                        Text(
                            "Unmatched (${listing.unmatched.size})",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(top = 24.dp, bottom = 4.dp)
                        )
                    }
                    itemsIndexed(listing.unmatched, key = { _, f -> "file:${f.path}" }) { index, f ->
                        val playable = f.count == null
                        PosterTile(
                            title = f.name,
                            subtitle = if (playable) formatBytes(f.size) else "${f.count} files",
                            posterUrl = null,
                            placeholder = if (isTv) Icons.Default.Tv else Icons.Default.Movie,
                            progress = f.playback?.fraction(f.duration) ?: 0f,
                            watched = f.playback?.watched == true,
                            modifier = Modifier
                                .gridEdges(index, toolbarFocusRequester, firstRow = listing.titles.isEmpty() && !hasContinue,
                                    last = listing.unmatched.lastIndex, bar = barRequester.takeIf { showBar })
                                .onFocusChanged { if (it.hasFocus) { focusedPosition.intValue = listing.titles.size + index; viewModel.lastRow.remove(viewModel.rowsPage) } }
                                .registered("file:${f.path}", requesters)
                                .then(if (listing.titles.isEmpty() && index == 0) Modifier.focusRequester(firstRequester) else Modifier)
                                .then(if ("file:${f.path}" == returnTo?.titleKey) Modifier.focusRequester(lastRequester) else Modifier),
                            // Holding OK: My Playlist, and Fix (admins)
                            onHold = { viewModel.openActions(f.name, unmatchedActions(viewModel, f)) },
                            onClick = {
                                // Back from it (a show's folder, the player): the posters as they were, on this one
                                viewModel.libraryReturn = LibraryReturn(listing.libraryId, "file:${f.path}",
                                    gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
                                viewModel.openUnmatched(f)
                            }
                        )
                    }
                }
            }
            if (showBar) {
                TvIndexBar(
                    entries = letters,
                    current = if (barFocused) barLetter else shownLetter,
                    focusRequester = barRequester,
                    onFocused = {
                        barFocused = true
                        scrollBefore[0] = gridState.firstVisibleItemIndex
                        scrollBefore[1] = gridState.firstVisibleItemScrollOffset
                        barLetter = letters.entryFor(focusedPosition.intValue.coerceAtLeast(0))
                    },
                    onMove = { i ->
                        barLetter = i
                        scope.launch { gridState.scrollToItem(lazyIndex(letters[i].position)) }
                    },
                    onPick = { i ->
                        val key = keyAt(letters[i].position)
                        scope.launch {
                            if (requesters[key] == null) gridState.scrollToItem(lazyIndex(letters[i].position))
                            awaitFrame()
                            runCatching { requesters[key]?.requestFocus() }
                        }
                    },
                    onLeave = {
                        // Back to the card it came from in the rows above, or the title
                        val key = if (focusedPosition.intValue < 0 && hasContinue) CONTINUE_START else keyAt(focusedPosition.intValue.coerceAtLeast(0))
                        scope.launch {
                            gridState.scrollToItem(scrollBefore[0], scrollBefore[1])
                            awaitFrame()
                            runCatching { requesters[key]?.requestFocus() }
                        }
                    },
                    modifier = Modifier
                        .padding(start = 4.dp, top = 8.dp, bottom = 8.dp)
                        .onFocusChanged { if (!it.hasFocus) barFocused = false }
                )
            }
            }
        }
    }
}

private const val UNMATCHED_HEADER = "unmatched-header"
private const val CONTINUE_ROW = "continue-row"
private const val CONTINUE_START = "continue-start" // the one focus was last on, for coming back
private const val CONTINUE_BOTTOM = "continue-bottom" // the lower of the rows (Recently Added), for Up

/** Attaches a focus requester recorded in [requesters] under [key] while the item is composed. */
@Composable
private fun Modifier.registered(key: Any, requesters: HashMap<Any, FocusRequester>): Modifier {
    val requester = remember { FocusRequester() }
    DisposableEffect(key) {
        requesters[key] = requester
        onDispose { if (requesters[key] === requester) requesters.remove(key) }
    }
    return focusRequester(requester)
}

/**
 * Left from the first column and up from the first row go to the toolbar, as in folders view;
 * right from a row's last poster (of [last] + 1) goes to the A–Z [bar], when there is one.
 */
private fun Modifier.gridEdges(index: Int, toolbar: FocusRequester, firstRow: Boolean = true,
                               last: Int = -1, bar: FocusRequester? = null): Modifier {
    val isFirstColumn = index % POSTER_COLUMNS == 0
    val isFirstRow = firstRow && index < POSTER_COLUMNS
    val isRowEnd = bar != null && (index % POSTER_COLUMNS == POSTER_COLUMNS - 1 || index == last)
    if (!isFirstColumn && !isFirstRow && !isRowEnd) return this
    return focusProperties {
        if (isFirstColumn) left = toolbar
        if (isFirstRow) up = toolbar
        if (isRowEnd) right = bar!!
    }
}

/**
 * While anything in it has focus, scrolls this whole element into view with [margin] around it, for
 * a focused tile's growth and outline.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.wholeInView(margin: Dp = 16.dp): Modifier {
    val scope = rememberCoroutineScope()
    val requester = remember { BringIntoViewRequester() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val marginPx = with(LocalDensity.current) { margin.toPx() }
    return this
        .bringIntoViewRequester(requester)
        .onSizeChanged { size = it }
        .onFocusChanged {
            if (it.hasFocus) scope.launch {
                requester.bringIntoView(Rect(0f, -marginPx, size.width.toFloat(), size.height + marginPx))
            }
        }
}

/** A movie-poster-shaped (2:3) tile, so posters aren't cropped to squares. */
@Composable
fun PosterTile(
    title: String,
    subtitle: String?,
    posterUrl: String?,
    placeholder: ImageVector,
    modifier: Modifier = Modifier,
    progress: Float = 0f,
    watched: Boolean = false,
    onHold: (() -> Unit)? = null,
    dimmed: Boolean = false, // a collection's film the library doesn't have: focusable, opens nothing
    collage: List<String>? = null, // a made collection's: up to four posters instead of one
    onClick: () -> Unit
) {
    Column(modifier = modifier.fillMaxWidth().then(if (dimmed) Modifier.alpha(0.4f) else Modifier)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .onHoldOk(onHold)
                .tvClickable(shape = MaterialTheme.shapes.medium, focusedScale = 1.06f, borderWidth = 3.dp, onClick = onClick)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Icon(placeholder, contentDescription = null, modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
            if (collage != null) {
                Collage(collage, Modifier.fillMaxSize())
            } else if (posterUrl != null) {
                RemoteImage(posterUrl, Modifier.fillMaxSize())
            }
            WatchProgressOverlay(progress, watched, barHeight = 5.dp, badgeSize = 28.dp)
        }
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrEmpty()) {
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * A title page: poster on the left with title, details, synopsis and credits beside it over the
 * dimmed backdrop; then the files (movies) or seasons and episodes (TV), each with a Play button.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TitleScreen(viewModel: MediaViewModel, title: TitleDetail) {
    TitleThemeMusic(viewModel, title)
    val playRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // A frame later: focus moving onto a cast photo partly off screen scrolls just to it first, and
    // the later scroll takes over (the other way round, that one would stop this one short).
    val scrollToTop: () -> Unit = { scope.launch { awaitFrame(); listState.animateScrollToItem(0) } }
    LaunchedEffect(title.kind, title.tmdbId) {
        awaitFrame()
        runCatching { playRequester.requestFocus() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Scroll only as far as needed to show the focused item, so the hero stays on screen
        // instead of the TV default of pinning focus a third of the way down.
        CompositionLocalProvider(LocalBringIntoViewSpec provides MinimalBringIntoView) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Movie libraries list files, also for a title matched to a TV show (a TV movie).
                if (title.kind == "movie" || !title.files.isNullOrEmpty()) {
                    // The files sit in the hero's right column so the whole page fits on screen.
                    val files = title.files.orEmpty()
                    item(key = "hero") {
                        TitleHero(viewModel, title, onCastFocused = scrollToTop) {
                            FileRow(viewModel, files, files, playRequester, Modifier.padding(top = 16.dp), thumbnailWidth = 220.dp)
                        }
                    }
                    extrasSection(viewModel, title, canFix = false)
                } else {
                    item(key = "hero") { TitleHero(viewModel, title, onCastFocused = scrollToTop) }
                    // Bring the whole hero back whenever focus reaches the season picker or the cast,
                    // instead of scrolling only as far as the focused row.
                    showSections(viewModel, title, playRequester)
                }
            }
        }
    }
}

/** A title's dimmed backdrop, drawn by the browser behind the whole screen, header included. */
@Composable
fun TitleBackdrop(viewModel: MediaViewModel, title: TitleDetail) {
    val backdrop = viewModel.serverUrl(title.backdrop) ?: return
    RemoteImage(backdrop, Modifier.fillMaxSize(), alpha = 0.22f)
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
    )
}

@OptIn(ExperimentalFoundationApi::class)
internal val MinimalBringIntoView = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val trailing = offset + size
        return when {
            offset >= 0 && trailing <= containerSize -> 0f // already fully visible
            offset < 0 && trailing > containerSize -> 0f   // bigger than the screen
            offset < 0 -> offset
            else -> trailing - containerSize
        }
    }
}

@Composable
private fun TitleHero(
    viewModel: MediaViewModel,
    title: TitleDetail,
    onCastFocused: () -> Unit = {},
    below: @Composable () -> Unit = {}
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.width(160.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Icon(if (title.kind == "show") Icons.Default.Tv else Icons.Default.Movie, contentDescription = null,
                modifier = Modifier.size(64.dp))
            viewModel.serverUrl(title.poster)?.let { RemoteImage(it, Modifier.fillMaxSize()) }
        }
        // A movie with several files (versions, editions) marks them all at once; each file has its own too.
        val files = title.files.orEmpty()
        if (files.size > 1) TvWatchedButton(viewModel, files, label = "Mark All Watched", modifier = Modifier.fillMaxWidth())
        // The whole title's match, through its first file (which every file of it follows)
        titleFixFile(title)?.let { f ->
            if (viewModel.canFixMatches) TvSecondaryButton(onClick = { viewModel.openMatch(f.path, false, title.title, wholeTitle = true) },
                modifier = Modifier.fillMaxWidth()) { Text("Fix match") }
        }
        // Admins add a movie library's title to their collections
        if (viewModel.canEditCollections) {
            var adding by remember { mutableStateOf(false) }
            TvSecondaryButton(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) { Text("Add to collection") }
            if (adding) TvAddToCollectionDialog(viewModel, com.vargon.weirdstreamer.api.models.CollectionTitle(title.kind, title.tmdbId),
                title.title, onDismiss = { adding = false })
        }
        }
        Spacer(Modifier.width(28.dp))
        // The screen header already shows the title, so the hero starts with the details.
        Column(modifier = Modifier.weight(1f)) {
            val facts = listOfNotNull(
                title.year?.toString(),
                title.runtime?.takeIf { it > 0 }?.let { "$it min" },
                title.genres?.takeIf { it.isNotEmpty() }?.joinToString(", ")
            )
            if (facts.isNotEmpty()) {
                Text(facts.joinToString(" · "), style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            title.tagline?.takeIf { it.isNotEmpty() }?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge, fontStyle = FontStyle.Italic, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            }
            title.overview?.takeIf { it.isNotEmpty() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp))
            }
            val people = if (title.kind == "show") title.creators else title.directors
            people?.takeIf { it.isNotEmpty() }?.let {
                val label = when {
                    title.kind == "show" -> "Created by"
                    it.size > 1 -> "Directors"
                    else -> "Director"
                }
                CreditLine(label, it)
            }
            title.cast?.takeIf { it.isNotEmpty() }?.let { CastRow(viewModel, it, onFocused = onCastFocused) { id -> titleScenes(viewModel, title, id) } }
            below()
        }
    }
}

@Composable
internal fun CreditLine(label: String, people: List<CreditInfo>) {
    Row(modifier = Modifier.padding(top = 6.dp)) {
        Text("$label ", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
        Text(people.joinToString(", ") { it.name }, style = MaterialTheme.typography.bodyMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** People as a row of faces; OK opens one's window, with [scenesOf] them. */
@Composable
internal fun CastRow(viewModel: MediaViewModel, cast: List<CreditInfo>, firstRequester: FocusRequester? = null, onFocused: () -> Unit = {},
                     scenesOf: suspend (Int) -> PersonScenes?) {
    // Focusable so the whole cast can be scrolled through with the D-pad; OK opens a person's window.
    var hadFocus by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<CreditInfo?>(null) }
    var scenes by remember { mutableStateOf<PersonScenes?>(null) } // theirs in the video, read before it opens
    val scope = rememberCoroutineScope()
    opened?.let { TvPersonDialog(viewModel, it, scenes, onDismiss = { opened = null }) }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(horizontal = FocusBleed, vertical = 6.dp),
        modifier = Modifier
            .padding(top = 8.dp)
            .focusBleed()
            .onFocusChanged {
                if (it.hasFocus && !hadFocus) onFocused()
                hadFocus = it.hasFocus
            }
    ) {
        itemsIndexed(cast, key = { i, person -> "$i:${person.tmdbId}" }) { i, person ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(120.dp)
                    .then(if (i == 0 && firstRequester != null) Modifier.focusRequester(firstRequester) else Modifier)
                    .tvClickable(shape = MaterialTheme.shapes.medium, focusedScale = 1.05f, borderWidth = 2.dp, onClick = { scope.launch { scenes = scenesOf(person.tmdbId); opened = person } })
                    .padding(6.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Text(person.name.take(1), style = MaterialTheme.typography.titleLarge)
                    viewModel.serverUrl(person.profile)?.let { RemoteImage(it, Modifier.fillMaxSize()) }
                }
                // Names and roles wrap instead of being cut off.
                Text(person.name, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp))
                person.character?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * A title's files, one per row: the video thumbnail (which plays it) with the full file name, its
 * size and a Play button to the right.
 */
@OptIn(ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FileRow(
    viewModel: MediaViewModel,
    files: List<LibraryFile>,
    queue: List<LibraryFile>,
    firstRequester: FocusRequester?,
    modifier: Modifier = Modifier,
    thumbnailWidth: Dp = 200.dp,
    canFix: Boolean = true
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        files.forEachIndexed { index, file ->
            // With any of its buttons focused, the whole row shows: the page otherwise scrolls only
            // as far as the focused button, leaving the taller thumbnail beside it cut off.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.wholeInView()
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .width(thumbnailWidth)
                        .aspectRatio(16f / 9f)
                        .tvClickable(shape = MaterialTheme.shapes.medium, focusedScale = 1.05f, borderWidth = 3.dp,
                            onClick = { viewModel.playLibraryFile(file, queue) })
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Icon(Icons.Default.Movie, contentDescription = null, modifier = Modifier.size(40.dp))
                    viewModel.serverUrl(file.thumbnailUrl)?.let { RemoteImage(it, Modifier.fillMaxSize()) }
                    PlaybackOverlay(file.playback, file.duration, barHeight = 5.dp, badgeSize = 26.dp)
                }
                Spacer(Modifier.width(18.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    file.match?.let { m ->
                        Text(m.title + (m.year?.let { " ($it)" } ?: ""), style = MaterialTheme.typography.titleSmall)
                    }
                    Text(file.name, style = MaterialTheme.typography.bodyMedium) // the whole name, wrapped
                    file.format?.takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    formatBytes(file.size).takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    timeLeftText(file.playback, file.duration)?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
                    }
                    // Play (an icon), or Resume with where it picks up; Play from start; Mark watched.
                    // They wrap: beside a poster, a long resume time leaves no room for all of them.
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val resumeAt = file.playback?.resumeAt ?: 0.0
                        Button(shape = tvButtonShape(), colors = tvButtonColors(),
                            onClick = { viewModel.playLibraryFile(file, queue) },
                            modifier = if (index == 0 && firstRequester != null) Modifier.focusRequester(firstRequester) else Modifier
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = if (resumeAt > 0) null else "Play")
                            if (resumeAt > 0) {
                                Spacer(Modifier.width(6.dp))
                                Text("Resume ${clockText(resumeAt)}")
                            }
                        }
                        if (resumeAt > 0) {
                            Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = { viewModel.playLibraryFile(file, queue, fromStart = true) }) {
                                Icon(Icons.Default.Replay, contentDescription = "Play from start")
                            }
                        }
                        TvWatchedButton(viewModel, listOf(file))
                        val listed = file.path in viewModel.playlistPaths
                        val toggle = playlistAction(viewModel, file.path)
                        Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = toggle.run) {
                            Icon(if (listed) Icons.Default.PlaylistRemove else Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = toggle.label)
                        }
                        Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = slideshowAction(viewModel, file.path, file.name).run) {
                            Icon(SlideshowIcon, contentDescription = "Add to slideshow")
                        }
                        if (canFix && viewModel.canFixMatches) {
                            Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = { viewModel.openMatch(file.path, false, file.name) }) {
                                Icon(Icons.Default.Edit, contentDescription = "Fix match")
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A title's extras by group, those in none first; OK on a group's name opens or closes it. A movie's follow its match. */
private fun androidx.compose.foundation.lazy.LazyListScope.extrasSection(viewModel: MediaViewModel, title: TitleDetail, canFix: Boolean) {
    val groups = title.extraGroups
    if (groups.isEmpty()) return
    item(key = "extras-header") { Text("Extras (${title.otherFiles.orEmpty().size})", style = MaterialTheme.typography.titleLarge) }
    groups.forEach { (name, files) ->
        val open = viewModel.extrasOpen(title, name)
        if (name.isNotEmpty()) item(key = "extras:$name") {
            TvSecondaryButton(onClick = { viewModel.toggleExtras(title, name) }) {
                Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = if (open) "Close" else "Open")
                Spacer(Modifier.width(8.dp))
                Text("$name (${files.size})")
            }
        }
        if (open) items(files.size, key = { "extra:" + files[it].path }) { FileRow(viewModel, listOf(files[it]), files, null, canFix = canFix) }
    }
}

/** TV: a season picker, the season's episodes, and its extras. */
private fun androidx.compose.foundation.lazy.LazyListScope.showSections(
    viewModel: MediaViewModel,
    title: TitleDetail,
    playRequester: FocusRequester
) {
    val seasons = title.seasons.orEmpty()
    if (seasons.isEmpty()) {
        item(key = "no-episodes") { Text("No episodes found.", color = Color.Gray) }
    } else {
        item(key = "seasons") {
            SeasonsAndEpisodes(viewModel, title, playRequester)
        }
    }
    extrasSection(viewModel, title, canFix = true)
}

@Composable
private fun SeasonsAndEpisodes(
    viewModel: MediaViewModel,
    title: TitleDetail,
    playRequester: FocusRequester
) {
    val seasons = title.seasons.orEmpty()
    // Start on the episode Jump to Episode opened it for; else where the show picks up: the latest
    // episode played if unfinished, else the next (back from the player, the one just played counts as
    // the latest); else the first season.
    val pick = remember(title) { episodeAt(seasons, viewModel.takeTitleFocus()) ?: upNext(seasons, viewModel.lastPlayedFile) }
    var selected by rememberSaveable(title.tmdbId) { mutableIntStateOf(pick?.first ?: 0) }
    val season = seasons[selected.coerceIn(seasons.indices)]
    val queue = remember(season) { season.episodes.flatMap { it.files } }
    var castOf by remember(title.tmdbId) { mutableStateOf<LibraryEpisode?>(null) }
    castOf?.let { TvEpisodeCastDialog(viewModel, it, queue, onDismiss = { castOf = null }) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val pickerRequester = remember { FocusRequester() }
        // The watched buttons on their own line above the seasons, so they're easy to find (at the
        // end of the season row, many seasons pushed them off screen); with either row focused,
        // both rows show.
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.wholeInView()) {
            // Each row's buttons share the tallest one's height (a named season's label has two lines).
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                TvWatchedButton(viewModel, season.episodes.flatMap { it.files }, label = season.name, season = season,
                    modifier = Modifier.fillMaxHeight())
                TvWatchedButton(viewModel, seasons.flatMap { s -> s.episodes.flatMap { it.files } }, label = "Whole show",
                    modifier = Modifier.fillMaxHeight())
                Button(shape = tvButtonShape(), colors = tvButtonColors(), modifier = Modifier.fillMaxHeight(),
                    onClick = { viewModel.openActions(title.title, showActions(viewModel, viewModel.currentLibraryId, title.tmdbId, season, title.title)) }) {
                    Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("My Playlist")
                    }
                }
                // The players skip this show's intros and credits by themselves (for this user).
                Button(shape = tvButtonShape(), colors = tvButtonColors(), modifier = Modifier.fillMaxHeight(),
                    onClick = { viewModel.setAutoSkip(title.tmdbId, !title.autoSkip) }) {
                    Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (title.autoSkip) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                            contentDescription = if (title.autoSkip) "Auto Skip on" else "Auto Skip off")
                        Spacer(Modifier.width(6.dp))
                        Text("Auto Skip")
                    }
                }
            }
            // A scrolling Row rather than a LazyRow, so its buttons can share a height (seasons are few).
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.focusBleed().horizontalScroll(rememberScrollState())
                    .padding(horizontal = FocusBleed).height(IntrinsicSize.Min)
            ) {
                seasons.forEachIndexed { index, s ->
                    val isSelected = index == selected
                    Button(shape = tvButtonShape(), 
                        onClick = { selected = index },
                        modifier = Modifier.fillMaxHeight().then(if (isSelected) Modifier.focusRequester(pickerRequester) else Modifier),
                        // The others outlined, as the phone's are (its chips' outlineVariant is the palette's raised color)
                        border = if (isSelected) ButtonDefaults.border() else ButtonDefaults.border(
                            border = Border(BorderStroke(1.dp, MaterialTheme.colorScheme.borderVariant), shape = AppButtonShape)
                        ),
                        // The season shown: a button among plain labels (themed buttons, as on the web),
                        // or in the primary color.
                        colors = when {
                            hasThemedButtons && isSelected -> tvButtonColors()
                            hasThemedButtons -> tvButtonColors(containerColor = Color.Transparent)
                            isSelected -> tvButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                            else -> tvButtonColors()
                        }
                    ) {
                        // Episodes watched (any of an episode's files), as a ring after the name.
                        val watched = s.episodes.count { e -> e.files.any { it.playback?.watched == true } }
                        // Centered in the height the row gives it (the Button's own row keeps to the top).
                        Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                            SeasonLabel(s, s.name)
                            Spacer(Modifier.width(10.dp))
                            SeasonProgressRing(if (s.episodes.isEmpty()) 0f else watched.toFloat() / s.episodes.size,
                                androidx.tv.material3.LocalContentColor.current, size = 20.dp)
                        }
                    }
                }
            }
            Text(episodeCountText(season.episodes.size), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
        }
        // The episode focus starts on (and Down from the seasons reaches): where this season picks up.
        val focusIndex = (if (selected == pick?.first) pick.second else upNext(listOf(season), null)?.second) ?: 0
        season.episodes.forEachIndexed { index, episode ->
            // Up from the first episode goes to the season picker (Compose's own search can pick the
            // cast instead, since the full-width row lines up with it too). Focused, the whole row
            // shows with its outline (the page's last otherwise stops flush with the bottom edge).
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.wholeInView()) {
                Box(Modifier.weight(1f)) {
                    EpisodeRow(viewModel, episode, queue, if (index == focusIndex) playRequester else null,
                        up = if (index == 0) pickerRequester else null)
                }
                // Selecting the row resumes; these start over and mark it watched.
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 12.dp)) {
                    val first = episode.files.firstOrNull()
                    if (first != null && (first.playback?.resumeAt ?: 0.0) > 0) {
                        Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = { viewModel.playLibraryFile(first, queue, fromStart = true) }) {
                            Icon(Icons.Default.Replay, contentDescription = "Play from start")
                        }
                    }
                    TvWatchedButton(viewModel, episode.files, iconOnly = true)
                    Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = { castOf = episode }) {
                        Icon(Icons.Default.Groups, contentDescription = "Cast")
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeRow(
    viewModel: MediaViewModel,
    episode: LibraryEpisode,
    queue: List<LibraryFile>,
    requester: FocusRequester?,
    up: FocusRequester? = null
) {
    val first = episode.files.firstOrNull() ?: return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
            .then(if (up != null) Modifier.focusProperties { this.up = up } else Modifier)
            // Holding OK: My Playlist, and Fix its episode or match (admins)
            .onHoldOk { viewModel.openActions(String.format(Locale.US, "S%02dE%02d · %s", episode.season, episode.episode, episode.title), buildList {
                add(playlistAction(viewModel, first.path))
                add(slideshowAction(viewModel, first.path, first.name))
                if (viewModel.canFixMatches) add(MenuAction("Fix match") { viewModel.openMatch(first.path, false, first.name) })
            }) }
            .tvClickable(shape = MaterialTheme.shapes.medium, focusedScale = 1.02f, borderWidth = 2.dp,
                onClick = { viewModel.playLibraryFile(first, queue) })
            .padding(8.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .width(200.dp)
                .aspectRatio(16f / 9f)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(36.dp))
            (viewModel.serverUrl(episode.still) ?: viewModel.serverUrl(first.thumbnailUrl))?.let {
                RemoteImage(it, Modifier.fillMaxSize())
            }
            PlaybackOverlay(first.playback, first.duration, barHeight = 5.dp, badgeSize = 24.dp)
        }
        Spacer(Modifier.width(20.dp))
        Column(modifier = Modifier.weight(1f)) {
            // The file (or files) on disk, then a blank line, then the episode it shows as.
            Text(episode.files.joinToString("\n") { it.name }, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(14.dp))
            Text(
                String.format(Locale.US, "S%02dE%02d · %s", episode.season, episode.episode, episode.title),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            // Its files' formats, between its title and its date and length
            episode.files.mapNotNull { it.format?.takeIf { f -> f.isNotEmpty() } }.distinct().forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            val meta = listOfNotNull(episode.airDate, episode.runtime?.takeIf { it > 0 }?.let { "$it min" },
                episode.files.takeIf { it.size > 1 }?.let { "${it.size} files" })
            if (meta.isNotEmpty()) {
                Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            episode.overview?.takeIf { it.isNotEmpty() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp))
            }
            first.playback?.resumeAt?.takeIf { it > 0 }?.let {
                Text("Resumes at ${clockText(it)}" + (timeLeftText(first.playback, first.duration)?.let { l -> " · $l" } ?: ""),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/**
 * Marks [files] watched, or unwatched when they all are: an icon, with a [label] ("Season",
 * "Show") where buttons for different groups sit side by side.
 */
@Composable
private fun TvWatchedButton(viewModel: MediaViewModel, files: List<LibraryFile>, label: String? = null, iconOnly: Boolean = false,
                            season: LibrarySeason? = null, modifier: Modifier = Modifier) {
    if (files.isEmpty()) return
    val watched = files.all { it.playback?.watched == true }
    // A check: solid once watched, dimmed until then (button colors alone don't tell them apart).
    Button(shape = tvButtonShape(), colors = tvButtonColors(), modifier = modifier,
        onClick = { viewModel.setWatched(files.map { it.path }, !watched) }) {
        // Centered in the height a row may give it (the Button's own row keeps to the top).
        Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CheckCircle, contentDescription = if (watched) "Mark unwatched" else "Mark watched",
                modifier = Modifier.alpha(if (watched) 1f else 0.35f))
            if (!iconOnly && label != null) {
                Spacer(Modifier.width(6.dp))
                if (season != null) SeasonLabel(season, label) else Text(label)
            }
        }
    }
}

/** A season's label, with "Season N" small above it when the season has a name of its own ("Signs and Portents"). */
@Composable
private fun SeasonLabel(season: LibrarySeason, label: String) {
    val number = "Season ${season.season}"
    if (season.season > 0 && !season.name.equals(number, ignoreCase = true)) {
        Column {
            Text(number, style = MaterialTheme.typography.labelSmall)
            Text(label)
        }
    } else Text(label)
}

@Composable
internal fun RemoteImage(url: String, modifier: Modifier, alpha: Float = 1f) {
    val context = LocalContext.current
    val request = remember(url) { ImageRequest.Builder(context).data(url).crossfade(false).build() }
    AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, alpha = alpha, modifier = modifier)
}

@Composable
private fun CenteredMessage(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleLarge)
    }
}

internal fun formatBytes(size: Long): String {
    if (size <= 0) return ""
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    val group = (Math.log10(size.toDouble()) / Math.log10(1024.0)).toInt().coerceIn(0, units.size - 1)
    return String.format(Locale.US, "%.1f %s", size / Math.pow(1024.0, group.toDouble()), units[group])
}

/** TV Collection view: a movie library's TMDB collections (film series) as posters, by name. */
@Composable
fun TvCollectionsScreen(viewModel: MediaViewModel, toolbarFocusRequester: FocusRequester, contentEntry: ContentEntry) {
    val listing = viewModel.libraryListing
    val collections = listing?.collections.orEmpty()
    when {
        listing == null && viewModel.libraryError != null -> CenteredMessage("Error: ${viewModel.libraryError}")
        listing == null -> CenteredMessage("Loading…")
        collections.isEmpty() -> CenteredMessage("No movies in collections yet. Collections appear here as movies are looked up.")
        else -> {
            // Back from a collection focuses the one opened
            val returnTo = remember(listing.libraryId) { viewModel.collectionReturn }
            val start = collections.indexOfFirst { it.id == returnTo }.coerceAtLeast(0)
            val gridState = rememberLazyGridState(start)
            val first = remember { FocusRequester() }
            DisposableEffect(contentEntry) {
                val focusTop = { first.tryFocus() }
                contentEntry.focusTop = focusTop
                onDispose { if (contentEntry.focusTop === focusTop) contentEntry.focusTop = null }
            }
            LaunchedEffect(listing.libraryId) {
                if (viewModel.toolbarKeepsFocus) return@LaunchedEffect
                awaitFrame()
                runCatching { first.requestFocus() }
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(POSTER_COLUMNS),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                itemsIndexed(collections, key = { _, c -> c.id }) { i, c ->
                    PosterTile(
                        title = c.name,
                        subtitle = collectionCount(c.count, c.total),
                        posterUrl = viewModel.serverUrl(c.poster),
                        placeholder = Icons.Default.Movie,
                        modifier = Modifier
                            .then(if (i == start) Modifier.focusRequester(first) else Modifier)
                            .then(if (i < POSTER_COLUMNS) Modifier.focusProperties { up = toolbarFocusRequester } else Modifier),
                    ) {
                        viewModel.collectionReturn = c.id
                        viewModel.openLibraryCollection(c.id)
                    }
                }
            }
        }
    }
}

/**
 * TV collection page: its name, how many of its films the library has and its overview, then every
 * film by release date; those the library doesn't have are dimmed and open nothing.
 */
@Composable
fun TvCollectionScreen(viewModel: MediaViewModel, collection: com.vargon.weirdstreamer.api.models.CollectionDetail,
                       toolbarFocusRequester: FocusRequester, contentEntry: ContentEntry) {
    val have = collection.parts.count { !it.missing }
    // Back from a title focuses the one opened, else the first the library has
    val start = remember(collection.id) {
        collection.parts.indexOfFirst { it.tmdbId == viewModel.collectionTitleReturn }.takeIf { it >= 0 }
            ?: collection.parts.indexOfFirst { !it.missing }.coerceAtLeast(0)
    }
    val first = remember { FocusRequester() }
    val gridState = rememberLazyGridState(if (start >= POSTER_COLUMNS) start + 1 else 0)
    DisposableEffect(contentEntry) {
        val focusTop = { first.tryFocus() }
        contentEntry.focusTop = focusTop
        onDispose { if (contentEntry.focusTop === focusTop) contentEntry.focusTop = null }
    }
    LaunchedEffect(collection.id) {
        awaitFrame()
        runCatching { first.requestFocus() }
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(POSTER_COLUMNS),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "head") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("$have of ${collectionCount(collection.parts.size)} in this library", style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                collection.overview?.takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        itemsIndexed(collection.parts, key = { _, t -> t.tmdbId }) { i, t ->
            PosterTile(
                title = t.title,
                subtitle = if (t.missing) listOfNotNull(t.year?.toString(), "Missing").joinToString(" · ") else t.year?.toString(),
                posterUrl = viewModel.serverUrl(t.poster),
                placeholder = Icons.Default.Movie,
                progress = t.progress.toFloat(),
                watched = t.allWatched,
                dimmed = t.missing,
                modifier = Modifier
                    .then(if (i == start) Modifier.focusRequester(first) else Modifier)
                    .then(if (i < POSTER_COLUMNS) Modifier.focusProperties { up = toolbarFocusRequester } else Modifier),
            ) {
                if (!t.missing) {
                    viewModel.collectionTitleReturn = t.tmdbId
                    viewModel.openLibraryTitle(t.kind, t.tmdbId)
                }
            }
        }
    }
}
