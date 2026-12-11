package com.vargon.weirdstreamer.ui.components

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.downloads.DownloadStore
import com.vargon.weirdstreamer.music.MusicBrowser
import com.vargon.weirdstreamer.music.MusicDownload
import com.vargon.weirdstreamer.music.MusicDownloadGroup
import com.vargon.weirdstreamer.music.MusicDownloads
import com.vargon.weirdstreamer.music.MusicPlayer
import com.vargon.weirdstreamer.repository.ServerRepository
import java.io.File

// Music downloads on the phone (docs/MUSIC.md, Phase 7): an album's, artist's or playlist's Download (the
// quality dialog), its state on its page, the list in Settings › Downloads and the row offline.

/** How far a group's download has come. */
internal data class MusicDownloadState(val group: MusicDownloadGroup?, val done: Int, val total: Int, val failed: Int, val bytes: Long) {
    val downloading get() = group != null && done + failed < total
}

@Composable
internal fun rememberMusicDownload(serverAddress: String, account: String?, groupId: String): MusicDownloadState {
    val groups by MusicDownloads.groups.collectAsState()
    val tracks by MusicDownloads.tracks.collectAsState()
    return remember(groups, tracks, serverAddress, account, groupId) {
        val g = groups.firstOrNull { it.id == groupId && it.serverAddress == serverAddress && it.account == account }
        musicDownloadState(g, tracks)
    }
}

internal fun musicDownloadState(g: MusicDownloadGroup?, all: List<MusicDownload>): MusicDownloadState {
    if (g == null) return MusicDownloadState(null, 0, 0, 0, 0)
    val list = MusicDownloads.tracksIn(g, all)
    return MusicDownloadState(g, list.count { it.state == MusicDownload.State.DONE }, list.size,
        list.count { it.state == MusicDownload.State.FAILED }, MusicDownloads.bytes(list))
}

/** "12 songs · 84 MB", "Downloading 3 of 12", "11 of 12 songs · 1 failed". */
internal fun musicDownloadText(s: MusicDownloadState): String = when {
    s.downloading -> "Downloading ${s.done + 1} of ${s.total}"
    s.failed > 0 -> "${s.done} of ${s.total} songs · ${s.failed} failed"
    else -> listOf("${s.total} song${if (s.total == 1) "" else "s"}", formatBytes(s.bytes)).filter { it.isNotEmpty() }.joinToString(" · ")
}

/**
 * The Download button of an album's, artist's or playlist's page: Download (asks the quality), its progress while
 * it downloads, and once done a tap offers to remove it.
 */
