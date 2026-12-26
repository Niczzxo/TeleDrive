package app.telecloud.cloud

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Shared equalizer state for the video and audio players.
 * Defaults match the design file: off, Normal preset, 60 Hz and 14k Hz at
 * +3.0 dB, the middle bands at +0.0 dB, no bass or volume boost.
 */
data class EqualizerState(
    val enabled: Boolean = false,
    val preset: String = "Normal",
    val bandsDb: List<Float> = listOf(3f, 0f, 0f, 0f, 3f),
    val bassBoostPercent: Int = 0,
    val volumeBoostDb: Float = 0f
)

/**
 * The one equalizer state shared by the video and audio players, like the
 * UI file eqState/eqSync: a change in either player is the same state in
 * the other. Players read and write [state] instead of holding their own.
 */
object SharedEqualizer {
    var state by mutableStateOf(EqualizerState())
}

val TcEqualizerBandLabels: List<String> = listOf("60 Hz", "230 Hz", "910 Hz", "3k Hz", "14k Hz")

val TcEqualizerPresets: Map<String, List<Float>> = linkedMapOf(
    "Normal" to listOf(3f, 0f, 0f, 0f, 3f),
    "Classical" to listOf(4f, 3f, 0f, 2f, 4f),
    "Dance" to listOf(6f, 4f, 0f, 3f, 5f),
    "Flat" to listOf(0f, 0f, 0f, 0f, 0f),
    "Folk" to listOf(2f, 3f, 1f, 2f, 2f),
    "Heavy Metal" to listOf(7f, 4f, -2f, 3f, 7f),
    "Hip Hop" to listOf(8f, 5f, 0f, 2f, 4f),
    "Jazz" to listOf(4f, 3f, 1f, 3f, 5f),
    "Pop" to listOf(3f, 4f, 2f, 4f, 3f),
    "Rock" to listOf(6f, 3f, 0f, 4f, 6f)
)

internal fun tcFormatDb(value: Float): String =
    String.format(Locale.US, "%s%.1f dB", if (value < 0f) "-" else "+", kotlin.math.abs(value))

/**
 * Owns the platform audio effects for one playback audio session.
 *
 * Hoist one controller per player (video or audio), call [bind] whenever the
 * player creates a new MediaPlayer with a new audio session id, call [apply]
 * whenever the [EqualizerState] changes, and [release] with the player.
 * Every call is a safe no-op returning false when the session id is missing
 * or the device refuses an effect, so the UI can show an honest state.
 */
class EqualizerController(initialAudioSessionId: Int = 0) {
    var audioSessionId: Int = initialAudioSessionId
        private set

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var lastState: EqualizerState = EqualizerState()

    /** True only when at least the equalizer effect exists for this session. */
    val isAvailable: Boolean get() = equalizer != null

    /** Point the controller at a new session and re-apply the last state. */
    fun bind(newAudioSessionId: Int, state: EqualizerState = lastState): Boolean {
        if (newAudioSessionId == audioSessionId && equalizer != null) return apply(state)
        releaseEffects()
        audioSessionId = newAudioSessionId
        return apply(state)
    }

