package app.telecloud.cloud

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Google Photos-style image auto-sync to the user's own Telegram account.
 * Target is the TeleCloud All Backup room once TelegramStorage setup has
 * run; before that it honestly falls back to Saved Messages (status text
 * says so). Setup is never triggered from the background worker, so no
 * groups appear without the user asking. New images are uploaded as
 * original documents; nothing is uploaded twice thanks to a stored set of
 * MediaStore ids plus SHA-256 content hashes.
 */
class AutoSyncStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("telecloud_autosync", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()
    var paused: Boolean
        get() = prefs.getBoolean("paused", false)
        set(value) = prefs.edit().putBoolean("paused", value).apply()
    var wifiOnly: Boolean
        get() = prefs.getBoolean("wifi_only", true)
        set(value) = prefs.edit().putBoolean("wifi_only", value).apply()
    var chargingOnly: Boolean
        get() = prefs.getBoolean("charging_only", false)
        set(value) = prefs.edit().putBoolean("charging_only", value).apply()
    /** Only images added after this epoch-second are synced (0 = all). */
    var baselineSec: Long
        get() = prefs.getLong("baseline_sec", -1L)
        set(value) = prefs.edit().putLong("baseline_sec", value).apply()
    var lastSyncMs: Long
        get() = prefs.getLong("last_sync_ms", 0L)
        set(value) = prefs.edit().putLong("last_sync_ms", value).apply()
    var failedCount: Int
        get() = prefs.getInt("failed_count", 0)
        set(value) = prefs.edit().putInt("failed_count", value).apply()
    var lastStatus: String
        get() = prefs.getString("last_status", "").orEmpty()
        set(value) = prefs.edit().putString("last_status", value).apply()

    fun uploadedIds(): MutableSet<Long> =
        prefs.getStringSet("uploaded_ids", emptySet()).orEmpty()
            .mapNotNull { it.toLongOrNull() }.toMutableSet()

    fun uploadedHashes(): MutableSet<String> =
        prefs.getStringSet("uploaded_hashes", emptySet()).orEmpty().toMutableSet()

    fun saveUploaded(ids: Set<Long>, hashes: Set<String>) {
        prefs.edit()
            .putStringSet("uploaded_ids", ids.map { it.toString() }.toSet())
            .putStringSet("uploaded_hashes", hashes)
            .apply()
    }
}

object AutoSyncScheduler {
    private const val PERIODIC_NAME = "telecloud_photo_autosync"
    private const val ONETIME_NAME = "telecloud_photo_autosync_now"

    private fun constraints(store: AutoSyncStore, force: Boolean): Constraints {
        val builder = Constraints.Builder()
        if (force) {
            builder.setRequiredNetworkType(NetworkType.CONNECTED)
        } else {
            builder.setRequiredNetworkType(
                if (store.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            if (store.chargingOnly) builder.setRequiresCharging(true)
        }
        return builder.build()
    }

    fun schedule(context: Context) {
        val store = AutoSyncStore(context)
        if (!store.enabled) { cancel(context); return }
        val request = PeriodicWorkRequestBuilder<AutoSyncWorker>(1, TimeUnit.HOURS)
            .setConstraints(constraints(store, force = false))
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_NAME, ExistingPeriodicWorkPolicy.UPDATE, request
        )
    }

    fun syncNow(context: Context, force: Boolean = true) {
        val store = AutoSyncStore(context)
        if (!store.enabled || store.paused) return
        val request = OneTimeWorkRequestBuilder<AutoSyncWorker>()
            .setConstraints(constraints(store, force))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            ONETIME_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request
        )
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_NAME)
        WorkManager.getInstance(context).cancelUniqueWork(ONETIME_NAME)
    }
}

/** Triggers a sync check while the app is running when photos change. */
fun autoSyncContentObserver(context: Context): ContentObserver {
    val appContext = context.applicationContext
    return object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            val store = AutoSyncStore(appContext)
            if (store.enabled && !store.paused) {
                AutoSyncScheduler.syncNow(appContext, force = false)
            }
        }
    }
}

private data class PendingImage(val id: Long, val name: String, val uri: Uri, val size: Long)

