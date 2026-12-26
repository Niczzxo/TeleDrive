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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.platform.LocalDensity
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

/**
 * Hoisted player state: survives tab switches inside the activity.
 * Also the [PlaybackClient] for background playback: while a song is
 * loaded it registers with [PlaybackHub], so the media notification,
 * lock screen and headset controls work and playback continues when
 * the app is in the background.
 */
class MusicController(private val appContext: Context) : PlaybackClient {
    private var player: MediaPlayer? = null
    var queue by mutableStateOf<List<Song>>(emptyList())
    var index by mutableIntStateOf(-1)
    var isPlaying by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var shuffle by mutableStateOf(false)
    /** Repeat cycle from the UI file: 0 off, 1 repeat queue, 2 repeat song. */
    var repeatMode by mutableIntStateOf(0)
    val repeat: Boolean get() = repeatMode != 0
    var speed by mutableFloatStateOf(1f)
    var sleepMinutes by mutableIntStateOf(0)
    var sleepAtEndOfSong by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var autoPlayNext by mutableStateOf(true)
    var abPointAMs: Long? = null
    var abPointBMs: Long? = null
    private var muted = false
    private var ducked = false
    private val handler = Handler(Looper.getMainLooper())
    private var sleepRunnable: Runnable? = null
    private val positionTicker = object : Runnable {
        override fun run() {
            refreshPosition()
            PlaybackHub.refresh()
            if (isPlaying) handler.postDelayed(this, 1000L)
        }
    }

    private fun startTicker() {
        handler.removeCallbacks(positionTicker)
        handler.postDelayed(positionTicker, 1000L)
    }

    private fun applyVolume() {
        val volume = when {
            muted -> 0f
            ducked -> 0.2f
            else -> 1f
        }
        runCatching { player?.setVolume(volume, volume) }
    }

