package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.vargon.weirdstreamer.MediaViewModel
import kotlinx.coroutines.launch
import com.vargon.weirdstreamer.api.models.CreditInfo

/**
 * The TV's person window (PersonDialogs.kt has the phone's): the photo and details with the
 * biography beside them, their titles in this library as posters (OK opens one), then their
 * filmography as rows (those in the library open too). Back closes it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvPersonDialog(viewModel: MediaViewModel, cast: CreditInfo, scenes: PersonScenes? = null, onDismiss: () -> Unit) {
    val (person, error) = rememberPerson(viewModel, cast.tmdbId, scenes?.libraryId)
    // Their scenes in a video come first. From a player, titles open where its library shows title pages.
    val starts = scenes?.starts.orEmpty()
    val opens = scenes?.libraryId == null || scenes.openTitle != null
    val first = remember { FocusRequester() }
    // The scene and the poster last focused, which Up from below goes back to. The list scrolls a row away
    // once focus is below it, and Up alone can't reach a row that isn't there: goUp brings it back first.
    val sceneFocus = remember { FocusRequester() }
    val posterFocus = remember { FocusRequester() }
    var scene by remember { mutableStateOf(0) }
    var poster by remember { mutableStateOf(0) }
    val sceneRow = androidx.compose.foundation.lazy.rememberLazyListState()
    val posterRow = androidx.compose.foundation.lazy.rememberLazyListState()
    fun open(kind: String, id: Int) { onDismiss(); scenes?.openTitle?.invoke(kind, id) ?: viewModel.openLibraryTitle(kind, id) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // With focus on the scenes or posters, the list scrolls to their heading (below). The scroll that brings
    // what's focused into view would stop that one partway, the heading out of sight: it leaves these rows alone.
    val intoView = LocalBringIntoViewSpec.current
    val onRow = remember { BooleanArray(2) } // focus is on the scenes, on the posters
    val listIntoView = remember(intoView) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) =
                if (onRow[0] || onRow[1]) 0f else intoView.calculateScrollDistance(offset, size, containerSize)
        }
    }
    val postersAt = if (starts.isEmpty()) 0 else 2
    fun goUp(item: Int, focus: FocusRequester) {
        scope.launch {
            list.scrollToItem(item)
            kotlinx.coroutines.android.awaitFrame()
            runCatching { focus.requestFocus() }
        }
    }
    LaunchedEffect(person != null) {
        if (person == null) return@LaunchedEffect
        runCatching { first.requestFocus() }
        kotlinx.coroutines.android.awaitFrame()
        list.scrollToItem(0) // the heading over the first posters shows too
    }
    TvDialogFrame(cast.name, onDismiss, width = 1040) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Box(Modifier.width(100.dp).height(150.dp).clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))) {
                (viewModel.serverUrl(person?.photo) ?: viewModel.serverUrl(cast.profile))?.let { RemoteImage(it, Modifier.fillMaxSize()) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                person?.let { p ->
                    personFacts(p).forEach { (label, text) -> Text("$label: $text", style = MaterialTheme.typography.bodyMedium) }
                    p.biography?.takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                }
                if (person == null) Text(error?.let { "Couldn't load details: $it" } ?: "Loading…")
            }
        }
        val p = person ?: return@TvDialogFrame
        CompositionLocalProvider(LocalBringIntoViewSpec provides listIntoView) {
        LazyColumn(Modifier.heightIn(max = 520.dp), state = list) {
            if (scenes != null && starts.isNotEmpty()) {
                item(key = "scenes-head") { TvSectionTitle("${scenes.heading} (${starts.size})") }
                item(key = "scenes") { CompositionLocalProvider(LocalBringIntoViewSpec provides intoView) {
                    LazyRow(state = sceneRow, horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = FocusBleed, vertical = 8.dp),
                        modifier = Modifier.focusBleed().onFocusChanged {
                            onRow[0] = it.hasFocus
                            if (it.hasFocus) scope.launch { list.animateScrollToItem(0) }
                        }) {
                        itemsIndexed(starts, key = { _, at -> at }) { i, at ->
                            SceneTile(viewModel, scenes, at, 168, Modifier
                                .then(if (i == 0) Modifier.focusRequester(first) else Modifier)
                                .then(if (i == scene) Modifier.focusRequester(sceneFocus) else Modifier)
                                .onFocusChanged { if (it.isFocused) scene = i }
                                .tvClickable(shape = RoundedCornerShape(8.dp), focusedScale = 1.05f, borderWidth = 2.dp,
                                    onClick = { onDismiss(); scenes.play(at) }).padding(4.dp)) { Text(it, style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                } }
            }
            if (p.inLibrary.isNotEmpty() && opens) {
                item(key = "lib-head") {
                    TvSectionTitle("In ${viewModel.libraryListing?.libraryName?.takeIf { scenes?.libraryId == null } ?: "this library"} (${p.inLibrary.size})")
                }
                item(key = "lib") {
                    CompositionLocalProvider(LocalBringIntoViewSpec provides intoView) {
                        // Room around the posters for the focused one's frame (as the cast row); with
                        // focus on them, the list is back at its top, their heading shown
                        LazyRow(state = posterRow, horizontalArrangement = Arrangement.spacedBy(14.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = FocusBleed, vertical = 10.dp),
                            modifier = Modifier.focusBleed().onFocusChanged {
                                onRow[1] = it.hasFocus
                                if (it.hasFocus) scope.launch { list.animateScrollToItem(postersAt) }
                            }.then(if (starts.isEmpty()) Modifier else Modifier.onUp { goUp(0, sceneFocus) })) {
                            itemsIndexed(p.inLibrary, key = { _, t -> "${t.kind}:${t.tmdbId}" }) { i, t ->
                                Box(Modifier.width(120.dp).onFocusChanged { if (it.hasFocus) poster = i }) {
                                    PosterTile(title = t.title, subtitle = listOfNotNull(t.year?.toString(), t.role).joinToString(" · "),
                                        posterUrl = viewModel.serverUrl(t.poster), placeholder = Icons.Default.Movie,
                                        progress = t.progress.toFloat(), watched = t.allWatched,
                                        modifier = Modifier
                                            .then(if (i == 0 && starts.isEmpty()) Modifier.focusRequester(first) else Modifier)
                                            .then(if (i == poster) Modifier.focusRequester(posterFocus) else Modifier)) { open(t.kind, t.tmdbId) }
                                }
                            }
                        }
                    }
                }
            }
            if (p.filmography.isNotEmpty()) {
                item(key = "films-head") { TvSectionTitle("Filmography (${p.filmography.size})") }
                val above: (() -> Unit)? = when {
                    p.inLibrary.isNotEmpty() && opens -> ({ goUp(postersAt, posterFocus) })
                    starts.isNotEmpty() -> ({ goUp(0, sceneFocus) })
                    else -> null
                }
                itemsIndexed(p.filmography, key = { _, f -> "film:${f.kind}:${f.tmdbId}" }) { i, f ->
                    TvFilmRow(viewModel, f, focus = if (i == 0 && starts.isEmpty() && (p.inLibrary.isEmpty() || !opens)) first else null,
                        modifier = if (i == 0 && above != null) Modifier.onUp(above) else Modifier) {
                        if (f.inLibrary && opens) open(f.kind, f.tmdbId)
                    }
                }
            }
        }
        }
    }
}

/** Up runs [go] instead of moving focus by itself. */
private fun Modifier.onUp(go: () -> Unit) = onPreviewKeyEvent { e ->
    if (e.key != Key.DirectionUp) return@onPreviewKeyEvent false
    if (e.type == KeyEventType.KeyDown) go()
    true
}

