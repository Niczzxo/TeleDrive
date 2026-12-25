package app.telecloud.cloud

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.AudioManager
import android.media.ExifInterface
import android.media.MediaPlayer
import android.net.Uri
import android.view.View
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Simple media model for the viewers, so the coordinator can map a
 * MediaItem, a Song or a cloud file onto it without a shared model change.
 * [sizeBytes] below zero means unknown. [subtitleText] is shown as the
 * caption line when subtitles are on; leave it null for no caption line.
 */
data class ViewerMediaItem(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long = -1L,
    val isUploaded: Boolean = false,
    val subtitleText: String? = null
)

private fun viewerMetaText(item: ViewerMediaItem, index: Int, total: Int): String {
    val parts = mutableListOf<String>()
    if (item.sizeBytes >= 0) parts.add(tcFormatSize(item.sizeBytes))
    parts.add("${index + 1} of $total")
    return parts.joinToString(" · ")
}

private fun launchViewerShare(context: Context, item: ViewerMediaItem, isVideo: Boolean) {
    try {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = if (isVideo) "video/*" else "image/*"
            putExtra(Intent.EXTRA_STREAM, item.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, if (isVideo) "Share video" else "Share photo"))
    } catch (_: Exception) { }
}

private fun launchViewerOpenWith(context: Context, item: ViewerMediaItem) {
    try {
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(item.uri, "video/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(view, "Open with another app"))
    } catch (_: Exception) { }
}

private fun findActivity(context: Context): Activity? {
    var current: Context? = context
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}

/**
 * Black full-screen photo viewer: follow-finger swipe between photos,
 * pinch zoom, drag pan while zoomed, double-tap zoom, tap to hide or show
 * the chrome, and auto-hide. Bottom actions are Share plus Upload, or
 * Download when the item is already uploaded or from the cloud. A null
 * [onShare] falls back to the system share sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoViewerScreen(
    items: List<ViewerMediaItem>,
    initialIndex: Int = 0,
    onClose: () -> Unit,
    onShare: ((ViewerMediaItem) -> Unit)? = null,
    onUpload: ((ViewerMediaItem) -> Unit)? = null,
    onDownload: ((ViewerMediaItem) -> Unit)? = null,
    onDelete: ((ViewerMediaItem) -> Unit)? = null,
    onIndexChange: (Int) -> Unit = {}
) {
    val context = LocalContext.current
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            IconButton(onClick = onClose, modifier = Modifier.statusBarsPadding().padding(8.dp)) {
                Icon(Icons.Default.ArrowBack, "Back", tint = Color.White)
            }
            Text(
                "No photos to show.",
                color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.Center)
            )
        }
        return
    }

    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, items.lastIndex),
        pageCount = { items.size }
    )
    var chromeVisible by remember { mutableStateOf(true) }
    var lastInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var currentZoomed by remember { mutableStateOf(false) }

    fun interact() {
        chromeVisible = true
        lastInteraction = System.currentTimeMillis()
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            onIndexChange(page)
            lastInteraction = System.currentTimeMillis()
        }
    }
    // UI file timing: photo chrome auto-hides after 4s, video after 3s
    LaunchedEffect(chromeVisible, lastInteraction) {
        if (chromeVisible) {
            delay(4000)
            if (System.currentTimeMillis() - lastInteraction >= 3900) chromeVisible = false
        }
    }

    val currentItem = items[pagerState.currentPage.coerceIn(0, items.lastIndex)]

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !currentZoomed,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            ZoomablePhoto(
                item = items[page],
                onTap = {
                    if (chromeVisible) chromeVisible = false else interact()
                },
                onZoomChanged = { zoomed ->
                    if (page == pagerState.currentPage) currentZoomed = zoomed
                }
            )
        }

        val chromeSlidePx = with(LocalDensity.current) { 14.dp.roundToPx() }
        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(tween(250)) + slideInVertically(tween(250)) { -chromeSlidePx },
            exit = fadeOut(tween(250)) + slideOutVertically(tween(250)) { -chromeSlidePx },
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.78f),
                                Color.Black.copy(alpha = 0.38f),
                                Color.Transparent
                            )
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp)
                    .padding(top = 8.dp, bottom = 28.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        Icons.Default.ArrowBack, "Back",
                        tint = Color.White, modifier = Modifier.size(27.dp)
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        currentItem.name,
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        viewerMetaText(currentItem, pagerState.currentPage, items.size),
                        color = Color(0xFFC9C9C9),
                        fontSize = 13.5.sp,
                        maxLines = 1
                    )
                }
                var showMore by remember { mutableStateOf(false) }
                var showInfo by remember { mutableStateOf(false) }
                IconButton(onClick = { interact(); showMore = true }) {
                    Icon(
                        Icons.Default.MoreVert, "More actions",
                        tint = Color.White, modifier = Modifier.size(27.dp)
                    )
                }
                if (showMore) {
                    ModalBottomSheet(
                        onDismissRequest = { showMore = false },
                        containerColor = TcSheetNow,
                        shape = RoundedCornerShape(topStart = 29.dp, topEnd = 29.dp)
                    ) {
                        TcWindowBackdropBlur()
                        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                            Text(
                                currentItem.name, fontSize = 20.sp,
                                fontWeight = FontWeight.Bold, color = TcInkNow, maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                viewerMetaText(currentItem, pagerState.currentPage, items.size),
                                color = TcMutedNow, fontSize = 14.sp
                            )
                            Spacer(Modifier.height(10.dp))
                            ViewerMoreRow(Icons.Default.Info, "File info", viewerMetaText(currentItem, pagerState.currentPage, items.size)) {
                                showMore = false; showInfo = true
                            }
                            ViewerMoreRow(
                                if (currentItem.isUploaded) Icons.Default.CloudDownload
                                else Icons.Default.CloudUpload,
                                if (currentItem.isUploaded) "Download" else "Upload",
                                if (currentItem.isUploaded) {
                                    "Save this uploaded file to the phone"
                                } else "Upload this file to Telegram"
                            ) {
                                showMore = false
                                if (currentItem.isUploaded) onDownload?.invoke(currentItem)
                                else onUpload?.invoke(currentItem)
                            }
                            ViewerMoreRow(Icons.Default.Share, "Share", "Share this photo") {
                                showMore = false
                                if (onShare != null) onShare(currentItem)
                                else launchViewerShare(context, currentItem, isVideo = false)
                            }
                            if (onDelete != null) {
                                ViewerMoreRow(Icons.Default.Delete, "Delete", "", danger = true) {
                                    showMore = false; onDelete(currentItem)
                                }
                            }
                        }
                    }
                }
                if (showInfo) {
                    AlertDialog(
                        shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
                        onDismissRequest = { showInfo = false },
                        title = {
                            TcWindowBackdropBlur()
                            Text(currentItem.name, fontWeight = FontWeight.Bold, color = TcInkNow)
                        },
                        text = {
                            Text(
                                viewerMetaText(currentItem, pagerState.currentPage, items.size) +
                                    if (currentItem.isUploaded) " · Uploaded" else " · On this device",
                                color = TcMutedNow
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = { showInfo = false }) {
                                Text("Close", color = TcInkNow)
                            }
                        }
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(tween(250)) + slideInVertically(tween(250)) { chromeSlidePx },
            exit = fadeOut(tween(250)) + slideOutVertically(tween(250)) { chromeSlidePx },
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.40f),
                                Color.Black.copy(alpha = 0.82f)
                            )
                        )
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 34.dp)
                    .padding(top = 28.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // UI file order: Upload or Download first, then Share
                ViewerBottomAction(
                    icon = if (currentItem.isUploaded) Icons.Default.CloudDownload
                    else Icons.Default.CloudUpload,
                    label = if (currentItem.isUploaded) "Download" else "Upload",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        interact()
                        if (currentItem.isUploaded) onDownload?.invoke(currentItem)
                        else onUpload?.invoke(currentItem)
                    }
                )
                ViewerBottomAction(
                    icon = Icons.Default.Share,
                    label = "Share",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        interact()
                        if (onShare != null) onShare(currentItem)
                        else launchViewerShare(context, currentItem, isVideo = false)
                    }
                )
            }
        }
    }
}

@Composable
private fun ViewerBottomAction(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier.height(64.dp)
            .clip(RoundedCornerShape(18.dp))
            .pressScaleClick(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label, tint = Color.White, modifier = Modifier.size(28.dp))
        Spacer(Modifier.height(5.dp))
        Text(label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ViewerMoreRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().pressScaleClick(onClick = onClick)
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon, null,
            tint = if (danger) Color(0xFFB3261E) else TcInkNow,
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                color = if (danger) Color(0xFFB3261E) else TcInkNow
            )
            if (subtitle.isNotBlank()) Text(subtitle, color = TcMutedNow, fontSize = 13.sp)
        }
    }
}

@Composable
private fun ZoomablePhoto(
    item: ViewerMediaItem,
    onTap: () -> Unit,
    onZoomChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, item.uri) {
        value = withContext(Dispatchers.IO) { decodeViewerBitmap(context, item.uri) }
    }
    // Animated zoom/pan: pinch and pan snap to the finger, double-tap
    // animates to the tapped point with the UI file ease curve.
    val scaleAnim = remember(item.uri) { Animatable(1f) }
    val offsetXAnim = remember(item.uri) { Animatable(0f) }
    val offsetYAnim = remember(item.uri) { Animatable(0f) }
    val scale = scaleAnim.value
    val offset = Offset(offsetXAnim.value, offsetYAnim.value)
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    val zoomScope = rememberCoroutineScope()
    val zoomEase = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }

    fun clampedOffset(candidate: Offset, forScale: Float): Offset {
        val maxX = containerSize.width * (forScale - 1f) / 2f
        val maxY = containerSize.height * (forScale - 1f) / 2f
        return Offset(
            candidate.x.coerceIn(-maxX, maxX),
            candidate.y.coerceIn(-maxY, maxY)
        )
    }

    LaunchedEffect(scale) { onZoomChanged(scale > 1.01f) }

    Box(
        Modifier.fillMaxSize()
            .onSizeChanged { containerSize = it }
            .pointerInput(item.uri) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { tap ->
                        zoomScope.launch {
                            if (scaleAnim.value > 1.01f) {
                                launch { scaleAnim.animateTo(1f, tween(300, easing = zoomEase)) }
                                launch { offsetXAnim.animateTo(0f, tween(300, easing = zoomEase)) }
                                offsetYAnim.animateTo(0f, tween(300, easing = zoomEase))
                            } else {
                                val target = 2.5f
                                val centre = Offset(
                                    containerSize.width / 2f, containerSize.height / 2f
                                )
                                val targetOffset = clampedOffset(
                                    Offset(
                                        (centre.x - tap.x) * (target - 1f),
                                        (centre.y - tap.y) * (target - 1f)
                                    ),
                                    target
                                )
                                launch { scaleAnim.animateTo(target, tween(300, easing = zoomEase)) }
                                launch { offsetXAnim.animateTo(targetOffset.x, tween(300, easing = zoomEase)) }
                                offsetYAnim.animateTo(targetOffset.y, tween(300, easing = zoomEase))
                            }
                        }
                    }
                )
            }
            .pointerInput(item.uri) {
                // Manual pinch and pan so a one-finger swipe at scale 1 is
                // left unconsumed for the pager to follow the finger.
                var previousDistance = 0f
                var previousCentroid = Offset.Zero
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        when {
                            pressed.size >= 2 -> {
                                val first = pressed[0].position
                                val second = pressed[1].position
                                val centroid = Offset(
                                    (first.x + second.x) / 2f,
                                    (first.y + second.y) / 2f
                                )
                                val distance = hypot(first.x - second.x, first.y - second.y)
                                if (previousDistance > 0f && distance > 0f) {
                                    val newScale = (scaleAnim.value * distance / previousDistance)
                                        .coerceIn(1f, 4f)
                                    zoomScope.launch { scaleAnim.snapTo(newScale) }
                                    val snapped = if (newScale <= 1.01f) {
                                        Offset.Zero
                                    } else {
                                        clampedOffset(
                                            Offset(offsetXAnim.value, offsetYAnim.value) +
                                                (centroid - previousCentroid),
                                            newScale
                                        )
                                    }
                                    zoomScope.launch {
                                        offsetXAnim.snapTo(snapped.x)
                                        offsetYAnim.snapTo(snapped.y)
                                    }
                                }
                                previousDistance = distance
                                previousCentroid = centroid
                                pressed.forEach { it.consume() }
                            }
                            pressed.size == 1 && scaleAnim.value > 1.01f -> {
                                val change = pressed[0]
                                val panned = clampedOffset(
                                    Offset(offsetXAnim.value, offsetYAnim.value) +
                                        (change.position - change.previousPosition),
                                    scaleAnim.value
                                )
                                zoomScope.launch {
                                    offsetXAnim.snapTo(panned.x)
                                    offsetYAnim.snapTo(panned.y)
                                }
                                change.consume()
                                previousDistance = 0f
                            }
                            else -> previousDistance = 0f
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bmp.asImageBitmap(),
                contentDescription = item.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                }
            )
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Default.Image, null,
                    tint = Color.White.copy(alpha = 0.45f), modifier = Modifier.size(72.dp)
                )
                Spacer(Modifier.height(14.dp))
                CircularProgressIndicator(color = Color.White, modifier = Modifier.size(28.dp))
            }
        }
    }
}

private fun decodeViewerBitmap(context: Context, uri: Uri, maxDimension: Int = 2048): Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxDimension ||
            bounds.outHeight / (sample * 2) >= maxDimension
        ) {
            sample *= 2
        }
        val decoded = context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(
                input, null,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } ?: return null
        val rotation = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                when (
                    ExifInterface(input).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                    )
                ) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) {
            0f
        }
        if (rotation == 0f) {
            decoded
        } else {
            val matrix = Matrix().apply { postRotate(rotation) }
            val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (rotated !== decoded) decoded.recycle()
            rotated
        }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

/** VideoView that can be forced to fill its bounds for Fill / crop and Stretch. */
private class TcVideoView(context: Context) : VideoView(context) {
    var fillScreen: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (fillScreen) {
            setMeasuredDimension(
                View.MeasureSpec.getSize(widthMeasureSpec),
                View.MeasureSpec.getSize(heightMeasureSpec)
            )
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
}

private const val HUD_VOLUME = 0
private const val HUD_BRIGHTNESS = 1
private const val HUD_SEEK = 2

/**
 * Black full-screen video player on VideoView and MediaPlayer.
 *
 * Functional here: play and pause, seek bar, previous and next (restart and
 * jump to end when no callback is wired), rewind and forward by the
 * double-tap seek setting, tap to hide or show chrome with auto-hide,
 * horizontal drag seek, left vertical swipe brightness, right vertical
 * swipe volume, double-tap side seek, centre HUD pill, lock, repeat,
 * aspect ratio, rotate, speed and pitch, audio track Off as mute, sleep
 * timer, A-B loop, resume from [startPositionMs], auto-play next through
 * [onNext], rotate to match video, captions line from
 * [ViewerMediaItem.subtitleText], and the More, speed and subtitles sheets.
 *
 * Coordinator-owned: upload, download and subtitle file loading callbacks,
 * picture-in-picture entry (the activity must opt in and handle Home),
 * persisting the position from [onPositionChange] (called about every
 * 400 ms while composed), and keeping audio alive in the background, which
 * needs a foreground service. Quality and non-Off audio tracks are state
 * only because VideoView exposes a single stream.
 */
@Composable
fun VideoViewerScreen(
    item: ViewerMediaItem,
    index: Int = 0,
    total: Int = 1,
    settings: PlayerSettingsState = PlayerSettingsState(),
    onSettingsChange: (PlayerSettingsState) -> Unit = {},
    equalizerState: EqualizerState = EqualizerState(),
    onEqualizerStateChange: (EqualizerState) -> Unit = {},
    fileInfo: PlayerFileInfo? = null,
    startPositionMs: Long = 0L,
    onPositionChange: (Long) -> Unit = {},
    onAudioSessionId: (Int) -> Unit = {},
    onClose: () -> Unit,
    onShare: ((ViewerMediaItem) -> Unit)? = null,
    onUpload: ((ViewerMediaItem) -> Unit)? = null,
    onDownload: ((ViewerMediaItem) -> Unit)? = null,
    onOpenWithAnotherApp: ((ViewerMediaItem) -> Unit)? = null,
    onLoadSubtitleFile: (() -> Unit)? = null,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    onPictureInPicture: () -> Unit = {},
    darkTheme: Boolean = isSystemInDarkTheme()
) {
    val context = LocalContext.current
    val activity = remember(context) { findActivity(context) }
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val equalizerController = remember { EqualizerController() }

    val currentSettings by rememberUpdatedState(settings)
    val currentOnSettingsChange by rememberUpdatedState(onSettingsChange)
    val currentOnNext by rememberUpdatedState(onNext)
    val currentOnPositionChange by rememberUpdatedState(onPositionChange)
    val currentOnAudioSessionId by rememberUpdatedState(onAudioSessionId)

    var isPlaying by remember(item.uri) { mutableStateOf(false) }
    var prepared by remember(item.uri) { mutableStateOf(false) }
    var positionMs by remember(item.uri) { mutableLongStateOf(0L) }
    var durationMs by remember(item.uri) { mutableLongStateOf(0L) }
    var videoWidth by remember(item.uri) { mutableIntStateOf(0) }
    var videoHeight by remember(item.uri) { mutableIntStateOf(0) }
    var audioSessionId by remember(item.uri) { mutableIntStateOf(0) }
    var chromeVisible by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var repeat by remember { mutableStateOf(false) }
    var rotationDeg by remember { mutableIntStateOf(0) }
    var lastInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    var showMore by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var showSubtitles by remember { mutableStateOf(false) }

    var hudKind by remember { mutableIntStateOf(HUD_VOLUME) }
    var hudLabel by remember { mutableStateOf<String?>(null) }
    var hudFraction by remember { mutableStateOf<Float?>(null) }
    var hudTick by remember { mutableIntStateOf(0) }

    val videoViewHolder = remember(item.uri) { mutableStateOf<TcVideoView?>(null) }
    val mediaPlayerHolder = remember(item.uri) { mutableStateOf<MediaPlayer?>(null) }

    val originalBrightness = remember(activity) {
        activity?.window?.attributes?.screenBrightness ?: -1f
    }
    val originalOrientation = remember(activity) {
        activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    var brightness by remember {
        mutableFloatStateOf(if (originalBrightness in 0f..1f) originalBrightness else 0.5f)
    }

    fun interact() {
        if (!locked) chromeVisible = true
        lastInteraction = System.currentTimeMillis()
    }

    fun showHud(kind: Int, label: String, fraction: Float?) {
        hudKind = kind
        hudLabel = label
        hudFraction = fraction
        hudTick += 1
    }

    fun seekTo(targetMs: Long) {
        val target = targetMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        runCatching { videoViewHolder.value?.seekTo(target.toInt()) }
        positionMs = target
    }

    fun seekBy(deltaMs: Long) = seekTo(positionMs + deltaMs)

    fun togglePlay() {
        val view = videoViewHolder.value ?: return
        interact()
        if (view.isPlaying) {
            view.pause()
            isPlaying = false
        } else {
            view.start()
            isPlaying = true
        }
    }

    fun cycleRotation() {
        rotationDeg = (rotationDeg + 90) % 360
        showHud(HUD_SEEK, "Rotated $rotationDeg°", null)
        interact()
    }

    // Release effects and restore window state when the player leaves.
    DisposableEffect(Unit) {
        onDispose {
            equalizerController.release()
            activity?.let { act ->
                runCatching {
                    val attrs = act.window.attributes
                    attrs.screenBrightness = originalBrightness
                    act.window.attributes = attrs
                    act.requestedOrientation = originalOrientation
                }
            }
        }
    }
    DisposableEffect(item.uri) {
        val holder = videoViewHolder
        onDispose {
            if (!currentSettings.keepAudioInBackground) {
                runCatching { holder.value?.stopPlayback() }
            }
        }
    }

    // Position polling, A-B loop and resume reporting.
    LaunchedEffect(item.uri) {
        while (true) {
            videoViewHolder.value?.let { view ->
                runCatching {
                    positionMs = view.currentPosition.toLong()
                    if (view.duration > 0) durationMs = view.duration.toLong()
                    isPlaying = view.isPlaying
                }
            }
            val a = currentSettings.abPointAMs
            val b = currentSettings.abPointBMs
            if (a != null && b != null && positionMs >= b) seekTo(a)
            currentOnPositionChange(positionMs)
            delay(400)
        }
    }

    // Auto-hide only while playing, so a paused video keeps its controls.
    LaunchedEffect(chromeVisible, lastInteraction, isPlaying, locked, showMore) {
        if (chromeVisible && isPlaying && !locked && !showMore) {
            delay(3000)
            if (System.currentTimeMillis() - lastInteraction >= 2900) chromeVisible = false
        }
    }

    LaunchedEffect(hudTick) {
        if (hudLabel != null) {
            delay(900)
            hudLabel = null
            hudFraction = null
        }
    }

    // Sleep timer.
    LaunchedEffect(settings.sleepTimerLabel) {
        val minutes = sleepTimerMinutes(settings.sleepTimerLabel)
        if (minutes > 0) {
            delay(minutes * 60_000L)
            videoViewHolder.value?.pause()
            isPlaying = false
            chromeVisible = true
            currentOnSettingsChange(currentSettings.copy(sleepTimerLabel = "Off"))
        }
    }

    // Speed and pitch. Setting playback params can restart a paused
    // MediaPlayer on some devices, so pause again when it was paused.
    LaunchedEffect(settings.speed, settings.pitch, prepared, item.uri) {
        val player = mediaPlayerHolder.value ?: return@LaunchedEffect
        if (!prepared) return@LaunchedEffect
        val wasPlaying = runCatching { player.isPlaying }.getOrDefault(false)
        runCatching {
            player.playbackParams = player.playbackParams
                .setSpeed(settings.speed.coerceIn(0.25f, 4f))
                .setPitch(settings.pitch.coerceIn(0.5f, 2f))
        }
        if (!wasPlaying) runCatching { player.pause() }
    }

    // Audio track Off mutes; other choices keep the single VideoView stream.
    LaunchedEffect(settings.audioTrack, prepared, item.uri) {
        val player = mediaPlayerHolder.value ?: return@LaunchedEffect
        if (!prepared) return@LaunchedEffect
        val volume = if (settings.audioTrack == "Off") 0f else 1f
        runCatching { player.setVolume(volume, volume) }
    }

    LaunchedEffect(equalizerState, audioSessionId) {
        if (audioSessionId > 0) equalizerController.bind(audioSessionId, equalizerState)
    }

    val captionsOn = settings.subtitleTrack != "Off"

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val ratio = when (settings.aspectRatio) {
                "16:9" -> 16f / 9f
                "4:3" -> 4f / 3f
                "21:9" -> 21f / 9f
                "1:1" -> 1f
                else -> null
            }
            val videoModifier = if (ratio != null) {
                val width = minOf(maxWidth, maxHeight * ratio)
                Modifier.size(width, width / ratio)
            } else {
                Modifier.fillMaxSize()
            }
            key(item.uri) {
                AndroidView(
                    factory = { ctx ->
                        TcVideoView(ctx).apply {
                            fillScreen = currentSettings.aspectRatio == "Fill / crop" ||
                                currentSettings.aspectRatio == "Stretch"
                            setVideoURI(item.uri)
                            setOnPreparedListener { player ->
                                mediaPlayerHolder.value = player
                                durationMs = player.duration.toLong().coerceAtLeast(0L)
                                videoWidth = player.videoWidth
                                videoHeight = player.videoHeight
                                audioSessionId = player.audioSessionId
                                currentOnAudioSessionId(player.audioSessionId)
                                val volume =
                                    if (currentSettings.audioTrack == "Off") 0f else 1f
                                runCatching { player.setVolume(volume, volume) }
                                runCatching {
                                    player.playbackParams = player.playbackParams
                                        .setSpeed(currentSettings.speed.coerceIn(0.25f, 4f))
                                        .setPitch(currentSettings.pitch.coerceIn(0.5f, 2f))
                                }
                                if (currentSettings.resumeWhereLeftOff && startPositionMs > 0) {
                                    runCatching { seekTo(startPositionMs.toInt()) }
                                    positionMs = startPositionMs
                                }
                                if (currentSettings.rotateToMatchVideo &&
                                    player.videoWidth > 0 && player.videoHeight > 0
                                ) {
                                    activity?.requestedOrientation =
                                        if (player.videoWidth >= player.videoHeight) {
                                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                        } else {
                                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                        }
                                }
                                prepared = true
                                start()
                                isPlaying = true
                            }
                            setOnCompletionListener {
                                when {
                                    currentSettings.sleepTimerLabel == "End of current video" -> {
                                        isPlaying = false
                                        chromeVisible = true
                                        currentOnSettingsChange(
                                            currentSettings.copy(sleepTimerLabel = "Off")
                                        )
                                    }
                                    repeat -> {
                                        seekTo(0)
                                        start()
                                        isPlaying = true
                                    }
                                    currentSettings.autoPlayNext &&
                                        currentOnNext != null -> currentOnNext?.invoke()
                                    else -> {
                                        isPlaying = false
                                        chromeVisible = true
                                    }
                                }
                            }
                            setOnErrorListener { _, _, _ ->
                                isPlaying = false
                                chromeVisible = true
                                true
                            }
                            videoViewHolder.value = this
                        }
                    },
                    update = { view ->
                        view.fillScreen = settings.aspectRatio == "Fill / crop" ||
                            settings.aspectRatio == "Stretch"
                    },
                    modifier = videoModifier.graphicsLayer { rotationZ = rotationDeg.toFloat() }
                )
            }
        }

        // Gesture layer under the chrome.
        var dragMode by remember { mutableIntStateOf(0) }
        var dragStart by remember { mutableStateOf(Offset.Zero) }
        var dragAccumulated by remember { mutableStateOf(Offset.Zero) }
        var dragStartPositionMs by remember { mutableLongStateOf(0L) }
        var dragStartBrightness by remember { mutableFloatStateOf(0.5f) }
        var dragStartVolume by remember { mutableFloatStateOf(0.5f) }
        var pendingSeekMs by remember { mutableLongStateOf(0L) }

        Box(
            Modifier.fillMaxSize()
                .pointerInput(locked, settings.doubleTapSeekSeconds) {
                    detectTapGestures(
                        onTap = {
                            if (!locked) {
                                if (chromeVisible) chromeVisible = false else interact()
                            }
                        },
                        onDoubleTap = { tapOffset ->
                            if (!locked) {
                                val seekMs = settings.doubleTapSeekSeconds * 1000L
                                when {
                                    tapOffset.x < size.width * 0.4f -> {
                                        seekBy(-seekMs)
                                        showHud(
                                            HUD_SEEK,
                                            "-${settings.doubleTapSeekSeconds}s",
                                            if (durationMs > 0) {
                                                positionMs.toFloat() / durationMs.toFloat()
                                            } else null
                                        )
                                    }
                                    tapOffset.x > size.width * 0.6f -> {
                                        seekBy(seekMs)
                                        showHud(
                                            HUD_SEEK,
                                            "+${settings.doubleTapSeekSeconds}s",
                                            if (durationMs > 0) {
                                                positionMs.toFloat() / durationMs.toFloat()
                                            } else null
                                        )
                                    }
                                    else -> togglePlay()
                                }
                                interact()
                            }
                        }
                    )
                }
                .pointerInput(locked, settings.swipeGestures) {
                    if (locked || !settings.swipeGestures) return@pointerInput
                    detectDragGestures(
                        onDragStart = { start ->
                            dragMode = 0
                            dragStart = start
                            dragAccumulated = Offset.Zero
                            dragStartPositionMs = positionMs
                            dragStartBrightness = brightness
                            val maxVolume = audioManager?.getStreamMaxVolume(
                                AudioManager.STREAM_MUSIC
                            ) ?: 0
                            val currentVolume = audioManager?.getStreamVolume(
                                AudioManager.STREAM_MUSIC
                            ) ?: 0
                            dragStartVolume = if (maxVolume > 0) {
                                currentVolume.toFloat() / maxVolume.toFloat()
                            } else 0f
                            interact()
                        },
                        onDragEnd = {
                            if (dragMode == 1) seekTo(pendingSeekMs)
                            dragMode = 0
                            interact()
                        },
                        onDragCancel = { dragMode = 0 },
                        onDrag = { change, dragAmount ->
                            dragAccumulated += dragAmount
                            if (dragMode == 0 &&
                                (abs(dragAccumulated.x) > 24f || abs(dragAccumulated.y) > 24f)
                            ) {
                                dragMode = if (abs(dragAccumulated.x) > abs(dragAccumulated.y)) {
                                    1
                                } else if (dragStart.x < size.width / 2f) {
                                    2
                                } else {
                                    3
                                }
                            }
                            when (dragMode) {
                                1 -> {
                                    if (durationMs > 0 && size.width > 0) {
                                        val deltaMs = (dragAccumulated.x / size.width *
                                            durationMs).toLong()
                                        pendingSeekMs = (dragStartPositionMs + deltaMs)
                                            .coerceIn(0L, durationMs)
                                        showHud(
                                            HUD_SEEK,
                                            "${tcFormatPlayerTime(pendingSeekMs)} / " +
                                                tcFormatPlayerTime(durationMs),
                                            pendingSeekMs.toFloat() / durationMs.toFloat()
                                        )
                                    }
                                }
                                2 -> {
                                    if (size.height > 0) {
                                        brightness = (dragStartBrightness -
                                            dragAccumulated.y / size.height)
                                            .coerceIn(0.01f, 1f)
                                        activity?.let { act ->
                                            runCatching {
                                                val attrs = act.window.attributes
                                                attrs.screenBrightness = brightness
                                                act.window.attributes = attrs
                                            }
                                        }
                                        showHud(
                                            HUD_BRIGHTNESS,
                                            "Brightness ${(brightness * 100).roundToInt()}%",
                                            brightness
                                        )
                                    }
                                }
                                3 -> {
                                    if (size.height > 0) {
                                        val fraction = (dragStartVolume -
                                            dragAccumulated.y / size.height).coerceIn(0f, 1f)
                                        val maxVolume = audioManager?.getStreamMaxVolume(
                                            AudioManager.STREAM_MUSIC
                                        ) ?: 0
                                        if (maxVolume > 0) {
                                            audioManager?.setStreamVolume(
                                                AudioManager.STREAM_MUSIC,
                                                (fraction * maxVolume).roundToInt()
                                                    .coerceIn(0, maxVolume),
                                                0
                                            )
                                        }
                                        showHud(
                                            HUD_VOLUME,
                                            "Volume ${(fraction * 100).roundToInt()}%",
                                            fraction
                                        )
                                    }
                                }
                            }
                            if (dragMode != 0) change.consume()
                        }
                    )
                }
        )

        // Caption line.
        if (captionsOn && !item.subtitleText.isNullOrBlank()) {
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 128.dp, start = 24.dp, end = 24.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (settings.subtitleBackgroundBox) {
                            Color.Black.copy(alpha = 0.65f)
                        } else {
                            Color.Transparent
                        }
                    )
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    item.subtitleText.orEmpty(),
                    color = Color.White,
                    fontSize = (16f * settings.subtitleTextSizePercent / 100f).sp,
                    textAlign = TextAlign.Center
                )
            }
        }

        // Centre HUD pill.
        AnimatedVisibility(
            visible = hudLabel != null,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Row(
                Modifier.clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    when (hudKind) {
                        HUD_BRIGHTNESS -> Icons.Default.BrightnessMedium
                        HUD_SEEK -> Icons.Default.FastForward
                        else -> if ((hudFraction ?: 1f) <= 0f) Icons.Default.VolumeOff
                        else Icons.Default.VolumeUp
                    },
                    null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        hudLabel.orEmpty(),
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    val fraction = hudFraction
                    if (fraction != null) {
                        Spacer(Modifier.height(5.dp))
                        Box(
                            Modifier.width(92.dp).height(5.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.3f))
                        ) {
                            Box(
                                Modifier.width((92f * fraction.coerceIn(0f, 1f)).dp)
                                    .height(5.dp)
                                    .clip(CircleShape)
                                    .background(Color.White)
                            )
                        }
                    }
                }
            }
        }

        if (locked) {
            Box(
                Modifier.align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(16.dp)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable {
                        locked = false
                        interact()
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Lock, "Unlock controls", tint = Color.White)
            }
        }

        AnimatedVisibility(
            visible = chromeVisible && !locked,
            enter = fadeIn(tween(250)),
            exit = fadeOut(tween(250))
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                            )
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onClose) {
                        Icon(
                            Icons.Default.ArrowBack, "Back",
                            tint = Color.White, modifier = Modifier.size(26.dp)
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.name,
                            color = Color.White,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            viewerMetaText(item, index, total),
                            color = Color(0xFFD7D7D7),
                            fontSize = 12.5.sp,
                            maxLines = 1
                        )
                    }
                    IconButton(onClick = {
                        interact()
                        onSettingsChange(
                            settings.copy(
                                subtitleTrack = if (captionsOn) "Off" else "Auto"
                            )
                        )
                    }) {
                        Icon(
                            Icons.Default.ClosedCaption, "Subtitles",
                            tint = if (captionsOn) TcBlue else Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    IconButton(onClick = { interact(); showSpeed = true }) {
                        Icon(
                            Icons.Default.Speed, "Playback speed",
                            tint = Color.White, modifier = Modifier.size(24.dp)
                        )
                    }
                    IconButton(onClick = { interact(); onPictureInPicture() }) {
                        Icon(
                            Icons.Default.PictureInPictureAlt, "Picture in picture",
                            tint = Color.White, modifier = Modifier.size(24.dp)
                        )
                    }
                    IconButton(onClick = { interact(); showMore = true }) {
                        Icon(
                            Icons.Default.MoreVert, "More",
                            tint = Color.White, modifier = Modifier.size(24.dp)
                        )
                    }
                }

                Spacer(Modifier.weight(1f))

                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(
                        onClick = {
                            interact()
                            if (onPrevious != null) onPrevious() else seekTo(0L)
                        },
                        modifier = Modifier.size(52.dp)
                    ) {
                        Icon(
                            Icons.Default.SkipPrevious, "Previous",
                            tint = Color.White, modifier = Modifier.size(34.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            interact()
                            seekBy(-settings.doubleTapSeekSeconds * 1000L)
                        },
                        modifier = Modifier.size(52.dp)
                    ) {
                        Icon(
                            Icons.Default.FastRewind,
                            "Back ${settings.doubleTapSeekSeconds} seconds",
                            tint = Color.White, modifier = Modifier.size(34.dp)
                        )
                    }
                    Box(
                        Modifier.size(86.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.30f))
                            .clickable { togglePlay() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(46.dp)
                                .padding(start = if (isPlaying) 0.dp else 4.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            interact()
                            seekBy(settings.doubleTapSeekSeconds * 1000L)
                        },
                        modifier = Modifier.size(52.dp)
                    ) {
                        Icon(
                            Icons.Default.FastForward,
                            "Forward ${settings.doubleTapSeekSeconds} seconds",
                            tint = Color.White, modifier = Modifier.size(34.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            interact()
                            if (onNext != null) onNext() else seekTo(durationMs)
                        },
                        modifier = Modifier.size(52.dp)
                    ) {
                        Icon(
                            Icons.Default.SkipNext, "Next",
                            tint = Color.White, modifier = Modifier.size(34.dp)
                        )
                    }
                }

                Spacer(Modifier.weight(1f))

                Column(
                    Modifier.fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f))
                            )
                        )
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp)
                        .padding(top = 10.dp, bottom = 6.dp)
                ) {
                    val fraction = scrubbing ?: if (durationMs > 0) {
                        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    Slider(
                        value = fraction,
                        onValueChange = { scrubbing = it; interact() },
                        onValueChangeFinished = {
                            scrubbing?.let { seekTo((it * durationMs).toLong()) }
                            scrubbing = null
                            interact()
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color(0xFF2F7DF6),
                            inactiveTrackColor = Color.White.copy(alpha = 0.42f)
                        ),
                        modifier = Modifier.fillMaxWidth().height(28.dp)
                    )
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                        Text(
                            tcFormatPlayerTime(
                                scrubbing?.let { (it * durationMs).toLong() } ?: positionMs
                            ),
                            color = Color(0xFFE8E8E8),
                            fontSize = 13.sp
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            tcFormatPlayerTime(durationMs),
                            color = Color(0xFFE8E8E8),
                            fontSize = 13.sp
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                locked = true
                                chromeVisible = false
                            },
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(
                                Icons.Default.LockOpen, "Lock controls",
                                tint = Color.White, modifier = Modifier.size(25.dp)
                            )
                        }
                        Spacer(Modifier.width(20.dp))
                        IconButton(
                            onClick = { interact(); repeat = !repeat },
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(
                                Icons.Default.Repeat, "Repeat",
                                tint = if (repeat) TcBlue else Color.White,
                                modifier = Modifier.size(25.dp)
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton(
                            onClick = {
                                interact()
                                val options = TcPlayerAspectOptions
                                val next = options[
                                    (options.indexOf(settings.aspectRatio) + 1)
                                        .mod(options.size)
                                ]
                                onSettingsChange(settings.copy(aspectRatio = next))
                                showHud(HUD_SEEK, "Aspect ratio: $next", null)
                            },
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(
                                Icons.Default.AspectRatio, "Aspect ratio",
                                tint = Color.White, modifier = Modifier.size(25.dp)
                            )
                        }
                        Spacer(Modifier.width(20.dp))
                        IconButton(
                            onClick = { cycleRotation() },
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(
                                Icons.Default.ScreenRotation, "Rotate screen",
                                tint = Color.White, modifier = Modifier.size(25.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showMore) {
        VideoPlayerMoreSheet(
            state = settings,
            onStateChange = onSettingsChange,
            onDismiss = { showMore = false },
            isUploaded = item.isUploaded,
            currentPositionMs = positionMs,
            fileInfo = fileInfo ?: PlayerFileInfo(
                name = item.name,
                sizeText = if (item.sizeBytes >= 0) tcFormatSize(item.sizeBytes) else "Unknown size",
                durationText = tcFormatPlayerTime(durationMs),
                location = item.uri.toString(),
                videoText = if (videoWidth > 0 && videoHeight > 0) {
                    "$videoWidth×$videoHeight"
                } else "",
                audioText = ""
            ),
            equalizerState = equalizerState,
            onEqualizerStateChange = onEqualizerStateChange,
            audioSessionId = audioSessionId,
            equalizerController = equalizerController,
            onUploadOrDownload = {
                if (item.isUploaded) onDownload?.invoke(item) else onUpload?.invoke(item)
            },
            onShare = {
                if (onShare != null) onShare(item)
                else launchViewerShare(context, item, isVideo = true)
            },
            onOpenWithAnotherApp = {
                if (onOpenWithAnotherApp != null) onOpenWithAnotherApp(item)
                else launchViewerOpenWith(context, item)
            },
            onRotateScreen = { cycleRotation() },
            onLoadSubtitleFile = { onLoadSubtitleFile?.invoke() },
            darkTheme = darkTheme
        )
    }
    if (showSpeed) {
        PlaybackSpeedSheet(
            state = settings,
            onStateChange = onSettingsChange,
            onDismiss = { showSpeed = false },
            darkTheme = darkTheme
        )
    }
    if (showSubtitles) {
        SubtitlesSheet(
            state = settings,
            onStateChange = onSettingsChange,
            onDismiss = { showSubtitles = false },
            onLoadSubtitleFile = { onLoadSubtitleFile?.invoke() },
            darkTheme = darkTheme
        )
    }
}