@Composable
internal fun PhoneMusicDownloadButton(music: MusicBrowser, groupId: String, onDownload: () -> Unit) {
    val state = rememberMusicDownload(music.repo.address, music.account, groupId)
    var removing by remember { mutableStateOf(false) }
    IconButton(onClick = { if (state.group == null) onDownload() else removing = true }) {
        when {
            state.group == null -> Icon(Icons.Default.Download, contentDescription = "Download")
            state.downloading -> CircularProgressIndicator(
                progress = { if (state.total > 0) state.done.toFloat() / state.total else 0f },
                modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
            state.failed > 0 -> Icon(Icons.Default.ErrorOutline, contentDescription = "Some songs didn't download",
                tint = MaterialTheme.colorScheme.error)
            else -> Icon(Icons.Default.DownloadDone, contentDescription = "Downloaded", tint = MaterialTheme.colorScheme.primary)
        }
    }
    if (removing) state.group?.let { g ->
        PhoneRemoveMusicDownload(g, state, onRetry = { onDownload() }) { removing = false }
    }
}

/** Remove a download (or try its failed songs again). Songs another download holds stay. */
@Composable
internal fun PhoneRemoveMusicDownload(g: MusicDownloadGroup, state: MusicDownloadState, onRetry: (() -> Unit)? = null, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(g.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(musicDownloadText(state))
                Text("Quality: " + (MusicDownloads.QUALITIES.firstOrNull { it.first == g.quality }?.second ?: g.quality),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Removing it deletes its songs from this phone, except those another download has.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            PhoneButton(onClick = { MusicDownloads.remove(g); onDismiss() }, destructive = true) { Text("Remove download") }
        },
        dismissButton = {
            Row {
                if (onRetry != null && state.failed > 0) PhoneSecondaryButton(onClick = { onDismiss(); onRetry() }) { Text("Try again") }
                Spacer(Modifier.width(8.dp))
                PhoneSecondaryButton(onClick = onDismiss) { Text("Close") }
            }
        }
    )
}

/** The quality dialog for the download [MusicBrowser.downloadAsk] names. */
@Composable
internal fun PhoneMusicDownloadDialog(music: MusicBrowser) {
    val ask = music.downloadAsk ?: return
    var quality by remember(ask) { mutableStateOf(MusicDownloads.lastQuality) }
    AlertDialog(
        onDismissRequest = { music.downloadAsk = null },
        title = { Text("Download ${ask.group.name}") },
        text = {
            Column {
                MusicDownloads.QUALITIES.forEach { (value, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { quality = value }.padding(vertical = 2.dp)) {
                        RadioButton(selected = quality == value, onClick = { quality = value })
                        Column {
                            Text(label)
                            Text(when (value) {
                                "original" -> "The files as they are (songs this phone can't play are converted)"
                                "256k" -> "About 2 MB a minute"
                                else -> "About 1 MB a minute"
                            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (DownloadStore.wifiOnly) {
                    Text("Downloads use Wi-Fi only. You can change this in Settings › Downloads.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = { PhoneButton(onClick = { music.download(ask, quality) }) { Text("Download") } },
        dismissButton = { PhoneSecondaryButton(onClick = { music.downloadAsk = null }) { Text("Cancel") } }
    )
}

/** Plays a downloaded group's songs (those downloaded), from their files. */
internal fun playMusicDownload(context: Context, repo: ServerRepository, g: MusicDownloadGroup) {
    val tracks = MusicDownloads.tracksIn(g).filter { it.state == MusicDownload.State.DONE }.map { it.track }
    if (tracks.isNotEmpty()) MusicPlayer.play(context, repo, g.library, tracks)
}

@Composable
private fun MusicDownloadCover(g: MusicDownloadGroup, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.MusicNote, contentDescription = null, modifier = Modifier.size(28.dp))
        g.coverFile?.let(::File)?.takeIf { it.exists() }?.let {
            coil.compose.AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/** The account's music downloads from [repo], for Settings › Downloads: each with its state, a tap plays it, ✕ removes it. */
@Composable
internal fun PhoneMusicDownloadList(repo: ServerRepository) {
    val context = LocalContext.current
    val groups by MusicDownloads.groups.collectAsState()
    val tracks by MusicDownloads.tracks.collectAsState()
    val account = DownloadStore.accountOf(repo.address)
    val mine = remember(groups, account) { MusicDownloads.groupsOf(repo.address, account, groups).sortedByDescending { it.createdAt } }
    var removing by remember { mutableStateOf<MusicDownloadGroup?>(null) }
    if (mine.isEmpty()) return
    Column {
        Text("Music", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
        mine.forEach { g ->
            val state = musicDownloadState(g, tracks)
            Row(verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable(enabled = state.done > 0) { playMusicDownload(context, repo, g) }
                    .padding(horizontal = 16.dp, vertical = 6.dp)) {
                MusicDownloadCover(g, Modifier.size(48.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(g.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOf(g.detail, musicDownloadText(state)).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                        color = if (state.failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { removing = g }) { Icon(Icons.Default.Close, contentDescription = "Remove download") }
            }
        }
    }
    removing?.let { g -> PhoneRemoveMusicDownload(g, musicDownloadState(g, tracks)) { removing = null } }
}

/** The account's downloaded music from the server open, as a row of covers (offline and on the front page). */
@Composable
fun PhoneMusicDownloadsRow(viewModel: MediaViewModel, sidePadding: Dp) {
    val context = LocalContext.current
    val repo = viewModel.connectedServer ?: return
    val groups by MusicDownloads.groups.collectAsState()
    val tracks by MusicDownloads.tracks.collectAsState()
    val account = DownloadStore.accountOf(repo.address)
    val ready = remember(groups, tracks, account) {
        MusicDownloads.groupsOf(repo.address, account, groups).sortedByDescending { it.createdAt }
            .filter { g -> MusicDownloads.tracksIn(g, tracks).any { it.state == MusicDownload.State.DONE } }
    }
    if (ready.isEmpty()) return
    Text("Downloaded music", style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(start = sidePadding, end = sidePadding, top = 12.dp, bottom = 8.dp))
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(horizontal = sidePadding)) {
        items(ready, key = { it.id }) { g ->
            Column(Modifier.width(120.dp).clickable { playMusicDownload(context, repo, g) }) {
                MusicDownloadCover(g, Modifier.fillMaxWidth().aspectRatio(1f))
                Text(g.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp))
                Text(g.detail, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A downloaded song's mark in its row. */
@Composable
internal fun MusicDownloadedMark(music: MusicBrowser, path: String) {
    val tracks by MusicDownloads.tracks.collectAsState()
    val done = remember(tracks, path) { MusicDownloads.find(music.repo.address, music.account, path)?.state == MusicDownload.State.DONE }
    if (done) Icon(Icons.Default.DownloadDone, contentDescription = "Downloaded", tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 6.dp).size(16.dp))
}
