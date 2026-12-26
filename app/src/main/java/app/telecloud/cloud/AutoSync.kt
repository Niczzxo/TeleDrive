package app.telecloud.cloud

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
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
import androidx.compose.ui.text.style.TextAlign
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
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Always-on auto-backup of ALL photos AND ALL videos to the All Backup
 * topic in the user's TeleCloud All Backup group, uploaded as original
 * documents (no recompression). Backup is ON by default after Telegram
 * login and media permission; the toggle in the backup card is the only
 * on/off control, it persists across restarts, and nothing turns it off
 * silently. Errors, missing permission, missing login or an invalid
 * All Backup room (for example an old channel instead of a forum group)
 * only change the status text; pending files are kept and the toggle
 * state is unchanged. There is no Saved Messages fallback: if the All
 * Backup group or its topic is not ready, status says storage setup is
 * needed and nothing is uploaded to the wrong place.
 *
 * Exactly three backup options exist (see [BackupMode]); the default is
 * Wi-Fi + mobile data so backup actually runs. Sync now forces one run
 * ignoring the option. Nothing is uploaded twice thanks to a stored set
 * of namespaced MediaStore ids ("i:<id>" / "v:<id>") plus SHA-256
 * content hashes. Files over Telegram's 2 GB document limit are marked
 * too-large with name and size, shown in the card, and only retried
 * when the user taps retry.
 */
/** The only three backup options. No separate Wi-Fi/charging toggles. */
enum class BackupMode(val label: String) {
    WIFI_ONLY("Wi-Fi only"),
    WIFI_AND_MOBILE("Wi-Fi + mobile data"),
    CHARGING_ONLY("Charging only")
}

class AutoSyncStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("telecloud_autosync", Context.MODE_PRIVATE)

    init {
        // One-time always-on migration. An explicit stored OFF is
        // respected; a never-touched toggle becomes ON. The old
        // only-new baseline is cleared so ALL existing photos back up
        // too (dedupe stops repeats), the legacy separate pause is
        // cleared because the toggle is the pause control now, and the
        // three-option mode is derived from any stored Wi-Fi/charging
        // choice. With no stored choice the mode is Wi-Fi + mobile
        // data: the old Wi-Fi-only default silently blocked backup on
        // mobile data, which is exactly the bug being fixed.
        if (!prefs.contains(KEY_ALWAYS_ON_V1)) {
            val mode = when {
                prefs.getBoolean("charging_only", false) -> BackupMode.CHARGING_ONLY
                prefs.contains("wifi_only") &&
                    prefs.getBoolean("wifi_only", false) -> BackupMode.WIFI_ONLY
                else -> BackupMode.WIFI_AND_MOBILE
            }
            val editor = prefs.edit()
                .putBoolean("paused", false)
                .putLong("baseline_sec", 0L)
                .putBoolean(KEY_ALWAYS_ON_V1, true)
            if (!prefs.contains("enabled")) editor.putBoolean("enabled", true)
            if (!prefs.contains("backup_mode")) {
                editor.putString("backup_mode", mode.name)
                    .putBoolean("wifi_only", mode == BackupMode.WIFI_ONLY)
                    .putBoolean("charging_only", mode == BackupMode.CHARGING_ONLY)
            }
            editor.commit()
        }
    }

    /** The backup toggle. Default ON; committed so it survives restarts. */
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(value) { prefs.edit().putBoolean("enabled", value).commit() }
    var paused: Boolean
        get() = prefs.getBoolean("paused", false)
        set(value) { prefs.edit().putBoolean("paused", value).commit() }

    /** The selected one of the three backup options, persisted. */
    var mode: BackupMode
        get() = try {
            BackupMode.valueOf(
                prefs.getString("backup_mode", BackupMode.WIFI_AND_MOBILE.name)
                    ?: BackupMode.WIFI_AND_MOBILE.name
            )
        } catch (_: Exception) { BackupMode.WIFI_AND_MOBILE }
        set(value) {
            prefs.edit()
                .putString("backup_mode", value.name)
                // Legacy keys kept in sync for downgrade safety only.
                .putBoolean("wifi_only", value == BackupMode.WIFI_ONLY)
                .putBoolean("charging_only", value == BackupMode.CHARGING_ONLY)
                .commit()
        }

    /** Derived from [mode]; kept for older callers, not a separate toggle. */
    var wifiOnly: Boolean
        get() = mode == BackupMode.WIFI_ONLY
        set(value) { mode = if (value) BackupMode.WIFI_ONLY else BackupMode.WIFI_AND_MOBILE }
    var chargingOnly: Boolean
        get() = mode == BackupMode.CHARGING_ONLY
        set(value) { mode = if (value) BackupMode.CHARGING_ONLY else BackupMode.WIFI_AND_MOBILE }

    /**
     * Only photos added after this epoch-second are synced (0 = all
     * photos, the always-on default). Videos always sync in full.
     * Persisted with commit so the baseline survives restarts.
     */
    var baselineSec: Long
        get() = prefs.getLong("baseline_sec", 0L)
        set(value) { prefs.edit().putLong("baseline_sec", value).commit() }
    var lastSyncMs: Long
        get() = prefs.getLong("last_sync_ms", 0L)
        set(value) = prefs.edit().putLong("last_sync_ms", value).apply()
    var failedCount: Int
        get() = prefs.getInt("failed_count", 0)
        set(value) = prefs.edit().putInt("failed_count", value).apply()
    var lastStatus: String
        get() = prefs.getString("last_status", "").orEmpty()
        set(value) = prefs.edit().putString("last_status", value).apply()

    /** Retryable failures from the last run, one "name: reason" per line. */
    var lastFailures: List<String>
        get() = prefs.getString("last_failures", "").orEmpty()
            .split('\n').filter { it.isNotBlank() }
        set(value) = prefs.edit()
            .putString("last_failures", value.joinToString("\n") { it.replace('\n', ' ') })
            .apply()

    // Live progress of the file the worker is on right now, so the card
    // can show a large video's name and percent. Cleared when a run ends.
    var currentFile: String
        get() = prefs.getString("current_file", "").orEmpty()
        set(value) = prefs.edit().putString("current_file", value).apply()
    var currentKind: String
        get() = prefs.getString("current_kind", "").orEmpty()
        set(value) = prefs.edit().putString("current_kind", value).apply()
    var currentPhase: String
        get() = prefs.getString("current_phase", "").orEmpty()
        set(value) = prefs.edit().putString("current_phase", value).apply()
    var currentSize: Long
        get() = prefs.getLong("current_size", 0L)
        set(value) = prefs.edit().putLong("current_size", value).apply()
    /** 0-100, or -1 while the percent is unknown. */
    var currentProgress: Int
        get() = prefs.getInt("current_progress", -1)
        set(value) = prefs.edit().putInt("current_progress", value).apply()
    var currentUpdatedMs: Long
        get() = prefs.getLong("current_updated_ms", 0L)
        set(value) = prefs.edit().putLong("current_updated_ms", value).apply()

    fun setCurrent(file: String, kind: String, phase: String, size: Long, progress: Int) {
        prefs.edit()
            .putString("current_file", file)
            .putString("current_kind", kind)
            .putString("current_phase", phase)
            .putLong("current_size", size)
            .putInt("current_progress", progress)
            .putLong("current_updated_ms", System.currentTimeMillis())
            .apply()
    }

    fun clearCurrent() = setCurrent("", "", "", 0L, -1)

    /**
     * Namespaced dedupe keys ("i:<id>" / "v:<id>"). Legacy installs only
     * stored bare image ids under "uploaded_ids"; those are migrated in
     * as image keys so already-backed-up photos are never re-uploaded.
     */
    fun uploadedKeys(): MutableSet<String> {
        val keys = prefs.getStringSet("uploaded_keys", emptySet()).orEmpty().toMutableSet()
        prefs.getStringSet("uploaded_ids", emptySet()).orEmpty()
            .forEach { keys.add("i:$it") }
        return keys
    }

    fun uploadedHashes(): MutableSet<String> =
        prefs.getStringSet("uploaded_hashes", emptySet()).orEmpty().toMutableSet()

    fun saveUploadedKeys(keys: Set<String>, hashes: Set<String>) {
        prefs.edit()
            .putStringSet("uploaded_keys", keys)
            // Keep the legacy image-id set in sync for downgrade safety.
            .putStringSet(
                "uploaded_ids",
                keys.filter { it.startsWith("i:") }.map { it.removePrefix("i:") }.toSet()
            )
            .putStringSet("uploaded_hashes", hashes)
            .apply()
    }

    /** Image ids only; kept for older callers. Videos live in [uploadedKeys]. */
    fun uploadedIds(): MutableSet<Long> =
        uploadedKeys().filter { it.startsWith("i:") }
            .mapNotNull { it.removePrefix("i:").toLongOrNull() }.toMutableSet()

    fun saveUploaded(ids: Set<Long>, hashes: Set<String>) {
        val keys = uploadedKeys().filter { !it.startsWith("i:") }.toMutableSet()
        ids.forEach { keys.add("i:$it") }
        saveUploadedKeys(keys, hashes)
    }

    fun uploadedCount(kind: MediaKind): Int =
        uploadedKeys().count { it.startsWith("${kind.keyPrefix}:") }

    /** Media marked too large for Telegram; excluded from pending, not retried. */
    fun tooLargeKeys(): MutableSet<String> =
        prefs.getStringSet("too_large_keys", emptySet()).orEmpty().toMutableSet()

    /** Display lines like "VID_1234.mp4 (2.4 GB)" for the too-large list. */
    fun tooLargeDetails(): List<String> =
        prefs.getString("too_large_details", "").orEmpty()
            .split('\n').filter { it.isNotBlank() }

    fun saveTooLarge(keys: Set<String>, details: List<String>) {
        prefs.edit()
            .putStringSet("too_large_keys", keys)
            .putString(
                "too_large_details",
                details.joinToString("\n") { it.replace('\n', ' ') }
            )
            .apply()
    }

    fun clearTooLarge() = saveTooLarge(emptySet(), emptyList())

    private companion object {
        const val KEY_ALWAYS_ON_V1 = "always_on_v1"
    }
}

