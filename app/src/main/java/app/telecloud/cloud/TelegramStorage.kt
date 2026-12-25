package app.telecloud.cloud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * TeleCloud storage layout inside the user's own Telegram account.
 *
 * Design (Rafsan's final storage design):
 * - One "TeleCloud" chat folder (tab) in Telegram, where Telegram allows it.
 * - Inside it, EACH category gets its OWN separate private forum supergroup
 *   ("room"): a Photos group, a Videos group, an Audio group, a Documents
 *   group, an Others group, plus a separate All Backup group. Six groups,
 *   never one merged group.
 * - Inside each group there is exactly ONE default topic, named for the
 *   category (Photos, Videos, Audio, Documents, Others, All Backup).
 *   No other default topics are created. Each user folder becomes its
 *   own separate topic inside its matching group, next to that default.
 * - There is no folder type picker. A folder created from a category
 *   screen (Gallery/Photos, Videos, Music/Audio, Documents/Files)
 *   belongs to that category. A generic folder gets its topic in the
 *   group matching the first file uploaded into it, and that group is
 *   then fixed for the folder; later files of other types still go to
 *   the same folder topic.
 * - Manual uploads auto-sort by file type into the matching room
 *   (its default category topic). Uploading while inside a folder goes to that
 *   folder's topic instead, whatever the file type.
 * - Auto-backup collects in All Backup. Copying from All Backup into a
 *   folder copies the message (forwardMessages with sendCopy = true, so
 *   no "forwarded from" header); the original stays in All Backup.
 * - Photos and videos are always sent as documents, never as photo/video
 *   messages, so Telegram does not compress or resize them.
 *
 * All Backup form: its own forum supergroup room inside the TeleCloud
 * chat folder (not Saved Messages). Reasons: it sits next to the other
 * rooms in the folder tab, its messages can be listed/copied with the
 * same topic machinery as every other room, and it does not mix backup
 * files into the user's personal Saved Messages. Saved Messages remains
 * only the honest fallback before storage setup has run.
 *
 * Honesty rules: every callback reports the real TDLib result. A failed
 * call is a Failure with Telegram's message, never a fake success.
 * Callbacks are delivered on the main thread.
 *
 * TdApi objects are built with the default constructor + field
 * assignment where the constructor arity has changed between TDLib
 * versions, so a TDLib bump is less likely to break compilation.
 */
enum class StorageCategory(val roomTitle: String, val topicIconColor: Int) {
    PHOTOS("TeleCloud Photos", 0x6FB9F0),
    VIDEOS("TeleCloud Videos", 0xFFD67E),
    AUDIO("TeleCloud Audio", 0xCB86DB),
    DOCUMENTS("TeleCloud Documents", 0x8EEE98),
    OTHERS("TeleCloud Others", 0xFF93B2)
}

sealed class StorageResult<out T> {
    data class Success<T>(val value: T) : StorageResult<T>()
    /** [partial] carries whatever was really created/known before failing. */
    data class Failure<T>(val message: String, val partial: T? = null) : StorageResult<T>()
}

/**
 * Snapshot of the persisted layout. Chat id 0 / folder id 0 = not set up.
 * [sectorTopicIds] keys are "ROOMKEY|Topic" (room key = category name, or
 * "ALL_BACKUP"); only the one default topic per group is created now, but
 * entries for the extra topics an older version created may still be
 * present until cleanup removes them. [chatFolderWarning] is the real
 * reason the TeleCloud tab could not be created/updated; when it is not
 * blank the tab must not be claimed to hold the groups, even if an older
 * tab id is still persisted. [topicCleanupStatus] is the honest result
 * of the last legacy extra-topic cleanup pass ("" = not run yet).
 */
data class StorageLayout(
    val chatFolderId: Int = 0,
    val roomChatIds: Map<StorageCategory, Long> = emptyMap(),
    val allBackupChatId: Long = 0L,
    val sectorTopicIds: Map<String, Int> = emptyMap(),
    val chatFolderWarning: String = "",
    val topicCleanupStatus: String = "",
    val logoStatus: String = "",
    val logoDoneChatIds: Set<Long> = emptySet()
) {
    val isSetUp: Boolean
        get() = allBackupChatId != 0L &&
            StorageCategory.entries.all { (roomChatIds[it] ?: 0L) != 0L }
    val hasChatFolderTab: Boolean get() = chatFolderId != 0
    /** True only when every group has its one default topic recorded. */
    val hasDefaultTopics: Boolean
        get() = StorageRouting.DEFAULT_TOPICS.all { (roomKey, topics) ->
            topics.all { (sectorTopicIds[StorageRouting.sectorKey(roomKey, it)] ?: 0) != 0 }
        }
    /** Older name kept for callers; means [hasDefaultTopics]. */
    val hasSectorTopics: Boolean get() = hasDefaultTopics
    fun defaultTopicId(roomKey: String): Int? =
        sectorTopicIds[
            StorageRouting.sectorKey(roomKey, StorageRouting.defaultSectorFor(roomKey))
        ]?.takeIf { it != 0 }
    fun sectorTopicId(roomKey: String, sector: String): Int? =
        sectorTopicIds[StorageRouting.sectorKey(roomKey, sector)]?.takeIf { it != 0 }
}

/** One visible setup step, for honest progress UI. */
data class SetupProgress(
    val message: String,
    val completedSteps: Int,
    val totalSteps: Int,
    val isWarning: Boolean = false
)

/**
 * Pure routing rules: file type to category group, folder type to category
 * group, and the one default topic created inside each group. No
 * Android or TDLib types, so this is unit-testable as-is; [selfCheck]
 * returns the list of failed cases (empty = all routing cases pass).
 */
object StorageRouting {
    const val ALL_BACKUP_KEY = "ALL_BACKUP"

    /**
     * Default topic of a group: general uploads of that category land
     * there. The Photos group has a "Photos" topic, the Videos group a
     * "Videos" topic, and so on; All Backup has an "All Backup" topic
     * where auto-backup lands.
     */
    fun defaultSectorFor(roomKey: String): String = when (roomKey) {
        StorageCategory.PHOTOS.name -> "Photos"
        StorageCategory.VIDEOS.name -> "Videos"
        StorageCategory.AUDIO.name -> "Audio"
        StorageCategory.DOCUMENTS.name -> "Documents"
        StorageCategory.OTHERS.name -> "Others"
        else -> "All Backup"
    }

    /**
     * The only topics setup creates: exactly ONE default topic per
     * group, named for its category. User folders add their own
     * separate topic in the matching group on top of this one.
     */
    val DEFAULT_TOPICS: Map<String, List<String>> = linkedMapOf(
        StorageCategory.PHOTOS.name to listOf("Photos"),
        StorageCategory.VIDEOS.name to listOf("Videos"),
        StorageCategory.AUDIO.name to listOf("Audio"),
        StorageCategory.DOCUMENTS.name to listOf("Documents"),
        StorageCategory.OTHERS.name to listOf("Others"),
        ALL_BACKUP_KEY to listOf("All Backup")
    )

    /** Older name kept for callers; same one-default-topic map. */
    val DEFAULT_SECTORS: Map<String, List<String>> get() = DEFAULT_TOPICS

    /**
     * Extra default topics an older version created inside each group.
     * Setup cleans these up best-effort (see TelegramStorage cleanup):
     * only a topic that is proven app-created from the persisted layout
     * and proven to hold no routed files is deleted or closed. The
     * default topic and user folder topics are never in this list for
     * their own group, and are additionally guarded by id at cleanup.
     */
    val LEGACY_EXTRA_TOPICS: Map<String, List<String>> = linkedMapOf(
        StorageCategory.PHOTOS.name to listOf("Camera", "Screenshots"),
        StorageCategory.VIDEOS.name to listOf("Camera", "Downloads"),
        StorageCategory.AUDIO.name to listOf("Music", "Voice"),
        StorageCategory.DOCUMENTS.name to listOf("PDFs", "Office"),
        StorageCategory.OTHERS.name to listOf("Apps", "Archives"),
        ALL_BACKUP_KEY to listOf("Photos", "Videos")
    )

    fun sectorKey(roomKey: String, sector: String): String = "$roomKey|$sector"

    /** File type to category group. MIME type first, extension fallback. */
    fun classify(fileName: String, mimeType: String = ""): StorageCategory {
        val mime = mimeType.lowercase().substringBefore(';').trim()
        when {
            mime.startsWith("image/") -> return StorageCategory.PHOTOS
            mime.startsWith("video/") -> return StorageCategory.VIDEOS
            mime.startsWith("audio/") -> return StorageCategory.AUDIO
            mime == "application/pdf" || mime.startsWith("text/") ||
                mime.contains("msword") || mime.contains("officedocument") ||
                mime.contains("opendocument") || mime.contains("epub") ||
                mime.contains("rtf") || mime.contains("csv") ->
                return StorageCategory.DOCUMENTS
            // APK/ZIP and friends are Others even when a picker labels
            // them with a document-ish MIME type.
            mime.contains("android.package-archive") || mime.contains("zip") ||
                mime.contains("x-rar") || mime.contains("x-7z") ||
                mime.contains("x-tar") || mime.contains("gzip") ->
                return StorageCategory.OTHERS
        }
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif",
            "avif", "tif", "tiff", "svg" -> StorageCategory.PHOTOS
            "mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v", "ts", "wmv" ->
                StorageCategory.VIDEOS
            "mp3", "wav", "ogg", "oga", "opus", "m4a", "m4b", "flac", "aac",
            "amr", "wma" -> StorageCategory.AUDIO
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md",
            "csv", "rtf", "odt", "ods", "odp", "epub" -> StorageCategory.DOCUMENTS
            // apk/aab/zip/rar/7z and anything unknown.
            else -> StorageCategory.OTHERS
        }
    }

    /**
     * Category a folder belongs to, inferred from where it was created,
     * never picked by the user: a folder made on the Gallery/Photos
     * screen belongs to Photos, on Videos to Videos, on Music/Audio to
     * Audio, on Documents/Files to Documents, on Others to Others.
     * Returns null for a generic folder (created outside a category
     * screen, stored as "mixed"/blank): its group is decided by the
     * first file uploaded into it, then fixed.
     */
    fun categoryForFolderContext(context: String): StorageCategory? =
        when (context.trim().lowercase()) {
            "gallery", "image", "images", "photo", "photos", "picture", "pictures" ->
                StorageCategory.PHOTOS
            "video", "videos", "movie", "movies" -> StorageCategory.VIDEOS
            "audio", "music", "song", "songs", "voice" -> StorageCategory.AUDIO
            "files", "file", "document", "documents", "doc", "docs", "pdf", "office" ->
                StorageCategory.DOCUMENTS
            "other", "others" -> StorageCategory.OTHERS
            else -> null
        }

    /**
     * Older non-null form kept for existing callers. Note it maps a
     * generic folder to Others, so new code should prefer
     * [categoryForFolderContext] and let the first upload decide.
     * TelegramStorage itself ignores an Others hint for a folder whose
     * stored context is generic, so uploads still infer correctly.
     */
    fun categoryForFolderType(folderType: String): StorageCategory =
        categoryForFolderContext(folderType) ?: StorageCategory.OTHERS

    /** Routing cases; returns descriptions of any that fail. */
    fun selfCheck(): List<String> {
        val failures = mutableListOf<String>()
        fun expect(name: String, mime: String, want: StorageCategory) {
            val got = classify(name, mime)
            if (got != want) failures.add("$name ($mime): want $want, got $got")
        }
        expect("IMG_0001.jpg", "image/jpeg", StorageCategory.PHOTOS)
        expect("shot.png", "", StorageCategory.PHOTOS)
        expect("clip.mp4", "video/mp4", StorageCategory.VIDEOS)
        expect("movie.mkv", "", StorageCategory.VIDEOS)
        expect("song.mp3", "audio/mpeg", StorageCategory.AUDIO)
        expect("voice.opus", "", StorageCategory.AUDIO)
        expect("notes.pdf", "application/pdf", StorageCategory.DOCUMENTS)
        expect("sheet.xlsx", "", StorageCategory.DOCUMENTS)
        expect("book.epub", "", StorageCategory.DOCUMENTS)
        expect("app.apk", "application/vnd.android.package-archive", StorageCategory.OTHERS)
        expect("backup.zip", "application/zip", StorageCategory.OTHERS)
        expect("data.bin", "", StorageCategory.OTHERS)
        if (categoryForFolderContext("Gallery") != StorageCategory.PHOTOS)
            failures.add("folder made on Gallery must belong to Photos group")
        if (categoryForFolderContext("Videos") != StorageCategory.VIDEOS)
            failures.add("folder made on Videos must belong to Videos group")
        if (categoryForFolderContext("Music") != StorageCategory.AUDIO)
            failures.add("folder made on Music must belong to Audio group")
        if (categoryForFolderContext("Files") != StorageCategory.DOCUMENTS)
            failures.add("folder made on Files must belong to Documents group")
        if (categoryForFolderContext("mixed") != null)
            failures.add("generic folder must wait for its first upload")
        if (categoryForFolderContext("") != null)
            failures.add("folder with no context must wait for its first upload")
        DEFAULT_TOPICS.forEach { (roomKey, topics) ->
            if (topics.size != 1)
                failures.add("group $roomKey must have exactly one default topic")
            if (defaultSectorFor(roomKey) !in topics)
                failures.add("default topic missing for $roomKey")
            val extras = LEGACY_EXTRA_TOPICS[roomKey].orEmpty()
            if (extras.any { it in topics })
                failures.add("legacy cleanup list for $roomKey contains its default topic")
        }
        if (DEFAULT_TOPICS.size != 6)
            failures.add("there must be exactly 6 groups with a default topic")
        return failures
    }
}

