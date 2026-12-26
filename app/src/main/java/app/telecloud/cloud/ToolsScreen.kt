package app.telecloud.cloud

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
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
import androidx.compose.foundation.border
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import com.github.junrar.Archive
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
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


/**
 * Archive formats handled on device with no extra library: ZIP and
 * GZIP from java.util.zip, TAR from the ustar reader/writer below
 * (GNU long-name and pax path entries understood on read).
 * 7z/RAR extract via commons-compress/junrar.
 * app/build.gradle.kts, so extraction of those fails honestly
 * instead of pretending to unpack.
 */
private enum class ArchiveFormat(val label: String, val extension: String) {
    ZIP("ZIP", "zip"), TAR("TAR", "tar"), TAR_GZ("TAR.GZ", "tar.gz"), GZ("GZIP", "gz")
}

private fun uniqueArchiveNames(context: Context, uris: List<Uri>): List<String> {
    val used = mutableSetOf<String>()
    return uris.mapIndexed { index, uri ->
        var name = displayName(context, uri) ?: "file_${index + 1}"
        if (!used.add(name)) {
            val base = name.substringBeforeLast('.', name)
            val ext = name.substringAfterLast('.', "")
            name = if (ext.isBlank()) "${base}_${index + 1}" else "${base}_${index + 1}.$ext"
            used.add(name)
        }
        name
    }
}

private fun writeArchive(
    context: Context, uris: List<Uri>, format: ArchiveFormat,
    rawOut: OutputStream, onProgress: (Int) -> Unit
) {
    val names = uniqueArchiveNames(context, uris)
    fun open(uri: Uri, name: String): InputStream =
        context.contentResolver.openInputStream(uri) ?: error("Could not read $name")
    when (format) {
        ArchiveFormat.ZIP -> ZipOutputStream(BufferedOutputStream(rawOut)).use { zos ->
            uris.forEachIndexed { index, uri ->
                onProgress(index)
                zos.putNextEntry(ZipEntry(names[index]))
                open(uri, names[index]).use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        ArchiveFormat.TAR -> BufferedOutputStream(rawOut).use { out ->
            writeTarEntries(context, uris, names, out, onProgress)
        }
        ArchiveFormat.TAR_GZ -> GZIPOutputStream(BufferedOutputStream(rawOut)).use { gz ->
            writeTarEntries(context, uris, names, gz, onProgress)
        }
        ArchiveFormat.GZ -> {
            require(uris.size == 1) { "GZIP holds one file. Pick TAR.GZ for several files." }
            onProgress(0)
            GZIPOutputStream(BufferedOutputStream(rawOut)).use { gz ->
                open(uris.first(), names.first()).use { it.copyTo(gz) }
            }
        }
    }
    onProgress(uris.size)
}

private fun writeTarEntries(
    context: Context, uris: List<Uri>, names: List<String>,
    out: OutputStream, onProgress: (Int) -> Unit
) {
    uris.forEachIndexed { index, uri ->
        onProgress(index)
        val size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            ?.takeIf { it >= 0 } ?: -1L
        // TAR headers need the size first; unknown sizes are buffered
        // to a temp file so the entry stays correct.
        var temp: File? = null
        try {
            val entrySize: Long
            val input: InputStream
            if (size >= 0) {
                entrySize = size
                input = context.contentResolver.openInputStream(uri)
                    ?: error("Could not read ${names[index]}")
            } else {
                val tmp = File.createTempFile("telecloud-tar", null, context.cacheDir)
                temp = tmp
                val src = context.contentResolver.openInputStream(uri)
                    ?: error("Could not read ${names[index]}")
                src.use { stream -> tmp.outputStream().use { stream.copyTo(it) } }
                entrySize = tmp.length()
                input = tmp.inputStream()
            }
            writeTarHeader(out, names[index], entrySize, isDirectory = false)
            input.use { it.copyTo(out) }
            val padding = (512 - (entrySize % 512)) % 512
            if (padding > 0) out.write(ByteArray(padding.toInt()))
        } finally {
            temp?.delete()
        }
    }
    out.write(ByteArray(1024))
    out.flush()
}

private fun writeTarHeader(out: OutputStream, name: String, size: Long, isDirectory: Boolean) {
    fun put(header: ByteArray, offset: Int, length: Int, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        System.arraycopy(bytes, 0, header, offset, minOf(length, bytes.size))
    }
    fun putOctal(header: ByteArray, offset: Int, length: Int, value: Long) {
        val text = value.toString(8).padStart(length - 1, '0')
        put(header, offset, length - 1, text.takeLast(length - 1))
    }
    // GNU long name entry when the path does not fit the ustar fields.
    var shortName = name
    var prefix = ""
    if (name.toByteArray(Charsets.UTF_8).size > 100) {
        val slash = name.lastIndexOf('/', 155)
        if (slash > 0 && name.length - slash - 1 <= 100) {
            prefix = name.substring(0, slash)
            shortName = name.substring(slash + 1)
        } else {
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val longHeader = ByteArray(512)
            put(longHeader, 0, 100, "././@LongLink")
            putOctal(longHeader, 100, 8, 0b110100100) // 0644
            putOctal(longHeader, 108, 8, 0)
            putOctal(longHeader, 116, 8, 0)
            putOctal(longHeader, 124, 12, nameBytes.size.toLong())
            putOctal(longHeader, 136, 12, System.currentTimeMillis() / 1000)
            longHeader[156] = 'L'.code.toByte()
            put(longHeader, 257, 6, "ustar")
            put(longHeader, 263, 2, "00")
            finishTarChecksum(longHeader)
            out.write(longHeader)
            out.write(nameBytes)
            val pad = (512 - (nameBytes.size % 512)) % 512
            if (pad > 0) out.write(ByteArray(pad))
            shortName = name.takeLast(100)
        }
    }
    val header = ByteArray(512)
    put(header, 0, 100, shortName)
    putOctal(header, 100, 8, if (isDirectory) 0b111101101 else 0b110100100)
    putOctal(header, 108, 8, 0)
    putOctal(header, 116, 8, 0)
    putOctal(header, 124, 12, if (isDirectory) 0 else size)
    putOctal(header, 136, 12, System.currentTimeMillis() / 1000)
    header[156] = if (isDirectory) '5'.code.toByte() else '0'.code.toByte()
    put(header, 257, 6, "ustar")
    put(header, 263, 2, "00")
    if (prefix.isNotEmpty()) put(header, 345, 155, prefix)
    finishTarChecksum(header)
    out.write(header)
}

private fun finishTarChecksum(header: ByteArray) {
    for (i in 148 until 156) header[i] = ' '.code.toByte()
    val sum = header.sumOf { it.toInt() and 0xFF }
    val text = sum.toString(8).padStart(6, '0')
    val bytes = text.toByteArray(Charsets.US_ASCII)
    System.arraycopy(bytes, 0, header, 148, 6)
    header[154] = 0
    header[155] = ' '.code.toByte()
}

/** Creates [path] under [dest] and returns the file to write, or null for a folder. */
private fun createExtractedFile(
    context: Context, dest: DocumentFile, path: String, isDirectory: Boolean
): DocumentFile? {
    val clean = path.replace('\\', '/')
    val parts = clean.split('/').filter { it.isNotBlank() && it != "." }
    require(!clean.startsWith("/") && parts.none { it == ".." }) {
        "Unsafe archive path rejected."
    }
    if (parts.isEmpty()) return null
    var parent = dest
    parts.dropLast(1).forEach { segment ->
        parent = parent.findFile(segment)?.takeIf { it.isDirectory }
            ?: parent.createDirectory(segment)
            ?: error("Could not create folder $segment")
    }
    if (isDirectory) {
        parent.findFile(parts.last()) ?: parent.createDirectory(parts.last())
        return null
    }
    return parent.createFile("application/octet-stream", parts.last())
        ?: error("Could not create ${parts.last()}")
}

private fun extractTarStream(
    context: Context, input: InputStream, dest: DocumentFile,
    onProgress: (Int) -> Unit
): Int {
    var extracted = 0
    var pendingLongName: String? = null
    var pendingPaxPath: String? = null
    val header = ByteArray(512)
    fun readFully(buffer: ByteArray): Int {
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n <= 0) break
            read += n
        }
        return read
    }
    fun field(offset: Int, length: Int): String =
        String(header, offset, length, Charsets.UTF_8).trim('\u0000', ' ')
    while (true) {
        if (readFully(header) < 512) break
        if (header.all { it == 0.toByte() }) break
        val sizeText = field(124, 12).trim()
        val size = if (sizeText.isEmpty()) 0L else sizeText.toLongOrNull(8)
            ?: error("This TAR archive is damaged.")
        require(size in 0..(8L * 1024 * 1024 * 1024)) {
            "This TAR archive is damaged."
        }
        val type = header[156].toInt().toChar()
        val prefix = field(345, 155)
        val baseName = field(0, 100)
        val entryName = pendingPaxPath ?: pendingLongName
            ?: if (prefix.isNotEmpty()) "$prefix/$baseName" else baseName
        pendingLongName = null
        pendingPaxPath = null
        val padded = ((size + 511) / 512) * 512
        when (type) {
            'L' -> {
                require(size <= 1_000_000) { "This TAR archive is damaged." }
                val data = ByteArray(size.toInt())
                readFully(data)
                pendingLongName = String(data, Charsets.UTF_8).trim('\u0000')
                skipFully(input, padded - size)
            }
            'x', 'g' -> {
                require(size <= 1_000_000) { "This TAR archive is damaged." }
                val data = ByteArray(size.toInt())
                readFully(data)
                skipFully(input, padded - size)
                if (type == 'x') {
                    val text = String(data, Charsets.UTF_8)
                    val marker = " path="
                    val at = text.indexOf(marker)
                    if (at >= 0) {
                        pendingPaxPath = text.substring(at + marker.length)
                            .substringBefore('\n').trim()
                    }
                }
            }
            '5' -> {
                createExtractedFile(context, dest, entryName, isDirectory = true)
                skipFully(input, padded)
            }
            '0', '\u0000', '7' -> {
                val outFile = createExtractedFile(context, dest, entryName, isDirectory = false)
                if (outFile != null) {
                    context.contentResolver.openOutputStream(outFile.uri)?.use { output ->
                        copyExactly(input, output, size)
                    } ?: error("Could not write extracted file.")
                    extracted++
                    onProgress(extracted)
                } else {
                    skipFully(input, size)
                }
                skipFully(input, padded - size)
            }
            else -> skipFully(input, padded)
        }
    }
    return extracted
}

