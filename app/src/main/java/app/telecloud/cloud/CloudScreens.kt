package app.telecloud.cloud

import android.content.Intent
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar
import java.util.Locale

private fun cloudKind(file: TelegramCloudFile): FileKind = when {
    file.mimeType.startsWith("image/") -> FileKind.Images
    file.mimeType.startsWith("video/") -> FileKind.Videos
    file.mimeType.startsWith("audio/") -> FileKind.Audio
    file.mimeType.contains("pdf") || file.mimeType.contains("document") ||
        file.mimeType.startsWith("text/") -> FileKind.Docs
    file.name.endsWith(".apk", true) -> FileKind.Apps
    file.mimeType.contains("zip") || file.mimeType.contains("archive") -> FileKind.Archives
    else -> fileKindOf(file.name, false)
}

@Composable
fun CloudSkeletonRows() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        repeat(4) {
            WhiteCard(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).tcShimmer())
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Box(Modifier.width(170.dp).height(14.dp).clip(CircleShape).tcShimmer())
                        Spacer(Modifier.height(8.dp))
                        Box(Modifier.width(100.dp).height(11.dp).clip(CircleShape).tcShimmer())
                    }
                }
            }
        }
    }
}

@Composable
fun ResponsibilityDialog(onDismiss: () -> Unit) {
    TcAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Shield, null, tint = TcInkNow, modifier = Modifier.size(40.dp)) },
        title = { Text("Your Telegram account, your responsibility") },
        text = { ResponsibilityBullets() },
        confirmButton = {
            Button(
                onClick = onDismiss, shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = TcSelectedNow),
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) { Text("I understand", color = TcSelectedFgNow, fontWeight = FontWeight.SemiBold) }
        }
    )
}

