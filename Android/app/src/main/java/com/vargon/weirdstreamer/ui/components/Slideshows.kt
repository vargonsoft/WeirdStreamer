package com.vargon.weirdstreamer.ui.components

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

// Slideshows: the account's own named lists of photos, videos and songs (the server's /api/slideshow), a row below
// My Playlist on the home screen, each played as a whole (SlideshowPlayer.kt). Items are added from the menus that
// offer My Playlist, and stay once shown. The editor is My Playlist's (PlaylistEditor.kt), with a time per photo.

const val SLIDESHOWS_HEADING = "Slideshows"

fun itemsText(n: Int) = if (n == 1) "1 item" else "$n items"

/** A slideshow as a card of the home screen's rows. */
private const val CARD = "slideshow:"
fun SlideshowSummary.asCard() = ContinueItem(path = "$CARD$id", name = name, libraryId = "")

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

    fun ofCard(item: ContinueItem): SlideshowSummary? =
        if (item.path.startsWith(CARD)) list.firstOrNull { it.id == item.path.removePrefix(CARD).toLongOrNull() } else null

    fun clear() { list = emptyList(); adding = null; editing = null; playing = null; deleting = null }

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
