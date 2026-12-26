package app.telecloud.cloud

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Diamond
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.abs

/**
 * Hoisted player state shared by the video and audio players. Defaults match
 * the design file. The coordinator owns one instance per player (or one
 * shared instance), persists what it wants to persist, and applies changes
 * to the real player in onStateChange.
 */
data class PlayerSettingsState(
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val speedForEveryFile: Boolean = false,
    val quality: String = "Auto",
    val subtitleTrack: String = "Auto",
    val subtitleTextSizePercent: Int = 100,
    val subtitleBackgroundBox: Boolean = false,
    val audioTrack: String = "Auto",
    val sleepTimerLabel: String = "Off",
    val aspectRatio: String = "Fit",
    val abPointAMs: Long? = null,
    val abPointBMs: Long? = null,
    val resumeWhereLeftOff: Boolean = true,
    val autoPlayNext: Boolean = true,
    val swipeGestures: Boolean = true,
    val pictureInPictureOnHome: Boolean = true,
    val keepAudioInBackground: Boolean = false,
    val rotateToMatchVideo: Boolean = true,
    val doubleTapSeekSeconds: Int = 10
)

/** Param-driven file info rows. Blank rows are hidden. */
data class PlayerFileInfo(
    val name: String = "Sample video.mp4",
    val sizeText: String = "42.0 MB",
    val durationText: String = "0:42",
    val location: String = "/storage/emulated/0/DCIM/Camera/Sample video.mp4",
    val videoText: String = "H.264 · 1920×1080 · 30 fps · 8.0 Mbps",
    val audioText: String = "AAC · 44100 Hz · 2 ch · 192 kbps"
)

/**
 * Real track choices for the quality, subtitle and audio sheets, filled
 * in by the player from the open file. Empty option lists keep the
 * design sample rows, which is only for previews; the video and music
 * players always pass the file's real tracks plus an honest note when
 * the file has a single stream and there is nothing to switch to.
 * Subtitle options start with Off and Auto, then any embedded track
 * names and the loaded subtitle file name.
 */
data class PlayerTrackOptions(
    val qualityOptions: List<String> = emptyList(),
    val qualityNote: String = "",
    val audioTrackOptions: List<String> = emptyList(),
    val audioTrackNote: String = "",
    val subtitleTrackOptions: List<String> = listOf("Off", "Auto"),
    val subtitleNote: String = "No subtitle tracks in this file."
)

val TcPlayerSpeedOptions: List<Float> =
    listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f)

val TcPlayerAspectOptions: List<String> =
    listOf("Fit", "Fill / crop", "Stretch", "16:9", "4:3", "21:9", "1:1")

internal fun tcFormatSpeed(value: Float): String {
    val rounded = String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
    return "${rounded}x"
}