enum class MediaKind(val keyPrefix: String, val singular: String, val plural: String) {
    PHOTO("i", "photo", "photos"),
    VIDEO("v", "video", "videos")
}

object AutoSyncScheduler {
    // Same unique-work names as the photo-only era, so upgrading never
    // leaves a second periodic job running beside the new one.
    private const val PERIODIC_NAME = "telecloud_photo_autosync"
    private const val ONETIME_NAME = "telecloud_photo_autosync_now"

    private fun constraints(store: AutoSyncStore, force: Boolean): Constraints {
        val builder = Constraints.Builder()
        if (force) {
            // Sync now / toggle-on run: ignore the backup option once.
            builder.setRequiredNetworkType(NetworkType.CONNECTED)
        } else when (store.mode) {
            BackupMode.WIFI_ONLY ->
                builder.setRequiredNetworkType(NetworkType.UNMETERED)
            BackupMode.WIFI_AND_MOBILE ->
                builder.setRequiredNetworkType(NetworkType.CONNECTED)
            BackupMode.CHARGING_ONLY -> {
                builder.setRequiredNetworkType(NetworkType.CONNECTED)
                builder.setRequiresCharging(true)
            }
        }
        return builder.build()
    }

    /** (Re)enqueues the hourly check with the current backup option. */
    fun schedule(context: Context) {
        val store = AutoSyncStore(context)
        if (!store.enabled) { cancelPeriodic(context); return }
        val request = PeriodicWorkRequestBuilder<AutoSyncWorker>(1, TimeUnit.HOURS)
            .setConstraints(constraints(store, force = false))
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_NAME, ExistingPeriodicWorkPolicy.UPDATE, request
        )
    }

    /**
     * Enqueues one backup run right away and returns true when queued.
     * A queued-but-blocked run (for example waiting for Wi-Fi under the
     * old option) is REPLACED, never appended behind: appending behind
     * constraint-blocked work was why Sync now appeared to do nothing.
     * A run that is actively uploading is not cancelled mid-file; the
     * new run is appended after it and catches up whatever is left.
     */
    fun syncNow(context: Context, force: Boolean = true): Boolean {
        val store = AutoSyncStore(context)
        if (!store.enabled || store.paused) return false
        val request = OneTimeWorkRequestBuilder<AutoSyncWorker>()
            .setConstraints(constraints(store, force))
            .setInputData(workDataOf(KEY_FORCE to force))
            .build()
        val workManager = WorkManager.getInstance(context)
        try {
            val infosFuture = workManager.getWorkInfosForUniqueWork(ONETIME_NAME)
            infosFuture.addListener({
                val running = try {
                    infosFuture.get().any { it.state == WorkInfo.State.RUNNING }
                } catch (_: Exception) { false }
                workManager.enqueueUniqueWork(
                    ONETIME_NAME,
                    if (running) ExistingWorkPolicy.APPEND_OR_REPLACE
                    else ExistingWorkPolicy.REPLACE,
                    request
                )
            }, ContextCompat.getMainExecutor(context))
        } catch (_: Exception) {
            workManager.enqueueUniqueWork(
                ONETIME_NAME, ExistingWorkPolicy.REPLACE, request
            )
        }
        return true
    }

    fun cancelPeriodic(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_NAME)
    }

    fun cancel(context: Context) {
        cancelPeriodic(context)
        WorkManager.getInstance(context).cancelUniqueWork(ONETIME_NAME)
    }

    const val KEY_FORCE = "force"
}

/**
 * The one on/off control for backup, for the Settings card and any
 * Home backup card. Turning ON persists the toggle, clears the legacy
 * pause, resets the baseline so all photos are included, schedules the
 * hourly check and immediately enqueues a forced catch-up run.
 * Turning OFF persists the toggle and stops future runs; a file that
 * is already uploading finishes, then backup stays off with pending
 * files kept. Returns true when an ON run was queued.
 */
fun setAutoBackupEnabled(context: Context, enabled: Boolean): Boolean {
    val store = AutoSyncStore(context)
    store.enabled = enabled
    if (enabled) {
        store.paused = false
        if (store.baselineSec != 0L) store.baselineSec = 0L
        AutoSyncScheduler.schedule(context)
        return AutoSyncScheduler.syncNow(context, force = true)
    }
    store.lastStatus =
        "Backup is off. Pending photos and videos are kept and will " +
            "upload when you turn backup on."
    store.clearCurrent()
    AutoSyncScheduler.cancelPeriodic(context)
    return false
}

/**
 * Schedules the hourly check and enqueues a catch-up run under the
 * selected backup option. Call after Telegram login and on app start
 * so always-on backup runs without the user opening Settings.
 */
fun ensureAutoSyncRunning(context: Context) {
    AutoSyncScheduler.schedule(context)
    AutoSyncScheduler.syncNow(context, force = false)
}

/**
 * True only when the All Backup room is a verified forum group (not an
 * old channel) with its All Backup topic recorded. Anything else is
 * storage-setup-needed and must be surfaced, never uploaded into.
 */
fun autoSyncAllBackupReady(context: Context): Boolean {
    val layout = TelegramStorage.get(context).layout()
    return layout.allBackupChatId != 0L &&
        layout.isVerifiedGroup(layout.allBackupChatId) &&
        layout.defaultTopicId(StorageRouting.ALL_BACKUP_KEY) != null
}

private fun isOnUnmeteredNetwork(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java)
        ?: return false
    val network = manager.activeNetwork ?: return false
    val capabilities = manager.getNetworkCapabilities(network) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
}

