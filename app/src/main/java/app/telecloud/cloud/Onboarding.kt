package app.telecloud.cloud

import android.Manifest
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

fun onboardingDone(context: Context): Boolean =
    context.getSharedPreferences("telecloud_onboarding", Context.MODE_PRIVATE)
        .getBoolean("done", false)

private fun markOnboardingDone(context: Context) {
    context.getSharedPreferences("telecloud_onboarding", Context.MODE_PRIVATE)
        .edit().putBoolean("done", true).apply()
}

/**
 * Onboarding matched to the TeleCloud UI file: brand + Skip row, four
 * pages with looping mocks, dots + black next circle fixed at the
 * bottom, then the permission primer with the Allow access pill.
 * Animations off shows each mock in its end state with no loops.
 */
@Composable
fun OnboardingScreen(animationsEnabled: Boolean, onFinished: () -> Unit) {
    val context = LocalContext.current
    val palette = tcCurrentPalette()
    var page by remember { mutableIntStateOf(0) } // 0..3 pages, 4 = permission primer
    var lastTapMs by remember { mutableLongStateOf(0L) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        Toast.makeText(
            context,
            if (results.values.any { it }) "Storage access allowed"
            else "Access denied, you can allow it later in Settings",
            Toast.LENGTH_SHORT
        ).show()
        markOnboardingDone(context)
        onFinished()
    }

    fun finish() {
        markOnboardingDone(context)
        onFinished()
    }

    // Back walks to the previous onboarding page (primer back to the
    // last page); on the first page it falls through to the system.
    BackHandler(enabled = page > 0) { page -= 1 }

    fun goTo(next: Int) {
        val now = System.currentTimeMillis()
        if (animationsEnabled && now - lastTapMs < 420) return
        lastTapMs = now
        page = next
    }

    val density = LocalDensity.current
    // Brand row sits TcScreenTopPadding below the system status bar,
    // like every other screen header. The UI file's 54px top padding
    // includes its mock status bar; the system already insets this
    // content below the real one (WindowInsets.statusBars reads 0
    // here), so any 54dp-derived pad double-counts it and leaves a
    // blank band above the brand row. See TcScreenTopPadding.
    val topPad = TcScreenTopPadding
    val content: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize()
                    .padding(horizontal = 24.dp).padding(top = topPad)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TeleCloudLogo(Modifier.size(27.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "TeleCloud", fontWeight = FontWeight.ExtraBold,
                        fontSize = 17.sp, color = palette.ink,
                        letterSpacing = (-0.34).sp
                    )
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier.height(36.dp)
                            .tcPressableGlass(
                                CircleShape,
                                {
                                    if (page < 4) goTo(4) else {
                                        Toast.makeText(
                                            context,
                                            "Skipped, allow access anytime in Settings",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        finish()
                                    }
                                },
                                strong = true, small = true, pressedScale = 0.94f
                            )
                            .padding(horizontal = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (page < 4) "Skip" else "Not now",
                            fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp,
                            color = if (palette.dark) Color(0xFFDBE7F5) else Color(0xFF333E4B)
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))

                AnimatedContent(
                    targetState = page,
                    transitionSpec = {
                        if (animationsEnabled) {
                            val slidePx = with(density) { 10.dp.roundToPx() }
                            // UI file: entering slide obfade .28s
                            // --ease (opacity + translateY 10px);
                            // the old slide hides instantly, so the
                            // exit is 0ms, not a second fade.
                            (fadeIn(tween(280, easing = TcEase)) +
                                slideInVertically(tween(280, easing = TcEase)) { slidePx }) togetherWith
                                fadeOut(tween(0))
                        } else {
                            fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                        }
                    },
                    label = "onboardingPage",
                    modifier = Modifier.weight(1f)
                ) { current ->
                    when (current) {
                        0 -> BackupPage(animationsEnabled)
                        1 -> SearchPage(animationsEnabled)
                        2 -> FileTypesPage(animationsEnabled)
                        3 -> PrivatePage(animationsEnabled)
                        else -> PermissionPrimerPage(animationsEnabled)
                    }
                }
            }

            if (page < 4) {
                Row(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 24.dp, end = 20.dp, bottom = 24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        repeat(4) { i ->
                            val dotWidth by animateDpAsState(
                                if (i == page) 24.dp else 8.dp,
                                tween(
                                    if (animationsEnabled) 320 else 0,
                                    easing = TcSpringEasing
                                ),
                                label = "pageDot"
                            )
                            val dotColor by androidx.compose.animation.animateColorAsState(
                                if (i == page) palette.dotOn else palette.dot,
                                tween(
                                    if (animationsEnabled) 250 else 0,
                                    easing = TcEase
                                ),
                                label = "pageDotColor"
                            )
                            Box(
                                Modifier.height(8.dp).width(dotWidth)
                                    .clip(CircleShape)
                                    .background(dotColor)
                                    .then(
                                        if (i != page && !palette.dark) {
                                            Modifier.border(
                                                1.dp,
                                                Color(0xFF5A697A).copy(alpha = 0.18f),
                                                CircleShape
                                            )
                                        } else Modifier
                                    )
                                    .pressScaleClick(pressedScale = 0.9f) { goTo(i) }
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    BlackCircleButton(
                        Icons.Default.ArrowForward, "Next",
                        { goTo(page + 1) }, size = 58,
                        iconSize = 24, iconShiftOnPress = true
                    )
                }
            } else {
                PrimerAllowPill(
                    animationsEnabled = animationsEnabled,
                    onClick = {
                        val permissions = mutableListOf<String>()
                        if (Build.VERSION.SDK_INT >= 33) {
                            permissions += Manifest.permission.READ_MEDIA_IMAGES
                            permissions += Manifest.permission.READ_MEDIA_VIDEO
                            permissions += Manifest.permission.READ_MEDIA_AUDIO
                            permissions += Manifest.permission.POST_NOTIFICATIONS
                        } else {
                            permissions += Manifest.permission.READ_EXTERNAL_STORAGE
                        }
                        permissionLauncher.launch(permissions.toTypedArray())
                    },
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth().navigationBarsPadding()
                        .padding(horizontal = 24.dp).padding(bottom = 26.dp)
                )
            }
        }
    }
    if (palette.dark) {
        // UI file dark onboarding/primer: plain gradient, no colour glows.
        Box(Modifier.fillMaxSize().background(TcDarkGradient)) { content() }
    } else {
        TeleCloudBackground(dark = false) { content() }
    }
}