internal fun tcFormatPlayerTime(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val hours = totalSec / 3600
    val minutes = (totalSec % 3600) / 60
    val seconds = totalSec % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

private enum class PlayerSubSheet {
    More, Speed, Quality, Subtitles, AudioTrack, Equalizer, Sleep, Aspect, FileInfo, Settings
}

/**
 * Video More menu: the 14 design rows in order, with each sub-sheet swapped
 * into the same bottom sheet. [isUploaded] switches Upload to cloud and
 * Download. [currentPositionMs] is used for A-B repeat points, which live in
 * [state]. Action rows close the sheet and then call their callback.
 */
@Composable
fun VideoPlayerMoreSheet(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    onDismiss: () -> Unit,
    isUploaded: Boolean = false,
    currentPositionMs: Long = 0L,
    fileInfo: PlayerFileInfo = PlayerFileInfo(),
    equalizerState: EqualizerState = EqualizerState(),
    onEqualizerStateChange: (EqualizerState) -> Unit = {},
    audioSessionId: Int = 0,
    equalizerController: EqualizerController? = null,
    onUploadOrDownload: () -> Unit = {},
    onShare: () -> Unit = {},
    onOpenWithAnotherApp: () -> Unit = {},
    onRotateScreen: () -> Unit = {},
    onLoadSubtitleFile: () -> Unit = {},
    trackOptions: PlayerTrackOptions = PlayerTrackOptions(),
    darkTheme: Boolean = LocalTcDarkTheme.current
) {
    PlayerMoreSheet(
        isVideo = true,
        state = state,
        onStateChange = onStateChange,
        onDismiss = onDismiss,
        isUploaded = isUploaded,
        currentPositionMs = currentPositionMs,
        fileInfo = fileInfo,
        equalizerState = equalizerState,
        onEqualizerStateChange = onEqualizerStateChange,
        audioSessionId = audioSessionId,
        equalizerController = equalizerController,
        onUploadOrDownload = onUploadOrDownload,
        onShare = onShare,
        onOpenWithAnotherApp = onOpenWithAnotherApp,
        onRotateScreen = onRotateScreen,
        onLoadSubtitleFile = onLoadSubtitleFile,
        trackOptions = trackOptions,
        darkTheme = darkTheme
    )
}

/**
 * Audio More menu: only the 7 design rows, reusing the same sub-sheets as
 * the video player. The sleep sheet ends with End of current song.
 */
@Composable
fun AudioPlayerMoreSheet(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    onDismiss: () -> Unit,
    currentPositionMs: Long = 0L,
    fileInfo: PlayerFileInfo = PlayerFileInfo(
        name = "Sample song.mp3",
        sizeText = "4.2 MB",
        durationText = "3:42",
        location = "/storage/emulated/0/Music/Sample song.mp3",
        videoText = "",
        audioText = "AAC · 44100 Hz · 2 ch · 192 kbps"
    ),
    equalizerState: EqualizerState = EqualizerState(),
    onEqualizerStateChange: (EqualizerState) -> Unit = {},
    audioSessionId: Int = 0,
    equalizerController: EqualizerController? = null,
    trackOptions: PlayerTrackOptions = PlayerTrackOptions(),
    darkTheme: Boolean = LocalTcDarkTheme.current
) {
    PlayerMoreSheet(
        isVideo = false,
        state = state,
        onStateChange = onStateChange,
        onDismiss = onDismiss,
        isUploaded = false,
        currentPositionMs = currentPositionMs,
        fileInfo = fileInfo,
        equalizerState = equalizerState,
        onEqualizerStateChange = onEqualizerStateChange,
        audioSessionId = audioSessionId,
        equalizerController = equalizerController,
        onUploadOrDownload = {},
        onShare = {},
        onOpenWithAnotherApp = {},
        onRotateScreen = {},
        onLoadSubtitleFile = {},
        trackOptions = trackOptions,
        darkTheme = darkTheme
    )
}

@Composable
private fun PlayerMoreSheet(
    isVideo: Boolean,
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    onDismiss: () -> Unit,
    isUploaded: Boolean,
    currentPositionMs: Long,
    fileInfo: PlayerFileInfo,
    equalizerState: EqualizerState,
    onEqualizerStateChange: (EqualizerState) -> Unit,
    audioSessionId: Int,
    equalizerController: EqualizerController?,
    onUploadOrDownload: () -> Unit,
    onShare: () -> Unit,
    onOpenWithAnotherApp: () -> Unit,
    onRotateScreen: () -> Unit,
    onLoadSubtitleFile: () -> Unit,
    trackOptions: PlayerTrackOptions,
    darkTheme: Boolean
) {
    var subSheet by remember { mutableStateOf(PlayerSubSheet.More) }

    PlayerSheetScaffold(darkTheme = darkTheme, onDismiss = onDismiss) { colors ->
        // UI file openSheet replaces the sheet with a fresh sheet-in
        // .44s var(--ease) from translateY(105%) (HTML:454-455,577).
        AnimatedContent(
            targetState = subSheet,
            transitionSpec = {
                slideInVertically(tween(440, easing = TcEase)) { it } togetherWith
                    fadeOut(tween(0))
            },
            label = "playerSubSheet"
        ) { sheet ->
        Column {
        when (sheet) {
            PlayerSubSheet.More -> {
                PlayerSheetTitle("More", colors)
                PlayerSheetMenuRow(
                    Icons.Default.Speed, "Playback speed", tcFormatSpeed(state.speed), true, colors
                ) { subSheet = PlayerSubSheet.Speed }
                if (isVideo) {
                    PlayerSheetMenuRow(
                        Icons.Default.Diamond, "Quality", "", true, colors
                    ) { subSheet = PlayerSubSheet.Quality }
                    PlayerSheetMenuRow(
                        Icons.Default.ClosedCaption, "Subtitles", "", true, colors
                    ) { subSheet = PlayerSubSheet.Subtitles }
                }
                PlayerSheetMenuRow(
                    Icons.Default.MusicNote, "Audio track", "", true, colors
                ) { subSheet = PlayerSubSheet.AudioTrack }
                PlayerSheetMenuRow(
                    Icons.Default.GraphicEq, "Equalizer & boost", "", true, colors
                ) { subSheet = PlayerSubSheet.Equalizer }
                PlayerSheetMenuRow(
                    Icons.Default.Bedtime, "Sleep timer", "", true, colors
                ) { subSheet = PlayerSubSheet.Sleep }
                PlayerSheetMenuRow(
                    Icons.Default.Repeat, abRepeatLabel(state), "", false, colors
                ) {
                    val updated = nextAbRepeatState(state, currentPositionMs)
                    if (updated != null) {
                        onStateChange(updated)
                        // Setting point B completes the loop, so close like the design.
                        if (state.abPointAMs != null && state.abPointBMs == null &&
                            updated.abPointBMs != null
                        ) {
                            onDismiss()
                        }
                    }
                }
                if (isVideo) {
                    PlayerSheetMenuRow(
                        Icons.Default.AspectRatio, "Aspect ratio", state.aspectRatio, true, colors
                    ) { subSheet = PlayerSubSheet.Aspect }
                    PlayerSheetMenuRow(
                        Icons.Default.ScreenRotation, "Rotate screen", "", false, colors
                    ) { onDismiss(); onRotateScreen() }
                }
                PlayerSheetMenuRow(
                    Icons.Default.Info, "File info", "", true, colors
                ) { subSheet = PlayerSubSheet.FileInfo }
                if (isVideo) {
                    PlayerSheetMenuRow(
                        if (isUploaded) Icons.Default.CloudDownload else Icons.Default.CloudUpload,
                        if (isUploaded) "Download" else "Upload to cloud",
                        "", false, colors
                    ) { onDismiss(); onUploadOrDownload() }
                    PlayerSheetMenuRow(
                        Icons.Default.Share, "Share", "", false, colors
                    ) { onDismiss(); onShare() }
                    PlayerSheetMenuRow(
                        Icons.Default.OpenInNew, "Open with another app", "", false, colors
                    ) { onDismiss(); onOpenWithAnotherApp() }
                }
                PlayerSheetMenuRow(
                    Icons.Default.Settings, "Player settings", "", true, colors
                ) { subSheet = PlayerSubSheet.Settings }
            }
            PlayerSubSheet.Speed -> PlaybackSpeedContent(state, onStateChange, colors)
            PlayerSubSheet.Quality -> QualityContent(state, onStateChange, colors, trackOptions = trackOptions)
            PlayerSubSheet.Subtitles -> SubtitlesContent(
                state, onStateChange, colors, onLoadSubtitleFile, trackOptions
            )
            PlayerSubSheet.AudioTrack -> AudioTrackContent(
                state, onStateChange, colors, trackOptions
            )
            PlayerSubSheet.Equalizer -> EqualizerSheetContent(
                state = equalizerState,
                onStateChange = onEqualizerStateChange,
                colors = colors,
                audioSessionId = audioSessionId,
                effectController = equalizerController
            )
            PlayerSubSheet.Sleep -> SleepTimerContent(
                state = state,
                onStateChange = onStateChange,
                colors = colors,
                endLabel = if (isVideo) "End of current video" else "End of current song"
            )
            PlayerSubSheet.Aspect -> AspectRatioContent(state, onStateChange, colors)
            PlayerSubSheet.FileInfo -> FileInfoContent(fileInfo, colors)
            PlayerSubSheet.Settings -> PlayerSettingsContent(state, onStateChange, colors)
        }
        }
        }
    }
}

internal fun abRepeatLabel(state: PlayerSettingsState): String {
    val a = state.abPointAMs
    val b = state.abPointBMs
    return when {
        a == null -> "A-B repeat: set A"
        b == null -> "A-B repeat: set B"
        else -> "A-B repeat: ${tcFormatPlayerTime(a)} - ${tcFormatPlayerTime(b)}"
    }
}

/** Next A-B state for a tap at [positionMs], or null when B would not be after A. */
internal fun nextAbRepeatState(state: PlayerSettingsState, positionMs: Long): PlayerSettingsState? {
    val a = state.abPointAMs
    val b = state.abPointBMs
    return when {
        a == null -> state.copy(abPointAMs = positionMs.coerceAtLeast(0L), abPointBMs = null)
        b == null -> if (positionMs > a) state.copy(abPointBMs = positionMs) else null
        else -> state.copy(abPointAMs = null, abPointBMs = null)
    }
}

// ---- Individual sheets, for direct entry points such as the gauge icon ----

@Composable
fun PlaybackSpeedSheet(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    onDismiss: () -> Unit,
    darkTheme: Boolean = LocalTcDarkTheme.current
) {
    PlayerSheetScaffold(darkTheme, onDismiss) { colors ->
        PlaybackSpeedContent(state, onStateChange, colors)
    }
}

@Composable
fun QualitySheet(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    onDismiss: () -> Unit,
    sampleQualityLabel: String = "1080p · 30 fps · 8.0 Mbps",
    trackOptions: PlayerTrackOptions = PlayerTrackOptions(),
    darkTheme: Boolean = LocalTcDarkTheme.current
) {
    PlayerSheetScaffold(darkTheme, onDismiss) { colors ->
        QualityContent(state, onStateChange, colors, sampleQualityLabel, trackOptions)
    }
}

@Composable
fun SubtitlesSheet(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    onDismiss: () -> Unit,
    onLoadSubtitleFile: () -> Unit = {},
    trackOptions: PlayerTrackOptions = PlayerTrackOptions(),
    darkTheme: Boolean = LocalTcDarkTheme.current
) {
    PlayerSheetScaffold(darkTheme, onDismiss) { colors ->
        SubtitlesContent(state, onStateChange, colors, onLoadSubtitleFile, trackOptions)
    }
}

@Composable
fun AudioTrackSheet(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    onDismiss: () -> Unit,
    trackOptions: PlayerTrackOptions = PlayerTrackOptions(),
    darkTheme: Boolean = LocalTcDarkTheme.current
) {
    PlayerSheetScaffold(darkTheme, onDismiss) { colors ->
        AudioTrackContent(state, onStateChange, colors, trackOptions)
    }
}

@Composable
fun SleepTimerSheet(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    onDismiss: () -> Unit,
    isVideo: Boolean = true,
    darkTheme: Boolean = LocalTcDarkTheme.current
) {
    PlayerSheetScaffold(darkTheme, onDismiss) { colors ->
        SleepTimerContent(
            state, onStateChange, colors,
            endLabel = if (isVideo) "End of current video" else "End of current song"
        )
    }
}

@Composable
fun AspectRatioSheet(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    onDismiss: () -> Unit,
    darkTheme: Boolean = LocalTcDarkTheme.current
) {
    PlayerSheetScaffold(darkTheme, onDismiss) { colors ->
        AspectRatioContent(state, onStateChange, colors)
    }
}

@Composable
fun PlayerFileInfoSheet(
    fileInfo: PlayerFileInfo,
    onDismiss: () -> Unit,
    darkTheme: Boolean = LocalTcDarkTheme.current
) {
    PlayerSheetScaffold(darkTheme, onDismiss) { colors ->
        FileInfoContent(fileInfo, colors)
    }
}

@Composable
fun PlayerSettingsSheet(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    onDismiss: () -> Unit,
    darkTheme: Boolean = LocalTcDarkTheme.current
) {
    PlayerSheetScaffold(darkTheme, onDismiss) { colors ->
        PlayerSettingsContent(state, onStateChange, colors)
    }
}

// ---- Sheet contents ----

@Composable
private fun PlaybackSpeedContent(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    colors: PlayerSheetColors
) {
    PlayerSheetTitle("Playback speed", colors)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        TcPlayerSpeedOptions.take(8).forEach { option ->
            PlayerSheetChip(
                label = tcFormatSpeed(option),
                selected = abs(state.speed - option) < 0.001f,
                colors = colors,
                modifier = Modifier.weight(1f),
                horizontalPadding = 2.dp,
                fontSize = 12.5.sp,
                onClick = { onStateChange(state.copy(speed = option)) }
            )
        }
    }
    Spacer(Modifier.height(9.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        TcPlayerSpeedOptions.drop(8).forEach { option ->
            PlayerSheetChip(
                label = tcFormatSpeed(option),
                selected = abs(state.speed - option) < 0.001f,
                colors = colors,
                onClick = { onStateChange(state.copy(speed = option)) }
            )
        }
    }
    Spacer(Modifier.height(14.dp))
    PlayerSheetSlider(
        label = "Fine speed",
        valueText = tcFormatSpeed(state.speed),
        value = state.speed,
        valueRange = 0.25f..4f,
        steps = 0,
        colors = colors,
        onValueChange = { onStateChange(state.copy(speed = it.coerceIn(0.25f, 4f))) }
    )
    PlayerSheetSlider(
        label = "Pitch",
        valueText = String.format(Locale.US, "%.2fx", state.pitch),
        value = state.pitch,
        valueRange = 0.5f..2f,
        steps = 0,
        colors = colors,
        onValueChange = { onStateChange(state.copy(pitch = it.coerceIn(0.5f, 2f))) }
    )
    PlayerSheetToggleRow(
        label = "Use this speed for every file",
        subtitle = "",
        checked = state.speedForEveryFile,
        colors = colors,
        onCheckedChange = { onStateChange(state.copy(speedForEveryFile = it)) }
    )
    Text(
        "Reset to normal",
        color = colors.text,
        fontSize = 15.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .padding(top = 10.dp)
            .clickable {
                onStateChange(state.copy(speed = 1f, pitch = 1f, speedForEveryFile = false))
            }
            .padding(vertical = 10.dp)
    )
}

@Composable
private fun QualityContent(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    colors: PlayerSheetColors,
    sampleQualityLabel: String = "1080p · 30 fps · 8.0 Mbps",
    trackOptions: PlayerTrackOptions = PlayerTrackOptions()
) {
    PlayerSheetTitle("Quality", colors)
    val options = trackOptions.qualityOptions.ifEmpty {
        listOf("Auto", sampleQualityLabel)
    }
    options.forEach { option ->
        PlayerSheetChoiceRow(option, state.quality == option, colors) {
            onStateChange(state.copy(quality = option))
        }
    }
    if (trackOptions.qualityNote.isNotBlank()) {
        Text(
            trackOptions.qualityNote,
            color = colors.subText,
            fontSize = 14.5.sp,
            lineHeight = 21.sp,
            modifier = Modifier.padding(vertical = 6.dp)
        )
    }
}

@Composable
private fun SubtitlesContent(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    colors: PlayerSheetColors,
    onLoadSubtitleFile: () -> Unit,
    trackOptions: PlayerTrackOptions = PlayerTrackOptions()
) {
    PlayerSheetTitle("Subtitles", colors)
    trackOptions.subtitleTrackOptions.forEach { option ->
        PlayerSheetChoiceRow(option, state.subtitleTrack == option, colors) {
            onStateChange(state.copy(subtitleTrack = option))
        }
    }
    if (trackOptions.subtitleNote.isNotBlank()) {
        Text(
            trackOptions.subtitleNote,
            color = colors.subText,
            fontSize = 14.5.sp,
            lineHeight = 21.sp,
            modifier = Modifier.padding(vertical = 6.dp)
        )
    }
    Row(
        Modifier.fillMaxWidth()
            .clickable { onLoadSubtitleFile() }
            .padding(vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.ClosedCaption, null, tint = colors.text, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Text(
            "Load subtitle file (.srt, .vtt, .ass)...",
            color = colors.text,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Medium
        )
    }
    PlayerSheetSectionLabel("Style", colors)
    PlayerSheetSlider(
        label = "Text size",
        valueText = "${state.subtitleTextSizePercent}%",
        value = state.subtitleTextSizePercent.toFloat(),
        valueRange = 50f..250f,
        steps = 39,
        colors = colors,
        onValueChange = {
            val snapped = (kotlin.math.round(it / 5f) * 5).toInt().coerceIn(50, 250)
            onStateChange(state.copy(subtitleTextSizePercent = snapped))
        }
    )
    PlayerSheetToggleRow(
        label = "Background box",
        subtitle = "",
        checked = state.subtitleBackgroundBox,
        colors = colors,
        onCheckedChange = { onStateChange(state.copy(subtitleBackgroundBox = it)) }
    )
}

@Composable
private fun AudioTrackContent(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    colors: PlayerSheetColors,
    trackOptions: PlayerTrackOptions = PlayerTrackOptions()
) {
    PlayerSheetTitle("Audio track", colors)
    val options = trackOptions.audioTrackOptions.ifEmpty {
        listOf("Off", "Auto", "Stereo · AAC")
    }
    options.forEach { option ->
        PlayerSheetChoiceRow(option, state.audioTrack == option, colors) {
            onStateChange(state.copy(audioTrack = option))
        }
    }
    if (trackOptions.audioTrackNote.isNotBlank()) {
        Text(
            trackOptions.audioTrackNote,
            color = colors.subText,
            fontSize = 14.5.sp,
            lineHeight = 21.sp,
            modifier = Modifier.padding(vertical = 6.dp)
        )
    }
}

@Composable
private fun SleepTimerContent(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    colors: PlayerSheetColors,
    endLabel: String
) {
    PlayerSheetTitle("Sleep timer", colors)
    listOf(
        "5 minutes", "10 minutes", "15 minutes", "30 minutes", "45 minutes",
        "1 h", "1 h 30 min", "2 h", endLabel
    ).forEach { option ->
        PlayerSheetChoiceRow(option, state.sleepTimerLabel == option, colors) {
            onStateChange(state.copy(sleepTimerLabel = option))
        }
    }
}

/** Minutes for a sleep timer label, or 0 for Off and end-of-file choices. */
fun sleepTimerMinutes(label: String): Int = when (label) {
    "5 minutes" -> 5
    "10 minutes" -> 10
    "15 minutes" -> 15
    "30 minutes" -> 30
    "45 minutes" -> 45
    "1 h" -> 60
    "1 h 30 min" -> 90
    "2 h" -> 120
    else -> 0
}

@Composable
private fun AspectRatioContent(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    colors: PlayerSheetColors
) {
    PlayerSheetTitle("Aspect ratio", colors)
    TcPlayerAspectOptions.forEach { option ->
        PlayerSheetChoiceRow(option, state.aspectRatio == option, colors) {
            onStateChange(state.copy(aspectRatio = option))
        }
    }
}

@Composable
private fun FileInfoContent(fileInfo: PlayerFileInfo, colors: PlayerSheetColors) {
    PlayerSheetTitle("File info", colors)
    val rows = listOf(
        "Name" to fileInfo.name,
        "Size" to fileInfo.sizeText,
        "Duration" to fileInfo.durationText,
        "Location" to fileInfo.location,
        "Video" to fileInfo.videoText,
        "Audio" to fileInfo.audioText
    ).filter { it.second.isNotBlank() }
    rows.forEach { (label, value) ->
        Row(
            Modifier.fillMaxWidth().padding(vertical = 11.dp),
            verticalAlignment = Alignment.Top
        ) {
            Text(
                label,
                color = colors.subText,
                fontSize = 14.5.sp,
                modifier = Modifier.width(92.dp)
            )
            Spacer(Modifier.width(14.dp))
            Text(
                value,
                color = colors.text,
                fontSize = 14.5.sp,
                lineHeight = 21.sp,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun PlayerSettingsContent(
    state: PlayerSettingsState,
    onStateChange: (PlayerSettingsState) -> Unit,
    colors: PlayerSheetColors
) {
    PlayerSheetTitle("Player settings", colors)
    PlayerSheetToggleRow(
        "Resume where you left off", "", state.resumeWhereLeftOff, colors
    ) { onStateChange(state.copy(resumeWhereLeftOff = it)) }
    PlayerSheetToggleRow(
        "Auto-play next", "", state.autoPlayNext, colors
    ) { onStateChange(state.copy(autoPlayNext = it)) }
    PlayerSheetToggleRow(
        "Swipe gestures", "Seek, volume, brightness, zoom", state.swipeGestures, colors
    ) { onStateChange(state.copy(swipeGestures = it)) }
    PlayerSheetToggleRow(
        "Picture-in-picture on Home", "", state.pictureInPictureOnHome, colors
    ) { onStateChange(state.copy(pictureInPictureOnHome = it)) }
    PlayerSheetToggleRow(
        "Keep playing video audio in background", "", state.keepAudioInBackground, colors
    ) { onStateChange(state.copy(keepAudioInBackground = it)) }
    PlayerSheetToggleRow(
        "Rotate to match video", "", state.rotateToMatchVideo, colors
    ) { onStateChange(state.copy(rotateToMatchVideo = it)) }

    PlayerSheetSectionLabel("Double-tap seek", colors)
    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        listOf(5, 10, 15, 30).forEach { seconds ->
            PlayerSheetChip(
                label = "${seconds}s",
                selected = state.doubleTapSeekSeconds == seconds,
                colors = colors,
                onClick = { onStateChange(state.copy(doubleTapSeekSeconds = seconds)) }
            )
        }
    }
    Spacer(Modifier.height(6.dp))
}