private fun queryPendingImages(context: Context, store: AutoSyncStore, limit: Int): List<PendingImage> {
    val uploaded = store.uploadedIds()
    val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val projection = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DISPLAY_NAME,
        MediaStore.Images.Media.SIZE,
        MediaStore.Images.Media.DATE_ADDED
    )
    val selection = if (store.baselineSec > 0) "${MediaStore.Images.Media.DATE_ADDED} > ?" else null
    val args = if (store.baselineSec > 0) arrayOf(store.baselineSec.toString()) else null
    val result = mutableListOf<PendingImage>()
    try {
        context.contentResolver.query(
            collection, projection, selection, args,
            "${MediaStore.Images.Media.DATE_ADDED} ASC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameIdx = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
            while (cursor.moveToNext() && result.size < limit) {
                val id = cursor.getLong(idIdx)
                if (id in uploaded) continue
                val name = (if (nameIdx >= 0) cursor.getString(nameIdx) else null)
                    ?.takeIf { it.isNotBlank() } ?: "photo_$id.jpg"
                result.add(
                    PendingImage(
                        id = id, name = name,
                        uri = android.content.ContentUris.withAppendedId(collection, id),
                        size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                    )
                )
            }
        }
    } catch (_: Exception) { }
    return result
}

fun autoSyncPendingCount(context: Context): Int =
    queryPendingImages(context, AutoSyncStore(context), 2000).size

private fun imagesPermissionName(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
    else Manifest.permission.READ_EXTERNAL_STORAGE

private fun hasImagesPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, imagesPermissionName()) == PackageManager.PERMISSION_GRANTED

class AutoSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val store = AutoSyncStore(applicationContext)
        if (!store.enabled || store.paused) return Result.success()
        if (!hasImagesPermission(applicationContext)) {
            store.lastStatus = "Waiting for photo permission"
            return Result.success()
        }

        val manager = TelegramClientHub.get(applicationContext)
        manager.initialize(BuildConfig.TELEGRAM_API_ID, BuildConfig.TELEGRAM_API_HASH)
        // Wait for the shared TDLib client to report a signed-in account.
        var waitedMs = 0L
        while ((!manager.isAuthorized || !manager.isSavedMessagesReady) && waitedMs < 45_000L) {
            delay(1000)
            waitedMs += 1000
        }
        if (!manager.isAuthorized || !manager.isSavedMessagesReady) {
            store.lastStatus = "Waiting for Telegram login"
            return if (runAttemptCount < 3) Result.retry() else Result.success()
        }

        val pending = withContext(Dispatchers.IO) {
            queryPendingImages(applicationContext, store, 50)
        }
        if (pending.isEmpty()) {
            store.lastSyncMs = System.currentTimeMillis()
            store.failedCount = 0
            store.lastStatus = "Up to date"
            return Result.success()
        }

        val uploadedIds = store.uploadedIds()
        val uploadedHashes = store.uploadedHashes()
        var uploaded = 0
        var failed = 0
        var skippedDuplicates = 0
        // All Backup when storage setup has run, Saved Messages otherwise.
        val storage = TelegramStorage.get(applicationContext)
        val useAllBackup = storage.isSetUp()
        val targetLabel = if (useAllBackup) "All Backup" else "Saved Messages"

        pending.forEachIndexed { index, image ->
            if (store.paused || !store.enabled) return@forEachIndexed
            notifyProgress(index + 1, pending.size)
            try {
                val prepared = withContext(Dispatchers.IO) { prepareCopy(image) }
                if (prepared == null) {
                    failed++
                } else {
                    val (file, hash) = prepared
                    if (hash in uploadedHashes) {
                        // Same content already in the cloud: never upload twice.
                        file.delete(); file.parentFile?.delete()
                        uploadedIds.add(image.id)
                        skippedDuplicates++
                    } else {
                        val ok = suspendCancellableCoroutine<Boolean> { continuation ->
                            if (useAllBackup) {
                                // Same contract as the Saved Messages path:
                                // success once Telegram accepts the message,
                                // TDLib finishes the upload in background,
                                // temp copy deleted on upload completion.
                                storage.uploadToAllBackup(
                                    listOf(UploadItem(file.absolutePath, image.name)),
                                    deleteSourcesAfterUpload = true,
                                    waitForUploadComplete = false
                                ) { uploadedFiles, _ ->
                                    if (continuation.isActive) {
                                        continuation.resume(uploadedFiles.isNotEmpty())
                                    }
                                }
                            } else {
                                manager.uploadFiles(
                                    listOf(file.absolutePath to image.name),
                                    toSavedMessages = true
                                ) { uploadedNames, _ ->
                                    if (continuation.isActive) {
                                        continuation.resume(uploadedNames.isNotEmpty())
                                    }
                                }
                            }
                        }
                        if (ok) {
                            uploadedIds.add(image.id)
                            uploadedHashes.add(hash)
                            uploaded++
                        } else {
                            failed++
                        }
                    }
                }
            } catch (_: Exception) {
                failed++
            }
            store.saveUploaded(uploadedIds, uploadedHashes)
        }

        store.lastSyncMs = System.currentTimeMillis()
        store.failedCount = failed
        store.lastStatus = when {
            failed > 0 -> "Synced $uploaded to $targetLabel, $failed failed, will retry"
            skippedDuplicates > 0 ->
                "Synced $uploaded photos to $targetLabel ($skippedDuplicates duplicates skipped)"
            useAllBackup -> "Synced $uploaded photos to All Backup"
            else -> "Synced $uploaded photos to Saved Messages (All Backup not set up yet)"
        }
        notifyFinished(uploaded, failed, targetLabel)
        // More may be waiting beyond this batch.
        if (pending.size >= 50 && failed == 0) AutoSyncScheduler.syncNow(applicationContext, force = false)
        return if (failed > 0 && runAttemptCount < 3) Result.retry() else Result.success()
    }

    /** Copies the image to cache while hashing it; TDLib needs a local path. */
    private fun prepareCopy(image: PendingImage): Pair<File, String>? {
        val safeName = image.name.substringAfterLast('/').substringAfterLast('\\')
            .takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "photo_${image.id}.jpg"
        val dir = File(applicationContext.cacheDir, "autosync/${UUID.randomUUID()}").apply { mkdirs() }
        val destination = File(dir, safeName)
        val digest = MessageDigest.getInstance("SHA-256")
        val copied = applicationContext.contentResolver.openInputStream(image.uri)?.use { input ->
            destination.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n <= 0) break
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                    total += n
                }
                total
            }
        } ?: run { destination.delete(); dir.delete(); return null }
        if (copied <= 0L) { destination.delete(); dir.delete(); return null }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        return destination to hash
    }

    private fun notificationsAllowed(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                applicationContext, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID, "Photo auto-sync", NotificationManager.IMPORTANCE_LOW
                    ).apply { description = "Progress for photo uploads to Telegram" }
                )
            }
        }
    }

    private fun openAppIntent(): PendingIntent {
        val intent = applicationContext.packageManager
            .getLaunchIntentForPackage(applicationContext.packageName)
            ?: Intent(applicationContext, MainActivity::class.java)
        return PendingIntent.getActivity(
            applicationContext, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun notifyProgress(done: Int, total: Int) {
        if (!notificationsAllowed()) return
        ensureChannel()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Syncing photos to Telegram")
            .setContentText("Uploading $done of $total")
            .setProgress(total, done, false)
            .setOngoing(true)
            .setContentIntent(openAppIntent())
            .build()
        try {
            NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) { }
    }

    private fun notifyFinished(uploaded: Int, failed: Int, targetLabel: String) {
        if (!notificationsAllowed()) return
        ensureChannel()
        val text = if (failed > 0) "Synced $uploaded photos, $failed failed"
        else "Synced $uploaded photos to $targetLabel"
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Photo auto-sync")
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        try {
            NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) { }
    }

    companion object {
        private const val CHANNEL_ID = "telecloud_autosync"
        private const val NOTIFICATION_ID = 4201
    }
}

@Composable
fun AutoSyncCard(telegramConnected: Boolean, onConnectTelegram: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { AutoSyncStore(context) }
    var enabled by remember { mutableStateOf(store.enabled) }
    var paused by remember { mutableStateOf(store.paused) }
    var wifiOnly by remember { mutableStateOf(store.wifiOnly) }
    var chargingOnly by remember { mutableStateOf(store.chargingOnly) }
    var lastSyncMs by remember { mutableLongStateOf(store.lastSyncMs) }
    var failedCount by remember { mutableIntStateOf(store.failedCount) }
    var lastStatus by remember { mutableStateOf(store.lastStatus) }
    var pendingCount by remember { mutableStateOf<Int?>(null) }
    var permissionGranted by remember { mutableStateOf(hasImagesPermission(context)) }
    var permissionDenied by remember { mutableStateOf(false) }

    val imagesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        permissionGranted = ok
        permissionDenied = !ok
        if (ok && enabled) {
            AutoSyncScheduler.schedule(context)
            AutoSyncScheduler.syncNow(context, force = false)
        }
    }
    val notificationsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Progress notifications are optional; sync continues without them. */ }

    fun refreshStatus() {
        lastSyncMs = store.lastSyncMs
        failedCount = store.failedCount
        lastStatus = store.lastStatus
        permissionGranted = hasImagesPermission(context)
        if (permissionGranted) {
            scope.launch {
                pendingCount = withContext(Dispatchers.IO) { autoSyncPendingCount(context) }
            }
        } else pendingCount = null
    }

    LaunchedEffect(Unit) {
        refreshStatus()
        while (true) {
            delay(5000)
            refreshStatus()
        }
    }

    WhiteCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(54.dp).clip(CircleShape).background(TcSegmentTrack),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.CloudUpload, null, tint = TcInk, modifier = Modifier.size(27.dp)) }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Auto-sync photos", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text(
                        "New images upload to your Telegram Saved Messages automatically",
                        color = TcMuted, fontSize = 13.sp, lineHeight = 18.sp
                    )
                }
                Switch(checked = enabled, onCheckedChange = { turnOn ->
                    enabled = turnOn
                    store.enabled = turnOn
                    if (turnOn) {
                        if (store.baselineSec < 0) {
                            store.baselineSec = System.currentTimeMillis() / 1000
                        }
                        store.paused = false; paused = false
                        if (!permissionGranted) imagesLauncher.launch(imagesPermissionName())
                        if (Build.VERSION.SDK_INT >= 33) {
                            notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        AutoSyncScheduler.schedule(context)
                        AutoSyncScheduler.syncNow(context, force = false)
                    } else {
                        AutoSyncScheduler.cancel(context)
                    }
                    refreshStatus()
                })
            }

            if (enabled) {
                Spacer(Modifier.height(12.dp))
                if (!telegramConnected) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .background(TcBlue.copy(alpha = 0.16f))
                            .pressScaleClick(onClick = onConnectTelegram).padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Send, null, tint = TcBlue)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Connect Telegram to start syncing", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text("Photos upload to your own Saved Messages. Nothing syncs until you sign in.", color = TcMuted, fontSize = 12.sp)
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = TcMuted)
                    }
                    Spacer(Modifier.height(10.dp))
                }
                if (!permissionGranted) {
                    Text(
                        if (permissionDenied)
                            "Photo permission was denied, so auto-sync cannot see new images."
                        else
                            "TeleCloud needs photo permission to find new images to sync.",
                        color = Color(0xFFB3261E), fontSize = 13.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { imagesLauncher.launch(imagesPermissionName()) },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(containerColor = TcInk)
                        ) { Text("Allow photo access", color = Color.White, fontSize = 13.sp) }
                        OutlinedButton(
                            onClick = {
                                try {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                } catch (_: Exception) { }
                            },
                            shape = CircleShape
                        ) { Text("Open settings", color = TcInk, fontSize = 13.sp) }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                val dateFormat = remember { SimpleDateFormat("d MMM, h:mm a", Locale.US) }
                Text(
                    buildString {
                        append(if (paused) "Paused" else "On")
                        append(" · ")
                        append(
                            when (pendingCount) {
                                null -> "pending count unavailable"
                                0 -> "nothing pending"
                                1 -> "1 photo pending"
                                else -> "$pendingCount photos pending"
                            }
                        )
                        if (failedCount > 0) append(" · $failedCount failed")
                    },
                    fontWeight = FontWeight.Medium, fontSize = 14.sp
                )
                Text(
                    when {
                        lastStatus.isNotBlank() && lastSyncMs > 0 ->
                            "$lastStatus · last sync ${dateFormat.format(Date(lastSyncMs))}"
                        lastSyncMs > 0 -> "Last sync ${dateFormat.format(Date(lastSyncMs))}"
                        else -> "Not synced yet. Only photos added from now on are synced."
                    },
                    color = TcMuted, fontSize = 13.sp
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Wi-Fi only", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text("Wait for an unmetered connection", color = TcMuted, fontSize = 12.sp)
                    }
                    Switch(checked = wifiOnly, onCheckedChange = {
                        wifiOnly = it; store.wifiOnly = it
                        AutoSyncScheduler.schedule(context)
                    })
                }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Charging only", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text("Sync in the background only while charging", color = TcMuted, fontSize = 12.sp)
                    }
                    Switch(checked = chargingOnly, onCheckedChange = {
                        chargingOnly = it; store.chargingOnly = it
                        AutoSyncScheduler.schedule(context)
                    })
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            if (paused) {
                                Toast.makeText(context, "Resume auto-sync first", Toast.LENGTH_SHORT).show()
                            } else {
                                AutoSyncScheduler.syncNow(context, force = true)
                                Toast.makeText(context, "Sync started", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = TcInk)
                    ) {
                        Icon(Icons.Default.Sync, null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sync now", color = Color.White, fontSize = 13.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            paused = !paused
                            store.paused = paused
                            if (!paused) AutoSyncScheduler.syncNow(context, force = false)
                            refreshStatus()
                        },
                        shape = CircleShape
                    ) {
                        Icon(
                            if (paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            null, tint = TcInk, modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (paused) "Resume" else "Pause", color = TcInk, fontSize = 13.sp)
                    }
                }
                if (store.baselineSec > 0) {
                    TextButton(onClick = {
                        store.baselineSec = 0
                        AutoSyncScheduler.syncNow(context, force = false)
                        Toast.makeText(
                            context,
                            "Existing photos will sync too, in batches. Duplicates are skipped.",
                            Toast.LENGTH_LONG
                        ).show()
                        refreshStatus()
                    }) {
                        Text("Upload existing photos too", fontSize = 13.sp)
                    }
                }
            }
        }
    }
}
