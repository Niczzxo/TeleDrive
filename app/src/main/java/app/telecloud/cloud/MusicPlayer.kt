package app.telecloud.cloud

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

data class Song(
    val id: Long, val title: String, val artist: String, val album: String,
    val albumId: Long, val durationMs: Long, val folder: String, val uri: Uri
)

/** Hoisted player state: survives tab switches inside the activity. */
class MusicController(private val appContext: Context) {
    private var player: MediaPlayer? = null
    var queue by mutableStateOf<List<Song>>(emptyList())
    var index by mutableIntStateOf(-1)
    var isPlaying by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var shuffle by mutableStateOf(false)
    var repeat by mutableStateOf(false)
    var speed by mutableFloatStateOf(1f)
    var sleepMinutes by mutableIntStateOf(0)
    var error by mutableStateOf<String?>(null)
    private val handler = Handler(Looper.getMainLooper())
    private var sleepRunnable: Runnable? = null

    val current: Song? get() = queue.getOrNull(index)

    fun playQueue(songs: List<Song>, startAt: Int, shuffleFirst: Boolean = false) {
        if (songs.isEmpty()) return
        queue = if (shuffleFirst) songs.shuffled() else songs
        shuffle = shuffleFirst
        playAt(if (shuffleFirst) 0 else startAt.coerceIn(0, queue.lastIndex))
    }

    fun playAt(i: Int) {
        val song = queue.getOrNull(i) ?: return
        index = i
        error = null
        try {
            player?.release()
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
                )
                setDataSource(appContext, song.uri)
                setOnPreparedListener {
                    durationMs = it.duration.toLong().coerceAtLeast(song.durationMs)
                    if (speed != 1f) runCatching { it.playbackParams = it.playbackParams.setSpeed(speed) }
                    it.start(); this@MusicController.isPlaying = true
                }
                setOnCompletionListener {
                    if (repeat) { it.seekTo(0); it.start() } else next()
                }
                setOnErrorListener { _, _, _ ->
                    error = "Could not play this track."; this@MusicController.isPlaying = false; true
                }
                prepareAsync()
            }
            positionMs = 0L
            durationMs = song.durationMs
        } catch (e: Exception) {
            error = "Could not play this track: ${e.message ?: "unknown error"}"
            isPlaying = false
        }
    }

    /** Insert after the current song; starts playback if nothing is queued. */
    fun playNext(song: Song) {
        if (queue.isEmpty() || index < 0) { playQueue(listOf(song), 0); return }
        val updated = queue.toMutableList()
        updated.removeAll { it.id == song.id && it !== current }
        val insertAt = (updated.indexOfFirst { it.id == current?.id } + 1)
            .coerceIn(0, updated.size)
        updated.add(insertAt, song)
        queue = updated
        index = updated.indexOfFirst { it.id == current?.id }.coerceAtLeast(0)
    }

    fun addToQueue(song: Song) {
        if (queue.isEmpty() || index < 0) { playQueue(listOf(song), 0); return }
        if (queue.none { it.id == song.id }) queue = queue + song
    }

    fun toggle() {
        val p = player ?: return
        try {
            if (p.isPlaying) { p.pause(); isPlaying = false }
            else { p.start(); isPlaying = true }
        } catch (_: Exception) { }
    }

    fun next() {
        if (queue.isEmpty()) return
        val n = if (shuffle && queue.size > 1) {
            var r = Random.nextInt(queue.size); if (r == index) r = (r + 1) % queue.size; r
        } else index + 1
        if (n > queue.lastIndex) { isPlaying = false; player?.pause() } else playAt(n)
    }

    fun previous() {
        if (positionMs > 3000 || index <= 0) seekTo(0) else playAt(index - 1)
    }

    fun seekTo(ms: Long) {
        val target = ms.coerceIn(0L, durationMs.coerceAtLeast(0L))
        runCatching { player?.seekTo(target.toInt()) }
        positionMs = target
    }

    fun seekBy(deltaMs: Long) = seekTo(positionMs + deltaMs)

    fun applySpeed(value: Float) {
        speed = value
        player?.let { p -> runCatching { p.playbackParams = p.playbackParams.setSpeed(value) } }
    }

    fun setSleepTimer(minutes: Int) {
        sleepMinutes = minutes
        sleepRunnable?.let { handler.removeCallbacks(it) }
        if (minutes > 0) {
            val r = Runnable {
                player?.pause(); isPlaying = false; sleepMinutes = 0
                Toast.makeText(appContext, "Sleep timer: playback paused", Toast.LENGTH_SHORT).show()
            }
            sleepRunnable = r
            handler.postDelayed(r, minutes * 60_000L)
        }
    }

    fun audioSessionId(): Int = runCatching { player?.audioSessionId ?: 0 }.getOrDefault(0)

    fun refreshPosition() {
        player?.let { p ->
            runCatching {
                positionMs = p.currentPosition.toLong()
                if (p.duration > 0) durationMs = p.duration.toLong()
                isPlaying = p.isPlaying
            }
        }
    }

    fun release() {
        sleepRunnable?.let { handler.removeCallbacks(it) }
        player?.release(); player = null; isPlaying = false
    }
}

