package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Folder
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Password
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Switch
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.vargon.weirdstreamer.api.models.AdminStream
import com.vargon.weirdstreamer.api.models.LibraryFolder
import com.vargon.weirdstreamer.api.models.BackgroundJob
import com.vargon.weirdstreamer.api.models.StorageUse
import com.vargon.weirdstreamer.api.models.JobLoad
import com.vargon.weirdstreamer.api.models.TrickplaySettings
import com.vargon.weirdstreamer.repository.ServerRepository
import com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme
import kotlinx.coroutines.launch
import java.util.Locale

// The TV Settings' administration tabs (Server, Users, Streams, Jobs) and the Account tab's password
// change, drawn for the remote on the models the phone's use (AdminSettings.kt). Each change saves
// at once (the phone's Server tab has a Save button); the server's answer shows as a toast.

// ---------------------------------------------------------------------------------------------
// Building blocks

@Composable
internal fun TvSectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, color = WeirdStreamerTheme.spec.headingColor,
        modifier = Modifier.padding(top = 16.dp, bottom = 12.dp))
}

@Composable
internal fun TvNote(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(bottom = 12.dp))
}

/** Shows each new [notice] as a toast (longer for an error). */
@Composable
internal fun TvNoticeToast(notice: Notice?) {
    val context = LocalContext.current
    LaunchedEffect(notice) {
        notice?.let { (text, isError) ->
            Toast.makeText(context, text, if (isError) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
        }
    }
}

/** A TV dialog's box: its title and rows. */
@Composable
internal fun TvDialogFrame(title: String, onDismiss: () -> Unit, width: Int = 720, scrolls: Boolean = false,
                           content: @Composable ColumnScope.() -> Unit) {
    val spec = WeirdStreamerTheme.spec
    val panel = spec.panelColor.takeOrElse { MaterialTheme.colorScheme.surface }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            // a long one (no lazy lists in it) scrolls to the row focused
            Modifier.width(width.dp).background(panel, RoundedCornerShape(16.dp))
                .then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall, color = spec.headingColor.takeOrElse { MaterialTheme.colorScheme.onSurface })
            content()
        }
    }
}

/**
 * A dialog's row: a label and its value, filled with the focus color when focused. OK runs
 * [onClick]; with [onStep], Left and Right step the value (shown between ‹ ›).
 */
@Composable
internal fun TvValueRow(label: String, value: String = "", focus: FocusRequester? = null, destructive: Boolean = false,
                        onStep: ((Int) -> Unit)? = null, onClick: () -> Unit) {
    val spec = WeirdStreamerTheme.spec
    var focused by remember { mutableStateOf(false) }
    val color = when {
        focused -> spec.focusLabel.takeOrElse { Color.Black }
        destructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        Modifier.fillMaxWidth()
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { onClick(); true }
                    Key.DirectionRight -> onStep?.let { it(1); true } ?: false
                    Key.DirectionLeft -> onStep?.let { it(-1); true } ?: false
                    else -> false
                }
            }
            .focusable()
            .background(if (focused) spec.focusColor.takeOrElse { Color.White } else Color.Transparent, RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = color, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (value.isNotEmpty()) {
            Text(if (focused && onStep != null) "‹  $value  ›" else value, color = color, style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Steps [current] by [by] among [options]' keys, round. */
private fun stepOption(options: List<Pair<String, String>>, current: String, by: Int): String {
    val i = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
    return options[((i + by) % options.size + options.size) % options.size].first
}

/** A list to pick one from, the current one focused and ticked. */
@Composable
internal fun TvChoiceDialog(title: String, options: List<Pair<String, String>>, selected: String,
                            onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val start = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val chosen = remember { FocusRequester() }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (start - 3).coerceAtLeast(0))
    LaunchedEffect(Unit) { runCatching { chosen.requestFocus() } }
    TvDialogFrame(title, onDismiss, width = 520) {
        LazyColumn(state = list, modifier = Modifier.heightIn(max = 420.dp)) {
            itemsIndexed(options) { i, (key, label) ->
                TvValueRow(label, if (key == selected) "✓" else "", focus = if (i == start) chosen else null) {
                    onPick(key); onDismiss()
                }
            }
        }
    }
}

/** What a text entry asks for: the keyboard and whether it's hidden as typed. */
internal enum class TvEntryKind { Plain, Secret, Number, Address, Username }

/** One text value to type: OK on the keyboard or Save keeps it. */
@Composable
internal fun TvTextEntryDialog(title: String, initial: String, kind: TvEntryKind = TvEntryKind.Plain, note: String? = null, confirm: String = "Save",
                               onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
    val keyboard = when (kind) {
        TvEntryKind.Secret -> secretKeyboard(ImeAction.Done)
        TvEntryKind.Number -> KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done)
        TvEntryKind.Address -> addressKeyboard(ImeAction.Done)
        TvEntryKind.Username -> usernameKeyboard(ImeAction.Done)
        TvEntryKind.Plain -> KeyboardOptions(imeAction = ImeAction.Done)
    }
    fun done() { onDismiss(); onDone(value) }
    TvDialogFrame(title, onDismiss) {
        note?.let { TvNote(it) }
        TextField(
            value = value,
            onValueChange = { value = if (kind == TvEntryKind.Number) it.filter(Char::isDigit) else it },
            colors = tvTextFieldColors(), singleLine = true,
            visualTransformation = if (kind == TvEntryKind.Secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = keyboard,
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { done() }),
            modifier = Modifier.fillMaxWidth().tvFieldLeavesOnUpDown().focusRequester(field)
        )
        TvDialogButtons(confirm = confirm, onDismiss = onDismiss, onConfirm = ::done)
    }
}

/** A dialog's Cancel and main buttons, at its end. */
@Composable
internal fun TvDialogButtons(confirm: String, onDismiss: () -> Unit, enabled: Boolean = true, onConfirm: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
        TvSecondaryButton(onClick = onDismiss) { Text("Cancel") }
        Spacer(Modifier.width(8.dp))
        Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = { if (enabled) onConfirm() }) { Text(confirm) }
    }
}

/** Asks before something that can't be undone. */
@Composable
internal fun TvConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val cancel = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { cancel.requestFocus() } }
    TvDialogFrame(title, onDismiss, width = 560) {
        TvNote(text)
        Row(Modifier.fillMaxWidth().okAfterFreshPress(), horizontalArrangement = Arrangement.End) {
            TvSecondaryButton(onClick = onDismiss, modifier = Modifier.focusRequester(cancel)) { Text("Cancel") }
            Spacer(Modifier.width(8.dp))
            Button(shape = tvButtonShape(), colors = tvButtonColors(), onClick = { onDismiss(); onConfirm() }) { Text(confirm) }
        }
    }
}

