package app.telecloud.cloud

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * TeleCloud cloud-folder organisation layer (Phase 1).
 *
 * Folders, colours, subfolders, stars and recents are stored on this device.
 * Telegram private-group sync is a later phase; nothing here claims a folder
 * or file has been uploaded or synced.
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
    0xFF4385F5L, 0xFF34A853L, 0xFFFBBC04L, 0xFFEA4335L,
    0xFF9C27B0L, 0xFF00ACC1L, 0xFFFF7043L, 0xFF5E35B1L
)

private class CloudFolderStore(context: Context) {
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
    onConnectTelegram: () -> Unit,
    onChooseLocalFolder: () -> Unit
) {
    val context = LocalContext.current
    val store = remember { CloudFolderStore(context) }
    var folders by remember { mutableStateOf(store.load()) }
    var currentParentId by remember { mutableStateOf<String?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<TeleCloudFolder?>(null) }
    var deleting by remember { mutableStateOf<TeleCloudFolder?>(null) }
    var moving by remember { mutableStateOf<TeleCloudFolder?>(null) }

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
    val starred = folders.filter { it.starred }.sortedBy { it.name.lowercase() }
    val recent = folders.filter { it.lastOpenedAt > 0L }
        .sortedByDescending { it.lastOpenedAt }.take(5)

    fun openFolder(folder: TeleCloudFolder) {
        update(folders.map {
            if (it.id == folder.id) it.copy(lastOpenedAt = System.currentTimeMillis()) else it
        })
        currentParentId = folder.id
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 124.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (currentFolder != null) {
                IconButton(onClick = { currentParentId = currentFolder.parentId }) {
                    Icon(Icons.Default.ArrowBack, "Back to parent folder")
                }
            }
            Column(Modifier.weight(1f)) {
                Text(currentFolder?.name ?: "TeleCloud", fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(
                    if (currentFolder == null) "Your Telegram cloud drive" else "Subfolders in ${currentFolder.name}",
                    color = Color(0xFF8D8D8B), fontSize = 14.sp, maxLines = 1
                )
            }
            IconButton(onClick = { showCreate = true }) {
                Icon(Icons.Default.CreateNewFolder, "Create folder")
            }
        }

        if (!telegramConnected) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color(0xFFE2EBFF))
                    .clickable { onConnectTelegram() }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Cloud, null, tint = Color(0xFF3478E5))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Connect Telegram", fontWeight = FontWeight.SemiBold)
                    Text("Folders are saved on this device until Telegram sync is connected.", color = Color(0xFF5F6368), fontSize = 12.sp)
                }
                Icon(Icons.Default.ChevronRight, null, tint = Color(0xFF5F6368))
            }
            Spacer(Modifier.height(14.dp))
        }

        LazyColumn(Modifier.fillMaxSize()) {
            if (currentFolder == null && recent.isNotEmpty()) {
                item {
                    Text("Recent", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
                }
                items(recent, key = { "recent-${it.id}" }) { folder ->
                    FolderRow(
                        folder = folder,
                        childCount = folders.count { it.parentId == folder.id },
                        onOpen = { openFolder(folder) },
                        onToggleStar = { update(folders.map { f -> if (f.id == folder.id) f.copy(starred = !f.starred) else f }) },
                        onEdit = { editing = folder },
                        onMove = { moving = folder },
                        onDelete = { deleting = folder }
                    )
                    Spacer(Modifier.height(8.dp))
                }
                item { Spacer(Modifier.height(8.dp)) }
            }

            if (currentFolder == null && starred.isNotEmpty()) {
                item {
                    Text("Starred", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
                }
                items(starred, key = { "starred-${it.id}" }) { folder ->
                    FolderRow(
                        folder = folder,
                        childCount = folders.count { it.parentId == folder.id },
                        onOpen = { openFolder(folder) },
                        onToggleStar = { update(folders.map { f -> if (f.id == folder.id) f.copy(starred = !f.starred) else f }) },
                        onEdit = { editing = folder },
                        onMove = { moving = folder },
                        onDelete = { deleting = folder }
                    )
                    Spacer(Modifier.height(8.dp))
                }
                item { Spacer(Modifier.height(8.dp)) }
            }

            item {
                Text(
                    if (currentFolder == null) "Cloud folders" else "Folders",
                    fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp)
                )
            }

            if (visible.isEmpty()) {
                item {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color.White).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Default.FolderOpen, null, tint = Color(0xFF8D8D8B), modifier = Modifier.size(52.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(
                            if (currentFolder == null) "No cloud folders yet" else "No subfolders here yet",
                            fontWeight = FontWeight.SemiBold
                        )
                        Text("Create a coloured folder to organise your files.", color = Color(0xFF8D8D8B), fontSize = 13.sp)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { showCreate = true }) {
                            Icon(Icons.Default.Add, null)
                            Spacer(Modifier.width(8.dp))
                            Text("New folder")
                        }
                    }
                }
            } else {
                item {
                    val rows = (visible.size + 1) / 2
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.fillMaxWidth().height((rows * 148).dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        userScrollEnabled = false
                    ) {
                        items(visible, key = { it.id }) { folder ->
                            FolderCard(
                                folder = folder,
                                childCount = folders.count { it.parentId == folder.id },
                                onOpen = { openFolder(folder) },
                                onToggleStar = { update(folders.map { f -> if (f.id == folder.id) f.copy(starred = !f.starred) else f }) },
                                onEdit = { editing = folder },
                                onMove = { moving = folder },
                                onDelete = { deleting = folder }
                            )
                        }
                    }
                }
            }

            item {
                Spacer(Modifier.height(16.dp))
                OutlinedButton(onClick = onChooseLocalFolder, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(18.dp)) {
                    Icon(Icons.Default.FolderOpen, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Browse a folder on this device")
                }
            }
        }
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
            onDismissRequest = { moving = null },
            title = { Text("Move \"${folder.name}\"") },
            text = {
                Column {
                    TextButton(onClick = {
                        update(folders.map { if (it.id == folder.id) it.copy(parentId = null) else it })
                        moving = null
                    }) { Text("Top level") }
                    destinations.forEach { destination ->
                        TextButton(onClick = {
                            update(folders.map { if (it.id == folder.id) it.copy(parentId = destination.id) else it })
                            moving = null
                        }) { Text(destination.name) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { moving = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun FolderCard(
    folder: TeleCloudFolder,
    childCount: Int,
    onOpen: () -> Unit,
    onToggleStar: () -> Unit,
    onEdit: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().height(138.dp).clip(RoundedCornerShape(20.dp)).background(Color.White)
            .clickable { onOpen() }.padding(14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).clip(RoundedCornerShape(14.dp))
                    .background(Color(folder.colorArgb).copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Folder, null, tint = Color(folder.colorArgb), modifier = Modifier.size(28.dp))
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onToggleStar, modifier = Modifier.size(36.dp)) {
                Icon(
                    if (folder.starred) Icons.Default.Star else Icons.Default.StarBorder,
                    if (folder.starred) "Unstar folder" else "Star folder",
                    tint = if (folder.starred) Color(0xFFFBBC04) else Color(0xFF8D8D8B),
                    modifier = Modifier.size(20.dp)
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.MoreVert, "Folder options", modifier = Modifier.size(20.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("Rename / colour") }, onClick = { menuOpen = false; onEdit() })
                    DropdownMenuItem(text = { Text("Move") }, onClick = { menuOpen = false; onMove() })
                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menuOpen = false; onDelete() })
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(folder.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(
            if (childCount == 1) "1 subfolder" else "$childCount subfolders",
            color = Color(0xFF8D8D8B), fontSize = 12.sp
        )
    }
}

@Composable
private fun FolderRow(
    folder: TeleCloudFolder,
    childCount: Int,
    onOpen: () -> Unit,
    onToggleStar: () -> Unit,
    onEdit: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White)
            .clickable { onOpen() }.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Folder, null, tint = Color(folder.colorArgb), modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(folder.name, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(
                if (childCount == 1) "1 subfolder" else "$childCount subfolders",
                color = Color(0xFF8D8D8B), fontSize = 12.sp
            )
        }
        IconButton(onClick = onToggleStar) {
            Icon(
                if (folder.starred) Icons.Default.Star else Icons.Default.StarBorder,
                if (folder.starred) "Unstar folder" else "Star folder",
                tint = if (folder.starred) Color(0xFFFBBC04) else Color(0xFF8D8D8B)
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, "Folder options") }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Rename / colour") }, onClick = { menuOpen = false; onEdit() })
                DropdownMenuItem(text = { Text("Move") }, onClick = { menuOpen = false; onMove() })
                DropdownMenuItem(text = { Text("Delete") }, onClick = { menuOpen = false; onDelete() })
            }
        }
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
                                    if (option == color) Modifier.border(3.dp, Color(0xFF080808), CircleShape)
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
