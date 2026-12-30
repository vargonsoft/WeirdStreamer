package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlaylistRemove
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.ContinueItem
import com.vargon.weirdstreamer.api.models.Playback
import com.vargon.weirdstreamer.downloads.DownloadItem
import com.vargon.weirdstreamer.downloads.DownloadStore
import com.vargon.weirdstreamer.downloads.LocalProgress
import com.vargon.weirdstreamer.downloads.downloadsInOrder
import com.vargon.weirdstreamer.downloads.titleLines
import com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme
import java.util.Locale
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.automirrored.filled.List

// Playback progress, shared by the phone and TV screens: a progress line along the bottom of a
// thumbnail or poster, a check once watched, and the Continue Watching row.

/** A progress line at the bottom of the box and a check in its corner once watched. */
@Composable
fun BoxScope.WatchProgressOverlay(
    fraction: Float,
    watched: Boolean,
    barHeight: Dp = 4.dp,
    badgeSize: Dp = 22.dp,
    accent: Color = WeirdStreamerTheme.spec.progressColor.takeOrElse { MaterialTheme.colorScheme.primary },
    onAccent: Color = WeirdStreamerTheme.spec.progressLabel.takeOrElse { MaterialTheme.colorScheme.onPrimary }
) {
    if (fraction > 0f) {
        Box(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().height(barHeight)
                .background(Color.Black.copy(alpha = 0.55f))
        ) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(accent))
        }
    }
    if (watched) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = barHeight + 6.dp)
                .size(badgeSize).clip(CircleShape).background(accent)
        ) {
            Icon(Icons.Default.Check, contentDescription = "Watched", tint = onAccent,
                modifier = Modifier.size(badgeSize * 0.7f))
        }
    }
}

/** [WatchProgressOverlay] for one video's [playback]. */
@Composable
fun BoxScope.PlaybackOverlay(
    playback: Playback?,
    duration: Double?,
    barHeight: Dp = 4.dp,
    badgeSize: Dp = 22.dp,
    accent: Color = WeirdStreamerTheme.spec.progressColor.takeOrElse { MaterialTheme.colorScheme.primary },
    onAccent: Color = WeirdStreamerTheme.spec.progressLabel.takeOrElse { MaterialTheme.colorScheme.onPrimary }
) {
    WatchProgressOverlay(playback?.fraction(duration) ?: 0f, playback?.watched == true, barHeight, badgeSize, accent, onAccent)
}

/** "1:23:45" or "12:34". */
fun clockText(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(Locale.US, "%d:%02d", m, sec)
}

/** "23 min left", for a video in progress. */
/** A card's last line: when it arrived on Recently Added; "Up next" for the episode after one finished, else the time left. */
fun continueNote(item: ContinueItem): String? =
    item.addedAt?.let { addedText(it) } ?: if (item.upNext) "Up next" else timeLeftText(item.playback, item.duration)

/** When a video arrived, in days on this device's calendar: "Added 2 days ago". */
fun addedText(seconds: Long): String {
    val day = java.time.Instant.ofEpochSecond(seconds).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    val days = java.time.temporal.ChronoUnit.DAYS.between(day, java.time.LocalDate.now())
    fun count(n: Long, unit: String) = "Added $n $unit${if (n == 1L) "" else "s"} ago"
    return when {
        days <= 0 -> "Added today"
        days == 1L -> "Added yesterday"
        days < 30 -> count(days, "day")
        days < 365 -> count(days / 30, "month")
        else -> count(days / 365, "year")
    }
}

fun timeLeftText(playback: Playback?, duration: Double?): String? {
    val p = playback ?: return null
    val total = p.duration.takeIf { it > 0 } ?: duration ?: return null
    if (p.resumeAt <= 0 || total <= 0) return null
    return "${((total - p.position) / 60).toInt().coerceAtLeast(1)} min left"
}

/**
 * Phone: Continue Watching and Recently Added, rows of videos (nothing when there are none), with
 * [downloads] (the server's front page) a Downloads row after them.
 */