/**
 * A filmography row: the title's poster (TMDB's), its title, and the year and their part, filled
 * with the focus color when focused (as TvValueRow). Those in the library are in the heading color;
 * OK opens them.
 */
@Composable
private fun TvFilmRow(viewModel: MediaViewModel, f: com.vargon.weirdstreamer.api.models.PersonFilm,
                      focus: FocusRequester?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val spec = com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme.spec
    var focused by remember { mutableStateOf(false) }
    val text = if (focused) spec.focusLabel.takeOrElse { Color.Black } else MaterialTheme.colorScheme.onSurface
    Row(
        modifier.fillMaxWidth()
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { e ->
                val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                if (ok && e.type == KeyEventType.KeyDown) { onClick(); true } else false
            }
            .focusable()
            .background(if (focused) spec.focusColor.takeOrElse { Color.White } else Color.Transparent, RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(40.dp).height(60.dp).clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))) {
            f.poster?.let { RemoteImage(it, Modifier.fillMaxSize()) }
        }
        Column(Modifier.weight(1f)) {
            Text(f.title + (if (f.kind == "show") " (TV)" else ""), style = MaterialTheme.typography.titleMedium, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (!focused && f.inLibrary) spec.headingColor.takeOrElse { text } else text)
            Text(filmLine(f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (focused) text else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
