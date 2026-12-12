package com.vargon.weirdstreamer.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.Player
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.MusicTrack
import com.vargon.weirdstreamer.music.MusicPlayer
import com.vargon.weirdstreamer.music.MusicPlaylists
import com.vargon.weirdstreamer.music.MusicTab
import com.vargon.weirdstreamer.music.musicTime
import com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme
import kotlinx.coroutines.android.awaitFrame

// The TV's music player (docs/MUSIC.md, Clients): the mini player, a focusable row above every screen's
// content while the queue has music, and the now-playing screen it opens, with the queue.

private fun cover(t: MusicTrack?, size: Int): String? = t?.cover?.let { MusicPlayer.server?.absoluteUrl(com.vargon.weirdstreamer.api.models.sizedCover(it, size)) }

@Composable
private fun TvIconButton(icon: ImageVector, description: String, modifier: Modifier = Modifier, tint: Color? = null, onClick: () -> Unit) {
    Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = onClick, modifier = modifier,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
        Icon(icon, contentDescription = description, tint = tint ?: androidx.tv.material3.LocalContentColor.current)
    }
}

/** The mini player: the track playing, its progress, and Previous, Play/Pause, Next and Now playing. */
@Composable
fun TvMiniPlayer(focus: FocusRequester, modifier: Modifier = Modifier) {
    val entry = MusicPlayer.current ?: return
    val t = entry.track
    Panel(modifier = modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                cover(t, 300)?.let { RemoteImage(it, Modifier.fillMaxSize()) }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOf(t.artist, t.album).filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                ProgressLine(if (t.duration > 0) (MusicPlayer.position / t.duration).toFloat() else 0f)
            }
            Spacer(Modifier.width(12.dp))
            Text("${musicTime(MusicPlayer.position)} / ${musicTime(t.duration)}", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvIconButton(Icons.Default.SkipPrevious, "Previous") { MusicPlayer.previous() }
                TvIconButton(if (MusicPlayer.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (MusicPlayer.playing) "Pause" else "Play", Modifier.focusRequester(focus)) { MusicPlayer.toggle() }
                TvIconButton(Icons.Default.SkipNext, "Next") { MusicPlayer.next() }
                TvIconButton(Icons.AutoMirrored.Filled.QueueMusic, "Now playing") { MusicPlayer.nowPlayingOpen = true }
            }
        }
    }
}

@Composable
private fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, height: Int = 4) {
    val spec = WeirdStreamerTheme.spec
    Box(modifier.fillMaxWidth().height(height.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight()
            .background(spec.progressColor.takeOrElse { MaterialTheme.colorScheme.primary }))
    }
}

/** Now playing: the cover (or the queue) beside the track, a seek bar (Left and Right: 10 s) and the controls. */
@Composable
fun TvNowPlaying(viewModel: MediaViewModel) {
    if (!MusicPlayer.nowPlayingOpen) return
    val entry = MusicPlayer.current
    LaunchedEffect(entry == null) { if (entry == null) MusicPlayer.nowPlayingOpen = false }
    entry ?: return
    val t = entry.track
    val context = LocalContext.current
    var showQueue by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<List<MusicTrack>?>(null) }
    var savingQueue by remember { mutableStateOf(false) }
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(10) { awaitFrame(); if (runCatching { playFocus.requestFocus() }.isSuccess) return@LaunchedEffect } }
    val spec = WeirdStreamerTheme.spec
    val accent = spec.headingColor.takeOrElse { MaterialTheme.colorScheme.primary }
    Dialog(onDismissRequest = { MusicPlayer.nowPlayingOpen = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(48.dp)) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.fillMaxHeight().aspectRatio(1f, matchHeightConstraintsFirst = true)) {
                    if (showQueue) TvQueue(onSave = { savingQueue = true })
                    else if (showLyrics) MusicLyricsView(entry, Modifier.fillMaxSize(), tv = true)
                    else Box(Modifier.fillMaxSize().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.MusicNote, contentDescription = null, modifier = Modifier.size(96.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        cover(t, 1200)?.let { RemoteImage(it, Modifier.fillMaxSize()) }
                    }
                }
                Spacer(Modifier.width(48.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.title, style = MaterialTheme.typography.displaySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (t.artist.isNotEmpty()) Text(t.artist, style = MaterialTheme.typography.headlineSmall, color = accent)
                    if (t.album.isNotEmpty()) Text(t.album, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (t.format.isNotEmpty()) Text(t.format + if (entry.transcoded) " · converted" else "", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(32.dp))
                    TvSeekBar(t.duration)
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        Text(musicTime(MusicPlayer.position), style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.weight(1f))
                        Text(musicTime(t.duration), style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(24.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvIconButton(Icons.Default.Shuffle, if (MusicPlayer.shuffled) "Shuffle on" else "Shuffle off",
                            tint = if (MusicPlayer.shuffled) accent else null) { MusicPlayer.toggleShuffle() }
                        TvIconButton(Icons.Default.SkipPrevious, "Previous") { MusicPlayer.previous() }
                        TvIconButton(if (MusicPlayer.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            if (MusicPlayer.playing) "Pause" else "Play", Modifier.focusRequester(playFocus)) { MusicPlayer.toggle() }
                        TvIconButton(Icons.Default.SkipNext, "Next") { MusicPlayer.next() }
                        TvIconButton(if (MusicPlayer.repeat == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                            when (MusicPlayer.repeat) { Player.REPEAT_MODE_ALL -> "Repeat all"; Player.REPEAT_MODE_ONE -> "Repeat one"; else -> "Repeat off" },
                            tint = if (MusicPlayer.repeat != Player.REPEAT_MODE_OFF) accent else null) { MusicPlayer.cycleRepeat() }
                    }
                    Spacer(Modifier.height(16.dp))
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvLabelButton(if (showQueue) "Cover" else "Queue", if (showQueue) Icons.Default.Album else Icons.AutoMirrored.Filled.QueueMusic) { showQueue = !showQueue; showLyrics = false }
                        TvLabelButton(if (showLyrics) "Cover" else "Lyrics", if (showLyrics) Icons.Default.Album else Icons.Default.Lyrics) { showLyrics = !showLyrics; showQueue = false }
                        TvLabelButton("Add to playlist", Icons.AutoMirrored.Filled.PlaylistAdd) { adding = listOf(t) }
                        val lib = MusicPlayer.libraryId
                        if (lib != null && t.albumId.isNotEmpty()) {
                            TvLabelButton("Album", Icons.Default.Album) { MusicPlayer.nowPlayingOpen = false; viewModel.goToMusic(lib) { it.openAlbum(t.albumId) } }
                            TvLabelButton("Artist", Icons.Default.Person) { MusicPlayer.nowPlayingOpen = false; viewModel.goToMusic(lib) { it.openArtistOfAlbum(t.albumId) } }
                        }
                        TvLabelButton("Stop", Icons.Default.Stop) { MusicPlayer.stop() }
                    }
                    MusicPlayer.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp)) }
                }
            }
        }
    }
    val repo = MusicPlayer.server ?: return
    val done: (String) -> Unit = { message ->
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        viewModel.music?.load(MusicTab.PLAYLISTS)
    }
    adding?.let { TvAddToPlaylistDialog(repo, it, onDismiss = { adding = null }, onDone = done) }
    if (savingQueue) TvTextEntryDialog("Save the queue as a playlist", "", onDismiss = { savingQueue = false }) { name ->
        if (name.isNotBlank()) MusicPlaylists.create(repo, name, MusicPlayer.queue.map { it.track }, done)
    }
}