@Composable
fun PhoneContinueRow(viewModel: MediaViewModel, modifier: Modifier = Modifier, sidePadding: Dp = 16.dp,
                     downloads: List<DownloadItem> = emptyList()) {
    Column(modifier = modifier) {
        PhoneVideoRow(viewModel, "Continue Watching", viewModel.continueItems, sidePadding)
        if (viewModel.atFrontPage) PhoneVideoRow(viewModel, PLAYLIST_HEADING, viewModel.playlistItems, sidePadding)
        if (viewModel.atFrontPage) PhoneVideoRow(viewModel, SLIDESHOWS_HEADING, viewModel.slideshows.list.map { it.asCard() }, sidePadding)
        viewModel.newRows.forEach { (heading, items) -> PhoneVideoRow(viewModel, heading, items, sidePadding) }
        PhoneDownloadsRow(viewModel, downloads, sidePadding)
        // A library's own Guide's row last, just above the folders (the home screen's is a tile among its libraries)
        viewModel.guideRow?.takeIf { it.isNotEmpty() }?.let { lib ->
            PhoneButton(onClick = { viewModel.openGuide(lib) },
                modifier = Modifier.padding(start = sidePadding, end = sidePadding, top = 12.dp, bottom = 4.dp)) {
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.LiveTv, contentDescription = null)
                Text("Guide", modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** The account's finished downloads from the server being browsed, in the Downloads list's order, kept current. */
@Composable
fun rememberReadyDownloads(viewModel: MediaViewModel): List<DownloadItem> {
    val all by DownloadStore.items.collectAsState()
    val server = viewModel.currentSource?.serverAddress
    return remember(all, server) {
        downloadsInOrder(DownloadStore.mine(all).filter { d ->
            d.serverAddress == server && d.state == DownloadItem.State.DONE && d.localFile?.let { java.io.File(it).exists() } == true
        })
    }
}

/** Phone: a row of downloads ready to watch (nothing when there are none); a card plays its file. */
@Composable
fun PhoneDownloadsRow(viewModel: MediaViewModel, items: List<DownloadItem>, sidePadding: Dp) {
    if (items.isEmpty()) return
    Text("Downloads", style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(start = sidePadding, end = sidePadding, top = 12.dp, bottom = 8.dp))
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = sidePadding)
    ) {
        items(items, key = { it.id }) { d -> PhoneDownloadCard(viewModel, d) }
    }
}

@Composable
private fun PhoneDownloadCard(viewModel: MediaViewModel, d: DownloadItem) {
    val (title, subtitle) = d.titleLines
    Column(modifier = Modifier.width(200.dp).clickable { viewModel.playDownload(d) }) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Icon(Icons.Default.Movie, contentDescription = null, modifier = Modifier.size(32.dp))
            val thumb = d.thumbFile?.let { java.io.File(it) }?.takeIf { it.exists() } ?: d.thumbnailUrl
            if (thumb != null) {
                coil.compose.AsyncImage(model = thumb, contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            // Progress played on this phone, offline or not.
            LocalProgress.get(d.serverAddress, d.sourcePath)?.let { p ->
                val total = d.durationSeconds
                WatchProgressOverlay(if (!p.ended && p.position >= 10 && total > 0) (p.position / total).toFloat() else 0f, p.ended)
            }
        }
        Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp))
        subtitle?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PhoneVideoRow(viewModel: MediaViewModel, heading: String, items: List<ContinueItem>, sidePadding: Dp) {
    if (items.isEmpty()) return
    val playlist = heading == PLAYLIST_HEADING
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = sidePadding, end = sidePadding, top = 12.dp, bottom = 8.dp)) {
        Text(heading, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
        if (playlist) {
            androidx.compose.material3.TextButton(onClick = { viewModel.editPlaylist() }, contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.padding(start = 8.dp).height(32.dp)) {
                val more = viewModel.playlistPaths.size - items.size
                Text(if (more > 0) "Edit all ${viewModel.playlistPaths.size}" else "Edit")
            }
        }
    }
    // Where each row was scrolled to, back from what a card opened
    val state = rememberKeptList(viewModel, "row:" + viewModel.rowKey(heading))
    LazyRow(
        state = state,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = sidePadding)
    ) {
        items(items, key = { it.path }) { item -> PhoneContinueCard(viewModel, item, playlist) }
    }
}

