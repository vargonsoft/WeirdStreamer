package com.vargon.weirdstreamer.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.MusicAlbum
import com.vargon.weirdstreamer.api.models.MusicPlaylist
import com.vargon.weirdstreamer.api.models.MusicTrack
import com.vargon.weirdstreamer.music.ALBUM_SORTS
import com.vargon.weirdstreamer.music.MusicBrowser
import com.vargon.weirdstreamer.music.MusicPage
import com.vargon.weirdstreamer.music.MusicPlayer
import com.vargon.weirdstreamer.music.MusicPlaylists
import com.vargon.weirdstreamer.music.MusicTab
import com.vargon.weirdstreamer.music.SONG_SORTS
import com.vargon.weirdstreamer.music.musicLength
import com.vargon.weirdstreamer.music.musicTime
import com.vargon.weirdstreamer.repository.ServerRepository
import com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme
import kotlinx.coroutines.android.awaitFrame

// The TV's music library (docs/MUSIC.md, Clients): the views as a row of buttons, D-pad grids of albums,
// artists, genres and playlists, the songs list, and the album, artist, genre and playlist pages. Holding OK
// on an album or a track opens its menu: Play next, Add to queue, Add to playlist, and Fix for admins.

private const val MUSIC_COLUMNS = 6

/** A menu opened by holding OK: an album's or tracks'. */
private sealed class TvMusicMenu {
    class Album(val album: MusicAlbum) : TvMusicMenu()
    class Tracks(val tracks: List<MusicTrack>, val title: String, val playlistIndex: Int? = null) : TvMusicMenu()
}

@Composable
fun TvMusicScreen(viewModel: MediaViewModel, music: MusicBrowser, toolbarFocusRequester: FocusRequester, contentEntry: ContentEntry) {
    val context = LocalContext.current
    LaunchedEffect(music.notice) { music.notice?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show(); music.notice = null } }
    LaunchedEffect(music.error) { music.error?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }
    var menu by remember { mutableStateOf<TvMusicMenu?>(null) }
    var adding by remember { mutableStateOf<List<MusicTrack>?>(null) }
    val first = remember { FocusRequester() }
    val memory = remember { TvMusicMemory() }
    val page = music.page
    val here: Any = page ?: music.tab
    // Only the pages still open, and the view under them, keep their place
    SideEffect { memory.forgetAllBut { it == music.tab || it in music.pages } }
    DisposableEffect(contentEntry) {
        val focusTop = { first.tryFocus() }
        contentEntry.focusTop = focusTop
        onDispose { if (contentEntry.focusTop === focusTop) contentEntry.focusTop = null }
    }
    // Focus comes into the grid as a view or page opens, unless the toolbar keeps it (the view button). Back to
    // a page or view focuses the tile that was opened from it, where it was.
    LaunchedEffect(page, music.tab) {
        if (memory.opened.containsKey(here)) {
            repeat(20) {
                awaitFrame()
                if (memory.back.tryFocus()) { memory.opened.remove(here); return@LaunchedEffect }
            }
            memory.opened.remove(here)
        }
        if (viewModel.toolbarKeepsFocus && page == null) return@LaunchedEffect
        repeat(20) { awaitFrame(); if (first.tryFocus()) return@LaunchedEffect }
    }
    val ctx = TvMusicContext(music, first, toolbarFocusRequester, memory, here, onMenu = { menu = it })
    when (page) {
        is MusicPage.Album -> TvAlbumPage(ctx, page)
        is MusicPage.Artist -> TvArtistPage(ctx, page)
        is MusicPage.Genre -> TvMusicGrid(ctx, buttons = {
            TvMusicButton("Shuffle", Icons.Default.Shuffle, first) { music.shuffleFrom("genre", page.genre.id) }
        }) { albums(ctx, page.albums, focusFirst = false) }
        is MusicPage.Playlist -> TvPlaylistPage(ctx, page)
        null -> TvMusicViews(ctx)
    }
    when (val m = menu) {
        is TvMusicMenu.Album -> TvAlbumMenu(viewModel, music, m.album, onDismiss = { menu = null }, onAdd = { adding = it })
        is TvMusicMenu.Tracks -> TvTracksMenu(viewModel, music, m, onDismiss = { menu = null }, onAdd = { adding = it })
        null -> {}
    }
    adding?.let { tracks ->
        TvAddToPlaylistDialog(music.repo, tracks, onDismiss = { adding = null }) { message ->
            music.notice = message
            music.load(MusicTab.PLAYLISTS)
            music.pages.filterIsInstance<MusicPage.Playlist>().forEach { music.reload(it) }
        }
    }
    music.fixing?.let { TvMusicFixDialog(music, it) }
}