// ------------------------------------------------------------ loop timing

/** Elapsed ms inside a repeating mock loop; end state when animations off. */
@Composable
private fun rememberLoopElapsed(enabled: Boolean, periodMs: Int, endValue: Int): Int {
    var elapsed by remember(enabled, periodMs) {
        mutableIntStateOf(if (enabled) 0 else endValue)
    }
    LaunchedEffect(enabled, periodMs) {
        if (!enabled) {
            elapsed = endValue
            return@LaunchedEffect
        }
        var start = -1L
        while (true) {
            withFrameMillis { frame ->
                if (start < 0) start = frame
                elapsed = ((frame - start) % periodMs).toInt()
            }
        }
    }
    return elapsed
}

/** Elapsed ms since the page appeared, capped; cap value when off. */
@Composable
private fun rememberOnceElapsed(enabled: Boolean, capMs: Int): Int {
    var elapsed by remember(enabled, capMs) {
        mutableIntStateOf(if (enabled) 0 else capMs)
    }
    LaunchedEffect(enabled, capMs) {
        if (!enabled) {
            elapsed = capMs
            return@LaunchedEffect
        }
        var start = -1L
        while (elapsed < capMs) {
            withFrameMillis { frame ->
                if (start < 0) start = frame
                elapsed = minOf(capMs, (frame - start).toInt())
            }
        }
    }
    return elapsed
}

private fun progressBetween(t: Int, start: Int, end: Int): Float =
    ((t - start).toFloat() / (end - start).coerceAtLeast(1)).coerceIn(0f, 1f)

private fun keyframe(fraction: Float, points: List<Pair<Float, Float>>): Float {
    if (fraction <= points.first().first) return points.first().second
    for (i in 1 until points.size) {
        val (x1, y1) = points[i]
        if (fraction <= x1) {
            val (x0, y0) = points[i - 1]
            val local = (fraction - x0) / (x1 - x0).coerceAtLeast(0.0001f)
            return y0 + (y1 - y0) * local
        }
    }
    return points.last().second
}

// -------------------------------------------------------------- page text

@Composable
private fun OnboardingText(
    heading: String,
    body: String,
    animationsEnabled: Boolean,
    headingTop: Int = 32,
    primerStyle: Boolean = false
) {
    val palette = tcCurrentPalette()
    var entered by remember { mutableStateOf(!animationsEnabled) }
    LaunchedEffect(Unit) { entered = true }
    val headProgress by animateFloatAsState(
        if (entered) 1f else 0f,
        tween(
            if (animationsEnabled) 380 else 0,
            delayMillis = if (primerStyle) 100 else 50, easing = TcEase
        ),
        label = "obHeading"
    )
    val subProgress by animateFloatAsState(
        if (entered) 1f else 0f,
        tween(
            if (animationsEnabled) 380 else 0,
            delayMillis = if (primerStyle) 180 else 130, easing = TcEase
        ),
        label = "obSubcopy"
    )
    Spacer(Modifier.height(headingTop.dp))
    Text(
        heading,
        fontWeight = FontWeight.ExtraBold, fontSize = 34.sp,
        lineHeight = 38.8.sp, letterSpacing = (-0.68).sp, color = palette.ink,
        modifier = Modifier.graphicsLayer {
            alpha = headProgress
            if (primerStyle) {
                translationY = (1f - headProgress) * 14.dp.toPx()
            } else {
                translationX = (1f - headProgress) * 16.dp.toPx()
            }
        }
    )
    Spacer(Modifier.height(10.dp))
    Text(
        body, color = palette.muted, fontSize = 15.sp, lineHeight = 22.5.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.widthIn(max = 330.dp).graphicsLayer {
            alpha = subProgress
            if (primerStyle) {
                translationY = (1f - subProgress) * 14.dp.toPx()
            } else {
                translationX = (1f - subProgress) * 16.dp.toPx()
            }
        }
    )
}

/**
 * UI file fadeup entrance for mock/search/chips: .38s --ease both,
 * opacity 0 + translateY 14px, staggered by [delayMs] (search pill
 * 0, chips 70, mock card 120). Static when animations are off.
 */
@Composable
private fun Modifier.obFadeUp(animationsEnabled: Boolean, delayMs: Int): Modifier {
    var entered by remember { mutableStateOf(!animationsEnabled) }
    LaunchedEffect(Unit) { entered = true }
    val progress by animateFloatAsState(
        if (entered) 1f else 0f,
        tween(
            if (animationsEnabled) 380 else 0,
            delayMillis = if (animationsEnabled) delayMs else 0, easing = TcEase
        ),
        label = "obFadeUp"
    )
    return this.graphicsLayer {
        alpha = progress
        translationY = (1f - progress) * 14.dp.toPx()
    }
}

@Composable
private fun MockCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier.widthIn(max = 272.dp).fillMaxWidth(0.86f)
            .tcGlassSurface(RoundedCornerShape(TcMockRadius), strong = true)
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 10.dp)
    ) {
        Column { content() }
    }
}

