package com.vargon.weirdstreamer.ui.components

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.*

@Composable
fun PlayerControls(
    show: Boolean,
    isPlaying: Boolean,
    playbackPosition: Long,
    duration: Long,
    isSeekingSlider: Boolean,
    isTrickplayVisible: Boolean,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = show,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.6f))
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            PlayerControlsProgress(
                playbackPosition = playbackPosition,
                duration = duration,
                isSeekingSlider = isSeekingSlider
            )

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    Icons.Default.FastRewind,
                    contentDescription = null,
                    tint = if (!isSeekingSlider && !isTrickplayVisible) Color.White else Color.Gray,
                    modifier = Modifier.size(48.dp)
                )
                Spacer(modifier = Modifier.width(32.dp))
                Icon(
                    if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = if (!isSeekingSlider && !isTrickplayVisible) Color.White else Color.Gray,
                    modifier = Modifier.size(64.dp)
                )
                Spacer(modifier = Modifier.width(32.dp))
                Icon(
                    Icons.Default.FastForward,
                    contentDescription = null,
                    tint = if (!isSeekingSlider && !isTrickplayVisible) Color.White else Color.Gray,
                    modifier = Modifier.size(48.dp)
                )
            }
        }
    }
}

@Composable
fun PlayerControlsProgress(
    playbackPosition: Long,
    duration: Long,
    isSeekingSlider: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = formatTime(playbackPosition),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White
        )

        Spacer(modifier = Modifier.width(16.dp))

        Box(
            modifier = Modifier
                .weight(1f)
                .height(24.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(Color.Gray.copy(alpha = 0.5f))
            )

            val progress =
                if (duration > 0) playbackPosition.toFloat() / duration else 0f

            Box(
                modifier = Modifier
                    .fillMaxWidth(progress)
                    .height(4.dp)
                    .background(Color.Red)
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.CenterStart)
            ) {
                Box(
                    modifier = Modifier
                        .align(BiasAlignment(2 * progress - 1, 0f))
                        .size(if (isSeekingSlider) 16.dp else 12.dp)
                        .clip(CircleShape)
                        .background(if (isSeekingSlider) Color.White else Color.Red)
                )
            }
        }

        Spacer(modifier = Modifier.width(16.dp))

        Text(
            text = if (duration > 0) formatTime(duration) else "0:00:00",
            style = MaterialTheme.typography.bodySmall,
            color = Color.White
        )
    }
}

// The toolbar's buttons, in order: Left and Right move through this list (ids aren't in order).
fun toolbarButtons(isSmbSource: Boolean, isDisc: Boolean, hasAudioChoice: Boolean, hasScenes: Boolean = false): List<Int> = buildList {
    if (hasScenes) add(SCENE_BUTTON)
    add(6) // Subtitles
    if (hasAudioChoice && !isDisc) add(9) // Audio
    if (!isSmbSource) add(0) // Transcode
    addAll(listOf(5, 1, 7, 2, 3, 4)) // Aspect ratio, Zoom, Rotate, Speed, Fill+, Fill-
    if (isDisc) add(8) // Disc: chapters, angles, tracks, titles
}

/** In this scene: who's on screen (SceneCast.kt), for a video whose actors were recognized. */
const val SCENE_BUTTON = 11

// The button beside id in the toolbar (step -1 left, +1 right), staying at the ends.
fun toolbarStep(buttons: List<Int>, id: Int, step: Int): Int {
    val at = buttons.indexOf(id).takeIf { it >= 0 } ?: return buttons.first()
    // Wraps: left of the first button is the last, right of the last is the first.
    return buttons[Math.floorMod(at + step, buttons.size)]
}

@Composable
fun PlayerZoomToolbar(
    visible: Boolean,
    isZoomMode: Boolean,
    toolbarFocusedButton: Int, // Still needed for now, but will migrate to focus
    currentTranscodeModeName: String,
    currentAspectRatioName: String,
    isSmbSource: Boolean,
    isDisc: Boolean = false,
    hasAudioChoice: Boolean = false, // a file with more than one audio track (a disc's are in its dialog)
    hasScenes: Boolean = false,
    onButtonFocused: (Int) -> Unit,
    onButtonClicked: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = !isZoomMode && visible,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.6f))
                .padding(16.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val buttons = toolbarButtons(isSmbSource, isDisc, hasAudioChoice, hasScenes)

            buttons.forEach { id ->
                val isFocused = toolbarFocusedButton == id
                ToolbarButton(
                    id = id,
                    isFocused = isFocused,
                    currentTranscodeModeName = currentTranscodeModeName,
                    currentAspectRatioName = currentAspectRatioName,
                    onFocused = { onButtonFocused(id) },
                    onClick = { onButtonClicked(id) },
                    width = if (buttons.size > 9) 84.dp else 92.dp // ten fit too
                )
                if (id != buttons.last()) Spacer(modifier = Modifier.width(8.dp))
            }
        }
    }
}

@Composable
fun ToolbarButton(
    id: Int,
    isFocused: Boolean,
    currentTranscodeModeName: String,
    currentAspectRatioName: String,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    width: androidx.compose.ui.unit.Dp = 92.dp, // nine buttons (with Disc) fit across a TV screen
) {
    Column(
        modifier = Modifier
            .width(width)
            .clip(AppButtonShape)
            .background(
                if (isFocused) Color.White.copy(alpha = 0.2f) else Color.Gray.copy(alpha = 0.3f)
            )
            .onFocusChanged { if (it.isFocused) onFocused() }
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        val icon = when (id) {
            0 -> Icons.Default.VideoSettings
            1 -> Icons.Default.Api
            2 -> Icons.Default.Speed
            3 -> Icons.Default.ZoomIn
            4 -> Icons.Default.ZoomOut
            5 -> Icons.Default.AspectRatio
            6 -> Icons.Default.Subtitles
            7 -> Icons.AutoMirrored.Filled.RotateRight
            8 -> Icons.Default.Album
            9 -> Icons.Default.Audiotrack
            SCENE_BUTTON -> Icons.Default.People
            10 -> Icons.Default.OpenInNew // the Guide's Jump to Original
            else -> Icons.Default.QuestionMark
        }

        val text = when (id) {
            0 -> currentTranscodeModeName
            1 -> "Zoom"
            2 -> "Speed"
            3 -> "Fill+"
            4 -> "Fill-"
            5 -> currentAspectRatioName
            6 -> "Subtitles"
            7 -> "Rotate"
            8 -> "Disc"
            9 -> "Audio"
            SCENE_BUTTON -> "In this scene"
            10 -> "Jump to Original"
            else -> ""
        }

        val tint = if (id == 0 && currentTranscodeModeName !in listOf("Original", "Automatic")) Color.Green
                   else (if (isFocused) Color.White else Color.White.copy(alpha = 0.7f))

        Icon(
            icon,
            contentDescription = text,
            tint = tint,
            modifier = Modifier.size(if (isFocused) 48.dp else 40.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
