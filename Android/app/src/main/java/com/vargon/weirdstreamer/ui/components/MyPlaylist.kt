package com.vargon.weirdstreamer.ui.components

import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.api.models.PlaylistTarget
import com.vargon.weirdstreamer.repository.FileItem

// My Playlist: the account's own list of videos and songs (the server's /api/playlist), a row below Continue
// Watching on the home screen. Its state and requests are MediaViewModel's; this has its models and the actions the
// menus offer (holding OK on the TV, a long press on the phone).

/** A menu's line. */
class MenuAction(val label: String, val run: () -> Unit)

/** The menu open over the browser: a tile's, by holding OK or a long press. */
class ActionMenu(val title: String, val actions: List<MenuAction>)

/** Adds file [path] (a client path) to My Playlist, or takes it off when it's on it. */
fun playlistAction(viewModel: MediaViewModel, path: String): MenuAction =
    if (path in viewModel.playlistPaths) MenuAction("Remove from My Playlist") { viewModel.removeFromPlaylist(listOf(path)) }
    else MenuAction("Add to My Playlist") { viewModel.addToPlaylist(viewModel.playlistFiles(listOf(path))) }

/** Adds a title, a season, an album or a folder. */
fun playlistAction(viewModel: MediaViewModel, target: PlaylistTarget, label: String = "Add to My Playlist") =
    MenuAction(label) { viewModel.addToPlaylist(target) }

/** The menu of a folder view's item: My Playlist (videos, songs and folders on a server), slideshows (photos too) and Fix match (admins). */
fun fileActions(viewModel: MediaViewModel, item: FileItem): List<MenuAction> = buildList {
    val isParent = item.name == ".." || item.path == "UP"
    if (isParent || HomeTiles.isTile(item) || viewModel.connectedServer == null) return@buildList
    val original = item.originalPath
    when {
        item.isDirectory -> if ('/' in item.path) { // not a whole library
            add(playlistAction(viewModel, PlaylistTarget(dir = item.path)))
            add(slideshowAction(viewModel, PlaylistTarget(dir = item.path), item.shownName))
        }
        original != null && (viewModel.isVideo(item) || item.type == "audio" || item.type == "image") -> {
            if (item.type != "image") add(playlistAction(viewModel, original))
            add(slideshowAction(viewModel, original, item.shownName))
        }
    }
    fixMatchTarget(viewModel, item, false)?.let { (path, isDir) -> add(MenuAction("Fix match") { viewModel.openMatch(path, isDir, item.name) }) }
}

/** An Unmatched file's or show's menu. */
fun unmatchedActions(viewModel: MediaViewModel, f: com.vargon.weirdstreamer.api.models.LibraryFile): List<MenuAction> = buildList {
    add(if (f.dir != null) playlistAction(viewModel, PlaylistTarget(dir = f.dir)) else playlistAction(viewModel, f.path))
    add(if (f.dir != null) slideshowAction(viewModel, PlaylistTarget(dir = f.dir), f.name) else slideshowAction(viewModel, f.path, f.name))
    if (viewModel.canFixMatches) add(MenuAction("Fix match") { viewModel.openMatch(f.path, false, f.name) })
}

/** The menu of a title page's playlist button: the season shown, and the whole show. */
fun showActions(viewModel: MediaViewModel, library: String?, tmdbId: Int, season: com.vargon.weirdstreamer.api.models.LibrarySeason, title: String) = listOf(
    playlistAction(viewModel, PlaylistTarget(library = library, kind = "show", tmdbId = tmdbId, season = season.season), "Add ${season.name} to My Playlist"),
    playlistAction(viewModel, PlaylistTarget(library = library, kind = "show", tmdbId = tmdbId), "Add the whole show to My Playlist"),
    slideshowAction(viewModel, PlaylistTarget(library = library, kind = "show", tmdbId = tmdbId, season = season.season), "$title, ${season.name}", "Add ${season.name} to a slideshow…"),
    slideshowAction(viewModel, PlaylistTarget(library = library, kind = "show", tmdbId = tmdbId), title, "Add the whole show to a slideshow…")
)

/** A poster's menu. */
fun posterActions(viewModel: MediaViewModel, target: PlaylistTarget, title: String) =
    listOf(playlistAction(viewModel, target), slideshowAction(viewModel, target, title))

/** The entry's heading and its row's (which keys the card last focused in it). */
const val PLAYLIST_HEADING = "My Playlist"
/** How many entries the home screen's row shows; the editor shows them all. */
const val PLAYLIST_ROW = 50

/** Tracks, as what to add. */
fun targetOf(viewModel: MediaViewModel, tracks: List<com.vargon.weirdstreamer.api.models.MusicTrack>): PlaylistTarget =
    viewModel.playlistFiles(tracks.filter { !it.missing }.map { it.path })
