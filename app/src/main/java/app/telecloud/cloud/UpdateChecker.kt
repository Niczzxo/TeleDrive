package app.telecloud.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app update check. Rafsan asked: when an update is available, a popup
 * must come in the app. Source of truth for the newest version is the
 * versionName/versionCode in app/build.gradle.kts on the main branch plus
 * the latest GitHub release asset for the download, because the release
 * tag/body still come from an older workflow and cannot be relied on.
 * A "Version: x.y.z" line in the release body is also honoured if present.
 */
data class TcUpdateInfo(
    val versionName: String,
    val versionCode: Long,
    val downloadUrl: String,
    val notes: String
)

object UpdateUiState {
    var manualCheckRequest by mutableStateOf(0)
}

private fun httpGetText(url: String): String {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = 12000
    conn.readTimeout = 20000
    conn.setRequestProperty("Accept", "application/vnd.github+json")
    conn.setRequestProperty("User-Agent", "TeleCloud-Android")
    try {
        if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
        return conn.inputStream.bufferedReader().use { it.readText() }
    } finally {
        conn.disconnect()
    }
}

internal fun parseVersionParts(name: String): List<Int> =
    name.trim().removePrefix("v").split(".").map { it.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }

internal fun isNewer(remoteName: String, remoteCode: Long, localName: String, localCode: Long): Boolean {
    if (remoteCode > 0 && localCode > 0) return remoteCode > localCode
    val r = parseVersionParts(remoteName)
    val l = parseVersionParts(localName)
    for (i in 0 until maxOf(r.size, l.size)) {
        val rv = r.getOrElse(i) { 0 }
        val lv = l.getOrElse(i) { 0 }
        if (rv != lv) return rv > lv
    }
    return false
}

suspend fun tcCheckForUpdate(context: Context): TcUpdateInfo? = withContext(Dispatchers.IO) {
    val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
    val localName = pkg.versionName ?: "0.0.0"
    val localCode = if (Build.VERSION.SDK_INT >= 28) pkg.longVersionCode else @Suppress("DEPRECATION") pkg.versionCode.toLong()

    val release = JSONObject(
        httpGetText("https://api.github.com/repos/Niczzxo/TeleDrive/releases/latest")
    )
    val body = release.optString("body")
    val assets = release.optJSONArray("assets")
    var downloadUrl = ""
    if (assets != null) {
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                downloadUrl = a.optString("browser_download_url")
                break
            }
        }
    }
    if (downloadUrl.isBlank()) return@withContext null

    var remoteName = ""
    var remoteCode = 0L
    // Machine-readable marker in the release body, when present.
    Regex("""(?im)^\s*[-*]?\s*Version:\s*v?([0-9]+(?:\.[0-9]+){1,3})""")
        .find(body)?.let { remoteName = it.groupValues[1] }
    // Authoritative version from the build file on main.
    try {
        val gradle = httpGetText(
            "https://raw.githubusercontent.com/Niczzxo/TeleDrive/main/app/build.gradle.kts"
        )
        Regex("""versionName\s*=\s*"([^"]+)"""").find(gradle)?.let { remoteName = it.groupValues[1] }
        Regex("""versionCode\s*=\s*([0-9]+)""").find(gradle)?.let {
            remoteCode = it.groupValues[1].toLongOrNull() ?: 0L
        }
    } catch (_: Exception) {
        // Fall back to the release body marker parsed above.
    }
    if (remoteName.isBlank()) return@withContext null
    if (!isNewer(remoteName, remoteCode, localName, localCode)) return@withContext null
    val notes = body.lines()
        .map { it.trim().removePrefix("-").trim() }
        .filter { it.isNotBlank() && !it.startsWith("Version:", ignoreCase = true) }
        .take(4)
        .joinToString("\n")
    TcUpdateInfo(remoteName, remoteCode, downloadUrl, notes)
}

private suspend fun tcDownloadUpdate(
    context: Context,
    info: TcUpdateInfo,
    onProgress: (Int) -> Unit
): File = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "updates").apply { mkdirs() }
    val out = File(dir, "TeleCloud-${info.versionName}.apk")
    var url = info.downloadUrl
    var redirects = 0
    while (true) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 60000
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", "TeleCloud-Android")
        val code = conn.responseCode
        if (code in 301..308) {
            val loc = conn.getHeaderField("Location")
            conn.disconnect()
            if (loc.isNullOrBlank() || ++redirects > 5) throw IllegalStateException("Download redirect failed")
            url = loc
            continue
        }
        if (code !in 200..299) {
            conn.disconnect()
            throw IllegalStateException("Download failed (HTTP $code)")
        }
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            out.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    done += read
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt()
                        withContext(Dispatchers.Main) { onProgress(pct) }
                    }
                }
            }
        }
        conn.disconnect()
        break
    }
    if (out.length() < 1024 * 1024) throw IllegalStateException("Downloaded file looks incomplete")
    out
}

