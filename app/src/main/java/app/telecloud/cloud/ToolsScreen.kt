package app.telecloud.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ToolEntry(val file: DocumentFile, val relativePath: String) {
    val size: Long get() = file.length().coerceAtLeast(0L)
    val name: String get() = file.name ?: relativePath.substringAfterLast('/')
}

private data class ToolRow(val title: String, val subtitle: String, val icon: ImageVector, val action: String)

data class StorageInfo(val used: Long, val total: Long) {
    val percent: Int get() = if (total > 0) (used * 100 / total).toInt().coerceIn(0, 100) else 0
}

fun phoneStorage(): StorageInfo {
    return try {
        val stat = StatFs(Environment.getDataDirectory().absolutePath)
        val total = stat.totalBytes
        val available = stat.availableBytes
        StorageInfo((total - available).coerceAtLeast(0L), total)
    } catch (_: Exception) {
        StorageInfo(0L, 0L)
    }
}

private fun scanRoot(context: Context, rootUri: Uri?, includeHidden: Boolean): List<ToolEntry> {
    val root = rootUri?.let { DocumentFile.fromTreeUri(context, it) } ?: return emptyList()
    val result = mutableListOf<ToolEntry>()
    fun walk(dir: DocumentFile, prefix: String, depth: Int) {
        if (depth > 14 || result.size > 20000) return
        dir.listFiles().forEach { child ->
            val name = child.name ?: return@forEach
            if (!includeHidden && name.startsWith(".")) return@forEach
            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
            if (child.isDirectory) walk(child, rel, depth + 1)
            else result.add(ToolEntry(child, rel))
        }
    }
    walk(root, "", 0)
    return result
}

private fun sha256Of(context: Context, uri: Uri): String? {
    return try {
        val digest = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        } ?: return null
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) { null }
}

/** App-managed recycle bin: private copies + metadata, kept for 30 days. */
class RecycleBinStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("telecloud_recycle_bin", Context.MODE_PRIVATE)
    val dir: File = File(appContext.filesDir, "recycle_bin").apply { mkdirs() }

    data class Item(
        val storedName: String, val originalName: String, val size: Long,
        val deletedAt: Long, val originalPath: String
    ) {
        val daysLeft: Int
            get() = (30 - ((System.currentTimeMillis() - deletedAt) / 86_400_000L).toInt()).coerceAtLeast(0)
    }

    fun load(): List<Item> {
        val raw = prefs.getString("items", "[]") ?: "[]"
        val fromMeta = try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                val stored = obj.optString("stored", "")
                if (stored.isBlank() || !File(dir, stored).isFile) null else Item(
                    storedName = stored,
                    originalName = obj.optString("name", stored),
                    size = obj.optLong("size", File(dir, stored).length()),
                    deletedAt = obj.optLong("deletedAt", File(dir, stored).lastModified()),
                    originalPath = obj.optString("path", "")
                )
            }
        } catch (_: Exception) { emptyList() }
        val known = fromMeta.map { it.storedName }.toSet()
        val legacy = dir.listFiles().orEmpty()
            .filter { it.isFile && it.name !in known }
            .map { Item(it.name, it.name, it.length(), it.lastModified(), "") }
        return (fromMeta + legacy).sortedByDescending { it.deletedAt }
    }

    private fun save(items: List<Item>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("stored", item.storedName).put("name", item.originalName)
                    .put("size", item.size).put("deletedAt", item.deletedAt)
                    .put("path", item.originalPath)
            )
        }
        prefs.edit().putString("items", array.toString()).apply()
    }

    /** Copies [entry] into the bin, then deletes the original. Returns error or null. */
    fun moveToBin(entry: ToolEntry): String? {
        return try {
            val safeName = entry.name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "file" }
            val storedName = "${System.currentTimeMillis()}_$safeName"
            val saved = File(dir, storedName)
            appContext.contentResolver.openInputStream(entry.file.uri)?.use { input ->
                saved.outputStream().use { output -> input.copyTo(output) }
            } ?: return "Could not read this file."
            if (!entry.file.delete()) {
                saved.delete()
                return "Android could not remove the original file."
            }
            save(load() + Item(storedName, entry.name, saved.length(), System.currentTimeMillis(), entry.relativePath))
            null
        } catch (e: Exception) {
            "Could not move file: ${e.message ?: "unknown error"}"
        }
    }

    fun purgeExpired() {
        val items = load()
        val expired = items.filter { it.daysLeft <= 0 && System.currentTimeMillis() - it.deletedAt > 30L * 86_400_000L }
        expired.forEach { File(dir, it.storedName).delete() }
        if (expired.isNotEmpty()) save(items - expired.toSet())
    }

    fun deleteForever(item: Item) {
        File(dir, item.storedName).delete()
        save(load().filterNot { it.storedName == item.storedName })
    }

    fun removeRecord(item: Item) = save(load().filterNot { it.storedName == item.storedName })
}

