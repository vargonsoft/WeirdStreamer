package com.vargon.weirdstreamer.ui.components

import com.vargon.weirdstreamer.accountLabel
import com.vargon.weirdstreamer.repository.SourceProvider
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.runtime.*
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import com.vargon.weirdstreamer.update.AppUpdater
import com.vargon.weirdstreamer.update.UpdateState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.*
import com.vargon.weirdstreamer.ui.theme.AppTheme
import com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme
import com.vargon.weirdstreamer.MediaViewModel
import kotlinx.coroutines.delay

/** The TV Settings' tabs. Account needs a server open; Server, Guide, Users, Streams and Jobs, an admin's account on it. */
private enum class TvSettingsTab(val title: String, val admin: Boolean = false) {
    General("General"), Account("Account"), Sources("Sources"), Themes("Themes"),
    Server("Server", admin = true), Guide("Guide", admin = true), Users("Users", admin = true), Streams("Streams", admin = true), Jobs("Jobs", admin = true)
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: MediaViewModel, onBack: () -> Unit, onThemeChanged: (() -> Unit)? = null) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val backFocus = remember { FocusRequester() }
    // Tabs beside the title: this TV's own settings, the account's, the saved sources, the
    // server's (admins) and the themes.
    var tabName by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(TvSettingsTab.General.name) }
    val tabFocus = remember { TvSettingsTab.entries.associateWith { FocusRequester() } }
    val currentThemeFocus = remember { FocusRequester() }
    val hiddenFilesFocus = remember { FocusRequester() }
    val rewindFocus = remember { FocusRequester() }
    val themeMusicFocus = remember { FocusRequester() }
    val matchDisplayFocus = remember { FocusRequester() }
    val bandwidthFocus = remember { FocusRequester() }
    val switchDelayFocus = remember { FocusRequester() }
    val hdrDelayFocus = remember { FocusRequester() }
    val guideWatchedFocus = remember { FocusRequester() }
    val clearCacheFocus = remember { FocusRequester() }
    val updateFocus = remember { FocusRequester() }
    val subtitleStyleFocus = remember { FocusRequester() }
    val firstSourceFocus = remember { FocusRequester() }
    var showSubtitleStyle by remember { mutableStateOf(false) }
    val screensaverFocus = remember { FocusRequester() }
    val screensaverLibrariesFocus = remember { FocusRequester() }
    var showScreensaverLibraries by remember { mutableStateOf(false) }
    if (showScreensaverLibraries) TvScreensaverLibraries(viewModel.screensaver) { showScreensaverLibraries = false }
    if (showSubtitleStyle) TvSubtitleStyleDialog(onDismiss = { showSubtitleStyle = false })
    // The account's languages (on the server), with a server open.
    val languagesFocus = remember { FocusRequester() }
    val languageServer = viewModel.connectedServer
    var account by remember(languageServer?.address) { mutableStateOf<com.vargon.weirdstreamer.api.models.AccountSettings?>(null) }
    var showLanguages by remember { mutableStateOf(false) }
    LaunchedEffect(languageServer?.address) {
        account = languageServer?.let { s -> runCatching { s.api.getAccount().body() }.getOrNull() }
    }
    // The server's administration (admins): its own tabs, each with the focus the tabs' Down lands on.
    val adminServer = languageServer?.takeIf { it.signedInAs().second }
    val adminFocus = remember { FocusRequester() }
    val a = account
    if (showLanguages && languageServer != null && a != null) {
        TvLanguagesDialog(languageServer, a, onChanged = { account = it }, onDismiss = { showLanguages = false })
    }
    // Remove asks first, naming the accounts that go with the server.
    var removeChoice by remember { mutableStateOf<Triple<SourceProvider, String, List<String>>?>(null) }
    removeChoice?.let { (provider, address, users) ->
        TvRemoveServerDialog(address, users, onDismiss = { removeChoice = null }) {
            removeChoice = null
            val isCurrent = address == viewModel.currentSource?.serverAddress
            viewModel.removeServer(provider, address)
            if (isCurrent) onBack()
        }
    }

    // Observe auth state changes
    val authStateRefresh = viewModel.authStateRefreshTrigger

    LaunchedEffect(Unit) {
        delay(100)
        backFocus.requestFocus()
    }

    var currentTheme by remember { mutableStateOf(viewModel.credentialManager.getAppTheme()) }
    val tabs = TvSettingsTab.entries.filter {
        when (it) {
            TvSettingsTab.Account -> languageServer != null
            else -> !it.admin || adminServer != null
        }
    }
    val tab = TvSettingsTab.valueOf(tabName).takeIf { it in tabs } ?: TvSettingsTab.General
    val hasSources = viewModel.sourceProviders.any { it.getServers().isNotEmpty() }
    val firstBelowTabs = when (tab) {
        TvSettingsTab.General -> hiddenFilesFocus
        TvSettingsTab.Account -> languagesFocus
        TvSettingsTab.Sources -> if (hasSources) firstSourceFocus else FocusRequester.Default
        TvSettingsTab.Server, TvSettingsTab.Guide, TvSettingsTab.Users, TvSettingsTab.Streams, TvSettingsTab.Jobs -> adminFocus
        TvSettingsTab.Themes -> currentThemeFocus
    }
    val tabUp = tabFocus.getValue(tab)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = TvMarginX, vertical = TvMarginY)
            .onPreviewKeyEvent { 
                if (it.key == Key.Backspace && it.type == KeyEventType.KeyUp) {
                    onBack()
                    true
                } else {
                    false
                }
            }
    ) {
        // In a box, like the web UI's settings page, in themes that draw them
        Panel(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp)) {
        // The list's own padding, not the panel's: it clips at its edges, and focused buttons grow.
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 24.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(shape = tvButtonShape(), colors = tvButtonColors(),
                        onClick = onBack,
                        modifier = Modifier
                            .focusRequester(backFocus)
                            .focusProperties { down = tabUp }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                    Spacer(modifier = Modifier.width(16.dp))
                    Text("Settings", style = MaterialTheme.typography.headlineMedium, color = WeirdStreamerTheme.spec.headingColor)
                }
                Spacer(modifier = Modifier.height(20.dp))
                // The tabs on a line of their own, under the title: an admin's eight don't fit beside it.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    tabs.forEachIndexed { i, t ->
                        if (i > 0) Spacer(modifier = Modifier.width(12.dp))
                        Button(shape = tvButtonShape(),
                            onClick = { tabName = t.name },
                            colors = if (tab == t) tvButtonColors()
                                else tvButtonColors(containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface),
                            modifier = Modifier.focusRequester(tabFocus.getValue(t)).focusProperties { up = backFocus; down = firstBelowTabs }
                        ) {
                            Text(t.title)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(32.dp))
            }

            when (tab) {
            TvSettingsTab.Themes -> item {
                TvThemePicker(AppTheme.fromKey(currentTheme), onPick = {
                    viewModel.credentialManager.setAppTheme(it.name)
                    currentTheme = it.name
                    onThemeChanged?.invoke()
                }, up = tabUp, currentFocus = currentThemeFocus)
            }

            // This TV's own settings
            TvSettingsTab.General -> {
                item {
                    TvSettingsRow("Show hidden files", focus = hiddenFilesFocus, up = tabUp, down = rewindFocus,
                        onClick = { viewModel.updateShowHiddenFiles(!viewModel.showHiddenFiles) }) {
                        Switch(checked = viewModel.showHiddenFiles, onCheckedChange = null, colors = tvSwitchColors())
                    }
                    TvSettingsRow("Rewind 5 seconds when resuming", focus = rewindFocus, up = hiddenFilesFocus, down = bandwidthFocus,
                        onClick = { viewModel.updateRewindOnResume(!viewModel.rewindOnResume) }) {
                        Switch(checked = viewModel.rewindOnResume, onCheckedChange = null, colors = tvSwitchColors())
                    }
                    // Left and Right step, OK goes round
                    val bandwidth = AdjustBandwidth.entries
                    TvSettingsRow("Automatically adjust for low bandwidth",
                        "Videos that keep stopping to load switch to a smaller size",
                        focus = bandwidthFocus, up = rewindFocus, down = screensaverFocus,
                        stepValue = viewModel.adjustBandwidth.label,
                        onStep = { by -> viewModel.updateAdjustBandwidth(bandwidth[(viewModel.adjustBandwidth.ordinal + by).coerceIn(0, bandwidth.lastIndex)]) },
                        onClick = { viewModel.updateAdjustBandwidth(bandwidth[(viewModel.adjustBandwidth.ordinal + 1) % bandwidth.size]) }) {}
                    val saver = viewModel.screensaver
                    fun stepSaver(i: Int) = saver.updateMinutes(SCREENSAVER_MINUTES[i.coerceIn(0, SCREENSAVER_MINUTES.lastIndex)])
                    val saverAt = SCREENSAVER_MINUTES.indexOf(saver.minutes).coerceAtLeast(0)
                    TvSettingsRow("Screensaver", "Shows library pictures after this long without a press, when nothing is playing",
                        focus = screensaverFocus, up = bandwidthFocus, down = screensaverLibrariesFocus,
                        stepValue = screensaverLabel(saver.minutes), onStep = { by -> stepSaver(saverAt + by) },
                        onClick = { stepSaver((saverAt + 1) % SCREENSAVER_MINUTES.size) }) {}
                    TvSettingsRow("Screensaver libraries", screensaverSummary(saver, viewModel.connectedServer != null),
                        focus = screensaverLibrariesFocus, up = screensaverFocus, down = matchDisplayFocus,
                        onClick = { if (saver.libraries.isNotEmpty()) showScreensaverLibraries = true }) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                    }
                    TvSettingsRow("Match the display to the video",
                        "Switches to the video frame rate and resets the display after HDR. The device Match content frame rate setting still applies.",
                        focus = matchDisplayFocus, up = screensaverLibrariesFocus, down = switchDelayFocus,
                        onClick = { viewModel.updateMatchDisplay(!viewModel.matchDisplay) }) {
                        Switch(checked = viewModel.matchDisplay, onCheckedChange = null, colors = tvSwitchColors())
                    }
                    // Start delays, off by default: OK turns one on (3 s, or the seconds it had) or off; Left and
                    // Right step its seconds, Left past the first turning it off and Right from off turning it on
                    fun delayLabel(on: Boolean, s: Int) = if (on) "$s s" else "Off"
                    fun stepDelay(on: Boolean, s: Int, by: Int, update: (Boolean, Int) -> Unit) {
                        if (!on) { if (by > 0) update(true, s); return }
                        val i = START_DELAYS.indexOf(s).takeIf { it >= 0 } ?: START_DELAYS.indexOf(3)
                        if (i + by < 0) update(false, s) else update(true, START_DELAYS[(i + by).coerceAtMost(START_DELAYS.lastIndex)])
                    }
                    TvSettingsRow("Start delay when the display switches",
                        "Videos stay paused while the TV switches refresh rate",
                        focus = switchDelayFocus, up = matchDisplayFocus, down = hdrDelayFocus,
                        stepValue = delayLabel(viewModel.switchStartDelayOn, viewModel.switchStartDelaySeconds),
                        onStep = { by -> stepDelay(viewModel.switchStartDelayOn, viewModel.switchStartDelaySeconds, by, viewModel::updateSwitchStartDelay) },
                        onClick = { viewModel.updateSwitchStartDelay(!viewModel.switchStartDelayOn) }) {}
                    TvSettingsRow("Start delay for HDR and Dolby Vision",
                        "An HDR video waits, paused, while the TV goes into HDR",
                        focus = hdrDelayFocus, up = switchDelayFocus, down = themeMusicFocus,
                        stepValue = delayLabel(viewModel.hdrStartDelayOn, viewModel.hdrStartDelaySeconds),
                        onStep = { by -> stepDelay(viewModel.hdrStartDelayOn, viewModel.hdrStartDelaySeconds, by, viewModel::updateHdrStartDelay) },
                        onClick = { viewModel.updateHdrStartDelay(!viewModel.hdrStartDelayOn) }) {}
                    // Off, Low, Medium or High: Left and Right step, OK goes round
                    val themeChoices = listOf("Off") + THEME_VOLUMES.map { it.second }
                    val themeChoice = if (!viewModel.themeMusic) 0
                        else 1 + THEME_VOLUMES.indexOfFirst { it.first == viewModel.themeVolume }.coerceAtLeast(0)
                    fun pickTheme(i: Int) {
                        if (i == 0) { viewModel.updateThemeMusic(false); return }
                        viewModel.updateThemeVolume(THEME_VOLUMES[i - 1].first)
                        viewModel.updateThemeMusic(true)
                    }
                    TvSettingsRow("Theme music on title pages", focus = themeMusicFocus, up = hdrDelayFocus, down = guideWatchedFocus,
                        stepValue = themeChoices[themeChoice],
                        onStep = { by -> pickTheme((themeChoice + by).coerceIn(0, themeChoices.lastIndex)) },
                        onClick = { pickTheme((themeChoice + 1) % themeChoices.size) }) {}
                    TvSettingsRow("Mark Guide shows watched", "When a show plays to the end on the channel you're watching",
                        focus = guideWatchedFocus, up = themeMusicFocus, down = subtitleStyleFocus,
                        onClick = { viewModel.updateGuideMarksWatched(!viewModel.guideMarksWatched) }) {
                        Switch(checked = viewModel.guideMarksWatched, onCheckedChange = null, colors = tvSwitchColors())
                    }
                    // Subtitle style: Android's caption settings, or our own
                    TvSettingsRow("Subtitle style", subtitleStyleSummary(SubtitleStyleStore.get(context)), subtitleStyleFocus,
                        up = guideWatchedFocus, down = clearCacheFocus, onClick = { showSubtitleStyle = true }) {
                        Icon(Icons.Default.ClosedCaption, contentDescription = null)
                    }
                    TvSettingsRow("Clear thumbnail cache", focus = clearCacheFocus, up = subtitleStyleFocus, down = updateFocus,
                        onClick = { viewModel.clearThumbnailCache(context) }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null)
                    }
                    // App update, from the APK a server publishes to its signed-in accounts, or GitHub's
                    val (title, detail) = updateLabels(AppUpdater.state)
                    TvSettingsRow(title, detail, updateFocus, up = clearCacheFocus,
                        titleColor = if (AppUpdater.state is UpdateState.Available) WeirdStreamerTheme.spec.headingColor else Color.Unspecified,
                        onClick = { onUpdateRow(viewModel, context) }) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = null)
                    }
                }
                // Required by TMDB's terms for apps that show its data.
                item {
                    Text(
                        "Movie and TV information and images from TMDB (themoviedb.org). " +
                            "This product uses the TMDB API but is not endorsed or certified by TMDB.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
            }

            // The account in use on the open server: its languages, and signing another TV in
            TvSettingsTab.Account -> item {
                TvSettingsRow("Languages", accountLanguagesSummary(account), languagesFocus, up = tabUp,
                    onClick = { if (account != null) showLanguages = true }) {
                    Icon(Icons.Default.Language, contentDescription = null)
                }
                languageServer?.let { s -> s.signedInAs().first?.let { TvPinSettingsRow(s.address, it) } }
                languageServer?.let { TvChangePasswordRow(it) }
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(24.dp))
                // The account in use signs another TV in, with the code that TV shows.
                languageServer?.let { TvSignInTvSection(it) }
            }

            // The open server's administration (admins), as the phone's and the web's Settings
            TvSettingsTab.Server -> item { adminServer?.let { TvServerTab(it, adminFocus, tabUp, onPlay = viewModel::playServerFile) } }
            TvSettingsTab.Guide -> item { adminServer?.let { TvGuideTab(it, adminFocus, tabUp) } }
            TvSettingsTab.Users -> item { adminServer?.let { TvUsersTab(it, adminFocus, tabUp) } }
            TvSettingsTab.Streams -> item { adminServer?.let { TvStreamsTab(it, adminFocus, tabUp) } }
            TvSettingsTab.Jobs -> item { adminServer?.let { TvJobsTab(it, adminFocus, tabUp) } }

            // The saved servers and shares
            TvSettingsTab.Sources -> {
                var first = true
                viewModel.sourceProviders.forEach { provider ->
                    item {
                        Text(provider.displayName, style = MaterialTheme.typography.headlineSmall, color = WeirdStreamerTheme.spec.headingColor)
                        Spacer(modifier = Modifier.height(16.dp))
                    }

                    val servers = provider.getServers()
                    if (servers.isEmpty()) {
                        item {
                            Text("No ${provider.displayName}s saved.", style = MaterialTheme.typography.bodyMedium, color = Color.Gray)
                        }
                    } else {
                        val focusFirst = first
                        first = false
                        items(servers) { address ->
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(serverIcon(provider), contentDescription = null, modifier = Modifier.size(24.dp))
                                    Spacer(modifier = Modifier.width(16.dp))
                                    // A server's accounts are chosen on the source list; here they're only listed.
                                    val users = authStateRefresh.let {
                                        viewModel.accountsOf(provider, address).map { accountLabel(it.username) }
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(address, style = MaterialTheme.typography.titleMedium)
                                        Text(serverUsersText(users),
                                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Button(shape = tvButtonShape(),
                                        onClick = { removeChoice = Triple(provider, address, users) },
                                        colors = ButtonDefaults.colors(
                                            containerColor = Color.Red.copy(alpha = 0.2f),
                                            contentColor = Color.Red
                                        ),
                                        modifier = if (focusFirst && address == servers.first())
                                            Modifier.focusRequester(firstSourceFocus).focusProperties { up = tabUp } else Modifier
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = null)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Remove")
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Spacer(modifier = Modifier.height(24.dp))
                        HorizontalDivider()
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }
            }
        }
        }
    }
}

