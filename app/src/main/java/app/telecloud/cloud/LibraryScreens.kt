package app.telecloud.cloud

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import kotlin.math.hypot
import kotlin.math.roundToInt

data class MediaItem(val id: Long, val uri: Uri, val isVideo: Boolean, val bucket: String, val dateAdded: Long, val name: String = "", val sizeBytes: Long = -1L, val durationMs: Long = 0L)

/**
 * Starred device media, keyed by content uri. Written by the photo
 * viewer's Star row and read by the gallery Starred only filter, so the
 * two stay in sync on this device.
 */
internal object MediaStars {
    private fun prefs(context: Context) =
        context.getSharedPreferences("telecloud_media_stars", Context.MODE_PRIVATE)

    fun load(context: Context): Set<String> =
        prefs(context).getStringSet("starred_uris", emptySet()).orEmpty().toSet()

    fun isStarred(context: Context, uri: Uri): Boolean = uri.toString() in load(context)

    /** Toggles and returns the new starred state. */
    fun toggle(context: Context, uri: Uri): Boolean {
        val current = load(context).toMutableSet()
        val key = uri.toString()
        val nowStarred = if (key in current) {
            current.remove(key); false
        } else {
            current.add(key); true
        }
        prefs(context).edit().putStringSet("starred_uris", current).apply()
        return nowStarred
    }
}


internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var unit = units[0]
    for (u in units) { unit = u; if (value < 1024) break; value /= 1024 }
    return String.format(java.util.Locale.US, "%.1f %s", value, unit)
}

/** Glass + neumorphic surface from the UI file, following the Sector A
 *  light/dark palette: translucent gradient, hairline, soft raised shadow. */
@Composable
internal fun Modifier.tcGlass(radius: Int = 20): Modifier {
    val palette = tcCurrentPalette()
    return this
        .shadow(8.dp, RoundedCornerShape(radius.dp), clip = false)
        .clip(RoundedCornerShape(radius.dp))
        .background(Brush.linearGradient(palette.glassStrong))
        .border(1.dp, palette.glassLine, RoundedCornerShape(radius.dp))
}

/** Palette colours for Sector D screens, so text/icons keep contrast in
 *  both light and dark themes. */
internal val TcInkNow: Color @Composable get() = tcCurrentPalette().ink
internal val TcMutedNow: Color @Composable get() = tcCurrentPalette().muted
internal val TcCardNow: Color @Composable get() =
    if (LocalTcDarkTheme.current) Color(0xFF182130) else TcCard
internal val TcSelectedNow: Color @Composable get() =
    if (LocalTcDarkTheme.current) Color.White else TcInk
internal val TcSelectedFgNow: Color @Composable get() =
    if (LocalTcDarkTheme.current) TcInk else Color.White

/** Oval (arch) cover shape used by People in the UI file. */
internal val TcOvalShape = RoundedCornerShape(
    topStartPercent = 50, topEndPercent = 50, bottomStartPercent = 46, bottomEndPercent = 46
)

private fun imagesPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
    else Manifest.permission.READ_EXTERNAL_STORAGE

private fun videoPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
    else Manifest.permission.READ_EXTERNAL_STORAGE

private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun queryMedia(context: Context, images: Boolean, limit: Int): List<MediaItem> {
    val collection = if (images) MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    val idCol = if (images) MediaStore.Images.Media._ID else MediaStore.Video.Media._ID
    val bucketCol = if (images) MediaStore.Images.Media.BUCKET_DISPLAY_NAME else MediaStore.Video.Media.BUCKET_DISPLAY_NAME
    val dateCol = if (images) MediaStore.Images.Media.DATE_ADDED else MediaStore.Video.Media.DATE_ADDED
    val nameCol = if (images) MediaStore.Images.Media.DISPLAY_NAME else MediaStore.Video.Media.DISPLAY_NAME
    val sizeCol = if (images) MediaStore.Images.Media.SIZE else MediaStore.Video.Media.SIZE
    val durationCol = if (images) null else MediaStore.Video.Media.DURATION
    val result = mutableListOf<MediaItem>()
    try {
        context.contentResolver.query(
            collection, listOfNotNull(idCol, bucketCol, dateCol, nameCol, sizeCol, durationCol).toTypedArray(), null, null, "$dateCol DESC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(idCol)
            val bucketIdx = cursor.getColumnIndex(bucketCol)
            val dateIdx = cursor.getColumnIndex(dateCol)
            val nameIdx = cursor.getColumnIndex(nameCol)
            val sizeIdx = cursor.getColumnIndex(sizeCol)
            val durationIdx = durationCol?.let { cursor.getColumnIndex(it) } ?: -1
            while (cursor.moveToNext() && result.size < limit) {
                val id = cursor.getLong(idIdx)
                result.add(
                    MediaItem(
                        id = id,
                        uri = ContentUris.withAppendedId(collection, id),
                        isVideo = !images,
                        bucket = if (bucketIdx >= 0) cursor.getString(bucketIdx).orEmpty() else "",
                        dateAdded = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L,
                        name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else "",
                        sizeBytes = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else -1L,
                        durationMs = if (durationIdx >= 0) cursor.getLong(durationIdx) else 0L
                    )
                )
            }
        }
    } catch (_: Exception) { }
    return result
}

fun loadThumbnailBitmap(context: Context, uri: Uri, sizePx: Int): Bitmap? {
    return try {
        if (Build.VERSION.SDK_INT >= 29) {
            context.contentResolver.loadThumbnail(uri, Size(sizePx, sizePx), null)
        } else {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                val bytes = input.readBytes()
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= sizePx && bounds.outHeight / (sample * 2) >= sizePx) sample *= 2
                BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            }
        }
    } catch (_: Exception) { null }
}