private fun skipFully(input: InputStream, count: Long) {
    var left = count
    val buffer = ByteArray(64 * 1024)
    while (left > 0) {
        val skipped = input.skip(left)
        if (skipped > 0) {
            left -= skipped
        } else {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (n <= 0) break
            left -= n
        }
    }
}

private fun copyExactly(input: InputStream, output: OutputStream, count: Long) {
    var left = count
    val buffer = ByteArray(64 * 1024)
    while (left > 0) {
        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
        if (n <= 0) error("This archive ends early and is damaged.")
        output.write(buffer, 0, n)
        left -= n
    }
}

/**
 * Unpacks ZIP, TAR, TAR.GZ/TGZ, single-file GZ, 7z and RAR
 * (RAR4 via junrar; RAR5 reported honestly) into [dest].
 */

private fun copyArchiveToTemp(context: Context, uri: Uri): File {
    val temp = File.createTempFile("telecloud-archive", ".bin", context.cacheDir)
    context.contentResolver.openInputStream(uri)?.use { input ->
        temp.outputStream().use { input.copyTo(it) }
    } ?: error("Could not read this archive.")
    return temp
}

private fun extractSevenZ(
    context: Context, uri: Uri, dest: DocumentFile,
    onProgress: (Int) -> Unit
): Int {
    val temp = copyArchiveToTemp(context, uri)
    try {
        var extracted = 0
        SevenZFile(temp).use { sevenZ ->
            while (true) {
                val entry = sevenZ.nextEntry ?: break
                val outFile = createExtractedFile(
                    context, dest, entry.name, entry.isDirectory
                )
                if (outFile != null) {
                    context.contentResolver.openOutputStream(outFile.uri)?.use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = sevenZ.read(buffer)
                            if (n <= 0) break
                            output.write(buffer, 0, n)
                        }
                    } ?: error("Could not write extracted file.")
                    extracted++
                    onProgress(extracted)
                }
            }
        }
        return extracted
    } finally {
        temp.delete()
    }
}

