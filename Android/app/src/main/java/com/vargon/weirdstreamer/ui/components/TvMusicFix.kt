package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.vargon.weirdstreamer.api.models.MusicAlbum
import com.vargon.weirdstreamer.api.models.MusicRelease
import com.vargon.weirdstreamer.music.MusicBrowser
import com.vargon.weirdstreamer.music.MusicFix
import kotlinx.coroutines.android.awaitFrame

/**
 * The TV's Fix for an album's match (admins; PhoneMusicFixSheet is the phone's): the album and artist to
 * search for, the searches, the releases found (OK matches one, Right shows its other editions), the
 * release's covers, and matching by tags, no match or again by itself.
 */
@Composable
fun TvMusicFixDialog(music: MusicBrowser, album: MusicAlbum) {
    val fix = remember(album.id) { MusicFix(music.repo, music.lib, album) { id -> music.matchChanged(id) } }
    DisposableEffect(fix) { onDispose { fix.close() } }
    val close = { music.fixing = null }
    var entry by remember { mutableStateOf<String?>(null) } // "album" or "artist"
    var confirming by remember { mutableStateOf<MusicRelease?>(null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(10) { awaitFrame(); if (runCatching { first.requestFocus() }.isSuccess) return@LaunchedEffect } }
    TvDialogFrame("Fix ${album.title}", close, width = 880) {
        TvNote("Now: " + matchSummary(fix))
        LazyColumn(Modifier.heightIn(max = 520.dp).okAfterFreshPress()) {
            item { TvValueRow("Album", fix.albumQuery, focus = first) { entry = "album" } }
            item { TvValueRow("Artist", fix.artistQuery) { entry = "artist" } }
            item { TvValueRow("Search MusicBrainz") { if (!fix.busy) fix.search() } }
            if (fix.info?.fingerprint == true) item { TvValueRow("Search by fingerprint") { if (!fix.busy) fix.fingerprint() } }
            if (fix.info?.match?.release != null) item { TvValueRow("Choose a cover") { if (!fix.busy) fix.loadCovers() } }
            item { TvValueRow("Use the files' tags") { if (!fix.busy) fix.save("tags") } }
            item { TvValueRow("No match") { if (!fix.busy) fix.save("none") } }
            item { TvValueRow("Match again by itself") { if (!fix.busy) fix.save("reset") } }
            if (fix.busy) item { TvNote("Asking MusicBrainz…") }
            fix.error?.let { e -> item { Text(e, color = MaterialTheme.colorScheme.error) } }
            fix.covers?.let { covers ->
                item { Text("Choose a cover", style = MaterialTheme.typography.titleMedium) }
                if (covers.isEmpty()) item { TvNote("The Cover Art Archive has no pictures of this release.") }
                else item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
                        items(covers, key = { it.id }) { c ->
                            Box(Modifier.width(140.dp)) {
                                TvMusicTile(if (c.front) "Front" else c.types.orEmpty().joinToString(", "), null, c.thumb, Icons.Default.Album) {
                                    fix.save("cover", cover = c.id)
                                }
                            }
                        }
                    }
                }
            }
            fix.results?.let { results ->
                item { Text(fix.resultsTitle + if (results.isNotEmpty()) " · OK matches, Right shows other editions" else "",
                    style = MaterialTheme.typography.titleMedium) }
                if (results.isEmpty()) item { TvNote("Nothing found.") }
                items(results, key = { "r:" + it.id }) { r ->
                    TvValueRow("${r.title} · ${r.artist}", releaseDetails(r),
                        onStep = { if (it > 0 && !r.groupId.isNullOrEmpty() && !fix.busy) fix.editions(r) }) { confirming = r }
                }
            }
        }
    }
    when (entry) {
        "album" -> TvTextEntryDialog("Album", fix.albumQuery, onDismiss = { entry = null }) { fix.albumQuery = it; fix.search() }
        "artist" -> TvTextEntryDialog("Artist", fix.artistQuery, onDismiss = { entry = null }) { fix.artistQuery = it; fix.search() }
    }
    confirming?.let { r ->
        TvConfirmDialog("Match to ${r.title}?", r.artist + " · " + releaseDetails(r), "Match", onDismiss = { confirming = null }) {
            fix.save("release", release = r.id)
        }
    }
}