@Composable
fun MediaThumb(item: MediaItem, modifier: Modifier = Modifier, corner: Int = 14, oval: Boolean = false) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, item.uri) {
        value = withContext(Dispatchers.IO) { loadThumbnailBitmap(context, item.uri, 320) }
    }
    val thumbShape = if (oval) TcOvalShape else RoundedCornerShape(corner.dp)
    Box(
        modifier.clip(thumbShape).background(TcSkeletonNow)
            .border(1.dp, Color.White.copy(alpha = 0.42f), thumbShape),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        val thumbAlpha by animateFloatAsState(
            if (bmp != null) 1f else 0f, tween(250, easing = TcEase), label = "thumbFade"
        )
        if (bmp != null) {
            Image(
                bmp.asImageBitmap(), null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = thumbAlpha }
            )
        } else {
            Icon(
                if (item.isVideo) Icons.Default.Videocam else Icons.Default.Image,
                null, tint = TcMutedNow
            )
        }
        if (item.isVideo) {
            Row(
                // UI file .vbadge (HTML:324): left/bottom 7, bg
                // rgba(10,14,20,.72), padding 2x9, font 12.5, duration.
                Modifier.align(Alignment.BottomStart).padding(7.dp)
                    .clip(CircleShape).background(Color(0xFF0A0E14).copy(alpha = 0.72f))
                    .padding(horizontal = 9.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(5.dp))
                Text(
                    if (item.durationMs > 0) {
                        val totalSec = item.durationMs / 1000
                        "%d:%02d".format(totalSec / 60, totalSec % 60)
                    } else "Video",
                    color = Color.White, fontSize = 12.5.sp
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(hasPermission(context, imagesPermission()) || hasPermission(context, videoPermission()))
    }
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        granted = result.values.any { it }
        denied = !granted
    }
    var items by remember { mutableStateOf<List<MediaItem>?>(null) }
    var segment by remember { mutableStateOf("All") }
    var source by remember { mutableStateOf("All") }
    var gridColumns by remember { mutableIntStateOf(3) }
    var sortMode by remember { mutableStateOf("new") }
    var starredOnly by remember { mutableStateOf(false) }
    var starredUris by remember { mutableStateOf(MediaStars.load(context)) }
    var selectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val galleryListState = rememberLazyListState()
    var playingVideo by remember { mutableStateOf<MediaItem?>(null) }
    var viewingPhoto by remember { mutableStateOf<MediaItem?>(null) }
    TcOverlayBack(enabled = playingVideo != null, hideNav = true) { playingVideo = null }
    TcOverlayBack(enabled = viewingPhoto != null, hideNav = true) { viewingPhoto = null }
    // Pinch density: live scale while pinching, clicks suppressed briefly after.
    var pinchScale by remember { mutableFloatStateOf(1f) }
    // Column-change indicator is an in-app plain-text pill (UI file
    // .toast: textContent only, HTML:4345). Android Toast.makeText lets
    // the OEM (MIUI on the test phone) stamp the TeleCloud logo into
    // the pill, which the UI file never shows.
    var columnsToast by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var columnsToastText by remember { mutableStateOf("") }
    LaunchedEffect(columnsToast) {
        val shown = columnsToast
        if (shown != null) {
            columnsToastText = shown.first
            delay(2600) // UI file toast timeout, HTML:4345
            columnsToast = null
        }
    }
    var suppressClickUntil by remember { mutableLongStateOf(0L) }
    var pendingDeleteIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK && pendingDeleteIds.isNotEmpty()) {
            items = items.orEmpty().filter { "${it.isVideo}-${it.id}" !in pendingDeleteIds }
            selectedIds = emptySet(); selectMode = false
            Toast.makeText(context, "Deleted", Toast.LENGTH_SHORT).show()
        }
        pendingDeleteIds = emptySet()
    }
    fun shareSelected() {
        val uris = items.orEmpty()
            .filter { "${it.isVideo}-${it.id}" in selectedIds }.map { it.uri }
        if (uris.isEmpty()) {
            Toast.makeText(context, "Select items to share first", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val send = android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(android.content.Intent.createChooser(send, "Share media"))
        } catch (_: Exception) { }
    }
    fun deleteItems(targets: List<MediaItem>) {
        if (targets.isEmpty()) return
        if (Build.VERSION.SDK_INT < 30) {
            Toast.makeText(context, "Deleting needs Android 11 or newer.", Toast.LENGTH_LONG).show()
            return
        }
        pendingDeleteIds = targets.map { "${it.isVideo}-${it.id}" }.toSet()
        try {
            val request = MediaStore.createDeleteRequest(
                context.contentResolver, targets.map { it.uri }
            )
            deleteLauncher.launch(
                androidx.activity.result.IntentSenderRequest.Builder(request.intentSender).build()
            )
        } catch (_: Exception) {
            pendingDeleteIds = emptySet()
            Toast.makeText(context, "Could not start delete.", Toast.LENGTH_LONG).show()
        }
    }

    var confirmDeleteSelected by remember { mutableStateOf(false) }
    fun deleteSelected() {
        if (selectedIds.isEmpty()) {
            Toast.makeText(context, "Select items to delete first", Toast.LENGTH_SHORT).show()
        } else {
            confirmDeleteSelected = true
        }
    }
    if (confirmDeleteSelected) {
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { confirmDeleteSelected = false },
            title = {
                TcWindowBackdropBlur()
                Text(
                    "Delete ${selectedIds.size} items?",
                    fontWeight = FontWeight.Bold, color = TcInkNow
                )
            },
            text = {
                Text(
                    "They move to the recycle bin for 30 days.",
                    color = TcMutedNow
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteSelected = false
                    deleteItems(
                        items.orEmpty().filter { "${it.isVideo}-${it.id}" in selectedIds }
                    )
                }) { Text("Delete", color = Color(0xFFB3261E), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSelected = false }) {
                    Text("Cancel", color = TcMutedNow)
                }
            }
        )
    }

    LaunchedEffect(granted) {
        if (granted) {
            items = withContext(Dispatchers.IO) {
                val merged = mutableListOf<MediaItem>()
                if (hasPermission(context, imagesPermission())) merged += queryMedia(context, true, 900)
                if (hasPermission(context, videoPermission())) merged += queryMedia(context, false, 450)
                merged.sortedByDescending { it.dateAdded }
            }
        }
    }

    var playerSettings by remember { mutableStateOf(PlayerSettingsState()) }
    val uploadScope = rememberCoroutineScope()
    fun uploadMedia(item: MediaItem) {
        val manager = TelegramClientHub.get(context)
        if (!manager.isAuthorized) {
            Toast.makeText(context, "Connect Telegram first, then upload.", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(context, "Uploading to TeleCloud...", Toast.LENGTH_SHORT).show()
        uploadScope.launch {
            val localPath = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = java.io.File(context.cacheDir, "uploads").apply { mkdirs() }
                    val safeName = item.name.ifBlank { "file-${item.id}" }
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
                    items = listOf(UploadItem(localPath, item.name.ifBlank { "file-${item.id}" },
                        context.contentResolver.getType(item.uri).orEmpty())),
                    deleteSourcesAfterUpload = true,
                    onComplete = { uploaded, failed ->
                        val msg = when {
                            uploaded.isNotEmpty() -> "Uploaded to TeleCloud (original quality)."
                            failed.isNotEmpty() -> "Upload failed: ${failed.first().second}"
                            else -> "Upload did not finish."
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    }
                )
            }
        }
    }
    val playing = playingVideo
    if (playing != null) {
        val videos = items.orEmpty().filter { it.isVideo }
        val videoIndex = videos.indexOfFirst { it.id == playing.id }.coerceAtLeast(0)
        VideoViewerScreen(
            item = ViewerMediaItem(playing.uri, playing.name.ifBlank { playing.bucket }, playing.sizeBytes),
            index = videoIndex,
            total = videos.size.coerceAtLeast(1),
            settings = playerSettings,
            onSettingsChange = { playerSettings = it },
            equalizerState = SharedEqualizer.state,
            onEqualizerStateChange = { SharedEqualizer.state = it },
            fileInfo = PlayerFileInfo(
                name = playing.name.ifBlank { playing.bucket },
                sizeText = if (playing.sizeBytes > 0) formatBytes(playing.sizeBytes) else "",
                location = playing.bucket
            ),
            onClose = { playingVideo = null },
            onUpload = { uploadMedia(playing) },
            onPrevious = if (videoIndex > 0) ({ playingVideo = videos[videoIndex - 1] }) else null,
            onNext = if (videoIndex < videos.lastIndex) ({ playingVideo = videos[videoIndex + 1] }) else null
        )
        return
    }
    val viewing = viewingPhoto
    if (viewing != null) {
        val photos = items.orEmpty().filter { !it.isVideo }
        val photoIndex = photos.indexOfFirst { it.id == viewing.id }.coerceAtLeast(0)
        PhotoViewerScreen(
            items = photos.map {
                ViewerMediaItem(
                    it.uri, it.name.ifBlank { it.bucket }, it.sizeBytes,
                    dateAddedMs = it.dateAdded * 1000L, location = it.bucket
                )
            },
            initialIndex = photoIndex,
            onClose = {
                viewingPhoto = null
                starredUris = MediaStars.load(context)
            },
            onUpload = { viewerItem -> photos.firstOrNull { it.uri == viewerItem.uri }?.let { uploadMedia(it) } },
            onDelete = { viewerItem ->
                photos.firstOrNull { it.uri == viewerItem.uri }?.let { target ->
                    viewingPhoto = null
                    deleteItems(listOf(target))
                }
            }
        )
        return
    }

    val all = items.orEmpty()
    val bySegment = all.filter {
        when (segment) {
            "Photos" -> !it.isVideo
            "Videos" -> it.isVideo
            else -> true
        }
    }
    val sources = listOf("All", "Camera", "Screenshots", "Downloads", "WhatsApp", "Other")
    fun sourceOf(item: MediaItem): String = when {
        item.bucket.contains("camera", true) || item.bucket.equals("DCIM", true) -> "Camera"
        item.bucket.contains("screenshot", true) -> "Screenshots"
        item.bucket.contains("download", true) -> "Downloads"
        item.bucket.contains("whatsapp", true) -> "WhatsApp"
        else -> "Other"
    }
    val visible = bySegment
        .filter { source == "All" || sourceOf(it) == source }
        .filter { !starredOnly || it.uri.toString() in starredUris }
        .let { list ->
            when (sortMode) {
                "old" -> list.sortedBy { it.dateAdded }
                "name" -> list.sortedBy { it.name.ifBlank { it.bucket }.lowercase() }
                else -> list.sortedByDescending { it.dateAdded }
            }
        }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 184.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("Gallery", size = 27)
                Text(
                    when {
                        selectMode -> "${selectedIds.size} selected"
                        items == null -> "On this device"
                        else -> "${all.count { !it.isVideo }} photos \u00b7 ${all.count { it.isVideo }} videos"
                    },
                    color = TcMutedNow, fontSize = 13.5.sp
                )
            }
            BlackCircleButton(
                Icons.Default.GridView,
                "Grid density: $gridColumns columns. Tap to change, or pinch the grid",
                {
                    gridColumns = if (gridColumns >= 5) 2 else gridColumns + 1
                    columnsToast = "$gridColumns columns" to System.currentTimeMillis()
                }
            )
            Spacer(Modifier.width(10.dp))
            var sortMenu by remember { mutableStateOf(false) }
            Box {
                BlackCircleButton(Icons.Default.Tune, "Sort and filter gallery", { sortMenu = true })
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    fun galleryUpdated() {
                        sortMenu = false
                        Toast.makeText(context, "Gallery updated", Toast.LENGTH_SHORT).show()
                    }
                    DropdownMenuItem(
                        text = { Text("Newest first") },
                        trailingIcon = {
                            if (sortMode == "new") Icon(Icons.Default.Check, null)
                        },
                        onClick = { sortMode = "new"; galleryUpdated() }
                    )
                    DropdownMenuItem(
                        text = { Text("Oldest first") },
                        trailingIcon = {
                            if (sortMode == "old") Icon(Icons.Default.Check, null)
                        },
                        onClick = { sortMode = "old"; galleryUpdated() }
                    )
                    DropdownMenuItem(
                        text = { Text("Name A-Z") },
                        trailingIcon = {
                            if (sortMode == "name") Icon(Icons.Default.Check, null)
                        },
                        onClick = { sortMode = "name"; galleryUpdated() }
                    )
                    DropdownMenuItem(
                        text = { Text(if (starredOnly) "Show everything" else "Starred only") },
                        trailingIcon = {
                            if (starredOnly) Icon(Icons.Default.Check, null)
                        },
                        onClick = {
                            starredOnly = !starredOnly
                            starredUris = MediaStars.load(context)
                            galleryUpdated()
                        }
                    )
                }
            }
        }
        // Segmented tabs: glass track, sliding-look dark pill (colour animated)
        Row(
            Modifier.fillMaxWidth().tcGlass(999).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf("All", "Photos", "Videos", "Albums").forEach { label ->
                val selected = segment == label
                val bg by animateColorAsState(
                    if (selected) TcSelectedNow else Color.Transparent, tween(200, easing = TcEase), label = "segBg"
                )
                val fg by animateColorAsState(
                    if (selected) TcSelectedFgNow else TcMutedNow, tween(200, easing = TcEase), label = "segFg"
                )
                Box(
                    Modifier.weight(1f).height(38.dp).clip(CircleShape).background(bg)
                        .pressScaleClick(onClick = { segment = label }),
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = fg)
                }
            }
        }
        if (segment == "All") {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                sources.forEach { label ->
                    val selected = source == label
                    val bg by animateColorAsState(
                        if (selected) TcSelectedNow else TcCardNow,
                        tween(200, easing = TcEase), label = "srcBg"
                    )
                    Box(
                        Modifier.clip(CircleShape).background(bg)
                            .border(
                                1.dp,
                                if (selected) Color.Transparent else Color.White.copy(alpha = 0.85f),
                                CircleShape
                            )
                            .pressScaleClick(onClick = { source = label })
                            .padding(horizontal = 15.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold,
                            color = if (selected) TcSelectedFgNow else TcInkNow, maxLines = 1
                        )
                    }
                }
            }
        }
        // Stable select bar: fixed 48dp height, equal pills, no jump while selecting
        val fadeUpPx = with(LocalDensity.current) { 14.dp.roundToPx() }
        AnimatedVisibility(
            visible = selectMode,
            // UI file .selbar.show fadeup .3s var(--ease) both
            // (HTML:1082,70); hiding is display:none, no exit anim.
            enter = fadeIn(tween(300, easing = TcEase)) +
                slideInVertically(tween(300, easing = TcEase)) { fadeUpPx },
            exit = fadeOut(tween(0))
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                listOf("Share", "Delete", "Cancel").forEach { label ->
                    val isCancel = label == "Cancel"
                    Box(
                        Modifier.weight(1f).height(48.dp).clip(CircleShape)
                            .background(if (isCancel) TcCardNow else TcSelectedNow)
                            .border(
                                1.dp,
                                if (isCancel) Color.White.copy(alpha = 0.85f) else Color.Transparent,
                                CircleShape
                            )
                            .pressScaleClick(onClick = {
                                when (label) {
                                    "Share" -> shareSelected()
                                    "Delete" -> deleteSelected()
                                    else -> { selectMode = false; selectedIds = emptySet() }
                                }
                            }),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold,
                            color = if (isCancel) TcInkNow else TcSelectedFgNow, maxLines = 1
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        when {
            !granted -> {
                EmptyState(
                    Icons.Default.PhotoLibrary, "Gallery needs permission",
                    if (denied) "Permission was denied. Allow photo and video access to see your library."
                    else "Allow photo and video access so TeleCloud can show media on this device."
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Button(
                        onClick = { launcher.launch(arrayOf(imagesPermission(), videoPermission())) },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                    ) { Text("Allow media access", color = TcSelectedFgNow) }
                }
            }
            items == null -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(12) {
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp))
                                .background(TcSkeletonNow)
                        )
                    }
                }
                LoadingState("Loading your photos and videos…")
            }
            segment == "Albums" -> {
                val albums = all.groupBy { it.bucket.ifBlank { "Other" } }
                    .toList().sortedByDescending { it.second.size }
                Spacer(Modifier.height(6.dp))
                if (albums.isEmpty()) {
                    EmptyState(Icons.Default.PhotoLibrary, "No albums yet", "Albums on this device will appear here.")
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(albums, key = { it.first }) { (name, albumItems) ->
                            Column(
                                Modifier.fillMaxWidth().tcGlass(22)
                                    .pressScaleClick(onClick = {
                                        source = when {
                                            name.contains("camera", true) -> "Camera"
                                            name.contains("screenshot", true) -> "Screenshots"
                                            name.contains("download", true) -> "Downloads"
                                            name.contains("whatsapp", true) -> "WhatsApp"
                                            else -> "Other"
                                        }
                                        segment = "All"
                                        Toast.makeText(
                                            context, "$name album", Toast.LENGTH_SHORT
                                        ).show()
                                    })
                                    .padding(start = 9.dp, end = 9.dp, top = 9.dp, bottom = 12.dp)
                            ) {
                                MediaThumb(
                                    albumItems.first(),
                                    Modifier.fillMaxWidth().height(110.dp), corner = 15
                                )
                                Spacer(Modifier.height(9.dp))
                                Text(
                                    name, fontWeight = FontWeight.SemiBold, fontSize = 16.5.sp,
                                    color = TcInkNow, maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 6.dp)
                                )
                                Text(
                                    "${albumItems.size} items", color = TcMutedNow, fontSize = 13.5.sp,
                                    modifier = Modifier.padding(horizontal = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
            visible.isEmpty() -> EmptyState(
                Icons.Default.PhotoLibrary, "Nothing here yet",
                "No photos match this filter."
            )
            else -> {
                val dateFormat = remember {
                    java.text.SimpleDateFormat("EEE, d MMM", java.util.Locale.US)
                }
                val todayStart = remember {
                    val cal = java.util.Calendar.getInstance()
                    cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
                    cal.set(java.util.Calendar.MINUTE, 0)
                    cal.set(java.util.Calendar.SECOND, 0)
                    cal.timeInMillis / 1000
                }
                fun sectionLabel(dateAddedSec: Long): String = when {
                    dateAddedSec >= todayStart -> "Today"
                    dateAddedSec >= todayStart - 86_400 -> "Yesterday"
                    else -> dateFormat.format(java.util.Date(dateAddedSec * 1000))
                }
                val sections = visible.groupBy { sectionLabel(it.dateAdded) }
                val gridGap = when (gridColumns) { 2 -> 8; 5 -> 4; else -> 6 }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val cellDp = (maxWidth.value - gridGap * (gridColumns - 1)) / gridColumns
                    LazyColumn(
                        state = galleryListState,
                        modifier = Modifier.fillMaxSize()
                            .graphicsLayer { scaleX = pinchScale; scaleY = pinchScale }
                            .pointerInput(Unit) {
                                // Two-finger pinch changes density 2-5, like the UI
                                // file: desired = startCols / ratio, live scale
                                // feedback, one-finger scroll left untouched.
                                var startDistance = 0f
                                var startColumns = gridColumns
                                var pinching = false
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val pressed = event.changes.filter { it.pressed }
                                        if (pressed.size >= 2) {
                                            val distance = hypot(
                                                pressed[0].position.x - pressed[1].position.x,
                                                pressed[0].position.y - pressed[1].position.y
                                            )
                                            if (!pinching) {
                                                pinching = true
                                                startDistance = distance.coerceAtLeast(1f)
                                                startColumns = gridColumns
                                            } else if (distance > 0f) {
                                                val desired = (startColumns / (distance / startDistance))
                                                    .coerceIn(2f, 5f)
                                                val target = desired.roundToInt().coerceIn(2, 5)
                                                if (target != gridColumns) gridColumns = target
                                                pinchScale = (target / desired).coerceIn(0.82f, 1.22f)
                                            }
                                            suppressClickUntil = System.currentTimeMillis() + 350
                                            pressed.forEach { it.consume() }
                                        } else if (pinching) {
                                            pinching = false
                                            pinchScale = 1f
                                            suppressClickUntil = System.currentTimeMillis() + 350
                                            columnsToast =
                                                "$gridColumns columns" to System.currentTimeMillis()
                                        }
                                    }
                                }
                            }
                    ) {
                        sections.forEach { (label, sectionItems) ->
                            item(key = "section-$label") {
                                Row(
                                    Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 18.dp, bottom = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        label, fontWeight = FontWeight.Bold, fontSize = 20.sp,
                                        color = TcInkNow, modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = {
                                        // UI file: Select toggles selecting,
                                        // the label becomes Done while selecting.
                                        selectMode = !selectMode
                                        if (!selectMode) selectedIds = emptySet()
                                    }) {
                                        Text(
                                            if (selectMode) "Done" else "Select",
                                            color = TcMutedNow, fontSize = 16.sp
                                        )
                                    }
                                }
                            }
                            item(key = "grid-$label") {
                                val rows = (sectionItems.size + gridColumns - 1) / gridColumns
                                val gridHeight = rows * cellDp + (rows - 1).coerceAtLeast(0) * gridGap
                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(gridColumns),
                                    horizontalArrangement = Arrangement.spacedBy(gridGap.dp),
                                    verticalArrangement = Arrangement.spacedBy(gridGap.dp),
                                    userScrollEnabled = false,
                                    modifier = Modifier.fillMaxWidth().height(gridHeight.dp)
                                ) {
                                    items(sectionItems, key = { "${it.isVideo}-${it.id}" }) { item ->
                                        val key = "${item.isVideo}-${item.id}"
                                        // Exact square cell for every row
                                        // (UI file .photogrid .cell
                                        // aspect-ratio:1, HTML:322-323).
                                        // aspectRatio(1f) alone on the
                                        // thumb left the cell width loose,
                                        // so the bitmap's own aspect drove
                                        // the measured height: wide
                                        // thumbnails made a short/wide
                                        // first row while portrait rows
                                        // looked square. Pinning the cell
                                        // to cellDp x cellDp and filling
                                        // it makes all rows uniform at
                                        // any column count.
                                        Box(
                                            Modifier.size(cellDp.dp)
                                                .animateItem(placementSpec = tween(340, easing = TcEase))
                                        ) {
                                            MediaThumb(
                                                item,
                                                Modifier.fillMaxSize()
                                                    .then(
                                                        if (selectMode && key in selectedIds) {
                                                            Modifier.border(3.dp, TcBlue, RoundedCornerShape(14.dp))
                                                        } else Modifier
                                                    )
                                                    .combinedClickable(
                                                        onClick = {
                                                            if (System.currentTimeMillis() < suppressClickUntil) {
                                                                return@combinedClickable
                                                            }
                                                            if (selectMode) {
                                                                selectedIds = if (key in selectedIds) {
                                                                    selectedIds - key
                                                                } else selectedIds + key
                                                            } else if (item.isVideo) {
                                                                playingVideo = item
                                                            } else {
                                                                viewingPhoto = item
                                                            }
                                                        },
                                                        onLongClick = {
                                                            selectMode = true
                                                            selectedIds = selectedIds + key
                                                        }
                                                    )
                                            )
                                            if (selectMode) {
                                                val badgeSize = if (gridColumns >= 5) 20 else 25
                                                Box(
                                                    Modifier.align(Alignment.TopEnd)
                                                        .padding(if (gridColumns >= 5) 4.dp else 7.dp)
                                                        .size(badgeSize.dp)
                                                        .clip(CircleShape)
                                                        .background(
                                                            if (key in selectedIds) TcBlue
                                                            else Color.Black.copy(alpha = 0.45f)
                                                        )
                                                        .border(2.dp, Color.White.copy(alpha = 0.9f), CircleShape),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    if (key in selectedIds) {
                                                        Icon(
                                                            Icons.Default.Check, null, tint = Color.White,
                                                            modifier = Modifier.size(14.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    // UI file .toast (HTML:462-463,1616): dark pill, plain white text,
    // centred, bottom 92px above the nav. No icon/logo.
    val toastSlidePx = with(LocalDensity.current) { 14.dp.roundToPx() }
    AnimatedVisibility(
        visible = columnsToast != null,
        // toast-in .36s var(--spring) (HTML:579), translateY 14->0;
        // hiding removes .show (display:none), no exit anim.
        enter = fadeIn(tween(360, easing = TcSpringEasing)) +
            slideInVertically(tween(360, easing = TcSpringEasing)) { toastSlidePx },
        exit = fadeOut(tween(0)),
        modifier = Modifier.align(Alignment.BottomCenter)
            .padding(bottom = 92.dp)
    ) {
        Box(
            Modifier.clip(CircleShape).background(TcInk)
                .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                .padding(horizontal = 19.dp, vertical = 11.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                columnsToastText, color = Color.White,
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
            )
        }
    }
    }
}

private data class FacePhoto(val item: MediaItem, val faceCount: Int)

/** A person group ready to show: its photos, cover and display name. */
private data class PersonEntry(
    val group: PersonGroup,
    val name: String,
    val photos: List<FacePhoto>,
    val cover: FacePhoto
)

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun PeopleScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasPermission(context, imagesPermission())) }
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok -> granted = ok; denied = !ok }

    var scanning by remember { mutableStateOf(false) }
    var scanned by remember { mutableIntStateOf(0) }
    var totalToScan by remember { mutableIntStateOf(0) }
    var scanError by remember { mutableStateOf<String?>(null) }
    val peopleGridState = rememberLazyGridState()
    var selectedFaceIds by remember { mutableStateOf<Set<String>?>(null) }
    TcOverlayBack(enabled = selectedFaceIds != null) { selectedFaceIds = null }
    var showFaceSettings by remember { mutableStateOf(false) }
    val appSettings = remember { AppSettings(context) }
    var faceDetectionOn by remember { mutableStateOf(appSettings.faceDetection) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

    // Same-person grouping runs on this device only (see PeopleGrouping.kt).
    // Faces, embeddings and every user correction stay in app-private
    // storage and are never uploaded.
    val store = remember { PeopleGroupingStore(context) }
    var indexState by remember { mutableStateOf(store.load()) }
    // Cache first: the persisted assignment (or, for an older index,
    // clustering the stored faces) renders immediately. Opening People
    // never waits for a face scan.
    val cachedGroups = remember {
        val cached = indexState.cachedPeople.ifEmpty {
            if (indexState.faces.isEmpty()) emptyList()
            else PeopleGrouping.cluster(indexState)
        }
        cached.filter { !it.hidden }.takeIf { it.isNotEmpty() }
    }
    var photoItems by remember {
        mutableStateOf(
            cachedGroups.orEmpty().flatMap { it.photoIds }.distinct()
                .associateWith { photoId ->
                    MediaItem(
                        id = photoId,
                        uri = ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photoId
                        ),
                        isVideo = false, bucket = "", dateAdded = 0L
                    )
                }
        )
    }
    var groups by remember { mutableStateOf(cachedGroups) }
    var autoCheckDone by remember { mutableStateOf(false) }
    val peoplePrefs = remember {
        context.getSharedPreferences("telecloud_people", Context.MODE_PRIVATE)
    }

    fun refreshGroups() {
        val assignment = PeopleGrouping.cluster(indexState)
        indexState.cachedPeople = assignment
        groups = assignment
            .filter { group -> !group.hidden && group.photoIds.any { it in photoItems } }
    }

    val faceCountByPhoto = remember(indexState.faces) {
        indexState.faces.groupingBy { it.photoId }.eachCount()
    }

    fun entryOf(group: PersonGroup): PersonEntry? {
        val photos = group.photoIds.mapNotNull { photoItems[it] }
            .sortedByDescending { it.dateAdded }
            .map { FacePhoto(it, faceCountByPhoto[it.id] ?: 1) }
        if (photos.isEmpty()) return null
        val cover = photos.firstOrNull { it.item.id == group.coverPhotoId } ?: photos.first()
        return PersonEntry(
            group = group,
            name = group.name?.takeIf { it.isNotBlank() }
                ?: if (group.uncertain) "Uncertain" else "Unnamed",
            photos = photos,
            cover = cover
        )
    }

    suspend fun runScan(force: Boolean) {
        if (scanning) return
        scanning = true; scanned = 0; totalToScan = 0; scanError = null
        try {
            val photos = withContext(Dispatchers.IO) { queryMedia(context, true, 300) }
            photoItems = photos.associateBy { it.id }
            if (!force) {
                migrateLegacyPeopleDecisions(context, indexState)
                refreshGroups()
            }
            indexState = indexPeoplePhotos(context, photos, indexState, force) { done, total ->
                scanned = done; totalToScan = total
            }
            migrateLegacyPeopleDecisions(context, indexState)
            refreshGroups()
            indexState.lastPeople = groups?.size ?: 0
            store.save(indexState)
            peoplePrefs.edit()
                .putInt("last_scanned", indexState.lastScanned)
                .putInt("last_with_faces", indexState.lastWithFaces)
                .putInt("last_people", indexState.lastPeople)
                .putLong("last_scan_ms", indexState.lastScanMs)
                .apply()
        } catch (e: Exception) {
            scanError = "Face scan could not finish: ${e.message ?: "unknown error"}"
            if (groups == null) groups = emptyList()
        }
        scanning = false
    }

    val scope = rememberCoroutineScope()
    LaunchedEffect(granted, faceDetectionOn) {
        if (granted && faceDetectionOn && !autoCheckDone && !scanning) {
            autoCheckDone = true
            runScan(force = false)
        }
    }

    val people = groups.orEmpty().mapNotNull { entryOf(it) }.filter { entry ->
        query.isBlank() || entry.name.contains(query, true) ||
            entry.photos.any { it.item.bucket.contains(query, true) }
    }

    // Selection tracks member face ids, not the cluster key, because the
    // anchor face of a group can change after a merge or a removal.
    val current = selectedFaceIds?.let { selected ->
        groups.orEmpty().mapNotNull { entryOf(it) }
            .filter { entry -> entry.group.faceIds.any { it in selected } }
            .maxByOrNull { entry -> entry.group.faceIds.count { it in selected } }
    }
    if (current != null) {
        PersonDetail(
            person = current,
            others = groups.orEmpty().mapNotNull { entryOf(it) }
                .filter { it.group.key != current.group.key },
            onBack = { selectedFaceIds = null },
            onRename = { newName ->
                PeopleGrouping.rename(indexState, current.group, newName)
                store.save(indexState); refreshGroups()
                Toast.makeText(context, "Saved as $newName", Toast.LENGTH_SHORT).show()
            },
            onMerge = { keys ->
                val others = groups.orEmpty().filter { it.key in keys }
                val photoCount = (current.photos.map { it.item.id } +
                    others.flatMap { it.photoIds }).distinct().size
                selectedFaceIds = current.group.faceIds +
                    others.flatMap { it.faceIds }
                PeopleGrouping.merge(indexState, current.group, others)
                store.save(indexState); refreshGroups()
                indexState.lastPeople = groups?.size ?: 0
                store.save(indexState)
                Toast.makeText(
                    context,
                    "Merged ${others.size} ${if (others.size == 1) "person" else "people"} · " +
                        "$photoCount photos",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onChooseCover = { photoId ->
                PeopleGrouping.chooseCover(indexState, current.group, photoId)
                store.save(indexState); refreshGroups()
                Toast.makeText(context, "Cover photo updated", Toast.LENGTH_SHORT).show()
            },
            onRemovePhoto = { photoId ->
                selectedFaceIds = current.group.faceIds -
                    indexState.faces.filter { it.photoId == photoId }
                        .map { it.faceId }.toSet()
                PeopleGrouping.notThisPerson(indexState, current.group, photoId)
                store.save(indexState); refreshGroups()
                val remainingFaceIds = selectedFaceIds.orEmpty()
                val left = groups.orEmpty()
                    .filter { group -> group.faceIds.any { it in remainingFaceIds } }
                    .flatMap { it.photoIds }
                    .distinct()
                    .count { it in photoItems }
                Toast.makeText(context, "Removed · $left photos left", Toast.LENGTH_SHORT).show()
                if (left == 0) selectedFaceIds = null
            },
            onHide = {
                PeopleGrouping.hide(indexState, current.group)
                store.save(indexState); refreshGroups()
                indexState.lastPeople = groups?.size ?: 0
                store.save(indexState)
                selectedFaceIds = null
                Toast.makeText(context, "Person hidden", Toast.LENGTH_SHORT).show()
            }
        )
        return
    }

    if (showFaceSettings) {
        FaceGroupingSettingsScreen(
            detectionOn = faceDetectionOn,
            onToggle = {
                faceDetectionOn = it
                appSettings.faceDetection = it
                if (!it) groups = null else autoCheckDone = false
            },
            onRescan = {
                if (!faceDetectionOn) {
                    Toast.makeText(
                        context, "Turn face detection on first", Toast.LENGTH_SHORT
                    ).show()
                } else {
                    showFaceSettings = false
                    scope.launch { runScan(force = true) }
                }
            },
            onClearResults = {
                store.clear()
                indexState = PeopleIndexState(migratedLegacy = true)
                groups = emptyList()
                selectedFaceIds = null
            },
            onBack = { showFaceSettings = false }
        )
        return
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 184.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SkyCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("People", size = 27)
                Text(
                    when {
                        scanning && groups.isNullOrEmpty() -> "Finding people…"
                        scanning -> "Checking for new photos…"
                        groups != null -> "Grouped by face, automatically"
                        else -> "Grouped by face, on this device"
                    },
                    color = TcMutedNow, fontSize = 13.5.sp
                )
            }
            SkyCircleButton(Icons.Default.Search, "Search people", { searching = !searching })
            Spacer(Modifier.width(10.dp))
            SkyCircleButton(Icons.Default.Tune, "Face grouping settings", { showFaceSettings = true })
        }
        val peopleFadeUpPx = with(LocalDensity.current) { 14.dp.roundToPx() }
        AnimatedVisibility(
            visible = searching,
            // .foldersearch.show fadeup .3s var(--ease) (HTML:1070)
            enter = fadeIn(tween(300, easing = TcEase)) +
                slideInVertically(tween(300, easing = TcEase)) { peopleFadeUpPx },
            exit = fadeOut(tween(0))
        ) {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                singleLine = true, placeholder = { Text("Search people") },
                leadingIcon = { Icon(Icons.Default.Search, null, tint = TcMutedNow) },
                shape = RoundedCornerShape(28.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = TcCardNow,
                    unfocusedContainerColor = TcCardNow,
                    focusedBorderColor = Color.White, unfocusedBorderColor = Color.White,
                    focusedTextColor = TcInkNow, unfocusedTextColor = TcInkNow
                )
            )
        }
        when {
            !faceDetectionOn -> {
                EmptyState(
                    Icons.Default.People, "Face detection is off",
                    "Turn face detection on to group people. Face data never leaves this phone."
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Button(
                        onClick = { showFaceSettings = true },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                    ) { Text("Face Grouping settings", color = TcSelectedFgNow) }
                }
            }
            !granted -> {
                EmptyState(
                    Icons.Default.People, "People needs permission",
                    if (denied) "Permission was denied. Allow photo access to scan for faces on this device."
                    else "Allow photo access so TeleCloud can look for faces in photos on this device. Scanning happens on-device."
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Button(
                        onClick = { launcher.launch(imagesPermission()) },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = TcBlue)
                    ) { Text("Allow photo access", color = Color.White) }
                }
            }
            scanning && groups == null -> {
                LoadingState(
                    if (totalToScan > 0) "Finding faces… scanned $scanned of $totalToScan photos"
                    else "Finding more people…"
                )
                if (totalToScan > 0) {
                    LinearProgressIndicator(
                        progress = { scanned.toFloat() / totalToScan.toFloat() },
                        modifier = Modifier.fillMaxWidth(), color = TcBlue
                    )
                }
            }
            groups == null -> LoadingState("Finding more people…")
            else -> {
                if (scanning && totalToScan > 0) {
                    Text(
                        "Checking new photos… $scanned of $totalToScan",
                        color = TcMutedNow, fontSize = 13.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { scanned.toFloat() / totalToScan.toFloat() },
                        modifier = Modifier.fillMaxWidth(), color = TcBlue
                    )
                    Spacer(Modifier.height(12.dp))
                }
                scanError?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = Color(0xFFB3261E), fontSize = 13.sp)
                }
                Spacer(Modifier.height(14.dp))
                if (people.isEmpty()) {
                    EmptyState(
                        Icons.Default.People, "No people found",
                        if (query.isNotBlank()) "No people match your search."
                        else "Scan your photos to group people by face."
                    )
                    if (query.isBlank()) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Button(
                                onClick = { scope.launch { runScan(force = false) } },
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                            ) { Text("Scan again", color = TcSelectedFgNow) }
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        state = peopleGridState,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(people, key = { it.group.key }) { entry ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.animateItem(placementSpec = tween(300, easing = TcEase))
                                    // .person:active .face scale(.93) (HTML:390)
                                    .pressScaleClick(pressedScale = 0.93f, onClick = { selectedFaceIds = entry.group.faceIds })
                            ) {
                                MediaThumb(
                                    entry.cover.item,
                                    Modifier.size(width = 96.dp, height = 110.dp),
                                    oval = true
                                )
                                Spacer(Modifier.height(9.dp))
                                Text(
                                    entry.name, fontWeight = FontWeight.Normal,
                                    fontSize = 18.sp, color = TcInkNow, maxLines = 1
                                )
                                Text(
                                    if (entry.photos.size == 1) "1 photo"
                                    else "${entry.photos.size} photos",
                                    color = TcMutedNow, fontSize = 14.5.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun SkyCircleButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit
) {
    Box(
        Modifier.size(44.dp).clip(CircleShape)
            .background(
                Brush.linearGradient(listOf(Color(0xFF3DB2F2), Color(0xFF2F9BE8)))
            )
            .border(1.dp, Color.White.copy(alpha = 0.42f), CircleShape)
            .pressScaleClick(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, description, tint = Color.White, modifier = Modifier.size(22.dp)) }
}

@Composable
private fun WhiteCircleButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit
) {
    Box(
        Modifier.size(44.dp).clip(CircleShape)
            .background(Color.White.copy(alpha = 0.92f))
            .border(1.dp, Color.White.copy(alpha = 0.85f), CircleShape)
            .pressScaleClick(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, description, tint = TcInkNow, modifier = Modifier.size(22.dp)) }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun PersonDetail(
    person: PersonEntry,
    others: List<PersonEntry>,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    onMerge: (Set<String>) -> Unit,
    onChooseCover: (Long) -> Unit,
    onRemovePhoto: (Long) -> Unit,
    onHide: () -> Unit
) {
    val context = LocalContext.current
    var sheet by remember { mutableStateOf<String?>(null) }
    var longPressed by remember { mutableStateOf<FacePhoto?>(null) }
    var viewingIndex by remember { mutableStateOf<Int?>(null) }
    val name = person.name
    val photos = person.photos
    val cover = person.cover
    var renameText by remember(name) { mutableStateOf(if (name == "Unnamed") "" else name) }
    var mergeSelection by remember { mutableStateOf<Set<String>>(emptySet()) }

    val viewing = viewingIndex
    if (viewing != null && photos.isNotEmpty()) {
        PhotoViewerScreen(
            items = photos.map {
                ViewerMediaItem(
                    it.item.uri, it.item.name.ifBlank { it.item.bucket }, it.item.sizeBytes,
                    dateAddedMs = it.item.dateAdded * 1000L, location = it.item.bucket
                )
            },
            initialIndex = viewing.coerceIn(0, photos.lastIndex),
            onClose = { viewingIndex = null }
        )
        return
    }

    Column(Modifier.fillMaxSize().padding(bottom = 184.dp)) {
        // Pale gradient detail header with oval cover, like the UI file:
        // #d7e3ef to #e6edf4, ink name, muted count, white circle buttons.
        Column(
            Modifier.fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFFD7E3EF), Color(0xFFE6EDF4))
                    )
                )
                .padding(horizontal = 16.dp)
                .padding(top = 18.dp, bottom = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(Modifier.fillMaxWidth()) {
                WhiteCircleButton(Icons.Default.ArrowBack, "Back to People", onBack)
                Spacer(Modifier.weight(1f))
                WhiteCircleButton(Icons.Default.MoreVert, "Person options", { sheet = "more" })
            }
            Spacer(Modifier.height(6.dp))
            MediaThumb(cover.item, Modifier.size(width = 118.dp, height = 136.dp), oval = true)
            Spacer(Modifier.height(14.dp))
            Text(name, color = TcInk, fontSize = 29.sp, fontWeight = FontWeight.Normal)
            Text(
                if (photos.size == 1) "1 photo with a face" else "${photos.size} photos with faces",
                color = Color(0xFF5B6672), fontSize = 16.5.sp,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(2.dp))
            Text("Photos", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TcInkNow)
            Spacer(Modifier.height(10.dp))
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(photos, key = { it.item.id }) { photo ->
                    MediaThumb(
                        photo.item,
                        Modifier.fillMaxWidth().aspectRatio(1f).combinedClickable(
                            onClick = { viewingIndex = photos.indexOf(photo) },
                            onLongClick = { longPressed = photo }
                        )
                    )
                }
            }
        }
    }

    longPressed?.let { photo ->
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { longPressed = null },
            title = { TcWindowBackdropBlur(); Text("This photo", fontWeight = FontWeight.Bold, color = TcInkNow) },
            text = {
                Column {
                    MediaThumb(photo.item, Modifier.fillMaxWidth().height(170.dp), corner = 20)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "${photo.item.name.ifBlank { photo.item.bucket }} · $name",
                        color = TcMutedNow, fontSize = 14.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    PersonActionRow(Icons.Default.VisibilityOff, "Not this person", "Remove this photo from the group") {
                        longPressed = null; onRemovePhoto(photo.item.id)
                    }
                    PersonActionRow(Icons.Default.Image, "Use as cover", "Show this photo on the person card") {
                        longPressed = null; onChooseCover(photo.item.id)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { longPressed = null }) { Text("Cancel", color = TcInkNow) }
            }
        )
    }

    when (sheet) {
        "more" -> ModalBottomSheet(
            onDismissRequest = { sheet = null },
            containerColor = TcSheetNow, shape = RoundedCornerShape(topStart = 29.dp, topEnd = 29.dp)
        ) {
            TcWindowBackdropBlur()
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                Text(name, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TcInkNow)
                Text("${photos.size} photos", color = TcMutedNow, fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                PersonActionRow(Icons.Default.Edit, "Rename person", "") { sheet = "rename" }
                PersonActionRow(Icons.Default.People, "Merge people", "Combine another face group into this one") {
                    mergeSelection = emptySet(); sheet = "merge"
                }
                PersonActionRow(Icons.Default.Image, "Choose cover photo", "") { sheet = "cover" }
                PersonActionRow(Icons.Default.VisibilityOff, "Not this person", "Remove photos that do not belong") {
                    sheet = "not"
                }
                PersonActionRow(Icons.Default.Share, "Share photos", "Create a share link") {
                    sheet = null
                    try {
                        val send = android.content.Intent(
                            android.content.Intent.ACTION_SEND_MULTIPLE
                        ).apply {
                            type = "image/*"
                            putParcelableArrayListExtra(
                                android.content.Intent.EXTRA_STREAM,
                                ArrayList(photos.map { it.item.uri })
                            )
                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(
                            android.content.Intent.createChooser(send, "Share photos")
                        )
                    } catch (_: Exception) { }
                }
                PersonActionRow(
                    Icons.Default.VisibilityOff, "Hide this person",
                    "Remove from People, keep photos", danger = true
                ) { sheet = "hide" }
            }
        }
        "merge" -> ModalBottomSheet(
            onDismissRequest = { sheet = null },
            containerColor = TcSheetNow, shape = RoundedCornerShape(topStart = 29.dp, topEnd = 29.dp)
        ) {
            TcWindowBackdropBlur()
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                Text("Merge people", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TcInkNow)
                Text("Select people to merge into $name", color = TcMutedNow, fontSize = 14.sp)
                Spacer(Modifier.height(12.dp))
                if (others.isEmpty()) {
                    Text("No other entries to merge.", color = TcMutedNow, fontSize = 14.sp)
                }
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(others, key = { it.group.key }) { other ->
                        val on = other.group.key in mergeSelection
                        Row(
                            Modifier.fillMaxWidth()
                                .pressScaleClick(onClick = {
                                    mergeSelection = if (on) {
                                        mergeSelection - other.group.key
                                    } else mergeSelection + other.group.key
                                })
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MediaThumb(
                                other.cover.item,
                                Modifier.size(width = 46.dp, height = 52.dp), oval = true
                            )
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    other.name, fontWeight = FontWeight.SemiBold,
                                    fontSize = 16.sp, color = TcInkNow
                                )
                                Text(
                                    if (other.photos.size == 1) "1 photo" else "${other.photos.size} photos",
                                    color = TcMutedNow, fontSize = 13.sp
                                )
                            }
                            Box(
                                Modifier.size(28.dp).clip(CircleShape)
                                    .background(if (on) Color(0xFF2F6FE0) else Color.Transparent)
                                    .border(
                                        2.dp,
                                        if (on) Color(0xFF2F6FE0) else TcInkNow.copy(alpha = 0.18f),
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (on) {
                                    Icon(
                                        Icons.Default.Check, null, tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        val ids = mergeSelection
                        sheet = null
                        if (ids.isNotEmpty()) onMerge(ids)
                    },
                    enabled = mergeSelection.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = TcSelectedNow, disabledContainerColor = TcSegmentTrackNow
                    )
                ) {
                    Text(
                        "Merge ${mergeSelection.size} into this person",
                        color = if (mergeSelection.isEmpty()) TcMutedNow else TcSelectedFgNow
                    )
                }
            }
        }
        "cover", "not" -> ModalBottomSheet(
            onDismissRequest = { sheet = null },
            containerColor = TcSheetNow, shape = RoundedCornerShape(topStart = 29.dp, topEnd = 29.dp)
        ) {
            TcWindowBackdropBlur()
            val choosingCover = sheet == "cover"
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                Text(
                    if (choosingCover) "Choose cover photo" else "Not this person",
                    fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TcInkNow
                )
                Text(
                    if (choosingCover) name else "Tap a photo to remove it from $name",
                    color = TcMutedNow, fontSize = 14.sp
                )
                Spacer(Modifier.height(12.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.heightIn(max = 380.dp)
                ) {
                    items(photos, key = { it.item.id }) { photo ->
                        MediaThumb(
                            photo.item,
                            Modifier.fillMaxWidth().aspectRatio(1f).clickable {
                                sheet = null
                                if (choosingCover) onChooseCover(photo.item.id)
                                else onRemovePhoto(photo.item.id)
                            }
                        )
                    }
                }
            }
        }
        "rename" -> AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { sheet = null },
            title = { TcWindowBackdropBlur(); Text("Rename person", fontWeight = FontWeight.Bold, color = TcInkNow) },
            text = {
                Column {
                    Text("Give this face group a name.", color = TcMutedNow, fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = renameText, onValueChange = { renameText = it.take(60) },
                        placeholder = { Text("Name") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = renameText.isNotBlank(),
                    onClick = { sheet = null; onRename(renameText.trim()) }
                ) { Text("Save", color = TcInkNow, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { sheet = null }) { Text("Cancel", color = TcMutedNow) }
            }
        )
        "hide" -> AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { sheet = null },
            title = { TcWindowBackdropBlur(); Text("Hide this person?", fontWeight = FontWeight.Bold, color = TcInkNow) },
            text = { Text("They disappear from People. Photos are not deleted.", color = TcMutedNow) },
            confirmButton = {
                TextButton(onClick = { sheet = null; onHide() }) {
                    Text("Hide", color = Color(0xFFB3261E), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { sheet = null }) { Text("Cancel", color = TcMutedNow) }
            }
        )
    }
}

@Composable
private fun PersonActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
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
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = TcMutedNow, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun FaceGroupingSettingsScreen(
    detectionOn: Boolean,
    onToggle: (Boolean) -> Unit,
    onRescan: () -> Unit,
    onClearResults: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("telecloud_people", Context.MODE_PRIVATE) }
    var scanned by remember { mutableIntStateOf(prefs.getInt("last_scanned", 0)) }
    var withFaces by remember { mutableIntStateOf(prefs.getInt("last_with_faces", 0)) }
    var peopleCount by remember { mutableIntStateOf(prefs.getInt("last_people", 0)) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(bottom = 184.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            WhiteCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            HandHeading("Face Grouping", size = 27)
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
                .background(
                    if (LocalTcDarkTheme.current) TcPaleNow else Color(0xFFE3EEFB)
                )
                .padding(horizontal = 20.dp, vertical = 19.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Face detection", fontWeight = FontWeight.Bold, fontSize = 20.sp,
                    color = TcInkNow, modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = detectionOn, onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(checkedTrackColor = TcBlue)
                )
            }
            Text(
                "Faces are detected and grouped on this device only. Face data " +
                    "never leaves your phone and is not uploaded to Telegram.",
                color = if (LocalTcDarkTheme.current) TcMutedNow else Color(0xFF47617E),
                fontSize = 16.sp, lineHeight = 22.5.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
        Spacer(Modifier.height(22.dp))
        Text("Indexing status", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TcInkNow)
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth().tcGlass(22).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).clip(CircleShape).background(TcSegmentTrackNow),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.Face, null, tint = TcInkNow, modifier = Modifier.size(24.dp)) }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (scanned == 0) "No scan has run yet"
                        else "$peopleCount people found",
                        fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = TcInkNow
                    )
                    Text(
                        if (scanned == 0) "Rebuild the index to look for faces on this device."
                        else "$scanned photos scanned · up to date",
                        color = TcMutedNow, fontSize = 13.5.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onRescan,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
        ) { Text("Rescan photos", color = TcSelectedFgNow, fontWeight = FontWeight.SemiBold) }
        Spacer(Modifier.height(14.dp))
        OutlinedButton(
            onClick = { confirmClear = true },
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = CircleShape,
            border = androidx.compose.foundation.BorderStroke(1.5.dp, Color(0xFFB3261E))
        ) {
            Text("Clear face scan results", color = Color(0xFFB3261E), fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Default.Lock, null, tint = TcMutedNow, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(9.dp))
            Text(
                "Face data never leaves this device. It is not uploaded to Telegram " +
                    "and not stored on any server.",
                color = TcMutedNow, fontSize = 13.sp, lineHeight = 19.sp
            )
        }
    }
    if (confirmClear) {
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { confirmClear = false },
            title = { TcWindowBackdropBlur(); Text("Clear face scan results?") },
            text = { Text("People groups are removed. Photos stay untouched.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    prefs.edit().clear().apply()
                    scanned = 0; withFaces = 0; peopleCount = 0
                    onClearResults()
                }) { Text("Clear results", color = Color(0xFFB3261E)) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }
}

@Composable
fun StarredScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val starredFolders = remember {
        val prefs = context.getSharedPreferences("telecloud_cloud_folders", Context.MODE_PRIVATE)
        val raw = prefs.getString("folders", "[]") ?: "[]"
        try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                if (obj.optBoolean("starred", false)) obj.optString("name", "") else null
            }.filter { it.isNotBlank() }
        } catch (_: Exception) { emptyList() }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 184.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column {
                HandHeading("Starred", size = 28)
                Text("Your starred cloud folders", color = TcMutedNow, fontSize = 13.sp)
            }
        }
        if (starredFolders.isEmpty()) {
            EmptyState(
                Icons.Default.StarBorder, "Nothing starred yet",
                "Star a cloud folder on Home and it will appear here."
            )
        } else {
            WhiteCard(Modifier.fillMaxWidth()) {
                Column {
                    starredFolders.forEachIndexed { index, name ->
                        ToolRowContent(Icons.Default.Folder, name, "Starred cloud folder") {
                            Icon(Icons.Default.Star, null, tint = TcFolderYellow)
                        }
                        if (index != starredFolders.lastIndex) {
                            HorizontalDivider(color = TcDividerNow, modifier = Modifier.padding(start = 82.dp))
                        }
                    }
                }
            }
        }
    }
}
