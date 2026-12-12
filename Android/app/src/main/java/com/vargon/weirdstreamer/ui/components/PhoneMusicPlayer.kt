package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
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
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.Player
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.music.MusicPlayer
import com.vargon.weirdstreamer.music.musicTime
import com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme

// The phone's music player (docs/MUSIC.md, Clients): the mini player docked under every screen while the
// queue has music, and the now-playing screen it opens, with the queue.

private fun coverOf(size: Int): String? {
    val t = MusicPlayer.current?.track ?: return null
    return t.cover?.let { MusicPlayer.server?.absoluteUrl(com.vargon.weirdstreamer.api.models.sizedCover(it, size)) }
}

@Composable
fun PhoneMiniPlayer(modifier: Modifier = Modifier) {
    val entry = MusicPlayer.current ?: return
    val t = entry.track
    val length = t.duration
    Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).clickable { MusicPlayer.nowPlayingOpen = true }) {
        LinearProgressIndicator(
            progress = { if (length > 0) (MusicPlayer.position / length).toFloat().coerceIn(0f, 1f) else 0f },
            modifier = Modifier.fillMaxWidth().height(2.dp),
            color = WeirdStreamerTheme.spec.progressColor.takeOrElse(MaterialTheme.colorScheme.primary)
        )
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            MusicCover(coverOf(300), Modifier.size(44.dp), Icons.Default.MusicNote)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(t.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (t.artist.isNotEmpty()) Text(t.artist, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = { MusicPlayer.toggle() }) {
                Icon(if (MusicPlayer.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (MusicPlayer.playing) "Pause" else "Play")
            }
            IconButton(onClick = { MusicPlayer.next() }, enabled = MusicPlayer.index < MusicPlayer.queue.size - 1) {
                Icon(Icons.Default.SkipNext, contentDescription = "Next")
            }
        }
    }
}

private fun androidx.compose.ui.graphics.Color.takeOrElse(other: androidx.compose.ui.graphics.Color) =
    if (this == androidx.compose.ui.graphics.Color.Unspecified) other else this

