package app.telecloud.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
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
    val category: String = "mixed"
)

private val FolderPalette = listOf(
    0xFF12171BL, 0xFF5A8DFFL, 0xFF34A853L, 0xFFF3B539L,
    0xFFEA4335L, 0xFF9C27B0L, 0xFF00ACC1L, 0xFFFF7043L
)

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
    onVaultClosed: () -> Unit = {}
) {
    val context = LocalContext.current
    val store = remember { CloudFolderStore(context) }
    var folders by remember { mutableStateOf(store.load()) }
    var currentParentId by remember { mutableStateOf<String?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<TeleCloudFolder?>(null) }
    var deleting by remember { mutableStateOf<TeleCloudFolder?>(null) }
    var moving by remember { mutableStateOf<TeleCloudFolder?>(null) }
    // 0 closed, 1 first-opening intro, 2 PIN pad, 3 open. One stage at a
    // time, so repeat taps cannot double-open or flicker the vault.
    var vaultStage by remember { mutableIntStateOf(0) }
    val animationsEnabled = LocalTcAnimationsEnabled.current
    fun openVault() {
        if (vaultStage != 0) return
        val introSeen = context.getSharedPreferences("telecloud_vault", Context.MODE_PRIVATE)
            .getBoolean("intro_seen", false)
        vaultStage = if (!introSeen && animationsEnabled) 1 else 2
    }

    LaunchedEffect(vaultOpenSignal) {
        if (vaultOpenSignal > 0) openVault()
    }

    fun update(next: List<TeleCloudFolder>) {
        folders = next
        store.save(next)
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

    val currentFolder = folders.firstOrNull { it.id == currentParentId }
    val visible = folders.filter { it.parentId == currentParentId }
        .sortedWith(compareByDescending<TeleCloudFolder> { it.starred }.thenBy { it.name.lowercase() })

    fun openFolder(folder: TeleCloudFolder) {
        update(folders.map {
            if (it.id == folder.id) it.copy(lastOpenedAt = System.currentTimeMillis()) else it
        })
        currentParentId = folder.id
    }

    if (vaultStage == 3) {
        VaultScreen(onClose = { vaultStage = 0; onVaultClosed() })
        return
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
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
                        Text(greeting, color = TcMuted, fontSize = 14.sp)
                        HandHeading(
                            if (telegramConnected && accountName.isNotBlank()) accountName else "TeleCloud",
                            size = 30
                        )
                    }
                    Box(contentAlignment = Alignment.TopEnd) {
                        Box(
                            Modifier.size(52.dp).clip(CircleShape).background(TcInk)
                                .pressScaleClick(onClick = onOpenSettings),
                            contentAlignment = Alignment.Center
                        ) {
                            val initial = accountName.trim().firstOrNull()?.uppercase()
                            if (telegramConnected && initial != null) {
                                Text(initial, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                            } else {
                                Icon(Icons.Default.Person, "Settings", tint = Color.White)
                            }
                        }
                        if (telegramConnected) {
                            Box(
                                Modifier.size(14.dp).clip(CircleShape).background(TcGreen)
                                    .border(2.dp, Color.White, CircleShape)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth().clip(CircleShape).background(TcCard)
                        .pressScaleClick(onClick = onSearch).padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Search, null, tint = TcMuted)
                    Spacer(Modifier.width(10.dp))
                    Text("Search files, photos, people", color = TcMuted, fontSize = 15.sp)
                }
                Spacer(Modifier.height(16.dp))
                // Dark connected / not-connected card
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(TcDarkCard)
                        .then(
                            if (telegramConnected) Modifier.pressScaleClick(onClick = onOpenOverview)
                            else Modifier
                        ).padding(20.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(TcCard),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Default.Cloud, null, tint = TcBlue) }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "TeleCloud",
                                    color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp
                                )
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    Modifier.size(9.dp).clip(CircleShape)
                                        .background(if (telegramConnected) TcGreen else TcMuted)
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    if (telegramConnected) "Connected to Telegram" else "Not connected",
                                    color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp, maxLines = 1
                                )
                            }
                            Text(
                                if (telegramConnected)
                                    "$cloudFileCount files loaded · ${folders.size} cloud folders"
                                else
                                    "Connect Telegram to use it as your cloud drive",
                                color = Color.White.copy(alpha = 0.65f), fontSize = 13.sp
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    if (telegramConnected) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                Modifier.weight(1f).height(50.dp).clip(CircleShape).background(TcCard)
                                    .pressScaleClick(onClick = { onUpload(currentFolder) }),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.CloudUpload, null, tint = TcInk, modifier = Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Upload", color = TcInk, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            Box(
                                Modifier.weight(1f).height(50.dp).clip(CircleShape)
                                    .background(TcDarkPill)
                                    .pressScaleClick(onClick = { showCreate = true }),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.CreateNewFolder, null, tint = Color.White, modifier = Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Folder", color = Color.White, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            Box(
                                Modifier.size(50.dp).clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.14f))
                                    .pressScaleClick(onClick = onRefresh),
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
                            Modifier.fillMaxWidth().height(52.dp).clip(CircleShape).background(TcCard)
                                .pressScaleClick(onClick = onConnectTelegram),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Send, null, tint = TcInk, modifier = Modifier.size(19.dp))
                                Spacer(Modifier.width(9.dp))
                                Text("Connect Telegram", color = TcInk, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        } else {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BlackCircleButton(Icons.Default.ArrowBack, "Back", {
                        currentParentId = currentFolder.parentId
                    })
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        HandHeading(currentFolder.name, size = 28)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (telegramConnected) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(TcGreen))
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(
                                if (telegramConnected) accountName.ifBlank { "Telegram connected" }
                                else "Saved on this device",
                                color = TcMuted, fontSize = 13.sp
                            )
                        }
                    }
                    BlackCircleButton(Icons.Default.CreateNewFolder, "New subfolder", { showCreate = true })
                }
                Spacer(Modifier.height(14.dp))
                // Breadcrumb chips
                val chain = mutableListOf<TeleCloudFolder>()
                var cursor: TeleCloudFolder? = currentFolder
                while (cursor != null) {
                    chain.add(0, cursor)
                    cursor = folders.firstOrNull { it.id == cursor.parentId }
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PillChip("Cloud", false) { currentParentId = null }
                    chain.forEachIndexed { index, folder ->
                        Icon(Icons.Default.ChevronRight, null, tint = TcMuted, modifier = Modifier.size(18.dp))
                        PillChip(folder.name, index == chain.lastIndex) {
                            currentParentId = folder.id
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }

        // Folders
        item {
            Row(
                Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (currentFolder == null) "Folders · ${visible.size}" else "Subfolders · ${visible.size}",
                    fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        if (visible.isEmpty() && currentFolder == null) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    NewFolderTile { showCreate = true }
                }
            }
        } else if (visible.isEmpty()) {
            item {
                WhiteCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Default.FolderOpen, null, tint = TcMuted, modifier = Modifier.size(50.dp))
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (currentFolder == null) "No cloud folders yet" else "No subfolders here yet",
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Create a folder to organise your files. Unlimited folders in every colour.",
                            color = TcMuted, fontSize = 13.sp
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = { showCreate = true }, shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(containerColor = TcInk)
                        ) {
                            Icon(Icons.Default.Add, null, tint = Color.White)
                            Spacer(Modifier.width(6.dp))
                            Text("New folder", color = Color.White)
                        }
                    }
                }
            }
        } else if (currentFolder == null) {
            item {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    visible.forEach { folder ->
                        FolderCard(
                            folder = folder,
                            childCount = folders.count { it.parentId == folder.id },
                            modifier = Modifier.width(150.dp),
                            onOpen = { openFolder(folder) },
                            onToggleStar = {
                                update(folders.map { f -> if (f.id == folder.id) f.copy(starred = !f.starred) else f })
                            },
                            onEdit = { editing = folder },
                            onMove = { moving = folder },
                            onDelete = { deleting = folder }
                        )
                    }
                    NewFolderTile { showCreate = true }
                }
            }
        } else {
            item {
                val rows = (visible.size + 1) / 2
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxWidth().height((rows * 150).dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    userScrollEnabled = false
                ) {
                    items(visible, key = { it.id }) { folder ->
                        FolderCard(
                            folder = folder,
                            childCount = folders.count { it.parentId == folder.id },
                            onOpen = { openFolder(folder) },
                            onToggleStar = {
                                update(folders.map { f -> if (f.id == folder.id) f.copy(starred = !f.starred) else f })
                            },
                            onEdit = { editing = folder },
                            onMove = { moving = folder },
                            onDelete = { deleting = folder }
                        )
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
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(54.dp).clip(RoundedCornerShape(16.dp)).background(TcDarkCard),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Default.Lock, null, tint = Color.White, modifier = Modifier.size(27.dp)) }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Private Vault", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(TcGreen))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "PIN protected · kept privately on this device",
                                    color = TcMuted, fontSize = 13.sp
                                )
                            }
                        }
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).background(TcSegmentTrack),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Default.ArrowForward, null, tint = TcInk, modifier = Modifier.size(19.dp)) }
                    }
                }
                SectionLabel("Library")
                WhiteCard(Modifier.fillMaxWidth()) {
                    Column {
                        val libraryRows = listOf(
                            Triple(Icons.Default.PhotoLibrary, "Photos & videos", "Gallery on this device"),
                            Triple(Icons.Default.MusicNote, "Music", "Songs, albums and playlists"),
                            Triple(Icons.Default.People, "People", "Grouped by face, automatically"),
                            Triple(Icons.Default.Star, "Starred", "Your starred folders and files")
                        )
                        libraryRows.forEachIndexed { index, (icon, title, subtitle) ->
                            Box(Modifier.pressScaleClick(onClick = { onOpenLibrary(title) })) {
                                ToolRowContent(icon, title, subtitle) {
                                    Icon(Icons.Default.ChevronRight, null, tint = TcMuted.copy(alpha = 0.55f))
                                }
                            }
                            if (index != libraryRows.lastIndex) {
                                HorizontalDivider(color = TcDivider, modifier = Modifier.padding(start = 82.dp))
                            }
                        }
                    }
                }
                SectionLabel("On this device")
                DeviceCountChips(rootUri = rootUri, onChooseFolder = onChooseLocalFolder)
                Spacer(Modifier.height(16.dp))
                PhoneStorageCard()
                Spacer(Modifier.height(16.dp))
                OutlinedButton(
                    onClick = onChooseLocalFolder,
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = CircleShape
                ) {
                    Icon(Icons.Default.FolderOpen, null, tint = TcInk)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (rootUri == null) "Choose a folder on this device" else "Change device folder",
                        color = TcInk
                    )
                }
                SectionLabel("Auto-sync")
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
                    onUnlocked = { vaultStage = 3 }
                )
            }
        }
    }

    if (showCreate) {
        FolderEditDialog(
            title = if (currentFolder == null) "New cloud folder" else "New subfolder",
            initialName = "",
            initialColor = FolderPalette[folders.size % FolderPalette.size],
            confirmLabel = "Create",
            showTypePicker = true,
            onDismiss = { showCreate = false },
            onConfirm = { name, color, type ->
                val folder = TeleCloudFolder(
                    id = UUID.randomUUID().toString(),
                    name = name,
                    colorArgb = color,
                    parentId = currentParentId,
                    category = type
                )
                update(folders + folder)
                showCreate = false
                if (telegramConnected) {
                    // Each folder becomes its own topic inside its
                    // matching category group.
                    TelegramStorage.get(context).ensureFolderTopic(
                        folder.id, folder.name,
                        StorageRouting.categoryForFolderType(type)
                    ) { result ->
                        val text = when (result) {
                            is StorageResult.Success ->
                                "Topic created for ${folder.name} in its TeleCloud group."
                            is StorageResult.Failure ->
                                "Folder saved. Topic not created yet: ${result.message}"
                        }
                        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                    }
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
            }
        )
    }

    deleting?.let { folder ->
        val childCount = descendantsOf(folder.id).size
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCard,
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
            shape = RoundedCornerShape(28.dp), containerColor = TcCard,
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
                    Modifier.clip(CircleShape).background(TcCard)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(fileKindColor(kind)))
                    Spacer(Modifier.width(7.dp))
                    Text(kind.label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        counts?.get(kind)?.toString() ?: "-",
                        fontSize = 13.sp, color = TcMuted, fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
        if (rootUri == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Choose a device folder below to count files by type.",
                color = TcMuted, fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun PhoneStorageCard() {
    val storage = remember { phoneStorage() }
    WhiteCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("Phone storage", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("${storage.percent}%", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { storage.percent / 100f },
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                color = TcInk, trackColor = TcSegmentTrack
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "${tcFormatSize(storage.used)} of ${tcFormatSize(storage.total)} used",
                color = TcMuted, fontSize = 13.sp
            )
        }
    }
}

@Composable
private fun NewFolderTile(onClick: () -> Unit) {
    Column(
        Modifier.width(150.dp).height(122.dp)
            .clip(RoundedCornerShape(24.dp)).background(TcPale)
            .pressScaleClick(onClick = onClick).padding(14.dp)
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(TcCard),
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Default.Add, null, tint = TcInk, modifier = Modifier.size(22.dp)) }
        Spacer(Modifier.height(12.dp))
        Text("New folder", fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text("Pick any colour", color = TcMuted, fontSize = 12.sp)
    }
}

@Composable
private fun FolderCard(
    folder: TeleCloudFolder,
    childCount: Int,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onToggleStar: () -> Unit,
    onEdit: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(
        modifier.height(122.dp).shadow(5.dp, RoundedCornerShape(24.dp), clip = false)
            .clip(RoundedCornerShape(24.dp)).background(TcCard)
            .pressScaleClick(onClick = onOpen).padding(14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).clip(RoundedCornerShape(15.dp))
                    .background(Color(folder.colorArgb).copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Folder, null, tint = Color(folder.colorArgb),
                    modifier = Modifier.size(28.dp)
                )
            }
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
                    DropdownMenuItem(text = { Text("Move") }, onClick = { menuOpen = false; onMove() })
                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menuOpen = false; onDelete() })
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(folder.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(
            if (childCount == 1) "1 subfolder" else "$childCount subfolders",
            color = TcMuted, fontSize = 12.sp
        )
    }
}

