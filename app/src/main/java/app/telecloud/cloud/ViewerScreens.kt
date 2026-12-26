package app.telecloud.cloud

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ExifInterface
import android.media.MediaFormat
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import android.view.SurfaceHolder
import android.view.View
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
 * [dateAddedMs] and [location] feed the photo viewer's time and location
 * caption; zero or blank hides that part of the caption.
 */
data class ViewerMediaItem(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long = -1L,
    val isUploaded: Boolean = false,
    val subtitleText: String? = null,
    val dateAddedMs: Long = 0L,
    val location: String = ""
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

/**
 * Uploads one viewer item to TeleCloud with the same flow as the gallery.
 * [onUploaded] runs only after a confirmed upload, so the viewer can
 * switch its Upload action to Download like the UI file.
 */
private fun uploadViewerItem(
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    item: ViewerMediaItem,
    onUploaded: () -> Unit
) {
    val manager = TelegramClientHub.get(context)
    if (!manager.isAuthorized) {
        Toast.makeText(context, "Connect Telegram first, then upload.", Toast.LENGTH_LONG).show()
        return
    }
    Toast.makeText(context, "Uploading to TeleCloud...", Toast.LENGTH_SHORT).show()
    scope.launch {
        val localPath = withContext(Dispatchers.IO) {
            runCatching {
                val dir = java.io.File(context.cacheDir, "uploads").apply { mkdirs() }
                val safeName = item.name.ifBlank { "file" }
                val out = java.io.File(dir, safeName)
                context.contentResolver.openInputStream(item.uri)?.use { input ->
                    out.outputStream().use { input.copyTo(it) }
                } ?: error("Could not read file")
                out.absolutePath
            }.getOrNull()
        }
        if (localPath == null) {
            Toast.makeText(context, "Could not read this file for upload.", Toast.LENGTH_LONG).show()
            return@launch
        }
        val storage = TelegramStorage.get(context)
        storage.ensureStorage { ensured ->
            if (ensured is StorageResult.Failure) {
                Toast.makeText(context, ensured.message, Toast.LENGTH_LONG).show()
                return@ensureStorage
            }
            storage.uploadAutoSorted(
                items = listOf(
                    UploadItem(
                        localPath, item.name.ifBlank { "file" },
                        context.contentResolver.getType(item.uri).orEmpty()
                    )
                ),
                deleteSourcesAfterUpload = true,
                onComplete = { uploaded, failed ->
                    when {
                        uploaded.isNotEmpty() -> {
                            Toast.makeText(
                                context,
                                "Uploaded to TeleCloud (original quality).",
                                Toast.LENGTH_LONG
                            ).show()
                            onUploaded()
                        }
                        failed.isNotEmpty() -> Toast.makeText(
                            context, "Upload failed: ${failed.first().second}",
                            Toast.LENGTH_LONG
                        ).show()
                        else -> Toast.makeText(
                            context, "Upload did not finish.", Toast.LENGTH_LONG
                        ).show()
                    }
                }
            )
        }
    }
}

/** Saves a copy of an uploaded viewer item into the phone Downloads folder. */
private fun downloadViewerItem(
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    item: ViewerMediaItem
) {
    if (Build.VERSION.SDK_INT < 29) {
        Toast.makeText(
            context, "Downloading needs Android 10 or newer.", Toast.LENGTH_LONG
        ).show()
        return
    }
    scope.launch {
        val saved = withContext(Dispatchers.IO) {
            runCatching {
                val values = android.content.ContentValues().apply {
                    put(
                        android.provider.MediaStore.Downloads.DISPLAY_NAME,
                        item.name.ifBlank { "file" }
                    )
                    put(
                        android.provider.MediaStore.Downloads.MIME_TYPE,
                        context.contentResolver.getType(item.uri) ?: "*/*"
                    )
                }
                val target = context.contentResolver.insert(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: error("Could not create download")
                context.contentResolver.openInputStream(item.uri)?.use { input ->
                    context.contentResolver.openOutputStream(target)?.use { output ->
                        input.copyTo(output)
                    } ?: error("Could not write download")
                } ?: error("Could not read file")
                true
            }.getOrDefault(false)
        }
        Toast.makeText(
            context,
            if (saved) "Saved to Downloads." else "Could not save this file.",
            Toast.LENGTH_LONG
        ).show()
    }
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
    // Items uploaded from this viewer switch Upload to Download, like
    // the UI file paintViewer transfer label.
    var uploadedUris by remember { mutableStateOf<Set<Uri>>(emptySet()) }
    val transferScope = rememberCoroutineScope()
    fun transfer(item: ViewerMediaItem) {
        val uploaded = item.isUploaded || item.uri in uploadedUris
        if (uploaded) {
            if (onDownload != null) onDownload(item)
            else downloadViewerItem(context, transferScope, item)
        } else {
            // Built-in upload so a confirmed upload switches the action
            // to Download in every caller, gallery included.
            uploadViewerItem(context, transferScope, item) {
                uploadedUris = uploadedUris + item.uri
            }
        }
    }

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
            enter = fadeIn(tween(250, easing = TcEase)) + slideInVertically(tween(250, easing = TcEase)) { -chromeSlidePx },
            exit = fadeOut(tween(250, easing = TcEase)) + slideOutVertically(tween(250, easing = TcEase)) { -chromeSlidePx },
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.78f),
                            0.68f to Color.Black.copy(alpha = 0.38f),
                            1f to Color.Transparent
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp)
                    .padding(top = 8.dp, bottom = 28.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose, modifier = Modifier.size(46.dp)) {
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
                var confirmDelete by remember { mutableStateOf(false) }
                IconButton(onClick = { interact(); showMore = true }, modifier = Modifier.size(46.dp)) {
                    Icon(
                        Icons.Default.MoreVert, "More actions",
                        tint = Color.White, modifier = Modifier.size(27.dp)
                    )
                }
                if (showMore) {
                    TcGenericSheet(onDismiss = { showMore = false }) {
                        Column {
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
                            var starred by remember(currentItem.uri) {
                                mutableStateOf(MediaStars.isStarred(context, currentItem.uri))
                            }
                            ViewerMoreRow(
                                if (starred) Icons.Default.Star else Icons.Default.StarBorder,
                                if (starred) "Remove star" else "Star",
                                "Shows in Library \u203a Starred",
                                tint = if (starred) TcStarGold else null
                            ) {
                                starred = MediaStars.toggle(context, currentItem.uri)
                                Toast.makeText(
                                    context,
                                    if (starred) "Starred, find it in Library \u203a Starred"
                                    else "Removed from Starred",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            ViewerMoreRow(
                                Icons.Default.Info, "File info",
                                listOfNotNull(
                                    if (currentItem.sizeBytes >= 0) {
                                        tcFormatSize(currentItem.sizeBytes)
                                    } else null,
                                    currentItem.location.ifBlank {
                                        if (currentItem.isUploaded) "Uploaded"
                                        else "On this device"
                                    }
                                ).joinToString(" \u00b7 ")
                            ) {
                                showMore = false; showInfo = true
                            }
                            val itemUploaded = currentItem.isUploaded ||
                                currentItem.uri in uploadedUris
                            ViewerMoreRow(
                                if (itemUploaded) Icons.Default.CloudDownload
                                else Icons.Default.CloudUpload,
                                if (itemUploaded) "Download" else "Upload",
                                if (itemUploaded) {
                                    "Save this uploaded file to the phone"
                                } else "Upload this file to Telegram"
                            ) {
                                showMore = false
                                transfer(currentItem)
                            }
                            ViewerMoreRow(Icons.Default.Share, "Share", "Create a Telegram file link") {
                                showMore = false
                                if (onShare != null) onShare(currentItem)
                                else launchViewerShare(context, currentItem, isVideo = false)
                            }
                            if (onDelete != null) {
                                ViewerMoreRow(
                                    Icons.Default.Delete, "Delete",
                                    "Moves to recycle bin for 30 days", danger = true
                                ) {
                                    showMore = false; confirmDelete = true
                                }
                            }
                        }
                    }
                }
                if (confirmDelete && onDelete != null) {
                    TcAlertDialog(
                        onDismissRequest = { confirmDelete = false },
                        title = {
                            TcWindowBackdropBlur()
                            Text(
                                "Delete this photo?",
                                fontWeight = FontWeight.Bold, color = TcInkNow
                            )
                        },
                        text = {
                            Text(
                                "It moves to the recycle bin for 30 days.",
                                color = TcMutedNow
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                confirmDelete = false; onDelete(currentItem)
                            }) {
                                Text(
                                    "Delete", color = Color(0xFFB3261E),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmDelete = false }) {
                                Text("Cancel", color = TcMutedNow)
                            }
                        }
                    )
                }
                if (showInfo) {
                    TcAlertDialog(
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

        // Time and location caption over the photo, bottom-left like the
        // UI file, sitting above the footer actions. Hides with chrome.
        if (currentItem.dateAddedMs > 0L || currentItem.location.isNotBlank()) {
            val captionSlidePx = with(LocalDensity.current) { 8.dp.roundToPx() }
            AnimatedVisibility(
                visible = chromeVisible,
                enter = fadeIn(tween(250, easing = TcEase)) + slideInVertically(tween(250, easing = TcEase)) { captionSlidePx },
                exit = fadeOut(tween(250, easing = TcEase)) + slideOutVertically(tween(250, easing = TcEase)) { captionSlidePx },
                modifier = Modifier.align(Alignment.BottomStart)
            ) {
                Column(
                    Modifier.navigationBarsPadding()
                        // HTML .viewer-caption bottom:16 above the
                        // stage, and the footer below the stage is
                        // padding 8/34/14 around 64 actions
                        // (HTML:2792,2810): caption bottom edge sits
                        // 16 above the footer top edge, 8+64+14+16.
                        .padding(start = 18.dp, end = 18.dp, bottom = 102.dp)
                ) {
                    if (currentItem.dateAddedMs > 0L) {
                        val date = java.util.Date(currentItem.dateAddedMs)
                        val timeText = java.text.SimpleDateFormat(
                            "h:mm", java.util.Locale.US
                        ).format(date)
                        val amPm = java.text.SimpleDateFormat(
                            "a", java.util.Locale.US
                        ).format(date)
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                timeText, color = Color.White, fontSize = 43.sp,
                                fontWeight = FontWeight.Light,
                                style = TextStyle(
                                    shadow = Shadow(
                                        Color.Black.copy(alpha = 0.55f),
                                        Offset(0f, 2f), 12f
                                    )
                                )
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                amPm, color = Color.White, fontSize = 17.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(bottom = 6.dp),
                                style = TextStyle(
                                    shadow = Shadow(
                                        Color.Black.copy(alpha = 0.55f),
                                        Offset(0f, 2f), 12f
                                    )
                                )
                            )
                        }
                    }
                    if (currentItem.location.isNotBlank()) {
                        Spacer(Modifier.height(7.dp))
                        Row(
                            Modifier.clip(RoundedCornerShape(6.dp))
                                .background(Color.White.copy(alpha = 0.30f))
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.LocationOn, null, tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                currentItem.location.uppercase(),
                                color = Color.White, fontSize = 12.sp,
                                fontWeight = FontWeight.Bold, letterSpacing = 0.54.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(tween(250, easing = TcEase)) + slideInVertically(tween(250, easing = TcEase)) { chromeSlidePx },
            exit = fadeOut(tween(250, easing = TcEase)) + slideOutVertically(tween(250, easing = TcEase)) { chromeSlidePx },
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.30f to Color.Black.copy(alpha = 0.40f),
                            1f to Color.Black.copy(alpha = 0.82f)
                        )
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 34.dp)
                    // HTML .viewer-actions padding 8/34/14
                    // (HTML:2810); the gradient above the actions
                    // is the stage ::after fade (HTML:2791).
                    .padding(top = 8.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // UI file order: Upload or Download first, then Share
                val footerUploaded = currentItem.isUploaded ||
                    currentItem.uri in uploadedUris
                ViewerBottomAction(
                    icon = if (footerUploaded) Icons.Default.CloudDownload
                    else Icons.Default.CloudUpload,
                    label = if (footerUploaded) "Download" else "Upload",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        interact()
                        transfer(currentItem)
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
            .pressScaleClick(pressedScale = 0.97f, onClick = onClick)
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
    tint: Color? = null,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().pressScaleClick(onClick = onClick)
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon, null,
            tint = tint ?: if (danger) Color(0xFFB3261E) else TcInkNow,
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
    // .viewer-media transition: transform .38s var(--ease) (HTML:2861)
    val zoomEase = TcEase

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
                                launch { scaleAnim.animateTo(1f, tween(380, easing = zoomEase)) }
                                launch { offsetXAnim.animateTo(0f, tween(380, easing = zoomEase)) }
                                offsetYAnim.animateTo(0f, tween(380, easing = zoomEase))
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
                                launch { scaleAnim.animateTo(target, tween(380, easing = zoomEase)) }
                                launch { offsetXAnim.animateTo(targetOffset.x, tween(380, easing = zoomEase)) }
                                offsetYAnim.animateTo(targetOffset.y, tween(380, easing = zoomEase))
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

/** Real track labels from MediaPlayer, mapped to player track indices. */
private data class PlayerTrackLabels(
    val video: Map<String, Int>,
    val audio: Map<String, Int>,
    val subtitles: Map<String, Int>
)

private fun uniqueTrackLabel(base: String, taken: Set<String>): String {
    if (base !in taken) return base
    var suffix = 2
    while ("$base ($suffix)" in taken) suffix++
    return "$base ($suffix)"
}

private fun readPlayerTracks(player: MediaPlayer): PlayerTrackLabels {
    val video = linkedMapOf<String, Int>()
    val audio = linkedMapOf<String, Int>()
    val subtitles = linkedMapOf<String, Int>()
    val infos = runCatching { player.trackInfo }.getOrNull().orEmpty()
    infos.forEachIndexed { index, info ->
        val format = runCatching { info.format }.getOrNull()
        val language = runCatching { info.language }.getOrNull()
            ?.takeIf { it.isNotBlank() && it != "und" }
            ?.uppercase()
        val mime = format?.let {
            runCatching { it.getString(MediaFormat.KEY_MIME) }.getOrNull()
        }
        val codec = mime?.substringAfterLast('/')?.uppercase()
        fun intKey(key: String): Int? = format?.let {
            runCatching {
                if (it.containsKey(key)) it.getInteger(key) else null
            }.getOrNull()
        }
        when (info.trackType) {
            MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO -> {
                val height = intKey(MediaFormat.KEY_HEIGHT)
                val width = intKey(MediaFormat.KEY_WIDTH)
                val fps = format?.let {
                    runCatching {
                        if (it.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                            it.getFloat(MediaFormat.KEY_FRAME_RATE)
                        } else {
                            null
                        }
                    }.getOrNull()
                }
                val bitrate = intKey(MediaFormat.KEY_BIT_RATE)
                val parts = mutableListOf<String>()
                when {
                    height != null && height > 0 -> parts += "${height}p"
                    width != null && height != null -> parts += "$width×$height"
                    codec != null -> parts += codec
                    else -> parts += "Video track ${video.size + 1}"
                }
                if (fps != null && fps > 0f) parts += "${fps.roundToInt()} fps"
                if (bitrate != null && bitrate > 0) {
                    parts += String.format(
                        java.util.Locale.US, "%.1f Mbps", bitrate / 1_000_000f
                    )
                }
                val label = uniqueTrackLabel(parts.joinToString(" · "), video.keys)
                video[label] = index
            }
            MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO -> {
                val channels = intKey(MediaFormat.KEY_CHANNEL_COUNT)
                val parts = mutableListOf<String>()
                if (language != null) parts += language
                parts += when (channels) {
                    1 -> "Mono"
                    2 -> "Stereo"
                    null -> "Audio track ${audio.size + 1}"
                    else -> "$channels ch"
                }
                if (codec != null) parts += codec
                val label = uniqueTrackLabel(parts.joinToString(" · "), audio.keys)
                audio[label] = index
            }
            MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE,
            MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT -> {
                val base = language?.let { "$it subtitles" }
                    ?: "Subtitle track ${subtitles.size + 1}"
                val label = uniqueTrackLabel(base, subtitles.keys)
                subtitles[label] = index
            }
            else -> Unit
        }
    }
    return PlayerTrackLabels(video, audio, subtitles)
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
 * Subtitles: the Load subtitle file row opens a file picker for .srt,
 * .vtt and .ass files, parsed by [SubtitleParser] and shown in sync with
 * the position, with the text size and background box style settings.
 * Embedded subtitle, audio and video tracks reported by MediaPlayer are
 * listed in their sheets and selected with selectTrack; a file with a
 * single stream says so in the sheet instead of offering fake choices.
 * [onLoadSubtitleFile] is kept for compatibility but the built-in picker
 * is used.
 *
 * Picture-in-picture: the PiP button enters PiP directly, and Home press
 * enters it while playing when the PiP on Home setting is on (MainActivity
 * forwards onUserLeaveHint to [PipController]). Background audio: while
 * "Keep playing video audio in background" is on, this screen registers
 * with [PlaybackHub] so [PlaybackService] shows the media notification
 * and lock screen controls, and the video surface is detached when the
 * app stops so the audio keeps playing. With the setting off, playback
 * pauses when the app goes to the background.
 *
 * Coordinator-owned: upload and download callbacks, and persisting the
 * position from [onPositionChange] (called about every 200 ms while
 * composed).
 */
@Composable
fun VideoViewerScreen(
    item: ViewerMediaItem,
    index: Int = 0,
    total: Int = 1,
    settings: PlayerSettingsState = PlayerSettingsState(),
    onSettingsChange: (PlayerSettingsState) -> Unit = {},
    equalizerState: EqualizerState = SharedEqualizer.state,
    onEqualizerStateChange: (EqualizerState) -> Unit = { SharedEqualizer.state = it },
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
    darkTheme: Boolean = LocalTcDarkTheme.current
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
    val currentOnPrevious by rememberUpdatedState(onPrevious)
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
    var uploadedNow by remember(item.uri) { mutableStateOf(item.isUploaded) }
    val transferScope = rememberCoroutineScope()
    var showSpeed by remember { mutableStateOf(false) }
    var showSubtitles by remember { mutableStateOf(false) }
    var inPip by remember { mutableStateOf(false) }
    var ducked by remember { mutableStateOf(false) }
    var loadedSubtitle by remember(item.uri) { mutableStateOf<SubtitleTrack?>(null) }
    var embeddedCueText by remember(item.uri) { mutableStateOf<String?>(null) }
    var qualityOptions by remember(item.uri) { mutableStateOf(listOf("Auto")) }
    var qualityNote by remember(item.uri) { mutableStateOf("") }
    var audioTrackOptions by remember(item.uri) {
        mutableStateOf(listOf("Off", "Auto"))
    }
    var audioTrackNote by remember(item.uri) { mutableStateOf("") }
    var embeddedSubtitleLabels by remember(item.uri) {
        mutableStateOf<List<String>>(emptyList())
    }
    var videoTrackIndices by remember(item.uri) {
        mutableStateOf<Map<String, Int>>(emptyMap())
    }
    var audioTrackIndices by remember(item.uri) {
        mutableStateOf<Map<String, Int>>(emptyMap())
    }
    var subtitleTrackIndices by remember(item.uri) {
        mutableStateOf<Map<String, Int>>(emptyMap())
    }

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

    fun applyVolume() {
        val volume = when {
            currentSettings.audioTrack == "Off" -> 0f
            ducked -> 0.2f
            else -> 1f
        }
        runCatching { mediaPlayerHolder.value?.setVolume(volume, volume) }
    }

    // Background playback bridge: notification, lock screen and headset
    // controls while "Keep playing video audio in background" is on.
    val playbackClient = remember(item.uri) {
        object : PlaybackClient {
            override val playbackTitle: String get() = item.name
            override val playbackSubtitle: String get() = "TeleCloud video"
            override val playbackIsPlaying: Boolean get() = isPlaying
            override val playbackPositionMs: Long get() = positionMs
            override val playbackDurationMs: Long get() = durationMs
            override val playbackHasNext: Boolean get() = currentOnNext != null
            override val playbackHasPrevious: Boolean get() = currentOnPrevious != null
            override fun playbackPlay() {
                runCatching { videoViewHolder.value?.start() }
                isPlaying = true
                PlaybackHub.refresh()
            }
            override fun playbackPause() {
                runCatching { videoViewHolder.value?.pause() }
                isPlaying = false
                PlaybackHub.refresh()
            }
            override fun playbackNext() {
                if (currentOnNext != null) currentOnNext?.invoke()
                else seekTo(durationMs)
            }
            override fun playbackPrevious() {
                if (currentOnPrevious != null) currentOnPrevious?.invoke()
                else seekTo(0L)
            }
            override fun playbackSeekTo(positionMs: Long) = seekTo(positionMs)
            override fun playbackStop() {
                playbackPause()
                PlaybackHub.unregister(context.applicationContext, this)
            }
            override fun playbackSetDucked(duckedNow: Boolean) {
                ducked = duckedNow
                applyVolume()
            }
        }
    }

    // Subtitle file picker: .srt, .vtt and .ass files, parsed locally.
    val subtitleScope = rememberCoroutineScope()
    val subtitlePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        PipController.suppressAutoPip = false
        if (uri == null) return@rememberLauncherForActivityResult
        subtitleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    var name = "Subtitles"
                    context.contentResolver.query(
                        uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            cursor.getString(0)?.takeIf { it.isNotBlank() }
                                ?.let { name = it }
                        }
                    }
                    val text = context.contentResolver.openInputStream(uri)?.use { input ->
                        input.readBytes().decodeToString()
                    } ?: error("Could not read that file")
                    name to SubtitleParser.parse(text, name)
                }.getOrNull()
            }
            when {
                loaded == null -> Toast.makeText(
                    context, "Could not read that subtitle file.", Toast.LENGTH_LONG
                ).show()
                loaded.second.isEmpty() -> Toast.makeText(
                    context,
                    "No subtitles found in that file. Use a .srt, .vtt or .ass file.",
                    Toast.LENGTH_LONG
                ).show()
                else -> {
                    loadedSubtitle = SubtitleTrack(loaded.first, loaded.second)
                    embeddedCueText = null
                    currentOnSettingsChange(
                        currentSettings.copy(subtitleTrack = loaded.first)
                    )
                    Toast.makeText(
                        context,
                        "Subtitles loaded: ${loaded.first} (${loaded.second.size} lines)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }
    fun suppressPipForExternalScreen() {
        PipController.suppressAutoPip = true
        activity?.let { act ->
            runCatching { act.setPictureInPictureParams(PipController.params(act)) }
        }
    }

    fun loadSubtitleFile() {
        suppressPipForExternalScreen()
        // Subtitle files have unreliable MIME types, so accept any file
        // and let the parser judge the content.
        runCatching { subtitlePicker.launch(arrayOf("*/*")) }
            .onFailure {
                PipController.suppressAutoPip = false
                Toast.makeText(
                    context, "No file picker available on this device.",
                    Toast.LENGTH_LONG
                ).show()
            }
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
    // Track choices belong to one file: a loaded subtitle name or a
    // named audio/quality track from the previous video does not carry
    // over. Off choices are kept.
    LaunchedEffect(item.uri) {
        val current = currentSettings
        val reset = current.copy(
            subtitleTrack = if (current.subtitleTrack in listOf("Off", "Auto")) {
                current.subtitleTrack
            } else {
                "Auto"
            },
            quality = "Auto",
            audioTrack = if (current.audioTrack in listOf("Off", "Auto")) {
                current.audioTrack
            } else {
                "Auto"
            }
        )
        if (reset != current) currentOnSettingsChange(reset)
    }

    // Reattach the video surface when it is recreated after background
    // audio detached it.
    val currentVideoView = videoViewHolder.value
    DisposableEffect(currentVideoView) {
        val view = currentVideoView
        if (view == null) {
            onDispose { }
        } else {
            val callback = object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    mediaPlayerHolder.value?.let { player ->
                        runCatching { player.setSurface(holder.surface) }
                    }
                }
                override fun surfaceChanged(
                    holder: SurfaceHolder, format: Int, width: Int, height: Int
                ) = Unit
                override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
            }
            view.holder.addCallback(callback)
            onDispose { runCatching { view.holder.removeCallback(callback) } }
        }
    }

    // Picture-in-picture: MainActivity forwards Home press and mode
    // changes through PipController.
    DisposableEffect(item.uri) {
        PipController.videoOpen = true
        PipController.onTogglePlay = { togglePlay() }
        PipController.onModeChanged = { pip ->
            inPip = pip
            if (pip) chromeVisible = false
        }
        onDispose { PipController.clear() }
    }
    LaunchedEffect(
        isPlaying, settings.pictureInPictureOnHome, videoWidth, videoHeight
    ) {
        PipController.isPlaying = isPlaying
        PipController.enabledOnHome = settings.pictureInPictureOnHome
        if (videoWidth > 0) PipController.videoWidth = videoWidth
        if (videoHeight > 0) PipController.videoHeight = videoHeight
        // Keeps the PiP play/pause button and auto-enter on Home current.
        activity?.let { act ->
            runCatching { act.setPictureInPictureParams(PipController.params(act)) }
        }
    }

    // Audio focus while the background service is not in charge (the
    // service requests focus itself when background audio is on), so
    // starting a video pauses music and another app can take over.
    val focusRequestHolder = remember(item.uri) {
        mutableStateOf<AudioFocusRequest?>(null)
    }
    LaunchedEffect(isPlaying, settings.keepAudioInBackground, item.uri) {
        val manager = audioManager ?: return@LaunchedEffect
        if (isPlaying && !settings.keepAudioInBackground) {
            if (focusRequestHolder.value == null) {
                val request = AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN
                )
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build()
                    )
                    .setOnAudioFocusChangeListener { change ->
                        if (change == AudioManager.AUDIOFOCUS_LOSS ||
                            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                        ) {
                            runCatching { videoViewHolder.value?.pause() }
                            isPlaying = false
                        }
                    }
                    .build()
                focusRequestHolder.value = request
                runCatching { manager.requestAudioFocus(request) }
            }
        } else {
            focusRequestHolder.value?.let { request ->
                runCatching { manager.abandonAudioFocusRequest(request) }
            }
            focusRequestHolder.value = null
        }
    }

    // Background audio registration follows the player setting.
    LaunchedEffect(settings.keepAudioInBackground, item.uri) {
        if (settings.keepAudioInBackground) {
            PlaybackHub.register(context.applicationContext, playbackClient)
        } else {
            PlaybackHub.unregister(context.applicationContext, playbackClient)
        }
    }

    // App backgrounded: keep the audio going with the surface detached
    // when the setting is on, otherwise pause. PiP keeps the activity
    // started, so it is not affected.
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentIsPlaying by rememberUpdatedState(isPlaying)
    DisposableEffect(lifecycleOwner, item.uri) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    if (currentSettings.keepAudioInBackground) {
                        runCatching { mediaPlayerHolder.value?.setSurface(null) }
                        PlaybackHub.refresh()
                    } else if (!currentSettings.keepAudioInBackground) {
                        runCatching { videoViewHolder.value?.pause() }
                        isPlaying = false
                    }
                }
                Lifecycle.Event.ON_START -> {
                    PipController.suppressAutoPip = false
                    val view = videoViewHolder.value
                    val player = mediaPlayerHolder.value
                    if (view != null && player != null) {
                        runCatching {
                            val surface = view.holder.surface
                            if (surface != null && surface.isValid) {
                                player.setSurface(surface)
                            }
                        }
                        // Resume if background audio was playing and the
                        // system paused the player while stopped.
                        if (currentSettings.keepAudioInBackground &&
                            currentIsPlaying &&
                            !runCatching { player.isPlaying }.getOrDefault(false)
                        ) {
                            runCatching { view.start() }
                        }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(item.uri) {
        val holder = videoViewHolder
        val client = playbackClient
        onDispose {
            // Leaving the player inside the app stops playback. If the
            // whole activity is being destroyed in the background while
            // background audio is playing, keep it alive under the
            // notification controls instead.
            val keepPlaying = currentSettings.keepAudioInBackground &&
                activity?.isDestroyed == true &&
                !lifecycleOwner.lifecycle.currentState
                    .isAtLeast(Lifecycle.State.STARTED)
            if (!keepPlaying) {
                PlaybackHub.unregister(context.applicationContext, client)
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
            if (currentSettings.keepAudioInBackground) PlaybackHub.refresh()
            delay(200)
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

    // Audio track: Off mutes, a named track is selected on the player,
    // Auto selects the first audio track.
    LaunchedEffect(settings.audioTrack, prepared, audioTrackIndices, ducked) {
        val player = mediaPlayerHolder.value ?: return@LaunchedEffect
        if (!prepared) return@LaunchedEffect
        applyVolume()
        val index = audioTrackIndices[settings.audioTrack]
            ?: if (settings.audioTrack == "Auto") {
                audioTrackIndices.values.firstOrNull()
            } else {
                null
            }
        if (index != null && audioTrackIndices.size > 1) {
            runCatching { player.selectTrack(index) }
        }
    }

    // Quality: a named video stream is selected on the player. Most
    // files have one video stream, which the sheet says honestly.
    LaunchedEffect(settings.quality, prepared, videoTrackIndices) {
        val player = mediaPlayerHolder.value ?: return@LaunchedEffect
        if (!prepared) return@LaunchedEffect
        val index = videoTrackIndices[settings.quality]
        if (index != null && videoTrackIndices.size > 1) {
            runCatching { player.selectTrack(index) }
        }
    }

    // Subtitles: Off deselects embedded tracks, a named embedded track
    // is selected, Auto uses the loaded file when there is one and
    // otherwise the first embedded track. A loaded file name means the
    // overlay reads cues from that file.
    LaunchedEffect(
        settings.subtitleTrack, prepared, subtitleTrackIndices, loadedSubtitle
    ) {
        val player = mediaPlayerHolder.value ?: return@LaunchedEffect
        if (!prepared) return@LaunchedEffect
        val loaded = loadedSubtitle
        val embeddedIndex = when {
            settings.subtitleTrack == "Off" -> null
            loaded != null && settings.subtitleTrack == loaded.name -> null
            settings.subtitleTrack == "Auto" ->
                if (loaded != null) null else subtitleTrackIndices.values.firstOrNull()
            else -> subtitleTrackIndices[settings.subtitleTrack]
        }
        if (embeddedIndex != null) {
            runCatching { player.selectTrack(embeddedIndex) }
        } else {
            subtitleTrackIndices.values.forEach { index ->
                runCatching { player.deselectTrack(index) }
            }
            if (settings.subtitleTrack == "Off" ||
                (loaded != null && settings.subtitleTrack == loaded.name) ||
                (settings.subtitleTrack == "Auto" && loaded != null)
            ) {
                embeddedCueText = null
            }
        }
    }

    LaunchedEffect(equalizerState, audioSessionId) {
        if (audioSessionId > 0) equalizerController.bind(audioSessionId, equalizerState)
    }

    val captionsOn = settings.subtitleTrack != "Off"
    val loaded = loadedSubtitle
    val loadedCueText = if (
        captionsOn && loaded != null &&
        (settings.subtitleTrack == "Auto" || settings.subtitleTrack == loaded.name)
    ) {
        SubtitleParser.cueAt(loaded.cues, positionMs)?.text
    } else {
        null
    }
    val captionText = loadedCueText
        ?: if (captionsOn) embeddedCueText ?: item.subtitleText else null
    val sheetTrackOptions = PlayerTrackOptions(
        qualityOptions = qualityOptions,
        qualityNote = qualityNote,
        audioTrackOptions = audioTrackOptions,
        audioTrackNote = audioTrackNote,
        subtitleTrackOptions = listOf("Off", "Auto") + embeddedSubtitleLabels +
            listOfNotNull(loaded?.name),
        subtitleNote = when {
            loaded != null ->
                "Loaded file: ${loaded.name} (${loaded.cues.size} lines). " +
                    "Auto uses the loaded file."
            embeddedSubtitleLabels.isNotEmpty() -> ""
            else -> "No subtitle tracks in this file. " +
                "Load a subtitle file to show captions."
        }
    )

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
                                // Real tracks from the file for the
                                // quality, audio and subtitle sheets.
                                val trackLabels = readPlayerTracks(player)
                                videoTrackIndices = trackLabels.video
                                audioTrackIndices = trackLabels.audio
                                subtitleTrackIndices = trackLabels.subtitles
                                embeddedSubtitleLabels =
                                    trackLabels.subtitles.keys.toList()
                                qualityOptions =
                                    listOf("Auto") + trackLabels.video.keys
                                qualityNote = if (trackLabels.video.size <= 1) {
                                    "This file has one video stream, so there " +
                                        "is no other quality to switch to."
                                } else {
                                    ""
                                }
                                audioTrackOptions =
                                    listOf("Off", "Auto") + trackLabels.audio.keys
                                audioTrackNote = if (trackLabels.audio.size <= 1) {
                                    "This file has one audio track, so there " +
                                        "is no other track to switch to. " +
                                        "Off mutes the video."
                                } else {
                                    ""
                                }
                                runCatching {
                                    player.setOnTimedTextListener { _, text ->
                                        embeddedCueText = text?.text
                                            ?.takeIf { it.isNotBlank() }
                                    }
                                }
                                if (Build.VERSION.SDK_INT >= 28) {
                                    runCatching {
                                        player.setOnSubtitleDataListener { _, data ->
                                            val raw = runCatching {
                                                String(
                                                    data.data,
                                                    Charsets.UTF_8
                                                )
                                            }.getOrDefault("")
                                            val readable = raw.trim().takeIf {
                                                it.isNotBlank() && it.all { ch ->
                                                    !ch.isISOControl() || ch == '\n'
                                                }
                                            }
                                            if (readable != null) {
                                                embeddedCueText = readable
                                            }
                                        }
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

        // Caption line: loaded subtitle file cue, embedded cue, or the
        // static caption text passed in by the caller.
        if (!captionText.isNullOrBlank()) {
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(
                        bottom = if (inPip) 16.dp else 168.dp,
                        start = 24.dp, end = 24.dp
                    )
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
                    captionText.orEmpty(),
                    color = Color.White,
                    fontSize = (16f * settings.subtitleTextSizePercent / 100f).sp,
                    lineHeight = (21f * settings.subtitleTextSizePercent / 100f).sp,
                    textAlign = TextAlign.Center
                )
            }
        }

        // Centre HUD pill.
        AnimatedVisibility(
            visible = hudLabel != null,
            // .viewer-hud transition opacity/transform .18s
            // var(--ease), scale .94->1 (HTML:2934-2935,3128-3129)
            enter = fadeIn(tween(180, easing = TcEase)) +
                scaleIn(tween(180, easing = TcEase), initialScale = 0.94f),
            exit = fadeOut(tween(180, easing = TcEase)) +
                scaleOut(tween(180, easing = TcEase), targetScale = 0.94f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Row(
                Modifier.clip(CircleShape)
                    .background(Color(0xFF080C14).copy(alpha = 0.74f))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                    .padding(horizontal = 17.dp, vertical = 11.dp),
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
                Text(
                    hudLabel.orEmpty(),
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                val fraction = hudFraction
                if (fraction != null) {
                    Spacer(Modifier.width(10.dp))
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

        if (locked && !inPip) {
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

        // Chrome split per UI file: top slides up 14px, centre controls
        // fade only, seek slides down 10px, bottom bar down 14px, all
        // opacity+transform .25s var(--ease) (HTML:2908-2926,3124).
        val videoChromeVisible = chromeVisible && !locked && !inPip
        val chrome14Px = with(LocalDensity.current) { 14.dp.roundToPx() }
        val seek10Px = with(LocalDensity.current) { 10.dp.roundToPx() }
        AnimatedVisibility(
            visible = videoChromeVisible,
            enter = fadeIn(tween(250, easing = TcEase)) +
                slideInVertically(tween(250, easing = TcEase)) { -chrome14Px },
            exit = fadeOut(tween(250, easing = TcEase)) +
                slideOutVertically(tween(250, easing = TcEase)) { -chrome14Px },
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.78f),
                                0.68f to Color.Black.copy(alpha = 0.38f),
                                1f to Color.Transparent
                            )
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp)
                        .padding(top = 8.dp, bottom = 28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    IconButton(onClick = onClose, modifier = Modifier.size(40.dp, 44.dp)) {
                        Icon(
                            Icons.Default.ArrowBack, "Back",
                            tint = Color.White, modifier = Modifier.size(24.dp)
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
                    IconButton(modifier = Modifier.size(40.dp, 44.dp), onClick = {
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
                    IconButton(modifier = Modifier.size(40.dp, 44.dp), onClick = { interact(); showSpeed = true }) {
                        Icon(
                            Icons.Default.Speed, "Playback speed",
                            tint = Color.White, modifier = Modifier.size(24.dp)
                        )
                    }
                    IconButton(modifier = Modifier.size(40.dp, 44.dp), onClick = {
                        interact()
                        val act = activity
                        val entered = act != null && PipController.enter(act)
                        if (!entered) {
                            onPictureInPicture()
                            Toast.makeText(
                                context,
                                "Picture in picture is not available on this device.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }) {
                        Icon(
                            Icons.Default.PictureInPictureAlt, "Picture in picture",
                            tint = Color.White, modifier = Modifier.size(24.dp)
                        )
                    }
                    IconButton(modifier = Modifier.size(40.dp, 44.dp), onClick = { interact(); showMore = true }) {
                        Icon(
                            Icons.Default.MoreVert, "More",
                            tint = Color.White, modifier = Modifier.size(24.dp)
                        )
                    }
                }

        }
        AnimatedVisibility(
            visible = videoChromeVisible,
            enter = fadeIn(tween(250, easing = TcEase)),
            exit = fadeOut(tween(250, easing = TcEase)),
            modifier = Modifier.align(Alignment.Center)
        ) {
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
                            .pressScaleClick(pressedScale = 0.94f, onClick = { togglePlay() }),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(46.dp)
                                .offset(x = if (isPlaying) 0.dp else 4.dp)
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

        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            AnimatedVisibility(
                visible = videoChromeVisible,
                enter = fadeIn(tween(250, easing = TcEase)) +
                    slideInVertically(tween(250, easing = TcEase)) { seek10Px },
                exit = fadeOut(tween(250, easing = TcEase)) +
                    slideOutVertically(tween(250, easing = TcEase)) { seek10Px }
            ) {
                Column(
                    Modifier.fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .padding(top = 10.dp, bottom = 2.dp)
                ) {
                    val fraction = scrubbing ?: if (durationMs > 0) {
                        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    // .viewer-seek track h4 margin0 7, fill #2f7df6,
                    // knob 16 white (HTML:2830-2832,3125-3127,3172)
                    TcHtmlSlider(
                        value = fraction,
                        onValueChange = { scrubbing = it; interact() },
                        onValueChangeFinished = {
                            scrubbing?.let { seekTo((it * durationMs).toLong()) }
                            scrubbing = null
                            interact()
                        },
                        height = 16.dp,
                        trackHeight = 4.dp,
                        trackInset = 7.dp,
                        activeColor = Color(0xFF2F7DF6),
                        inactiveColor = Color.White.copy(alpha = 0.42f),
                        thumbWidth = 16.dp,
                        thumbHeight = 16.dp,
                        thumbColor = Color.White,
                        thumbShadow = true,
                        sliderDescription = "Seek"
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 7.dp)) {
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
                }
            }
            Spacer(Modifier.height(4.dp))
            AnimatedVisibility(
                visible = videoChromeVisible,
                enter = fadeIn(tween(250, easing = TcEase)) +
                    slideInVertically(tween(250, easing = TcEase)) { chrome14Px },
                exit = fadeOut(tween(250, easing = TcEase)) +
                    slideOutVertically(tween(250, easing = TcEase)) { chrome14Px }
            ) {
                    Row(
                        Modifier.fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    0.30f to Color.Black.copy(alpha = 0.35f),
                                    1f to Color.Black.copy(alpha = 0.82f)
                                )
                            )
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp)
                            .padding(top = 4.dp, bottom = 10.dp),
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

    if (showMore) {
        VideoPlayerMoreSheet(
            state = settings,
            onStateChange = onSettingsChange,
            onDismiss = { showMore = false },
            isUploaded = uploadedNow,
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
                if (uploadedNow) {
                    if (onDownload != null) onDownload(item)
                    else downloadViewerItem(context, transferScope, item)
                } else {
                    // Built-in upload, so success switches More to Download.
                    uploadViewerItem(context, transferScope, item) {
                        uploadedNow = true
                    }
                }
            },
            onShare = {
                suppressPipForExternalScreen()
                if (onShare != null) onShare(item)
                else launchViewerShare(context, item, isVideo = true)
            },
            onOpenWithAnotherApp = {
                suppressPipForExternalScreen()
                if (onOpenWithAnotherApp != null) onOpenWithAnotherApp(item)
                else launchViewerOpenWith(context, item)
            },
            onRotateScreen = { cycleRotation() },
            onLoadSubtitleFile = { loadSubtitleFile() },
            trackOptions = sheetTrackOptions,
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
            onLoadSubtitleFile = { loadSubtitleFile() },
            trackOptions = sheetTrackOptions,
            darkTheme = darkTheme
        )
    }
}