/** A box of text to read (a stream, the storage), focusable so the D-pad scrolls to it. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun TvInfoCard(focus: FocusRequester? = null, up: FocusRequester? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        onClick = {},
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
            focusedContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
            pressedContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
        ),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = Border(border = BorderStroke(2.dp, tvFocusBorderColor()), inset = 0.dp, shape = MaterialTheme.shapes.small)
        ),
        shape = ClickableSurfaceDefaults.shape(MaterialTheme.shapes.small),
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .focusProperties { up?.let { this.up = it } }
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}

/** The first row of a tab still loading, or with nothing to show: the tabs' Down lands on it. */
@Composable
private fun TvPlaceholderRow(text: String, first: FocusRequester, up: FocusRequester) {
    TvSettingsRow(text, focus = first, up = up, onClick = {}) {}
}

@Composable
private fun TvChevron() = Icon(Icons.Default.ChevronRight, contentDescription = null)

@Composable
private fun TvSwitch(on: Boolean) = Switch(checked = on, onCheckedChange = null, colors = tvSwitchColors())

// ---------------------------------------------------------------------------------------------
// Server tab

/** A text value of the Server tab being typed: what it is, and where it goes. */
private class TextEntry(val title: String, val initial: String, val kind: TvEntryKind, val note: String? = null, val onDone: (String) -> Unit)

/** A list of the Server tab being picked from. */
private class ChoiceEntry(val title: String, val options: List<Pair<String, String>>, val selected: String, val onPick: (String) -> Unit)

