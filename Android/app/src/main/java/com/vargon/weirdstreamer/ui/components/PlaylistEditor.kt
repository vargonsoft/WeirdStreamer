package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.ContinueItem
import com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme
import kotlinx.coroutines.launch

// The editor of My Playlist and of a slideshow: its entries in their order, to move and remove, and a slideshow's
// photos' times. Each change is saved at once.

/** What the editor shows and changes. */
private class Editing(
    val title: String,
    val items: List<ContinueItem>,
    val count: String,
    /** What happens to entries in the end (the TV's line). */
    val after: String,
    val empty: String,
    /** The entries in a new order, or with other times; saved, or only shown for now. */
    val set: (items: List<ContinueItem>, save: Boolean) -> Unit,
    val remove: (ContinueItem) -> Unit,
    val clear: () -> Unit,
    val close: () -> Unit,
    /** A slideshow's: how long a photo without a time is shown, and its renaming. */
    val defaultSeconds: Int = 0,
    val rename: ((String) -> Unit)? = null
)

private fun editing(viewModel: MediaViewModel, tv: Boolean): Editing? {
    viewModel.playlistEditing?.let { items ->
        return Editing(PLAYLIST_HEADING, items, entriesText(items.size), if (tv) "each leaving the list once it's finished" else "played in this order. Each leaves the list once it's finished",
            if (tv) "Nothing on it. Hold OK on a video, show, song or album to add it." else "Nothing on it. Add videos, shows, songs and albums from their menus.",
            set = { list, save -> viewModel.orderPlaylist(list, save) }, remove = { viewModel.removeFromPlaylist(listOf(it.path)) },
            clear = { viewModel.clearPlaylist() }, close = { viewModel.closePlaylistEditor() })
    }
    val model = viewModel.slideshows
    val s = model.editing ?: return null
    val items = s.items.orEmpty()
    return Editing(s.name, items, itemsText(items.size), "shown in this order",
        if (tv) "Nothing in it. Hold OK on a photo, video, song or album to add it." else "Nothing in it. Add photos, videos and songs from their menus.",
        set = { list, save -> model.setItems(list, save) }, remove = { gone -> model.setItems(items.filter { it.path != gone.path }) },
        clear = { model.setItems(emptyList()) }, close = { model.closeEditor() }, defaultSeconds = s.defaultSeconds, rename = { model.rename(it) })
}

private fun <T> List<T>.moved(from: Int, to: Int): List<T> = toMutableList().apply { add(to, removeAt(from)) }

private fun entriesText(n: Int) = if (n == 1) "1 entry" else "$n entries"

@Composable
private fun EntryPicture(viewModel: MediaViewModel, item: ContinueItem, width: Int) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.width(width.dp).aspectRatio(16f / 9f)
        .clip(RoundedCornerShape(5.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Icon(if (item.track != null) Icons.Default.MusicNote else if (item.isPhoto) Icons.Default.Image else Icons.Default.Movie, contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
        ContinueImage(viewModel, item, Modifier.fillMaxSize())
    }
}

/** Phone: a tile's menu (a long press), as a dialog. */
@Composable
fun PhoneActionMenu(viewModel: MediaViewModel) {
    val menu = viewModel.actionMenu ?: return
    PhoneMenuDialog(menu.title, null, menu.actions.map { a -> MenuAction(a.label) { viewModel.actionMenu = null; a.run() } }) { viewModel.actionMenu = null }
}

/** Phone: choices as a dialog; each closes it itself. */
@Composable
fun PhoneMenuDialog(title: String, note: String?, actions: List<MenuAction>, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.padding(vertical = 12.dp).verticalScroll(rememberScrollState())) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 20.dp)) }
                actions.forEach { a ->
                    Text(a.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth()
                        .clickable(onClick = a.run).padding(horizontal = 20.dp, vertical = 14.dp))
                }
            }
        }
    }
}