private fun tcInstallUpdate(context: Context, apk: File) {
    if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
        Toast.makeText(
            context,
            "Allow TeleCloud to install apps, then tap Update now again.",
            Toast.LENGTH_LONG
        ).show()
        try {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            Toast.makeText(context, "Open Settings and allow install from TeleCloud.", Toast.LENGTH_LONG).show()
        }
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        Toast.makeText(context, "Could not open the installer.", Toast.LENGTH_LONG).show()
    }
}

/**
 * Auto-checks once on app open and whenever Settings asks for a manual
 * check. Shows the glass update popup only when a newer version exists.
 * Never blocks app use; Later snoozes that version for a day.
 */
@Composable
fun TeleCloudUpdateHost() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var update by remember { mutableStateOf<TcUpdateInfo?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0) }
    var errorText by remember { mutableStateOf("") }

    fun runCheck(manual: Boolean) {
        scope.launch {
            try {
                val info = tcCheckForUpdate(context)
                if (info == null) {
                    if (manual) {
                        Toast.makeText(
                            context, "You are on the latest version.", Toast.LENGTH_SHORT
                        ).show()
                    }
                } else {
                    val prefs = context.getSharedPreferences("telecloud_update", Context.MODE_PRIVATE)
                    val snoozedVersion = prefs.getString("snoozed_version", "")
                    val snoozedUntil = prefs.getLong("snoozed_until", 0L)
                    val snoozed = !manual && snoozedVersion == info.versionName &&
                        System.currentTimeMillis() < snoozedUntil
                    if (!snoozed) {
                        errorText = ""
                        update = info
                    }
                }
            } catch (_: Exception) {
                if (manual) {
                    Toast.makeText(
                        context, "Could not check for updates. Check your connection.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        delay(1500)
        runCheck(manual = false)
    }
    LaunchedEffect(UpdateUiState.manualCheckRequest) {
        if (UpdateUiState.manualCheckRequest > 0) runCheck(manual = true)
    }

    val info = update ?: return
    Dialog(onDismissRequest = { if (!downloading) update = null }) {
        TcWindowBackdropBlur()
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = TcSheetNow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    Modifier.size(72.dp).clip(CircleShape).background(TcDarkCard),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(R.drawable.telecloud_logo),
                        contentDescription = "TeleCloud",
                        modifier = Modifier.size(56.dp).clip(CircleShape)
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    "Update available", fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold, color = TcInkNow
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "TeleCloud ${info.versionName} is ready to install.",
                    fontSize = 14.sp, color = TcMutedNow
                )
                if (info.notes.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(info.notes, fontSize = 13.sp, color = TcMutedNow, lineHeight = 19.sp)
                }
                if (downloading) {
                    Spacer(Modifier.height(18.dp))
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                        color = TcBlue
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("Downloading update, $progress%", fontSize = 13.sp, color = TcMutedNow)
                }
                if (errorText.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(errorText, fontSize = 13.sp, color = Color(0xFFD64545))
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = {
                            val prefs = context.getSharedPreferences(
                                "telecloud_update", Context.MODE_PRIVATE
                            )
                            prefs.edit()
                                .putString("snoozed_version", info.versionName)
                                .putLong("snoozed_until", System.currentTimeMillis() + 24 * 60 * 60 * 1000L)
                                .apply()
                            update = null
                        },
                        enabled = !downloading,
                        shape = CircleShape,
                        modifier = Modifier.weight(1f).height(52.dp)
                    ) { Text("Later", color = TcInkNow, fontWeight = FontWeight.SemiBold) }
                    Button(
                        onClick = {
                            downloading = true
                            progress = 0
                            errorText = ""
                            scope.launch {
                                try {
                                    val apk = tcDownloadUpdate(context, info) { progress = it }
                                    downloading = false
                                    update = null
                                    tcInstallUpdate(context, apk)
                                } catch (e: Exception) {
                                    downloading = false
                                    errorText = e.message ?: "Download failed. Try again."
                                }
                            }
                        },
                        enabled = !downloading,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow),
                        modifier = Modifier.weight(1f).height(52.dp)
                    ) {
                        Text(
                            if (downloading) "Downloading" else "Update now",
                            color = TcSelectedFgNow, fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
