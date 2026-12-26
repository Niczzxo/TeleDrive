package app.telecloud.cloud

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * True backdrop blur for floating in-window surfaces (bottom nav,
 * bottom sheet, mini player, toast), matching the UI file FINAL
 * cascade: only floating layers blur, at blur 14px saturate 1.5
 * (HTML 2580-2591); in-flow cards/rows keep the glass fill with no
 * blur layer, exactly like the HTML. Blur is over the real content
 * scrolling underneath, not a copy of the background.
 *
 * How it works, API 31+ only:
 * 1. [TcBackdropProvider] holds one [TcBackdropState] for the window.
 * 2. [tcBackdropSource] on the screen content container records that
 *    content into a [GraphicsLayer] each time it draws, then draws the
 *    layer in place, so the screen looks exactly as before.
 * 3. [TcBackdropBlurLayer] in the nav crops the recorded content at the
 *    nav position into a small half-resolution layer, applies a
 *    RenderEffect blur plus saturation chain to that layer only, draws
 *    it scaled back up clipped to the nav shape, then paints the glass
 *    fill over it. Nav icons and text are later siblings, never blurred.
 *
 * Performance guard: the blurred layer is recorded at half resolution
 * (a quarter of the pixels). While the source is redrawing continuously
 * at a fast rate (fast scroll or a screen transition) the backdrop
 * snapshot refreshes at most every 33ms instead of every frame, with a
 * catch-up refresh about 48ms after redraws stop so it never stays
 * stale. With animations off the radius is halved, the snapshot scale
 * drops to 0.35 and refreshes cap at every 50ms. When the keyboard
 * hides the nav it leaves composition and no blur work runs at all.
 *
 * Below API 31, or when no provider/source is wired yet, the layer
 * falls back to [TcFrostedBackdropLayer] with the near-opaque
 * [fallbackFillColors], the UI file no-blur fallback look, and the
 * source modifier records nothing, so there is no extra draw cost.
 */
class TcBackdropState {
    internal var sourceLayer: GraphicsLayer? = null
    internal var sourcePosition: Offset = Offset.Zero

    /** Incremented on every source draw; read only in the draw phase. */
    internal val frame = mutableLongStateOf(0L)

    /** Bumped shortly after source redraws stop, for a final refresh. */
    internal val refreshTick = mutableLongStateOf(0L)

    private var lastRecordAtMs = 0L
    private var recordIntervalEmaMs = 100f

    internal fun noteSourceDraw(nowMs: Long) {
        if (lastRecordAtMs != 0L) {
            val interval = (nowMs - lastRecordAtMs).toFloat().coerceIn(1f, 250f)
            recordIntervalEmaMs = recordIntervalEmaMs * 0.7f + interval * 0.3f
        }
        lastRecordAtMs = nowMs
    }

    /** True while content is redrawing continuously at a fast rate. */
    internal val fastRedraw: Boolean
        get() = recordIntervalEmaMs < 14f &&
            System.currentTimeMillis() - lastRecordAtMs < 60L
}

val LocalTcBackdropState = compositionLocalOf<TcBackdropState?> { null }

/** Provides the shared backdrop state. Wrap the whole window content,
 *  including the floating nav, so both sides see the same state. */
@Composable
fun TcBackdropProvider(content: @Composable () -> Unit) {
    val state = remember { TcBackdropState() }
    CompositionLocalProvider(LocalTcBackdropState provides state, content = content)
}

/**
 * Marks the screen content container as the backdrop source. Apply it
 * to the container that holds the scrolling screens, not to a container
 * that also holds the nav, or the nav would blur a copy of itself.
 * No-op below API 31 or without a [TcBackdropProvider] above it.
 */
@Composable
fun Modifier.tcBackdropSource(): Modifier {
    val state = LocalTcBackdropState.current
    val layer = rememberGraphicsLayer()
    if (state == null || Build.VERSION.SDK_INT < 31) return this
    return this
        .onGloballyPositioned { state.sourcePosition = it.positionInRoot() }
        .drawWithContent {
            state.sourceLayer = layer
            layer.record(
                this,
                layoutDirection,
                IntSize(
                    size.width.toInt().coerceAtLeast(1),
                    size.height.toInt().coerceAtLeast(1)
                )
            ) {
                this@drawWithContent.drawContent()
            }
            drawLayer(layer)
            state.noteSourceDraw(System.currentTimeMillis())
            // Draw-phase snapshot write: invalidates only the backdrop
            // layer draw, never recomposition. The backdrop therefore
            // trails the content by one frame, which the blur hides.
            state.frame.longValue++
        }
}

private class TcBackdropDrawHolder {
    var hasRecorded = false
    var lastRecordAtMs = 0L
    var lastTick = -1L
    var lastPosition: Offset? = null
}

