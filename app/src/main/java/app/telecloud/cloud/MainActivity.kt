package app.telecloud.cloud

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale


class MainActivity : ComponentActivity() {

    // Play/pause button inside the picture-in-picture window.
    private val pipToggleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == PipController.ACTION_TOGGLE) {
                PipController.onTogglePlay?.invoke()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            pipToggleReceiver,
            IntentFilter(PipController.ACTION_TOGGLE),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        setContent { TeleCloudApp() }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipToggleReceiver) }
        super.onDestroy()
    }

    // Home pressed while a video is playing: shrink into picture-in-picture
    // when the "Picture-in-picture on Home" player setting is on.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        PipController.onUserLeaveHint(this)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        PipController.onModeChanged?.invoke(isInPictureInPictureMode)
    }
}

private enum class Tab { Home, Files, Telegram, Search, Tools }

/**
 * One opener snapshot for the back stack: the exact section, overlay
 * screen and Files folder stack that opened the current screen.
 * Back restores it whole, so opening an item never switches section
 * and never loses the folder, scroll (hoisted list states) or search
 * query (hoisted [SearchUiState]) the user came from.
 */
private data class NavOrigin(
    val selected: Tab,
    val libraryPage: String?,
    val settingsOpen: Boolean,
    val overviewOpen: Boolean,
    val cloudGalleryOpen: Boolean,
    val cloudSearchOpen: Boolean,
    val folderStack: List<DocumentFile>
)

/** Files screen state hoisted to the app root so leaving and returning
 *  (tab switch, viewer, folder opened from Search) keeps sort, view,
 *  folder search and selection exactly as left. */
private class FilesUiState {
    var gridView by mutableStateOf(false)
    var sortMode by mutableStateOf(SortMode.Name)
    var sortAscending by mutableStateOf(true)
    var foldersFirst by mutableStateOf(true)
    var searching by mutableStateOf(false)
    var query by mutableStateOf("")
    var selectedUris by mutableStateOf<Set<String>>(emptySet())
}

/** Search query/chip hoisted so opening a result and pressing Back
 *  returns to the same query and results, per the UI file. */
private class SearchUiState {
    var query by mutableStateOf("")
    var chip by mutableStateOf("All")
}

/** Full-screen media viewer opened from Files/Search. It overlays the
 *  opener screen without disposing it, so Back lands on the same
 *  section, folder, scroll position and search query. */
private data class MediaViewerState(
    val items: List<ViewerMediaItem>,
    val index: Int,
    val isVideo: Boolean
)

// UI-file motion curves: --ease cubic-bezier(.22,1,.36,1),
// screen/nav cubic-bezier(.32,.72,.24,1), --spring cubic-bezier(.34,1.45,.4,1).
private val TcScreenEase = CubicBezierEasing(0.32f, 0.72f, 0.24f, 1f)
private val TcSpringEase = CubicBezierEasing(0.34f, 1.45f, 0.4f, 1f)
private val TcNavEase = CubicBezierEasing(0.32f, 0.9f, 0.26f, 1.05f)

/** UI-file .rise: fade-up 14dp over 450ms, staggered by [delayMs]
 *  (d1..d5 = 60..300ms). Static when animations are off. */
@Composable
private fun Modifier.riseIn(delayMs: Int = 0): Modifier {
    val enabled = LocalTcAnimationsEnabled.current
    val progress = remember { Animatable(if (enabled) 0f else 1f) }
    LaunchedEffect(enabled) {
        if (enabled) {
            delay(delayMs.toLong())
            progress.animateTo(1f, tween(450, easing = TcScreenEase))
        } else progress.snapTo(1f)
    }
    return this.graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 14.dp.toPx()
    }
}

