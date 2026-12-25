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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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

data class MediaItem(val id: Long, val uri: Uri, val isVideo: Boolean, val bucket: String, val dateAdded: Long, val name: String = "", val sizeBytes: Long = -1L)


internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var unit = units[0]
    for (u in units) { unit = u; if (value < 1024) break; value /= 1024 }
    return String.format(java.util.Locale.US, "%.1f %s", value, unit)
}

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
fun MediaThumb(item: MediaItem, modifier: Modifier = Modifier, corner: Int = 14) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, item.uri) {
        value = withContext(Dispatchers.IO) { loadThumbnailBitmap(context, item.uri, 320) }
    }
    Box(
        modifier.clip(RoundedCornerShape(corner.dp)).background(TcSkeleton),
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
                null, tint = TcMuted
            )
        }
        if (item.isVideo) {
            Box(
                Modifier.align(Alignment.BottomEnd).padding(6.dp).size(26.dp)
                    .clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(16.dp)) }
        }
    }
}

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
    var playingVideo by remember { mutableStateOf<MediaItem?>(null) }
    var viewingPhoto by remember { mutableStateOf<MediaItem?>(null) }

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
    val sources = listOf("All", "Camera", "Screenshots", "Downloads", "Other")
    fun sourceOf(item: MediaItem): String = when {
        item.bucket.contains("camera", true) || item.bucket.equals("DCIM", true) -> "Camera"
        item.bucket.contains("screenshot", true) -> "Screenshots"
        item.bucket.contains("download", true) -> "Downloads"
        else -> "Other"
    }
    val visible = bySegment
        .filter { source == "All" || sourceOf(it) == source }
        .let { list -> if (sortNewest) list else list.sortedBy { it.dateAdded } }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 184.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(
                if (selectMode) Icons.Default.Close else Icons.Default.ArrowBack,
                if (selectMode) "Exit select mode" else "Back",
                { if (selectMode) { selectMode = false; selectedIds = emptySet() } else onBack() }
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading(if (selectMode) "${selectedIds.size} selected" else "Gallery", size = 27)
                Text(
                    if (items == null) "On this device"
                    else "${all.count { !it.isVideo }} photos · ${all.count { it.isVideo }} videos",
                    color = TcMuted, fontSize = 13.sp
                )
            }
            if (selectMode) {
                BlackCircleButton(Icons.Default.Share, "Share selected", {
                    val uris = visible.filter { "${it.isVideo}-${it.id}" in selectedIds }.map { it.uri }
                    if (uris.isNotEmpty()) {
                        try {
                            val send = android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).apply {
                                type = "*/*"
                                putParcelableArrayListExtra(
                                    android.content.Intent.EXTRA_STREAM, ArrayList(uris)
                                )
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(android.content.Intent.createChooser(send, "Share media"))
                        } catch (_: Exception) { }
                    }
                })
                Spacer(Modifier.width(10.dp))
            }
            BlackCircleButton(Icons.Default.GridView, "Grid size", {
                gridColumns = if (gridColumns == 3) 4 else 3
            })
            Spacer(Modifier.width(10.dp))
            var sortMenu by remember { mutableStateOf(false) }
            Box {
                BlackCircleButton(Icons.Default.Sort, "Sort", { sortMenu = true })
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    DropdownMenuItem(text = { Text("Newest first") }, onClick = { sortNewest = true; sortMenu = false })
                    DropdownMenuItem(text = { Text("Oldest first") }, onClick = { sortNewest = false; sortMenu = false })
                    DropdownMenuItem(text = { Text("Select items") }, onClick = { selectMode = true; sortMenu = false })
                }
            }
        }
        // Segmented tabs
        Row(
            Modifier.fillMaxWidth().clip(CircleShape).background(Color.White.copy(alpha = 0.65f)).padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf("All", "Photos", "Videos", "Albums").forEach { label ->
                Box(
                    Modifier.weight(1f).clip(CircleShape)
                        .background(if (segment == label) TcInk else Color.Transparent)
                        .pressScaleClick(onClick = { segment = label })
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        color = if (segment == label) Color.White else TcInk
                    )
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
                    PillChip(label, source == label) { source = label }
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
                        colors = ButtonDefaults.buttonColors(containerColor = TcInk)
                    ) { Text("Allow media access", color = Color.White) }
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
                                .background(TcSkeleton)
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
                            WhiteCard(Modifier.fillMaxWidth(), onClick = {
                                source = when {
                                    name.contains("camera", true) -> "Camera"
                                    name.contains("screenshot", true) -> "Screenshots"
                                    name.contains("download", true) -> "Downloads"
                                    else -> "Other"
                                }
                                segment = "All"
                            }) {
                                Column(Modifier.padding(10.dp)) {
                                    MediaThumb(albumItems.first(), Modifier.fillMaxWidth().aspectRatio(1.25f))
                                    Spacer(Modifier.height(10.dp))
                                    Text(name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    Text("${albumItems.size} items", color = TcMuted, fontSize = 12.sp)
                                }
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
                LazyColumn(Modifier.fillMaxSize()) {
                    sections.forEach { (label, sectionItems) ->
                        item(key = "section-$label") {
                            Row(
                                Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(label, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                TextButton(onClick = {
                                    selectMode = true
                                    selectedIds = selectedIds +
                                        sectionItems.map { "${it.isVideo}-${it.id}" }.toSet()
                                }) { Text("Select") }
                            }
                        }
                        item(key = "grid-$label") {
                            val rows = (sectionItems.size + gridColumns - 1) / gridColumns
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(gridColumns),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                userScrollEnabled = false,
                                modifier = Modifier.fillMaxWidth()
                                    .height((rows * (360 / gridColumns)).dp)
                            ) {
                                items(sectionItems, key = { "${it.isVideo}-${it.id}" }) { item ->
                                    val key = "${item.isVideo}-${item.id}"
                                    Box {
                                        MediaThumb(
                                            item,
                                            Modifier.aspectRatio(1f).clickable {
                                                if (selectMode) {
                                                    selectedIds = if (key in selectedIds) {
                                                        selectedIds - key
                                                    } else selectedIds + key
                                                } else if (item.isVideo) {
                                                    playingVideo = item
                                                } else {
                                                    viewingPhoto = item
                                                }
                                            }
                                        )
                                        if (selectMode) {
                                            Box(
                                                Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (key in selectedIds) TcBlue
                                                        else Color.Black.copy(alpha = 0.35f)
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (key in selectedIds) {
                                                    Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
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

@Composable
private fun LocalPhotoViewer(item: MediaItem, onClose: () -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().background(Color.Black)
            .padding(horizontal = 18.dp).padding(top = 18.dp, bottom = 26.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) {
                Icon(Icons.Default.ArrowBack, "Back", tint = Color.White)
            }
            Text(
                item.bucket.ifBlank { "Photo" }, color = Color.White,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
            )
            IconButton(onClick = {
                try {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "image/*"
                        putExtra(android.content.Intent.EXTRA_STREAM, item.uri)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(android.content.Intent.createChooser(send, "Share photo"))
                } catch (_: Exception) { }
            }) { Icon(Icons.Default.Share, "Share", tint = Color.White) }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            MediaThumb(item, Modifier.fillMaxWidth().aspectRatio(0.85f), corner = 18)
        }
    }
}

@Composable
private fun VideoPlayerScreen(item: MediaItem, onClose: () -> Unit) {
    val context = LocalContext.current
    var isPlaying by remember { mutableStateOf(true) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var controlsVisible by remember { mutableStateOf(true) }
    var lastInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val videoViewRef = remember { mutableStateOf<android.widget.VideoView?>(null) }

    LaunchedEffect(controlsVisible, lastInteraction) {
        if (controlsVisible) {
            delay(3000)
            if (System.currentTimeMillis() - lastInteraction >= 2900) controlsVisible = false
        }
    }
    LaunchedEffect(isPlaying) {
        while (true) {
            videoViewRef.value?.let { view ->
                runCatching {
                    positionMs = view.currentPosition.toLong()
                    if (view.duration > 0) durationMs = view.duration.toLong()
                }
            }
            delay(400)
        }
    }

    fun interact() {
        controlsVisible = true
        lastInteraction = System.currentTimeMillis()
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .clickable { if (controlsVisible) controlsVisible = false else interact() }
    ) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                android.widget.VideoView(ctx).apply {
                    setVideoURI(item.uri)
                    setOnPreparedListener { player ->
                        durationMs = player.duration.toLong()
                        start()
                        isPlaying = true
                    }
                    setOnCompletionListener { isPlaying = false; interact() }
                    videoViewRef.value = this
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        if (controlsVisible) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 18.dp)
                    .padding(top = 18.dp, bottom = 26.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.ArrowBack, "Back", tint = Color.White)
                    }
                    Text(
                        item.bucket.ifBlank { "Video" }, color = Color.White,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1
                    )
                    IconButton(onClick = {
                        try {
                            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "video/*"
                                putExtra(android.content.Intent.EXTRA_STREAM, item.uri)
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(android.content.Intent.createChooser(send, "Share video"))
                        } catch (_: Exception) { }
                    }) { Icon(Icons.Default.Share, "Share", tint = Color.White) }
                }
                Spacer(Modifier.weight(1f))
                Row(
                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    IconButton(onClick = {
                        interact()
                        videoViewRef.value?.seekTo((positionMs - 10_000).coerceAtLeast(0).toInt())
                    }) {
                        Icon(Icons.Default.Replay10, "Back 10 seconds", tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                    Spacer(Modifier.width(22.dp))
                    Box(
                        Modifier.size(74.dp).clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.16f))
                            .pressScaleClick(onClick = {
                                interact()
                                val view = videoViewRef.value ?: return@pressScaleClick
                                if (view.isPlaying) { view.pause(); isPlaying = false }
                                else { view.start(); isPlaying = true }
                            }),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            if (isPlaying) "Pause" else "Play",
                            tint = Color.White, modifier = Modifier.size(38.dp)
                        )
                    }
                    Spacer(Modifier.width(22.dp))
                    IconButton(onClick = {
                        interact()
                        videoViewRef.value?.seekTo(
                            (positionMs + 10_000).coerceAtMost(durationMs.coerceAtLeast(0)).toInt()
                        )
                    }) {
                        Icon(Icons.Default.Forward10, "Forward 10 seconds", tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                var scrubbing by remember { mutableStateOf<Float?>(null) }
                val fraction = scrubbing ?: if (durationMs > 0) {
                    (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                } else 0f
                Slider(
                    value = fraction,
                    onValueChange = { scrubbing = it; interact() },
                    onValueChangeFinished = {
                        scrubbing?.let {
                            videoViewRef.value?.seekTo((it * durationMs).toInt())
                        }
                        scrubbing = null
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White, activeTrackColor = Color.White,
                        inactiveTrackColor = Color.White.copy(alpha = 0.3f)
                    )
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(formatVideoTime(positionMs), color = Color.White, fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                    Text(formatVideoTime(durationMs), color = Color.White, fontSize = 13.sp)
                }
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose { videoViewRef.value?.stopPlayback() }
    }
}

private fun formatVideoTime(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    return String.format(java.util.Locale.US, "%d:%02d", totalSec / 60, totalSec % 60)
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
    var selected by remember { mutableStateOf<FacePhoto?>(null) }
    var sortMode by remember { mutableStateOf("Recent") }
    var showFaceSettings by remember { mutableStateOf(false) }
    val appSettings = remember { AppSettings(context) }
    var faceDetectionOn by remember { mutableStateOf(appSettings.faceDetection) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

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
            context.getSharedPreferences("telecloud_people", Context.MODE_PRIVATE).edit()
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

    val visible = facePhotos.orEmpty()
        .filter { query.isBlank() || it.item.bucket.contains(query, true) }
        .let { list ->
            if (sortMode == "Most faces") list.sortedByDescending { it.faceCount } else list
        }

    val current = selected
    if (current != null) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 184.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                BlackCircleButton(Icons.Default.ArrowBack, "Back to People", { selected = null })
            }
            Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                MediaThumb(
                    current.item,
                    Modifier.size(width = 150.dp, height = 190.dp),
                    corner = 75
                )
            }
            Spacer(Modifier.height(16.dp))
            HandHeading("Unnamed", size = 28)
            Text(
                "${current.faceCount} ${if (current.faceCount == 1) "face" else "faces"} detected in this photo",
                color = TcMuted, fontSize = 13.sp
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Same-person grouping is not ready yet, so TeleCloud does not claim this photo belongs to a named person group.",
                color = TcMuted, fontSize = 13.sp, lineHeight = 19.sp
            )
            SectionLabel("Photos")
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(listOf(current), key = { it.item.id }) { photo ->
                    MediaThumb(photo.item, Modifier.aspectRatio(1f))
                }
            }
        }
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
            onClearResults = { facePhotos = null },
            onBack = { showFaceSettings = false }
        )
        return
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 184.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).clip(CircleShape).background(TcBlue)
                    .pressScaleClick(onClick = onBack),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.ArrowBack, "Back", tint = Color.White, modifier = Modifier.size(23.dp)) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("People", size = 28)
                Text("Grouped by face, automatically", color = TcMuted, fontSize = 13.sp)
            }
            Box(
                Modifier.size(46.dp).clip(CircleShape).background(TcBlue)
                    .pressScaleClick(onClick = { searching = !searching }),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.Search, "Search people", tint = Color.White, modifier = Modifier.size(23.dp)) }
            Spacer(Modifier.width(10.dp))
            var filterMenu by remember { mutableStateOf(false) }
            Box {
                Box(
                    Modifier.size(46.dp).clip(CircleShape).background(TcBlue)
                        .pressScaleClick(onClick = { filterMenu = true }),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.Tune, "Filter", tint = Color.White, modifier = Modifier.size(23.dp)) }
                DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
                    listOf("Recent", "Most faces").forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(mode) },
                            onClick = { sortMode = mode; filterMenu = false }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Face Grouping settings") },
                        onClick = { filterMenu = false; showFaceSettings = true }
                    )
                    DropdownMenuItem(
                        text = { Text("Rescan photos") },
                        onClick = {
                            filterMenu = false
                            scope.launch { runScan() }
                        }
                    )
                }
            }
        }
        if (searching) {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                singleLine = true, placeholder = { Text("Search by album or folder name") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                shape = RoundedCornerShape(28.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = TcCard, unfocusedContainerColor = TcCard,
                    focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent
                )
            )
        }
        when {
            !faceDetectionOn -> {
                EmptyState(
                    Icons.Default.People, "Face detection is off",
                    "Turn it on in Face Grouping settings to look for faces in photos on this device."
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Button(
                        onClick = { showFaceSettings = true },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = TcBlue)
                    ) { Text("Face Grouping settings", color = Color.White) }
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
                    else "Finding faces in your photos…"
                )
                if (totalToScan > 0) {
                    LinearProgressIndicator(
                        progress = { scanned.toFloat() / totalToScan.toFloat() },
                        modifier = Modifier.fillMaxWidth(), color = TcBlue
                    )
                }
            }
            facePhotos == null -> LoadingState("Preparing face scan…")
            else -> {
                WhiteCard(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Info, null, tint = TcBlue)
                            Spacer(Modifier.width(10.dp))
                            Text("Grouping is not ready yet", fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "On-device detection found faces in ${facePhotos!!.size} of $totalToScan scanned photos. " +
                                "Detection alone cannot tell who is who, so TeleCloud shows real photos with faces below " +
                                "instead of inventing person groups. Same-person grouping will arrive with an on-device recognition model.",
                            color = TcMuted, fontSize = 13.sp, lineHeight = 19.sp
                        )
                        scanError?.let {
                            Spacer(Modifier.height(6.dp))
                            Text(it, color = Color(0xFFB3261E), fontSize = 13.sp)
                        }
                    }
                }
                if (visible.isEmpty()) {
                    EmptyState(
                        Icons.Default.People, "No faces found",
                        "No faces were detected in the scanned photos."
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(visible, key = { it.item.id }) { photo ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable { selected = photo }
                            ) {
                                MediaThumb(
                                    photo.item,
                                    Modifier.size(width = 92.dp, height = 118.dp),
                                    corner = 46
                                )
                                Spacer(Modifier.height(8.dp))
                                Text("Unnamed", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text(
                                    "${photo.faceCount} ${if (photo.faceCount == 1) "face" else "faces"}",
                                    color = TcMuted, fontSize = 12.sp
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
private fun FaceGroupingSettingsScreen(
    detectionOn: Boolean,
    onToggle: (Boolean) -> Unit,
    onClearResults: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("telecloud_people", Context.MODE_PRIVATE) }
    var scanned by remember { mutableIntStateOf(prefs.getInt("last_scanned", 0)) }
    var withFaces by remember { mutableIntStateOf(prefs.getInt("last_with_faces", 0)) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 184.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).clip(CircleShape).background(TcBlue)
                    .pressScaleClick(onClick = onBack),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.ArrowBack, "Back", tint = Color.White, modifier = Modifier.size(23.dp)) }
            Spacer(Modifier.width(14.dp))
            HandHeading("Face Grouping", size = 28)
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(Color(0xFFE3EEFD)).padding(18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Face detection", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text(
                        "Find faces in photos on this device. Detection runs entirely " +
                            "on-device; photos and face data never leave your phone.",
                        color = TcMuted, fontSize = 13.sp, lineHeight = 19.sp
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = detectionOn, onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(checkedTrackColor = TcBlue)
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp)) {
                Text("Indexing status", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(
                    if (scanned == 0) "No scan has run yet."
                    else "Last scan checked $scanned photos and found faces in $withFaces.",
                    color = TcMuted, fontSize = 13.sp
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Same-person grouping is not ready yet: detection alone cannot tell " +
                        "who is who, so TeleCloud shows real photos with faces instead of " +
                        "inventing person groups.",
                    color = TcMuted, fontSize = 13.sp, lineHeight = 19.sp
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        OutlinedButton(
            onClick = { confirmClear = true },
            modifier = Modifier.fillMaxWidth().height(54.dp),
            shape = CircleShape,
            border = androidx.compose.foundation.BorderStroke(1.5.dp, Color(0xFFB3261E))
        ) {
            Text("Clear face scan results", color = Color(0xFFB3261E), fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Default.Lock, null, tint = TcMuted, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(9.dp))
            Text(
                "Face data never leaves this device. It is not uploaded to Telegram " +
                    "and not stored on any server.",
                color = TcMuted, fontSize = 13.sp, lineHeight = 19.sp
            )
        }
    }
    if (confirmClear) {
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCard,
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear face scan results?") },
            text = { Text("Stored scan counts will be removed. Your photos are not touched.") },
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
                Text("Your starred cloud folders", color = TcMuted, fontSize = 13.sp)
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
                            HorizontalDivider(color = TcDivider, modifier = Modifier.padding(start = 82.dp))
                        }
                    }
                }
            }
        }
    }
}
