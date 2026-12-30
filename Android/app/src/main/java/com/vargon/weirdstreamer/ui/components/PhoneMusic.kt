package com.vargon.weirdstreamer.ui.components

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.MusicAlbum
import com.vargon.weirdstreamer.api.models.MusicTrack
import com.vargon.weirdstreamer.music.ALBUM_SORTS
import com.vargon.weirdstreamer.music.MusicBrowser
import com.vargon.weirdstreamer.music.MusicPage
import com.vargon.weirdstreamer.music.MusicPlayer
import com.vargon.weirdstreamer.music.MusicTab
import com.vargon.weirdstreamer.music.SONG_SORTS
import com.vargon.weirdstreamer.music.musicLength
import com.vargon.weirdstreamer.music.musicTime

// The phone's music library (docs/MUSIC.md, Clients): Library view's tabs (albums, artists, genres, songs,
// playlists) and the album, artist, genre and playlist pages opened over them. Every track and album has a
// menu (⋮, or a long press): Play next, Add to queue, Add to playlist, and for admins Fix match.

/** The title bar's text for a music library's Library view. */
fun musicTitle(music: MusicBrowser): String = when (val p = music.page) {
    is MusicPage.Album -> p.data?.album?.title ?: "Album"
    is MusicPage.Artist -> p.data?.artist?.name ?: "Artist"
    is MusicPage.Genre -> p.genre.name
    is MusicPage.Playlist -> p.data?.playlist?.name ?: "Playlist"
    null -> music.repo.libraryName(music.lib)
}

internal fun MusicBrowser.coverUrl(cover: String?, size: Int = 300): String? =
    cover?.let { repo.absoluteUrl(com.vargon.weirdstreamer.api.models.sizedCover(it, size)) }

/** Shows the browser's notices and errors as toasts. */
@Composable
internal fun MusicToasts(music: MusicBrowser) {
    val context = LocalContext.current
    LaunchedEffect(music.notice) {
        music.notice?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show(); music.notice = null }
    }
    LaunchedEffect(music.error) {
        music.error?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }
}

@Composable
fun PhoneMusicScreen(viewModel: MediaViewModel, music: MusicBrowser) {
    MusicToasts(music)
    var adding by remember { mutableStateOf<List<MusicTrack>?>(null) }
    val actions = PhoneMusicActions(viewModel, music, onAddToPlaylist = { adding = it })
    // Each view and open page keeps its scroll while another is shown, so Back returns to where it was
    val saved = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val here = music.page?.let { "page:${music.pages.size}:${System.identityHashCode(it)}" } ?: "view:${music.tab}"
    Column(Modifier.fillMaxSize()) {
        if (music.page == null) {
            ScrollableTabRow(selectedTabIndex = music.tab.ordinal, edgePadding = 8.dp, containerColor = androidx.compose.ui.graphics.Color.Transparent) {
                MusicTab.entries.forEach { t ->
                    Tab(selected = music.tab == t, onClick = { music.selectTab(t) }, text = { Text(t.label) })
                }
            }
        }
        Box(Modifier.weight(1f)) { saved.SaveableStateProvider(here) {
            when (val p = music.page) {
                is MusicPage.Album -> PhoneAlbumPage(music, p, actions)
                is MusicPage.Artist -> PhoneArtistPage(music, p, actions)
                is MusicPage.Genre -> PhoneAlbumGrid(music, p.albums, actions, header = {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row { PhoneButton(onClick = { music.shuffleFrom("genre", p.genre.id) }) { ShuffleLabel() } }
                    }
                })
                is MusicPage.Playlist -> PhonePlaylistPage(music, p, actions)
                null -> when (music.tab) {
                    MusicTab.ALBUMS -> PhoneAlbumGrid(music, music.albums, actions, header = {
                        item(span = { GridItemSpan(maxLineSpan) }) { PhoneAlbumsHeader(music) }
                    })
                    MusicTab.ARTISTS -> PhoneArtists(music)
                    MusicTab.GENRES -> PhoneGenres(music)
                    MusicTab.SONGS -> PhoneSongs(music, actions)
                    MusicTab.PLAYLISTS -> PhonePlaylists(music)
                }
            }
        } }
    }
    adding?.let { tracks ->
        PhoneAddToPlaylistDialog(music.repo, tracks, onDismiss = { adding = null }) { message ->
            music.notice = message
            music.load(MusicTab.PLAYLISTS)
            music.pages.filterIsInstance<MusicPage.Playlist>().forEach { music.reload(it) }
        }
    }
    music.fixing?.let { album -> PhoneMusicFixSheet(music, album) }
    PhoneMusicDownloadDialog(music)
}