/** Amber never-share warning card from the UI file (.secwarn). */
@Composable
private fun SecurityWarning(boldPart: String, rest: String) {
    val dark = isSystemInDarkTheme()
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(
                if (dark) Brush.linearGradient(listOf(Color(0xFF604214), Color(0xFF3A280E)))
                else Brush.linearGradient(listOf(Color(0xFFFEF3E2), Color(0xFFFDE8C8)))
            )
            .border(
                1.5.dp,
                if (dark) Color(0xFFF5B45A).copy(alpha = 0.5f)
                else Color(0xFFD97706).copy(alpha = 0.45f),
                RoundedCornerShape(20.dp)
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            Icons.Default.Shield, null,
            tint = if (dark) Color(0xFFF5B45A) else Color(0xFFB45309),
            modifier = Modifier.size(24.dp).padding(top = 1.dp)
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = androidx.compose.ui.text.buildAnnotatedString {
                pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold))
                append(boldPart)
                pop()
                append(rest)
            },
            color = if (dark) Color(0xFFFDE9C8) else Color(0xFF7C4A03),
            fontSize = 15.sp, lineHeight = 22.sp
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TeleCloudApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("telecloud_storage", Context.MODE_PRIVATE) }
    val appSettings = remember { AppSettings(context) }
    var appearanceVersion by remember { mutableIntStateOf(0) }
    val animationsEnabled = remember(appearanceVersion) { appSettings.animations }
    var showOnboarding by remember { mutableStateOf(!onboardingDone(context)) }
    var selected by remember { mutableStateOf(Tab.Home) }
    var libraryPage by remember { mutableStateOf<String?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }
    var overviewOpen by remember { mutableStateOf(false) }
    var cloudGalleryOpen by remember { mutableStateOf(false) }
    var cloudSearchOpen by remember { mutableStateOf(false) }
    var nowPlayingOpen by remember { mutableStateOf(false) }
    var vaultSignal by remember { mutableIntStateOf(0) }
    var vaultFromSettings by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf("") }
    val apiId = BuildConfig.TELEGRAM_API_ID
    val apiHash = BuildConfig.TELEGRAM_API_HASH
    val apiConfigured = apiId.toIntOrNull()?.let { it > 0 } == true &&
        apiHash.matches(Regex("^[a-fA-F0-9]{32}$"))
    var countryCode by remember { mutableStateOf("+880") }
    var countryFlag by remember { mutableStateOf("🇧🇩") }
    val telegramAuthState = remember { mutableStateOf(TelegramClientHub.lastState) }
    val telegramManager = remember { TelegramClientHub.get(context) }
    val musicController = remember { MusicController(context.applicationContext) }
    var showSplash by remember { mutableStateOf(true) }
    val logoBitmap = remember {
        BitmapFactory.decodeResource(context.resources, R.drawable.telecloud_logo)
            ?.asImageBitmap()
    }
    // Tab history so Back returns to the section the user came from,
    // with its folder stack and scroll position intact.
    var tabHistory by remember { mutableStateOf<List<Tab>>(emptyList()) }
    // Innermost-first back handling: internal screen levels register
    // here (Tools sub-pages, viewers, vault/PIN), then opener origins,
    // then tab history. See TcBackStack in UiTheme.kt.
    val tcBackStack = remember { TcBackStack() }
    var originStack by remember { mutableStateOf<List<NavOrigin>>(emptyList()) }
    val filesUiState = remember { FilesUiState() }
    val searchUiState = remember { SearchUiState() }
    var mediaViewer by remember { mutableStateOf<MediaViewerState?>(null) }
    val connectPhoneEntryState = remember { mutableStateOf(false) }
    var restartLoginPending by remember { mutableStateOf(false) }
    var scrollTopSignals by remember { mutableStateOf<Map<Tab, Int>>(emptyMap()) }
    val filesListState = rememberLazyListState()
    val filesGridState = rememberLazyGridState()
    val searchListState = rememberLazyListState()
    val cloudScrollState = rememberScrollState()
    val connectScrollState = rememberScrollState()
    var homeEntered by remember { mutableStateOf(false) }
    // Upload cloud animation state, fed by TelegramStorage progress.
    var uploadUi by remember { mutableStateOf<UploadUiState?>(null) }
    var uploadDialogHidden by remember { mutableStateOf(false) }
    var uploadRetryItems by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    // Hold the OTP success fold briefly before the cloud/2FA screen swaps in.
    var otpSuccessHold by remember { mutableStateOf(false) }
    var previousAuthStage by remember { mutableStateOf(telegramAuthState.value.stage) }
    LaunchedEffect(telegramAuthState.value.stage) {
        val stage = telegramAuthState.value.stage
        if (previousAuthStage == TelegramAuthUiState.Stage.CHECKING_CODE &&
            (stage == TelegramAuthUiState.Stage.AUTHORIZED ||
                stage == TelegramAuthUiState.Stage.WAITING_FOR_PASSWORD)
        ) {
            otpSuccessHold = true
            delay(if (animationsEnabled) 1400 else 200)
            otpSuccessHold = false
        }
        previousAuthStage = stage
    }

    fun selectTab(tab: Tab) {
        if (tab == selected && libraryPage == null && !settingsOpen &&
            !overviewOpen && !cloudGalleryOpen && !cloudSearchOpen
        ) {
            // Active tab re-tap scrolls its list back to the top.
            scrollTopSignals = scrollTopSignals + (tab to ((scrollTopSignals[tab] ?: 0) + 1))
            return
        }
        if (tab != selected) {
            tabHistory = (tabHistory + selected).takeLast(60)
        }
        selected = tab
        libraryPage = null
        settingsOpen = false
        overviewOpen = false
        cloudGalleryOpen = false
        cloudSearchOpen = false
        // A deliberate tab tap leaves the opener path behind; Back from
        // the new tab root walks tab history, not stale origins.
        originStack = emptyList()
    }

    /** Explicit back arrow to a tab root: does not push history, so the
     *  next system Back does not bounce forward again. */
    fun goBackToTab(tab: Tab) {
        selected = tab
        libraryPage = null
        settingsOpen = false
        overviewOpen = false
        cloudGalleryOpen = false
        cloudSearchOpen = false
        originStack = emptyList()
        if (tabHistory.lastOrNull() == tab) tabHistory = tabHistory.dropLast(1)
    }

    DisposableEffect(Unit) {
        TelegramClientHub.listener = { state -> telegramAuthState.value = state }
        onDispose { TelegramClientHub.listener = null }
    }
    LaunchedEffect(apiId, apiHash) {
        if (apiConfigured) telegramManager.initialize(apiId, apiHash)
        else telegramAuthState.value = TelegramAuthUiState(
            TelegramAuthUiState.Stage.ERROR,
            "Telegram login is not configured in this app build. Please contact the app developer."
        )
    }
    // App lock: ask for the device credential once when the app opens.
    val lockLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { /* If cancelled, the app stays usable; lock is a deterrent, not a vault. */ }
    LaunchedEffect(Unit) {
        if (appSettings.appLock) {
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            if (keyguard?.isDeviceSecure == true) {
                @Suppress("DEPRECATION")
                val intent = keyguard.createConfirmDeviceCredentialIntent(
                    "Unlock TeleCloud", "Confirm it is you to open TeleCloud"
                )
                if (intent != null) {
                    try { lockLauncher.launch(intent) } catch (_: Exception) { }
                }
            }
        }
        // Keep background photo sync scheduled across restarts.
        ensureAutoSyncRunning(context)
    }
    // MediaStore observer: sync soon after new photos appear while running.
    DisposableEffect(Unit) {
        val observer = autoSyncContentObserver(context)
        try {
            context.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer
            )
            context.contentResolver.registerContentObserver(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer
            )
        } catch (_: Exception) { }
        onDispose {
            try { context.contentResolver.unregisterContentObserver(observer) } catch (_: Exception) { }
        }
    }

    var loginCode by remember { mutableStateOf("") }
    var twoStepPassword by remember { mutableStateOf("") }
    val uploadScope = rememberCoroutineScope()

    // Runs the real upload and feeds the cloud animation from the
    // storage layer's per-file progress. Storage logic is untouched:
    // auto-sorted rooms first, Saved Messages fallback as before.
    var uploadTargetFolder by remember { mutableStateOf<TeleCloudFolder?>(null) }
    // Exact chat/topic target when uploading inside a TeleCloud
    // group or linked chat detail; null means folder or auto-sort.
    var uploadTargetChat by remember { mutableStateOf<Pair<Long, Int?>?>(null) }
    fun startCloudUpload(preparedFiles: List<Pair<String, String>>) {
        if (preparedFiles.isEmpty()) return
        uploadRetryItems = emptyList()
        uploadDialogHidden = false
        val originalQuality = appSettings.originalQuality
        uploadUi = UploadUiState(
            total = preparedFiles.size, index = 0,
            fileName = preparedFiles.first().second, percent = 0,
            phase = UploadUiPhase.Preparing, message = "Preparing your files",
            originalQuality = originalQuality
        )
        val storage = TelegramStorage.get(context)
        storage.ensureStorage { ensured ->
            if (ensured is StorageResult.Success ||
                (ensured as? StorageResult.Failure)?.partial?.isSetUp == true
            ) {
                val targetFolder = uploadTargetFolder
                val uploadItems = preparedFiles.map { (path, name) -> UploadItem(path, name) }
                val progressCallback: (UploadProgress) -> Unit = { progress ->
                        val current = uploadUi
                        if (current != null && current.phase != UploadUiPhase.Done &&
                            current.phase != UploadUiPhase.Failed
                        ) {
                            uploadUi = current.copy(
                                total = progress.total,
                                index = progress.index,
                                fileName = progress.fileName,
                                percent = if (progress.percent < 0) current.percent
                                else progress.percent,
                                phase = when (progress.phase) {
                                    UploadPhase.UPLOADING -> UploadUiPhase.Uploading
                                    UploadPhase.DONE -> UploadUiPhase.FileDone
                                    UploadPhase.FAILED -> UploadUiPhase.Uploading
                                },
                                message = progress.message
                            )
                        }
                }
                val completeCallback: (List<UploadedFile>, List<Pair<String, String>>) -> Unit =
                    { uploaded, failed ->
                        telegramAuthState.value = telegramAuthState.value.copy(
                            message = when {
                                failed.isEmpty() -> if (originalQuality) {
                                    "${uploaded.size} file(s) uploaded to TeleCloud rooms in original quality."
                                } else {
                                    "${uploaded.size} file(s) uploaded to TeleCloud rooms."
                                }
                                uploaded.isEmpty() -> "Upload failed: ${failed.first().second}"
                                else -> "${uploaded.size} uploaded, ${failed.size} failed. ${failed.first().second}"
                            }
                        )
                        if (failed.isEmpty()) {
                            uploadUi = uploadUi?.copy(
                                index = preparedFiles.lastIndex, percent = 100,
                                phase = UploadUiPhase.Done,
                                message = if (originalQuality) {
                                    "Uploaded in original quality"
                                } else "Uploaded"
                            )
                        } else {
                            val failedNames = failed.map { it.first }.toSet()
                            uploadRetryItems = preparedFiles.filter {
                                it.second in failedNames && File(it.first).isFile
                            }
                            uploadUi = uploadUi?.copy(
                                phase = UploadUiPhase.Failed,
                                fileName = failed.first().first,
                                message = failed.first().second
                            )
                        }
                        telegramManager.refreshSavedMessages()
                    }
                val targetChat = uploadTargetChat
                if (targetChat != null) {
                    // Upload inside a group or linked chat goes to
                    // that exact chat (and topic, when one is open).
                    storage.uploadToChatTopic(
                        chatId = targetChat.first,
                        topicId = targetChat.second,
                        items = uploadItems,
                        deleteSourcesAfterUpload = true,
                        onProgress = progressCallback,
                        onComplete = completeCallback
                    )
                } else if (targetFolder != null) {
                    // Upload inside a folder goes to that folder topic.
                    storage.uploadToFolder(
                        folderKey = targetFolder.id,
                        folderName = targetFolder.name,
                        category = StorageRouting.categoryForFolderType(targetFolder.category),
                        items = uploadItems,
                        deleteSourcesAfterUpload = true,
                        onProgress = progressCallback,
                        onComplete = completeCallback
                    )
                } else {
                    storage.uploadAutoSorted(
                        items = uploadItems,
                        deleteSourcesAfterUpload = true,
                        onProgress = progressCallback,
                        onComplete = completeCallback
                    )
                }
            } else {
                val reason = (ensured as? StorageResult.Failure)?.message.orEmpty()
                telegramAuthState.value = telegramAuthState.value.copy(
                    message = "TeleCloud rooms are not ready ($reason). Uploading to Saved Messages instead."
                )
                uploadUi = uploadUi?.copy(
                    phase = UploadUiPhase.Uploading, percent = -1,
                    message = "Uploading to Saved Messages"
                )
                telegramManager.uploadFiles(preparedFiles) { uploadedNames, failedNames ->
                    if (failedNames.isEmpty()) {
                        uploadUi = uploadUi?.copy(
                            index = preparedFiles.lastIndex, percent = 100,
                            phase = UploadUiPhase.Done,
                            message = if (originalQuality) {
                                "Uploaded in original quality"
                            } else "Uploaded"
                        )
                    } else {
                        uploadRetryItems = preparedFiles.filter {
                            it.second in failedNames && File(it.first).isFile
                        }
                        uploadUi = uploadUi?.copy(
                            phase = UploadUiPhase.Failed,
                            fileName = failedNames.first(),
                            message = "Upload failed. Check your connection and retry."
                        )
                    }
                    telegramManager.refreshSavedMessages()
                }
            }
        }
    }

    val cloudUploadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            uploadDialogHidden = false
            uploadUi = UploadUiState(
                total = uris.size, index = 0, fileName = "Selected files",
                percent = 0, phase = UploadUiPhase.Preparing,
                message = "Preparing your files"
            )
            uploadScope.launch {
                val preparedFiles = mutableListOf<Pair<String, String>>()
                var preparationError: String? = null
                for (uri in uris) {
                    try {
                        val metadata = withContext(Dispatchers.IO) {
                            context.contentResolver.query(
                                uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
                            )?.use { cursor ->
                                if (cursor.moveToFirst()) {
                                    val displayName = cursor.getString(0)?.takeIf { it.isNotBlank() }
                                        ?: "upload_${System.currentTimeMillis()}"
                                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                                    val expectedSize = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else -1L
                                    displayName to expectedSize
                                } else null
                            } ?: ("upload_${System.currentTimeMillis()}" to -1L)
                        }
                        val name = metadata.first
                        val expectedSize = metadata.second
                        val localCopy = withContext(Dispatchers.IO) {
                            val uploadRoot = File(context.filesDir, "cloud_uploads").apply { mkdirs() }
                            val originalName = name.substringAfterLast('/').substringAfterLast('\\')
                                .takeIf { it.isNotBlank() && it != "." && it != ".." }
                                ?: "upload_${System.currentTimeMillis()}"
                            val uploadDir = File(uploadRoot, java.util.UUID.randomUUID().toString())
                            if (!uploadDir.mkdirs()) throw IllegalStateException("Could not prepare upload for $originalName.")
                            val destination = File(uploadDir, originalName)
                            try {
                                val copiedBytes = context.contentResolver.openInputStream(uri)?.use { input ->
                                    destination.outputStream().use { output -> input.copyTo(output) }
                                } ?: throw IllegalStateException("Could not read $originalName.")
                                if (expectedSize >= 0L && copiedBytes != expectedSize) {
                                    throw IllegalStateException("File size changed while preparing $originalName. Please select it again.")
                                }
                                destination
                            } catch (error: Exception) {
                                destination.delete()
                                uploadDir.delete()
                                throw error
                            }
                        }
                        preparedFiles += localCopy.absolutePath to name
                    } catch (error: Exception) {
                        preparationError = error.message ?: "Could not prepare one of the selected files."
                    }
                }
                if (preparedFiles.isNotEmpty()) {
                    startCloudUpload(preparedFiles)
                }
                if (preparationError != null) {
                    telegramAuthState.value = telegramAuthState.value.copy(
                        message = if (preparedFiles.isEmpty()) preparationError!! else "Some files could not be prepared. ${preparedFiles.size} file(s) are queued for upload."
                    )
                    if (preparedFiles.isEmpty()) {
                        uploadUi = uploadUi?.copy(
                            phase = UploadUiPhase.Failed,
                            message = preparationError!!
                        )
                    }
                }
            }
        }
    }
    var pendingExportPath by remember { mutableStateOf<String?>(null) }
    var pendingExportSize by remember { mutableStateOf(0L) }
    val cloudExportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val sourcePath = pendingExportPath
        if (uri != null && sourcePath != null) {
            try {
                val source = File(sourcePath)
                val expectedSize = pendingExportSize
                if (!source.isFile || (expectedSize > 0L && source.length() != expectedSize)) {
                    throw IllegalStateException("Downloaded file is incomplete. Please download it again.")
                }
                val copiedBytes = source.inputStream().use { input ->
                    context.contentResolver.openOutputStream(uri)?.use { output -> input.copyTo(output) }
                        ?: throw IllegalStateException("Could not save file to the selected location.")
                }
                if (expectedSize > 0L && copiedBytes != expectedSize) {
                    throw IllegalStateException("Saved file size does not match the original. Please try again.")
                }
                telegramAuthState.value = telegramAuthState.value.copy(message = "Original file saved without compression.")
            } catch (error: Exception) {
                telegramAuthState.value = telegramAuthState.value.copy(message = error.message ?: "Could not export file.")
            }
        }
        pendingExportPath = null
        pendingExportSize = 0L
    }

    var rootUri by remember { mutableStateOf(prefs.getString("tree_uri", null)?.let(Uri::parse)) }
    var folderStack by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var storageError by remember { mutableStateOf<String?>(null) }

    fun resetFolderStack(uri: Uri?) {
        val root = uri?.let { DocumentFile.fromTreeUri(context, it) }
        if (uri != null && (root == null || !root.isDirectory)) {
            storageError = "The selected folder is no longer available. Please choose it again."
            folderStack = emptyList()
        } else {
            folderStack = if (root == null) emptyList() else listOf(root)
            storageError = null
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                rootUri = uri
                prefs.edit().putString("tree_uri", uri.toString()).apply()
                if (selected != Tab.Files || libraryPage != null || settingsOpen ||
                    overviewOpen || cloudGalleryOpen || cloudSearchOpen
                ) {
                    // Choosing a folder from Search/Home/Tools lands in
                    // Files, but Back returns to that exact origin.
                    originStack = (originStack + NavOrigin(
                        selected, libraryPage, settingsOpen, overviewOpen,
                        cloudGalleryOpen, cloudSearchOpen, folderStack
                    )).takeLast(60)
                }
                resetFolderStack(uri)
                selected = Tab.Files
                libraryPage = null
                settingsOpen = false
                overviewOpen = false
                cloudGalleryOpen = false
                cloudSearchOpen = false
            } catch (e: SecurityException) {
                storageError = "Folder access was not granted. Please select the folder again."
            }
        }
    }

    LaunchedEffect(rootUri) { resetFolderStack(rootUri) }

    val telegramConnected = telegramAuthState.value.stage == TelegramAuthUiState.Stage.AUTHORIZED
    LaunchedEffect(telegramConnected) {
        if (telegramConnected) ensureAutoSyncRunning(context)
    }
    var showResponsibility by remember { mutableStateOf(false) }
    LaunchedEffect(telegramConnected, otpSuccessHold) {
        if (telegramConnected && !otpSuccessHold && !appSettings.responsibilityShown) {
            showResponsibility = true
        }
        if (telegramConnected) {
            // Create/verify the 6 separate category groups, topics inside
            // each, and the TeleCloud tab, with visible progress.
            TelegramStorage.get(context).ensureStorage(
                onProgress = { progress ->
                    telegramAuthState.value = telegramAuthState.value.copy(
                        message = "TeleCloud storage: ${progress.message}"
                    )
                }
            ) { ensured ->
                telegramAuthState.value = telegramAuthState.value.copy(
                    message = when (ensured) {
                        is StorageResult.Success ->
                            "TeleCloud groups and topics are ready." +
                                if (ensured.value.chatFolderWarning.isNotBlank())
                                    " Tab: ${ensured.value.chatFolderWarning}" else ""
                        is StorageResult.Failure ->
                            "TeleCloud storage setup: ${ensured.message} " +
                                "Open Cloud overview and tap Set up TeleCloud storage to retry."
                    }
                )
            }
        }
    }

    fun startTelegramLogin() {
        // UI helper: type the number the normal way, so drop the
        // trunk zero before adding the country code.
        val national = phone.filter(Char::isDigit).trimStart('0')
        val fullPhone = "+" + countryCode.filter(Char::isDigit) + national
        telegramManager.startLogin(apiId, apiHash, fullPhone)
    }

    // 2FA Back returns to the code screen: log the half-finished
    // session out, then request a fresh code once TDLib is idle.
    LaunchedEffect(telegramAuthState.value.stage, restartLoginPending) {
        if (restartLoginPending &&
            telegramAuthState.value.stage == TelegramAuthUiState.Stage.IDLE
        ) {
            restartLoginPending = false
            startTelegramLogin()
        }
    }

    fun pushOrigin() {
        originStack = (originStack + NavOrigin(
            selected, libraryPage, settingsOpen, overviewOpen,
            cloudGalleryOpen, cloudSearchOpen, folderStack
        )).takeLast(60)
    }

    fun restoreOrigin(): Boolean {
        val origin = originStack.lastOrNull() ?: return false
        originStack = originStack.dropLast(1)
        selected = origin.selected
        libraryPage = origin.libraryPage
        settingsOpen = origin.settingsOpen
        overviewOpen = origin.overviewOpen
        cloudGalleryOpen = origin.cloudGalleryOpen
        cloudSearchOpen = origin.cloudSearchOpen
        folderStack = origin.folderStack
        return true
    }

    /**
     * Opens a device file/folder without switching section. Folders
     * opened from Files descend in place; folders opened from Search
     * show in Files with the Search origin (query, results, scroll)
     * pushed for Back. Images/videos open the in-app viewer over the
     * opener screen (NO_NAV), so Back returns to the exact list.
     * Other files go to the system viewer as before.
     */
    fun openDocument(document: DocumentFile, siblings: List<DocumentFile> = emptyList()) {
        if (document.isDirectory) {
            if (selected == Tab.Search) {
                pushOrigin()
                folderStack = listOf(document)
                selected = Tab.Files
                libraryPage = null
            } else {
                folderStack = folderStack + document
                selected = Tab.Files
                libraryPage = null
            }
            return
        }
        val kind = fileKindOf(document.name, false)
        if (kind == FileKind.Images || kind == FileKind.Videos) {
            val media = siblings.filter {
                !it.isDirectory && fileKindOf(it.name, false) == kind
            }.ifEmpty { listOf(document) }
            val index = media.indexOfFirst { it.uri == document.uri }.coerceAtLeast(0)
            mediaViewer = MediaViewerState(
                items = media.map {
                    ViewerMediaItem(it.uri, it.name ?: "Unnamed", it.length())
                },
                index = index,
                isVideo = kind == FileKind.Videos
            )
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(document.uri, context.contentResolver.getType(document.uri) ?: "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            storageError = "No app found to open this file."
            Toast.makeText(context, "No app found to open this file.", Toast.LENGTH_SHORT).show()
        }
    }

    val systemDark = when (appSettings.themeMode) { "Dark" -> true; "Light" -> false; else -> isSystemInDarkTheme() }
    val palette = tcPalette(systemDark)
    val colorScheme = if (appSettings.dynamicColours && Build.VERSION.SDK_INT >= 31) {
        val dynamic = if (systemDark) {
            androidx.compose.material3.dynamicDarkColorScheme(context)
        } else {
            androidx.compose.material3.dynamicLightColorScheme(context)
        }
        dynamic.copy(scrim = Color.Black.copy(alpha = 0.55f))
    } else if (systemDark) {
        darkColorScheme(
            background = Color(0xFF0A111E), surface = Color(0xFF182130),
            surfaceContainerHigh = Color(0xFF182130),
            surfaceContainer = Color(0xFF141C2A),
            primary = palette.ink, onPrimary = palette.onInk,
            onBackground = palette.ink, onSurface = palette.ink,
            onSurfaceVariant = palette.muted,
            secondary = TcBlue, scrim = Color.Black.copy(alpha = 0.55f)
        )
    } else {
        lightColorScheme(
            background = Color(0xFFECF0F3), surface = TcCard,
            surfaceContainerHigh = TcCard, surfaceContainer = TcCard,
            primary = TcInk, onBackground = TcInk, onSurface = TcInk,
            secondary = TcBlue, scrim = Color.Black.copy(alpha = 0.55f)
        )
    }

    // Back pops exactly one level at a time, innermost first, and
    // lands in the same section/folder/scroll/query spot that opened
    // it. Home is reached only from another tab root via tab history,
    // or not at all when already at the Home root (system exits).
    // Order: media viewer, internal screen levels registered with
    // TcOverlayBack (Tools sub-pages like Downloads, gallery/person/
    // cloud viewers, vault/PIN, cloud folder, music groups), now
    // playing, opener origin, overlay screens, Files folder stack,
    // tab history. Dialogs/sheets consume Back in their own window
    // before this handler is reached.
    BackHandler(
        enabled = !showSplash && !showOnboarding && (mediaViewer != null ||
            tcBackStack.hasHandlers || nowPlayingOpen ||
            originStack.isNotEmpty() || settingsOpen || overviewOpen ||
            cloudGalleryOpen || cloudSearchOpen || libraryPage != null ||
            (selected == Tab.Files && folderStack.size > 1) ||
            tabHistory.isNotEmpty() || selected != Tab.Home)
    ) {
        when {
            mediaViewer != null -> mediaViewer = null
            tcBackStack.pop() -> Unit
            nowPlayingOpen -> nowPlayingOpen = false
            // An origin means the current screen was opened from
            // another section/screen: restore that exact opener.
            originStack.isNotEmpty() && selected != Tab.Files -> restoreOrigin()
            settingsOpen -> settingsOpen = false
            overviewOpen -> overviewOpen = false
            cloudGalleryOpen -> cloudGalleryOpen = false
            cloudSearchOpen -> cloudSearchOpen = false
            libraryPage != null -> libraryPage = null
            selected == Tab.Files && folderStack.size > 1 ->
                folderStack = folderStack.dropLast(1)
            originStack.isNotEmpty() -> restoreOrigin()
            tabHistory.isNotEmpty() -> {
                selected = tabHistory.last()
                tabHistory = tabHistory.dropLast(1)
            }
            selected != Tab.Home -> selected = Tab.Home
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = TcTypography,
        shapes = Shapes(
            extraLarge = RoundedCornerShape(28.dp),
            large = RoundedCornerShape(24.dp),
            medium = RoundedCornerShape(16.dp)
        )
    ) {
        CompositionLocalProvider(
            LocalTcAnimationsEnabled provides animationsEnabled,
            LocalTcBackdropState provides remember { TcBackdropState() },
            LocalTcBackStack provides tcBackStack,
            LocalTcDarkTheme provides systemDark,
            LocalTextStyle provides TextStyle(fontFamily = TcFontFamily)
        ) {
        TeleCloudBackground {
        Box(Modifier.fillMaxSize()) {
            TeleCloudUpdateHost()
            if (showOnboarding) {
                OnboardingScreen(animationsEnabled = animationsEnabled) { showOnboarding = false }
            } else if (nowPlayingOpen) {
                NowPlayingScreen(controller = musicController, onClose = { nowPlayingOpen = false })
            } else {
                Column(Modifier.fillMaxSize().tcBackdropSource()) {
                    Box(Modifier.weight(1f)) {
                        val route = when {
                            settingsOpen -> "Settings"
                            overviewOpen -> "Overview"
                            cloudGalleryOpen -> "CloudGallery"
                            cloudSearchOpen -> "CloudSearch"
                            libraryPage != null -> "Library:$libraryPage"
                            else -> selected.name
                        }
                        AnimatedContent(
                            targetState = route,
                            transitionSpec = {
                                // UI file: screen-in .34s slide 34px + fade,
                                // from-left when moving to an earlier tab.
                                fun order(r: String): Int = when {
                                    r == "Home" -> 0
                                    r == "Files" -> 1
                                    r == "Telegram" -> 2
                                    r == "Search" -> 3
                                    r == "Tools" -> 4
                                    else -> 5
                                }
                                val forward = order(targetState) >= order(initialState)
                                if (animationsEnabled) {
                                    (slideInHorizontally(tween(340, easing = TcScreenEase)) {
                                        (if (forward) it / 11 else -it / 11)
                                    } + fadeIn(tween(340, easing = TcScreenEase))) togetherWith
                                        (slideOutHorizontally(tween(220, easing = TcScreenEase)) {
                                            (if (forward) -it / 16 else it / 16)
                                        } + fadeOut(tween(200)))
                                } else {
                                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                                }
                            },
                            label = "mainRoute"
                        ) { currentRoute ->
                        when {
                            currentRoute == "Settings" -> SettingsScreen(
                                telegramConnected = telegramConnected,
                                accountName = telegramAuthState.value.displayName,
                                onBack = { settingsOpen = false },
                                onConnectTelegram = {
                                    pushOrigin()
                                    settingsOpen = false
                                    selected = Tab.Telegram
                                },
                                onSignOut = {
                                    telegramManager.logout()
                                    loginCode = ""
                                    twoStepPassword = ""
                                    settingsOpen = false
                                },
                                onOpenVault = {
                                    // Remember the origin so Lock now returns
                                    // to Settings, not Home.
                                    vaultFromSettings = true
                                    settingsOpen = false
                                    selected = Tab.Home
                                    vaultSignal++
                                },
                                onChooseSyncFolder = { folderPicker.launch(rootUri) },
                                onAppearanceChanged = { appearanceVersion++ }
                            )
                            currentRoute == "Overview" -> CloudOverviewScreen(
                                state = telegramAuthState.value,
                                folderCount = remember { CloudFolderStore(context).load().size },
                                onBack = {
                                    if (!restoreOrigin()) overviewOpen = false
                                },
                                onRefresh = { telegramManager.refreshSavedMessages() },
                                onOpenGallery = {
                                    pushOrigin()
                                    overviewOpen = false
                                    cloudGalleryOpen = true
                                },
                                onBackUpEntirePhone = {
                                    val store = AutoSyncStore(context)
                                    store.enabled = true
                                    store.paused = false
                                    store.baselineSec = 0
                                    ensureAutoSyncRunning(context)
                                    Toast.makeText(
                                        context,
                                        "Backing up photos to Telegram in batches. Duplicates are skipped.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            )
                            currentRoute == "CloudGallery" -> CloudGalleryScreen(
                                state = telegramAuthState.value,
                                onBack = {
                                    if (!restoreOrigin()) cloudGalleryOpen = false
                                },
                                onRefresh = { telegramManager.refreshSavedMessages() },
                                onDownload = { telegramManager.downloadCloudFile(it) },
                                onSaveToDevice = { file ->
                                    pendingExportPath = file.downloadedPath
                                    pendingExportSize = file.size
                                    cloudExportPicker.launch(file.name)
                                },
                                onDelete = { telegramManager.deleteCloudFile(it) }
                            )
                            currentRoute == "CloudSearch" -> CloudSearchScreen(
                                state = telegramAuthState.value,
                                folders = CloudFolderStore(context).load(),
                                onBack = {
                                    if (!restoreOrigin()) cloudSearchOpen = false
                                },
                                onDownload = { telegramManager.downloadCloudFile(it) }
                            )
                            currentRoute == "Library:Photos & videos" -> GalleryScreen(
                                onBack = { if (!restoreOrigin()) libraryPage = null }
                            )
                            currentRoute == "Library:Music" -> MusicScreen(
                                controller = musicController,
                                onBack = { if (!restoreOrigin()) libraryPage = null },
                                onOpenNowPlaying = { nowPlayingOpen = true }
                            )
                            currentRoute == "Library:People" -> PeopleScreen(
                                onBack = { if (!restoreOrigin()) libraryPage = null }
                            )
                            currentRoute == "Library:Starred" -> StarredScreen(
                                onBack = { if (!restoreOrigin()) libraryPage = null }
                            )
                            else -> when (Tab.valueOf(currentRoute)) {
                                    Tab.Home -> Box(
                                        Modifier.fillMaxSize().then(
                                            if (!homeEntered) Modifier.riseIn(0) else Modifier
                                        )
                                    ) {
                                        LaunchedEffect(Unit) {
                                            delay(1300)
                                            homeEntered = true
                                        }
                                        CloudFoldersScreen(
                                        telegramConnected = telegramConnected,
                                        accountName = telegramAuthState.value.displayName,
                                        cloudFileCount = telegramAuthState.value.cloudFiles.size,
                                        rootUri = rootUri,
                                        onConnectTelegram = { selectTab(Tab.Telegram) },
                                        onChooseLocalFolder = { folderPicker.launch(rootUri) },
                                        onOpenLibrary = { libraryPage = it },
                                        onOpenSettings = { settingsOpen = true },
                                        onSearch = { selectTab(Tab.Search) },
                                        onUpload = { folder ->
                                            uploadTargetChat = null
                                            uploadTargetFolder = folder
                                            if (telegramConnected) cloudUploadPicker.launch(arrayOf("*/*"))
                                            else selectTab(Tab.Telegram)
                                        },
                                        onOpenOverview = {
                                            pushOrigin()
                                            selected = Tab.Telegram
                                            overviewOpen = true
                                        },
                                        onRefresh = { telegramManager.refreshSavedMessages() },
                                        vaultOpenSignal = vaultSignal,
                                        onVaultClosed = {
                                            if (vaultFromSettings) {
                                                vaultFromSettings = false
                                                settingsOpen = true
                                            }
                                        }
                                        )
                                    }
                                    Tab.Files -> LocalFilesScreen(
                                        uiState = filesUiState,
                                        listState = filesListState,
                                        gridState = filesGridState,
                                        scrollTopSignal = scrollTopSignals[Tab.Files] ?: 0,
                                        folderStack = folderStack,
                                        hasFolder = rootUri != null,
                                        error = storageError,
                                        onChooseFolder = { folderPicker.launch(rootUri) },
                                        onNavigate = { index ->
                                            folderStack = folderStack.take(index + 1)
                                        },
                                        onOpen = { doc, siblings -> openDocument(doc, siblings) },
                                        onUploadSelected = { documents ->
                                            uploadScope.launch {
                                                val prepared = mutableListOf<Pair<String, String>>()
                                                for (document in documents) {
                                                    try {
                                                        val name = document.name ?: "upload"
                                                        val copy = withContext(Dispatchers.IO) {
                                                            val dir = File(
                                                                context.filesDir,
                                                                "cloud_uploads/" + java.util.UUID.randomUUID()
                                                            ).apply { mkdirs() }
                                                            val dest = File(dir, name)
                                                            context.contentResolver.openInputStream(document.uri)
                                                                ?.use { input ->
                                                                    dest.outputStream().use { input.copyTo(it) }
                                                                } ?: throw IllegalStateException("Could not read $name.")
                                                            dest
                                                        }
                                                        prepared += copy.absolutePath to name
                                                    } catch (_: Exception) { }
                                                }
                                                if (prepared.isNotEmpty()) startCloudUpload(prepared)
                                                else Toast.makeText(
                                                    context, "Could not read the selected files.",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    )
                                    Tab.Telegram -> if (telegramConnected && !otpSuccessHold) {
                                        SavedMessagesScreen(
                                            scrollState = cloudScrollState,
                                            scrollTopSignal = scrollTopSignals[Tab.Telegram] ?: 0,
                                            originalQuality = appSettings.originalQuality,
                                            onBackHome = { goBackToTab(Tab.Home) },
                                            onOpenOverview = {
                                                pushOrigin()
                                                overviewOpen = true
                                            },
                                            state = telegramAuthState.value,
                                            onUpload = { folder, chat ->
                                                uploadTargetFolder = folder
                                                uploadTargetChat = chat
                                                cloudUploadPicker.launch(arrayOf("*/*"))
                                            },
                                            onRefresh = { telegramManager.refreshSavedMessages() },
                                            onDownload = { telegramManager.downloadCloudFile(it) },
                                            onSaveToDevice = { file ->
                                                pendingExportPath = file.downloadedPath
                                                pendingExportSize = file.size
                                                cloudExportPicker.launch(file.name)
                                            },
                                            onDisconnect = {
                                                telegramManager.logout()
                                                loginCode = ""
                                                twoStepPassword = ""
                                            },
                                            onOpenCloudSearch = {
                                                pushOrigin()
                                                cloudSearchOpen = true
                                            },
                                            onOpenCloudGallery = {
                                                pushOrigin()
                                                cloudGalleryOpen = true
                                            },
                                            onOpenMusic = {
                                                // UI file: music belongs to
                                                // the Home section, Back
                                                // returns to the cloud.
                                                pushOrigin()
                                                selected = Tab.Home
                                                libraryPage = "Music"
                                            }
                                        )
                                    } else ConnectTelegramScreen(
                                        phoneEntryState = connectPhoneEntryState,
                                        logoBitmap = logoBitmap,
                                        scrollState = connectScrollState,
                                        otpVerified = otpSuccessHold,
                                        apiConfigured = apiConfigured,
                                        countryCode = countryCode,
                                        countryFlag = countryFlag,
                                        onCountrySelected = { flag, code ->
                                            countryFlag = flag
                                            countryCode = code
                                        },
                                        phone = phone,
                                        onPhoneChange = { phone = it.filter(Char::isDigit).take(15) },
                                        authState = telegramAuthState.value,
                                        loginCode = loginCode,
                                        onLoginCodeChange = { loginCode = it.filter(Char::isDigit).take(6) },
                                        twoStepPassword = twoStepPassword,
                                        onTwoStepPasswordChange = { twoStepPassword = it },
                                        onStartLogin = { startTelegramLogin() },
                                        onBackToPhone = {
                                            telegramManager.logout()
                                            loginCode = ""
                                            twoStepPassword = ""
                                            connectPhoneEntryState.value = true
                                        },
                                        onRestartLogin = {
                                            telegramManager.logout()
                                            loginCode = ""
                                            twoStepPassword = ""
                                            restartLoginPending = true
                                        },
                                        onSubmitCode = { telegramManager.submitCode(loginCode) },
                                        onSubmitPassword = { telegramManager.submitPassword(twoStepPassword) },
                                        onLogout = {
                                            telegramManager.logout()
                                            loginCode = ""
                                            twoStepPassword = ""
                                        },
                                        onBack = { goBackToTab(Tab.Home) }
                                    )
                                    Tab.Search -> SearchFilesScreen(
                                        uiState = searchUiState,
                                        listState = searchListState,
                                        scrollTopSignal = scrollTopSignals[Tab.Search] ?: 0,
                                        onBack = { goBackToTab(Tab.Home) },
                                        rootUri = rootUri,
                                        cloudState = telegramAuthState.value,
                                        telegramConnected = telegramConnected,
                                        onChooseFolder = { folderPicker.launch(rootUri) },
                                        onOpen = { doc, siblings -> openDocument(doc, siblings) },
                                        onOpenCloudFile = { file, siblings ->
                                            val kind = fileKindOf(file.name, false)
                                            val downloaded = siblings.filter {
                                                fileKindOf(it.name, false) == kind &&
                                                    it.downloadedPath.isNotBlank() &&
                                                    File(it.downloadedPath).isFile
                                            }
                                            if ((kind == FileKind.Images ||
                                                    kind == FileKind.Videos) &&
                                                downloaded.any { it.messageId == file.messageId }
                                            ) {
                                                mediaViewer = MediaViewerState(
                                                    items = downloaded.map {
                                                        ViewerMediaItem(
                                                            Uri.fromFile(File(it.downloadedPath)),
                                                            it.name, it.size
                                                        )
                                                    },
                                                    index = downloaded.indexOfFirst {
                                                        it.messageId == file.messageId
                                                    }.coerceAtLeast(0),
                                                    isVideo = kind == FileKind.Videos
                                                )
                                            } else {
                                                pushOrigin()
                                                selected = Tab.Telegram
                                                cloudSearchOpen = true
                                            }
                                        }
                                    )
                                    Tab.Tools -> ToolsScreen(
                                        animationsEnabled = animationsEnabled,
                                        rootUri = rootUri,
                                        onChooseFolder = { folderPicker.launch(rootUri) },
                                        telegramConnected = telegramConnected,
                                        onConnectTelegram = { selectTab(Tab.Telegram) }
                                    )
                                }
                            }
                        }
                    }
                }
                // UI file NO_NAV screens hide the bottom nav: code and
                // twofa here, viewer/docviewer via the media viewer and
                // TcOverlayBack(hideNav = true) registrations (vault,
                // PIN, gallery/cloud viewers); onboarding and now
                // playing are separate branches above. Keyboard open
                // also slides it away instead of riding above the IME.
                val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                val authStage = telegramAuthState.value.stage
                val noNavAuth = selected == Tab.Telegram && !telegramConnected &&
                    (otpSuccessHold ||
                        authStage == TelegramAuthUiState.Stage.WAITING_FOR_CODE ||
                        authStage == TelegramAuthUiState.Stage.CHECKING_CODE ||
                        authStage == TelegramAuthUiState.Stage.WAITING_FOR_PASSWORD ||
                        authStage == TelegramAuthUiState.Stage.CHECKING_PASSWORD)
                val hideNav = imeVisible || noNavAuth || mediaViewer != null ||
                    tcBackStack.navHiddenCount > 0
                AnimatedVisibility(
                    visible = !hideNav,
                    enter = if (animationsEnabled) {
                        slideInVertically(tween(380, easing = TcScreenEase)) { it } +
                            fadeIn(tween(300))
                    } else fadeIn(tween(0)),
                    exit = if (animationsEnabled) {
                        slideOutVertically(tween(380, easing = TcScreenEase)) { it } +
                            fadeOut(tween(300))
                    } else fadeOut(tween(0)),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    Column(
                        Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val activeUpload = uploadUi
                        if (activeUpload != null && uploadDialogHidden &&
                            activeUpload.phase != UploadUiPhase.Done &&
                            activeUpload.phase != UploadUiPhase.Failed
                        ) {
                            Row(
                                Modifier.fillMaxWidth().clip(CircleShape)
                                    .background(TcSelectedNow)
                                    .pressScaleClick(onClick = { uploadDialogHidden = false })
                                    .padding(horizontal = 18.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.CloudUpload, null, tint = TcSelectedFgNow,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    if (activeUpload.total > 1) {
                                        "Uploading ${activeUpload.index + 1} of ${activeUpload.total}"
                                    } else "Uploading ${activeUpload.fileName}",
                                    color = TcSelectedFgNow, fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (activeUpload.percent in 0..100) {
                                    Text(
                                        "${activeUpload.percent}%",
                                        color = TcSelectedFgNow, fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        if (musicController.current != null) {
                            MiniPlayer(
                                controller = musicController,
                                onOpen = { nowPlayingOpen = true }
                            )
                        }
                        TcFloatingBottomNav(
                            items = listOf(
                                TcNavItem("Home", Icons.Default.Home),
                                TcNavItem("Files", Icons.Default.Folder),
                                TcNavItem(
                                    "Telegram", Icons.Default.Send,
                                    showDot = telegramConnected, isCentre = true
                                ),
                                TcNavItem("Search", Icons.Default.Search),
                                TcNavItem("Tools", Icons.Default.GridView)
                            ),
                            selectedIndex = selected.ordinal,
                            onSelect = { selectTab(Tab.entries[it]) },
                            // tg-icons mode on telegram/phone screens.
                            iconsOnly = selected == Tab.Telegram && !telegramConnected
                        )
                    }
                }
            }
            val viewer = mediaViewer
            if (viewer != null) {
                val item = viewer.items[viewer.index.coerceIn(0, viewer.items.lastIndex)]
                if (viewer.isVideo) {
                    VideoViewerScreen(
                        item = item,
                        index = viewer.index,
                        total = viewer.items.size,
                        fileInfo = PlayerFileInfo(
                            name = item.name,
                            sizeText = if (item.sizeBytes > 0) tcFormatSize(item.sizeBytes) else "",
                            location = ""
                        ),
                        onClose = { mediaViewer = null },
                        onPrevious = if (viewer.index > 0) {
                            { mediaViewer = viewer.copy(index = viewer.index - 1) }
                        } else null,
                        onNext = if (viewer.index < viewer.items.lastIndex) {
                            { mediaViewer = viewer.copy(index = viewer.index + 1) }
                        } else null
                    )
                } else {
                    PhotoViewerScreen(
                        items = viewer.items,
                        initialIndex = viewer.index,
                        onClose = { mediaViewer = null }
                    )
                }
            }
            if (showResponsibility) {
                TcResponsibilityDialog {
                    appSettings.responsibilityShown = true
                    showResponsibility = false
                }
            }
            val currentUpload = uploadUi
            if (currentUpload != null && !uploadDialogHidden) {
                UploadCloudDialog(
                    logoBitmap = logoBitmap,
                    state = currentUpload,
                    animationsEnabled = animationsEnabled,
                    onHide = { uploadDialogHidden = true },
                    onClose = { uploadUi = null; uploadRetryItems = emptyList() },
                    onRetry = {
                        val retry = uploadRetryItems
                        if (retry.isNotEmpty()) startCloudUpload(retry)
                        else {
                            uploadUi = null
                            cloudUploadPicker.launch(arrayOf("*/*"))
                        }
                    }
                )
            }
            if (showSplash) {
                TcSplashScreen(
                    logoBitmap = logoBitmap,
                    animationsEnabled = animationsEnabled
                ) { showSplash = false }
            }
        }
        }
        }
    }
}

/**
 * Responsibility dialog, UI file exact: glass-strong radius 27,
 * padding 21, pale amber icon circle 58 with shield 30, title 21/800,
 * four green-check bullets, black pill "I understand". Shown over the
 * cloud after login; scrim/Escape/back close it like the UI file.
 */
@Composable
private fun TcResponsibilityDialog(onDismiss: () -> Unit) {
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        TcWindowBackdropBlur()
        AnimatedVisibility(
            visible = appeared,
            enter = fadeIn(tween(360, easing = TcSpringEase)) +
                scaleIn(tween(360, easing = TcSpringEase), initialScale = 0.92f),
            exit = fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.95f)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                    .clip(RoundedCornerShape(27.dp)).background(TcSheetNow)
                    .border(1.dp, Color.White.copy(alpha = 0.65f), RoundedCornerShape(27.dp))
                    .padding(21.dp)
            ) {
                Box(
                    Modifier.size(58.dp).clip(CircleShape)
                        .background(Color(0xFFFDF3E3)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Shield, null, tint = Color(0xFFA86A08),
                        modifier = Modifier.size(30.dp)
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    "Your Telegram account, your responsibility",
                    fontSize = 21.sp, fontWeight = FontWeight.ExtraBold,
                    color = TcInkNow, lineHeight = 26.sp
                )
                Spacer(Modifier.height(8.dp))
                listOf(
                    "Keep your account secure, turn on two-step verification.",
                    "Follow Telegram's terms of service.",
                    "Stay active, Telegram may delete inactive accounts.",
                    "If the account is lost, the files in it are lost too."
                ).forEach { bullet ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            Icons.Default.Check, null, tint = TcGreen,
                            modifier = Modifier.size(18.dp).padding(top = 2.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            bullet, fontSize = 15.5.sp, lineHeight = 21.sp,
                            color = if (isSystemInDarkTheme()) TcInkNow else Color(0xFF333D49)
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
                TcBlackPill(
                    text = "I understand",
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

// ---------------- Files browser ----------------

private enum class SortMode { Name, Date, Size, Type }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun LocalFilesScreen(
    uiState: FilesUiState,
    listState: LazyListState,
    gridState: LazyGridState,
    scrollTopSignal: Int,
    folderStack: List<DocumentFile>,
    hasFolder: Boolean,
    error: String?,
    onChooseFolder: () -> Unit,
    onNavigate: (Int) -> Unit,
    onOpen: (DocumentFile, List<DocumentFile>) -> Unit,
    onUploadSelected: (List<DocumentFile>) -> Unit
) {
    val context = LocalContext.current
    val toolPrefs = remember { context.getSharedPreferences("telecloud_tool_settings", Context.MODE_PRIVATE) }
    var gridView by uiState::gridView
    var sortMode by uiState::sortMode
    var sortAscending by uiState::sortAscending
    var foldersFirst by uiState::foldersFirst
    var showSortSheet by remember { mutableStateOf(false) }
    var searching by uiState::searching
    var query by uiState::query
    var showHidden by remember { mutableStateOf(toolPrefs.getBoolean("show_hidden_browser", false)) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var selectedUris by uiState::selectedUris
    val sheetScope = rememberCoroutineScope()
    val current = folderStack.lastOrNull()
    LaunchedEffect(scrollTopSignal) {
        if (scrollTopSignal > 0) {
            if (gridView) gridState.animateScrollToItem(0)
            else listState.animateScrollToItem(0)
        }
    }
    LaunchedEffect(current?.uri) { selectedUris = emptySet() }
    // Back closes folder search first, then selection, before the
    // folder stack or tab history is touched.
    TcOverlayBack(enabled = searching) {
        searching = false
        query = ""
    }
    TcOverlayBack(enabled = selectedUris.isNotEmpty()) {
        selectedUris = emptySet()
    }

    var documents by remember { mutableStateOf<List<DocumentFile>?>(null) }
    LaunchedEffect(current?.uri, refreshKey) {
        documents = if (current == null) emptyList() else withContext(Dispatchers.IO) {
            try { current.listFiles().toList() } catch (_: Exception) { emptyList() }
        }
    }

    val showExtensions = remember { toolPrefs.getBoolean("show_extensions", true) }
    fun displayName(doc: DocumentFile): String {
        val name = doc.name ?: "Unnamed"
        return if (showExtensions || doc.isDirectory) name
        else name.substringBeforeLast('.', name)
    }

    val visible = documents.orEmpty()
        .filter { showHidden || !(it.name?.startsWith(".") ?: false) }
        .filter { query.isBlank() || (it.name?.contains(query, true) ?: false) }
        .let { list ->
            val comparator = when (sortMode) {
                SortMode.Name -> compareBy<DocumentFile> { it.name?.lowercase().orEmpty() }
                SortMode.Date -> compareBy<DocumentFile> { it.lastModified() }
                SortMode.Size -> compareBy<DocumentFile> { it.length() }
                SortMode.Type -> compareBy<DocumentFile> {
                    it.name?.substringAfterLast('.', "")?.lowercase().orEmpty()
                }
            }
            val sorted = if (sortAscending) list.sortedWith(comparator)
            else list.sortedWith(comparator.reversed())
            if (foldersFirst) sorted.sortedByDescending { it.isDirectory } else sorted
        }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 112.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (folderStack.size > 1) {
                BlackCircleButton(
                    Icons.Default.ArrowBack, "Back",
                    { onNavigate(folderStack.size - 2) }, size = 40
                )
                Spacer(Modifier.width(10.dp))
            }
            HandHeading(
                if (folderStack.size <= 1) "Internal Storage"
                else current?.name ?: "Folder",
                modifier = Modifier.weight(1f),
                size = 25
            )
            BlackCircleButton(
                Icons.Default.Search, "Search in folder",
                {
                    searching = !searching
                    if (!searching) query = ""
                },
                size = 40
            )
            Spacer(Modifier.width(10.dp))
            BlackCircleButton(Icons.Default.Sort, "Sort", { showSortSheet = true }, size = 40)
            Spacer(Modifier.width(10.dp))
            BlackCircleButton(
                if (gridView) Icons.Default.ViewList else Icons.Default.GridView,
                if (gridView) "List view" else "Grid view",
                { gridView = !gridView },
                size = 40
            )
        }
        if (folderStack.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(start = 2.dp, bottom = 15.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                folderStack.forEachIndexed { index, folder ->
                    if (index > 0) {
                        Text("›", color = TcMutedNow, fontSize = 16.5.sp)
                    }
                    Text(
                        if (index == 0) "Internal Storage" else folder.name ?: "Folder",
                        color = if (index == folderStack.lastIndex) TcInkNow else TcMutedNow,
                        fontWeight = if (index == folderStack.lastIndex) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 16.5.sp,
                        modifier = Modifier.clickable { onNavigate(index) }
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = searching,
            enter = fadeIn(tween(300, easing = TcScreenEase)) +
                slideInVertically(tween(300, easing = TcScreenEase)) { it / 3 },
            exit = fadeOut(tween(180))
        ) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 14.dp).height(48.dp)
                    .clip(CircleShape).background(TcCardNow)
                    .padding(start = 17.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Search, null, tint = TcFaintNow,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                BasicTextField(
                    value = query, onValueChange = { query = it },
                    modifier = Modifier.weight(1f), singleLine = true,
                    textStyle = TextStyle(color = TcInkNow, fontSize = 16.sp),
                    cursorBrush = SolidColor(TcInkNow),
                    decorationBox = { inner ->
                        if (query.isEmpty()) {
                            Text(
                                "Search in this folder", color = TcFaintNow,
                                fontSize = 16.sp
                            )
                        }
                        inner()
                    }
                )
            }
        }
        if (selectedUris.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "${selectedUris.size} selected", fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { selectedUris = emptySet() }) { Text("Cancel") }
                Box(
                    Modifier.height(48.dp).clip(CircleShape).background(TcSelectedNow)
                        .pressScaleClick(onClick = {
                            val docs = visible.filter { it.uri.toString() in selectedUris }
                            selectedUris = emptySet()
                            onUploadSelected(docs)
                        }).padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.CloudUpload, null, tint = TcSelectedFgNow,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Upload ${selectedUris.size} to cloud", color = TcSelectedFgNow,
                            fontWeight = FontWeight.SemiBold, fontSize = 14.sp
                        )
                    }
                }
            }
        }
        if (error != null) {
            Text(error, color = Color(0xFFB3261E), fontSize = 14.sp, modifier = Modifier.padding(bottom = 10.dp))
        }
        when {
            !hasFolder -> {
                EmptyState(
                    Icons.Default.FolderOpen, "Choose a folder to get started",
                    "Pick a folder on this device and TeleCloud will browse it here."
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Button(
                        onClick = onChooseFolder, shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                    ) { Text("Choose folder", color = TcSelectedFgNow) }
                }
            }
            documents == null -> LoadingState("Loading files…")
            visible.isEmpty() -> EmptyState(
                Icons.Default.FolderOpen,
                "No matches here",
                "Try a different name in this folder."
            )
            gridView -> LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(visible, key = { it.uri.toString() }) { doc ->
                    val isSelected = doc.uri.toString() in selectedUris
                    Column(
                        Modifier.clip(RoundedCornerShape(22.dp))
                            .background(TcCardNow.copy(alpha = 0.75f))
                            .then(
                                if (isSelected) Modifier.border(2.dp, TcInkNow, RoundedCornerShape(22.dp))
                                else Modifier
                            )
                            .combinedClickable(
                                onClick = {
                                    if (selectedUris.isNotEmpty() && !doc.isDirectory) {
                                        selectedUris = if (isSelected) {
                                            selectedUris - doc.uri.toString()
                                        } else selectedUris + doc.uri.toString()
                                    } else onOpen(doc, visible)
                                },
                                onLongClick = {
                                    if (!doc.isDirectory) {
                                        selectedUris = if (isSelected) {
                                            selectedUris - doc.uri.toString()
                                        } else selectedUris + doc.uri.toString()
                                    }
                                }
                            ).padding(start = 8.dp, end = 8.dp, top = 20.dp, bottom = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            if (doc.isDirectory) Icons.Default.Folder
                            else fileKindIcon(fileKindOf(doc.name, false), doc.name),
                            null,
                            tint = if (doc.isDirectory) TcInkNow else fileKindColor(fileKindOf(doc.name, false)),
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(Modifier.height(9.dp))
                        Text(
                            displayName(doc), maxLines = 2, fontSize = 15.sp,
                            lineHeight = 17.sp,
                            textAlign = TextAlign.Center, fontWeight = FontWeight.Bold
                        )
                        if (!doc.isDirectory) {
                            Text(
                                tcFormatSize(doc.length()), maxLines = 1,
                                fontSize = 12.5.sp, color = TcMutedNow,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
            else -> LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(visible, key = { it.uri.toString() }) { doc ->
                    val dateFormat = remember {
                        SimpleDateFormat("d MMM yyyy", Locale.US)
                    }
                    val isSelected = doc.uri.toString() in selectedUris
                    WhiteCard(
                        Modifier.fillMaxWidth().then(
                            if (isSelected) Modifier.border(2.dp, TcInkNow, RoundedCornerShape(24.dp))
                            else Modifier
                        ).combinedClickable(
                            onClick = {
                                if (selectedUris.isNotEmpty() && !doc.isDirectory) {
                                    selectedUris = if (isSelected) {
                                        selectedUris - doc.uri.toString()
                                    } else selectedUris + doc.uri.toString()
                                } else onOpen(doc, visible)
                            },
                            onLongClick = {
                                if (!doc.isDirectory) {
                                    selectedUris = if (isSelected) {
                                        selectedUris - doc.uri.toString()
                                    } else selectedUris + doc.uri.toString()
                                }
                            }
                        ),
                        radius = 24.dp
                    ) {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (doc.isDirectory) {
                                Box(
                                    Modifier.size(42.dp).clip(RoundedCornerShape(14.dp))
                                        .background(TcSegmentTrackNow),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Folder, null, tint = TcInkNow, modifier = Modifier.size(24.dp))
                                }
                            } else {
                                FileTypeBadge(doc.name, false)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    displayName(doc), fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    if (doc.isDirectory) {
                                        val modified = doc.lastModified()
                                        if (modified > 0) dateFormat.format(Date(modified)) else "Folder"
                                    } else {
                                        fileKindOf(doc.name, false).label + " · " +
                                            tcFormatSize(doc.length()) + " · " +
                                            dateFormat.format(Date(doc.lastModified()))
                                    },
                                    color = TcMutedNow, fontSize = 12.5.sp, maxLines = 1
                                )
                            }
                            if (isSelected) {
                                Box(
                                    Modifier.size(28.dp).clip(CircleShape).background(TcSelectedNow),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.Check, "Selected", tint = TcSelectedFgNow,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            } else {
                                Box(
                                    Modifier.size(36.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.MoreVert, null,
                                        tint = TcFaintNow,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSortSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSortSheet = false },
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
            containerColor = TcSheetNow,
            scrimColor = Color.Black.copy(alpha = 0.45f),
            dragHandle = {
                Box(
                    Modifier.padding(top = 14.dp, bottom = 22.dp)
                        .width(34.dp).height(4.dp).clip(CircleShape)
                        .background(Color(0xFF9AA7B5))
                )
            }
        ) {
            TcWindowBackdropBlur()
            Column(Modifier.padding(horizontal = 22.dp).padding(bottom = 24.dp)) {
                Text("Sort by", fontWeight = FontWeight.ExtraBold, fontSize = 19.sp)
                Spacer(Modifier.height(6.dp))
                listOf(
                    SortMode.Name to "Name",
                    SortMode.Date to "Date modified",
                    SortMode.Size to "Size",
                    SortMode.Type to "Type"
                ).forEach { (mode, label) ->
                    // UI file defaults: Name up, Date down, Size down,
                    // Type up. Tapping the active key reverses it; a
                    // new key starts at its default direction. The
                    // direction glyph shows on every row.
                    val defaultAscending = mode == SortMode.Name || mode == SortMode.Type
                    val rowAscending = if (sortMode == mode) sortAscending else defaultAscending
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                            val reversed = sortMode == mode
                            if (reversed) sortAscending = !sortAscending
                            else {
                                sortMode = mode
                                sortAscending = defaultAscending
                            }
                            Toast.makeText(
                                context,
                                "Sorted by " + label + if (reversed) " (reversed)" else "",
                                Toast.LENGTH_SHORT
                            ).show()
                            sheetScope.launch {
                                delay(560)
                                showSortSheet = false
                            }
                        }.padding(horizontal = 2.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            label, modifier = Modifier.weight(1f), fontSize = 17.sp,
                            fontWeight = if (sortMode == mode) {
                                FontWeight.Bold
                            } else FontWeight.Normal
                        )
                        Icon(
                            if (rowAscending) Icons.Default.ArrowUpward
                            else Icons.Default.ArrowDownward,
                            null,
                            tint = if (sortMode == mode) TcInkNow else TcFaintNow,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                HorizontalDivider(color = TcDividerNow)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Show folders first", modifier = Modifier.weight(1f), fontSize = 17.sp)
                    TcSwitch(
                        checked = foldersFirst,
                        onCheckedChange = { foldersFirst = it },
                        width = 58.dp, height = 34.dp, knobSize = 28.dp
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Show hidden files", modifier = Modifier.weight(1f), fontSize = 17.sp)
                    TcSwitch(
                        checked = showHidden,
                        onCheckedChange = {
                            showHidden = it
                            toolPrefs.edit().putBoolean("show_hidden_browser", it).apply()
                        },
                        width = 58.dp, height = 34.dp, knobSize = 28.dp
                    )
                }
                Row(
                    Modifier.fillMaxWidth().clickable {
                        showSortSheet = false; onChooseFolder()
                    }.padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.CreateNewFolder, null, tint = TcInkNow)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        if (hasFolder) "Change folder" else "Choose folder",
                        fontSize = 16.sp
                    )
                }
                Row(
                    Modifier.fillMaxWidth().clickable {
                        showSortSheet = false; refreshKey++
                    }.padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Refresh, null, tint = TcInkNow)
                    Spacer(Modifier.width(12.dp))
                    Text("Refresh", fontSize = 16.sp)
                }
            }
        }
    }
}

// ---------------- Search (device + cloud combined, no scope toggle) ----------------

@Composable
private fun SearchFilesScreen(
    uiState: SearchUiState,
    listState: LazyListState,
    scrollTopSignal: Int,
    onBack: () -> Unit,
    rootUri: Uri?,
    cloudState: TelegramAuthUiState,
    telegramConnected: Boolean,
    onChooseFolder: () -> Unit,
    onOpen: (DocumentFile, List<DocumentFile>) -> Unit,
    onOpenCloudFile: (TelegramCloudFile, List<TelegramCloudFile>) -> Unit
) {
    val context = LocalContext.current
    var query by uiState::query
    var chip by uiState::chip
    var results by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    val chips = listOf("All", "Images", "Videos", "Audio", "Docs", "Apps", "Archives", "Folders")
    LaunchedEffect(scrollTopSignal) {
        if (scrollTopSignal > 0) listState.animateScrollToItem(0)
    }

    LaunchedEffect(rootUri, query, chip) {
        val term = query.trim()
        if (rootUri == null || (term.isBlank() && chip == "All")) {
            results = emptyList()
            scanning = false
        } else {
            scanning = true
            results = withContext(Dispatchers.IO) {
                val found = mutableListOf<DocumentFile>()
                val root = DocumentFile.fromTreeUri(context, rootUri)
                fun walk(folder: DocumentFile, depth: Int) {
                    if (depth > 12 || found.size >= 300) return
                    folder.listFiles().forEach { item ->
                        val name = item.name.orEmpty()
                        val kindMatches = chip == "All" ||
                            fileKindOf(name, item.isDirectory).label == chip
                        val nameMatches = term.isBlank() || name.contains(term, ignoreCase = true)
                        if (kindMatches && nameMatches) found.add(item)
                        if (item.isDirectory && found.size < 300) walk(item, depth + 1)
                    }
                }
                if (root != null) walk(root, 0)
                found
            }
            scanning = false
        }
    }

    // Cloud results join the same list, filtered by the same chip.
    val cloudResults = if (!telegramConnected) emptyList()
    else cloudState.cloudFiles.filter { file ->
        (query.isBlank() || file.name.contains(query, true)) &&
            (chip == "All" || fileKindOf(file.name, false).label == chip)
    }
    val idle = query.isBlank() && chip == "All"

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 112.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack, size = 42)
            Row(
                Modifier.weight(1f).height(48.dp)
                    .clip(CircleShape).background(TcCardNow)
                    .padding(start = 17.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Search, null, tint = TcFaintNow,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                BasicTextField(
                    value = query, onValueChange = { query = it },
                    modifier = Modifier.weight(1f), singleLine = true,
                    textStyle = TextStyle(color = TcInkNow, fontSize = 16.sp),
                    cursorBrush = SolidColor(TcInkNow),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    decorationBox = { inner ->
                        if (query.isEmpty()) {
                            Text(
                                "Search files and folders", color = TcFaintNow,
                                fontSize = 16.sp, maxLines = 1
                            )
                        }
                        inner()
                    }
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(horizontal = 2.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            chips.forEach { label -> PillChip(label, chip == label) { chip = label } }
        }
        Spacer(Modifier.height(10.dp))
        when {
            idle -> EmptyState(
                Icons.Default.Search, "Search your files",
                if (telegramConnected) {
                    "Files, photos, music and folders on this device and in your Telegram cloud."
                } else {
                    "Files, photos, music and folders on this device. Connect Telegram to search your cloud too."
                }
            )
            scanning && results.isEmpty() && cloudResults.isEmpty() ->
                LoadingState("Searching your files…")
            results.isEmpty() && cloudResults.isEmpty() -> {
                EmptyState(
                    Icons.Default.Search, "No results found",
                    if (telegramConnected) {
                        "Files, photos, music and folders on this device and in your Telegram cloud."
                    } else {
                        "Files, photos, music and folders on this device. Connect Telegram to search your cloud too."
                    }
                )
                if (rootUri == null) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Button(
                            onClick = onChooseFolder, shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                        ) { Text("Choose a device folder", color = TcSelectedFgNow) }
                    }
                }
            }
            else -> LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                // UI file: device and cloud results in one interleaved
                // list, meta names the source, no group headers.
                val merged = (
                    results.map { SearchHit.Device(it) } +
                        cloudResults.map { SearchHit.Cloud(it) }
                    ).sortedBy { it.sortName }
                items(merged, key = { it.key }) { hit ->
                    when (hit) {
                        is SearchHit.Device -> {
                            val item = hit.doc
                            WhiteCard(
                                Modifier.fillMaxWidth().animateItem(),
                                onClick = { onOpen(item, results) },
                                radius = 20.dp
                            ) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FileTypeBadge(item.name, item.isDirectory, size = 50)
                                    Spacer(Modifier.width(13.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            item.name ?: "Unnamed",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 16.5.sp, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            if (item.isDirectory) "Folder"
                                            else fileKindOf(item.name, false).label +
                                                " · " + tcFormatSize(item.length()),
                                            color = TcMutedNow, fontSize = 13.5.sp,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                        is SearchHit.Cloud -> {
                            val file = hit.file
                            WhiteCard(
                                Modifier.fillMaxWidth().animateItem(),
                                onClick = { onOpenCloudFile(file, cloudResults) },
                                radius = 20.dp
                            ) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FileTypeBadge(file.name, false, size = 50)
                                    Spacer(Modifier.width(13.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            file.name,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 16.5.sp, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "Cloud · " +
                                                fileKindOf(file.name, false).label +
                                                " · " + tcFormatSize(file.size),
                                            color = TcMutedNow, fontSize = 13.5.sp,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (rootUri == null) {
                    item(key = "choose-folder") {
                        Box(
                            Modifier.fillMaxWidth().padding(top = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            OutlinedButton(onClick = onChooseFolder, shape = CircleShape) {
                                Text("Choose a device folder to search it too", color = TcInkNow)
                            }
                        }
                    }
                }
            }
        }
    }
}

private sealed interface SearchHit {
    val sortName: String
    val key: String

    data class Device(val doc: DocumentFile) : SearchHit {
        override val sortName: String get() = doc.name?.lowercase().orEmpty()
        override val key: String get() = "d:" + doc.uri.toString()
    }

    data class Cloud(val file: TelegramCloudFile) : SearchHit {
        override val sortName: String get() = file.name.lowercase()
        override val key: String get() = "c:" + file.messageId
    }
}

// ---------------- Telegram connect flow ----------------

private data class Country(val flag: String, val name: String, val dialCode: String)

private val Countries = listOf(
    Country("🇧🇩", "Bangladesh", "+880"), Country("🇮🇳", "India", "+91"),
    Country("🇵🇰", "Pakistan", "+92"), Country("🇸🇦", "Saudi Arabia", "+966"),
    Country("🇦🇪", "United Arab Emirates", "+971"), Country("🇶🇦", "Qatar", "+974"),
    Country("🇰🇼", "Kuwait", "+965"), Country("🇴🇲", "Oman", "+968"),
    Country("🇧🇭", "Bahrain", "+973"), Country("🇺🇸", "United States", "+1"),
    Country("🇬🇧", "United Kingdom", "+44"), Country("🇲🇾", "Malaysia", "+60"),
    Country("🇮🇩", "Indonesia", "+62"), Country("🇳🇵", "Nepal", "+977")
)

@Composable
private fun ConnectTelegramScreen(
    phoneEntryState: androidx.compose.runtime.MutableState<Boolean>,
    logoBitmap: ImageBitmap?,
    scrollState: ScrollState,
    otpVerified: Boolean,
    apiConfigured: Boolean,
    countryCode: String,
    countryFlag: String,
    onCountrySelected: (String, String) -> Unit,
    phone: String,
    onPhoneChange: (String) -> Unit,
    authState: TelegramAuthUiState,
    loginCode: String,
    onLoginCodeChange: (String) -> Unit,
    twoStepPassword: String,
    onTwoStepPasswordChange: (String) -> Unit,
    onStartLogin: () -> Unit,
    onBackToPhone: () -> Unit,
    onRestartLogin: () -> Unit,
    onSubmitCode: () -> Unit,
    onSubmitPassword: () -> Unit,
    onLogout: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var showPhoneEntry by phoneEntryState
    // 2FA Back shows the code screen again while a fresh code is
    // requested (UI file: twofa back goes to code, code back to phone).
    var backToCode by remember { mutableStateOf(false) }
    var showCountryPicker by remember { mutableStateOf(false) }
    var failedCode by remember { mutableStateOf<String?>(null) }
    var submittedCode by remember { mutableStateOf("") }
    var resendLeft by remember { mutableIntStateOf(0) }
    val stage = authState.stage
    val inLoginFlow = stage == TelegramAuthUiState.Stage.WAITING_FOR_CODE ||
        stage == TelegramAuthUiState.Stage.CHECKING_CODE ||
        stage == TelegramAuthUiState.Stage.WAITING_FOR_PASSWORD ||
        stage == TelegramAuthUiState.Stage.CHECKING_PASSWORD ||
        stage == TelegramAuthUiState.Stage.CONNECTING ||
        stage == TelegramAuthUiState.Stage.SENDING_CODE
    val showOtp = otpVerified || failedCode != null || backToCode ||
        stage == TelegramAuthUiState.Stage.WAITING_FOR_CODE ||
        stage == TelegramAuthUiState.Stage.CHECKING_CODE
    val showTwoFa = !otpVerified && failedCode == null && !backToCode &&
        (stage == TelegramAuthUiState.Stage.WAITING_FOR_PASSWORD ||
            stage == TelegramAuthUiState.Stage.CHECKING_PASSWORD)

    var previousStage by remember { mutableStateOf(stage) }
    LaunchedEffect(stage) {
        if (previousStage == TelegramAuthUiState.Stage.CHECKING_CODE &&
            stage == TelegramAuthUiState.Stage.ERROR
        ) {
            // Wrong code: stay on the OTP screen, seam opens, code struck.
            failedCode = submittedCode.ifBlank { loginCode }
            onLoginCodeChange("")
        }
        if (stage == TelegramAuthUiState.Stage.WAITING_FOR_CODE &&
            previousStage != TelegramAuthUiState.Stage.WAITING_FOR_CODE &&
            previousStage != TelegramAuthUiState.Stage.CHECKING_CODE
        ) {
            resendLeft = 30
            backToCode = false
        }
        previousStage = stage
    }
    LaunchedEffect(resendLeft) {
        if (resendLeft > 0) {
            delay(1000)
            resendLeft -= 1
        }
    }
    // Sixth digit joins the halves and submits, as in the UI file.
    LaunchedEffect(loginCode, stage) {
        if (loginCode.length == 6 && stage == TelegramAuthUiState.Stage.WAITING_FOR_CODE) {
            delay(800)
            submittedCode = loginCode
            failedCode = null
            onSubmitCode()
        }
    }
    BackHandler(enabled = showPhoneEntry && !inLoginFlow && !showOtp && !showTwoFa) {
        showPhoneEntry = false
    }
    BackHandler(enabled = showOtp || showTwoFa) {
        when {
            showTwoFa -> {
                backToCode = true
                resendLeft = 0
            }
            else -> {
                backToCode = false
                failedCode = null
                onBackToPhone()
            }
        }
    }

    if (!showPhoneEntry && !inLoginFlow && !showOtp && !showTwoFa &&
        stage != TelegramAuthUiState.Stage.AUTHORIZED
    ) {
        // Telegram landing: padding 22 sides / 104 bottom, logo 62,
        // heading 31, features 44px pale circles, pill pinned bottom.
        Column(
            Modifier.fillMaxSize()
                .padding(horizontal = 22.dp).padding(bottom = 104.dp)
        ) {
            Spacer(Modifier.height(24.dp))
            Box(
                Modifier.size(62.dp).clip(CircleShape).background(TcSelectedNow).riseIn(0),
                contentAlignment = Alignment.Center
            ) {
                TeleCloudLogo(Modifier.fillMaxSize(), bitmap = logoBitmap)
            }
            Spacer(Modifier.height(24.dp))
            HandHeading("Your Telegram,\nas a cloud drive.", size = 31, modifier = Modifier.riseIn(60))
            Spacer(Modifier.height(11.dp))
            Text(
                "Sign in once. Your files live in your own Telegram account. TeleCloud keeps the folders.",
                color = TcMutedNow, fontSize = 15.sp, lineHeight = 22.sp,
                modifier = Modifier.riseIn(120)
            )
            Spacer(Modifier.height(24.dp))
            val benefits = listOf(
                Triple(Icons.Default.Lock, "Private", "Only you can see your files"),
                Triple(Icons.Default.Devices, "Everywhere", "Phone, web, Mac and iPhone"),
                Triple(Icons.Default.Cloud, "Free", "Uses the storage Telegram gives you")
            )
            Column(Modifier.riseIn(180)) {
                benefits.forEach { (icon, title, subtitle) ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(44.dp).clip(CircleShape).background(TcCardNow)
                                .border(1.dp, TcInkNow.copy(alpha = 0.1f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) { Icon(icon, null, tint = TcInkNow, modifier = Modifier.size(23.dp)) }
                        Spacer(Modifier.width(14.dp))
                        Column {
                            Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text(subtitle, color = TcMutedNow, fontSize = 13.5.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.height(36.dp))
            TcActionPill(
                text = "Connect Telegram",
                onClick = { showPhoneEntry = true },
                modifier = Modifier.fillMaxWidth().riseIn(240),
                badgeIcon = Icons.Default.Send
            )
            if (!apiConfigured) {
                Spacer(Modifier.height(14.dp))
                Text(
                    "Telegram login is unavailable because this app build has no API configuration. Please contact the app developer.",
                    color = Color(0xFFB3261E), fontSize = 13.sp, lineHeight = 19.sp
                )
            }
        }
        return
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(scrollState).imePadding()
            .padding(horizontal = 22.dp).padding(bottom = 128.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showTwoFa) {
                // UI file: white circle back, twofa returns to code.
                TcWhiteCircleButton(Icons.Default.ChevronLeft, "Back", {
                    backToCode = true
                    resendLeft = 0
                }, size = 42)
            } else if (showOtp) {
                // UI file: white circle back, code returns to phone.
                TcWhiteCircleButton(Icons.Default.ChevronLeft, "Back", {
                    backToCode = false
                    failedCode = null
                    onBackToPhone()
                }, size = 42)
            } else {
                Box(
                    Modifier.offset(x = (-8).dp).size(42.dp)
                        .pressScaleClick(onClick = {
                            if (inLoginFlow) onBack() else showPhoneEntry = false
                        }),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.ArrowBack, "Back", tint = TcInkNow,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        when {
            showOtp -> {
                val checking = stage == TelegramAuthUiState.Stage.CHECKING_CODE && !otpVerified
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        Modifier.size(68.dp).clip(RoundedCornerShape(21.dp))
                            .background(if (isSystemInDarkTheme()) Color(0xFF24344A) else Color(0xFFEEF1F5)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.ChatBubble, null, tint = TcInkNow,
                            modifier = Modifier.size(38.dp)
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    HandHeading("Enter the code", size = 32)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Telegram sent a 6-digit login code to your Telegram app. Type it here to finish connecting.",
                        color = TcMutedNow, fontSize = 15.sp, lineHeight = 22.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 340.dp)
                    )
                    Spacer(Modifier.height(18.dp))
                    Text(
                        "Login code", color = TcMutedNow, fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                    TwofoldOtpField(
                        code = if (otpVerified) submittedCode.ifBlank { loginCode } else loginCode,
                        onCodeChange = {
                            if (failedCode != null) failedCode = null
                            onLoginCodeChange(it)
                        },
                        checking = checking,
                        verified = otpVerified,
                        failed = failedCode != null,
                        onSubmit = {
                            if (loginCode.length == 6) {
                                submittedCode = loginCode
                                failedCode = null
                                onSubmitCode()
                            }
                        }
                    )
                    Box(Modifier.heightIn(min = 24.dp), contentAlignment = Alignment.Center) {
                        when {
                            failedCode != null -> Text(
                                text = androidx.compose.ui.text.buildAnnotatedString {
                                    append("Wrong code ")
                                    pushStyle(
                                        androidx.compose.ui.text.SpanStyle(
                                            fontWeight = FontWeight.Bold,
                                            textDecoration = TextDecoration.LineThrough,
                                            color = TcInkNow
                                        )
                                    )
                                    append(failedCode!!)
                                    pop()
                                    append(", try again")
                                },
                                color = Color(0xFFCE2C31), fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center
                            )
                            otpVerified -> Text(
                                "Code verified", color = Color(0xFF0D7A4B),
                                fontSize = 15.sp, fontWeight = FontWeight.SemiBold
                            )
                            backToCode -> Text(
                                "Request a new code to continue.",
                                color = TcMutedNow, fontSize = 15.5.sp
                            )
                            checking -> Text(
                                "Checking your code", color = TcMutedNow, fontSize = 15.5.sp
                            )
                        }
                    }
                    Row(
                        Modifier.widthIn(max = 348.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = {
                                val clipboard = context.getSystemService(
                                    android.content.ClipboardManager::class.java
                                )
                                val text = clipboard?.primaryClip
                                    ?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                val digits = text.filter(Char::isDigit).take(6)
                                if (digits.isNotEmpty()) {
                                    failedCode = null
                                    onLoginCodeChange(digits)
                                } else {
                                    Toast.makeText(
                                        context, "No code found on the clipboard.",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            enabled = !checking && !otpVerified
                        ) {
                            Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Paste code", fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                        TextButton(
                            onClick = {
                                failedCode = null
                                resendLeft = 30
                                if (backToCode) onRestartLogin() else onStartLogin()
                            },
                            enabled = resendLeft == 0 && !checking && !otpVerified
                        ) {
                            Text(
                                if (resendLeft > 0) {
                                    "Resend in 0:" + resendLeft.toString().padStart(2, '0')
                                } else "Resend code",
                                fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Did not get it? Check your other Telegram sessions first.",
                        color = TcMutedNow, fontSize = 13.sp, textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(18.dp))
                    SecurityWarning(
                        "Never share this code. ",
                        "Telegram and TeleCloud will never ask for it, anyone who does is trying to take your account."
                    )
                    Spacer(Modifier.height(18.dp))
                    TcBlackPill(
                        text = when {
                            otpVerified -> "Verified"
                            checking -> "Checking…"
                            else -> "Verify"
                        },
                        onClick = {
                            submittedCode = loginCode
                            failedCode = null
                            onSubmitCode()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = loginCode.length == 6 && !checking && !otpVerified &&
                            stage == TelegramAuthUiState.Stage.WAITING_FOR_CODE
                    )
                }
            }
            showTwoFa -> {
                val verifying = stage == TelegramAuthUiState.Stage.CHECKING_PASSWORD
                val dark = isSystemInDarkTheme()
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        Modifier.size(68.dp).clip(RoundedCornerShape(21.dp))
                            .background(if (dark) Color.White else TcInkNow),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Lock, null,
                            tint = if (dark) TcInkNow else Color.White,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    HandHeading("Two-step password", size = 32)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Your Telegram account has a two-step verification password. Enter it to finish signing in.",
                        color = TcMutedNow, fontSize = 15.sp, lineHeight = 22.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 340.dp)
                    )
                    Spacer(Modifier.height(18.dp))
                    OutlinedTextField(
                        value = twoStepPassword,
                        onValueChange = onTwoStepPasswordChange,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        singleLine = true,
                        label = { Text("Password") },
                        placeholder = { Text("Your 2FA password") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = {
                            if (twoStepPassword.isNotBlank() && !verifying) onSubmitPassword()
                        }),
                        shape = RoundedCornerShape(18.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = TcCardNow, unfocusedContainerColor = TcCardNow,
                            focusedBorderColor = TcInkNow.copy(alpha = 0.5f),
                            cursorColor = TcInkNow
                        )
                    )
                    Spacer(Modifier.height(18.dp))
                    SecurityWarning(
                        "Never share your two-step password. ",
                        "Telegram and TeleCloud will never ask for it, type it only here, on your own phone."
                    )
                    Spacer(Modifier.height(18.dp))
                    TcBlackPill(
                        text = "Unlock",
                        onClick = onSubmitPassword,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = twoStepPassword.isNotBlank() && !verifying
                    )
                }
            }
            stage == TelegramAuthUiState.Stage.AUTHORIZED -> {
                Text(
                    "Connected: " + authState.displayName.ifBlank { "Telegram account" },
                    color = TcGreen, fontSize = 16.sp, fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(14.dp))
                OutlinedButton(
                    onClick = onLogout,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = CircleShape
                ) { Text("Disconnect Telegram", color = TcInkNow) }
            }
            else -> {
                val sending = stage == TelegramAuthUiState.Stage.CONNECTING ||
                    stage == TelegramAuthUiState.Stage.SENDING_CODE
                val phoneValid = !sending && apiConfigured &&
                    phone.filter(Char::isDigit).trimStart('0').length >= 7 &&
                    countryCode.filter(Char::isDigit).isNotBlank()
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(Modifier.height(26.dp))
                    TeleCloudLogo(
                        Modifier.size(92.dp), bitmap = logoBitmap, cornerPercent = 30
                    )
                    Spacer(Modifier.height(24.dp))
                    HandHeading("Connect Telegram", size = 23)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Sign in to your own Telegram account. TeleCloud uses your Saved Messages as private cloud storage, your files stay in your account.",
                        color = TcMutedNow, fontSize = 14.5.sp, lineHeight = 22.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 330.dp)
                    )
                    Spacer(Modifier.height(30.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.height(54.dp).clip(RoundedCornerShape(18.dp))
                                .background(TcCardNow)
                                .border(1.dp, TcSkeletonNow, RoundedCornerShape(18.dp))
                                .pressScaleClick(onClick = { showCountryPicker = true })
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(countryFlag, fontSize = 18.sp)
                            Spacer(Modifier.width(7.dp))
                            Text(countryCode, fontSize = 15.sp)
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                Icons.Default.KeyboardArrowDown, null, tint = TcMutedNow,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        // UI file field: 54 high, 1.8px ink border, r18,
                        // floating "Phone number" label on #e8edf2.
                        Box(Modifier.weight(1f)) {
                            Row(
                                Modifier.fillMaxWidth().height(54.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color.White.copy(alpha = 0.45f))
                                    .border(1.8.dp, TcInkNow, RoundedCornerShape(18.dp))
                                    .padding(horizontal = 18.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BasicTextField(
                                    value = phone,
                                    onValueChange = onPhoneChange,
                                    modifier = Modifier.weight(1f), singleLine = true,
                                    textStyle = TextStyle(
                                        color = TcInkNow, fontSize = 15.5.sp
                                    ),
                                    cursorBrush = SolidColor(TcInkNow),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Phone,
                                        imeAction = ImeAction.Done
                                    ),
                                    keyboardActions = KeyboardActions(onDone = {
                                        if (phoneValid) onStartLogin()
                                    }),
                                    decorationBox = { inner ->
                                        if (phone.isEmpty()) {
                                            Text(
                                                "01712 345678", color = TcFaintNow,
                                                fontSize = 15.5.sp
                                            )
                                        }
                                        inner()
                                    }
                                )
                            }
                            Text(
                                "Phone number", color = TcInkNow, fontSize = 13.5.sp,
                                modifier = Modifier.offset(x = 16.dp, y = (-11).dp)
                                    .background(
                                        if (isSystemInDarkTheme()) {
                                            Color(0xFF141C2A)
                                        } else Color(0xFFE8EDF2)
                                    )
                                    .padding(horizontal = 7.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Type your number the normal way, no need to add $countryCode. Telegram will send you a login code.",
                        color = TcMutedNow, fontSize = 13.sp, lineHeight = 19.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 4.dp)
                    )
                    if (!apiConfigured) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Telegram login is unavailable because this app build has no API configuration.",
                            color = Color(0xFFB3261E), fontSize = 13.sp
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    if (sending) {
                        // UI file: spinner only while sending.
                        Box(
                            Modifier.fillMaxWidth().height(56.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(TcSelectedNow),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                color = TcSelectedFgNow,
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.5.dp,
                                trackColor = TcSelectedFgNow.copy(alpha = 0.35f)
                            )
                        }
                    } else {
                        TcBlackPill(
                            text = "Send code",
                            onClick = onStartLogin,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = phoneValid,
                            fontSize = 16.5f, height = 56.dp,
                            cornerRadius = 18.dp
                        )
                    }
                }
            }
        }
        if (authState.message.isNotBlank() && failedCode == null && !otpVerified) {
            Spacer(Modifier.height(14.dp))
            Text(
                authState.message,
                color = if (stage == TelegramAuthUiState.Stage.ERROR) {
                    Color(0xFFB3261E)
                } else TcMutedNow,
                fontSize = 13.sp, lineHeight = 19.sp
            )
        }
    }

    if (showCountryPicker) {
        CountryPickerDialog(
            onDismiss = { showCountryPicker = false },
            onSelected = { flag, code ->
                onCountrySelected(flag, code)
                showCountryPicker = false
            }
        )
    }
}

/** Country picker: left-aligned flag + name, dial code right,
 *  Cancel bottom-right, dialog fade + scale in (340ms). */
@Composable
private fun CountryPickerDialog(
    onDismiss: () -> Unit,
    onSelected: (String, String) -> Unit
) {
    var search by remember { mutableStateOf("") }
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        TcWindowBackdropBlur()
        AnimatedVisibility(
            visible = appeared,
            enter = fadeIn(tween(360, easing = TcSpringEase)) +
                scaleIn(tween(360, easing = TcSpringEase), initialScale = 0.92f),
            exit = fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.95f)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 40.dp)
                    .clip(RoundedCornerShape(30.dp)).background(TcSheetNow)
                    .padding(start = 22.dp, end = 22.dp, top = 24.dp, bottom = 14.dp)
            ) {
                Text(
                    "Choose your country", fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Start
                )
                Spacer(Modifier.height(18.dp))
                Row(
                    Modifier.fillMaxWidth().height(46.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White.copy(alpha = 0.55f))
                        .border(1.5.dp, Color(0xFFC3CEDB), RoundedCornerShape(16.dp))
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BasicTextField(
                        value = search, onValueChange = { search = it },
                        modifier = Modifier.weight(1f), singleLine = true,
                        textStyle = TextStyle(color = TcInkNow, fontSize = 14.5.sp),
                        cursorBrush = SolidColor(TcInkNow),
                        decorationBox = { inner ->
                            if (search.isEmpty()) {
                                Text(
                                    "Search country or code", color = TcFaintNow,
                                    fontSize = 14.5.sp
                                )
                            }
                            inner()
                        }
                    )
                }
                Spacer(Modifier.height(12.dp))
                val filtered = Countries.filter {
                    search.isBlank() || it.name.contains(search, true) ||
                        it.dialCode.contains(search)
                }
                LazyColumn(Modifier.heightIn(max = 560.dp)) {
                    items(filtered, key = { it.name }) { country ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                onSelected(country.flag, country.dialCode)
                            }.padding(start = 8.dp, end = 6.dp, top = 13.dp, bottom = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Text(
                                country.flag, fontSize = 19.sp,
                                modifier = Modifier.width(32.dp), textAlign = TextAlign.Start
                            )
                            Text(
                                country.name, fontSize = 16.sp,
                                color = Color(0xFF4C5766),
                                modifier = Modifier.weight(1f), textAlign = TextAlign.Start
                            )
                            Text(
                                country.dialCode, color = TcMutedNow, fontSize = 15.sp,
                                textAlign = TextAlign.End
                            )
                        }
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End)
                        .padding(top = 8.dp)
                ) { Text("Cancel", fontSize = 16.5.sp, color = TcInkNow) }
            }
        }
    }
}

/** Twofold OTP: two capsule halves around one dash. A half fills with
 *  ink and tips on the dash when it completes; the sixth digit joins
 *  the halves into one bar that winds up while checking; success folds
 *  the bar into a green tick with a ring; failure opens the seam with
 *  a red mark. One real text field sits over the drawing. */
@Composable
private fun TwofoldOtpField(
    code: String,
    onCodeChange: (String) -> Unit,
    checking: Boolean,
    verified: Boolean,
    failed: Boolean,
    onSubmit: () -> Unit
) {
    val dark = isSystemInDarkTheme()
    val animationsEnabled = LocalTcAnimationsEnabled.current
    val ink = if (dark) Color(0xFFEEF3FA) else Color(0xFF12171B)
    val onInk = if (dark) Color(0xFF12171B) else Color.White
    val well = if (dark) Color.White.copy(alpha = 0.09f) else Color.White.copy(alpha = 0.74f)
    val wellRing = if (dark) Color.White.copy(alpha = 0.17f) else Color(0xFF12171B).copy(alpha = 0.09f)
    val okGreen = Color(0xFF16A34A)
    val errRed = Color(0xFFE5484D)
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(380)
        try { focusRequester.requestFocus() } catch (_: Exception) { }
    }

    val leftCount = code.length.coerceAtMost(3)
    val rightCount = (code.length - 3).coerceIn(0, 3)
    val leftInk by animateFloatAsState(
        if (leftCount >= 3) 1f else 0f,
        tween(if (animationsEnabled) 220 else 0, easing = TcEase), label = "otpLeftInk"
    )
    val rightInk by animateFloatAsState(
        if (rightCount >= 3) 1f else 0f,
        tween(if (animationsEnabled) 220 else 0, easing = TcEase), label = "otpRightInk"
    )
    val join by animateFloatAsState(
        if (checking || verified) 1f else 0f,
        tween(if (animationsEnabled) 280 else 0, easing = TcEase), label = "otpJoin"
    )
    val leftTip = remember { Animatable(0f) }
    val rightTip = remember { Animatable(0f) }
    LaunchedEffect(leftCount >= 3) {
        if (leftCount >= 3 && animationsEnabled) {
            leftTip.animateTo(4.5f, tween(160, easing = TcEase))
            leftTip.animateTo(0f, spring(dampingRatio = 0.42f, stiffness = 180f))
        }
    }
    LaunchedEffect(rightCount >= 3) {
        if (rightCount >= 3 && animationsEnabled && !checking) {
            rightTip.animateTo(4.5f, tween(160, easing = TcEase))
            rightTip.animateTo(0f, spring(dampingRatio = 0.42f, stiffness = 180f))
        }
    }
    val wind = remember { Animatable(0f) }
    LaunchedEffect(checking) {
        if (checking && animationsEnabled) {
            var notch = 0
            while (true) {
                notch = (notch % 3) + 1
                wind.animateTo(-notch.toFloat(), tween(210, easing = TcEase))
                delay(140)
                wind.animateTo(0f, tween(200, easing = TcEase))
                delay(120)
            }
        } else wind.snapTo(0f)
    }
    val fold = remember { Animatable(0f) }
    val ring = remember { Animatable(0f) }
    LaunchedEffect(verified) {
        if (verified) {
            if (animationsEnabled) {
                fold.animateTo(1f, tween(980, easing = TcSpringEase))
            } else fold.snapTo(1f)
            ring.animateTo(1f, tween(900, easing = TcEase))
        } else {
            fold.snapTo(0f)
            ring.snapTo(0f)
        }
    }
    val failProgress = remember { Animatable(0f) }
    val shake = remember { Animatable(0f) }
    LaunchedEffect(failed) {
        if (failed && animationsEnabled) {
            launch { failProgress.animateTo(1f, tween(420, easing = TcSpringEase)) }
            shake.animateTo(-9f, tween(65))
            shake.animateTo(8f, tween(70))
            shake.animateTo(-5f, tween(70))
            shake.animateTo(4f, tween(70))
            shake.animateTo(0f, tween(85))
        } else {
            failProgress.snapTo(if (failed) 1f else 0f)
            shake.snapTo(0f)
        }
    }
    val caretAlpha = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        if (animationsEnabled) {
            while (true) {
                caretAlpha.animateTo(0.15f, tween(525))
                caretAlpha.animateTo(1f, tween(525))
            }
        }
    }
    val textMeasurer = rememberTextMeasurer()
    val slotX = listOf(24f, 72f, 120f, 196f, 244f, 292f)

    Box(
        Modifier.widthIn(max = 348.dp).fillMaxWidth().height(120.dp)
            .offset { IntOffset(shake.value.roundToInt(), 0) }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val sx = size.width / 316f
            val sy = size.height / 120f
            val k = minOf(sx, sy)
            fun x(v: Float) = v * sx
            fun y(v: Float) = v * sy
            val hinge = Offset(x(158f), y(60f))
            val apart = 12f * failProgress.value
            val barAlpha = 1f - fold.value

            // Wells
            drawLine(wellRing, Offset(x(28f - apart), y(60f)), Offset(x(116f - apart), y(60f)), 57.5f * k, StrokeCap.Round)
            drawLine(wellRing, Offset(x(200f + apart), y(60f)), Offset(x(288f + apart), y(60f)), 57.5f * k, StrokeCap.Round)
            drawLine(well, Offset(x(28f - apart), y(60f)), Offset(x(116f - apart), y(60f)), 56f * k, StrokeCap.Round)
            drawLine(well, Offset(x(200f + apart), y(60f)), Offset(x(288f + apart), y(60f)), 56f * k, StrokeCap.Round)

            // Ink halves, tipping on the dash hinge
            if (barAlpha > 0f) {
                rotate(leftTip.value + wind.value, hinge) {
                    if (leftInk > 0f) {
                        val inner = 116f + 42f * join - apart
                        val outer = 116f - 88f * leftInk - apart
                        drawLine(
                            ink.copy(alpha = barAlpha),
                            Offset(x(inner), y(60f)), Offset(x(outer), y(60f)),
                            56f * k, StrokeCap.Round
                        )
                    }
                }
                rotate(rightTip.value + wind.value, hinge) {
                    if (rightInk > 0f) {
                        val inner = 200f - 42f * join + apart
                        val outer = 200f + 88f * rightInk + apart
                        drawLine(
                            ink.copy(alpha = barAlpha),
                            Offset(x(inner), y(60f)), Offset(x(outer), y(60f)),
                            56f * k, StrokeCap.Round
                        )
                    }
                }
            }

            // Slot dots and digits
            for (i in 0 until 6) {
                val shift = if (i < 3) -apart else apart
                val digit = code.getOrNull(i)
                if (digit == null) {
                    if (!verified) {
                        drawCircle(
                            ink.copy(alpha = 0.22f), 2.5f * k,
                            Offset(x(slotX[i] + shift), y(60f))
                        )
                    }
                } else if (barAlpha > 0f) {
                    val halfComplete = if (i < 3) leftInk > 0.6f else rightInk > 0.6f
                    val style = TextStyle(
                        color = (if (halfComplete) onInk else ink).copy(alpha = barAlpha),
                        fontSize = 30.sp, fontWeight = FontWeight.SemiBold
                    )
                    val layout = textMeasurer.measure(
                        androidx.compose.ui.text.AnnotatedString(digit.toString()), style
                    )
                    val slideToJoint = fold.value * (158f - slotX[i]) * 0.7f
                    drawText(
                        layout,
                        topLeft = Offset(
                            x(slotX[i] + shift + slideToJoint) - layout.size.width / 2f,
                            y(60f) - layout.size.height / 2f
                        )
                    )
                }
            }

            // Dash, hinge dot, failure mark
            if (join < 1f && !verified) {
                drawLine(
                    if (failed) errRed else ink.copy(alpha = 0.55f),
                    Offset(x(153f), y(60f)), Offset(x(163f), y(60f)),
                    3f * k, StrokeCap.Round, alpha = 1f - join
                )
            }
            if (join > 0f && !verified) {
                drawCircle(ink, 3.2f * k * join, hinge)
            }
            if (failProgress.value > 0f) {
                val bangTop = 60f - 16f * failProgress.value
                drawLine(
                    errRed, Offset(x(158f), y(bangTop)), Offset(x(158f), y(68f)),
                    5f * k, StrokeCap.Round
                )
                drawCircle(errRed, 3.5f * k * failProgress.value, Offset(x(158f), y(79f)))
            }

            // Success fold into a green tick plus ring
            if (fold.value > 0f) {
                val tickPath = Path().apply {
                    moveTo(x(118f), y(64f))
                    lineTo(x(146f), y(90f))
                    lineTo(x(204f), y(32f))
                }
                val measure = PathMeasure()
                measure.setPath(tickPath, false)
                val segment = Path()
                measure.getSegment(0f, measure.length * fold.value.coerceIn(0f, 1f), segment, true)
                drawPath(segment, okGreen, style = Stroke(12.6f * k, cap = StrokeCap.Round))
                drawCircle(okGreen, 5f * k, hinge)
            }
            if (ring.value > 0f && ring.value < 1f) {
                drawCircle(
                    okGreen.copy(alpha = 0.5f * (1f - ring.value)),
                    (34f + 52f * ring.value) * k, hinge,
                    style = Stroke(2f * k)
                )
            }

            // Caret chip riding the next slot
            if (code.length < 6 && !checking && !verified && !failed) {
                val cx = x(slotX[code.length])
                drawCircle(Color.Black.copy(alpha = 0.12f), 22.5f * k, Offset(cx, y(60f)))
                drawCircle(
                    if (dark) Color(0xFF2C3A4F) else Color.White,
                    22f * k, Offset(cx, y(60f))
                )
                drawLine(
                    ink.copy(alpha = caretAlpha.value),
                    Offset(cx, y(49f)), Offset(cx, y(71f)),
                    2.5f * k, StrokeCap.Round
                )
            }
        }
        BasicTextField(
            value = code,
            onValueChange = { onCodeChange(it.filter(Char::isDigit).take(6)) },
            modifier = Modifier.fillMaxSize().focusRequester(focusRequester),
            enabled = !checking && !verified,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(onDone = { onSubmit() }),
            cursorBrush = SolidColor(Color.Transparent),
            textStyle = TextStyle(color = Color.Transparent, fontSize = 16.sp),
            singleLine = true
        )
    }
}


// ---------------- Cloud (TeleCloud structure + linked chats) ----------------

/**
 * What the Cloud tab detail view is showing. TeleCloud groups and
 * folders are TeleCloud structure; linked chats are the user's other
 * Telegram chats and are kept in their own clearly separate section.
 */
private enum class CloudDetailKind { GROUP, FOLDER, LINKED }

private data class CloudDetailTarget(
    val kind: CloudDetailKind,
    val title: String,
    val subtitle: String,
    val chatId: Long = 0L,
    val topicId: Int? = null,
    val folderId: String? = null,
    val roomKey: String? = null,
    val colorArgb: Long = 0xFF12171BL
)

/**
 * Cloud tab.
 *
 * Structure, top to bottom: the 6 TeleCloud category groups (always
 * labelled Group, never Channel), the user's TeleCloud folders with
 * their own colours, then a separate Telegram linked chats section
 * for his other chats, then Saved Messages. His existing Telegram
 * chats are never mixed into the folder cards, and duplicate
 * TeleCloud groups/channels never appear as extra cards: they are
 * merged by setup migration and excluded from linked chats by title
 * and room id.
 *
 * Files are loaded through TelegramStorage history calls owned by
 * this screen, not through the manager's shared cloud file state, so
 * a group/folder/linked chat detail cannot be blanked by a Saved
 * Messages or chat-list sync publishing over it. Every list pages,
 * refreshes, shows Telegram's exact error with Retry, and is empty
 * only when Telegram really returned no files. The manager's status
 * message is not rendered here except for real failures, so no stray
 * "Saved Messages opened" text sits over the screen.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SavedMessagesScreen(
    scrollState: ScrollState,
    scrollTopSignal: Int,
    originalQuality: Boolean,
    onBackHome: () -> Unit,
    onOpenOverview: () -> Unit,
    state: TelegramAuthUiState,
    onUpload: (TeleCloudFolder?, Pair<Long, Int?>?) -> Unit,
    onRefresh: () -> Unit,
    onDownload: (Int) -> Unit,
    onSaveToDevice: (TelegramCloudFile) -> Unit,
    onDisconnect: () -> Unit,
    onOpenCloudSearch: () -> Unit,
    onOpenCloudGallery: () -> Unit,
    onOpenMusic: () -> Unit
) {
    val context = LocalContext.current
    val storage = remember { TelegramStorage.get(context) }
    val folderStore = remember { CloudFolderStore(context) }
    var layout by remember { mutableStateOf(storage.layout()) }
    var localFolders by remember { mutableStateOf(folderStore.load()) }
    var detail by remember { mutableStateOf<CloudDetailTarget?>(null) }
    var detailFiles by remember { mutableStateOf<List<TelegramCloudFile>>(emptyList()) }
    var detailLoading by remember { mutableStateOf(false) }
    var detailError by remember { mutableStateOf("") }
    var detailNextFrom by remember { mutableLongStateOf(0L) }
    var detailCanLoadMore by remember { mutableStateOf(false) }
    var detailGeneration by remember { mutableIntStateOf(0) }
    var savedFiles by remember { mutableStateOf<List<TelegramCloudFile>>(emptyList()) }
    var savedLoading by remember { mutableStateOf(false) }
    var savedError by remember { mutableStateOf("") }
    var savedNextFrom by remember { mutableLongStateOf(0L) }
    var savedCanLoadMore by remember { mutableStateOf(false) }
    var savedGeneration by remember { mutableIntStateOf(0) }
    var showCreateFolder by remember { mutableStateOf(false) }
    var colourEditing by remember { mutableStateOf<TeleCloudFolder?>(null) }
    var editingFolder by remember { mutableStateOf<TeleCloudFolder?>(null) }
    var gridView by remember { mutableStateOf(false) }
    var sortBySize by remember { mutableStateOf(false) }

    LaunchedEffect(scrollTopSignal) {
        if (scrollTopSignal > 0) scrollState.animateScrollTo(0)
    }

    fun refreshStructure() {
        layout = storage.layout()
        localFolders = folderStore.load()
    }

    fun loadSaved(fromMessageId: Long) {
        if (savedLoading && fromMessageId != 0L) return
        val chatId = TelegramClientHub.get(context).savedMessagesChatIdOrZero
        if (chatId == 0L) {
            savedError = "Saved Messages is not ready yet. Tap Retry in a moment."
            return
        }
        val generation = ++savedGeneration
        savedLoading = true
        if (fromMessageId == 0L) savedError = ""
        storage.listChatFiles(chatId, null, fromMessageId, 100) { result ->
            if (generation != savedGeneration) return@listChatFiles
            savedLoading = false
            when (result) {
                is StorageResult.Success -> {
                    savedFiles = if (fromMessageId == 0L) {
                        result.value.files
                    } else {
                        val known = savedFiles.map { it.messageId }.toSet()
                        savedFiles + result.value.files.filter {
                            it.messageId !in known
                        }
                    }
                    savedNextFrom = result.value.nextFromMessageId
                    savedCanLoadMore = result.value.canLoadMore
                    savedError = ""
                }
                is StorageResult.Failure -> {
                    if (fromMessageId == 0L) savedFiles = emptyList()
                    savedError = result.message
                    savedCanLoadMore = false
                }
            }
        }
    }

    fun loadDetail(target: CloudDetailTarget, fromMessageId: Long) {
        if (detailLoading && fromMessageId != 0L) return
        val generation = ++detailGeneration
        detailLoading = true
        if (fromMessageId == 0L) detailError = ""
        val callback: (StorageResult<StorageFilePage>) -> Unit = { result ->
            if (detail?.title == target.title &&
                detail?.kind == target.kind &&
                generation == detailGeneration
            ) {
                detailLoading = false
                when (result) {
                    is StorageResult.Success -> {
                        detailFiles = if (fromMessageId == 0L) {
                            result.value.files
                        } else {
                            val known = detailFiles.map { it.messageId }.toSet()
                            detailFiles + result.value.files.filter {
                                it.messageId !in known
                            }
                        }
                        detailNextFrom = result.value.nextFromMessageId
                        detailCanLoadMore = result.value.canLoadMore
                        detailError = ""
                    }
                    is StorageResult.Failure -> {
                        if (fromMessageId == 0L) detailFiles = emptyList()
                        detailError = result.message
                        detailCanLoadMore = false
                    }
                }
            }
        }
        when {
            target.kind == CloudDetailKind.FOLDER && target.folderId != null ->
                storage.listFolderFiles(
                    target.folderId, fromMessageId, 100, callback
                )
            target.chatId != 0L ->
                storage.listChatFiles(
                    target.chatId, target.topicId, fromMessageId, 100, callback
                )
            else -> {
                detailLoading = false
                detailError = "This group is not set up yet. Run TeleCloud " +
                    "storage setup from Cloud overview, then tap Retry."
            }
        }
    }

    fun openDetail(target: CloudDetailTarget) {
        detail = target
        detailFiles = emptyList()
        detailError = ""
        detailCanLoadMore = false
        loadDetail(target, 0L)
    }

    fun openGroup(roomKey: String, title: String, colorArgb: Long) {
        fun targetFrom(current: StorageLayout): CloudDetailTarget {
            val chatId = if (roomKey == StorageRouting.ALL_BACKUP_KEY) {
                current.allBackupChatId
            } else {
                val category = StorageCategory.entries
                    .firstOrNull { it.name == roomKey }
                if (category != null) current.roomChatIds[category] ?: 0L else 0L
            }
            return CloudDetailTarget(
                kind = CloudDetailKind.GROUP,
                title = title,
                subtitle = "Group",
                chatId = chatId,
                topicId = null,
                roomKey = roomKey,
                colorArgb = colorArgb
            )
        }
        val current = storage.layout()
        layout = current
        if (current.isSetUp && current.allGroupsVerified &&
            current.pendingChannelMigrations.isEmpty()
        ) {
            openDetail(targetFrom(current))
        } else {
            // Setup first (idempotent): it reuses or adopts the
            // existing groups, merges duplicates, and only creates
            // what is truly missing, so the group opened afterwards
            // is the kept group holding the files.
            val placeholder = targetFrom(current)
            detail = placeholder
            detailFiles = emptyList()
            detailError = ""
            detailLoading = true
            storage.ensureStorage { ensured ->
                refreshStructure()
                val ready = when (ensured) {
                    is StorageResult.Success -> ensured.value
                    is StorageResult.Failure -> ensured.partial ?: storage.layout()
                }
                val target = targetFrom(ready)
                detail = target
                detailLoading = false
                if (target.chatId == 0L) {
                    detailError = (ensured as? StorageResult.Failure)?.message
                        ?: "The $title group is not set up yet."
                } else {
                    loadDetail(target, 0L)
                }
            }
        }
    }

    fun openFolder(folder: TeleCloudFolder) {
        openDetail(
            CloudDetailTarget(
                kind = CloudDetailKind.FOLDER,
                title = folder.name,
                subtitle = "Cloud folder",
                folderId = folder.id,
                colorArgb = folder.colorArgb
            )
        )
    }

    fun backFromDetail() {
        val current = detail
        val parentFolder = if (current?.kind == CloudDetailKind.FOLDER) {
            val folder = localFolders.firstOrNull { it.id == current.folderId }
            localFolders.firstOrNull { it.id == folder?.parentId }
        } else null
        if (parentFolder != null) {
            openFolder(parentFolder)
        } else {
            detail = null
            detailFiles = emptyList()
            detailError = ""
            refreshStructure()
        }
    }

    // System Back inside a group/folder returns one level, never to
    // Home or tab history.
    TcOverlayBack(enabled = detail != null) { backFromDetail() }

    LaunchedEffect(Unit) {
        refreshStructure()
        loadSaved(0L)
    }
    // Saved Messages chat id can arrive after this screen first shows.
    LaunchedEffect(state.displayName) {
        if (savedFiles.isEmpty() && !savedLoading) loadSaved(0L)
        refreshStructure()
    }

    fun refreshAll() {
        onRefresh()
        refreshStructure()
        val current = detail
        if (current != null) loadDetail(current, 0L) else loadSaved(0L)
    }

    fun deleteFile(chatId: Long, file: TelegramCloudFile, inSaved: Boolean) {
        if (chatId == 0L) {
            Toast.makeText(
                context, "That chat is not available.", Toast.LENGTH_SHORT
            ).show()
            return
        }
        storage.deleteMessages(chatId, listOf(file.messageId)) { result ->
            when (result) {
                is StorageResult.Success -> {
                    if (inSaved) loadSaved(0L)
                    else detail?.let { loadDetail(it, 0L) }
                }
                is StorageResult.Failure -> Toast.makeText(
                    context, result.message, Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    fun applyFolderColour(folder: TeleCloudFolder, color: Long) {
        val next = localFolders.map {
            if (it.id == folder.id) it.copy(colorArgb = color) else it
        }
        localFolders = next
        folderStore.save(next)
        if (detail?.folderId == folder.id) {
            detail = detail?.copy(colorArgb = color)
        }
        storage.updateFolderTopicAppearance(folder.id, folder.name) { result ->
            if (result is StorageResult.Failure) {
                Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    val teleCloudTitles = StorageCategory.entries.map { it.roomTitle }.toSet() +
        TelegramStorage.ALL_BACKUP_TITLE
    val linkedChats = state.folders.filter {
        it.chatId !in layout.allRoomChatIds && it.title !in teleCloudTitles
    }
    val topFolders = localFolders.filter { it.parentId == null }
        .sortedWith(
            compareByDescending<TeleCloudFolder> { it.starred }
                .thenBy { it.name.lowercase() }
        )
    val detailFolder = detail?.folderId?.let { folderId ->
        localFolders.firstOrNull { it.id == folderId }
    }
    val subFolders = if (detailFolder != null) {
        localFolders.filter { it.parentId == detailFolder.id }
            .sortedBy { it.name.lowercase() }
    } else emptyList()
    // Only real failures are shown; routine status text from the
    // manager (loading, synced, Saved Messages opened) never renders
    // over this screen.
    val failureMessage = state.message.takeIf { message ->
        message.contains("failed", true) ||
            message.contains("could not", true) ||
            message.contains("error", true)
    }.orEmpty()

    @Composable
    fun FileList(
        files: List<TelegramCloudFile>,
        chatId: Long,
        loading: Boolean,
        error: String,
        canLoadMore: Boolean,
        emptyTitle: String,
        emptySubtitle: String,
        inSaved: Boolean,
        onRetry: () -> Unit,
        onLoadMore: () -> Unit
    ) {
        val shown = if (sortBySize) {
            files.sortedByDescending { it.size }
        } else files
        if (loading) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = TcInkNow)
            Spacer(Modifier.height(12.dp))
        }
        when {
            shown.isEmpty() && loading -> CloudSkeletonRows()
            shown.isEmpty() && error.isNotBlank() -> {
                EmptyState(Icons.Default.CloudOff, "Could not load files", error)
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    OutlinedButton(
                        onClick = onRetry, enabled = !loading, shape = CircleShape
                    ) { Text("Retry", color = TcInkNow) }
                }
            }
            shown.isEmpty() -> {
                EmptyState(Icons.Default.Cloud, emptyTitle, emptySubtitle)
                if (canLoadMore) {
                    Box(
                        Modifier.fillMaxWidth(), contentAlignment = Alignment.Center
                    ) {
                        OutlinedButton(
                            onClick = onLoadMore, enabled = !loading,
                            shape = CircleShape
                        ) { Text("Load older files", color = TcInkNow) }
                    }
                }
            }
            gridView -> {
                val rows = (shown.size + 2) / 3
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxWidth().height((rows * 132).dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    userScrollEnabled = false
                ) {
                    items(shown, key = { it.messageId }) { file ->
                        Column(
                            Modifier.clip(RoundedCornerShape(20.dp))
                                .background(TcCardNow).padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            CloudFileThumb(
                                file,
                                Modifier.size(48.dp)
                                    .clip(RoundedCornerShape(14.dp)),
                                iconSize = 22.dp
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                file.name, maxLines = 2, fontSize = 11.sp,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                tcFormatSize(file.size), color = TcMutedNow,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
                if (canLoadMore) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = onLoadMore, enabled = !loading,
                        modifier = Modifier.fillMaxWidth(), shape = CircleShape
                    ) {
                        Text(
                            if (loading) "Loading older files"
                            else "Load older files",
                            color = TcInkNow
                        )
                    }
                }
            }
            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    shown.forEach { file ->
                        WhiteCard(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CloudFileThumb(
                                    file,
                                    Modifier.size(48.dp)
                                        .clip(RoundedCornerShape(14.dp)),
                                    iconSize = 22.dp
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        file.name, fontWeight = FontWeight.Medium,
                                        maxLines = 1
                                    )
                                    Text(
                                        tcFormatSize(file.size),
                                        color = TcMutedNow, fontSize = 12.sp
                                    )
                                    if (file.progress in 1..99) {
                                        Spacer(Modifier.height(5.dp))
                                        LinearProgressIndicator(
                                            progress = { file.progress / 100f },
                                            modifier = Modifier.fillMaxWidth(),
                                            color = TcInkNow
                                        )
                                    } else if (file.progress == 100) {
                                        Text(
                                            "Downloaded", color = TcGreen,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                                if (file.progress == 100 &&
                                    file.downloadedPath.isNotBlank()
                                ) {
                                    IconButton(onClick = { onSaveToDevice(file) }) {
                                        Icon(Icons.Default.SaveAlt, "Save to device")
                                    }
                                } else {
                                    IconButton(
                                        onClick = { onDownload(file.fileId) },
                                        enabled = file.progress !in 1..99
                                    ) {
                                        Icon(
                                            if (file.progress in 1..99) {
                                                Icons.Default.Downloading
                                            } else Icons.Default.Download,
                                            "Download"
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { deleteFile(chatId, file, inSaved) }
                                ) {
                                    Icon(
                                        Icons.Default.DeleteOutline,
                                        "Delete from Telegram",
                                        tint = Color(0xFFB3261E)
                                    )
                                }
                            }
                        }
                    }
                    if (canLoadMore) {
                        OutlinedButton(
                            onClick = onLoadMore, enabled = !loading,
                            modifier = Modifier.fillMaxWidth()
                                .padding(vertical = 8.dp),
                            shape = CircleShape
                        ) {
                            Text(
                                if (loading) "Loading older files"
                                else "Load older files",
                                color = TcInkNow
                            )
                        }
                    }
                }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(scrollState)
            .padding(horizontal = 16.dp).padding(bottom = 112.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BlackCircleButton(
                Icons.Default.ArrowBack,
                if (detail != null) "Back to Cloud" else "Back to Home",
                if (detail != null) ({ backFromDetail() }) else onBackHome,
                size = 42
            )
            Spacer(Modifier.weight(1f))
            BlackCircleButton(Icons.Default.Search, "Search cloud", onOpenCloudSearch, size = 42)
            BlackCircleButton(Icons.Default.PhotoLibrary, "Cloud gallery", onOpenCloudGallery, size = 42)
            BlackCircleButton(Icons.Default.MusicNote, "Music", onOpenMusic, size = 42)
            BlackCircleButton(Icons.Default.Sort, "Sort by size", { sortBySize = !sortBySize }, size = 42)
            BlackCircleButton(
                if (gridView) Icons.Default.ViewList else Icons.Default.GridView,
                "Toggle view", { gridView = !gridView }, size = 42
            )
            var overflow by remember { mutableStateOf(false) }
            Box {
                BlackCircleButton(Icons.Default.MoreVert, "More", { overflow = true }, size = 42)
                DropdownMenu(expanded = overflow, onDismissRequest = { overflow = false }) {
                    DropdownMenuItem(
                        text = { Text("Refresh") },
                        onClick = { overflow = false; refreshAll() }
                    )
                    if (detailFolder != null) {
                        DropdownMenuItem(
                            text = { Text("Rename / colour") },
                            onClick = {
                                overflow = false
                                editingFolder = detailFolder
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Change colour") },
                            onClick = {
                                overflow = false
                                colourEditing = detailFolder
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Disconnect Telegram") },
                        onClick = { overflow = false; onDisconnect() }
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (detail != null) {
                Icon(
                    Icons.Default.Folder, null,
                    tint = Color(detail!!.colorArgb),
                    modifier = Modifier.size(34.dp)
                )
                Spacer(Modifier.width(10.dp))
            }
            HandHeading(detail?.title ?: "Cloud", size = 30)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(TcGreen))
            Spacer(Modifier.width(7.dp))
            Text(
                when {
                    detail != null -> detail!!.subtitle + " · " +
                        state.displayName.ifBlank { "TeleCloud account" }
                    else -> "Connected · " +
                        state.displayName.ifBlank { "TeleCloud account" }
                },
                color = TcMutedNow, fontSize = 13.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TcActionPill(
                text = "Upload",
                onClick = {
                    val current = detail
                    when {
                        current?.kind == CloudDetailKind.FOLDER ->
                            onUpload(detailFolder, null)
                        current != null && current.chatId != 0L ->
                            onUpload(null, current.chatId to current.topicId)
                        else -> onUpload(null, null)
                    }
                },
                modifier = Modifier.weight(1f),
                badgeIcon = Icons.Default.CloudUpload
            )
            Box(
                Modifier.weight(1f).height(52.dp).clip(CircleShape).background(TcCardNow)
                    .border(1.5.dp, TcDividerNow, CircleShape)
                    .pressScaleClick(onClick = { showCreateFolder = true }),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CreateNewFolder, null, tint = TcInkNow, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("New folder", color = TcInkNow, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.clip(CircleShape)
                    .background(
                        if (originalQuality) Color(0xFF1F9D55).copy(alpha = 0.14f)
                        else TcMutedNow.copy(alpha = 0.14f)
                    )
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.HighQuality, null,
                        tint = if (originalQuality) Color(0xFF0D7A4B) else TcMutedNow,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (originalQuality) "Original quality" else "Original quality off",
                        color = if (originalQuality) Color(0xFF0D7A4B) else TcMutedNow,
                        fontSize = 13.sp, fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                "Select one or more files", color = TcMutedNow, fontSize = 13.sp
            )
        }
        if (detail != null) {
            Spacer(Modifier.height(14.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PillChip("Telegram Cloud", false) {
                    detail = null
                    refreshStructure()
                }
                Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow, modifier = Modifier.size(18.dp))
                PillChip(detail!!.title, true) {}
            }
        }
        if (failureMessage.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(failureMessage, color = Color(0xFFB3261E), fontSize = 13.sp)
        }

        if (detail == null) {
            // TeleCloud groups: exactly the 6 category groups.
            Row(
                Modifier.fillMaxWidth().padding(start = 2.dp, top = 20.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "TeleCloud groups", color = TcInkNow, fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Spacer(Modifier.width(8.dp))
                Text("6", color = TcFaintNow, fontSize = 16.sp)
                Spacer(Modifier.weight(1f))
                Text(
                    "Overview", color = TcInkNow, fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { onOpenOverview() }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
            val groupRows = StorageCategory.entries.map { category ->
                Triple(
                    category.name, category.roomTitle,
                    0xFF000000L or category.topicIconColor.toLong()
                )
            } + Triple(
                StorageRouting.ALL_BACKUP_KEY,
                TelegramStorage.ALL_BACKUP_TITLE, 0xFF5A8DFFL
            )
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxWidth().height((3 * 132).dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                userScrollEnabled = false
            ) {
                items(groupRows, key = { it.first }) { (roomKey, title, color) ->
                    val chatId = if (roomKey == StorageRouting.ALL_BACKUP_KEY) {
                        layout.allBackupChatId
                    } else {
                        val category = StorageCategory.entries
                            .firstOrNull { it.name == roomKey }
                        if (category != null) {
                            layout.roomChatIds[category] ?: 0L
                        } else 0L
                    }
                    Column(
                        Modifier.height(122.dp).clip(RoundedCornerShape(24.dp))
                            .background(TcCardNow)
                            .pressScaleClick(onClick = {
                                openGroup(roomKey, title, color)
                            })
                            .padding(14.dp)
                    ) {
                        Icon(
                            Icons.Default.Folder, null, tint = Color(color),
                            modifier = Modifier.size(38.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(
                            when {
                                chatId == 0L -> "Group · not set up yet"
                                layout.roomOrigins[roomKey] == "found" ->
                                    "Group · Found existing"
                                layout.roomOrigins[roomKey] == "created" ->
                                    "Group · Created"
                                else -> "Group"
                            },
                            color = TcMutedNow, fontSize = 12.sp
                        )
                    }
                }
            }

            // Your folders: TeleCloud folders only, each with its
            // own colour. Long press or the menu changes the colour.
            Row(
                Modifier.fillMaxWidth().padding(start = 2.dp, top = 20.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Your folders", color = TcInkNow, fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Spacer(Modifier.width(8.dp))
                Text("${topFolders.size}", color = TcFaintNow, fontSize = 16.sp)
            }
            if (topFolders.isEmpty()) {
                WhiteCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp)) {
                        Text("No folders yet", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Tap New folder to create one. It becomes a " +
                                "topic inside its TeleCloud group.",
                            color = TcMutedNow, fontSize = 13.sp, lineHeight = 19.sp
                        )
                    }
                }
            } else {
                val rows = (topFolders.size + 1) / 2
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxWidth().height((rows * 132).dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    userScrollEnabled = false
                ) {
                    items(topFolders, key = { it.id }) { folder ->
                        var menuOpen by remember { mutableStateOf(false) }
                        Column(
                            Modifier.height(122.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(TcCardNow)
                                .combinedClickable(
                                    onClick = { openFolder(folder) },
                                    onLongClick = { menuOpen = true }
                                )
                                .padding(14.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Folder, null,
                                    tint = Color(folder.colorArgb),
                                    modifier = Modifier.size(38.dp)
                                )
                                Spacer(Modifier.weight(1f))
                                Box {
                                    IconButton(
                                        onClick = { menuOpen = true },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.MoreVert,
                                            "Folder options",
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = menuOpen,
                                        onDismissRequest = { menuOpen = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Open") },
                                            onClick = {
                                                menuOpen = false
                                                openFolder(folder)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Rename / colour") },
                                            onClick = {
                                                menuOpen = false
                                                editingFolder = folder
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Change colour") },
                                            onClick = {
                                                menuOpen = false
                                                colourEditing = folder
                                            }
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                folder.name, fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                            val childCount = localFolders.count {
                                it.parentId == folder.id
                            }
                            Text(
                                if (childCount == 1) {
                                    "Cloud folder · 1 subfolder"
                                } else {
                                    "Cloud folder · $childCount subfolders"
                                },
                                color = TcMutedNow, fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            // Telegram linked chats: his other chats, clearly
            // separate from TeleCloud structure, never folder cards.
            Row(
                Modifier.fillMaxWidth().padding(start = 2.dp, top = 20.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Telegram linked chats", color = TcInkNow, fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Spacer(Modifier.width(8.dp))
                Text("${linkedChats.size}", color = TcFaintNow, fontSize = 16.sp)
            }
            Text(
                "Your other Telegram groups and channels. These are not " +
                    "TeleCloud folders.",
                color = TcMutedNow, fontSize = 13.sp,
                modifier = Modifier.padding(start = 2.dp, bottom = 10.dp)
            )
            if (linkedChats.isEmpty()) {
                WhiteCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp)) {
                        Text(
                            "No linked chats found yet",
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Groups and channels you created in Telegram " +
                                "appear here, separate from TeleCloud.",
                            color = TcMutedNow, fontSize = 13.sp, lineHeight = 19.sp
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    linkedChats.forEach { chat ->
                        WhiteCard(
                            Modifier.fillMaxWidth(),
                            onClick = {
                                openDetail(
                                    CloudDetailTarget(
                                        kind = CloudDetailKind.LINKED,
                                        title = chat.title,
                                        subtitle = if (chat.kind == "Channel") {
                                            "Linked channel"
                                        } else {
                                            "Linked group"
                                        },
                                        chatId = chat.chatId
                                    )
                                )
                            }
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Forum, null, tint = TcMutedNow,
                                    modifier = Modifier.size(34.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        chat.title, fontWeight = FontWeight.Medium,
                                        maxLines = 1
                                    )
                                    Text(
                                        if (chat.kind == "Channel") {
                                            "Linked channel"
                                        } else {
                                            "Linked group"
                                        },
                                        color = TcMutedNow, fontSize = 12.sp
                                    )
                                }
                                Icon(
                                    Icons.Default.ChevronRight, null,
                                    tint = TcMutedNow
                                )
                            }
                        }
                    }
                }
            }

            SectionLabel("Saved Messages")
            FileList(
                files = savedFiles,
                chatId = TelegramClientHub.get(context).savedMessagesChatIdOrZero,
                loading = savedLoading,
                error = savedError,
                canLoadMore = savedCanLoadMore,
                emptyTitle = "No files in Saved Messages",
                emptySubtitle = "Upload a file to store it in your Telegram account.",
                inSaved = true,
                onRetry = { loadSaved(0L) },
                onLoadMore = { loadSaved(savedNextFrom) }
            )
        } else {
            if (subFolders.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth()
                        .padding(start = 2.dp, top = 20.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Subfolders", color = TcInkNow, fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("${subFolders.size}", color = TcFaintNow, fontSize = 16.sp)
                }
                val rows = (subFolders.size + 1) / 2
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxWidth().height((rows * 132).dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    userScrollEnabled = false
                ) {
                    items(subFolders, key = { it.id }) { folder ->
                        Column(
                            Modifier.height(122.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(TcCardNow)
                                .combinedClickable(
                                    onClick = { openFolder(folder) },
                                    onLongClick = { colourEditing = folder }
                                )
                                .padding(14.dp)
                        ) {
                            Icon(
                                Icons.Default.Folder, null,
                                tint = Color(folder.colorArgb),
                                modifier = Modifier.size(38.dp)
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                folder.name, fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                            Text(
                                "Cloud folder", color = TcMutedNow,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 2.dp, top = 20.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Files", color = TcInkNow, fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Spacer(Modifier.width(8.dp))
                Text("${detailFiles.size}", color = TcFaintNow, fontSize = 16.sp)
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = { detail?.let { loadDetail(it, 0L) } },
                    enabled = !detailLoading,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        Icons.Default.Refresh, "Refresh files",
                        tint = TcMutedNow, modifier = Modifier.size(20.dp)
                    )
                }
            }
            val detailChatId = when {
                detail!!.kind == CloudDetailKind.FOLDER ->
                    detail!!.folderId?.let { storage.folderMapping(it)?.roomChatId }
                        ?: 0L
                else -> detail!!.chatId
            }
            FileList(
                files = detailFiles,
                chatId = detailChatId,
                loading = detailLoading,
                error = detailError,
                canLoadMore = detailCanLoadMore,
                emptyTitle = "No files here yet",
                emptySubtitle = "Upload a file to store it here in Telegram.",
                inSaved = false,
                onRetry = { detail?.let { loadDetail(it, 0L) } },
                onLoadMore = { detail?.let { loadDetail(it, detailNextFrom) } }
            )
        }
    }

    if (showCreateFolder) {
        // New folder means a TeleCloud folder topic inside its
        // category group, with its own colour. It never creates a
        // new Telegram group per folder.
        val parentFolder = detailFolder
        val parentCategory = parentFolder?.let {
            StorageRouting.categoryForFolderContext(it.category)
        }
        val detailCategory = detail?.roomKey?.let { roomKey ->
            StorageCategory.entries.firstOrNull { it.name == roomKey }
        }
        FolderEditDialog(
            title = if (parentFolder == null) "New folder" else "New subfolder",
            initialName = "",
            initialColor = TeleCloudFolderPalette[
                localFolders.size % TeleCloudFolderPalette.size
            ],
            confirmLabel = "Create",
            initialCategory = if (parentCategory != null) null else
                (detailCategory ?: StorageCategory.PHOTOS).name.lowercase(),
            onDismiss = { showCreateFolder = false },
            onConfirm = { name, color, pickedCategory ->
                val chosenCategory = pickedCategory
                    ?: parentCategory?.name?.lowercase()
                    ?: StorageCategory.PHOTOS.name.lowercase()
                val folder = TeleCloudFolder(
                    id = java.util.UUID.randomUUID().toString(),
                    name = name,
                    colorArgb = color,
                    parentId = parentFolder?.id,
                    category = chosenCategory
                )
                val next = localFolders + folder
                localFolders = next
                folderStore.save(next)
                showCreateFolder = false
                val category = StorageRouting
                    .categoryForFolderContext(chosenCategory)
                if (category != null) {
                    storage.ensureFolderTopic(folder.id, folder.name, category) { result ->
                        Toast.makeText(
                            context,
                            when (result) {
                                is StorageResult.Success ->
                                    "Folder created in the ${category.roomTitle} group."
                                is StorageResult.Failure ->
                                    "Folder created, but its topic could " +
                                        "not be created yet: ${result.message}"
                            },
                            Toast.LENGTH_LONG
                        ).show()
                        refreshStructure()
                    }
                }
                openFolder(folder)
            }
        )
    }

    editingFolder?.let { folder ->
        FolderEditDialog(
            title = "Edit folder",
            initialName = folder.name,
            initialColor = folder.colorArgb,
            confirmLabel = "Save",
            onDismiss = { editingFolder = null },
            onConfirm = { name, color, _ ->
                val next = localFolders.map {
                    if (it.id == folder.id) {
                        it.copy(name = name, colorArgb = color)
                    } else it
                }
                localFolders = next
                folderStore.save(next)
                if (detail?.folderId == folder.id) {
                    detail = detail?.copy(title = name, colorArgb = color)
                }
                editingFolder = null
                storage.updateFolderTopicAppearance(folder.id, name) { result ->
                    if (result is StorageResult.Failure) {
                        Toast.makeText(
                            context, result.message, Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        )
    }

    colourEditing?.let { folder ->
        FolderColourPickerDialog(
            folderName = folder.name,
            initialColor = folder.colorArgb,
            onDismiss = { colourEditing = null },
            onPick = { color ->
                applyFolderColour(folder, color)
                colourEditing = null
            }
        )
    }
}

// ---------------- Upload cloud animation ----------------

private enum class UploadUiPhase { Preparing, Uploading, FileDone, Done, Failed }

private data class UploadUiState(
    val total: Int,
    val index: Int,
    val fileName: String,
    /** Per-file percent 0..100, or -1 when the fallback path has none. */
    val percent: Int,
    val phase: UploadUiPhase,
    val message: String = "",
    val originalQuality: Boolean = true
)

/** File card slides into the glossy cloud mouth as bytes go up, liquid
 *  fills the cloud with a sloshing surface, the cloud gulps each file
 *  in, then a green check draws with rings and sparks. On failure the
 *  file returns tilted with a red badge and a Retry button. */
@Composable
private fun UploadCloudDialog(
    logoBitmap: ImageBitmap?,
    state: UploadUiState,
    animationsEnabled: Boolean,
    onHide: () -> Unit,
    onClose: () -> Unit,
    onRetry: () -> Unit
) {
    val dark = isSystemInDarkTheme()
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    val done = state.phase == UploadUiPhase.Done
    val failed = state.phase == UploadUiPhase.Failed
    val percentShown = when {
        done -> 100
        state.phase == UploadUiPhase.FileDone -> 100
        else -> state.percent
    }
    val fill by animateFloatAsState(
        targetValue = if (percentShown < 0) 0.35f else percentShown / 100f,
        animationSpec = tween(if (animationsEnabled) 650 else 0, easing = TcEase),
        label = "uploadFill"
    )
    // Gulp each time a file lands, pop on final done, cough on failure.
    val gulpX = remember { Animatable(1f) }
    val gulpY = remember { Animatable(1f) }
    LaunchedEffect(state.index, state.phase) {
        if (!animationsEnabled) return@LaunchedEffect
        when (state.phase) {
            UploadUiPhase.FileDone, UploadUiPhase.Done -> {
                gulpX.animateTo(1.06f, tween(150)); gulpY.animateTo(0.91f, tween(150))
                gulpX.animateTo(0.975f, tween(140)); gulpY.animateTo(1.04f, tween(140))
                gulpX.animateTo(1f, tween(160)); gulpY.animateTo(1f, tween(160))
            }
            UploadUiPhase.Failed -> {
                gulpX.animateTo(0.95f, tween(130)); gulpY.animateTo(1.07f, tween(130))
                gulpX.animateTo(1.04f, tween(140)); gulpY.animateTo(0.97f, tween(140))
                gulpX.animateTo(1f, tween(150)); gulpY.animateTo(1f, tween(150))
            }
            else -> Unit
        }
    }
    val doneProgress = remember { Animatable(0f) }
    LaunchedEffect(done) {
        if (done) {
            doneProgress.animateTo(1f, tween(if (animationsEnabled) 1100 else 0, easing = TcEase))
        } else doneProgress.snapTo(0f)
    }
    val wave = remember { Animatable(0f) }
    LaunchedEffect(state.phase) {
        if (animationsEnabled && !done && !failed) {
            while (true) {
                wave.animateTo((2 * PI).toFloat(), tween(1600, easing = TcEase))
                wave.snapTo(0f)
            }
        }
    }
    val fileRise by animateFloatAsState(
        targetValue = when {
            failed -> 0f
            done -> 1f
            percentShown < 0 -> 0.45f
            else -> (percentShown / 100f).coerceIn(0f, 1f)
        },
        animationSpec = tween(if (animationsEnabled) 720 else 0, easing = TcNavEase),
        label = "uploadFileRise"
    )

    Dialog(
        onDismissRequest = { if (done || failed) onClose() else onHide() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        TcWindowBackdropBlur()
        AnimatedVisibility(
            visible = appeared,
            enter = fadeIn(tween(340, easing = TcScreenEase)) +
                scaleIn(tween(340, easing = TcScreenEase), initialScale = 0.92f),
            exit = fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.95f)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 28.dp)
                    .clip(RoundedCornerShape(30.dp))
                    .background(TcSheetNow)
                    .padding(horizontal = 24.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    when {
                        done -> "Upload complete"
                        failed -> "Upload failed"
                        state.total > 1 -> "Uploading ${state.index + 1} of ${state.total}"
                        else -> "Uploading to your cloud"
                    },
                    fontSize = 19.sp, fontWeight = FontWeight.Bold,
                    color = if (dark) Color(0xFFEEF3FA) else TcInkNow,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier.clip(CircleShape)
                        .background(
                            if (state.originalQuality) {
                                Color(0xFF1F9D55).copy(alpha = if (dark) 0.25f else 0.14f)
                            } else TcMutedNow.copy(alpha = 0.16f)
                        )
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.HighQuality, null,
                            tint = if (state.originalQuality) {
                                if (dark) Color(0xFF7FE3AE) else Color(0xFF0D7A4B)
                            } else TcMutedNow,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (state.originalQuality) "Original quality"
                            else "Original quality off",
                            color = if (state.originalQuality) {
                                if (dark) Color(0xFF7FE3AE) else Color(0xFF0D7A4B)
                            } else TcMutedNow,
                            fontSize = 13.sp, fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Stage: cloud on top, file card rising into its mouth
                Box(
                    Modifier.fillMaxWidth().height(252.dp),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Box(
                        Modifier.width(212.dp).height(140.dp)
                            .graphicsLayer {
                                scaleX = gulpX.value * if (done) 1.08f else 1f
                                scaleY = gulpY.value * if (done) 1.08f else 1f
                                translationY = if (done) 18.dp.toPx() else 0f
                                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(Modifier.fillMaxSize()) {
                            val w = size.width
                            val h = size.height
                            val cloud = Path().apply {
                                moveTo(w * 0.22f, h * 0.92f)
                                cubicTo(w * 0.05f, h * 0.92f, w * 0.02f, h * 0.72f, w * 0.08f, h * 0.58f)
                                cubicTo(w * 0.12f, h * 0.44f, w * 0.22f, h * 0.40f, w * 0.30f, h * 0.40f)
                                cubicTo(w * 0.34f, h * 0.20f, w * 0.48f, h * 0.08f, w * 0.62f, h * 0.12f)
                                cubicTo(w * 0.76f, h * 0.16f, w * 0.84f, h * 0.30f, w * 0.86f, h * 0.42f)
                                cubicTo(w * 0.96f, h * 0.48f, w * 1.0f, h * 0.62f, w * 0.96f, h * 0.76f)
                                cubicTo(w * 0.92f, h * 0.88f, w * 0.84f, h * 0.92f, w * 0.76f, h * 0.92f)
                                close()
                            }
                            drawPath(
                                cloud,
                                if (dark) Color.White.copy(alpha = 0.10f)
                                else Color.White.copy(alpha = 0.55f)
                            )
                            // Liquid fill with a sloshing wave surface
                            clipPath(cloud) {
                                val level = h * (1f - fill.coerceIn(0f, 1f))
                                val liquid = Path().apply {
                                    moveTo(0f, h)
                                    lineTo(0f, level)
                                    val steps = 24
                                    for (i in 0..steps) {
                                        val px = w * i / steps
                                        val py = level + sin(
                                            wave.value + i * 0.55f
                                        ) * h * 0.022f
                                        lineTo(px, py)
                                    }
                                    lineTo(w, h)
                                    close()
                                }
                                drawPath(
                                    liquid,
                                    Brush.verticalGradient(
                                        if (done) {
                                            listOf(Color(0xFF27B463), Color(0xFF0D7A4B))
                                        } else {
                                            listOf(Color(0xFF5AB0FF), Color(0xFF2F6FE0))
                                        }
                                    )
                                )
                                // Gloss
                                drawOval(
                                    Color.White.copy(alpha = if (dark) 0.22f else 0.34f),
                                    topLeft = Offset(w * 0.30f, h * 0.14f),
                                    size = Size(w * 0.42f, h * 0.30f)
                                )
                            }
                            drawPath(
                                cloud,
                                if (dark) Color(0xFF96BEFF).copy(alpha = 0.5f)
                                else Color(0xFF5A8DFF).copy(alpha = 0.45f),
                                style = Stroke(1.6.dp.toPx())
                            )
                            // Done rings + sparks
                            if (doneProgress.value > 0f) {
                                for (ringIndex in 0..1) {
                                    val rp = ((doneProgress.value - ringIndex * 0.14f) / 0.86f)
                                        .coerceIn(0f, 1f)
                                    if (rp > 0f && rp < 1f) {
                                        drawPath(
                                            cloud,
                                            Color(0xFF27B463).copy(alpha = 0.85f * (1f - rp)),
                                            style = Stroke(2.dp.toPx())
                                        )
                                    }
                                }
                                val centre = Offset(w * 0.5f, h * 0.52f)
                                for (i in 0 until 8) {
                                    val angle = i * (PI / 4).toFloat()
                                    val dist = (26f + 54f * doneProgress.value) * (w / 212f)
                                    drawCircle(
                                        listOf(
                                            Color(0xFF27B463), Color(0xFF5AB0FF),
                                            Color(0xFFF3B539), Color(0xFF27B463)
                                        )[i % 4].copy(alpha = 1f - doneProgress.value),
                                        3.5.dp.toPx() * (1f - doneProgress.value * 0.5f),
                                        Offset(
                                            centre.x + cos(angle) * dist,
                                            centre.y + sin(angle) * dist * 0.72f
                                        )
                                    )
                                }
                            }
                        }
                        // Logo fades as the green check takes over
                        TeleCloudLogo(
                            Modifier.size(56.dp).alpha(1f - doneProgress.value)
                                .graphicsLayer {
                                    val s = 1f - 0.6f * doneProgress.value
                                    scaleX = s; scaleY = s
                                    rotationZ = -10f * doneProgress.value
                                },
                            bitmap = logoBitmap
                        )
                        if (doneProgress.value > 0f) {
                            Box(
                                Modifier.size(64.dp).clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(
                                            listOf(Color(0xFF27B463), Color(0xFF0D7A4B))
                                        )
                                    )
                                    .graphicsLayer {
                                        val s = 0.35f + 0.65f * doneProgress.value
                                        scaleX = s; scaleY = s
                                        rotationZ = -14f * (1f - doneProgress.value)
                                        alpha = doneProgress.value
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Canvas(Modifier.size(34.dp)) {
                                    val path = Path().apply {
                                        moveTo(size.width * 0.18f, size.height * 0.54f)
                                        lineTo(size.width * 0.42f, size.height * 0.78f)
                                        lineTo(size.width * 0.84f, size.height * 0.26f)
                                    }
                                    val measure = PathMeasure()
                                    measure.setPath(path, false)
                                    val segment = Path()
                                    measure.getSegment(
                                        0f,
                                        measure.length * doneProgress.value.coerceIn(0f, 1f),
                                        segment, true
                                    )
                                    drawPath(
                                        segment, Color.White,
                                        style = Stroke(3.4.dp.toPx(), cap = StrokeCap.Round)
                                    )
                                }
                            }
                        }
                    }
                    // Percent pill beside the cloud
                    if (percentShown in 0..100) {
                        Box(
                            Modifier.align(Alignment.TopCenter)
                                .offset(x = 104.dp, y = if (done) 110.dp else 92.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        done -> Color(0xFF0D7A4B)
                                        failed -> Color(0xFFD64545)
                                        dark -> Color.White
                                        else -> TcInkNow
                                    }
                                )
                                .padding(horizontal = 15.dp, vertical = 5.dp)
                        ) {
                            Text(
                                "$percentShown%",
                                color = if (dark && !done && !failed) TcInkNow else Color.White,
                                fontSize = 15.sp, fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    // File card, masked as it enters the cloud mouth
                    if (!done) {
                        Box(
                            Modifier.align(Alignment.BottomCenter)
                                .offset(y = (-92f * fileRise).dp)
                                .alpha(1f - (fileRise - 0.72f).coerceIn(0f, 0.28f) / 0.28f)
                                .graphicsLayer {
                                    if (failed) rotationZ = -3f
                                    val s = 1f - 0.12f * fileRise
                                    scaleX = s; scaleY = s
                                }
                        ) {
                            Row(
                                Modifier.widthIn(max = 248.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(
                                        if (dark) Color(0xFF26344A).copy(alpha = 0.92f)
                                        else Color.White.copy(alpha = 0.9f)
                                    )
                                    .border(
                                        1.dp,
                                        if (dark) Color.White.copy(alpha = 0.22f)
                                        else Color.White.copy(alpha = 0.9f),
                                        RoundedCornerShape(20.dp)
                                    )
                                    .padding(horizontal = 15.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FileTypeBadge(state.fileName, false, size = 42)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f, fill = false)) {
                                    Text(
                                        state.fileName,
                                        color = if (dark) Color(0xFFEEF3FA) else TcInkNow,
                                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        when {
                                            failed -> "Could not upload"
                                            state.phase == UploadUiPhase.Preparing -> "Preparing"
                                            state.total > 1 -> "File ${state.index + 1} of ${state.total}"
                                            else -> "To your Telegram cloud"
                                        },
                                        color = if (dark) Color(0xFFC7D3E2) else TcMutedNow,
                                        fontSize = 13.sp, maxLines = 1
                                    )
                                }
                            }
                            if (failed) {
                                Box(
                                    Modifier.align(Alignment.TopEnd)
                                        .offset(x = 8.dp, y = (-10).dp)
                                        .size(27.dp).clip(CircleShape)
                                        .background(
                                            Brush.linearGradient(
                                                listOf(Color(0xFFE85D5D), Color(0xFFC93333))
                                            )
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "!", color = Color.White, fontSize = 16.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                }
                            }
                        }
                    }
                }

                Text(
                    when {
                        done -> state.message.ifBlank { "Saved to your Telegram cloud" }
                        failed -> state.message.ifBlank {
                            "Check your connection and try again."
                        }
                        state.phase == UploadUiPhase.Preparing -> "Preparing your files"
                        percentShown < 0 -> "Uploading to Saved Messages"
                        else -> "Keep TeleCloud open while it uploads"
                    },
                    color = when {
                        done -> if (dark) Color(0xFF5FD598) else Color(0xFF0D7A4B)
                        failed -> if (dark) Color(0xFFFF9C9C) else Color(0xFFD64545)
                        dark -> Color(0xFFC7D3E2)
                        else -> TcMutedNow
                    },
                    fontSize = 15.sp,
                    fontWeight = if (done || failed) FontWeight.SemiBold else FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.heightIn(min = 24.dp)
                )
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (failed) {
                        OutlinedButton(
                            onClick = onClose, shape = CircleShape,
                            modifier = Modifier.weight(1f).height(52.dp)
                        ) { Text("Close", color = if (dark) Color.White else TcInkNow) }
                        Button(
                            onClick = onRetry, shape = CircleShape,
                            modifier = Modifier.weight(1f).height(52.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                        ) {
                            Icon(Icons.Default.Refresh, null, tint = TcSelectedFgNow, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Retry", color = TcSelectedFgNow, fontWeight = FontWeight.SemiBold)
                        }
                    } else if (done) {
                        Button(
                            onClick = onClose, shape = CircleShape,
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow)
                        ) { Text("Done", color = TcSelectedFgNow, fontWeight = FontWeight.SemiBold) }
                    } else {
                        OutlinedButton(
                            onClick = onHide, shape = CircleShape,
                            modifier = Modifier.fillMaxWidth().height(52.dp)
                        ) {
                            Text(
                                "Hide, keep uploading",
                                color = if (dark) Color.White else TcInkNow
                            )
                        }
                    }
                }
            }
        }
    }
}
