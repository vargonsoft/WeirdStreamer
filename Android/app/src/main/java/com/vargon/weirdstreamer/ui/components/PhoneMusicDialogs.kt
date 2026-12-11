package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vargon.weirdstreamer.api.models.MusicAlbum
import com.vargon.weirdstreamer.api.models.MusicPlaylist
import com.vargon.weirdstreamer.api.models.MusicRelease
import com.vargon.weirdstreamer.api.models.MusicTrack
import com.vargon.weirdstreamer.music.MusicBrowser
import com.vargon.weirdstreamer.music.MusicFix
import com.vargon.weirdstreamer.music.MusicPlaylists
import com.vargon.weirdstreamer.music.musicLength
import com.vargon.weirdstreamer.repository.ServerRepository

/** Makes a playlist of [tracks]; [then] gets the message to show. */
internal fun savePlaylist(repo: ServerRepository, name: String, tracks: List<MusicTrack>, then: (String) -> Unit) =
    MusicPlaylists.create(repo, name, tracks, then)

/** Add to playlist: the account's playlists, or a new one. */
@Composable
fun PhoneAddToPlaylistDialog(repo: ServerRepository, tracks: List<MusicTrack>, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var playlists by remember { mutableStateOf<List<MusicPlaylist>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { MusicPlaylists.list(repo) { list, e -> playlists = list.orEmpty(); error = e } }
    if (naming) {
        PhoneTextDialog("New playlist", "", "Make", onDismiss = { naming = false; onDismiss() }) { name ->
            if (name.isNotBlank()) MusicPlaylists.create(repo, name, tracks) { onDone(if (it.startsWith("Saved")) "Added to ${name.trim()}" else it) }
        }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (tracks.size == 1) "Add “${tracks[0].title}” to" else "Add ${tracks.size} songs to") },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                item {
                    Row(Modifier.fillMaxWidth().clickable { naming = true }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(12.dp))
                        Text("New playlist", style = MaterialTheme.typography.bodyLarge)
                    }
                }
                when {
                    error != null -> item { Text(error!!, color = MaterialTheme.colorScheme.error) }
                    playlists == null -> item { CircularProgressIndicator() }
                }
                items(playlists.orEmpty(), key = { it.id }) { p ->
                    Row(Modifier.fillMaxWidth().clickable { onDismiss(); MusicPlaylists.add(repo, p, tracks, onDone) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(musicLength(p.trackCount, p.duration), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { PhoneSecondaryButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** One release found: its cover, names and details, and how well it fits the album's files. */
internal fun releaseDetails(r: MusicRelease): String = listOfNotNull(
    r.date?.takeIf { it.isNotEmpty() }, r.country?.takeIf { it.isNotEmpty() }, r.label?.takeIf { it.isNotEmpty() },
    r.formats?.takeIf { it.isNotEmpty() }, "${r.trackCount} tracks", r.note?.takeIf { it.isNotEmpty() },
    r.score.takeIf { it >= 0 }?.let { "${(it * 100).toInt()}% fit" }
).joinToString(" · ")

/** What the album's match is now. */
internal fun matchSummary(fix: MusicFix): String {
    val m = fix.info?.match ?: return "Not looked up yet"
    return when (m.state) {
        "matched" -> (m.release?.let { "${it.title} · ${it.artist}" } ?: "Matched") +
            (m.source?.takeIf { it.isNotEmpty() }?.let { " (by $it${if (m.byHand) ", by hand" else ""})" } ?: "")
        "tags" -> "Its files' tags, by hand"
        "none" -> "No match" + if (m.byHand) ", by hand" else ""
        else -> m.state
    }
}

/** Fix an album's match (admins): full screen, as the web's Fix dialog. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhoneMusicFixSheet(music: MusicBrowser, album: MusicAlbum) {
    val fix = remember(album.id) { MusicFix(music.repo, music.lib, album) { id -> music.matchChanged(id) } }
    DisposableEffect(fix) { onDispose { fix.close() } }
    val close = { music.fixing = null }
    var confirming by remember { mutableStateOf<MusicRelease?>(null) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            LazyColumn(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Fix ${album.title}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f),
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = close) { Icon(Icons.Default.Close, contentDescription = "Close") }
                    }
                    Text("Now: " + matchSummary(fix), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
                    fix.info?.tags?.takeIf { it.isNotEmpty() }?.let { tags ->
                        Text("${tags.size} files" + (tags.firstOrNull()?.artist?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedTextField(value = fix.albumQuery, onValueChange = { fix.albumQuery = it }, label = { Text("Album") },
                        singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    OutlinedTextField(value = fix.artistQuery, onValueChange = { fix.artistQuery = it }, label = { Text("Artist") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                        PhoneButton(onClick = { fix.search() }, enabled = !fix.busy) { Text("Search") }
                        if (fix.info?.fingerprint == true) PhoneSecondaryButton(onClick = { fix.fingerprint() }, enabled = !fix.busy) { Text("By fingerprint") }
                        if (fix.info?.match?.release != null) PhoneSecondaryButton(onClick = { fix.loadCovers() }, enabled = !fix.busy) { Text("Choose cover") }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { fix.save("tags") }, enabled = !fix.busy) { Text("Use the files' tags") }
                        TextButton(onClick = { fix.save("none") }, enabled = !fix.busy) { Text("No match") }
                        TextButton(onClick = { fix.save("reset") }, enabled = !fix.busy) { Text("Match again by itself") }
                    }
                    if (fix.busy) CircularProgressIndicator(Modifier.padding(8.dp))
                    fix.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp)) }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                }
                fix.covers?.let { covers ->
                    item {
                        Text("Choose a cover", style = MaterialTheme.typography.titleMedium)
                        if (covers.isEmpty()) Text("The Cover Art Archive has no pictures of this release.")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(vertical = 8.dp)) {
                            covers.forEach { c ->
                                Column(Modifier.width(104.dp).clickable { fix.save("cover", cover = c.id) }) {
                                    MusicCover(c.thumb, Modifier.fillMaxWidth())
                                    Text((if (c.front) listOf("Front") else c.types.orEmpty()).joinToString(", "),
                                        style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                }
                            }
                        }
                    }
                }
                fix.results?.let { results ->
                    item { Text(fix.resultsTitle, style = MaterialTheme.typography.titleMedium) }
                    if (results.isEmpty()) item { Text("Nothing found.", modifier = Modifier.padding(vertical = 8.dp)) }
                    items(results, key = { "r:" + it.id }) { r ->
                        Row(Modifier.fillMaxWidth().clickable { confirming = r }.padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
                            MusicCover(r.cover, Modifier.size(64.dp), Icons.Default.Album)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(r.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(r.artist, style = MaterialTheme.typography.bodyMedium)
                                Text(releaseDetails(r), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (!r.groupId.isNullOrEmpty()) TextButton(onClick = { fix.editions(r) }, enabled = !fix.busy) { Text("Other editions") }
                            }
                        }
                    }
                }
            }
        }
    }
    confirming?.let { r ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text("Match to ${r.title}?") },
            text = { Text(r.artist + "\n" + releaseDetails(r)) },
            confirmButton = { PhoneButton(onClick = { confirming = null; fix.save("release", release = r.id) }) { Text("Match") } },
            dismissButton = { PhoneSecondaryButton(onClick = { confirming = null }) { Text("Cancel") } }
        )
    }
}