@Composable
fun TvServerTab(server: ServerRepository, first: FocusRequester, up: FocusRequester,
                onPlay: (path: String, name: String, duration: Double) -> Unit = { _, _, _ -> }) {
    val m = rememberServerSettings(server)
    val damaged = rememberDamagedVideos(server)
    TvNoticeToast(damaged.message)
    var damagedVideo by remember { mutableStateOf<com.vargon.weirdstreamer.api.models.DamagedVideo?>(null) }
    var emptying by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<com.vargon.weirdstreamer.api.models.TrashItem?>(null) }
    TvNoticeToast(m.message)
    TvNoticeToast(m.groupMessage)
    TvNoticeToast(m.backupMessage)
    var entry by remember { mutableStateOf<TextEntry?>(null) }
    var choice by remember { mutableStateOf<ChoiceEntry?>(null) }
    val libs = m.libraries
    TvNoticeToast(libs.message)
    val picker = rememberFolderPicker(server)
    var browsing by remember { mutableStateOf(false) }
    var group by remember { mutableStateOf<String?>(null) }
    var showHardware by remember { mutableStateOf(false) }

    val config = m.config
    if (config == null) {
        TvPlaceholderRow(m.loadError ?: "Loading…", first, up)
        return
    }

    TvSectionTitle("Libraries")
    TvNote("Libraries appear on the home screen in this order, with TV Shows, Movies and Music first. A library can have " +
        "several folders. Each folder shows separately or merges with the others.")
    libs.list.forEachIndexed { i, l ->
        val groups = if (l.groups.isEmpty()) "No groups (no one sees it)" else "Groups: ${l.groups.joinToString(", ")}"
        val problems = libraryProblems(l)
        TvSettingsRow(l.name.ifBlank { "(no name)" },
            (l.paths.joinToString("\n") { if (it.asFolder) "${it.path} (the folder \u201c${it.shownName}\u201d)" else it.path } + "\n${optionLabel(libraryTypes, l.type)} · $groups" +
                problems.joinToString("") { "\n\u26A0 $it" }),
            focus = if (i == 0) first else null, up = if (i == 0) up else null,
            onClick = { libs.open(l, m.groupNames) }) { TvChevron() }
    }
    // A new library starts from its first folder (typed, or picked from the server's), seen by every group
    fun addLibrary(path: String) {
        val e = LibraryEdit(null, m.groupNames.toList())
        if (libs.addFolder(e, path)) libs.save(e) { saved -> if (saved != null) libs.open(saved, m.groupNames) }
    }
    TvSettingsRow("Add a library", "Pick a folder on the server. You can add more later.", focus = if (libs.list.isEmpty()) first else null,
        up = if (libs.list.isEmpty()) up else null, onClick = {
            entry = TextEntry("Add a library", "", TvEntryKind.Address, "The folder's path on the server, such as /srv/media/Movies.") { addLibrary(it) }
        }) { Icon(Icons.Default.Add, contentDescription = null) }
    // the server's folders, to pick a library's from (as the web's Browse…): chosen, it's added as typing it is
    TvSettingsRow("Browse for a library folder", "Browse server folders and pick one", onClick = {
        picker.open("", libs.list.lastOrNull()?.paths?.lastOrNull()?.path)
        browsing = true
    }) { Icon(Icons.Default.Folder, contentDescription = null) }
    if (browsing && libs.editing == null) TvFolderPicker(picker, onDismiss = { browsing = false }) { path ->
        browsing = false
        addLibrary(path)
    }

    TvSectionTitle("Groups")
    TvNote("Each user is in one group, and each library lists the groups that can see it. New users start in the default group.")
    m.groupNames.forEach { g ->
        TvSettingsRow(g, if (g == m.groupNames.firstOrNull()) "The default group" else null, onClick = { group = g }) { TvChevron() }
    }
    TvSettingsRow("Add a group", onClick = {
        entry = TextEntry("Add a group", "", TvEntryKind.Plain) { m.createGroup(it) }
    }) { Icon(Icons.Default.Add, contentDescription = null) }

    TvSectionTitle("Server")
    TvSettingsRow("Name", m.serverName.ifBlank { "Not set" } + " · shown in app server lists", onClick = {
        entry = TextEntry("Server name", m.serverName, TvEntryKind.Plain) { m.serverName = it; m.save() }
    }) { TvChevron() }
    TvSettingsRow("Port", m.port, onClick = {
        entry = TextEntry("Port", m.port, TvEntryKind.Number, "Takes effect when the server restarts.") { m.port = it; m.save() }
    }) { TvChevron() }
    TvSettingsRow("Host", m.host.ifBlank { "Every address" }, onClick = {
        entry = TextEntry("Host", m.host, TvEntryKind.Address, "The address the server listens on; empty for every address.") { m.host = it; m.save() }
    }) { TvChevron() }

    TvSectionTitle("Streaming")
    TvSettingsRow("Enable HTTP/2", onClick = { m.http2 = !m.http2; m.saveSoon() }) { TvSwitch(m.http2) }
    TvSettingsRow("Pause background jobs while anyone is streaming", "Finding intros and credits, trickplay frames, cleanup",
        onClick = { m.pauseJobs = !m.pauseJobs; m.saveSoon() }) { TvSwitch(m.pauseJobs) }
    TvSettingsRow("Hardware encoding", hardwareSummary(m.hardware, config),
        onClick = { if (m.hardware != null) showHardware = true }) { Icon(Icons.Default.Memory, contentDescription = null) }

    TvSectionTitle("Backups")
    TvNote("Each backup holds both databases and config.yml. The databases hold accounts, watch progress, matches, " +
        "and marked intros and credits. To restore a backup, stop the server and run bin/wscli backup restore.")
    TvSettingsRow("Back up", optionLabel(BackupSettings.schedules, m.backupSchedule), onClick = {
        choice = ChoiceEntry("Back up", BackupSettings.schedules, m.backupSchedule) { m.backupSchedule = it; m.save() }
    }) { TvChevron() }
    if (m.backupSchedule == "weekly") {
        TvSettingsRow("On", optionLabel(BackupSettings.days, m.backupDay), onClick = {
            choice = ChoiceEntry("Back up on", BackupSettings.days, m.backupDay) { m.backupDay = it; m.save() }
        }) { TvChevron() }
    }
    if (m.backupSchedule != "off") {
        TvSettingsRow("At", "${m.backupTime} (24-hour, server time)", onClick = {
            entry = TextEntry("Back up at", m.backupTime, TvEntryKind.Plain, "24-hour, the server's time, such as 04:00.") {
                if (BackupSettings.validTime(it.trim())) { m.backupTime = it.trim(); m.save() }
                else m.backupMessage = "That isn't a time: use 24-hour, such as 04:00" to true
            }
        }) { TvChevron() }
    }
    TvSettingsRow("Backups kept", "${m.backupKeep}: the newest; the oldest go", onClick = {
        entry = TextEntry("Backups kept", m.backupKeep, TvEntryKind.Number, "1 to 365.") {
            if ((it.toIntOrNull() ?: 0) in 1..365) { m.backupKeep = it; m.save() }
            else m.backupMessage = "Keep 1 to 365 backups" to true
        }
    }) { TvChevron() }
    val list = m.backups
    TvSettingsRow(if (m.backingUp) "Backing up…" else "Back up now",
        if (list == null) "Couldn't read the backups." else BackupSettings.where(list),
        onClick = { if (!m.backingUp) m.backUpNow() }) { Icon(Icons.Default.Backup, contentDescription = null) }
    list?.backups.orEmpty().forEach { b -> TvNote("${BackupSettings.date(b.created)} · ${formatBytes(b.size)}", Modifier.padding(start = 12.dp)) }

    TvSectionTitle("Damaged videos")
    TvNote(DAMAGED_ABOUT)
    if (damaged.videos?.isEmpty() == true) TvNote("None found.")
    damaged.loadError?.let { TvNote("Couldn't read the damaged videos: $it") }
    damaged.videos.orEmpty().forEach { v ->
        TvSettingsRow(v.name, damagedWhere(v) + "\n" + damagedSizes(v), onClick = { damagedVideo = v }) {
            server.absoluteUrl(v.thumbnailUrl)?.let { thumb ->
                coil.compose.AsyncImage(model = thumb, contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.padding(end = 16.dp).width(160.dp).height(90.dp).clip(RoundedCornerShape(6.dp)))
            }
            TvChevron()
        }
    }
    TvNote(trashText(damaged.trash))
    damaged.trash.items.orEmpty().forEach { t ->
        TvSettingsRow(t.name, trashWhere(t) + "\n" + trashDates(t) + if (t.restorable) "\nOK to restore it" else "",
            onClick = { if (t.restorable) restoring = t }) {
            server.absoluteUrl(t.thumbnailUrl)?.let { thumb ->
                coil.compose.AsyncImage(model = thumb, contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.padding(end = 16.dp).width(160.dp).height(90.dp).clip(RoundedCornerShape(6.dp)))
            }
            if (t.restorable) Icon(Icons.Default.Restore, contentDescription = "Restore")
        }
    }
    if (damaged.trash.files > 0) {
        TvSettingsRow("Empty the trash now", onClick = { emptying = true }) {
            Icon(Icons.Default.Delete, contentDescription = null)
        }
    }

    TvSectionTitle("Metadata")
    TvNote("TMDB is used for libraries with a Movies or TV Shows type, MusicBrainz and AcoustID for Music libraries.")
    TvSettingsRow("TMDB API read access token", if (m.tmdbToken.isBlank()) "Not set" else "Set", onClick = {
        entry = TextEntry("TMDB API read access token", m.tmdbToken, TvEntryKind.Secret) { m.tmdbToken = it; m.save() }
    }) { Icon(Icons.Default.Key, contentDescription = null) }
    TvSettingsRow("OpenSubtitles API key", (if (m.openSubtitlesKey.isBlank()) "Not set" else "Set") + " · for searching subtitles online", onClick = {
        entry = TextEntry("OpenSubtitles API key", m.openSubtitlesKey, TvEntryKind.Secret) { m.openSubtitlesKey = it; m.save() }
    }) { Icon(Icons.Default.Key, contentDescription = null) }
    TvSettingsRow("AcoustID application key", (if (m.acoustIdKey.isBlank()) "Not set" else "Set") + " · music matching by sound", onClick = {
        entry = TextEntry("AcoustID application key", m.acoustIdKey, TvEntryKind.Secret,
            "Weird Streamer's, or one from acoustid.org/new-application.") { m.acoustIdKey = it; m.save() }
    }) { Icon(Icons.Default.Key, contentDescription = null) }
    TvSettingsRow("Your AcoustID user key", (if (m.acoustIdUserKey.isBlank()) "Not set" else "Set") + " · needed from 2027", onClick = {
        entry = TextEntry("Your AcoustID user key", m.acoustIdUserKey, TvEntryKind.Secret,
            "From acoustid.org/api-key, once signed in. Keep it to yourself.") { m.acoustIdUserKey = it; m.save() }
    }) { Icon(Icons.Default.Key, contentDescription = null) }
    TvSettingsRow("fanart.tv API key", (if (m.fanartKey.isBlank()) "Not set" else "Set") + " · artist photos", onClick = {
        entry = TextEntry("fanart.tv API key", m.fanartKey, TvEntryKind.Secret,
            "From fanart.tv/get-an-api-key, once signed in. Keep it to yourself.") { m.fanartKey = it; m.save() }
    }) { Icon(Icons.Default.Key, contentDescription = null) }
    TvSettingsRow("Language", m.language.ifBlank { "Not set (en-US)" }, onClick = {
        entry = TextEntry("Language", m.language, TvEntryKind.Plain, "For TMDB's titles and overviews, such as en-US.") { m.language = it; m.save() }
    }) { TvChevron() }

    TvSectionTitle("Library")
    TvSettingsRow("Scan media", "Looks for new and changed files in every library", onClick = { m.scan() }) {
        Icon(Icons.Default.Search, contentDescription = null)
    }

    damagedVideo?.let { v ->
        TvDamagedDialog(v, onDismiss = { damagedVideo = null },
            onPlay = { original ->
                damagedVideo = null
                damaged.play(v, original) {
                    onPlay(v.path, if (original) "${v.name} (original)" else "${v.name} (fixed copy)", if (original) 0.0 else v.duration)
                }
            },
            onReplace = { damagedVideo = null; damaged.replace(v) },
            onFix = { damagedVideo = null; damaged.fix(v) })
    }
    restoring?.let { t ->
        TvConfirmDialog("Restore ${t.name}?", restoreText(t), "Restore", onDismiss = { restoring = null }) { damaged.restore(t) }
    }
    if (emptying) {
        TvConfirmDialog("Empty the trash?", "Every replaced original in it is deleted now. They can't be brought back.", "Empty the trash",
            onDismiss = { emptying = false }) { damaged.emptyTrash() }
    }
    entry?.let { e -> TvTextEntryDialog(e.title, e.initial, e.kind, e.note, onDismiss = { entry = null }, onDone = e.onDone) }
    choice?.let { c -> TvChoiceDialog(c.title, c.options, c.selected, onPick = c.onPick, onDismiss = { choice = null }) }
    libs.editing?.let { e ->
        TvLibraryDialog(libs, e, m.groupNames, onDismiss = { libs.close() }, onEdit = { entry = it }, onChoose = { choice = it })
    }
    group?.let { g ->
        TvGroupDialog(m, g, onDismiss = { group = null }, onRename = {
            entry = TextEntry("Rename $g", g, TvEntryKind.Plain) { m.renameGroup(g, it) }
        })
    }
    val hw = m.hardware
    if (showHardware && hw != null) {
        TvHardwareDialog(server, hw, config, onChanged = { m.adopt(it) }, onDismiss = { showHardware = false })
    }
}

