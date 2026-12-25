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
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.hypot
import kotlin.math.roundToInt

data class MediaItem(val id: Long, val uri: Uri, val isVideo: Boolean, val bucket: String, val dateAdded: Long, val name: String = "", val sizeBytes: Long = -1L)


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
    val result = mutableListOf<MediaItem>()
    try {
        context.contentResolver.query(
            collection, arrayOf(idCol, bucketCol, dateCol, nameCol, sizeCol), null, null, "$dateCol DESC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(idCol)
            val bucketIdx = cursor.getColumnIndex(bucketCol)
            val dateIdx = cursor.getColumnIndex(dateCol)
            val nameIdx = cursor.getColumnIndex(nameCol)
            val sizeIdx = cursor.getColumnIndex(sizeCol)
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
                        sizeBytes = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else -1L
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
            if (bmp != null) 1f else 0f, tween(250), label = "thumbFade"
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
                Modifier.align(Alignment.BottomStart).padding(7.dp)
                    .clip(CircleShape).background(Color.Black.copy(alpha = 0.55f))
                    .border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(3.dp))
                Text("Video", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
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
    var sortNewest by remember { mutableStateOf(true) }
    var selectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val galleryListState = rememberLazyListState()
    var playingVideo by remember { mutableStateOf<MediaItem?>(null) }
    var viewingPhoto by remember { mutableStateOf<MediaItem?>(null) }
    // Pinch density: live scale while pinching, clicks suppressed briefly after.
    var pinchScale by remember { mutableFloatStateOf(1f) }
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
        if (uris.isEmpty()) return
        try {
            val send = android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(android.content.Intent.createChooser(send, "Share media"))
        } catch (_: Exception) { }
    }
    fun deleteSelected() {
        val targets = items.orEmpty().filter { "${it.isVideo}-${it.id}" in selectedIds }
        if (targets.isEmpty()) return
        if (Build.VERSION.SDK_INT < 30) {
            Toast.makeText(context, "Deleting needs Android 11 or newer.", Toast.LENGTH_LONG).show()
            return
        }
        pendingDeleteIds = selectedIds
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
    var equalizerState by remember { mutableStateOf(EqualizerState()) }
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
            equalizerState = equalizerState,
            onEqualizerStateChange = { equalizerState = it },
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
            items = photos.map { ViewerMediaItem(it.uri, it.name.ifBlank { it.bucket }, it.sizeBytes) },
            initialIndex = photoIndex,
            onClose = { viewingPhoto = null },
            onUpload = { viewerItem -> photos.firstOrNull { it.uri == viewerItem.uri }?.let { uploadMedia(it) } }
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
        .let { list -> if (sortNewest) list else list.sortedBy { it.dateAdded } }

    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp).padding(bottom = 184.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("Gallery", size = 32)
                Text(
                    when {
                        selectMode -> "${selectedIds.size} selected"
                        items == null -> "On this device"
                        else -> "${all.count { !it.isVideo }} photos \u00b7 ${all.count { it.isVideo }} videos"
                    },
                    color = TcMutedNow, fontSize = 14.sp
                )
            }
            BlackCircleButton(
                Icons.Default.GridView,
                "Grid density: $gridColumns columns. Tap to change, or pinch the grid",
                {
                    gridColumns = if (gridColumns >= 5) 2 else gridColumns + 1
                    Toast.makeText(context, "$gridColumns columns", Toast.LENGTH_SHORT).show()
                }
            )
            Spacer(Modifier.width(10.dp))
            var sortMenu by remember { mutableStateOf(false) }
            Box {
                BlackCircleButton(Icons.Default.Tune, "Sort and filter gallery", { sortMenu = true })
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    DropdownMenuItem(text = { Text("Newest first") }, onClick = { sortNewest = true; sortMenu = false })
                    DropdownMenuItem(text = { Text("Oldest first") }, onClick = { sortNewest = false; sortMenu = false })
                    DropdownMenuItem(text = { Text("Select items") }, onClick = { selectMode = true; sortMenu = false })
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
                    if (selected) TcSelectedNow else Color.Transparent, tween(250), label = "segBg"
                )
                val fg by animateColorAsState(
                    if (selected) TcSelectedFgNow else TcMutedNow, tween(250), label = "segFg"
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
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                sources.forEach { label ->
                    val selected = source == label
                    val bg by animateColorAsState(
                        if (selected) TcSelectedNow else TcCardNow,
                        tween(200), label = "srcBg"
                    )
                    Box(
                        Modifier.width(132.dp).height(40.dp).clip(CircleShape).background(bg)
                            .border(
                                1.dp,
                                if (selected) Color.Transparent else Color.White.copy(alpha = 0.85f),
                                CircleShape
                            )
                            .pressScaleClick(onClick = { source = label }),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            color = if (selected) TcSelectedFgNow else TcInkNow, maxLines = 1
                        )
                    }
                }
            }
        }
        // Stable select bar: fixed 48dp height, equal pills, no jump while selecting
        AnimatedVisibility(
            visible = selectMode,
            enter = expandVertically(tween(250)) + fadeIn(tween(250)),
            exit = shrinkVertically(tween(250)) + fadeOut(tween(200))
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
                            label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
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
                            Modifier.aspectRatio(1f).clip(RoundedCornerShape(14.dp))
                                .background(TcSkeletonNow)
                        )
                    }
                }
                LoadingState("Loading your photos and videos…")
            }
            segment == "Albums" -> {
                val albums = all.groupBy { it.bucket.ifBlank { "Other" } }
                    .toList().sortedByDescending { it.second.size }
                if (albums.isEmpty()) {
                    EmptyState(Icons.Default.PhotoLibrary, "No albums yet", "Albums on this device will appear here.")
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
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
                "No ${segment.lowercase()} were found on this device."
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
                                            Toast.makeText(
                                                context, "$gridColumns columns", Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                }
                            }
                    ) {
                        sections.forEach { (label, sectionItems) ->
                            item(key = "section-$label") {
                                Row(
                                    Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        label, fontWeight = FontWeight.Bold, fontSize = 18.sp,
                                        color = TcInkNow, modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = {
                                        selectMode = true
                                        selectedIds = selectedIds +
                                            sectionItems.map { "${it.isVideo}-${it.id}" }.toSet()
                                    }) { Text("Select", color = TcMutedNow, fontSize = 15.sp) }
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
                                        Box(Modifier.animateItem(placementSpec = tween(340))) {
                                            MediaThumb(
                                                item,
                                                Modifier.aspectRatio(1f)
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
}

private data class FacePhoto(val item: MediaItem, val faceCount: Int)

private suspend fun detectFaceCount(
    detector: com.google.mlkit.vision.face.FaceDetector, bitmap: Bitmap
): Int = suspendCancellableCoroutine { continuation ->
    detector.process(InputImage.fromBitmap(bitmap, 0))
        .addOnSuccessListener { faces -> if (continuation.isActive) continuation.resume(faces.size) }
        .addOnFailureListener { error ->
            if (continuation.isActive) continuation.resumeWithException(error)
        }
}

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
    var facePhotos by remember { mutableStateOf<List<FacePhoto>?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }
    val peopleGridState = rememberLazyGridState()
    var selectedId by remember { mutableStateOf<Long?>(null) }
    var showFaceSettings by remember { mutableStateOf(false) }
    val appSettings = remember { AppSettings(context) }
    var faceDetectionOn by remember { mutableStateOf(appSettings.faceDetection) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

    // User organisation of detected face photos, kept on this device.
    // Detection alone cannot tell who is who, so nothing here claims an
    // automatic same-person group: merges and names are the user's own.
    val peoplePrefs = remember {
        context.getSharedPreferences("telecloud_people", Context.MODE_PRIVATE)
    }
    fun loadLongMap(key: String): Map<Long, Long> = try {
        val obj = org.json.JSONObject(peoplePrefs.getString(key, "{}") ?: "{}")
        obj.keys().asSequence().mapNotNull { k ->
            k.toLongOrNull()?.let { it to obj.optLong(k) }
        }.toMap()
    } catch (_: Exception) { emptyMap() }
    fun loadLongSet(key: String): Set<Long> = try {
        val arr = JSONArray(peoplePrefs.getString(key, "[]") ?: "[]")
        (0 until arr.length()).map { arr.optLong(it) }.toSet()
    } catch (_: Exception) { emptySet() }
    var names by remember {
        mutableStateOf<Map<Long, String>>(try {
            val obj = org.json.JSONObject(peoplePrefs.getString("people_names", "{}") ?: "{}")
            obj.keys().asSequence().mapNotNull { k ->
                k.toLongOrNull()?.let { it to obj.optString(k) }
            }.toMap()
        } catch (_: Exception) { emptyMap() })
    }
    var hiddenIds by remember { mutableStateOf(loadLongSet("people_hidden")) }
    var removedIds by remember { mutableStateOf(loadLongSet("people_removed")) }
    var coverIds by remember { mutableStateOf(loadLongMap("people_covers")) }
    var mergedInto by remember { mutableStateOf(loadLongMap("people_merged")) }
    fun savePeopleState() {
        val nameObj = org.json.JSONObject()
        names.forEach { (k, v) -> nameObj.put(k.toString(), v) }
        val coverObj = org.json.JSONObject()
        coverIds.forEach { (k, v) -> coverObj.put(k.toString(), v) }
        val mergedObj = org.json.JSONObject()
        mergedInto.forEach { (k, v) -> mergedObj.put(k.toString(), v) }
        peoplePrefs.edit()
            .putString("people_names", nameObj.toString())
            .putString("people_covers", coverObj.toString())
            .putString("people_merged", mergedObj.toString())
            .putString("people_hidden", JSONArray(hiddenIds.toList()).toString())
            .putString("people_removed", JSONArray(removedIds.toList()).toString())
            .apply()
    }

    suspend fun runScan() {
        scanning = true; scanned = 0; scanError = null
        try {
            val photos = withContext(Dispatchers.IO) { queryMedia(context, true, 300) }
            totalToScan = photos.size
            val detector = FaceDetection.getClient(
                FaceDetectorOptions.Builder()
                    .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                    .build()
            )
            val found = mutableListOf<FacePhoto>()
            try {
                for (photo in photos) {
                    val bitmap = withContext(Dispatchers.IO) {
                        loadThumbnailBitmap(context, photo.uri, 512)
                    }
                    if (bitmap != null) {
                        val count = runCatching { detectFaceCount(detector, bitmap) }.getOrDefault(0)
                        if (count > 0) found.add(FacePhoto(photo, count))
                    }
                    scanned++
                }
            } finally {
                runCatching { detector.close() }
            }
            facePhotos = found
            peoplePrefs.edit()
                .putInt("last_scanned", photos.size)
                .putInt("last_with_faces", found.size)
                .putLong("last_scan_ms", System.currentTimeMillis())
                .apply()
        } catch (e: Exception) {
            scanError = "Face scan could not finish: ${e.message ?: "unknown error"}"
            facePhotos = emptyList()
        }
        scanning = false
    }

    val scope = rememberCoroutineScope()
    LaunchedEffect(granted, faceDetectionOn) {
        if (granted && faceDetectionOn && facePhotos == null && !scanning) runScan()
    }

    fun groupPhotos(personId: Long): List<FacePhoto> = facePhotos.orEmpty().filter {
        (it.item.id == personId || mergedInto[it.item.id] == personId) &&
            it.item.id !in removedIds
    }
    fun personName(personId: Long): String = names[personId]?.takeIf { it.isNotBlank() } ?: "Unnamed"
    fun coverPhoto(person: FacePhoto): FacePhoto =
        groupPhotos(person.item.id).firstOrNull { it.item.id == coverIds[person.item.id] } ?: person

    val people = facePhotos.orEmpty().filter { photo ->
        photo.item.id !in hiddenIds && photo.item.id !in mergedInto.keys &&
            groupPhotos(photo.item.id).isNotEmpty() &&
            (query.isBlank() || personName(photo.item.id).contains(query, true) ||
                photo.item.bucket.contains(query, true))
    }

    val current = facePhotos.orEmpty().firstOrNull { it.item.id == selectedId }
    if (current != null) {
        PersonDetail(
            person = current,
            name = personName(current.item.id),
            photos = groupPhotos(current.item.id),
            cover = coverPhoto(current),
            others = people.filter { it.item.id != current.item.id },
            nameOf = { personName(it) },
            countOf = { groupPhotos(it).size },
            coverOf = { coverPhoto(it) },
            onBack = { selectedId = null },
            onRename = { newName ->
                names = names + (current.item.id to newName); savePeopleState()
                Toast.makeText(context, "Saved as $newName", Toast.LENGTH_SHORT).show()
            },
            onMerge = { ids ->
                val remapped = mergedInto.mapValues { (_, target) ->
                    if (target in ids) current.item.id else target
                }
                mergedInto = remapped + ids.associateWith { current.item.id }
                savePeopleState()
                Toast.makeText(
                    context,
                    "Merged ${ids.size} ${if (ids.size == 1) "person" else "people"} · " +
                        "${groupPhotos(current.item.id).size} photos",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onChooseCover = { photoId ->
                coverIds = coverIds + (current.item.id to photoId); savePeopleState()
                Toast.makeText(context, "Cover photo updated", Toast.LENGTH_SHORT).show()
            },
            onRemovePhoto = { photoId ->
                removedIds = removedIds + photoId; savePeopleState()
                val left = groupPhotos(current.item.id).size
                Toast.makeText(context, "Removed · $left photos left", Toast.LENGTH_SHORT).show()
                if (left == 0) selectedId = null
            },
            onHide = {
                hiddenIds = hiddenIds + current.item.id; savePeopleState()
                selectedId = null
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
                if (!it) facePhotos = null
            },
            onRescan = {
                showFaceSettings = false
                scope.launch { runScan() }
            },
            onClearResults = {
                facePhotos = null
                names = emptyMap(); hiddenIds = emptySet(); removedIds = emptySet()
                coverIds = emptyMap(); mergedInto = emptyMap(); savePeopleState()
            },
            onBack = { showFaceSettings = false }
        )
        return
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp).padding(bottom = 184.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SkyCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("People", size = 32)
                Text(
                    when {
                        scanning || facePhotos == null && granted && faceDetectionOn ->
                            "Finding more people…"
                        facePhotos != null -> "${people.size} photos with faces on this device"
                        else -> "Grouped by face, on this device"
                    },
                    color = TcMutedNow, fontSize = 14.sp
                )
            }
            SkyCircleButton(Icons.Default.Search, "Search people", { searching = !searching })
            Spacer(Modifier.width(10.dp))
            SkyCircleButton(Icons.Default.Tune, "Face grouping settings", { showFaceSettings = true })
        }
        AnimatedVisibility(
            visible = searching,
            enter = expandVertically(tween(250)) + fadeIn(tween(250)),
            exit = shrinkVertically(tween(250)) + fadeOut(tween(200))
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
            scanning -> {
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
            facePhotos == null -> LoadingState("Finding more people…")
            else -> {
                Column(
                    Modifier.fillMaxWidth().tcGlass(22).padding(16.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Info, null, tint = TcBlue)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Grouping is not ready yet", fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp, color = TcInkNow
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Detection found faces in ${facePhotos!!.size} of $totalToScan scanned photos. " +
                            "Detection alone cannot tell who is who, so these are real photos with faces, " +
                            "not automatic person groups. You can name, merge and hide entries yourself; " +
                            "same-person grouping will arrive with an on-device recognition model.",
                        color = TcMutedNow, fontSize = 13.sp, lineHeight = 19.sp
                    )
                    scanError?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, color = Color(0xFFB3261E), fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(14.dp))
                if (people.isEmpty()) {
                    EmptyState(
                        Icons.Default.People, "No people found",
                        "Face grouping will find people in your photos."
                    )
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Button(
                            onClick = { scope.launch { runScan() } },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                        ) { Text("Scan again", color = TcSelectedFgNow) }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        state = peopleGridState,
                        horizontalArrangement = Arrangement.spacedBy(11.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(people, key = { it.item.id }) { photo ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.animateItem(placementSpec = tween(300))
                                    .pressScaleClick(onClick = { selectedId = photo.item.id })
                            ) {
                                MediaThumb(
                                    coverPhoto(photo).item,
                                    Modifier.size(width = 86.dp, height = 99.dp),
                                    oval = true
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    personName(photo.item.id), fontWeight = FontWeight.SemiBold,
                                    fontSize = 16.5.sp, color = TcInkNow, maxLines = 1
                                )
                                Text(
                                    "${groupPhotos(photo.item.id).size} photos",
                                    color = TcMutedNow, fontSize = 13.5.sp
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
    person: FacePhoto,
    name: String,
    photos: List<FacePhoto>,
    cover: FacePhoto,
    others: List<FacePhoto>,
    nameOf: (Long) -> String,
    countOf: (Long) -> Int,
    coverOf: (FacePhoto) -> FacePhoto,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    onMerge: (Set<Long>) -> Unit,
    onChooseCover: (Long) -> Unit,
    onRemovePhoto: (Long) -> Unit,
    onHide: () -> Unit
) {
    val context = LocalContext.current
    var sheet by remember { mutableStateOf<String?>(null) }
    var longPressed by remember { mutableStateOf<FacePhoto?>(null) }
    var viewingIndex by remember { mutableStateOf<Int?>(null) }
    var renameText by remember(name) { mutableStateOf(if (name == "Unnamed") "" else name) }
    var mergeSelection by remember { mutableStateOf<Set<Long>>(emptySet()) }

    val viewing = viewingIndex
    if (viewing != null && photos.isNotEmpty()) {
        PhotoViewerScreen(
            items = photos.map {
                ViewerMediaItem(it.item.uri, it.item.name.ifBlank { it.item.bucket }, it.item.sizeBytes)
            },
            initialIndex = viewing.coerceIn(0, photos.lastIndex),
            onClose = { viewingIndex = null }
        )
        return
    }

    Column(Modifier.fillMaxSize().padding(bottom = 184.dp)) {
        // Teal detail header with oval cover, like the UI file
        Column(
            Modifier.fillMaxWidth()
                .background(Brush.linearGradient(listOf(Color(0xFF0F766E), Color(0xFF14B8A6))))
                .padding(horizontal = 18.dp)
                .padding(top = 18.dp, bottom = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(Modifier.fillMaxWidth()) {
                WhiteCircleButton(Icons.Default.ArrowBack, "Back to People", onBack)
                Spacer(Modifier.weight(1f))
                WhiteCircleButton(Icons.Default.MoreVert, "Person options", { sheet = "more" })
            }
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier.border(3.dp, Color.White.copy(alpha = 0.65f), TcOvalShape)
            ) {
                MediaThumb(cover.item, Modifier.size(width = 104.dp, height = 120.dp), oval = true)
            }
            Spacer(Modifier.height(14.dp))
            Text(name, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(
                "${photos.size} photos with faces",
                color = Color.White.copy(alpha = 0.88f), fontSize = 15.sp
            )
        }
        Column(Modifier.padding(horizontal = 18.dp)) {
            Spacer(Modifier.height(14.dp))
            Text(
                "Same-person grouping is not ready yet. This entry is organised by you, " +
                    "not matched automatically.",
                color = TcMutedNow, fontSize = 13.sp, lineHeight = 19.sp
            )
            Spacer(Modifier.height(16.dp))
            Text("Photos", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TcInkNow)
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
                        Modifier.aspectRatio(1f).combinedClickable(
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
                PersonActionRow(Icons.Default.Share, "Share photos", "Share these photos") {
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
                    items(others, key = { it.item.id }) { other ->
                        val on = other.item.id in mergeSelection
                        Row(
                            Modifier.fillMaxWidth()
                                .pressScaleClick(onClick = {
                                    mergeSelection = if (on) {
                                        mergeSelection - other.item.id
                                    } else mergeSelection + other.item.id
                                })
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MediaThumb(
                                coverOf(other).item,
                                Modifier.size(width = 46.dp, height = 52.dp), oval = true
                            )
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    nameOf(other.item.id), fontWeight = FontWeight.SemiBold,
                                    fontSize = 16.sp, color = TcInkNow
                                )
                                Text(
                                    "${countOf(other.item.id)} photos",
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
                            Modifier.aspectRatio(1f).clickable {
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
    var confirmClear by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp).padding(bottom = 184.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            WhiteCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            HandHeading("Face Grouping", size = 32)
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(23.dp))
                .background(TcPaleNow)
                .border(1.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(23.dp))
                .padding(horizontal = 18.dp, vertical = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Face detection", fontWeight = FontWeight.SemiBold, fontSize = 18.sp, color = TcInkNow)
                    Text(
                        "Faces are detected and grouped on this device only. Face data " +
                            "never leaves your phone and is not uploaded to Telegram. " +
                            "Same-person grouping is not ready yet, so entries are " +
                            "organised by you.",
                        color = TcMutedNow, fontSize = 14.5.sp, lineHeight = 20.sp
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = detectionOn, onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(checkedTrackColor = TcBlue)
                )
            }
        }
        Spacer(Modifier.height(22.dp))
        Text("Indexing status", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TcInkNow)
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
                        else "$withFaces photos with faces",
                        fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = TcInkNow
                    )
                    Text(
                        if (scanned == 0) "Rescan to look for faces on this device."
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
                    scanned = 0; withFaces = 0
                    onClearResults()
                }) { Text("Clear", color = Color(0xFFB3261E)) }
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