@Composable
private fun TvLabelButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = onClick) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

/** The track's progress; focused, Left and Right go back and on 10 seconds. */
@Composable
private fun TvSeekBar(length: Double) {
    val spec = WeirdStreamerTheme.spec
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionLeft -> { MusicPlayer.seekTo(MusicPlayer.position - 10); true }
                    Key.DirectionRight -> { MusicPlayer.seekTo(MusicPlayer.position + 10); true }
                    else -> false
                }
            }
            .focusable()
            .background(if (focused) spec.focusColor.takeOrElse { Color.White }.copy(alpha = 0.25f) else Color.Transparent, RoundedCornerShape(8.dp))
            .padding(vertical = 10.dp, horizontal = 6.dp)
    ) {
        ProgressLine(if (length > 0) (MusicPlayer.position / length).toFloat() else 0f, height = if (focused) 10 else 6)
    }
}

/** The queue, in now playing: OK plays a track, holding OK moves or removes it. */
@Composable
private fun TvQueue(onSave: () -> Unit) {
    val queue = MusicPlayer.queue
    val list = rememberLazyListState(initialFirstVisibleItemIndex = MusicPlayer.index.coerceAtLeast(0))
    var menu by remember { mutableStateOf<Int?>(null) }
    val spec = WeirdStreamerTheme.spec
    LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
        item { TvValueRow("Save the queue as a playlist") { onSave() } }
        if (MusicPlayer.index < queue.size - 1) item { TvValueRow("Clear the songs after this one") { MusicPlayer.clearAfterCurrent() } }
        itemsIndexed(queue, key = { _, e -> e.key }) { i, e ->
            var focused by remember { mutableStateOf(false) }
            val now = i == MusicPlayer.index
            val color = when {
                focused -> spec.focusLabel.takeOrElse { Color.Black }
                now -> spec.headingColor.takeOrElse { MaterialTheme.colorScheme.primary }
                else -> MaterialTheme.colorScheme.onSurface
            }
            Row(
                Modifier.fillMaxWidth()
                    .onFocusChanged { focused = it.isFocused }
                    .onHoldOk { menu = i }
                    .tvClickable(shape = RoundedCornerShape(8.dp), focusedScale = 1f, borderWidth = 0.dp) { MusicPlayer.skipTo(i) }
                    .background(if (focused) spec.focusColor.takeOrElse { Color.White } else Color.Transparent, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (now) Icon(Icons.Default.VolumeUp, contentDescription = "Playing", tint = color, modifier = Modifier.size(22.dp).padding(end = 4.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.track.title, color = color, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, fontWeight = if (now) FontWeight.Bold else null)
                    if (e.track.artist.isNotEmpty()) Text(e.track.artist, color = color.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
                Text(musicTime(e.track.duration), color = color, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    menu?.let { i ->
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { repeat(10) { awaitFrame(); if (runCatching { first.requestFocus() }.isSuccess) return@LaunchedEffect } }
        val items = buildList<Pair<String, () -> Unit>> {
            if (i > 0) add("Move up" to { MusicPlayer.move(i, i - 1) })
            if (i < queue.size - 1) add("Move down" to { MusicPlayer.move(i, i + 1) })
            if (i > MusicPlayer.index + 1) add("Play next" to { MusicPlayer.move(i, MusicPlayer.index + 1) })
            add("Remove" to { MusicPlayer.remove(i) })
        }
        TvDialogFrame(queue.getOrNull(i)?.track?.title ?: "", { menu = null }, width = 560) {
            Column(Modifier.okAfterFreshPress()) {
                items.forEachIndexed { j, (label, action) -> TvValueRow(label, focus = if (j == 0) first else null) { menu = null; action() } }
            }
        }
    }
}