/** A damaged video: play it as it is or its fixed copy, or replace it with the fixed copy (asked first). */
@Composable
private fun TvDamagedDialog(v: com.vargon.weirdstreamer.api.models.DamagedVideo, onDismiss: () -> Unit,
                            onPlay: (original: Boolean) -> Unit, onReplace: () -> Unit, onFix: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    TvDialogFrame(v.name, onDismiss) {
        TvNote(damagedWhere(v) + "\n" + damagedSizes(v))
        TvValueRow("Play original", focus = first) { onPlay(true) }
        if (v.fixable) TvValueRow(if (v.state == "failed") "Try fixing again" else "Fix") { onFix() }
        if (v.fixed) {
            TvValueRow("Play fixed copy") { onPlay(false) }
            TvValueRow("Replace with fixed copy") { confirming = true }
        }
    }
    if (confirming) {
        TvConfirmDialog("Replace ${v.name}?",
            "The fixed copy is saved in the same folder as ${replacedName(v.name)} and keeps watch progress. The original goes to the trash, which is emptied after 30 days.",
            "Replace", onDismiss = { confirming = false }) { onReplace() }
    }
}

/** A library's settings, each saved as it changes: its folders (Left and Right move one, OK removes it), the rows'
 *  and the Guide's switches, its groups, its place in the list. */
@Composable
private fun TvLibraryDialog(libs: LibrariesModel, e: LibraryEdit, groupNames: List<String>, onDismiss: () -> Unit,
                            onEdit: (TextEntry) -> Unit, onChoose: (ChoiceEntry) -> Unit) {
    var removing by remember { mutableStateOf(false) }
    var removingFolder by remember { mutableStateOf<LibraryFolder?>(null) }
    val picker = rememberFolderPicker(libs.server)
    var browsing by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    TvNoticeToast(libs.dialogMessage)
    val now = libs.current(e) // as the server has it: its problems, its place
    val index = libs.list.indexOfFirst { it.id == e.id }
    TvDialogFrame(e.name.ifBlank { "Library" }, onDismiss, width = 860, scrolls = true) {
        TvValueRow("Name", e.name, focus = first) {
            onEdit(TextEntry("Library name", e.name, TvEntryKind.Plain) { e.name = it; libs.save(e) })
        }
        TvValueRow("Type", optionLabel(libraryTypes, e.type), onStep = { e.type = stepOption(libraryTypes, e.type, it); libs.saveSoon(e) }) {
            onChoose(ChoiceEntry("Library type", libraryTypes, e.type) { e.type = it; libs.save(e) })
        }
        Text("Folders", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp))
        if (e.folders.size > 1) TvNote("Each folder either shows as a folder at the library's top level or merges its contents into the top level " +
            "with the other merged folders. When two merged folders have a file at the same place, the first folder's is shown. " +
            "Left and Right move a folder, OK changes it.")
        e.folders.forEachIndexed { i, f ->
            val problem = now?.missing?.firstOrNull { it.folder == f.path }?.reason
            val shown = if (f.asFolder) "A folder, \u201c${f.shownName}\u201d" else "Merged into the top level"
            TvValueRow(f.path, problem?.let { "\u26A0 $it" } ?: shown, destructive = problem != null,
                onStep = { by -> e.moveFolder(i, by); libs.saveSoon(e) }) {
                val options = buildList {
                    addAll(folderShownOptions)
                    add("name" to "Name it in the library (now \u201c${f.shownName}\u201d)")
                    if (e.folders.size > 1) add("remove" to "Remove it")
                }
                onChoose(ChoiceEntry(f.path, options, if (f.asFolder) "folder" else "merge") { key ->
                    when (key) {
                        "folder", "merge" -> { e.setAsFolder(i, key == "folder"); libs.save(e) }
                        "name" -> onEdit(TextEntry("Folder name in the library", f.name, TvEntryKind.Plain,
                            "Leave empty to use the folder name, ${f.baseName}.") { e.setFolderName(i, it); e.setAsFolder(i, true); libs.save(e) })
                        "remove" -> removingFolder = f
                    }
                })
            }
        }
        TvValueRow("Add a folder") {
            onEdit(TextEntry("Add a folder", "", TvEntryKind.Address, "Another folder on the server whose videos this library shows.") {
                if (libs.addFolder(e, it)) libs.save(e)
            })
        }
        TvValueRow("Browse for a folder") {
            picker.open("", e.folders.lastOrNull()?.path)
            browsing = true
        }
        now?.let { l ->
            if (l.hidden > 0) TvNote(libraryProblems(l).last() + l.hiddenFiles.take(5).joinToString("") { "\n${it.path} (shown: ${it.by})" } +
                if (l.hidden > 5) "\n…" else "")
        }
        TvValueRow("Continue Watching", optionLabel(libraryRowModes, e.continueWatching),
            onStep = { e.continueWatching = stepOption(libraryRowModes, e.continueWatching, it); libs.saveSoon(e) }) {
            onChoose(ChoiceEntry("Continue Watching", libraryRowModes, e.continueWatching) { e.continueWatching = it; libs.save(e) })
        }
        TvValueRow("Recently Added", optionLabel(libraryRowModes, e.newAdditions),
            onStep = { e.newAdditions = stepOption(libraryRowModes, e.newAdditions, it); libs.saveSoon(e) }) {
            onChoose(ChoiceEntry("Recently Added", libraryRowModes, e.newAdditions) { e.newAdditions = it; libs.save(e) })
        }
        libraryGuideNote(e)?.let { TvNote(it) } ?: TvValueRow("Show in Guide", optionLabel(libraryRowModes, e.showInGuide),
            onStep = { e.showInGuide = stepOption(libraryRowModes, e.showInGuide, it); libs.saveSoon(e) }) {
            onChoose(ChoiceEntry("Show in Guide", libraryRowModes, e.showInGuide) { e.showInGuide = it; libs.save(e) })
        }
        TvValueRow("Use for Guide Filler", if (e.guideFiller) "On" else "Off", onStep = { e.guideFiller = !e.guideFiller; libs.saveSoon(e) }) {
            e.guideFiller = !e.guideFiller; libs.saveSoon(e)
        }
        TvNote("Use for Guide Filler: videos of 15 minutes or less from this library fill gaps between Guide programs.")
        TvValueRow("Show in screensaver", if (e.showInScreensaver) "On" else "Off", onStep = { e.showInScreensaver = !e.showInScreensaver; libs.saveSoon(e) }) {
            e.showInScreensaver = !e.showInScreensaver; libs.saveSoon(e)
        }
        TvNote("Show in screensaver: $SCREENSAVER_LIBRARY_NOTE")
        if (e.hasCast) {
            if (libs.facesReady || e.recognizeActors)
                TvValueRow("Recognize actors", if (e.recognizeActors) "On" else "Off", onStep = { e.recognizeActors = !e.recognizeActors; libs.saveSoon(e) }) {
                    e.recognizeActors = !e.recognizeActors; libs.saveSoon(e)
                }
            TvNote("Recognize actors: ${recognizeActorsNote(libs.facesReady)}")
        }
        Text("Groups that can see it", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp))
        if (groupNames.isEmpty()) TvNote("None defined: add one under Groups.")
        groupNames.forEach { g ->
            val on = g in e.groups
            TvValueRow(g, if (on) "On" else "Off", onStep = { e.toggleGroup(g, groupNames); libs.saveSoon(e) }) {
                e.toggleGroup(g, groupNames); libs.saveSoon(e)
            }
        }
        // config.yml's order, the home screen's: Left and Right move it, OK one down
        if (now != null && index >= 0) TvValueRow("Place in the list", "${index + 1} of ${libs.list.size}", onStep = { libs.move(now, it) }) {
            libs.move(now, if (index < libs.list.lastIndex) 1 else -1)
        }
        Spacer(Modifier.height(4.dp))
        TvValueRow("Remove this library", destructive = true) { removing = true }
    }
    if (browsing) TvFolderPicker(picker, onDismiss = { browsing = false }) { path ->
        browsing = false
        if (libs.addFolder(e, path)) libs.save(e)
    }
    removingFolder?.let { f ->
        TvConfirmDialog("Remove this folder?", "${f.path} leaves ${e.name.ifEmpty { "the library" }}. No files are deleted.", "Remove",
            onDismiss = { removingFolder = null }) { e.folders.remove(f); libs.save(e) }
    }
    if (removing) {
        TvConfirmDialog("Remove ${e.name.ifEmpty { "this library" }}?",
            "The library is removed from the server. Files on disk aren't changed.", "Remove",
            onDismiss = { removing = false }) { libs.current(e)?.let { libs.delete(it) { onDismiss() } } ?: onDismiss() }
    }
}