private fun hasInternetNetwork(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java)
        ?: return false
    val network = manager.activeNetwork ?: return false
    val capabilities = manager.getNetworkCapabilities(network) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}

private fun isChargingNow(context: Context): Boolean {
    val manager = context.getSystemService(BatteryManager::class.java)
        ?: return false
    return try { manager.isCharging } catch (_: Exception) { false }
}

/**
 * The exact reason backup is waiting, in plain words, or null when it
 * can run now. The toggle state is never changed by any of these.
 */
fun autoSyncWaitingReason(context: Context, telegramConnected: Boolean): String? {
    val store = AutoSyncStore(context)
    if (!store.enabled) {
        return "Backup is off. Pending photos and videos are kept and " +
            "will upload when you turn backup on."
    }
    if (store.paused) {
        return "Backup is paused. Pending photos and videos are kept. " +
            "Tap Resume or Sync now to continue."
    }
    if (!telegramConnected) {
        return "Telegram login needed. Backup stays on and will start " +
            "after you sign in."
    }
    val access = mediaAccess(context)
    if (!access.photoAccess && !access.videoAccess) {
        return "Permission needed: allow photos and videos so backup " +
            "can see them. Backup stays on."
    }
    if (!access.photoFull || !access.videoFull) {
        return if (access.partial) {
            "Permission needed: only selected photos and videos can " +
                "back up. Allow full access to back up everything. " +
                "Backup stays on."
        } else {
            "Permission needed: " +
                (if (!access.photoFull) "photos" else "videos") +
                " access is not allowed, so those files are not " +
                "backed up. Backup stays on."
        }
    }
    val layout = TelegramStorage.get(context).layout()
    if (layout.allBackupChatId == 0L) {
        return "Storage setup needed: the All Backup group is not set " +
            "up yet. Tap Set up storage. Pending files are kept."
    }
    if (!layout.isVerifiedGroup(layout.allBackupChatId) ||
        layout.defaultTopicId(StorageRouting.ALL_BACKUP_KEY) == null
    ) {
        return "Storage setup needed: All Backup is not a verified " +
            "forum group with its All Backup topic yet, so uploads " +
            "cannot go there. Tap Set up storage to fix it. " +
            "Pending files are kept."
    }
    return when (store.mode) {
        BackupMode.WIFI_ONLY -> when {
            !hasInternetNetwork(context) ->
                "Waiting for Wi-Fi. Backup option: Wi-Fi only. " +
                    "Tap Sync now to upload once on this connection."
            !isOnUnmeteredNetwork(context) ->
                "Waiting for Wi-Fi, you are on mobile data. " +
                    "Backup option: Wi-Fi only. Tap Sync now to " +
                    "upload once on mobile data, or choose " +
                    "Wi-Fi + mobile data."
            else -> null
        }
        BackupMode.CHARGING_ONLY ->
            if (!isChargingNow(context)) {
                "Waiting for charging. Backup option: Charging only. " +
                    "Tap Sync now to upload once without charging."
            } else if (!hasInternetNetwork(context)) {
                "Waiting for internet connection. Backup option: " +
                    "Charging only."
            } else null
        BackupMode.WIFI_AND_MOBILE ->
            if (!hasInternetNetwork(context)) {
                "Waiting for internet connection. Backup option: " +
                    "Wi-Fi + mobile data."
            } else null
    }
}

/**
 * Triggers a sync check while the app is running when photos or videos
 * change. MainActivity registers the returned observer on the Images
 * collection; the Video collection is registered here on the same
 * observer instance, because this file is the only one that may change
 * for video backup. unregisterContentObserver(observer) in MainActivity
 * removes every registration for the observer, so both are cleaned up.
 * Coordinator note: the tidy end state is MainActivity registering both
 * collections and this self-registration being removed.
 */
fun autoSyncContentObserver(context: Context): ContentObserver {
    val appContext = context.applicationContext
    var lastTriggerMs = 0L
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            // Recording / media scans fire many changes in a burst; one
            // queued worker re-queries everything when it runs anyway.
            val now = System.currentTimeMillis()
            if (now - lastTriggerMs < 10_000L) return
            lastTriggerMs = now
            val store = AutoSyncStore(appContext)
            if (store.enabled && !store.paused) {
                AutoSyncScheduler.syncNow(appContext, force = false)
            }
        }
    }
    try {
        appContext.contentResolver.registerContentObserver(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer
        )
    } catch (_: Exception) { }
    return observer
}

private data class PendingMedia(
    val id: Long,
    val kind: MediaKind,
    val name: String,
    val uri: Uri,
    val size: Long,
    val dateAddedSec: Long,
    val mimeType: String
) {
    val key: String get() = "${kind.keyPrefix}:$id"
}

/**
 * Pending = in MediaStore, past the baseline, not already backed up and
 * not marked too-large. Callers must check permission first; without it
 * the query throws and this honestly returns empty rather than crashing.
 */
private fun queryPending(
    context: Context,
    store: AutoSyncStore,
    kind: MediaKind,
    limit: Int
): List<PendingMedia> {
    val done = store.uploadedKeys() + store.tooLargeKeys()
    val collection = if (kind == MediaKind.PHOTO) {
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    } else {
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    }
    val projection = arrayOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.DATE_ADDED,
        MediaStore.MediaColumns.MIME_TYPE
    )
    val clauses = mutableListOf<String>()
    val args = mutableListOf<String>()
    // Backup on means ALL photos and ALL videos auto-upload: the
    // baseline is 0 by default and only a legacy stored baseline
    // filters photos. Videos are deduped by id+hash, never by date.
    if (kind == MediaKind.PHOTO && store.baselineSec > 0) {
        clauses.add("${MediaStore.MediaColumns.DATE_ADDED} > ?")
        args.add(store.baselineSec.toString())
    }
    if (Build.VERSION.SDK_INT >= 29) {
        // Skip captures still being written (e.g. a video recording).
        clauses.add("${MediaStore.MediaColumns.IS_PENDING} = 0")
    }
    val result = mutableListOf<PendingMedia>()
    try {
        context.contentResolver.query(
            collection, projection,
            clauses.takeIf { it.isNotEmpty() }?.joinToString(" AND "),
            args.takeIf { it.isNotEmpty() }?.toTypedArray(),
            "${MediaStore.MediaColumns.DATE_ADDED} ASC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
            val dateIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
            val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
            while (cursor.moveToNext() && result.size < limit) {
                val id = cursor.getLong(idIdx)
                if ("${kind.keyPrefix}:$id" in done) continue
                val name = (if (nameIdx >= 0) cursor.getString(nameIdx) else null)
                    ?.takeIf { it.isNotBlank() }
                    ?: if (kind == MediaKind.PHOTO) "photo_$id.jpg" else "video_$id.mp4"
                result.add(
                    PendingMedia(
                        id = id, kind = kind, name = name,
                        uri = ContentUris.withAppendedId(collection, id),
                        size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L,
                        dateAddedSec = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L,
                        mimeType = (if (mimeIdx >= 0) cursor.getString(mimeIdx) else null)
                            ?.takeIf { it.isNotBlank() }
                            ?: if (kind == MediaKind.PHOTO) "image/jpeg" else "video/mp4"
                    )
                )
            }
        }
    } catch (_: Exception) { }
    return result
}

data class AutoSyncCounts(
    /** Null when that kind's permission is missing: unknown, not zero. */
    val photoPending: Int?,
    val videoPending: Int?,
    val photoBackedUp: Int,
    val videoBackedUp: Int,
    /** True when a pending count hit the scan cap and may be higher. */
    val pendingCapped: Boolean
)

private const val COUNT_LIMIT = 5000

