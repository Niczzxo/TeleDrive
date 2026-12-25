package app.telecloud.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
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
    val telegramChatId: Long? = null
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
                    telegramChatId = item.optLong("telegramChatId", 0L).takeIf { it != 0L }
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
    onUpload: () -> Unit,
    onOpenOverview: () -> Unit,
    onRefresh: () -> Unit = {},
    vaultOpenSignal: Int = 0
) {
    val context = LocalContext.current
    val store = remember { CloudFolderStore(context) }
    var folders by remember { mutableStateOf(store.load()) }
    var currentParentId by remember { mutableStateOf<String?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<TeleCloudFolder?>(null) }
    var deleting by remember { mutableStateOf<TeleCloudFolder?>(null) }
    var moving by remember { mutableStateOf<TeleCloudFolder?>(null) }
    var vaultUnlocked by remember { mutableStateOf(false) }
    var showVaultPin by remember { mutableStateOf(false) }

    LaunchedEffect(vaultOpenSignal) {
        if (vaultOpenSignal > 0) showVaultPin = true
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

    if (vaultUnlocked) {
        VaultScreen(onClose = { vaultUnlocked = false })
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
                                    .pressScaleClick(onClick = onUpload),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.CloudUpload, null, tint = TcInk, modifier = Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Upload", color = TcInk, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            Box(
                                Modifier.weight(0.85f).height(50.dp).clip(CircleShape)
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
                WhiteCard(Modifier.fillMaxWidth(), onClick = { showVaultPin = true }) {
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
                SectionLabel("Auto-sync")
                AutoSyncCard(telegramConnected = telegramConnected, onConnectTelegram = onConnectTelegram)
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
            }
        }
    }

    if (showVaultPin) {
        VaultPinDialog(
            onDismiss = { showVaultPin = false },
            onUnlocked = {
                showVaultPin = false
                vaultUnlocked = true
            }
        )
    }

    if (showCreate) {
        FolderEditDialog(
            title = if (currentFolder == null) "New cloud folder" else "New subfolder",
            initialName = "",
            initialColor = FolderPalette[folders.size % FolderPalette.size],
            confirmLabel = "Create",
            onDismiss = { showCreate = false },
            onConfirm = { name, color ->
                update(
                    folders + TeleCloudFolder(
                        id = UUID.randomUUID().toString(),
                        name = name,
                        colorArgb = color,
                        parentId = currentParentId
                    )
                )
                showCreate = false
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
            onConfirm = { name, color ->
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
            Icon(
                Icons.Default.Folder, null, tint = Color(folder.colorArgb),
                modifier = Modifier.size(40.dp)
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
    onDismiss: () -> Unit,
    onConfirm: (String, Long) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var color by remember { mutableStateOf(initialColor) }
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
                onClick = { onConfirm(name.trim(), color) },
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

@Composable
private fun VaultPinDialog(onDismiss: () -> Unit, onUnlocked: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("telecloud_vault", Context.MODE_PRIVATE) }
    val hasPin = remember { prefs.contains("pin_hash") }
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        shape = RoundedCornerShape(28.dp), containerColor = TcCard,
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Lock, null, tint = TcInk, modifier = Modifier.size(36.dp)) },
        title = { Text(if (hasPin) "Unlock Private Vault" else "Set a Vault PIN") },
        text = {
            Column {
                Text(
                    if (hasPin) "Enter your PIN. Vault files stay in TeleCloud's private storage on this device."
                    else "Choose a PIN for your vault. Files you add are kept in TeleCloud's private storage on this device, behind this PIN.",
                    color = TcMuted, fontSize = 13.sp, lineHeight = 19.sp
                )
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { pin = it.filter(Char::isDigit).take(8); error = null },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword
                    )
                )
                if (!hasPin) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = confirmPin,
                        onValueChange = { confirmPin = it.filter(Char::isDigit).take(8); error = null },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Confirm PIN") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword
                        )
                    )
                }
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = Color(0xFFB3261E), fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (pin.length < 4) {
                    error = "Use at least 4 digits."
                } else if (!hasPin) {
                    if (pin != confirmPin) {
                        error = "PINs do not match."
                    } else {
                        val salt = UUID.randomUUID().toString()
                        prefs.edit()
                            .putString("pin_salt", salt)
                            .putString("pin_hash", vaultPinHash(pin, salt))
                            .apply()
                        onUnlocked()
                    }
                } else {
                    val salt = prefs.getString("pin_salt", "").orEmpty()
                    if (vaultPinHash(pin, salt) == prefs.getString("pin_hash", "")) onUnlocked()
                    else error = "Wrong PIN. Try again."
                }
            }) { Text(if (hasPin) "Unlock" else "Set PIN") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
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
                    Text("PIN protected · on this device", color = TcMuted, fontSize = 13.sp)
                }
            }
            BlackCircleButton(Icons.Default.Add, "Add files", { addPicker.launch(arrayOf("*/*")) })
        }
        if (files.isEmpty()) {
            EmptyState(
                Icons.Default.Lock, "Your vault is empty",
                "Add files and they will be kept in TeleCloud's private storage behind your PIN."
            )
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Button(
                    onClick = { addPicker.launch(arrayOf("*/*")) }, shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = TcInk)
                ) { Text("Add files", color = Color.White) }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                items(files.sortedBy { it.name.lowercase() }, key = { it.absolutePath }) { file ->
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
