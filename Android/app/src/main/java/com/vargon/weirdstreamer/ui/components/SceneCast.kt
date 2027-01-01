package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.CreditInfo
import com.vargon.weirdstreamer.api.models.LibraryFile
import com.vargon.weirdstreamer.api.models.ScenePerson
import com.vargon.weirdstreamer.api.models.TitleDetail
import com.vargon.weirdstreamer.api.models.TrickplayFrame
import com.vargon.weirdstreamer.api.models.VideoScenes
import kotlin.math.abs

// Who's on screen (libraries with Recognize actors on; the server's /api/media/scenes): while a video is
// paused, the players show the actors recognised around that moment. Each opens their window
// (PersonDialogs.kt, TvPersonDialog.kt), which lists their scenes in the video. As the web's scenes.js.

/** The preview frames are 10 seconds apart: someone seen in the one before or after this moment is in the scene. */
private const val SCENE_NEAR_S = 12.0

/** The people recognised around [positionMs], in the cast's order. */
fun VideoScenes.at(positionMs: Long): List<ScenePerson> =
    people.filter { p -> p.times.any { abs(it - positionMs / 1000.0) <= SCENE_NEAR_S } }

/**
 * A person's scenes in a video, for their window: where each starts (seconds), the video's preview frames,
 * and what picking one does. Opened from a player, [libraryId] is its video's library, and [openTitle] leaves
 * the player for a title's page (null: titles don't open from there).
 */
class PersonScenes(
    val heading: String,
    val starts: List<Int>,
    val frames: List<TrickplayFrame>,
    val play: (Int) -> Unit,
    val libraryId: String? = null,
    val openTitle: ((String, Int) -> Unit)? = null,
) {
    fun frame(at: Int) = frames.firstOrNull { it.time == at }?.url
}

/** The video's scenes for a player (null until they're here, or without any). */
@Composable
fun rememberVideoScenes(viewModel: MediaViewModel, path: String): VideoScenes? {
    val scenes by produceState<VideoScenes?>(null, path) {
        value = viewModel.scenesFor(path)?.takeIf { it.people.isNotEmpty() }
    }
    return scenes
}

/** [person]'s scenes, for their window over the player playing [path]. */
fun playerScenes(viewModel: MediaViewModel, path: String, scenes: VideoScenes, person: ScenePerson,
                 frames: List<TrickplayFrame>, onBack: (String) -> Unit, play: (Int) -> Unit) =
    PersonScenes("Scenes in this video", person.scenes, frames, play, scenes.libraryId,
        if (!viewModel.opensTitlePages(scenes.libraryId)) null
        else { kind, id -> onBack(path); viewModel.jumpToTitle(scenes.libraryId, kind, id) })

/** A movie title page's person: their scenes in its (first) file, null for none. */
suspend fun titleScenes(viewModel: MediaViewModel, title: TitleDetail, personId: Int): PersonScenes? {
    val file: LibraryFile = title.files?.firstOrNull()?.takeIf { title.kind == "movie" } ?: return null
    return fileScenes(viewModel, file, title.files.orEmpty(), "Scenes in ${title.title}", personId)
}

/** A person's scenes in [file], null for none; one picked plays with [queue]. */
suspend fun fileScenes(viewModel: MediaViewModel, file: LibraryFile, queue: List<LibraryFile>, heading: String, personId: Int): PersonScenes? {
    val repo = viewModel.connectedServer ?: return null
    val person = repo.scenes(file.path)?.people?.firstOrNull { it.id == personId } ?: return null
    return PersonScenes(heading, person.scenes, repo.trickplayOf(file.path),
        play = { viewModel.playLibraryFileAt(file, queue, it * 1000L) })
}

fun ScenePerson.credit() = CreditInfo(tmdbId = id, name = name, character = character, profile = photo)

@Composable
private fun Face(viewModel: MediaViewModel, person: ScenePerson, size: Int) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
        androidx.compose.material3.Text(person.name.take(1), color = Color.White)
        viewModel.serverUrl(person.photo)?.let { RemoteImage(it, Modifier.fillMaxSize()) }
    }
}

/** The TV's list of who's in the paused scene: only to read. Down, then In this scene, opens them. */
@Composable
fun TvScenePanel(viewModel: MediaViewModel, people: List<ScenePerson>, modifier: Modifier = Modifier) {
    Column(modifier.width(300.dp).background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(12.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        androidx.tv.material3.Text("In this scene", color = Color.White.copy(alpha = 0.8f),
            style = androidx.tv.material3.MaterialTheme.typography.labelLarge)
        people.take(5).forEach { p ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Face(viewModel, p, 44)
                Column {
                    androidx.tv.material3.Text(p.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = androidx.tv.material3.MaterialTheme.typography.titleSmall)
                    p.character?.takeIf { it.isNotBlank() }?.let {
                        androidx.tv.material3.Text(it, color = Color.White.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = androidx.tv.material3.MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (people.size > 5) androidx.tv.material3.Text("and ${people.size - 5} more", color = Color.White.copy(alpha = 0.8f),
            style = androidx.tv.material3.MaterialTheme.typography.bodySmall)
        androidx.tv.material3.Text("Press Down to choose one", color = Color.White.copy(alpha = 0.8f),
            style = androidx.tv.material3.MaterialTheme.typography.bodySmall)
    }
}

/** The TV's choice of who's in the scene (the toolbar's In this scene): OK opens one. */
@Composable
fun TvSceneDialog(viewModel: MediaViewModel, people: List<ScenePerson>, onDismiss: () -> Unit, onChosen: (ScenePerson) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    TvDialogFrame("In this scene", onDismiss, width = 520) {
        if (people.isEmpty()) TvNote("No one was recognized around this moment.")
        LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp)) {
            itemsIndexed(people, key = { _, p -> p.id }) { i, p ->
                Row(Modifier.fillMaxWidth()
                    .then(if (i == 0) Modifier.focusRequester(first) else Modifier)
                    .tvClickable(shape = RoundedCornerShape(8.dp), focusedScale = 1f, borderWidth = 2.dp, onClick = { onChosen(p) })
                    .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Face(viewModel, p, 52)
                    Column {
                        androidx.tv.material3.Text(p.name, style = androidx.tv.material3.MaterialTheme.typography.titleMedium)
                        p.character?.takeIf { it.isNotBlank() }?.let {
                            androidx.tv.material3.Text(it, style = androidx.tv.material3.MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

/** The phone's row of who's in the paused scene: a tap opens one. */
@Composable
fun PhoneSceneRow(viewModel: MediaViewModel, people: List<ScenePerson>, modifier: Modifier = Modifier, onChosen: (ScenePerson) -> Unit) {
    LazyRow(modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp)).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        items(people, key = { it.id }) { p ->
            Column(Modifier.width(84.dp).clip(RoundedCornerShape(8.dp)).clickable { onChosen(p) }.padding(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Face(viewModel, p, 48)
                androidx.compose.material3.Text(p.name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    style = androidx.compose.material3.MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** A scene in a person's window: its preview frame and time. */
@Composable
fun SceneTile(viewModel: MediaViewModel, scenes: PersonScenes, at: Int, width: Int, modifier: Modifier = Modifier,
              label: @Composable (String) -> Unit) {
    Column(modifier.width(width.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height((width * 9 / 16).dp).clip(RoundedCornerShape(6.dp)).background(Color.Gray.copy(alpha = 0.3f))) {
            viewModel.serverUrl(scenes.frame(at))?.let { RemoteImage(it, Modifier.fillMaxSize()) }
        }
        label(formatTime(at * 1000L))
    }
}
