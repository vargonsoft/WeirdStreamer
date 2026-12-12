package com.vargon.weirdstreamer.ui.components

import android.util.Base64
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vargon.weirdstreamer.api.models.MusicLyrics
import com.vargon.weirdstreamer.downloads.DownloadStore
import com.vargon.weirdstreamer.music.MusicDownloads
import com.vargon.weirdstreamer.music.MusicPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Lyrics in now playing (docs/MUSIC.md, Lyrics), the phone's and the TV's: a downloaded track's saved ones, else the
// server's (its .lrc, its tags or LRCLIB). Timed lines follow the song, the one sung marked; on the phone a tap on a
// line jumps there, and a scroll by hand holds the following for a few seconds.

private sealed interface LyricsState {
    data object Loading : LyricsState
    data class Failed(val message: String) : LyricsState
    data class Loaded(val lyrics: MusicLyrics) : LyricsState
}

/** The last few tracks' lyrics, so going back to one doesn't ask again. */
private val lyricsCache = object : LinkedHashMap<String, MusicLyrics>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MusicLyrics>?) = size > 12
}

private suspend fun loadLyrics(entry: MusicPlayer.Entry): LyricsState = withContext(Dispatchers.IO) {
    val path = entry.track.path
    val repo = MusicPlayer.server
    val key = "${repo?.address}|$path"
    synchronized(lyricsCache) { lyricsCache[key] }?.let { return@withContext LyricsState.Loaded(it) }
    if (repo != null) {
        MusicDownloads.localLyrics(repo.address, DownloadStore.accountOf(repo.address), path)?.let { return@withContext LyricsState.Loaded(it) }
    }
    repo ?: return@withContext LyricsState.Failed("Not connected")
    try {
        val r = repo.api.musicLyrics(Base64.encodeToString(path.toByteArray(), Base64.NO_WRAP))
        val body = r.body()
        if (!r.isSuccessful || body == null) LyricsState.Failed(if (r.code() == 503) "Couldn't reach LRCLIB" else "The server answered ${r.code()}")
        else {
            synchronized(lyricsCache) { lyricsCache[key] = body }
            LyricsState.Loaded(body)
        }
    } catch (e: java.io.IOException) {
        LyricsState.Failed("The server can't be reached")
    }
}

/** The index of the timed line being sung at `seconds` (-1 before the first). */
internal fun lyricLineAt(lines: List<com.vargon.weirdstreamer.api.models.LyricLine>, seconds: Double): Int {
    var i = -1
    while (i + 1 < lines.size && lines[i + 1].at <= seconds + 0.2) i++
    return i
}

@Composable
fun MusicLyricsView(entry: MusicPlayer.Entry, modifier: Modifier = Modifier, tv: Boolean = false) {
    val state by produceState<LyricsState>(LyricsState.Loading, entry.key, entry.track.path) { value = loadLyrics(entry) }
    val text = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val bodyStyle = if (tv) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium
    Box(modifier, contentAlignment = Alignment.Center) {
        when (val s = state) {
            LyricsState.Loading -> CircularProgressIndicator()
            is LyricsState.Failed -> Text("Couldn't load the lyrics: ${s.message}", color = muted, textAlign = TextAlign.Center)
            is LyricsState.Loaded -> {
                val l = s.lyrics
                val lines = l.lines.orEmpty()
                when {
                    lines.isNotEmpty() -> TimedLyrics(lines, l.source, tv, text, muted)
                    !l.plain.isNullOrBlank() -> {
                        val scroll = rememberScrollState()
                        Box(Modifier.fillMaxSize().tvScrollKeys(tv, scroll).verticalScroll(scroll)) {
                            Text(l.plain + if (l.source == "lrclib") "\n\nLyrics from LRCLIB" else "", style = bodyStyle,
                                color = text,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp, horizontal = if (tv) 16.dp else 0.dp))
                        }
                    }
                    else -> Text(if (l.instrumental) "Instrumental" else "No lyrics for this song", color = muted, style = bodyStyle)
                }
            }
        }
    }
}

@Composable
private fun TimedLyrics(lines: List<com.vargon.weirdstreamer.api.models.LyricLine>, source: String?, tv: Boolean, text: Color, muted: Color) {
    val listState = rememberLazyListState()
    val current = lyricLineAt(lines, MusicPlayer.position)
    var touchedAt by remember { mutableLongStateOf(0L) }
    val accent = WeirdStreamerThemeAccent()
    val style = if (tv) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge
    // A scroll by hand: hold the following for 4 seconds
    val holding = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) touchedAt = System.currentTimeMillis()
                return Offset.Zero
            }
        }
    }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(current) {
        if (current < 0 || System.currentTimeMillis() - touchedAt < 4000) return@LaunchedEffect
        // The line sung a third of the way down
        val offset = -(listState.layoutInfo.viewportSize.height / 3)
        if (first) listState.scrollToItem(current, offset) else listState.animateScrollToItem(current, offset)
        first = false
    }
    LazyColumn(Modifier.fillMaxSize().tvScrollKeys(tv, listState) { touchedAt = System.currentTimeMillis() }.nestedScroll(holding),
        state = listState, contentPadding = PaddingValues(vertical = 24.dp, horizontal = if (tv) 16.dp else 0.dp)) {
        itemsIndexed(lines) { i, line ->
            Text(line.text.ifEmpty { "♪" }, style = style,
                fontWeight = if (i == current) FontWeight.Bold else FontWeight.Normal,
                color = if (i == current) accent else text,
                modifier = Modifier.fillMaxWidth()
                    .alpha(if (i < current) 0.7f else if (i == current) 1f else 0.9f)
                    .let { if (tv) it else it.clickable { MusicPlayer.seekTo(line.at) } }
                    .padding(vertical = if (tv) 6.dp else 8.dp))
        }
        if (source == "lrclib") item {
            Text("Lyrics from LRCLIB", style = MaterialTheme.typography.labelSmall, color = muted,
                modifier = Modifier.padding(top = 16.dp))
        }
    }
}

/**
 * On the TV: the lyrics take focus (outlined in the accent while they have it), and Up and Down scroll them.
 * At the top or bottom the key moves focus on as usual.
 */
@Composable
private fun Modifier.tvScrollKeys(tv: Boolean, state: ScrollableState, onScroll: () -> Unit = {}): Modifier {
    if (!tv) return this
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    val accent = WeirdStreamerThemeAccent()
    val step = with(LocalDensity.current) { 180.dp.toPx() }
    return this
        .border(3.dp, if (focused) accent else Color.Transparent, MaterialTheme.shapes.medium)
        .clip(MaterialTheme.shapes.medium)
        .onFocusChanged { focused = it.isFocused }
        .onPreviewKeyEvent { e ->
            val down = when (e.key) { Key.DirectionDown -> true; Key.DirectionUp -> false; else -> return@onPreviewKeyEvent false }
            if (e.type != KeyEventType.KeyDown || !(if (down) state.canScrollForward else state.canScrollBackward)) return@onPreviewKeyEvent false
            onScroll()
            scope.launch { state.animateScrollBy(if (down) step else -step) }
            true
        }
        .focusable()
}

/** The theme's heading color (gold in Ember), as the players mark what's playing. */
@Composable
private fun WeirdStreamerThemeAccent() =
    com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme.spec.headingColor.takeOrElse { MaterialTheme.colorScheme.primary }
