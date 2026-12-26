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

/**
 * The ONE place that decides how a TeleCloud supergroup is created.
 *
 * Regression guard for the v0.4.3/v0.4.5 bug: createRoom passed the
 * two booleans positionally and Telegram created CHANNELS with no
 * topics. Current TDLib docs list the constructor order as
 * (title, isForum, isChannel), yet the pinned TDLib build on device
 * created channels from exactly that order, so positional order is
 * NEVER trusted here: both creation sites use the no-arg constructor
 * plus named field assignment (isForum / isChannel), which is
 * unambiguous in the generated TdApi.java of any TDLib version. Every
 * TeleCloud room and folder group must be a private forum GROUP:
 * isChannel = false, isForum = true. Both creation sites
 * (TelegramStorage.createRoom and TelegramClientManager.createFolder)
 * build their request from [args], and the unit test
 * TeleCloudGroupCreationTest pins these values so a channel can never
 * ship again. Pure Kotlin (no TDLib/Android types) so it is JVM
 * testable as-is.
 */
object ForumGroupCreation {
    /** Never true: TeleCloud rooms are groups, never channels. */
    const val IS_CHANNEL = false
    /** Always true: topics must work from the start. */
    const val IS_FORUM = true

    data class Args(
        val title: String,
        val isChannel: Boolean,
        val isForum: Boolean,
        val description: String
    )

    fun args(title: String, description: String): Args {
        check(!IS_CHANNEL && IS_FORUM) {
            "TeleCloud rooms must be forum groups (isChannel=false, isForum=true)"
        }
        return Args(title, IS_CHANNEL, IS_FORUM, description)
    }

    /** Guard cases; returns descriptions of any that fail. */
    fun selfCheck(): List<String> {
        val failures = mutableListOf<String>()
        val sample = args("TeleCloud Photos", "sample")
        if (sample.isChannel) failures.add("forum group args must have isChannel=false")
        if (!sample.isForum) failures.add("forum group args must have isForum=true")
        if (IS_CHANNEL) failures.add("IS_CHANNEL must stay false")
        if (!IS_FORUM) failures.add("IS_FORUM must stay true")
        return failures
    }
}

/** One short, calm setup error: deduped sentences, hard length cap. */
object SetupErrorText {
    fun short(message: String): String {
        val sentences = message.split(Regex("(?<=\\.)\\s+"))
            .map { it.trim() }.filter { it.isNotBlank() }
        val deduped = sentences.distinctBy {
            it.lowercase().replace(Regex("telecloud (photos|videos|audio|documents|others|all backup)"), "room")
        }
        var text = deduped.joinToString(" ")
        if (text.length > 280) {
            text = text.take(277).substringBeforeLast(" ") + "..."
        }
        return text
    }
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
    val logoDoneChatIds: Set<Long> = emptySet(),
    /**
     * Honest result of the last old-channel check/migration ("" = not
     * run yet). Names every old channel that was kept and why, so user
     * files are never silently left in a channel.
     */
    val migrationStatus: String = "",
    /**
     * Room chat ids setup has verified with Telegram as forum groups
     * (isChannel = false and isForum = true). A mapped room not in this
     * set is not claimed as a verified group in the setup card; it may
     * be an old channel from the v0.4.3 bug until setup re-checks it.
     */
    val verifiedGroupChatIds: Set<Long> = emptySet(),
    /**
     * Old channel (or other unusable) chat ids per room key whose files
     * still need migrating into the proper forum group, or which were
     * kept after migration. Persisted so a retry resumes the migration
     * instead of forgetting the old channel.
     */
    val pendingChannelMigrations: Map<String, List<Long>> = emptyMap(),
    /**
     * Telegram account id this mapping belongs to (0 = legacy mapping
     * written before account keying, adopted by the first account that
     * verifies it). A mapping whose account id differs from the signed
     * in account is never reused for that account; see
     * TelegramStorage.swapAccountMapping.
     */
    val accountId: Long = 0L,
    /**
     * Per room key, how the group was obtained on the last setup run:
     * "found" (existing group adopted or mapped group reused) or
     * "created" (setup created it). Shown in the setup card so a
     * re-login that reuses groups says so instead of looking like it
     * made new ones.
     */
    val roomOrigins: Map<String, String> = emptyMap()
) {
    val isSetUp: Boolean
        get() = allBackupChatId != 0L &&
            StorageCategory.entries.all { (roomChatIds[it] ?: 0L) != 0L }
    val hasChatFolderTab: Boolean get() = chatFolderId != 0
    /** All 6 room ids, in setup order (5 categories, then All Backup). */
    val allRoomChatIds: List<Long>
        get() = StorageCategory.entries.map { roomChatIds[it] ?: 0L } + allBackupChatId
    /** True only when every room was verified as a forum group. */
    val allGroupsVerified: Boolean
        get() = isSetUp && allRoomChatIds.all { it in verifiedGroupChatIds }
    fun isVerifiedGroup(chatId: Long): Boolean =
        chatId != 0L && chatId in verifiedGroupChatIds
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
        // Regression guard: rooms are forum groups, never channels.
        failures.addAll(ForumGroupCreation.selfCheck())
        return failures
    }
}

/**
 * An old chat that must not be used as a room (a channel created by the
 * v0.4.3 bug, or another unusable mapped chat) whose files still need
 * migrating into the proper forum group for [roomKey]. [wasMapped] is
 * true when this app's persisted layout pointed at it, which proves
 * the app created/mapped it; an exact-title channel found by search
 * needs creator + description proof before it may ever be deleted.
 */
data class ChannelMigrationSource(
    val roomKey: String,
    val category: StorageCategory?,
    val title: String,
    val oldChatId: Long,
    val wasMapped: Boolean,
    /**
     * "channel" for an old channel from the isChannel bug, or
     * "duplicateGroup" for an extra verified TeleCloud forum group
     * with the same title (created by an earlier run that could not
     * see the first one). Both are migrated into the kept group the
     * same way; neither is ever deleted before its files are copied
     * and app creation is proven.
     */
    val sourceKind: String = "channel"
) {
    /** Wording for status text: never calls a group a channel. */
    val label: String
        get() = if (sourceKind == "duplicateGroup") "duplicate group" else "old channel"
}

/** Result of ensuring one room: the verified forum group plus any old
 * channels or duplicate groups found for that room that still need
 * file migration. [origin] is "found" when an existing group was
 * reused or adopted and "created" when setup created a new one. */
data class RoomOutcome(
    val groupChatId: Long,
    val migrationSources: List<ChannelMigrationSource> = emptyList(),
    /** Pending ids proven gone, or proven to be the group itself. */
    val clearedMigrationIds: List<Long> = emptyList(),
    val origin: String = "",
    /**
     * True only when setup itself just created a chat and Telegram
     * proved it is a CHANNEL. Setup must stop immediately: creating
     * the remaining rooms would repeat the same wrong creation.
     */
    val createdChannel: Boolean = false
)

/** Aggregate result of one channel migration pass. [failed] is true
 * only when files/messages could not be copied and remain solely in
 * an old channel; a kept channel whose files are safely copied is
 * reported in [status] without failing setup. */
data class MigrationOutcome(val status: String, val failed: Boolean)

