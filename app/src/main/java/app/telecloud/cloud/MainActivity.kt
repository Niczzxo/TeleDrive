package app.telecloud.cloud

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Blue = TcBlue
private val Muted = TcMuted
private val Ink = TcInk

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { TeleCloudApp() }
    }
}

private enum class Tab { Home, Files, Telegram, Search, Tools }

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
        AutoSyncScheduler.schedule(context)
    }
    // MediaStore observer: sync soon after new photos appear while running.
    DisposableEffect(Unit) {
        val observer = autoSyncContentObserver(context)
        try {
            context.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer
            )
        } catch (_: Exception) { }
        onDispose {
            try { context.contentResolver.unregisterContentObserver(observer) } catch (_: Exception) { }
        }
    }

    var loginCode by remember { mutableStateOf("") }
    var twoStepPassword by remember { mutableStateOf("") }
    val uploadScope = rememberCoroutineScope()
    val cloudUploadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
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
                    val storage = TelegramStorage.get(context)
                    storage.ensureStorage { ensured ->
                        if (ensured is StorageResult.Success) {
                            storage.uploadAutoSorted(
                                items = preparedFiles.map { (path, name) -> UploadItem(path, name) },
                                deleteSourcesAfterUpload = true,
                                onComplete = { uploaded, failed ->
                                    telegramAuthState.value = telegramAuthState.value.copy(
                                        message = when {
                                            failed.isEmpty() -> "${uploaded.size} file(s) uploaded to TeleCloud rooms in original quality."
                                            uploaded.isEmpty() -> "Upload failed: ${failed.first().second}"
                                            else -> "${uploaded.size} uploaded, ${failed.size} failed. ${failed.first().second}"
                                        }
                                    )
                                    telegramManager.refreshSavedMessages()
                                }
                            )
                        } else {
                            val reason = (ensured as? StorageResult.Failure)?.message.orEmpty()
                            telegramAuthState.value = telegramAuthState.value.copy(
                                message = "TeleCloud rooms are not ready ($reason). Uploading to Saved Messages instead."
                            )
                            telegramManager.uploadFiles(preparedFiles)
                        }
                    }
                }
                if (preparationError != null) {
                    telegramAuthState.value = telegramAuthState.value.copy(
                        message = if (preparedFiles.isEmpty()) preparationError!! else "Some files could not be prepared. ${preparedFiles.size} file(s) are queued for upload."
                    )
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
                resetFolderStack(uri)
                selected = Tab.Files
                libraryPage = null
                settingsOpen = false
            } catch (e: SecurityException) {
                storageError = "Folder access was not granted. Please select the folder again."
            }
        }
    }

    LaunchedEffect(rootUri) { resetFolderStack(rootUri) }

    val telegramConnected = telegramAuthState.value.stage == TelegramAuthUiState.Stage.AUTHORIZED
    var showResponsibility by remember { mutableStateOf(false) }
    LaunchedEffect(telegramConnected) {
        if (telegramConnected && !appSettings.responsibilityShown) showResponsibility = true
        if (telegramConnected) {
            // Create/verify the TeleCloud tab, category rooms and All Backup.
            TelegramStorage.get(context).ensureStorage { ensured ->
                if (ensured is StorageResult.Failure) {
                    telegramAuthState.value = telegramAuthState.value.copy(
                        message = "TeleCloud storage setup: ${ensured.message}"
                    )
                }
            }
        }
    }

    fun openDocument(document: DocumentFile) {
        if (document.isDirectory) {
            folderStack = folderStack + document
            selected = Tab.Files
            libraryPage = null
        } else try {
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

    val colorScheme = if (appSettings.dynamicColours && Build.VERSION.SDK_INT >= 31) {
        androidx.compose.material3.dynamicLightColorScheme(context).copy(
            scrim = Color.Black.copy(alpha = 0.55f)
        )
    } else {
        lightColorScheme(
            background = Color(0xFFECF0F3), surface = TcCard,
            surfaceContainerHigh = TcCard, surfaceContainer = TcCard,
            primary = Ink, onBackground = Ink, onSurface = Ink,
            secondary = TcBlue, scrim = Color.Black.copy(alpha = 0.55f)
        )
    }

    MaterialTheme(
        colorScheme = colorScheme,
        shapes = Shapes(
            extraLarge = RoundedCornerShape(28.dp),
            large = RoundedCornerShape(24.dp),
            medium = RoundedCornerShape(16.dp)
        )
    ) {
        CompositionLocalProvider(LocalTcAnimationsEnabled provides animationsEnabled) {
        Box(Modifier.fillMaxSize().background(appSettings.backgroundBrush())) {
            TcTopGlow()
            if (showOnboarding) {
                OnboardingScreen(animationsEnabled = animationsEnabled) { showOnboarding = false }
            } else if (nowPlayingOpen) {
                NowPlayingScreen(controller = musicController, onClose = { nowPlayingOpen = false })
            } else {
                Column(Modifier.fillMaxSize()) {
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
                                if (animationsEnabled) {
                                    fadeIn(tween(250)) togetherWith fadeOut(tween(200))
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
                                onBack = { overviewOpen = false },
                                onRefresh = { telegramManager.refreshSavedMessages() },
                                onOpenGallery = { overviewOpen = false; cloudGalleryOpen = true },
                                onBackUpEntirePhone = {
                                    val store = AutoSyncStore(context)
                                    store.enabled = true
                                    store.paused = false
                                    store.baselineSec = 0
                                    AutoSyncScheduler.schedule(context)
                                    AutoSyncScheduler.syncNow(context, force = false)
                                    Toast.makeText(
                                        context,
                                        "Backing up photos to Telegram in batches. Duplicates are skipped.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            )
                            currentRoute == "CloudGallery" -> CloudGalleryScreen(
                                state = telegramAuthState.value,
                                onBack = { cloudGalleryOpen = false },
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
                                folderNames = remember {
                                    CloudFolderStore(context).load().map { it.name }
                                },
                                onBack = { cloudSearchOpen = false },
                                onDownload = { telegramManager.downloadCloudFile(it) }
                            )
                            currentRoute == "Library:Photos & videos" -> GalleryScreen(onBack = { libraryPage = null })
                            currentRoute == "Library:Music" -> MusicScreen(
                                controller = musicController,
                                onBack = { libraryPage = null },
                                onOpenNowPlaying = { nowPlayingOpen = true }
                            )
                            currentRoute == "Library:People" -> PeopleScreen(onBack = { libraryPage = null })
                            currentRoute == "Library:Starred" -> StarredScreen(onBack = { libraryPage = null })
                            else -> when (Tab.valueOf(currentRoute)) {
                                    Tab.Home -> CloudFoldersScreen(
                                        telegramConnected = telegramConnected,
                                        accountName = telegramAuthState.value.displayName,
                                        cloudFileCount = telegramAuthState.value.cloudFiles.size,
                                        rootUri = rootUri,
                                        onConnectTelegram = { selected = Tab.Telegram },
                                        onChooseLocalFolder = { folderPicker.launch(rootUri) },
                                        onOpenLibrary = { libraryPage = it },
                                        onOpenSettings = { settingsOpen = true },
                                        onSearch = { selected = Tab.Search },
                                        onUpload = {
                                            if (telegramConnected) cloudUploadPicker.launch(arrayOf("*/*"))
                                            else selected = Tab.Telegram
                                        },
                                        onOpenOverview = { overviewOpen = true },
                                        onRefresh = { telegramManager.refreshSavedMessages() },
                                        vaultOpenSignal = vaultSignal
                                    )
                                    Tab.Files -> LocalFilesScreen(
                                        folderStack = folderStack,
                                        hasFolder = rootUri != null,
                                        error = storageError,
                                        onChooseFolder = { folderPicker.launch(rootUri) },
                                        onNavigate = { index ->
                                            folderStack = folderStack.take(index + 1)
                                        },
                                        onOpen = { openDocument(it) }
                                    )
                                    Tab.Telegram -> if (telegramConnected) {
                                        SavedMessagesScreen(
                                            state = telegramAuthState.value,
                                            onUpload = { cloudUploadPicker.launch(arrayOf("*/*")) },
                                            onCreateFolder = { telegramManager.createFolder(it) },
                                            onOpenFolder = { telegramManager.openFolder(it) },
                                            onBackToSavedMessages = { telegramManager.openSavedMessagesFolder() },
                                            onRefresh = { telegramManager.refreshSavedMessages() },
                                            onLoadMore = { telegramManager.loadMoreSavedMessages() },
                                            onDownload = { telegramManager.downloadCloudFile(it) },
                                            onSaveToDevice = { file ->
                                                pendingExportPath = file.downloadedPath
                                                pendingExportSize = file.size
                                                cloudExportPicker.launch(file.name)
                                            },
                                            onDelete = { telegramManager.deleteCloudFile(it) },
                                            onDisconnect = {
                                                telegramManager.logout()
                                                loginCode = ""
                                                twoStepPassword = ""
                                            },
                                            onOpenCloudSearch = { cloudSearchOpen = true },
                                            onOpenCloudGallery = { cloudGalleryOpen = true },
                                            onOpenMusic = { libraryPage = "Music" }
                                        )
                                    } else ConnectTelegramScreen(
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
                                        onLoginCodeChange = { loginCode = it.filter(Char::isDigit).take(10) },
                                        twoStepPassword = twoStepPassword,
                                        onTwoStepPasswordChange = { twoStepPassword = it },
                                        onStartLogin = {
                                            val fullPhone = "+" + countryCode.filter(Char::isDigit) + phone.filter(Char::isDigit)
                                            telegramManager.startLogin(apiId, apiHash, fullPhone)
                                        },
                                        onSubmitCode = { telegramManager.submitCode(loginCode) },
                                        onSubmitPassword = { telegramManager.submitPassword(twoStepPassword) },
                                        onLogout = {
                                            telegramManager.logout()
                                            loginCode = ""
                                            twoStepPassword = ""
                                        },
                                        onBack = { selected = Tab.Home }
                                    )
                                    Tab.Search -> SearchFilesScreen(
                                        rootUri = rootUri,
                                        cloudState = telegramAuthState.value,
                                        telegramConnected = telegramConnected,
                                        onChooseFolder = { folderPicker.launch(rootUri) },
                                        onOpen = { openDocument(it) },
                                        onOpenCloudSearch = { cloudSearchOpen = true }
                                    )
                                    Tab.Tools -> ToolsScreen(
                                        animationsEnabled = animationsEnabled,
                                        rootUri = rootUri,
                                        onChooseFolder = { folderPicker.launch(rootUri) },
                                        telegramConnected = telegramConnected,
                                        onConnectTelegram = { selected = Tab.Telegram }
                                    )
                                }
                            }
                        }
                    }
                }
                Column(
                    Modifier.align(Alignment.BottomCenter)
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (musicController.current != null) {
                        MiniPlayer(
                            controller = musicController,
                            onOpen = { nowPlayingOpen = true }
                        )
                    }
                    BottomPillBar(
                        selected = selected,
                        telegramConnected = telegramConnected,
                        animationsEnabled = animationsEnabled,
                        onSelect = {
                            selected = it
                            libraryPage = null
                            settingsOpen = false
                            overviewOpen = false
                            cloudGalleryOpen = false
                            cloudSearchOpen = false
                        }
                    )
                }
            }
            if (showResponsibility) {
                ResponsibilityDialog {
                    appSettings.responsibilityShown = true
                    showResponsibility = false
                }
            }
        }
        }
    }
}

// ---------------- Files browser ----------------

private enum class SortMode { Name, Date, Size, Type }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocalFilesScreen(
    folderStack: List<DocumentFile>,
    hasFolder: Boolean,
    error: String?,
    onChooseFolder: () -> Unit,
    onNavigate: (Int) -> Unit,
    onOpen: (DocumentFile) -> Unit
) {
    val context = LocalContext.current
    val toolPrefs = remember { context.getSharedPreferences("telecloud_tool_settings", Context.MODE_PRIVATE) }
    var gridView by remember { mutableStateOf(false) }
    var sortMode by remember { mutableStateOf(SortMode.Name) }
    var sortAscending by remember { mutableStateOf(true) }
    var foldersFirst by remember { mutableStateOf(true) }
    var showSortSheet by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var showHidden by remember { mutableStateOf(toolPrefs.getBoolean("show_hidden_browser", false)) }
    var refreshKey by remember { mutableIntStateOf(0) }
    val current = folderStack.lastOrNull()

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

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 184.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (folderStack.size > 1) {
                BlackCircleButton(Icons.Default.ArrowBack, "Back", { onNavigate(folderStack.size - 2) })
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                HandHeading(
                    when {
                        !hasFolder -> "Files"
                        folderStack.size <= 1 -> "Internal Storage"
                        else -> current?.name ?: "Folder"
                    },
                    size = 27
                )
                Text(
                    if (hasFolder) "${visible.size} items" else "No folder selected",
                    color = TcMuted, fontSize = 13.sp
                )
            }
            BlackCircleButton(Icons.Default.Search, "Search in folder", { searching = !searching })
            Spacer(Modifier.width(9.dp))
            BlackCircleButton(Icons.Default.Sort, "Sort", { showSortSheet = true })
            Spacer(Modifier.width(9.dp))
            BlackCircleButton(
                if (gridView) Icons.Default.ViewList else Icons.Default.GridView,
                if (gridView) "List view" else "Grid view",
                { gridView = !gridView }
            )
            Spacer(Modifier.width(9.dp))
            var filesMenu by remember { mutableStateOf(false) }
            Box {
                BlackCircleButton(Icons.Default.MoreVert, "More options", { filesMenu = true })
                DropdownMenu(expanded = filesMenu, onDismissRequest = { filesMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (hasFolder) "Change folder" else "Choose folder") },
                        leadingIcon = { Icon(Icons.Default.CreateNewFolder, null) },
                        onClick = { filesMenu = false; onChooseFolder() }
                    )
                    DropdownMenuItem(
                        text = { Text("Show hidden files") },
                        trailingIcon = {
                            Switch(checked = showHidden, onCheckedChange = {
                                showHidden = it
                                toolPrefs.edit().putBoolean("show_hidden_browser", it).apply()
                            })
                        },
                        onClick = {
                            showHidden = !showHidden
                            toolPrefs.edit().putBoolean("show_hidden_browser", showHidden).apply()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Refresh") },
                        leadingIcon = { Icon(Icons.Default.Refresh, null) },
                        onClick = { filesMenu = false; refreshKey++ }
                    )
                }
            }
        }
        if (folderStack.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                folderStack.forEachIndexed { index, folder ->
                    if (index > 0) {
                        Icon(Icons.Default.ChevronRight, null, tint = TcMuted, modifier = Modifier.size(17.dp))
                    }
                    Text(
                        if (index == 0) "Internal Storage" else folder.name ?: "Folder",
                        color = if (index == folderStack.lastIndex) TcInk else TcMuted,
                        fontWeight = if (index == folderStack.lastIndex) FontWeight.SemiBold else FontWeight.Normal,
                        fontSize = 13.sp,
                        modifier = Modifier.clickable { onNavigate(index) }
                    )
                }
            }
        }
        if (searching) {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                singleLine = true, placeholder = { Text("Search in this folder") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear") }
                    }
                },
                shape = RoundedCornerShape(28.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = TcCard, unfocusedContainerColor = TcCard,
                    focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent
                )
            )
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
                        colors = ButtonDefaults.buttonColors(containerColor = TcInk)
                    ) { Text("Choose folder", color = Color.White) }
                }
            }
            documents == null -> LoadingState("Loading files…")
            visible.isEmpty() -> EmptyState(
                Icons.Default.FolderOpen,
                if (query.isBlank()) "This folder is empty" else "No matches",
                if (query.isBlank()) "Nothing was found in this folder."
                else "Nothing in this folder matches \"$query\"."
            )
            gridView -> LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(visible, key = { it.uri.toString() }) { doc ->
                    Column(
                        Modifier.clip(RoundedCornerShape(20.dp)).background(Color.White.copy(alpha = 0.75f))
                            .pressScaleClick(onClick = { onOpen(doc) }).padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            if (doc.isDirectory) Icons.Default.Folder
                            else fileKindIcon(fileKindOf(doc.name, false), doc.name),
                            null,
                            tint = if (doc.isDirectory) TcInk else fileKindColor(fileKindOf(doc.name, false)),
                            modifier = Modifier.size(40.dp)
                        )
                        Spacer(Modifier.height(9.dp))
                        Text(
                            displayName(doc), maxLines = 2, fontSize = 12.sp,
                            textAlign = TextAlign.Center, fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
            else -> LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(visible, key = { it.uri.toString() }) { doc ->
                    val dateFormat = remember {
                        SimpleDateFormat("d MMM yyyy", Locale.US)
                    }
                    WhiteCard(Modifier.fillMaxWidth(), onClick = { onOpen(doc) }) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (doc.isDirectory) {
                                Box(
                                    Modifier.size(52.dp).clip(RoundedCornerShape(16.dp))
                                        .background(TcSegmentTrack),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Folder, null, tint = TcInk, modifier = Modifier.size(27.dp))
                                }
                            } else {
                                FileTypeBadge(doc.name, false)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(displayName(doc), fontWeight = FontWeight.Medium, maxLines = 1)
                                Text(
                                    if (doc.isDirectory) {
                                        val modified = doc.lastModified()
                                        if (modified > 0) dateFormat.format(Date(modified)) else "Folder"
                                    } else {
                                        "${tcFormatSize(doc.length())} · " +
                                            dateFormat.format(Date(doc.lastModified()))
                                    },
                                    color = TcMuted, fontSize = 12.sp
                                )
                            }
                            Icon(Icons.Default.MoreVert, null, tint = TcMuted)
                        }
                    }
                }
            }
        }
    }

    if (showSortSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSortSheet = false },
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = TcCard,
            scrimColor = Color.Black.copy(alpha = 0.45f)
        ) {
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 34.dp)) {
                Text("Sort by", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Spacer(Modifier.height(10.dp))
                listOf(
                    SortMode.Name to "Name",
                    SortMode.Date to "Date modified",
                    SortMode.Size to "Size",
                    SortMode.Type to "Type"
                ).forEach { (mode, label) ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            if (sortMode == mode) sortAscending = !sortAscending
                            else { sortMode = mode; sortAscending = true }
                        }.padding(vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(label, modifier = Modifier.weight(1f), fontSize = 16.sp)
                        if (sortMode == mode) {
                            Icon(
                                if (sortAscending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                null, tint = TcInk
                            )
                        }
                    }
                }
                HorizontalDivider(color = TcDivider)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Show folders first", modifier = Modifier.weight(1f), fontSize = 16.sp)
                    Switch(checked = foldersFirst, onCheckedChange = { foldersFirst = it })
                }
            }
        }
    }
}