// ---------------------------------------------------------------------------------------------
// Guide tab: typed channels and the schedule (GuideSettingsModel; a library's Guide switches are in its dialog),
// each change saved at once.

@Composable
fun TvGuideTab(server: ServerRepository, first: FocusRequester, up: FocusRequester) {
    val m = rememberGuideSettings(server)
    TvNoticeToast(m.message)
    var entry by remember { mutableStateOf<TextEntry?>(null) }
    var choice by remember { mutableStateOf<ChoiceEntry?>(null) }
    // dialogs by index: a save brings the lists back from the server as new objects, in the same order
    var typedOpen by remember { mutableStateOf<Int?>(null) }
    var replanAsk by remember { mutableStateOf(false) }
    val data = m.data
    if (data == null) {
        TvPlaceholderRow(m.loadError ?: "Loading…", first, up)
        return
    }

    TvSectionTitle("Typed channels")
    TvNote("Channels of one type built from selected libraries, numbered from 100. Only groups that can open all of the " +
        "selected libraries see these channels. The selected libraries are left out of other channels. Late Night airs all " +
        "content from the selected libraries all day. Other types air TMDB titles of the matching genre.")
    m.typed.forEachIndexed { i, t ->
        val (seen, numbers) = typedSummary(m, t)
        val libs = t.libraries.mapNotNull { m.library(it)?.name }.joinToString(", ").ifEmpty { "No libraries" }
        TvSettingsRow("${m.typeName(t.type)} · up to ${t.max}", "$libs\n$seen $numbers",
            focus = if (i == 0) first else null, up = if (i == 0) up else null, onClick = { typedOpen = i }) { TvChevron() }
    }
    TvSettingsRow("Add typed channels", if (m.canAdd) null else "As many as there can be",
        focus = if (m.typed.isEmpty()) first else null, up = if (m.typed.isEmpty()) up else null,
        onClick = { if (m.addTyped() != null) typedOpen = m.typed.lastIndex }) { Icon(Icons.Default.Add, contentDescription = null) }

    TvNote("Show in Guide and Use for Guide Filler are set for each library, under Server › Libraries.")

    TvSectionTitle("Schedule")
    TvSettingsRow("Prime time", "Then the news hour", stepValue = optionLabel(primeTimes, m.primeTime),
        onStep = { m.primeTime = stepOption(primeTimes, m.primeTime, it); m.saveSoon() },
        onClick = { m.primeTime = stepOption(primeTimes, m.primeTime, 1); m.saveSoon() }) { }
    TvSettingsRow("Weather ZIP code", (m.weatherZip.ifBlank { "10001" }) + " · Weather channel forecast (US)", onClick = {
        entry = TextEntry("Weather ZIP code", m.weatherZip, TvEntryKind.Number) { v -> m.weatherZip = v.filter { it.isDigit() }.take(5); m.save() }
    }) { TvChevron() }
    TvNote(guideExtras(data.musicTracks, data.voiceOvers))

    TvSectionTitle("Plan again")
    TvNote("The Guide plans automatically every hour and never changes the next 6 hours. This replans every channel from " +
        "the next program, including the next 6 hours. Programs on now stay.")
    TvSettingsRow("Plan again from now", if (m.replanning) "Planning…" else null, onClick = { if (!m.replanning) replanAsk = true }) {
        Icon(Icons.Default.Refresh, contentDescription = null)
    }
    if (replanAsk) {
        TvConfirmDialog("Plan again from now?", REPLAN_QUESTION, "Plan again", onDismiss = { replanAsk = false }) { m.replan() }
    }

    typedOpen?.let { i ->
        val t = m.typed.getOrNull(i)
        if (t == null) typedOpen = null
        else TvTypedDialog(m, t, onDismiss = { typedOpen = null }, onChoose = { choice = it })
    }
    entry?.let { e -> TvTextEntryDialog(e.title, e.initial, e.kind, e.note, onDismiss = { entry = null }, onDone = e.onDone) }
    choice?.let { c -> TvChoiceDialog(c.title, c.options, c.selected, onPick = c.onPick, onDismiss = { choice = null }) }
}