/** The now-playing screen: the cover, seek bar and controls, or the queue. */
@Composable
fun PhoneNowPlaying(viewModel: MediaViewModel) {
    if (!MusicPlayer.nowPlayingOpen) return
    val entry = MusicPlayer.current
    LaunchedEffect(entry == null) { if (entry == null) MusicPlayer.nowPlayingOpen = false }
    entry ?: return
    var showQueue by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<List<com.vargon.weirdstreamer.api.models.MusicTrack>?>(null) }
    var savingQueue by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Dialog(onDismissRequest = { MusicPlayer.nowPlayingOpen = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { MusicPlayer.nowPlayingOpen = false }) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Close") }
                    Text(if (showQueue) "Queue" else if (showLyrics) "Lyrics" else "Now playing", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                    IconButton(onClick = { showLyrics = !showLyrics; showQueue = false }) {
                        Icon(Icons.Default.Lyrics, contentDescription = if (showLyrics) "Hide the lyrics" else "Lyrics",
                            tint = if (showLyrics && !showQueue) WeirdStreamerTheme.spec.headingColor.takeOrElse(MaterialTheme.colorScheme.primary)
                                else MaterialTheme.colorScheme.onSurface)
                    }
                    IconButton(onClick = { showQueue = !showQueue }) {
                        Icon(if (showQueue) Icons.Default.Album else Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = if (showQueue) "Now playing" else "Queue")
                    }
                }
                if (showQueue) {
                    PhoneQueue(onSave = { savingQueue = true })
                } else {
                    PhoneNowPlayingBody(viewModel, showLyrics, onAddToPlaylist = { adding = listOf(entry.track) })
                }
            }
        }
    }
    val repo = MusicPlayer.server
    if (repo != null) {
        adding?.let { tracks ->
            PhoneAddToPlaylistDialog(repo, tracks, onDismiss = { adding = null }) { message ->
                android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
                viewModel.music?.load(com.vargon.weirdstreamer.music.MusicTab.PLAYLISTS)
            }
        }
        if (savingQueue) PhoneTextDialog("Save the queue as a playlist", "", "Save", onDismiss = { savingQueue = false }) { name ->
            savePlaylist(repo, name, MusicPlayer.queue.map { it.track }) { message ->
                android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
                viewModel.music?.load(com.vargon.weirdstreamer.music.MusicTab.PLAYLISTS)
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.PhoneNowPlayingBody(viewModel: MediaViewModel, showLyrics: Boolean, onAddToPlaylist: () -> Unit) {
    val entry = MusicPlayer.current ?: return
    val t = entry.track
    var seeking by remember { mutableStateOf<Float?>(null) }
    val length = t.duration.coerceAtLeast(1.0)
    val accent = MaterialTheme.colorScheme.primary
    if (showLyrics) {
        // The lyrics in the cover's place, the track's names above the seek bar
        MusicLyricsView(entry, Modifier.weight(1f).fillMaxWidth())
        Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (t.artist.isNotEmpty()) Text(t.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    } else Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        MusicCover(coverOf(1200), Modifier.fillMaxWidth().widthIn(max = 420.dp).weight(1f, fill = false), Icons.Default.MusicNote)
        Spacer(Modifier.height(20.dp))
        Text(t.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        val sub = listOf(t.artist, t.album).filter { it.isNotEmpty() }.joinToString(" · ")
        if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        if (t.format.isNotEmpty()) Text(t.format + if (entry.transcoded) " · converted" else "", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Slider(
        value = seeking ?: (MusicPlayer.position / length).toFloat().coerceIn(0f, 1f),
        onValueChange = { seeking = it },
        onValueChangeFinished = { seeking?.let { MusicPlayer.seekTo(it * length) }; seeking = null }
    )
    Row {
        Text(musicTime(seeking?.let { it * length } ?: MusicPlayer.position), style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.weight(1f))
        Text(musicTime(t.duration), style = MaterialTheme.typography.labelSmall)
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { MusicPlayer.toggleShuffle() }) {
            Icon(Icons.Default.Shuffle, contentDescription = "Shuffle", tint = if (MusicPlayer.shuffled) accent else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = { MusicPlayer.previous() }) { Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", modifier = Modifier.size(36.dp)) }
        FilledIconButton(onClick = { MusicPlayer.toggle() }, modifier = Modifier.size(68.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = accent)) {
            Icon(if (MusicPlayer.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (MusicPlayer.playing) "Pause" else "Play", modifier = Modifier.size(40.dp))
        }
        IconButton(onClick = { MusicPlayer.next() }, enabled = MusicPlayer.index < MusicPlayer.queue.size - 1 || MusicPlayer.repeat == Player.REPEAT_MODE_ALL) {
            Icon(Icons.Default.SkipNext, contentDescription = "Next", modifier = Modifier.size(36.dp))
        }
        IconButton(onClick = { MusicPlayer.cycleRepeat() }) {
            Icon(if (MusicPlayer.repeat == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                contentDescription = when (MusicPlayer.repeat) {
                    Player.REPEAT_MODE_ALL -> "Repeat all"
                    Player.REPEAT_MODE_ONE -> "Repeat one"
                    else -> "Repeat off"
                },
                tint = if (MusicPlayer.repeat != Player.REPEAT_MODE_OFF) accent else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        TextButton(onClick = onAddToPlaylist) {
            Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null); Spacer(Modifier.width(6.dp)); Text("Add to playlist")
        }
        val lib = MusicPlayer.libraryId
        if (lib != null && t.albumId.isNotEmpty()) {
            TextButton(onClick = { MusicPlayer.nowPlayingOpen = false; viewModel.goToMusic(lib) { it.openAlbum(t.albumId) } }) {
                Icon(Icons.Default.Album, contentDescription = null); Spacer(Modifier.width(6.dp)); Text("Album")
            }
            TextButton(onClick = { MusicPlayer.nowPlayingOpen = false; viewModel.goToMusic(lib) { it.openArtistOfAlbum(t.albumId) } }) {
                Icon(Icons.Default.Person, contentDescription = null); Spacer(Modifier.width(6.dp)); Text("Artist")
            }
        }
    }
    MusicPlayer.error?.let {
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp))
    }
}

/** The queue: the track playing marked, a tap plays one, each has Move up, Move down and Remove. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.PhoneQueue(onSave: () -> Unit) {
    val queue = MusicPlayer.queue
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (MusicPlayer.index - 1).coerceAtLeast(0))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("${queue.size} songs", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f))
        TextButton(onClick = onSave) { Text("Save as playlist") }
        TextButton(onClick = { MusicPlayer.clearAfterCurrent() }, enabled = MusicPlayer.index < queue.size - 1) { Text("Clear") }
    }
    LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth()) {
        itemsIndexed(queue, key = { _, e -> e.key }) { i, e ->
            val now = i == MusicPlayer.index
            var menu by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().clickable { MusicPlayer.skipTo(i) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    MusicCover(e.track.cover?.let { MusicPlayer.server?.absoluteUrl(com.vargon.weirdstreamer.api.models.sizedCover(it, 300)) }, Modifier.fillMaxSize(), Icons.Default.MusicNote)
                    if (now) Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.VolumeUp, contentDescription = "Playing", tint = androidx.compose.ui.graphics.Color.White)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Text(e.track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge,
                        color = if (now) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (now) FontWeight.SemiBold else null)
                    if (e.track.artist.isNotEmpty()) Text(e.track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(musicTime(e.track.duration), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
                    DropdownMenu(border = phoneMenuBorder(), expanded = menu, onDismissRequest = { menu = false }) {
                        if (i > 0) DropdownMenuItem(text = { Text("Move up") }, onClick = { menu = false; MusicPlayer.move(i, i - 1) })
                        if (i < queue.size - 1) DropdownMenuItem(text = { Text("Move down") }, onClick = { menu = false; MusicPlayer.move(i, i + 1) })
                        if (i > MusicPlayer.index + 1) DropdownMenuItem(text = { Text("Play next") }, onClick = { menu = false; MusicPlayer.move(i, MusicPlayer.index + 1) })
                        DropdownMenuItem(text = { Text("Remove") }, leadingIcon = { Icon(Icons.Default.Close, null) },
                            onClick = { menu = false; MusicPlayer.remove(i) })
                    }
                }
            }
        }
    }
}
