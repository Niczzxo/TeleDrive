package app.telecloud.cloud

import android.content.Context
import android.graphics.BitmapFactory
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Calendar
import java.util.UUID

/**
 * TeleCloud Home dashboard + cloud-folder organisation layer.
 * Folders, colours, subfolders and stars are stored on this device;
 * files themselves live in the user's Telegram account.
 */
data class TeleCloudFolder(
    val id: String,
    val name: String,
    val colorArgb: Long,
    val parentId: String? = null,
    val starred: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val lastOpenedAt: Long = 0L,
    val telegramChatId: Long? = null,
    // Category picked in the New Folder dialog ("photos", "videos",
    // "audio", "documents" or "others"), pre-selected from the screen
    // the folder was created on. It decides which category group the
    // folder topic is created in. Subfolders inherit the parent value.
    // "mixed" only remains on folders made before the picker returned:
    // their group is decided by the first upload, then fixed.
    val category: String = "mixed"
)

/** The one folder colour palette, shared by create, edit, the
 * long-press colour picker and every screen that shows a folder. */
internal val TeleCloudFolderPalette = listOf(
    0xFF12171BL, 0xFF5A8DFFL, 0xFF34A853L, 0xFFF3B539L,
    0xFFEA4335L, 0xFF9C27B0L, 0xFF00ACC1L, 0xFFFF7043L
)

private val FolderPalette: List<Long> get() = TeleCloudFolderPalette

class CloudFolderStore(context: Context) {
    private val prefs = context.getSharedPreferences("telecloud_cloud_folders", Context.MODE_PRIVATE)