/** A user folder mapped to a forum topic inside a category room. */
data class FolderTopicMapping(
    val folderKey: String,
    val folderName: String,
    val category: StorageCategory,
    val roomChatId: Long,
    val topicId: Int
)

data class UploadItem(
    val localPath: String,
    val fileName: String,
    val mimeType: String = ""
)

enum class UploadPhase { UPLOADING, DONE, FAILED }

data class UploadProgress(
    val index: Int,
    val total: Int,
    val fileName: String,
    /** 0-100 from TDLib's uploaded byte count; -1 while unknown. */
    val percent: Int,
    val phase: UploadPhase,
    val message: String = ""
)

data class UploadedFile(
    val fileName: String,
    val chatId: Long,
    val topicId: Int?,
    val messageId: Long,
    val category: StorageCategory?
)

data class StorageFilePage(
    val files: List<TelegramCloudFile>,
    /** Pass back as fromMessageId for the next (older) page; 0 = no more. */
    val nextFromMessageId: Long,
    val canLoadMore: Boolean
)

class TelegramStorage(
    context: Context,
    private val manager: TelegramClientManager
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())

    // Chat folders seen via UpdateChatFolders, for adopting an existing
    // "TeleCloud" tab after a reinstall (when no id is persisted yet).
    @Volatile private var knownChatFolders: List<TdApi.ChatFolderInfo> = emptyList()

    // Source temp files to delete only once TDLib finished uploading them,
    // keyed by absolute local path (same rule as TelegramClientManager).
    private val pendingSourceDeletes = ConcurrentHashMap.newKeySet<String>()
    // Live upload progress observers keyed by absolute local path.
    private val uploadObservers =
        ConcurrentHashMap<String, (percent: Int, completed: Boolean) -> Unit>()

    private val updateListener: (TdApi.Object) -> Unit = { update ->
        when (update) {
            is TdApi.UpdateChatFolders -> knownChatFolders = update.chatFolders.toList()
            is TdApi.UpdateFile -> onFileUpdate(update.file)
            else -> Unit
        }
    }

    init { manager.addUpdateListener(updateListener) }

    companion object {
        private const val PREFS_NAME = "telecloud_telegram_storage"
        const val CHAT_FOLDER_NAME = "TeleCloud"
        const val ALL_BACKUP_TITLE = "TeleCloud All Backup"

        @Volatile private var instance: TelegramStorage? = null

        fun get(context: Context): TelegramStorage =
            instance ?: synchronized(this) {
                instance ?: TelegramStorage(
                    context.applicationContext,
                    TelegramClientHub.get(context.applicationContext)
                ).also { instance = it }
            }

        /** File type to category group. See [StorageRouting.classify]. */
        fun classify(fileName: String, mimeType: String = ""): StorageCategory =
            StorageRouting.classify(fileName, mimeType)
    }

    // ---------- persisted layout ----------

    fun layout(): StorageLayout {
        val rooms = mutableMapOf<StorageCategory, Long>()
        try {
            val raw = JSONObject(prefs.getString("rooms", "{}") ?: "{}")
            StorageCategory.entries.forEach { category ->
                val id = raw.optLong(category.name, 0L)
                if (id != 0L) rooms[category] = id
            }
        } catch (_: Exception) { }
        val sectors = mutableMapOf<String, Int>()
        try {
            val raw = JSONObject(prefs.getString("sector_topics", "{}") ?: "{}")
            raw.keys().forEach { key ->
                val id = raw.optInt(key, 0)
                if (id != 0) sectors[key] = id
            }
        } catch (_: Exception) { }
        return StorageLayout(
            chatFolderId = prefs.getInt("chat_folder_id", 0),
            roomChatIds = rooms,
            allBackupChatId = prefs.getLong("all_backup_chat_id", 0L),
            sectorTopicIds = sectors,
            chatFolderWarning = prefs.getString("chat_folder_warning", "").orEmpty(),
            topicCleanupStatus = prefs.getString("topic_cleanup_status", "").orEmpty(),
            logoStatus = prefs.getString("logo_status", "").orEmpty(),
            logoDoneChatIds = prefs.getString("logo_done_chat_ids", "").orEmpty()
                .split(",").mapNotNull { it.trim().toLongOrNull() }.toSet()
        )
    }

    /** True once every room + All Backup exist (chat-folder tab optional). */
    fun isSetUp(): Boolean = layout().isSetUp

    private fun persistLayout(layout: StorageLayout) {
        val rooms = JSONObject()
        layout.roomChatIds.forEach { (category, id) -> rooms.put(category.name, id) }
        val sectors = JSONObject()
        layout.sectorTopicIds.forEach { (key, id) -> sectors.put(key, id) }
        prefs.edit()
            .putInt("chat_folder_id", layout.chatFolderId)
            .putString("rooms", rooms.toString())
            .putLong("all_backup_chat_id", layout.allBackupChatId)
            .putString("sector_topics", sectors.toString())
            .putString("chat_folder_warning", layout.chatFolderWarning)
            .putString("topic_cleanup_status", layout.topicCleanupStatus)
            .putString("logo_status", layout.logoStatus)
            .putString("logo_done_chat_ids", layout.logoDoneChatIds.joinToString(","))
            .commit()
    }

    fun folderMappings(): List<FolderTopicMapping> {
        val raw = prefs.getString("folder_topics", "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val category = try {
                    StorageCategory.valueOf(item.optString("category", "OTHERS"))
                } catch (_: Exception) { StorageCategory.OTHERS }
                val key = item.optString("folderKey", "")
                val roomChatId = item.optLong("roomChatId", 0L)
                val topicId = item.optInt("topicId", 0)
                if (key.isBlank() || roomChatId == 0L || topicId == 0) null
                else FolderTopicMapping(
                    key, item.optString("folderName", key), category, roomChatId, topicId
                )
            }
        } catch (_: Exception) { emptyList() }
    }

    fun folderMapping(folderKey: String): FolderTopicMapping? =
        folderMappings().firstOrNull { it.folderKey == folderKey }

    private fun persistFolderMapping(mapping: FolderTopicMapping) {
        val next = folderMappings().filterNot { it.folderKey == mapping.folderKey } + mapping
        val array = JSONArray()
        next.forEach { item ->
            array.put(
                JSONObject()
                    .put("folderKey", item.folderKey)
                    .put("folderName", item.folderName)
                    .put("category", item.category.name)
                    .put("roomChatId", item.roomChatId)
                    .put("topicId", item.topicId)
            )
        }
        prefs.edit().putString("folder_topics", array.toString()).commit()
    }

    /** Forgets the local mapping only; the Telegram topic is not deleted. */
    fun forgetFolder(folderKey: String) {
        val next = folderMappings().filterNot { it.folderKey == folderKey }
        val array = JSONArray()
        next.forEach { item ->
            array.put(
                JSONObject()
                    .put("folderKey", item.folderKey)
                    .put("folderName", item.folderName)
                    .put("category", item.category.name)
                    .put("roomChatId", item.roomChatId)
                    .put("topicId", item.topicId)
            )
        }
        prefs.edit().putString("folder_topics", array.toString()).commit()
    }

    // ---------- low-level send helpers ----------

    private fun <T> post(callback: (StorageResult<T>) -> Unit, result: StorageResult<T>) {
        mainHandler.post { callback(result) }
    }

    private fun notReadyMessage(): String =
        if (!manager.isAuthorized) "Telegram is not connected. Sign in first."
        else "Telegram client is not ready yet. Try again in a moment."

    /** Sends one function; Failure carries Telegram's own error message. */
    private fun send(
        function: TdApi.Function<*>,
        handler: (TdApi.Object?, String?) -> Unit
    ) {
        if (!manager.isAuthorized) { handler(null, notReadyMessage()); return }
        val sent = manager.sendRaw(function) { result ->
            if (result is TdApi.Error) handler(null, result.message) else handler(result, null)
        }
        if (!sent) handler(null, notReadyMessage())
    }

    // ---------- ensure rooms + chat folder tab ----------

    // Setup runs once at a time; extra callers (login hook + manual button
    // + upload) join the same run instead of racing to create duplicates.
    private val setupLock = Any()
    private var setupRunning = false
    private val setupWaiters = mutableListOf<(StorageResult<StorageLayout>) -> Unit>()
    private val setupProgressListeners = mutableListOf<(SetupProgress) -> Unit>()
    // Existing chats indexed by exact title once per setup run, for adopting
    // groups created by an earlier install/run when the mapping was lost.
    private var chatIndex: List<TdApi.Chat>? = null

    fun ensureStorage(callback: (StorageResult<StorageLayout>) -> Unit) =
        ensureStorage(onProgress = {}, callback = callback)

    /**
     * Creates whatever is missing, step by step with visible progress:
     * the 5 separate category groups (Photos, Videos, Audio, Documents,
     * Others), the separate All Backup group, the one default topic
     * inside each group, cleanup of the extra default topics an older
     * version created, folder topics for folders whose group is already
     * known, and the "TeleCloud" chat folder tab containing all six
     * groups where Telegram allows it.
     *
     * Idempotent and resumable: every created group/topic is persisted
     * immediately, existing groups are verified and reused, and when the
     * local mapping was lost (reinstall, cleared data) existing chats are
     * searched by exact title and adopted before anything new is created.
     * A failure reports Telegram's real reason with the partial layout;
     * retrying reuses everything already created, so no duplicates.
     * The tab is the one optional piece: if Telegram refuses it (chat
     * folder limit), setup still succeeds for groups/topics and the
     * reason, with what to do about it, is kept in
     * [StorageLayout.chatFolderWarning] for the UI. Cleanup of legacy
     * extra topics is best-effort and never fails setup; its honest
     * result is kept in [StorageLayout.topicCleanupStatus].
     */
    fun ensureStorage(
        onProgress: (SetupProgress) -> Unit,
        callback: (StorageResult<StorageLayout>) -> Unit
    ) {
        synchronized(setupLock) {
            if (setupRunning) {
                setupWaiters.add(callback)
                setupProgressListeners.add(onProgress)
                return
            }
            setupRunning = true
        }
        if (!manager.isAuthorized) {
            finishSetup(StorageResult.Failure(notReadyMessage(), layout()), onProgress, callback)
            return
        }
        chatIndex = null
        val current = layout()
        val rooms = current.roomChatIds.toMutableMap()
        var allBackupChatId = current.allBackupChatId
        val sectorTopicIds = current.sectorTopicIds.toMutableMap()
        var chatFolderId = current.chatFolderId
        var chatFolderWarning = current.chatFolderWarning
        var topicCleanupStatus = current.topicCleanupStatus
        var logoStatus = current.logoStatus
        val logoDoneChatIds = current.logoDoneChatIds.toMutableSet()

        // Work list: each category group separately, All Backup last.
        val work = mutableListOf<Triple<String, StorageCategory?, String>>()
        StorageCategory.entries.forEach { work.add(Triple(it.name, it, it.roomTitle)) }
        work.add(Triple(StorageRouting.ALL_BACKUP_KEY, null, ALL_BACKUP_TITLE))

        // Existing user folders get their topic backfilled during setup
        // only when their group is already known: a topic mapping exists
        // (group fixed), or the folder was created from a category
        // screen. A generic folder with no topic yet is left alone here;
        // its topic is created in the group matching its first upload.
        val allFolders = try {
            CloudFolderStore(appContext).load()
        } catch (_: Exception) { emptyList() }
        val foldersToBackfill = allFolders.filter { folder ->
            folderMapping(folder.id) != null ||
                StorageRouting.categoryForFolderContext(folder.category) != null
        }
        val genericFoldersWaiting = allFolders.size - foldersToBackfill.size
        val totalSteps = work.size * 2 +
            StorageRouting.DEFAULT_TOPICS.values.sumOf { it.size } +
            StorageRouting.LEGACY_EXTRA_TOPICS.values.sumOf { it.size } +
            foldersToBackfill.size + 1
        var completedSteps = 0
        fun progress(message: String, warning: Boolean = false) {
            val event = SetupProgress(message, completedSteps, totalSteps, warning)
            mainHandler.post {
                onProgress(event)
                synchronized(setupLock) { setupProgressListeners.toList() }
                    .forEach { it(event) }
            }
        }
        fun snapshot() = StorageLayout(
            chatFolderId, rooms.toMap(), allBackupChatId,
            sectorTopicIds.toMap(), chatFolderWarning, topicCleanupStatus,
            logoStatus, logoDoneChatIds.toSet()
        )
        fun fail(message: String) {
            persistLayout(snapshot())
            progress(message, warning = true)
            finishSetup(StorageResult.Failure(message, snapshot()), onProgress, callback)
        }

        // Phase 3: TeleCloud tab (optional piece, warning instead of failure).
        fun tabPhase() {
            progress("Putting the 6 groups into the \"$CHAT_FOLDER_NAME\" tab")
            ensureChatFolderTab(snapshot()) { result ->
                when (result) {
                    is StorageResult.Success -> {
                        chatFolderId = result.value.chatFolderId
                        chatFolderWarning = ""
                    }
                    is StorageResult.Failure -> {
                        chatFolderWarning = result.message
                        // Keep a real tab id Telegram returned, but the
                        // warning stays, so the tab is not claimed to
                        // hold the 6 groups until a retry confirms it.
                        result.partial?.chatFolderId
                            ?.takeIf { it != 0 }?.let { chatFolderId = it }
                    }
                }
                completedSteps++
                persistLayout(snapshot())
                progress(
                    if (chatFolderWarning.isBlank())
                        "TeleCloud storage is ready: 6 groups, each with its " +
                            "default topic, in the \"$CHAT_FOLDER_NAME\" tab."
                    else
                        "Groups and default topics are ready. $chatFolderWarning",
                    warning = chatFolderWarning.isNotBlank()
                )
                finishSetup(StorageResult.Success(snapshot()), onProgress, callback)
            }
        }

        // Phase 2b: one separate topic per existing user folder, inside
        // the matching category group. Idempotent: ensureFolderTopic
        // verifies/adopts an existing topic before creating anything.
        lateinit var folderStep: (Int) -> Unit
        folderStep = { index ->
            if (index >= foldersToBackfill.size) {
                if (genericFoldersWaiting > 0) {
                    progress(
                        "$genericFoldersWaiting folder(s) have no topic yet. " +
                            "Each gets its topic in the group matching the " +
                            "first file uploaded into it."
                    )
                }
                tabPhase()
            } else {
                val folder = foldersToBackfill[index]
                val category = folderMapping(folder.id)?.category
                    ?: StorageRouting.categoryForFolderContext(folder.category)
                    ?: StorageCategory.OTHERS
                progress(
                    "Checking topic for folder \"${folder.name}\" in ${category.roomTitle}"
                )
                ensureFolderTopic(folder.id, folder.name, category) { result ->
                    when (result) {
                        is StorageResult.Success -> {
                            completedSteps++
                            progress(
                                "Folder \"${folder.name}\" has its own topic in " +
                                    category.roomTitle
                            )
                            folderStep(index + 1)
                        }
                        is StorageResult.Failure -> fail(
                            "Could not create the topic for folder " +
                                "\"${folder.name}\" in ${category.roomTitle}: " +
                                result.message
                        )
                    }
                }
            }
        }

        // Phase 2c: best-effort cleanup of the extra default topics an
        // older version created. Never fails setup; the result is
        // persisted and shown in the setup card exactly as it happened.
        fun cleanupPhase() {
            progress("Checking for extra topics from the older layout")
            cleanupLegacyExtraTopics(snapshot(), sectorTopicIds,
                onEachChecked = { message ->
                    completedSteps++
                    persistLayout(snapshot())
                    progress(message)
                }
            ) { status ->
                topicCleanupStatus = status
                persistLayout(snapshot())
                progress(status)
                folderStep(0)
            }
        }

        // Phase 2: the one default topic inside each group.
        lateinit var topicStep: (Int) -> Unit
        topicStep = { index ->
            if (index >= work.size) {
                cleanupPhase()
            } else {
                val (roomKey, category, title) = work[index]
                val chatId = if (category != null) rooms[category] ?: 0L else allBackupChatId
                val topics = StorageRouting.DEFAULT_TOPICS[roomKey].orEmpty()
                progress("Checking the default topic in $title")
                ensureSectorTopics(roomKey, title, chatId, topics, sectorTopicIds,
                    onEachDone = { topic ->
                        completedSteps++
                        persistLayout(snapshot())
                        progress("Default topic \"$topic\" is ready in $title")
                    }
                ) { result ->
                    when (result) {
                        is StorageResult.Success -> topicStep(index + 1)
                        is StorageResult.Failure -> fail(result.message)
                    }
                }
            }
        }

        // Phase 1b: TeleCloud logo as every group's profile photo.
        // Rafsan: in the groups, must upload our logo. Idempotent:
        // groups already recorded are skipped, adopted groups get it too.
        lateinit var logoStep: (Int) -> Unit
        logoStep = { index ->
            if (index >= work.size) {
                logoStatus = "Group logo: TeleCloud logo is set on all 6 groups."
                persistLayout(snapshot())
                topicStep(0)
            } else {
                val (_, category, title) = work[index]
                val chatId = if (category != null) rooms[category] ?: 0L else allBackupChatId
                if (chatId != 0L && chatId in logoDoneChatIds) {
                    completedSteps++
                    progress("TeleCloud logo already set on $title")
                    logoStep(index + 1)
                } else {
                    progress("Uploading the TeleCloud logo to $title")
                    ensureGroupLogo(chatId, title) { result ->
                        when (result) {
                            is StorageResult.Success -> {
                                logoDoneChatIds.add(chatId)
                                completedSteps++
                                persistLayout(snapshot())
                                progress("TeleCloud logo set on $title")
                                mainHandler.postDelayed({ logoStep(index + 1) }, 300L)
                            }
                            is StorageResult.Failure -> {
                                logoStatus = "Group logo failed for $title: " +
                                    result.message + " Tap Retry setup to try again."
                                fail(logoStatus)
                            }
                        }
                    }
                }
            }
        }

        // Phase 1: the six separate groups.
        lateinit var roomStep: (Int) -> Unit
        roomStep = { index ->
            if (index >= work.size) {
                logoStep(0)
            } else {
                val (_, category, title) = work[index]
                val existingId = if (category != null) rooms[category] ?: 0L else allBackupChatId
                progress("Checking the $title group")
                ensureRoom(title, existingId,
                    onStatus = { progress(it) }
                ) { result ->
                    when (result) {
                        is StorageResult.Success -> {
                            if (category != null) rooms[category] = result.value
                            else allBackupChatId = result.value
                            completedSteps++
                            persistLayout(snapshot())
                            progress("$title group is ready")
                            roomStep(index + 1)
                        }
                        is StorageResult.Failure ->
                            fail("Could not set up the \"$title\" group: ${result.message}")
                    }
                }
            }
        }
        roomStep(0)
    }

    /** Sets the TeleCloud logo as a group's profile photo via TDLib. */
    private fun ensureGroupLogo(
        chatId: Long,
        title: String,
        callback: (StorageResult<Unit>) -> Unit
    ) {
        if (chatId == 0L) {
            callback(StorageResult.Failure("The $title group is missing."))
            return
        }
        val logoFile = try {
            val decoded = BitmapFactory.decodeResource(
                appContext.resources, R.drawable.telecloud_logo
            ) ?: throw IllegalStateException("logo image could not be read")
            val side = minOf(decoded.width, decoded.height)
            val square = Bitmap.createBitmap(
                decoded, (decoded.width - side) / 2, (decoded.height - side) / 2, side, side
            )
            val scaled = Bitmap.createScaledBitmap(square, 512, 512, true)
            val file = File(appContext.cacheDir, "telecloud_group_logo.jpg")
            file.outputStream().use { out ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, 92, out)) {
                    throw IllegalStateException("logo image could not be written")
                }
            }
            file
        } catch (e: Exception) {
            callback(StorageResult.Failure(e.message ?: "logo image failed"))
            return
        }
        val request = TdApi.SetChatPhoto().apply {
            this.chatId = chatId
            photo = TdApi.InputChatPhotoStatic().apply {
                photo = TdApi.InputFileLocal().apply { path = logoFile.absolutePath }
            }
        }
        send(request) { _, error ->
            if (error != null) callback(StorageResult.Failure(friendlyError(error)))
            else callback(StorageResult.Success(Unit))
        }
    }

    private fun finishSetup(
        result: StorageResult<StorageLayout>,
        onProgress: (SetupProgress) -> Unit,
        callback: (StorageResult<StorageLayout>) -> Unit
    ) {
        val waiters: List<(StorageResult<StorageLayout>) -> Unit>
        synchronized(setupLock) {
            setupRunning = false
            waiters = setupWaiters.toList()
            setupWaiters.clear()
            setupProgressListeners.clear()
        }
        post(callback, result)
        waiters.forEach { post(it, result) }
    }

    /** Telegram's real error text, with a plain explanation for flood waits. */
    private fun friendlyError(raw: String): String = when {
        raw.contains("FLOOD_WAIT", ignoreCase = true) ||
            raw.contains("Too Many Requests", ignoreCase = true) ->
            "Telegram asked to slow down (flood wait): $raw. " +
                "Wait a little, then tap Retry. Groups and topics already " +
                "created will be reused, not duplicated."
        else -> raw
    }

    private fun isNotFound(error: String): Boolean =
        error.contains("not found", ignoreCase = true) ||
            error.contains("CHAT_NOT_FOUND", ignoreCase = true)

    /**
     * Indexes existing chats once per setup run (main chat list, most
     * recent first) so a lost mapping adopts the exact-title TeleCloud
     * groups instead of creating duplicates. Chats that cannot be loaded
     * are skipped; a failure to load the list itself is reported, because
     * creating blind could duplicate groups.
     */
    private fun loadChatIndex(callback: (StorageResult<List<TdApi.Chat>>) -> Unit) {
        chatIndex?.let { callback(StorageResult.Success(it)); return }
        send(TdApi.GetChats(TdApi.ChatListMain(), 100)) { result, error ->
            val chats = result as? TdApi.Chats
            if (chats == null) {
                callback(
                    StorageResult.Failure(
                        "Could not check your existing Telegram chats before " +
                            "creating groups: " + friendlyError(error ?: "unknown Telegram error")
                    )
                )
                return@send
            }
            val found = mutableListOf<TdApi.Chat>()
            val ids = chats.chatIds.toList()
            var index = 0
            lateinit var next: () -> Unit
            next = {
                if (index >= ids.size) {
                    chatIndex = found
                    callback(StorageResult.Success(found))
                } else {
                    val chatId = ids[index++]
                    send(TdApi.GetChat(chatId)) { chatResult, _ ->
                        (chatResult as? TdApi.Chat)?.let { found.add(it) }
                        next()
                    }
                }
            }
            next()
        }
    }

    /** Finds an existing non-channel supergroup with this exact title. */
    private fun findRoomByTitle(
        title: String,
        callback: (StorageResult<Long?>) -> Unit
    ) {
        loadChatIndex { result ->
            when (result) {
                is StorageResult.Failure -> callback(StorageResult.Failure(result.message))
                is StorageResult.Success -> {
                    val match = result.value.firstOrNull { chat ->
                        val type = chat.type as? TdApi.ChatTypeSupergroup
                        chat.title == title && type != null && !type.isChannel
                    }
                    callback(StorageResult.Success(match?.id))
                }
            }
        }
    }

    /**
     * Verifies an existing group, adopts an exact-title group when the
     * mapping is missing/lost, or creates a new private forum supergroup.
     * A transient verification error (network, flood wait) is a Failure,
     * never a reason to silently create a duplicate group.
     */
    private fun ensureRoom(
        title: String,
        existingChatId: Long,
        onStatus: (String) -> Unit = {},
        callback: (StorageResult<Long>) -> Unit
    ) {
        fun adoptOrCreate() {
            onStatus("Looking for an existing \"$title\" group in your Telegram")
            findRoomByTitle(title) { result ->
                when (result) {
                    is StorageResult.Failure -> callback(StorageResult.Failure(result.message))
                    is StorageResult.Success -> {
                        val foundId = result.value
                        if (foundId == null) {
                            onStatus("Creating the $title group")
                            createRoom(title, callback)
                        } else {
                            onStatus("Found your existing $title group, using it")
                            val type = chatIndex?.firstOrNull { it.id == foundId }
                                ?.type as? TdApi.ChatTypeSupergroup
                            if (type == null) callback(StorageResult.Success(foundId))
                            else ensureForumMode(type.supergroupId) { forumError ->
                                if (forumError == null) callback(StorageResult.Success(foundId))
                                else callback(StorageResult.Failure(friendlyError(forumError)))
                            }
                        }
                    }
                }
            }
        }
        if (existingChatId == 0L) { adoptOrCreate(); return }
        send(TdApi.GetChat(existingChatId)) { result, error ->
            val chat = result as? TdApi.Chat
            val type = chat?.type as? TdApi.ChatTypeSupergroup
            when {
                chat != null && type != null && !type.isChannel ->
                    ensureForumMode(type.supergroupId) { forumError ->
                        if (forumError == null) callback(StorageResult.Success(existingChatId))
                        else callback(StorageResult.Failure(friendlyError(forumError)))
                    }
                chat != null -> adoptOrCreate() // mapped chat is not a usable group
                error != null && isNotFound(error) -> adoptOrCreate()
                else -> callback(
                    StorageResult.Failure(
                        friendlyError(error ?: "Could not verify the $title group.")
                    )
                )
            }
        }
    }

    /**
     * Ensures the one default topic exists inside one group. An existing
     * topic is matched by exact name and reused (so retry after a flood
     * wait creates only what is missing), unless that topic is a user
     * folder's topic, which is never adopted as the default. Each topic
     * id is recorded in [sectorTopicIds] and reported via [onEachDone]
     * for persistence.
     */
    private fun ensureSectorTopics(
        roomKey: String,
        roomTitle: String,
        chatId: Long,
        sectors: List<String>,
        sectorTopicIds: MutableMap<String, Int>,
        onEachDone: (String) -> Unit,
        callback: (StorageResult<Unit>) -> Unit
    ) {
        if (chatId == 0L) {
            callback(StorageResult.Failure("The $roomTitle group is missing."))
            return
        }
        listTopics(chatId, "") { listed ->
            when (listed) {
                is StorageResult.Failure -> callback(
                    StorageResult.Failure(
                        "Could not check topics in $roomTitle: ${listed.message}"
                    )
                )
                is StorageResult.Success -> {
                    val folderTopicIds = folderMappings()
                        .filter { it.roomChatId == chatId }.map { it.topicId }.toSet()
                    val existingByName = listed.value
                        .filter { !it.isGeneral && it.forumTopicId !in folderTopicIds }
                        .associateBy { it.name.lowercase() }
                    var index = 0
                    lateinit var next: () -> Unit
                    next = {
                        if (index >= sectors.size) {
                            callback(StorageResult.Success(Unit))
                        } else {
                            val sector = sectors[index++]
                            val key = StorageRouting.sectorKey(roomKey, sector)
                            val existing = existingByName[sector.lowercase()]
                            when {
                                existing != null -> {
                                    sectorTopicIds[key] = existing.forumTopicId
                                    onEachDone(sector)
                                    next()
                                }
                                (sectorTopicIds[key] ?: 0) != 0 &&
                                    listed.value.any { it.forumTopicId == sectorTopicIds[key] } -> {
                                    onEachDone(sector)
                                    next()
                                }
                                else -> createTopicInRoom(chatId, sector, null) { created ->
                                    when (created) {
                                        is StorageResult.Success -> {
                                            sectorTopicIds[key] = created.value
                                            onEachDone(sector)
                                            // Small pause between creations so
                                            // Telegram flood limits are less
                                            // likely to stop setup halfway.
                                            mainHandler.postDelayed({ next() }, 300L)
                                        }
                                        is StorageResult.Failure -> callback(
                                            StorageResult.Failure(
                                                "Could not create topic \"$sector\" " +
                                                    "in $roomTitle: ${created.message}"
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                    next()
                }
            }
        }
    }

    /**
     * Best-effort cleanup of the extra default topics an older version
     * created (StorageRouting.LEGACY_EXTRA_TOPICS), for groups that
     * already exist. A topic is touched only when ALL of these hold:
     * its exact name is in the legacy list for that exact group, the
     * persisted layout records that same topic id for that name (proof
     * this app created it, not the user), it is not the group's default
     * topic, it is not any user folder's topic, no user folder shares
     * its name, and a message check of the topic finds no routed files.
     * Then: proven empty (zero messages) topics are deleted with
     * DeleteForumTopic; topics with non-file messages only are closed
     * with ToggleForumTopicIsClosed, never deleted. Anything that
     * cannot be proven is skipped untouched and named in the returned
     * status. Never fails setup; [onEachChecked] fires once per legacy
     * name so setup progress stays honest.
     */
    private fun cleanupLegacyExtraTopics(
        layout: StorageLayout,
        sectorTopicIds: MutableMap<String, Int>,
        onEachChecked: (String) -> Unit,
        callback: (String) -> Unit
    ) {
        data class Extra(val roomKey: String, val title: String, val chatId: Long, val name: String)
        val extras = mutableListOf<Extra>()
        StorageCategory.entries.forEach { category ->
            val chatId = layout.roomChatIds[category] ?: 0L
            StorageRouting.LEGACY_EXTRA_TOPICS[category.name].orEmpty().forEach { name ->
                extras.add(Extra(category.name, category.roomTitle, chatId, name))
            }
        }
        StorageRouting.LEGACY_EXTRA_TOPICS[StorageRouting.ALL_BACKUP_KEY].orEmpty()
            .forEach { name ->
                extras.add(
                    Extra(StorageRouting.ALL_BACKUP_KEY, ALL_BACKUP_TITLE, layout.allBackupChatId, name)
                )
            }
        val folderTopicIds = folderMappings()
            .map { it.roomChatId to it.topicId }.toSet()
        val userFolderNames = try {
            CloudFolderStore(appContext).load().map { it.name.lowercase() }.toSet()
        } catch (_: Exception) { emptySet() }

        var deleted = 0
        var closed = 0
        var alreadyGone = 0
        val skipped = mutableListOf<String>()
        // Topic lists are fetched once per group and reused for its names.
        val topicsByChat = mutableMapOf<Long, StorageResult<List<TdApi.ForumTopicInfo>>>()

        fun finish() {
            val parts = mutableListOf<String>()
            if (deleted > 0) parts.add("deleted $deleted")
            if (closed > 0) parts.add("closed $closed")
            if (alreadyGone > 0) parts.add("already gone $alreadyGone")
            val status = when {
                parts.isEmpty() && skipped.isEmpty() ->
                    "Extra topic cleanup: no extra topics from the older layout were found."
                else -> buildString {
                    append("Extra topic cleanup: ")
                    append(if (parts.isEmpty()) "nothing removed" else parts.joinToString(", "))
                    append(".")
                    if (skipped.isNotEmpty()) {
                        append(" Skipped, left untouched: ")
                        append(skipped.joinToString("; "))
                        append(".")
                    }
                }
            }
            callback(status)
        }

        var index = 0
        lateinit var next: () -> Unit
        fun checked(message: String) {
            onEachChecked(message)
            index++
            next()
        }
        next = {
            if (index >= extras.size) {
                finish()
            } else {
                val extra = extras[index]
                val key = StorageRouting.sectorKey(extra.roomKey, extra.name)
                val persistedId = sectorTopicIds[key] ?: 0
                val label = "\"${extra.name}\" in ${extra.title}"
                fun skip(reason: String) {
                    skipped.add("$label ($reason)")
                    checked("Extra topic $label: skipped, $reason")
                }
                if (extra.chatId == 0L) {
                    skip("group is missing, could not check")
                } else {
                    val cached = topicsByChat[extra.chatId]
                    if (cached == null) {
                        listTopics(extra.chatId, "") { listed ->
                            topicsByChat[extra.chatId] = listed
                            next()
                        }
                    } else when (cached) {
                        is StorageResult.Failure ->
                            skip("could not list topics: ${cached.message}")
                        is StorageResult.Success -> {
                            val found = cached.value.firstOrNull {
                                !it.isGeneral && it.name.equals(extra.name, ignoreCase = true)
                            }
                            when {
                                found == null -> {
                                    if (persistedId != 0) {
                                        sectorTopicIds.remove(key)
                                        alreadyGone++
                                    }
                                    checked("Extra topic $label: not present")
                                }
                                found.forumTopicId == layout.defaultTopicId(extra.roomKey) ->
                                    skip("it is the default topic")
                                (extra.chatId to found.forumTopicId) in folderTopicIds ->
                                    skip("it is a folder topic")
                                extra.name.lowercase() in userFolderNames ->
                                    skip("a folder has this name, cannot prove it is not yours")
                                persistedId == 0 || persistedId != found.forumTopicId ->
                                    skip("cannot prove the app created it")
                                else -> checkTopicMessages(extra.chatId, found.forumTopicId) { check ->
                                    when {
                                        check == null ->
                                            skip("could not check its messages")
                                        check.second < 0 ->
                                            skip("has more messages than could be checked")
                                        check.second > 0 ->
                                            skip("holds ${check.second} file(s)")
                                        check.first == 0 ->
                                            deleteOrCloseTopic(
                                                extra.chatId, found, preferDelete = true
                                            ) { outcome ->
                                                when (outcome) {
                                                    "deleted" -> {
                                                        sectorTopicIds.remove(key); deleted++
                                                        checked("Extra topic $label: deleted")
                                                    }
                                                    "closed" -> {
                                                        sectorTopicIds.remove(key); closed++
                                                        checked(
                                                            "Extra topic $label: closed " +
                                                                "(Telegram would not delete it)"
                                                        )
                                                    }
                                                    else -> skip(outcome)
                                                }
                                            }
                                        else ->
                                            // Messages exist but none are files.
                                            // Not proven empty, so close only.
                                            deleteOrCloseTopic(
                                                extra.chatId, found, preferDelete = false
                                            ) { outcome ->
                                                when (outcome) {
                                                    "closed" -> {
                                                        sectorTopicIds.remove(key); closed++
                                                        checked("Extra topic $label: closed")
                                                    }
                                                    else -> skip(outcome)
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
        next()
    }

    /**
     * Message check for one topic: Pair(total messages seen, file
     * messages seen) over the newest 100, or null when Telegram did not
     * answer, in which case emptiness is not proven and cleanup skips.
     */
    private fun checkTopicMessages(
        chatId: Long,
        topicId: Int,
        callback: (Pair<Int, Int>?) -> Unit
    ) {
        val search = TdApi.SearchChatMessages().apply {
            this.chatId = chatId
            this.topicId = TdApi.MessageTopicForum().apply { forumTopicId = topicId }
            query = ""
            senderId = null
            fromMessageId = 0L
            offset = 0
            limit = 100
            filter = null
        }
        send(search) { result, _ ->
            val found = result as? TdApi.FoundChatMessages
            if (found == null) callback(null)
            else {
                val messages = found.messages.toList()
                val files = messages.count { manager.toCloudFile(it) != null }
                // More history than one page means not proven file-free;
                // report -1 so cleanup skips instead of guessing.
                val unprovenMore = found.nextFromMessageId != 0L && files == 0
                callback(messages.size to if (unprovenMore) -1 else files)
            }
        }
    }

    /**
     * Deletes a proven-empty legacy topic, or closes it when deletion
     * is not allowed or emptiness was not proven. Callback value is
     * "deleted", "closed", or a skip reason with Telegram's error.
     */
    private fun deleteOrCloseTopic(
        chatId: Long,
        topic: TdApi.ForumTopicInfo,
        preferDelete: Boolean,
        callback: (String) -> Unit
    ) {
        fun close() {
            if (topic.isClosed) { callback("closed"); return }
            val toggle = TdApi.ToggleForumTopicIsClosed().apply {
                this.chatId = chatId
                forumTopicId = topic.forumTopicId
                isClosed = true
            }
            send(toggle) { _, error ->
                if (error == null) callback("closed")
                else callback("could not close it: ${friendlyError(error)}")
            }
        }
        if (!preferDelete) { close(); return }
        val delete = TdApi.DeleteForumTopic().apply {
            this.chatId = chatId
            forumTopicId = topic.forumTopicId
        }
        send(delete) { _, error ->
            if (error == null) callback("deleted") else close()
        }
    }

    /** Topic list of one group (first 100; default/folder names searched). */
    private fun listTopics(
        chatId: Long,
        query: String,
        callback: (StorageResult<List<TdApi.ForumTopicInfo>>) -> Unit
    ) {
        val get = TdApi.GetForumTopics().apply {
            this.chatId = chatId
            this.query = query
            offsetDate = 0
            offsetMessageId = 0L
            offsetForumTopicId = 0
            limit = 100
        }
        send(get) { result, error ->
            val topics = result as? TdApi.ForumTopics
            if (topics == null) {
                callback(
                    StorageResult.Failure(
                        friendlyError(error ?: "Telegram did not return the topic list.")
                    )
                )
            } else {
                callback(StorageResult.Success(topics.topics.map { it.info }))
            }
        }
    }

    /** Creates one forum topic; Success carries the new topic id. */
    private fun createTopicInRoom(
        chatId: Long,
        name: String,
        category: StorageCategory?,
        callback: (StorageResult<Int>) -> Unit
    ) {
        val create = TdApi.CreateForumTopic().apply {
            this.chatId = chatId
            this.name = name
            isNameImplicit = false
            icon = TdApi.ForumTopicIcon().apply {
                color = category?.topicIconColor ?: 0x6FB9F0
                customEmojiId = 0L
            }
        }
        send(create) { result, error ->
            val info = result as? TdApi.ForumTopicInfo
            if (info != null && info.forumTopicId != 0) {
                callback(StorageResult.Success(info.forumTopicId))
            } else {
                callback(
                    StorageResult.Failure(
                        friendlyError(error ?: "Telegram did not return the topic.")
                    )
                )
            }
        }
    }

    private fun createRoom(title: String, callback: (StorageResult<Long>) -> Unit) {
        // Same constructor shape TelegramClientManager.createFolder uses,
        // with isForum = true so topics work from the start.
        val create = TdApi.CreateNewSupergroupChat(
            title, true, false,
            "Private TeleCloud storage room. Files here belong to your account.",
            null, 0, false
        )
        send(create) { result, error ->
            val chat = result as? TdApi.Chat
            when {
                chat != null -> callback(StorageResult.Success(chat.id))
                else -> callback(
                    StorageResult.Failure(
                        friendlyError(error ?: "Telegram did not return the new group.")
                    )
                )
            }
        }
    }

    /** Turns forum mode on if an older room was created without topics. */
    private fun ensureForumMode(supergroupId: Long, callback: (String?) -> Unit) {
        val get = TdApi.GetSupergroup().apply { this.supergroupId = supergroupId }
        send(get) { result, error ->
            val supergroup = result as? TdApi.Supergroup
            when {
                supergroup == null ->
                    callback(error ?: "Could not check the storage room.")
                supergroup.isForum -> callback(null)
                else -> {
                    val toggle = TdApi.ToggleSupergroupIsForum().apply {
                        this.supergroupId = supergroupId
                        isForum = true
                        hasForumTabs = false
                    }
                    send(toggle) { _, toggleError -> callback(toggleError) }
                }
            }
        }
    }

    private fun chatFolderObject(
        base: TdApi.ChatFolder?,
        includedChatIds: LongArray
    ): TdApi.ChatFolder = TdApi.ChatFolder().apply {
        name = base?.name ?: TdApi.ChatFolderName().apply {
            text = TdApi.FormattedText(CHAT_FOLDER_NAME, emptyArray())
            animateCustomEmoji = false
        }
        icon = base?.icon
        colorId = base?.colorId ?: -1
        isShareable = base?.isShareable ?: false
        pinnedChatIds = base?.pinnedChatIds ?: longArrayOf()
        this.includedChatIds = includedChatIds
        excludedChatIds = base?.excludedChatIds ?: longArrayOf()
        excludeMuted = base?.excludeMuted ?: false
        excludeRead = base?.excludeRead ?: false
        excludeArchived = base?.excludeArchived ?: false
        includeContacts = base?.includeContacts ?: false
        includeNonContacts = base?.includeNonContacts ?: false
        includeBots = base?.includeBots ?: false
        includeGroups = base?.includeGroups ?: false
        includeChannels = base?.includeChannels ?: false
    }

    /**
     * Ensures the "TeleCloud" chat folder tab exists and includes every
     * room. An existing tab is edited (union of included chats, so chats
     * the user added themselves are kept); a missing one is created.
     */
    private fun ensureChatFolderTab(
        layout: StorageLayout,
        callback: (StorageResult<StorageLayout>) -> Unit
    ) {
        val roomIds = (layout.roomChatIds.values + layout.allBackupChatId)
            .filter { it != 0L }.distinct()

        // The exact message for the chat-folder limit: say what is
        // wrong, what the user must remove, and to tap Retry. The tab
        // is never claimed to exist when this is shown.
        fun tabFailure(action: String, error: String?): String {
            val raw = error ?: "unknown Telegram error"
            val limitHit = raw.contains("limit", ignoreCase = true) ||
                raw.contains("too many", ignoreCase = true) ||
                raw.contains("CHAT_FOLDER", ignoreCase = true) ||
                raw.contains("folder", ignoreCase = true)
            return if (limitHit) {
                "The \"$CHAT_FOLDER_NAME\" tab was not created because " +
                    "Telegram's chat folder limit is full. Remove another " +
                    "chat folder in Telegram, then tap Retry setup. Your " +
                    "6 groups and their default topics still work without " +
                    "the tab. (Telegram said: $raw)"
            } else {
                "The \"$CHAT_FOLDER_NAME\" tab could not be $action: $raw. " +
                    "Tap Retry setup to try again. Your 6 groups and their " +
                    "default topics still work without the tab."
            }
        }

        // Only claim the tab once Telegram confirms all 6 groups are
        // really included in it.
        fun verifyTab(folderId: Int) {
            val get = TdApi.GetChatFolder().apply { chatFolderId = folderId }
            send(get) { result, error ->
                val folder = result as? TdApi.ChatFolder
                val included = folder?.let {
                    it.includedChatIds.toList() + it.pinnedChatIds.toList()
                }.orEmpty()
                if (folder != null && included.containsAll(roomIds)) {
                    callback(StorageResult.Success(layout.copy(chatFolderId = folderId)))
                } else {
                    callback(
                        StorageResult.Failure(
                            "The \"$CHAT_FOLDER_NAME\" tab could not be " +
                                "confirmed to contain all 6 groups" +
                                (error?.let { ": $it" } ?: ".") +
                                " Tap Retry setup. The groups still work " +
                                "from your chat list.",
                            layout.copy(chatFolderId = folderId)
                        )
                    )
                }
            }
        }

        fun createTab() {
            val create = TdApi.CreateChatFolder().apply {
                folder = chatFolderObject(null, roomIds.toLongArray())
            }
            send(create) { result, error ->
                val info = result as? TdApi.ChatFolderInfo
                if (info != null) {
                    verifyTab(info.id)
                } else {
                    callback(
                        StorageResult.Failure(tabFailure("created", error), layout)
                    )
                }
            }
        }

        fun editTab(folderId: Int) {
            val get = TdApi.GetChatFolder().apply { chatFolderId = folderId }
            send(get) { result, error ->
                val existing = result as? TdApi.ChatFolder
                if (existing == null) {
                    // Persisted/adopted id no longer exists: create fresh.
                    createTab()
                } else {
                    val included = (existing.includedChatIds.toList() + roomIds)
                        .distinct().toLongArray()
                    val edit = TdApi.EditChatFolder().apply {
                        chatFolderId = folderId
                        folder = chatFolderObject(existing, included)
                    }
                    send(edit) { editResult, editError ->
                        val info = editResult as? TdApi.ChatFolderInfo
                        if (info != null) {
                            verifyTab(info.id)
                        } else {
                            callback(
                                StorageResult.Failure(
                                    tabFailure("updated", editError ?: error),
                                    layout
                                )
                            )
                        }
                    }
                }
            }
        }

        when {
            layout.chatFolderId != 0 -> editTab(layout.chatFolderId)
            else -> {
                // Reinstall case: adopt a tab already named TeleCloud if
                // TDLib has told us about it via UpdateChatFolders.
                val adopted = knownChatFolders.firstOrNull {
                    it.name?.text?.text.equals(CHAT_FOLDER_NAME, ignoreCase = true)
                }
                if (adopted != null) editTab(adopted.id) else createTab()
            }
        }
    }

    // ---------- folder topics ----------

    /** Stored creation context of a folder, if the folder record exists. */
    private fun storedFolder(folderKey: String): TeleCloudFolder? = try {
        CloudFolderStore(appContext).load().firstOrNull { it.id == folderKey }
    } catch (_: Exception) { null }

    /**
     * Ensures [folderKey] has its own topic in its matching group.
     * There is no folder type picker: [category] is the inferred group,
     * from the category screen the folder was created on, or from the
     * first file uploaded/copied into a generic folder. When [category]
     * is null the stored creation context is used; a generic folder
     * with neither gets a Failure explaining its topic is created on
     * first upload, and no topic is created in a guessed group.
     * An existing mapping is fixed: its group never changes, whatever
     * category is passed later. A deleted topic is recreated in the
     * same group.
     */
    fun ensureFolderTopic(
        folderKey: String,
        folderName: String,
        category: StorageCategory? = null,
        callback: (StorageResult<FolderTopicMapping>) -> Unit
    ) {
        val name = folderName.trim().take(128)
        if (folderKey.isBlank() || name.isBlank()) {
            post(callback, StorageResult.Failure("Folder needs a name first."))
            return
        }
        val existing = folderMapping(folderKey)
        val resolved = existing?.category ?: category
            ?: storedFolder(folderKey)?.let {
                StorageRouting.categoryForFolderContext(it.category)
            }
        if (resolved == null) {
            post(
                callback,
                StorageResult.Failure(
                    "Folder \"$name\" has no topic yet. Its topic will be " +
                        "created in the group matching the first file " +
                        "uploaded into it."
                )
            )
            return
        }
        val roomChatId = layout().roomChatIds[resolved] ?: 0L
        if (roomChatId == 0L) {
            // Self-heal: creating a folder topic first creates the groups.
            ensureStorage { ensured ->
                val readyRoom = (when (ensured) {
                    is StorageResult.Success -> ensured.value
                    is StorageResult.Failure -> ensured.partial
                })?.roomChatIds?.get(resolved) ?: 0L
                if (readyRoom != 0L) {
                    ensureFolderTopic(folderKey, folderName, resolved, callback)
                } else {
                    val reason = (ensured as? StorageResult.Failure)?.message
                        ?: "TeleCloud storage is not set up yet."
                    post(callback, StorageResult.Failure(reason))
                }
            }
            return
        }
        if (existing != null && existing.roomChatId == roomChatId) {
            verifyTopic(existing) { stillThere ->
                if (stillThere) {
                    val renamed = existing.copy(folderName = name)
                    persistFolderMapping(renamed)
                    post(callback, StorageResult.Success(renamed))
                } else {
                    createTopic(folderKey, name, resolved, roomChatId, callback)
                }
            }
        } else {
            createTopic(folderKey, name, resolved, roomChatId, callback)
        }
    }

    private fun verifyTopic(mapping: FolderTopicMapping, callback: (Boolean) -> Unit) {
        val get = TdApi.GetForumTopics().apply {
            chatId = mapping.roomChatId
            query = mapping.folderName
            offsetDate = 0
            offsetMessageId = 0L
            offsetForumTopicId = 0
            limit = 100
        }
        send(get) { result, _ ->
            val topics = result as? TdApi.ForumTopics
            // If the check itself fails we cannot prove the topic is gone;
            // keep the mapping and let the next upload surface any error.
            if (topics == null) callback(true)
            else callback(topics.topics.any { it.info.forumTopicId == mapping.topicId })
        }
    }

    private fun createTopic(
        folderKey: String,
        name: String,
        category: StorageCategory,
        roomChatId: Long,
        callback: (StorageResult<FolderTopicMapping>) -> Unit
    ) {
        // Adopt an existing exact-name topic in this group first (mapping
        // lost, or a previous create succeeded before the app died), so a
        // folder never gets duplicate topics on retry. Never adopt the
        // group's default topic or a legacy extra topic: a folder named
        // like one of those gets its own separate topic.
        val currentLayout = layout()
        val reservedIds = mutableSetOf<Int>()
        currentLayout.defaultTopicId(category.name)?.let { reservedIds.add(it) }
        StorageRouting.LEGACY_EXTRA_TOPICS[category.name].orEmpty().forEach { extra ->
            currentLayout.sectorTopicId(category.name, extra)?.let { reservedIds.add(it) }
        }
        listTopics(roomChatId, name) { listed ->
            val adopted = (listed as? StorageResult.Success)?.value
                ?.firstOrNull {
                    !it.isGeneral && it.name.equals(name, ignoreCase = true) &&
                        it.forumTopicId !in reservedIds
                }
            if (adopted != null) {
                val mapping = FolderTopicMapping(
                    folderKey, name, category, roomChatId, adopted.forumTopicId
                )
                persistFolderMapping(mapping)
                post(callback, StorageResult.Success(mapping))
                return@listTopics
            }
            createTopicInRoom(roomChatId, name, category) { created ->
                when (created) {
                    is StorageResult.Success -> {
                        val mapping = FolderTopicMapping(
                            folderKey, name, category, roomChatId, created.value
                        )
                        persistFolderMapping(mapping)
                        post(callback, StorageResult.Success(mapping))
                    }
                    is StorageResult.Failure -> post(
                        callback,
                        StorageResult.Failure(
                            "Could not create folder topic \"$name\": ${created.message}"
                        )
                    )
                }
            }
        }
    }

    // ---------- uploads (always as documents: original quality) ----------

    private fun onFileUpdate(file: TdApi.File) {
        val path = file.local.path
        if (path.isBlank()) return
        val completed = file.remote.isUploadingCompleted
        uploadObservers[path]?.let { observer ->
            val percent = when {
                completed -> 100
                file.size > 0L ->
                    (file.remote.uploadedSize.toDouble() / file.size * 100)
                        .toInt().coerceIn(0, 99)
                else -> -1
            }
            observer(percent, completed)
        }
        if (completed && pendingSourceDeletes.remove(path)) {
            File(path).delete()
            File(path).parentFile?.delete()
        }
    }

    /**
     * Manual upload with auto-sort: each file goes to the separate group
     * matching its type, into that group's default category topic, for
     * example the "Photos" topic in the Photos group (the
     * General topic only if setup has not created the default topic yet), as
     * a document. Sequential queue with
     * per-file progress. Requires ensureStorage to have succeeded.
     */
    fun uploadAutoSorted(
        items: List<UploadItem>,
        deleteSourcesAfterUpload: Boolean = false,
        waitForUploadComplete: Boolean = true,
        onProgress: (UploadProgress) -> Unit = {},
        onComplete: (uploaded: List<UploadedFile>, failed: List<Pair<String, String>>) -> Unit
    ) {
        val current = layout()
        val rooms = current.roomChatIds
        uploadQueue(
            items = items,
            targetFor = { item ->
                val category = classify(item.fileName, item.mimeType)
                val chatId = rooms[category] ?: 0L
                val topicId = current.sectorTopicId(
                    category.name, StorageRouting.defaultSectorFor(category.name)
                )
                if (chatId == 0L) null else Triple(chatId, topicId, category)
            },
            missingTargetMessage = "TeleCloud storage is not set up yet.",
            deleteSourcesAfterUpload = deleteSourcesAfterUpload,
            waitForUploadComplete = waitForUploadComplete,
            onProgress = onProgress,
            onComplete = onComplete
        )
    }

    /**
     * Upload while inside a folder: everything goes to that folder's
     * own topic, whatever the file types. If the folder has no topic
     * yet, its group is inferred, never picked: the category screen it
     * was created on wins, otherwise the first uploaded file's type
     * decides, and the group is then fixed. An Others [category] hint
     * for a generic folder is ignored, because older callers mapped
     * "mixed" to Others; the first file decides instead.
     */
    fun uploadToFolder(
        folderKey: String,
        folderName: String,
        category: StorageCategory? = null,
        items: List<UploadItem>,
        deleteSourcesAfterUpload: Boolean = false,
        waitForUploadComplete: Boolean = true,
        onProgress: (UploadProgress) -> Unit = {},
        onComplete: (uploaded: List<UploadedFile>, failed: List<Pair<String, String>>) -> Unit
    ) {
        val stored = storedFolder(folderKey)
        val contextCategory = stored?.let {
            StorageRouting.categoryForFolderContext(it.category)
        }
        val resolved = folderMapping(folderKey)?.category ?: contextCategory
            ?: if (stored != null) {
                // Generic folder: first upload file type decides.
                items.firstOrNull()?.let { classify(it.fileName, it.mimeType) }
            } else {
                category ?: items.firstOrNull()?.let { classify(it.fileName, it.mimeType) }
            }
        ensureFolderTopic(folderKey, folderName, resolved) { result ->
            when (result) {
                is StorageResult.Success -> {
                    val mapping = result.value
                    uploadQueue(
                        items = items,
                        targetFor = {
                            Triple(mapping.roomChatId, mapping.topicId, mapping.category)
                        },
                        missingTargetMessage = "Folder topic is unavailable.",
                        deleteSourcesAfterUpload = deleteSourcesAfterUpload,
                        waitForUploadComplete = waitForUploadComplete,
                        onProgress = onProgress,
                        onComplete = onComplete
                    )
                }
                is StorageResult.Failure ->
                    mainHandler.post {
                        onComplete(emptyList(), items.map { it.fileName to result.message })
                    }
            }
        }
    }

    /**
     * Auto-backup upload into the All Backup group, into its
     * "All Backup" topic (General only if topics are not created yet).
     */
    fun uploadToAllBackup(
        items: List<UploadItem>,
        deleteSourcesAfterUpload: Boolean = false,
        waitForUploadComplete: Boolean = false,
        onProgress: (UploadProgress) -> Unit = {},
        onComplete: (uploaded: List<UploadedFile>, failed: List<Pair<String, String>>) -> Unit
    ) {
        val current = layout()
        val chatId = current.allBackupChatId
        val topicId = current.sectorTopicId(
            StorageRouting.ALL_BACKUP_KEY, StorageRouting.defaultSectorFor(StorageRouting.ALL_BACKUP_KEY)
        )
        uploadQueue(
            items = items,
            targetFor = { if (chatId == 0L) null else Triple(chatId, topicId, null) },
            missingTargetMessage = "All Backup is not set up yet.",
            deleteSourcesAfterUpload = deleteSourcesAfterUpload,
            waitForUploadComplete = waitForUploadComplete,
            onProgress = onProgress,
            onComplete = onComplete
        )
    }

    private fun uploadQueue(
        items: List<UploadItem>,
        targetFor: (UploadItem) -> Triple<Long, Int?, StorageCategory?>?,
        missingTargetMessage: String,
        deleteSourcesAfterUpload: Boolean,
        waitForUploadComplete: Boolean,
        onProgress: (UploadProgress) -> Unit,
        onComplete: (uploaded: List<UploadedFile>, failed: List<Pair<String, String>>) -> Unit
    ) {
        if (items.isEmpty()) {
            mainHandler.post { onComplete(emptyList(), emptyList()) }
            return
        }
        val uploaded = mutableListOf<UploadedFile>()
        val failed = mutableListOf<Pair<String, String>>()
        var index = 0

        fun progress(item: UploadItem, percent: Int, phase: UploadPhase, message: String = "") {
            val capturedIndex = index
            mainHandler.post {
                onProgress(
                    UploadProgress(
                        capturedIndex, items.size, item.fileName, percent, phase, message
                    )
                )
            }
        }

        lateinit var next: () -> Unit
        next = {
            if (index >= items.size) {
                mainHandler.post { onComplete(uploaded.toList(), failed.toList()) }
            } else {
                val item = items[index]
                val source = File(item.localPath)
                val target = targetFor(item)
                when {
                    target == null -> {
                        failed.add(item.fileName to missingTargetMessage)
                        progress(item, 0, UploadPhase.FAILED, missingTargetMessage)
                        index++; next()
                    }
                    !source.isFile || source.length() <= 0L -> {
                        failed.add(item.fileName to "File could not be read on this device.")
                        progress(item, 0, UploadPhase.FAILED, "File could not be read.")
                        if (deleteSourcesAfterUpload) {
                            source.delete(); source.parentFile?.delete()
                        }
                        index++; next()
                    }
                    else -> {
                        val (chatId, topicId, category) = target
                        uploadOne(
                            item, chatId, topicId,
                            deleteSourceAfterUpload = deleteSourcesAfterUpload,
                            waitForUploadComplete = waitForUploadComplete,
                            onPercent = { percent ->
                                progress(item, percent, UploadPhase.UPLOADING)
                            }
                        ) { result ->
                            when (result) {
                                is StorageResult.Success -> {
                                    uploaded.add(
                                        UploadedFile(
                                            item.fileName, chatId, topicId,
                                            result.value, category
                                        )
                                    )
                                    progress(item, 100, UploadPhase.DONE)
                                }
                                is StorageResult.Failure -> {
                                    failed.add(item.fileName to result.message)
                                    progress(item, 0, UploadPhase.FAILED, result.message)
                                }
                            }
                            index++; next()
                        }
                    }
                }
            }
        }
        next()
    }

    /**
     * Sends one file as a document (InputMessageDocument - Telegram does
     * not transcode documents, so photos/videos keep original quality).
     * Success means: with [waitForUploadComplete], TDLib reported the
     * upload finished; without it, Telegram accepted the message and
     * TDLib keeps uploading in the background (same contract the old
     * Saved Messages auto-sync used). Progress comes from UpdateFile.
     */
    private fun uploadOne(
        item: UploadItem,
        chatId: Long,
        topicId: Int?,
        deleteSourceAfterUpload: Boolean,
        waitForUploadComplete: Boolean,
        onPercent: (Int) -> Unit,
        callback: (StorageResult<Long>) -> Unit
    ) {
        val source = File(item.localPath)
        val path = source.absolutePath
        if (deleteSourceAfterUpload) pendingSourceDeletes.add(path)

        var finished = false
        fun finish(result: StorageResult<Long>) {
            if (finished) return
            finished = true
            uploadObservers.remove(path)
            if (result is StorageResult.Failure && deleteSourceAfterUpload &&
                pendingSourceDeletes.remove(path)
            ) {
                // Upload failed: the temp copy is no longer needed.
                source.delete(); source.parentFile?.delete()
            }
            callback(result)
        }

        var messageId = 0L
        var completedBeforeAck = false
        uploadObservers[path] = { percent, completed ->
            onPercent(percent)
            if (completed && waitForUploadComplete) {
                // A tiny file can finish before SendMessage returns its id.
                if (messageId != 0L) finish(StorageResult.Success(messageId))
                else completedBeforeAck = true
            }
        }

        // Document content, caption = file name (matches existing uploads).
        val document = TdApi.InputDocument(TdApi.InputFileLocal(path), null, false)
        val content = TdApi.InputMessageDocument(
            document, TdApi.FormattedText(item.fileName, emptyArray())
        )
        val topic = topicId?.let {
            TdApi.MessageTopicForum().apply { forumTopicId = it }
        }
        send(TdApi.SendMessage(chatId, topic, null, null, null, content)) { result, error ->
            val message = result as? TdApi.Message
            when {
                message == null -> finish(
                    StorageResult.Failure(error ?: "Telegram rejected the upload.")
                )
                !waitForUploadComplete -> finish(StorageResult.Success(message.id))
                else -> {
                    messageId = message.id
                    // Small files can finish before SendMessage returns;
                    // check the returned file state before waiting.
                    val file = (message.content as? TdApi.MessageDocument)
                        ?.document?.document
                    if (completedBeforeAck ||
                        (file != null && file.remote.isUploadingCompleted)
                    ) {
                        finish(StorageResult.Success(message.id))
                    }
                    // Otherwise UpdateFile completion finishes it. If the
                    // send later fails, TDLib reports it via
                    // UpdateMessageSendFailed - handled below.
                    watchSendFailure(message.id) { reason ->
                        finish(StorageResult.Failure(reason))
                    }
                }
            }
        }
    }

    private val sendFailureWatchers =
        ConcurrentHashMap<Long, (String) -> Unit>()

    private fun watchSendFailure(messageId: Long, onFailed: (String) -> Unit) {
        sendFailureWatchers[messageId] = onFailed
        // One shared listener, registered lazily once.
        if (sendFailureListenerRegistered.compareAndSet(false, true)) {
            manager.addUpdateListener { update ->
                if (update is TdApi.UpdateMessageSendFailed) {
                    sendFailureWatchers.remove(update.oldMessageId)
                        ?.invoke("Upload failed: ${update.error.message}")
                } else if (update is TdApi.UpdateMessageSendSucceeded) {
                    sendFailureWatchers.remove(update.oldMessageId)
                }
            }
        }
    }

    private val sendFailureListenerRegistered =
        java.util.concurrent.atomic.AtomicBoolean(false)

    // ---------- copy (All Backup -> folder keeps both copies) ----------

    /**
     * Copies messages from All Backup into a folder topic. Uses
     * forwardMessages with sendCopy = true: a real copy with no
     * "forwarded from" header, and the originals stay in All Backup.
     * Returns the new message ids; ids Telegram refused are reported as
     * a Failure listing how many of how many were copied.
     */
    fun copyFromAllBackupToFolder(
        messageIds: List<Long>,
        folderKey: String,
        folderName: String,
        category: StorageCategory? = null,
        callback: (StorageResult<List<Long>>) -> Unit
    ) {
        val fromChatId = layout().allBackupChatId
        if (fromChatId == 0L) {
            post(callback, StorageResult.Failure("All Backup is not set up yet."))
            return
        }
        // Group inference, same rule as uploads: existing topic fixed,
        // then creation-screen context, then the copied file's type as
        // passed by the caller. The original stays in All Backup.
        val resolved = folderMapping(folderKey)?.category
            ?: storedFolder(folderKey)?.let {
                StorageRouting.categoryForFolderContext(it.category)
            }
            ?: category
        ensureFolderTopic(folderKey, folderName, resolved) { result ->
            when (result) {
                is StorageResult.Success -> copyMessages(
                    fromChatId, messageIds,
                    result.value.roomChatId, result.value.topicId, callback
                )
                is StorageResult.Failure -> post(callback, StorageResult.Failure(result.message))
            }
        }
    }

    /** Generic copy between any two storage chats/topics (copy, not move). */
    fun copyMessages(
        fromChatId: Long,
        messageIds: List<Long>,
        toChatId: Long,
        toTopicId: Int? = null,
        callback: (StorageResult<List<Long>>) -> Unit
    ) {
        // TDLib requires strictly increasing ids, at most 100 per call.
        val ids = messageIds.filter { it != 0L }.distinct().sorted()
        if (ids.isEmpty()) {
            post(callback, StorageResult.Failure("Nothing selected to copy."))
            return
        }
        val copied = mutableListOf<Long>()
        var refused = 0
        val chunks = ids.chunked(100)
        var chunkIndex = 0

        lateinit var nextChunk: () -> Unit
        nextChunk = {
            if (chunkIndex >= chunks.size) {
                if (refused == 0) {
                    post(callback, StorageResult.Success(copied.toList()))
                } else {
                    post(
                        callback,
                        StorageResult.Failure(
                            "Copied ${copied.size} of ${ids.size}; Telegram refused " +
                                "$refused (they stay in All Backup).",
                            copied.toList()
                        )
                    )
                }
            } else {
                val chunk = chunks[chunkIndex]
                chunkIndex++
                val forward = TdApi.ForwardMessages().apply {
                    chatId = toChatId
                    topicId = toTopicId?.let {
                        TdApi.MessageTopicForum().apply { forumTopicId = it }
                    }
                    this.fromChatId = fromChatId
                    this.messageIds = chunk.toLongArray()
                    options = null
                    sendCopy = true
                    removeCaption = false
                }
                send(forward) { result, error ->
                    val messages = result as? TdApi.Messages
                    if (messages == null) {
                        post(
                            callback,
                            StorageResult.Failure(
                                "Copy failed: " + (error ?: "unknown Telegram error"),
                                copied.toList()
                            )
                        )
                    } else {
                        // A null entry means that message could not be copied.
                        messages.messages.forEach { message ->
                            if (message == null) refused++ else copied.add(message.id)
                        }
                        if (messages.messages.size < chunk.size) {
                            refused += chunk.size - messages.messages.size
                        }
                        nextChunk()
                    }
                }
            }
        }
        nextChunk()
    }

    // ---------- listing files ----------

    /** Files in a category room (all topics), newest first. */
    fun listRoomFiles(
        category: StorageCategory,
        fromMessageId: Long = 0L,
        limit: Int = 100,
        callback: (StorageResult<StorageFilePage>) -> Unit
    ) {
        val chatId = layout().roomChatIds[category] ?: 0L
        if (chatId == 0L) {
            post(callback, StorageResult.Failure("TeleCloud storage is not set up yet."))
            return
        }
        listChatFiles(chatId, null, fromMessageId, limit, callback)
    }

    /** Files in the All Backup room, newest first. */
    fun listAllBackupFiles(
        fromMessageId: Long = 0L,
        limit: Int = 100,
        callback: (StorageResult<StorageFilePage>) -> Unit
    ) {
        val chatId = layout().allBackupChatId
        if (chatId == 0L) {
            post(callback, StorageResult.Failure("All Backup is not set up yet."))
            return
        }
        listChatFiles(chatId, null, fromMessageId, limit, callback)
    }

    /** Files inside one folder topic, newest first. */
    fun listFolderFiles(
        folderKey: String,
        fromMessageId: Long = 0L,
        limit: Int = 100,
        callback: (StorageResult<StorageFilePage>) -> Unit
    ) {
        val mapping = folderMapping(folderKey)
        if (mapping == null) {
            post(
                callback,
                StorageResult.Failure("This folder has no Telegram topic yet.")
            )
            return
        }
        listChatFiles(mapping.roomChatId, mapping.topicId, fromMessageId, limit, callback)
    }

    /**
     * One page of files. Whole-room listing uses GetChatHistory (same as
     * Saved Messages listing); a single topic uses SearchChatMessages
     * with a MessageTopicForum filter, because GetChatHistory has no
     * topic parameter. Non-file messages are skipped, so a page can
     * contain fewer files than [limit] while more history exists -
     * [StorageFilePage.canLoadMore] reflects the raw history, honestly.
     */
    fun listChatFiles(
        chatId: Long,
        topicId: Int?,
        fromMessageId: Long = 0L,
        limit: Int = 100,
        callback: (StorageResult<StorageFilePage>) -> Unit
    ) {
        val pageLimit = limit.coerceIn(1, 100)
        if (topicId == null) {
            send(TdApi.GetChatHistory(chatId, fromMessageId, 0, pageLimit, false)) { result, error ->
                val messages = result as? TdApi.Messages
                if (messages == null) {
                    post(
                        callback,
                        StorageResult.Failure(
                            "Could not load files: " + (error ?: "unknown Telegram error")
                        )
                    )
                } else {
                    val raw = messages.messages.toList()
                    val oldest = raw.minOfOrNull { it.id } ?: 0L
                    val canLoadMore = raw.size >= pageLimit && oldest > 0L
                    post(
                        callback,
                        StorageResult.Success(
                            StorageFilePage(
                                files = raw.mapNotNull { manager.toCloudFile(it) }
                                    .sortedByDescending { it.messageId },
                                nextFromMessageId = if (canLoadMore) oldest else 0L,
                                canLoadMore = canLoadMore
                            )
                        )
                    )
                }
            }
        } else {
            val search = TdApi.SearchChatMessages().apply {
                this.chatId = chatId
                this.topicId = TdApi.MessageTopicForum().apply { forumTopicId = topicId }
                query = ""
                senderId = null
                this.fromMessageId = fromMessageId
                offset = 0
                this.limit = pageLimit
                filter = null
            }
            send(search) { result, error ->
                val found = result as? TdApi.FoundChatMessages
                if (found == null) {
                    post(
                        callback,
                        StorageResult.Failure(
                            "Could not load folder files: " +
                                (error ?: "unknown Telegram error")
                        )
                    )
                } else {
                    val raw = found.messages.toList()
                    val next = found.nextFromMessageId
                    post(
                        callback,
                        StorageResult.Success(
                            StorageFilePage(
                                files = raw.mapNotNull { manager.toCloudFile(it) }
                                    .sortedByDescending { it.messageId },
                                nextFromMessageId = next,
                                canLoadMore = next != 0L && raw.isNotEmpty()
                            )
                        )
                    )
                }
            }
        }
    }

    /** Deletes messages from a storage chat (revoke for everyone: own chats). */
    fun deleteMessages(
        chatId: Long,
        messageIds: List<Long>,
        callback: (StorageResult<Unit>) -> Unit
    ) {
        val ids = messageIds.filter { it != 0L }.distinct().toLongArray()
        if (ids.isEmpty()) {
            post(callback, StorageResult.Failure("Nothing selected to delete."))
            return
        }
        send(TdApi.DeleteMessages(chatId, ids, true)) { _, error ->
            if (error == null) post(callback, StorageResult.Success(Unit))
            else post(callback, StorageResult.Failure("Delete failed: $error"))
        }
    }
}