/** What a track's or album's menu does. */
internal class PhoneMusicActions(val main: MediaViewModel, val music: MusicBrowser, val onAddToPlaylist: (List<MusicTrack>) -> Unit)

@Composable
private fun ShuffleLabel() {
    Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
    Spacer(Modifier.width(6.dp))
    Text("Shuffle")
}

@Composable
private fun PhoneAlbumsHeader(music: MusicBrowser) {
    var sorting by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        PhoneButton(onClick = { music.shuffleFrom() }) { ShuffleLabel() }
        Spacer(Modifier.weight(1f))
        Box {
            androidx.compose.material3.TextButton(onClick = { sorting = true }) {
                Icon(Icons.Default.Sort, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(ALBUM_SORTS.firstOrNull { it.first == music.albumSort }?.second ?: "Sort")
            }
            DropdownMenu(border = phoneMenuBorder(), expanded = sorting, onDismissRequest = { sorting = false }) {
                ALBUM_SORTS.forEach { (key, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { sorting = false; music.sortAlbums(key) })
                }
            }
        }
    }
}

/** A square cover (or a placeholder icon). */
@Composable
internal fun MusicCover(url: String?, modifier: Modifier, placeholder: ImageVector = Icons.Default.Album, round: Boolean = false) {
    Box(
        modifier.aspectRatio(1f).clip(if (round) CircleShape else RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Icon(placeholder, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxSize(0.4f))
        url?.let { RemoteImage(it, Modifier.fillMaxSize()) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhoneAlbumTile(music: MusicBrowser, album: MusicAlbum, actions: PhoneMusicActions, subtitle: String = album.artist) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().combinedClickable(onClick = { music.openAlbum(album.id) }, onLongClick = { menu = true })) {
        Box {
            MusicCover(music.coverUrl(album.cover), Modifier.fillMaxWidth())
            PhoneAlbumMenu(music, album, actions, menu) { menu = false }
        }
        Text(album.title, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp))
        Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** An album's menu: play, shuffle, queue, add to a playlist, and Fix match for admins. */
@Composable
private fun PhoneAlbumMenu(music: MusicBrowser, album: MusicAlbum, actions: PhoneMusicActions, open: Boolean, onClose: () -> Unit) {
    DropdownMenu(border = phoneMenuBorder(), expanded = open, onDismissRequest = onClose) {
        DropdownMenuItem(text = { Text("Play") }, onClick = { onClose(); music.withAlbumTracks(album) { music.play(it) } })
        DropdownMenuItem(text = { Text("Shuffle") }, onClick = { onClose(); music.withAlbumTracks(album) { music.shuffle(it) } })
        DropdownMenuItem(text = { Text("Play next") }, onClick = { onClose(); music.withAlbumTracks(album) { music.playNext(it) } })
        DropdownMenuItem(text = { Text("Add to queue") }, onClick = { onClose(); music.withAlbumTracks(album) { music.addToQueue(it) } })
        DropdownMenuItem(text = { Text("Add to playlist") }, onClick = { onClose(); music.withAlbumTracks(album) { actions.onAddToPlaylist(it) } })
        posterActions(actions.main, com.vargon.weirdstreamer.api.models.PlaylistTarget(library = music.lib, album = album.id), album.title)
            .forEach { a -> DropdownMenuItem(text = { Text(a.label) }, onClick = { onClose(); a.run() }) }
        if (album.artistId.isNotEmpty()) DropdownMenuItem(text = { Text("Go to artist") }, onClick = { onClose(); music.openArtist(album.artistId) })
        DropdownMenuItem(text = { Text("Download") }, onClick = { onClose(); music.askDownload(album) })
        if (music.admin) DropdownMenuItem(text = { Text("Fix match") }, onClick = { onClose(); music.fixing = album })
    }
}

@Composable
private fun Loading() = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

@Composable
private fun PhoneAlbumGrid(music: MusicBrowser, albums: List<MusicAlbum>?, actions: PhoneMusicActions,
                           header: LazyGridScope.() -> Unit = {}) {
    if (albums == null) { Loading(); return }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(132.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        header()
        if (albums.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { PhoneMessage("No albums.") }
        items(albums, key = { it.id }) { a -> PhoneAlbumTile(music, a, actions) }
    }
}

@Composable
private fun PhoneArtists(music: MusicBrowser) {
    val artists = music.artists ?: run { Loading(); return }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(116.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (artists.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { PhoneMessage("No artists.") }
        items(artists, key = { it.id }) { a ->
            Column(Modifier.fillMaxWidth().clickable { music.openArtist(a.id) }, horizontalAlignment = Alignment.CenterHorizontally) {
                MusicCover(music.coverUrl(a.cover), Modifier.fillMaxWidth(), Icons.Default.Person, round = true)
                Text(a.name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp))
                Text("${a.albumCount} album${if (a.albumCount == 1) "" else "s"}", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PhoneGenres(music: MusicBrowser) {
    val genres = music.genres ?: run { Loading(); return }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(132.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (genres.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { PhoneMessage("No genres.") }
        items(genres, key = { it.id }) { g ->
            Column(Modifier.fillMaxWidth().clickable { music.openGenre(g) }) {
                MusicCover(music.coverUrl(g.cover), Modifier.fillMaxWidth(), Icons.Default.MusicNote)
                Text(g.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp))
                Text("${g.albumCount} album${if (g.albumCount == 1) "" else "s"}", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PhoneSongs(music: MusicBrowser, actions: PhoneMusicActions) {
    val songs = music.songs ?: run { Loading(); return }
    var sorting by remember { mutableStateOf(false) }
    LazyVerticalGrid(columns = GridCells.Fixed(1), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
        item {
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                PhoneButton(onClick = { music.shuffle(songs) }, enabled = songs.isNotEmpty()) { ShuffleLabel() }
                Spacer(Modifier.width(12.dp))
                Text(if (music.songsTotal > songs.size) "${songs.size} of ${music.songsTotal}" else "${songs.size} songs",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Box {
                    androidx.compose.material3.TextButton(onClick = { sorting = true }) {
                        Text(SONG_SORTS.firstOrNull { it.first == music.songSort }?.second ?: "Sort")
                    }
                    DropdownMenu(border = phoneMenuBorder(), expanded = sorting, onDismissRequest = { sorting = false }) {
                        SONG_SORTS.forEach { (key, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = { sorting = false; music.sortSongs(key) })
                        }
                    }
                }
            }
        }
        itemsIndexed(songs, key = { i, t -> "$i:${t.path}" }) { i, t ->
            PhoneTrackRow(music, t, actions, cover = true) { music.play(songs, i) }
        }
    }
}

@Composable
private fun PhonePlaylists(music: MusicBrowser) {
    val playlists = music.playlists ?: run { Loading(); return }
    var creating by remember { mutableStateOf(false) }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(132.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { Row { PhoneButton(onClick = { creating = true }) { Text("New playlist") } } }
        if (playlists.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            PhoneMessage("No playlists yet. Create one here, or use Add to playlist in a song menu.")
        }
        items(playlists, key = { it.id }) { p ->
            Column(Modifier.fillMaxWidth().clickable { music.openPlaylist(p.id) }) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxSize(0.4f))
                    Collage(p.covers.orEmpty().map { "$it&size=300" }, Modifier.fillMaxSize())
                }
                Text(p.name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp))
                Text(musicLength(p.trackCount, p.duration), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (creating) PhoneTextDialog("New playlist", "", "Make", onDismiss = { creating = false }) { name ->
        if (name.isNotBlank()) music.createPlaylist(name, open = true)
    }
}

/** A one-field dialog (a playlist's name). */
@Composable
internal fun PhoneTextDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = value, onValueChange = { value = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { PhoneButton(onClick = { onDismiss(); onDone(value) }, enabled = value.isNotBlank()) { Text(confirm) } },
        dismissButton = { PhoneSecondaryButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * A track: its number (or cover), title, artist and length, the one playing marked. Its menu has Play next,
 * Add to queue, Add to playlist, Go to album and artist, and [extra] items (a playlist's Move and Remove).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PhoneTrackRow(
    music: MusicBrowser, track: MusicTrack, actions: PhoneMusicActions,
    number: String? = null, cover: Boolean = false, showArtist: Boolean = true,
    extra: (@Composable (close: () -> Unit) -> Unit)? = null,
    onClick: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    val playing = MusicPlayer.current?.track?.path == track.path
    val accent = MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth()
            .then(if (track.missing) Modifier else Modifier.combinedClickable(onClick = onClick, onLongClick = { menu = true }))
            .padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when {
            cover -> MusicCover(music.coverUrl(track.cover, 300), Modifier.size(44.dp), Icons.Default.MusicNote)
            playing -> Icon(Icons.Default.VolumeUp, contentDescription = "Playing", tint = accent, modifier = Modifier.width(32.dp).size(20.dp))
            else -> Text(number ?: "", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(32.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(track.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = when {
                    track.missing -> MaterialTheme.colorScheme.onSurfaceVariant
                    playing -> accent
                    else -> MaterialTheme.colorScheme.onSurface
                },
                fontWeight = if (playing) FontWeight.SemiBold else null)
            val sub = listOfNotNull(
                track.artist.takeIf { showArtist && it.isNotEmpty() },
                track.album.takeIf { cover && it.isNotEmpty() },
                "Not found".takeIf { track.missing }
            ).joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        MusicDownloadedMark(music, track.path)
        if (track.duration > 0) Text(musicTime(track.duration), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp))
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
            DropdownMenu(border = phoneMenuBorder(), expanded = menu, onDismissRequest = { menu = false }) {
                val close = { menu = false }
                if (!track.missing) {
                    DropdownMenuItem(text = { Text("Play next") }, onClick = { close(); music.playNext(listOf(track)) })
                    DropdownMenuItem(text = { Text("Add to queue") }, onClick = { close(); music.addToQueue(listOf(track)) })
                    DropdownMenuItem(text = { Text("Add to playlist") }, onClick = { close(); actions.onAddToPlaylist(listOf(track)) })
                    listOf(playlistAction(actions.main, track.path), slideshowAction(actions.main, track.path, track.title)).forEach { a -> DropdownMenuItem(text = { Text(a.label) }, onClick = { close(); a.run() }) }
                    if (track.albumId.isNotEmpty() && (music.page as? MusicPage.Album)?.id != track.albumId && track.libraryId.let { it == null || it == music.lib }) {
                        DropdownMenuItem(text = { Text("Go to album") }, onClick = { close(); music.openAlbum(track.albumId) })
                    }
                }
                extra?.invoke(close)
            }
        }
    }
}

@Composable
private fun PhoneAlbumPage(music: MusicBrowser, page: MusicPage.Album, actions: PhoneMusicActions) {
    val data = page.data ?: run { Loading(); return }
    val album = data.album
    val tracks = data.tracks.orEmpty()
    var menu by remember { mutableStateOf(false) }
    val discs = tracks.map { it.disc }.distinct().size > 1
    LazyVerticalGrid(columns = GridCells.Adaptive(132.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    MusicCover(music.coverUrl(album.cover, 600), Modifier.width(150.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(album.title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text(album.artist, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable(enabled = album.artistId.isNotEmpty()) { music.openArtist(album.artistId) }.padding(vertical = 4.dp))
                        val line = listOfNotNull(album.year.takeIf { it > 0 }?.toString(), album.genres?.firstOrNull()).joinToString(" · ")
                        if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(musicLength(tracks.size, album.duration), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        tracks.firstOrNull()?.format?.takeIf { it.isNotEmpty() }?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PhoneButton(onClick = { music.play(tracks) }, enabled = tracks.isNotEmpty()) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Play")
                    }
                    Spacer(Modifier.width(8.dp))
                    PhoneSecondaryButton(onClick = { music.shuffle(tracks) }, enabled = tracks.isNotEmpty()) { ShuffleLabel() }
                    Spacer(Modifier.weight(1f))
                    PhoneMusicDownloadButton(music, music.albumGroup(album).id) { music.askDownload(album, tracks) }
                    IconButton(onClick = { actions.onAddToPlaylist(tracks) }) { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Add to playlist") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
                        DropdownMenu(border = phoneMenuBorder(), expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Play next") }, onClick = { menu = false; music.playNext(tracks) })
                            DropdownMenuItem(text = { Text("Add to queue") }, onClick = { menu = false; music.addToQueue(tracks) })
                            posterActions(actions.main, targetOf(actions.main, tracks), album.title)
                                .forEach { a -> DropdownMenuItem(text = { Text(a.label) }, onClick = { menu = false; a.run() }) }
                            if (music.admin) DropdownMenuItem(text = { Text("Fix match") }, leadingIcon = { Icon(Icons.Default.Edit, null) },
                                onClick = { menu = false; music.fixing = album })
                        }
                    }
                }
            }
        }
        var lastDisc = -1
        tracks.forEachIndexed { i, t ->
            if (discs && t.disc != lastDisc) {
                lastDisc = t.disc
                item(span = { GridItemSpan(maxLineSpan) }, key = "disc${t.disc}") {
                    Text("Disc ${t.disc}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 12.dp, top = 12.dp, bottom = 4.dp))
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "t$i:${t.path}") {
                PhoneTrackRow(music, t, actions, number = t.track.takeIf { it > 0 }?.toString() ?: "", showArtist = t.artist != album.artist) {
                    music.play(tracks, i)
                }
            }
        }
        val more = data.moreByArtist.orEmpty()
        if (more.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                PhoneSectionHeader("More by ${album.artist}")
            }
            items(more, key = { "more:" + it.id }) { a ->
                Box(Modifier.padding(horizontal = 6.dp)) { PhoneAlbumTile(music, a, actions, a.year.takeIf { it > 0 }?.toString() ?: "") }
            }
        }
    }
}

@Composable
private fun PhoneArtistPage(music: MusicBrowser, page: MusicPage.Artist, actions: PhoneMusicActions) {
    val data = page.data ?: run { Loading(); return }
    val albums = data.albums.orEmpty()
    val appears = data.appearsOn.orEmpty()
    LazyVerticalGrid(
        columns = GridCells.Adaptive(132.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MusicCover(music.coverUrl(data.artist.cover), Modifier.size(96.dp), Icons.Default.Person, round = true)
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(data.artist.name, style = MaterialTheme.typography.titleLarge)
                    Text("${albums.size} album${if (albums.size == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    data.artist.photoCredit?.takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PhoneButton(onClick = { music.shuffleFrom("artist", data.artist.id) }) { ShuffleLabel() }
                        Spacer(Modifier.width(8.dp))
                        PhoneMusicDownloadButton(music, music.artistGroup(data.artist).id) { music.askDownload(data.artist) }
                    }
                }
            }
        }
        items(albums, key = { it.id }) { a -> PhoneAlbumTile(music, a, actions, a.year.takeIf { it > 0 }?.toString() ?: "") }
        if (appears.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { PhoneSectionHeader("Appears on") }
            appears.forEachIndexed { i, t ->
                item(span = { GridItemSpan(maxLineSpan) }, key = "appears$i") {
                    PhoneTrackRow(music, t, actions, cover = true, showArtist = false) { music.play(appears, i) }
                }
            }
        }
    }
}

@Composable
private fun PhonePlaylistPage(music: MusicBrowser, page: MusicPage.Playlist, actions: PhoneMusicActions) {
    val data = page.data ?: run { Loading(); return }
    val tracks = data.tracks.orEmpty()
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    LazyVerticalGrid(columns = GridCells.Fixed(1), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Column(Modifier.padding(12.dp)) {
                Text(data.playlist.name, style = MaterialTheme.typography.titleLarge)
                data.playlist.description?.takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                Text(musicLength(tracks.size, data.playlist.duration), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PhoneButton(onClick = { music.play(tracks) }, enabled = tracks.any { !it.missing }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Play")
                    }
                    Spacer(Modifier.width(8.dp))
                    PhoneSecondaryButton(onClick = { music.shuffle(tracks) }, enabled = tracks.any { !it.missing }) { ShuffleLabel() }
                    Spacer(Modifier.weight(1f))
                    PhoneMusicDownloadButton(music, music.playlistGroup(data.playlist).id) { music.askDownload(data.playlist, tracks) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
                        DropdownMenu(border = phoneMenuBorder(), expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Play next") }, onClick = { menu = false; music.playNext(tracks) })
                            DropdownMenuItem(text = { Text("Add to queue") }, onClick = { menu = false; music.addToQueue(tracks) })
                            posterActions(actions.main, targetOf(actions.main, tracks), data.playlist.name)
                                .forEach { a -> DropdownMenuItem(text = { Text(a.label) }, onClick = { menu = false; a.run() }) }
                            DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
                            DropdownMenuItem(text = { Text("Delete playlist") }, onClick = { menu = false; deleting = true })
                        }
                    }
                }
            }
        }
        if (tracks.isEmpty()) item { PhoneMessage("No songs yet. Use Add to playlist in a song or album menu.") }
        itemsIndexed(tracks, key = { i, t -> "$i:${t.path}" }) { i, t ->
            PhoneTrackRow(music, t, actions, cover = true, extra = { close ->
                if (i > 0) DropdownMenuItem(text = { Text("Move up") }, onClick = { close(); music.movePlaylistTrack(page, i, i - 1) })
                if (i < tracks.size - 1) DropdownMenuItem(text = { Text("Move down") }, onClick = { close(); music.movePlaylistTrack(page, i, i + 1) })
                DropdownMenuItem(text = { Text("Remove from playlist") }, onClick = { close(); music.removeFromPlaylist(page, i) })
            }) { music.play(tracks, i) }
        }
    }
    if (renaming) PhoneTextDialog("Rename playlist", data.playlist.name, "Save", onDismiss = { renaming = false }) { name ->
        if (name.isNotBlank()) music.renamePlaylist(page, name)
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("Delete ${data.playlist.name}?") },
        text = { Text("The playlist is deleted. The songs stay in the library.") },
        confirmButton = { PhoneButton(onClick = { deleting = false; music.deletePlaylist(page) }, destructive = true) { Text("Delete") } },
        dismissButton = { PhoneSecondaryButton(onClick = { deleting = false }) { Text("Cancel") } }
    )
}