private class TvMusicContext(val music: MusicBrowser, val first: FocusRequester, val toolbar: FocusRequester,
                             val memory: TvMusicMemory, val here: Any, val onMenu: (TvMusicMenu) -> Unit) {
    /** Opens a tile's page, remembering the tile ([key]) to focus on coming back. */
    fun open(key: String, action: () -> Unit) { memory.opened[here] = key; action() }

    /** The tile [key]'s focus, when it's the one to focus on coming back. */
    fun returnFocus(key: String): Modifier = if (memory.opened[here] == key) Modifier.focusRequester(memory.back) else Modifier
}

/**
 * Where each open page and the view under them were: their grids' scroll, and the tile opened from each (by the
 * page, or the view's tab), so Back returns to it rather than to the top.
 */
private class TvMusicMemory {
    val states = mutableMapOf<Any, LazyGridState>()
    val opened = mutableMapOf<Any, String>()
    val back = FocusRequester()

    fun state(here: Any): LazyGridState = states.getOrPut(here) { LazyGridState() }

    fun forgetAllBut(keep: (Any) -> Boolean) {
        states.keys.retainAll(keep)
        opened.keys.retainAll(keep)
    }
}

/** A button of a page's or view's row. */
@Composable
private fun TvMusicButton(label: String, icon: ImageVector? = null, focus: FocusRequester? = null, selected: Boolean = false, onClick: () -> Unit) {
    Button(
        shape = tvButtonShape(), colors = tvButtonColors(), onClick = onClick,
        modifier = if (focus != null) Modifier.focusRequester(focus) else Modifier
    ) {
        icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(label, fontWeight = if (selected) FontWeight.Bold else null,
            textDecoration = if (selected) androidx.compose.ui.text.style.TextDecoration.Underline else null)
    }
}