@Composable
fun ToolsScreen(
    animationsEnabled: Boolean = true,
    rootUri: Uri?,
    onChooseFolder: () -> Unit,
    telegramConnected: Boolean = false,
    onConnectTelegram: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf<List<ToolEntry>>(emptyList()) }
    var duplicateGroups by remember { mutableStateOf<List<List<ToolEntry>>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var downloadsUri by remember { mutableStateOf<Uri?>(null) }
    var trashRefresh by remember { mutableIntStateOf(0) }
    var progressFraction by remember { mutableStateOf<Float?>(null) }
    val settingsPrefs = remember { context.getSharedPreferences("telecloud_tool_settings", Context.MODE_PRIVATE) }
    var includeHiddenStorage by remember { mutableStateOf(settingsPrefs.getBoolean("include_hidden_storage", false)) }
    var showFullPaths by remember { mutableStateOf(settingsPrefs.getBoolean("show_full_paths", true)) }
    var confirmBeforeDeleting by remember { mutableStateOf(settingsPrefs.getBoolean("confirm_before_deleting", true)) }
    var showHiddenInBrowser by remember { mutableStateOf(settingsPrefs.getBoolean("show_hidden_browser", false)) }
    var useRecycleBin by remember { mutableStateOf(settingsPrefs.getBoolean("use_recycle_bin", true)) }
    val recycleBin = remember { RecycleBinStore(context) }
    val storage = remember(page) { phoneStorage() }

    // Recycle bin switch (Settings): off means deletes are permanent.
    fun deleteToolEntry(entry: ToolEntry): String? =
        if (settingsPrefs.getBoolean("use_recycle_bin", true)) {
            recycleBin.moveToBin(entry)
        } else if (entry.file.delete()) {
            null
        } else {
            "Android could not delete this file."
        }

    fun runScan(label: String, work: suspend () -> Unit) {
        busy = true; busyLabel = label; progressFraction = null
        scope.launch {
            try { work() } catch (e: Exception) {
                status = "Scan failed: ${e.message ?: "unknown error"}"
            }
            busy = false
        }
    }

    val destinationPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { destUri ->
        val zipUri = context.getSharedPreferences("telecloud_tools", Context.MODE_PRIVATE)
            .getString("pending_zip", null)?.let(Uri::parse)
        if (destUri != null && zipUri != null) {
            busy = true; busyLabel = "Extracting archive…"; progressFraction = null
            scope.launch {
                try {
                    val count = withContext(Dispatchers.IO) {
                        context.contentResolver.takePersistableUriPermission(
                            destUri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        )
                        val dest = DocumentFile.fromTreeUri(context, destUri)
                            ?: error("Destination folder is unavailable.")
                        var extracted = 0
                        context.contentResolver.openInputStream(zipUri)?.use { raw ->
                            ZipInputStream(raw).use { zis ->
                                while (true) {
                                    val entry = zis.nextEntry ?: break
                                    val clean = entry.name.replace('\\', '/')
                                    val parts = clean.split('/').filter { it.isNotBlank() && it != "." }
                                    require(!clean.startsWith("/") && parts.none { it == ".." }) {
                                        "Unsafe archive path rejected."
                                    }
                                    if (parts.isNotEmpty()) {
                                        var parent = dest
                                        parts.dropLast(1).forEach { segment ->
                                            parent = parent.findFile(segment)?.takeIf { it.isDirectory }
                                                ?: parent.createDirectory(segment)
                                                ?: error("Could not create folder $segment")
                                        }
                                        if (entry.isDirectory) {
                                            parent.findFile(parts.last()) ?: parent.createDirectory(parts.last())
                                        } else {
                                            val out = parent.createFile("application/octet-stream", parts.last())
                                                ?: error("Could not create ${parts.last()}")
                                            context.contentResolver.openOutputStream(out.uri)?.use { output ->
                                                zis.copyTo(output)
                                            } ?: error("Could not write extracted file.")
                                            extracted++
                                            withContext(Dispatchers.Main) {
                                                busyLabel = "Extracted $extracted files…"
                                            }
                                        }
                                    }
                                    zis.closeEntry()
                                }
                            }
                        } ?: error("Could not read ZIP archive.")
                        extracted
                    }
                    status = "Extracted $count files successfully."
                    Toast.makeText(context, "Extracted $count files", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    status = "Extraction failed: ${e.message ?: "unknown error"}"
                } finally {
                    context.getSharedPreferences("telecloud_tools", Context.MODE_PRIVATE)
                        .edit().remove("pending_zip").apply()
                    busy = false
                }
            }
        }
    }
    val extractPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { zipUri ->
        if (zipUri != null) {
            status = "Choose a destination folder to extract the archive."
            context.getSharedPreferences("telecloud_tools", Context.MODE_PRIVATE)
                .edit().putString("pending_zip", zipUri.toString()).apply()
            destinationPicker.launch(null)
        }
    }
    val createZipPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { outUri ->
        if (outUri != null) {
            busy = true; busyLabel = "Compressing…"; progressFraction = 0f
            scope.launch {
                try {
                    val count = withContext(Dispatchers.IO) {
                        val encoded = context.getSharedPreferences("telecloud_tools", Context.MODE_PRIVATE)
                            .getString("zip_uris", "").orEmpty()
                        val uris = encoded.split("|").filter { it.isNotBlank() }
                            .map { Uri.parse(Uri.decode(it)) }
                        context.contentResolver.openOutputStream(outUri)?.use { raw ->
                            ZipOutputStream(raw).use { zos ->
                                val usedNames = mutableSetOf<String>()
                                uris.forEachIndexed { index, uri ->
                                    var name = displayName(context, uri) ?: "file_${index + 1}"
                                    if (!usedNames.add(name)) {
                                        val base = name.substringBeforeLast('.', name)
                                        val ext = name.substringAfterLast('.', "")
                                        name = if (ext.isBlank()) "${base}_${index + 1}"
                                        else "${base}_${index + 1}.$ext"
                                        usedNames.add(name)
                                    }
                                    withContext(Dispatchers.Main) {
                                        busyLabel = "Compressing ${index + 1} of ${uris.size} files…"
                                        progressFraction = if (uris.isEmpty()) 1f
                                        else index.toFloat() / uris.size.toFloat()
                                    }
                                    zos.putNextEntry(ZipEntry(name))
                                    context.contentResolver.openInputStream(uri)?.use { it.copyTo(zos) }
                                        ?: error("Could not read $name")
                                    zos.closeEntry()
                                }
                            }
                        } ?: error("Could not create ZIP file.")
                        uris.size
                    }
                    progressFraction = 1f
                    status = "Saved archive with $count files."
                    Toast.makeText(context, "Saved archive to the location you chose", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    status = "Compression failed: ${e.message ?: "unknown error"}"
                } finally {
                    context.getSharedPreferences("telecloud_tools", Context.MODE_PRIVATE)
                        .edit().remove("zip_uris").apply()
                    busy = false
                }
            }
        }
    }
    val compressPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            context.getSharedPreferences("telecloud_tools", Context.MODE_PRIVATE).edit()
                .putString("zip_uris", uris.joinToString("|") { Uri.encode(it.toString()) }).apply()
            createZipPicker.launch("telecloud_archive.zip")
        }
    }
    val downloadsPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                downloadsUri = uri
                page = "Downloads"
            } catch (_: Exception) { status = "Could not access that folder." }
        }
    }

    val cleanUpRows = listOf(
        ToolRow("Large files", "Files over 50 MB, biggest first", Icons.Default.InsertDriveFile, "Large files"),
        ToolRow("Duplicates", "Identical copies taking extra space", Icons.Default.ContentCopy, "Duplicates"),
        ToolRow("Recycle bin", "Restore or permanently delete", Icons.Default.Delete, "Recycle bin")
    )
    val fileRows = listOf(
        ToolRow("Downloads", "Open your Downloads folder", Icons.Default.Download, "Downloads"),
        ToolRow("Hidden files", "Dot-files and hidden folders", Icons.Default.VisibilityOff, "Hidden files"),
        ToolRow("Compress", "Zip files into Downloads", Icons.Default.Archive, "Compress"),
        ToolRow("Extract", "Unpack zip, 7z or tar into Downloads", Icons.Default.Unarchive, "Extract"),
        ToolRow("Apps", "Installed apps, info and APK sharing", Icons.Default.Android, "Apps")
    )

    fun openTool(action: String) {
        status = null
        page = action
        when (action) {
            "Large files" -> runScan("Scanning for large files…") {
                entries = withContext(Dispatchers.IO) {
                    scanRoot(context, rootUri, true)
                        .filter { it.size > 50L * 1024L * 1024L }
                        .sortedByDescending { it.size }
                }
            }
            "Duplicates" -> runScan("Scanning files…") {
                val all = withContext(Dispatchers.IO) { scanRoot(context, rootUri, true) }
                val sameSize = all.filter { it.size > 0 }.groupBy { it.size }.values.filter { it.size > 1 }
                val candidates = sameSize.flatten()
                val hashed = mutableListOf<Pair<String, ToolEntry>>()
                candidates.forEachIndexed { i, entry ->
                    withContext(Dispatchers.Main) {
                        busyLabel = "Comparing ${i + 1} of ${candidates.size}"
                        progressFraction = if (candidates.isEmpty()) 1f
                        else (i + 1).toFloat() / candidates.size.toFloat()
                    }
                    val hash = withContext(Dispatchers.IO) { sha256Of(context, entry.file.uri) }
                    if (hash != null) hashed.add("${entry.size}:$hash" to entry)
                }
                duplicateGroups = hashed.groupBy({ it.first }, { it.second })
                    .values.filter { it.size > 1 }
                    .sortedByDescending { group -> group.first().size * (group.size - 1) }
                entries = duplicateGroups.flatten()
            }
            "Hidden files" -> runScan("Scanning for hidden files…") {
                entries = withContext(Dispatchers.IO) {
                    scanRoot(context, rootUri, true)
                        .filter { it.relativePath.split('/').any { part -> part.startsWith(".") } }
                        .sortedBy { it.relativePath.lowercase() }
                }
            }
            "Storage analyzer" -> runScan("Analyzing storage…") {
                entries = withContext(Dispatchers.IO) {
                    scanRoot(context, rootUri, includeHiddenStorage).sortedByDescending { it.size }
                }
            }
            "Downloads" -> if (downloadsUri == null) downloadsPicker.launch(null)
            "Compress" -> compressPicker.launch(arrayOf("*/*"))
            "Extract" -> extractPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
            else -> Unit
        }
    }

    // Back from any Tools sub-screen (Downloads, Large files,
    // Duplicates, Hidden files, Compress, Extract, Apps, Storage
    // analyzer, Recycle bin) returns to the Tools list, one level.
    // Without this, system back falls through to MainActivity tab
    // history and lands on Home.
    BackHandler(enabled = page != null) {
        page = null
        status = null
    }

    AnimatedContent(
        targetState = page,
        transitionSpec = {
            if (animationsEnabled) {
                fadeIn(tween(250)) togetherWith fadeOut(tween(200))
            } else {
                fadeIn(tween(0)) togetherWith fadeOut(tween(0))
            }
        },
        label = "toolsPage"
    ) { currentPage ->
        if (currentPage == null) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp).padding(bottom = 184.dp)
            ) {
                HandHeading("Tools", Modifier.padding(top = 20.dp), size = 27)
                Text("Free up space and manage your files", color = TcMutedNow, fontSize = 13.5.sp)
                Spacer(Modifier.height(16.dp))
                // Dark storage analyzer card
                var analyzerEntered by remember { mutableStateOf(!animationsEnabled) }
                LaunchedEffect(Unit) { analyzerEntered = true }
                val analyzerRise by animateFloatAsState(
                    if (analyzerEntered) 1f else 0f,
                    tween(if (animationsEnabled) 450 else 0, easing = TcEase),
                    label = "analyzerRise"
                )
                Column(
                    Modifier.fillMaxWidth()
                        .graphicsLayer {
                            alpha = analyzerRise
                            translationY = (1f - analyzerRise) * 14f
                        }
                        .clip(RoundedCornerShape(27.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF262C34), Color(0xFF20252B), Color(0xFF1A1F25))
                            )
                        )
                        .pressScaleClick(onClick = { openTool("Storage analyzer") })
                        .padding(18.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(42.dp).clip(CircleShape).background(Color(0xFF2B333D)),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Default.DonutLarge, null, tint = Color.White, modifier = Modifier.size(21.dp)) }
                        Spacer(Modifier.width(15.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Storage analyzer", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.5.sp)
                            Text("See what is using space", color = Color(0xFFA7B4C4), fontSize = 12.5.sp)
                        }
                        Box(
                            Modifier.size(42.dp).clip(CircleShape).background(Color(0xFF2B333D)),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Default.ArrowForward, null, tint = Color.White, modifier = Modifier.size(20.dp)) }
                    }
                    Spacer(Modifier.height(19.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            tcFormatSize(storage.used),
                            color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp
                        )
                        Text(
                            " of ${tcFormatSize(storage.total)} used",
                            color = Color(0xFFA7B4C4), fontSize = 13.5.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "${storage.percent}%", color = Color(0xFFA7B4C4),
                            fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier.fillMaxWidth().height(7.dp).clip(CircleShape)
                            .background(Color(0xFF333D49))
                    ) {
                        Box(
                            Modifier.fillMaxWidth(storage.percent / 100f).fillMaxHeight()
                                .clip(CircleShape)
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(Color.White, Color.White.copy(alpha = 0.82f))
                                    )
                                )
                        )
                    }
                }
                if (busy) {
                    Spacer(Modifier.height(14.dp))
                    WhiteCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(busyLabel.ifBlank { "Working…" }, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Spacer(Modifier.height(8.dp))
                            val fraction = progressFraction
                            if (fraction != null) {
                                LinearProgressIndicator(
                                    progress = { fraction.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(), color = TcInkNow
                                )
                            } else {
                                LinearProgressIndicator(Modifier.fillMaxWidth(), color = TcInkNow)
                            }
                        }
                    }
                }
                ToolsSectionLabel("Clean up")
                ToolCard(cleanUpRows, ::openTool)
                ToolsSectionLabel("Files")
                ToolCard(fileRows, ::openTool)
                if (status != null) {
                    Text(status!!, color = TcGreen, fontSize = 14.sp, modifier = Modifier.padding(12.dp))
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 184.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BlackCircleButton(Icons.Default.ArrowBack, "Back", { page = null; status = null })
                    Spacer(Modifier.width(14.dp))
                    if (currentPage == "Storage analyzer") {
                        Column(Modifier.weight(1f)) {
                            HandHeading("Storage", size = 27)
                            Text(
                                "${tcFormatSize((storage.total - storage.used).coerceAtLeast(0L))} free of ${tcFormatSize(storage.total)}",
                                color = TcMutedNow, fontSize = 13.5.sp
                            )
                        }
                    } else {
                        HandHeading(currentPage, Modifier.weight(1f), size = 27)
                    }
                    if (currentPage in listOf("Large files", "Duplicates", "Hidden files", "Storage analyzer")) {
                        BlackCircleButton(Icons.Default.Refresh, "Rescan", {
                            openTool(currentPage)
                            if (currentPage == "Storage analyzer") {
                                Toast.makeText(
                                    context,
                                    "Storage is up to date · " +
                                        "${tcFormatSize((storage.total - storage.used).coerceAtLeast(0L))} free",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        })
                    }
                }
                if (busy && currentPage !in listOf("Compress", "Extract")) {
                    LoadingState(busyLabel.ifBlank { "Working…" })
                    progressFraction?.let { fraction ->
                        LinearProgressIndicator(
                            progress = { fraction.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(), color = TcInkNow
                        )
                    }
                } else when (currentPage) {
                    "Large files", "Hidden files" -> {
                        if (currentPage == "Hidden files") {
                            WhiteCard(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.Visibility, null, tint = TcInkNow)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("Show hidden files in browser", fontWeight = FontWeight.Medium)
                                        Text("Files and folders starting with a dot", color = TcMutedNow, fontSize = 12.sp)
                                    }
                                    Switch(checked = showHiddenInBrowser, onCheckedChange = {
                                        showHiddenInBrowser = it
                                        settingsPrefs.edit().putBoolean("show_hidden_browser", it).apply()
                                    })
                                }
                            }
                        }
                        EntryList(
                            entries = entries, rootUri = rootUri, showFullPaths = showFullPaths,
                            emptyTitle = if (currentPage == "Large files") "No large files" else "No hidden files",
                            emptySubtitle = if (currentPage == "Large files")
                                "No files over 50 MB were found in the selected folder."
                            else "No dot-files were found in the selected folder.",
                            confirmBeforeDeleting = confirmBeforeDeleting,
                            useRecycleBin = useRecycleBin,
                            onChooseFolder = onChooseFolder,
                            onDelete = { entry ->
                                scope.launch {
                                    val error = withContext(Dispatchers.IO) { deleteToolEntry(entry) }
                                    if (error == null) {
                                        entries = entries.filterNot { it.file.uri == entry.file.uri }
                                        status = if (useRecycleBin) {
                                        "Moved to Recycle bin. It will be kept for 30 days."
                                    } else "Deleted permanently."
                                        trashRefresh++
                                    } else status = error
                                }
                            }
                        )
                    }
                    "Duplicates" -> DuplicatesPage(
                        groups = duplicateGroups, rootUri = rootUri, showFullPaths = showFullPaths,
                        confirmBeforeDeleting = confirmBeforeDeleting,
                        useRecycleBin = useRecycleBin,
                        onChooseFolder = onChooseFolder,
                        onRemove = { toRemove ->
                            scope.launch {
                                var removed = 0
                                var firstError: String? = null
                                withContext(Dispatchers.IO) {
                                    toRemove.forEach { entry ->
                                        val error = deleteToolEntry(entry)
                                        if (error == null) removed++ else if (firstError == null) firstError = error
                                    }
                                }
                                val removedUris = toRemove.map { it.file.uri }.toSet()
                                duplicateGroups = duplicateGroups
                                    .map { group -> group.filterNot { it.file.uri in removedUris } }
                                    .filter { it.size > 1 }
                                status = if (firstError == null) {
                                    if (useRecycleBin) {
                                        "Moved $removed extra ${if (removed == 1) "copy" else "copies"} to Recycle bin."
                                    } else {
                                        "Deleted $removed extra ${if (removed == 1) "copy" else "copies"} permanently."
                                    }
                                } else "Removed $removed copies. $firstError"
                                trashRefresh++
                            }
                        }
                    )
                    "Storage analyzer" -> StorageAnalyzerPage(
                        storage = storage, entries = entries, rootUri = rootUri,
                        onChooseFolder = onChooseFolder,
                        onOpenTool = { openTool(it) }
                    )
                    "Settings" -> SettingsPage(
                        includeHiddenStorage = includeHiddenStorage,
                        onIncludeHiddenStorage = {
                            includeHiddenStorage = it
                            settingsPrefs.edit().putBoolean("include_hidden_storage", it).apply()
                        },
                        showFullPaths = showFullPaths,
                        onShowFullPaths = {
                            showFullPaths = it
                            settingsPrefs.edit().putBoolean("show_full_paths", it).apply()
                        },
                        showHiddenInBrowser = showHiddenInBrowser,
                        onShowHiddenInBrowser = {
                            showHiddenInBrowser = it
                            settingsPrefs.edit().putBoolean("show_hidden_browser", it).apply()
                        },
                        confirmBeforeDeleting = confirmBeforeDeleting,
                        useRecycleBin = useRecycleBin,
                        onUseRecycleBin = {
                            useRecycleBin = it
                            settingsPrefs.edit().putBoolean("use_recycle_bin", it).apply()
                        },
                        onConfirmBeforeDeleting = {
                            confirmBeforeDeleting = it
                            settingsPrefs.edit().putBoolean("confirm_before_deleting", it).apply()
                        },
                        telegramConnected = telegramConnected,
                        onConnectTelegram = onConnectTelegram
                    )
                    "Downloads" -> DownloadsPage(
                        downloadsUri = downloadsUri,
                        onPick = { downloadsPicker.launch(downloadsUri) }
                    )
                    "Compress" -> {
                        if (busy) {
                            WhiteCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(18.dp)) {
                                    Text(busyLabel.ifBlank { "Compressing…" }, fontWeight = FontWeight.SemiBold)
                                    Spacer(Modifier.height(10.dp))
                                    val fraction = progressFraction
                                    if (fraction != null) {
                                        LinearProgressIndicator(
                                            progress = { fraction.coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth(), color = TcInkNow
                                        )
                                    } else LinearProgressIndicator(Modifier.fillMaxWidth(), color = TcInkNow)
                                }
                            }
                        } else {
                            EmptyState(
                                Icons.Default.Archive, "Compress files",
                                "Pick files, then choose where the ZIP archive is saved."
                            )
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Button(
                                    onClick = { compressPicker.launch(arrayOf("*/*")) },
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                                ) { Text("Choose files to compress", color = TcSelectedFgNow) }
                            }
                        }
                    }
                    "Extract" -> {
                        if (busy) LoadingState(busyLabel.ifBlank { "Extracting…" })
                        else {
                            EmptyState(
                                Icons.Default.Unarchive, "Extract an archive",
                                "Choose a ZIP archive, then a destination folder. Unsafe paths inside archives are rejected."
                            )
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Button(
                                    onClick = {
                                        extractPicker.launch(
                                            arrayOf("application/zip", "application/x-zip-compressed", "*/*")
                                        )
                                    },
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                                ) { Text("Choose ZIP archive", color = TcSelectedFgNow) }
                            }
                        }
                    }
                    "Recycle bin" -> RecycleBinPage(
                        rootUri = rootUri, refresh = trashRefresh,
                        recycleBin = recycleBin,
                        confirmBeforeDeleting = confirmBeforeDeleting
                    ) { trashRefresh++ }
                    "Apps" -> InstalledAppsPage()
                }
                if (status != null && !busy) {
                    Text(status!!, color = TcGreen, fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp))
                }
            }
        }
    }
}