/**
 * A Continue Watching or Recently Added card: a tap plays it (from where it stopped); a long press or its ⋮ opens its menu:
 * Resume and Play from start (or Play, not started), Jump to Episode (or Movie, or Video) and Remove from its row.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PhoneContinueCard(viewModel: MediaViewModel, item: ContinueItem, playlist: Boolean) {
    val show = viewModel.slideshows.ofCard(item)
    val (title, subtitle) = if (show != null) show.name to itemsText(show.count) else item.titleLines
    var menu by remember { mutableStateOf(false) }
    Column(modifier = Modifier.width(200.dp).combinedClickable(
        onClick = {
            if (show != null) viewModel.slideshows.play(show.id)
            else if (playlist) viewModel.playPlaylistItem(item) else viewModel.playContinue(item)
        }, onLongClick = { menu = true })) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            if (show?.pictures.isNullOrEmpty()) Icon(if (show != null) Icons.Default.Slideshow else if (item.track != null) Icons.Default.MusicNote else Icons.Default.Movie, contentDescription = null, modifier = Modifier.size(32.dp))
            if (show != null) SlideshowCollage(viewModel, show) else ContinueImage(viewModel, item, Modifier.fillMaxSize())
            PlaybackOverlay(item.playback, item.duration)
            // ⋮ opens the same menu as a long press, at the button
            Box(Modifier.align(Alignment.TopEnd)) {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp)) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(26.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f))
                    ) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More", tint = Color.White,
                            modifier = Modifier.size(16.dp))
                    }
                }
                if (show != null) androidx.compose.material3.DropdownMenu(border = phoneMenuBorder(), expanded = menu, onDismissRequest = { menu = false }) {
                    slideshowActions(viewModel, show).forEach { a ->
                        androidx.compose.material3.DropdownMenuItem(text = { Text(a.label) }, onClick = { menu = false; a.run() })
                    }
                } else PhoneContinueMenu(viewModel, item, playlist, menu) { menu = false }
            }
        }
        Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp))
        subtitle?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        continueNote(item)?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A card's long-press menu (see [PhoneContinueCard]). */
@Composable
private fun PhoneContinueMenu(viewModel: MediaViewModel, item: ContinueItem, playlist: Boolean, expanded: Boolean, close: () -> Unit) {
    val resumeAt = item.playback?.resumeAt ?: 0.0
    val play = { fromStart: Boolean -> if (playlist) viewModel.playPlaylistItem(item, fromStart = fromStart) else viewModel.playContinue(item, fromStart = fromStart) }
    androidx.compose.material3.DropdownMenu(expanded = expanded, onDismissRequest = close) {
        val entry = @Composable { text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit ->
            androidx.compose.material3.DropdownMenuItem(text = { Text(text) }, leadingIcon = { Icon(icon, contentDescription = null) },
                onClick = { close(); action() })
        }
        if (resumeAt > 0) {
            entry("Resume from ${clockText(resumeAt)}", Icons.Default.PlayArrow) { play(false) }
            entry("Play from start", Icons.Default.Replay) { play(true) }
        } else {
            entry("Play", Icons.Default.PlayArrow) { play(false) }
        }
        entry(item.jumpLabel, Icons.AutoMirrored.Filled.List) { viewModel.jumpToContinue(item) }
        val listed = item.path in viewModel.playlistPaths
        playlistAction(viewModel, item.path).let { entry(it.label, if (listed) Icons.Default.PlaylistRemove else Icons.AutoMirrored.Filled.PlaylistAdd, it.run) }
        slideshowAction(viewModel, item.path, item.titleLines.first).let { entry(it.label, Icons.Default.Slideshow, it.run) }
        if (playlist) entry("Edit My Playlist", Icons.Default.Edit) { viewModel.editPlaylist() }
        else if (item.addedAt != null) entry("Remove from Recently Added", Icons.Default.Close) { viewModel.removeFromNewAdditions(item) }
        else entry("Remove from Continue Watching", Icons.Default.Close) { viewModel.removeFromContinue(item) }
    }
}