fun autoSyncCounts(context: Context): AutoSyncCounts {
    val store = AutoSyncStore(context)
    val access = mediaAccess(context)
    val photos = if (access.photoAccess) {
        queryPending(context, store, MediaKind.PHOTO, COUNT_LIMIT).size
    } else null
    val videos = if (access.videoAccess) {
        queryPending(context, store, MediaKind.VIDEO, COUNT_LIMIT).size
    } else null
    return AutoSyncCounts(
        photoPending = photos,
        videoPending = videos,
        photoBackedUp = store.uploadedCount(MediaKind.PHOTO),
        videoBackedUp = store.uploadedCount(MediaKind.VIDEO),
        pendingCapped = photos == COUNT_LIMIT || videos == COUNT_LIMIT
    )
}

fun autoSyncPendingCount(context: Context): Int {
    val counts = autoSyncCounts(context)
    return (counts.photoPending ?: 0) + (counts.videoPending ?: 0)
}

/** Permission state per kind, including Android 14+ partial access. */
data class MediaAccess(
    val photoFull: Boolean,
    val videoFull: Boolean,
    /** READ_MEDIA_VISUAL_USER_SELECTED: only user-selected media is visible. */
    val partial: Boolean
) {
    val photoAccess: Boolean get() = photoFull || partial
    val videoAccess: Boolean get() = videoFull || partial
    val anyAccess: Boolean get() = photoAccess || videoAccess
}

private fun hasPermission(context: Context, name: String): Boolean =
    ContextCompat.checkSelfPermission(context, name) == PackageManager.PERMISSION_GRANTED

fun mediaAccess(context: Context): MediaAccess = when {
    Build.VERSION.SDK_INT >= 33 -> MediaAccess(
        photoFull = hasPermission(context, Manifest.permission.READ_MEDIA_IMAGES),
        videoFull = hasPermission(context, Manifest.permission.READ_MEDIA_VIDEO),
        // Declared in the manifest only if the coordinator adds
        // READ_MEDIA_VISUAL_USER_SELECTED; checking is safe either way.
        partial = Build.VERSION.SDK_INT >= 34 &&
            hasPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    )
    else -> {
        val storage = hasPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE)
        MediaAccess(photoFull = storage, videoFull = storage, partial = false)
    }
}

private fun permissionNameFor(kind: MediaKind): String = when {
    Build.VERSION.SDK_INT < 33 -> Manifest.permission.READ_EXTERNAL_STORAGE
    kind == MediaKind.PHOTO -> Manifest.permission.READ_MEDIA_IMAGES
    else -> Manifest.permission.READ_MEDIA_VIDEO
}

private fun missingPermissionNames(context: Context): List<String> {
    val access = mediaAccess(context)
    val names = mutableListOf<String>()
    if (!access.photoFull) names.add(permissionNameFor(MediaKind.PHOTO))
    if (!access.videoFull) names.add(permissionNameFor(MediaKind.VIDEO))
    return names.distinct()
}

private fun formatAutoSyncBytes(bytes: Long): String = when {
    bytes <= 0L -> "unknown size"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 ->
        String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
}

private fun countLabel(count: Int, kind: MediaKind): String =
    "$count ${if (count == 1) kind.singular else kind.plural}"

class AutoSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private sealed class UploadOutcome {
        object Success : UploadOutcome()
        data class Failed(val reason: String) : UploadOutcome()
        object TimedOut : UploadOutcome()
    }

    private class TooLargeException(val actualSize: Long) : Exception()

    override suspend fun doWork(): Result {
        // Periodic and one-time work have different unique names and
        // could otherwise run at the same time and upload the same
        // file twice. One run at a time; the other retries later.
        if (!RUNNING.compareAndSet(false, true)) return Result.retry()
        try {
            return doWorkLocked()
        } finally {
            RUNNING.set(false)
        }
    }

    private suspend fun doWorkLocked(): Result {
        val store = AutoSyncStore(applicationContext)
        store.clearCurrent()
        if (!store.enabled) {
            store.lastStatus =
                "Backup is off. Pending photos and videos are kept and " +
                    "will upload when you turn backup on."
            return Result.success()
        }
        if (store.paused) {
            store.lastStatus =
                "Backup is paused. Pending photos and videos are kept. " +
                    "Tap Resume or Sync now to continue."
            return Result.success()
        }
        val access = mediaAccess(applicationContext)
        if (!access.anyAccess) {
            // Toggle stays ON; only the status changes.
            store.lastStatus =
                "Permission needed: allow photos and videos so backup " +
                    "can see them. Backup stays on and pending files " +
                    "are kept."
            return Result.success()
        }

        val manager = TelegramClientHub.get(applicationContext)
        manager.initialize(BuildConfig.TELEGRAM_API_ID, BuildConfig.TELEGRAM_API_HASH)
        if (!manager.isAuthorized) {
            // Older logins stored API credentials on device; a worker
            // started after process death must use those too, or it
            // would wait for login forever while the app is signed in.
            val stored = TelegramApiCredentialsStore(applicationContext)
            if (stored.hasCredentials()) {
                manager.initialize(stored.apiId(), stored.apiHash())
            }
        }
        // Wait for the shared TDLib client to report a signed-in
        // account. Saved Messages readiness is not required: backup
        // goes to All Backup, and gating on Saved Messages stalled
        // backup even when Telegram was authorized.
        var waitedMs = 0L
        while (!manager.isAuthorized && waitedMs < 45_000L) {
            if (!store.enabled || store.paused) break
            delay(1000)
            waitedMs += 1000
        }
        if (!store.enabled || store.paused) {
            store.lastStatus =
                if (!store.enabled) {
                    "Backup is off. Pending photos and videos are kept."
                } else {
                    "Backup is paused. Pending photos and videos are kept."
                }
            return Result.success()
        }
        if (!manager.isAuthorized) {
            store.lastStatus =
                "Telegram login needed. Backup stays on and will start " +
                    "after you sign in. Pending files are kept."
            return if (runAttemptCount < 3) Result.retry() else Result.success()
        }

        // All Backup must be a verified forum group with its topic.
        // An old channel, a missing group or a missing topic is
        // surfaced as storage setup needed; nothing is uploaded to
        // the wrong place and there is no Saved Messages fallback.
        val storage = TelegramStorage.get(applicationContext)
        if (!autoSyncAllBackupReady(applicationContext)) {
            val layout = storage.layout()
            store.lastStatus = if (layout.allBackupChatId == 0L) {
                "Storage setup needed: the All Backup group is not " +
                    "set up yet. Open Backup settings and tap Set up " +
                    "storage. Pending files are kept."
            } else {
                "Storage setup needed: All Backup is not a verified " +
                    "forum group with its All Backup topic yet, so " +
                    "uploads cannot go there. Open Backup settings " +
                    "and tap Set up storage to fix it. Pending " +
                    "files are kept."
            }
            return Result.success()
        }
        val targetLabel = "All Backup"
        val missingNote = missingPermissionNote(access)

        // Sane batch: many photos, few videos (each can be gigabytes and
        // is stream-copied to cache before upload). Leftovers chain into
        // another run below instead of one endless worker.
        val pendingPhotos = if (access.photoAccess) {
            withContext(Dispatchers.IO) {
                queryPending(applicationContext, store, MediaKind.PHOTO, PHOTO_BATCH)
            }
        } else emptyList()
        val pendingVideos = if (access.videoAccess) {
            withContext(Dispatchers.IO) {
                queryPending(applicationContext, store, MediaKind.VIDEO, VIDEO_BATCH)
            }
        } else emptyList()
        val pending = (pendingPhotos + pendingVideos)
            .sortedWith(compareBy({ it.dateAddedSec }, { it.kind.ordinal }, { it.id }))
        val hasMore = pendingPhotos.size >= PHOTO_BATCH || pendingVideos.size >= VIDEO_BATCH

        if (pending.isEmpty()) {
            store.lastSyncMs = System.currentTimeMillis()
            store.failedCount = 0
            store.lastFailures = emptyList()
            store.lastStatus = buildString {
                append("Up to date: no new photos or videos to back up")
                val tooLarge = store.tooLargeDetails().size
                if (tooLarge > 0) {
                    append("; $tooLarge file${if (tooLarge == 1) "" else "s"} too large " +
                        "for Telegram's 2 GB limit, not retried")
                }
                if (missingNote.isNotBlank()) append("; $missingNote")
                append(". Backup option: ${store.mode.label}")
            }
            return Result.success()
        }

        val uploadedKeys = store.uploadedKeys()
        val uploadedHashes = store.uploadedHashes()
        val tooLargeKeys = store.tooLargeKeys()
        val tooLargeDetails = store.tooLargeDetails().toMutableList()
        var uploadedPhotos = 0
        var uploadedVideos = 0
        var failed = 0
        var tooLargeThisRun = 0
        var skippedDuplicates = 0
        var stoppedEarly = false
        val failures = mutableListOf<String>()

        for ((index, media) in pending.withIndex()) {
            if (store.paused || !store.enabled) { stoppedEarly = true; break }
            store.setCurrent(media.name, media.kind.singular, "Preparing", media.size, -1)
            notifyProgress(media, index + 1, pending.size, null)
            var handedOff = false
            var preparedFile: File? = null
            try {
                if (media.size > TELEGRAM_LIMIT_BYTES) {
                    throw TooLargeException(media.size)
                }
                if (media.size > 0 &&
                    applicationContext.cacheDir.usableSpace < media.size + FREE_SPACE_MARGIN
                ) {
                    throw IllegalStateException(
                        "not enough free space on this phone to prepare it " +
                            "(${formatAutoSyncBytes(media.size)}), will retry"
                    )
                }
                val (file, hash) = withContext(Dispatchers.IO) {
                    prepareCopy(media) { percent ->
                        store.setCurrent(
                            media.name, media.kind.singular, "Preparing", media.size, percent
                        )
                        if (media.kind == MediaKind.VIDEO && media.size >= LARGE_VIDEO_BYTES) {
                            notifyProgress(media, index + 1, pending.size, percent)
                        }
                    }
                }
                preparedFile = file
                if (hash in uploadedHashes) {
                    // Same content already in the cloud: never upload twice.
                    file.delete(); file.parentFile?.delete()
                    preparedFile = null
                    uploadedKeys.add(media.key)
                    skippedDuplicates++
                } else {
                    store.setCurrent(media.name, media.kind.singular, "Uploading", media.size, -1)
                    handedOff = true
                    val outcome = uploadOne(
                        media, file, storage
                    ) { percent ->
                        store.setCurrent(
                            media.name, media.kind.singular, "Uploading", media.size, percent
                        )
                        notifyProgress(media, index + 1, pending.size, percent)
                    }
                    when (outcome) {
                        UploadOutcome.Success -> {
                            uploadedKeys.add(media.key)
                            uploadedHashes.add(hash)
                            if (media.kind == MediaKind.PHOTO) uploadedPhotos++ else uploadedVideos++
                        }
                        is UploadOutcome.Failed -> {
                            failed++
                            failures.add(
                                "${media.name}: ${outcome.reason}, will retry. " +
                                    "Tap Retry to try again now."
                            )
                        }
                        UploadOutcome.TimedOut -> {
                            failed++
                            failures.add(
                                "${media.name}: upload did not finish in time; " +
                                    "it may still be sending in Telegram, check " +
                                    "before the retry to avoid a duplicate"
                            )
                        }
                    }
                }
            } catch (e: TooLargeException) {
                // Never silently skipped, never retried forever: marked,
                // listed with name and size, manual retry in the card.
                tooLargeKeys.add(media.key)
                val detail = "${media.name} (${formatAutoSyncBytes(e.actualSize)})"
                if (detail !in tooLargeDetails) tooLargeDetails.add(detail)
                tooLargeThisRun++
                preparedFile?.let { it.delete(); it.parentFile?.delete() }
            } catch (e: Exception) {
                failed++
                failures.add(
                    "${media.name}: ${e.message?.takeIf { it.isNotBlank() } ?: "could not be read"}, will retry"
                )
                if (!handedOff) preparedFile?.let { it.delete(); it.parentFile?.delete() }
            }
            store.saveUploadedKeys(uploadedKeys, uploadedHashes)
            store.saveTooLarge(tooLargeKeys, tooLargeDetails)
        }

        store.clearCurrent()
        store.lastSyncMs = System.currentTimeMillis()
        store.failedCount = failed
        store.lastFailures = failures.take(20)
        val uploaded = uploadedPhotos + uploadedVideos
        store.lastStatus = buildString {
            if (uploaded > 0) {
                append("Synced ${countLabel(uploadedPhotos, MediaKind.PHOTO)} and " +
                    "${countLabel(uploadedVideos, MediaKind.VIDEO)} to $targetLabel")
            } else if (skippedDuplicates > 0) {
                append("No new uploads to $targetLabel")
            } else {
                append("Nothing synced to $targetLabel")
            }
            if (skippedDuplicates > 0) {
                append("; $skippedDuplicates duplicate${if (skippedDuplicates == 1) "" else "s"} skipped")
            }
            if (tooLargeThisRun > 0) {
                append("; $tooLargeThisRun too large for Telegram's 2 GB limit, not retried")
            }
            if (failed > 0) append("; $failed failed, will retry")
            if (stoppedEarly) {
                append("; stopped before finishing because backup " +
                    "was turned off or paused, pending files are kept")
            }
            if (missingNote.isNotBlank()) append("; $missingNote")
            append(". Backup option: ${store.mode.label}")
        }
        notifyFinished(uploadedPhotos, uploadedVideos, failed + tooLargeThisRun, targetLabel)
        // More may be waiting beyond this batch. A forced Sync now
        // run keeps forcing its chained batches, so a large backlog
        // is not stranded by the backup option halfway through.
        if (hasMore && failed == 0 && !stoppedEarly) {
            AutoSyncScheduler.syncNow(
                applicationContext,
                force = inputData.getBoolean(AutoSyncScheduler.KEY_FORCE, false)
            )
        }
        return if (failed > 0 && runAttemptCount < 3) Result.retry() else Result.success()
    }

    private fun missingPermissionNote(access: MediaAccess): String = when {
        !access.photoAccess && !access.videoAccess ->
            "photo and video permission not granted, nothing checked"
        !access.photoAccess -> "photo permission not granted, photos not checked"
        !access.videoAccess -> "video permission not granted, videos not checked"
        access.partial && !(access.photoFull && access.videoFull) ->
            "limited access, only selected photos and videos are backed up"
        else -> ""
    }

    /**
     * Uploads one prepared file to the All Backup topic as an
     * original-quality document, with the real failure reason kept
     * per file. Photos succeed once Telegram accepts the message
     * (TDLib finishes in the background, temp copy deleted on upload
     * completion). Videos wait for TDLib to report the upload
     * complete, so a large video is only marked backed up when its
     * bytes are really there and its percent can be shown meanwhile.
     */
    private suspend fun uploadOne(
        media: PendingMedia,
        file: File,
        storage: TelegramStorage,
        onPercent: (Int) -> Unit
    ): UploadOutcome {
        val upload: suspend () -> UploadOutcome = {
            suspendCancellableCoroutine<UploadOutcome> { continuation ->
                storage.uploadToAllBackup(
                    listOf(UploadItem(file.absolutePath, media.name, media.mimeType)),
                    deleteSourcesAfterUpload = true,
                    waitForUploadComplete = media.kind == MediaKind.VIDEO,
                    onProgress = { progress ->
                        if (progress.percent in 0..100) onPercent(progress.percent)
                    }
                ) { uploadedFiles, failedFiles ->
                    if (continuation.isActive) {
                        continuation.resume(
                            if (uploadedFiles.isNotEmpty()) {
                                UploadOutcome.Success
                            } else {
                                UploadOutcome.Failed(
                                    failedFiles.firstOrNull()?.second
                                        ?.takeIf { it.isNotBlank() }
                                        ?: "upload failed"
                                )
                            }
                        )
                    }
                }
            }
        }
        return if (media.kind == MediaKind.VIDEO) {
            // A stuck upload must not hold the worker forever. On timeout
            // the message may still complete inside TDLib, so the failure
            // text warns about a possible duplicate on retry.
            withTimeoutOrNull(VIDEO_UPLOAD_TIMEOUT_MS) { upload() }
                ?: UploadOutcome.TimedOut
        } else upload()
    }

    /**
     * Stream-copies the media to cache while hashing it; TDLib needs a
     * local path. Never loads the file into memory, however large the
     * video. Throws with a user-readable reason on failure.
     */
    private fun prepareCopy(
        media: PendingMedia,
        onCopyPercent: (Int) -> Unit
    ): Pair<File, String> {
        val fallback = if (media.kind == MediaKind.PHOTO) {
            "photo_${media.id}.jpg"
        } else {
            "video_${media.id}.mp4"
        }
        val safeName = media.name.substringAfterLast('/').substringAfterLast('\\')
            .takeIf { it.isNotBlank() && it != "." && it != ".." } ?: fallback
        val dir = File(applicationContext.cacheDir, "autosync/${UUID.randomUUID()}")
            .apply { mkdirs() }
        val destination = File(dir, safeName)
        val digest = MessageDigest.getInstance("SHA-256")
        var lastPercent = -1
        try {
            val input = applicationContext.contentResolver.openInputStream(media.uri)
                ?: throw IllegalStateException("could not be opened")
            val copied = input.use { stream ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var total = 0L
                    while (true) {
                        val n = stream.read(buffer)
                        if (n <= 0) break
                        digest.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                        total += n
                        if (total > TELEGRAM_LIMIT_BYTES) throw TooLargeException(total)
                        if (media.size > 0) {
                            val percent = ((total * 100) / media.size).toInt()
                                .coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onCopyPercent(percent)
                            }
                        }
                    }
                    total
                }
            }
            if (copied <= 0L) throw IllegalStateException("file is empty or unreadable")
            if (media.size > 0 && copied < media.size) {
                // Short copy: still being written (e.g. recording) or the
                // file changed under us. Retry later, never upload a stub.
                throw IllegalStateException("file is still being written")
            }
        } catch (e: Exception) {
            destination.delete(); dir.delete()
            throw e
        }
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
            // Re-creating with the same id just refreshes name/description.
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "Photo and video auto-sync",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Progress for photo and video uploads to Telegram"
                }
            )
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

    private var lastNotifiedKey = ""
    private var lastNotifiedPercent = -100

    private fun notifyProgress(
        media: PendingMedia,
        done: Int,
        total: Int,
        percent: Int?
    ) {
        if (!notificationsAllowed()) return
        // Throttle: new file, or a percent move worth showing.
        val key = media.key
        if (key == lastNotifiedKey && percent != null &&
            percent - lastNotifiedPercent < 2 && percent != 100
        ) return
        lastNotifiedKey = key
        lastNotifiedPercent = percent ?: -100
        ensureChannel()
        val sizeText = if (media.size > 0) " · ${formatAutoSyncBytes(media.size)}" else ""
        val percentText = if (percent != null) " · $percent%" else ""
        val builder = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Syncing ${media.kind.plural} to Telegram")
            .setContentText(
                "Uploading ${media.kind.singular} $done of $total: " +
                    "${media.name}$sizeText$percentText"
            )
            .setOngoing(true)
            .setContentIntent(openAppIntent())
        if (percent != null) builder.setProgress(100, percent, false)
        else builder.setProgress(total, done, false)
        try {
            NotificationManagerCompat.from(applicationContext)
                .notify(NOTIFICATION_ID, builder.build())
        } catch (_: SecurityException) { }
    }

    private fun notifyFinished(
        uploadedPhotos: Int,
        uploadedVideos: Int,
        problems: Int,
        targetLabel: String
    ) {
        if (!notificationsAllowed()) return
        ensureChannel()
        val synced = "Synced ${countLabel(uploadedPhotos, MediaKind.PHOTO)} and " +
            "${countLabel(uploadedVideos, MediaKind.VIDEO)} to $targetLabel"
        val text = if (problems > 0) "$synced, $problems need attention" else synced
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Photo and video auto-sync")
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        try {
            NotificationManagerCompat.from(applicationContext)
                .notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) { }
    }

    companion object {
        private val RUNNING = AtomicBoolean(false)
        private const val CHANNEL_ID = "telecloud_autosync"
        private const val NOTIFICATION_ID = 4201
        private const val PHOTO_BATCH = 50
        private const val VIDEO_BATCH = 5
        /** Telegram document size limit used by this app. */
        private const val TELEGRAM_LIMIT_BYTES = 2L * 1024 * 1024 * 1024
        private const val LARGE_VIDEO_BYTES = 50L * 1024 * 1024
        private const val FREE_SPACE_MARGIN = 64L * 1024 * 1024
        private const val VIDEO_UPLOAD_TIMEOUT_MS = 60L * 60 * 1000
    }
}

