package com.vargon.weirdstreamer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vargon.weirdstreamer.MediaViewModel
import com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme

// The screensaver's settings on this device (Screensaver.kt): its minutes, and the libraries it shows.

/** The libraries it shows, or why there are none. */
internal fun screensaverSummary(saver: ScreensaverModel, connected: Boolean): String = when {
    !connected -> "Open a server to choose its libraries"
    saver.minutes == 0 -> "Turn the screensaver on to choose its libraries"
    saver.libraries.isEmpty() -> "None yet. An admin turns on Show in screensaver in each library\u2019s settings (Server)."
    else -> saver.libraries.filter { it.id !in saver.skipped }.joinToString(", ") { it.name }.ifEmpty { "None" }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhoneScreensaverSettings(viewModel: MediaViewModel) {
    val saver = viewModel.screensaver
    ListItem(
        headlineContent = { Text("Screensaver") },
        supportingContent = {
            Column {
                Text("Shows library pictures after this long without a touch, when nothing is playing. It keeps the screen on, which uses the battery.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SCREENSAVER_MINUTES.filter { it != 3 && it != 45 }.forEach { m ->
                        FilterChip(selected = saver.minutes == m, onClick = { saver.updateMinutes(m) }, label = { Text(if (m == 0) "Off" else "$m min") })
                    }
                }
                if (saver.minutes > 0) {
                    if (saver.libraries.isEmpty()) Text("Libraries: " + screensaverSummary(saver, viewModel.connectedServer != null))
                    else {
                        Text("Libraries", modifier = Modifier.padding(top = 4.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            saver.libraries.forEach { l ->
                                FilterChip(selected = l.id !in saver.skipped, onClick = { saver.toggleLibrary(l.id) }, label = { Text(l.name) })
                            }
                        }
                    }
                }
            }
        }
    )
}

@Composable
fun TvScreensaverLibraries(saver: ScreensaverModel, onDismiss: () -> Unit) {
    val spec = WeirdStreamerTheme.spec
    val scheme = androidx.tv.material3.MaterialTheme.colorScheme
    val first = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LaunchedEffect(Unit) { first.tryFocus() }
        Column(Modifier.width(620.dp).heightIn(max = 480.dp).background(spec.panelColor.takeOrElse { scheme.surface }, RoundedCornerShape(16.dp)).padding(24.dp)) {
            androidx.tv.material3.Text("Screensaver libraries", style = androidx.tv.material3.MaterialTheme.typography.headlineSmall,
                color = spec.headingColor.takeOrElse { scheme.onSurface }, modifier = Modifier.padding(bottom = 12.dp))
            Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                saver.libraries.forEachIndexed { i, l ->
                    TvSettingsRow(l.name, focus = first.takeIf { i == 0 }, onClick = { saver.toggleLibrary(l.id) }) {
                        androidx.compose.material3.Switch(checked = l.id !in saver.skipped, onCheckedChange = null, colors = tvSwitchColors())
                    }
                }
            }
        }
    }
}