/** A user folder mapped to a forum topic inside a category room. */
data class FolderTopicMapping(
    val folderKey: String,
    val folderName: String,
    val category: StorageCategory,
    val roomChatId: Long,
    val topicId: Int,
    /** Account this topic belongs to; 0 = legacy, not yet keyed. */
    val accountId: Long = 0L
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

/** Real per-folder totals from Telegram history. [complete] is false
 *  when the safety page cap stopped the count, so the UI must show
 *  the count as a minimum ("1000+ files"), never as an exact total. */
data class FolderFileStats(
    val fileCount: Int,
    val totalBytes: Long,
    val complete: Boolean
)

/** Files gathered across history pages. [complete] is false when more
 *  history exists past the safety cap, so counts from this list are
 *  loaded-only and must be labelled that way. */
data class CloudFileCollection(
    val files: List<TelegramCloudFile>,
    val complete: Boolean
)

/**
 * Row data for the HTML "Photo auto-sync" row, from the real
 * auto-sync store and pending scan. [pendingPhotos] is null when
 * photo permission is missing (unknown, not zero); [upToDate] is
 * null in that case too, so the UI never claims "up to date" blind.
 */
data class PhotoAutoSyncRowData(
    val enabled: Boolean,
    val photosBackedUp: Int,
    val pendingPhotos: Int?,
    val upToDate: Boolean?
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

    /** One in-flight storage upload, for cancel-by-file-id. */
    private class ActiveUpload(
        val path: String,
        val chatId: Long,
        @Volatile var fileId: Int = 0,
        @Volatile var messageId: Long = 0L,
        val onCancelled: () -> Unit
    )

    private val activeUploadsByPath = ConcurrentHashMap<String, ActiveUpload>()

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

        /** Safety cap on messages scanned per old channel per run.
         * Hitting it keeps the channel and says so; a retry continues. */
        private const val MIGRATION_SCAN_CAP = 10_000

        /** TDLib service-message content types, by class name. */
        private val SERVICE_MESSAGE_TYPES = setOf(
            "MessageChatAddMembers", "MessageChatDeleteMember",
            "MessageChatChangeTitle", "MessageChatChangePhoto",
            "MessageChatDeletePhoto", "MessageChatSetTheme",
            "MessageChatSetBackground", "MessageChatJoinByLink",
            "MessageChatJoinByRequest", "MessageChatUpgradeTo",
            "MessageChatUpgradeFrom", "MessageSupergroupChatCreate",
            "MessageBasicGroupChatCreate", "MessageForumTopicCreated",
            "MessageForumTopicEdited", "MessageForumTopicIsClosedToggled",
            "MessageForumTopicIsHiddenToggled", "MessagePinMessage",
            "MessageScreenshotTaken", "MessageContactRegistered",
            "MessageWebsiteConnected", "MessageCustomServiceAction",
            "MessageGameScore", "MessagePaymentSuccessful",
            "MessagePaymentSuccessfulBot", "MessageCall",
            "MessageGroupCall", "MessageVideoChatStarted",
            "MessageVideoChatEnded", "MessageVideoChatParticipantsInvited",
            "MessageProximityAlertTriggered", "MessageSuggestProfilePhoto",
            "MessageGiveawayCreated", "MessageGiveawayCompleted",
            "MessageGiveawayWinners", "MessageBoostApply",
            "MessageChatBoost", "MessageDirectMessagePriceChanged",
            "MessagePaidMessagePriceChanged", "MessageChecklistTasksDone",
            "MessageChecklistTasksAdded"
        )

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
        // Account keying: a mapping recorded for a different Telegram
        // account must never be reused (its chat ids belong to that
        // account). Report an empty layout until ensureStorage swaps
        // in this account's own mapping. Legacy mappings with no
        // account id yet are still returned and get keyed on setup.
        val mappedAccountId = prefs.getLong("account_id", 0L)
        val signedInId = manager.currentUserIdOrZero
        if (mappedAccountId != 0L && signedInId != 0L &&
            mappedAccountId != signedInId
        ) {
            return StorageLayout(accountId = mappedAccountId)
        }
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
        val pendingMigrations = mutableMapOf<String, List<Long>>()
        try {
            val raw = JSONObject(prefs.getString("pending_channel_migrations", "{}") ?: "{}")
            raw.keys().forEach { key ->
                val array = raw.optJSONArray(key)
                val ids = if (array == null) emptyList() else
                    (0 until array.length()).map { array.optLong(it, 0L) }
                        .filter { it != 0L }.distinct()
                if (ids.isNotEmpty()) pendingMigrations[key] = ids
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
                .split(",").mapNotNull { it.trim().toLongOrNull() }.toSet(),
            migrationStatus = prefs.getString("migration_status", "").orEmpty(),
            verifiedGroupChatIds = prefs.getString("verified_group_chat_ids", "").orEmpty()
                .split(",").mapNotNull { it.trim().toLongOrNull() }.toSet(),
            pendingChannelMigrations = pendingMigrations,
            accountId = mappedAccountId,
            roomOrigins = try {
                val raw = JSONObject(prefs.getString("room_origins", "{}") ?: "{}")
                raw.keys().asSequence()
                    .map { key -> key to raw.optString(key, "") }
                    .filter { it.second.isNotBlank() }.toMap()
            } catch (_: Exception) { emptyMap() }
        )
    }

    /** True once every room + All Backup exist (chat-folder tab optional). */
    fun isSetUp(): Boolean = layout().isSetUp

    private fun persistLayout(layout: StorageLayout) {
        val rooms = JSONObject()
        layout.roomChatIds.forEach { (category, id) -> rooms.put(category.name, id) }
        val sectors = JSONObject()
        layout.sectorTopicIds.forEach { (key, id) -> sectors.put(key, id) }
        val pendingMigrations = JSONObject()
        layout.pendingChannelMigrations.forEach { (key, ids) ->
            if (ids.isNotEmpty()) pendingMigrations.put(key, JSONArray(ids))
        }
        prefs.edit()
            .putInt("chat_folder_id", layout.chatFolderId)
            .putString("rooms", rooms.toString())
            .putLong("all_backup_chat_id", layout.allBackupChatId)
            .putString("sector_topics", sectors.toString())
            .putString("chat_folder_warning", layout.chatFolderWarning)
            .putString("topic_cleanup_status", layout.topicCleanupStatus)
            .putString("logo_status", layout.logoStatus)
            .putString("logo_done_chat_ids", layout.logoDoneChatIds.joinToString(","))
            .putString("migration_status", layout.migrationStatus)
            .putString(
                "verified_group_chat_ids",
                layout.verifiedGroupChatIds.joinToString(",")
            )
            .putString("pending_channel_migrations", pendingMigrations.toString())
            .putLong("account_id", layout.accountId)
            .putString(
                "room_origins",
                JSONObject(layout.roomOrigins).toString()
            )
            .commit()
    }

    /** Prefs keys that together are one account's storage mapping. */
    private val mappingKeys = listOf(
        "chat_folder_id", "rooms", "all_backup_chat_id", "sector_topics",
        "chat_folder_warning", "topic_cleanup_status", "logo_status",
        "logo_done_chat_ids", "migration_status",
        "verified_group_chat_ids", "pending_channel_migrations",
        "room_origins", "folder_topics", "migration_copied_message_ids"
    )

    /**
     * Makes the persisted mapping belong to [accountId] before setup
     * reads it. Same account (or a legacy mapping with no account id,
     * which this account adopts after verification): nothing moves.
     * Different account: the previous account's whole mapping (groups,
     * topics, chat folder tab, folder topics, migration state) is
     * archived under its own account id and this account's archived
     * mapping, if any, is restored; otherwise setup starts from an
     * empty mapping and adopts this account's existing TeleCloud
     * groups by search. Another account's chat ids are never reused.
     */
    private fun swapAccountMapping(accountId: Long) {
        if (accountId == 0L) return
        val mappedAccountId = prefs.getLong("account_id", 0L)
        if (mappedAccountId == accountId) return
        if (mappedAccountId == 0L) {
            // Legacy mapping: key it to this account. ensureRoom still
            // verifies every mapped chat with Telegram before use, and
            // a chat that is not this account's fails that check
            // instead of being silently used.
            prefs.edit().putLong("account_id", accountId).commit()
            return
        }
        val editor = prefs.edit()
        // Archive the outgoing account's mapping.
        val outgoing = JSONObject()
        mappingKeys.forEach { key ->
            when (val value = prefs.all[key]) {
                is String -> outgoing.put(key, value)
                is Int -> outgoing.put(key, value)
                is Long -> outgoing.put(key, value)
                else -> Unit
            }
        }
        editor.putString("account_mapping_$mappedAccountId", outgoing.toString())
        // Clear, then restore this account's archived mapping if any.
        mappingKeys.forEach { editor.remove(it) }
        val incomingRaw = prefs.getString("account_mapping_$accountId", null)
        if (incomingRaw != null) {
            try {
                val incoming = JSONObject(incomingRaw)
                mappingKeys.forEach { key ->
                    when (val value = incoming.opt(key)) {
                        is String -> editor.putString(key, value)
                        is Int -> editor.putInt(key, value)
                        is Long -> editor.putLong(key, value)
                        is Number -> {
                            if (key == "chat_folder_id") {
                                editor.putInt(key, value.toInt())
                            } else {
                                editor.putLong(key, value.toLong())
                            }
                        }
                        else -> Unit
                    }
                }
            } catch (_: Exception) { }
        }
        editor.putLong("account_id", accountId)
        editor.commit()
        chatIndex = null
        chatIndexComplete = false
        chatIndexAtMs = 0L
    }

    /**
     * Signed-in account id, asking Telegram when the manager has not
     * recorded it yet (login publishes AUTHORIZED before GetMe
     * returns, so setup can start before the id is known). Callback
     * gets 0 only when Telegram itself did not answer, in which case
     * setup must not create anything blind.
     */
    private fun resolveAccountId(callback: (Long) -> Unit) {
        val known = manager.currentUserIdOrZero
        if (known != 0L) {
            callback(known)
            return
        }
        send(TdApi.GetMe()) { result, _ ->
            callback((result as? TdApi.User)?.id ?: 0L)
        }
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
                val mappingAccountId = item.optLong("accountId", 0L)
                val signedInId = manager.currentUserIdOrZero
                if (key.isBlank() || roomChatId == 0L || topicId == 0) null
                else if (mappingAccountId != 0L && signedInId != 0L &&
                    mappingAccountId != signedInId
                ) {
                    // Another account's topic: never reuse it.
                    null
                } else FolderTopicMapping(
                    key, item.optString("folderName", key), category,
                    roomChatId, topicId, mappingAccountId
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
                    .put("accountId", item.accountId)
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
                    .put("accountId", item.accountId)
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
    // True when the chat index provably covers the account (both chat
    // lists fully loaded, or the server title search answered), so
    // "no existing TeleCloud group" is a checked fact and creating
    // one cannot duplicate a group the index simply had not loaded.
    private var chatIndexComplete: Boolean = false
    private var chatIndexAtMs: Long = 0L

    fun ensureStorage(callback: (StorageResult<StorageLayout>) -> Unit) =
        ensureStorage(onProgress = {}, callback = callback)

    /**
     * Creates whatever is missing, in this order, with visible progress:
     * 1. the 6 separate private forum GROUPS (Photos, Videos, Audio,
     *    Documents, Others, All Backup), each verified with Telegram as
     *    isChannel = false and isForum = true before it is used;
     * 2. the one default topic inside each group;
     * 3. one topic per existing user folder, in its matching group;
     * 4. cleanup of extra default topics an older version created;
     * 5. migration of files out of any old CHANNELS an earlier bug
     *    created instead of groups (see [migrateChannelSources]);
     * 6. the TeleCloud logo on each group;
     * 7. the "TeleCloud" chat folder tab, verified via GetChatFolder to
     *    really contain all 6 group ids.
     *
     * Failure propagation: a failure in an earlier step never silently
     * skips the tab step. Failures are collected, the remaining steps
     * still run (everything is idempotent and resumable), the tab step
     * always runs last, and only then is the collected failure
     * reported with the partial layout and the real tab outcome. The
     * tab itself is the one optional piece: if Telegram refuses it
     * (for example the chat folder limit), groups/topics still succeed
     * and the exact reason plus what to do is kept in
     * [StorageLayout.chatFolderWarning]; setup never claims the tab
     * holds the groups while that warning is set, and the tab can be
     * retried on its own via [retryChatFolderTab].
     *
     * Old channels: a mapped or exact-title chat that Telegram reports
     * as a channel (ChatTypeSupergroup.isChannel = true) is never used
     * as a group. A proper forum group is adopted or created instead,
     * its topics, logo and tab membership are recreated by the steps
     * above, and the channel's files are copied into the matching
     * group topics. The old channel is deleted only when every file
     * was copied and it is proven app-created; otherwise it is kept
     * and named exactly in [StorageLayout.migrationStatus]. User files
     * are never silently deleted.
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
        // Account first: the mapping is keyed by account id, and a
        // different account's mapping is swapped out before anything
        // is read, verified, adopted or created. Without a known
        // account id nothing is created blind.
        resolveAccountId { accountId ->
            if (accountId == 0L) {
                finishSetup(
                    StorageResult.Failure(
                        "Telegram did not say which account is signed in, " +
                            "so TeleCloud storage was not changed. " +
                            "Tap Retry setup in a moment.",
                        layout()
                    ),
                    onProgress, callback
                )
                return@resolveAccountId
            }
            swapAccountMapping(accountId)
            proceedEnsureStorage(accountId, onProgress, callback)
        }
    }

    private fun proceedEnsureStorage(
        accountId: Long,
        onProgress: (SetupProgress) -> Unit,
        callback: (StorageResult<StorageLayout>) -> Unit
    ) {
        // The chat index is cached for a few minutes (see
        // loadChatIndex) so repeat setup runs in one process do not
        // reload every chat list; account swaps and setup failures
        // clear it.
        val current = layout()
        val roomOrigins = current.roomOrigins.toMutableMap()
        val rooms = current.roomChatIds.toMutableMap()
        var allBackupChatId = current.allBackupChatId
        val sectorTopicIds = current.sectorTopicIds.toMutableMap()
        var chatFolderId = current.chatFolderId
        var chatFolderWarning = current.chatFolderWarning
        var topicCleanupStatus = current.topicCleanupStatus
        var logoStatus = current.logoStatus
        val logoDoneChatIds = current.logoDoneChatIds.toMutableSet()
        var migrationStatus = current.migrationStatus
        val verifiedGroupChatIds = current.verifiedGroupChatIds.toMutableSet()
        val pendingMigrations = current.pendingChannelMigrations
            .mapValues { it.value.toMutableList() }.toMutableMap()
        // Old channels found this run, plus every id the tab must drop.
        val migrationSources = mutableListOf<ChannelMigrationSource>()
        val tabRemoveChatIds = mutableSetOf<Long>()
        pendingMigrations.values.forEach { tabRemoveChatIds.addAll(it) }
        // Earlier-step failures: collected, reported after the tab step.
        val failures = mutableListOf<String>()

        // Work list: each category group separately, All Backup last.
        val work = mutableListOf<Triple<String, StorageCategory?, String>>()
        StorageCategory.entries.forEach { work.add(Triple(it.name, it, it.roomTitle)) }
        work.add(Triple(StorageRouting.ALL_BACKUP_KEY, null, ALL_BACKUP_TITLE))
        fun roomChatId(category: StorageCategory?): Long =
            if (category != null) rooms[category] ?: 0L else allBackupChatId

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
            foldersToBackfill.size +
            pendingMigrations.values.sumOf { it.size } + 1
        var completedSteps = 0
        fun progress(message: String, warning: Boolean = false) {
            val event = SetupProgress(message, completedSteps, totalSteps, warning)
            mainHandler.post {
                onProgress(event)
                synchronized(setupLock) { setupProgressListeners.toList() }
                    .forEach { it(event) }
            }
        }
        fun snapshot(): StorageLayout {
            val currentRoomIds = work.map { roomChatId(it.second) }
                .filter { it != 0L }.toSet()
            return StorageLayout(
                chatFolderId, rooms.toMap(), allBackupChatId,
                sectorTopicIds.toMap(), chatFolderWarning, topicCleanupStatus,
                logoStatus, logoDoneChatIds.toSet(), migrationStatus,
                verifiedGroupChatIds.intersect(currentRoomIds),
                pendingMigrations.filterValues { it.isNotEmpty() }
                    .mapValues { it.value.distinct() },
                accountId = accountId,
                roomOrigins = roomOrigins.toMap()
            )
        }

        // Last phase, always runs: TeleCloud tab, verified to hold all
        // 6 groups. A tab failure is a warning with the exact Telegram
        // error and what to do, never a fake success; collected earlier
        // failures are reported only after this step has run.
        fun tabPhase() {
            progress("Putting the 6 groups into the \"$CHAT_FOLDER_NAME\" tab")
            ensureChatFolderTab(snapshot(), tabRemoveChatIds) { result ->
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
                val tabOutcome = if (chatFolderWarning.isBlank()) {
                    "TeleCloud tab: created with all 6 groups inside it."
                } else {
                    "TeleCloud tab: not confirmed. $chatFolderWarning"
                }
                if (failures.isEmpty()) {
                    progress(
                        if (chatFolderWarning.isBlank())
                            "TeleCloud storage is ready: 6 groups, each with its " +
                                "default topic, in the \"$CHAT_FOLDER_NAME\" tab."
                        else
                            "Groups and default topics are ready. $tabOutcome",
                        warning = chatFolderWarning.isNotBlank()
                    )
                    finishSetup(StorageResult.Success(snapshot()), onProgress, callback)
                } else {
                    val message = SetupErrorText.short(
                        failures.distinct().joinToString(" ")
                    ) + " " + tabOutcome +
                        " Tap Retry setup to continue. Groups and topics " +
                        "already created will be reused, not duplicated."
                    progress(message, warning = true)
                    finishSetup(
                        StorageResult.Failure(message, snapshot()), onProgress, callback
                    )
                }
            }
        }

        // Phase 6: TeleCloud logo as every group's profile photo.
        // A logo failure is collected and reported, but never blocks
        // the tab step. Idempotent: recorded groups are skipped.
        lateinit var logoStep: (Int) -> Unit
        logoStep = { index ->
            if (index >= work.size) {
                if (failures.none { it.startsWith("Group logo") }) {
                    logoStatus = "Group logo: TeleCloud logo is set on all 6 groups."
                }
                persistLayout(snapshot())
                tabPhase()
            } else {
                val (_, category, title) = work[index]
                val chatId = roomChatId(category)
                when {
                    chatId == 0L -> {
                        completedSteps++
                        progress("TeleCloud logo skipped for $title: group is missing", true)
                        logoStep(index + 1)
                    }
                    chatId in logoDoneChatIds -> {
                        // A persisted "logo done" record is not proof:
                        // if Telegram shows no photo (letter avatar),
                        // upload again instead of skipping forever.
                        chatHasPhoto(chatId) { hasPhoto ->
                            if (hasPhoto) {
                                completedSteps++
                                progress("TeleCloud logo already set on $title")
                                logoStep(index + 1)
                            } else {
                                logoDoneChatIds.remove(chatId)
                                progress(
                                    "TeleCloud logo missing on $title, " +
                                        "uploading it again"
                                )
                                logoStep(index)
                            }
                        }
                    }
                    else -> {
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
                                    val message = "Group logo failed for $title: " +
                                        result.message
                                    logoStatus = message +
                                        " Tap Retry setup to try again."
                                    failures.add(message)
                                    completedSteps++
                                    persistLayout(snapshot())
                                    progress(message, warning = true)
                                    logoStep(index + 1)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Phase 5: move files out of old channels into the proper
        // group topics. Runs after topics exist, before logo and tab,
        // so tab membership is built from the groups only.
        fun migrationPhase() {
            if (migrationSources.isEmpty()) {
                migrationStatus = "Duplicate check: no old TeleCloud channels " +
                    "or duplicate groups were found. All rooms are groups."
                persistLayout(snapshot())
                progress(migrationStatus)
                logoStep(0)
                return
            }
            progress(
                "Checking ${migrationSources.size} old channel or duplicate " +
                    "group(s) and moving " +
                    "their files into the proper groups"
            )
            migrateChannelSources(
                migrationSources.distinctBy { it.oldChatId },
                snapshot(),
                sectorTopicIds,
                onStatus = { progress(it) },
                onSourceDone = { source, stillPending ->
                    completedSteps++
                    val pending = pendingMigrations.getOrPut(source.roomKey) {
                        mutableListOf()
                    }
                    if (stillPending) {
                        if (source.oldChatId !in pending) pending.add(source.oldChatId)
                    } else {
                        pending.remove(source.oldChatId)
                    }
                    persistLayout(snapshot())
                }
            ) { outcome ->
                migrationStatus = outcome.status
                if (outcome.failed) failures.add(outcome.status)
                persistLayout(snapshot())
                progress(outcome.status, warning = outcome.failed)
                logoStep(0)
            }
        }

        // Phase 4: best-effort cleanup of the extra default topics an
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
                migrationPhase()
            }
        }

        // Phase 3: one separate topic per existing user folder, inside
        // the matching category group. A folder whose mapping pointed
        // at an old channel gets its topic recreated in the new group
        // here; its files are moved by the migration phase.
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
                cleanupPhase()
            } else {
                val folder = foldersToBackfill[index]
                val category = folderMapping(folder.id)?.category
                    ?: StorageRouting.categoryForFolderContext(folder.category)
                    ?: StorageCategory.OTHERS
                if (roomChatId(category) == 0L) {
                    // Never call ensureFolderTopic here: it would try to
                    // start setup again and deadlock this run. The group
                    // failure is already recorded; tab still runs last.
                    completedSteps++
                    val message = "Topic for folder \"${folder.name}\" was " +
                        "not created because the ${category.roomTitle} " +
                        "group is missing."
                    failures.add(message)
                    progress(message, warning = true)
                    folderStep(index + 1)
                } else {
                progress(
                    "Checking topic for folder \"${folder.name}\" in ${category.roomTitle}"
                )
                ensureFolderTopic(folder.id, folder.name, category) { result ->
                    completedSteps++
                    when (result) {
                        is StorageResult.Success -> progress(
                            "Folder \"${folder.name}\" has its own topic in " +
                                category.roomTitle
                        )
                        is StorageResult.Failure -> {
                            val message = "Could not create the topic for folder " +
                                "\"${folder.name}\" in ${category.roomTitle}: " +
                                result.message
                            failures.add(message)
                            progress(message, warning = true)
                        }
                    }
                    folderStep(index + 1)
                }
                }
            }
        }

        // Phase 2: the one default topic inside each group.
        lateinit var topicStep: (Int) -> Unit
        topicStep = { index ->
            if (index >= work.size) {
                folderStep(0)
            } else {
                val (roomKey, category, title) = work[index]
                val chatId = roomChatId(category)
                val topics = StorageRouting.DEFAULT_TOPICS[roomKey].orEmpty()
                if (chatId == 0L) {
                    completedSteps += topics.size
                    progress("Default topic skipped for $title: group is missing", true)
                    topicStep(index + 1)
                } else {
                    progress("Checking the default topic in $title")
                    ensureSectorTopics(roomKey, title, chatId, topics, sectorTopicIds,
                        onEachDone = { topic ->
                            completedSteps++
                            persistLayout(snapshot())
                            progress("Default topic \"$topic\" is ready in $title")
                        },
                        onNote = { note -> progress(note) }
                    ) { result ->
                        when (result) {
                            is StorageResult.Success -> topicStep(index + 1)
                            is StorageResult.Failure -> {
                                failures.add(result.message)
                                progress(result.message, warning = true)
                                topicStep(index + 1)
                            }
                        }
                    }
                }
            }
        }

        // Phase 1: the six separate forum groups, each verified as a
        // group (not a channel) with forum topics on. A mapped or
        // exact-title channel is collected for migration and replaced
        // by a proper group; it is never used as the room.
        lateinit var roomStep: (Int) -> Unit
        roomStep = { index ->
            if (index >= work.size) {
                topicStep(0)
            } else {
                val (roomKey, category, title) = work[index]
                val existingId = roomChatId(category)
                progress("Checking the $title group")
                ensureRoom(
                    roomKey, category, title, existingId,
                    pendingMigrations[roomKey].orEmpty(),
                    onStatus = { progress(it) }
                ) { result ->
                    completedSteps++
                    when (result) {
                        is StorageResult.Success -> {
                            val groupId = result.value.groupChatId
                            if (category != null) rooms[category] = groupId
                            else allBackupChatId = groupId
                            verifiedGroupChatIds.add(groupId)
                            // A pending id that turned out to be this
                            // very group, or proven gone, is not a
                            // migration source.
                            pendingMigrations[roomKey]?.remove(groupId)
                            result.value.clearedMigrationIds.forEach { clearedId ->
                                pendingMigrations[roomKey]?.remove(clearedId)
                            }
                            if (existingId != 0L && existingId != groupId) {
                                // Room moved from an old channel to a new
                                // group: old topic ids and logo record
                                // belong to the channel, not the group.
                                sectorTopicIds.keys
                                    .filter { it.startsWith("$roomKey|") }
                                    .forEach { sectorTopicIds.remove(it) }
                                logoDoneChatIds.remove(existingId)
                                verifiedGroupChatIds.remove(existingId)
                            }
                            result.value.migrationSources.forEach { source ->
                                if (migrationSources.none {
                                        it.oldChatId == source.oldChatId
                                    }
                                ) {
                                    migrationSources.add(source)
                                }
                                tabRemoveChatIds.add(source.oldChatId)
                                val pending = pendingMigrations.getOrPut(roomKey) {
                                    mutableListOf()
                                }
                                if (source.oldChatId !in pending) {
                                    pending.add(source.oldChatId)
                                }
                            }
                            if (result.value.origin.isNotBlank()) {
                                roomOrigins[roomKey] = result.value.origin
                            }
                            persistLayout(snapshot())
                            progress(
                                when (result.value.origin) {
                                    "created" ->
                                        "Created the $title group (verified forum group)"
                                    "found" ->
                                        "Found existing $title group, reusing it " +
                                            "(verified forum group)"
                                    else ->
                                        "$title group is ready (verified forum group)"
                                }
                            )
                        }
                        is StorageResult.Failure -> {
                            // Old channels ensureRoom proved are not
                            // usable as this room stay recorded as
                            // pending migration sources, and a mapped
                            // channel stops being claimed as the room.
                            // A plain transient verification error has
                            // no such proof, so the mapping is kept and
                            // no duplicate group is created on retry.
                            val provenSources =
                                result.partial?.migrationSources.orEmpty()
                            provenSources.forEach { source ->
                                if (migrationSources.none {
                                        it.oldChatId == source.oldChatId
                                    }
                                ) {
                                    migrationSources.add(source)
                                }
                                tabRemoveChatIds.add(source.oldChatId)
                                val pending = pendingMigrations.getOrPut(roomKey) {
                                    mutableListOf()
                                }
                                if (source.oldChatId !in pending) {
                                    pending.add(source.oldChatId)
                                }
                            }
                            result.partial?.clearedMigrationIds?.forEach { clearedId ->
                                pendingMigrations[roomKey]?.remove(clearedId)
                            }
                            if (existingId != 0L &&
                                provenSources.any { it.oldChatId == existingId }
                            ) {
                                if (category != null) rooms.remove(category)
                                else allBackupChatId = 0L
                                verifiedGroupChatIds.remove(existingId)
                            }
                            val message = "Could not set up the \"$title\" " +
                                "group: ${result.message}"
                            if (message !in failures) failures.add(message)
                            persistLayout(snapshot())
                            progress(message, warning = true)
                            if (result.partial?.createdChannel == true) {
                                // HARD STOP: Telegram just made a
                                // channel where a group was asked
                                // for. Creating the remaining rooms
                                // would repeat the same wrong
                                // creation (the v0.4.5 six-channel
                                // bug). Fail loudly with ONE short
                                // message; no topics, logo or tab
                                // step runs on channels.
                                val stopMessage = SetupErrorText.short(
                                    result.message
                                )
                                persistLayout(snapshot())
                                progress(stopMessage, warning = true)
                                finishSetup(
                                    StorageResult.Failure(
                                        stopMessage, snapshot()
                                    ),
                                    onProgress, callback
                                )
                                return@ensureRoom
                            }
                        }
                    }
                    roomStep(index + 1)
                }
            }
        }
        roomStep(0)
    }

    /**
     * Retries only the TeleCloud tab step, without redoing groups,
     * topics, migration or logo. Uses the persisted layout; the tab is
     * claimed only after GetChatFolder confirms all 6 group ids are
     * included and no old channel id remains in it.
     */
    fun retryChatFolderTab(
        onProgress: (SetupProgress) -> Unit = {},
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
        // Same account keying as full setup: never edit a tab using
        // another account's group ids.
        resolveAccountId { accountId ->
            if (accountId == 0L) {
                finishSetup(
                    StorageResult.Failure(
                        "Telegram did not say which account is signed in, " +
                            "so the TeleCloud tab was not changed.",
                        layout()
                    ),
                    onProgress, callback
                )
                return@resolveAccountId
            }
            swapAccountMapping(accountId)
            proceedRetryChatFolderTab(accountId, onProgress, callback)
        }
    }

    private fun proceedRetryChatFolderTab(
        accountId: Long,
        onProgress: (SetupProgress) -> Unit,
        callback: (StorageResult<StorageLayout>) -> Unit
    ) {
        val current = layout().copy(accountId = accountId)
        val removeIds = current.pendingChannelMigrations.values.flatten().toSet()
        mainHandler.post {
            onProgress(SetupProgress("Putting the 6 groups into the \"$CHAT_FOLDER_NAME\" tab", 0, 1))
        }
        ensureChatFolderTab(current, removeIds) { result ->
            val next = when (result) {
                is StorageResult.Success ->
                    current.copy(chatFolderId = result.value.chatFolderId, chatFolderWarning = "")
                is StorageResult.Failure -> current.copy(
                    chatFolderId = result.partial?.chatFolderId
                        ?.takeIf { it != 0 } ?: current.chatFolderId,
                    chatFolderWarning = result.message
                )
            }
            persistLayout(next)
            mainHandler.post {
                onProgress(
                    SetupProgress(
                        if (next.chatFolderWarning.isBlank())
                            "TeleCloud tab: created with all 6 groups inside it."
                        else "TeleCloud tab: not confirmed. ${next.chatFolderWarning}",
                        1, 1, next.chatFolderWarning.isNotBlank()
                    )
                )
            }
            // Same contract as full setup: tab refusal is a warning on
            // a Success layout, with the exact reason persisted.
            finishSetup(StorageResult.Success(next), onProgress, callback)
        }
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
            if (error != null) {
                callback(StorageResult.Failure(friendlyError(error)))
            } else {
                // SetChatPhoto answering Ok is not proof the avatar
                // stuck (TE letter avatars shipped that way): read
                // the chat back and require a real photo, retrying
                // the read once for TDLib update lag.
                fun verifyPhoto(attemptsLeft: Int) {
                    send(TdApi.GetChat(chatId)) { chatResult, _ ->
                        val chat = chatResult as? TdApi.Chat
                        when {
                            chat?.photo != null ->
                                callback(StorageResult.Success(Unit))
                            attemptsLeft > 0 -> mainHandler.postDelayed(
                                { verifyPhoto(attemptsLeft - 1) }, 700L
                            )
                            else -> callback(
                                StorageResult.Failure(
                                    "Telegram accepted the logo for " +
                                        "$title but the group still has " +
                                        "no photo. Tap Retry setup."
                                )
                            )
                        }
                    }
                }
                verifyPhoto(1)
            }
        }
    }

    /** True only when Telegram shows a real photo on the chat. */
    private fun chatHasPhoto(chatId: Long, callback: (Boolean) -> Unit) {
        send(TdApi.GetChat(chatId)) { result, _ ->
            callback((result as? TdApi.Chat)?.photo != null)
        }
    }

    private fun finishSetup(
        result: StorageResult<StorageLayout>,
        onProgress: (SetupProgress) -> Unit,
        callback: (StorageResult<StorageLayout>) -> Unit
    ) {
        if (result is StorageResult.Failure) {
            chatIndex = null
            chatIndexComplete = false
            chatIndexAtMs = 0L
        }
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
     * Indexes existing chats once per setup run so a lost mapping
     * adopts the existing TeleCloud groups instead of creating
     * duplicates on every login.
     *
     * Root cause of the duplicate groups: the old index read only
     * GetChats(ChatListMain, 100). GetChats returns chats TDLib has
     * already loaded, from the start of the main list only, so a
     * TeleCloud group that was archived, beyond the first 100 chats,
     * or simply not loaded yet after a fresh login was invisible and
     * setup created a new one. Now both chat lists are fully loaded
     * with LoadChats until Telegram answers 404 (all loaded), the
     * ids are read back with a large limit, and a server title search
     * for "TeleCloud" is merged in. [chatIndexComplete] records
     * whether "no existing group" is actually proven; ensureRoom
     * refuses to create blind when it is not.
     */
    private fun loadChatIndex(callback: (StorageResult<List<TdApi.Chat>>) -> Unit) {
        val cached = chatIndex
        if (cached != null &&
            System.currentTimeMillis() - chatIndexAtMs < 10 * 60 * 1000L
        ) {
            callback(StorageResult.Success(cached))
            return
        }
        val chatIds = linkedSetOf<Long>()
        var listsFullyLoaded = 0
        var listsTruncated = false
        var searchAnswered = false
        var firstError: String? = null

        fun finishIndex() {
            val ids = chatIds.toList()
            val found = mutableListOf<TdApi.Chat>()
            var index = 0
            lateinit var next: () -> Unit
            next = {
                if (index >= ids.size) {
                    // Only both chat lists fully loaded (and not
                    // truncated by the read limit) prove that no
                    // existing group was missed. A server title
                    // search answering is NOT proof: it is capped
                    // and lags for just-created chats, and trusting
                    // it alone is how duplicates were created.
                    chatIndexComplete = listsFullyLoaded >= 2 &&
                        !listsTruncated
                    // Never cache an incomplete empty index: a retry
                    // must rescan instead of trusting it.
                    if (found.isNotEmpty() || chatIndexComplete) {
                        chatIndex = found
                        chatIndexAtMs = System.currentTimeMillis()
                    } else {
                        chatIndex = null
                        chatIndexAtMs = 0L
                    }
                    if (found.isEmpty() && !chatIndexComplete) {
                        callback(
                            StorageResult.Failure(
                                "Could not check your existing Telegram chats " +
                                    "before creating groups: " +
                                    friendlyError(firstError ?: "unknown Telegram error") +
                                    ". Nothing was created, so no duplicate " +
                                    "group can appear. Tap Retry setup."
                            )
                        )
                    } else {
                        callback(StorageResult.Success(found))
                    }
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

        // Server title search: finds TeleCloud chats even when the
        // local chat lists have not loaded them yet.
        fun searchOnServer() {
            val search = TdApi.SearchChatsOnServer().apply {
                query = "TeleCloud"
                typeFilter = null
                limit = 100
            }
            send(search) { result, error ->
                val chats = result as? TdApi.Chats
                if (chats != null) {
                    searchAnswered = true
                    chats.chatIds.forEach { chatIds.add(it) }
                } else if (firstError == null) {
                    firstError = error
                }
                finishIndex()
            }
        }

        fun readList(chatList: TdApi.ChatList, done: () -> Unit) {
            send(TdApi.GetChats(chatList, 1000)) { result, error ->
                val chats = result as? TdApi.Chats
                if (chats != null) {
                    if (chats.chatIds.size >= 1000) listsTruncated = true
                    chats.chatIds.forEach { chatIds.add(it) }
                } else if (firstError == null) {
                    firstError = error
                }
                done()
            }
        }

        // LoadChats pages chats in through updates; a 404 error means
        // the whole list is loaded. The raw send is used here because
        // the error code, not just its message, decides completion.
        fun loadList(chatList: TdApi.ChatList, roundsLeft: Int, done: () -> Unit) {
            if (roundsLeft <= 0) {
                readList(chatList, done)
                return
            }
            val load = TdApi.LoadChats().apply {
                this.chatList = chatList
                limit = 100
            }
            val sent = manager.sendRaw(load) { result ->
                val error = result as? TdApi.Error
                when {
                    error == null -> loadList(chatList, roundsLeft - 1, done)
                    error.code == 404 -> {
                        listsFullyLoaded++
                        readList(chatList, done)
                    }
                    else -> {
                        if (firstError == null) firstError = error.message
                        readList(chatList, done)
                    }
                }
            }
            if (!sent) {
                if (firstError == null) firstError = notReadyMessage()
                done()
            }
        }

        loadList(TdApi.ChatListMain(), 30) {
            loadList(TdApi.ChatListArchive(), 30) {
                searchOnServer()
            }
        }
    }

    /**
     * Verifies with Telegram that [chatId] really is a forum GROUP:
     * ChatTypeSupergroup.isChannel must be false and
     * Supergroup.isForum must be true. A group created without topics
     * gets forum mode turned on and is then re-checked. Callback error
     * is null only on verified success; [provedChannel] in the second
     * value is true when Telegram proved the chat is a channel, so the
     * caller records it as a migration source instead of using it.
     */
    private fun verifyForumGroup(
        chatId: Long,
        title: String,
        callback: (error: String?, provedChannel: Boolean) -> Unit
    ) {
        send(TdApi.GetChat(chatId)) { result, error ->
            val chat = result as? TdApi.Chat
            val type = chat?.type as? TdApi.ChatTypeSupergroup
            when {
                chat == null -> callback(
                    friendlyError(error ?: "Could not verify the $title group."), false
                )
                type == null -> callback(
                    "\"$title\" is not a supergroup group in Telegram, " +
                        "so topics cannot work in it.", false
                )
                type.isChannel -> callback(
                    "Telegram reports \"$title\" as a channel, not a group.", true
                )
                else -> {
                    val get = TdApi.GetSupergroup().apply {
                        supergroupId = type.supergroupId
                    }
                    send(get) { sgResult, sgError ->
                        val supergroup = sgResult as? TdApi.Supergroup
                        when {
                            supergroup == null -> callback(
                                friendlyError(
                                    sgError ?: "Could not verify the $title group."
                                ), false
                            )
                            supergroup.isChannel -> callback(
                                "Telegram reports \"$title\" as a channel, " +
                                    "not a group.", true
                            )
                            supergroup.isForum -> callback(null, false)
                            else -> {
                                // Older group without topics: turn forum
                                // mode on, then verify again before use.
                                val toggle = TdApi.ToggleSupergroupIsForum().apply {
                                    supergroupId = type.supergroupId
                                    isForum = true
                                    hasForumTabs = false
                                }
                                send(toggle) { _, toggleError ->
                                    if (toggleError != null) {
                                        callback(friendlyError(toggleError), false)
                                    } else {
                                        val recheck = TdApi.GetSupergroup().apply {
                                            supergroupId = type.supergroupId
                                        }
                                        send(recheck) { reResult, reError ->
                                            val again = reResult as? TdApi.Supergroup
                                            when {
                                                again == null -> callback(
                                                    friendlyError(
                                                        reError ?: "Could not " +
                                                            "verify the $title group."
                                                    ), false
                                                )
                                                again.isChannel -> callback(
                                                    "Telegram reports \"$title\" " +
                                                        "as a channel, not a group.",
                                                    true
                                                )
                                                again.isForum ->
                                                    callback(null, false)
                                                else -> callback(
                                                    "\"$title\" is a group but " +
                                                        "Telegram did not turn " +
                                                        "topics on for it.", false
                                                )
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
    }

    /**
     * Proof a chat was created by TeleCloud, required before an
     * unmapped exact-title chat may be adopted as a room, migrated,
     * or deleted: exact title, the signed-in user is its creator,
     * and its description carries the TeleCloud marker every room
     * and folder group is created with. Callback true = proven,
     * false = proven not ours (a chat the user made themselves with
     * the same name is left completely alone), null = could not
     * check, with Telegram's error; callers must not create or
     * delete anything on a null.
     */
    private fun proveTeleCloudChat(
        chat: TdApi.Chat,
        title: String,
        callback: (proven: Boolean?, error: String?) -> Unit
    ) {
        val type = chat.type as? TdApi.ChatTypeSupergroup
        val userId = manager.currentUserIdOrZero
        if (type == null || chat.title.trim() != title) {
            callback(false, null)
            return
        }
        if (userId == 0L) {
            callback(null, "the signed-in account is not known yet")
            return
        }
        send(
            TdApi.GetChatMember(chat.id, TdApi.MessageSenderUser(userId))
        ) { memberResult, memberError ->
            val member = memberResult as? TdApi.ChatMember
            when {
                member == null -> callback(
                    null,
                    friendlyError(memberError ?: "could not check who created \"$title\"")
                )
                member.status !is TdApi.ChatMemberStatusCreator ->
                    callback(false, null)
                else -> {
                    val get = TdApi.GetSupergroupFullInfo().apply {
                        supergroupId = type.supergroupId
                    }
                    send(get) { infoResult, infoError ->
                        val info = infoResult as? TdApi.SupergroupFullInfo
                        if (info == null) {
                            callback(
                                null,
                                friendlyError(
                                    infoError ?: "could not read the \"$title\" description"
                                )
                            )
                        } else {
                            callback(
                                info.description.contains("TeleCloud", ignoreCase = true),
                                null
                            )
                        }
                    }
                }
            }
        }
    }

    /** File/message counts in the newest page, for duplicate choice. */
    private fun probeChatFiles(
        chatId: Long,
        callback: (files: Int, messages: Int) -> Unit
    ) {
        send(TdApi.GetChatHistory(chatId, 0L, 0, 100, false)) { result, _ ->
            val page = (result as? TdApi.Messages)?.messages?.toList().orEmpty()
            callback(page.count { toStorageFile(it) != null }, page.size)
        }
    }

    /**
     * Ensures one room is a verified private forum GROUP, idempotently.
     *
     * Detection order: the mapped chat and any pending migration ids
     * are checked directly with GetChat, then existing chats are
     * searched by exact title over the fully loaded chat index.
     * Rules that stop duplicates on re-login, restart, update and
     * retry:
     * - a mapped group that still verifies is reused, nothing created;
     * - an unmapped exact-title group is adopted only when proven
     *   TeleCloud-created (creator + description marker, see
     *   [proveTeleCloudChat]) and verified as a forum group;
     * - when several proven groups share the title, all are checked,
     *   the one holding files is kept (mapped one wins ties), and
     *   the others become duplicate-group migration sources whose
     *   files are moved into the kept group before any cleanup;
     * - an exact-title channel is a migration source only when
     *   mapped or proven TeleCloud-created, and is never used or
     *   labelled as the group;
     * - a new group is created only when the chat index provably
     *   covers the account and no proven group exists; an incomplete
     *   index or a transient check error is a Failure, never a
     *   reason to create blind and duplicate.
     */
    private fun ensureRoom(
        roomKey: String,
        category: StorageCategory?,
        title: String,
        existingChatId: Long,
        pendingOldIds: List<Long>,
        onStatus: (String) -> Unit = {},
        callback: (StorageResult<RoomOutcome>) -> Unit
    ) {
        val sources = linkedMapOf<Long, ChannelMigrationSource>()
        val clearedIds = mutableListOf<Long>()
        // Candidate groups by chat id, with whether the mapping or a
        // pending record already proves the app created them.
        val candidateChats = linkedMapOf<Long, TdApi.Chat>()
        val provenCandidateIds = mutableSetOf<Long>()

        fun addSource(chatId: Long, wasMapped: Boolean, kind: String = "channel") {
            if (chatId == 0L) return
            val previous = sources[chatId]
            sources[chatId] = ChannelMigrationSource(
                roomKey, category, title, chatId,
                wasMapped || (previous?.wasMapped == true),
                if (previous?.sourceKind == "duplicateGroup") {
                    "duplicateGroup"
                } else kind
            )
        }
        fun fail(message: String) {
            callback(
                StorageResult.Failure(
                    message,
                    RoomOutcome(0L, sources.values.toList(), clearedIds.toList())
                )
            )
        }
        fun succeed(groupChatId: Long, origin: String) {
            sources.remove(groupChatId)
            if (groupChatId !in clearedIds) clearedIds.add(groupChatId)
            callback(
                StorageResult.Success(
                    RoomOutcome(
                        groupChatId, sources.values.toList(),
                        clearedIds.toList(), origin
                    )
                )
            )
        }
        fun createAndVerify() {
            if (!chatIndexComplete) {
                fail(
                    "Could not fully check your existing Telegram chats, " +
                        "so the \"$title\" group was not created. Creating " +
                        "it blind could duplicate a group that already " +
                        "exists. Tap Retry setup."
                )
                return
            }
            onStatus("Creating the $title group")
            createRoom(title) { created ->
                when (created) {
                    is StorageResult.Failure -> fail(created.message)
                    is StorageResult.Success -> {
                        val newChat = created.value
                        val newId = newChat.id
                        // Keep the cached index truthful so a later
                        // room/retry in this process sees this chat
                        // and never creates a duplicate of it.
                        chatIndex?.let { cached ->
                            if (cached.none { it.id == newId }) {
                                chatIndex = cached + newChat
                            }
                        }
                        verifyForumGroup(newId, title) { verifyError, provedChannel ->
                            when {
                                verifyError == null -> succeed(newId, "created")
                                provedChannel -> {
                                    addSource(newId, wasMapped = true)
                                    callback(
                                        StorageResult.Failure(
                                            "Telegram created a channel " +
                                                "instead of a group for " +
                                                "\"$title\", so setup stopped " +
                                                "before creating any more " +
                                                "rooms. Nothing was deleted; " +
                                                "the channel is kept for " +
                                                "migration. Tap Retry setup.",
                                            RoomOutcome(
                                                0L, sources.values.toList(),
                                                clearedIds.toList(),
                                                createdChannel = true
                                            )
                                        )
                                    )
                                }
                                else -> fail(
                                    "The $title group was created but could " +
                                        "not be verified as a forum group: " +
                                        verifyError + " Tap Retry setup; the " +
                                        "group will be found by title and reused."
                                )
                            }
                        }
                    }
                }
            }
        }

        // Verify every candidate, then keep the one with files.
        fun chooseCandidate() {
            val candidates = candidateChats.keys.toList()
            if (candidates.isEmpty()) {
                createAndVerify()
                return
            }
            val verified = mutableListOf<Long>()
            var verifyFailure: String? = null
            var index = 0
            lateinit var verifyNext: () -> Unit
            fun pickKeeper() {
                if (verified.isEmpty()) {
                    // A candidate that could not be verified might
                    // be the real group; creating another would
                    // duplicate it, so fail and let Retry recheck.
                    val failure = verifyFailure
                    if (failure != null) fail(failure)
                    else createAndVerify()
                    return
                }
                if (verified.size == 1) {
                    onStatus("Found your existing $title group, using it")
                    succeed(verified.first(), "found")
                    return
                }
                // Duplicates: probe each for files, keep the one
                // holding files (mapped group wins a tie), migrate
                // the rest instead of leaving them as extra groups.
                onStatus(
                    "Found ${verified.size} \"$title\" groups. Checking " +
                        "which one holds your files"
                )
                val scores = mutableMapOf<Long, Pair<Int, Int>>()
                var probeIndex = 0
                lateinit var probeNext: () -> Unit
                probeNext = {
                    if (probeIndex >= verified.size) {
                        val keeper = verified.maxWithOrNull(
                            compareBy<Long> { scores[it]?.first ?: 0 }
                                .thenBy { if (it == existingChatId) 1 else 0 }
                                .thenBy { scores[it]?.second ?: 0 }
                        ) ?: verified.first()
                        verified.filter { it != keeper }.forEach { duplicateId ->
                            addSource(
                                duplicateId,
                                // Only the mapped room record proves
                                // app creation by itself; a duplicate
                                // found by title is re-proven by
                                // creator + marker before any deletion.
                                wasMapped = duplicateId == existingChatId,
                                kind = "duplicateGroup"
                            )
                        }
                        onStatus(
                            "Keeping the \"$title\" group with your files. " +
                                "The duplicate group(s) will be merged into it"
                        )
                        succeed(keeper, "found")
                    } else {
                        val candidateId = verified[probeIndex++]
                        probeChatFiles(candidateId) { files, messages ->
                            scores[candidateId] = files to messages
                            probeNext()
                        }
                    }
                }
                probeNext()
            }
            verifyNext = {
                if (index >= candidates.size) {
                    pickKeeper()
                } else {
                    val candidateId = candidates[index++]
                    onStatus("Verifying the $title group in your Telegram")
                    verifyForumGroup(candidateId, title) { verifyError, provedChannel ->
                        when {
                            verifyError == null -> {
                                verified.add(candidateId)
                                verifyNext()
                            }
                            provedChannel -> {
                                addSource(
                                    candidateId,
                                    candidateId == existingChatId
                                )
                                verifyNext()
                            }
                            candidateId == existingChatId -> fail(verifyError)
                            else -> {
                                // An adopted candidate that cannot be
                                // verified is not used and not deleted;
                                // a verified keeper still wins, and
                                // with no keeper setup fails instead
                                // of creating a duplicate.
                                if (verifyFailure == null) {
                                    verifyFailure = verifyError
                                }
                                onStatus(
                                    "One \"$title\" group could not be " +
                                        "verified and was left alone: $verifyError"
                                )
                                verifyNext()
                            }
                        }
                    }
                }
            }
            verifyNext()
        }

        fun scanByTitleThenChoose() {
            onStatus("Looking for an existing \"$title\" group in your Telegram")
            loadChatIndex { result ->
                when (result) {
                    is StorageResult.Failure -> {
                        // With a mapped candidate already in hand the
                        // title scan is only for duplicates; without
                        // one, creating blind could duplicate.
                        if (candidateChats.isNotEmpty()) chooseCandidate()
                        else fail(result.message)
                    }
                    is StorageResult.Success -> {
                        val exactTitle = result.value.filter { it.title.trim() == title }
                        var scanIndex = 0
                        lateinit var scanNext: () -> Unit
                        scanNext = {
                            if (scanIndex >= exactTitle.size) {
                                chooseCandidate()
                            } else {
                                val chat = exactTitle[scanIndex++]
                                val type = chat.type as? TdApi.ChatTypeSupergroup
                                when {
                                    type == null -> scanNext()
                                    chat.id == existingChatId ||
                                        chat.id in provenCandidateIds -> {
                                        if (!type.isChannel) {
                                            candidateChats[chat.id] = chat
                                        } else {
                                            addSource(chat.id, wasMapped = chat.id == existingChatId)
                                        }
                                        scanNext()
                                    }
                                    else -> proveTeleCloudChat(chat, title) { proven, proofError ->
                                        when {
                                            proven == null -> {
                                                if (candidateChats.isNotEmpty()) {
                                                    // A keeper group is
                                                    // already in hand, so
                                                    // nothing will be
                                                    // created; this chat
                                                    // is left alone and
                                                    // rechecked next setup.
                                                    onStatus(
                                                        "Could not check one " +
                                                            "\"$title\" chat " +
                                                            "and left it alone: " +
                                                            proofError
                                                    )
                                                    scanNext()
                                                } else {
                                                    fail(
                                                        "Could not check whether " +
                                                            "the existing " +
                                                            "\"$title\" chat is " +
                                                            "TeleCloud's: " +
                                                            "$proofError. Nothing " +
                                                            "was created, so no " +
                                                            "duplicate can appear. " +
                                                            "Tap Retry setup."
                                                    )
                                                }
                                            }
                                            proven != true -> {
                                                // The user's own chat with
                                                // this name: not ours, never
                                                // adopted, migrated or deleted.
                                                scanNext()
                                            }
                                            type.isChannel -> {
                                                onStatus(
                                                    "Found an old \"$title\" channel. " +
                                                        "It will not be used as the " +
                                                        "group; its files will be moved."
                                                )
                                                addSource(chat.id, wasMapped = false)
                                                scanNext()
                                            }
                                            else -> {
                                                candidateChats[chat.id] = chat
                                                provenCandidateIds.add(chat.id)
                                                scanNext()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        scanNext()
                    }
                }
            }
        }

        // Direct checks first: mapped chat, then pending old ids.
        // A mapped or pending record is itself proof the app created
        // the chat, so no marker check is needed for these.
        val directIds = (listOf(existingChatId) + pendingOldIds)
            .filter { it != 0L }.distinct()
        var directIndex = 0
        lateinit var checkDirect: () -> Unit
        checkDirect = {
            if (directIndex >= directIds.size) {
                scanByTitleThenChoose()
            } else {
                val chatId = directIds[directIndex++]
                send(TdApi.GetChat(chatId)) { result, error ->
                    val chat = result as? TdApi.Chat
                    val type = chat?.type as? TdApi.ChatTypeSupergroup
                    when {
                        chat != null && type != null && !type.isChannel -> {
                            candidateChats[chatId] = chat
                            provenCandidateIds.add(chatId)
                            checkDirect()
                        }
                        chat != null && type != null && type.isChannel -> {
                            onStatus(
                                "The old \"$title\" room is a channel, not a " +
                                    "group. A proper group will be used and " +
                                    "the channel files moved into it."
                            )
                            addSource(chatId, wasMapped = chatId == existingChatId)
                            checkDirect()
                        }
                        chat != null -> {
                            // Mapped/pending chat that cannot hold topics.
                            addSource(chatId, wasMapped = chatId == existingChatId)
                            checkDirect()
                        }
                        error != null && isNotFound(error) -> {
                            clearedIds.add(chatId)
                            checkDirect()
                        }
                        chatId == existingChatId -> fail(
                            friendlyError(
                                error ?: "Could not verify the $title group."
                            )
                        )
                        else -> {
                            // Pending old chat could not be checked;
                            // keep it pending for the migration phase.
                            addSource(chatId, wasMapped = false)
                            checkDirect()
                        }
                    }
                }
            }
        }
        checkDirect()
    }


    /**
     * Ensures the one default topic exists inside one group. An existing
     * topic is matched by exact name and reused (so retry after a flood
     * wait creates only what is missing), unless that topic is a user
     * folder's topic, which is never adopted as the default. Duplicate
     * same-name topics are merged into the one holding files (see
     * [migrateDuplicateTopics]) instead of leaving an empty duplicate
     * as the recorded default. Each topic id is recorded in
     * [sectorTopicIds] and reported via [onEachDone] for persistence.
     */
    private fun ensureSectorTopics(
        roomKey: String,
        roomTitle: String,
        chatId: Long,
        sectors: List<String>,
        sectorTopicIds: MutableMap<String, Int>,
        onEachDone: (String) -> Unit,
        onNote: (String) -> Unit = {},
        callback: (StorageResult<Unit>) -> Unit
    ) {
        if (chatId == 0L) {
            callback(StorageResult.Failure("The $roomTitle group is missing."))
            return
        }
        listForumTopics(chatId, "") { listed ->
            when (listed) {
                is StorageResult.Failure -> callback(
                    StorageResult.Failure(
                        "Could not check topics in $roomTitle: ${listed.message}"
                    )
                )
                is StorageResult.Success -> {
                    val folderTopicIds = folderMappings()
                        .filter { it.roomChatId == chatId }.map { it.topicId }.toSet()
                    val topicsByName = listed.value
                        .filter {
                            !it.info.isGeneral &&
                                it.info.forumTopicId !in folderTopicIds
                        }
                        .groupBy { it.info.name.lowercase() }
                    var index = 0
                    lateinit var next: () -> Unit
                    next = {
                        if (index >= sectors.size) {
                            callback(StorageResult.Success(Unit))
                        } else {
                            val sector = sectors[index++]
                            val key = StorageRouting.sectorKey(roomKey, sector)
                            val matches = topicsByName[sector.lowercase()].orEmpty()
                            val mappedTopicId = sectorTopicIds[key] ?: 0
                            val existing = matches.maxWithOrNull(
                                compareBy<TdApi.ForumTopic> {
                                    val lastMessage = it.lastMessage
                                    if (lastMessage != null &&
                                        toStorageFile(lastMessage) != null
                                    ) 1 else 0
                                }.thenBy {
                                    if (it.info.forumTopicId == mappedTopicId) 1 else 0
                                }.thenBy { it.lastMessage?.date ?: 0 }
                            )
                            when {
                                existing != null -> {
                                    sectorTopicIds[key] = existing.info.forumTopicId
                                    val duplicates = matches
                                        .filter {
                                            it.info.forumTopicId !=
                                                existing.info.forumTopicId
                                        }
                                        .map { it.info }
                                    if (duplicates.isEmpty()) {
                                        onEachDone(sector)
                                        next()
                                    } else {
                                        migrateDuplicateTopics(
                                            chatId, existing.info.forumTopicId,
                                            duplicates
                                        ) { note ->
                                            if (note.isNotBlank()) onNote(note)
                                            onEachDone(sector)
                                            next()
                                        }
                                    }
                                }
                                mappedTopicId != 0 && listed.value.any {
                                    it.info.forumTopicId == mappedTopicId
                                } -> {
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
                val files = messages.count { toStorageFile(it) != null }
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

    /** Topic list with last messages, for duplicate-topic choice. */
    private fun listForumTopics(
        chatId: Long,
        query: String,
        callback: (StorageResult<List<TdApi.ForumTopic>>) -> Unit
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
                callback(StorageResult.Success(topics.topics.toList()))
            }
        }
    }

    /**
     * Which of several same-name topics to keep: the one whose last
     * message is a file, then the most recently active. Keeping an
     * empty duplicate while the files sit in another same-name topic
     * is why a folder could open blank.
     */
    private fun chooseTopic(topics: List<TdApi.ForumTopic>): TdApi.ForumTopic? =
        topics.maxWithOrNull(
            compareBy<TdApi.ForumTopic> {
                val lastMessage = it.lastMessage
                if (lastMessage != null &&
                    toStorageFile(lastMessage) != null
                ) 1 else 0
            }.thenBy { it.lastMessage?.date ?: 0 }
                .thenBy { it.info.creationDate }
        )

    /**
     * Merges duplicate same-name topics into the kept topic: files
     * and messages are copied over (sendCopy, already-copied ids are
     * recorded so a retry never copies twice), then a duplicate is
     * deleted only when it is proven empty or fully copied and was
     * created by the signed-in user; otherwise it is closed or kept
     * and named in the note. Files are never deleted silently.
     */
    private fun migrateDuplicateTopics(
        chatId: Long,
        winnerTopicId: Int,
        losers: List<TdApi.ForumTopicInfo>,
        callback: (String) -> Unit
    ) {
        if (losers.isEmpty()) {
            callback("")
            return
        }
        val notes = mutableListOf<String>()
        val copiedByChat = loadCopiedMigrationIds()
        val alreadyCopied = copiedByChat.getOrPut(chatId) { mutableSetOf() }
        var index = 0
        lateinit var nextLoser: () -> Unit
        nextLoser = {
            if (index >= losers.size) {
                saveCopiedMigrationIds(copiedByChat)
                callback(notes.joinToString(" "))
            } else {
                val loser = losers[index++]
                collectTopicMessages(chatId, loser.forumTopicId) { collected ->
                    val userMessages = collected.messages
                        .filterNot { isServiceMessage(it) }
                    val pending = userMessages.filter { it.id !in alreadyCopied }
                    val creatorId = (loser.creatorId as? TdApi.MessageSenderUser)
                        ?.userId ?: 0L
                    val ownTopic = creatorId != 0L &&
                        creatorId == manager.currentUserIdOrZero
                    fun finishLoser(copiedAll: Boolean, copyError: String?) {
                        when {
                            !collected.complete || !copiedAll -> {
                                notes.add(
                                    "Kept duplicate topic \"${loser.name}\": " +
                                        "not all of its messages could be " +
                                        "copied" +
                                        (copyError?.let { " ($it)" } ?: "") +
                                        ". Nothing was deleted from it."
                                )
                                nextLoser()
                            }
                            userMessages.isEmpty() || ownTopic ->
                                deleteOrCloseTopic(
                                    chatId, loser, preferDelete = true
                                ) { outcome ->
                                    notes.add(
                                        if (outcome == "deleted") {
                                            "Removed empty duplicate topic " +
                                                "\"${loser.name}\" after merging."
                                        } else if (outcome == "closed") {
                                            "Closed duplicate topic " +
                                                "\"${loser.name}\" after merging."
                                        } else {
                                            "Kept duplicate topic " +
                                                "\"${loser.name}\": $outcome."
                                        }
                                    )
                                    nextLoser()
                                }
                            else -> {
                                notes.add(
                                    "Kept duplicate topic \"${loser.name}\" " +
                                        "after copying its files into the " +
                                        "kept topic; it was not proven to " +
                                        "be created by you, so it was not " +
                                        "deleted."
                                )
                                nextLoser()
                            }
                        }
                    }
                    if (pending.isEmpty()) {
                        finishLoser(copiedAll = true, copyError = null)
                    } else {
                        val chunks = pending.map { it.id }.sorted().chunked(100)
                        var chunkIndex = 0
                        var refused = 0
                        var firstError: String? = null
                        lateinit var nextChunk: () -> Unit
                        nextChunk = {
                            if (chunkIndex >= chunks.size) {
                                finishLoser(refused == 0, firstError)
                            } else {
                                val chunk = chunks[chunkIndex++]
                                copyMigrationChunk(
                                    chatId, chunk, chatId, winnerTopicId
                                ) { copiedIds, chunkRefused, copyError ->
                                    alreadyCopied.addAll(copiedIds)
                                    saveCopiedMigrationIds(copiedByChat)
                                    refused += chunkRefused
                                    if (firstError == null) firstError = copyError
                                    nextChunk()
                                }
                            }
                        }
                        nextChunk()
                    }
                }
            }
        }
        nextLoser()
    }

    /**
     * Telegram only allows six forum topic icon colours, and only at
     * creation time. A folder colour is mapped to the nearest of
     * them for its topic icon; the exact folder colour stays stored
     * on the folder and is what every TeleCloud screen shows.
     */
    private fun nearestTopicIconColor(colorArgb: Long): Int {
        val allowed = listOf(
            0x6FB9F0, 0xFFD67E, 0xCB86DB, 0x8EEE98, 0xFF93B2, 0xFB6F5F
        )
        val red = ((colorArgb shr 16) and 0xFF).toInt()
        val green = ((colorArgb shr 8) and 0xFF).toInt()
        val blue = (colorArgb and 0xFF).toInt()
        return allowed.minByOrNull { candidate ->
            val dr = red - ((candidate shr 16) and 0xFF)
            val dg = green - ((candidate shr 8) and 0xFF)
            val db = blue - (candidate and 0xFF)
            dr * dr + dg * dg + db * db
        } ?: 0x6FB9F0
    }

    /** Creates one forum topic; Success carries the new topic id. */
    private fun createTopicInRoom(
        chatId: Long,
        name: String,
        category: StorageCategory?,
        callback: (StorageResult<Int>) -> Unit
    ) = createTopicInRoom(chatId, name, category, null, callback)

    private fun createTopicInRoom(
        chatId: Long,
        name: String,
        category: StorageCategory?,
        folderColorArgb: Long?,
        callback: (StorageResult<Int>) -> Unit
    ) {
        val create = TdApi.CreateForumTopic().apply {
            this.chatId = chatId
            this.name = name
            isNameImplicit = false
            icon = TdApi.ForumTopicIcon().apply {
                color = folderColorArgb?.let { nearestTopicIconColor(it) }
                    ?: category?.topicIconColor ?: 0x6FB9F0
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

    private fun createRoom(
        title: String,
        callback: (StorageResult<TdApi.Chat>) -> Unit
    ) {
        // ForumGroupCreation is the single source of truth for these
        // flags: isChannel = false, isForum = true. NEVER pass them
        // positionally: the pinned TDLib build created channels from
        // the documented positional order on device (v0.4.5). Named
        // field assignment on the no-arg constructor cannot swap.
        // The caller verifies the result as a forum group before use
        // and stops setup at once if a channel came back.
        val args = ForumGroupCreation.args(
            title,
            "Private TeleCloud storage room. Files here belong to your account."
        )
        val create = TdApi.CreateNewSupergroupChat().apply {
            this.title = args.title
            isForum = args.isForum
            isChannel = args.isChannel
            description = args.description
            location = null
            messageAutoDeleteTime = 0
            forImport = false
        }
        send(create) { result, error ->
            val chat = result as? TdApi.Chat
            when {
                chat != null -> callback(StorageResult.Success(chat))
                else -> callback(
                    StorageResult.Failure(
                        friendlyError(error ?: "Telegram did not return the new group.")
                    )
                )
            }
        }
    }

    // ---------- old channel migration ----------

    /**
     * Source message ids already copied out of an old channel whose
     * originals could not (or must not) be deleted yet, keyed by old
     * chat id. Persisted so a retry never copies the same file twice.
     */
    private fun loadCopiedMigrationIds(): MutableMap<Long, MutableSet<Long>> {
        val map = mutableMapOf<Long, MutableSet<Long>>()
        try {
            val raw = JSONObject(
                prefs.getString("migration_copied_message_ids", "{}") ?: "{}"
            )
            raw.keys().forEach { key ->
                val chatId = key.toLongOrNull() ?: return@forEach
                val array = raw.optJSONArray(key) ?: return@forEach
                map[chatId] = (0 until array.length())
                    .map { array.optLong(it, 0L) }.filter { it != 0L }
                    .toMutableSet()
            }
        } catch (_: Exception) { }
        return map
    }

    private fun saveCopiedMigrationIds(map: Map<Long, Set<Long>>) {
        val raw = JSONObject()
        map.forEach { (chatId, ids) ->
            if (ids.isNotEmpty()) raw.put(chatId.toString(), JSONArray(ids.toList()))
        }
        prefs.edit().putString("migration_copied_message_ids", raw.toString()).commit()
    }

    /**
     * Service messages (topic created, member joined, pinned, and so
     * on) are not user files and are not migrated. Matched by content
     * class name so an unknown future content type is treated as user
     * content and copied, never silently dropped.
     */
    private fun isServiceMessage(message: TdApi.Message): Boolean =
        message.content.javaClass.simpleName in SERVICE_MESSAGE_TYPES

    private data class CollectedMessages(
        val messages: List<TdApi.Message>,
        val complete: Boolean,
        val error: String? = null
    )

    /** Whole-chat history, newest to oldest, capped for safety. */
    private fun collectChatHistory(
        chatId: Long,
        callback: (CollectedMessages) -> Unit
    ) {
        val collected = linkedMapOf<Long, TdApi.Message>()
        var fromMessageId = 0L
        lateinit var nextPage: () -> Unit
        nextPage = {
            send(TdApi.GetChatHistory(chatId, fromMessageId, 0, 100, false)) { result, error ->
                val page = (result as? TdApi.Messages)?.messages?.toList()
                when {
                    page == null -> callback(
                        CollectedMessages(
                            collected.values.toList(), complete = false,
                            error = friendlyError(
                                error ?: "Telegram did not return the channel history."
                            )
                        )
                    )
                    page.isEmpty() -> callback(
                        CollectedMessages(collected.values.toList(), complete = true)
                    )
                    else -> {
                        page.forEach { collected[it.id] = it }
                        val oldest = page.minOf { it.id }
                        when {
                            page.size < 100 -> callback(
                                CollectedMessages(
                                    collected.values.toList(), complete = true
                                )
                            )
                            collected.size >= MIGRATION_SCAN_CAP -> callback(
                                CollectedMessages(
                                    collected.values.toList(), complete = false,
                                    error = "more than $MIGRATION_SCAN_CAP messages " +
                                        "to check in one setup run"
                                )
                            )
                            oldest == 0L || oldest == fromMessageId -> callback(
                                CollectedMessages(
                                    collected.values.toList(), complete = false,
                                    error = "Telegram history paging did not advance"
                                )
                            )
                            else -> {
                                fromMessageId = oldest
                                nextPage()
                            }
                        }
                    }
                }
            }
        }
        nextPage()
    }

    /** One forum topic's messages via SearchChatMessages paging. */
    private fun collectTopicMessages(
        chatId: Long,
        topicId: Int,
        callback: (CollectedMessages) -> Unit
    ) {
        val collected = linkedMapOf<Long, TdApi.Message>()
        var fromMessageId = 0L
        lateinit var nextPage: () -> Unit
        nextPage = {
            val search = TdApi.SearchChatMessages().apply {
                this.chatId = chatId
                this.topicId = TdApi.MessageTopicForum().apply {
                    forumTopicId = topicId
                }
                query = ""
                senderId = null
                this.fromMessageId = fromMessageId
                offset = 0
                limit = 100
                filter = null
            }
            send(search) { result, error ->
                val found = result as? TdApi.FoundChatMessages
                when {
                    found == null -> callback(
                        CollectedMessages(
                            collected.values.toList(), complete = false,
                            error = friendlyError(
                                error ?: "Telegram did not return the topic messages."
                            )
                        )
                    )
                    else -> {
                        found.messages.forEach { collected[it.id] = it }
                        val next = found.nextFromMessageId
                        when {
                            next == 0L || found.messages.isEmpty() -> callback(
                                CollectedMessages(
                                    collected.values.toList(), complete = true
                                )
                            )
                            collected.size >= MIGRATION_SCAN_CAP -> callback(
                                CollectedMessages(
                                    collected.values.toList(), complete = false,
                                    error = "more than $MIGRATION_SCAN_CAP messages " +
                                        "to check in one setup run"
                                )
                            )
                            next == fromMessageId -> callback(
                                CollectedMessages(
                                    collected.values.toList(), complete = false,
                                    error = "Telegram topic paging did not advance"
                                )
                            )
                            else -> {
                                fromMessageId = next
                                nextPage()
                            }
                        }
                    }
                }
            }
        }
        nextPage()
    }

    /**
     * Copies one chunk (at most 100, ascending ids) with sendCopy, so
     * no "forwarded from" header. Callback: source ids Telegram
     * confirmed copied, refused count, and Telegram's error if the
     * whole chunk failed. Alignment of the returned array with the
     * input ids is TDLib's contract; a size mismatch confirms nothing.
     */
    private fun copyMigrationChunk(
        fromChatId: Long,
        messageIds: List<Long>,
        toChatId: Long,
        toTopicId: Int?,
        callback: (copiedSourceIds: List<Long>, refused: Int, error: String?) -> Unit
    ) {
        val forward = TdApi.ForwardMessages().apply {
            chatId = toChatId
            topicId = toTopicId?.let {
                TdApi.MessageTopicForum().apply { forumTopicId = it }
            }
            this.fromChatId = fromChatId
            this.messageIds = messageIds.toLongArray()
            options = null
            sendCopy = true
            removeCaption = false
        }
        send(forward) { result, error ->
            val messages = (result as? TdApi.Messages)?.messages
            when {
                messages == null -> callback(
                    emptyList(), messageIds.size,
                    friendlyError(error ?: "Telegram refused the copy.")
                )
                messages.size != messageIds.size -> callback(
                    emptyList(), messageIds.size,
                    "Telegram returned an unexpected copy result, so " +
                        "nothing was confirmed copied."
                )
                else -> {
                    val copied = messageIds.filterIndexed { index, _ ->
                        messages[index] != null
                    }
                    callback(copied, messageIds.size - copied.size, null)
                }
            }
        }
    }

    /**
     * Proof an old channel was created by this app, required before it
     * may be deleted: either this app's persisted layout mapped it as
     * the room (only the buggy createRoom ever mapped a channel), or
     * it has the exact TeleCloud title, the signed-in user is its
     * creator, and its description carries the app's room marker.
     * Anything less is kept, with files copied but originals left.
     */
    private fun proveAppCreatedChannel(
        source: ChannelMigrationSource,
        chat: TdApi.Chat,
        callback: (Boolean) -> Unit
    ) {
        // wasMapped now means only that this app's persisted layout
        // pointed at this chat as the room, or setup created it this
        // run. A pending record alone no longer counts as proof.
        if (source.wasMapped) {
            callback(true)
            return
        }
        proveTeleCloudChat(chat, source.title) { proven, _ ->
            callback(proven == true)
        }
    }

    /**
     * Moves files out of old channels into the proper forum groups.
     *
     * For each source: topics are listed when Telegram allows it and
     * each topic's files go to the matching group topic (default topic
     * to default topic, folder topic to that folder's recreated topic,
     * any other topic recreated under the same name); a non-forum
     * channel's whole history goes to the group's default topic.
     * Copies use ForwardMessages with sendCopy. Originals are deleted
     * chunk by chunk only for a proven app-created channel and only
     * after Telegram confirmed the copy; for an unproven channel the
     * copied ids are recorded so retries do not duplicate, and the
     * originals stay.
     *
     * The old channel is deleted only when enumeration was complete,
     * every user message was copied, and app-creation is proven. If
     * deletion fails, leaving is tried and the exact outcome reported.
     * In every other case the channel is kept, stays pending for
     * retry, and is named exactly in the returned status. User files
     * are never silently deleted.
     */
    private fun migrateChannelSources(
        sources: List<ChannelMigrationSource>,
        layout: StorageLayout,
        sectorTopicIds: Map<String, Int>,
        onStatus: (String) -> Unit,
        onSourceDone: (ChannelMigrationSource, stillPending: Boolean) -> Unit,
        callback: (MigrationOutcome) -> Unit
    ) {
        val notes = mutableListOf<String>()
        var anyFailed = false
        val copiedIdsByChat = loadCopiedMigrationIds()
        var sourceIndex = 0

        lateinit var nextSource: () -> Unit
        nextSource = {
            if (sourceIndex >= sources.size) {
                saveCopiedMigrationIds(copiedIdsByChat)
                callback(
                    MigrationOutcome(
                        status = "Migration: " + notes.joinToString(" "),
                        failed = anyFailed
                    )
                )
            } else {
                val source = sources[sourceIndex++]
                migrateOneChannel(
                    source, layout, sectorTopicIds, copiedIdsByChat, onStatus
                ) { note, failed, stillPending ->
                    notes.add(note)
                    if (failed) anyFailed = true
                    saveCopiedMigrationIds(copiedIdsByChat)
                    onSourceDone(source, stillPending)
                    nextSource()
                }
            }
        }
        nextSource()
    }

    /** One old channel. Callback: exact note, failed, stillPending. */
    private fun migrateOneChannel(
        source: ChannelMigrationSource,
        layout: StorageLayout,
        sectorTopicIds: Map<String, Int>,
        copiedIdsByChat: MutableMap<Long, MutableSet<Long>>,
        onStatus: (String) -> Unit,
        callback: (note: String, failed: Boolean, stillPending: Boolean) -> Unit
    ) {
        val destChatId = if (source.category != null) {
            layout.roomChatIds[source.category] ?: 0L
        } else {
            layout.allBackupChatId
        }
        val defaultTopicId = sectorTopicIds[
            StorageRouting.sectorKey(
                source.roomKey, StorageRouting.defaultSectorFor(source.roomKey)
            )
        ]?.takeIf { it != 0 }

        send(TdApi.GetChat(source.oldChatId)) { result, error ->
            val chat = result as? TdApi.Chat
            when {
                chat == null && error != null && isNotFound(error) -> {
                    copiedIdsByChat.remove(source.oldChatId)
                    callback(
                        "The ${source.label} \"${source.title}\" is already gone; " +
                            "nothing to move.", false, false
                    )
                }
                chat == null -> callback(
                    "Kept the ${source.label} \"${source.title}\": it could not be " +
                        "checked (${friendlyError(error ?: "unknown Telegram error")}). " +
                        "Its files are untouched. Tap Retry setup.",
                    true, true
                )
                destChatId == 0L || destChatId == source.oldChatId -> callback(
                    "Kept the ${source.label} \"${chat.title}\": the proper " +
                        "\"${source.title}\" group is not ready yet, so its " +
                        "files were not moved and nothing was deleted. " +
                        "Tap Retry setup.",
                    false, true
                )
                else -> proveAppCreatedChannel(source, chat) { appCreated ->
                    enumerateChannelTopics(
                        source, chat
                    ) { groups, enumerationComplete, enumerationError ->
                        copyChannelGroups(
                            source, chat, appCreated, destChatId, defaultTopicId,
                            groups, enumerationComplete, enumerationError,
                            copiedIdsByChat, onStatus, callback
                        )
                    }
                }
            }
        }
    }

    /**
     * Splits an old channel's user messages by topic name when topics
     * can be listed, otherwise one whole-history group (null name)
     * destined for the default topic. Service messages are excluded.
     */
    private fun enumerateChannelTopics(
        source: ChannelMigrationSource,
        chat: TdApi.Chat,
        callback: (
            groups: List<Pair<String?, List<TdApi.Message>>>,
            complete: Boolean,
            error: String?
        ) -> Unit
    ) {
        listTopics(source.oldChatId, "") { listed ->
            val topics = (listed as? StorageResult.Success)?.value.orEmpty()
            if (topics.isEmpty()) {
                // Non-forum channel (the v0.4.3 bug shape) or topic
                // listing refused: whole history to the default topic.
                collectChatHistory(source.oldChatId) { collected ->
                    callback(
                        listOf(
                            null to collected.messages
                                .filterNot { isServiceMessage(it) }
                        ),
                        collected.complete,
                        collected.error
                    )
                }
                return@listTopics
            }
            val groups = mutableListOf<Pair<String?, List<TdApi.Message>>>()
            var complete = topics.size < 100
            var firstError: String? = if (complete) null else
                "it has 100 or more topics, so not all could be checked"
            var index = 0
            lateinit var nextTopic: () -> Unit
            nextTopic = {
                if (index >= topics.size) {
                    callback(groups, complete, firstError)
                } else {
                    val topic = topics[index++]
                    collectTopicMessages(source.oldChatId, topic.forumTopicId) { collected ->
                        groups.add(
                            (if (topic.isGeneral) null else topic.name) to
                                collected.messages.filterNot { isServiceMessage(it) }
                        )
                        if (!collected.complete) {
                            complete = false
                            if (firstError == null) firstError = collected.error
                        }
                        nextTopic()
                    }
                }
            }
            nextTopic()
        }
    }

    /** Copies every enumerated group, then deletes or keeps the channel. */
    private fun copyChannelGroups(
        source: ChannelMigrationSource,
        chat: TdApi.Chat,
        appCreated: Boolean,
        destChatId: Long,
        defaultTopicId: Int?,
        groups: List<Pair<String?, List<TdApi.Message>>>,
        enumerationComplete: Boolean,
        enumerationError: String?,
        copiedIdsByChat: MutableMap<Long, MutableSet<Long>>,
        onStatus: (String) -> Unit,
        callback: (note: String, failed: Boolean, stillPending: Boolean) -> Unit
    ) {
        val alreadyCopied = copiedIdsByChat.getOrPut(source.oldChatId) { mutableSetOf() }
        val totalUserMessages = groups.sumOf { it.second.size }
        val totalFiles = groups.sumOf { group ->
            group.second.count { toStorageFile(it) != null }
        }
        var copiedFiles = 0
        var copiedOther = 0
        var previouslyCopied = 0
        var unmigrated = 0
        var firstCopyError: String? = enumerationError
        val destinationCache = mutableMapOf<String, Int?>()

        fun finishCopying() {
            val allCopied = enumerationComplete && unmigrated == 0
            val movedText = when {
                totalUserMessages == 0 -> "it held no files or messages"
                copiedOther == 0 && previouslyCopied == 0 ->
                    "moved $copiedFiles file(s) into the group"
                else -> "copied $copiedFiles file(s) and $copiedOther other " +
                    "message(s) into the group" +
                    if (previouslyCopied > 0) {
                        " ($previouslyCopied already copied on an earlier run)"
                    } else ""
            }
            when {
                !allCopied -> callback(
                    "Kept the ${source.label} \"${chat.title}\": " +
                        (if (enumerationComplete) {
                            "$unmigrated of $totalUserMessages message(s) " +
                                "($totalFiles file(s) in total) could not " +
                                "be copied"
                        } else {
                            "not all of its messages could be checked and " +
                                "copied ($totalUserMessages message(s), " +
                                "$totalFiles file(s) seen so far)"
                        }) +
                        (firstCopyError?.let { " ($it)" } ?: "") +
                        ". They are still in the ${source.label} and nothing was " +
                        "deleted from it. Tap Retry setup.",
                    true, true
                )
                !appCreated -> callback(
                    "Kept the ${source.label} \"${chat.title}\": $movedText, but " +
                        "it was not proven to be created by " +
                        "TeleCloud, so it and its originals were left " +
                        "untouched. Delete it yourself in Telegram if " +
                        "you do not need it.",
                    false, true
                )
                else -> {
                    // Proven app-created and everything copied: the
                    // channel may now be removed. DeleteChat first;
                    // if Telegram refuses, leaving is tried and the
                    // exact outcome is reported either way.
                    onStatus("Removing the empty ${source.label} \"${chat.title}\"")
                    val delete = TdApi.DeleteChat().apply {
                        chatId = source.oldChatId
                    }
                    send(delete) { _, deleteError ->
                        if (deleteError == null) {
                            copiedIdsByChat.remove(source.oldChatId)
                            callback(
                                "The ${source.label} \"${chat.title}\" was removed " +
                                    "after migration: $movedText.",
                                false, false
                            )
                        } else {
                            val leave = TdApi.LeaveChat().apply {
                                chatId = source.oldChatId
                            }
                            send(leave) { _, leaveError ->
                                if (leaveError == null) {
                                    copiedIdsByChat.remove(source.oldChatId)
                                    callback(
                                        "Left the ${source.label} \"${chat.title}\" " +
                                            "after migration: $movedText. " +
                                            "Telegram would not delete it " +
                                            "(${friendlyError(deleteError)}), " +
                                            "so it may still exist without you.",
                                        false, false
                                    )
                                } else {
                                    callback(
                                        "Kept the ${source.label} \"${chat.title}\": " +
                                            "$movedText, but Telegram would " +
                                            "not delete it " +
                                            "(${friendlyError(deleteError)}) " +
                                            "or let you leave it " +
                                            "(${friendlyError(leaveError)}). " +
                                            "Your files are in the group; " +
                                            "delete it yourself in " +
                                            "Telegram if you do not need it.",
                                        false, true
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Destination topic for one source topic name, adopting or
        // recreating folder/unknown topics in the new group.
        fun resolveDestination(
            topicName: String?,
            done: (Int?) -> Unit
        ) {
            val defaultName = StorageRouting.defaultSectorFor(source.roomKey)
            val legacyNames = StorageRouting.LEGACY_EXTRA_TOPICS[source.roomKey]
                .orEmpty()
            when {
                topicName == null ||
                    topicName.equals(defaultName, ignoreCase = true) ||
                    legacyNames.any { it.equals(topicName, ignoreCase = true) } ->
                    done(defaultTopicId)
                else -> {
                    val cacheKey = topicName.lowercase()
                    if (cacheKey in destinationCache) {
                        done(destinationCache[cacheKey])
                        return
                    }
                    val folderMapping = folderMappings().firstOrNull { mapping ->
                        mapping.folderName.equals(topicName, ignoreCase = true) &&
                            (source.category == null ||
                                mapping.category == source.category)
                    }
                    if (folderMapping != null &&
                        folderMapping.roomChatId == destChatId
                    ) {
                        destinationCache[cacheKey] = folderMapping.topicId
                        done(folderMapping.topicId)
                        return
                    }
                    listTopics(destChatId, topicName) { listed ->
                        val adopted = (listed as? StorageResult.Success)?.value
                            ?.firstOrNull {
                                !it.isGeneral &&
                                    it.name.equals(topicName, ignoreCase = true) &&
                                    it.forumTopicId != defaultTopicId
                            }
                        if (adopted != null) {
                            destinationCache[cacheKey] = adopted.forumTopicId
                            if (folderMapping != null) {
                                persistFolderMapping(
                                    folderMapping.copy(
                                        roomChatId = destChatId,
                                        topicId = adopted.forumTopicId
                                    )
                                )
                            }
                            done(adopted.forumTopicId)
                        } else {
                            createTopicInRoom(
                                destChatId, topicName, source.category
                            ) { created ->
                                val topicId =
                                    (created as? StorageResult.Success)?.value
                                destinationCache[cacheKey] = topicId
                                if (topicId != null && folderMapping != null) {
                                    persistFolderMapping(
                                        folderMapping.copy(
                                            roomChatId = destChatId,
                                            topicId = topicId
                                        )
                                    )
                                }
                                if (created is StorageResult.Failure &&
                                    firstCopyError == null
                                ) {
                                    firstCopyError = created.message
                                }
                                done(topicId)
                            }
                        }
                    }
                }
            }
        }

        var groupIndex = 0
        lateinit var nextGroup: () -> Unit
        nextGroup = {
            if (groupIndex >= groups.size) {
                finishCopying()
            } else {
                val (topicName, messages) = groups[groupIndex++]
                val pending = messages.filter { it.id !in alreadyCopied }
                previouslyCopied += messages.size - pending.size
                if (pending.isEmpty()) {
                    nextGroup()
                } else {
                    resolveDestination(topicName) { destTopicId ->
                        if (destTopicId == null) {
                            unmigrated += pending.size
                            if (firstCopyError == null) {
                                firstCopyError = "the matching topic in " +
                                    "the \"${source.title}\" group is not ready"
                            }
                            nextGroup()
                        } else {
                            onStatus(
                                "Moving ${pending.size} message(s) from the " +
                                    "old \"${chat.title}\" channel into the group"
                            )
                            val fileIds = pending
                                .filter { toStorageFile(it) != null }
                                .map { it.id }.toSet()
                            val chunks = pending.map { it.id }.sorted().chunked(100)
                            var chunkIndex = 0
                            lateinit var nextChunk: () -> Unit
                            nextChunk = {
                                if (chunkIndex >= chunks.size) {
                                    nextGroup()
                                } else {
                                    val chunk = chunks[chunkIndex++]
                                    copyMigrationChunk(
                                        source.oldChatId, chunk,
                                        destChatId, destTopicId
                                    ) { copiedSourceIds, refused, copyError ->
                                        copiedFiles += copiedSourceIds
                                            .count { it in fileIds }
                                        copiedOther += copiedSourceIds
                                            .count { it !in fileIds }
                                        unmigrated += refused
                                        if (copyError != null &&
                                            firstCopyError == null
                                        ) {
                                            firstCopyError = copyError
                                        }
                                        if (copiedSourceIds.isEmpty()) {
                                            nextChunk()
                                        } else if (appCreated) {
                                            // Originals deleted only after
                                            // Telegram confirmed the copy,
                                            // and only in a proven
                                            // app-created channel.
                                            send(
                                                TdApi.DeleteMessages(
                                                    source.oldChatId,
                                                    copiedSourceIds.toLongArray(),
                                                    true
                                                )
                                            ) { _, deleteError ->
                                                if (deleteError != null) {
                                                    alreadyCopied.addAll(
                                                        copiedSourceIds
                                                    )
                                                    saveCopiedMigrationIds(
                                                        copiedIdsByChat
                                                    )
                                                }
                                                nextChunk()
                                            }
                                        } else {
                                            alreadyCopied.addAll(copiedSourceIds)
                                            saveCopiedMigrationIds(copiedIdsByChat)
                                            nextChunk()
                                        }
                                    }
                                }
                            }
                            nextChunk()
                        }
                    }
                }
            }
        }
        nextGroup()
    }


    private fun chatFolderObject(
        base: TdApi.ChatFolder?,
        includedChatIds: LongArray,
        pinnedChatIds: LongArray? = null
    ): TdApi.ChatFolder = TdApi.ChatFolder().apply {
        name = base?.name ?: TdApi.ChatFolderName().apply {
            text = TdApi.FormattedText(CHAT_FOLDER_NAME, emptyArray())
            animateCustomEmoji = false
        }
        icon = base?.icon
        colorId = base?.colorId ?: -1
        isShareable = base?.isShareable ?: false
        this.pinnedChatIds = pinnedChatIds ?: base?.pinnedChatIds ?: longArrayOf()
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
     * group. This step always runs at the end of setup (and on its own
     * via [retryChatFolderTab]); an earlier step failing never skips
     * it. An existing tab is edited: the 6 group ids are unioned in,
     * old channel ids in [removeChatIds] are taken out, and chats the
     * user added themselves are kept. A missing tab is created with
     * CreateChatFolder. With fewer than 6 groups ready the tab is
     * still created/updated with the groups that exist, but success is
     * not claimed: the warning says exactly how many of 6 are in.
     *
     * Success is reported only after GetChatFolder confirms all 6
     * group ids are included (or pinned) and no removed old channel
     * id remains. Any Telegram refusal, including the chat folder
     * limit, is a Failure carrying Telegram's exact error and what to
     * do; the caller persists it as the tab warning.
     */
    private fun ensureChatFolderTab(
        layout: StorageLayout,
        removeChatIds: Set<Long>,
        callback: (StorageResult<StorageLayout>) -> Unit
    ) {
        val roomIds = layout.allRoomChatIds.filter { it != 0L }.distinct()
        val staleIds = removeChatIds - roomIds.toSet()

        if (roomIds.isEmpty()) {
            callback(
                StorageResult.Failure(
                    "The \"$CHAT_FOLDER_NAME\" tab was not created because " +
                        "no TeleCloud groups exist yet. Fix the group setup " +
                        "error above, then tap Retry setup.",
                    layout
                )
            )
            return
        }

        // Exact Telegram error plus what to do. The folder limit is
        // named plainly only when Telegram's error actually says so;
        // other errors are shown as-is, never dressed up as the limit.
        fun tabFailure(action: String, error: String?): String {
            val raw = error ?: "unknown Telegram error"
            val limitHit = raw.contains("CHAT_FOLDER_LIMIT", ignoreCase = true) ||
                raw.contains("CHAT_FILTERS_TOO_MUCH", ignoreCase = true) ||
                raw.contains("FILTERS_TOO_MUCH", ignoreCase = true) ||
                raw.contains("too many chat folders", ignoreCase = true) ||
                raw.contains("too many folders", ignoreCase = true) ||
                (raw.contains("limit", ignoreCase = true) &&
                    raw.contains("folder", ignoreCase = true))
            return if (limitHit) {
                "The \"$CHAT_FOLDER_NAME\" tab was not created because " +
                    "Telegram's chat folder limit is full. Remove another " +
                    "chat folder in Telegram (Settings, Chat Folders), " +
                    "then tap Retry. Your groups and their default topics " +
                    "still work without the tab. (Telegram said: $raw)"
            } else {
                "The \"$CHAT_FOLDER_NAME\" tab could not be $action. " +
                    "Telegram said: $raw. Tap Retry to try the tab again. " +
                    "Your groups and their default topics still work " +
                    "without the tab."
            }
        }

        // Only claim the tab once Telegram confirms all 6 groups are
        // really included in it and no old channel id remains.
        fun verifyTab(folderId: Int) {
            val get = TdApi.GetChatFolder().apply { chatFolderId = folderId }
            send(get) { result, error ->
                val folder = result as? TdApi.ChatFolder
                val included = folder?.let {
                    it.includedChatIds.toList() + it.pinnedChatIds.toList()
                }.orEmpty()
                val missing = roomIds.filter { it !in included }
                val stalePresent = staleIds.filter { it in included }
                when {
                    folder != null && missing.isEmpty() &&
                        stalePresent.isEmpty() && roomIds.size == 6 ->
                        callback(
                            StorageResult.Success(
                                layout.copy(chatFolderId = folderId)
                            )
                        )
                    folder != null && missing.isEmpty() &&
                        stalePresent.isEmpty() -> callback(
                        StorageResult.Failure(
                            "The \"$CHAT_FOLDER_NAME\" tab was created with " +
                                "${roomIds.size} of 6 groups. The remaining " +
                                "group(s) are not set up yet; fix the group " +
                                "error above, then tap Retry setup and the " +
                                "tab will be updated to all 6 groups.",
                            layout.copy(chatFolderId = folderId)
                        )
                    )
                    else -> callback(
                        StorageResult.Failure(
                            "The \"$CHAT_FOLDER_NAME\" tab could not be " +
                                "confirmed to contain all 6 groups" +
                                (if (missing.isNotEmpty()) {
                                    " (${missing.size} group(s) missing from it)"
                                } else "") +
                                (if (stalePresent.isNotEmpty()) {
                                    " (an old channel is still in it)"
                                } else "") +
                                (error?.let { ": $it" } ?: ".") +
                                " Tap Retry to try the tab again. The " +
                                "groups still work from your chat list.",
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
                    val included = (existing.includedChatIds.toList()
                        .filter { it !in staleIds } + roomIds)
                        .distinct().toLongArray()
                    val pinned = existing.pinnedChatIds.toList()
                        .filter { it !in staleIds }.distinct().toLongArray()
                    val edit = TdApi.EditChatFolder().apply {
                        chatFolderId = folderId
                        folder = chatFolderObject(existing, included, pinned)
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
                // Reinstall case: adopt a tab already named TeleCloud.
                // UpdateChatFolders can arrive after login/setup has
                // already started, so when TDLib has not told us about
                // any folders yet, wait once and re-check instead of
                // creating a second TeleCloud tab.
                fun adoptOrCreate(waited: Boolean) {
                    val adopted = knownChatFolders.firstOrNull {
                        it.name?.text?.text.equals(
                            CHAT_FOLDER_NAME, ignoreCase = true
                        )
                    }
                    when {
                        adopted != null -> editTab(adopted.id)
                        !waited && knownChatFolders.isEmpty() ->
                            mainHandler.postDelayed(
                                { adoptOrCreate(waited = true) }, 1500L
                            )
                        else -> createTab()
                    }
                }
                adoptOrCreate(waited = false)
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
    // One in-flight topic creation per folder: creating a folder and
    // immediately opening it (or setup backfilling while the user
    // uploads) must join the same run, never race to create two
    // topics with the same name.
    private val folderTopicLock = Any()
    private val folderTopicWaiters =
        mutableMapOf<String, MutableList<(StorageResult<FolderTopicMapping>) -> Unit>>()

    fun ensureFolderTopic(
        folderKey: String,
        folderName: String,
        category: StorageCategory? = null,
        callback: (StorageResult<FolderTopicMapping>) -> Unit
    ) {
        synchronized(folderTopicLock) {
            val waiters = folderTopicWaiters[folderKey]
            if (waiters != null) {
                waiters.add(callback)
                return
            }
            folderTopicWaiters[folderKey] = mutableListOf()
        }
        ensureFolderTopicInternal(folderKey, folderName, category) { result ->
            val waiters = synchronized(folderTopicLock) {
                folderTopicWaiters.remove(folderKey).orEmpty()
            }
            callback(result)
            waiters.forEach { it(result) }
        }
    }

    private fun ensureFolderTopicInternal(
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
                    ensureFolderTopicInternal(folderKey, folderName, resolved, callback)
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
                    val renamed = existing.copy(
                        folderName = name,
                        accountId = manager.currentUserIdOrZero
                            .takeIf { it != 0L } ?: existing.accountId
                    )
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
        // List by id, not by name: a topic renamed in Telegram must
        // still verify, or setup would create a duplicate topic and
        // the folder would open on the new empty one. With 100 or
        // more topics the mapped one may simply be past the page, so
        // absence is not proof it is gone.
        listTopics(mapping.roomChatId, "") { listed ->
            when (listed) {
                is StorageResult.Failure -> callback(true)
                is StorageResult.Success -> callback(
                    listed.value.any { it.forumTopicId == mapping.topicId } ||
                        listed.value.size >= 100
                )
            }
        }
    }

    /**
     * Syncs a folder rename to its Telegram topic. Colour note:
     * TDLib EditForumTopic can change a topic name and its custom
     * emoji icon, but it has no colour field, and CreateForumTopic
     * is the only place an icon colour can be set. So a folder
     * colour change is stored on the folder and shown on every
     * TeleCloud screen immediately, while the Telegram topic keeps
     * the nearest allowed colour it was created with. That limit is
     * reported in the success message instead of being faked.
     */
    fun updateFolderTopicAppearance(
        folderKey: String,
        folderName: String,
        callback: (StorageResult<String>) -> Unit
    ) {
        val mapping = folderMapping(folderKey)
        if (mapping == null) {
            post(
                callback,
                StorageResult.Success(
                    "Colour saved. The topic will be created with this " +
                        "colour when the folder gets its Telegram topic."
                )
            )
            return
        }
        val name = folderName.trim().take(128)
        if (name.isNotBlank() && name != mapping.folderName) {
            persistFolderMapping(mapping.copy(folderName = name))
        }
        val edit = TdApi.EditForumTopic().apply {
            chatId = mapping.roomChatId
            forumTopicId = mapping.topicId
            this.name = name
            editIconCustomEmoji = false
            iconCustomEmojiId = 0L
        }
        send(edit) { _, error ->
            if (error != null) {
                post(
                    callback,
                    StorageResult.Failure(
                        "Colour saved in TeleCloud, but Telegram did not " +
                            "rename the topic: ${friendlyError(error)}"
                    )
                )
            } else {
                post(
                    callback,
                    StorageResult.Success(
                        "Folder saved. Telegram does not allow changing " +
                            "a topic icon colour after creation, so the " +
                            "topic keeps its creation colour in Telegram " +
                            "and shows the new colour in TeleCloud."
                    )
                )
            }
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
        // folder never gets duplicate topics on retry. When duplicates
        // already exist, the one holding files is kept and the others
        // are merged into it. Never adopt the group's default topic or
        // a legacy extra topic: a folder named like one of those gets
        // its own separate topic. If the topic list cannot be read,
        // nothing is created blind.
        val currentLayout = layout()
        val reservedIds = mutableSetOf<Int>()
        currentLayout.defaultTopicId(category.name)?.let { reservedIds.add(it) }
        StorageRouting.LEGACY_EXTRA_TOPICS[category.name].orEmpty().forEach { extra ->
            currentLayout.sectorTopicId(category.name, extra)?.let { reservedIds.add(it) }
        }
        val accountId = manager.currentUserIdOrZero
            .takeIf { it != 0L } ?: currentLayout.accountId
        listForumTopics(roomChatId, name) { listed ->
            when (listed) {
                is StorageResult.Failure -> post(
                    callback,
                    StorageResult.Failure(
                        "Could not check existing topics in " +
                            "${category.roomTitle} before creating the " +
                            "\"$name\" topic: ${listed.message}. Nothing " +
                            "was created, so no duplicate topic can appear."
                    )
                )
                is StorageResult.Success -> {
                    val matches = listed.value.filter {
                        !it.info.isGeneral &&
                            it.info.name.equals(name, ignoreCase = true) &&
                            it.info.forumTopicId !in reservedIds
                    }
                    val adopted = chooseTopic(matches)
                    if (adopted != null) {
                        val mapping = FolderTopicMapping(
                            folderKey, name, category, roomChatId,
                            adopted.info.forumTopicId, accountId
                        )
                        persistFolderMapping(mapping)
                        val duplicates = matches
                            .filter {
                                it.info.forumTopicId != adopted.info.forumTopicId
                            }
                            .map { it.info }
                        migrateDuplicateTopics(
                            roomChatId, adopted.info.forumTopicId, duplicates
                        ) {
                            post(callback, StorageResult.Success(mapping))
                        }
                    } else {
                        createTopicInRoom(
                            roomChatId, name, category,
                            storedFolder(folderKey)?.colorArgb
                        ) { created ->
                            when (created) {
                                is StorageResult.Success -> {
                                    val mapping = FolderTopicMapping(
                                        folderKey, name, category, roomChatId,
                                        created.value, accountId
                                    )
                                    persistFolderMapping(mapping)
                                    post(callback, StorageResult.Success(mapping))
                                }
                                is StorageResult.Failure -> post(
                                    callback,
                                    StorageResult.Failure(
                                        "Could not create folder topic " +
                                            "\"$name\": ${created.message}"
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // ---------- uploads (always as documents: original quality) ----------

    private fun onFileUpdate(file: TdApi.File) {
        val path = file.local.path
        if (path.isBlank()) return
        activeUploadsByPath[path]?.fileId = file.id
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
        if (completed) {
            // Background (not waited on) uploads leave the registry
            // here; waited-on uploads are removed by finish().
            if (uploadObservers[path] == null) {
                activeUploadsByPath.remove(path)
            }
            if (pendingSourceDeletes.remove(path)) {
                File(path).delete()
                File(path).parentFile?.delete()
            }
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
            activeUploadsByPath.remove(path)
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
        val activeUpload = ActiveUpload(path, chatId) {
            finish(StorageResult.Failure("Upload cancelled."))
        }
        activeUploadsByPath[path] = activeUpload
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
                !waitForUploadComplete -> {
                    // TDLib keeps uploading in the background; keep the
                    // registry entry so cancel-by-file-id still works,
                    // but this queue item is done.
                    activeUpload.messageId = message.id
                    (message.content as? TdApi.MessageDocument)
                        ?.document?.document?.let { activeUpload.fileId = it.id }
                    finish(StorageResult.Success(message.id))
                    // finish() unregisters; re-register for background
                    // cancel until UpdateFile reports completion.
                    activeUploadsByPath[path] = activeUpload
                }
                else -> {
                    messageId = message.id
                    activeUpload.messageId = message.id
                    (message.content as? TdApi.MessageDocument)
                        ?.document?.document?.let { activeUpload.fileId = it.id }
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


    // ---------- cancel, totals and row data (Nabhan support APIs) ----------

    /**
     * Cancels one in-flight storage upload by its TDLib file id:
     * CancelPreliminaryUploadFile plus pending-message deletion stops the transfer, the pending message is
     * deleted from its chat so no half file stays behind, and the
     * upload queue item finishes as a failure ("Upload cancelled.")
     * so progress UI stops honestly. Failure means Telegram refused
     * or no live upload has that file id; nothing is claimed stopped.
     */
    fun cancelUpload(fileId: Int, callback: (StorageResult<Unit>) -> Unit) {
        val active = activeUploadsByPath.values.firstOrNull { it.fileId == fileId }
        if (active == null || fileId == 0) {
            post(
                callback,
                StorageResult.Failure(
                    "No upload with that file is running, so there was nothing to cancel."
                )
            )
            return
        }
        cancelActiveUpload(active, callback)
    }

    /** Cancels one in-flight storage upload by its message id. */
    fun cancelUploadByMessageId(
        messageId: Long,
        callback: (StorageResult<Unit>) -> Unit
    ) {
        val active = activeUploadsByPath.values
            .firstOrNull { it.messageId == messageId }
        if (active == null || messageId == 0L) {
            post(
                callback,
                StorageResult.Failure(
                    "No upload with that message is running, so there was nothing to cancel."
                )
            )
            return
        }
        cancelActiveUpload(active, callback)
    }

    /** File ids of uploads currently in flight, for cancel buttons. */
    fun activeUploadFileIds(): List<Int> =
        activeUploadsByPath.values.map { it.fileId }.filter { it != 0 }

    private fun cancelActiveUpload(
        active: ActiveUpload,
        callback: (StorageResult<Unit>) -> Unit
    ) {
        fun removePendingMessage() {
            val messageId = active.messageId
            if (messageId == 0L) {
                active.onCancelled()
                post(callback, StorageResult.Success(Unit))
                return
            }
            send(
                TdApi.DeleteMessages(active.chatId, longArrayOf(messageId), true)
            ) { _, _ ->
                // The transfer is stopped either way; a failed delete
                // only leaves the pending message for Telegram to drop.
                activeUploadsByPath.remove(active.path)
                active.onCancelled()
                post(callback, StorageResult.Success(Unit))
            }
        }
        if (active.fileId == 0) {
            // SendMessage has not reported a file yet: deleting the
            // pending message is the only honest stop available.
            removePendingMessage()
            return
        }
        val request = TdApi.CancelPreliminaryUploadFile().apply { this.fileId = active.fileId }
        send(request) { _, error ->
            if (error != null) {
                post(
                    callback,
                    StorageResult.Failure("Could not cancel the upload: $error")
                )
            } else {
                removePendingMessage()
            }
        }
    }

    /**
     * Total Saved Messages file count from Telegram, not from the
     * loaded page. Null in the callback means Telegram could not
     * answer yet; callers must show a loading or loaded-only count.
     */
    fun savedMessagesFileCount(callback: (Int?) -> Unit) =
        manager.savedMessagesFileCount(callback)

    /** Total Saved Messages messages of every kind, or null. */
    fun savedMessagesMessageCount(callback: (Int?) -> Unit) =
        manager.savedMessagesMessageCount(callback)

    /**
     * Photo auto-sync row data from the real auto-sync store. The
     * pending scan reads MediaStore, so this runs off the main thread
     * and calls back on it.
     */
    fun photoAutoSyncRowData(callback: (PhotoAutoSyncRowData) -> Unit) {
        Thread {
            val data = try {
                val store = AutoSyncStore(appContext)
                val counts = autoSyncCounts(appContext)
                PhotoAutoSyncRowData(
                    enabled = store.enabled && !store.paused,
                    photosBackedUp = counts.photoBackedUp,
                    pendingPhotos = counts.photoPending,
                    upToDate = counts.photoPending?.let { it == 0 }
                )
            } catch (_: Exception) {
                PhotoAutoSyncRowData(
                    enabled = false, photosBackedUp = 0,
                    pendingPhotos = null, upToDate = null
                )
            }
            mainHandler.post { callback(data) }
        }.start()
    }

    /**
     * Real file count and total size inside one folder topic, paging
     * Telegram history (100 files a page, safety cap 20 pages). Uses
     * [listFolderFiles], so a missing topic is adopted or created the
     * same way opening the folder does. [FolderFileStats.complete]
     * false means the cap stopped the count: show it as a minimum.
     */
    fun folderFileStats(
        folderKey: String,
        callback: (StorageResult<FolderFileStats>) -> Unit
    ) {
        var count = 0
        var bytes = 0L
        var pages = 0
        lateinit var nextPage: (Long) -> Unit
        nextPage = { fromMessageId ->
            listFolderFiles(folderKey, fromMessageId, 100) { result ->
                when (result) {
                    is StorageResult.Success -> {
                        pages++
                        count += result.value.files.size
                        bytes += result.value.files
                            .sumOf { it.size.coerceAtLeast(0L) }
                        if (result.value.canLoadMore && pages < 20 &&
                            result.value.nextFromMessageId != 0L &&
                            result.value.nextFromMessageId != fromMessageId
                        ) {
                            nextPage(result.value.nextFromMessageId)
                        } else {
                            post(
                                callback,
                                StorageResult.Success(
                                    FolderFileStats(
                                        count, bytes,
                                        complete = !result.value.canLoadMore
                                    )
                                )
                            )
                        }
                    }
                    is StorageResult.Failure ->
                        if (pages == 0) post(callback, StorageResult.Failure(result.message))
                        else post(
                            callback,
                            StorageResult.Success(
                                FolderFileStats(count, bytes, complete = false)
                            )
                        )
                }
            }
        }
        nextPage(0L)
    }

    /**
     * Every Saved Messages file Telegram history returns, paging
     * 100 at a time up to a 50 page safety cap. Overview counts come
     * from this, never from sample numbers; [CloudFileCollection
     * .complete] false means older files exist past the cap and the
     * counts are loaded-only.
     */
    fun listSavedMessagesFiles(
        callback: (StorageResult<CloudFileCollection>) -> Unit
    ) {
        val chatId = manager.savedMessagesChatIdOrZero
        if (chatId == 0L) {
            post(
                callback,
                StorageResult.Failure("Saved Messages is not open yet.")
            )
            return
        }
        val collected = linkedMapOf<Long, TelegramCloudFile>()
        var pages = 0
        lateinit var nextPage: (Long) -> Unit
        nextPage = { fromMessageId ->
            listChatFiles(chatId, null, fromMessageId, 100) { result ->
                when (result) {
                    is StorageResult.Success -> {
                        pages++
                        result.value.files.forEach {
                            collected[it.messageId] = it
                        }
                        if (result.value.canLoadMore && pages < 50 &&
                            result.value.nextFromMessageId != 0L &&
                            result.value.nextFromMessageId != fromMessageId
                        ) {
                            nextPage(result.value.nextFromMessageId)
                        } else {
                            post(
                                callback,
                                StorageResult.Success(
                                    CloudFileCollection(
                                        collected.values.toList(),
                                        complete = !result.value.canLoadMore
                                    )
                                )
                            )
                        }
                    }
                    is StorageResult.Failure ->
                        if (collected.isEmpty()) {
                            post(callback, StorageResult.Failure(result.message))
                        } else {
                            post(
                                callback,
                                StorageResult.Success(
                                    CloudFileCollection(
                                        collected.values.toList(),
                                        complete = false
                                    )
                                )
                            )
                        }
                }
            }
        }
        nextPage(0L)
    }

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

    /**
     * Message to cloud file, shared shape with the manager mapper
     * plus the types it misses (video notes and stickers), so a
     * folder holding only those does not open blank.
     */
    internal fun toStorageFile(message: TdApi.Message): TelegramCloudFile? {
        manager.toCloudFile(message)?.let { return it }
        val content = message.content
        val file: TdApi.File
        val name: String
        val mime: String
        var durationSeconds = 0
        when (content) {
            is TdApi.MessageVideoNote -> {
                file = content.videoNote.video
                durationSeconds = content.videoNote.duration
                name = "Video note ${message.id}.mp4"
                mime = "video/mp4"
            }
            is TdApi.MessageSticker -> {
                file = content.sticker.sticker
                name = "Sticker ${message.id}.webp"
                mime = "image/webp"
            }
            else -> return null
        }
        val progress = if (file.local.isDownloadingCompleted) 100 else
            (file.local.downloadedSize.toDouble() /
                file.size.coerceAtLeast(1L) * 100).toInt().coerceIn(0, 99)
        return TelegramCloudFile(
            message.id, file.id, name, mime, file.size, file.local.path,
            progress, message.date, durationSeconds
        )
    }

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

    /**
     * Files inside one folder topic, newest first.
     *
     * Entering a folder must show its real Telegram files, so a
     * missing or stale mapping is repaired before listing instead of
     * reporting an empty folder: with no mapping, the folder topic is
     * adopted or created in its group (and, for a generic folder with
     * no group yet, an existing same-name topic is searched in every
     * TeleCloud group first); with a mapping whose topic no longer
     * exists in that room, the topic is re-adopted by name across the
     * groups and the listing retried once. An empty result therefore
     * means Telegram really has no files there, and any failure
     * carries Telegram's exact error for the Retry button.
     */
    fun listFolderFiles(
        folderKey: String,
        fromMessageId: Long = 0L,
        limit: Int = 100,
        callback: (StorageResult<StorageFilePage>) -> Unit
    ) {
        val mapping = folderMapping(folderKey)
        if (mapping == null) {
            if (fromMessageId != 0L) {
                post(
                    callback,
                    StorageResult.Failure("This folder has no Telegram topic yet.")
                )
                return
            }
            val folder = storedFolder(folderKey)
            if (folder == null) {
                post(
                    callback,
                    StorageResult.Failure("This folder has no Telegram topic yet.")
                )
                return
            }
            findFolderTopicAcrossRooms(folder) { found ->
                if (found != null) {
                    listChatFiles(
                        found.roomChatId, found.topicId, 0L, limit, callback
                    )
                } else {
                    ensureFolderTopic(folderKey, folder.name) { ensured ->
                        when (ensured) {
                            is StorageResult.Success -> listChatFiles(
                                ensured.value.roomChatId, ensured.value.topicId,
                                0L, limit, callback
                            )
                            is StorageResult.Failure -> post(
                                callback,
                                StorageResult.Failure(ensured.message)
                            )
                        }
                    }
                }
            }
            return
        }
        listChatFiles(
            mapping.roomChatId, mapping.topicId, fromMessageId, limit
        ) { result ->
            val page = (result as? StorageResult.Success)?.value
            if (fromMessageId != 0L || page == null || page.files.isNotEmpty() ||
                page.canLoadMore
            ) {
                post(callback, result)
                return@listChatFiles
            }
            // Truly empty page: prove the mapped topic still exists
            // before calling the folder empty. A stale mapping (room
            // replaced, topic deleted, duplicate topic kept instead)
            // is repaired and the listing retried once.
            verifyTopic(mapping) { stillThere ->
                if (stillThere) {
                    // The mapped topic exists but is empty. A
                    // duplicate same-name topic may hold the files;
                    // merge duplicates into the one with files and
                    // retry once before calling the folder empty.
                    val folder = storedFolder(folderKey)
                    if (folder == null) {
                        post(callback, result)
                        return@verifyTopic
                    }
                    listForumTopics(mapping.roomChatId, folder.name) { listed ->
                        val matches = (listed as? StorageResult.Success)?.value
                            ?.filter {
                                !it.info.isGeneral &&
                                    it.info.name.equals(
                                        folder.name, ignoreCase = true
                                    )
                            }.orEmpty()
                        val winner = chooseTopic(matches)
                        if (matches.size <= 1 || winner == null) {
                            post(callback, result)
                        } else {
                            val repaired = mapping.copy(
                                topicId = winner.info.forumTopicId
                            )
                            persistFolderMapping(repaired)
                            migrateDuplicateTopics(
                                mapping.roomChatId,
                                winner.info.forumTopicId,
                                matches.filter {
                                    it.info.forumTopicId !=
                                        winner.info.forumTopicId
                                }.map { it.info }
                            ) {
                                listChatFiles(
                                    repaired.roomChatId, repaired.topicId,
                                    0L, limit, callback
                                )
                            }
                        }
                    }
                } else {
                    val folder = storedFolder(folderKey)
                    if (folder == null) {
                        post(callback, result)
                    } else {
                        forgetFolder(folderKey)
                        findFolderTopicAcrossRooms(folder) { found ->
                            if (found != null) {
                                listChatFiles(
                                    found.roomChatId, found.topicId,
                                    0L, limit, callback
                                )
                            } else {
                                ensureFolderTopic(
                                    folderKey, folder.name, mapping.category
                                ) { ensured ->
                                    when (ensured) {
                                        is StorageResult.Success -> listChatFiles(
                                            ensured.value.roomChatId,
                                            ensured.value.topicId,
                                            0L, limit, callback
                                        )
                                        is StorageResult.Failure -> post(
                                            callback,
                                            StorageResult.Failure(ensured.message)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Searches every TeleCloud group for an existing topic with this
     * folder's exact name (mapping lost, generic folder, or the room
     * was replaced). The topic holding files wins; the found mapping
     * is persisted under this account. Callback null means no group
     * has such a topic, so the caller may create one in the folder's
     * own group. Default topics are never adopted as a folder topic.
     */
    private fun findFolderTopicAcrossRooms(
        folder: TeleCloudFolder,
        callback: (FolderTopicMapping?) -> Unit
    ) {
        val current = layout()
        val rooms = StorageCategory.entries.mapNotNull { category ->
            (current.roomChatIds[category] ?: 0L)
                .takeIf { it != 0L }?.let { category to it }
        }
        if (rooms.isEmpty()) {
            callback(null)
            return
        }
        val found = mutableListOf<Triple<StorageCategory, Long, TdApi.ForumTopic>>()
        var index = 0
        lateinit var nextRoom: () -> Unit
        nextRoom = {
            if (index >= rooms.size) {
                val best = found.maxWithOrNull(
                    compareBy<Triple<StorageCategory, Long, TdApi.ForumTopic>> {
                        val lastMessage = it.third.lastMessage
                        if (lastMessage != null &&
                            toStorageFile(lastMessage) != null
                        ) 1 else 0
                    }.thenBy { it.third.lastMessage?.date ?: 0 }
                )
                if (best == null) {
                    callback(null)
                } else {
                    val mapping = FolderTopicMapping(
                        folder.id, folder.name, best.first, best.second,
                        best.third.info.forumTopicId,
                        manager.currentUserIdOrZero
                            .takeIf { it != 0L } ?: current.accountId
                    )
                    persistFolderMapping(mapping)
                    callback(mapping)
                }
            } else {
                val (category, chatId) = rooms[index++]
                val defaultTopicId = current.defaultTopicId(category.name)
                listForumTopics(chatId, folder.name) { listed ->
                    (listed as? StorageResult.Success)?.value
                        ?.filter {
                            !it.info.isGeneral &&
                                it.info.name.equals(folder.name, ignoreCase = true) &&
                                it.info.forumTopicId != defaultTopicId
                        }
                        ?.forEach { found.add(Triple(category, chatId, it)) }
                    nextRoom()
                }
            }
        }
        nextRoom()
    }

    /**
     * One page of files. Whole-room listing uses GetChatHistory (same
     * as Saved Messages listing) with onlyLocal = false, so Telegram
     * fetches real history from the server instead of only what is
     * cached on this device; a single topic uses SearchChatMessages
     * with a MessageTopicForum filter, because GetChatHistory has no
     * topic parameter.
     *
     * Non-file messages (topic created, pinned, text) are skipped by
     * paging further automatically until [limit] files are collected
     * or history really ends, so a folder whose newest page holds no
     * files never opens blank while older files exist. Paging follows
     * SearchChatMessages nextFromMessageId for topics and the oldest
     * message id for whole chats, with duplicates removed.
     * [StorageFilePage.canLoadMore] reflects the raw history honestly.
     */
    fun listChatFiles(
        chatId: Long,
        topicId: Int?,
        fromMessageId: Long = 0L,
        limit: Int = 100,
        callback: (StorageResult<StorageFilePage>) -> Unit
    ) {
        val pageLimit = limit.coerceIn(1, 100)
        val collected = linkedMapOf<Long, TelegramCloudFile>()
        var scannedMessages = 0
        var pagesScanned = 0
        var nextFrom = fromMessageId
        var canLoadMore = false

        fun finish() {
            val sorted = collected.values.sortedByDescending { it.messageId }
            val page = sorted.take(pageLimit)
            // Files past the page size stay reachable: the next page
            // starts at the oldest kept file (inclusive in both
            // history APIs, and callers de-duplicate by message id).
            val trimmed = sorted.size > page.size
            post(
                callback,
                StorageResult.Success(
                    StorageFilePage(
                        files = page,
                        nextFromMessageId = when {
                            trimmed -> page.lastOrNull()?.messageId ?: 0L
                            canLoadMore -> nextFrom
                            else -> 0L
                        },
                        canLoadMore = canLoadMore || trimmed
                    )
                )
            )
        }

        lateinit var nextPage: () -> Unit
        nextPage = {
            if (topicId == null) {
                send(
                    TdApi.GetChatHistory(chatId, nextFrom, 0, 100, false)
                ) { result, error ->
                    val messages = result as? TdApi.Messages
                    if (messages == null) {
                        if (collected.isEmpty()) {
                            post(
                                callback,
                                StorageResult.Failure(
                                    "Could not load files: " +
                                        friendlyError(
                                            error ?: "unknown Telegram error"
                                        )
                                )
                            )
                        } else {
                            finish()
                        }
                    } else {
                        val raw = messages.messages.toList()
                        pagesScanned++
                        scannedMessages += raw.size
                        raw.forEach { message ->
                            toStorageFile(message)?.let {
                                collected[it.messageId] = it
                            }
                        }
                        val oldest = raw.minOfOrNull { it.id } ?: 0L
                        // GetChatHistory includes the from-message, so
                        // a page holding only that message is the end.
                        val advanced = oldest != 0L && oldest != nextFrom
                        canLoadMore = raw.size >= 100 && advanced
                        if (advanced) nextFrom = oldest
                        if (collected.size >= pageLimit || !canLoadMore ||
                            pagesScanned >= 20 || scannedMessages >= 2000
                        ) {
                            finish()
                        } else {
                            nextPage()
                        }
                    }
                }
            } else {
                val search = TdApi.SearchChatMessages().apply {
                    this.chatId = chatId
                    this.topicId = TdApi.MessageTopicForum().apply {
                        forumTopicId = topicId
                    }
                    query = ""
                    senderId = null
                    this.fromMessageId = nextFrom
                    offset = 0
                    this.limit = 100
                    filter = null
                }
                send(search) { result, error ->
                    val found = result as? TdApi.FoundChatMessages
                    if (found == null) {
                        if (collected.isEmpty()) {
                            post(
                                callback,
                                StorageResult.Failure(
                                    "Could not load folder files: " +
                                        friendlyError(
                                            error ?: "unknown Telegram error"
                                        )
                                )
                            )
                        } else {
                            finish()
                        }
                    } else {
                        val raw = found.messages.toList()
                        pagesScanned++
                        scannedMessages += raw.size
                        raw.forEach { message ->
                            toStorageFile(message)?.let {
                                collected[it.messageId] = it
                            }
                        }
                        val next = found.nextFromMessageId
                        canLoadMore = next != 0L && raw.isNotEmpty() &&
                            next != nextFrom
                        if (canLoadMore) nextFrom = next
                        if (collected.size >= pageLimit || !canLoadMore ||
                            pagesScanned >= 20 || scannedMessages >= 2000
                        ) {
                            finish()
                        } else {
                            nextPage()
                        }
                    }
                }
            }
        }
        nextPage()
    }

    /** Uploads into one exact chat/topic (group or linked chat detail). */
    fun uploadToChatTopic(
        chatId: Long,
        topicId: Int?,
        items: List<UploadItem>,
        deleteSourcesAfterUpload: Boolean = false,
        onProgress: (UploadProgress) -> Unit = {},
        onComplete: (uploaded: List<UploadedFile>, failed: List<Pair<String, String>>) -> Unit
    ) {
        uploadQueue(
            items = items,
            targetFor = {
                if (chatId == 0L) null else Triple(chatId, topicId, null)
            },
            missingTargetMessage = "That Telegram chat is not available.",
            deleteSourcesAfterUpload = deleteSourcesAfterUpload,
            waitForUploadComplete = true,
            onProgress = onProgress,
            onComplete = onComplete
        )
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