/** Phone: entries are dragged by their handle; × takes one off. */
@Composable
fun PhonePlaylistEditor(viewModel: MediaViewModel) {
    val edit = editing(viewModel, tv = false) ?: return
    val items = edit.items
    val current by rememberUpdatedState(items)
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    var clearing by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var timing by remember { mutableStateOf<ContinueItem?>(null) }
    val set by rememberUpdatedState(edit.set)
    Dialog(onDismissRequest = edit.close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 4.dp)) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(edit.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (edit.rename != null) IconButton(onClick = { naming = true }) { Icon(Icons.Default.Edit, contentDescription = "Rename") }
                    }
                    if (items.isNotEmpty()) androidx.compose.material3.TextButton(onClick = { clearing = true }) { Text("Remove all") }
                    IconButton(onClick = edit.close) { Icon(Icons.Default.Close, contentDescription = "Close") }
                }
                Text(if (items.isEmpty()) edit.empty
                    else "${edit.count}, ${edit.after}." + if (edit.defaultSeconds > 0) " Tap a photo's time to change it." else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                LazyColumn(state = list, modifier = Modifier.weight(1f)) {
                    itemsIndexed(items, key = { _, it -> it.path }) { _, item ->
                        val (title, subtitle) = item.titleLines
                        val lifted = dragging == item.path
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()
                            .then(if (lifted) Modifier.zIndex(1f).graphicsLayer { translationY = offset; shadowElevation = 12f }
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier.animateItem())
                            .padding(vertical = 5.dp)) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.width(48.dp).heightIn(min = 48.dp).pointerInput(item.path) {
                                fun end() {
                                    if (dragging != null) set(current, true)
                                    dragging = null; offset = 0f
                                }
                                detectDragGestures(
                                    onDragStart = { dragging = item.path; offset = 0f },
                                    onDragEnd = { end() }, onDragCancel = { end() }
                                ) { change, by ->
                                    change.consume()
                                    offset += by.y
                                    val info = list.layoutInfo
                                    val me = info.visibleItemsInfo.firstOrNull { it.key == item.path } ?: return@detectDragGestures
                                    val middle = me.offset + offset + me.size / 2
                                    val over = info.visibleItemsInfo.firstOrNull { it.key != item.path && middle >= it.offset && middle < it.offset + it.size }
                                    if (over != null) {
                                        // It takes that one's place, staying under the finger
                                        val first = list.firstVisibleItemIndex; val firstOffset = list.firstVisibleItemScrollOffset
                                        offset -= (over.offset - me.offset) + if (over.index > me.index) over.size - me.size else 0
                                        set(current.moved(me.index, over.index), false)
                                        // the list would otherwise follow its first item as that moves
                                        if (me.index == first || over.index == first) scope.launch { list.scrollToItem(first, firstOffset) }
                                    }
                                    val edge = 72f
                                    val pull = when {
                                        middle < info.viewportStartOffset + edge -> -16f
                                        middle > info.viewportEndOffset - edge -> 16f
                                        else -> 0f
                                    }
                                    if (pull != 0f) scope.launch { offset += list.scrollBy(pull) }
                                }
                            }) { Icon(Icons.Default.DragHandle, contentDescription = "Drag to move", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                            EntryPicture(viewModel, item, 84)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                            if (item.isPhoto && edit.defaultSeconds > 0) androidx.compose.material3.TextButton(onClick = { timing = item }) {
                                Text("${item.seconds.takeIf { it > 0 } ?: edit.defaultSeconds} s")
                            }
                            IconButton(onClick = { edit.remove(item) }) {
                                Icon(Icons.Default.Close, contentDescription = "Remove $title")
                            }
                        }
                    }
                }
            }
        }
        if (clearing) androidx.compose.material3.AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("Remove everything from ${edit.title}?") },
            text = { Text("The files stay in their libraries.") },
            confirmButton = { PhoneButton(onClick = { clearing = false; edit.clear(); edit.close() }, destructive = true) { Text("Remove all") } },
            dismissButton = { PhoneSecondaryButton(onClick = { clearing = false }) { Text("Cancel") } }
        )
        if (naming) PhoneTextDialog("Rename slideshow", edit.title, "Save", onDismiss = { naming = false }) { edit.rename?.invoke(it) }
        timing?.let { item -> PhoneSecondsDialog(item, edit.defaultSeconds, onDismiss = { timing = null }) { seconds ->
            timing = null
            edit.set(items.map { if (it.path == item.path) it.copy(seconds = seconds) else it }, true)
        } }
    }
}