/** The picture for a Continue Watching entry: the episode still, the backdrop, or the thumbnail; a song's cover. */
fun continueImage(viewModel: MediaViewModel, item: ContinueItem): String? =
    if (item.track != null) viewModel.serverUrl(item.track.cover?.let { com.vargon.weirdstreamer.api.models.sizedCover(it, 300) }) else viewModel.serverUrl(item.metadata?.still) ?: viewModel.serverUrl(item.metadata?.backdrop)
        ?: viewModel.serverUrl(item.thumbnailUrl)

/** [continueImage] drawn: filling the card, or a song's square cover whole. */
@Composable
fun ContinueImage(viewModel: MediaViewModel, item: ContinueItem, modifier: Modifier) {
    val url = continueImage(viewModel, item) ?: return
    if (item.track == null) RemoteImage(url, modifier)
    else coil.compose.AsyncImage(model = url, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Fit, modifier = modifier)
}

/**
 * A list's scroll, kept by the view model under [key] while something opened from it covers it (a player, a
 * title page), and taken up again as it's drawn: it never shows its top first.
 */
@Composable
fun rememberKeptList(viewModel: MediaViewModel, key: String): androidx.compose.foundation.lazy.LazyListState {
    val state = remember(key) { (viewModel.screenScroll[key] ?: (0 to 0)).let { androidx.compose.foundation.lazy.LazyListState(it.first, it.second) } }
    androidx.compose.runtime.LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
            .collect { viewModel.screenScroll[key] = it }
    }
    return state
}

/** Rows that arrive late (a slow server) go in above the page's first item: still at its top, it shows them. */
@Composable
fun KeepAtTop(rows: Boolean, page: Any?, firstVisible: () -> Int, toTop: suspend () -> Unit) {
    val had = remember(page) { booleanArrayOf(rows) }
    androidx.compose.runtime.LaunchedEffect(page, rows) {
        if (rows && !had[0]) {
            androidx.compose.runtime.withFrameNanos { }
            if (firstVisible() <= 1) toTop()
        }
        had[0] = rows
    }
}

/** [rememberKeptList] for a grid. */
@Composable
fun rememberKeptGrid(viewModel: MediaViewModel, key: String): androidx.compose.foundation.lazy.grid.LazyGridState {
    val state = remember(key) { (viewModel.screenScroll[key] ?: (0 to 0)).let { androidx.compose.foundation.lazy.grid.LazyGridState(it.first, it.second) } }
    androidx.compose.runtime.LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
            .collect { viewModel.screenScroll[key] = it }
    }
    return state
}

/** A video that has been downloaded: play the download, or stream it from the server. */
@Composable
fun PhoneSourceDialog(viewModel: MediaViewModel) {
    val choice = viewModel.sourceChoice ?: return
    val name = viewModel.getFileItemForPath(choice.path)?.name ?: choice.path.substringAfterLast('/')
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { viewModel.chooseSource(null) },
        title = { Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("This video is downloaded on this phone.", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                PhoneButton(onClick = { viewModel.chooseSource(true) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(androidx.compose.material.icons.Icons.Default.DownloadDone, contentDescription = null)
                    androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                    Text("Play the download")
                }
                PhoneSecondaryButton(onClick = { viewModel.chooseSource(false) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(androidx.compose.material.icons.Icons.Default.Cloud, contentDescription = null)
                    androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                    Text("Stream from the server")
                }
            }
        },
        confirmButton = {},
        dismissButton = { PhoneSecondaryButton(onClick = { viewModel.chooseSource(null) }) { Text("Cancel") } }
    )
}

/** Phone folder view: Resume or Play from start, for a partly watched video. */
@Composable
fun PhoneResumeDialog(viewModel: MediaViewModel) {
    val item = viewModel.resumeChoice ?: return
    val resumeAt = viewModel.resumeSeconds(item.path)
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { viewModel.chooseResume(null) },
        title = { Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                timeLeftText(viewModel.playbackFor(item.path), item.duration)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp))
                }
                PhoneButton(onClick = { viewModel.chooseResume(false) },
                    modifier = Modifier.fillMaxWidth()) {
                    Icon(androidx.compose.material.icons.Icons.Default.PlayArrow, contentDescription = null)
                    androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                    Text("Resume from ${clockText(resumeAt)}")
                }
                PhoneSecondaryButton(onClick = { viewModel.chooseResume(true) },
                    modifier = Modifier.fillMaxWidth()) {
                    Icon(androidx.compose.material.icons.Icons.Default.Replay, contentDescription = null)
                    androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                    Text("Play from start")
                }
            }
        },
        confirmButton = {},
        dismissButton = { PhoneSecondaryButton(onClick = { viewModel.chooseResume(null) }) { Text("Cancel") } }
    )
}

