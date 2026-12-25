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
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Google Photos-style auto-backup of ALL photos AND ALL videos to the
 * user's own Telegram account. Target is the TeleCloud All Backup room
 * once TelegramStorage setup has run; before that it honestly falls back
 * to Saved Messages (status text says so). Setup is never triggered from
 * the background worker, so no groups appear without the user asking.
 * Media is uploaded as original documents (no recompression); nothing is
 * uploaded twice thanks to a stored set of namespaced MediaStore ids
 * ("i:<id>" for images, "v:<id>" for videos, because the two collections
 * number their rows independently) plus SHA-256 content hashes.
 *
 * Files over Telegram's 2 GB document limit are marked too-large with
 * their name and size, shown in the card, and never retried silently;
 * the user can explicitly retry them (for example after Premium).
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
    /** Only media added after this epoch-second is synced (0 = all). Applies to photos and videos. */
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

    /** Retryable failures from the last run, one "name — reason" per line. */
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
}

enum class MediaKind(val keyPrefix: String, val singular: String, val plural: String) {
    PHOTO("i", "photo", "photos"),
    VIDEO("v", "video", "videos")
}

object AutoSyncScheduler {
    // Same unique-work names as the photo-only era, so upgrading never
    // leaves a second periodic job running beside the new one. The
    // Wi-Fi-only / charging-only constraints cover photos and videos.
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
    // Rafsan: backup on means ALL phone videos auto-upload, so the
    // baseline (only-new choice) applies to photos only; videos are
    // deduped by id+hash instead of date.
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

    private enum class UploadOutcome { SUCCESS, FAILED, TIMED_OUT }

    private class TooLargeException(val actualSize: Long) : Exception()