/** A typed channel: its type, how many channels, its libraries (OK turns one on or off), and Remove. */
@Composable
private fun TvTypedDialog(m: GuideSettingsModel, t: TypedEdit, onDismiss: () -> Unit, onChoose: (ChoiceEntry) -> Unit) {
    val data = m.data ?: return
    var removing by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val counts = (1..data.maxChannels).map { "$it" to "Up to $it" }
    TvDialogFrame("${m.typeName(t.type)} channels", onDismiss) {
        TvValueRow("Type", m.typeName(t.type), focus = first, onStep = { t.type = stepOption(m.types, t.type, it); m.saveSoon() }) {
            onChoose(ChoiceEntry("Type", m.types, t.type) { t.type = it; m.save() })
        }
        TvValueRow("Channels", "Up to ${t.max}", onStep = { t.max = stepOption(counts, "${t.max}", it).toInt(); m.saveSoon() }) {
            onChoose(ChoiceEntry("Channels", counts, "${t.max}") { t.max = it.toInt(); m.save() })
        }
        Text("Libraries", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp))
        data.libraries.forEach { l ->
            val value = when {
                l.id in t.libraries -> "On"
                m.usedElsewhere(t, l.id) -> "Another typed channel has it"
                else -> "Off"
            }
            TvValueRow("${l.name} (${libraryKind(l.type)}; ${l.groups.joinToString(", ").ifEmpty { "no group" }})", value) {
                if (!m.usedElsewhere(t, l.id)) { m.toggleLibrary(t, l.id); m.saveSoon() }
            }
        }
        val (seen, numbers) = typedSummary(m, t)
        TvNote(seen)
        TvNote(numbers)
        Spacer(Modifier.height(4.dp))
        TvValueRow("Remove these typed channels", destructive = true) { removing = true }
    }
    if (removing) {
        TvConfirmDialog("Remove the ${m.typeName(t.type)} channels?", "The channels leave the Guide. The libraries return to regular Guide channels.",
            "Remove", onDismiss = { removing = false }) { m.removeTyped(t); m.save(); onDismiss() }
    }
}

/** A group's actions: make it the default, rename it, remove it (applied on the server at once). */
@Composable
private fun TvGroupDialog(m: ServerSettingsModel, g: String, onDismiss: () -> Unit, onRename: () -> Unit) {
    var removing by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val isDefault = g == m.groupNames.firstOrNull()
    TvDialogFrame(g, onDismiss, width = 560) {
        if (isDefault) TvNote("The default group: new users start in it.")
        if (!isDefault) TvValueRow("Make it the default group", focus = first) { m.makeDefaultGroup(g); onDismiss() }
        TvValueRow("Rename", focus = if (isDefault) first else null) { onDismiss(); onRename() }
        TvValueRow("Remove", destructive = true) { removing = true }
    }
    if (removing) {
        TvConfirmDialog("Remove $g?", "Only a group no user is in can be removed.", "Remove",
            onDismiss = { removing = false }) { m.deleteGroup(g); onDismiss() }
    }
}

// ---------------------------------------------------------------------------------------------
// Users tab

@Composable
fun TvUsersTab(server: ServerRepository, first: FocusRequester, up: FocusRequester) {
    val m = rememberUsers(server)
    TvNoticeToast(m.message)
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) } // a username

    TvSettingsRow("Create a user", focus = first, up = up, onClick = { creating = true }) {
        Icon(Icons.Default.PersonAdd, contentDescription = null)
    }
    TvSectionTitle("Users")
    val list = m.users
    if (list == null) TvNote("Loading…")
    list?.forEach { u ->
        val tags = listOfNotNull("Administrator".takeIf { u.isAdmin }, "You".takeIf { u.username == m.me })
        TvSettingsRow(u.username + if (tags.isEmpty()) "" else " · ${tags.joinToString(" · ")}",
            "Group: ${groupShown(u.group ?: "", m.groups)}", onClick = { editing = u.username }) { TvChevron() }
    }

    if (creating) TvCreateUserDialog(m, onDismiss = { creating = false })
    editing?.let { name ->
        val user = m.users?.firstOrNull { it.username == name }
        if (user == null) editing = null
        else TvUserDialog(m, user, onDismiss = { editing = null })
    }
}

@Composable
private fun TvCreateUserDialog(m: UsersModel, onDismiss: () -> Unit) {
    val nameField = remember { FocusRequester() }
    var choosingGroup by remember { mutableStateOf(false) }
    var newGroup by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { nameField.requestFocus() } }
    TvDialogFrame("Create a user", onDismiss) {
        TextField(m.newName, { m.newName = it }, label = { FieldText("Username") }, singleLine = true, colors = tvTextFieldColors(),
            keyboardOptions = usernameKeyboard(ImeAction.Next), modifier = Modifier.fillMaxWidth().tvFieldLeavesOnUpDown().focusRequester(nameField))
        TextField(m.newPassword, { m.newPassword = it }, label = { FieldText("Password") }, singleLine = true, colors = tvTextFieldColors(),
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = secretKeyboard(ImeAction.Done),
            modifier = Modifier.fillMaxWidth().tvFieldLeavesOnUpDown())
        val groupOptions = m.groups.map { it to it }
        TvValueRow("Group", groupShown(m.newGroup, m.groups),
            onStep = { if (groupOptions.isNotEmpty()) m.newGroup = stepOption(groupOptions, m.newGroup, it) }) { choosingGroup = true }
        TvValueRow("Administrator", if (m.newAdmin) "Yes" else "No", onStep = { m.newAdmin = !m.newAdmin }) { m.newAdmin = !m.newAdmin }
        TvDialogButtons("Create user", onDismiss = onDismiss) { m.create(onCreated = onDismiss) }
    }
    if (choosingGroup) {
        TvChoiceDialog("Group", m.groups.map { it to it } + ("\u0000new" to "New group…"), m.newGroup,
            onPick = { if (it == "\u0000new") newGroup = true else m.newGroup = it }, onDismiss = { choosingGroup = false })
    }
    if (newGroup) {
        TvTextEntryDialog("New group", "", onDismiss = { newGroup = false }) { m.createGroup(it) }
    }
}