/** A grid of six columns: a row of buttons first, then [content]. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TvMusicGrid(ctx: TvMusicContext, buttons: @Composable () -> Unit, header: (@Composable () -> Unit)? = null,
                        content: LazyGridScope.() -> Unit) {
    // Scroll only as far as a focused item needs: the TV's default keeps it at a pivot, hiding a page's header
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides MinimalBringIntoView) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(MUSIC_COLUMNS), state = ctx.memory.state(ctx.here), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        header?.let { h -> item(span = { GridItemSpan(maxLineSpan) }, key = "header") { h() } }
        item(span = { GridItemSpan(maxLineSpan) }, key = "buttons") {
            Row(Modifier.focusProperties { up = ctx.toolbar }, horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) { buttons() }
        }
        content()
    }
    }
}

/** A square tile: a cover (or a placeholder), its name and a line under it. */
@Composable
internal fun TvMusicTile(title: String, subtitle: String?, url: String?, placeholder: ImageVector, round: Boolean = false,
                        modifier: Modifier = Modifier, onHold: (() -> Unit)? = null, onClick: () -> Unit) {
    val shape = if (round) CircleShape else MaterialTheme.shapes.medium
    Column(modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).onHoldOk(onHold)
                .tvClickable(shape = shape, focusedScale = 1.06f, borderWidth = 3.dp, onClick = onClick)
                .clip(shape).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(placeholder, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            url?.let { RemoteImage(it, Modifier.fillMaxSize()) }
        }
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Albums as tiles; holding OK opens the album's menu. */
private fun LazyGridScope.albums(ctx: TvMusicContext, list: List<MusicAlbum>?, focusFirst: Boolean, subtitle: (MusicAlbum) -> String = { it.artist }) {
    if (list == null) { item(span = { GridItemSpan(maxLineSpan) }) { TvNote("Loading…") }; return }
    if (list.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { TvNote("No albums.") }
    itemsIndexed(list, key = { _, a -> "album:" + a.id }) { i, a ->
        TvMusicTile(a.title, subtitle(a), ctx.music.coverUrl(a.cover), Icons.Default.Album,
            modifier = (if (i == 0 && focusFirst) Modifier.focusRequester(ctx.first) else Modifier).then(ctx.returnFocus("album:" + a.id)),
            onHold = { ctx.onMenu(TvMusicMenu.Album(a)) }) { ctx.open("album:" + a.id) { ctx.music.openAlbum(a.id) } }
    }
}

/** The library's views: their buttons, then the one chosen. */
@Composable
private fun TvMusicViews(ctx: TvMusicContext) {
    val music = ctx.music
    var sorting by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    val tabFocus = remember { MusicTab.entries.associateWith { FocusRequester() } }
    TvMusicGrid(ctx, buttons = {
        MusicTab.entries.forEach { t ->
            TvMusicButton(t.label, focus = if (t == music.tab) ctx.first else tabFocus[t], selected = t == music.tab) { music.selectTab(t) }
        }
        Spacer(Modifier.width(24.dp))
        when (music.tab) {
            MusicTab.ALBUMS -> {
                TvMusicButton("Shuffle", Icons.Default.Shuffle) { music.shuffleFrom() }
                TvMusicButton(ALBUM_SORTS.firstOrNull { it.first == music.albumSort }?.second ?: "Sort", Icons.Default.Sort) { sorting = true }
            }
            MusicTab.SONGS -> {
                TvMusicButton("Shuffle", Icons.Default.Shuffle) { music.songs?.let { music.shuffle(it) } }
                TvMusicButton(SONG_SORTS.firstOrNull { it.first == music.songSort }?.second ?: "Sort", Icons.Default.Sort) { sorting = true }
            }
            MusicTab.PLAYLISTS -> TvMusicButton("New playlist", Icons.Default.Add) { creating = true }
            else -> TvMusicButton("Shuffle", Icons.Default.Shuffle) { music.shuffleFrom() }
        }
    }) {
        when (music.tab) {
            MusicTab.ALBUMS -> albums(ctx, music.albums, focusFirst = false)
            MusicTab.ARTISTS -> {
                val list = music.artists
                if (list == null) item(span = { GridItemSpan(maxLineSpan) }) { TvNote("Loading…") }
                itemsIndexed(list.orEmpty(), key = { _, a -> "artist:" + a.id }) { _, a ->
                    TvMusicTile(a.name, "${a.albumCount} album${if (a.albumCount == 1) "" else "s"}", music.coverUrl(a.cover),
                        Icons.Default.Person, round = true, modifier = ctx.returnFocus("artist:" + a.id)) {
                        ctx.open("artist:" + a.id) { music.openArtist(a.id) }
                    }
                }
            }
            MusicTab.GENRES -> {
                val list = music.genres
                if (list == null) item(span = { GridItemSpan(maxLineSpan) }) { TvNote("Loading…") }
                itemsIndexed(list.orEmpty(), key = { _, g -> "genre:" + g.id }) { _, g ->
                    TvMusicTile(g.name, "${g.albumCount} album${if (g.albumCount == 1) "" else "s"}", music.coverUrl(g.cover),
                        Icons.Default.MusicNote, modifier = ctx.returnFocus("genre:" + g.id)) {
                        ctx.open("genre:" + g.id) { music.openGenre(g) }
                    }
                }
            }
            MusicTab.SONGS -> {
                val songs = music.songs
                if (songs == null) item(span = { GridItemSpan(maxLineSpan) }) { TvNote("Loading…") }
                else tracks(ctx, songs, key = "song", cover = true)
            }
            MusicTab.PLAYLISTS -> {
                val list = music.playlists
                if (list == null) item(span = { GridItemSpan(maxLineSpan) }) { TvNote("Loading…") }
                else if (list.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { TvNote("No playlists yet. Make one here, or hold OK on any song or album.") }
                itemsIndexed(list.orEmpty(), key = { _, p -> "playlist:" + p.id }) { _, p ->
                    TvPlaylistTile(ctx, p)
                }
            }
        }
    }
    if (sorting) {
        val sorts = if (music.tab == MusicTab.SONGS) SONG_SORTS else ALBUM_SORTS
        TvChoiceDialog("Sort by", sorts, if (music.tab == MusicTab.SONGS) music.songSort else music.albumSort,
            onPick = { if (music.tab == MusicTab.SONGS) music.sortSongs(it) else music.sortAlbums(it) }, onDismiss = { sorting = false })
    }
    if (creating) TvTextEntryDialog("New playlist's name", "", onDismiss = { creating = false }) { name ->
        if (name.isNotBlank()) music.createPlaylist(name, open = true)
    }
}

@Composable
private fun TvPlaylistTile(ctx: TvMusicContext, p: MusicPlaylist) {
    val key = "playlist:" + p.id
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).then(ctx.returnFocus(key))
                .tvClickable(shape = MaterialTheme.shapes.medium, focusedScale = 1.06f, borderWidth = 3.dp) {
                    ctx.open(key) { ctx.music.openPlaylist(p.id) }
                }
                .clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Collage(p.covers.orEmpty().map { "$it&size=300" }, Modifier.fillMaxSize())
        }
        Spacer(Modifier.height(8.dp))
        Text(p.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(musicLength(p.trackCount, p.duration), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Tracks as full-width rows: OK plays from one, holding OK opens its menu. */
private fun LazyGridScope.tracks(ctx: TvMusicContext, list: List<MusicTrack>, key: String, cover: Boolean = false,
                                 numbers: Boolean = false, albumArtist: String? = null, playlist: Boolean = false) {
    var lastDisc = -1
    val discs = numbers && list.map { it.disc }.distinct().size > 1
    list.forEachIndexed { i, t ->
        if (discs && t.disc != lastDisc) {
            lastDisc = t.disc
            item(span = { GridItemSpan(maxLineSpan) }, key = "$key-disc${t.disc}") {
                Text("Disc ${t.disc}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }, key = "$key$i:${t.path}") {
            TvTrackRow(ctx.music, t, number = if (numbers) t.track.takeIf { it > 0 }?.toString() ?: "" else null, cover = cover,
                showArtist = albumArtist == null || t.artist != albumArtist,
                onHold = { ctx.onMenu(TvMusicMenu.Tracks(listOf(t), t.title, if (playlist) i else null)) }) { ctx.music.play(list, i) }
        }
    }
}

@Composable
private fun TvTrackRow(music: MusicBrowser, track: MusicTrack, number: String?, cover: Boolean, showArtist: Boolean,
                       onHold: () -> Unit, onClick: () -> Unit) {
    val spec = WeirdStreamerTheme.spec
    var focused by remember { mutableStateOf(false) }
    val playing = MusicPlayer.current?.track?.path == track.path
    val color = when {
        focused -> spec.focusLabel.takeOrElse { Color.Black }
        track.missing -> MaterialTheme.colorScheme.onSurfaceVariant
        playing -> spec.headingColor.takeOrElse { MaterialTheme.colorScheme.primary }
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        Modifier.fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .onHoldOk(onHold) // a missing track's menu has only the playlist's items
            .tvClickable(shape = RoundedCornerShape(8.dp), focusedScale = 1f, borderWidth = 0.dp) { if (!track.missing) onClick() }
            .background(if (focused) spec.focusColor.takeOrElse { Color.White } else Color.Transparent, RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when {
            cover -> Box(Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                music.coverUrl(track.cover)?.let { RemoteImage(it, Modifier.fillMaxSize()) }
            }
            playing -> Icon(Icons.Default.VolumeUp, contentDescription = "Playing", tint = color, modifier = Modifier.width(40.dp).size(24.dp))
            number != null -> Text(number, color = color, style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(40.dp))
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(track.title, color = color, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (playing) FontWeight.Bold else null)
            val sub = listOfNotNull(track.artist.takeIf { showArtist && it.isNotEmpty() }, track.album.takeIf { cover && it.isNotEmpty() },
                "Not found".takeIf { track.missing }).joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, color = color.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        if (track.duration > 0) Text(musicTime(track.duration), color = color, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A page's top: a cover, its names and details. */
@Composable
private fun TvMusicHeader(url: String?, placeholder: ImageVector, title: String, lines: List<String>, round: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(180.dp).clip(if (round) CircleShape else MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center) {
            Icon(placeholder, contentDescription = null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            url?.let { RemoteImage(it, Modifier.fillMaxSize()) }
        }
        Spacer(Modifier.width(24.dp))
        Column {
            Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            lines.filter { it.isNotEmpty() }.forEach {
                Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun TvAlbumPage(ctx: TvMusicContext, page: MusicPage.Album) {
    val music = ctx.music
    val data = page.data ?: run { TvNote("Loading…"); return }
    val a = data.album
    val tracks = data.tracks.orEmpty()
    TvMusicGrid(ctx, header = {
        TvMusicHeader(music.coverUrl(a.cover, 600), Icons.Default.Album, a.title, listOf(
            a.artist,
            listOfNotNull(a.year.takeIf { it > 0 }?.toString(), a.genres?.firstOrNull()).joinToString(" · "),
            musicLength(tracks.size, a.duration) + (tracks.firstOrNull()?.format?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""),
            "Hold OK on a song for more options"
        ))
    }, buttons = {
        TvMusicButton("Play", Icons.Default.PlayArrow, ctx.first) { music.play(tracks) }
        TvMusicButton("Shuffle", Icons.Default.Shuffle) { music.shuffle(tracks) }
        if (a.artistId.isNotEmpty()) TvMusicButton(a.artist.ifEmpty { "Artist" }, Icons.Default.Person) { music.openArtist(a.artistId) }
        TvMusicButton("More…") { ctx.onMenu(TvMusicMenu.Album(a)) }
    }) {
        tracks(ctx, tracks, key = "t", numbers = true, albumArtist = a.artist)
        val more = data.moreByArtist.orEmpty()
        if (more.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "more") {
                Text("More by ${a.artist}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            }
            albums(ctx, more, focusFirst = false) { it.year.takeIf { y -> y > 0 }?.toString() ?: "" }
        }
    }
}

@Composable
private fun TvArtistPage(ctx: TvMusicContext, page: MusicPage.Artist) {
    val music = ctx.music
    val data = page.data ?: run { TvNote("Loading…"); return }
    val albums = data.albums.orEmpty()
    val appears = data.appearsOn.orEmpty()
    TvMusicGrid(ctx, header = {
        TvMusicHeader(music.coverUrl(data.artist.cover, 600), Icons.Default.Person, data.artist.name,
            listOfNotNull("${albums.size} album${if (albums.size == 1) "" else "s"}", data.artist.photoCredit?.takeIf { it.isNotEmpty() }),
            round = true)
    }, buttons = {
        TvMusicButton("Shuffle", Icons.Default.Shuffle, ctx.first) { music.shuffleFrom("artist", data.artist.id) }
    }) {
        albums(ctx, albums, focusFirst = false) { it.year.takeIf { y -> y > 0 }?.toString() ?: "" }
        if (appears.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "appears") {
                Text("Appears on", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            }
            tracks(ctx, appears, key = "a", cover = true, albumArtist = data.artist.name)
        }
    }
}

@Composable
private fun TvPlaylistPage(ctx: TvMusicContext, page: MusicPage.Playlist) {
    val music = ctx.music
    val data = page.data ?: run { TvNote("Loading…"); return }
    val tracks = data.tracks.orEmpty()
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    TvMusicGrid(ctx, header = {
        Column {
            Text(data.playlist.name, style = MaterialTheme.typography.headlineSmall)
            data.playlist.description?.takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            Text(musicLength(tracks.size, data.playlist.duration) + if (tracks.isNotEmpty()) " · hold OK on a song to move or remove it" else "",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }, buttons = {
        TvMusicButton("Play", Icons.Default.PlayArrow, ctx.first) { music.play(tracks) }
        TvMusicButton("Shuffle", Icons.Default.Shuffle) { music.shuffle(tracks) }
        TvMusicButton("Rename") { renaming = true }
        TvMusicButton("Delete") { deleting = true }
    }) {
        if (tracks.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { TvNote("No songs yet. Hold OK on any song or album to add it.") }
        tracks(ctx, tracks, key = "p", cover = true, playlist = true)
    }
    if (renaming) TvTextEntryDialog("Playlist's name", data.playlist.name, onDismiss = { renaming = false }) { name ->
        if (name.isNotBlank()) music.renamePlaylist(page, name)
    }
    if (deleting) TvConfirmDialog("Delete ${data.playlist.name}?", "The playlist is deleted. The songs stay in the library.", "Delete",
        onDismiss = { deleting = false }) { music.deletePlaylist(page) }
}

/** Rows to pick one from (a menu). */
@Composable
internal fun TvMenuDialog(title: String, items: List<Pair<String, () -> Unit>>, onDismiss: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(10) { awaitFrame(); if (first.tryFocus()) return@LaunchedEffect } }
    TvDialogFrame(title, onDismiss, width = 560) {
        Column(Modifier.okAfterFreshPress()) {
            items.forEachIndexed { i, (label, action) ->
                TvValueRow(label, focus = if (i == 0) first else null) { onDismiss(); action() }
            }
        }
    }
}

@Composable
private fun TvAlbumMenu(viewModel: MediaViewModel, music: MusicBrowser, album: MusicAlbum, onDismiss: () -> Unit, onAdd: (List<MusicTrack>) -> Unit) {
    TvMenuDialog(album.title, buildList {
        add("Play" to { music.withAlbumTracks(album) { music.play(it) } })
        add("Shuffle" to { music.withAlbumTracks(album) { music.shuffle(it) } })
        add("Play next" to { music.withAlbumTracks(album) { music.playNext(it) } })
        add("Add to queue" to { music.withAlbumTracks(album) { music.addToQueue(it) } })
        add("Add to playlist" to { music.withAlbumTracks(album) { onAdd(it) } })
        posterActions(viewModel, com.vargon.weirdstreamer.api.models.PlaylistTarget(library = music.lib, album = album.id), album.title).forEach { add(it.label to it.run) }
        if (album.artistId.isNotEmpty() && (music.page as? MusicPage.Artist)?.id != album.artistId) add("Go to artist" to { music.openArtist(album.artistId) })
        if (music.admin) add("Fix match" to { music.fixing = album })
    }, onDismiss)
}

@Composable
private fun TvTracksMenu(viewModel: MediaViewModel, music: MusicBrowser, menu: TvMusicMenu.Tracks, onDismiss: () -> Unit, onAdd: (List<MusicTrack>) -> Unit) {
    val t = menu.tracks.first()
    val playlist = music.page as? MusicPage.Playlist
    val n = playlist?.data?.tracks?.size ?: 0
    val i = menu.playlistIndex
    if (t.missing && (playlist == null || i == null)) { onDismiss(); return }
    TvMenuDialog(menu.title, buildList {
        if (!t.missing) {
            add("Play next" to { music.playNext(menu.tracks) })
            add("Add to queue" to { music.addToQueue(menu.tracks) })
            add("Add to playlist" to { onAdd(menu.tracks) })
            if (menu.tracks.size == 1) playlistAction(viewModel, t.path).let { add(it.label to it.run) }
            slideshowAction(viewModel, targetOf(viewModel, menu.tracks), menu.title).let { add(it.label to it.run) }
            if (t.albumId.isNotEmpty() && (music.page as? MusicPage.Album)?.id != t.albumId && (t.libraryId == null || t.libraryId == music.lib)) {
                add("Go to album" to { music.openAlbum(t.albumId) })
            }
        }
        if (playlist != null && i != null) {
            if (i > 0) add("Move up" to { music.movePlaylistTrack(playlist, i, i - 1) })
            if (i < n - 1) add("Move down" to { music.movePlaylistTrack(playlist, i, i + 1) })
            add("Remove from playlist" to { music.removeFromPlaylist(playlist, i) })
        }
    }, onDismiss)
}

/** Add to playlist: New playlist, then the account's playlists. */
@Composable
fun TvAddToPlaylistDialog(repo: ServerRepository, tracks: List<MusicTrack>, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var playlists by remember { mutableStateOf<List<MusicPlaylist>?>(null) }
    var naming by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { MusicPlaylists.list(repo) { list, e -> playlists = list.orEmpty(); e?.let(onDone) } }
    LaunchedEffect(naming) { if (!naming) repeat(10) { awaitFrame(); if (first.tryFocus()) return@LaunchedEffect } }
    if (naming) {
        TvTextEntryDialog("New playlist's name", "", onDismiss = { naming = false; onDismiss() }) { name ->
            if (name.isNotBlank()) MusicPlaylists.create(repo, name, tracks) { onDone(if (it.startsWith("Saved")) "Added to ${name.trim()}" else it) }
        }
        return
    }
    TvDialogFrame(if (tracks.size == 1) "Add “${tracks[0].title}” to" else "Add ${tracks.size} songs to", onDismiss, width = 640) {
        LazyColumn(Modifier.heightIn(max = 440.dp).okAfterFreshPress()) {
            item { TvValueRow("New playlist…", focus = first) { naming = true } }
            itemsIndexed(playlists.orEmpty()) { _, p ->
                TvValueRow(p.name, musicLength(p.trackCount, p.duration)) { onDismiss(); MusicPlaylists.add(repo, p, tracks, onDone) }
            }
        }
    }
}