@Composable
private fun ToolCard(rows: List<ToolRow>, onClick: (String) -> Unit) {
    val palette = tcCurrentPalette()
    WhiteCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 17.dp, vertical = 4.dp)) {
            rows.forEachIndexed { index, item ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp)
                        .pressScaleClick(pressedScale = 0.985f) { onClick(item.action) }
                        .padding(vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(42.dp).clip(CircleShape)
                            .background(
                                if (palette.dark) Color.White.copy(alpha = 0.08f)
                                else Color(0xFFEEF1F5)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            item.icon, null, tint = palette.ink,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    Spacer(Modifier.width(13.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.title, fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold, color = palette.ink
                        )
                        Text(item.subtitle, fontSize = 12.5.sp, color = palette.muted)
                    }
                    Icon(
                        Icons.Default.ChevronRight, null,
                        tint = TcMutedNow.copy(alpha = 0.55f),
                        modifier = Modifier.size(20.dp)
                    )
                }
                if (index != rows.lastIndex) {
                    HorizontalDivider(
                        color = TcDividerNow,
                        modifier = Modifier.padding(start = 55.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun EntryList(
    entries: List<ToolEntry>,
    rootUri: Uri?,
    showFullPaths: Boolean,
    emptyTitle: String,
    emptySubtitle: String,
    confirmBeforeDeleting: Boolean,
    useRecycleBin: Boolean = true,
    onChooseFolder: () -> Unit,
    onDelete: (ToolEntry) -> Unit
) {
    var pendingDelete by remember { mutableStateOf<ToolEntry?>(null) }
    when {
        rootUri == null -> {
            EmptyState(Icons.Default.FolderOpen, "Choose a folder first", "Pick a folder so TeleCloud can scan its files.")
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Button(
                    onClick = onChooseFolder, shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                ) { Text("Choose folder", color = TcSelectedFgNow) }
            }
        }
        entries.isEmpty() -> EmptyState(Icons.Default.CheckCircle, emptyTitle, emptySubtitle)
        else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
            items(entries, key = { it.file.uri.toString() }) { entry ->
                WhiteCard(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FileTypeBadge(entry.name, false)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(entry.name, maxLines = 1, fontWeight = FontWeight.Medium)
                            Text(
                                if (showFullPaths) "${tcFormatSize(entry.size)} · ${entry.relativePath}"
                                else tcFormatSize(entry.size),
                                color = TcMutedNow, fontSize = 12.sp, maxLines = 2
                            )
                        }
                        IconButton(onClick = {
                            if (confirmBeforeDeleting) pendingDelete = entry else onDelete(entry)
                        }) {
                            Icon(Icons.Default.DeleteOutline, if (useRecycleBin) "Move to Recycle bin" else "Delete permanently", tint = Color(0xFFB3261E))
                        }
                    }
                }
            }
        }
    }
    pendingDelete?.let { entry ->
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { pendingDelete = null },
            title = { TcWindowBackdropBlur(); Text(if (useRecycleBin) "Move to Recycle bin?" else "Delete permanently?") },
            text = {
                Text(
                    if (useRecycleBin) {
                        "\"${entry.name}\" (${tcFormatSize(entry.size)}) will be kept in the Recycle bin for 30 days."
                    } else {
                        "\"${entry.name}\" (${tcFormatSize(entry.size)}) will be deleted permanently. This cannot be undone."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { pendingDelete = null; onDelete(entry) }) {
                    Text("Move", color = Color(0xFFB3261E))
                }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun DuplicatesPage(
    groups: List<List<ToolEntry>>,
    rootUri: Uri?,
    showFullPaths: Boolean,
    confirmBeforeDeleting: Boolean,
    useRecycleBin: Boolean = true,
    onChooseFolder: () -> Unit,
    onRemove: (List<ToolEntry>) -> Unit
) {
    var confirmAll by remember { mutableStateOf(false) }
    var confirmGroup by remember { mutableStateOf<List<ToolEntry>?>(null) }
    val extraCopies = groups.flatMap { it.drop(1) }
    val reclaimable = extraCopies.sumOf { it.size }

    when {
        rootUri == null -> {
            EmptyState(Icons.Default.FolderOpen, "Choose a folder first", "Pick a folder so TeleCloud can compare its files.")
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Button(
                    onClick = onChooseFolder, shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                ) { Text("Choose folder", color = TcSelectedFgNow) }
            }
        }
        groups.isEmpty() -> EmptyState(
            Icons.Default.ContentCopy, "No duplicates found",
            "No identical copies were found in the selected folder."
        )
        else -> Column(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxWidth().clip(CircleShape).background(TcSelectedNow)
                    .pressScaleClick(onClick = {
                        if (confirmBeforeDeleting) confirmAll = true else onRemove(extraCopies)
                    }).padding(horizontal = 20.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Remove all extra copies · ${tcFormatSize(reclaimable)}",
                        color = TcSelectedFgNow, fontWeight = FontWeight.SemiBold, fontSize = 15.sp
                    )
                    Spacer(Modifier.width(10.dp))
                    Box(
                        Modifier.size(30.dp).clip(CircleShape).background(TcCardNow),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Delete, null, tint = TcInkNow, modifier = Modifier.size(17.dp)) }
                }
            }
            Spacer(Modifier.height(14.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
                items(groups, key = { it.first().file.uri.toString() }) { group ->
                    WhiteCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${group.size} copies · ${tcFormatSize(group.first().size)} each",
                                    color = TcMutedNow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    if (confirmBeforeDeleting) confirmGroup = group
                                    else onRemove(group.drop(1))
                                }) { Text("Keep one") }
                            }
                            group.forEachIndexed { index, entry ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FileTypeBadge(entry.name, false, size = 44)
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(entry.name, maxLines = 1, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                        Text(
                                            if (showFullPaths) entry.relativePath else tcFormatSize(entry.size),
                                            color = TcMutedNow, fontSize = 12.sp, maxLines = 1
                                        )
                                    }
                                    if (index == 0) {
                                        Text("Keep", color = TcGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    } else {
                                        IconButton(onClick = { onRemove(listOf(entry)) }) {
                                            Icon(Icons.Default.DeleteOutline, "Remove this copy", tint = Color(0xFFB3261E))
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
    if (confirmAll) {
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { confirmAll = false },
            title = { TcWindowBackdropBlur(); Text("Remove extra copies?") },
            text = {
                Text(
                    if (useRecycleBin) {
                        "${extraCopies.size} extra copies (${tcFormatSize(reclaimable)}) will move to the Recycle bin. One copy of each file is kept."
                    } else {
                        "${extraCopies.size} extra copies (${tcFormatSize(reclaimable)}) will be deleted permanently. One copy of each file is kept."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmAll = false; onRemove(extraCopies) }) {
                    Text("Remove", color = Color(0xFFB3261E))
                }
            },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancel") } }
        )
    }
    confirmGroup?.let { group ->
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { confirmGroup = null },
            title = { TcWindowBackdropBlur(); Text("Keep one copy?") },
            text = {
                Text(
                    if (useRecycleBin) {
                        "${group.size - 1} extra copies will move to the Recycle bin. The first copy is kept."
                    } else {
                        "${group.size - 1} extra copies will be deleted permanently. The first copy is kept."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmGroup = null; onRemove(group.drop(1)) }) {
                    Text("Keep one", color = Color(0xFFB3261E))
                }
            },
            dismissButton = { TextButton(onClick = { confirmGroup = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ToolsSectionLabel(text: String) {
    Text(
        text, color = TcMutedNow, fontSize = 15.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 2.dp, top = 20.dp, bottom = 11.dp)
    )
}

private data class AnalyzerKind(
    val label: String,
    val icon: ImageVector,
    val color: Color,
    val bytes: Long,
    val count: Int,
    val subtitle: String,
    val action: String?
)

/**
 * Storage analyzer per the UI file: light summary card with used line,
 * segmented bar and two-column legend, then By type rows, Largest
 * folders and Free up space. Segment colours and category order are
 * the UI file values; sizes and counts are real device and scan data.
 * System and apps is phone used space minus the scanned folder, so
 * it covers system, apps and unindexed data honestly.
 */
@Composable
private fun StorageAnalyzerPage(
    storage: StorageInfo,
    entries: List<ToolEntry>,
    rootUri: Uri?,
    onChooseFolder: () -> Unit,
    onOpenTool: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val palette = tcCurrentPalette()
    val folderBytes = entries.sumOf { it.size }
    val systemBytes = (storage.used - folderBytes).coerceAtLeast(0L)

    fun kindBytes(kind: FileKind): Pair<Long, Int> {
        val matching = entries.filter { fileKindOf(it.name, false) == kind }
        return matching.sumOf { it.size } to matching.size
    }
    fun analyzerKind(
        label: String, icon: ImageVector, color: Color,
        kind: FileKind, action: String?
    ): AnalyzerKind {
        val (bytes, count) = kindBytes(kind)
        return AnalyzerKind(
            label, icon, color, bytes, count,
            "$count ${if (count == 1) "file" else "files"}", action
        )
    }
    val otherMatching = entries.filter {
        fileKindOf(it.name, false) in listOf(FileKind.Other, FileKind.Folders)
    }
    val kinds = listOf(
        analyzerKind("Videos", Icons.Default.Videocam, Color(0xFF4A4458), FileKind.Videos, null),
        analyzerKind("Archives", Icons.Default.Archive, Color(0xFF8A6D3B), FileKind.Archives, null),
        analyzerKind("Images", Icons.Default.Image, Color(0xFF1F7A5C), FileKind.Images, null),
        analyzerKind("APKs", Icons.Default.Android, Color(0xFF2E6B62), FileKind.Apps, "Apps"),
        analyzerKind("Audio", Icons.Default.MusicNote, Color(0xFFB07A3F), FileKind.Audio, null),
        AnalyzerKind(
            "Other files", Icons.Default.InsertDriveFile, Color(0xFF6B7684),
            otherMatching.sumOf { it.size }, otherMatching.size,
            "${otherMatching.size} ${if (otherMatching.size == 1) "file" else "files"}", null
        ),
        analyzerKind("Documents", Icons.Default.Description, Color(0xFF12171B), FileKind.Docs, null),
        AnalyzerKind(
            "System & apps", Icons.Default.PhoneAndroid, Color(0xFF98A5B3),
            systemBytes, 0, "System, apps and unindexed data", "Apps"
        )
    )

    fun openKind(kind: AnalyzerKind) {
        if (kind.action != null) {
            onOpenTool(kind.action)
        } else {
            Toast.makeText(
                context,
                "${kind.label}: ${tcFormatSize(kind.bytes)} in ${kind.subtitle}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // Light summary card: used line, segmented bar, legend grid.
        Box(
            Modifier.fillMaxWidth()
                .tcGlassSurface(RoundedCornerShape(27.dp), strong = true)
                .padding(17.dp)
        ) {
            Column {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        tcFormatSize(storage.used), fontSize = 21.sp,
                        fontWeight = FontWeight.Bold, color = palette.ink
                    )
                    Text(
                        " used · ${storage.percent}%", fontSize = 13.5.sp,
                        color = palette.muted
                    )
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth().height(10.dp).clip(CircleShape)
                        .background(TcSegmentTrackNow)
                ) {
                    if (storage.used > 0) {
                        kinds.forEach { kind ->
                            if (kind.bytes > 0) {
                                Box(
                                    Modifier.fillMaxHeight()
                                        .weight(
                                            (kind.bytes.toFloat() / storage.used.toFloat())
                                                .coerceAtLeast(0.001f)
                                        )
                                        .background(kind.color)
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(15.dp))
                kinds.chunked(2).forEach { pair ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        pair.forEach { kind ->
                            Row(
                                Modifier.weight(1f)
                                    .pressScaleClick(pressedScale = 0.97f) { openKind(kind) }
                                    .padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier.size(12.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(kind.color)
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    kind.label, fontSize = 13.5.sp, maxLines = 1,
                                    color = palette.ink
                                )
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        if (rootUri == null) {
            EmptyState(
                Icons.Default.FolderOpen, "Choose a folder to analyze",
                "Phone totals above are real. Pick a folder for the by-type and largest-folder breakdown."
            )
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Button(
                    onClick = onChooseFolder, shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                ) { Text("Choose folder", color = TcSelectedFgNow) }
            }
            Spacer(Modifier.height(20.dp))
            return@Column
        }

        ToolsSectionLabel("By type")
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 17.dp, vertical = 4.dp)) {
                kinds.forEachIndexed { index, kind ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp)
                            .pressScaleClick(pressedScale = 0.985f) { openKind(kind) }
                            .padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(42.dp).clip(CircleShape)
                                .background(
                                    if (palette.dark) Color.White.copy(alpha = 0.08f)
                                    else Color(0xFFEEF1F5)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                kind.icon, null,
                                tint = if (palette.dark) Color.White else kind.color,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        Spacer(Modifier.width(13.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                kind.label, fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold, color = palette.ink
                            )
                            Text(
                                kind.subtitle, fontSize = 12.5.sp, color = palette.muted
                            )
                        }
                        Text(
                            tcFormatSize(kind.bytes), fontSize = 14.5.sp,
                            color = palette.muted
                        )
                    }
                    if (index != kinds.lastIndex) {
                        HorizontalDivider(
                            color = TcDividerNow,
                            modifier = Modifier.padding(start = 55.dp)
                        )
                    }
                }
            }
        }

        ToolsSectionLabel("Largest folders")
        val folderSizes = mutableMapOf<String, Long>()
        entries.forEach { entry ->
            val parent = entry.relativePath.substringBeforeLast('/', "")
            if (parent.isNotBlank()) {
                val top = parent.substringBefore('/')
                folderSizes[top] = (folderSizes[top] ?: 0L) + entry.size
            }
        }
        val largestFolders = folderSizes.toList().sortedByDescending { it.second }.take(8)
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 17.dp, vertical = 4.dp)) {
                if (largestFolders.isEmpty()) {
                    Text(
                        "No subfolders with files were found.",
                        color = TcMutedNow, fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
                largestFolders.forEachIndexed { index, (folder, bytes) ->
                    Column(
                        Modifier.fillMaxWidth()
                            .pressScaleClick(pressedScale = 0.985f) {
                                Toast.makeText(
                                    context,
                                    "$folder: ${tcFormatSize(bytes)}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            .padding(vertical = 11.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(42.dp).clip(CircleShape)
                                    .background(
                                        if (palette.dark) Color.White.copy(alpha = 0.08f)
                                        else Color(0xFFEEF1F5)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.Folder, null,
                                    tint = if (palette.dark) Color.White else Color(0xFFB7791F),
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                            Spacer(Modifier.width(13.dp))
                            Text(
                                folder, modifier = Modifier.weight(1f),
                                fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                color = palette.ink, maxLines = 1
                            )
                            Text(
                                tcFormatSize(bytes), fontSize = 14.5.sp,
                                color = palette.muted
                            )
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                Icons.Default.ChevronRight, null,
                                tint = TcMutedNow.copy(alpha = 0.55f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Box(
                            Modifier.padding(start = 55.dp).fillMaxWidth()
                                .height(4.dp).clip(CircleShape)
                                .background(
                                    if (palette.dark) Color.White.copy(alpha = 0.12f)
                                    else Color(0xFFE2E8EE)
                                )
                        ) {
                            val max = largestFolders.first().second
                            Box(
                                Modifier.fillMaxWidth(
                                    if (max > 0) bytes.toFloat() / max.toFloat() else 0f
                                ).fillMaxHeight().clip(CircleShape)
                                    .background(palette.ink)
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                    }
                    if (index != largestFolders.lastIndex) {
                        HorizontalDivider(
                            color = TcDividerNow,
                            modifier = Modifier.padding(start = 55.dp)
                        )
                    }
                }
            }
        }

        ToolsSectionLabel("Largest files")
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 17.dp, vertical = 4.dp)) {
                entries.take(10).forEachIndexed { index, entry ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp)
                            .padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FileTypeBadge(entry.name, false, size = 42)
                        Spacer(Modifier.width(13.dp))
                        Text(
                            entry.name, modifier = Modifier.weight(1f), maxLines = 1,
                            fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                            color = palette.ink
                        )
                        Text(
                            tcFormatSize(entry.size), fontSize = 14.5.sp,
                            color = palette.muted
                        )
                    }
                    if (index != minOf(9, entries.lastIndex)) {
                        HorizontalDivider(
                            color = TcDividerNow,
                            modifier = Modifier.padding(start = 55.dp)
                        )
                    }
                }
                if (entries.isEmpty()) {
                    Text(
                        "No files found.", color = TcMutedNow,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
            }
        }

        ToolsSectionLabel("Free up space")
        ToolCard(
            listOf(
                ToolRow("Large files", "Files over 50 MB, biggest first", Icons.Default.InsertDriveFile, "Large files"),
                ToolRow("Duplicates", "Identical copies taking extra space", Icons.Default.ContentCopy, "Duplicates")
            ),
            onOpenTool
        )
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun SettingsPage(
    includeHiddenStorage: Boolean, onIncludeHiddenStorage: (Boolean) -> Unit,
    showFullPaths: Boolean, onShowFullPaths: (Boolean) -> Unit,
    showHiddenInBrowser: Boolean, onShowHiddenInBrowser: (Boolean) -> Unit,
    confirmBeforeDeleting: Boolean, onConfirmBeforeDeleting: (Boolean) -> Unit,
    useRecycleBin: Boolean = true, onUseRecycleBin: (Boolean) -> Unit = {},
    telegramConnected: Boolean, onConnectTelegram: () -> Unit
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ToolsSectionLabel("Auto-sync")
        AutoSyncCard(telegramConnected = telegramConnected, onConnectTelegram = onConnectTelegram)
        ToolsSectionLabel("File management")
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                SettingToggle(
                    "Show hidden files in browser", "Files and folders starting with a dot",
                    showHiddenInBrowser, onShowHiddenInBrowser
                )
                HorizontalDivider(color = TcDividerNow)
                SettingToggle(
                    "Include hidden files in storage analysis",
                    "Include dot-files when calculating folder usage",
                    includeHiddenStorage, onIncludeHiddenStorage
                )
                HorizontalDivider(color = TcDividerNow)
                SettingToggle(
                    "Show full file paths", "Display the folder path under scan results",
                    showFullPaths, onShowFullPaths
                )
                HorizontalDivider(color = TcDividerNow)
                SettingToggle(
                    "Confirm before deleting", "Ask before moving files to the Recycle bin",
                    confirmBeforeDeleting, onConfirmBeforeDeleting
                )
                HorizontalDivider(color = TcDividerNow)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Use recycle bin", fontWeight = FontWeight.Medium)
                        Text("Deleted files are kept for 30 days", color = TcMutedNow, fontSize = 12.sp)
                    }
                    Switch(checked = useRecycleBin, onCheckedChange = onUseRecycleBin)
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun SettingToggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(subtitle, color = TcMutedNow, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun DownloadsPage(downloadsUri: Uri?, onPick: () -> Unit) {
    val context = LocalContext.current
    val dir = downloadsUri?.let { DocumentFile.fromTreeUri(context, it) }
    if (dir == null) {
        EmptyState(
            Icons.Default.Download, "Downloads folder",
            "Select your Downloads folder once and TeleCloud will browse it here."
        )
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Button(
                onClick = onPick, shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
            ) { Text("Choose Downloads folder", color = TcSelectedFgNow) }
        }
        return
    }
    var files by remember(downloadsUri) { mutableStateOf<List<DocumentFile>?>(null) }
    LaunchedEffect(downloadsUri) {
        files = withContext(Dispatchers.IO) {
            dir.listFiles().toList().sortedWith(
                compareBy<DocumentFile>({ !it.isDirectory }, { it.name?.lowercase().orEmpty() })
            )
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("${files?.size ?: 0} items", color = TcMutedNow, fontSize = 13.sp)
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onPick) { Text("Change folder") }
    }
    when {
        files == null -> LoadingState("Loading Downloads…")
        files!!.isEmpty() -> EmptyState(Icons.Default.Download, "Downloads is empty", "Nothing was found in this folder.")
        else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
            items(files!!, key = { it.uri.toString() }) { file ->
                WhiteCard(Modifier.fillMaxWidth(), onClick = {
                    if (!file.isDirectory) openDocument(context, file.uri, file.type)
                }) {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FileTypeBadge(file.name, file.isDirectory)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(file.name ?: "Unnamed", maxLines = 1, fontWeight = FontWeight.Medium)
                            Text(
                                if (file.isDirectory) "Folder" else tcFormatSize(file.length()),
                                color = TcMutedNow, fontSize = 12.sp
                            )
                        }
                        if (!file.isDirectory) {
                            Icon(Icons.Default.OpenInNew, null, tint = TcMutedNow, modifier = Modifier.size(19.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecycleBinPage(
    rootUri: Uri?,
    refresh: Int,
    recycleBin: RecycleBinStore,
    confirmBeforeDeleting: Boolean,
    onChanged: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember(refresh) { mutableStateOf<List<RecycleBinStore.Item>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<RecycleBinStore.Item?>(null) }
    val dateFormat = remember { SimpleDateFormat("d MMM yyyy", Locale.US) }

    LaunchedEffect(refresh) {
        items = withContext(Dispatchers.IO) {
            recycleBin.purgeExpired()
            recycleBin.load()
        }
    }

    Text(
        "Files deleted in TeleCloud are kept here for 30 days, then removed permanently.",
        color = TcMutedNow, fontSize = 13.sp
    )
    Spacer(Modifier.height(12.dp))
    when {
        items == null -> LoadingState("Loading Recycle bin…")
        items!!.isEmpty() -> EmptyState(
            Icons.Default.DeleteOutline, "Recycle bin is empty",
            "Deleted files will appear here for 30 days."
        )
        else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
            items(items!!, key = { it.storedName }) { item ->
                WhiteCard(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FileTypeBadge(item.originalName, false)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.originalName, maxLines = 1, fontWeight = FontWeight.Medium)
                            Text(
                                "${tcFormatSize(item.size)} · deleted ${dateFormat.format(Date(item.deletedAt))} · ${item.daysLeft} days left",
                                color = TcMutedNow, fontSize = 12.sp, maxLines = 2
                            )
                        }
                        TextButton(onClick = {
                            scope.launch {
                                val restored = withContext(Dispatchers.IO) {
                                    val dest = rootUri?.let { DocumentFile.fromTreeUri(context, it) }
                                    val target = dest?.createFile("application/octet-stream", item.originalName)
                                    if (target != null) {
                                        File(recycleBin.dir, item.storedName).inputStream().use { input ->
                                            context.contentResolver.openOutputStream(target.uri)?.use { output ->
                                                input.copyTo(output)
                                            }
                                        }
                                        File(recycleBin.dir, item.storedName).delete()
                                        recycleBin.removeRecord(item)
                                        true
                                    } else false
                                }
                                message = if (restored) "Restored to the selected folder."
                                else "Choose a writable folder in Files before restoring."
                                if (restored) onChanged()
                            }
                        }) { Text("Restore") }
                        IconButton(onClick = {
                            if (confirmBeforeDeleting) pendingDelete = item
                            else scope.launch {
                                withContext(Dispatchers.IO) { recycleBin.deleteForever(item) }
                                onChanged()
                            }
                        }) {
                            Icon(Icons.Default.DeleteForever, "Delete permanently", tint = Color(0xFFB3261E))
                        }
                    }
                }
            }
        }
    }
    if (message != null) {
        Text(message!!, color = TcGreen, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
    }
    pendingDelete?.let { item ->
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { pendingDelete = null },
            title = { TcWindowBackdropBlur(); Text("Delete permanently?") },
            text = { Text("\"${item.originalName}\" will be removed forever. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch {
                        withContext(Dispatchers.IO) { recycleBin.deleteForever(item) }
                        onChanged()
                    }
                }) { Text("Delete", color = Color(0xFFB3261E)) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
        )
    }
}

private data class InstalledApp(
    val name: String, val packageName: String, val version: String,
    val sizeBytes: Long, val sourceDir: String
)

@Composable
private fun InstalledAppsPage() {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            context.packageManager.queryIntentActivities(intent, 0)
                .distinctBy { it.activityInfo.packageName }
                .map { info ->
                    val pkg = info.activityInfo.packageName
                    val version = try {
                        context.packageManager.getPackageInfo(pkg, 0).versionName ?: "-"
                    } catch (_: Exception) { "-" }
                    val sourceDir = info.activityInfo.applicationInfo.sourceDir.orEmpty()
                    InstalledApp(
                        name = info.loadLabel(context.packageManager).toString(),
                        packageName = pkg,
                        version = version,
                        sizeBytes = try { File(sourceDir).length() } catch (_: Exception) { 0L },
                        sourceDir = sourceDir
                    )
                }
                .sortedBy { it.name.lowercase() }
        }
    }
    when {
        apps == null -> LoadingState("Looking through your apps…")
        apps!!.isEmpty() -> EmptyState(Icons.Default.Android, "No apps found", "Android did not report any launchable apps.")
        else -> {
            Text("${apps!!.size} apps", color = TcMutedNow, fontSize = 13.sp, modifier = Modifier.padding(bottom = 10.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                items(apps!!, key = { it.packageName }) { app ->
                    WhiteCard(Modifier.fillMaxWidth(), onClick = {
                        context.packageManager.getLaunchIntentForPackage(app.packageName)
                            ?.let { context.startActivity(it) }
                    }) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AppIcon(app.packageName)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(app.name, fontWeight = FontWeight.Medium, maxLines = 1)
                                Text(
                                    "v${app.version} · ${tcFormatSize(app.sizeBytes)}",
                                    color = TcMutedNow, fontSize = 12.sp, maxLines = 1
                                )
                            }
                            IconButton(onClick = {
                                try {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.parse("package:${app.packageName}")
                                        )
                                    )
                                } catch (_: Exception) {
                                    Toast.makeText(context, "App info is unavailable.", Toast.LENGTH_SHORT).show()
                                }
                            }) { Icon(Icons.Default.Info, "App info", tint = TcMutedNow) }
                            IconButton(onClick = {
                                try {
                                    val apkUri = FileProvider.getUriForFile(
                                        context, context.packageName + ".fileprovider", File(app.sourceDir)
                                    )
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/vnd.android.package-archive"
                                        putExtra(Intent.EXTRA_STREAM, apkUri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(send, "Share APK"))
                                } catch (_: Exception) {
                                    Toast.makeText(context, "This APK cannot be shared.", Toast.LENGTH_SHORT).show()
                                }
                            }) { Icon(Icons.Default.Share, "Share APK", tint = TcMutedNow) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppIcon(packageName: String) {
    val context = LocalContext.current
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, packageName) {
        value = withContext(Dispatchers.IO) {
            try {
                val drawable = context.packageManager.getApplicationIcon(packageName)
                val bmp = android.graphics.Bitmap.createBitmap(
                    96, 96, android.graphics.Bitmap.Config.ARGB_8888
                )
                val canvas = android.graphics.Canvas(bmp)
                drawable.setBounds(0, 0, canvas.width, canvas.height)
                drawable.draw(canvas)
                bmp.asImageBitmap()
            } catch (_: Exception) { null }
        }
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(bmp, null, modifier = Modifier.size(50.dp).clip(RoundedCornerShape(14.dp)))
    } else {
        Box(
            Modifier.size(50.dp).clip(RoundedCornerShape(14.dp)).background(TcSegmentTrackNow),
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Default.Android, null, tint = TcBlue) }
    }
}

private fun displayName(context: Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }

private fun openDocument(context: Context, uri: Uri, mime: String?) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime ?: "*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    } catch (_: Exception) {
        Toast.makeText(context, "No app found to open this file.", Toast.LENGTH_SHORT).show()
    }
}