@Composable
private fun TvUserDialog(m: UsersModel, user: com.vargon.weirdstreamer.api.models.ServerUser, onDismiss: () -> Unit) {
    val isMe = user.username == m.me
    var choosingGroup by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val groupOptions = m.groups.map { it to it }
    TvDialogFrame(user.username, onDismiss, width = 600) {
        TvValueRow("Group", groupShown(user.group ?: "", m.groups), focus = first,
            onStep = { if (groupOptions.isNotEmpty()) m.setGroup(user, stepOption(groupOptions, user.group ?: "", it)) }) { choosingGroup = true }
        if (isMe) {
            TvNote("You're an administrator: another administrator can change that, or delete your account.")
        } else {
            TvValueRow("Administrator", if (user.isAdmin) "Yes" else "No", onStep = { m.setAdmin(user, !user.isAdmin) }) {
                m.setAdmin(user, !user.isAdmin)
            }
            TvValueRow("Delete ${user.username}", destructive = true) { deleting = true }
        }
    }
    if (choosingGroup) {
        TvChoiceDialog("Group", groupOptions, user.group ?: "", onPick = { if (it != user.group) m.setGroup(user, it) },
            onDismiss = { choosingGroup = false })
    }
    if (deleting) {
        TvConfirmDialog("Delete ${user.username}?", "They won't be able to sign in any more.", "Delete",
            onDismiss = { deleting = false }) { m.delete(user); onDismiss() }
    }
}

// ---------------------------------------------------------------------------------------------
// Streams tab

@Composable
fun TvStreamsTab(server: ServerRepository, first: FocusRequester, up: FocusRequester) {
    val m = rememberStreams(server)
    val list = m.streams
    when {
        list == null -> TvPlaceholderRow(m.error ?: "Loading…", first, up)
        list.isEmpty() -> TvPlaceholderRow("Nothing is playing.", first, up)
        else -> list.forEachIndexed { i, s ->
            TvInfoCard(focus = if (i == 0) first else null, up = if (i == 0) up else null) { TvStreamText(s) }
        }
    }
}

@Composable
private fun TvStreamText(s: AdminStream) {
    Text(s.title ?: s.name, style = MaterialTheme.typography.titleMedium)
    Text(streamState(s), color = streamStateColor(s.state), style = MaterialTheme.typography.labelLarge)
    Text("${s.user} · ${s.client} · ${s.clientIp}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (s.duration > 0) {
        androidx.compose.material3.LinearProgressIndicator(
            progress = { ((s.position ?: s.servedTo) / s.duration).toFloat().coerceIn(0f, 1f) },
            color = WeirdStreamerTheme.spec.progressColor.takeOrElse { MaterialTheme.colorScheme.primary },
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    }
    Text(streamPosition(s), style = MaterialTheme.typography.bodyMedium)
    streamDetails(s).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

// ---------------------------------------------------------------------------------------------
// Jobs tab

@Composable
fun TvJobsTab(server: ServerRepository, first: FocusRequester, up: FocusRequester) {
    val m = rememberJobs(server)
    var trickplay by remember { mutableStateOf(false) }
    var waitLimits by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val d = m.data
    if (d == null) {
        TvPlaceholderRow(m.error ?: "Loading…", first, up)
        return
    }
    TvNote(JOBS_ABOUT)
    d.load?.let { TvNote(loadText(it)) }
    m.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    val tp = d.trickplay
    var firstUsed = false
    val load = d.load?.takeIf { it.defaultLimits != null }
    if (load != null) {
        firstUsed = true
        TvSettingsRow("When background jobs wait", waitLimitFields(load).joinToString(" · ") { "${it.value.ifEmpty { "${it.default}" }} ${it.unit}" },
            focus = first, up = up, onClick = { waitLimits = true }) { TvChevron() }
    }
    if (tp != null) {
        val isFirst = !firstUsed
        firstUsed = true
        val auto = { on: Boolean -> if (on) " (auto)" else "" }
        TvSettingsRow("Trickplay", "${tp.runners} video${if (tp.runners == 1) "" else "s"} at once${auto(tp.autoRunners)}; frames at once per video: " +
            tp.tiers.orEmpty().joinToString(" · ") { "${it.name} ${it.frames}${auto(it.auto)}" },
            focus = if (isFirst) first else null, up = if (isFirst) up else null,
            onClick = { trickplay = true }) { TvChevron() }
        // Saved at once; a GPU can only be chosen when there's one trickplay can decode on.
        tp.gpu?.takeIf { it.isNotEmpty() }?.let { gpu ->
            TvSettingsRow("Decode trickplay on the GPU", if (tp.useGpu) gpuLabel(gpu) else "Off",
                onClick = { scope.launch { m.saveTrickplayGpu(!tp.useGpu)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } } }) {
                Switch(checked = tp.useGpu, onCheckedChange = null, colors = tvSwitchColors())
            }
        }
    }
    d.jobs.forEachIndexed { i, j ->
        val isFirst = !firstUsed && i == 0
        TvJobCard(j, m.now, m::control, focus = if (isFirst) first else null, up = if (isFirst) up else null)
    }
    TvInfoCard(focus = if (!firstUsed && d.jobs.isEmpty()) first else null) { TvStorageText(d.storage.orEmpty()) }
    if (trickplay && tp != null) TvTrickplayDialog(tp, m::saveTrickplay, onDismiss = { trickplay = false })
    if (waitLimits && load != null) TvWaitLimitsDialog(load, m::saveWaitLimits, onDismiss = { waitLimits = false })
}

/** When jobs wait for a disk or share: config.yml's limits, an empty field the default. */
@Composable
private fun TvWaitLimitsDialog(l: JobLoad, save: suspend (com.vargon.weirdstreamer.api.models.WaitLimits) -> String?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val fields = remember { waitLimitFields(l) }
    val values = remember { mutableStateListOf(*fields.map { it.value }.toTypedArray()) }
    var error by remember { mutableStateOf<String?>(null) }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
    val context = LocalContext.current
    TvDialogFrame("When background jobs wait", onDismiss) {
        val number = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next)
        fields.forEachIndexed { i, f ->
            TextField(values[i], { values[i] = it.filter(Char::isDigit) }, label = { FieldText("${f.label} (${f.unit})") },
                placeholder = { FieldText("Default: ${f.default}") }, singleLine = true,
                colors = tvTextFieldColors(), keyboardOptions = number,
                modifier = Modifier.fillMaxWidth().tvFieldLeavesOnUpDown().then(if (i == 0) Modifier.focusRequester(field) else Modifier))
        }
        TvNote(WAIT_LIMITS_ABOUT)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        TvDialogButtons("Save", onDismiss = onDismiss) {
            scope.launch {
                val err = save(waitLimitsFrom(values))
                if (err == null) {
                    Toast.makeText(context, "Saved. Applies now.", Toast.LENGTH_SHORT).show()
                    onDismiss()
                } else error = err
            }
        }
    }
}

