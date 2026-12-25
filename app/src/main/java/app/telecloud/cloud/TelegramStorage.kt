package app.telecloud.cloud

import android.content.Context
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
 * - One "TeleCloud" chat folder (tab) in Telegram.
 * - Inside it, one private forum supergroup ("room") per category:
 *   Photos, Videos, Audio, Documents, Others, plus an "All Backup" room.
 * - A user folder becomes a forum topic inside the room matching the
 *   category chosen when the folder was created (default: Others).
 *   Mixed-type folders therefore live in exactly one room; the category
 *   is a creation-time choice, not guessed from contents later.
 * - Manual uploads auto-sort by file type into the matching room
 *   (General topic). Uploading while inside a folder goes to that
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

/** Snapshot of the persisted layout. Chat id 0 / folder id 0 = not set up. */
data class StorageLayout(
    val chatFolderId: Int = 0,
    val roomChatIds: Map<StorageCategory, Long> = emptyMap(),
    val allBackupChatId: Long = 0L
) {
    val isSetUp: Boolean
        get() = allBackupChatId != 0L &&
            StorageCategory.entries.all { (roomChatIds[it] ?: 0L) != 0L }
    val hasChatFolderTab: Boolean get() = chatFolderId != 0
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

        /** File type -> category room. MIME type first, extension fallback. */
        fun classify(fileName: String, mimeType: String = ""): StorageCategory {
            val mime = mimeType.lowercase()
            when {
                mime.startsWith("image/") -> return StorageCategory.PHOTOS
                mime.startsWith("video/") -> return StorageCategory.VIDEOS
                mime.startsWith("audio/") -> return StorageCategory.AUDIO
                mime == "application/pdf" || mime.startsWith("text/") ||
                    mime.contains("msword") || mime.contains("officedocument") ||
                    mime.contains("opendocument") || mime.contains("epub") ||
                    mime.contains("rtf") || mime.contains("csv") ->
                    return StorageCategory.DOCUMENTS
            }
            return when (fileKindOf(fileName, false)) {
                FileKind.Images -> StorageCategory.PHOTOS
                FileKind.Videos -> StorageCategory.VIDEOS
                FileKind.Audio -> StorageCategory.AUDIO
                FileKind.Docs -> StorageCategory.DOCUMENTS
                // APK/ZIP/etc and anything unknown.
                else -> StorageCategory.OTHERS
            }
        }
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
        return StorageLayout(
            chatFolderId = prefs.getInt("chat_folder_id", 0),
            roomChatIds = rooms,
            allBackupChatId = prefs.getLong("all_backup_chat_id", 0L)
        )
    }

    /** True once every room + All Backup exist (chat-folder tab optional). */
    fun isSetUp(): Boolean = layout().isSetUp

    private fun persistLayout(layout: StorageLayout) {
        val rooms = JSONObject()
        layout.roomChatIds.forEach { (category, id) -> rooms.put(category.name, id) }
        prefs.edit()
            .putInt("chat_folder_id", layout.chatFolderId)
            .putString("rooms", rooms.toString())
            .putLong("all_backup_chat_id", layout.allBackupChatId)
            .apply()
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
        prefs.edit().putString("folder_topics", array.toString()).apply()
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
        prefs.edit().putString("folder_topics", array.toString()).apply()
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

    /**
     * Creates whatever is missing: the 5 category rooms, the All Backup
     * room, and the "TeleCloud" chat folder tab containing all of them.
     * Existing rooms are verified with GetChat (and forum mode checked);
     * a room that no longer exists is recreated and reported in the
     * layout, never silently assumed. Safe to call repeatedly.
     */
    fun ensureStorage(callback: (StorageResult<StorageLayout>) -> Unit) {
        if (!manager.isAuthorized) {
            post(callback, StorageResult.Failure(notReadyMessage(), layout()))
            return
        }
        val current = layout()
        val rooms = current.roomChatIds.toMutableMap()
        var allBackupChatId = current.allBackupChatId

        // Work list: category rooms first, All Backup last (category null).
        val work = mutableListOf<Pair<StorageCategory?, String>>()
        StorageCategory.entries.forEach { work.add(it to it.roomTitle) }
        work.add(null to ALL_BACKUP_TITLE)

        fun snapshot() = StorageLayout(current.chatFolderId, rooms.toMap(), allBackupChatId)

        lateinit var step: (Int) -> Unit
        step = { index ->
            if (index >= work.size) {
                val built = snapshot()
                persistLayout(built)
                ensureChatFolderTab(built) { result ->
                    when (result) {
                        is StorageResult.Success -> {
                            persistLayout(result.value)
                            post(callback, StorageResult.Success(result.value))
                        }
                        // Rooms are real even if the tab failed (e.g. the
                        // free chat-folder limit): report both facts.
                        is StorageResult.Failure ->
                            post(callback, StorageResult.Failure(result.message, built))
                    }
                }
            } else {
                val (category, title) = work[index]
                val existingId = if (category != null) rooms[category] ?: 0L else allBackupChatId
                ensureRoom(title, existingId) { result ->
                    when (result) {
                        is StorageResult.Success -> {
                            if (category != null) rooms[category] = result.value
                            else allBackupChatId = result.value
                            persistLayout(snapshot())
                            step(index + 1)
                        }
                        is StorageResult.Failure ->
                            post(
                                callback,
                                StorageResult.Failure(
                                    "Could not set up \"$title\": ${result.message}",
                                    snapshot()
                                )
                            )
                    }
                }
            }
        }
        step(0)
    }

    /** Verifies an existing room or creates a new private forum supergroup. */
    private fun ensureRoom(
        title: String,
        existingChatId: Long,
        callback: (StorageResult<Long>) -> Unit
    ) {
        if (existingChatId == 0L) { createRoom(title, callback); return }
        send(TdApi.GetChat(existingChatId)) { result, error ->
            val chat = result as? TdApi.Chat
            val type = chat?.type as? TdApi.ChatTypeSupergroup
            when {
                error != null || chat == null || type == null || type.isChannel ->
                    // Gone, or not a group we can use as a room: recreate.
                    createRoom(title, callback)
                else -> ensureForumMode(type.supergroupId) { forumError ->
                    if (forumError == null) callback(StorageResult.Success(existingChatId))
                    else callback(StorageResult.Failure(forumError))
                }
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
                    StorageResult.Failure(error ?: "Telegram did not return the new group.")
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

        fun createTab() {
            val create = TdApi.CreateChatFolder().apply {
                folder = chatFolderObject(null, roomIds.toLongArray())
            }
            send(create) { result, error ->
                val info = result as? TdApi.ChatFolderInfo
                if (info != null) {
                    callback(StorageResult.Success(layout.copy(chatFolderId = info.id)))
                } else {
                    callback(
                        StorageResult.Failure(
                            "Storage rooms are ready, but the \"$CHAT_FOLDER_NAME\" " +
                                "tab could not be created: " +
                                (error ?: "unknown Telegram error") +
                                " (Telegram limits chat folders on free accounts.)",
                            layout
                        )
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
                            callback(
                                StorageResult.Success(layout.copy(chatFolderId = info.id))
                            )
                        } else {
                            callback(
                                StorageResult.Failure(
                                    "Storage rooms are ready, but the " +
                                        "\"$CHAT_FOLDER_NAME\" tab could not be updated: " +
                                        (editError ?: error ?: "unknown Telegram error"),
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

    /**
     * Ensures [folderKey] has a topic in the room for [category] (the
     * category chosen at folder creation; default Others for mixed
     * folders). An existing mapping is verified against the room's topic
     * list; a deleted topic is recreated. If the category changed since
     * the mapping was made, a new topic is created in the new room and
     * the mapping moves — files already in the old topic stay there
     * (Telegram has no topic move), which the caller should surface.
     */
    fun ensureFolderTopic(
        folderKey: String,
        folderName: String,
        category: StorageCategory = StorageCategory.OTHERS,
        callback: (StorageResult<FolderTopicMapping>) -> Unit
    ) {
        val name = folderName.trim().take(128)
        if (folderKey.isBlank() || name.isBlank()) {
            post(callback, StorageResult.Failure("Folder needs a name first."))
            return
        }
        val roomChatId = layout().roomChatIds[category] ?: 0L
        if (roomChatId == 0L) {
            post(
                callback,
                StorageResult.Failure(
                    "TeleCloud storage is not set up yet. Run storage setup first."
                )
            )
            return
        }
        val existing = folderMapping(folderKey)
        if (existing != null && existing.category == category &&
            existing.roomChatId == roomChatId
        ) {
            verifyTopic(existing) { stillThere ->
                if (stillThere) {
                    val renamed = existing.copy(folderName = name)
                    persistFolderMapping(renamed)
                    post(callback, StorageResult.Success(renamed))
                } else {
                    createTopic(folderKey, name, category, roomChatId, callback)
                }
            }
        } else {
            createTopic(folderKey, name, category, roomChatId, callback)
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
        val create = TdApi.CreateForumTopic().apply {
            chatId = roomChatId
            this.name = name
            isNameImplicit = false
            icon = TdApi.ForumTopicIcon().apply {
                color = category.topicIconColor
                customEmojiId = 0L
            }
        }
        send(create) { result, error ->
            val info = result as? TdApi.ForumTopicInfo
            if (info != null && info.forumTopicId != 0) {
                val mapping = FolderTopicMapping(
                    folderKey, name, category, roomChatId, info.forumTopicId
                )
                persistFolderMapping(mapping)
                post(callback, StorageResult.Success(mapping))
            } else {
                post(
                    callback,
                    StorageResult.Failure(
                        "Could not create folder topic \"$name\": " +
                            (error ?: "Telegram did not return the topic.")
                    )
                )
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
     * Manual upload with auto-sort: each file goes to the room matching
     * its type (General topic), as a document. Sequential queue with
     * per-file progress. Requires ensureStorage to have succeeded.
     */
    fun uploadAutoSorted(
        items: List<UploadItem>,
        deleteSourcesAfterUpload: Boolean = false,
        waitForUploadComplete: Boolean = true,
        onProgress: (UploadProgress) -> Unit = {},
        onComplete: (uploaded: List<UploadedFile>, failed: List<Pair<String, String>>) -> Unit
    ) {
        val rooms = layout().roomChatIds
        uploadQueue(
            items = items,
            targetFor = { item ->
                val category = classify(item.fileName, item.mimeType)
                val chatId = rooms[category] ?: 0L
                if (chatId == 0L) null else Triple(chatId, null, category)
            },
            missingTargetMessage = "TeleCloud storage is not set up yet.",
            deleteSourcesAfterUpload = deleteSourcesAfterUpload,
            waitForUploadComplete = waitForUploadComplete,
            onProgress = onProgress,
            onComplete = onComplete
        )
    }

    /** Upload while inside a folder: everything goes to that folder topic. */
    fun uploadToFolder(
        folderKey: String,
        folderName: String,
        category: StorageCategory = StorageCategory.OTHERS,
        items: List<UploadItem>,
        deleteSourcesAfterUpload: Boolean = false,
        waitForUploadComplete: Boolean = true,
        onProgress: (UploadProgress) -> Unit = {},
        onComplete: (uploaded: List<UploadedFile>, failed: List<Pair<String, String>>) -> Unit
    ) {
        ensureFolderTopic(folderKey, folderName, category) { result ->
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

    /** Auto-backup upload into the All Backup room (General topic). */
    fun uploadToAllBackup(
        items: List<UploadItem>,
        deleteSourcesAfterUpload: Boolean = false,
        waitForUploadComplete: Boolean = false,
        onProgress: (UploadProgress) -> Unit = {},
        onComplete: (uploaded: List<UploadedFile>, failed: List<Pair<String, String>>) -> Unit
    ) {
        val chatId = layout().allBackupChatId
        uploadQueue(
            items = items,
            targetFor = { if (chatId == 0L) null else Triple(chatId, null, null) },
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
     * Sends one file as a document (InputMessageDocument — Telegram does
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
                    // UpdateMessageSendFailed — handled below.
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
        category: StorageCategory = StorageCategory.OTHERS,
        callback: (StorageResult<List<Long>>) -> Unit
    ) {
        val fromChatId = layout().allBackupChatId
        if (fromChatId == 0L) {
            post(callback, StorageResult.Failure("All Backup is not set up yet."))
            return
        }
        ensureFolderTopic(folderKey, folderName, category) { result ->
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
     * contain fewer files than [limit] while more history exists —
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