    fun setMuted(value: Boolean) {
        muted = value
        applyVolume()
    }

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
                    applyVolume()
                    it.start(); this@MusicController.isPlaying = true
                    startTicker()
                    PlaybackHub.refresh()
                }
                setOnCompletionListener {
                    when {
                        sleepAtEndOfSong -> {
                            sleepAtEndOfSong = false
                            this@MusicController.isPlaying = false
                            Toast.makeText(
                                appContext, "Sleep timer: playback stopped",
                                Toast.LENGTH_SHORT
                            ).show()
                            PlaybackHub.refresh()
                        }
                        repeatMode == 2 -> { it.seekTo(0); it.start() }
                        autoPlayNext || repeatMode == 1 -> next()
                        else -> {
                            this@MusicController.isPlaying = false
                            PlaybackHub.refresh()
                        }
                    }
                }
                setOnErrorListener { _, _, _ ->
                    error = "Could not play this track."; this@MusicController.isPlaying = false
                    PlaybackHub.refresh(); true
                }
                prepareAsync()
            }
            positionMs = 0L
            durationMs = song.durationMs
            PlaybackHub.register(appContext, this)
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
        val p = player
        if (p == null) {
            // Player was released by the notification stop button; reload
            // the current song so play in the app still works.
            if (index in queue.indices) playAt(index)
            return
        }
        try {
            if (p.isPlaying) {
                p.pause(); isPlaying = false
                handler.removeCallbacks(positionTicker)
            } else {
                PlaybackHub.register(appContext, this)
                p.start(); isPlaying = true
                startTicker()
            }
        } catch (_: Exception) { }
        PlaybackHub.refresh()
    }

    fun play() {
        if (!isPlaying) toggle()
    }

    fun pause() {
        if (isPlaying) toggle()
    }

    /** Pause and drop the background notification, keeping the queue. */
    fun stopPlayback() {
        handler.removeCallbacks(positionTicker)
        runCatching { if (player?.isPlaying == true) player?.pause() }
        isPlaying = false
        PlaybackHub.unregister(appContext, this)
    }

    fun next() {
        if (queue.isEmpty()) return
        val n = if (shuffle && queue.size > 1) {
            var r = Random.nextInt(queue.size); if (r == index) r = (r + 1) % queue.size; r
        } else index + 1
        if (n > queue.lastIndex) {
            if (repeatMode == 1) {
                playAt(0)
            } else {
                isPlaying = false; player?.pause()
                handler.removeCallbacks(positionTicker)
                PlaybackHub.refresh()
            }
        } else playAt(n)
    }

    fun previous() {
        if (positionMs > 3000 || index <= 0) seekTo(0) else playAt(index - 1)
    }

    fun seekTo(ms: Long) {
        val target = ms.coerceIn(0L, durationMs.coerceAtLeast(0L))
        runCatching { player?.seekTo(target.toInt()) }
        positionMs = target
        PlaybackHub.refresh()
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
                handler.removeCallbacks(positionTicker)
                PlaybackHub.refresh()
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
        val a = abPointAMs
        val b = abPointBMs
        if (a != null && b != null && positionMs >= b) seekTo(a)
    }

    fun release() {
        sleepRunnable?.let { handler.removeCallbacks(it) }
        handler.removeCallbacks(positionTicker)
        PlaybackHub.unregister(appContext, this)
        player?.release(); player = null; isPlaying = false
    }

    // ---- PlaybackClient: notification, lock screen, headset controls ----

    override val playbackTitle: String get() = current?.title ?: "TeleCloud"
    override val playbackSubtitle: String get() = current?.artist ?: ""
    override val playbackIsPlaying: Boolean get() = isPlaying
    override val playbackPositionMs: Long get() = positionMs
    override val playbackDurationMs: Long get() = durationMs
    override val playbackHasNext: Boolean get() = queue.size > 1
    override val playbackHasPrevious: Boolean get() = queue.size > 1
    override fun playbackPlay() = play()
    override fun playbackPause() = pause()
    override fun playbackNext() = next()
    override fun playbackPrevious() = previous()
    override fun playbackSeekTo(positionMs: Long) = seekTo(positionMs)
    override fun playbackStop() = stopPlayback()
    override fun playbackSetDucked(ducked: Boolean) {
        this.ducked = ducked
        applyVolume()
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
            val folder = rawPath.trim('/').ifBlank { "Music" }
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

// UI file mini-in / screen-in curve cubic-bezier(.32,.72,.24,1)
// (HTML:350); --ease itself is TcEase in UiTheme.kt.
private val TcMiniEase = CubicBezierEasing(0.32f, 0.72f, 0.24f, 1f)

/** UI file .panelview.show fadeup .3s both (HTML:348,70):
 *  opacity 0 + translateY(14px) -> none, var(--ease) via the
 *  fadeup keyframes' later .rise timing family. */
@Composable
private fun Modifier.musicPanelFadeUp(): Modifier {
    val enabled = LocalTcAnimationsEnabled.current
    val progress = remember { Animatable(if (enabled) 0f else 1f) }
    LaunchedEffect(enabled) {
        if (enabled) progress.animateTo(1f, tween(300, easing = TcEase))
        else progress.snapTo(1f)
    }
    return this.graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 14.dp.toPx()
    }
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
        if (bmp != null) 1f else 0f, tween(250, easing = TcEase), label = "artFade"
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

private fun formatSpeed(speed: Float): String =
    if (speed == speed.toInt().toFloat()) speed.toInt().toString()
    else speed.toString().trimEnd('0').trimEnd('.')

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

/** Music tabs from the UI file chips override: natural-width pills,
 *  padding 8x16, font 14.5, selected ink on white text, rest light glass. */
@Composable
private fun MusicChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(
        if (selected) TcSelectedNow else Color.White.copy(alpha = 0.72f), tween(200, easing = TcEase), label = "musicChipBg"
    )
    val fg by animateColorAsState(
        if (selected) TcSelectedFgNow else TcInkNow, tween(200, easing = TcEase), label = "musicChipFg"
    )
    Box(
        Modifier.clip(CircleShape).background(bg)
            .border(
                1.dp,
                if (selected) Color.Transparent else Color.White.copy(alpha = 0.85f),
                CircleShape
            )
            .pressScaleClick(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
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
        // .eq i eq-bars .9s ease-in-out infinite, delays
        // 0/.25/.5s, scaleY .34->1 (HTML:345-346,1895). StartOffset
        // so the delay is not re-applied on every repeat.
        listOf(0, 250, 500).forEach { delayMs ->
            val fraction by transition.animateFloat(
                initialValue = 0.34f, targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    tween(450, easing = EaseInOut),
                    RepeatMode.Reverse,
                    initialStartOffset = StartOffset(if (animationsEnabled) delayMs else 0)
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
    TcOverlayBack(enabled = groupKey != null) { groupKey = null }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var sortBy by remember { mutableStateOf("Title") }
    // Scroll memory per panel (HTML restores screen scroll on return).
    val songsListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val groupsListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val playlistsListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val albumsGridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }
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
        "Duration" -> all.sortedBy { it.durationMs }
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

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = if (controller.current != null) 204.dp else 116.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("Music", size = 27)
                Text("${all.size} songs", color = TcMutedNow, fontSize = 13.5.sp)
            }
            BlackCircleButton(Icons.Default.Search, "Search songs", { searching = !searching })
            Spacer(Modifier.width(10.dp))
            var sortMenu by remember { mutableStateOf(false) }
            Box {
                BlackCircleButton(Icons.Default.Sort, "Sort songs", { sortMenu = true })
            }
            if (sortMenu) {
                TcGenericSheet(onDismiss = { sortMenu = false }) {
                    Text(
                        "Sort songs", fontSize = 20.sp, color = TcInkNow,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    listOf(
                        "Title" to "Title A-Z",
                        "Artist" to "Artist",
                        "Duration" to "Duration (short first)"
                    ).forEach { (option, label) ->
                        TcSheetRow(label, selected = sortBy == option) {
                            sortBy = option; sortMenu = false
                            Toast.makeText(
                                context, "Songs sorted", Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        }
        val musicFadeUpPx = with(LocalDensity.current) { 14.dp.roundToPx() }
        AnimatedVisibility(
            visible = searching,
            // .foldersearch.show fadeup .3s var(--ease) (HTML:1070)
            enter = fadeIn(tween(300, easing = TcEase)) +
                slideInVertically(tween(300, easing = TcEase)) { musicFadeUpPx },
            exit = fadeOut(tween(0))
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
                if (chip == "Songs") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
                Spacer(Modifier.height(18.dp))
                }
                if (groupKey != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { groupKey = null }) {
                            Icon(Icons.Default.ArrowBack, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp)); Text("All $chip")
                        }
                        Text(groupKey!!.substringAfterLast('/'), fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
                when {
                    chip == "Playlists" && groupKey == null -> {
                        Column(Modifier.musicPanelFadeUp()) {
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
                                LazyColumn(state = playlistsListState, verticalArrangement = Arrangement.spacedBy(9.dp)) {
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
                                state = albumsGridState,
                                columns = GridCells.Fixed(2),
                                modifier = Modifier.musicPanelFadeUp(),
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
                            LazyColumn(
                                state = groupsListState,
                                verticalArrangement = Arrangement.spacedBy(9.dp),
                                modifier = Modifier.musicPanelFadeUp()
                            ) {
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
                                            Text(
                                                if (chip == "Folders") {
                                                    name.substringAfterLast('/')
                                                } else name,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 16.5.sp, color = TcInkNow, maxLines = 1
                                            )
                                            Text(
                                                if (chip == "Folders") {
                                                    "${groupSongs.size} songs · " +
                                                        "Internal Storage/$name"
                                                } else "${groupSongs.size} songs",
                                                color = TcMutedNow, fontSize = 13.5.sp, maxLines = 1
                                            )
                                        }
                                        Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                                    }
                                }
                            }
                        }
                    }
                    visibleSongs.isEmpty() -> EmptyState(
                        Icons.Default.Search, "No songs found",
                        "Try another title or artist."
                    )
                    else -> {
                        LazyColumn(
                            state = songsListState,
                            verticalArrangement = Arrangement.spacedBy(9.dp),
                            modifier = Modifier.musicPanelFadeUp()
                        ) {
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
                                        if (menu) {
                                            TcGenericSheet(onDismiss = { menu = false }) {
                                                Text(
                                                    song.title, fontSize = 20.sp,
                                                    color = TcInkNow, maxLines = 1,
                                                    modifier = Modifier.padding(bottom = 2.dp)
                                                )
                                                Text(
                                                    "${song.artist} \u00b7 ${formatDuration(song.durationMs)}",
                                                    color = TcMutedNow, fontSize = 15.5.sp,
                                                    modifier = Modifier.padding(bottom = 14.dp)
                                                )
                                                TcSheetRow("Play now") {
                                                    menu = false; controller.playQueue(visibleSongs, i)
                                                }
                                                TcSheetRow("Play next", "After the current song") {
                                                    menu = false; controller.playNext(song)
                                                    Toast.makeText(context, "Playing next", Toast.LENGTH_SHORT).show()
                                                }
                                                TcSheetRow("Add to queue") {
                                                    menu = false; controller.addToQueue(song)
                                                    Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
                                                }
                                                TcSheetRow(
                                                    if (song.id in favourites) "Remove favourite" else "Favourite"
                                                ) {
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
                                                TcSheetRow("Add to playlist") {
                                                    menu = false; playlistTarget = song
                                                }
                                                TcSheetRow("Share song", "Create a share link") {
                                                    menu = false
                                                    try {
                                                        val send = android.content.Intent(
                                                            android.content.Intent.ACTION_SEND
                                                        ).apply {
                                                            type = "audio/*"
                                                            putExtra(
                                                                android.content.Intent.EXTRA_STREAM,
                                                                song.uri
                                                            )
                                                            addFlags(
                                                                android.content.Intent
                                                                    .FLAG_GRANT_READ_URI_PERMISSION
                                                            )
                                                        }
                                                        context.startActivity(
                                                            android.content.Intent.createChooser(
                                                                send, "Share song"
                                                            )
                                                        )
                                                    } catch (_: Exception) { }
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
        controller.error?.let {
            Text(it, color = Color(0xFFB3261E), fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        }
    }

    playlistTarget?.let { song ->
        var newName by remember { mutableStateOf("") }
        TcAlertDialog(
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
                        placeholder = { Text("e.g. Evening drive") }, singleLine = true,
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
        TcAlertDialog(
            onDismissRequest = { creatingPlaylist = false },
            title = { TcWindowBackdropBlur(); Text("New playlist", fontWeight = FontWeight.Bold, color = TcInkNow) },
            text = {
                Column {
                    Text("Name your playlist.", color = TcMutedNow, fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = newName, onValueChange = { newName = it.take(60) },
                        placeholder = { Text("e.g. Evening drive") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)
                    )
                }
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

/**
 * Whether the mini player is currently composed above the bottom
 * nav. MainActivity owns the controller, so screens that only need
 * bottom clearance read this instead of taking a new parameter:
 * with no mini player the HTML screen bottom padding is 116
 * (HTML:2004), with one the last content must also clear the mini
 * player floating above the nav, which is the existing 184.
 */
object TcMiniPlayerPresence {
    var visible by mutableStateOf(false)
        internal set
}

/** HTML screen bottom padding (116, HTML:2004), raised to the
 *  existing 184 clearance while the mini player is showing. */
@Composable
fun tcScreenBottomPadding(): androidx.compose.ui.unit.Dp =
    if (TcMiniPlayerPresence.visible) 184.dp else 116.dp

@Composable
fun MiniPlayer(controller: MusicController, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val song = controller.current ?: return
    DisposableEffect(Unit) {
        TcMiniPlayerPresence.visible = true
        onDispose { TcMiniPlayerPresence.visible = false }
    }
    LaunchedEffect(controller.isPlaying, controller.index) {
        while (true) { controller.refreshPosition(); delay(500) }
    }
    // Slide-up entry like the UI file mini-in animation
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val animationsEnabled = LocalTcAnimationsEnabled.current
    // mini-in .4s cubic-bezier(.32,.72,.24,1), translateY(26px)
    // + fade (HTML:350-351). 26 CSS px = 26dp, not 26 raw px.
    val miniSlidePx = with(LocalDensity.current) { 26.dp.toPx() }
    val entryOffset by animateFloatAsState(
        if (entered || !animationsEnabled) 0f else miniSlidePx,
        tween(if (animationsEnabled) 400 else 0, easing = TcMiniEase), label = "miniIn"
    )
    val entryAlpha by animateFloatAsState(
        if (entered || !animationsEnabled) 1f else 0f,
        tween(if (animationsEnabled) 400 else 0, easing = TcMiniEase), label = "miniFade"
    )
    val progress = if (controller.durationMs > 0) {
        (controller.positionMs.toFloat() / controller.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    Box(
        modifier.fillMaxWidth()
            .graphicsLayer { translationY = entryOffset; alpha = entryAlpha }
            .shadow(18.dp, RoundedCornerShape(22.dp), clip = false)
            .clip(RoundedCornerShape(22.dp))
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(22.dp))
            .pressScaleClick(onClick = onOpen)
    ) {
        // True backdrop blur of the screen scrolling underneath,
        // background layer only (HTML:2580-2591 floating layers
        // blur 14 saturate 1.5); the fill over it is the HTML
        // --dark-glass gradient (HTML:622,692). Below API 31 or
        // with no backdrop source wired, the near-opaque low-end
        // fill rgba(24,31,41,.97) (HTML:2598) keeps it readable.
        // Cover, text and buttons are later siblings, never blurred.
        TcBackdropBlurLayer(
            shape = RoundedCornerShape(22.dp),
            fillColors = listOf(
                Color(0xFF303D4E).copy(alpha = 0.80f),
                Color(0xFF111720).copy(alpha = 0.86f)
            ),
            fallbackFillColors = listOf(
                Color(0xFF181F29).copy(alpha = 0.97f),
                Color(0xFF181F29).copy(alpha = 0.97f)
            ),
            modifier = Modifier.matchParentSize(),
            blurRadius = 14.dp,
            saturation = 1.5f,
            dark = true
        )
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Cover is part of the tap target that opens Now Playing
            AlbumArt(song.albumId, 43, corner = 13)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    song.title, color = Color.White, fontWeight = FontWeight.Normal,
                    fontSize = 16.sp, maxLines = 1
                )
                Text(song.artist, color = Color(0xFF93A5BC), fontSize = 14.5.sp, maxLines = 1)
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
    var showSleep by remember { mutableStateOf(false) }
    var showAddPlaylist by remember { mutableStateOf(false) }
    var showEqualizer by remember { mutableStateOf(false) }
    var showAudioMore by remember { mutableStateOf(false) }
    var playerSettings by remember { mutableStateOf(PlayerSettingsState()) }
    // One equalizer state shared with the video player (SharedEqualizer).
    val equalizerController = remember { EqualizerController() }
    fun applyPlayerSettings(next: PlayerSettingsState) {
        playerSettings = next
        controller.applySpeed(next.speed)
        controller.setSleepTimer(sleepTimerMinutes(next.sleepTimerLabel))
        controller.sleepAtEndOfSong = next.sleepTimerLabel == "End of current song"
        controller.autoPlayNext = next.autoPlayNext
        controller.abPointAMs = next.abPointAMs
        controller.abPointBMs = next.abPointBMs
        controller.setMuted(next.audioTrack == "Off")
    }
    val song = controller.current
    LaunchedEffect(controller.index, controller.isPlaying) {
        val session = controller.audioSessionId()
        if (session != 0) equalizerController.bind(session, SharedEqualizer.state)
    }

    LaunchedEffect(controller.isPlaying, controller.index) {
        while (true) { controller.refreshPosition(); delay(400) }
    }

    // Now Playing follows the theme in the UI file: pale surface with
    // glass buttons in light mode, navy in dark mode. Its sheets use
    // the same light or dark player sheet as the video player.
    val darkTheme = LocalTcDarkTheme.current
    val npInk = if (darkTheme) Color.White else Color(0xFF12171B)
    val npMuted = if (darkTheme) Color(0xFFB7C6DA) else Color(0xFF4E5A68)
    val npGlass = if (darkTheme) Color.Transparent else Color.White.copy(alpha = 0.65f)
    val npGlassBorder = if (darkTheme) {
        Color.Transparent
    } else {
        Color(0xFF12171B).copy(alpha = 0.12f)
    }
    val npHeartTint = if (darkTheme) Color(0xFFDBE4F0) else Color(0xFF333E4B)
    val npControlTint = if (darkTheme) Color(0xFFE6EDF7) else Color(0xFF12171B)
    val npBottomTint = if (darkTheme) Color(0xFFA9BCD4) else Color(0xFF333E4B)
    val npBackground = Brush.verticalGradient(
        if (darkTheme) {
            listOf(Color(0xFF0E1A33), Color(0xFF081020))
        } else {
            listOf(Color(0xFFEEF1F4), Color(0xFFD7DEE5))
        }
    )
    Column(
        Modifier.fillMaxSize().background(npBackground)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(top = 18.dp, bottom = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose, modifier = Modifier.size(44.dp)) {
                Icon(
                    Icons.Default.KeyboardArrowDown, "Collapse player",
                    tint = npInk, modifier = Modifier.size(24.dp)
                )
            }
            Spacer(Modifier.width(14.dp))
            Text("Now playing", color = npInk, fontSize = 18.sp)
        }
        if (song == null) {
            Spacer(Modifier.height(80.dp))
            Text("Nothing is playing yet.", color = npMuted)
            return@Column
        }
        Spacer(Modifier.height(34.dp))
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
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(30.dp), verticalAlignment = Alignment.CenterVertically) {
            NpGlassButton(
                icon = if (song.id in favourites) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                description = "Favourite",
                tint = if (song.id in favourites) Color(0xFFEC5F9E) else npHeartTint,
                glass = npGlass, border = npGlassBorder
            ) {
                favourites = if (song.id in favourites) favourites - song.id else favourites + song.id
                prefs.saveFavourites(favourites)
            }
            NpGlassButton(
                icon = Icons.Default.PlaylistAdd, description = "Add to playlist",
                tint = npHeartTint, glass = npGlass, border = npGlassBorder
            ) { showAddPlaylist = true }
        }
        if (controller.queue.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                "${controller.index + 1} of ${controller.queue.size}",
                color = if (darkTheme) Color(0xFF71839C) else Color(0xFF5B6672),
                fontSize = 14.5.sp
            )
        }
        if (controller.sleepAtEndOfSong || controller.sleepMinutes > 0) {
            Spacer(Modifier.height(6.dp))
            Text(
                if (controller.sleepAtEndOfSong) {
                    "Sleep timer: end of this song"
                } else {
                    "Sleep timer: stops in ${controller.sleepMinutes} min"
                },
                color = npMuted, fontSize = 14.5.sp
            )
        }
        Spacer(Modifier.height(20.dp))
        var scrubbing by remember { mutableStateOf<Float?>(null) }
        val fraction = scrubbing ?: if (controller.durationMs > 0)
            (controller.positionMs.toFloat() / controller.durationMs.toFloat()).coerceIn(0f, 1f) else 0f
        // .seek margin20x2, track h5 margin0 7, knob15; dark fill
        // gradient #cfd9e4 to white, light fill blue knob ink
        // (HTML:371-375,587-588,3142-3145,3183)
        TcHtmlSlider(
            value = fraction,
            onValueChange = { scrubbing = it },
            onValueChangeFinished = {
                scrubbing?.let { controller.seekTo((it * controller.durationMs).toLong()) }
                scrubbing = null
            },
            modifier = Modifier.padding(horizontal = 2.dp),
            height = 15.dp,
            trackHeight = 5.dp,
            trackInset = 7.dp,
            activeColor = TcBlue,
            activeBrush = if (darkTheme) {
                Brush.horizontalGradient(listOf(Color(0xFFCFD9E4), Color.White))
            } else null,
            inactiveColor = if (darkTheme) {
                Color.White.copy(alpha = 0.20f)
            } else {
                Color(0xFF12171B).copy(alpha = 0.18f)
            },
            thumbWidth = 15.dp,
            thumbHeight = 15.dp,
            thumbColor = if (darkTheme) Color.White else Color(0xFF12171B),
            thumbShadow = true,
            sliderDescription = "Seek"
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp).padding(top = 9.dp)) {
            Text(formatDuration(controller.positionMs), color = npMuted, fontSize = 14.sp)
            Spacer(Modifier.weight(1f))
            Text(formatDuration(controller.durationMs), color = npMuted, fontSize = 14.sp)
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            NpGlassButton(
                Icons.Default.Shuffle, "Shuffle",
                tint = if (controller.shuffle) TcBlue else npControlTint,
                glass = npGlass, border = npGlassBorder
            ) {
                controller.shuffle = !controller.shuffle
                Toast.makeText(
                    context,
                    if (controller.shuffle) "Shuffle on" else "Shuffle off",
                    Toast.LENGTH_SHORT
                ).show()
            }
            NpGlassButton(
                Icons.Default.SkipPrevious, "Previous", tint = npControlTint,
                glass = npGlass, border = npGlassBorder, iconSize = 29
            ) { controller.previous() }
            NpGlassButton(
                Icons.Default.Replay10, "Back 10 seconds", tint = npControlTint,
                glass = npGlass, border = npGlassBorder, iconSize = 28
            ) { controller.seekBy(-10_000) }
            Box(
                Modifier.size(76.dp)
                    .shadow(16.dp, CircleShape, clip = false)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF7AA7FF), Color(0xFF5A8DFF))
                        )
                    )
                    .pressScaleClick(pressedScale = 0.88f, onClick = { controller.toggle() }),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (controller.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (controller.isPlaying) "Pause" else "Play",
                    tint = Color.White, modifier = Modifier.size(34.dp)
                )
            }
            NpGlassButton(
                Icons.Default.Forward10, "Forward 10 seconds", tint = npControlTint,
                glass = npGlass, border = npGlassBorder, iconSize = 28
            ) { controller.seekBy(10_000) }
            NpGlassButton(
                Icons.Default.SkipNext, "Next", tint = npControlTint,
                glass = npGlass, border = npGlassBorder, iconSize = 29
            ) { controller.next() }
            NpGlassButton(
                if (controller.repeatMode == 2) Icons.Default.RepeatOne
                else Icons.Default.Repeat,
                "Repeat",
                tint = if (controller.repeat) TcBlue else npControlTint,
                glass = npGlass, border = npGlassBorder
            ) {
                controller.repeatMode = (controller.repeatMode + 1) % 3
                Toast.makeText(
                    context,
                    when (controller.repeatMode) {
                        1 -> "Repeat queue"
                        2 -> "Repeat this song"
                        else -> "Repeat off"
                    },
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        Spacer(Modifier.height(24.dp))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                Modifier.size(46.dp).clip(CircleShape)
                    .background(if (darkTheme) Color.White.copy(alpha = 0.12f) else Color(0xFF12171B).copy(alpha = 0.08f))
                    .pressScaleClick(onClick = {
                        // UI file: tap cycles 0.75 / 1 / 1.25 / 1.5 / 2.
                        // The full speed sheet stays in More.
                        val speeds = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
                        val next = speeds[(speeds.indexOf(controller.speed) + 1) % speeds.size]
                        controller.applySpeed(next)
                        playerSettings = playerSettings.copy(speed = next)
                        Toast.makeText(
                            context, "Playback speed ${formatSpeed(next)}×",
                            Toast.LENGTH_SHORT
                        ).show()
                    }),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "${formatSpeed(controller.speed)}×", color = npInk,
                    fontWeight = FontWeight.Bold, fontSize = 14.sp
                )
            }
            NpGlassButton(
                Icons.Default.GraphicEq, "Equalizer", tint = npBottomTint,
                glass = npGlass, border = npGlassBorder
            ) { showEqualizer = true }
            NpGlassButton(
                Icons.Default.Bedtime, "Sleep timer",
                tint = if (controller.sleepMinutes > 0 || controller.sleepAtEndOfSong) TcBlue else npBottomTint,
                glass = npGlass, border = npGlassBorder
            ) { showSleep = true }
            NpGlassButton(
                Icons.Default.QueueMusic, "Queue", tint = npBottomTint,
                glass = npGlass, border = npGlassBorder
            ) { showQueue = true }
            NpGlassButton(
                Icons.Default.MoreVert, "More", tint = npBottomTint,
                glass = npGlass, border = npGlassBorder
            ) { showAudioMore = true }
        }
    }

    if (showQueue) {
        TcAlertDialog(
            onDismissRequest = { showQueue = false },
            title = { TcWindowBackdropBlur(); Text("Queue") },
            text = {
                Column {
                Text(
                    "${controller.queue.size} songs" +
                        if (controller.shuffle) " · shuffle on" else "",
                    color = TcMutedNow, fontSize = 14.sp
                )
                Spacer(Modifier.height(8.dp))
                val queueListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
                LazyColumn(state = queueListState, modifier = Modifier.heightIn(max = 420.dp)) {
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
                }
            },
            confirmButton = { TextButton(onClick = { showQueue = false }) { Text("Close") } }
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
            state = SharedEqualizer.state,
            onStateChange = { SharedEqualizer.state = it },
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
            equalizerState = SharedEqualizer.state,
            onEqualizerStateChange = { SharedEqualizer.state = it },
            audioSessionId = controller.audioSessionId(),
            equalizerController = equalizerController,
            trackOptions = PlayerTrackOptions(
                audioTrackOptions = listOf("Off", "Auto"),
                audioTrackNote = "This song has one audio track, so there is " +
                    "no other track to switch to. Off mutes the song."
            ),
            darkTheme = darkTheme
        )
    }
    if (showAddPlaylist && song != null) {
        var newName by remember { mutableStateOf("") }
        TcAlertDialog(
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
                        placeholder = { Text("e.g. Evening drive") }, singleLine = true,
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
            // .np-controls button:active scale(.88), .16s var(--ease)
            // via pressScaleClick (HTML:585-586)
            .pressScaleClick(pressedScale = 0.88f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, description, tint = tint, modifier = Modifier.size(iconSize.dp)) }
}