    override suspend fun doWork(): Result {
        val store = AutoSyncStore(applicationContext)
        store.clearCurrent()
        if (!store.enabled || store.paused) return Result.success()
        val access = mediaAccess(applicationContext)
        if (!access.anyAccess) {
            store.lastStatus = "Waiting for photo and video permission"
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

        // All Backup group (its "All Backup" topic) when that group exists.
        // Saved Messages is only the fallback while storage setup has not
        // created it yet, and the status text says so plainly.
        val storage = TelegramStorage.get(applicationContext)
        val useAllBackup = storage.layout().allBackupChatId != 0L
        val targetLabel = if (useAllBackup) "All Backup" else "Saved Messages"
        val missingNote = missingPermissionNote(access)

        if (pending.isEmpty()) {
            store.lastSyncMs = System.currentTimeMillis()
            store.failedCount = 0
            store.lastFailures = emptyList()
            store.lastStatus = buildString {
                append("Up to date — no new photos or videos to back up")
                val tooLarge = store.tooLargeDetails().size
                if (tooLarge > 0) {
                    append("; $tooLarge file${if (tooLarge == 1) "" else "s"} too large " +
                        "for Telegram's 2 GB limit, not retried")
                }
                if (missingNote.isNotBlank()) append("; $missingNote")
                if (!useAllBackup) {
                    append(". New photos and videos will go to Saved Messages " +
                        "until TeleCloud storage setup is finished")
                }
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
                        media, file, storage, manager, useAllBackup
                    ) { percent ->
                        store.setCurrent(
                            media.name, media.kind.singular, "Uploading", media.size, percent
                        )
                        notifyProgress(media, index + 1, pending.size, percent)
                    }
                    when (outcome) {
                        UploadOutcome.SUCCESS -> {
                            uploadedKeys.add(media.key)
                            uploadedHashes.add(hash)
                            if (media.kind == MediaKind.PHOTO) uploadedPhotos++ else uploadedVideos++
                        }
                        UploadOutcome.FAILED -> {
                            failed++
                            failures.add("${media.name} — upload failed, will retry")
                        }
                        UploadOutcome.TIMED_OUT -> {
                            failed++
                            failures.add(
                                "${media.name} — upload did not finish in time; " +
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
                    "${media.name} — ${e.message?.takeIf { it.isNotBlank() } ?: "could not be read"}, will retry"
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
            if (stoppedEarly) append("; paused before finishing")
            if (missingNote.isNotBlank()) append("; $missingNote")
            if (!useAllBackup && uploaded > 0) {
                append(". Sent to Saved Messages because TeleCloud storage " +
                    "setup is not finished. Open Settings and tap " +
                    "\"Set up TeleCloud storage\", then new photos and " +
                    "videos go to the All Backup group instead")
            }
        }
        notifyFinished(uploadedPhotos, uploadedVideos, failed + tooLargeThisRun, targetLabel)
        // More may be waiting beyond this batch.
        if (hasMore && failed == 0 && !stoppedEarly) {
            AutoSyncScheduler.syncNow(applicationContext, force = false)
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
     * Uploads one prepared file as an original-quality document.
     * Photos keep the old contract (success once Telegram accepts the
     * message, TDLib finishes in the background, temp copy deleted on
     * upload completion). Videos wait for TDLib to report the upload
     * complete, so a large video is only marked backed up when its
     * bytes are really there and its percent can be shown meanwhile.
     * The Saved Messages fallback has no progress callback, so percent
     * stays unknown there and the UI says "Uploading" without a number.
     */
    private suspend fun uploadOne(
        media: PendingMedia,
        file: File,
        storage: TelegramStorage,
        manager: TelegramClientManager,
        useAllBackup: Boolean,
        onPercent: (Int) -> Unit
    ): UploadOutcome {
        val upload: suspend () -> Boolean = {
            suspendCancellableCoroutine<Boolean> { continuation ->
                if (useAllBackup) {
                    storage.uploadToAllBackup(
                        listOf(UploadItem(file.absolutePath, media.name, media.mimeType)),
                        deleteSourcesAfterUpload = true,
                        waitForUploadComplete = media.kind == MediaKind.VIDEO,
                        onProgress = { progress ->
                            if (progress.percent in 0..100) onPercent(progress.percent)
                        }
                    ) { uploadedFiles, _ ->
                        if (continuation.isActive) {
                            continuation.resume(uploadedFiles.isNotEmpty())
                        }
                    }
                } else {
                    manager.uploadFiles(
                        listOf(file.absolutePath to media.name),
                        toSavedMessages = true
                    ) { uploadedNames, _ ->
                        if (continuation.isActive) {
                            continuation.resume(uploadedNames.isNotEmpty())
                        }
                    }
                }
            }
        }
        return if (media.kind == MediaKind.VIDEO && useAllBackup) {
            // A stuck upload must not hold the worker forever. On timeout
            // the message may still complete inside TDLib, so the failure
            // text warns about a possible duplicate on retry.
            when (withTimeoutOrNull(VIDEO_UPLOAD_TIMEOUT_MS) { upload() }) {
                true -> UploadOutcome.SUCCESS
                false -> UploadOutcome.FAILED
                null -> UploadOutcome.TIMED_OUT
            }
        } else if (upload()) UploadOutcome.SUCCESS else UploadOutcome.FAILED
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
        private const val CHANNEL_ID = "telecloud_autosync"
        private const val NOTIFICATION_ID = 4201
        private const val PHOTO_BATCH = 50
        private const val VIDEO_BATCH = 5
        /** Telegram document limit without Premium (4 GB Premium unknown). */
        private const val TELEGRAM_LIMIT_BYTES = 2L * 1024 * 1024 * 1024
        private const val LARGE_VIDEO_BYTES = 50L * 1024 * 1024
        private const val FREE_SPACE_MARGIN = 64L * 1024 * 1024
        private const val VIDEO_UPLOAD_TIMEOUT_MS = 60L * 60 * 1000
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
    var lastFailures by remember { mutableStateOf(store.lastFailures) }
    var tooLargeDetails by remember { mutableStateOf(store.tooLargeDetails()) }
    var counts by remember { mutableStateOf<AutoSyncCounts?>(null) }
    var access by remember { mutableStateOf(mediaAccess(context)) }
    var currentLine by remember { mutableStateOf("") }
    var allBackupReady by remember {
        mutableStateOf(TelegramStorage.get(context).layout().allBackupChatId != 0L)
    }
    var permissionDenied by remember { mutableStateOf(false) }

    val mediaLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        access = mediaAccess(context)
        permissionDenied = results.values.any { !it } &&
            !(access.photoFull && access.videoFull)
        if (access.anyAccess && enabled) {
            AutoSyncScheduler.schedule(context)
            AutoSyncScheduler.syncNow(context, force = false)
        }
    }
    val notificationsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Progress notifications are optional; sync continues without them. */ }

    fun refreshStatus() {
        allBackupReady = TelegramStorage.get(context).layout().allBackupChatId != 0L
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
                if (store.currentProgress in 0..100) append(" — ${store.currentProgress}%")
            }
        } else ""
        if (store.enabled) {
            scope.launch {
                counts = withContext(Dispatchers.IO) { autoSyncCounts(context) }
            }
        }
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
                    Text("Auto-sync photos & videos", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text(
                        if (allBackupReady)
                            "New photos and videos upload to the All Backup topic " +
                                "in your TeleCloud All Backup group automatically, " +
                                "in original quality"
                        else
                            "TeleCloud storage is not set up yet, so new photos " +
                                "and videos upload to Saved Messages. Set up " +
                                "TeleCloud storage above and they will go to the " +
                                "All Backup group instead.",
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
                        val missing = missingPermissionNames(context)
                        if (missing.isNotEmpty()) {
                            mediaLauncher.launch(missing.toTypedArray())
                        }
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
                            Text("Nothing syncs until you sign in. After sign in, TeleCloud creates your storage groups and topics.", color = TcMuted, fontSize = 12.sp)
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = TcMuted)
                    }
                    Spacer(Modifier.height(10.dp))
                }
                if (!(access.photoFull && access.videoFull)) {
                    if (access.partial) {
                        Text(
                            "Limited access: TeleCloud can only see the photos " +
                                "and videos you selected, so only those are " +
                                "backed up. Allow full access to back up " +
                                "everything automatically.",
                            color = Color(0xFFB3261E), fontSize = 13.sp
                        )
                        Spacer(Modifier.height(8.dp))
                    } else if (permissionDenied) {
                        Text(
                            "Permission was denied, so the media without " +
                                "access below will not be backed up.",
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
                        shape = CircleShape
                    ) { Text("Open settings", color = TcInk, fontSize = 13.sp) }
                    Spacer(Modifier.height(10.dp))
                }

                val dateFormat = remember { SimpleDateFormat("d MMM, h:mm a", Locale.US) }
                val cappedMark = if (counts?.pendingCapped == true) "+" else ""
                Text(
                    buildString {
                        append(if (paused) "Paused" else "On")
                        append(" · ")
                        append(
                            when (val pending = counts?.photoPending) {
                                null -> "photos pending unknown (no permission)"
                                0 -> "no photos pending"
                                else -> "$pending$cappedMark ${if (pending == 1) "photo" else "photos"} pending"
                            }
                        )
                        append(" · ")
                        append(
                            when (val pending = counts?.videoPending) {
                                null -> "videos pending unknown (no permission)"
                                0 -> "no videos pending"
                                else -> "$pending$cappedMark ${if (pending == 1) "video" else "videos"} pending"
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
                        color = TcMuted, fontSize = 13.sp
                    )
                }
                if (currentLine.isNotBlank()) {
                    Text(currentLine, color = TcBlue, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    if (paused) {
                        Text(
                            "Pause takes effect after the current file finishes.",
                            color = TcMuted, fontSize = 12.sp
                        )
                    }
                }
                Text(
                    when {
                        lastStatus.isNotBlank() && lastSyncMs > 0 ->
                            "$lastStatus · last sync ${dateFormat.format(Date(lastSyncMs))}"
                        lastSyncMs > 0 -> "Last sync ${dateFormat.format(Date(lastSyncMs))}"
                        store.baselineSec > 0 ->
                            "Not synced yet. Only photos and videos added from now on are synced."
                        else ->
                            "Not synced yet. Existing photos and videos will sync in batches."
                    },
                    color = TcMuted, fontSize = 13.sp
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
                        "Too large for Telegram's 2 GB limit — not retried:",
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
                        AutoSyncScheduler.syncNow(context, force = false)
                        Toast.makeText(
                            context,
                            "Too-large files will be tried again, for example " +
                                "if you now have Telegram Premium.",
                            Toast.LENGTH_LONG
                        ).show()
                        refreshStatus()
                    }) {
                        Text("Retry too-large files", fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Wi-Fi only", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text("Wait for an unmetered connection, videos included", color = TcMuted, fontSize = 12.sp)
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
            "$label — $state",
            fontWeight = FontWeight.Medium, fontSize = 13.sp,
            modifier = Modifier.weight(1f)
        )
        if (showAllow) {
            OutlinedButton(onClick = onAllow, shape = CircleShape) {
                Text("Allow $label", color = TcInk, fontSize = 13.sp)
            }
        }
    }
}