/** A photo's time; empty for the default. */
@Composable
private fun PhoneSecondsDialog(item: ContinueItem, usual: Int, onDismiss: () -> Unit, onDone: (Int) -> Unit) {
    var text by remember { mutableStateOf(item.seconds.takeIf { it > 0 }?.toString().orEmpty()) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Show this photo for") },
        text = {
            androidx.compose.material3.OutlinedTextField(value = text, onValueChange = { v -> text = v.filter(Char::isDigit).take(4) }, singleLine = true,
                suffix = { Text("seconds") }, placeholder = { Text("$usual") }, supportingText = { Text("Empty: the default, $usual seconds") },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
        },
        confirmButton = { PhoneButton(onClick = { onDone((text.toIntOrNull() ?: 0).coerceAtMost(3600)) }) { Text("Save") } },
        dismissButton = { PhoneSecondaryButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** The TV's choices of a photo's time, in seconds (0: the default). */
private val PHOTO_SECONDS = listOf(0, 2, 3, 5, 8, 10, 15, 20, 30, 60, 120)

/**
 * TV: OK picks an entry up, Up and Down move it, and OK puts it down (Back leaves it where it was). Right goes to
 * its buttons: a slideshow's photo's time, and Remove.
 */
@Composable
fun TvPlaylistEditor(viewModel: MediaViewModel) {
    val edit = editing(viewModel, tv = true) ?: return
    val items = edit.items
    var naming by remember { mutableStateOf(false) }
    var timing by remember { mutableStateOf<ContinueItem?>(null) }
    val set by rememberUpdatedState(edit.set)
    val spec = WeirdStreamerTheme.spec
    val list = rememberLazyListState()
    var held by remember { mutableStateOf<String?>(null) }
    var before by remember { mutableStateOf<List<ContinueItem>>(emptyList()) }
    var focusAt by remember { mutableIntStateOf(0) }
    var clearing by remember { mutableStateOf(false) }
    val requesters = remember { HashMap<String, FocusRequester>() }
    val clearFocus = remember { FocusRequester() }
    // Focus starts on the first entry, and after a removal goes to the one in its place
    LaunchedEffect(items.size) {
        repeat(10) {
            withFrameNanos { }
            val at = items.getOrNull(focusAt.coerceAtMost(items.lastIndex)) ?: return@LaunchedEffect
            if (requesters[at.path]?.tryFocus() == true) return@LaunchedEffect
        }
    }
    if (clearing) TvConfirmDialog("Remove everything from ${edit.title}?", "The files stay in their libraries.", "Remove all",
        onDismiss = { clearing = false }) { edit.clear(); edit.close() }
    if (naming) TvTextEntryDialog("Slideshow's name", edit.title, onDismiss = { naming = false }) { naming = false; if (it.isNotBlank()) edit.rename?.invoke(it) }
    timing?.let { item -> TvMenuDialog("Show this photo for", PHOTO_SECONDS.map { n ->
        (if (n == 0) "The default (${edit.defaultSeconds} seconds)" else "$n seconds") to {
            edit.set(items.map { if (it.path == item.path) it.copy(seconds = n) else it }, true)
        }
    }, onDismiss = { timing = null }) }
    TvDialogFrame(edit.title, onDismiss = {
        if (held != null) { edit.set(before, false); held = null } else edit.close()
    }, width = 860) {
        Text(when {
            items.isEmpty() -> edit.empty
            held != null -> "Up and Down move it. OK puts it down, Back leaves it where it was."
            else -> "${edit.count}, ${edit.after}. OK moves one, Right " + if (edit.defaultSeconds > 0) "goes to its time and to Remove." else "then OK removes it."
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(state = list, modifier = Modifier.heightIn(max = 380.dp).okAfterFreshPress(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(items, key = { _, it -> it.path }) { index, item ->
                val (title, subtitle) = item.titleLines
                val requester = requesters.getOrPut(item.path) { FocusRequester() }
                val now by rememberUpdatedState(index)
                val all by rememberUpdatedState(items)
                var focused by remember { mutableStateOf(false) }
                val lifted = held == item.path
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    val label = if (focused) spec.focusLabel.takeOrElse { Color.Black } else MaterialTheme.colorScheme.onSurface
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)
                        .focusRequester(requester)
                        .onFocusChanged { focused = it.isFocused; if (it.isFocused) focusAt = now }
                        .onPreviewKeyEvent { e ->
                            val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                            if (ok) {
                                if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) {
                                    if (lifted) { held = null; if (all != before) set(all, true) }
                                    else { before = all; held = item.path }
                                }
                                return@onPreviewKeyEvent true
                            }
                            if (held == null) return@onPreviewKeyEvent false
                            val to = when (e.key) {
                                Key.DirectionUp -> now - 1
                                Key.DirectionDown -> now + 1
                                Key.DirectionLeft, Key.DirectionRight -> return@onPreviewKeyEvent true
                                else -> return@onPreviewKeyEvent false
                            }
                            if (e.type == KeyEventType.KeyDown && to in all.indices) set(all.moved(now, to), false)
                            true
                        }
                        .focusable()
                        .background(when {
                            focused -> spec.focusColor.takeOrElse { MaterialTheme.colorScheme.primary }
                            else -> Color.Transparent
                        }, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Icon(if (lifted) Icons.Default.UnfoldMore else Icons.Default.DragHandle, contentDescription = null, tint = label)
                        Spacer(Modifier.width(10.dp))
                        EntryPicture(viewModel, item, 84)
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            Text(title, style = MaterialTheme.typography.titleMedium, color = label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = label.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        if (lifted) Text("Moving", style = MaterialTheme.typography.labelLarge, color = label)
                    }
                    if (item.isPhoto && edit.defaultSeconds > 0) androidx.tv.material3.Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = { timing = item }) {
                        androidx.tv.material3.Text("${item.seconds.takeIf { it > 0 } ?: edit.defaultSeconds} s")
                    }
                    androidx.tv.material3.Button(shape = tvButtonShape(), colors = tvButtonColors(),
                        onClick = { focusAt = now; edit.remove(item) }) {
                        androidx.tv.material3.Icon(Icons.Default.Close, contentDescription = "Remove $title")
                    }
                }
            }
        }
        // The one moved stays in view
        LaunchedEffect(items) {
            val at = items.indexOfFirst { it.path == held }
            if (at < 0) return@LaunchedEffect
            val info = list.layoutInfo
            val shown = info.visibleItemsInfo.firstOrNull { it.key == held }
            if (shown == null || shown.offset < 0 || shown.offset + shown.size > info.viewportEndOffset) list.scrollToItem((at - 1).coerceAtLeast(0))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
            if (edit.rename != null) TvSecondaryButton(onClick = { naming = true }) { androidx.tv.material3.Text("Rename") }
            if (items.isNotEmpty()) TvSecondaryButton(onClick = { clearing = true }, modifier = Modifier.focusRequester(clearFocus)) { androidx.tv.material3.Text("Remove all") }
            androidx.tv.material3.Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = edit.close) { androidx.tv.material3.Text("Done") }
        }
    }
}
