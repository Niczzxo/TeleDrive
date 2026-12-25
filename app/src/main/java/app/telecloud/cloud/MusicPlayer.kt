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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
fun AlbumArt(albumId: Long, size: Int, corner: Int = 12) {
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
            modifier = Modifier.size(size.dp).clip(RoundedCornerShape(corner.dp))
                .graphicsLayer { alpha = artAlpha }
        )
    } else {
        Box(
            Modifier.size(size.dp).clip(RoundedCornerShape(corner.dp))
                .background(Brush.verticalGradient(listOf(TcBlue, TcMiniPlayer))),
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

/** Reference music tabs: active "Songs" is plain bold underlined text,
 *  other active tabs are grey-filled pills; inactive are white pills. */
@Composable
private fun MusicChip(label: String, selected: Boolean, onClick: () -> Unit) {
    if (label == "Songs" && selected) {
        Column(
            Modifier.pressScaleClick(onClick = onClick)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(label, color = TcInk, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier.width(34.dp).height(3.dp).clip(CircleShape).background(TcInk)
            )
        }
    } else {
        Box(
            Modifier.clip(CircleShape)
                .background(if (selected) Color(0xFFE1E6EA) else TcCard)
                .then(
                    if (selected) Modifier
                    else Modifier.border(1.dp, TcDivider, CircleShape)
                )
                .pressScaleClick(onClick = onClick)
                .padding(horizontal = 18.dp, vertical = 10.dp)
        ) {
            Text(
                label, color = TcInk, fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold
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

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 190.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("Music", size = 28)
                Text("${all.size} songs on this device", color = TcMuted, fontSize = 13.sp)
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
        if (searching) {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                singleLine = true, placeholder = { Text("Search songs, artists, albums") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                shape = RoundedCornerShape(28.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = TcCard, unfocusedContainerColor = TcCard,
                    focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent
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
                        colors = ButtonDefaults.buttonColors(containerColor = TcInk)
                    ) { Text("Allow audio access", color = Color.White) }
                }
            }
            songs == null -> LoadingState("Looking through your music…")
            all.isEmpty() -> EmptyState(Icons.Default.MusicNote, "No songs found", "No audio files were found on this device.")
            else -> {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { controller.playQueue(visibleSongs.ifEmpty { filtered }, 0) },
                        modifier = Modifier.weight(1f).height(50.dp), shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = TcInk)
                    ) {
                        Icon(Icons.Default.PlayArrow, null, tint = Color.White)
                        Spacer(Modifier.width(6.dp)); Text("Play all", color = Color.White)
                    }
                    OutlinedButton(
                        onClick = { controller.playQueue(visibleSongs.ifEmpty { filtered }, 0, shuffleFirst = true) },
                        modifier = Modifier.weight(1f).height(50.dp), shape = CircleShape
                    ) {
                        Icon(Icons.Default.Shuffle, null, tint = TcInk)
                        Spacer(Modifier.width(6.dp)); Text("Shuffle", color = TcInk)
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
                        if (playlists.isEmpty()) {
                            EmptyState(
                                Icons.Default.QueueMusic, "No playlists yet",
                                "Use a song's menu to add it to a playlist. Playlists are kept in TeleCloud on this device."
                            )
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(playlists.keys.sorted(), key = { it }) { name ->
                                    WhiteCard(Modifier.fillMaxWidth(), onClick = { groupKey = name }) {
                                        ToolRowContent(
                                            Icons.Default.QueueMusic, name,
                                            "${playlists[name]?.size ?: 0} songs"
                                        ) { Icon(Icons.Default.ChevronRight, null, tint = TcMuted) }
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
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(groups, key = { it.first }) { (name, groupSongs) ->
                                WhiteCard(Modifier.fillMaxWidth(), onClick = { groupKey = name }) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        AlbumArt(groupSongs.first().albumId, 52)
                                        Spacer(Modifier.width(14.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                            Text("${groupSongs.size} songs", color = TcMuted, fontSize = 13.sp)
                                        }
                                        Icon(Icons.Default.ChevronRight, null, tint = TcMuted)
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
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            itemsIndexed(visibleSongs, key = { _, s -> s.id }) { i, song ->
                                val isCurrent = controller.current?.id == song.id
                                WhiteCard(
                                    Modifier.fillMaxWidth()
                                        .then(if (isCurrent) Modifier.border(2.dp, TcBlue, RoundedCornerShape(24.dp)) else Modifier),
                                    onClick = { controller.playQueue(visibleSongs, i) }
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        AlbumArt(song.albumId, 54)
                                        Spacer(Modifier.width(14.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(song.title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                            Text(
                                                "${song.artist} · ${formatDuration(song.durationMs)}",
                                                color = TcMuted, fontSize = 13.sp, maxLines = 1
                                            )
                                        }
                                        if (song.id in favourites) {
                                            Icon(Icons.Default.Favorite, "Favourite", tint = Color(0xFFE4572E), modifier = Modifier.size(20.dp))
                                        }
                                        var menu by remember(song.id) { mutableStateOf(false) }
                                        Box {
                                            IconButton(onClick = { menu = true }) {
                                                Icon(Icons.Default.MoreVert, "Song options", tint = TcMuted)
                                            }
                                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                                DropdownMenuItem(text = { Text("Play") }, onClick = {
                                                    menu = false; controller.playQueue(visibleSongs, i)
                                                })
                                                DropdownMenuItem(text = { Text("Add to playlist") }, onClick = {
                                                    menu = false; playlistTarget = song
                                                })
                                                DropdownMenuItem(
                                                    text = { Text(if (song.id in favourites) "Remove favourite" else "Add favourite") },
                                                    onClick = {
                                                        menu = false
                                                        favourites = if (song.id in favourites) favourites - song.id else favourites + song.id
                                                        prefs.saveFavourites(favourites)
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
        }
        controller.error?.let {
            Text(it, color = Color(0xFFB3261E), fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        }
    }

    playlistTarget?.let { song ->
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCard,
            onDismissRequest = { playlistTarget = null },
            title = { Text("Add to playlist") },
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
}

@Composable
fun MiniPlayer(controller: MusicController, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val song = controller.current ?: return
    LaunchedEffect(controller.isPlaying, controller.index) {
        while (true) { controller.refreshPosition(); delay(500) }
    }
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(TcMiniPlayer)
            .pressScaleClick(onClick = onOpen).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AlbumArt(song.albumId, 44, corner = 10)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(song.artist, color = Color.White.copy(alpha = 0.65f), fontSize = 13.sp, maxLines = 1)
        }
        IconButton(onClick = { controller.toggle() }) {
            Icon(
                if (controller.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                if (controller.isPlaying) "Pause" else "Play", tint = Color.White
            )
        }
        IconButton(onClick = { controller.next() }) {
            Icon(Icons.Default.SkipNext, "Next", tint = Color.White)
        }
    }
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

    Column(
        Modifier.fillMaxSize().background(TcNowPlaying)
            .padding(horizontal = 24.dp).padding(top = 18.dp, bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) {
                Icon(Icons.Default.KeyboardArrowDown, "Close player", tint = Color.White)
            }
            Text("Now playing", color = Color.White, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
        }
        if (song == null) {
            Spacer(Modifier.height(80.dp))
            Text("Nothing is playing yet.", color = Color.White.copy(alpha = 0.7f))
            return@Column
        }
        Spacer(Modifier.height(24.dp))
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val artSize = minOf(maxWidth.value.toInt(), 340)
            AlbumArt(song.albumId, artSize, corner = 24)
        }
        Spacer(Modifier.height(26.dp))
        Text(song.title, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 2)
        Spacer(Modifier.height(6.dp))
        Text(song.artist, color = Color.White.copy(alpha = 0.65f), fontSize = 15.sp, maxLines = 1)
        if (controller.queue.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                "${controller.index + 1} of ${controller.queue.size}",
                color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = {
                favourites = if (song.id in favourites) favourites - song.id else favourites + song.id
                prefs.saveFavourites(favourites)
            }) {
                Icon(
                    if (song.id in favourites) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    "Favourite",
                    tint = if (song.id in favourites) Color(0xFFE4572E) else Color.White
                )
            }
            IconButton(onClick = { showAddPlaylist = true }) {
                Icon(Icons.Default.PlaylistAdd, "Add to playlist", tint = Color.White)
            }
        }
        Spacer(Modifier.height(10.dp))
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
                thumbColor = Color.White, activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.25f)
            )
        )
        Row(Modifier.fillMaxWidth()) {
            Text(formatDuration(controller.positionMs), color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
            Spacer(Modifier.weight(1f))
            Text(formatDuration(controller.durationMs), color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
        }
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = { controller.shuffle = !controller.shuffle }) {
                Icon(Icons.Default.Shuffle, "Shuffle", tint = if (controller.shuffle) TcBlue else Color.White)
            }
            IconButton(onClick = { controller.previous() }) {
                Icon(Icons.Default.SkipPrevious, "Previous", tint = Color.White, modifier = Modifier.size(34.dp))
            }
            IconButton(onClick = { controller.seekBy(-10_000) }) {
                Icon(Icons.Default.Replay10, "Back 10 seconds", tint = Color.White, modifier = Modifier.size(30.dp))
            }
            Box(
                Modifier.size(64.dp).clip(CircleShape).background(TcPauseBlue)
                    .pressScaleClick(onClick = { controller.toggle() }),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (controller.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (controller.isPlaying) "Pause" else "Play",
                    tint = Color.White, modifier = Modifier.size(32.dp)
                )
            }
            IconButton(onClick = { controller.seekBy(10_000) }) {
                Icon(Icons.Default.Forward10, "Forward 10 seconds", tint = Color.White, modifier = Modifier.size(30.dp))
            }
            IconButton(onClick = { controller.next() }) {
                Icon(Icons.Default.SkipNext, "Next", tint = Color.White, modifier = Modifier.size(34.dp))
            }
            IconButton(onClick = { controller.repeat = !controller.repeat }) {
                Icon(Icons.Default.Repeat, "Repeat", tint = if (controller.repeat) TcBlue else Color.White)
            }
        }
        Spacer(Modifier.weight(1f))
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = { showSpeed = true }) {
                Text("${controller.speed}×", color = Color.White, fontWeight = FontWeight.Bold)
            }
            IconButton(onClick = { showEqualizer = true }) {
                Icon(Icons.Default.GraphicEq, "Equalizer", tint = Color.White)
            }
            IconButton(onClick = { showSleep = true }) {
                Icon(
                    Icons.Default.Bedtime, "Sleep timer",
                    tint = if (controller.sleepMinutes > 0) TcBlue else Color.White
                )
            }
            IconButton(onClick = { showQueue = true }) {
                Icon(Icons.Default.QueueMusic, "Queue", tint = Color.White)
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Default.MoreVert, "More", tint = Color.White)
                }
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
            shape = RoundedCornerShape(28.dp), containerColor = TcCard,
            onDismissRequest = { showQueue = false },
            title = { Text("Queue (${controller.queue.size})") },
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
                                Text(queued.artist, color = TcMuted, fontSize = 12.sp, maxLines = 1)
                            }
                            Text(formatDuration(queued.durationMs), color = TcMuted, fontSize = 12.sp)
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
            darkTheme = true
        )
    }
    if (showSleep) {
        SleepTimerSheet(
            state = playerSettings,
            onStateChange = { applyPlayerSettings(it) },
            onDismiss = { showSleep = false },
            isVideo = false,
            darkTheme = true
        )
    }
    if (showEqualizer) {
        EqualizerSheet(
            state = equalizerState,
            onStateChange = { equalizerState = it },
            onDismiss = { showEqualizer = false },
            audioSessionId = controller.audioSessionId(),
            effectController = equalizerController,
            darkTheme = true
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
            darkTheme = true
        )
    }
    if (showAddPlaylist && song != null) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCard,
            onDismissRequest = { showAddPlaylist = false },
            title = { Text("Add to playlist") },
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