private fun audioPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE

private fun loadSongs(context: Context): List<Song> {
    val songs = mutableListOf<Song>()
    val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    val projection = mutableListOf(
        MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
        MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION
    )
    if (Build.VERSION.SDK_INT >= 29) projection.add(MediaStore.Audio.Media.RELATIVE_PATH)
    else @Suppress("DEPRECATION") projection.add(MediaStore.Audio.Media.DATA)
    context.contentResolver.query(
        collection, projection.toTypedArray(), null, null,
        MediaStore.Audio.Media.TITLE + " ASC"
    )?.use { cursor ->
        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
        val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
        val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
        val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
        val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
        val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
        val pathCol = cursor.getColumnIndex(
            if (Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.RELATIVE_PATH
            else @Suppress("DEPRECATION") MediaStore.Audio.Media.DATA
        )
        while (cursor.moveToNext()) {
            val id = cursor.getLong(idCol)
            val rawPath = if (pathCol >= 0) cursor.getString(pathCol).orEmpty() else ""
            val folder = rawPath.trim('/').substringAfterLast('/').ifBlank { "Music" }
            songs.add(
                Song(
                    id = id,
                    title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Unknown title",
                    artist = cursor.getString(artistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "Unknown artist",
                    album = cursor.getString(albumCol)?.takeIf { it.isNotBlank() } ?: "Unknown album",
                    albumId = cursor.getLong(albumIdCol),
                    durationMs = cursor.getLong(durCol),
                    folder = folder,
                    uri = ContentUris.withAppendedId(collection, id)
                )
            )
        }
    }
    return songs
}

@Composable
fun AlbumArt(albumId: Long, size: Int, corner: Int = 12, fill: Boolean = false) {
    val context = LocalContext.current
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, albumId) {
        value = withContext(Dispatchers.IO) {
            try {
                val artUri = ContentUris.withAppendedId(
                    Uri.parse("content://media/external/audio/albumart"), albumId
                )
                context.contentResolver.openInputStream(artUri)?.use { input ->
                    BitmapFactory.decodeStream(input)?.asImageBitmap()
                }
            } catch (_: Exception) { null }
        }
    }
    val bmp = bitmap
    val artAlpha by animateFloatAsState(
        if (bmp != null) 1f else 0f, tween(250), label = "artFade"
    )
    if (bmp != null) {
        Image(
            bmp, null, contentScale = ContentScale.Crop,
            modifier = (if (fill) Modifier.fillMaxSize() else Modifier.size(size.dp))
                .clip(RoundedCornerShape(corner.dp))
                .border(1.dp, Color.White.copy(alpha = 0.42f), RoundedCornerShape(corner.dp))
                .graphicsLayer { alpha = artAlpha }
        )
    } else {
        Box(
            (if (fill) Modifier.fillMaxSize() else Modifier.size(size.dp))
                .clip(RoundedCornerShape(corner.dp))
                .background(Brush.verticalGradient(listOf(TcBlue, TcMiniPlayer)))
                .border(1.dp, Color.White.copy(alpha = 0.42f), RoundedCornerShape(corner.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.MusicNote, null, tint = Color.White, modifier = Modifier.size((size / 2).dp))
        }
    }
}

private fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    return String.format(java.util.Locale.US, "%d:%02d", totalSec / 60, totalSec % 60)
}

private class MusicPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("telecloud_music", Context.MODE_PRIVATE)
    fun favourites(): Set<Long> =
        prefs.getStringSet("favourites", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
    fun saveFavourites(ids: Set<Long>) =
        prefs.edit().putStringSet("favourites", ids.map { it.toString() }.toSet()).apply()
    fun playlists(): Map<String, List<Long>> {
        val raw = prefs.getString("playlists", "{}") ?: "{}"
        return try {
            val obj = JSONObject(raw)
            obj.keys().asSequence().associateWith { name ->
                val arr = obj.optJSONArray(name) ?: JSONArray()
                (0 until arr.length()).map { arr.optLong(it) }
            }
        } catch (_: Exception) { emptyMap() }
    }
    fun savePlaylists(map: Map<String, List<Long>>) {
        val obj = JSONObject()
        map.forEach { (name, ids) -> obj.put(name, JSONArray(ids)) }
        prefs.edit().putString("playlists", obj.toString()).apply()
    }
}

/** Music tabs from the UI file: every chip the same 104x40 pill,
 *  selected is the dark glass pill, the rest light glass. */
@Composable
private fun MusicChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(
        if (selected) TcSelectedNow else Color.White.copy(alpha = 0.72f), tween(200), label = "musicChipBg"
    )
    val fg by animateColorAsState(
        if (selected) TcSelectedFgNow else TcInkNow, tween(200), label = "musicChipFg"
    )
    Box(
        Modifier.width(104.dp).height(40.dp).clip(CircleShape).background(bg)
            .border(
                1.dp,
                if (selected) Color.Transparent else Color.White.copy(alpha = 0.85f),
                CircleShape
            )
            .pressScaleClick(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = fg, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Animated equalizer bars shown on the playing song row. */
@Composable
private fun PlayingEqBars() {
    val animationsEnabled = LocalTcAnimationsEnabled.current
    val transition = rememberInfiniteTransition(label = "eqBars")
    Row(
        Modifier.height(18.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        listOf(0, 250, 500).forEach { delayMs ->
            val fraction by transition.animateFloat(
                initialValue = 0.35f, targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    tween(450, delayMillis = if (animationsEnabled) delayMs else 0),
                    RepeatMode.Reverse
                ),
                label = "eqBar"
            )
            Box(
                Modifier.width(4.dp)
                    .height((18f * if (animationsEnabled) fraction else 0.7f).dp)
                    .clip(CircleShape).background(TcGreen)
            )
        }
    }
}

@Composable
fun MusicScreen(controller: MusicController, onBack: () -> Unit, onOpenNowPlaying: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { MusicPrefs(context) }
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, audioPermission()) == PackageManager.PERMISSION_GRANTED
        )
    }
    var denied by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok -> granted = ok; denied = !ok }
    var songs by remember { mutableStateOf<List<Song>?>(null) }
    var chip by remember { mutableStateOf("Songs") }
    var groupKey by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var sortBy by remember { mutableStateOf("Title") }
    var favourites by remember { mutableStateOf(prefs.favourites()) }
    var playlists by remember { mutableStateOf(prefs.playlists()) }
    var playlistTarget by remember { mutableStateOf<Song?>(null) }
    var creatingPlaylist by remember { mutableStateOf(false) }

    LaunchedEffect(granted) {
        if (granted) songs = withContext(Dispatchers.IO) { runCatching { loadSongs(context) }.getOrDefault(emptyList()) }
    }

    val all = songs.orEmpty()
    val sorted = when (sortBy) {
        "Artist" -> all.sortedBy { it.artist.lowercase() }
        "Duration" -> all.sortedByDescending { it.durationMs }
        else -> all.sortedBy { it.title.lowercase() }
    }
    val filtered = if (query.isBlank()) sorted else sorted.filter {
        it.title.contains(query, true) || it.artist.contains(query, true) || it.album.contains(query, true)
    }
    val visibleSongs: List<Song> = when {
        chip == "Songs" -> filtered
        chip == "Playlists" && groupKey != null ->
            (playlists[groupKey].orEmpty()).mapNotNull { id -> filtered.firstOrNull { it.id == id } }
        groupKey != null -> filtered.filter {
            when (chip) {
                "Albums" -> it.album == groupKey
                "Artists" -> it.artist == groupKey
                "Folders" -> it.folder == groupKey
                else -> true
            }
        }
        else -> emptyList()
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp).padding(bottom = 204.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("Music", size = 32)
                Text("${all.size} songs", color = TcMutedNow, fontSize = 14.sp)
            }
            BlackCircleButton(Icons.Default.Search, "Search songs", { searching = !searching })
            Spacer(Modifier.width(10.dp))
            var sortMenu by remember { mutableStateOf(false) }
            Box {
                BlackCircleButton(Icons.Default.Sort, "Sort", { sortMenu = true })
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    listOf("Title", "Artist", "Duration").forEach { option ->
                        DropdownMenuItem(
                            text = { Text("Sort by $option") },
                            onClick = { sortBy = option; sortMenu = false }
                        )
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = searching,
            enter = expandVertically(tween(250)) + fadeIn(tween(250)),
            exit = shrinkVertically(tween(250)) + fadeOut(tween(200))
        ) {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                singleLine = true, placeholder = { Text("Search songs or artists") },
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
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Songs", "Albums", "Artists", "Folders", "Playlists").forEach { label ->
                MusicChip(label, chip == label) { chip = label; groupKey = null }
            }
        }
        Spacer(Modifier.height(14.dp))

        when {
            !granted -> {
                EmptyState(
                    Icons.Default.MusicNote, "Music needs permission",
                    if (denied) "Permission was denied. Allow audio access to list songs on this device."
                    else "Allow audio access so TeleCloud can list songs stored on this device."
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Button(
                        onClick = { permissionLauncher.launch(audioPermission()) },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                    ) { Text("Allow audio access", color = TcSelectedFgNow) }
                }
            }
            songs == null -> LoadingState("Looking through your music…")
            all.isEmpty() -> EmptyState(Icons.Default.MusicNote, "No songs found", "No audio files were found on this device.")
            else -> {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { controller.playQueue(visibleSongs.ifEmpty { filtered }, 0) },
                        modifier = Modifier.weight(1f).height(48.dp), shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                    ) {
                        Icon(Icons.Default.PlayArrow, null, tint = TcSelectedFgNow, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Play all", color = TcSelectedFgNow, fontWeight = FontWeight.SemiBold)
                    }
                    Box(
                        Modifier.weight(1f).height(48.dp).tcGlass(999)
                            .pressScaleClick(onClick = {
                                controller.playQueue(
                                    visibleSongs.ifEmpty { filtered }, 0, shuffleFirst = true
                                )
                            }),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Shuffle, null, tint = TcInkNow, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Shuffle", color = TcInkNow, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (groupKey != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { groupKey = null }) {
                            Icon(Icons.Default.ArrowBack, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp)); Text("All $chip")
                        }
                        Text(groupKey!!, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
                when {
                    chip == "Playlists" && groupKey == null -> {
                        Column {
                            Button(
                                onClick = { creatingPlaylist = true },
                                modifier = Modifier.fillMaxWidth().height(52.dp),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                            ) {
                                Icon(Icons.Default.PlaylistAdd, null, tint = TcSelectedFgNow, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Create playlist", color = TcSelectedFgNow, fontWeight = FontWeight.SemiBold)
                            }
                            Spacer(Modifier.height(16.dp))
                            if (playlists.isEmpty()) {
                                EmptyState(
                                    Icons.Default.QueueMusic, "No playlists yet",
                                    "Create one here, or from any song's overflow menu."
                                )
                            } else {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    items(playlists.keys.sorted(), key = { it }) { name ->
                                        Row(
                                            Modifier.fillMaxWidth().tcGlass(20)
                                                .pressScaleClick(onClick = { groupKey = name })
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                Modifier.size(48.dp).clip(RoundedCornerShape(14.dp))
                                                    .background(Color(0xFFE3EEFF)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(Icons.Default.QueueMusic, null, tint = Color(0xFF2F6FE0))
                                            }
                                            Spacer(Modifier.width(13.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(name, fontWeight = FontWeight.SemiBold, fontSize = 16.5.sp, color = TcInkNow, maxLines = 1)
                                                Text("${playlists[name]?.size ?: 0} songs", color = TcMutedNow, fontSize = 13.5.sp)
                                            }
                                            Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    chip != "Songs" && groupKey == null -> {
                        val groups = filtered.groupBy {
                            when (chip) {
                                "Albums" -> it.album; "Artists" -> it.artist; else -> it.folder
                            }
                        }.toList().sortedBy { it.first.lowercase() }
                        if (chip == "Albums") {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                gridItems(groups, key = { it.first }) { (name, groupSongs) ->
                                    Column(
                                        Modifier.fillMaxWidth().tcGlass(22)
                                            .pressScaleClick(onClick = { groupKey = name })
                                            .padding(start = 9.dp, end = 9.dp, top = 9.dp, bottom = 12.dp)
                                    ) {
                                        Box(Modifier.fillMaxWidth().height(110.dp)) {
                                            AlbumArt(groupSongs.first().albumId, 110, corner = 15, fill = true)
                                        }
                                        Spacer(Modifier.height(9.dp))
                                        Text(
                                            name, fontWeight = FontWeight.SemiBold, fontSize = 16.5.sp,
                                            color = TcInkNow, maxLines = 1,
                                            modifier = Modifier.padding(horizontal = 6.dp)
                                        )
                                        Text(
                                            "${groupSongs.first().artist} · ${groupSongs.size} songs",
                                            color = TcMutedNow, fontSize = 13.5.sp, maxLines = 1,
                                            modifier = Modifier.padding(horizontal = 6.dp)
                                        )
                                    }
                                }
                            }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                items(groups, key = { it.first }) { (name, groupSongs) ->
                                    Row(
                                        Modifier.fillMaxWidth().tcGlass(20)
                                            .pressScaleClick(onClick = { groupKey = name })
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (chip == "Artists") {
                                            AlbumArt(groupSongs.first().albumId, 48, corner = 24)
                                        } else {
                                            Box(
                                                Modifier.size(48.dp).clip(RoundedCornerShape(14.dp))
                                                    .background(Color(0xFFE3EEFF)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(Icons.Default.MusicNote, null, tint = Color(0xFF2F6FE0))
                                            }
                                        }
                                        Spacer(Modifier.width(13.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(name, fontWeight = FontWeight.SemiBold, fontSize = 16.5.sp, color = TcInkNow, maxLines = 1)
                                            Text("${groupSongs.size} songs", color = TcMutedNow, fontSize = 13.5.sp)
                                        }
                                        Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                                    }
                                }
                            }
                        }
                    }
                    visibleSongs.isEmpty() -> EmptyState(
                        Icons.Default.Search, "Nothing here",
                        "No songs match this view."
                    )
                    else -> {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            itemsIndexed(visibleSongs, key = { _, s -> s.id }) { i, song ->
                                val isCurrent = controller.current?.id == song.id
                                Row(
                                    Modifier.fillMaxWidth().tcGlass(20)
                                        .pressScaleClick(onClick = {
                                            controller.playQueue(visibleSongs, i)
                                        })
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AlbumArt(song.albumId, 48, corner = 14)
                                    Spacer(Modifier.width(13.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            song.title, fontWeight = FontWeight.SemiBold,
                                            fontSize = 16.5.sp, maxLines = 1,
                                            color = if (isCurrent) Color(0xFF0D7A4B) else TcInkNow
                                        )
                                        Text(
                                            "${song.artist} · ${formatDuration(song.durationMs)}",
                                            color = TcMutedNow, fontSize = 13.5.sp, maxLines = 1
                                        )
                                    }
                                    if (isCurrent && controller.isPlaying) {
                                        PlayingEqBars()
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    if (song.id in favourites) {
                                        Icon(
                                            Icons.Default.Favorite, "Favourite",
                                            tint = Color(0xFFEC5F9E), modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    var menu by remember(song.id) { mutableStateOf(false) }
                                    Box {
                                        IconButton(onClick = { menu = true }) {
                                            Icon(Icons.Default.MoreVert, "Song options", tint = TcMutedNow)
                                        }
                                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                            DropdownMenuItem(text = { Text("Play") }, onClick = {
                                                menu = false; controller.playQueue(visibleSongs, i)
                                            })
                                            DropdownMenuItem(text = { Text("Play next") }, onClick = {
                                                menu = false; controller.playNext(song)
                                                Toast.makeText(context, "Playing next", Toast.LENGTH_SHORT).show()
                                            })
                                            DropdownMenuItem(text = { Text("Add to queue") }, onClick = {
                                                menu = false; controller.addToQueue(song)
                                                Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
                                            })
                                            DropdownMenuItem(text = { Text("Add to playlist") }, onClick = {
                                                menu = false; playlistTarget = song
                                            })
                                            DropdownMenuItem(
                                                text = { Text(if (song.id in favourites) "Remove favourite" else "Add favourite") },
                                                onClick = {
                                                    menu = false
                                                    val adding = song.id !in favourites
                                                    favourites = if (adding) favourites + song.id else favourites - song.id
                                                    prefs.saveFavourites(favourites)
                                                    Toast.makeText(
                                                        context,
                                                        if (adding) "Added to favourites" else "Removed from favourites",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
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
        controller.error?.let {
            Text(it, color = Color(0xFFB3261E), fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        }
    }

    playlistTarget?.let { song ->
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { playlistTarget = null },
            title = { TcWindowBackdropBlur(); Text("Add to playlist") },
            text = {
                Column {
                    playlists.keys.sorted().forEach { name ->
                        TextButton(onClick = {
                            val updated = playlists.toMutableMap()
                            updated[name] = ((updated[name].orEmpty()) + song.id).distinct()
                            playlists = updated; prefs.savePlaylists(updated)
                            playlistTarget = null
                            Toast.makeText(context, "Added to $name", Toast.LENGTH_SHORT).show()
                        }) { Text(name) }
                    }
                    OutlinedTextField(
                        value = newName, onValueChange = { newName = it.take(60) },
                        label = { Text("New playlist name") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        val updated = playlists.toMutableMap()
                        updated[newName.trim()] = listOf(song.id)
                        playlists = updated; prefs.savePlaylists(updated)
                        playlistTarget = null
                    }
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { playlistTarget = null }) { Text("Cancel") } }
        )
    }

    if (creatingPlaylist) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { creatingPlaylist = false },
            title = { TcWindowBackdropBlur(); Text("Create playlist", fontWeight = FontWeight.Bold, color = TcInkNow) },
            text = {
                OutlinedTextField(
                    value = newName, onValueChange = { newName = it.take(60) },
                    label = { Text("Playlist name") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        val updated = playlists.toMutableMap()
                        if (newName.trim() !in updated) updated[newName.trim()] = emptyList()
                        playlists = updated; prefs.savePlaylists(updated)
                        creatingPlaylist = false
                    }
                ) { Text("Create", color = TcInkNow, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { creatingPlaylist = false }) { Text("Cancel", color = TcMutedNow) }
            }
        )
    }
}

@Composable
fun MiniPlayer(controller: MusicController, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val song = controller.current ?: return
    LaunchedEffect(controller.isPlaying, controller.index) {
        while (true) { controller.refreshPosition(); delay(500) }
    }
    // Slide-up entry like the UI file mini-in animation
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val animationsEnabled = LocalTcAnimationsEnabled.current
    val entryOffset by animateFloatAsState(
        if (entered || !animationsEnabled) 0f else 26f,
        tween(if (animationsEnabled) 400 else 0), label = "miniIn"
    )
    val entryAlpha by animateFloatAsState(
        if (entered || !animationsEnabled) 1f else 0f,
        tween(if (animationsEnabled) 400 else 0), label = "miniFade"
    )
    val progress = if (controller.durationMs > 0) {
        (controller.positionMs.toFloat() / controller.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    Box(
        modifier.fillMaxWidth()
            .graphicsLayer { translationY = entryOffset; alpha = entryAlpha }
            .shadow(18.dp, RoundedCornerShape(22.dp), clip = false)
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.linearGradient(listOf(Color(0xFF16233C), Color(0xFF0A1428)))
            )
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(22.dp))
            .pressScaleClick(onClick = onOpen)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Cover is part of the tap target that opens Now Playing
            AlbumArt(song.albumId, 47, corner = 13)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    song.title, color = Color.White, fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp, maxLines = 1
                )
                Text(song.artist, color = Color(0xFF93A5BC), fontSize = 13.5.sp, maxLines = 1)
            }
            MiniGlassButton(
                if (controller.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                if (controller.isPlaying) "Pause" else "Play"
            ) { controller.toggle() }
            Spacer(Modifier.width(8.dp))
            MiniGlassButton(Icons.Default.SkipNext, "Next") { controller.next() }
        }
        Box(
            Modifier.align(Alignment.BottomStart)
                .padding(start = 14.dp, end = 14.dp, bottom = 5.dp)
                .fillMaxWidth().height(3.dp).clip(CircleShape)
                .background(Color.White.copy(alpha = 0.18f))
        ) {
            Box(
                Modifier.fillMaxWidth(progress).height(3.dp).clip(CircleShape)
                    .background(TcPauseBlue)
            )
        }
    }
}

@Composable
private fun MiniGlassButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit
) {
    Box(
        Modifier.size(40.dp).clip(CircleShape)
            .background(Color.White.copy(alpha = 0.10f))
            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
            .pressScaleClick(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, description, tint = Color.White, modifier = Modifier.size(22.dp)) }
}

@Composable
fun NowPlayingScreen(controller: MusicController, onClose: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { MusicPrefs(context) }
    var favourites by remember { mutableStateOf(prefs.favourites()) }
    var playlists by remember { mutableStateOf(prefs.playlists()) }
    var showQueue by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var showAddPlaylist by remember { mutableStateOf(false) }
    var showEqualizer by remember { mutableStateOf(false) }
    var showAudioMore by remember { mutableStateOf(false) }
    var playerSettings by remember { mutableStateOf(PlayerSettingsState()) }
    var equalizerState by remember { mutableStateOf(EqualizerState()) }
    val equalizerController = remember { EqualizerController() }
    fun applyPlayerSettings(next: PlayerSettingsState) {
        playerSettings = next
        controller.applySpeed(next.speed)
        controller.setSleepTimer(sleepTimerMinutes(next.sleepTimerLabel))
    }
    val song = controller.current
    LaunchedEffect(controller.index, controller.isPlaying) {
        val session = controller.audioSessionId()
        if (session != 0) equalizerController.bind(session, equalizerState)
    }

    LaunchedEffect(controller.isPlaying, controller.index) {
        while (true) { controller.refreshPosition(); delay(400) }
    }

    // Now Playing follows the theme like the UI file: light surface in
    // light mode, navy gradient in dark mode. Sheets follow the same flag.
    val darkTheme = LocalTcDarkTheme.current
    val npInk = if (darkTheme) Color.White else TcInkNow
    val npMuted = if (darkTheme) Color(0xFF93A5BC) else Color(0xFF4E5A68)
    val npGlass = if (darkTheme) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.65f)
    val npGlassBorder = if (darkTheme) Color.White.copy(alpha = 0.20f) else TcInkNow.copy(alpha = 0.12f)
    val npBackground = if (darkTheme) {
        Brush.verticalGradient(listOf(Color(0xFF0D1830), Color(0xFF081020)))
    } else {
        Brush.verticalGradient(listOf(Color(0xFFEEF1F4), Color(0xFFD7DEE5)))
    }
    Column(
        Modifier.fillMaxSize().background(npBackground)
            .padding(horizontal = 24.dp).padding(top = 18.dp, bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose, modifier = Modifier.size(44.dp)) {
                Icon(
                    Icons.Default.KeyboardArrowDown, "Collapse player",
                    tint = npInk, modifier = Modifier.size(28.dp)
                )
            }
            Text("Now playing", color = npInk, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
        }
        if (song == null) {
            Spacer(Modifier.height(80.dp))
            Text("Nothing is playing yet.", color = npMuted)
            return@Column
        }
        Spacer(Modifier.height(28.dp))
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val artSize = minOf((maxWidth.value * 0.78f).toInt(), 272)
            Box(
                Modifier.shadow(30.dp, RoundedCornerShape(24.dp), clip = false)
            ) {
                AlbumArt(song.albumId, artSize, corner = 24)
            }
        }
        Spacer(Modifier.height(30.dp))
        Text(
            song.title, color = npInk, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        Spacer(Modifier.height(4.dp))
        Text(song.artist, color = npMuted, fontSize = 15.sp, maxLines = 1)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(30.dp), verticalAlignment = Alignment.CenterVertically) {
            NpGlassButton(
                icon = if (song.id in favourites) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                description = "Favourite",
                tint = if (song.id in favourites) Color(0xFFEC5F9E) else npInk,
                glass = npGlass, border = npGlassBorder
            ) {
                favourites = if (song.id in favourites) favourites - song.id else favourites + song.id
                prefs.saveFavourites(favourites)
            }
            NpGlassButton(
                icon = Icons.Default.PlaylistAdd, description = "Add to playlist",
                tint = npInk, glass = npGlass, border = npGlassBorder
            ) { showAddPlaylist = true }
        }
        if (controller.queue.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                "${controller.index + 1} of ${controller.queue.size}",
                color = if (darkTheme) Color(0xFF71839C) else Color(0xFF5B6672),
                fontSize = 14.sp
            )
        }
        Spacer(Modifier.height(8.dp))
        var scrubbing by remember { mutableStateOf<Float?>(null) }
        val fraction = scrubbing ?: if (controller.durationMs > 0)
            (controller.positionMs.toFloat() / controller.durationMs.toFloat()).coerceIn(0f, 1f) else 0f
        Slider(
            value = fraction,
            onValueChange = { scrubbing = it },
            onValueChangeFinished = {
                scrubbing?.let { controller.seekTo((it * controller.durationMs).toLong()) }
                scrubbing = null
            },
            colors = SliderDefaults.colors(
                thumbColor = if (darkTheme) Color.White else TcInkNow,
                activeTrackColor = if (darkTheme) Color.White else TcBlue,
                inactiveTrackColor = if (darkTheme) {
                    Color.White.copy(alpha = 0.22f)
                } else TcInkNow.copy(alpha = 0.18f)
            )
        )
        Row(Modifier.fillMaxWidth()) {
            Text(formatDuration(controller.positionMs), color = npMuted, fontSize = 13.sp)
            Spacer(Modifier.weight(1f))
            Text(formatDuration(controller.durationMs), color = npMuted, fontSize = 13.sp)
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            NpGlassButton(
                Icons.Default.Shuffle, "Shuffle",
                tint = if (controller.shuffle) TcBlue else npInk,
                glass = npGlass, border = npGlassBorder
            ) { controller.shuffle = !controller.shuffle }
            NpGlassButton(
                Icons.Default.SkipPrevious, "Previous", tint = npInk,
                glass = npGlass, border = npGlassBorder, iconSize = 29
            ) { controller.previous() }
            NpGlassButton(
                Icons.Default.Replay10, "Back 10 seconds", tint = npInk,
                glass = npGlass, border = npGlassBorder, iconSize = 28
            ) { controller.seekBy(-10_000) }
            Box(
                Modifier.size(68.dp).clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF8CB4FF), Color(0xFF5A8DFF))
                        )
                    )
                    .border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape)
                    .pressScaleClick(onClick = { controller.toggle() }),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (controller.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (controller.isPlaying) "Pause" else "Play",
                    tint = Color.White, modifier = Modifier.size(34.dp)
                )
            }
            NpGlassButton(
                Icons.Default.Forward10, "Forward 10 seconds", tint = npInk,
                glass = npGlass, border = npGlassBorder, iconSize = 28
            ) { controller.seekBy(10_000) }
            NpGlassButton(
                Icons.Default.SkipNext, "Next", tint = npInk,
                glass = npGlass, border = npGlassBorder, iconSize = 29
            ) { controller.next() }
            NpGlassButton(
                Icons.Default.Repeat, "Repeat",
                tint = if (controller.repeat) TcBlue else npInk,
                glass = npGlass, border = npGlassBorder
            ) { controller.repeat = !controller.repeat }
        }
        Spacer(Modifier.weight(1f))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                Modifier.size(46.dp).clip(CircleShape)
                    .background(if (darkTheme) Color.White.copy(alpha = 0.16f) else TcInkNow.copy(alpha = 0.08f))
                    .border(1.dp, npGlassBorder, CircleShape)
                    .pressScaleClick(onClick = { showSpeed = true }),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "${controller.speed}×", color = npInk,
                    fontWeight = FontWeight.Bold, fontSize = 14.sp
                )
            }
            NpGlassButton(
                Icons.Default.GraphicEq, "Equalizer", tint = npInk,
                glass = npGlass, border = npGlassBorder
            ) { showEqualizer = true }
            NpGlassButton(
                Icons.Default.Bedtime, "Sleep timer",
                tint = if (controller.sleepMinutes > 0) TcBlue else npInk,
                glass = npGlass, border = npGlassBorder
            ) { showSleep = true }
            NpGlassButton(
                Icons.Default.QueueMusic, "Queue", tint = npInk,
                glass = npGlass, border = npGlassBorder
            ) { showQueue = true }
            var menu by remember { mutableStateOf(false) }
            Box {
                NpGlassButton(
                    Icons.Default.MoreVert, "More", tint = npInk,
                    glass = npGlass, border = npGlassBorder
                ) { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Add to playlist") }, onClick = { menu = false; showAddPlaylist = true })
                    DropdownMenuItem(text = { Text("Sleep timer") }, onClick = { menu = false; showSleep = true })
                    DropdownMenuItem(text = { Text("Playback speed") }, onClick = { menu = false; showSpeed = true })
                    DropdownMenuItem(text = { Text("More options") }, onClick = { menu = false; showAudioMore = true })
                }
            }
        }
    }

    if (showQueue) {
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { showQueue = false },
            title = { TcWindowBackdropBlur(); Text("Queue (${controller.queue.size})") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    itemsIndexed(controller.queue, key = { _, s -> s.id }) { i, queued ->
                        Row(
                            Modifier.fillMaxWidth().clickable { controller.playAt(i); showQueue = false }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (i == controller.index) {
                                Icon(Icons.Default.GraphicEq, null, tint = TcBlue, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(queued.title, maxLines = 1, fontWeight = if (i == controller.index) FontWeight.Bold else FontWeight.Normal)
                                Text(queued.artist, color = TcMutedNow, fontSize = 12.sp, maxLines = 1)
                            }
                            Text(formatDuration(queued.durationMs), color = TcMutedNow, fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showQueue = false }) { Text("Close") } }
        )
    }
    if (showSpeed) {
        PlaybackSpeedSheet(
            state = playerSettings,
            onStateChange = { applyPlayerSettings(it) },
            onDismiss = { showSpeed = false },
            darkTheme = darkTheme
        )
    }
    if (showSleep) {
        SleepTimerSheet(
            state = playerSettings,
            onStateChange = { applyPlayerSettings(it) },
            onDismiss = { showSleep = false },
            isVideo = false,
            darkTheme = darkTheme
        )
    }
    if (showEqualizer) {
        EqualizerSheet(
            state = equalizerState,
            onStateChange = { equalizerState = it },
            onDismiss = { showEqualizer = false },
            audioSessionId = controller.audioSessionId(),
            effectController = equalizerController,
            darkTheme = darkTheme
        )
    }
    if (showAudioMore) {
        AudioPlayerMoreSheet(
            state = playerSettings,
            onStateChange = { applyPlayerSettings(it) },
            onDismiss = { showAudioMore = false },
            currentPositionMs = controller.positionMs,
            fileInfo = PlayerFileInfo(
                name = song?.title.orEmpty(),
                durationText = song?.let { formatDuration(it.durationMs) }.orEmpty(),
                location = song?.folder.orEmpty(),
                audioText = song?.artist.orEmpty()
            ),
            equalizerState = equalizerState,
            onEqualizerStateChange = { equalizerState = it },
            audioSessionId = controller.audioSessionId(),
            equalizerController = equalizerController,
            darkTheme = darkTheme
        )
    }
    if (showAddPlaylist && song != null) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { showAddPlaylist = false },
            title = { TcWindowBackdropBlur(); Text("Add to playlist") },
            text = {
                Column {
                    playlists.keys.sorted().forEach { name ->
                        TextButton(onClick = {
                            val updated = playlists.toMutableMap()
                            updated[name] = ((updated[name].orEmpty()) + song.id).distinct()
                            playlists = updated; prefs.savePlaylists(updated)
                            showAddPlaylist = false
                            Toast.makeText(context, "Added to $name", Toast.LENGTH_SHORT).show()
                        }) { Text(name) }
                    }
                    OutlinedTextField(
                        value = newName, onValueChange = { newName = it.take(60) },
                        label = { Text("New playlist name") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = newName.isNotBlank(), onClick = {
                    val updated = playlists.toMutableMap()
                    updated[newName.trim()] = listOf(song.id)
                    playlists = updated; prefs.savePlaylists(updated)
                    showAddPlaylist = false
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showAddPlaylist = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun NpGlassButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    tint: Color,
    glass: Color,
    border: Color,
    iconSize: Int = 24,
    onClick: () -> Unit
) {
    Box(
        Modifier.size(46.dp).clip(CircleShape).background(glass)
            .border(1.dp, border, CircleShape)
            .pressScaleClick(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, description, tint = tint, modifier = Modifier.size(iconSize.dp)) }
}