@RequiresApi(31)
private fun tcBlurSaturateEffect(radiusPx: Float, saturation: Float): RenderEffect {
    val blur = AndroidRenderEffect.createBlurEffect(
        radiusPx.coerceAtLeast(0.1f),
        radiusPx.coerceAtLeast(0.1f),
        Shader.TileMode.CLAMP
    )
    if (saturation == 1f) return blur.asComposeRenderEffect()
    val matrix = ColorMatrix().apply { setSaturation(saturation) }
    val saturate = AndroidRenderEffect.createColorFilterEffect(
        ColorMatrixColorFilter(matrix)
    )
    // Chain applies the inner effect first: blur, then saturation,
    // like the UI file backdrop-filter order.
    return AndroidRenderEffect.createChainEffect(saturate, blur)
        .asComposeRenderEffect()
}

/**
 * Background-only true backdrop blur layer for a floating surface.
 * Put it as the first child of the surface box, sized with
 * matchParentSize, and draw text and icons as later siblings.
 * [fillColors] is the translucent glass fill painted over the blurred
 * content; [fallbackFillColors] is the near-opaque fill used when no
 * true blur is available (below API 31 or source not wired).
 */
@Composable
fun TcBackdropBlurLayer(
    shape: Shape,
    fillColors: List<Color>,
    fallbackFillColors: List<Color>,
    modifier: Modifier = Modifier,
    blurRadius: Dp = 14.dp,
    saturation: Float = 1.5f,
    dark: Boolean? = null
) {
    val state = LocalTcBackdropState.current
    val animationsEnabled = LocalTcAnimationsEnabled.current
    val density = LocalDensity.current
    val backdropLayer = rememberGraphicsLayer()
    val holder = remember { TcBackdropDrawHolder() }
    var position by remember { mutableStateOf(Offset.Zero) }

    // Catch-up: once source redraws stop, force one final backdrop
    // refresh so a throttled snapshot never stays behind the content.
    LaunchedEffect(state) {
        if (state != null) {
            snapshotFlow { state.frame.longValue }.collectLatest {
                delay(48)
                state.refreshTick.longValue++
            }
        }
    }

    val snapshotScale = if (animationsEnabled) 0.5f else 0.35f
    val radiusPx = with(density) { blurRadius.toPx() } *
        if (animationsEnabled) 1f else 0.5f
    val effect = remember(radiusPx, saturation, snapshotScale) {
        if (Build.VERSION.SDK_INT >= 31) {
            tcBlurSaturateEffect(radiusPx * snapshotScale, saturation)
        } else {
            null
        }
    }

    if (state == null || Build.VERSION.SDK_INT < 31) {
        TcFrostedBackdropLayer(
            shape = shape,
            fillColors = fallbackFillColors,
            modifier = modifier,
            dark = dark
        )
        return
    }

    Box(
        modifier
            .onGloballyPositioned { position = it.positionInRoot() }
            .drawWithContent {
                // Read in the draw phase only: a new source frame or a
                // catch-up tick redraws this layer without recomposing.
                state.frame.longValue
                val tick = state.refreshTick.longValue
                val now = System.currentTimeMillis()
                val minIntervalMs = when {
                    !animationsEnabled -> 50L
                    state.fastRedraw -> 33L
                    else -> 0L
                }
                val source = state.sourceLayer
                val shouldRecord = source != null && (
                    !holder.hasRecorded ||
                        tick != holder.lastTick ||
                        holder.lastPosition != position ||
                        now - holder.lastRecordAtMs >= minIntervalMs
                    )
                val outline = shape.createOutline(size, layoutDirection, this)
                val clip = Path().apply {
                    when (outline) {
                        is androidx.compose.ui.graphics.Outline.Rounded -> addRoundRect(outline.roundRect)
                        is androidx.compose.ui.graphics.Outline.Rectangle -> addRect(outline.rect)
                        is androidx.compose.ui.graphics.Outline.Generic -> addPath(outline.path)
                    }
                }
                clipPath(clip) {
                    if (source != null && shouldRecord) {
                        val offset = position - state.sourcePosition
                        backdropLayer.record(
                            this,
                            layoutDirection,
                            IntSize(
                                (size.width * snapshotScale).toInt().coerceAtLeast(1),
                                (size.height * snapshotScale).toInt().coerceAtLeast(1)
                            )
                        ) {
                            withTransform({
                                scale(snapshotScale, snapshotScale, Offset.Zero)
                                translate(-offset.x, -offset.y)
                            }) {
                                drawLayer(source)
                            }
                        }
                        backdropLayer.renderEffect = effect
                        holder.hasRecorded = true
                        holder.lastRecordAtMs = now
                        holder.lastTick = tick
                        holder.lastPosition = position
                    }
                    if (holder.hasRecorded) {
                        withTransform({
                            scale(1f / snapshotScale, 1f / snapshotScale, Offset.Zero)
                        }) {
                            drawLayer(backdropLayer)
                        }
                    }
                    drawRect(
                        brush = Brush.linearGradient(
                            fillColors,
                            start = Offset.Zero,
                            end = Offset(size.width, size.height)
                        )
                    )
                }
            }
    )
}