@Composable
private fun TvJobCard(j: BackgroundJob, now: Long, control: (String, String) -> Unit, focus: FocusRequester?, up: FocusRequester?) {
    val started = epochMillis(j.started)
    Column(Modifier.fillMaxWidth().padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(j.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(j.state.replaceFirstChar { it.uppercase() }, color = jobStateColor(j.state), style = MaterialTheme.typography.labelLarge)
        }
        Text(j.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (started != null) {
            if (j.total > 0) {
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { (j.done.toFloat() / j.total).coerceIn(0f, 1f) },
                    color = WeirdStreamerTheme.spec.progressColor.takeOrElse { MaterialTheme.colorScheme.primary },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
            Text(jobProgress(j, started, now), style = MaterialTheme.typography.bodySmall)
            j.detail?.takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            j.runners?.forEachIndexed { i, file ->
                if (file.isNotEmpty()) Text("Runner ${i + 1}: $file", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (j.state == "waiting" && !j.note.isNullOrEmpty()) Text("Waiting: ${j.note}", style = MaterialTheme.typography.bodySmall)
        Text(jobLastRun(j, now), style = MaterialTheme.typography.bodySmall)
        Text(jobNextRun(j, now), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 6.dp)) {
            val canRun = j.canRun && started == null
            // A job that can't run now keeps its button, so the row's focus doesn't jump: it says why.
            Button(shape = tvButtonShape(), colors = tvButtonColors(),
                onClick = { if (canRun) control(j.id, "run") },
                modifier = Modifier.then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
                    .focusProperties { up?.let { this.up = it } }) {
                Text(if (started != null) "Running" else "Run now")
            }
            TvSecondaryButton(onClick = { control(j.id, if (j.paused) "resume" else "pause") }) { Text(if (j.paused) "Resume" else "Pause") }
        }
    }
}

@Composable
private fun TvStorageText(storage: List<StorageUse>) {
    Text("Storage", style = MaterialTheme.typography.titleMedium)
    if (storage.isEmpty()) { Text("Counting…", style = MaterialTheme.typography.bodySmall); return }
    @Composable
    fun line(name: String, bytes: Long, total: Boolean) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = if (total) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(formatBytes(bytes).ifEmpty { "0 B" }, style = MaterialTheme.typography.bodyMedium)
            Text(String.format(Locale.US, "%,d bytes", bytes), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(200.dp).padding(start = 16.dp))
        }
    }
    storage.forEach { line(it.name, it.bytes, false) }
    line("Total", storage.sumOf { it.bytes }, true)
}

@Composable
private fun TvTrickplayDialog(tp: TrickplaySettings, save: suspend (Int, Map<String, Int>) -> String?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var runners by remember { mutableStateOf(trickplayField(tp.autoRunners, tp.runners)) }
    val frames = remember { mutableStateListOf(*trickplayFrameFields(tp).toTypedArray()) }
    var error by remember { mutableStateOf<String?>(null) }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
    val r = runners.toIntOrNull() ?: 0 // empty: automatic (0)
    val context = LocalContext.current
    TvDialogFrame("Trickplay", onDismiss) {
        val number = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next)
        TextField(runners, { runners = it.filter(Char::isDigit) }, label = { FieldText("Videos at once") },
            placeholder = { FieldText(trickplayAutoRunners(tp)) }, singleLine = true,
            colors = tvTextFieldColors(), keyboardOptions = number,
            modifier = Modifier.fillMaxWidth().tvFieldLeavesOnUpDown().focusRequester(field))
        tp.tiers.orEmpty().forEachIndexed { i, t ->
            TextField(frames.getOrElse(i) { "" }, { v -> if (i < frames.size) frames[i] = v.filter(Char::isDigit) },
                label = { FieldText("Frames at once per video, ${t.name}") },
                placeholder = { FieldText(trickplayAutoFrames(runners, tp, i)) }, singleLine = true,
                colors = tvTextFieldColors(), keyboardOptions = number, modifier = Modifier.fillMaxWidth().tvFieldLeavesOnUpDown())
        }
        TrickplayMemoryTable(trickplayTable(runners, frames, tp), MaterialTheme.typography.bodyMedium)
        TvNote(trickplayLimits(tp))
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        TvDialogButtons("Save", onDismiss = onDismiss) {
            scope.launch {
                val err = save(r, trickplayFramesRequest(frames, tp))
                if (err == null) {
                    Toast.makeText(context, "Saved. Applies from the next batch.", Toast.LENGTH_SHORT).show()
                    onDismiss()
                } else error = err
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Account tab: changing the password

@Composable
fun TvChangePasswordRow(server: ServerRepository) {
    var open by remember { mutableStateOf(false) }
    TvSettingsRow("Change password", onClick = { open = true }) { Icon(Icons.Default.Password, contentDescription = null) }
    if (open) TvChangePasswordDialog(server, onDismiss = { open = false })
}

@Composable
private fun TvChangePasswordDialog(server: ServerRepository, onDismiss: () -> Unit) {
    val pw = rememberPasswordChange(server)
    val context = LocalContext.current
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
    TvDialogFrame("Change password", onDismiss) {
        @Composable
        fun secret(value: String, label: String, set: (String) -> Unit, modifier: Modifier = Modifier) =
            TextField(value, set, label = { FieldText(label) }, singleLine = true, colors = tvTextFieldColors(),
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = secretKeyboard(ImeAction.Next),
                modifier = Modifier.fillMaxWidth().tvFieldLeavesOnUpDown().then(modifier))
        secret(pw.current, "Current password", { pw.current = it }, Modifier.focusRequester(field))
        secret(pw.password, "New password", { pw.password = it })
        secret(pw.confirm, "Confirm password", { pw.confirm = it })
        pw.message?.takeIf { it.second }?.let { Text(it.first, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        TvDialogButtons("Change password", onDismiss = onDismiss) { pw.change(onChanged = {
            Toast.makeText(context, "Password changed.", Toast.LENGTH_SHORT).show()
            onDismiss()
        }) }
    }
}


/** The server's folders, to pick a library's: Up, then the folder's folders (OK opens one); Use this folder adds it. */
@Composable
private fun TvFolderPicker(picker: FolderPickerModel, onDismiss: () -> Unit, onChoose: (String) -> Unit) {
    val l = picker.listing
    val first = remember { FocusRequester() }
    // the first row again once each folder is shown
    LaunchedEffect(l?.path) { runCatching { first.requestFocus() } }
    TvDialogFrame("Choose a folder", onDismiss, width = 820) {
        TvNote(l?.path?.ifEmpty { "Server drives" } ?: "Loading…", Modifier)
        picker.note()?.let { TvNote(it) }
        picker.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        // a long list scrolls within the dialog, so its buttons stay on screen
        Column(Modifier.heightIn(max = 250.dp).verticalScroll(rememberScrollState())) {
            var focusUsed = false
            if (l != null && !l.top) {
                TvValueRow("..  (up)", focus = first) { picker.show(l.parent) }
                focusUsed = true
            }
            l?.folders.orEmpty().forEachIndexed { i, f ->
                TvValueRow(f.name, focus = if (!focusUsed && i == 0) first else null) { picker.show(f.path) }
            }
            if (l != null && l.folders.isEmpty()) TvNote("No folders in here.")
        }
        TvDialogButtons("Use this folder", onDismiss = onDismiss, enabled = !l?.path.isNullOrEmpty()) {
            l?.path?.takeIf { it.isNotEmpty() }?.let(onChoose)
        }
    }
}