/**
 * Backup card used in Settings (and reusable on Home). The toggle is
 * the only on/off control and defaults ON. Status always says exactly
 * one of: uploading file with percent, pending counts, up to date, or
 * the plain waiting reason with its one-tap fix. Exactly three backup
 * options are offered as equal pills; there are no separate Wi-Fi or
 * charging toggles.
 */
@Composable
fun AutoSyncCard(telegramConnected: Boolean, onConnectTelegram: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { AutoSyncStore(context) }
    val telegramConnectedState = rememberUpdatedState(telegramConnected)
    var enabled by remember { mutableStateOf(store.enabled) }
    var paused by remember { mutableStateOf(store.paused) }
    var mode by remember { mutableStateOf(store.mode) }
    var lastSyncMs by remember { mutableLongStateOf(store.lastSyncMs) }
    var failedCount by remember { mutableIntStateOf(store.failedCount) }
    var lastStatus by remember { mutableStateOf(store.lastStatus) }
    var lastFailures by remember { mutableStateOf(store.lastFailures) }
    var tooLargeDetails by remember { mutableStateOf(store.tooLargeDetails()) }
    var counts by remember { mutableStateOf<AutoSyncCounts?>(null) }
    var access by remember { mutableStateOf(mediaAccess(context)) }
    var currentLine by remember { mutableStateOf("") }
    var allBackupReady by remember { mutableStateOf(autoSyncAllBackupReady(context)) }
    var waitingReason by remember {
        mutableStateOf(autoSyncWaitingReason(context, telegramConnected))
    }
    var permissionDenied by remember { mutableStateOf(false) }
    var setupRunning by remember { mutableStateOf(false) }
    var setupMessage by remember { mutableStateOf("") }
    var lastAutoEnqueueMs by remember { mutableLongStateOf(0L) }

    val mediaLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        access = mediaAccess(context)
        permissionDenied = results.values.any { !it } &&
            !(access.photoFull && access.videoFull)
        // Permission granted with backup on: start right away. If
        // permission is still missing the toggle stays ON and the
        // status below says permission needed.
        if (access.anyAccess && store.enabled) {
            AutoSyncScheduler.schedule(context)
            AutoSyncScheduler.syncNow(context, force = false)
        }
    }
    val notificationsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Progress notifications are optional; sync continues without them. */ }

    fun refreshStatus() {
        enabled = store.enabled
        paused = store.paused
        mode = store.mode
        allBackupReady = autoSyncAllBackupReady(context)
        waitingReason = autoSyncWaitingReason(context, telegramConnectedState.value)
        lastSyncMs = store.lastSyncMs
        failedCount = store.failedCount
        lastStatus = store.lastStatus
        lastFailures = store.lastFailures
        tooLargeDetails = store.tooLargeDetails()
        access = mediaAccess(context)
        // Hide a stale "now uploading" line if the worker died mid-file.
        currentLine = if (store.currentFile.isNotBlank() &&
            System.currentTimeMillis() - store.currentUpdatedMs < 15 * 60 * 1000L
        ) {
            buildString {
                append(store.currentPhase.ifBlank { "Uploading" })
                append(" ${store.currentKind} ${store.currentFile}")
                if (store.currentSize > 0) append(" (${formatAutoSyncBytes(store.currentSize)})")
                if (store.currentProgress in 0..100) append(": ${store.currentProgress}%")
            }
        } else ""
        // Pending counts stay visible even when backup is off, so the
        // kept backlog is never hidden.
        scope.launch {
            counts = withContext(Dispatchers.IO) { autoSyncCounts(context) }
        }
        // Self-heal while the card is open: on, able to run, files
        // pending and nothing uploading means a run should be queued.
        val pendingTotal = counts?.let {
            (it.photoPending ?: 0) + (it.videoPending ?: 0)
        } ?: 0
        val now = System.currentTimeMillis()
        if (store.enabled && !store.paused && waitingReason == null &&
            currentLine.isBlank() && pendingTotal > 0 &&
            now - lastAutoEnqueueMs > 60_000L
        ) {
            lastAutoEnqueueMs = now
            AutoSyncScheduler.syncNow(context, force = false)
        }
    }

    fun syncNowAction() {
        if (!store.enabled) {
            Toast.makeText(
                context,
                "Turn backup on first. Pending files are kept.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val hardBlock = when {
            !telegramConnectedState.value ->
                "Telegram login needed. Backup stays on."
            !access.anyAccess ->
                "Permission needed: allow photos and videos first. Backup stays on."
            !allBackupReady ->
                "Storage setup needed. Tap Set up storage first. Pending files are kept."
            else -> null
        }
        if (hardBlock != null) {
            Toast.makeText(context, hardBlock, Toast.LENGTH_LONG).show()
            refreshStatus()
            return
        }
        if (store.paused) {
            store.paused = false
            paused = false
        }
        // Forced: ignores Wi-Fi only / Charging only for this run.
        AutoSyncScheduler.syncNow(context, force = true)
        Toast.makeText(
            context,
            "Sync started. This run ignores the backup option once.",
            Toast.LENGTH_SHORT
        ).show()
        refreshStatus()
    }

    fun runStorageSetup() {
        if (setupRunning) return
        if (!telegramConnectedState.value) {
            onConnectTelegram()
            return
        }
        setupRunning = true
        setupMessage = "Setting up TeleCloud storage..."
        TelegramStorage.get(context).ensureStorage { result ->
            setupRunning = false
            refreshStatus()
            when (result) {
                is StorageResult.Success -> {
                    setupMessage =
                        "Storage is ready. Backup is starting now."
                    if (store.enabled) {
                        AutoSyncScheduler.schedule(context)
                        AutoSyncScheduler.syncNow(context, force = true)
                    }
                }
                is StorageResult.Failure -> {
                    if (autoSyncAllBackupReady(context)) {
                        setupMessage =
                            "All Backup is ready. Backup is starting now."
                        if (store.enabled) {
                            AutoSyncScheduler.syncNow(context, force = true)
                        }
                    } else {
                        setupMessage = result.message +
                            " Tap Set up storage to retry. " +
                            "Pending files are kept and backup stays on."
                    }
                }
            }
            refreshStatus()
        }
    }

    LaunchedEffect(Unit) {
        refreshStatus()
        while (true) {
            delay(5000)
            refreshStatus()
        }
    }
    // Default always-on: as soon as Telegram is connected (and media
    // permission exists) a catch-up run is queued, no toggle tap needed.
    LaunchedEffect(telegramConnected) {
        if (telegramConnected && store.enabled && mediaAccess(context).anyAccess) {
            AutoSyncScheduler.schedule(context)
            AutoSyncScheduler.syncNow(context, force = false)
        }
        refreshStatus()
    }

    val pendingTotal = counts?.let {
        (it.photoPending ?: 0) + (it.videoPending ?: 0)
    }
    val statusLine = when {
        currentLine.isNotBlank() && enabled && !paused -> currentLine
        waitingReason != null -> waitingReason.orEmpty()
        counts == null ->
            "On. Checking pending photos and videos. " +
                "Backup option: ${mode.label}."
        (pendingTotal ?: 0) > 0 ->
            "On. $pendingTotal file${if (pendingTotal == 1) "" else "s"} " +
                "pending. Backup option: ${mode.label}."
        else ->
            "On. Up to date, no photos or videos pending. " +
                "Backup option: ${mode.label}."
    }

    WhiteCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(54.dp).clip(CircleShape).background(TcSegmentTrackNow),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.CloudUpload, null, tint = TcInkNow,
                        modifier = Modifier.size(27.dp)
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Auto backup",
                        fontWeight = FontWeight.SemiBold, fontSize = 16.sp
                    )
                    Text(
                        if (allBackupReady) {
                            "All photos and videos back up to the All Backup " +
                                "topic in your TeleCloud All Backup group, " +
                                "in original quality"
                        } else {
                            "All photos and videos back up to the All Backup " +
                                "topic in original quality. Storage setup " +
                                "is needed before uploads can go there."
                        },
                        color = TcMutedNow, fontSize = 13.sp, lineHeight = 18.sp
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Switch(checked = enabled, onCheckedChange = { turnOn ->
                        // Toggling ON immediately enqueues and starts a
                        // forced catch-up. Toggling OFF pauses uploads
                        // and keeps the pending count.
                        setAutoBackupEnabled(context, turnOn)
                        enabled = turnOn
                        paused = store.paused
                        if (turnOn) {
                            val missing = missingPermissionNames(context)
                            if (missing.isNotEmpty()) {
                                mediaLauncher.launch(missing.toTypedArray())
                            }
                            if (Build.VERSION.SDK_INT >= 33) {
                                notificationsLauncher.launch(
                                    Manifest.permission.POST_NOTIFICATIONS
                                )
                            }
                            Toast.makeText(
                                context,
                                "Backup on. Checking pending photos and videos.",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(
                                context,
                                "Backup off. Pending files are kept.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        refreshStatus()
                    })
                    Text(
                        if (enabled) "On" else "Off",
                        color = TcMutedNow, fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Text(statusLine, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp)
            if (currentLine.isNotBlank() && (!enabled || paused)) {
                Text(
                    "Current file: $currentLine. It will finish, then " +
                        "backup stays ${if (!enabled) "off" else "paused"}.",
                    color = TcMutedNow, fontSize = 12.sp
                )
            }

            if (enabled && !telegramConnected) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(TcBlue.copy(alpha = 0.16f))
                        .pressScaleClick(onClick = onConnectTelegram).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Send, null, tint = TcBlue)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Connect Telegram to start backup",
                            fontWeight = FontWeight.SemiBold, fontSize = 14.sp
                        )
                        Text(
                            "Backup stays on. Nothing uploads until you sign in, then it starts by itself.",
                            color = TcMutedNow, fontSize = 12.sp
                        )
                    }
                    Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                }
            }

            if (enabled && !(access.photoFull && access.videoFull)) {
                Spacer(Modifier.height(10.dp))
                if (access.partial) {
                    Text(
                        "Limited access: only the photos and videos you " +
                            "selected are backed up. Allow full access " +
                            "to back up everything.",
                        color = Color(0xFFB3261E), fontSize = 13.sp
                    )
                    Spacer(Modifier.height(8.dp))
                } else if (permissionDenied) {
                    Text(
                        "Permission was denied, so the media without " +
                            "access below will not be backed up. " +
                            "Backup stays on.",
                        color = Color(0xFFB3261E), fontSize = 13.sp
                    )
                    Spacer(Modifier.height(8.dp))
                }
                PermissionRow(
                    label = "Photos",
                    state = when {
                        access.photoFull -> "Allowed"
                        access.partial -> "Selected only"
                        else -> "Not allowed"
                    },
                    showAllow = !access.photoFull,
                    onAllow = {
                        mediaLauncher.launch(
                            arrayOf(permissionNameFor(MediaKind.PHOTO))
                        )
                    }
                )
                PermissionRow(
                    label = "Videos",
                    state = when {
                        access.videoFull -> "Allowed"
                        access.partial -> "Selected only"
                        else -> "Not allowed"
                    },
                    showAllow = !access.videoFull,
                    onAllow = {
                        mediaLauncher.launch(
                            arrayOf(permissionNameFor(MediaKind.VIDEO))
                        )
                    }
                )
                Spacer(Modifier.height(4.dp))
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
                    shape = CircleShape,
                    modifier = Modifier.height(44.dp)
                ) { Text("Open settings", color = TcInkNow, fontSize = 13.sp) }
            }

            if (enabled && telegramConnected && !allBackupReady) {
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { runStorageSetup() },
                    enabled = !setupRunning,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = TcSelectedNow
                    ),
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Icon(
                        Icons.Default.Folder, null, tint = TcSelectedFgNow,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (setupRunning) "Setting up storage..." else "Set up storage",
                        color = TcSelectedFgNow, fontSize = 13.sp
                    )
                }
            }
            if (setupMessage.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(setupMessage, color = TcMutedNow, fontSize = 13.sp, lineHeight = 18.sp)
            }

            Spacer(Modifier.height(14.dp))
            Text("Backup using", fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BackupMode.entries.forEach { option ->
                    val selected = mode == option
                    Box(
                        Modifier.weight(1f).height(52.dp).clip(CircleShape)
                            .background(
                                if (selected) TcSelectedNow else TcSegmentTrackNow
                            )
                            .pressScaleClick(onClick = {
                                if (mode != option) {
                                    mode = option
                                    store.mode = option
                                    // Apply to WorkManager immediately:
                                    // hourly job updated and any queued
                                    // run replaced under the new option.
                                    AutoSyncScheduler.schedule(context)
                                    if (store.enabled && !store.paused) {
                                        AutoSyncScheduler.syncNow(
                                            context, force = false
                                        )
                                    }
                                    refreshStatus()
                                }
                            })
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            option.label,
                            color = if (selected) TcSelectedFgNow else TcInkNow,
                            fontSize = 12.sp,
                            lineHeight = 15.sp,
                            fontWeight = if (selected) {
                                FontWeight.SemiBold
                            } else FontWeight.Medium,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Sync now ignores this option once.",
                color = TcMutedNow, fontSize = 12.sp
            )

            Spacer(Modifier.height(12.dp))
            val cappedMark = if (counts?.pendingCapped == true) "+" else ""
            Text(
                buildString {
                    append(
                        when (val pending = counts?.photoPending) {
                            null -> "Photos pending unknown (no permission)"
                            0 -> "No photos pending"
                            else -> "$pending$cappedMark " +
                                "${if (pending == 1) "photo" else "photos"} pending"
                        }
                    )
                    append(" · ")
                    append(
                        when (val pending = counts?.videoPending) {
                            null -> "videos pending unknown (no permission)"
                            0 -> "no videos pending"
                            else -> "$pending$cappedMark " +
                                "${if (pending == 1) "video" else "videos"} pending"
                        }
                    )
                    if (failedCount > 0) append(" · $failedCount failed")
                },
                fontWeight = FontWeight.Medium, fontSize = 14.sp
            )
            counts?.let {
                Text(
                    "Backed up: ${countLabel(it.photoBackedUp, MediaKind.PHOTO)} · " +
                        countLabel(it.videoBackedUp, MediaKind.VIDEO),
                    color = TcMutedNow, fontSize = 13.sp
                )
            }
            val dateFormat = remember { SimpleDateFormat("d MMM, h:mm a", Locale.US) }
            Text(
                when {
                    waitingReason == null && lastStatus.isNotBlank() && lastSyncMs > 0 ->
                        "$lastStatus · last sync ${dateFormat.format(Date(lastSyncMs))}"
                    lastSyncMs > 0 ->
                        "Last sync ${dateFormat.format(Date(lastSyncMs))}"
                    else -> "Not synced yet. All existing photos and videos " +
                        "will sync in batches, duplicates are skipped."
                },
                color = TcMutedNow, fontSize = 13.sp, lineHeight = 18.sp
            )
            if (lastFailures.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("Failed last sync:", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                lastFailures.take(5).forEach {
                    Text("• $it", color = Color(0xFFB3261E), fontSize = 12.sp)
                }
                if (lastFailures.size > 5) {
                    Text(
                        "• and ${lastFailures.size - 5} more",
                        color = Color(0xFFB3261E), fontSize = 12.sp
                    )
                }
            }
            if (tooLargeDetails.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Too large for Telegram's 2 GB limit, not retried:",
                    fontWeight = FontWeight.Medium, fontSize = 13.sp
                )
                tooLargeDetails.take(5).forEach {
                    Text("• $it", color = Color(0xFFB3261E), fontSize = 12.sp)
                }
                if (tooLargeDetails.size > 5) {
                    Text(
                        "• and ${tooLargeDetails.size - 5} more",
                        color = Color(0xFFB3261E), fontSize = 12.sp
                    )
                }
                TextButton(onClick = {
                    store.clearTooLarge()
                    if (store.enabled) {
                        AutoSyncScheduler.syncNow(context, force = true)
                    }
                    Toast.makeText(
                        context,
                        "Too-large files will be tried again.",
                        Toast.LENGTH_LONG
                    ).show()
                    refreshStatus()
                }) {
                    Text("Retry too-large files", fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { syncNowAction() },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = TcSelectedNow
                    ),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Icon(
                        Icons.Default.Sync, null, tint = TcSelectedFgNow,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Sync now", color = TcSelectedFgNow, fontSize = 13.sp)
                }
                if (paused && enabled) {
                    OutlinedButton(
                        onClick = { syncNowAction() },
                        shape = CircleShape,
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Icon(
                            Icons.Default.PlayArrow, null, tint = TcInkNow,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Resume", color = TcInkNow, fontSize = 13.sp)
                    }
                } else if (lastFailures.isNotEmpty() && enabled) {
                    OutlinedButton(
                        onClick = { syncNowAction() },
                        shape = CircleShape,
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Icon(
                            Icons.Default.Refresh, null, tint = TcInkNow,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Retry", color = TcInkNow, fontSize = 13.sp)
                    }
                }
            }
            if (store.baselineSec > 0) {
                TextButton(onClick = {
                    store.baselineSec = 0
                    if (store.enabled) {
                        AutoSyncScheduler.syncNow(context, force = true)
                    }
                    Toast.makeText(
                        context,
                        "Existing photos and videos will sync too, in " +
                            "batches. Duplicates are skipped.",
                        Toast.LENGTH_LONG
                    ).show()
                    refreshStatus()
                }) {
                    Text("Upload existing photos & videos too", fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    label: String,
    state: String,
    showAllow: Boolean,
    onAllow: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "$label: $state",
            fontWeight = FontWeight.Medium, fontSize = 13.sp,
            modifier = Modifier.weight(1f)
        )
        if (showAllow) {
            OutlinedButton(
                onClick = onAllow, shape = CircleShape,
                modifier = Modifier.height(44.dp)
            ) {
                Text("Allow $label", color = TcInkNow, fontSize = 13.sp)
            }
        }
    }
}