@Composable
fun CloudOverviewScreen(
    state: TelegramAuthUiState,
    folderCount: Int,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenGallery: () -> Unit,
    onBackUpEntirePhone: () -> Unit,
    // HTML destinations for structure tiles and by-type rows. Optional
    // so existing callers keep compiling; wire them in MainActivity to
    // the Cloud tab, People, Saved Messages and Music routes.
    onOpenCloud: () -> Unit = {},
    onOpenPeople: () -> Unit = {},
    onOpenSaved: () -> Unit = {},
    onOpenMusic: () -> Unit = {},
    onOpenType: (String) -> Unit = {}
) {
    val context0 = LocalContext.current
    val overviewStorage = remember { TelegramStorage.get(context0) }
    // Real counts come from paging Saved Messages history, not only
    // the page the Cloud tab happened to load. Until that finishes
    // (or if it fails) the loaded files are shown and labelled
    // loaded-only; no sample number is ever shown.
    var historyFiles by remember { mutableStateOf<List<TelegramCloudFile>?>(null) }
    var historyComplete by remember { mutableStateOf(false) }
    var historyLoading by remember { mutableStateOf(true) }
    var savedTotal by remember { mutableStateOf<Int?>(null) }
    var autoSyncRow by remember { mutableStateOf<PhotoAutoSyncRowData?>(null) }
    var overviewReload by remember { mutableIntStateOf(0) }
    LaunchedEffect(overviewReload) {
        historyLoading = true
        overviewStorage.listSavedMessagesFiles { result ->
            historyLoading = false
            if (result is StorageResult.Success) {
                historyFiles = result.value.files
                historyComplete = result.value.complete
            }
        }
        overviewStorage.savedMessagesFileCount { savedTotal = it }
        overviewStorage.photoAutoSyncRowData { autoSyncRow = it }
    }
    val files = remember(state.cloudFiles, historyFiles) {
        val byId = linkedMapOf<Long, TelegramCloudFile>()
        state.cloudFiles.forEach { byId[it.messageId] = it }
        historyFiles?.forEach { byId[it.messageId] = it }
        byId.values.toList()
    }
    val countsComplete = historyComplete && !state.canLoadMore
    val knownBytes = files.sumOf { it.size.coerceAtLeast(0L) }
    val storage = remember { phoneStorage() }
    val byKind = files.groupBy { cloudKind(it) }
        .mapValues { entry -> entry.value.size to entry.value.sumOf { it.size.coerceAtLeast(0L) } }
    val kindOrder = listOf(
        FileKind.Images, FileKind.Videos, FileKind.Audio, FileKind.Docs,
        FileKind.Apps, FileKind.Archives, FileKind.Other
    )
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localFolders = remember { CloudFolderStore(context).load() }
    // Linked chats are the user's other Telegram chats only: the
    // TeleCloud groups themselves (and any old TeleCloud channel or
    // duplicate still being migrated) never count or show there.
    val teleCloudTitles = StorageCategory.entries.map { it.roomTitle }.toSet() +
        TelegramStorage.ALL_BACKUP_TITLE
    val teleCloudRoomIds =
        TelegramStorage.get(context).layout().allRoomChatIds.toSet()
    val linkedChats = state.folders.filter {
        it.chatId !in teleCloudRoomIds && it.title !in teleCloudTitles
    }
    val mainFolderCount = localFolders.count { it.parentId == null }
    val subFolderCount = localFolders.size - mainFolderCount
    var updatedLine by remember { mutableStateOf("Updated just now") }
    var backupPreparing by remember { mutableStateOf(false) }
    var refreshTurns by remember { mutableIntStateOf(0) }
    val refreshRotation by animateFloatAsState(
        refreshTurns * 360f, tween(800, easing = androidx.compose.animation.core.LinearEasing), label = "overviewRefreshSpin"
    )
    fun refreshOverview() {
        onRefresh()
        overviewReload++
        refreshTurns++
        scope.launch {
            delay(850)
            updatedLine = "Updated just now · ${files.size} files"
            Toast.makeText(context, "Overview refreshed", Toast.LENGTH_SHORT).show()
        }
    }
    val kindLabels = mapOf(
        FileKind.Images to "Photos", FileKind.Videos to "Videos", FileKind.Audio to "Audio",
        FileKind.Docs to "Documents", FileKind.Apps to "APKs", FileKind.Archives to "Archives",
        FileKind.Other to "Other", FileKind.Folders to "Folders"
    )

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(bottom = tcScreenBottomPadding())
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("Cloud overview", size = 24)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(updatedLine, color = TcMutedNow, fontSize = 13.5.sp)
                    Text(
                        " · Refresh", color = TcInkNow, fontSize = 15.sp,
                        modifier = Modifier.pressScaleClick(onClick = { refreshOverview() })
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }
            BlackCircleButton(
                Icons.Default.Refresh, "Refresh", { refreshOverview() },
                modifier = Modifier.graphicsLayer { rotationZ = refreshRotation }
            )
        }
        Spacer(Modifier.height(10.dp))
        Column(
            Modifier.fillMaxWidth()
                // HTML .darkcard final cascade: --dark-glass
                // gradient + dark-line border, no backdrop blur
                // in-flow (HTML:622,692,2588).
                .tcGlassSurface(
                    RoundedCornerShape(30.dp),
                    fillColors = tcCurrentPalette().darkGlass,
                    borderColor = tcCurrentPalette().darkLine
                )
                .padding(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // HTML .darkcard .logo holds the TeleCloud logo
                // image, not a cloud icon (HTML:1507).
                TeleCloudLogo(Modifier.size(44.dp), cornerRadius = 13.dp)
                Spacer(Modifier.width(12.dp))
                Text(
                    "Used in TeleCloud", color = Color(0xFFA7B4C4),
                    fontSize = 15.5.sp, modifier = Modifier.weight(1f)
                )
                Box(
                    Modifier.clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .padding(horizontal = 13.dp, vertical = 5.dp)
                ) {
                    Text(
                        "FREE", color = Color.White, fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(tcFormatSize(knownBytes), color = Color.White, fontSize = 38.sp, fontWeight = FontWeight.Bold)
            Text(
                if (countsComplete) "${files.size} files"
                else "${files.size} files loaded",
                color = Color(0xFFA7B4C4), fontSize = 15.5.sp
            )
            Spacer(Modifier.height(13.dp))
            Text(
                "Unlimited storage, files live in your own Telegram account, with no quota.",
                color = Color(0xFFA7B4C4), fontSize = 15.5.sp, lineHeight = 22.sp
            )
            if (state.cloudLoading || historyLoading) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Color.White)
            }
        }

        Spacer(Modifier.height(14.dp))
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp)) {
                OvCardTitle("Structure")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StructureTile("Main folders", "$mainFolderCount", Modifier.weight(1f), onOpenCloud)
                    StructureTile("Subfolders", "$subFolderCount", Modifier.weight(1f), onOpenCloud)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StructureTile("Linked chats", "${linkedChats.size}", Modifier.weight(1f), onOpenPeople)
                    StructureTile(
                        "In Saved Messages",
                        savedTotal?.toString()
                            ?: if (historyLoading) "Loading" else "${files.size}",
                        Modifier.weight(1f), onOpenSaved
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp)) {
                OvCardTitle("By type")
                if (knownBytes > 0) {
                    Row(
                        Modifier.fillMaxWidth().height(9.dp).clip(CircleShape)
                            .background(TcSegmentTrack)
                    ) {
                        kindOrder.forEach { kind ->
                            val bytes = byKind[kind]?.second ?: 0L
                            if (bytes > 0) {
                                Box(
                                    Modifier.fillMaxHeight()
                                        .weight(bytes.toFloat() / knownBytes.toFloat())
                                        .background(ovSegmentColor(kind))
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }
                kindOrder.forEach { kind ->
                    val (count, bytes) = byKind[kind] ?: (0 to 0L)
                    val percent = if (knownBytes > 0) (bytes * 100 / knownBytes).toInt() else 0
                    val tint = ovKindTint(kind)
                    Row(
                        Modifier.fillMaxWidth()
                            .pressScaleClick(onClick = {
                                when (kind) {
                                    FileKind.Images, FileKind.Videos -> onOpenGallery()
                                    FileKind.Audio -> onOpenMusic()
                                    else -> onOpenType(kindLabels[kind] ?: kind.label)
                                }
                            })
                            .padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                                .background(tint.first),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(fileKindIcon(kind, null), null, tint = tint.second, modifier = Modifier.size(22.dp))
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                kindLabels[kind] ?: kind.label,
                                fontWeight = FontWeight.SemiBold, fontSize = 18.sp
                            )
                            Text("$count files · $percent%", color = TcMutedNow, fontSize = 14.sp)
                        }
                        Text(tcFormatSize(bytes), fontSize = 15.sp)
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                    }
                }
            }
        }

        OvSectionLabel("Largest folders")
        val folderStats = rememberFolderStats(
            localFolders.map { it.id },
            enabled = state.stage == TelegramAuthUiState.Stage.AUTHORIZED
        )
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                if (localFolders.isEmpty()) {
                    Text(
                        "No TeleCloud folders yet.",
                        color = TcMutedNow, fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    // Largest by real Telegram size once stats load;
                    // before that, folder order with a syncing label.
                    val largestFolders = localFolders
                        .sortedByDescending {
                            folderStats[it.id]?.totalBytes ?: -1L
                        }
                        .take(2)
                    largestFolders.forEach { folder ->
                        val stats = folderStats[folder.id]
                        Row(
                            Modifier.fillMaxWidth()
                                .pressScaleClick(onClick = onOpenCloud)
                                .padding(vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFFE3EEFF)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.Folder, null,
                                    tint = Color(0xFF2F6FE0),
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    folder.name, fontWeight = FontWeight.SemiBold,
                                    fontSize = 18.sp, maxLines = 1
                                )
                                Text(
                                    when {
                                        stats == null -> "Syncing\u2026"
                                        stats.complete -> "${stats.fileCount} files"
                                        else -> "${stats.fileCount}+ files"
                                    },
                                    color = TcMutedNow, fontSize = 14.sp
                                )
                            }
                            if (stats != null) {
                                Text(tcFormatSize(stats.totalBytes), fontSize = 15.sp)
                                Spacer(Modifier.width(6.dp))
                            }
                            Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                        }
                    }
                }
            }
        }

        OvSectionLabel("Largest files")
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                val largest = files.sortedByDescending { it.size }.take(2)
                if (largest.isEmpty()) {
                    Text("No cloud files loaded yet.", color = TcMutedNow, modifier = Modifier.padding(8.dp))
                }
                largest.forEach { file ->
                    val kind = cloudKind(file)
                    Row(
                        Modifier.fillMaxWidth()
                            .pressScaleClick(onClick = {
                                if (kind == FileKind.Images || kind == FileKind.Videos) {
                                    onOpenGallery()
                                } else onOpenSaved()
                            })
                            .padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                                .background(
                                    Brush.linearGradient(
                                        when (kind) {
                                            FileKind.Archives -> listOf(
                                                Color(0xFF5B6B80), Color(0xFF39465A)
                                            )
                                            FileKind.Videos -> listOf(
                                                Color(0xFF9A7BFF), Color(0xFF4A3AFF)
                                            )
                                            else -> listOf(
                                                fileKindColor(kind).copy(alpha = 0.75f),
                                                fileKindColor(kind)
                                            )
                                        }
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                fileKindIcon(kind, file.name), null, tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                file.name, maxLines = 1, fontWeight = FontWeight.SemiBold,
                                fontSize = 18.sp
                            )
                            Text(
                                "${ovKindSingular(kind)} · in Saved Messages",
                                color = TcMutedNow, fontSize = 14.sp
                            )
                        }
                        Text(tcFormatSize(file.size), fontSize = 15.sp)
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                    }
                }
            }
        }

        OvSectionLabel("Activity")
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp)) {
                // Real activity from Telegram message dates on the
                // loaded files: last 7 days, and this calendar month
                // with its real total size, as in the HTML tiles.
                val nowSec = System.currentTimeMillis() / 1000L
                val weekStart = nowSec - 7L * 24L * 60L * 60L
                val monthStart = remember {
                    Calendar.getInstance().apply {
                        set(Calendar.DAY_OF_MONTH, 1)
                        set(Calendar.HOUR_OF_DAY, 0)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis / 1000L
                }
                val dated = files.filter { it.dateEpochSeconds > 0 }
                val weekCount = dated.count { it.dateEpochSeconds >= weekStart }
                val monthFiles = dated.filter { it.dateEpochSeconds >= monthStart }
                val monthBytes = monthFiles.sumOf { it.size.coerceAtLeast(0L) }
                val activityLoading = historyLoading && dated.isEmpty()
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StructureTile(
                        "Uploaded this week",
                        if (activityLoading) "Loading" else "$weekCount",
                        Modifier.weight(1f)
                    )
                    StructureTile(
                        "Uploaded this month \u00B7 ${tcFormatSize(monthBytes)}",
                        if (activityLoading) "Loading" else "${monthFiles.size}",
                        Modifier.weight(1f)
                    )
                }
            }
        }

        OvSectionLabel("Phone vs cloud")
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("Phone storage", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text(
                        "${tcFormatSize((storage.total - storage.used).coerceAtLeast(0L))} free",
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { storage.percent / 100f },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                    color = TcInkNow, trackColor = TcSegmentTrack
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "${tcFormatSize(storage.used)} of ${tcFormatSize(storage.total)} used",
                    color = TcMutedNow, fontSize = 13.sp
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(TcGreen))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            autoSyncRow == null -> "Checking backed-up photos\u2026"
                            autoSyncRow!!.pendingPhotos != null &&
                                autoSyncRow!!.pendingPhotos!! > 0 ->
                                "${autoSyncRow!!.photosBackedUp} photos backed up " +
                                    "from this phone \u00B7 " +
                                    "${autoSyncRow!!.pendingPhotos} waiting"
                            else ->
                                "${autoSyncRow!!.photosBackedUp} photos backed up from this phone"
                        },
                        color = TcMutedNow, fontSize = 13.sp
                    )
                }
                Spacer(Modifier.height(16.dp))
                Box(
                    Modifier.fillMaxWidth().height(56.dp).clip(CircleShape).background(TcSelectedNow)
                        .pressScaleClick(onClick = {
                            if (!backupPreparing) {
                                backupPreparing = true
                                onBackUpEntirePhone()
                                scope.launch {
                                    delay(850)
                                    backupPreparing = false
                                }
                            }
                        }),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Back up entire phone", color = TcSelectedFgNow,
                            fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Box(
                            Modifier.clip(CircleShape)
                                .background(TcSelectedFgNow.copy(alpha = 0.14f))
                                .padding(horizontal = 13.dp, vertical = 5.dp)
                        ) {
                            Text(
                                "FREE", color = TcSelectedFgNow, fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp
                            )
                        }
                    }
                }
                if (backupPreparing) {
                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(
                        Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                        color = TcInkNow, trackColor = TcSegmentTrack
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("Preparing\u2026", color = TcMutedNow, fontSize = 13.sp)
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

/**
 * Cloud root screen, separate from Home, as in the HTML cloud
 * screen: actrow (back, search, gallery, music, sort, view, more),
 * Cloud title, connected line, Upload / New folder pills, Syncing
 * skeleton while real counts load, Folders label with count and
 * Overview, 2-column folder grid (or list), then the Saved Messages
 * card with the Saved Messages and Photo auto-sync rows. Folder
 * counts, the Saved Messages total and the auto-sync row all come
 * from Telegram / the auto-sync store; while they load the skeleton
 * or a syncing label shows, never a sample number.
 *
 * MainActivity integration: add a "Cloud" route (Telegram tab when
 * connected, per the HTML navigation map) showing this screen;
 * onOpenFolder opens that folder, onUpload starts the upload
 * picker, onOpenSaved opens Saved Messages.
 */
@Composable
fun CloudRootScreen(
    state: TelegramAuthUiState,
    telegramConnected: Boolean,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onGallery: () -> Unit,
    onMusic: () -> Unit,
    onOverview: () -> Unit,
    onUpload: () -> Unit,
    onOpenFolder: (TeleCloudFolder) -> Unit,
    onOpenSaved: () -> Unit,
    onRefresh: () -> Unit = {},
    onSignOut: (() -> Unit)? = null,
    onOpenPhotosBackup: (() -> Unit)? = null,
    creationContext: String? = null
) {
    val context = LocalContext.current
    val store = remember { CloudFolderStore(context) }
    var folders by remember { mutableStateOf(store.load()) }
    val rootFolders = folders.filter { it.parentId == null }
    var sortMostFiles by remember { mutableStateOf(false) }
    var gridView by remember { mutableStateOf(true) }
    var sortOpen by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var autoSyncSheet by remember { mutableStateOf(false) }
    var savedTotal by remember { mutableStateOf<Int?>(null) }
    var savedTotalLoading by remember { mutableStateOf(true) }
    var autoSyncRow by remember { mutableStateOf<PhotoAutoSyncRowData?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val storage = remember { TelegramStorage.get(context) }

    LaunchedEffect(reload, telegramConnected) {
        if (telegramConnected) {
            savedTotalLoading = true
            storage.savedMessagesFileCount {
                savedTotal = it
                savedTotalLoading = false
            }
            storage.photoAutoSyncRowData { autoSyncRow = it }
        } else {
            savedTotalLoading = false
        }
    }
    val folderStats = rememberFolderStats(
        rootFolders.map { it.id }, enabled = telegramConnected
    )
    val syncing = telegramConnected &&
        (state.cloudLoading || savedTotalLoading ||
            (rootFolders.isNotEmpty() && folderStats.isEmpty()))
    val shownFolders = if (sortMostFiles) {
        rootFolders.sortedByDescending { folderStats[it.id]?.fileCount ?: -1 }
    } else {
        rootFolders.sortedBy { it.name.lowercase() }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(bottom = tcScreenBottomPadding())
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack, size = 40)
            Spacer(Modifier.weight(1f))
            BlackCircleButton(Icons.Default.Search, "Search cloud", onSearch, size = 40)
            BlackCircleButton(Icons.Default.Image, "Cloud gallery", onGallery, size = 40)
            BlackCircleButton(Icons.Default.MusicNote, "Cloud music", onMusic, size = 40)
            Box {
                BlackCircleButton(
                    Icons.Default.Sort, "Sort cloud folders",
                    { sortOpen = true }, size = 40
                )
                DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Name (A-Z)") },
                        onClick = {
                            sortOpen = false
                            sortMostFiles = false
                            Toast.makeText(
                                context, "Cloud folders sorted", Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Most files first") },
                        onClick = {
                            sortOpen = false
                            sortMostFiles = true
                            Toast.makeText(
                                context, "Cloud folders sorted", Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
            }
            BlackCircleButton(
                if (gridView) Icons.Default.ViewList else Icons.Default.GridView,
                "List or grid",
                {
                    gridView = !gridView
                    Toast.makeText(
                        context,
                        if (gridView) "Grid view" else "List view",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                size = 40
            )
            Box {
                BlackCircleButton(
                    Icons.Default.MoreVert, "More cloud options",
                    { moreOpen = true }, size = 40
                )
                DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Cloud overview") },
                        onClick = { moreOpen = false; onOverview() }
                    )
                    DropdownMenuItem(
                        text = { Text("Refresh cloud") },
                        onClick = {
                            moreOpen = false
                            onRefresh()
                            reload++
                            folders = store.load()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Saved Messages") },
                        onClick = { moreOpen = false; onOpenSaved() }
                    )
                    if (onSignOut != null) {
                        DropdownMenuItem(
                            text = { Text("Sign out of Telegram", color = Color(0xFFB3261E)) },
                            onClick = { moreOpen = false; onSignOut() }
                        )
                    }
                }
            }
        }
        HandHeading("Cloud", size = 27)
        Row(
            Modifier.padding(top = 3.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(10.dp).clip(CircleShape)
                    .background(if (telegramConnected) TcGreen else TcMutedNow)
            )
            Spacer(Modifier.width(7.dp))
            Text(
                if (telegramConnected) "Connected · TeleCloud account"
                else "Not connected",
                color = TcMutedNow, fontSize = 16.sp
            )
        }
        Row(
            Modifier.padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            Box(
                Modifier.weight(1f).height(52.dp).clip(CircleShape)
                    .background(TcSelectedNow)
                    .pressScaleClick(onClick = onUpload)
                    .padding(start = 20.dp, end = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Upload", color = TcSelectedFgNow,
                        fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(TcCardNow),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.CloudUpload, null, tint = TcInkNow,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }
            Box(
                Modifier.weight(1f).height(52.dp).clip(CircleShape)
                    .background(TcCardNow)
                    .border(1.5.dp, Color(0xFFD5DDE6), CircleShape)
                    .pressScaleClick(onClick = { showCreate = true }),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Folder, null, tint = TcInkNow,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "New folder", color = TcInkNow,
                        fontWeight = FontWeight.SemiBold, fontSize = 16.sp
                    )
                }
            }
        }

        if (syncing) {
            OvSectionLabel("Syncing\u2026")
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(4) {
                    Box(
                        Modifier.fillMaxWidth().height(74.dp)
                            .clip(RoundedCornerShape(14.dp)).tcShimmer()
                    )
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Folders", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "${rootFolders.size}", color = TcMutedNow, fontSize = 16.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "Overview", color = TcMutedNow, fontSize = 16.sp,
                    modifier = Modifier.pressScaleClick(onClick = onOverview)
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
            if (shownFolders.isEmpty()) {
                EmptyState(
                    Icons.Default.FolderOpen, "No folders yet",
                    "Create a folder, or upload a file and TeleCloud will start one for you."
                )
            } else if (gridView) {
                shownFolders.chunked(2).forEach { rowFolders ->
                    Row(horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                        rowFolders.forEach { folder ->
                            CloudRootFolderCard(
                                folder = folder,
                                stats = folderStats[folder.id],
                                telegramConnected = telegramConnected,
                                modifier = Modifier.weight(1f),
                                onOpen = { onOpenFolder(folder) }
                            )
                        }
                        if (rowFolders.size == 1) Spacer(Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(13.dp))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    shownFolders.forEach { folder ->
                        WhiteCard(
                            Modifier.fillMaxWidth(),
                            onClick = { onOpenFolder(folder) }
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Folder, null,
                                    tint = Color(folder.colorArgb),
                                    modifier = Modifier.size(40.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        folder.name, maxLines = 1,
                                        fontWeight = FontWeight.Bold, fontSize = 17.sp
                                    )
                                    Text(
                                        cloudFolderCountLabel(
                                            folderStats[folder.id], telegramConnected
                                        ),
                                        color = TcMutedNow, fontSize = 14.sp
                                    )
                                }
                                Icon(
                                    Icons.Default.ChevronRight, null, tint = TcMutedNow
                                )
                            }
                        }
                    }
                }
            }

            OvSectionLabel("Saved Messages")
            WhiteCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Row(
                        Modifier.fillMaxWidth()
                            .pressScaleClick(onClick = onOpenSaved)
                            .padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(48.dp).clip(RoundedCornerShape(15.dp))
                                .background(Color(0xFFE3EEFF)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Send, null, tint = Color(0xFF2F6FE0),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Saved Messages", fontWeight = FontWeight.SemiBold,
                                fontSize = 17.sp
                            )
                            Text(
                                when {
                                    !telegramConnected -> "Connect Telegram to sync"
                                    savedTotal != null -> "$savedTotal files · synced"
                                    savedTotalLoading -> "Syncing\u2026"
                                    else -> "${state.cloudFiles.size} files loaded"
                                },
                                color = TcMutedNow, fontSize = 14.sp
                            )
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                    }
                    HorizontalDivider(color = TcDividerNow)
                    Row(
                        Modifier.fillMaxWidth()
                            .pressScaleClick(onClick = { autoSyncSheet = true })
                            .padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(48.dp).clip(RoundedCornerShape(15.dp))
                                .background(Color(0xFFE2F4EA)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Sync, null, tint = Color(0xFF0D7A4B),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Photo auto-sync", fontWeight = FontWeight.SemiBold,
                                fontSize = 17.sp
                            )
                            Text(
                                photoAutoSyncLabel(autoSyncRow, telegramConnected),
                                color = TcMutedNow, fontSize = 14.sp
                            )
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }

    if (showCreate) {
        val preselectedCategory = StorageRouting
            .categoryForFolderContext(creationContext ?: "")
            ?: StorageCategory.PHOTOS
        FolderEditDialog(
            title = "New folder",
            initialName = "",
            initialColor = TeleCloudFolderPalette[
                folders.size % TeleCloudFolderPalette.size
            ],
            confirmLabel = "Create",
            initialCategory = preselectedCategory.name.lowercase(),
            onDismiss = { showCreate = false },
            onConfirm = { name, color, pickedCategory ->
                val chosenCategory = pickedCategory
                    ?: preselectedCategory.name.lowercase()
                val folder = TeleCloudFolder(
                    id = java.util.UUID.randomUUID().toString(),
                    name = name,
                    colorArgb = color,
                    parentId = null,
                    category = chosenCategory
                )
                folders = folders + folder
                store.save(folders)
                showCreate = false
                val category = StorageRouting
                    .categoryForFolderContext(chosenCategory)
                if (telegramConnected && category != null) {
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
                    }
                } else {
                    Toast.makeText(
                        context,
                        "Folder created. Its topic will be created in the " +
                            "${category?.roomTitle ?: "matching"} group.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        )
    }

    if (autoSyncSheet) {
        val row = autoSyncRow
        TcAlertDialog(
            onDismissRequest = { autoSyncSheet = false },
            title = { Text("Photo auto-sync") },
            text = {
                Column {
                    Text(
                        photoAutoSyncLabel(row, telegramConnected),
                        color = TcMutedNow, fontSize = 14.sp
                    )
                    Spacer(Modifier.height(14.dp))
                    TextButton(onClick = {
                        autoSyncSheet = false
                        if (telegramConnected) {
                            ensureAutoSyncRunning(context)
                            Toast.makeText(
                                context, "Photo auto-sync started", Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(
                                context, "Connect Telegram first", Toast.LENGTH_SHORT
                            ).show()
                        }
                    }) { Text("Sync now") }
                    if (onOpenPhotosBackup != null) {
                        TextButton(onClick = {
                            autoSyncSheet = false
                            onOpenPhotosBackup()
                        }) { Text("Open Photos backup") }
                    }
                    TextButton(onClick = {
                        val store2 = AutoSyncStore(context)
                        store2.enabled = !(row?.enabled ?: store2.enabled)
                        autoSyncSheet = false
                        reload++
                        Toast.makeText(
                            context,
                            if (store2.enabled) "Photo auto-sync on"
                            else "Photo auto-sync off",
                            Toast.LENGTH_SHORT
                        ).show()
                    }) {
                        Text(
                            if (row?.enabled == true) "Turn auto-sync off"
                            else "Turn auto-sync on"
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { autoSyncSheet = false }) { Text("Close") }
            }
        )
    }
}

private fun cloudFolderCountLabel(
    stats: FolderFileStats?,
    telegramConnected: Boolean
): String = when {
    stats != null && stats.complete -> "${stats.fileCount} files"
    stats != null -> "${stats.fileCount}+ files"
    telegramConnected -> "Syncing\u2026"
    else -> "Cloud folder"
}

private fun photoAutoSyncLabel(
    row: PhotoAutoSyncRowData?,
    telegramConnected: Boolean
): String = when {
    !telegramConnected -> "Connect Telegram to sync"
    row == null -> "Syncing\u2026"
    !row.enabled -> "${row.photosBackedUp} photos · auto-sync off"
    row.pendingPhotos == null -> "${row.photosBackedUp} photos backed up"
    row.pendingPhotos > 0 ->
        "${row.photosBackedUp} photos · ${row.pendingPhotos} waiting"
    else -> "${row.photosBackedUp} photos · up to date"
}

@Composable
private fun CloudRootFolderCard(
    folder: TeleCloudFolder,
    stats: FolderFileStats?,
    telegramConnected: Boolean,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit
) {
    Column(
        modifier.clip(RoundedCornerShape(24.dp)).background(TcCardNow)
            .pressScaleClick(onClick = onOpen)
            .padding(15.dp)
    ) {
        Icon(
            Icons.Default.Folder, null, tint = Color(folder.colorArgb),
            modifier = Modifier.size(44.dp)
        )
        Spacer(Modifier.height(18.dp))
        Text(
            folder.name, fontWeight = FontWeight.Bold, fontSize = 17.sp,
            maxLines = 1
        )
        Text(
            cloudFolderCountLabel(stats, telegramConnected),
            color = TcMutedNow, fontSize = 14.sp
        )
    }
}

/**
 * Visible TeleCloud storage setup: lists each separate category group
 * (Photos, Videos, Audio, Documents, Others, All Backup) with its one
 * default topic, folder topics, the legacy extra-topic cleanup result,
 * and the TeleCloud tab status, with a manual setup / retry button and
 * live progress. Nothing here fakes success: status comes from the
 * persisted layout, failures show Telegram's real reason, the tab is
 * only claimed when setup confirmed all 6 groups inside it, and retry
 * reuses groups/topics already made.
 */
@Composable
fun TeleCloudStorageSetupCard(
    telegramConnected: Boolean,
    onConnectTelegram: () -> Unit = {}
) {
    val context = LocalContext.current
    val storage = remember { TelegramStorage.get(context) }
    var layout by remember { mutableStateOf(storage.layout()) }
    var folderTopics by remember { mutableStateOf(storage.folderMappings()) }
    var running by remember { mutableStateOf(false) }
    var progressMessage by remember { mutableStateOf("") }
    var progressFraction by remember { mutableFloatStateOf(0f) }
    var resultMessage by remember { mutableStateOf("") }
    var failureMessage by remember { mutableStateOf("") }

    fun refresh() {
        layout = storage.layout()
        folderTopics = storage.folderMappings()
    }
    // Reflect setup started elsewhere (for example right after login).
    LaunchedEffect(Unit) {
        while (true) {
            delay(2000)
            if (!running) refresh()
        }
    }

    fun runSetup() {
        if (!telegramConnected) { onConnectTelegram(); return }
        if (running) return
        running = true
        failureMessage = ""
        resultMessage = ""
        progressMessage = "Starting TeleCloud storage setup"
        progressFraction = 0f
        // Only the tab is missing: retry that step alone, without
        // redoing groups, topics, migration or logo.
        val current = storage.layout()
        if (current.isSetUp && current.hasDefaultTopics &&
            current.allGroupsVerified &&
            current.pendingChannelMigrations.isEmpty() &&
            current.chatFolderWarning.isNotBlank()
        ) {
            storage.retryChatFolderTab(
                onProgress = { progress ->
                    progressMessage = progress.message
                    progressFraction = if (progress.totalSteps > 0) {
                        progress.completedSteps.toFloat() /
                            progress.totalSteps.toFloat()
                    } else 0f
                    refresh()
                }
            ) { result ->
                running = false
                refresh()
                when (result) {
                    is StorageResult.Success -> {
                        progressFraction = 1f
                        resultMessage =
                            if (result.value.hasChatFolderTab &&
                                result.value.chatFolderWarning.isBlank()
                            ) {
                                "Done. TeleCloud tab: created with all 6 " +
                                    "groups inside it in Telegram."
                            } else {
                                "TeleCloud tab: not confirmed. " +
                                    result.value.chatFolderWarning
                            }
                    }
                    is StorageResult.Failure -> {
                        failureMessage = SetupErrorText.short(result.message)
                    }
                }
            }
            return
        }
        storage.ensureStorage(
            onProgress = { progress ->
                progressMessage = progress.message
                progressFraction = if (progress.totalSteps > 0) {
                    progress.completedSteps.toFloat() / progress.totalSteps.toFloat()
                } else 0f
                refresh()
            }
        ) { result ->
            running = false
            refresh()
            when (result) {
                is StorageResult.Success -> {
                    progressFraction = 1f
                    resultMessage =
                        (if (result.value.hasChatFolderTab &&
                            result.value.chatFolderWarning.isBlank()
                        ) {
                            "Done. Open Telegram: the TeleCloud tab holds your 6 " +
                                "groups, each with its default topic."
                        } else {
                            "Groups and default topics are ready in Telegram. " +
                                "TeleCloud tab: not confirmed. " +
                                result.value.chatFolderWarning
                        }) + if (result.value.migrationStatus.isNotBlank()) {
                            " " + result.value.migrationStatus
                        } else ""
                }
                is StorageResult.Failure -> {
failureMessage = SetupErrorText.short(result.message)
                }
            }
        }
    }

    val groupRows = StorageCategory.entries.map { category ->
        Triple(category.name, category.roomTitle, layout.roomChatIds[category] ?: 0L)
    } + Triple(
        StorageRouting.ALL_BACKUP_KEY,
        TelegramStorage.ALL_BACKUP_TITLE,
        layout.allBackupChatId
    )
    val readyGroups = groupRows.count { it.third != 0L }

    // Bottom margin keeps the Retry button fully above the nav bar.
    WhiteCard(Modifier.fillMaxWidth().padding(bottom = 88.dp)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Folder, null, tint = TcBlue, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("TeleCloud groups and topics", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text(
                        when {
                            !telegramConnected -> "Connect Telegram, then set up your storage groups."
                            layout.isSetUp && layout.hasDefaultTopics &&
                                layout.allGroupsVerified ->
                                "All 6 groups are created in your Telegram, each with " +
                                    "its one default topic."
                            layout.isSetUp ->
                                "6 rooms are mapped, but setup still needs to verify " +
                                    "each one is a forum group, not a channel. Run setup."
                            readyGroups > 0 ->
                                "$readyGroups of 6 rooms mapped. Setup is not finished yet."
                            else ->
                                "Not set up yet. One tap creates a separate Photos, Videos, " +
                                    "Audio, Documents, Others and All Backup group in your Telegram, " +
                                    "each with one default topic named for its category."
                        },
                        color = TcMutedNow, fontSize = 13.sp, lineHeight = 18.sp
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            groupRows.forEach { (roomKey, title, chatId) ->
                val defaultTopic = StorageRouting.defaultSectorFor(roomKey)
                val defaultReady = layout.defaultTopicId(roomKey) != null
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
                    Icon(
                        when (roomKey) {
                            StorageCategory.PHOTOS.name -> Icons.Default.Image
                            StorageCategory.VIDEOS.name -> Icons.Default.Videocam
                            StorageCategory.AUDIO.name -> Icons.Default.MusicNote
                            StorageCategory.DOCUMENTS.name -> Icons.Default.Description
                            StorageRouting.ALL_BACKUP_KEY -> Icons.Default.CloudUpload
                            else -> Icons.Default.Folder
                        },
                        null, tint = TcBlue, modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text(
                            when {
                                chatId == 0L ->
                                    "Group not created yet. Default topic: $defaultTopic"
                                !layout.isVerifiedGroup(chatId) ->
                                    "Group not verified yet. Run setup to verify it " +
                                        "is a forum group, not a channel. " +
                                        "Default topic: $defaultTopic"
                                defaultReady ->
                                    when (layout.roomOrigins[roomKey]) {
                                        "found" ->
                                            "Found existing group (verified " +
                                                "forum group, not a channel). " +
                                                "Default topic: $defaultTopic"
                                        "created" ->
                                            "Created group (verified forum " +
                                                "group, not a channel). " +
                                                "Default topic: $defaultTopic"
                                        else ->
                                            "Group (verified forum group, " +
                                                "not a channel). " +
                                                "Default topic: $defaultTopic"
                                    }
                                else ->
                                    "Group (verified forum group, not a channel). " +
                                        "Default topic not created yet: " +
                                        defaultTopic
                            },
                            color = TcMutedNow, fontSize = 12.sp, lineHeight = 16.sp
                        )
                    }
                    if (chatId != 0L && defaultReady && layout.isVerifiedGroup(chatId)) {
                        Icon(Icons.Default.CheckCircle, null, tint = TcGreen, modifier = Modifier.size(20.dp))
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    layout.chatFolderWarning.isNotBlank() ->
                        "TeleCloud tab: not created or not confirmed. " +
                            layout.chatFolderWarning +
                            " The groups still work and can be opened from your chat list."
                    layout.hasChatFolderTab && layout.isSetUp ->
                        "TeleCloud tab: created with all 6 groups inside it in Telegram."
                    else ->
                        "TeleCloud tab: not created yet. Setup creates it with " +
                            "all 6 groups inside. Tap the button below to run setup."
                },
                color = TcMutedNow, fontSize = 12.sp, lineHeight = 16.sp
            )
            if (layout.migrationStatus.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    layout.migrationStatus,
                    color = TcMutedNow, fontSize = 12.sp, lineHeight = 16.sp
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (folderTopics.isEmpty()) {
                    "Folder topics: none yet. Each folder becomes its own topic " +
                        "inside its matching group: the category screen it was " +
                        "created on, or the group matching its first upload."
                } else {
                    "Folder topics: " + folderTopics.joinToString("; ") { mapping ->
                        mapping.folderName + " (in " + mapping.category.roomTitle + ")"
                    }
                },
                color = TcMutedNow, fontSize = 12.sp, lineHeight = 16.sp
            )
            if (layout.logoStatus.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    layout.logoStatus,
                    color = TcMutedNow, fontSize = 12.sp, lineHeight = 16.sp
                )
            }
            if (layout.topicCleanupStatus.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    layout.topicCleanupStatus,
                    color = TcMutedNow, fontSize = 12.sp, lineHeight = 16.sp
                )
            }
            if (running) {
                Spacer(Modifier.height(14.dp))
                LinearProgressIndicator(
                    progress = { progressFraction.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                    color = TcBlue, trackColor = TcSegmentTrackNow
                )
                Spacer(Modifier.height(8.dp))
                Text(progressMessage, color = TcMutedNow, fontSize = 13.sp, lineHeight = 18.sp)
            }
            if (resultMessage.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(resultMessage, color = TcGreen, fontSize = 13.sp, lineHeight = 18.sp)
            }
            if (failureMessage.isNotBlank()) {
                // One short calm message, never a repeated red wall.
                Spacer(Modifier.height(12.dp))
                Text(failureMessage, color = TcMutedNow, fontSize = 13.sp, lineHeight = 18.sp)
            }
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier.fillMaxWidth().height(52.dp).clip(CircleShape)
                    .background(if (running) TcSegmentTrackNow else TcSelectedNow)
                    .pressScaleClick(enabled = !running, onClick = { runSetup() }),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (failureMessage.isNotBlank()) Icons.Default.Refresh else Icons.Default.CloudUpload,
                        null, tint = if (running) TcMutedNow else TcSelectedFgNow,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            running -> "Setting up TeleCloud storage"
                            !telegramConnected -> "Connect Telegram first"
                            failureMessage.isNotBlank() -> "Retry setup"
                            layout.pendingChannelMigrations.isNotEmpty() ->
                                "Retry setup"
                            layout.isSetUp && layout.hasDefaultTopics &&
                                layout.chatFolderWarning.isNotBlank() ->
                                "Retry TeleCloud tab"
                            layout.isSetUp && layout.hasDefaultTopics ->
                                "Check TeleCloud storage again"
                            readyGroups > 0 -> "Finish TeleCloud storage setup"
                            else -> "Set up TeleCloud storage"
                        },
                        color = if (running) TcMutedNow else TcSelectedFgNow,
                        fontWeight = FontWeight.SemiBold, fontSize = 15.sp
                    )
                }
            }
            if (telegramConnected && layout.isSetUp) {
                AllBackupCopySection(storage)
            }
        }
    }
}

/**
 * Simple copy from All Backup into a folder: select a backed-up file,
 * select a folder, tap Copy. The file is copied into that folder's own
 * topic and the original stays in All Backup. A folder with no topic
 * yet gets its topic in the group matching the copied file's type,
 * unless it was created from a category screen, which wins.
 *
 * Paging: files load 50 at a time from Telegram, newest first, and
 * show 20 at a time. "Show more files" first reveals the rest of the
 * loaded page, then "Load older files" fetches the next older page
 * and appends it, so every file in All Backup can be reached and
 * selected, not only the newest 20. Selection survives paging and a
 * failed page load keeps the files already loaded, with the same
 * button retrying. Folders page the same way at 20 at a time.
 */
@Composable
private fun AllBackupCopySection(storage: TelegramStorage) {
    val context = LocalContext.current
    var files by remember { mutableStateOf<List<TelegramCloudFile>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var nextFromMessageId by remember { mutableLongStateOf(0L) }
    var canLoadMore by remember { mutableStateOf(false) }
    var visibleCount by remember { mutableIntStateOf(20) }
    var selectedMessageId by remember { mutableLongStateOf(0L) }
    var selectedFolderId by remember { mutableStateOf("") }
    var visibleFolderCount by remember { mutableIntStateOf(20) }
    var copying by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val folders = remember { CloudFolderStore(context).load() }

    fun loadFirstPage() {
        if (loading || loadingMore) return
        loading = true
        storage.listAllBackupFiles(fromMessageId = 0L, limit = 50) { result ->
            loading = false
            when (result) {
                is StorageResult.Success -> {
                    files = result.value.files
                    nextFromMessageId = result.value.nextFromMessageId
                    canLoadMore = result.value.canLoadMore
                    visibleCount = 20
                    if (files.none { it.messageId == selectedMessageId }) {
                        selectedMessageId = files.firstOrNull()?.messageId ?: 0L
                    }
                    status = if (files.isEmpty()) {
                        "No files in All Backup yet. Backed-up photos and " +
                            "videos will appear here."
                    } else ""
                }
                is StorageResult.Failure -> status = result.message
            }
        }
    }

    fun loadOlderPage() {
        if (loading || loadingMore || !canLoadMore) return
        loadingMore = true
        storage.listAllBackupFiles(
            fromMessageId = nextFromMessageId, limit = 50
        ) { result ->
            loadingMore = false
            when (result) {
                is StorageResult.Success -> {
                    val known = files.map { it.messageId }.toSet()
                    val older = result.value.files.filter {
                        it.messageId !in known
                    }
                    files = files + older
                    nextFromMessageId = result.value.nextFromMessageId
                    canLoadMore = result.value.canLoadMore
                    visibleCount += 50
                    status = if (older.isEmpty() && canLoadMore) {
                        "That page had no files. Tap Load older files " +
                            "again to keep going."
                    } else ""
                }
                is StorageResult.Failure -> status =
                    result.message + " Files already loaded are still " +
                        "shown. Tap Load older files to try again."
            }
        }
    }
    LaunchedEffect(Unit) { loadFirstPage() }

    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = TcDividerNow)
    Spacer(Modifier.height(14.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                "Copy from All Backup to a folder",
                fontWeight = FontWeight.SemiBold, fontSize = 15.sp
            )
            Text(
                "The copy goes into the folder's own topic. The original " +
                    "stays in All Backup.",
                color = TcMutedNow, fontSize = 12.sp, lineHeight = 16.sp
            )
        }
        IconButton(onClick = { loadFirstPage() }, enabled = !loading && !loadingMore) {
            Icon(Icons.Default.Refresh, "Reload All Backup files", tint = TcBlue)
        }
    }
    Spacer(Modifier.height(8.dp))
    if (loading && files.isEmpty()) {
        Text("Loading All Backup files", color = TcMutedNow, fontSize = 13.sp)
    }
    files.take(visibleCount).forEach { file ->
        Row(
            Modifier.fillMaxWidth()
                .pressScaleClick(onClick = { selectedMessageId = file.messageId })
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(
                selected = selectedMessageId == file.messageId,
                onClick = { selectedMessageId = file.messageId }
            )
            Column(Modifier.weight(1f)) {
                Text(file.name, maxLines = 1, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(tcFormatSize(file.size), color = TcMutedNow, fontSize = 12.sp)
            }
        }
    }
    if (files.isNotEmpty()) {
        val shown = minOf(visibleCount, files.size)
        Text(
            when {
                shown < files.size ->
                    "Showing $shown of ${files.size} loaded files, newest first."
                canLoadMore ->
                    "Showing all ${files.size} loaded files, newest first. " +
                        "Older files are still in All Backup."
                else ->
                    "Showing all ${files.size} files in All Backup, newest first."
            },
            color = TcMutedNow, fontSize = 12.sp
        )
        if (shown < files.size || canLoadMore) {
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier.fillMaxWidth().height(44.dp).clip(CircleShape)
                    .background(TcSegmentTrackNow)
                    .pressScaleClick(
                        enabled = !loading && !loadingMore,
                        onClick = {
                            if (visibleCount < files.size) {
                                visibleCount += 20
                            } else {
                                loadOlderPage()
                            }
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    when {
                        loadingMore -> "Loading older files"
                        visibleCount < files.size -> "Show more files"
                        else -> "Load older files"
                    },
                    color = TcInkNow,
                    fontWeight = FontWeight.SemiBold, fontSize = 14.sp
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    if (folders.isEmpty()) {
        Text(
            "Create a folder first, then copy files into it here.",
            color = TcMutedNow, fontSize = 13.sp
        )
    } else {
        Text("Copy into folder", fontWeight = FontWeight.Medium, fontSize = 13.sp)
        folders.take(visibleFolderCount).forEach { folder ->
            Row(
                Modifier.fillMaxWidth()
                    .pressScaleClick(onClick = { selectedFolderId = folder.id })
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = selectedFolderId == folder.id,
                    onClick = { selectedFolderId = folder.id }
                )
                Icon(Icons.Default.Folder, null, tint = Color(folder.colorArgb), modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(folder.name, maxLines = 1, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
        if (visibleFolderCount < folders.size) {
            Text(
                "Showing $visibleFolderCount of ${folders.size} folders.",
                color = TcMutedNow, fontSize = 12.sp
            )
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier.fillMaxWidth().height(44.dp).clip(CircleShape)
                    .background(TcSegmentTrackNow)
                    .pressScaleClick(onClick = { visibleFolderCount += 20 }),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Show more folders", color = TcInkNow,
                    fontWeight = FontWeight.SemiBold, fontSize = 14.sp
                )
            }
        }
    }
    if (status.isNotBlank()) {
        Spacer(Modifier.height(8.dp))
        Text(status, color = TcMutedNow, fontSize = 12.sp, lineHeight = 16.sp)
    }
    Spacer(Modifier.height(12.dp))
    val selectedFile = files.firstOrNull { it.messageId == selectedMessageId }
    val selectedFolder = folders.firstOrNull { it.id == selectedFolderId }
    val canCopy = selectedFile != null && selectedFolder != null && !copying
    Box(
        Modifier.fillMaxWidth().height(48.dp).clip(CircleShape)
            .background(if (canCopy) TcInkNow else TcSegmentTrackNow)
            .pressScaleClick(enabled = canCopy, onClick = {
                if (selectedFile == null || selectedFolder == null) return@pressScaleClick
                copying = true
                status = "Copying \"${selectedFile.name}\" into \"${selectedFolder.name}\""
                storage.copyFromAllBackupToFolder(
                    messageIds = listOf(selectedFile.messageId),
                    folderKey = selectedFolder.id,
                    folderName = selectedFolder.name,
                    category = TelegramStorage.classify(selectedFile.name, selectedFile.mimeType)
                ) { result ->
                    copying = false
                    status = when (result) {
                        is StorageResult.Success ->
                            "Copied \"${selectedFile.name}\" into " +
                                "\"${selectedFolder.name}\". The original stays " +
                                "in All Backup."
                        is StorageResult.Failure -> result.message
                    }
                }
            }),
        contentAlignment = Alignment.Center
    ) {
        Text(
            if (copying) "Copying" else "Copy to folder",
            color = if (canCopy) TcSelectedFgNow else TcMutedNow,
            fontWeight = FontWeight.SemiBold, fontSize = 14.sp
        )
    }
}

/** Exact HTML segbar segment colours, in by-type order. */
private fun ovSegmentColor(kind: FileKind): Color = when (kind) {
    FileKind.Images -> Color(0xFF1F9D55)
    FileKind.Videos -> Color(0xFF6D4FE0)
    FileKind.Audio -> Color(0xFF0EA393)
    FileKind.Docs -> Color(0xFFEE7A3D)
    FileKind.Apps -> Color(0xFF2F6FE0)
    FileKind.Archives -> Color(0xFF8A6D3B)
    else -> Color(0xFF98A5B3)
}

/**
 * Real per-folder file stats from Telegram, loaded one folder at a
 * time. A folder missing from the map is still syncing or could not
 * be read; the UI labels that honestly instead of inventing a count.
 */
@Composable
internal fun rememberFolderStats(
    folderIds: List<String>,
    enabled: Boolean
): Map<String, FolderFileStats> {
    val context = LocalContext.current
    var stats by remember { mutableStateOf<Map<String, FolderFileStats>>(emptyMap()) }
    LaunchedEffect(folderIds.joinToString(","), enabled) {
        if (!enabled) return@LaunchedEffect
        val storage = TelegramStorage.get(context)
        folderIds.forEach { folderId ->
            if (folderId !in stats) {
                storage.folderFileStats(folderId) { result ->
                    if (result is StorageResult.Success) {
                        stats = stats + (folderId to result.value)
                    }
                }
            }
        }
    }
    return stats
}

@Composable
private fun StructureTile(
    label: String, value: String, modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    Column(
        modifier.clip(RoundedCornerShape(17.dp))
            .background(TcSegmentTrackNow)
            .then(if (onClick != null) Modifier.pressScaleClick(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 13.dp)
    ) {
        Text(value, color = TcInkNow, fontWeight = FontWeight.Bold, fontSize = 21.sp)
        Text(label, color = TcMutedNow, fontSize = 13.5.sp)
    }
}

/** In-card h3, as in the HTML overview cards. */
@Composable
private fun OvCardTitle(text: String) {
    Text(
        text, color = TcMutedNow, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(bottom = 12.dp)
    )
}

/** Title-case section label, as in the HTML overview. */
@Composable
private fun OvSectionLabel(text: String) {
    Text(
        text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold,
        modifier = Modifier.padding(start = 2.dp, top = 18.dp, bottom = 11.dp)
    )
}

/** Exact pale tile tint pairs from the HTML by-type rows. */
private fun ovKindTint(kind: FileKind): Pair<Color, Color> = when (kind) {
    FileKind.Images -> Color(0xFFE2F4EA) to Color(0xFF0D7A4B)
    FileKind.Videos -> Color(0xFFECE7FF) to Color(0xFF6D4FE0)
    FileKind.Audio -> Color(0xFFE0F7F4) to Color(0xFF0EA393)
    FileKind.Docs -> Color(0xFFFFF0E3) to Color(0xFFEE7A3D)
    FileKind.Apps -> Color(0xFFE3EEFF) to Color(0xFF2F6FE0)
    FileKind.Archives -> Color(0xFFF5ECD9) to Color(0xFF8A6D3B)
    else -> Color(0xFFECEFF4) to Color(0xFF5B6B80)
}

private fun ovKindSingular(kind: FileKind): String = when (kind) {
    FileKind.Images -> "Photo"
    FileKind.Videos -> "Video"
    FileKind.Audio -> "Audio"
    FileKind.Docs -> "Document"
    FileKind.Apps -> "APK"
    FileKind.Archives -> "Archive"
    FileKind.Folders -> "Folder"
    FileKind.Other -> "File"
}

@Composable
fun CloudGalleryScreen(
    state: TelegramAuthUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onDownload: (Int) -> Unit,
    onSaveToDevice: (TelegramCloudFile) -> Unit,
    onDelete: (Long) -> Unit
) {
    var filter by remember { mutableStateOf("All") }
    var viewerIndex by remember { mutableStateOf<Int?>(null) }
    TcOverlayBack(enabled = viewerIndex != null, hideNav = true) { viewerIndex = null }
    val galleryContext = LocalContext.current
    val galleryScope = rememberCoroutineScope()
    var galleryRefreshTurns by remember { mutableIntStateOf(0) }
    val galleryRefreshRotation by animateFloatAsState(
        galleryRefreshTurns * 360f, tween(800, easing = androidx.compose.animation.core.LinearEasing), label = "galleryRefreshSpin"
    )
    fun refreshGallery() {
        onRefresh()
        galleryRefreshTurns++
        galleryScope.launch {
            delay(850)
            Toast.makeText(
                galleryContext, "Cloud gallery refreshed", Toast.LENGTH_SHORT
            ).show()
        }
    }
    val media = state.cloudFiles.filter {
        val kind = cloudKind(it)
        when (filter) {
            "Photos" -> kind == FileKind.Images
            "Videos" -> kind == FileKind.Videos
            else -> kind == FileKind.Images || kind == FileKind.Videos
        }
    }

    val index = viewerIndex
    if (index != null && media.getOrNull(index) != null) {
        CloudPhotoViewer(
            files = media, index = index,
            onIndexChange = { viewerIndex = it },
            onClose = { viewerIndex = null },
            onDownload = onDownload,
            onSaveToDevice = onSaveToDevice,
            onDelete = { messageId ->
                onDelete(messageId)
                viewerIndex = null
            }
        )
        return
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = tcScreenBottomPadding())) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading("Cloud gallery", size = 26)
                Text(
                    when (filter) {
                        "Photos" -> "${media.size} photos in Telegram"
                        "Videos" -> "${media.size} videos in Telegram"
                        else -> "${media.size} items in Telegram"
                    },
                    color = TcMutedNow, fontSize = 13.5.sp
                )
            }
            BlackCircleButton(
                Icons.Default.Refresh, "Refresh", { refreshGallery() },
                modifier = Modifier.graphicsLayer { rotationZ = galleryRefreshRotation }
            )
        }
        // Natural-width chips, left aligned, as in the HTML gallery.
        // Month labels come from real Telegram message dates; files
        // with no date group last under an honest label.
        Row(
            Modifier.padding(top = 4.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            listOf("All", "Photos", "Videos").forEach { label ->
                PillChip(label, filter == label) { filter = label }
            }
        }
        Spacer(Modifier.height(14.dp))
        when {
            state.cloudLoading && media.isEmpty() -> CloudSkeletonRows()
            media.isEmpty() -> EmptyState(
                Icons.Default.PhotoLibrary, "No cloud media yet",
                "Photos and videos from your Telegram cloud will appear here."
            )
            else -> {
                val monthGroups = remember(media) {
                    val grouped = linkedMapOf<String, MutableList<TelegramCloudFile>>()
                    media.sortedByDescending { it.dateEpochSeconds }.forEach { file ->
                        val label = if (file.dateEpochSeconds > 0) {
                            val cal = Calendar.getInstance().apply {
                                timeInMillis = file.dateEpochSeconds * 1000L
                            }
                            cal.getDisplayName(
                                Calendar.MONTH, Calendar.LONG, Locale.getDefault()
                            ) + " " + cal.get(Calendar.YEAR)
                        } else "Date unknown"
                        grouped.getOrPut(label) { mutableListOf() }.add(file)
                    }
                    grouped.entries.toList()
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    monthGroups.forEach { (label, monthMedia) ->
                        item(
                            key = "month-$label",
                            span = { GridItemSpan(maxLineSpan) }
                        ) {
                            Text(
                                label, fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(
                                    start = 2.dp, top = 14.dp, bottom = 4.dp
                                )
                            )
                        }
                        items(monthMedia, key = { it.messageId }) { file ->
                            val position = media.indexOf(file)
                            Box(
                                Modifier.aspectRatio(1f).clip(RoundedCornerShape(14.dp))
                                    .background(TcSkeletonNow)
                                    .pressScaleClick(onClick = { viewerIndex = position }),
                                contentAlignment = Alignment.Center
                            ) {
                                CloudThumb(file)
                                if (cloudKind(file) == FileKind.Videos) {
                                    Row(
                                        Modifier.align(Alignment.BottomStart)
                                            .padding(start = 7.dp, bottom = 7.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFF0A0E14).copy(alpha = 0.72f))
                                            .padding(horizontal = 9.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.PlayArrow, null,
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        if (file.durationSeconds > 0) {
                                            Text(
                                                " ${file.durationSeconds / 60}:" +
                                                    "%02d".format(file.durationSeconds % 60),
                                                color = Color.White, fontSize = 12.5.sp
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

@Composable
private fun CloudThumb(file: TelegramCloudFile) {
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, file.downloadedPath) {
        value = withContext(Dispatchers.IO) {
            try {
                if (file.downloadedPath.isNotBlank() && File(file.downloadedPath).isFile) {
                    BitmapFactory.decodeFile(file.downloadedPath)?.asImageBitmap()
                } else null
            } catch (_: Exception) { null }
        }
    }
    val bmp = bitmap
    val animationsEnabled = LocalTcAnimationsEnabled.current
    val thumbAlpha by animateFloatAsState(
        if (bmp != null) 1f else 0f,
        tween(if (animationsEnabled) 250 else 0, easing = TcEase), label = "cloudThumbFade"
    )
    if (bmp != null) {
        Image(
            bmp, null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = thumbAlpha }
        )
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(12.dp)) {
            Icon(
                fileKindIcon(cloudKind(file), file.name), null,
                tint = fileKindColor(cloudKind(file)), modifier = Modifier.size(42.dp)
            )
            Spacer(Modifier.height(8.dp))
            Text(file.name, maxLines = 2, fontSize = 12.sp, color = TcMutedNow)
            Text(tcFormatSize(file.size), fontSize = 11.sp, color = TcMutedNow)
        }
    }
}

@Composable
private fun CloudPhotoViewer(
    files: List<TelegramCloudFile>,
    index: Int,
    onIndexChange: (Int) -> Unit,
    onClose: () -> Unit,
    onDownload: (Int) -> Unit,
    onSaveToDevice: (TelegramCloudFile) -> Unit,
    onDelete: (Long) -> Unit
) {
    val context = LocalContext.current
    val file = files[index]
    var shareLinkDialog by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().background(Color.Black)
            .padding(horizontal = 18.dp).padding(top = 18.dp, bottom = 26.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) {
                Icon(Icons.Default.ArrowBack, "Back", tint = Color.White)
            }
            Column(Modifier.weight(1f)) {
                Text(file.name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(
                    "${tcFormatSize(file.size)} · ${index + 1} of ${files.size}",
                    color = Color.White.copy(alpha = 0.65f), fontSize = 13.sp
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            CloudThumb(file)
            if (index > 0) {
                IconButton(
                    onClick = { onIndexChange(index - 1) },
                    modifier = Modifier.align(Alignment.CenterStart)
                ) { Icon(Icons.Default.ChevronLeft, "Previous", tint = Color.White) }
            }
            if (index < files.lastIndex) {
                IconButton(
                    onClick = { onIndexChange(index + 1) },
                    modifier = Modifier.align(Alignment.CenterEnd)
                ) { Icon(Icons.Default.ChevronRight, "Next", tint = Color.White) }
            }
        }
        if (file.progress in 1..99) {
            LinearProgressIndicator(
                progress = { file.progress / 100f },
                modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
                color = Color.White
            )
        }
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ViewerAction(Icons.Default.Download, "Download") {
                if (file.progress == 100 && file.downloadedPath.isNotBlank()) onSaveToDevice(file)
                else onDownload(file.fileId)
            }
            ViewerAction(Icons.Default.Share, "Share") {
                val local = File(file.downloadedPath)
                if (file.downloadedPath.isNotBlank() && local.isFile) {
                    try {
                        val uri = FileProvider.getUriForFile(
                            context, context.packageName + ".fileprovider", local
                        )
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = file.mimeType.ifBlank { "*/*" }
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(send, "Share file"))
                    } catch (_: Exception) {
                        Toast.makeText(context, "This file cannot be shared yet.", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(context, "Download the file first, then share it.", Toast.LENGTH_SHORT).show()
                    onDownload(file.fileId)
                }
            }
            ViewerAction(Icons.Default.Link, "Share link") { shareLinkDialog = true }
            ViewerAction(Icons.Default.Delete, "Delete") { confirmDelete = true }
        }
    }

    if (shareLinkDialog) {
        TcAlertDialog(
            onDismissRequest = { shareLinkDialog = false },
            title = { Text("Share links are not available yet") },
            text = {
                Text(
                    "TeleCloud has no server or bot to host a public link, so it cannot create one honestly. " +
                        "Download the file and share it with any app instead."
                )
            },
            confirmButton = { TextButton(onClick = { shareLinkDialog = false }) { Text("OK") } }
        )
    }
    if (confirmDelete) {
        TcAlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete from Telegram?") },
            text = { Text("\"${file.name}\" will be deleted from your Telegram cloud.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete(file.messageId) }) {
                    Text("Delete", color = Color(0xFFB3261E))
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ViewerAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String, onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.pressScaleClick(onClick = onClick).padding(8.dp)
    ) {
        Icon(icon, label, tint = Color.White, modifier = Modifier.size(26.dp))
        Spacer(Modifier.height(5.dp))
        Text(label, color = Color.White, fontSize = 12.sp)
    }
}

@Composable
fun CloudSearchScreen(
    state: TelegramAuthUiState,
    folders: List<TeleCloudFolder>,
    onBack: () -> Unit,
    onDownload: (Int) -> Unit,
    // Folder result destination. Optional so existing callers keep
    // compiling; wire it in MainActivity to open that cloud folder.
    onOpenFolder: (TeleCloudFolder) -> Unit = {}
) {
    var query by remember { mutableStateOf("") }
    var chip by remember { mutableStateOf("All") }
    val chips = listOf("All", "Photos", "Videos", "Documents", "Audio")
    val results = state.cloudFiles.filter { file ->
        val kind = cloudKind(file)
        val chipMatches = when (chip) {
            "Photos" -> kind == FileKind.Images
            "Videos" -> kind == FileKind.Videos
            "Documents" -> kind == FileKind.Docs
            "Audio" -> kind == FileKind.Audio
            else -> true
        }
        chipMatches && (query.isBlank() || file.name.contains(query, true))
    }
    val folderResults = folders.filter { query.isNotBlank() && it.name.contains(query, true) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = tcScreenBottomPadding())) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(12.dp))
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.weight(1f), singleLine = true,
                placeholder = { Text("Search your cloud") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                shape = RoundedCornerShape(28.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = TcCardNow, unfocusedContainerColor = TcCardNow,
                    focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent
                )
            )
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            chips.forEach { label ->
                PillChip(label, chip == label) { chip = label }
            }
        }
        Spacer(Modifier.height(14.dp))
        when {
            query.isBlank() && chip == "All" -> EmptyState(
                Icons.Default.Search, "Search all your cloud files",
                "Saved Messages, folders and linked conversations."
            )
            results.isEmpty() && folderResults.isEmpty() -> EmptyState(
                Icons.Default.Search, "No cloud results",
                "No loaded cloud files match \"$query\". Load older messages in the Cloud tab to search more."
            )
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                items(folderResults, key = { "folder-${it.id}" }) { folder ->
                    WhiteCard(Modifier.fillMaxWidth(), onClick = { onOpenFolder(folder) }) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Folder, null,
                                tint = Color(folder.colorArgb),
                                modifier = Modifier.size(34.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    folder.name, maxLines = 1,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    "Cloud folder", color = TcMutedNow,
                                    fontSize = 12.sp
                                )
                            }
                            Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                        }
                    }
                }
                items(results, key = { it.messageId }) { file ->
                    WhiteCard(
                        Modifier.fillMaxWidth(),
                        onClick = { onDownload(file.fileId) }
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FileTypeBadge(file.name, false)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    file.name, maxLines = 1,
                                    fontWeight = FontWeight.Medium, fontSize = 16.5.sp
                                )
                                Text(
                                    "${ovKindSingular(cloudKind(file))} · " +
                                        tcFormatSize(file.size),
                                    color = TcMutedNow, fontSize = 13.sp
                                )
                            }
                            Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                        }
                    }
                }
            }
        }
    }
}
