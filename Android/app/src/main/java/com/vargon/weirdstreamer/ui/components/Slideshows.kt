package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.ApiService
import com.vargon.weirdstreamer.api.models.ContinueItem
import com.vargon.weirdstreamer.api.models.PlaylistTarget
import com.vargon.weirdstreamer.api.models.Slideshow
import com.vargon.weirdstreamer.api.models.SlideshowAddition
import com.vargon.weirdstreamer.api.models.SlideshowChange
import com.vargon.weirdstreamer.api.models.SlideshowSummary
import com.vargon.weirdstreamer.repository.ServerRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.Response

// Slideshows: the account's own named lists of photos, videos and songs (the server's /api/slideshow), a section
// of their own that a tile after the Guide's opens (HomeTiles), each played as a whole (SlideshowPlayer.kt). Items are added from the menus that
// offer My Playlist, and stay once shown. The editor is My Playlist's (PlaylistEditor.kt), with a time per photo.

const val SLIDESHOWS_HEADING = "Slideshows"

fun itemsText(n: Int) = if (n == 1) "1 item" else "$n items"

/** What's added to a slideshow, while the user picks which. */
class SlideshowChoice(val target: PlaylistTarget, val title: String) {
    /** A new slideshow's name to start from: a folder's, show's or album's own; a single file's is no name for one. */
    val suggestedName: String get() = if (target.paths == null) title else ""
}

/** The account's slideshows on the server open ([server]); [message] shows a line to the user. */
class SlideshowsModel(private val scope: CoroutineScope, private val server: () -> ServerRepository?, private val message: (String) -> Unit) {
    var list by mutableStateOf<List<SlideshowSummary>>(emptyList())
        private set
    /** What's being added, while it's asked where to. */
    var adding by mutableStateOf<SlideshowChoice?>(null)
    var editing by mutableStateOf<Slideshow?>(null)
        private set
    var playing by mutableStateOf<Slideshow?>(null)
        private set
    /** The slideshow about to be deleted, once confirmed. */
    var deleting by mutableStateOf<SlideshowSummary?>(null)

    /** The Slideshows screen is open, over the server's home screen. */
    var shown by mutableStateOf(false)
        private set
    /** TV: the card focus was last on, to come back to. */
    var lastFocused: Long? = null

    fun show() {
        shown = true
        lastFocused = null
        server()?.let { scope.launch { load(it) } }
    }

    fun hide() { shown = false }

    fun clear() { shown = false; list = emptyList(); adding = null; editing = null; playing = null; deleting = null }

    suspend fun load(repo: ServerRepository) {
        val got = runCatching { repo.api.slideshows().body() }.getOrNull() ?: return
        if (server()?.address == repo.address) list = got.slideshows.orEmpty()
    }

    private val turn = Mutex() // the changes, one after another

    private fun <T> change(failed: String, request: suspend (ServerRepository) -> Response<T>, then: (T) -> Unit = {}) {
        val repo = server() ?: return
        scope.launch {
            turn.withLock {
                val (got, err) = attempt { request(repo) }
                if (got != null) then(got) else if (err != null) message("$failed: $err")
                load(repo)
            }
        }
    }

    /** Adds to slideshow [id], or to a new one called [name]. */
    fun add(choice: SlideshowChoice, id: Long? = null, name: String? = null) {
        val t = choice.target
        change("The slideshow couldn't be saved", { it.api.addToSlideshow(SlideshowAddition(id, name?.trim(), t.paths, t.library, t.kind, t.tmdbId, t.season, t.album, t.dir)) }) { r ->
            message(when (r.added) {
                0 -> "Already in ${r.name}"
                1 -> "Added to ${r.name}"
                else -> "Added ${r.added} items to ${r.name}"
            })
        }
    }

    private fun open(id: Long, then: (Slideshow) -> Unit) {
        val repo = server() ?: return
        scope.launch {
            val (got, err) = attempt { repo.api.slideshow(id) }
            if (got == null) message("The slideshow couldn't be loaded: $err") else then(got)
        }
    }

    fun play(id: Long) = open(id) { s ->
        if (s.items.isNullOrEmpty()) message("${s.name} has nothing in it")
        else {
            com.vargon.weirdstreamer.music.MusicPlayer.pause()
            playing = s
        }
    }

    fun stop() { playing = null }

    fun edit(id: Long) = open(id) { editing = it }

    fun closeEditor() { editing = null }

    /** The editor's: the items as they are now, shown at once and then saved. */
    fun setItems(items: List<ContinueItem>, save: Boolean = true) {
        val s = editing ?: return
        editing = s.copy(items = items)
        if (save) change("${s.name} couldn't be saved", { repo ->
            repo.api.changeSlideshow(SlideshowChange(s.id, items = items.map { SlideshowChange.Item(repo.encoded(it.path), it.seconds) }))
        })
    }