/**
 * A Settings row: a title (and a line under it) with something at the end (a switch, an icon),
 * the whole row one button, bordered when focused. [up] and [down] chain the focus down a tab.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun TvSettingsRow(
    title: String,
    detail: String? = null,
    focus: FocusRequester? = null,
    up: FocusRequester? = null,
    down: FocusRequester? = null,
    titleColor: Color = Color.Unspecified,
    stepValue: String? = null,
    onStep: ((Int) -> Unit)? = null,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit
) {
    // A row with [stepValue] is a picker (as the Languages dialog's): the value at the end, between
    // ‹ › when focused, and Left and Right call [onStep] with -1 or 1
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = Color.Transparent,
            pressedContainerColor = Color.Transparent
        ),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = Border(
                border = BorderStroke(2.dp, tvFocusBorderColor()),
                inset = 0.dp,
                shape = MaterialTheme.shapes.small
            )
        ),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .focusProperties {
                up?.let { this.up = it }
                down?.let { this.down = it }
            }
            .onFocusChanged { focused = it.isFocused }
            .then(if (onStep == null) Modifier else Modifier.onPreviewKeyEvent { e ->
                val by = when (e.key) { Key.DirectionRight -> 1; Key.DirectionLeft -> -1; else -> 0 }
                if (by != 0 && e.type == KeyEventType.KeyDown) onStep(by)
                by != 0
            })
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = titleColor)
                if (detail != null) {
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (stepValue != null) {
                Text(if (focused) "‹  $stepValue  ›" else stepValue, style = MaterialTheme.typography.titleMedium)
            }
            trailing()
        }
    }
    Spacer(modifier = Modifier.height(16.dp))
}

/** The TV's start delays' seconds, when on. */
private val START_DELAYS = (1..10).toList()