@Composable
private fun MockRow(
    icon: ImageVector,
    tileBg: Color,
    tileFg: Color,
    name: String,
    detail: String,
    alpha: Float = 1f,
    skeleton: Boolean = false,
    highlight: String? = null,
    progress: Float? = null,
    iconScale: Float = 1f,
    trailing: @Composable () -> Unit = {}
) {
    val palette = tcCurrentPalette()
    val animationsEnabled = LocalTcAnimationsEnabled.current
    // UI file #searchMock .mrow opacity .35s --ease;
    // #backupMock .mrow .fic transform .3s --spring.
    val rowAlpha by animateFloatAsState(
        alpha,
        tween(if (animationsEnabled) 350 else 0, easing = TcEase),
        label = "mockRowAlpha"
    )
    val animatedIconScale by animateFloatAsState(
        iconScale,
        tween(if (animationsEnabled) 300 else 0, easing = TcSpringEasing),
        label = "mockRowIconScale"
    )
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp)
            .graphicsLayer { this.alpha = rowAlpha },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(36.dp).graphicsLayer {
                scaleX = animatedIconScale; scaleY = animatedIconScale
            }
                .tcGlassSurface(
                    RoundedCornerShape(12.dp), small = true,
                    fillColors = if (skeleton) {
                        listOf(TcSkeletonNow, TcSkeletonNow)
                    } else listOf(tileBg, tileBg),
                    borderColor = Color.White.copy(alpha = 0.42f),
                    shadowScale = if (skeleton) 0f else 1f
                ),
            contentAlignment = Alignment.Center
        ) {
            if (!skeleton) {
                Icon(icon, null, tint = tileFg, modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            if (skeleton) {
                Box(
                    Modifier.width(118.dp).height(13.dp).clip(RoundedCornerShape(6.dp))
                        .background(TcSkeletonNow)
                )
                Spacer(Modifier.height(5.dp))
                Box(
                    Modifier.width(74.dp).height(11.dp).clip(RoundedCornerShape(6.dp))
                        .background(TcSkeletonNow)
                )
            } else {
                Text(
                    buildAnnotatedString {
                        if (highlight != null && name.contains(highlight, ignoreCase = true)) {
                            val start = name.indexOf(highlight, ignoreCase = true)
                            append(name.substring(0, start))
                            withStyle(
                                SpanStyle(
                                    background = Color(0xFFFFDE78).copy(alpha = 0.55f),
                                    color = TcInk
                                )
                            ) { append(name.substring(start, start + highlight.length)) }
                            append(name.substring(start + highlight.length))
                        } else append(name)
                    },
                    fontSize = 15.sp, fontWeight = FontWeight.Bold, color = palette.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(detail, color = palette.muted, fontSize = 12.5.sp)
                if (progress != null) {
                    Spacer(Modifier.height(7.dp))
                    Box(
                        Modifier.fillMaxWidth().height(4.dp)
                            .clip(CircleShape).background(Color(0xFFE0E7EF))
                    ) {
                        Box(
                            Modifier.fillMaxWidth(progress.coerceIn(0f, 1f))
                                .height(4.dp).clip(CircleShape)
                                .background(palette.ink)
                        )
                    }
                }
            }
        }
        trailing()
    }
}

// ------------------------------------------------------- page 1: backup

@Composable
private fun BackupPage(animationsEnabled: Boolean) {
    val palette = tcCurrentPalette()
    val t = rememberLoopElapsed(animationsEnabled, periodMs = 4200, endValue = 3900)
    val starts = listOf(250, 1450, 2650)
    var done = 0
    var active = -1
    var activeProgress = 0f
    starts.forEachIndexed { index, start ->
        when {
            t >= start + 1000 -> done = index + 1
            t >= start -> {
                active = index
                activeProgress = (t - start) / 1000f
            }
        }
    }
    val ringProgress = (done + if (active >= 0) activeProgress else 0f) / 3f
    val ringAlpha = when {
        !animationsEnabled -> 1f
        t < 200 -> 0f
        t > 3980 -> (1f - (t - 3980) / 220f).coerceIn(0f, 1f)
        else -> 1f
    }
    // UI file #backupMock opacity .22s --ease between loop ends.
    val mockAlpha by animateFloatAsState(
        if (animationsEnabled && (t > 4020 || t < 140)) 0.22f else 1f,
        tween(if (animationsEnabled) 220 else 0, easing = TcEase),
        label = "backupMockAlpha"
    )
    val complete = done == 3

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(bottom = 116.dp)
    ) {
        Spacer(Modifier.height(22.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(134.dp)
                        .tcGlassSurface(
                            CircleShape,
                            strong = complete,
                            fillColors = if (complete) null else listOf(
                                palette.glassSoft, palette.glassSoft
                            ),
                            borderColor = if (complete) {
                                Color(0xFF12171B).copy(alpha = 0.55f)
                            } else Color(0xFF5A697A).copy(alpha = 0.28f)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    // UI file .ob-ring .logoic transform .35s
                    // --spring to scale 1.07 when complete.
                    val logoScale by animateFloatAsState(
                        if (complete) 1.07f else 1f,
                        tween(
                            if (animationsEnabled) 350 else 0,
                            easing = TcSpringEasing
                        ),
                        label = "backupRingLogoScale"
                    )
                    TeleCloudLogo(
                        Modifier.size(72.dp).graphicsLayer {
                            scaleX = logoScale; scaleY = logoScale
                        }
                    )
                }
                Canvas(Modifier.size(140.dp)) {
                    if (ringProgress > 0f) {
                        drawArc(
                            color = palette.ink.copy(alpha = ringAlpha),
                            startAngle = -90f,
                            sweepAngle = 360f * ringProgress,
                            useCenter = false,
                            topLeft = Offset(6.dp.toPx(), 6.dp.toPx()),
                            size = androidx.compose.ui.geometry.Size(
                                size.width - 12.dp.toPx(), size.height - 12.dp.toPx()
                            ),
                            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }
                // File chip flying from the card up into the ring, once
                // per file (UI file flychip loop, 4.2s).
                if (animationsEnabled) {
                    val chipFraction = t / 4200f
                    val chipY = keyframe(
                        chipFraction,
                        listOf(
                            0f to 16f, 0.04f to 16f, 0.27f to -72f, 0.33f to -84f,
                            0.37f to 16f, 0.56f to -72f, 0.62f to -84f,
                            0.66f to 16f, 0.85f to -72f, 0.89f to -84f, 1f to -84f
                        )
                    )
                    val chipAlpha = keyframe(
                        chipFraction,
                        listOf(
                            0f to 0f, 0.04f to 0f, 0.09f to 1f, 0.27f to 1f,
                            0.31f to 0f, 0.37f to 0f, 0.42f to 1f, 0.56f to 1f,
                            0.60f to 0f, 0.66f to 0f, 0.71f to 1f, 0.85f to 1f,
                            0.89f to 0f, 1f to 0f
                        )
                    )
                    val chipScale = keyframe(
                        chipFraction,
                        listOf(
                            0f to 0.8f, 0.27f to 0.6f, 0.33f to 0.52f,
                            0.37f to 0.8f, 0.56f to 0.6f, 0.62f to 0.52f,
                            0.66f to 0.8f, 0.85f to 0.6f, 1f to 0.52f
                        )
                    )
                    Box(
                        Modifier.offset(y = (86 + chipY).dp)
                            .size(30.dp)
                            .graphicsLayer {
                                alpha = chipAlpha
                                scaleX = chipScale; scaleY = chipScale
                            }
                            .tcGlassSurface(
                                RoundedCornerShape(11.dp), strong = true, small = true
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.InsertDriveFile, null,
                            tint = Color(0xFF6D4FE0), modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Box(
            Modifier.fillMaxWidth()
                .graphicsLayer { alpha = mockAlpha },
            contentAlignment = Alignment.Center
        ) {
            MockCard(Modifier.obFadeUp(animationsEnabled, delayMs = 120)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (complete) "Backed up to Telegram" else "Backing up to Telegram",
                        fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        color = palette.ink, modifier = Modifier.weight(1f)
                    )
                    Text("$done/3", color = palette.faint, fontSize = 13.sp)
                }
                Spacer(Modifier.height(2.dp))
                val samples = listOf(
                    Triple(Icons.Default.Image, "Trip.jpg", "2.4 MB") to
                        (Color(0xFFE2F4EA) to Color(0xFF1F9D55)),
                    Triple(Icons.Default.Description, "Notes.pdf", "310 KB") to
                        (Color(0xFFECE7FF) to Color(0xFF6D4FE0)),
                    Triple(Icons.Default.Videocam, "Clip.mp4", "48 MB") to
                        (Color(0xFFFFE9E3) to Color(0xFFEE6C4D))
                )
                samples.forEachIndexed { index, (sample, tile) ->
                    val (icon, name, size) = sample
                    val isDone = index < done
                    val isActive = index == active
                    Column {
                        MockRow(
                            icon, tile.first, tile.second, name, size,
                            progress = if (isActive) activeProgress else null,
                            iconScale = if (isActive) 1.07f else 1f
                        ) {
                            when {
                                isDone -> {
                                    val pop = if (animationsEnabled) {
                                        progressBetween(
                                            t, starts[index] + 1000,
                                            starts[index] + 1380
                                        )
                                    } else 1f
                                    val tickScale = keyframe(
                                        pop,
                                        listOf(0f to 0.3f, 0.6f to 1.28f, 1f to 1f)
                                    )
                                    Box(
                                        Modifier.size(23.dp).graphicsLayer {
                                            alpha = pop
                                            scaleX = tickScale; scaleY = tickScale
                                        }.clip(CircleShape)
                                            .background(TcGreen),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Default.Check, null, tint = Color.White,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }
                                isActive -> Text(
                                    "${(activeProgress * 100).toInt()}%",
                                    color = palette.ink, fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                else -> Text(
                                    "Waiting", color = palette.faint, fontSize = 12.5.sp
                                )
                            }
                        }
                    }
                }
            }
        }
        OnboardingText(
            heading = "Your Telegram,\nnow a cloud drive.",
            body = "Room for files of every size. Photos, videos and documents " +
                "stay inside your own Telegram account.",
            animationsEnabled = animationsEnabled
        )
    }
}

// ------------------------------------------------------- page 2: search

@Composable
private fun SearchPage(animationsEnabled: Boolean) {
    val context = LocalContext.current
    val palette = tcCurrentPalette()
    val t = rememberLoopElapsed(animationsEnabled, periodMs = 5600, endValue = 4200)
    // 0 skeleton+placeholder, 1 typing, 2 results (All), 3 matched (Photos)
    val phase = when {
        t < 700 -> 0
        t < 1900 -> 1
        t < 3400 -> 2
        t < 5200 -> 3
        else -> 0
    }
    var manualChip by remember { mutableStateOf<Int?>(null) }
    val effectivePhase = when (manualChip) {
        null -> phase
        1 -> 3
        else -> 2
    }
    val query = when (effectivePhase) {
        0 -> "Search everything"
        1 -> "holiday".take(((t - 700) / 165).coerceIn(0, 7))
        else -> "holiday"
    }
    val chipsVisible = effectivePhase >= 2
    val matchAlpha by animateFloatAsState(
        if (effectivePhase == 3) 1f else 0f,
        tween(if (animationsEnabled) 400 else 0, easing = TcEase),
        label = "obMatchAlpha"
    )
    val caretOn = animationsEnabled && phase == 1 && (t / 500) % 2 == 0

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(bottom = 116.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(24.dp))
        Row(
            Modifier.obFadeUp(animationsEnabled, delayMs = 0)
                .widthIn(max = 272.dp).fillMaxWidth(0.86f).height(52.dp)
                .tcGlassSurface(CircleShape, strong = true, pressed = true, small = true)
                .padding(horizontal = 17.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Search, null,
                tint = if (palette.dark) palette.muted else Color(0xFF2C3642),
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(10.dp))
            Text(
                query + if (caretOn) "|" else "",
                color = if (effectivePhase == 0) palette.faint else palette.ink,
                fontSize = 15.5.sp, fontWeight = FontWeight.Medium, maxLines = 1
            )
        }
        Spacer(Modifier.height(11.dp))
        // UI file #obChips opacity/transform .35s --ease,
        // translateY 5px while off, on top of its fadeup entrance.
        val chipsAlpha by animateFloatAsState(
            if (chipsVisible) 1f else 0f,
            tween(if (animationsEnabled) 350 else 0, easing = TcEase),
            label = "obChipsAlpha"
        )
        val chipsShift by animateFloatAsState(
            if (chipsVisible) 0f else 5f,
            tween(if (animationsEnabled) 350 else 0, easing = TcEase),
            label = "obChipsShift"
        )
        Box(
            Modifier.obFadeUp(animationsEnabled, delayMs = 70)
                .widthIn(max = 272.dp).fillMaxWidth(0.86f)
                .graphicsLayer {
                    alpha = chipsAlpha
                    translationY = chipsShift.dp.toPx()
                }
        ) {
            TcEqualPillGroup(
                labels = listOf("All", "Photos", "Docs", "Videos"),
                selectedIndex = manualChip ?: if (effectivePhase == 3) 1 else 0,
                onSelect = {
                    manualChip = it
                    Toast.makeText(
                        context,
                        listOf("All", "Photos", "Docs", "Videos")[it],
                        Toast.LENGTH_SHORT
                    ).show()
                },
                modifier = Modifier.fillMaxWidth(),
                height = 36.dp, gap = 6.dp, fontSize = 13, fontSizeSp = 13.5f,
                enabled = chipsVisible
            )
        }
        Spacer(Modifier.height(11.dp))
        MockCard(Modifier.obFadeUp(animationsEnabled, delayMs = 120)) {
            val skeleton = effectivePhase < 2
            MockRow(
                Icons.Default.Folder, Color(0xFFFDF0D2), Color(0xFFD99A16),
                "Holiday 2024", "Folder · 128 items",
                alpha = if (effectivePhase == 3) 0.38f else 1f,
                skeleton = skeleton, highlight = if (skeleton) null else "holiday"
            )
            MockRow(
                Icons.Default.Image, Color(0xFFF2708A), Color.White,
                "holiday_beach.jpg", "Photo · 3.1 MB",
                alpha = 1f, skeleton = skeleton,
                highlight = if (skeleton) null else "holiday"
            )
            MockRow(
                Icons.Default.Description, Color(0xFFECE7FF), Color(0xFF6D4FE0),
                "holiday_tickets.pdf", "PDF · 420 KB",
                alpha = if (effectivePhase == 3) 0.38f else 1f,
                skeleton = skeleton, highlight = if (skeleton) null else "holiday"
            )
            MockRow(
                Icons.Default.PlayArrow, Color(0xFFC9D2DC), Color.White,
                "Holiday reel.mp4", "Video · 64 MB",
                alpha = if (effectivePhase == 3) 0.38f else 1f,
                skeleton = skeleton, highlight = if (skeleton) null else "holiday"
            )
            Text(
                "1 photo matches \u201Choliday\u201D",
                color = palette.muted, fontSize = 14.5.sp,
                modifier = Modifier.padding(top = 5.dp, bottom = 3.dp)
                    .graphicsLayer {
                        // .matchline opacity .4s --ease (animated
                        // below via matchAlpha).
                        alpha = matchAlpha
                    }
            )
        }
        Box(Modifier.fillMaxWidth()) {
            Column {
                OnboardingText(
                    heading = "Everything,\nin its place.",
                    body = "Smart folders and instant search keep every file " +
                        "on your phone easy to find.",
                    animationsEnabled = animationsEnabled
                )
            }
        }
    }
}

// ------------------------------------------- page 3: every file, one cloud

private data class OrbitTile(
    val label: String, val icon: ImageVector, val color: Color, val iconSize: Int = 33
)

@Composable
private fun FileTypesPage(animationsEnabled: Boolean) {
    val palette = tcCurrentPalette()
    val popElapsed = rememberOnceElapsed(animationsEnabled, capMs = 1400)
    val loopElapsed = rememberLoopElapsed(animationsEnabled, periodMs = 4600, endValue = 2600)
    val tiles = listOf(
        OrbitTile("Photos", Icons.Default.Image, Color(0xFF1F9D55)),
        OrbitTile("Videos", Icons.Default.Videocam, Color(0xFF6D4FE0)),
        OrbitTile("Documents", Icons.Default.Description, Color(0xFFEE4440)),
        OrbitTile("APK", Icons.Default.Android, Color(0xFF2E8B3E), iconSize = 36),
        OrbitTile("ZIP", Icons.Default.Archive, Color(0xFFB07A1F)),
        OrbitTile("Music", Icons.Default.MusicNote, Color(0xFF0EA393))
    )

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(bottom = 116.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val stageSize = minOf(300.dp, maxWidth)
            val scale = stageSize / 300.dp
            Box(Modifier.size(stageSize)) {
                Box(
                    Modifier.size(300.dp).graphicsLayer {
                        scaleX = scale; scaleY = scale
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                    }
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val centre = Offset(150.dp.toPx(), 150.dp.toPx())
                        // Dashed orbit ring through the tile centres.
                        drawCircle(
                            color = if (palette.dark) {
                                Color.White.copy(alpha = 0.30f)
                            } else Color(0xFF5A697A).copy(alpha = 0.38f),
                            radius = 108.dp.toPx(), center = centre,
                            style = Stroke(
                                width = 1.5.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(
                                    floatArrayOf(6.dp.toPx(), 6.dp.toPx())
                                )
                            )
                        )
                        // Connector lines draw in clockwise, hold, fade.
                        tiles.forEachIndexed { index, _ ->
                            val angle = (-90 + index * 60) * PI / 180.0
                            val end = Offset(
                                centre.x + (108 * cos(angle)).toFloat().dp.toPx(),
                                centre.y + (108 * sin(angle)).toFloat().dp.toPx()
                            )
                            val local = loopElapsed - (150 + index * 250)
                            // orbitline 4.6s --ease: drawn by 18%
                            // (828ms), held, faded by 94%.
                            val drawProgress = TcEase.transform(
                                progressBetween(local, 0, 828)
                            )
                            val fade = if (local > 3950) {
                                1f - progressBetween(local, 3950, 4600)
                            } else 1f
                            if (drawProgress > 0f) {
                                drawLine(
                                    color = (if (palette.dark) palette.faint else Color(0xFF93A2B1)).copy(alpha = fade),
                                    start = centre,
                                    end = Offset(
                                        centre.x + (end.x - centre.x) * drawProgress,
                                        centre.y + (end.y - centre.y) * drawProgress
                                    ),
                                    strokeWidth = 2.2.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                            }
                        }
                    }
                    // Centre logo.
                    val hubProgress = progressBetween(popElapsed, 0, 450)
                    TeleCloudLogo(
                        Modifier.align(Alignment.Center).size(80.dp).graphicsLayer {
                            alpha = hubProgress
                            val s = 0.7f + 0.3f * hubProgress
                            scaleX = s; scaleY = s
                        }
                    )
                    // Six tiles on the orbit, clockwise from the top.
                    tiles.forEachIndexed { index, tile ->
                        val angle = (-90 + index * 60) * PI / 180.0
                        val centreX = 150 + 108 * cos(angle)
                        val centreY = 150 + 108 * sin(angle)
                        val pop = progressBetween(popElapsed, 100 + index * 100, 600 + index * 100)
                        val popScale = keyframe(
                            pop, listOf(0f to 0.55f, 0.6f to 1.08f, 1f to 1f)
                        )
                        val starLocal = (loopElapsed - (450 + index * 250) + 4600) % 4600
                        val starFraction = starLocal / 4600f
                        val starScale = keyframe(
                            starFraction,
                            listOf(
                                0f to 0f, 0.07f to 1.22f, 0.11f to 1f,
                                0.86f to 1f, 0.93f to 0f, 1f to 0f
                            )
                        )
                        val starAlpha = if (animationsEnabled) {
                            keyframe(
                                starFraction,
                                listOf(0f to 0f, 0.07f to 1f, 0.86f to 1f, 0.93f to 0f, 1f to 0f)
                            )
                        } else 1f
                        Box(
                            Modifier.offset(
                                x = (centreX - 37).dp, y = (centreY - 37).dp
                            ).size(74.dp).graphicsLayer {
                                alpha = pop
                                scaleX = popScale; scaleY = popScale
                            }
                        ) {
                            Box(
                                Modifier.fillMaxSize()
                                    .tcGlassSurface(
                                        RoundedCornerShape(TcTileRadius), strong = true
                                    )
                                    .padding(bottom = 15.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    tile.icon, null, tint = tile.color,
                                    modifier = Modifier.size(tile.iconSize.dp)
                                )
                            }
                            Text(
                                tile.label, fontSize = 12.sp, color = palette.muted,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.align(Alignment.BottomCenter)
                                    .padding(bottom = 7.dp)
                            )
                            Box(
                                Modifier.align(Alignment.TopEnd)
                                    .offset(x = 9.dp, y = (-9).dp)
                                    .size(27.dp).graphicsLayer {
                                        alpha = starAlpha
                                        val s = if (animationsEnabled) starScale else 1f
                                        scaleX = s; scaleY = s
                                        rotationZ = (1f - s) * -30f
                                    }
                                    .clip(CircleShape).background(TcSelectedNow),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.Star, null, tint = TcStarGold,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        OnboardingText(
            heading = "Every file,\none cloud.",
            body = "Photos, videos, music and documents stay in step, " +
                "share anything, it travels with you.",
            animationsEnabled = animationsEnabled,
            headingTop = 0
        )
    }
}

// ------------------------------------------------------ page 4: private

@Composable
private fun PrivatePage(animationsEnabled: Boolean) {
    val palette = tcCurrentPalette()
    val elapsed = rememberOnceElapsed(animationsEnabled, capMs = 4200)
    val loopElapsed = rememberLoopElapsed(animationsEnabled, periodMs = 2600, endValue = 0)
    // UI file shielddraw .95s --ease (fill from 55%), tickdraw
    // .4s --ease delayed .55s: ease the linear clock progress.
    val shieldProgress = TcEase.transform(progressBetween(elapsed, 0, 950))
    val fillProgress = TcEase.transform(progressBetween(elapsed, 520, 950))
    val tickProgress = TcEase.transform(progressBetween(elapsed, 550, 950))
    val pulseFraction = if (elapsed > 1150) loopElapsed / 2600f else 0f
    val pulseAlpha = if (elapsed > 1150 && animationsEnabled) {
        keyframe(pulseFraction, listOf(0f to 0.55f, 0.7f to 0f, 1f to 0f))
    } else 0f
    val pulseScale = keyframe(pulseFraction, listOf(0f to 0.92f, 0.7f to 1.28f, 1f to 1.28f))

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(bottom = 116.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(14.dp))
        Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(116.dp)
                    .tcGlassSurface(
                        CircleShape,
                        fillColors = listOf(palette.glassSoft, palette.glassSoft),
                        borderColor = palette.glassLine
                    )
            )
            Box(
                Modifier.size(116.dp).graphicsLayer {
                    alpha = pulseAlpha
                    scaleX = pulseScale; scaleY = pulseScale
                }.border(
                    2.dp, palette.ink.copy(alpha = 0.16f), CircleShape
                )
            )
            Canvas(Modifier.size(98.dp)) {
                val sx = size.width / 48f
                val sy = size.height / 48f
                fun point(x: Float, y: Float) = Offset(x * sx, y * sy)
                val shield = Path().apply {
                    moveTo(24f * sx, 3.5f * sy)
                    lineTo(41f * sx, 9.5f * sy)
                    lineTo(41f * sx, 22.5f * sy)
                    cubicTo(
                        41f * sx, 33f * sy, 34f * sx, 41f * sy,
                        24f * sx, 45.5f * sy
                    )
                    cubicTo(
                        14f * sx, 41f * sy, 7f * sx, 33f * sy,
                        7f * sx, 22.5f * sy
                    )
                    lineTo(7f * sx, 9.5f * sy)
                    close()
                }
                if (fillProgress > 0f) {
                    drawPath(shield, color = palette.ink.copy(alpha = fillProgress))
                }
                val measure = PathMeasure().apply { setPath(shield, false) }
                val segment = Path()
                measure.getSegment(
                    0f, measure.length * shieldProgress, segment, true
                )
                drawPath(
                    segment, color = palette.ink,
                    style = Stroke(
                        width = 2f * sx, cap = StrokeCap.Round, join = StrokeJoin.Round
                    )
                )
                if (tickProgress > 0f) {
                    val tick = Path().apply {
                        moveTo(15.5f * sx, 24f * sy)
                        lineTo(21.5f * sx, 30f * sy)
                        lineTo(33f * sx, 17.5f * sy)
                    }
                    val tickMeasure = PathMeasure().apply { setPath(tick, false) }
                    val tickSegment = Path()
                    tickMeasure.getSegment(
                        0f, tickMeasure.length * tickProgress, tickSegment, true
                    )
                    drawPath(
                        tickSegment, color = palette.onInk,
                        style = Stroke(
                            width = 4f * sx, cap = StrokeCap.Round, join = StrokeJoin.Round
                        )
                    )
                }
            }
        }
        Spacer(Modifier.height(34.dp))
        val benefits = listOf(
            "Files of any size, no storage cap",
            "Stored in your own Telegram",
            "Telegram sign-in, no extra password",
            "Nothing kept on our servers"
        )
        Column(
            Modifier.width(IntrinsicSize.Max),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            benefits.forEachIndexed { index, text ->
                // UI file .benefit fadeup .45s --ease, delays
                // .62/.78/.94/1.1s, translateY 14px.
                val progress = TcEase.transform(
                    progressBetween(elapsed, 620 + index * 160, 1070 + index * 160)
                )
                Row(
                    Modifier.fillMaxWidth().height(40.dp)
                        .graphicsLayer {
                            alpha = progress
                            translationY = (1f - progress) * 14.dp.toPx()
                        }
                        .tcGlassSurface(CircleShape, strong = true, small = true)
                        .padding(start = 10.dp, end = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(22.dp).clip(CircleShape).background(TcGreen),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Check, null, tint = Color.White,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                        color = palette.ink, maxLines = 1
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth()) {
            Column {
                OnboardingText(
                    heading = "Private\nby design.",
                    body = "Your files stay in your Telegram account, not on " +
                        "our servers, the keys stay with you.",
                    animationsEnabled = animationsEnabled,
                    headingTop = 38
                )
            }
        }
    }
}

// ------------------------------------------------- permission primer

@Composable
private fun PermissionPrimerPage(animationsEnabled: Boolean) {
    val t = rememberLoopElapsed(animationsEnabled, periodMs = 4400, endValue = 2200)

    fun cardPhase(delayMs: Int): Triple<Float, Float, Float> {
        if (!animationsEnabled) return Triple(1f, 0f, 1f)
        val local = (t - delayMs + 4400) % 4400
        val f = local / 4400f
        val alpha = keyframe(
            f, listOf(0f to 0f, 0.16f to 1f, 0.74f to 1f, 0.90f to 0f, 1f to 0f)
        )
        val y = keyframe(
            f, listOf(0f to 54f, 0.16f to 0f, 0.44f to -6f, 0.74f to 0f, 0.90f to 52f, 1f to 52f)
        )
        val scale = keyframe(
            f, listOf(0f to 0.84f, 0.16f to 1f, 0.74f to 1f, 0.90f to 0.86f, 1f to 0.86f)
        )
        return Triple(alpha, y, scale)
    }

    val lockFraction = t / 4400f
    val lockGreen = if (!animationsEnabled) 1f else keyframe(
        lockFraction,
        listOf(0f to 0f, 0.08f to 0f, 0.20f to 1f, 0.78f to 1f, 0.90f to 0f, 1f to 0f)
    )
    val labelAlpha = if (!animationsEnabled) 1f else keyframe(
        lockFraction,
        listOf(0f to 0.35f, 0.10f to 0.35f, 0.24f to 1f, 0.80f to 1f, 0.92f to 0.35f, 1f to 0.35f)
    )

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(bottom = 104.dp)
    ) {
        Spacer(Modifier.height(52.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(width = 252.dp, height = 212.dp)
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val shrink = 24.dp.roundToPx()
                        layout(placeable.width, (placeable.height - shrink).coerceAtLeast(0)) {
                            placeable.placeRelative(0, 0)
                        }
                    }
                    .graphicsLayer {
                        scaleX = 0.88f; scaleY = 0.88f
                        transformOrigin =
                            androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
                    }
            ) {
                // Folder back and tab.
                Box(
                    Modifier.offset(x = 2.dp, y = 34.dp).size(width = 92.dp, height = 30.dp)
                        .clip(RoundedCornerShape(topStart = 15.dp, topEnd = 20.dp))
                        .background(TcFolderYellow)
                )
                Box(
                    Modifier.offset(y = 52.dp).fillMaxWidth().height(160.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(TcFolderYellow)
                )
                // Cards popping out of the folder.
                val photo = cardPhase(150)
                Box(
                    Modifier.offset(x = 24.dp, y = 8.dp).size(width = 72.dp, height = 86.dp)
                        .graphicsLayer {
                            alpha = photo.first
                            translationY = photo.second.dp.toPx()
                            scaleX = photo.third; scaleY = photo.third
                            rotationZ = -7f
                        }
                        .clip(RoundedCornerShape(17.dp))
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xFFFF9A5C), Color(0xFFF2708A), Color(0xFF4A3A8C))
                            )
                        )
                ) {
                    Box(
                        Modifier.align(Alignment.Center).offset(y = 8.dp)
                            .size(26.dp).clip(CircleShape)
                            .background(Color(0xFFFFE9B8))
                    )
                }
                val video = cardPhase(320)
                Box(
                    Modifier.offset(x = 90.dp, y = (-6).dp).size(width = 72.dp, height = 86.dp)
                        .graphicsLayer {
                            alpha = video.first
                            translationY = video.second.dp.toPx()
                            scaleX = video.third; scaleY = video.third
                        }
                        .clip(RoundedCornerShape(17.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF262C34), Color(0xFF12171B))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.PlayArrow, null, tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                val doc = cardPhase(490)
                Column(
                    Modifier.offset(x = 156.dp, y = 10.dp).size(width = 72.dp, height = 86.dp)
                        .graphicsLayer {
                            alpha = doc.first
                            translationY = doc.second.dp.toPx()
                            scaleX = doc.third; scaleY = doc.third
                            rotationZ = 7f
                        }
                        .tcGlassSurface(RoundedCornerShape(17.dp), strong = true)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        Modifier.size(20.dp).clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFFDDD3FF))
                    )
                    repeat(3) { line ->
                        Box(
                            Modifier.fillMaxWidth(if (line == 1) 0.62f else 0.88f)
                                .height(5.dp).clip(CircleShape)
                                .background(Color(0xFFD5DDE6))
                        )
                    }
                }
                // Folder front with label.
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(122.dp)
                        .tcGlassSurface(
                            RoundedCornerShape(26.dp),
                            fillColors = listOf(
                                Color(0xFFFFD166).copy(alpha = 0.92f),
                                Color(0xFFF3B539).copy(alpha = 0.88f)
                            ),
                            borderColor = Color.White.copy(alpha = 0.55f)
                        )
                ) {
                    Column(
                        Modifier.align(Alignment.BottomStart)
                            .padding(start = 19.dp, bottom = 17.dp)
                            .graphicsLayer { alpha = labelAlpha }
                    ) {
                        Text(
                            "Your files", fontSize = 16.5.sp,
                            fontWeight = FontWeight.Bold, color = Color(0xFF5C4303)
                        )
                        Text(
                            "Photos · Videos · Docs", fontSize = 13.sp,
                            color = Color(0xFF7A5A10)
                        )
                    }
                }
                // Lock badge: dark, then green while cards are out.
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .offset(x = 17.dp, y = 2.dp)
                        .size(55.dp).graphicsLayer {
                            val s = 0.88f + 0.12f * lockGreen
                            scaleX = s; scaleY = s
                        }
                        .clip(CircleShape)
                        .background(lerp(Color(0xFF20252B), TcGreen, lockGreen)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (lockGreen > 0.5f) Icons.Default.LockOpen else Icons.Default.Lock,
                        null, tint = Color.White, modifier = Modifier.size(26.dp)
                    )
                }
            }
        }
        OnboardingText(
            heading = "One last\nthing.",
            body = "To show and organise your photos, videos and files, " +
                "TeleCloud needs access to your storage. You can change " +
                "this anytime in Settings.",
            animationsEnabled = animationsEnabled,
            headingTop = 72,
            primerStyle = true
        )
    }
}

/**
 * Primer Allow pill per the UI file final: full width, 52dp high
 * with a 36dp white badge, text and badge centred as
 * one group with an 18dp gap, press scale .975 with the badge
 * nudging right, fadeup entrance at .26s.
 */
@Composable
private fun PrimerAllowPill(
    animationsEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = tcCurrentPalette()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var entered by remember { mutableStateOf(!animationsEnabled) }
    LaunchedEffect(Unit) { entered = true }
    val entrance by animateFloatAsState(
        if (entered) 1f else 0f,
        tween(if (animationsEnabled) 380 else 0, delayMillis = 260, easing = TcEase),
        label = "primerAllowEntrance"
    )
    val scale by animateFloatAsState(
        if (pressed && animationsEnabled) 0.975f else 1f,
        tween(if (animationsEnabled) 160 else 0, easing = TcEase),
        label = "primerAllowScale"
    )
    val badgeShift by androidx.compose.animation.core.animateDpAsState(
        if (pressed && animationsEnabled) 3.dp else 0.dp,
        tween(if (animationsEnabled) 180 else 0, easing = TcEase),
        label = "primerAllowBadge"
    )
    Box(
        modifier.heightIn(min = 52.dp)
            .tcGlassSurface(CircleShape, pressed = pressed, darkSurface = true, small = true)
            .graphicsLayer {
                alpha = entrance
                translationY = (1f - entrance) * 14.dp.toPx()
                scaleX = scale; scaleY = scale
            }
            .clickable(interactionSource = interaction, indication = null) { onClick() }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                "Allow access",
                color = palette.selectedFg, fontSize = 16.5.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1
            )
            Spacer(Modifier.width(18.dp))
            Box(
                Modifier.offset(x = badgeShift).size(36.dp).clip(CircleShape)
                    .background(palette.selectedBadge),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.ArrowForward, null,
                    tint = palette.selectedBadgeFg, modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