@Composable
private fun FolderEditDialog(
    title: String,
    initialName: String,
    initialColor: Long,
    confirmLabel: String,
    showTypePicker: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (String, Long, String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var color by remember { mutableStateOf(initialColor) }
    var type by remember { mutableStateOf("mixed") }
    AlertDialog(
        shape = RoundedCornerShape(28.dp), containerColor = TcCard,
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(80) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Folder name") },
                    placeholder = { Text("e.g. Photos, Documents") }
                )
                if (showTypePicker) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "Folder type (its topic goes in that group)",
                        fontWeight = FontWeight.SemiBold, fontSize = 14.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            "photos" to "Photos", "videos" to "Videos",
                            "audio" to "Audio", "documents" to "Docs",
                            "mixed" to "Mixed"
                        ).forEach { (value, label) ->
                            val selected = type == value
                            Box(
                                Modifier.clip(CircleShape)
                                    .background(if (selected) TcInk else TcPale)
                                    .clickable { type = value }
                                    .padding(horizontal = 10.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    label, fontSize = 12.sp,
                                    color = if (selected) Color.White else TcInk,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text("Colour", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FolderPalette.forEach { option ->
                        Box(
                            Modifier.size(34.dp).clip(CircleShape).background(Color(option))
                                .then(
                                    if (option == color) Modifier.border(3.dp, TcInk, CircleShape)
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
                onClick = { onConfirm(name.trim(), color, type) },
                enabled = name.isNotBlank()
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

// ---------- Private Vault (PIN-protected, app-private storage) ----------

private fun vaultPinHash(pin: String, salt: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    return digest.digest("$salt:$pin".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

/** First-opening vault intro on a solid background, as in the UI file:
 *  shield stage with pulse rings, staggered pills, title, tap to continue.
 *  Copy stays honest: files are PIN-private on this device, not encrypted. */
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
    Column(
        Modifier.fillMaxSize().background(Color(0xFFEDF1F5))
            .clickable { onDone() }
            .padding(horizontal = 30.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(Modifier.size(172.dp), contentAlignment = Alignment.Center) {
            val ring by animateFloatAsState(
                if (step >= 1) 1.3f else 0.94f, tween(1500), label = "vaultRing"
            )
            Box(
                Modifier.size(158.dp).graphicsLayer { scaleX = ring; scaleY = ring }
                    .border(2.dp, TcGreen.copy(alpha = if (step >= 1) 0f else 0.4f), CircleShape)
            )
            Box(
                Modifier.size(158.dp).clip(CircleShape).background(TcCard)
                    .border(2.dp, Color(0xFFB9C4D0), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Shield, null, tint = TcInk, modifier = Modifier.size(86.dp))
            }
            Box(
                Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 10.dp)
                    .size(44.dp).clip(CircleShape).background(TcGreen),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.Lock, null, tint = Color.White, modifier = Modifier.size(21.dp)) }
        }
        Spacer(Modifier.height(22.dp))
        listOf("PIN protected", "Kept privately on this device", "Only you can open it")
            .forEachIndexed { index, label ->
                AnimatedVisibility(visible = step > index, enter = fadeIn(tween(420))) {
                    Row(
                        Modifier.clip(CircleShape).background(TcCard)
                            .padding(start = 12.dp, end = 22.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(27.dp).clip(CircleShape).background(TcGreen),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(15.dp)) }
                        Spacer(Modifier.width(9.dp))
                        Text(label, fontSize = 16.sp)
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        AnimatedVisibility(visible = step >= 4, enter = fadeIn(tween(420))) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Private Vault", fontSize = 40.sp, fontWeight = FontWeight.Medium, color = TcInk)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Kept privately on this device, only your PIN opens it. Never stored on our servers.",
                    color = TcMuted, fontSize = 16.sp, lineHeight = 23.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
        Spacer(Modifier.height(28.dp))
        AnimatedVisibility(visible = step >= 6, enter = fadeIn(tween(400))) {
            Text("Tap to continue", color = TcMuted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** PIN pad as in the UI file: perfect 66dp circles, 0 in the middle column,
 *  dots, then a green open-lock ring for 580ms before the vault opens. */
@Composable
private fun VaultPinPad(onCancel: () -> Unit, onUnlocked: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("telecloud_vault", Context.MODE_PRIVATE) }
    val hasPin = remember { prefs.contains("pin_hash") }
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

    fun finishUnlock() {
        unlocking = true
        status = "Unlocked"
        scope.launch {
            delay(if (animationsEnabled) 640 else 60)
            onUnlocked()
        }
    }

    fun checkPin(value: String) {
        if (unlocking) return
        if (!hasPin) {
            val first = firstPin
            if (first == null) {
                firstPin = value; pin = ""
                status = "Enter the PIN again to confirm"
            } else if (first == value) {
                val salt = UUID.randomUUID().toString()
                prefs.edit()
                    .putString("pin_salt", salt)
                    .putString("pin_hash", vaultPinHash(value, salt))
                    .putInt("pin_length", value.length)
                    .apply()
                finishUnlock()
            } else {
                firstPin = null; pin = ""
                status = "PINs do not match. Choose a 4-digit PIN"
            }
            return
        }
        val salt = prefs.getString("pin_salt", "").orEmpty()
        if (vaultPinHash(value, salt) == prefs.getString("pin_hash", "")) {
            finishUnlock()
        } else {
            pin = ""
            status = "Wrong PIN. Try again"
        }
    }

    fun press(digit: String) {
        if (unlocking) return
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
        // legacy longer PINs check on each digit from 4 up.
        if (pin.length == maxLength || (hasPin && knownLength == 0 && pin.length >= 4 &&
                vaultPinHash(pin, prefs.getString("pin_salt", "").orEmpty()) ==
                prefs.getString("pin_hash", ""))
        ) {
            checkPin(pin)
        }
    }

    val lockBg by animateColorAsState(
        if (unlocking) TcGreen else TcDarkCard,
        tween(if (animationsEnabled) 380 else 0), label = "vaultLockBg"
    )
    val ringScale by animateFloatAsState(
        if (unlocking) 1.22f else 0.92f,
        tween(if (animationsEnabled) 580 else 0), label = "vaultLockRing"
    )

    AnimatedVisibility(
        visible = true,
        enter = if (animationsEnabled) {
            slideInVertically(tween(520)) { it / 3 } + fadeIn(tween(320))
        } else fadeIn(tween(0))
    ) {
        Column(
            Modifier.fillMaxSize().background(Color(0xFFEDF1F5))
                .padding(horizontal = 24.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(78.dp)
                        .graphicsLayer { scaleX = ringScale; scaleY = ringScale }
                        .border(
                            2.dp,
                            TcGreen.copy(alpha = if (unlocking) 0.55f else 0f),
                            RoundedCornerShape(27.dp)
                        )
                )
                Box(
                    Modifier.size(64.dp).clip(RoundedCornerShape(21.dp)).background(lockBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (unlocking) Icons.Default.LockOpen else Icons.Default.Lock,
                        null, tint = Color.White, modifier = Modifier.size(30.dp)
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("Private Vault", fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = TcInk)
            Spacer(Modifier.height(6.dp))
            Text(
                status,
                color = if (unlocking) Color(0xFF0D7A4B) else TcMuted,
                fontSize = 14.sp,
                fontWeight = if (unlocking) FontWeight.Bold else FontWeight.Normal,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Text(
                "Vault files stay in TeleCloud private storage on this device.",
                color = TcMuted, fontSize = 12.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                val dots = maxOf(4, pin.length)
                repeat(dots) { index ->
                    val full = index < pin.length
                    Box(
                        Modifier.size(15.dp).clip(CircleShape)
                            .background(
                                when {
                                    full && unlocking -> TcGreen
                                    full -> TcInk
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
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    row.forEach { key ->
                        if (key.isEmpty()) {
                            Spacer(Modifier.size(66.dp))
                        } else {
                            Box(
                                Modifier.size(66.dp).clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.65f))
                                    .border(1.dp, Color(0xFFD5DDE6), CircleShape)
                                    .pressScaleClick(enabled = !unlocking, onClick = { press(key) }),
                                contentAlignment = Alignment.Center
                            ) {
                                if (key == "back") {
                                    Icon(
                                        Icons.Default.Backspace, "Delete digit",
                                        tint = TcInk, modifier = Modifier.size(24.dp)
                                    )
                                } else {
                                    Text(key, fontSize = 23.sp, fontWeight = FontWeight.SemiBold, color = TcInk)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            if (hasPin && knownLength == 0 && pin.length >= 4 && !unlocking) {
                TextButton(onClick = { checkPin(pin) }) { Text("Unlock") }
            }
            TextButton(onClick = onCancel, enabled = !unlocking) { Text("Cancel") }
        }
    }
}

/** Fade-up stagger after unlock (UI file: 420ms, delays 170/240/310/360ms). */
@Composable
private fun VaultStagger(index: Int, content: @Composable () -> Unit) {
    val animationsEnabled = LocalTcAnimationsEnabled.current
    var shown by remember { mutableStateOf(!animationsEnabled) }
    LaunchedEffect(Unit) {
        if (animationsEnabled) {
            delay(when (index) { 0 -> 170L; 1 -> 240L; 2 -> 310L; else -> 360L })
            shown = true
        }
    }
    val alpha by animateFloatAsState(
        if (shown) 1f else 0f, tween(if (animationsEnabled) 420 else 0), label = "vaultStagger"
    )
    Box(Modifier.graphicsLayer { this.alpha = alpha; translationY = (1f - alpha) * 24f }) {
        content()
    }
}

@Composable
private fun VaultScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vaultDir = remember { File(context.filesDir, "vault").apply { mkdirs() } }
    var files by remember { mutableStateOf(vaultDir.listFiles()?.toList().orEmpty()) }
    var pendingDelete by remember { mutableStateOf<File?>(null) }

    val addPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                var added = 0
                withContext(Dispatchers.IO) {
                    uris.forEach { uri ->
                        try {
                            val name = context.contentResolver.query(
                                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
                            )?.use { cursor ->
                                if (cursor.moveToFirst()) cursor.getString(0) else null
                            }?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                                ?: "vault_file_${System.currentTimeMillis()}"
                            var destination = File(vaultDir, name)
                            var counter = 1
                            while (destination.exists()) {
                                val base = name.substringBeforeLast('.', name)
                                val ext = name.substringAfterLast('.', "")
                                destination = File(
                                    vaultDir,
                                    if (ext.isBlank()) "${base}_$counter" else "${base}_$counter.$ext"
                                )
                                counter++
                            }
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                destination.outputStream().use { output -> input.copyTo(output) }
                            } ?: error("Could not read file")
                            added++
                        } catch (_: Exception) { }
                    }
                }
                files = vaultDir.listFiles()?.toList().orEmpty()
                Toast.makeText(context, "Added $added files to your vault", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 184.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Close vault", onClose)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("Private Vault", size = 28)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(TcGreen))
                    Spacer(Modifier.width(6.dp))
                    Text("Unlocked · PIN protected on this device", color = TcMuted, fontSize = 13.sp)
                }
            }
            BlackCircleButton(Icons.Default.Lock, "Lock now", onClose)
        }
        // Equal Add / Lock now pills, as in the UI file
        Row(horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Box(
                Modifier.weight(1f).height(52.dp).clip(CircleShape).background(TcInk)
                    .pressScaleClick(onClick = { addPicker.launch(arrayOf("*/*")) }),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Add, null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Add to vault", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
            Box(
                Modifier.weight(1f).height(52.dp).clip(CircleShape).background(TcCard)
                    .border(1.5.dp, Color(0xFFD5DDE6), CircleShape)
                    .pressScaleClick(onClick = onClose),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Lock, null, tint = TcInk, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Lock now", color = TcInk, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        SectionLabel("Vault files · ${files.size}")
        if (files.isEmpty()) {
            EmptyState(
                Icons.Default.Lock, "Your vault is empty",
                "Add files and only your PIN opens them."
            )
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Button(
                    onClick = { addPicker.launch(arrayOf("*/*")) }, shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = TcInk)
                ) { Text("Add files", color = Color.White) }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                items(
                    files.sortedBy { it.name.lowercase() },
                    key = { it.absolutePath }
                ) { file ->
                    val position = files.sortedBy { it.name.lowercase() }.indexOf(file)
                    VaultStagger(position) {
                    WhiteCard(Modifier.fillMaxWidth(), onClick = {
                        try {
                            val uri = FileProvider.getUriForFile(
                                context, context.packageName + ".fileprovider", file
                            )
                            val mime = context.contentResolver.getType(uri) ?: "*/*"
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            )
                        } catch (_: Exception) {
                            Toast.makeText(context, "No app found to open this file.", Toast.LENGTH_SHORT).show()
                        }
                    }) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FileTypeBadge(file.name, false)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(file.name, maxLines = 1, fontWeight = FontWeight.Medium)
                                Text(tcFormatSize(file.length()), color = TcMuted, fontSize = 12.sp)
                            }
                            IconButton(onClick = { pendingDelete = file }) {
                                Icon(Icons.Default.DeleteOutline, "Remove from vault", tint = Color(0xFFB3261E))
                            }
                        }
                    }
                    }
                }
                item {
                    Row(Modifier.padding(top = 14.dp)) {
                        Icon(Icons.Default.Lock, null, tint = TcMuted, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Vault files stay in TeleCloud private storage on this device. Only your PIN opens them.",
                            color = TcMuted, fontSize = 14.sp, lineHeight = 20.sp
                        )
                    }
                }
            }
        }
    }
    pendingDelete?.let { file ->
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCard,
            onDismissRequest = { pendingDelete = null },
            title = { Text("Remove from vault?") },
            text = { Text("\"${file.name}\" will be deleted from the vault on this device.") },
            confirmButton = {
                TextButton(onClick = {
                    file.delete()
                    files = vaultDir.listFiles()?.toList().orEmpty()
                    pendingDelete = null
                }) { Text("Remove", color = Color(0xFFB3261E)) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
        )
    }
}