private fun extractRar(
    context: Context, uri: Uri, dest: DocumentFile,
    onProgress: (Int) -> Unit
): Int {
    val temp = copyArchiveToTemp(context, uri)
    try {
        var extracted = 0
        Archive(temp).use { archive ->
            while (true) {
                val header = archive.nextFileHeader() ?: break
                val entryName = header.fileNameString ?: continue
                val outFile = createExtractedFile(
                    context, dest, entryName, header.isDirectory
                )
                if (outFile != null) {
                    context.contentResolver.openOutputStream(outFile.uri)?.use { output ->
                        archive.extractFile(header, output)
                    } ?: error("Could not write extracted file.")
                    extracted++
                    onProgress(extracted)
                }
            }
        }
        return extracted
    } catch (e: Exception) {
        if (e.message?.contains("RAR5", ignoreCase = true) == true ||
            e.javaClass.simpleName.contains("Rar", ignoreCase = true)
        ) {
            error("This RAR archive uses a format this build cannot extract yet.")
        }
        throw e
    } finally {
        temp.delete()
    }
}

private fun extractArchive(
    context: Context, uri: Uri, name: String, dest: DocumentFile,
    onProgress: (Int) -> Unit
): Int {
    val lower = name.lowercase()
    val magic = ByteArray(8)
    context.contentResolver.openInputStream(uri)?.use { input ->
        var read = 0
        while (read < magic.size) {
            val n = input.read(magic, read, magic.size - read)
            if (n <= 0) break
            read += n
        }
    } ?: error("Could not read this archive.")
    fun startsWith(vararg bytes: Int): Boolean =
        bytes.indices.all { (magic[it].toInt() and 0xFF) == bytes[it] }
    when {
        startsWith(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) || lower.endsWith(".7z") ->
            return extractSevenZ(context, uri, dest, onProgress)
        startsWith(0x52, 0x61, 0x72, 0x21) || lower.endsWith(".rar") ->
            return extractRar(context, uri, dest, onProgress)
    }
    val raw = context.contentResolver.openInputStream(uri)
        ?: error("Could not read this archive.")
    return BufferedInputStream(raw).use { buffered ->
        when {
            startsWith(0x50, 0x4B) || lower.endsWith(".zip") -> {
                var extracted = 0
                ZipInputStream(buffered).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        val outFile = createExtractedFile(
                            context, dest, entry.name, entry.isDirectory
                        )
                        if (outFile != null) {
                            context.contentResolver.openOutputStream(outFile.uri)?.use { output ->
                                zis.copyTo(output)
                            } ?: error("Could not write extracted file.")
                            extracted++
                            onProgress(extracted)
                        }
                        zis.closeEntry()
                    }
                }
                extracted
            }
            startsWith(0x1F, 0x8B) || lower.endsWith(".gz") || lower.endsWith(".tgz") -> {
                if (lower.endsWith(".tar.gz") || lower.endsWith(".tgz")) {
                    extractTarStream(context, GZIPInputStream(buffered), dest, onProgress)
                } else {
                    val outName = name.removeSuffix(".gz").removeSuffix(".GZ")
                        .ifBlank { "extracted-file" }
                    val outFile = createExtractedFile(context, dest, outName, false)
                        ?: error("Could not create $outName")
                    context.contentResolver.openOutputStream(outFile.uri)?.use { output ->
                        GZIPInputStream(buffered).use { it.copyTo(output) }
                    } ?: error("Could not write extracted file.")
                    onProgress(1)
                    1
                }
            }
            lower.endsWith(".tar") -> extractTarStream(context, buffered, dest, onProgress)
            else -> error("This file is not a ZIP, TAR, TAR.GZ or GZ archive.")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsScreen(
    animationsEnabled: Boolean = true,
    rootUri: Uri?,
    onChooseFolder: () -> Unit,
    telegramConnected: Boolean = false,
    onConnectTelegram: () -> Unit = {},
    // UI file destinations outside Tools: storage legend/by-type
    // rows open Gallery/Music/Files, largest folders and Downloads
    // open that device folder in Files. Wired in MainActivity.
    onOpenGallery: () -> Unit = {},
    onOpenMusic: () -> Unit = {},
    onOpenFiles: () -> Unit = {},
    onOpenDeviceFolder: (String) -> Unit = {},
    onOpenDownloads: () -> Unit = {}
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
    var appsCount by remember { mutableStateOf<Int?>(null) }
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

    var compressSheetOpen by remember { mutableStateOf(false) }
    var compressFormat by remember { mutableStateOf(ArchiveFormat.ZIP) }

    val destinationPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { destUri ->
        val toolsPrefs = context.getSharedPreferences("telecloud_tools", Context.MODE_PRIVATE)
        val archiveUri = toolsPrefs.getString("pending_archive", null)?.let(Uri::parse)
        val archiveName = toolsPrefs.getString("pending_archive_name", null) ?: "archive"
        if (destUri != null && archiveUri != null) {
            busy = true; busyLabel = "Unpacking $archiveName…"; progressFraction = null
            scope.launch {
                try {
                    val count = withContext(Dispatchers.IO) {
                        context.contentResolver.takePersistableUriPermission(
                            destUri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        )
                        val dest = DocumentFile.fromTreeUri(context, destUri)
                            ?: error("Destination folder is unavailable.")
                        extractArchive(context, archiveUri, archiveName, dest) { done ->
                            busyLabel = "Extracted $done files…"
                        }
                    }
                    status = "Extracted $count files successfully."
                    Toast.makeText(context, "Extracted into Download", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    status = "Extraction failed: ${e.message ?: "unknown error"}"
                    Toast.makeText(
                        context, e.message ?: "Extraction failed", Toast.LENGTH_LONG
                    ).show()
                } finally {
                    toolsPrefs.edit()
                        .remove("pending_archive").remove("pending_archive_name").apply()
                    busy = false
                }
            }
        }
    }
    val extractPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { archiveUri ->
        if (archiveUri != null) {
            val name = displayName(context, archiveUri) ?: "archive"
            run {
                status = "Choose a destination folder to extract the archive."
                context.getSharedPreferences("telecloud_tools", Context.MODE_PRIVATE).edit()
                    .putString("pending_archive", archiveUri.toString())
                    .putString("pending_archive_name", name).apply()
                destinationPicker.launch(null)
            }
        }
    }
    fun handleCreateArchive(outUri: Uri?) {
        if (outUri == null) return
        val format = compressFormat
        busy = true; busyLabel = "Compressing…"; progressFraction = 0f
        scope.launch {
            try {
                val count = withContext(Dispatchers.IO) {
                    val encoded = context.getSharedPreferences("telecloud_tools", Context.MODE_PRIVATE)
                        .getString("archive_uris", "").orEmpty()
                    val uris = encoded.split("|").filter { it.isNotBlank() }
                        .map { Uri.parse(Uri.decode(it)) }
                    context.contentResolver.openOutputStream(outUri)?.use { raw ->
                        writeArchive(context, uris, format, raw) { done ->
                            busyLabel = "Compressing ${uris.size} files… " +
                                "${if (uris.isEmpty()) 100 else done * 100 / uris.size}%"
                            progressFraction = if (uris.isEmpty()) 1f
                            else done.toFloat() / uris.size.toFloat()
                        }
                    } ?: error("Could not create the archive file.")
                    uris.size
                }
                progressFraction = 1f
                status = "Archive saved with $count files."
                Toast.makeText(context, "Archive saved to Download", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                status = "Compression failed: ${e.message ?: "unknown error"}"
            } finally {
                context.getSharedPreferences("telecloud_tools", Context.MODE_PRIVATE)
                    .edit().remove("archive_uris").apply()
                busy = false
            }
        }
    }
    val createZipPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { handleCreateArchive(it) }
    val createTarPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-tar")
    ) { handleCreateArchive(it) }
    val createTarGzPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/gzip")
    ) { handleCreateArchive(it) }
    val createGzPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/gzip")
    ) { handleCreateArchive(it) }
    val compressPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            if (compressFormat == ArchiveFormat.GZ && uris.size > 1) {
                status = "GZIP holds one file. Pick TAR.GZ for several files."
                Toast.makeText(context, status, Toast.LENGTH_LONG).show()
            } else {
                context.getSharedPreferences("telecloud_tools", Context.MODE_PRIVATE).edit()
                    .putString("archive_uris", uris.joinToString("|") { Uri.encode(it.toString()) })
                    .apply()
                when (compressFormat) {
                    ArchiveFormat.ZIP -> createZipPicker.launch("telecloud-archive.zip")
                    ArchiveFormat.TAR -> createTarPicker.launch("telecloud-archive.tar")
                    ArchiveFormat.TAR_GZ -> createTarGzPicker.launch("telecloud-archive.tar.gz")
                    ArchiveFormat.GZ -> {
                        val base = displayName(context, uris.first()) ?: "telecloud-file"
                        createGzPicker.launch("$base.gz")
                    }
                }
            }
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
        // Refresh toggle states changed in Settings since last visit.
        confirmBeforeDeleting = settingsPrefs.getBoolean("confirm_before_deleting", true)
        useRecycleBin = settingsPrefs.getBoolean("use_recycle_bin", true)
        showHiddenInBrowser = settingsPrefs.getBoolean("show_hidden_browser", false)
        // Compress and Extract have no sub-screen in the UI file: the
        // picker opens from Tools and progress shows on Tools. Downloads
        // opens its page only once a folder is granted.
        page = when (action) {
            "Compress", "Extract" -> null
            "Downloads" -> null
            else -> action
        }
        when (action) {
            "Large files" -> runScan("Scanning for large files…") {
                entries = withContext(Dispatchers.IO) {
                    scanRoot(context, rootUri, true)
                        .filter { it.size > 50L * 1024L * 1024L }
                        .sortedByDescending { it.size }
                }
            }
            "Duplicates" -> runScan("Looking through your files…") {
                val all = withContext(Dispatchers.IO) { scanRoot(context, rootUri, true) }
                val sameSize = all.filter { it.size > 0 }.groupBy { it.size }.values.filter { it.size > 1 }
                val candidates = sameSize.flatten()
                val hashed = mutableListOf<Pair<String, ToolEntry>>()
                candidates.forEachIndexed { i, entry ->
                    withContext(Dispatchers.Main) {
                        busyLabel = "Looking through your files…"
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
            "Hidden files" -> runScan("Looking through your files…") {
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
            "Downloads" -> onOpenDownloads()
            "Compress" -> compressSheetOpen = true
            "Extract" -> extractPicker.launch(arrayOf("*/*"))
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
                Text("Free up space and manage your files", color = TcMutedNow, fontSize = 14.5.sp)
                Spacer(Modifier.height(18.dp))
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
                    var progressEntered by remember { mutableStateOf(!animationsEnabled) }
                    LaunchedEffect(Unit) { progressEntered = true }
                    val progressRise by animateFloatAsState(
                        if (progressEntered) 1f else 0f,
                        tween(if (animationsEnabled) 400 else 0, easing = TcEase),
                        label = "progressRise"
                    )
                    WhiteCard(
                        Modifier.fillMaxWidth().graphicsLayer {
                            alpha = progressRise
                            translationY = (1f - progressRise) * 12f
                        },
                        radius = 24.dp
                    ) {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 17.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    color = TcInkNow, strokeWidth = 3.5.dp,
                                    modifier = Modifier.size(26.dp)
                                )
                                Spacer(Modifier.width(13.dp))
                                Text(
                                    busyLabel.ifBlank { "Working…" },
                                    fontSize = 18.sp, color = tcCurrentPalette().ink
                                )
                            }
                            Spacer(Modifier.height(12.dp))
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
                    Text(status!!, color = if (status!!.contains("fail", true) || status!!.contains("could not", true)) TcRed else TcGreen, fontSize = 14.sp, modifier = Modifier.padding(12.dp))
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 184.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BlackCircleButton(Icons.Default.ArrowBack, "Back", { page = null; status = null })
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        HandHeading(
                            if (currentPage == "Storage analyzer") "Storage" else currentPage,
                            size = 27
                        )
                        val subtitle = when (currentPage) {
                            "Storage analyzer" ->
                                "${tcFormatSize((storage.total - storage.used).coerceAtLeast(0L))} free of ${tcFormatSize(storage.total)}"
                            "Large files" -> when {
                                busy -> "Scanning…"
                                entries.isEmpty() -> "All clear"
                                else -> "${entries.size} files · ${tcFormatSize(entries.sumOf { it.size })} total"
                            }
                            "Duplicates" -> when {
                                busy -> "Comparing files…"
                                duplicateGroups.isEmpty() -> "No duplicates left · all clean"
                                else -> {
                                    val copies = duplicateGroups.sumOf { it.size }
                                    val reclaim = duplicateGroups.sumOf { it.first().size * (it.size - 1) }
                                    "$copies copies · ${tcFormatSize(reclaim)} reclaimable"
                                }
                            }
                            "Recycle bin" -> "Kept for 30 days"
                            "Hidden files" -> if (busy) "Scanning…"
                                else "${entries.size} items · ${tcFormatSize(entries.sumOf { it.size })}"
                            "Apps" -> appsCount?.let { "$it installed apps" } ?: "Loading…"
                            else -> null
                        }
                        if (subtitle != null) {
                            Text(
                                subtitle, color = TcMutedNow,
                                fontSize = if (currentPage == "Storage analyzer") 14.5.sp else 17.sp
                            )
                        }
                    }
                    if (currentPage in listOf("Large files", "Storage analyzer")) {
                        var refreshTurns by remember { mutableIntStateOf(0) }
                        val refreshRotation by animateFloatAsState(
                            refreshTurns * 360f,
                            tween(if (animationsEnabled) 800 else 0),
                            label = "refreshRotation"
                        )
                        BlackCircleButton(
                            Icons.Default.Refresh, "Rescan",
                            {
                                refreshTurns++
                                openTool(currentPage)
                                val message = if (currentPage == "Large files") {
                                    "Large files list is up to date"
                                } else {
                                    "Storage is up to date · " +
                                        "${tcFormatSize((storage.total - storage.used).coerceAtLeast(0L))} free"
                                }
                                scope.launch {
                                    delay(if (animationsEnabled) 850 else 0)
                                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.graphicsLayer { rotationZ = refreshRotation }
                        )
                    }
                }
                if (busy) {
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
                                    Column(Modifier.weight(1f)) {
                                        Text("Show hidden files in browser", fontWeight = FontWeight.Medium)
                                        Text("Applies to the Files tab", color = TcMutedNow, fontSize = 12.sp)
                                    }
                                    Switch(
                                        checked = showHiddenInBrowser,
                                        onCheckedChange = {
                                            showHiddenInBrowser = it
                                            settingsPrefs.edit().putBoolean("show_hidden_browser", it).apply()
                                        },
                                        colors = SwitchDefaults.colors(
                                            checkedTrackColor = TcSelectedNow,
                                            checkedThumbColor = TcSelectedFgNow
                                        )
                                    )
                                }
                            }
                        }
                        EntryList(
                            entries = entries, rootUri = rootUri, showFullPaths = showFullPaths,
                            emptyTitle = if (currentPage == "Large files") "No large files left" else "No hidden files",
                            emptySubtitle = if (currentPage == "Large files")
                                "Everything over 50 MB has been cleaned up."
                            else "Dot-files you delete land in the recycle bin.",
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
                        onOpenTool = { openTool(it) },
                        onOpenGallery = onOpenGallery,
                        onOpenMusic = onOpenMusic,
                        onOpenFiles = onOpenFiles,
                        onOpenDeviceFolder = onOpenDeviceFolder
                    )
                    "Downloads" -> DownloadsPage(
                        downloadsUri = downloadsUri,
                        onPick = { downloadsPicker.launch(downloadsUri) }
                    )
                    "Recycle bin" -> RecycleBinPage(
                        rootUri = rootUri, refresh = trashRefresh,
                        recycleBin = recycleBin,
                        confirmBeforeDeleting = confirmBeforeDeleting
                    ) { trashRefresh++ }
                    "Apps" -> InstalledAppsPage { appsCount = it }
                }
                if (status != null && !busy) {
                    Text(status!!, color = if (status!!.contains("fail", true) || status!!.contains("could not", true)) TcRed else TcGreen, fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp))
                }
            }
        }
    }

    if (compressSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { compressSheetOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 29.dp, topEnd = 29.dp),
            containerColor = TcSheetNow,
            dragHandle = null
        ) {
            TcWindowBackdropBlur()
            Column(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 30.dp)
            ) {
                Box(
                    Modifier.align(Alignment.CenterHorizontally)
                        .size(width = 46.dp, height = 5.dp)
                        .clip(CircleShape).background(Color(0xFFD3DCE5))
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    "Compress files", fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold, color = tcCurrentPalette().ink
                )
                Text(
                    "Tap files to select, then zip them into Download",
                    fontSize = 15.5.sp, lineHeight = 22.sp, color = TcMutedNow,
                    modifier = Modifier.padding(bottom = 14.dp)
                )
                ToolActRow(
                    Icons.Default.Archive, "ZIP", "Zip files into Download"
                ) {
                    compressFormat = ArchiveFormat.ZIP
                    compressSheetOpen = false
                    compressPicker.launch(arrayOf("*/*"))
                }
                ToolActRow(
                    Icons.Default.Archive, "TAR", "Bundle files into a tar archive"
                ) {
                    compressFormat = ArchiveFormat.TAR
                    compressSheetOpen = false
                    compressPicker.launch(arrayOf("*/*"))
                }
                ToolActRow(
                    Icons.Default.Archive, "TAR.GZ", "Tar archive with gzip compression"
                ) {
                    compressFormat = ArchiveFormat.TAR_GZ
                    compressSheetOpen = false
                    compressPicker.launch(arrayOf("*/*"))
                }
                ToolActRow(
                    Icons.Default.Archive, "GZIP", "Compress one file"
                ) {
                    compressFormat = ArchiveFormat.GZ
                    compressSheetOpen = false
                    compressPicker.launch(arrayOf("*/*"))
                }
            }
        }
    }
}