// ---------------- Search (local + cloud scopes) ----------------

@Composable
private fun SearchFilesScreen(
    rootUri: Uri?,
    cloudState: TelegramAuthUiState,
    telegramConnected: Boolean,
    onChooseFolder: () -> Unit,
    onOpen: (DocumentFile) -> Unit,
    onOpenCloudSearch: () -> Unit
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var chip by remember { mutableStateOf("All") }
    var scopeCloud by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    val chips = listOf("All", "Images", "Videos", "Audio", "Docs", "Apps", "Archives", "Folders")

    LaunchedEffect(rootUri, query, chip, scopeCloud) {
        val term = query.trim()
        if (scopeCloud || rootUri == null || (term.isBlank() && chip == "All")) {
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

    val cloudResults = cloudState.cloudFiles.filter {
        query.isBlank() || it.name.contains(query, true)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 184.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.weight(1f), singleLine = true,
                placeholder = { Text(if (scopeCloud) "Search your cloud" else "Search files and folders") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear search") }
                    }
                },
                shape = RoundedCornerShape(28.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = TcCard, unfocusedContainerColor = TcCard,
                    focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent
                )
            )
        }
        Row(
            Modifier.clip(CircleShape).background(TcSegmentTrack).padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            listOf(false to "This device", true to "Telegram cloud").forEach { (cloud, label) ->
                val active = scopeCloud == cloud
                Box(
                    Modifier.clip(CircleShape)
                        .background(if (active) TcInk else Color.Transparent)
                        .pressScaleClick(onClick = { scopeCloud = cloud })
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        label, color = if (active) Color.White else TcInk,
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (!scopeCloud) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                chips.forEach { label -> PillChip(label, chip == label) { chip = label } }
            }
            Spacer(Modifier.height(14.dp))
        }
        when {
            scopeCloud && !telegramConnected -> EmptyState(
                Icons.Default.Cloud, "Telegram is not connected",
                "Connect Telegram to search your cloud files."
            )
            scopeCloud -> {
                if (query.isBlank()) {
                    EmptyState(
                        Icons.Default.Search, "Search all your cloud files",
                        "Saved Messages, folders and linked conversations"
                    )
                } else if (cloudResults.isEmpty()) {
                    EmptyState(
                        Icons.Default.Search, "No cloud matches",
                        "No loaded cloud files match \"$query\"."
                    )
                } else {
                    Text("${cloudResults.size} cloud results", color = TcMuted, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                        items(cloudResults, key = { it.messageId }) { file ->
                            WhiteCard(Modifier.fillMaxWidth(), onClick = onOpenCloudSearch) {
                                Row(
                                    Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FileTypeBadge(file.name, false)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(file.name, fontWeight = FontWeight.Medium, maxLines = 1)
                                        Text(tcFormatSize(file.size), color = TcMuted, fontSize = 12.sp)
                                    }
                                    Icon(Icons.Default.ChevronRight, null, tint = TcMuted)
                                }
                            }
                        }
                    }
                }
            }
            rootUri == null -> {
                EmptyState(
                    Icons.Default.FolderOpen, "Choose a folder first",
                    "Pick a device folder so TeleCloud can search inside it."
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Button(
                        onClick = onChooseFolder, shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = TcInk)
                    ) { Text("Choose folder", color = Color.White) }
                }
            }
            query.isBlank() && chip == "All" -> EmptyState(
                Icons.Default.Search, "Search your files",
                "Find anything by name, type or folder."
            )
            scanning -> LoadingState("Searching your files…")
            results.isEmpty() -> EmptyState(
                Icons.Default.Search, "No matches",
                "Nothing matches \"$query\" in the selected folder."
            )
            else -> {
                Text("${results.size} results", color = TcMuted, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                    items(results, key = { it.uri.toString() }) { item ->
                        WhiteCard(Modifier.fillMaxWidth(), onClick = { onOpen(item) }) {
                            Row(
                                Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FileTypeBadge(item.name, item.isDirectory)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(item.name ?: "Unnamed", fontWeight = FontWeight.Medium, maxLines = 1)
                                    Text(
                                        if (item.isDirectory) "Folder" else tcFormatSize(item.length()),
                                        color = TcMuted, fontSize = 12.sp
                                    )
                                }
                                Icon(Icons.Default.ChevronRight, null, tint = TcMuted)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------- Telegram connect flow ----------------

private data class Country(val flag: String, val name: String, val dialCode: String)

private val Countries = listOf(
    Country("🇧🇩", "Bangladesh", "+880"), Country("🇮🇳", "India", "+91"),
    Country("🇵🇰", "Pakistan", "+92"), Country("🇳🇵", "Nepal", "+977"),
    Country("🇱🇰", "Sri Lanka", "+94"), Country("🇲🇾", "Malaysia", "+60"),
    Country("🇸🇬", "Singapore", "+65"), Country("🇮🇩", "Indonesia", "+62"),
    Country("🇵🇭", "Philippines", "+63"), Country("🇹🇭", "Thailand", "+66"),
    Country("🇻🇳", "Vietnam", "+84"), Country("🇨🇳", "China", "+86"),
    Country("🇯🇵", "Japan", "+81"), Country("🇰🇷", "South Korea", "+82"),
    Country("🇦🇪", "United Arab Emirates", "+971"), Country("🇸🇦", "Saudi Arabia", "+966"),
    Country("🇶🇦", "Qatar", "+974"), Country("🇰🇼", "Kuwait", "+965"),
    Country("🇴🇲", "Oman", "+968"), Country("🇧🇭", "Bahrain", "+973"),
    Country("🇹🇷", "Türkiye", "+90"), Country("🇬🇧", "United Kingdom", "+44"),
    Country("🇺🇸", "United States", "+1"), Country("🇨🇦", "Canada", "+1"),
    Country("🇦🇺", "Australia", "+61"), Country("🇳🇿", "New Zealand", "+64"),
    Country("🇩🇪", "Germany", "+49"), Country("🇫🇷", "France", "+33"),
    Country("🇮🇹", "Italy", "+39"), Country("🇪🇸", "Spain", "+34"),
    Country("🇳🇱", "Netherlands", "+31"), Country("🇸🇪", "Sweden", "+46"),
    Country("🇳🇴", "Norway", "+47"), Country("🇩🇰", "Denmark", "+45"),
    Country("🇫🇮", "Finland", "+358"), Country("🇵🇱", "Poland", "+48"),
    Country("🇺🇦", "Ukraine", "+380"), Country("🇷🇺", "Russia", "+7"),
    Country("🇧🇷", "Brazil", "+55"), Country("🇲🇽", "Mexico", "+52"),
    Country("🇦🇷", "Argentina", "+54"), Country("🇿🇦", "South Africa", "+27"),
    Country("🇳🇬", "Nigeria", "+234"), Country("🇰🇪", "Kenya", "+254"),
    Country("🇪🇬", "Egypt", "+20"), Country("🇲🇦", "Morocco", "+212"),
    Country("🇮🇷", "Iran", "+98"), Country("🇮🇶", "Iraq", "+964"),
    Country("🇦🇫", "Afghanistan", "+93"), Country("🇲🇲", "Myanmar", "+95")
)

@Composable
private fun ConnectTelegramScreen(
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
    onSubmitCode: () -> Unit,
    onSubmitPassword: () -> Unit,
    onLogout: () -> Unit,
    onBack: () -> Unit
) {
    var showPhoneEntry by remember { mutableStateOf(false) }
    var showCountryPicker by remember { mutableStateOf(false) }
    val stage = authState.stage
    val inLoginFlow = stage == TelegramAuthUiState.Stage.WAITING_FOR_CODE ||
        stage == TelegramAuthUiState.Stage.CHECKING_CODE ||
        stage == TelegramAuthUiState.Stage.WAITING_FOR_PASSWORD ||
        stage == TelegramAuthUiState.Stage.CHECKING_PASSWORD ||
        stage == TelegramAuthUiState.Stage.CONNECTING ||
        stage == TelegramAuthUiState.Stage.SENDING_CODE

    if (!showPhoneEntry && !inLoginFlow && stage != TelegramAuthUiState.Stage.AUTHORIZED) {
        // Landing
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp).padding(bottom = 184.dp)
        ) {
            Spacer(Modifier.height(30.dp))
            Box(
                Modifier.size(76.dp).clip(CircleShape).background(TcInk),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.Send, null, tint = Color.White, modifier = Modifier.size(36.dp)) }
            Spacer(Modifier.height(24.dp))
            HandHeading("Your Telegram,\nas a cloud drive.", size = 34)
            Spacer(Modifier.height(12.dp))
            Text(
                "Sign in once. Your files live in your own Telegram account. TeleCloud keeps the folders.",
                color = TcMuted, fontSize = 15.sp, lineHeight = 22.sp
            )
            Spacer(Modifier.height(30.dp))
            val benefits = listOf(
                Triple(Icons.Default.Lock, "Private", "Only you can see your files"),
                Triple(Icons.Default.Devices, "Everywhere", "Phone, web, Mac and iPhone"),
                Triple(Icons.Default.Cloud, "Your storage", "Uses your Telegram storage")
            )
            benefits.forEach { (icon, title, subtitle) ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(56.dp).clip(CircleShape).background(TcCard),
                        contentAlignment = Alignment.Center
                    ) { Icon(icon, null, tint = TcInk, modifier = Modifier.size(26.dp)) }
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text(subtitle, color = TcMuted, fontSize = 13.sp)
                    }
                }
            }
            Spacer(Modifier.height(36.dp))
            Box(
                Modifier.fillMaxWidth().height(64.dp).clip(CircleShape).background(TcInk)
                    .pressScaleClick(onClick = { showPhoneEntry = true })
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Connect Telegram", color = Color.White,
                        fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                        modifier = Modifier.weight(1f), textAlign = TextAlign.Center
                    )
                    Box(
                        Modifier.size(42.dp).clip(CircleShape).background(TcCard),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Send, null, tint = TcInk, modifier = Modifier.size(20.dp)) }
                }
            }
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
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding()
            .padding(horizontal = 28.dp).padding(bottom = 184.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", {
                if (inLoginFlow) onBack() else showPhoneEntry = false
            })
        }
        Spacer(Modifier.height(20.dp))

        when (stage) {
            TelegramAuthUiState.Stage.WAITING_FOR_CODE,
            TelegramAuthUiState.Stage.CHECKING_CODE -> {
                Box(
                    Modifier.size(84.dp).clip(RoundedCornerShape(26.dp)).background(TcBlue.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.ChatBubble, null, tint = Blue, modifier = Modifier.size(40.dp)) }
                Spacer(Modifier.height(20.dp))
                HandHeading("Enter the code", size = 30)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Telegram sent a login code to your signed-in Telegram app (not by SMS). Enter it here.",
                    color = TcMuted, fontSize = 15.sp, lineHeight = 22.sp
                )
                Spacer(Modifier.height(26.dp))
                CodeEntryBoxes(code = loginCode, onCodeChange = onLoginCodeChange)
                Spacer(Modifier.height(22.dp))
                val verifying = stage == TelegramAuthUiState.Stage.CHECKING_CODE
                Button(
                    onClick = onSubmitCode,
                    enabled = loginCode.length >= 4 && !verifying,
                    modifier = Modifier.fillMaxWidth().height(60.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Ink)
                ) {
                    if (verifying) {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    } else {
                        Text("Verify", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(Modifier.height(10.dp))
                TextButton(
                    onClick = onStartLogin,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) { Text("Resend code") }
            }
            TelegramAuthUiState.Stage.WAITING_FOR_PASSWORD,
            TelegramAuthUiState.Stage.CHECKING_PASSWORD -> {
                Box(
                    Modifier.size(84.dp).clip(RoundedCornerShape(26.dp)).background(TcBlue.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.Lock, null, tint = Blue, modifier = Modifier.size(40.dp)) }
                Spacer(Modifier.height(20.dp))
                HandHeading("Two-Step Verification", size = 29)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Your Telegram account is protected with a password. Enter it to finish signing in.",
                    color = TcMuted, fontSize = 15.sp, lineHeight = 22.sp
                )
                Spacer(Modifier.height(24.dp))
                OutlinedTextField(
                    value = twoStepPassword,
                    onValueChange = onTwoStepPasswordChange,
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Two-Step Verification password") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    shape = RoundedCornerShape(20.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = TcCard, unfocusedContainerColor = TcCard
                    )
                )
                Spacer(Modifier.height(18.dp))
                val verifying = stage == TelegramAuthUiState.Stage.CHECKING_PASSWORD
                Button(
                    onClick = onSubmitPassword,
                    enabled = twoStepPassword.isNotBlank() && !verifying,
                    modifier = Modifier.fillMaxWidth().height(60.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Ink)
                ) {
                    if (verifying) {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    } else {
                        Text("Verify password", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            TelegramAuthUiState.Stage.AUTHORIZED -> {
                Text(
                    "Connected: " + authState.displayName.ifBlank { "Telegram account" },
                    color = TcGreen, fontSize = 16.sp, fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(14.dp))
                OutlinedButton(
                    onClick = onLogout,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = CircleShape
                ) { Text("Disconnect Telegram", color = Ink) }
            }
            else -> {
                Box(
                    Modifier.size(84.dp).clip(RoundedCornerShape(26.dp)).background(Blue),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.Cloud, null, tint = Color.White, modifier = Modifier.size(42.dp)) }
                Spacer(Modifier.height(20.dp))
                HandHeading("Connect Telegram", size = 30)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Connect your own Telegram account. Your files stay in your Telegram Saved Messages.",
                    color = TcMuted, fontSize = 15.sp, lineHeight = 22.sp
                )
                Spacer(Modifier.height(26.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.clip(RoundedCornerShape(20.dp)).background(TcCard)
                            .border(1.dp, TcSkeleton, RoundedCornerShape(20.dp))
                            .pressScaleClick(onClick = { showCountryPicker = true })
                            .padding(horizontal = 14.dp, vertical = 18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(countryFlag, fontSize = 18.sp)
                        Spacer(Modifier.width(7.dp))
                        Text(countryCode, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Icon(Icons.Default.ArrowDropDown, null, tint = TcMuted)
                    }
                    Spacer(Modifier.width(10.dp))
                    OutlinedTextField(
                        value = phone,
                        onValueChange = onPhoneChange,
                        modifier = Modifier.weight(1f), singleLine = true,
                        label = { Text("Phone number") },
                        placeholder = { Text("1712 345678") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        shape = RoundedCornerShape(20.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = TcCard, unfocusedContainerColor = TcCard
                        )
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "Enter your Telegram phone number. Telegram will send a login code to your signed-in devices.",
                    color = TcMuted, fontSize = 13.sp, lineHeight = 19.sp
                )
                if (!apiConfigured) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Telegram login is unavailable because this app build has no API configuration.",
                        color = Color(0xFFB3261E), fontSize = 13.sp
                    )
                }
                Spacer(Modifier.height(22.dp))
                val sending = stage == TelegramAuthUiState.Stage.CONNECTING ||
                    stage == TelegramAuthUiState.Stage.SENDING_CODE
                Button(
                    onClick = onStartLogin,
                    enabled = !sending && apiConfigured &&
                        phone.filter(Char::isDigit).length >= 7 &&
                        countryCode.filter(Char::isDigit).isNotBlank(),
                    modifier = Modifier.fillMaxWidth().height(60.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Ink, disabledContainerColor = TcSkeleton
                    )
                ) {
                    if (sending) {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    } else {
                        Text("Send code", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        if (authState.message.isNotBlank()) {
            Spacer(Modifier.height(14.dp))
            Text(
                authState.message,
                color = if (stage == TelegramAuthUiState.Stage.ERROR) Color(0xFFB3261E) else TcMuted,
                fontSize = 13.sp, lineHeight = 19.sp
            )
        }
    }

    if (showCountryPicker) {
        var search by remember { mutableStateOf("") }
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCard,
            onDismissRequest = { showCountryPicker = false },
            title = { Text("Choose your country") },
            text = {
                Column {
                    OutlinedTextField(
                        value = search, onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text("Search country or code") },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        shape = RoundedCornerShape(18.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    val filtered = Countries.filter {
                        search.isBlank() || it.name.contains(search, true) ||
                            it.dialCode.contains(search)
                    }
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(filtered, key = { it.name }) { country ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    onCountrySelected(country.flag, country.dialCode)
                                    showCountryPicker = false
                                }.padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(country.flag, fontSize = 20.sp)
                                Spacer(Modifier.width(12.dp))
                                Text(country.name, modifier = Modifier.weight(1f))
                                Text(country.dialCode, color = TcMuted)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showCountryPicker = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun CodeEntryBoxes(code: String, onCodeChange: (String) -> Unit) {
    Box(Modifier.fillMaxWidth()) {
        BasicTextField(
            value = code,
            onValueChange = { onCodeChange(it.filter(Char::isDigit).take(6)) },
            modifier = Modifier.fillMaxWidth().height(64.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            cursorBrush = SolidColor(Color.Transparent),
            textStyle = androidx.compose.ui.text.TextStyle(color = Color.Transparent, fontSize = 1.sp),
            decorationBox = {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    repeat(6) { index ->
                        val digit = code.getOrNull(index)?.toString() ?: ""
                        val focused = index == code.length.coerceAtMost(5)
                        Box(
                            Modifier.weight(1f).height(64.dp)
                                .clip(RoundedCornerShape(16.dp)).background(TcCard)
                                .border(
                                    if (focused) 2.dp else 1.dp,
                                    if (focused) TcBlue else TcSkeleton,
                                    RoundedCornerShape(16.dp)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(digit, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        )
    }
}

// ---------------- Cloud (Saved Messages + folders) ----------------

@Composable
private fun SavedMessagesScreen(
    state: TelegramAuthUiState,
    onUpload: () -> Unit,
    onCreateFolder: (String) -> Unit,
    onOpenFolder: (Long) -> Unit,
    onBackToSavedMessages: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onDownload: (Int) -> Unit,
    onSaveToDevice: (TelegramCloudFile) -> Unit,
    onDelete: (Long) -> Unit,
    onDisconnect: () -> Unit,
    onOpenCloudSearch: () -> Unit,
    onOpenCloudGallery: () -> Unit,
    onOpenMusic: () -> Unit
) {
    var showCreateFolder by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var gridView by remember { mutableStateOf(false) }
    var sortBySize by remember { mutableStateOf(false) }
    val activeFolder = state.folders.firstOrNull { it.chatId == state.activeFolderId }
    val files = if (sortBySize) state.cloudFiles.sortedByDescending { it.size } else state.cloudFiles

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(bottom = 184.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (activeFolder != null) {
                BlackCircleButton(Icons.Default.ArrowBack, "Back to Saved Messages", onBackToSavedMessages, size = 42)
            }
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
                    DropdownMenuItem(text = { Text("Refresh") }, onClick = { overflow = false; onRefresh() })
                    DropdownMenuItem(text = { Text("Disconnect Telegram") }, onClick = { overflow = false; onDisconnect() })
                }
            }
        }
        HandHeading(activeFolder?.title ?: "Cloud", size = 30)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(TcGreen))
            Spacer(Modifier.width(7.dp))
            Text(
                state.displayName.ifBlank { "Telegram connected" } +
                    if (activeFolder != null) " · ${activeFolder.kind}" else " · Saved Messages",
                color = TcMuted, fontSize = 13.sp, maxLines = 1
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier.weight(1f).height(56.dp).clip(CircleShape).background(TcInk)
                    .pressScaleClick(onClick = onUpload).padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Upload", color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(TcCard),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.CloudUpload, null, tint = TcInk, modifier = Modifier.size(19.dp)) }
                }
            }
            Box(
                Modifier.weight(1f).height(56.dp).clip(CircleShape).background(TcCard)
                    .pressScaleClick(onClick = { newFolderName = ""; showCreateFolder = true }),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CreateNewFolder, null, tint = TcInk, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("New folder", color = TcInk, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (activeFolder != null) {
            Spacer(Modifier.height(14.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PillChip("Cloud", false) { onBackToSavedMessages() }
                Icon(Icons.Default.ChevronRight, null, tint = TcMuted, modifier = Modifier.size(18.dp))
                PillChip(activeFolder.title, true) {}
            }
        }
        if (state.message.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(
                state.message,
                color = if (state.message.contains("failed", true) ||
                    state.message.contains("could not", true)
                ) Color(0xFFB3261E) else TcMuted,
                fontSize = 13.sp
            )
        }

        if (activeFolder == null) {
            SectionLabel("Folders · ${state.folders.size}")
            if (state.cloudLoading && state.folders.isEmpty() && files.isEmpty()) {
                CloudSkeletonRows()
            } else if (state.folders.isEmpty()) {
                WhiteCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp)) {
                        Text("No linked folders yet", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Groups and channels created by your Telegram account appear here. " +
                                "Tap New folder to create a private one.",
                            color = TcMuted, fontSize = 13.sp, lineHeight = 19.sp
                        )
                    }
                }
            } else {
                val rows = (state.folders.size + 1) / 2
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxWidth().height((rows * 132).dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    userScrollEnabled = false
                ) {
                    items(state.folders, key = { it.chatId }) { folder ->
                        Column(
                            Modifier.height(122.dp).clip(RoundedCornerShape(24.dp))
                                .background(TcCard)
                                .pressScaleClick(onClick = { onOpenFolder(folder.chatId) })
                                .padding(14.dp)
                        ) {
                            Icon(Icons.Default.Folder, null, tint = TcInk, modifier = Modifier.size(38.dp))
                            Spacer(Modifier.height(10.dp))
                            Text(folder.title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(folder.kind, color = TcMuted, fontSize = 12.sp)
                        }
                    }
                }
            }
            SectionLabel("Saved Messages")
        } else {
            SectionLabel("Files in ${activeFolder.title}")
        }

        if (state.cloudLoading) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = TcInk)
            Spacer(Modifier.height(12.dp))
        }
        if (files.isEmpty()) {
            if (state.cloudLoading) {
                CloudSkeletonRows()
            } else {
                EmptyState(
                    Icons.Default.Cloud,
                    if (activeFolder != null) "No files here yet" else "No files in Saved Messages",
                    "Upload a file to store it in your Telegram account."
                )
                if (state.canLoadMore) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        OutlinedButton(onClick = onLoadMore, shape = CircleShape) {
                            Text("Load older messages", color = TcInk)
                        }
                    }
                }
            }
        } else if (gridView) {
            val rows = (files.size + 2) / 3
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxWidth().height((rows * 132).dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                userScrollEnabled = false
            ) {
                items(files, key = { it.messageId }) { file ->
                    Column(
                        Modifier.clip(RoundedCornerShape(20.dp)).background(TcCard)
                            .padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        FileTypeBadge(file.name, false, size = 48)
                        Spacer(Modifier.height(8.dp))
                        Text(file.name, maxLines = 2, fontSize = 11.sp, textAlign = TextAlign.Center)
                        Text(tcFormatSize(file.size), color = TcMuted, fontSize = 11.sp)
                    }
                }
            }
            if (state.canLoadMore) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = onLoadMore, enabled = !state.cloudLoading,
                    modifier = Modifier.fillMaxWidth(), shape = CircleShape
                ) { Text(if (state.cloudLoading) "Loading…" else "Load older messages", color = TcInk) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                files.forEach { file ->
                    WhiteCard(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FileTypeBadge(file.name, false)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(file.name, fontWeight = FontWeight.Medium, maxLines = 1)
                                Text(tcFormatSize(file.size), color = TcMuted, fontSize = 12.sp)
                                if (file.progress in 1..99) {
                                    Spacer(Modifier.height(5.dp))
                                    LinearProgressIndicator(
                                        progress = { file.progress / 100f },
                                        modifier = Modifier.fillMaxWidth(), color = TcInk
                                    )
                                } else if (file.progress == 100) {
                                    Text("Downloaded", color = TcGreen, fontSize = 11.sp)
                                }
                            }
                            if (file.progress == 100 && file.downloadedPath.isNotBlank()) {
                                IconButton(onClick = { onSaveToDevice(file) }) {
                                    Icon(Icons.Default.SaveAlt, "Save to device")
                                }
                            } else {
                                IconButton(
                                    onClick = { onDownload(file.fileId) },
                                    enabled = file.progress !in 1..99
                                ) {
                                    Icon(
                                        if (file.progress in 1..99) Icons.Default.Downloading
                                        else Icons.Default.Download,
                                        "Download"
                                    )
                                }
                            }
                            IconButton(onClick = { onDelete(file.messageId) }) {
                                Icon(
                                    Icons.Default.DeleteOutline,
                                    "Delete from Telegram",
                                    tint = Color(0xFFB3261E)
                                )
                            }
                        }
                    }
                }
                if (state.canLoadMore) {
                    OutlinedButton(
                        onClick = onLoadMore, enabled = !state.cloudLoading,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        shape = CircleShape
                    ) {
                        Text(if (state.cloudLoading) "Loading…" else "Load older messages", color = TcInk)
                    }
                }
            }
        }
    }
    if (showCreateFolder) {
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcCard,
            onDismissRequest = { showCreateFolder = false },
            title = { Text("Create private folder") },
            text = {
                Column {
                    Text("A new private Telegram group will be created for this folder.", color = TcMuted, fontSize = 13.sp)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = newFolderName,
                        onValueChange = { newFolderName = it.take(80) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Folder name") },
                        placeholder = { Text("e.g. Photos, Documents") }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = newFolderName.trim()
                    if (name.isNotBlank()) onCreateFolder(name)
                    showCreateFolder = false
                }, enabled = newFolderName.isNotBlank()) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreateFolder = false }) { Text("Cancel") } }
        )
    }
}

// ---------------- Bottom pill navigation ----------------

@Composable
private fun BottomPillBar(
    selected: Tab,
    telegramConnected: Boolean,
    animationsEnabled: Boolean,
    onSelect: (Tab) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().height(56.dp)
            .shadow(10.dp, CircleShape, clip = false)
            .clip(CircleShape).background(TcCard)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        NavItem(Tab.Home, selected, Icons.Default.Home, "Home", animationsEnabled, onSelect)
        NavItem(Tab.Files, selected, Icons.Default.Folder, "Files", animationsEnabled, onSelect)
        NavItem(
            Tab.Telegram, selected, Icons.Default.Send, "Telegram",
            animationsEnabled, onSelect, showDot = telegramConnected
        )
        NavItem(Tab.Search, selected, Icons.Default.Search, "Search", animationsEnabled, onSelect)
        NavItem(Tab.Tools, selected, Icons.Default.GridView, "Tools", animationsEnabled, onSelect)
    }
}

@Composable
private fun NavItem(
    tab: Tab,
    selected: Tab,
    icon: ImageVector,
    label: String,
    animationsEnabled: Boolean,
    onSelect: (Tab) -> Unit,
    showDot: Boolean = false
) {
    val active = tab == selected
    val centre = tab == Tab.Telegram
    // Selected centre tab is a black circle (plane only, no label) that
    // slightly overflows the 56dp bar; other selected tabs are a ~64x44dp
    // black pill with icon + label. Width animates via animateContentSize.
    Box(
        Modifier
            .animateContentSize(tween(if (animationsEnabled) 200 else 0))
            .then(
                if (centre && active) Modifier.size(48.dp)
                else Modifier.height(44.dp)
            )
            .clip(CircleShape)
            .background(if (active) TcInk else Color.Transparent)
            .pressScaleClick(onClick = { onSelect(tab) })
            .then(
                if (centre && active) Modifier
                else Modifier.padding(horizontal = if (active) 14.dp else 12.dp)
            ),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(contentAlignment = Alignment.TopEnd) {
                Icon(
                    icon, label,
                    tint = if (active) Color.White else Color(0xFF5B6270),
                    modifier = Modifier.size(if (centre) 26.dp else 24.dp)
                )
                if (showDot) {
                    Box(
                        Modifier.size(10.dp).clip(CircleShape).background(TcGreen)
                            .border(1.5.dp, if (active) TcInk else TcCard, CircleShape)
                    )
                }
            }
            AnimatedVisibility(
                visible = active && !centre,
                enter = if (animationsEnabled) fadeIn(tween(200)) else fadeIn(tween(0)),
                exit = if (animationsEnabled) fadeOut(tween(150)) else fadeOut(tween(0))
            ) {
                Row {
                    Spacer(Modifier.width(7.dp))
                    Text(label, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            }
        }
    }
}