/**
 * A season's progress as a ring in [color]: dimmed and dashed while none of it is watched, then a
 * solid track with an arc for the share watched ([fraction], 0 to 1), whole once it all is.
 */
@Composable
fun SeasonProgressRing(fraction: Float, color: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    androidx.compose.foundation.Canvas(modifier.size(size)) {
        val width = this.size.minDimension * 0.14f
        val inset = width / 2
        val arcSize = androidx.compose.ui.geometry.Size(this.size.width - width, this.size.height - width)
        val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
        if (fraction <= 0f) {
            // Six long dashes, evenly around from the top (the circumference divides into them exactly), as on the web
            val segment = (Math.PI * arcSize.width).toFloat() / 6
            drawArc(color.copy(alpha = 0.45f), -90f, 360f, false, topLeft, arcSize,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width,
                    pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(segment * 0.7f, segment * 0.3f))))
        } else {
            drawArc(color.copy(alpha = 0.3f), 0f, 360f, false, topLeft, arcSize,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width))
            drawArc(color, -90f, 360f * fraction.coerceAtMost(1f), false, topLeft, arcSize,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        }
    }
}

/** "10 Episodes", or "1 Episode". */
fun episodeCountText(count: Int) = if (count == 1) "1 Episode" else "$count Episodes"

/** The episode with the file [path] (a client path), as (season index, episode index), or null. */
fun episodeAt(seasons: List<com.vargon.weirdstreamer.api.models.LibrarySeason>, path: String?): Pair<Int, Int>? {
    if (path == null) return null
    seasons.forEachIndexed { si, s ->
        s.episodes.forEachIndexed { ei, e -> if (e.files.any { it.path == path }) return si to ei }
    }
    return null
}

/**
 * Where a show picks up, as (season index, episode index): the episode played most recently if it's
 * unfinished, else the one after it (on into the next season, skipping specials unless it's one);
 * [justPlayed] (back from the player) counts as the most recent. Null when none has been played.
 */
fun upNext(seasons: List<com.vargon.weirdstreamer.api.models.LibrarySeason>, justPlayed: String?): Pair<Int, Int>? {
    data class At(val season: Int, val episode: Int, val ep: com.vargon.weirdstreamer.api.models.LibraryEpisode, val number: Int)
    val all = seasons.flatMapIndexed { si, s -> s.episodes.mapIndexed { ei, e -> At(si, ei, e, s.season) } }
    val played = { a: At -> a.ep.files.any { it.playback?.let { p -> p.watched || p.resumeAt > 0 } == true } }
    val latest = all.indexOfFirst { a -> justPlayed != null && a.ep.files.any { it.path == justPlayed } }.takeIf { it >= 0 }
        ?: all.indices.filter { played(all[it]) }.maxByOrNull { i -> all[i].ep.files.maxOf { it.playback?.updatedAt ?: 0L } }
        ?: return null
    val at = all[latest]
    val finished = at.ep.files.any { it.playback?.watched == true } && at.ep.files.none { (it.playback?.resumeAt ?: 0.0) > 0 && it.playback?.watched != true }
    val next = if (!finished) at else
        all.drop(latest + 1).firstOrNull { it.number != 0 || at.number == 0 } ?: at
    return next.season to next.episode
}