private fun tcDisplayName(context: Context, name: String): String {
    val showExt = context.getSharedPreferences("telecloud_tool_settings", Context.MODE_PRIVATE)
        .getBoolean("show_extensions", true)
    return if (showExt) name else name.substringBeforeLast('.', name).ifBlank { name }
}


/** Bottom sheet action row, UI file .actrow geometry. */
@Composable
private fun ToolActRow(
    icon: ImageVector, title: String, subtitle: String,
    danger: Boolean = false, onClick: () -> Unit
) {
    val palette = tcCurrentPalette()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .pressScaleClick(pressedScale = 0.985f, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(15.dp))
                .background(
                    if (palette.dark) Color.White.copy(alpha = 0.08f)
                    else Color(0xFFEEF1F5)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon, null,
                tint = if (danger) TcRed else palette.ink,
                modifier = Modifier.size(21.dp)
            )
        }
        Spacer(Modifier.width(15.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title, fontSize = 17.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (danger) TcRed else palette.ink
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle, fontSize = 14.sp, lineHeight = 18.sp,
                    color = palette.muted,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
        }
    }
    HorizontalDivider(color = palette.ink.copy(alpha = 0.09f))
}

@Composable
private fun ToolCard(rows: List<ToolRow>, onClick: (String) -> Unit) {
    val palette = tcCurrentPalette()
    WhiteCard(Modifier.fillMaxWidth(), radius = 27.dp) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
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
    val context = LocalContext.current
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
        else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(11.dp), modifier = Modifier.fillMaxSize()) {
            items(entries, key = { it.file.uri.toString() }) { entry ->
                WhiteCard(Modifier.fillMaxWidth(), radius = 24.dp) {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FileTypeBadge(entry.name, false)
                        Spacer(Modifier.width(15.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                tcDisplayName(context, entry.name), maxLines = 1,
                                fontSize = 18.5.sp, lineHeight = 21.sp,
                                color = tcCurrentPalette().ink
                            )
                            Text(
                                if (showFullPaths) "${tcFormatSize(entry.size)} · ${entry.relativePath}"
                                else tcFormatSize(entry.size),
                                color = TcMutedNow, fontSize = 14.5.sp, maxLines = 2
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
                    Text(if (useRecycleBin) "Move" else "Delete", color = Color(0xFFB3261E))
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
    val context = LocalContext.current
    var confirmAll by remember { mutableStateOf(false) }
    var confirmGroup by remember { mutableStateOf<List<ToolEntry>?>(null) }
    var confirmEntry by remember { mutableStateOf<ToolEntry?>(null) }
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
            Icons.Default.CheckCircle, "Duplicates cleaned",
            "One copy of each file was kept."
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
                    Icon(
                        Icons.Default.Delete, null, tint = TcSelectedFgNow,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Remove all extra copies · ${tcFormatSize(reclaimable)}",
                        color = TcSelectedFgNow, fontSize = 16.sp
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxSize()) {
                items(groups, key = { it.first().file.uri.toString() }) { group ->
                    WhiteCard(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.padding(
                                start = 17.dp, end = 17.dp, top = 16.dp, bottom = 8.dp
                            )
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${group.size} copies · ${tcFormatSize(group.first().size)} each",
                                    fontSize = 19.sp, color = tcCurrentPalette().ink,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    if (confirmBeforeDeleting) confirmGroup = group
                                    else onRemove(group.drop(1))
                                }) { Text("Keep one", color = TcMutedNow, fontSize = 16.sp) }
                            }
                            Text(
                                "${tcFormatSize(group.first().size * (group.size - 1))} reclaimable",
                                color = TcMutedNow, fontSize = 15.sp,
                                modifier = Modifier.padding(bottom = 6.dp)
                            )
                            group.forEachIndexed { index, entry ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FileTypeBadge(entry.name, false, size = 50)
                                    Spacer(Modifier.width(15.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(tcDisplayName(context, entry.name), maxLines = 1, fontSize = 18.5.sp, lineHeight = 21.sp, color = tcCurrentPalette().ink)
                                        Text(
                                            if (showFullPaths) entry.relativePath else tcFormatSize(entry.size),
                                            color = TcMutedNow, fontSize = 14.5.sp, maxLines = 1
                                        )
                                    }
                                    if (index == 0) {
                                        Text("Keep", color = TcGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    } else {
                                        IconButton(onClick = {
                                            if (confirmBeforeDeleting) confirmEntry = entry
                                            else onRemove(listOf(entry))
                                        }) {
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
    confirmEntry?.let { entry ->
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { confirmEntry = null },
            title = { TcWindowBackdropBlur(); Text("Delete this copy?") },
            text = {
                Text(
                    if (useRecycleBin) {
                        "\"${entry.name}\" will move to the Recycle bin. The original stays."
                    } else {
                        "\"${entry.name}\" will be deleted permanently. The original stays."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmEntry = null; onRemove(listOf(entry)) }) {
                    Text("Delete copy", color = Color(0xFFB3261E))
                }
            },
            dismissButton = { TextButton(onClick = { confirmEntry = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ToolsSectionLabel(text: String) {
    Text(
        text, color = TcMutedNow, fontSize = 15.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 2.dp, top = 20.dp, bottom = 10.dp)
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
    onOpenTool: (String) -> Unit = {},
    onOpenGallery: () -> Unit = {},
    onOpenMusic: () -> Unit = {},
    onOpenFiles: () -> Unit = {},
    onOpenDeviceFolder: (String) -> Unit = {}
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
        when {
            kind.action != null -> onOpenTool(kind.action)
            kind.label == "Videos" || kind.label == "Images" ->
                onOpenGallery()
            kind.label == "Audio" -> onOpenMusic()
            else -> onOpenFiles()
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
        WhiteCard(Modifier.fillMaxWidth(), radius = 27.dp) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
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
        val largestFolders = folderSizes.toList().sortedByDescending { it.second }.take(6)
        WhiteCard(Modifier.fillMaxWidth(), radius = 27.dp) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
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
                                onOpenDeviceFolder(folder)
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

        ToolsSectionLabel("Free up space")
        ToolCard(
            listOf(
                ToolRow("Large files", "Review files over 50 MB", Icons.Default.InsertDriveFile, "Large files"),
                ToolRow("Duplicates", "Remove identical copies", Icons.Default.ContentCopy, "Duplicates")
            ),
            onOpenTool
        )
        Spacer(Modifier.height(20.dp))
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
    var stack by remember(downloadsUri) { mutableStateOf<List<DocumentFile>>(emptyList()) }
    val currentDir = stack.lastOrNull() ?: dir
    var files by remember(downloadsUri) { mutableStateOf<List<DocumentFile>?>(null) }
    LaunchedEffect(currentDir.uri) {
        files = null
        files = withContext(Dispatchers.IO) {
            currentDir.listFiles().toList().sortedWith(
                compareBy<DocumentFile>({ !it.isDirectory }, { it.name?.lowercase().orEmpty() })
            )
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("${files?.size ?: 0} items", color = TcMutedNow, fontSize = 13.sp)
        Spacer(Modifier.weight(1f))
        if (stack.isNotEmpty()) {
            TextButton(onClick = { stack = stack.dropLast(1) }) { Text("Back") }
        } else {
            TextButton(onClick = onPick) { Text("Change folder") }
        }
    }
    when {
        files == null -> LoadingState("Loading Downloads…")
        files!!.isEmpty() -> EmptyState(Icons.Default.Download, "Downloads is empty", "Nothing was found in this folder.")
        else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(11.dp), modifier = Modifier.fillMaxSize()) {
            items(files!!, key = { it.uri.toString() }) { file ->
                WhiteCard(Modifier.fillMaxWidth(), radius = 24.dp, onClick = {
                    if (file.isDirectory) stack = stack + file
                    else openDocument(context, file.uri, file.type)
                }) {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FileTypeBadge(file.name, file.isDirectory)
                        Spacer(Modifier.width(15.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                tcDisplayName(context, file.name ?: "Unnamed"), maxLines = 1,
                                fontSize = 18.5.sp, lineHeight = 21.sp,
                                color = tcCurrentPalette().ink
                            )
                            Text(
                                if (file.isDirectory) "Folder" else tcFormatSize(file.length()),
                                color = TcMutedNow, fontSize = 14.5.sp
                            )
                        }
                        Icon(
                            if (file.isDirectory) Icons.Default.ChevronRight else Icons.Default.OpenInNew,
                            null, tint = TcMutedNow, modifier = Modifier.size(19.dp)
                        )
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
    var confirmEmptyBin by remember { mutableStateOf(false) }
    val dateFormat = remember { SimpleDateFormat("d MMM yyyy", Locale.US) }

    LaunchedEffect(refresh) {
        items = withContext(Dispatchers.IO) {
            recycleBin.purgeExpired()
            recycleBin.load()
        }
    }

    when {
        items == null -> LoadingState("Loading Recycle bin…")
        items!!.isEmpty() -> EmptyState(
            Icons.Default.DeleteOutline, "Recycle bin is empty",
            "Deleted files stay here for 30 days before they are gone for good."
        )
        else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(11.dp), modifier = Modifier.fillMaxSize()) {
            items(items!!, key = { it.storedName }) { item ->
                WhiteCard(Modifier.fillMaxWidth(), radius = 24.dp) {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FileTypeBadge(item.originalName, false)
                        Spacer(Modifier.width(15.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                tcDisplayName(context, item.originalName), maxLines = 1,
                                fontSize = 18.5.sp, lineHeight = 21.sp,
                                color = tcCurrentPalette().ink
                            )
                            Text(
                                "${tcFormatSize(item.size)} · deleted ${dateFormat.format(Date(item.deletedAt))} · ${item.daysLeft} days left",
                                color = TcMutedNow, fontSize = 14.5.sp, maxLines = 2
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
    if (!items.isNullOrEmpty()) {
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.fillMaxWidth()
                .border(1.5.dp, TcRed.copy(alpha = 0.42f), CircleShape)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.6f))
                .pressScaleClick(pressedScale = 0.97f) { confirmEmptyBin = true }
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "Empty recycle bin", color = TcRed, fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
    if (message != null) {
        Text(message!!, color = TcGreen, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
    }
    if (confirmEmptyBin) {
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { confirmEmptyBin = false },
            title = { TcWindowBackdropBlur(); Text("Empty recycle bin?") },
            text = {
                Text(
                    "All ${items?.size ?: 0} items will be permanently deleted."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmEmptyBin = false
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            items.orEmpty().forEach { recycleBin.deleteForever(it) }
                        }
                        message = "Recycle bin emptied"
                        onChanged()
                    }
                }) { Text("Empty bin", color = Color(0xFFB3261E)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmEmptyBin = false }) { Text("Cancel") }
            }
        )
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
    val sizeBytes: Long, val sourceDir: String, val isSystem: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InstalledAppsPage(onCount: (Int) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var selectedApp by remember { mutableStateOf<InstalledApp?>(null) }
    var pendingDownload by remember { mutableStateOf<InstalledApp?>(null) }

    // Android 9 and below cannot write Download through MediaStore,
    // so the system save picker is the honest route there.
    val saveApkPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")
    ) { outUri ->
        val app = pendingDownload
        pendingDownload = null
        if (outUri != null && app != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.openOutputStream(outUri)?.use { output ->
                            File(app.sourceDir).inputStream().use { it.copyTo(output) }
                        } != null
                    } catch (_: Exception) { false }
                }
                Toast.makeText(
                    context,
                    if (ok) "Downloaded to Download folder"
                    else "This APK could not be saved.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun shareApk(app: InstalledApp) {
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
    }

    fun openAppInfo(app: InstalledApp) {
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
    }

    fun downloadApk(app: InstalledApp) {
        if (Build.VERSION.SDK_INT < 29) {
            pendingDownload = app
            saveApkPicker.launch("${app.name.replace(" ", "")}.apk")
            return
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, "${app.name.replace(" ", "")}.apk")
                        put(
                            MediaStore.Downloads.MIME_TYPE,
                            "application/vnd.android.package-archive"
                        )
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = context.contentResolver.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                    ) ?: return@withContext false
                    val written = context.contentResolver.openOutputStream(uri)?.use { output ->
                        File(app.sourceDir).inputStream().use { it.copyTo(output) }
                    } != null
                    if (written) {
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        context.contentResolver.update(uri, values, null, null)
                    } else {
                        context.contentResolver.delete(uri, null, null)
                    }
                    written
                } catch (_: Exception) { false }
            }
            Toast.makeText(
                context,
                if (ok) "Downloaded to Download folder"
                else "This APK could not be saved to Download.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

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
                    val isSystem = (info.activityInfo.applicationInfo.flags and
                        android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                    InstalledApp(
                        name = info.loadLabel(context.packageManager).toString(),
                        packageName = pkg,
                        version = version,
                        sizeBytes = try { File(sourceDir).length() } catch (_: Exception) { 0L },
                        sourceDir = sourceDir,
                        isSystem = isSystem
                    )
                }
                .sortedBy { it.name.lowercase() }
        }
    }
    LaunchedEffect(apps) { apps?.let { onCount(it.size) } }
    when {
        apps == null -> LoadingState("Looking through your files…")
        apps!!.isEmpty() -> EmptyState(Icons.Default.Android, "No apps found", "Android did not report any launchable apps.")
        else -> {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(11.dp), modifier = Modifier.fillMaxSize()) {
                items(apps!!, key = { it.packageName }) { app ->
                    WhiteCard(
                        Modifier.fillMaxWidth(),
                        onClick = { selectedApp = app },
                        radius = 24.dp
                    ) {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AppIcon(app.packageName)
                            Spacer(Modifier.width(15.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    app.name, fontSize = 18.5.sp, lineHeight = 21.sp,
                                    maxLines = 1, color = tcCurrentPalette().ink
                                )
                                Text(
                                    "v${app.version} · ${tcFormatSize(app.sizeBytes)}" +
                                        if (app.isSystem) " · System" else "",
                                    color = TcMutedNow, fontSize = 14.5.sp, maxLines = 1
                                )
                            }
                            IconButton(
                                onClick = { openAppInfo(app) },
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    Icons.Default.Info, "App info",
                                    tint = TcMutedNow, modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = { shareApk(app) },
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    Icons.Default.Share, "Share APK",
                                    tint = TcMutedNow, modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    selectedApp?.let { app ->
        ModalBottomSheet(
            onDismissRequest = { selectedApp = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 29.dp, topEnd = 29.dp),
            containerColor = TcSheetNow,
            dragHandle = null
        ) {
            TcWindowBackdropBlur()
            Column(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 30.dp)
            ) {
                Box(
                    Modifier.align(Alignment.CenterHorizontally)
                        .size(width = 46.dp, height = 5.dp)
                        .clip(CircleShape).background(Color(0xFFD3DCE5))
                )
                Spacer(Modifier.height(16.dp))
                // UI file .apkhead: 62 icon r17, name 21, meta 15, gap 15.
                Row(
                    Modifier.padding(horizontal = 2.dp).padding(bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AppIcon(app.packageName, size = 62, corner = 17)
                    Spacer(Modifier.width(15.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${app.name}.apk", fontSize = 21.sp, lineHeight = 24.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = tcCurrentPalette().ink
                        )
                        Text(
                            "v${app.version} · ${tcFormatSize(app.sizeBytes)} · APK",
                            fontSize = 15.sp, color = TcMutedNow,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                    }
                }
                ToolActRow(Icons.Default.PlayArrow, "Open app", "") {
                    selectedApp = null
                    val launch = context.packageManager
                        .getLaunchIntentForPackage(app.packageName)
                    if (launch != null) context.startActivity(launch)
                    else Toast.makeText(
                        context, "This app cannot be opened from here.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                ToolActRow(Icons.Default.Share, "Share APK", "Send the installer file") {
                    selectedApp = null
                    shareApk(app)
                }
                ToolActRow(
                    Icons.Default.Download, "Download APK",
                    "Save ${app.name}.apk in Download"
                ) {
                    selectedApp = null
                    downloadApk(app)
                }
                ToolActRow(
                    Icons.Default.Info, "App info",
                    "Version, storage and permissions"
                ) {
                    selectedApp = null
                    openAppInfo(app)
                }
                ToolActRow(
                    Icons.Default.Delete, "Clear app cache",
                    "Frees space, keeps your data"
                ) {
                    selectedApp = null
                    // Android does not let one app clear another app
                    // cache. Open its system page, where Storage has
                    // the real Clear cache button, and say so.
                    Toast.makeText(
                        context,
                        "Android keeps cache clearing in app info. Open Storage there.",
                        Toast.LENGTH_LONG
                    ).show()
                    openAppInfo(app)
                }
            }
        }
    }
}

@Composable
private fun AppIcon(packageName: String, size: Int = 50, corner: Int = 15) {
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
        Image(bmp, null, modifier = Modifier.size(size.dp).clip(RoundedCornerShape(corner.dp)))
    } else {
        Box(
            Modifier.size(size.dp).clip(RoundedCornerShape(corner.dp)).background(TcSegmentTrackNow),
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
