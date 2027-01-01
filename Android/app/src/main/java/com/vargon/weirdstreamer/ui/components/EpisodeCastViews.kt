package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.CreditInfo
import com.vargon.weirdstreamer.api.models.EpisodeCast
import com.vargon.weirdstreamer.api.models.LibraryEpisode
import com.vargon.weirdstreamer.api.models.LibraryFile
import kotlinx.coroutines.android.awaitFrame
import java.util.Locale

// An episode's cast (the server's /api/media/cast): the TV's window is here, opened by the episode's Cast button;
// the phone's is in the episode's details (PhoneLibraryScreens.kt).

/** Loads who's in [episode]: (them, an error), both null until it's here. */
@Composable
internal fun rememberEpisodeCast(viewModel: MediaViewModel, episode: LibraryEpisode): Pair<EpisodeCast?, String?> {
    val loaded by produceState<Pair<EpisodeCast?, String?>>(null to null, episode) {
        val server = viewModel.connectedServer
        val file = episode.files.firstOrNull()
        value = if (server == null || file == null) null to "Not connected"
        else attempt { server.api.getEpisodeCast(server.encoded(file.path), episode.season, episode.episode) }
    }
    return loaded
}

internal fun episodeHeading(episode: LibraryEpisode) =
    String.format(Locale.US, "S%02dE%02d · %s", episode.season, episode.episode, episode.title)

/** A person's scenes in [episode], null for none. */
internal suspend fun episodeScenes(viewModel: MediaViewModel, episode: LibraryEpisode, queue: List<LibraryFile>, personId: Int): PersonScenes? =
    episode.files.firstOrNull()?.let { fileScenes(viewModel, it, queue, "Scenes in this episode", personId) }

/** "Directed by" and "Written by" lines, as (label, people). */
internal fun episodeCrew(cast: EpisodeCast): List<Pair<String, List<CreditInfo>>> =
    listOf("Directed by" to cast.directors.orEmpty(), "Written by" to cast.writers.orEmpty()).filter { it.second.isNotEmpty() }

/** The TV's: a row of faces under each heading; OK opens a person's window. Back closes it. */
@Composable
internal fun TvEpisodeCastDialog(viewModel: MediaViewModel, episode: LibraryEpisode, queue: List<LibraryFile>, onDismiss: () -> Unit) {
    val (cast, error) = rememberEpisodeCast(viewModel, episode)
    val first = remember { FocusRequester() }
    LaunchedEffect(cast) {
        if (cast == null) return@LaunchedEffect
        awaitFrame()
        runCatching { first.requestFocus() }
    }
    TvDialogFrame(episodeHeading(episode), onDismiss, width = 880) {
        val groups = cast?.groups.orEmpty()
        when {
            error != null -> TvNote("Couldn't load the cast: $error")
            cast == null -> TvNote("Loading…")
            groups.isEmpty() && episodeCrew(cast).isEmpty() -> TvNote("TMDB has no cast for this episode.")
            else -> Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (groups.isEmpty()) episodeCrew(cast).forEach { (label, people) -> CreditLine(label, people) }
                groups.forEachIndexed { i, group ->
                    Column(Modifier.wholeInView()) {
                        if (i == 0) episodeCrew(cast).forEach { (label, people) -> CreditLine(label, people) } // in view with the first row
                        Text(group.heading, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
                        CastRow(viewModel, group.people, firstRequester = if (i == 0) first else null) { episodeScenes(viewModel, episode, queue, it) }
                    }
                }
            }
        }
    }
}