    fun rename(name: String) {
        val s = editing ?: return
        editing = s.copy(name = name.trim())
        change("The name couldn't be saved", { it.api.changeSlideshow(SlideshowChange(s.id, name = name.trim())) })
    }

    fun delete(s: SlideshowSummary) {
        list = list.filter { it.id != s.id }
        change("${s.name} couldn't be deleted", { it.api.deleteSlideshow(s.id) })
    }
}

/** Asks which slideshow [target] goes in. */
fun slideshowAction(viewModel: MediaViewModel, target: PlaylistTarget, title: String, label: String = "Add to slideshow…") =
    MenuAction(label) { viewModel.slideshows.adding = SlideshowChoice(target, title) }

fun slideshowAction(viewModel: MediaViewModel, path: String, title: String) =
    MenuAction("Add to slideshow…") { viewModel.slideshows.adding = SlideshowChoice(viewModel.playlistFiles(listOf(path)), title) }

/** A slideshow card's menu. */
fun slideshowActions(viewModel: MediaViewModel, s: SlideshowSummary) = listOf(
    MenuAction("Play") { viewModel.slideshows.play(s.id) },
    MenuAction("Edit") { viewModel.slideshows.edit(s.id) },
    MenuAction("Delete") { viewModel.slideshows.deleting = s }
)

/** Its first items' pictures: one fills the card, two side by side, three one tall and two stacked, four 2×2. */
@Composable
fun SlideshowCollage(viewModel: MediaViewModel, s: SlideshowSummary, modifier: Modifier = Modifier) {
    val urls = s.pictures.orEmpty().take(4).mapNotNull { viewModel.serverUrl(com.vargon.weirdstreamer.api.models.sizedCover(it, 300)) }
    if (urls.isEmpty()) return
    Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        val columns = when (urls.size) {
            1 -> listOf(urls)
            2 -> urls.map { listOf(it) }
            3 -> listOf(urls.take(1), urls.drop(1))
            else -> listOf(listOf(urls[0], urls[2]), listOf(urls[1], urls[3]))
        }
        columns.forEach { column ->
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                column.forEach { RemoteImage(it, Modifier.weight(1f).fillMaxWidth()) }
            }
        }
    }
}

private const val NO_SLIDESHOWS = "No slideshows yet. Add photos, videos, songs and folders to one from their menus"