    fun apply(state: EqualizerState): Boolean {
        lastState = state
        if (audioSessionId <= 0) return false
        ensureEffects()
        val eq = equalizer ?: return false
        return try {
            eq.enabled = state.enabled
            if (state.enabled) {
                val deviceBands = eq.numberOfBands.toInt().coerceAtLeast(1)
                val range = eq.bandLevelRange
                val minMb = range.getOrElse(0) { -1500 }.toInt()
                val maxMb = range.getOrElse(1) { 1500 }.toInt()
                for (uiBand in 0 until 5) {
                    val deviceBand = if (deviceBands == 1) 0 else
                        round(uiBand * (deviceBands - 1) / 4f).toInt()
                    val db = state.bandsDb.getOrElse(uiBand) { 0f }
                    val milliBel = (db * 100f).roundToInt().coerceIn(minMb, maxMb)
                    eq.setBandLevel(deviceBand.toShort(), milliBel.toShort())
                }
            }
            bassBoost?.let { boost ->
                boost.enabled = state.enabled
                if (state.enabled && boost.strengthSupported) {
                    boost.setStrength(
                        (state.bassBoostPercent.coerceIn(0, 100) * 10).toShort()
                    )
                }
            }
            loudnessEnhancer?.let { enhancer ->
                enhancer.enabled = state.enabled
                if (state.enabled) {
                    enhancer.setTargetGain(
                        (state.volumeBoostDb.coerceIn(0f, 15f) * 100f).roundToInt()
                    )
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun ensureEffects() {
        if (equalizer == null) {
            equalizer = try {
                Equalizer(0, audioSessionId)
            } catch (_: Exception) {
                null
            }
        }
        if (bassBoost == null) {
            bassBoost = try {
                BassBoost(0, audioSessionId)
            } catch (_: Exception) {
                null
            }
        }
        if (loudnessEnhancer == null) {
            loudnessEnhancer = try {
                LoudnessEnhancer(audioSessionId)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun releaseEffects() {
        try { equalizer?.release() } catch (_: Exception) { }
        try { bassBoost?.release() } catch (_: Exception) { }
        try { loudnessEnhancer?.release() } catch (_: Exception) { }
        equalizer = null
        bassBoost = null
        loudnessEnhancer = null
    }

    fun release() {
        releaseEffects()
        audioSessionId = 0
    }
}

/** Player sheet palette: light glass sheet in light theme, dark sheet in dark theme. */
internal data class PlayerSheetColors(
    val dark: Boolean,
    val background: Brush,
    val solidBackground: Color,
    val text: Color,
    val subText: Color,
    val chip: Color,
    val track: Color,
    val border: Color,
    val toggleOffTrack: Color,
    val toggleOffBorder: Color,
    val toggleOffThumb: Color
)

internal fun playerSheetColors(darkTheme: Boolean): PlayerSheetColors = if (darkTheme) {
    PlayerSheetColors(
        dark = true,
        background = Brush.verticalGradient(listOf(Color(0xFF1B1F25), Color(0xFF16191E))),
        solidBackground = Color(0xFF16191E),
        text = Color.White,
        subText = Color(0xFF9AA3AD),
        chip = Color(0xFF262B31),
        track = Color(0xFF2E343C),
        border = Color.White.copy(alpha = 0.08f),
        toggleOffTrack = Color(0xFF2B3038),
        toggleOffBorder = Color(0xFF4A525C),
        toggleOffThumb = Color(0xFF79828D)
    )
} else {
    PlayerSheetColors(
        dark = false,
        background = Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.97f), Color(0xFFEEF3F8).copy(alpha = 0.98f))
        ),
        solidBackground = Color(0xFFF7FAFC),
        text = TcInk,
        subText = Color(0xFF5B6672),
        chip = Color(0xFFEEF1F5),
        track = Color(0xFFDBE2EA),
        border = Color.White.copy(alpha = 0.7f),
        toggleOffTrack = Color(0xFFDBE2EA),
        toggleOffBorder = Color(0xFFC3CEDB),
        toggleOffThumb = Color.White
    )
}

/** Bottom sheet shell shared by every player sheet in PlayerMenus.kt. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerSheetScaffold(
    darkTheme: Boolean,
    onDismiss: () -> Unit,
    content: @Composable (PlayerSheetColors) -> Unit
) {
    val colors = playerSheetColors(darkTheme)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = colors.solidBackground,
        contentColor = colors.text,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = 0.45f)
    ) {
        // Backdrop blur only; sheet colours stay identical for video
        // and audio, in light and dark.
        TcWindowBackdropBlur()
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(colors.background)
                .border(1.dp, colors.border, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .heightIn(max = 920.dp) // HTML max-height:93% (HTML:3013); M3 sheet has no percent cap
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(top = 20.dp, bottom = 24.dp)
        ) {
            content(colors)
        }
    }
}


/**
 * HTML slider, drawn exactly instead of the Material slider whose
 * default thumb/track geometry never matches the UI file.
 * Seek bars: track margin 0 7px, knob centred on the fill end
 * (HTML:371-374,2830-2832,3172,3183). Player-sheet slider: 32px wrap,
 * 18px track, fill ends 9px before the 5x32 blue thumb bar, rest
 * starts 9px after it, 6px blue end dot at right:9px
 * (HTML:3068-3081,3176-3181).
 */
@Composable
internal fun TcHtmlSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    enabled: Boolean = true,
    onValueChangeFinished: () -> Unit = {},
    height: Dp = 32.dp,
    trackHeight: Dp = 5.dp,
    trackInset: Dp = 7.dp,
    fillGap: Dp = 0.dp,
    activeColor: Color,
    activeBrush: Brush? = null,
    inactiveColor: Color,
    thumbWidth: Dp,
    thumbHeight: Dp,
    thumbColor: Color,
    thumbShadow: Boolean = false,
    endDot: Boolean = false,
    sliderDescription: String = "Seek"
) {
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnFinished by rememberUpdatedState(onValueChangeFinished)
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    fun snapped(raw: Float): Float {
        val clamped = raw.coerceIn(valueRange.start, valueRange.endInclusive)
        if (steps <= 0) return clamped
        val stepSize = span / (steps + 1)
        return (valueRange.start + round((clamped - valueRange.start) / stepSize) * stepSize)
            .coerceIn(valueRange.start, valueRange.endInclusive)
    }
    BoxWithConstraints(
        modifier.fillMaxWidth().height(height)
            .alpha(if (enabled) 1f else 0.45f)
            .semantics {
                contentDescription = sliderDescription
                progressBarRangeInfo = ProgressBarRangeInfo(
                    value.coerceIn(valueRange.start, valueRange.endInclusive),
                    valueRange,
                    steps
                )
                setProgress { target ->
                    if (!enabled) return@setProgress false
                    currentOnValueChange(snapped(target))
                    currentOnFinished()
                    true
                }
            }
            .pointerInput(enabled, valueRange, steps, trackInset, fillGap, thumbWidth) {
                if (!enabled) return@pointerInput
                fun valueAt(x: Float): Float {
                    val widthPx = size.width.toFloat()
                    val frac = if (fillGap > 0.dp) {
                        val half = thumbWidth.toPx() / 2f
                        ((x - half) / (widthPx - thumbWidth.toPx()).coerceAtLeast(1f))
                    } else {
                        val inset = trackInset.toPx()
                        ((x - inset) / (widthPx - inset * 2f).coerceAtLeast(1f))
                    }
                    return snapped(valueRange.start + frac.coerceIn(0f, 1f) * span)
                }
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitPointerEvent().changes
                            .firstOrNull { it.pressed } ?: continue
                        down.consume()
                        currentOnValueChange(valueAt(down.position.x))
                        var change = down
                        while (change.pressed) {
                            val event = awaitPointerEvent()
                            change = event.changes.firstOrNull { it.id == down.id }
                                ?: break
                            change.consume()
                            if (change.pressed) {
                                currentOnValueChange(valueAt(change.position.x))
                            }
                        }
                        currentOnFinished()
                    }
                }
            }
    ) {
        val trackLeft = trackInset
        val trackRight = maxWidth - trackInset
        val thumbCenter = if (fillGap > 0.dp) {
            thumbWidth / 2 + (maxWidth - thumbWidth) * fraction
        } else {
            trackLeft + (trackRight - trackLeft) * fraction
        }
        val fillEnd = (thumbCenter - fillGap).coerceAtLeast(trackLeft)
        val restStart = (thumbCenter + fillGap).coerceAtMost(trackRight)
        val trackY = (height - trackHeight) / 2
        if (restStart < trackRight) {
            Box(
                Modifier.offset(x = restStart, y = trackY)
                    .size(width = trackRight - restStart, height = trackHeight)
                    .clip(CircleShape).background(inactiveColor)
            )
        }
        if (fillEnd > trackLeft) {
            Box(
                Modifier.offset(x = trackLeft, y = trackY)
                    .size(width = fillEnd - trackLeft, height = trackHeight)
                    .clip(CircleShape)
                    .then(
                        if (activeBrush != null) Modifier.background(activeBrush)
                        else Modifier.background(activeColor)
                    )
            )
        }
        if (endDot) {
            Box(
                Modifier.offset(x = maxWidth - 15.dp, y = (height - 6.dp) / 2)
                    .size(6.dp).clip(CircleShape).background(TcBlue)
            )
        }
        Box(
            Modifier.offset {
                IntOffset(
                    (thumbCenter - thumbWidth / 2).roundToPx(),
                    ((height - thumbHeight) / 2).roundToPx()
                )
            }
                .size(width = thumbWidth, height = thumbHeight)
                .then(
                    if (thumbShadow) Modifier.shadow(4.dp, CircleShape, clip = false)
                    else Modifier
                )
                .clip(CircleShape).background(thumbColor)
        )
    }
}

/**
 * Generic UI-file sheet geometry shared by the gallery, people and
 * music sheets: radius 29 top, grab 46x5, padding 12x20x23
 * (HTML:456,1837). Sheet-in animation stays the Material one until
 * the custom sheet lands; this API is the swap point.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TcGenericSheet(
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 29.dp, topEnd = 29.dp),
        containerColor = TcSheetNow,
        scrimColor = Color.Black.copy(alpha = 0.48f),
        dragHandle = {
            Box(
                Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier.size(width = 46.dp, height = 5.dp)
                        .clip(CircleShape)
                        .background(TcInkNow.copy(alpha = 0.22f))
                )
            }
        }
    ) {
        TcWindowBackdropBlur()
        Column(
            Modifier.fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 23.dp)
        ) { content() }
    }
}

@Composable
internal fun TcSheetRow(
    title: String,
    subtitle: String = "",
    selected: Boolean = false,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    // .actrow gap15 padding13x2 min-h56, b17 w600, small14 muted;
    // selected check 27 ink circle (HTML:1038-1043)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .pressScaleClick(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = if (danger) Color(0xFFD64545) else TcInkNow,
                fontSize = 17.sp, fontWeight = FontWeight.SemiBold
            )
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = TcMutedNow, fontSize = 14.sp)
            }
        }
        if (selected) {
            Box(
                Modifier.size(27.dp).clip(CircleShape).background(TcSelectedNow),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Check, null, tint = TcSelectedFgNow,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
internal fun PlayerSheetTitle(title: String, colors: PlayerSheetColors) {
    Text(
        title,
        color = colors.text,
        fontSize = 16.5.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 12.dp)
    )
}

@Composable
internal fun PlayerSheetSectionLabel(text: String, colors: PlayerSheetColors) {
    Text(
        text.uppercase(),
        color = colors.subText,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.9.sp,
        modifier = Modifier.padding(top = 14.dp, bottom = 9.dp)
    )
}

@Composable
internal fun PlayerSheetChip(
    label: String,
    selected: Boolean,
    colors: PlayerSheetColors,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    horizontalPadding: Dp = 14.dp,
    fontSize: TextUnit = 14.sp,
    onClick: () -> Unit
) {
    // .ps-chip transition background/color .18s (CSS ease),
    // :active scale(.96) (HTML:3045-3047)
    val chipEase = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)
    val chipBg by animateColorAsState(
        if (selected) TcBlue else colors.chip, tween(180, easing = chipEase),
        label = "psChipBg"
    )
    val chipFg by animateColorAsState(
        if (selected) Color.White else colors.text, tween(180, easing = chipEase),
        label = "psChipFg"
    )
    Box(
        modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .background(chipBg)
            .pressScaleClick(enabled = enabled, pressedScale = 0.96f, onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = chipFg,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
internal fun PlayerSheetSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    colors: PlayerSheetColors,
    enabled: Boolean = true,
    onValueChange: (Float) -> Unit
) {
    // .ps-slider-row margin 2px 0 6px (HTML:3064)
    Column(Modifier.padding(top = 2.dp, bottom = 6.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                label,
                color = colors.text,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(valueText, color = colors.subText, fontSize = 13.5.sp)
        }
        TcHtmlSlider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            height = 32.dp,
            trackHeight = 18.dp,
            trackInset = 0.dp,
            fillGap = 9.dp,
            activeColor = TcBlue,
            inactiveColor = colors.track,
            thumbWidth = 5.dp,
            thumbHeight = 32.dp,
            thumbColor = TcBlue,
            endDot = true,
            sliderDescription = label
        )
    }
}

@Composable
internal fun PlayerSheetToggleRow(
    label: String,
    subtitle: String,
    checked: Boolean,
    colors: PlayerSheetColors,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = colors.text, fontSize = 15.5.sp, fontWeight = FontWeight.Medium)
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    color = colors.subText,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        // .ps-toggle 56x32, knob 20, left 4->28, background/border
        // .22s, knob left .22s cubic-bezier(.32,.72,.24,1)
        // (HTML:3056-3062). Material Switch timing/size differ.
        val toggleEase = CubicBezierEasing(0.32f, 0.72f, 0.24f, 1f)
        val knobLeft by animateDpAsState(
            if (checked) 28.dp else 4.dp, tween(220, easing = toggleEase),
            label = "psToggleKnob"
        )
        val trackColor by animateColorAsState(
            if (checked) TcBlue else colors.toggleOffTrack,
            tween(220, easing = toggleEase), label = "psToggleTrack"
        )
        val borderColor by animateColorAsState(
            if (checked) TcBlue else colors.toggleOffBorder,
            tween(220, easing = toggleEase), label = "psToggleBorder"
        )
        val knobColor by animateColorAsState(
            if (checked) Color.White else colors.toggleOffThumb,
            tween(220, easing = toggleEase), label = "psToggleKnobColor"
        )
        Box(
            Modifier.size(width = 56.dp, height = 32.dp)
                .clip(CircleShape)
                .background(trackColor)
                .border(2.dp, borderColor, CircleShape)
                .toggleable(value = checked, role = Role.Switch) { onCheckedChange(it) }
        ) {
            Box(
                Modifier.offset(x = knobLeft, y = 4.dp)
                    .size(20.dp)
                    .shadow(1.dp, CircleShape, clip = false)
                    .clip(CircleShape)
                    .background(knobColor)
            )
        }
    }
}

@Composable
internal fun PlayerSheetMenuRow(
    icon: ImageVector,
    label: String,
    value: String,
    showChevron: Boolean,
    colors: PlayerSheetColors,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable { onClick() }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = colors.text, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(18.dp))
        Text(
            label,
            color = colors.text,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
            maxLines = 1
        )
        if (value.isNotBlank()) {
            Text(value, color = colors.subText, fontSize = 14.5.sp)
        }
        if (showChevron) {
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.Default.ChevronRight, null,
                tint = colors.subText, modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
internal fun PlayerSheetChoiceRow(
    label: String,
    selected: Boolean,
    colors: PlayerSheetColors,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 47.dp)
            .clickable { onClick() }
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            color = if (selected) TcBlue else colors.text,
            fontSize = 15.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(Icons.Default.Check, null, tint = TcBlue, modifier = Modifier.size(22.dp))
        }
    }
}

/**
 * Equalizer and boost sheet shared by the video and audio players.
 *
 * State is hoisted: both players pass [SharedEqualizer.state] and write
 * every change back through [onStateChange], so video and audio share
 * one equalizer state.
 * Effects are applied through [effectController] when the coordinator
 * hoists one, which keeps the effect alive after the sheet closes. Without
 * a hoisted controller a temporary one is created for [audioSessionId] and
 * released when the sheet leaves composition, so the effect then only lasts
 * while the sheet is open. When no session is available yet the controls
 * still edit state; feedback is toast only, with no inline helper copy.
 */
@Composable
fun EqualizerSheet(
    state: EqualizerState,
    onStateChange: (EqualizerState) -> Unit,
    onDismiss: () -> Unit,
    audioSessionId: Int = 0,
    effectController: EqualizerController? = null,
    darkTheme: Boolean = LocalTcDarkTheme.current
) {
    PlayerSheetScaffold(darkTheme = darkTheme, onDismiss = onDismiss) { colors ->
        EqualizerSheetContent(
            state = state,
            onStateChange = onStateChange,
            colors = colors,
            audioSessionId = audioSessionId,
            effectController = effectController
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EqualizerSheetContent(
    state: EqualizerState,
    onStateChange: (EqualizerState) -> Unit,
    colors: PlayerSheetColors,
    audioSessionId: Int = 0,
    effectController: EqualizerController? = null
) {
    val ownController = remember(audioSessionId, effectController) {
        if (effectController == null) EqualizerController(audioSessionId) else null
    }
    val context = LocalContext.current
    val controller = effectController ?: ownController

    LaunchedEffect(controller, audioSessionId, state) {
        if (controller != null) {
            if (effectController != null && audioSessionId > 0 &&
                controller.audioSessionId != audioSessionId
            ) {
                controller.bind(audioSessionId, state)
            } else {
                controller.apply(state)
            }
        }
    }
    DisposableEffect(ownController) {
        onDispose { ownController?.release() }
    }

    PlayerSheetTitle("Equalizer & boost", colors)
    PlayerSheetToggleRow(
        label = "Equalizer",
        subtitle = "",
        checked = state.enabled,
        colors = colors,
        onCheckedChange = {
            onStateChange(state.copy(enabled = it))
            Toast.makeText(
                context, if (it) "Equalizer on" else "Equalizer off", Toast.LENGTH_SHORT
            ).show()
        }
    )

    PlayerSheetSectionLabel("Presets", colors)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        TcEqualizerPresets.forEach { (name, bands) ->
            PlayerSheetChip(
                label = name,
                selected = state.enabled && state.preset == name,
                colors = colors,
                onClick = {
                    if (!state.enabled) {
                        Toast.makeText(
                            context, "Turn on Equalizer first", Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        onStateChange(state.copy(preset = name, bandsDb = bands))
                    }
                }
            )
        }
    }
    PlayerSheetSectionLabel("Bands", colors)
    TcEqualizerBandLabels.forEachIndexed { index, label ->
        val bandValue = state.bandsDb.getOrElse(index) { 0f }
        PlayerSheetSlider(
            label = label,
            valueText = tcFormatDb(bandValue),
            value = bandValue,
            valueRange = -15f..15f,
            steps = 59,
            colors = colors,
            enabled = state.enabled,
            onValueChange = { raw ->
                val snapped = (round(raw * 2f) / 2f).coerceIn(-15f, 15f)
                val bands = state.bandsDb.toMutableList()
                while (bands.size < 5) bands.add(0f)
                bands[index] = snapped
                onStateChange(state.copy(preset = "Custom", bandsDb = bands))
            }
        )
    }

    PlayerSheetSectionLabel("Boost", colors)
    PlayerSheetSlider(
        label = "Bass boost",
        valueText = "${state.bassBoostPercent}%",
        value = state.bassBoostPercent.toFloat(),
        valueRange = 0f..100f,
        steps = 99,
        colors = colors,
        enabled = state.enabled,
        onValueChange = {
            onStateChange(state.copy(bassBoostPercent = it.roundToInt().coerceIn(0, 100)))
        }
    )
    PlayerSheetSlider(
        label = "Volume boost",
        valueText = tcFormatDb(state.volumeBoostDb),
        value = state.volumeBoostDb,
        valueRange = 0f..15f,
        steps = 29,
        colors = colors,
        enabled = state.enabled,
        onValueChange = {
            val snapped = (round(it * 2f) / 2f).coerceIn(0f, 15f)
            onStateChange(state.copy(volumeBoostDb = snapped))
        }
    )

    Text(
        "Reset all",
        color = colors.text,
        fontSize = 15.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .padding(top = 10.dp)
            .clickable {
                onStateChange(EqualizerState())
                Toast.makeText(context, "Equalizer reset", Toast.LENGTH_SHORT).show()
            }
            .padding(vertical = 10.dp)
    )
}