    fun load(): List<TeleCloudFolder> {
        val raw = prefs.getString("folders", "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id", "")
                val name = item.optString("name", "").trim()
                if (id.isBlank() || name.isBlank()) null else TeleCloudFolder(
                    id = id,
                    name = name,
                    colorArgb = item.optLong("color", FolderPalette[0]),
                    parentId = item.optString("parentId", "").ifBlank { null },
                    starred = item.optBoolean("starred", false),
                    createdAt = item.optLong("createdAt", 0L),
                    lastOpenedAt = item.optLong("lastOpenedAt", 0L),
                    telegramChatId = item.optLong("telegramChatId", 0L).takeIf { it != 0L },
                    category = item.optString("category", "mixed")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(folders: List<TeleCloudFolder>) {
        val array = JSONArray()
        folders.forEach { folder ->
            array.put(
                JSONObject()
                    .put("id", folder.id)
                    .put("name", folder.name)
                    .put("color", folder.colorArgb)
                    .put("parentId", folder.parentId ?: "")
                    .put("starred", folder.starred)
                    .put("createdAt", folder.createdAt)
                    .put("lastOpenedAt", folder.lastOpenedAt)
                    .put("telegramChatId", folder.telegramChatId ?: 0L)
                    .put("category", folder.category)
            )
        }
        prefs.edit().putString("folders", array.toString()).apply()
    }
}

@Composable
fun CloudFoldersScreen(
    telegramConnected: Boolean,
    accountName: String,
    cloudFileCount: Int,
    rootUri: Uri?,
    onConnectTelegram: () -> Unit,
    onChooseLocalFolder: () -> Unit,
    onOpenLibrary: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onSearch: () -> Unit,
    onUpload: (TeleCloudFolder?) -> Unit,
    onOpenOverview: () -> Unit,
    onRefresh: () -> Unit = {},
    vaultOpenSignal: Int = 0,
    onVaultClosed: () -> Unit = {},
    // Screen the folder creation was started from, when known (for
    // example "Gallery", "Videos", "Music", "Documents"). It only
    // pre-selects the category in the New Folder dialog; the user can
    // change it before creating. Null pre-selects Photos.
    creationContext: String? = null,
    // Opens a file from inside a cloud folder (viewer/download in
    // MainActivity). Optional so existing callers keep compiling.
    onOpenCloudFile: (TelegramCloudFile) -> Unit = {},
    // Vault settings destination for the sliders button. Null keeps
    // the lock button there instead of a dead sliders button.
    onOpenVaultSettings: (() -> Unit)? = null,
    // True when cloudFileCount is only the loaded page, so the dark
    // card labels it loaded instead of claiming a total.
    cloudFileCountIsLoadedOnly: Boolean = false
) {
    val context = LocalContext.current
    val store = remember { CloudFolderStore(context) }
    var folders by remember { mutableStateOf(store.load()) }
    var currentParentId by remember { mutableStateOf<String?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<TeleCloudFolder?>(null) }
    var deleting by remember { mutableStateOf<TeleCloudFolder?>(null) }
    var moving by remember { mutableStateOf<TeleCloudFolder?>(null) }
    var colourEditing by remember { mutableStateOf<TeleCloudFolder?>(null) }
    // 0 closed, 1 first-opening intro, 2 PIN pad, 3 open. One stage at a
    // time, so repeat taps cannot double-open or flicker the vault.
    var vaultStage by remember { mutableIntStateOf(0) }
    // Unwrapped vault key, held in memory only while the vault is open.
    var vaultKey by remember { mutableStateOf<ByteArray?>(null) }
    val vaultScope = rememberCoroutineScope()
    val animationsEnabled = LocalTcAnimationsEnabled.current
    fun closeVault() {
        // Lock: wipe the key and any decrypted cache, then return to
        // wherever the vault was opened from (Home or Settings).
        vaultKey?.let { VaultCrypto.wipe(it) }
        vaultKey = null
        val appContext = context.applicationContext
        vaultScope.launch(Dispatchers.IO) { wipeVaultOpenCache(appContext) }
        val wasOpen = vaultStage == 3
        vaultStage = 0
        if (wasOpen) {
            Toast.makeText(context, "Vault locked", Toast.LENGTH_SHORT).show()
        }
        onVaultClosed()
    }
    fun openVault() {
        if (vaultStage != 0) return
        val introSeen = context.getSharedPreferences("telecloud_vault", Context.MODE_PRIVATE)
            .getBoolean("intro_seen", false)
        vaultStage = if (!introSeen && animationsEnabled) 1 else 2
    }

    // Auto-lock from Vault settings: lock after the chosen minutes
    // with the vault open. 0 means never.
    LaunchedEffect(vaultStage) {
        if (vaultStage == 3) {
            val minutes = vaultPrefs(context).getInt("auto_lock_minutes", 1)
            if (minutes > 0) {
                delay(minutes * 60_000L)
                if (vaultStage == 3) closeVault()
            }
        }
    }

    TcOverlayBack(enabled = vaultStage != 0, hideNav = true) { closeVault() }
    TcOverlayBack(enabled = vaultStage == 0 && currentParentId != null) { currentParentId = folders.firstOrNull { it.id == currentParentId }?.parentId }

    LaunchedEffect(vaultOpenSignal) {
        if (vaultOpenSignal > 0) openVault()
    }

    fun update(next: List<TeleCloudFolder>) {
        folders = next
        store.save(next)
    }

    // One folder, one colour: stored on the folder, shown on its
    // card and icon everywhere, and synced to its Telegram topic
    // name. Telegram cannot recolour a topic icon after creation
    // (see TelegramStorage.updateFolderTopicAppearance), so that
    // limit is toasted honestly instead of faked.
    fun applyFolderColour(folder: TeleCloudFolder, color: Long) {
        update(folders.map {
            if (it.id == folder.id) it.copy(colorArgb = color) else it
        })
        if (telegramConnected) {
            TelegramStorage.get(context)
                .updateFolderTopicAppearance(folder.id, folder.name) { result ->
                    if (result is StorageResult.Failure) {
                        Toast.makeText(
                            context, result.message, Toast.LENGTH_LONG
                        ).show()
                    }
                }
        }
    }

    fun descendantsOf(id: String): Set<String> {
        val result = mutableSetOf<String>()
        var frontier = listOf(id)
        while (frontier.isNotEmpty()) {
            val children = folders.filter { val parent = it.parentId; parent != null && frontier.contains(parent) }.map { it.id }
            result.addAll(children)
            frontier = children
        }
        return result
    }

    // Cloud folder detail: files load from the folder topic in
    // Telegram, grid by default, name sort toggles A-Z / Z-A.
    var folderGridView by remember { mutableStateOf(true) }
    var filesSortAscending by remember { mutableStateOf(true) }
    var folderFiles by remember { mutableStateOf<List<TelegramCloudFile>>(emptyList()) }
    var folderFilesLoading by remember { mutableStateOf(false) }
    var folderFilesError by remember { mutableStateOf("") }
    var folderFilesNextFrom by remember { mutableLongStateOf(0L) }
    var folderFilesCanLoadMore by remember { mutableStateOf(false) }
    var folderMoreOpen by remember { mutableStateOf(false) }
    val starPrefs = remember {
        context.getSharedPreferences("telecloud_folder_file_stars", Context.MODE_PRIVATE)
    }
    var starredFileIds by remember {
        mutableStateOf(
            starPrefs.getStringSet("starred", emptySet())
                ?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()
        )
    }
    fun toggleFileStar(messageId: Long) {
        starredFileIds = if (messageId in starredFileIds) {
            starredFileIds - messageId
        } else starredFileIds + messageId
        starPrefs.edit()
            .putStringSet("starred", starredFileIds.map { it.toString() }.toSet())
            .apply()
    }
    var folderLoadGeneration by remember { mutableIntStateOf(0) }
    fun loadFolderFiles(folderId: String, fromMessageId: Long) {
        // A first-page load always runs, even if the previous folder
        // is still loading. A generation counter makes stale
        // callbacks (previous folder, or an older refresh of this
        // folder) unable to blank the files or clear the spinner.
        if (folderFilesLoading && fromMessageId != 0L) return
        val generation = ++folderLoadGeneration
        folderFilesLoading = true
        if (fromMessageId == 0L) folderFilesError = ""
        TelegramStorage.get(context).listFolderFiles(folderId, fromMessageId, 100) { result ->
            if (currentParentId != folderId ||
                generation != folderLoadGeneration
            ) return@listFolderFiles
            folderFilesLoading = false
            when (result) {
                is StorageResult.Success -> {
                    folderFiles = if (fromMessageId == 0L) {
                        result.value.files
                    } else {
                        val known = folderFiles.map { it.messageId }.toSet()
                        folderFiles + result.value.files.filter { it.messageId !in known }
                    }
                    folderFilesNextFrom = result.value.nextFromMessageId
                    folderFilesCanLoadMore = result.value.canLoadMore
                    folderFilesError = ""
                }
                is StorageResult.Failure -> {
                    if (fromMessageId == 0L) folderFiles = emptyList()
                    folderFilesError = result.message
                    folderFilesCanLoadMore = false
                }
            }
        }
    }
    LaunchedEffect(currentParentId, telegramConnected) {
        folderFiles = emptyList()
        folderFilesError = ""
        folderFilesCanLoadMore = false
        val folderId = currentParentId
        if (folderId != null && telegramConnected) loadFolderFiles(folderId, 0L)
    }

    val currentFolder = folders.firstOrNull { it.id == currentParentId }
    val visible = folders.filter { it.parentId == currentParentId }
        .sortedWith(compareByDescending<TeleCloudFolder> { it.starred }.thenBy { it.name.lowercase() })

    fun openFolder(folder: TeleCloudFolder) {
        update(folders.map {
            if (it.id == folder.id) it.copy(lastOpenedAt = System.currentTimeMillis()) else it
        })
        currentParentId = folder.id
    }

    if (vaultStage == 3 && vaultKey != null) {
        VaultScreen(
            vaultKey!!, onClose = { closeVault() },
            onOpenVaultSettings = onOpenVaultSettings
        )
        return
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(bottom = 184.dp)
    ) {
        if (currentFolder == null) {
            item {
                val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                val greeting = when {
                    hour < 12 -> "Good morning"
                    hour < 17 -> "Good afternoon"
                    else -> "Good evening"
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(greeting, color = TcMutedNow, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                        HandHeading(
                            if (telegramConnected && accountName.isNotBlank()) accountName else "TeleCloud",
                            size = 27
                        )
                    }
                    Box(contentAlignment = Alignment.BottomEnd) {
                        Box(
                            Modifier.size(44.dp).clip(CircleShape).background(TcSelectedNow)
                                .border(2.5.dp, Color.White.copy(alpha = 0.9f), CircleShape)
                                .pressScaleClick(onClick = onOpenSettings),
                            contentAlignment = Alignment.Center
                        ) {
                            val initial = accountName.trim().firstOrNull()?.uppercase()
                            Text(
                                if (telegramConnected && initial != null) initial else "T",
                                color = TcSelectedFgNow,
                                fontWeight = FontWeight.Bold, fontSize = 17.sp
                            )
                        }
                        if (telegramConnected) {
                            Box(
                                Modifier.size(12.dp).clip(CircleShape).background(TcGreen)
                                    .border(2.dp, Color.White, CircleShape)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth().height(52.dp).clip(CircleShape).background(TcCardNow)
                        .pressScaleClick(onClick = onSearch).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Search, null, tint = TcInkNow,
                        modifier = Modifier.size(21.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("Search files, photos, people", color = TcMutedNow, fontSize = 15.sp)
                }
                Spacer(Modifier.height(16.dp))
                // Dark connected / not-connected card, as in the HTML
                // home dark card: logo tile, title and status, right
                // counts when connected, note when not, then actions.
                var homeRefreshTurns by remember { mutableIntStateOf(0) }
                val homeRefreshRotation by animateFloatAsState(
                    homeRefreshTurns * 360f,
                    tween(800, easing = androidx.compose.animation.core.LinearEasing),
                    label = "homeRefreshSpin"
                )
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(27.dp))
                        .background(TcDarkCard)
                        .pressScaleClick(onClick = {
                            if (telegramConnected) onOpenOverview()
                            else onConnectTelegram()
                        })
                        .padding(16.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(48.dp).clip(RoundedCornerShape(14.dp))
                                .background(TcCardNow),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Cloud, null, tint = TcBlue,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "TeleCloud", color = Color.White,
                                fontWeight = FontWeight.Bold, fontSize = 16.5.sp
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier.size(9.dp).clip(CircleShape)
                                        .background(
                                            if (telegramConnected) TcGreen
                                            else Color(0xFF8494A7)
                                        )
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    if (telegramConnected) "Connected to Telegram"
                                    else "Not connected",
                                    color = if (telegramConnected) {
                                        Color(0xFF3DDC84)
                                    } else Color(0xFFA7B4C4),
                                    fontSize = 12.5.sp, maxLines = 1
                                )
                            }
                        }
                        if (telegramConnected) {
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    if (cloudFileCountIsLoadedOnly) {
                                        "$cloudFileCount files loaded"
                                    } else "$cloudFileCount files",
                                    color = Color.White, fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "${folders.count { it.parentId == null }} folders",
                                    color = Color(0xFFA7B4C4), fontSize = 12.5.sp
                                )
                            }
                        }
                    }
                    if (!telegramConnected) {
                        Spacer(Modifier.height(16.dp))
                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.13f)
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "Use your Telegram as a private cloud drive. " +
                                "Files stay in your own account.",
                            color = Color(0xFFA7B4C4), fontSize = 13.5.sp,
                            lineHeight = 20.sp
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    if (telegramConnected) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                Modifier.weight(1f).height(50.dp).clip(CircleShape)
                                    .background(TcCardNow)
                                    .pressScaleClick(onClick = { onUpload(currentFolder) }),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Default.CloudUpload, null,
                                        tint = TcInkNow, modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "Upload", color = TcInkNow,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            Box(
                                Modifier.weight(1f).height(50.dp).clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.14f))
                                    .pressScaleClick(onClick = { showCreate = true }),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Default.CreateNewFolder, null,
                                        tint = Color.White, modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "Folder", color = Color.White,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            Box(
                                Modifier.size(44.dp).clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.14f))
                                    .graphicsLayer { rotationZ = homeRefreshRotation }
                                    .pressScaleClick(onClick = {
                                        homeRefreshTurns++
                                        onRefresh()
                                        Toast.makeText(
                                            context, "Refreshing cloud",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.Refresh, "Refresh cloud",
                                    tint = Color.White, modifier = Modifier.size(21.dp)
                                )
                            }
                        }
                    } else {
                        Box(
                            Modifier.fillMaxWidth().height(52.dp).clip(CircleShape)
                                .background(TcCardNow)
                                .pressScaleClick(onClick = onConnectTelegram)
                                .padding(start = 20.dp, end = 8.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Connect Telegram", color = TcInkNow,
                                    fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Box(
                                    Modifier.size(36.dp).clip(CircleShape)
                                        .background(TcDarkCard),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.ArrowForward, null,
                                        tint = Color.White, modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            item {
                // Actrow, as in the HTML cloud folder: back, spacer,
                // then search / gallery / music / sort / view / more.
                Row(
                    Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BlackCircleButton(Icons.Default.ArrowBack, "Back", {
                        currentParentId = currentFolder.parentId
                    }, size = 40)
                    Spacer(Modifier.weight(1f))
                    BlackCircleButton(Icons.Default.Search, "Search cloud", onSearch, size = 40)
                    BlackCircleButton(
                        Icons.Default.PhotoLibrary, "Cloud gallery",
                        { onOpenLibrary("Photos & videos") }, size = 40
                    )
                    BlackCircleButton(
                        Icons.Default.MusicNote, "Music",
                        { onOpenLibrary("Music") }, size = 40
                    )
                    BlackCircleButton(Icons.Default.Sort, "Sort files", {
                        filesSortAscending = !filesSortAscending
                        Toast.makeText(
                            context,
                            if (filesSortAscending) "Files sorted A-Z" else "Files sorted Z-A",
                            Toast.LENGTH_SHORT
                        ).show()
                    }, size = 40)
                    BlackCircleButton(
                        if (folderGridView) Icons.Default.ViewList else Icons.Default.GridView,
                        if (folderGridView) "List view" else "Grid view",
                        {
                            folderGridView = !folderGridView
                            Toast.makeText(
                                context,
                                if (folderGridView) "Grid view" else "List view",
                                Toast.LENGTH_SHORT
                            ).show()
                        }, size = 40
                    )
                    Box {
                        BlackCircleButton(
                            Icons.Default.MoreVert, "Cloud folder options",
                            { folderMoreOpen = true }, size = 40
                        )
                        DropdownMenu(
                            expanded = folderMoreOpen,
                            onDismissRequest = { folderMoreOpen = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Upload here") },
                                onClick = {
                                    folderMoreOpen = false
                                    onUpload(currentFolder)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("New subfolder") },
                                onClick = { folderMoreOpen = false; showCreate = true }
                            )
                            DropdownMenuItem(
                                text = { Text("Rename / colour") },
                                onClick = { folderMoreOpen = false; editing = currentFolder }
                            )
                            DropdownMenuItem(
                                text = { Text("Change colour") },
                                onClick = {
                                    folderMoreOpen = false
                                    colourEditing = currentFolder
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Refresh files") },
                                onClick = {
                                    folderMoreOpen = false
                                    if (telegramConnected) {
                                        loadFolderFiles(currentFolder.id, 0L)
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Delete folder") },
                                onClick = { folderMoreOpen = false; deleting = currentFolder }
                            )
                        }
                    }
                }
                HandHeading(currentFolder.name, size = 27)
                Row(
                    Modifier.padding(top = 3.dp, bottom = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (telegramConnected) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(TcGreen))
                        Spacer(Modifier.width(7.dp))
                    }
                    Text(
                        if (telegramConnected) "TeleCloud account"
                        else "Saved on this device",
                        color = TcMutedNow, fontSize = 16.sp
                    )
                }
                // Upload / New folder pills, as in the HTML folder.
                Row(
                    Modifier.padding(bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    Box(
                        Modifier.weight(1f).height(50.dp).clip(CircleShape)
                            .background(TcSelectedNow)
                            .pressScaleClick(onClick = { onUpload(currentFolder) })
                            .padding(start = 20.dp, end = 8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Upload", color = TcSelectedFgNow,
                                fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                Modifier.size(34.dp).clip(CircleShape).background(TcCardNow),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.CloudUpload, null, tint = TcInkNow,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }
                    Box(
                        Modifier.weight(1f).height(50.dp).clip(CircleShape)
                            .background(TcCardNow)
                            .border(1.5.dp, Color(0xFFD5DDE6), CircleShape)
                            .pressScaleClick(onClick = { showCreate = true }),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.CreateNewFolder, null, tint = TcInkNow,
                                modifier = Modifier.size(19.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "New folder", color = TcInkNow,
                                fontWeight = FontWeight.SemiBold, fontSize = 16.sp
                            )
                        }
                    }
                }
                // Breadcrumb chips: Telegram Cloud, then current folder.
                Row(
                    Modifier.padding(bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PillChip("Telegram Cloud", false) { currentParentId = null }
                    PillChip(currentFolder.name, true) { }
                }
            }
        }

        if (currentFolder != null) {
            // Files inside this folder, from its Telegram topic.
            item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Files", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Text("${folderFiles.size}", color = TcMutedNow, fontSize = 16.sp)
                    Spacer(Modifier.width(6.dp))
                    IconButton(
                        onClick = {
                            if (telegramConnected) {
                                loadFolderFiles(currentFolder.id, 0L)
                            }
                        },
                        enabled = !folderFilesLoading,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Default.Refresh, "Refresh folder files",
                            tint = TcMutedNow, modifier = Modifier.size(20.dp)
                        )
                    }
                }
                val sortedFiles = if (filesSortAscending) {
                    folderFiles.sortedBy { it.name.lowercase() }
                } else {
                    folderFiles.sortedByDescending { it.name.lowercase() }
                }
                when {
                    folderFilesLoading && sortedFiles.isEmpty() -> {
                        Text("Syncing\u2026", color = TcMutedNow, fontSize = 15.sp)
                        Spacer(Modifier.height(12.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            repeat(4) {
                                Box(
                                    Modifier.fillMaxWidth().height(74.dp)
                                        .clip(RoundedCornerShape(14.dp)).tcShimmer()
                                )
                            }
                        }
                    }
                    sortedFiles.isEmpty() && folderFilesError.isNotBlank() -> {
                        // Exact Telegram error with Retry: an error is
                        // never dressed up as an empty folder.
                        EmptyState(
                            Icons.Default.CloudOff, "Could not load folder files",
                            folderFilesError
                        )
                        Box(
                            Modifier.fillMaxWidth(), contentAlignment = Alignment.Center
                        ) {
                            OutlinedButton(
                                onClick = { loadFolderFiles(currentFolder.id, 0L) },
                                enabled = !folderFilesLoading,
                                shape = CircleShape
                            ) {
                                Text("Retry", color = TcInkNow)
                            }
                        }
                    }
                    sortedFiles.isEmpty() && visible.isEmpty() -> {
                        EmptyState(
                            Icons.Default.FolderOpen, "Empty folder",
                            "Upload a file to this cloud folder."
                        )
                    }
                    sortedFiles.isEmpty() -> {
                        Text(
                            "Upload a file to this cloud folder.",
                            color = TcMutedNow, fontSize = 14.sp
                        )
                    }
                    folderGridView -> {
                        val rows = (sortedFiles.size + 2) / 3
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            modifier = Modifier.fillMaxWidth()
                                .height((rows * 156 - 12).dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            userScrollEnabled = false
                        ) {
                            items(sortedFiles, key = { it.messageId }) { file ->
                                CloudFileTile(
                                    file = file,
                                    starred = file.messageId in starredFileIds,
                                    onToggleStar = { toggleFileStar(file.messageId) },
                                    onOpen = { onOpenCloudFile(file) }
                                )
                            }
                        }
                    }
                    else -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            sortedFiles.forEach { file ->
                                WhiteCard(
                                    Modifier.fillMaxWidth(),
                                    onClick = { onOpenCloudFile(file) }
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CloudFileThumb(
                                            file,
                                            Modifier.size(48.dp)
                                                .clip(RoundedCornerShape(14.dp)),
                                            iconSize = 22.dp
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                file.name, maxLines = 1,
                                                fontWeight = FontWeight.Medium, fontSize = 16.5.sp
                                            )
                                            Text(
                                                tcFormatSize(file.size),
                                                color = TcMutedNow, fontSize = 13.sp
                                            )
                                        }
                                        IconButton(onClick = { toggleFileStar(file.messageId) }) {
                                            Icon(
                                                if (file.messageId in starredFileIds) {
                                                    Icons.Default.Star
                                                } else Icons.Default.StarBorder,
                                                "Star file",
                                                tint = if (file.messageId in starredFileIds) {
                                                    Color(0xFFFFC53D)
                                                } else TcMutedNow
                                            )
                                        }
                                        IconButton(onClick = { onOpenCloudFile(file) }) {
                                            Icon(
                                                Icons.Default.MoreVert, "File options",
                                                tint = TcMutedNow,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (folderFilesCanLoadMore) {
                    Spacer(Modifier.height(12.dp))
                    Box(
                        Modifier.fillMaxWidth().height(48.dp).clip(CircleShape)
                            .background(TcCardNow)
                            .border(1.5.dp, Color(0xFFD5DDE6), CircleShape)
                            .pressScaleClick(
                                enabled = !folderFilesLoading,
                                onClick = {
                                    loadFolderFiles(currentFolder.id, folderFilesNextFrom)
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (folderFilesLoading) "Loading older files" else "Load older files",
                            fontWeight = FontWeight.SemiBold, color = TcInkNow
                        )
                    }
                }
            }
            if (visible.isNotEmpty()) {
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Subfolders", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Text("${visible.size}", color = TcMutedNow, fontSize = 16.sp)
                    }
                    val sortedVisible = if (filesSortAscending) {
                        visible.sortedBy { it.name.lowercase() }
                    } else visible.sortedByDescending { it.name.lowercase() }
                    val rows = (sortedVisible.size + 1) / 2
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.fillMaxWidth().height((rows * 145 - 13).dp),
                        horizontalArrangement = Arrangement.spacedBy(13.dp),
                        verticalArrangement = Arrangement.spacedBy(13.dp),
                        userScrollEnabled = false
                    ) {
                        items(sortedVisible, key = { it.id }) { folder ->
                            FolderCard(
                                folder = folder,
                                childCount = folders.count { it.parentId == folder.id },
                                onOpen = { openFolder(folder) },
                                onToggleStar = {
                                    update(folders.map { f -> if (f.id == folder.id) f.copy(starred = !f.starred) else f })
                                },
                                onEdit = { editing = folder },
                                onChangeColour = { colourEditing = folder },
                                onMove = { moving = folder },
                                onDelete = { deleting = folder }
                            )
                        }
                    }
                }
            }
        } else if (telegramConnected) {
            // Home folders, as in the HTML home: label and count,
            // then a horizontal row of folder cards with real file
            // counts from Telegram. Hidden until connected.
            item {
                val homeFolderStats = rememberFolderStats(
                    visible.map { it.id }, enabled = telegramConnected
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Folders", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${visible.size}", color = TcMutedNow, fontSize = 16.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "Overview", color = TcMutedNow, fontSize = 16.sp,
                        modifier = Modifier.pressScaleClick(onClick = onOpenOverview)
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
                if (visible.isEmpty()) {
                    EmptyState(
                        Icons.Default.FolderOpen, "No folders yet",
                        "Create a folder, or upload a file and TeleCloud will start one for you."
                    )
                } else {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(13.dp)
                    ) {
                        visible.forEach { folder ->
                            val stats = homeFolderStats[folder.id]
                            FolderCard(
                                folder = folder,
                                childCount = folders.count { it.parentId == folder.id },
                                modifier = Modifier.width(142.dp),
                                subtitle = when {
                                    stats == null -> "Syncing\u2026"
                                    stats.complete -> "${stats.fileCount} files"
                                    else -> "${stats.fileCount}+ files"
                                },
                                onOpen = { openFolder(folder) },
                                onToggleStar = {
                                    update(folders.map { f -> if (f.id == folder.id) f.copy(starred = !f.starred) else f })
                                },
                                onEdit = { editing = folder },
                                onChangeColour = { colourEditing = folder },
                                onMove = { moving = folder },
                                onDelete = { deleting = folder }
                            )
                        }
                    }
                }
            }
        }

        if (currentFolder == null) {
            item {
                Spacer(Modifier.height(16.dp))
                // Private Vault card
                WhiteCard(Modifier.fillMaxWidth(), onClick = { openVault() }) {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(46.dp).clip(RoundedCornerShape(15.dp)).background(TcDarkCard),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Default.Lock, null, tint = Color.White, modifier = Modifier.size(23.dp)) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Private Vault", fontWeight = FontWeight.Bold, fontSize = 16.5.sp)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(TcGreen))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "AES-256 encrypted · PIN protected",
                                    color = TcMutedNow, fontSize = 13.sp
                                )
                            }
                        }
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).background(TcSegmentTrack),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Default.ArrowForward, null, tint = TcInkNow, modifier = Modifier.size(19.dp)) }
                    }
                }
                HomeSectionLabel("Library")
                WhiteCard(Modifier.fillMaxWidth()) {
                    Column {
                        val libraryRows = listOf(
                            Triple(Icons.Default.PhotoLibrary, "Photos & videos", "On this phone"),
                            Triple(Icons.Default.MusicNote, "Music", "Songs, albums, playlists"),
                            Triple(Icons.Default.People, "People", "Grouped by face"),
                            Triple(
                                Icons.Default.Star, "Starred",
                                if (telegramConnected) "Cloud and device"
                                else "On this device"
                            )
                        )
                        libraryRows.forEachIndexed { index, (icon, title, subtitle) ->
                            Box(Modifier.pressScaleClick(onClick = { onOpenLibrary(title) })) {
                                ToolRowContent(icon, title, subtitle) {
                                    Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow.copy(alpha = 0.55f))
                                }
                            }
                            if (index != libraryRows.lastIndex) {
                                HorizontalDivider(color = TcDivider, modifier = Modifier.padding(start = 82.dp))
                            }
                        }
                    }
                }
                HomeSectionLabel("On this device")
                DeviceCountChips(rootUri = rootUri, onChooseFolder = onChooseLocalFolder)
                Spacer(Modifier.height(16.dp))
                PhoneStorageCard()
                Spacer(Modifier.height(16.dp))
                OutlinedButton(
                    onClick = onChooseLocalFolder,
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = CircleShape
                ) {
                    Icon(Icons.Default.FolderOpen, null, tint = TcInkNow)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (rootUri == null) "Choose a folder on this device" else "Change device folder",
                        color = TcInkNow
                    )
                }
                HomeSectionLabel("Image auto-sync", "extra")
                AutoSyncCard(telegramConnected = telegramConnected, onConnectTelegram = onConnectTelegram)
            }
        }
    }

    if (vaultStage == 1 || vaultStage == 2) {
        // One dialog for intro and PIN: switching content inside it avoids
        // the close-and-reopen flicker of two separate dialogs.
        Dialog(
            onDismissRequest = { vaultStage = 0; onVaultClosed() },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            if (vaultStage == 1) {
                VaultIntro(onDone = {
                    context.getSharedPreferences("telecloud_vault", Context.MODE_PRIVATE)
                        .edit().putBoolean("intro_seen", true).apply()
                    vaultStage = 2
                })
            } else {
                VaultPinPad(
                    onCancel = { vaultStage = 0; onVaultClosed() },
                    onUnlocked = { key ->
                        vaultKey = key
                        vaultStage = 3
                        Toast.makeText(
                            context, "Vault unlocked", Toast.LENGTH_SHORT
                        ).show()
                    }
                )
            }
        }
    }

    if (showCreate) {
        // A subfolder inherits its parent category, so no selector is
        // shown for it. A new top-level folder (or a subfolder of an
        // old "mixed" folder with no category to inherit) asks what
        // will be kept in it, pre-selected from the creation context.
        val parentCategory = currentFolder?.let {
            StorageRouting.categoryForFolderContext(it.category)
        }
        val preselectedCategory = parentCategory
            ?: StorageRouting.categoryForFolderContext(creationContext ?: "")
            ?: StorageCategory.PHOTOS
        FolderEditDialog(
            title = if (currentFolder == null) "New folder" else "New subfolder",
            initialName = "",
            initialColor = FolderPalette[folders.size % FolderPalette.size],
            confirmLabel = "Create",
            initialCategory = preselectedCategory.name.lowercase(),
            onDismiss = { showCreate = false },
            onConfirm = { name, color, pickedCategory ->
                // The picked (or inherited) category is stored on the
                // folder. TelegramStorage reads it back and creates
                // the folder topic inside that category group, so the
                // folder becomes a topic in the selected group.
                val chosenCategory = pickedCategory
                    ?: parentCategory?.name?.lowercase()
                    ?: preselectedCategory.name.lowercase()
                val folder = TeleCloudFolder(
                    id = UUID.randomUUID().toString(),
                    name = name,
                    colorArgb = color,
                    parentId = currentParentId,
                    category = chosenCategory
                )
                update(folders + folder)
                showCreate = false
                val category = StorageRouting
                    .categoryForFolderContext(chosenCategory)
                val groupTitle = category?.roomTitle
                if (telegramConnected && category != null) {
                    // Create (or adopt) the topic now, with this
                    // folder's colour, instead of leaving the folder
                    // topic-less until setup or first upload. Setup is
                    // idempotent, so this never duplicates a topic.
                    TelegramStorage.get(context).ensureFolderTopic(
                        folder.id, folder.name, category
                    ) { result ->
                        Toast.makeText(
                            context,
                            when (result) {
                                is StorageResult.Success ->
                                    "Folder created in the $groupTitle group."
                                is StorageResult.Failure ->
                                    "Folder created, but its topic could " +
                                        "not be created yet: ${result.message}"
                            },
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    Toast.makeText(
                        context,
                        if (groupTitle != null)
                            "Folder created. Its topic will be created in the " +
                                "$groupTitle group."
                        else
                            "Folder created. Its topic will be created in the group " +
                                "matching the first file you upload into it.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        )
    }

    editing?.let { folder ->
        FolderEditDialog(
            title = "Edit folder",
            initialName = folder.name,
            initialColor = folder.colorArgb,
            confirmLabel = "Save",
            onDismiss = { editing = null },
            onConfirm = { name, color, _ ->
                update(folders.map { if (it.id == folder.id) it.copy(name = name, colorArgb = color) else it })
                editing = null
                if (telegramConnected) {
                    TelegramStorage.get(context)
                        .updateFolderTopicAppearance(folder.id, name) { result ->
                            if (result is StorageResult.Failure) {
                                Toast.makeText(
                                    context, result.message, Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                }
            }
        )
    }

    colourEditing?.let { folder ->
        FolderColourPickerDialog(
            folderName = folder.name,
            initialColor = folder.colorArgb,
            onDismiss = { colourEditing = null },
            onPick = { color ->
                applyFolderColour(folder, color)
                colourEditing = null
            }
        )
    }

    deleting?.let { folder ->
        val childCount = descendantsOf(folder.id).size
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCardNow,
            onDismissRequest = { deleting = null },
            title = { Text("Delete folder?") },
            text = {
                Text(
                    if (childCount > 0)
                        "\"${folder.name}\" and its $childCount subfolder(s) will be removed from TeleCloud on this device. Files in Telegram are not deleted."
                    else
                        "\"${folder.name}\" will be removed from TeleCloud on this device. Files in Telegram are not deleted."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val removeIds = descendantsOf(folder.id) + folder.id
                    update(folders.filterNot { it.id in removeIds })
                    val openId = currentParentId
                    if (openId != null && removeIds.contains(openId)) currentParentId = folder.parentId
                    deleting = null
                }) { Text("Delete", color = Color(0xFFB3261E)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }

    moving?.let { folder ->
        val blocked = descendantsOf(folder.id) + folder.id
        val destinations = folders.filter { it.id !in blocked }
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCardNow,
            onDismissRequest = { moving = null },
            title = { Text("Move \"${folder.name}\"") },
            text = {
                Column(Modifier.heightIn(max = 380.dp)) {
                    LazyColumn {
                        item {
                            TextButton(onClick = {
                                update(folders.map { if (it.id == folder.id) it.copy(parentId = null) else it })
                                moving = null
                            }) { Text("Top level") }
                        }
                        items(destinations, key = { it.id }) { destination ->
                            TextButton(onClick = {
                                update(folders.map { if (it.id == folder.id) it.copy(parentId = destination.id) else it })
                                moving = null
                            }) { Text(destination.name) }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { moving = null }) { Text("Cancel") } }
        )
    }
}

/** HTML home section label: 18px extra-bold, optional faint right text. */
@Composable
private fun HomeSectionLabel(text: String, right: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 2.dp, top = 20.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp,
            modifier = Modifier.weight(1f)
        )
        if (right != null) {
            Text(right, color = TcMutedNow, fontSize = 16.sp)
        }
    }
}

@Composable
private fun DeviceCountChips(rootUri: Uri?, onChooseFolder: () -> Unit) {
    val context = LocalContext.current
    var counts by remember { mutableStateOf<Map<FileKind, Int>?>(null) }
    LaunchedEffect(rootUri) {
        counts = if (rootUri == null) null else withContext(Dispatchers.IO) {
            val result = mutableMapOf<FileKind, Int>()
            val root = DocumentFile.fromTreeUri(context, rootUri)
            fun walk(dir: DocumentFile, depth: Int) {
                if (depth > 10) return
                dir.listFiles().forEach { child ->
                    if (child.isDirectory) walk(child, depth + 1)
                    else {
                        val kind = fileKindOf(child.name, false)
                        result[kind] = (result[kind] ?: 0) + 1
                    }
                }
            }
            if (root != null) walk(root, 0)
            result
        }
    }
    val kinds = listOf(
        FileKind.Images, FileKind.Videos, FileKind.Audio,
        FileKind.Docs, FileKind.Apps, FileKind.Archives
    )
    Column {
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            kinds.forEach { kind ->
                Row(
                    Modifier.clip(CircleShape).background(TcCardNow)
                        .padding(horizontal = 15.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(fileKindColor(kind)))
                    Spacer(Modifier.width(7.dp))
                    Text(kind.label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        counts?.get(kind)?.toString() ?: "-",
                        fontSize = 13.sp, color = TcMutedNow, fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
        if (rootUri == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Choose a device folder below to count files by type.",
                color = TcMutedNow, fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun PhoneStorageCard() {
    val storage = remember { phoneStorage() }
    WhiteCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    "Phone storage", fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp, modifier = Modifier.weight(1f)
                )
                Text("${storage.percent}%", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { storage.percent / 100f },
                modifier = Modifier.fillMaxWidth().height(9.dp).clip(CircleShape),
                color = TcInkNow, trackColor = TcSegmentTrack
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "${tcFormatSize(storage.used)} of ${tcFormatSize(storage.total)} used",
                color = TcMutedNow, fontSize = 13.sp
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderCard(
    folder: TeleCloudFolder,
    childCount: Int,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onOpen: () -> Unit,
    onToggleStar: () -> Unit,
    onEdit: () -> Unit,
    onChangeColour: () -> Unit = {},
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(
        modifier.height(132.dp).shadow(5.dp, RoundedCornerShape(24.dp), clip = false)
            .clip(RoundedCornerShape(24.dp)).background(TcCardNow)
            // Tap opens the folder; long press opens its menu, where
            // Change colour picks this folder's own colour.
            .combinedClickable(
                onClick = onOpen,
                onLongClick = { menuOpen = true }
            ).padding(15.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.Folder, null, tint = Color(folder.colorArgb),
                modifier = Modifier.size(44.dp)
            )
            Spacer(Modifier.weight(1f))
            if (folder.starred) {
                Icon(Icons.Default.Star, "Starred", tint = TcFolderYellow, modifier = Modifier.size(19.dp))
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.MoreVert, "Folder options", modifier = Modifier.size(19.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(if (folder.starred) "Unstar" else "Star") },
                        onClick = { menuOpen = false; onToggleStar() }
                    )
                    DropdownMenuItem(text = { Text("Rename / colour") }, onClick = { menuOpen = false; onEdit() })
                    DropdownMenuItem(text = { Text("Change colour") }, onClick = { menuOpen = false; onChangeColour() })
                    DropdownMenuItem(text = { Text("Move") }, onClick = { menuOpen = false; onMove() })
                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menuOpen = false; onDelete() })
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(folder.name, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1)
        Text(
            subtitle
                ?: if (childCount == 1) "1 subfolder" else "$childCount subfolders",
            color = TcMutedNow, fontSize = 14.sp, maxLines = 1
        )
    }
}

/**
 * Real thumbnail when the file is already downloaded and is an
 * image; otherwise the type icon on its gradient. TelegramCloudFile
 * carries no remote thumbnail or date yet (that model lives in
 * TelegramClientManager), so undownloaded files keep the icon.
 */
@Composable
internal fun CloudFileThumb(
    file: TelegramCloudFile,
    modifier: Modifier = Modifier,
    iconSize: androidx.compose.ui.unit.Dp = 32.dp
) {
    val kind = fileKindOf(file.name, false)
    val gradient = when (kind) {
        FileKind.Images -> listOf(Color(0xFFF7A8C4), Color(0xFFC44FD6))
        FileKind.Videos -> listOf(Color(0xFF9A7BFF), Color(0xFF4A3AFF))
        FileKind.Audio -> listOf(Color(0xFF2FD4C4), Color(0xFF1A7FD4))
        FileKind.Archives -> listOf(Color(0xFF8FA3BA), Color(0xFF4C5F78))
        FileKind.Apps -> listOf(Color(0xFF6DB3FF), Color(0xFF2F6FE0))
        FileKind.Folders -> listOf(Color(0xFFFFD166), Color(0xFFF59A1B))
        else -> listOf(Color(0xFFFFB84D), Color(0xFFEE7A3D))
    }
    val bitmap = remember(file.downloadedPath, file.messageId) {
        val path = file.downloadedPath
        if (path.isBlank() || kind != FileKind.Images) null else try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0) null else {
                var sample = 1
                while (bounds.outWidth / sample > 512 ||
                    bounds.outHeight / sample > 512
                ) sample *= 2
                BitmapFactory.decodeFile(
                    path,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )?.asImageBitmap()
            }
        } catch (_: Exception) { null }
    }
    Box(
        modifier.background(Brush.linearGradient(gradient)),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap, file.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Icon(
                fileKindIcon(kind, file.name), null, tint = Color.White,
                modifier = Modifier.size(iconSize)
            )
        }
    }
}

/** File tile inside a cloud folder, as in the HTML cfgrid: gradient
 *  thumb by type, star badge top right, name and size below. */
@Composable
private fun CloudFileTile(
    file: TelegramCloudFile,
    starred: Boolean,
    onToggleStar: () -> Unit,
    onOpen: () -> Unit
) {
    Column(
        Modifier.height(144.dp).clip(RoundedCornerShape(20.dp))
            .background(TcCardNow)
            .border(1.dp, Color.White.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
            .pressScaleClick(onClick = onOpen)
            .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 12.dp)
    ) {
        Box(
            Modifier.fillMaxWidth().height(82.dp).clip(RoundedCornerShape(14.dp))
        ) {
            CloudFileThumb(file, Modifier.fillMaxSize())
            Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(28.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF0A0E14).copy(alpha = 0.45f))
                    .clickable { onToggleStar() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (starred) Icons.Default.Star else Icons.Default.StarBorder,
                    "Star file",
                    tint = if (starred) Color(0xFFFFC53D) else Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            file.name, maxLines = 1, fontWeight = FontWeight.SemiBold,
            fontSize = 14.5.sp, modifier = Modifier.padding(horizontal = 3.dp)
        )
        Text(
            tcFormatSize(file.size), color = TcMutedNow, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 3.dp)
        )
    }
}

/**
 * Folder categories offered in the New Folder dialog, as stored value
 * to label. The value is what TeleCloudFolder.category keeps, and
 * StorageRouting maps it to the matching category group.
 */
private val FolderCategoryOptions = listOf(
    "photos" to "Photos",
    "videos" to "Videos",
    "audio" to "Audio",
    "documents" to "Documents",
    "others" to "Others"
)

/**
 * Equal category pills, three over two with the last cell left empty
 * so every pill keeps the same width and height. Glass when off,
 * black pill when selected in the light theme and white pill in the
 * dark theme, matching the UI file dialog and pill styles.
 */
@Composable
private fun FolderCategoryPills(selected: String?, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FolderCategoryOptions.chunked(3).forEach { rowOptions ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowOptions.forEach { (value, label) ->
                    val isSelected = value == selected
                    Box(
                        Modifier.weight(1f).height(40.dp)
                            .tcPressableGlass(
                                CircleShape, { onSelect(value) },
                                darkSurface = isSelected, small = true,
                                pressedScale = 0.94f
                            )
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label,
                            color = if (isSelected) TcSelectedFgNow else TcInkNow,
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
                repeat(3 - rowOptions.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun FolderEditDialog(
    title: String,
    initialName: String,
    initialColor: Long,
    confirmLabel: String,
    onDismiss: () -> Unit,
    // Pre-selected category for a new folder. Null hides the selector
    // (editing a folder, or a subfolder inheriting its parent one).
    initialCategory: String? = null,
    onConfirm: (String, Long, String?) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var color by remember { mutableStateOf(initialColor) }
    var category by remember {
        mutableStateOf(
            initialCategory ?: if (confirmLabel == "Create") "photos" else null
        )
    }
    AlertDialog(
        shape = RoundedCornerShape(28.dp), containerColor = TcCardNow,
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                if (confirmLabel == "Create") {
                    Text(
                        "Create a folder in your Telegram cloud. All colours are free.",
                        color = TcMutedNow, fontSize = 14.sp
                    )
                    Spacer(Modifier.height(14.dp))
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(80) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Folder name") },
                    placeholder = { Text("Folder name") }
                )
                if (category != null) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "What will you keep in this folder?",
                        fontWeight = FontWeight.SemiBold, fontSize = 14.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    FolderCategoryPills(selected = category) { category = it }
                }
                Spacer(Modifier.height(16.dp))
                Text("Colour", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FolderPalette.forEach { option ->
                        Box(
                            Modifier.size(34.dp).clip(CircleShape).background(Color(option))
                                .then(
                                    if (option == color) Modifier.border(3.dp, TcInkNow, CircleShape)
                                    else Modifier
                                )
                                .clickable { color = option },
                            contentAlignment = Alignment.Center
                        ) {
                            if (option == color) {
                                Icon(Icons.Default.Check, "Selected colour", tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name.trim(), color, category) },
                enabled = name.isNotBlank()
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * Colour-only picker for one folder, opened from the card overflow
 * menu, a long press on the card, or the folder detail menu. The
 * picked colour is stored on that folder alone and shown on its
 * card and icon everywhere in TeleCloud.
 */
@Composable
internal fun FolderColourPickerDialog(
    folderName: String,
    initialColor: Long,
    onDismiss: () -> Unit,
    onPick: (Long) -> Unit
) {
    AlertDialog(
        shape = RoundedCornerShape(28.dp), containerColor = TcCardNow,
        onDismissRequest = onDismiss,
        title = { Text("Colour for \"$folderName\"") },
        text = {
            Column {
                Text(
                    "Pick a colour for this folder. It changes this " +
                        "folder only, everywhere in TeleCloud.",
                    color = TcMutedNow, fontSize = 14.sp
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TeleCloudFolderPalette.forEach { option ->
                        Box(
                            Modifier.size(34.dp).clip(CircleShape)
                                .background(Color(option))
                                .then(
                                    if (option == initialColor) {
                                        Modifier.border(3.dp, TcInkNow, CircleShape)
                                    } else Modifier
                                )
                                .clickable { onPick(option) },
                            contentAlignment = Alignment.Center
                        ) {
                            if (option == initialColor) {
                                Icon(
                                    Icons.Default.Check, "Current colour",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// ---------- Private Vault (PIN-encrypted, app-private storage) ----------
// Files are AES-256-GCM encrypted at rest under a random vault key; the PIN
// only unwraps that key (see VaultCrypto). The wrapped key, its KDF salt and
// iteration count live in the telecloud_vault preferences. Decrypted copies
// exist only in cacheDir/vault_open while viewing, and are wiped on lock.

private fun vaultPrefs(context: Context) =
    context.getSharedPreferences("telecloud_vault", Context.MODE_PRIVATE)

/** Legacy pre-encryption PIN check, used once to migrate an old vault. */
private fun vaultPinHash(pin: String, salt: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    return digest.digest("$salt:$pin".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

/**
 * Creates a fresh vault key wrapped under [pin] and stores the wrap.
 * Legacy PIN hash keys are kept when [keepLegacyHash] is set, until the
 * plaintext-file migration has finished. Returns the unwrapped vault key.
 * Call off the main thread: the KDF is deliberately slow.
 */
private fun createWrappedVault(
    context: Context,
    pin: CharArray,
    pinLength: Int,
    keepLegacyHash: Boolean
): ByteArray {
    val salt = VaultCrypto.newSalt()
    val vaultKey = VaultCrypto.newVaultKey()
    try {
        val wrapped = VaultCrypto.wrapVaultKey(vaultKey, pin, salt)
        val editor = vaultPrefs(context).edit()
            .putString("kdf_salt", VaultCrypto.encodeBase64(salt))
            .putInt("kdf_iterations", VaultCrypto.PBKDF2_ITERATIONS)
            .putString("wrapped_vmk", VaultCrypto.encodeBase64(wrapped))
            .putInt("pin_length", pinLength)
        if (!keepLegacyHash) editor.remove("pin_hash").remove("pin_salt")
        check(editor.commit()) { "Could not save the vault key" }
        return vaultKey
    } catch (e: Exception) {
        VaultCrypto.wipe(vaultKey)
        throw e
    }
}

/**
 * Tries to unlock with [pin]. Returns the vault key, or null when the PIN is
 * wrong (GCM authentication failure on unwrap) or the stored wrap is
 * unreadable. A legacy vault with only a PIN hash is verified against the
 * hash once and upgraded to a wrapped key; its plaintext files are then
 * migrated by the vault screen. Call off the main thread.
 */
private fun tryUnlockVault(context: Context, pin: String): ByteArray? {
    val prefs = vaultPrefs(context)
    val pinChars = pin.toCharArray()
    try {
        val wrappedText = prefs.getString("wrapped_vmk", null)
        if (wrappedText != null) {
            val salt = VaultCrypto.decodeBase64(prefs.getString("kdf_salt", "") ?: "")
            val iterations = prefs.getInt("kdf_iterations", VaultCrypto.PBKDF2_ITERATIONS)
            return VaultCrypto.unwrapVaultKey(
                VaultCrypto.decodeBase64(wrappedText), pinChars, salt, iterations
            )
        }
        val legacyHash = prefs.getString("pin_hash", null) ?: return null
        val legacySalt = prefs.getString("pin_salt", "").orEmpty()
        val matches = MessageDigest.isEqual(
            vaultPinHash(pin, legacySalt).toByteArray(Charsets.UTF_8),
            legacyHash.toByteArray(Charsets.UTF_8)
        )
        if (!matches) return null
        return createWrappedVault(context, pinChars, pin.length, keepLegacyHash = true)
    } catch (_: Exception) {
        return null
    } finally {
        pinChars.fill('\u0000')
    }
}

private data class VaultEntry(
    val file: File,
    val displayName: String,
    val sizeBytes: Long,
    val encrypted: Boolean
)

/**
 * Encrypts any plaintext files left in the vault (legacy vault or an
 * interrupted migration), then lists the vault entries with display names
 * read from the encrypted headers. Returns the entries and how many files
 * could not be encrypted yet; those stay listed so nothing is hidden.
 * Call on an IO dispatcher.
 */
private fun loadVaultEntries(context: Context, vaultDir: File, vaultKey: ByteArray): Pair<List<VaultEntry>, Int> {
    vaultDir.mkdirs()
    var failures = 0
    vaultDir.listFiles()?.filter { it.isFile }?.forEach { file ->
        when {
            file.name.endsWith(".${VaultCrypto.ENCRYPTED_EXTENSION}.tmp") -> {
                // Only stale temps from an interrupted session; a fresh one
                // may belong to an add still in progress.
                if (System.currentTimeMillis() - file.lastModified() > 3_600_000L) file.delete()
            }
            file.name.endsWith(".${VaultCrypto.ENCRYPTED_EXTENSION}") -> Unit
            VaultCrypto.isEncryptedFile(file) -> {
                // Encrypted content under a plain name (interrupted rename):
                // move it to a random vault name.
                val renamed = File(vaultDir, "${UUID.randomUUID()}.${VaultCrypto.ENCRYPTED_EXTENSION}")
                if (!file.renameTo(renamed)) failures++
            }
            else -> try {
                VaultCrypto.encryptFileInPlace(file, vaultDir, vaultKey)
            } catch (_: Exception) {
                failures++
            }
        }
    }
    if (failures == 0) {
        // Migration complete: the legacy PIN hash is no longer needed.
        vaultPrefs(context).edit().remove("pin_hash").remove("pin_salt").apply()
    }
    val entries = vaultDir.listFiles()
        ?.filter { it.isFile && !it.name.endsWith(".${VaultCrypto.ENCRYPTED_EXTENSION}.tmp") }
        ?.map { file ->
        if (file.name.endsWith(".${VaultCrypto.ENCRYPTED_EXTENSION}")) {
            try {
                val info = file.inputStream().buffered().use { input ->
                    VaultCrypto.readHeaderInfo(input, vaultKey)
                }
                VaultEntry(file, info.displayName, VaultCrypto.plainSize(file, info.headerPlainBytes), true)
            } catch (_: Exception) {
                VaultEntry(file, "Encrypted file", file.length(), true)
            }
        } else {
            VaultEntry(file, file.name, file.length(), false)
        }
    }.orEmpty().sortedBy { it.displayName.lowercase() }
    return entries to failures
}

/** Deletes decrypted viewing copies, overwriting them first. Call on IO. */
private fun wipeVaultOpenCache(context: Context) {
    val dir = File(context.cacheDir, "vault_open")
    val snapshot = dir.listFiles()?.toList().orEmpty()
    snapshot.forEach { child -> wipeAndDelete(child) }
    dir.delete()
}

private fun wipeAndDelete(file: File) {
    if (file.isDirectory) {
        file.listFiles()?.forEach { wipeAndDelete(it) }
    } else if (file.isFile) {
        try {
            val length = file.length()
            file.outputStream().use { output ->
                val zeros = ByteArray(64 * 1024)
                var remaining = length
                while (remaining > 0) {
                    val write = minOf(remaining, zeros.size.toLong()).toInt()
                    output.write(zeros, 0, write)
                    remaining -= write
                }
            }
        } catch (_: Exception) { }
    }
    file.delete()
}

private fun vaultCacheFileName(displayName: String): String {
    val clean = displayName.substringAfterLast('/').substringAfterLast('\\')
        .filter { it.code >= 32 }.trim()
    return clean.ifBlank { "vault_file" }
}

/** First-opening vault intro on a solid background, as in the UI file:
 *  shield stage with pulse rings, staggered pills, title, tap to continue.
 *  Copy is honest now that files are truly encrypted on this device. */
@Composable
private fun VaultIntro(onDone: () -> Unit) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        // UI file timing: pills at 1.08/1.22/1.36s, title 1.52s, sub 1.64s,
        // hint 2.05s, auto-continue at 2.9s.
        delay(1080); step = 1
        delay(140); step = 2
        delay(140); step = 3
        delay(160); step = 4
        delay(120); step = 5
        delay(410); step = 6
        delay(850); onDone()
    }
    val introBackground =
        if (LocalTcDarkTheme.current) Color(0xFF0E1622) else Color(0xFFEDF1F5)
    // HTML fadeup rise is translateY(14px).
    val risePx = with(androidx.compose.ui.platform.LocalDensity.current) {
        14.dp.roundToPx()
    }
    Column(
        Modifier.fillMaxSize().background(introBackground)
            .clickable { onDone() }
            .padding(horizontal = 30.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(Modifier.size(136.dp), contentAlignment = Alignment.Center) {
            // HTML vi-pulse: two rings, 1.5s ease-out, delays
            // 1.02s (ink .34) and 1.38s (green .4), scale .94 -> 1.3,
            // opacity .6 -> 0 by 70%.
            var ringStep by remember { mutableIntStateOf(0) }
            LaunchedEffect(Unit) {
                delay(1020); ringStep = 1
                delay(360); ringStep = 2
            }
            val ring1 by animateFloatAsState(
                if (ringStep >= 1) 1.3f else 0.94f,
                tween(1500, easing = TcEase), label = "vaultRing1"
            )
            val ring2 by animateFloatAsState(
                if (ringStep >= 2) 1.3f else 0.94f,
                tween(1500, easing = TcEase), label = "vaultRing2"
            )
            Box(
                Modifier.size(122.dp).graphicsLayer {
                    scaleX = ring1; scaleY = ring1
                    alpha = if (ringStep >= 1) {
                        (1f - (ring1 - 0.94f) / 0.36f).coerceIn(0f, 1f) * 0.6f
                    } else 0f
                }.border(2.dp, TcInkNow.copy(alpha = 0.34f), CircleShape)
            )
            Box(
                Modifier.size(122.dp).graphicsLayer {
                    scaleX = ring2; scaleY = ring2
                    alpha = if (ringStep >= 2) {
                        (1f - (ring2 - 0.94f) / 0.36f).coerceIn(0f, 1f) * 0.6f
                    } else 0f
                }.border(2.dp, TcGreen.copy(alpha = 0.4f), CircleShape)
            )
            Box(
                Modifier.size(122.dp).clip(CircleShape).background(TcCardNow)
                    .border(2.dp, Color(0xFFB9C4D0), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Shield, null, tint = TcInkNow, modifier = Modifier.size(94.dp))
            }
            // HTML vi-badge: .45s spring, delay 1.12s, scale .4 rotate -18.
            var badgeShown by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { delay(1120); badgeShown = true }
            androidx.compose.animation.AnimatedVisibility(
                visible = badgeShown,
                modifier = Modifier.align(Alignment.BottomEnd)
                    .padding(end = 4.dp, bottom = 9.dp),
                enter = fadeIn(tween(450, easing = TcSpringEasing)) +
                    scaleIn(tween(450, easing = TcSpringEasing), initialScale = 0.4f)
            ) {
                Box(
                    Modifier.size(36.dp).clip(CircleShape).background(TcGreen),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.Lock, null, tint = Color.White, modifier = Modifier.size(18.dp)) }
            }
        }
        Spacer(Modifier.height(22.dp))
        listOf("AES-256 encrypted", "PIN protected", "Only you can open it")
            .forEachIndexed { index, label ->
                AnimatedVisibility(
                    visible = step > index,
                    enter = fadeIn(tween(420, easing = TcSpringEasing)) +
                        slideInVertically(tween(420, easing = TcSpringEasing)) { risePx }
                ) {
                    Row(
                        Modifier.height(40.dp).clip(CircleShape).background(TcCardNow)
                            .padding(start = 10.dp, end = 18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(22.dp).clip(CircleShape).background(TcGreen),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(13.dp)) }
                        Spacer(Modifier.width(9.dp))
                        Text(label, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        AnimatedVisibility(
            visible = step >= 4,
            enter = fadeIn(tween(420, easing = TcEase)) +
                slideInVertically(tween(420, easing = TcEase)) { risePx }
        ) {
            Text("Private Vault", fontSize = 34.sp, fontWeight = FontWeight.Medium, color = TcInkNow)
        }
        Spacer(Modifier.height(8.dp))
        AnimatedVisibility(
            visible = step >= 5,
            enter = fadeIn(tween(420, easing = TcEase)) +
                slideInVertically(tween(420, easing = TcEase)) { risePx }
        ) {
            Text(
                "Encrypted on this phone, only your PIN opens it. Never stored on our servers.",
                color = TcMutedNow, fontSize = 14.5.sp, lineHeight = 21.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
        Spacer(Modifier.height(28.dp))
        AnimatedVisibility(
            visible = step >= 6,
            enter = fadeIn(tween(400, easing = TcEase)) +
                slideInVertically(tween(400, easing = TcEase)) { risePx }
        ) {
            Text("Tap to continue", color = TcMutedNow, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** PIN pad as in the UI file: perfect 66dp circles, 0 in the middle column,
 *  dots, then a green open-lock ring for 580ms before the vault opens. */
@Composable
private fun VaultPinPad(onCancel: () -> Unit, onUnlocked: (ByteArray) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { vaultPrefs(context) }
    val hasPin = remember { prefs.contains("wrapped_vmk") || prefs.contains("pin_hash") }
    val knownLength = remember { prefs.getInt("pin_length", 0) }
    val animationsEnabled = LocalTcAnimationsEnabled.current
    var pin by remember { mutableStateOf("") }
    var firstPin by remember { mutableStateOf<String?>(null) }
    var status by remember {
        mutableStateOf(
            if (hasPin) "Enter your PIN to open the vault"
            else "Choose a 4-digit PIN for your vault"
        )
    }
    var unlocking by remember { mutableStateOf(false) }
    // True while the PIN is being checked off the main thread (the KDF is
    // deliberately slow); the pad look and flow stay exactly as they were.
    var verifying by remember { mutableStateOf(false) }

    fun finishUnlock(vaultKey: ByteArray) {
        unlocking = true
        status = "Unlocked"
        scope.launch {
            try {
                delay(if (animationsEnabled) 640 else 60)
                onUnlocked(vaultKey)
            } catch (e: CancellationException) {
                VaultCrypto.wipe(vaultKey)
                throw e
            }
        }
    }

    fun checkPin(value: String) {
        if (unlocking || verifying) return
        if (!hasPin) {
            val first = firstPin
            if (first == null) {
                firstPin = value; pin = ""
                status = "Enter the PIN again to confirm"
            } else if (first == value) {
                verifying = true
                scope.launch {
                    val vaultKey = try {
                        withContext(Dispatchers.Default) {
                            val pinChars = value.toCharArray()
                            try {
                                createWrappedVault(context, pinChars, value.length, keepLegacyHash = false)
                            } finally {
                                pinChars.fill('\u0000')
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    verifying = false
                    if (vaultKey != null) {
                        finishUnlock(vaultKey)
                    } else {
                        firstPin = null; pin = ""
                        status = "Could not set up the vault. Choose a 4-digit PIN"
                    }
                }
            } else {
                firstPin = null; pin = ""
                status = "PINs do not match. Choose a 4-digit PIN"
            }
            return
        }
        verifying = true
        scope.launch {
            val vaultKey = withContext(Dispatchers.Default) { tryUnlockVault(context, value) }
            verifying = false
            if (vaultKey != null) {
                finishUnlock(vaultKey)
            } else {
                pin = ""
                status = "Wrong PIN. Try again"
            }
        }
    }

    fun press(digit: String) {
        if (unlocking || verifying) return
        if (digit == "back") {
            pin = pin.dropLast(1)
            return
        }
        val maxLength = when {
            !hasPin -> 4
            knownLength > 0 -> knownLength
            else -> 8
        }
        if (pin.length >= maxLength) return
        pin += digit
        // Auto-check at the known length (4 for new PINs, as in the UI file);
        // legacy longer PINs check on each digit from 4 up. That per-digit
        // check only works for a legacy hash vault; a wrapped vault uses the
        // known length or the Unlock button below.
        if (pin.length == maxLength || (hasPin && knownLength == 0 && pin.length >= 4 &&
                !prefs.contains("wrapped_vmk") &&
                vaultPinHash(pin, prefs.getString("pin_salt", "").orEmpty()) ==
                prefs.getString("pin_hash", ""))
        ) {
            checkPin(pin)
        }
    }

    val lockBg by animateColorAsState(
        if (unlocking) TcGreen else TcDarkCard,
        tween(if (animationsEnabled) 380 else 0, easing = TcEase), label = "vaultLockBg"
    )
    val ringScale by animateFloatAsState(
        if (unlocking) 1.22f else 0.92f,
        tween(if (animationsEnabled) 580 else 0, easing = TcEase), label = "vaultLockRing"
    )

    AnimatedVisibility(
        visible = true,
        enter = if (animationsEnabled) {
            slideInVertically(tween(520, easing = TcSpringEasing)) { it / 3 } +
                fadeIn(tween(520, easing = TcSpringEasing))
        } else fadeIn(tween(0))
    ) {
        Box(
            Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 40.dp),
            contentAlignment = Alignment.Center
        ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(30.dp))
                .background(TcCardNow).verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(70.dp)
                        .graphicsLayer { scaleX = ringScale; scaleY = ringScale }
                        .border(
                            2.dp,
                            TcGreen.copy(alpha = if (unlocking) 0.55f else 0f),
                            RoundedCornerShape(24.dp)
                        )
                )
                Box(
                    Modifier.size(56.dp).clip(RoundedCornerShape(19.dp)).background(lockBg),
                    contentAlignment = Alignment.Center
                ) {
                    val unlockAlpha by animateFloatAsState(
                        if (unlocking) 1f else 0f,
                        tween(if (animationsEnabled) 380 else 0, easing = TcSpringEasing),
                        label = "vaultLockIcon"
                    )
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Lock, null, tint = Color.White,
                            modifier = Modifier.size(27.dp).graphicsLayer {
                                alpha = 1f - unlockAlpha
                                rotationZ = unlockAlpha * 14f
                                val sc = 1f - unlockAlpha * 0.28f
                                scaleX = sc; scaleY = sc
                            }
                        )
                        Icon(
                            Icons.Default.LockOpen, null, tint = Color.White,
                            modifier = Modifier.size(27.dp).graphicsLayer {
                                alpha = unlockAlpha
                                rotationZ = (1f - unlockAlpha) * -16f
                                val sc = 0.72f + unlockAlpha * 0.28f
                                scaleX = sc; scaleY = sc
                            }
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("Private Vault", fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = TcInkNow)
            Spacer(Modifier.height(6.dp))
            Text(
                status,
                color = if (unlocking) Color(0xFF0D7A4B) else TcMutedNow,
                fontSize = 14.sp,
                fontWeight = if (unlocking) FontWeight.Bold else FontWeight.Normal,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val dots = maxOf(4, pin.length)
                repeat(dots) { index ->
                    val full = index < pin.length
                    val dotScale by animateFloatAsState(
                        if (full) 1.12f else 1f,
                        tween(if (animationsEnabled) 180 else 0, easing = TcEase),
                        label = "vaultPinDot"
                    )
                    Box(
                        Modifier.size(13.dp)
                            .graphicsLayer { scaleX = dotScale; scaleY = dotScale }
                            .clip(CircleShape)
                            .background(
                                when {
                                    full && unlocking -> TcGreen
                                    full -> TcInkNow
                                    else -> Color.Transparent
                                }
                            )
                            .border(
                                2.dp,
                                if (full) Color.Transparent else Color(0xFF9FB0C2),
                                CircleShape
                            )
                    )
                }
            }
            Spacer(Modifier.height(22.dp))
            val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "back")
            keys.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { key ->
                        if (key.isEmpty()) {
                            Spacer(Modifier.size(60.dp))
                        } else {
                            Box(
                                Modifier.size(60.dp).clip(CircleShape)
                                    .background(TcPaleNow)
                                    .border(1.dp, TcDividerNow, CircleShape)
                                    .pressScaleClick(enabled = !unlocking, onClick = { press(key) }),
                                contentAlignment = Alignment.Center
                            ) {
                                if (key == "back") {
                                    Icon(
                                        Icons.Default.Backspace, "Delete digit",
                                        tint = TcInkNow, modifier = Modifier.size(24.dp)
                                    )
                                } else {
                                    Text(key, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = TcInkNow)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            if (hasPin && knownLength == 0 && pin.length >= 4 && !unlocking && !verifying) {
                TextButton(onClick = { checkPin(pin) }) { Text("Unlock") }
            }
            TextButton(onClick = onCancel, enabled = !unlocking) { Text("Cancel") }
        }
        }
    }
}

/** Fade-up stagger after unlock (UI file: 420ms, delays 170/240/310/360ms). */
@Composable
private fun VaultStagger(
    index: Int, delayMs: Long? = null, content: @Composable () -> Unit
) {
    val animationsEnabled = LocalTcAnimationsEnabled.current
    var shown by remember { mutableStateOf(!animationsEnabled) }
    LaunchedEffect(Unit) {
        if (animationsEnabled) {
            delay(
                delayMs ?: when (index) {
                    0 -> 170L; 1 -> 240L; 2 -> 310L; else -> 360L
                }
            )
            shown = true
        }
    }
    val alpha by animateFloatAsState(
        if (shown) 1f else 0f,
        tween(if (animationsEnabled) 420 else 0, easing = TcEase),
        label = "vaultStagger"
    )
    val risePx = with(androidx.compose.ui.platform.LocalDensity.current) { 14.dp.toPx() }
    Box(Modifier.graphicsLayer {
        this.alpha = alpha; translationY = (1f - alpha) * risePx
    }) {
        content()
    }
}

@Composable
private fun VaultScreen(
    vaultKey: ByteArray, onClose: () -> Unit,
    onOpenVaultSettings: (() -> Unit)? = null
) {
    // System Back locks the vault and returns to where it was opened
    // from (Home or Settings), as in the HTML lock flow.
    BackHandler { onClose() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vaultDir = remember { File(context.filesDir, "vault").apply { mkdirs() } }
    var entries by remember { mutableStateOf<List<VaultEntry>>(emptyList()) }
    var pendingDelete by remember { mutableStateOf<VaultEntry?>(null) }
    var disposed by remember { mutableStateOf(false) }

    // Each operation uses its own copy of the key, wiped when it finishes,
    // so locking (which wipes the held key) mid-operation cannot corrupt a
    // file being encrypted or decrypted.
    suspend fun <T> withKeyCopy(block: suspend (ByteArray) -> T): T {
        val keyCopy = vaultKey.copyOf()
        try {
            return block(keyCopy)
        } finally {
            VaultCrypto.wipe(keyCopy)
        }
    }

    // On entry: wipe any decrypted cache left by an earlier session, migrate
    // plaintext files to encrypted ones, then list. On exit (lock, back or
    // leaving the screen): wipe the decrypted viewing cache.
    LaunchedEffect(Unit) {
        val (loaded, failures) = withKeyCopy { key ->
            withContext(Dispatchers.IO) {
                wipeVaultOpenCache(context)
                loadVaultEntries(context, vaultDir, key)
            }
        }
        entries = loaded
        if (failures > 0) {
            Toast.makeText(
                context, "Some vault files could not be encrypted yet.", Toast.LENGTH_SHORT
            ).show()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            disposed = true
            val appContext = context.applicationContext
            Thread { wipeVaultOpenCache(appContext) }.start()
        }
    }

    fun openEntry(entry: VaultEntry) {
        scope.launch {
            val opened = withKeyCopy { key ->
                withContext(Dispatchers.IO) {
                try {
                    val dir = File(
                        File(context.cacheDir, "vault_open"), UUID.randomUUID().toString()
                    ).apply { mkdirs() }
                    val destination = File(dir, vaultCacheFileName(entry.displayName))
                    if (entry.encrypted) {
                        VaultCrypto.decryptToFile(entry.file, destination, key)
                    } else {
                        // Plaintext leftover that could not be migrated yet:
                        // view it from cache the same way, never in place.
                        entry.file.inputStream().buffered().use { input ->
                            destination.outputStream().buffered().use { output ->
                                input.copyTo(output)
                            }
                        }
                    }
                    destination
                } catch (_: Exception) {
                    null
                }
                }
            }
            if (disposed) {
                // Locked while decrypting: do not open the viewer, and make
                // sure the decrypted copy is wiped.
                withContext(Dispatchers.IO) { wipeVaultOpenCache(context) }
                return@launch
            }
            if (opened == null) {
                Toast.makeText(context, "Could not open this file.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            try {
                val uri = FileProvider.getUriForFile(
                    context, context.packageName + ".fileprovider", opened
                )
                val extension = entry.displayName.substringAfterLast('.', "").lowercase()
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "*/*"
                context.startActivity(
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
            } catch (_: Exception) {
                Toast.makeText(context, "No app found to open this file.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val addPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                var added = 0
                val knownNames = entries.map { it.displayName }.toMutableSet()
                withKeyCopy { key ->
                withContext(Dispatchers.IO) {
                    uris.forEach { uri ->
                        var temp: File? = null
                        try {
                            val name = context.contentResolver.query(
                                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
                            )?.use { cursor ->
                                if (cursor.moveToFirst()) cursor.getString(0) else null
                            }?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                                ?: "vault_file_${System.currentTimeMillis()}"
                            var uniqueName = name
                            var counter = 1
                            while (uniqueName in knownNames) {
                                val base = name.substringBeforeLast('.', name)
                                val ext = name.substringAfterLast('.', "")
                                uniqueName =
                                    if (ext.isBlank()) "${base}_$counter" else "${base}_$counter.$ext"
                                counter++
                            }
                            knownNames.add(uniqueName)
                            val id = UUID.randomUUID().toString()
                            val tempFile =
                                File(vaultDir, "$id.${VaultCrypto.ENCRYPTED_EXTENSION}.tmp")
                            temp = tempFile
                            val destination =
                                File(vaultDir, "$id.${VaultCrypto.ENCRYPTED_EXTENSION}")
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                tempFile.outputStream().buffered().use { output ->
                                    VaultCrypto.encryptStream(input, output, key, uniqueName)
                                }
                            } ?: error("Could not read file")
                            check(tempFile.renameTo(destination)) { "Could not save vault file" }
                            added++
                        } catch (_: Exception) {
                            temp?.delete()
                        }
                    }
                }
                entries = withContext(Dispatchers.IO) {
                    loadVaultEntries(context, vaultDir, key).first
                }
                }
                Toast.makeText(
                    context,
                    if (added > 0) "Added to Private Vault"
                    else "No files could be added to the vault",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 184.dp)) {
        VaultStagger(0, 0L) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Lock vault", onClose)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("Private Vault", size = 27)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(TcGreen))
                    Spacer(Modifier.width(6.dp))
                    Text("Unlocked · AES-256 encrypted", color = TcMutedNow, fontSize = 13.sp)
                }
            }
            if (onOpenVaultSettings != null) {
                BlackCircleButton(Icons.Default.Tune, "Vault settings", onOpenVaultSettings)
            } else {
                BlackCircleButton(Icons.Default.Lock, "Lock now", onClose)
            }
        }
        }
        // Equal Add / Lock now pills, as in the UI file
        VaultStagger(0, 70L) {
        Row(horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Box(
                Modifier.weight(1f).height(52.dp).clip(CircleShape).background(TcSelectedNow)
                    .pressScaleClick(onClick = { addPicker.launch(arrayOf("*/*")) }),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.PlaylistAdd, null, tint = TcSelectedFgNow, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Add to vault", color = TcSelectedFgNow, fontWeight = FontWeight.SemiBold)
                }
            }
            Box(
                Modifier.weight(1f).height(52.dp).clip(CircleShape).background(TcCardNow)
                    .border(1.5.dp, Color(0xFFD5DDE6), CircleShape)
                    .pressScaleClick(onClick = onClose),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Lock, null, tint = TcInkNow, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Lock now", color = TcInkNow, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        }
        VaultStagger(0, 130L) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Vault files", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp,
                modifier = Modifier.weight(1f)
            )
            Text("${entries.size}", color = TcMutedNow, fontSize = 16.sp)
        }
        }
        if (entries.isEmpty()) {
            EmptyState(
                Icons.Default.Lock, "Vault is empty",
                "Add files and only your PIN opens them."
            )
            Row(Modifier.padding(top = 14.dp)) {
                Icon(Icons.Default.Shield, null, tint = TcMutedNow, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    "Vault files are encrypted on this phone. Only your PIN opens them.",
                    color = TcMutedNow, fontSize = 15.5.sp, lineHeight = 22.sp
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                itemsIndexed(
                    entries,
                    key = { _, entry -> entry.file.absolutePath }
                ) { position, entry ->
                    VaultStagger(position) {
                    WhiteCard(Modifier.fillMaxWidth(), onClick = { openEntry(entry) }) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FileTypeBadge(entry.displayName, false)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.displayName, maxLines = 1,
                                    fontWeight = FontWeight.Medium, fontSize = 17.sp
                                )
                                val ext = entry.displayName
                                    .substringAfterLast('.', "").uppercase()
                                Text(
                                    (if (ext.isNotBlank()) "$ext · " else "") +
                                        tcFormatSize(entry.sizeBytes) +
                                        if (entry.encrypted) " · encrypted" else "",
                                    color = TcMutedNow, fontSize = 14.sp
                                )
                            }
                            Icon(
                                Icons.Default.Lock, null, tint = TcMutedNow,
                                modifier = Modifier.size(19.dp)
                            )
                            Box {
                                var rowMenuOpen by remember { mutableStateOf(false) }
                                IconButton(onClick = { rowMenuOpen = true }) {
                                    Icon(Icons.Default.MoreVert, "Vault file options", tint = TcMutedNow)
                                }
                                DropdownMenu(
                                    expanded = rowMenuOpen,
                                    onDismissRequest = { rowMenuOpen = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Open preview") },
                                        onClick = { rowMenuOpen = false; openEntry(entry) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Remove from vault") },
                                        onClick = {
                                            rowMenuOpen = false
                                            pendingDelete = entry
                                        }
                                    )
                                }
                            }
                        }
                    }
                    }
                }
                item {
                    Row(Modifier.padding(top = 14.dp)) {
                        Icon(Icons.Default.Shield, null, tint = TcMutedNow, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Vault files are encrypted on this phone. Only your PIN opens them.",
                            color = TcMutedNow, fontSize = 15.5.sp, lineHeight = 22.sp
                        )
                    }
                }
            }
        }
    }
    pendingDelete?.let { entry ->
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCardNow,
            onDismissRequest = { pendingDelete = null },
            title = { Text("Remove from vault?") },
            text = { Text("\"${entry.displayName}\" will be deleted from the vault on this device.") },
            confirmButton = {
                TextButton(onClick = {
                    if (entry.file.delete()) entries = entries - entry
                    pendingDelete = null
                }) { Text("Remove", color = Color(0xFFB3261E)) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
        )
    }
}

/**
 * Vault settings screen, as in the HTML vaultsettings screen: back,
 * Private Vault title with "PIN, recovery key and auto-lock", one
 * card with Open vault / Change PIN / Recovery key / Auto-lock /
 * Opening animation rows, and the recovery footer.
 *
 * Change PIN is real: the current PIN unwraps the vault key and the
 * same key is re-wrapped under the new PIN (files untouched).
 * Auto-lock is real: the chosen minutes are stored and enforced
 * while the vault is open. Recovery key has no backing system yet,
 * so its row says so honestly instead of pretending a key exists.
 *
 * MainActivity integration: add a "VaultSettings" route; back goes
 * to Settings (HTML behaviour even when entered from the vault),
 * onOpenVault opens the vault intro/PIN flow, and the vault sliders
 * button (onOpenVaultSettings) routes here.
 */
@Composable
fun VaultSettingsScreen(
    onBack: () -> Unit,
    onOpenVault: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showChangePin by remember { mutableStateOf(false) }
    var showRecovery by remember { mutableStateOf(false) }
    var showAutoLock by remember { mutableStateOf(false) }
    var autoLockMinutes by remember {
        mutableIntStateOf(vaultPrefs(context).getInt("auto_lock_minutes", 1))
    }
    val autoLockLabel = when (autoLockMinutes) {
        0 -> "Never"
        1 -> "After 1 minute"
        else -> "After $autoLockMinutes minutes"
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(bottom = 184.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("Private Vault", size = 27)
                Text(
                    "PIN, recovery key and auto-lock",
                    color = TcMutedNow, fontSize = 13.5.sp
                )
            }
        }
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                VaultSettingsRow(
                    Icons.Default.Lock, "Open vault",
                    "Enter your PIN to see vault files", onOpenVault
                )
                HorizontalDivider(color = TcDividerNow)
                VaultSettingsRow(
                    Icons.Default.Tune, "Change PIN",
                    "4-digit vault PIN", { showChangePin = true }
                )
                HorizontalDivider(color = TcDividerNow)
                VaultSettingsRow(
                    Icons.Default.Key, "Recovery key",
                    "Use it if you forget your PIN", { showRecovery = true }
                )
                HorizontalDivider(color = TcDividerNow)
                VaultSettingsRow(
                    Icons.Default.DarkMode, "Auto-lock",
                    autoLockLabel, { showAutoLock = true }
                )
                HorizontalDivider(color = TcDividerNow)
                VaultSettingsRow(
                    Icons.Default.AutoAwesome, "Opening animation",
                    "Replay the first-open vault intro",
                    {
                        vaultPrefs(context).edit()
                            .putBoolean("intro_seen", false).apply()
                        onOpenVault()
                    }
                )
            }
        }
        Text(
            "If both the PIN and recovery key are lost, vault files " +
                "cannot be recovered, not even by TeleCloud.",
            color = TcMutedNow, fontSize = 15.5.sp, lineHeight = 22.sp,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 16.dp)
        )
    }

    if (showRecovery) {
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCardNow,
            onDismissRequest = { showRecovery = false },
            title = { Text("Recovery key") },
            text = {
                Text(
                    "A recovery key is not set up yet, so there is no " +
                        "key to show. Your PIN is the only way to open " +
                        "the vault. Keep it safe."
                )
            },
            confirmButton = {
                TextButton(onClick = { showRecovery = false }) { Text("OK") }
            }
        )
    }

    if (showAutoLock) {
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCardNow,
            onDismissRequest = { showAutoLock = false },
            title = { Text("Auto-lock") },
            text = {
                Column {
                    listOf(1, 5, 15, 0).forEach { minutes ->
                        Row(
                            Modifier.fillMaxWidth()
                                .pressScaleClick(onClick = {
                                    autoLockMinutes = minutes
                                    vaultPrefs(context).edit()
                                        .putInt("auto_lock_minutes", minutes)
                                        .apply()
                                    showAutoLock = false
                                })
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = autoLockMinutes == minutes,
                                onClick = null
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                when (minutes) {
                                    0 -> "Never"
                                    1 -> "After 1 minute"
                                    else -> "After $minutes minutes"
                                },
                                fontSize = 16.sp
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showAutoLock = false }) { Text("Cancel") }
            }
        )
    }

    if (showChangePin) {
        var currentPin by remember { mutableStateOf("") }
        var newPin by remember { mutableStateOf("") }
        var confirmPin by remember { mutableStateOf("") }
        var changeError by remember { mutableStateOf("") }
        var changing by remember { mutableStateOf(false) }
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCardNow,
            onDismissRequest = { if (!changing) showChangePin = false },
            title = { Text("Change PIN") },
            text = {
                Column {
                    Text(
                        "Enter your current PIN, then choose a new 4-digit PIN.",
                        color = TcMutedNow, fontSize = 14.sp
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = currentPin,
                        onValueChange = { currentPin = it.filter { c -> c.isDigit() }.take(8) },
                        label = { Text("Current PIN") },
                        singleLine = true,
                        visualTransformation =
                            androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = newPin,
                        onValueChange = { newPin = it.filter { c -> c.isDigit() }.take(4) },
                        label = { Text("New PIN") },
                        singleLine = true,
                        visualTransformation =
                            androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = confirmPin,
                        onValueChange = { confirmPin = it.filter { c -> c.isDigit() }.take(4) },
                        label = { Text("Confirm new PIN") },
                        singleLine = true,
                        visualTransformation =
                            androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (changeError.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(changeError, color = Color(0xFFB3261E), fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !changing && currentPin.isNotBlank() &&
                        newPin.length == 4 && confirmPin.length == 4,
                    onClick = {
                        if (newPin != confirmPin) {
                            changeError = "New PINs do not match."
                            return@TextButton
                        }
                        changing = true
                        changeError = ""
                        scope.launch {
                            val changed = withContext(Dispatchers.Default) {
                                changeVaultPin(context, currentPin, newPin)
                            }
                            changing = false
                            if (changed) {
                                showChangePin = false
                                Toast.makeText(
                                    context, "Vault PIN changed", Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                changeError =
                                    "Current PIN is wrong, or the vault is not set up yet."
                            }
                        }
                    }
                ) { Text(if (changing) "Changing" else "Change PIN") }
            },
            dismissButton = {
                TextButton(
                    onClick = { showChangePin = false }, enabled = !changing
                ) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun VaultSettingsRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().pressScaleClick(onClick = onClick)
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).background(TcPaleNow),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = TcInkNow, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Text(subtitle, color = TcMutedNow, fontSize = 14.sp)
        }
        Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
    }
}

/**
 * Changes the vault PIN: verifies the current PIN by unwrapping the
 * vault key, then re-wraps the same key under the new PIN with a
 * fresh salt. Vault files are untouched. A legacy hash-only vault is
 * upgraded to a wrapped key first. Call off the main thread.
 */
private fun changeVaultPin(context: Context, currentPin: String, newPin: String): Boolean {
    val prefs = vaultPrefs(context)
    val vaultKey = tryUnlockVault(context, currentPin) ?: return false
    try {
        val salt = VaultCrypto.newSalt()
        val newPinChars = newPin.toCharArray()
        try {
            val wrapped = VaultCrypto.wrapVaultKey(vaultKey, newPinChars, salt)
            return prefs.edit()
                .putString("kdf_salt", VaultCrypto.encodeBase64(salt))
                .putInt("kdf_iterations", VaultCrypto.PBKDF2_ITERATIONS)
                .putString("wrapped_vmk", VaultCrypto.encodeBase64(wrapped))
                .putInt("pin_length", newPin.length)
                .commit()
        } finally {
            newPinChars.fill('\u0000')
        }
    } catch (_: Exception) {
        return false
    } finally {
        VaultCrypto.wipe(vaultKey)
    }
}