/** TV: every slideshow as a card: OK plays it, holding OK opens its menu. */
@Composable
fun TvSlideshowsScreen(viewModel: MediaViewModel, toolbarFocusRequester: FocusRequester, contentEntry: ContentEntry) {
    val model = viewModel.slideshows
    val shows = model.list
    val columns = GRID_COLUMNS
    val start = shows.indexOfFirst { it.id == model.lastFocused }.coerceAtLeast(0)
    val first = remember { FocusRequester() }
    androidx.compose.runtime.DisposableEffect(contentEntry) {
        val focusTop = { first.tryFocus() }
        contentEntry.focusTop = focusTop
        onDispose { if (contentEntry.focusTop === focusTop) contentEntry.focusTop = null }
    }
    // On the card last on; one deleted takes focus with it: onto the first
    LaunchedEffect(shows.size) {
        repeat(10) { withFrameNanos { }; if ((if (shows.isEmpty()) toolbarFocusRequester else first).tryFocus()) return@LaunchedEffect }
    }
    if (shows.isEmpty()) { TvNote("$NO_SLIDESHOWS (hold OK on them)."); return }
    val tv = androidx.tv.material3.MaterialTheme
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = rememberLazyGridState(start),
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        itemsIndexed(shows, key = { _, s -> s.id }) { i, s ->
            Column(Modifier.fillMaxWidth()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                        .then(if (i == start) Modifier.focusRequester(first) else Modifier)
                        .then(if (i < columns) Modifier.focusProperties { up = toolbarFocusRequester } else Modifier)
                        .onFocusChanged { if (it.isFocused) model.lastFocused = s.id }
                        .onHoldOk { viewModel.openActions(s.name, slideshowActions(viewModel, s)) }
                        .tvClickable(shape = tv.shapes.medium, focusedScale = 1.06f, borderWidth = 3.dp, onClick = { model.play(s.id) })
                        .clip(tv.shapes.medium).background(tv.colorScheme.surfaceVariant)
                ) {
                    if (s.pictures.isNullOrEmpty()) androidx.tv.material3.Icon(SlideshowIcon, contentDescription = null, modifier = Modifier.size(40.dp))
                    SlideshowCollage(viewModel, s)
                }
                androidx.tv.material3.Text(s.name, style = tv.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                androidx.tv.material3.Text(itemsText(s.count), style = tv.typography.bodySmall, color = tv.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Phone: every slideshow as a card: a tap plays it, a long press or its ⋮ opens its menu. */
@Composable
fun PhoneSlideshowsScreen(viewModel: MediaViewModel) {
    val model = viewModel.slideshows
    if (model.list.isEmpty()) { PhoneMessage("$NO_SLIDESHOWS (press and hold them)."); return }
    LazyVerticalGrid(
        state = rememberKeptGrid(viewModel, "slideshows"),
        columns = GridCells.Adaptive(150.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        items(model.list, key = { it.id }) { s -> PhoneSlideshowCard(viewModel, s) }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PhoneSlideshowCard(viewModel: MediaViewModel, s: SlideshowSummary) {
    var menu by remember { mutableStateOf(false) }
    val theme = androidx.compose.material3.MaterialTheme
    Column(Modifier.fillMaxWidth().combinedClickable(onClick = { viewModel.slideshows.play(s.id) }, onLongClick = { menu = true })) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(theme.colorScheme.surfaceVariant)
        ) {
            if (s.pictures.isNullOrEmpty()) androidx.compose.material3.Icon(SlideshowIcon, contentDescription = null, modifier = Modifier.size(32.dp))
            SlideshowCollage(viewModel, s)
            Box(Modifier.align(Alignment.TopEnd)) {
                androidx.compose.material3.IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp)) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(26.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f))) {
                        androidx.compose.material3.Icon(Icons.Default.MoreVert, contentDescription = "More", tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                }
                androidx.compose.material3.DropdownMenu(border = phoneMenuBorder(), expanded = menu, onDismissRequest = { menu = false }) {
                    slideshowActions(viewModel, s).forEach { a ->
                        androidx.compose.material3.DropdownMenuItem(text = { Text(a.label) }, onClick = { menu = false; a.run() })
                    }
                }
            }
        }
        Text(s.name, style = theme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        Text(itemsText(s.count), style = theme.typography.labelSmall, color = theme.colorScheme.onSurfaceVariant)
    }
}

/** The dialogs of adding to and deleting a slideshow, over whatever screen asked. */
@Composable
fun TvSlideshowDialogs(viewModel: MediaViewModel) {
    val model = viewModel.slideshows
    model.deleting?.let { s ->
        TvConfirmDialog("Delete ${s.name}?", "Its photos, videos and songs stay in their libraries.", "Delete", onDismiss = { model.deleting = null }) {
            model.deleting = null; model.delete(s)
        }
    }
    val choice = model.adding ?: return
    // (with no slideshows yet, straight to a new one's name)
    var naming by remember(choice) { mutableStateOf(model.list.isEmpty()) }
    if (naming) {
        TvTextEntryDialog("New slideshow", choice.suggestedName, note = "Its name:", confirm = "Create", onDismiss = { model.adding = null }) { name ->
            model.adding = null
            if (name.isNotBlank()) model.add(choice, name = name)
        }
        return
    }
    val first = remember { FocusRequester() }
    LaunchedEffect(choice) { repeat(10) { withFrameNanos { }; if (first.tryFocus()) return@LaunchedEffect } }
    TvDialogFrame("Add to slideshow", onDismiss = { model.adding = null }, width = 560) {
        androidx.tv.material3.Text("Adding: ${choice.title}", maxLines = 1, color = androidx.tv.material3.MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.heightIn(max = 380.dp).okAfterFreshPress()) {
            item { TvValueRow("New slideshow…", focus = first) { naming = true } }
            items(model.list, key = { it.id }) { s -> TvValueRow(s.name, itemsText(s.count)) { model.adding = null; model.add(choice, id = s.id) } }
        }
    }
}

@Composable
fun PhoneSlideshowDialogs(viewModel: MediaViewModel) {
    val model = viewModel.slideshows
    model.deleting?.let { s ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { model.deleting = null },
            title = { Text("Delete ${s.name}?") },
            text = { Text("Its photos, videos and songs stay in their libraries.") },
            confirmButton = { PhoneButton(onClick = { model.deleting = null; model.delete(s) }, destructive = true) { Text("Delete") } },
            dismissButton = { PhoneSecondaryButton(onClick = { model.deleting = null }) { Text("Cancel") } }
        )
    }
    val choice = model.adding ?: return
    var naming by remember(choice) { mutableStateOf(model.list.isEmpty()) }
    if (naming) PhoneTextDialog("New slideshow", choice.suggestedName, "Create", onDismiss = { model.adding = null }) { name -> model.add(choice, name = name) }
    else PhoneMenuDialog("Add to slideshow", "Adding: ${choice.title}", listOf(MenuAction("New slideshow…") { naming = true }) +
        model.list.map { s -> MenuAction("${s.name} (${itemsText(s.count)})") { model.adding = null; model.add(choice, id = s.id) } }) { model.adding = null }
}
