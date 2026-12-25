package app.telecloud.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** App-wide appearance / behaviour settings, persisted on device. */
class AppSettings(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("telecloud_app_settings", Context.MODE_PRIVATE)

    var themeName: String
        get() = prefs.getString("theme", "Paper") ?: "Paper"
        set(value) = prefs.edit().putString("theme", value).apply()
    var dynamicColours: Boolean
        get() = prefs.getBoolean("dynamic_colours", false)
        set(value) = prefs.edit().putBoolean("dynamic_colours", value).apply()
    var animations: Boolean
        get() = prefs.getBoolean("animations", true)
        set(value) = prefs.edit().putBoolean("animations", value).apply()
    var appLock: Boolean
        get() = prefs.getBoolean("app_lock", false)
        set(value) = prefs.edit().putBoolean("app_lock", value).apply()
    var faceDetection: Boolean
        get() = prefs.getBoolean("face_detection", true)
        set(value) = prefs.edit().putBoolean("face_detection", value).apply()
    var originalQuality: Boolean
        get() = prefs.getBoolean("original_quality", true)
        set(value) = prefs.edit().putBoolean("original_quality", value).apply()
    var responsibilityShown: Boolean
        get() = prefs.getBoolean("responsibility_shown", false)
        set(value) = prefs.edit().putBoolean("responsibility_shown", value).apply()

    fun backgroundBrush(dark: Boolean = false): Brush = if (dark) {
        TcDarkGradient
    } else if (themeName == "Silver Glass") {
        Brush.verticalGradient(
            listOf(Color(0xFFF7F9FC), Color(0xFFE1E6EA), Color(0xFFA9B5C1))
        )
    } else {
        TcGradient
    }
}

@Composable
fun SettingsScreen(
    telegramConnected: Boolean,
    accountName: String,
    onBack: () -> Unit,
    onConnectTelegram: () -> Unit,
    onSignOut: () -> Unit,
    onOpenVault: () -> Unit,
    onChooseSyncFolder: () -> Unit,
    onAppearanceChanged: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { AppSettings(context) }
    val toolPrefs = remember { context.getSharedPreferences("telecloud_tool_settings", Context.MODE_PRIVATE) }
    val autoSync = remember { AutoSyncStore(context) }

    var themeName by remember { mutableStateOf(settings.themeName) }
    var dynamicColours by remember { mutableStateOf(settings.dynamicColours) }
    var animations by remember { mutableStateOf(settings.animations) }
    var appLock by remember { mutableStateOf(settings.appLock) }
    var showHidden by remember { mutableStateOf(toolPrefs.getBoolean("show_hidden_browser", false)) }
    var showExtensions by remember { mutableStateOf(toolPrefs.getBoolean("show_extensions", true)) }
    var confirmDeleting by remember { mutableStateOf(toolPrefs.getBoolean("confirm_before_deleting", true)) }
    var wifiOnlyUploads by remember { mutableStateOf(autoSync.wifiOnly) }
    var originalQuality by remember { mutableStateOf(settings.originalQuality) }
    var responsibilityOpen by remember { mutableStateOf(false) }
    var cacheSize by remember { mutableLongStateOf(-1L) }
    var infoDialog by remember { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(Unit) {
        cacheSize = withContext(Dispatchers.IO) { directorySize(context.cacheDir) }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(bottom = 184.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            HandHeading("Settings", size = 30)
        }

        // Responsibility banner
        WhiteCard(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Column(Modifier.padding(16.dp)) {
                Row(
                    Modifier.fillMaxWidth().pressScaleClick(onClick = { responsibilityOpen = !responsibilityOpen }),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Shield, null, tint = Color(0xFFE08A00))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "Your Telegram account, your responsibility",
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
                    )
                    Icon(
                        if (responsibilityOpen) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        null, tint = TcMutedNow
                    )
                }
                if (responsibilityOpen) {
                    Spacer(Modifier.height(10.dp))
                    ResponsibilityBullets()
                }
            }
        }

        SectionLabel("Appearance")
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.DarkMode, null, tint = TcInkNow)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Theme", fontWeight = FontWeight.Medium)
                        Text(themeName, color = TcMutedNow, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ThemePreviewCard(
                        name = "Paper", subtitle = "TeleCloud default",
                        selected = themeName == "Paper",
                        topBar = TcInk, cardA = TcCard, cardB = Color(0xFFC2CBD4),
                        background = Color(0xFFECF0F3),
                        modifier = Modifier.weight(1f)
                    ) {
                        themeName = "Paper"; settings.themeName = "Paper"; onAppearanceChanged()
                    }
                    ThemePreviewCard(
                        name = "Silver Glass", subtitle = "Frosted glass finish",
                        selected = themeName == "Silver Glass",
                        topBar = TcInk, cardA = TcCard, cardB = Color(0xFFA9B5C1),
                        background = Color(0xFFF7F9FC),
                        modifier = Modifier.weight(1f)
                    ) {
                        themeName = "Silver Glass"; settings.themeName = "Silver Glass"; onAppearanceChanged()
                    }
                }
                Spacer(Modifier.height(8.dp))
                SettingsToggleRow(
                    Icons.Default.Palette, "Dynamic colours",
                    "Use colours from your wallpaper (Android 12+)",
                    dynamicColours
                ) {
                    dynamicColours = it; settings.dynamicColours = it; onAppearanceChanged()
                }
                HorizontalDivider(color = TcDividerNow)
                SettingsToggleRow(
                    Icons.Default.AutoAwesome, "Animations",
                    "Motion and transitions",
                    animations
                ) {
                    animations = it; settings.animations = it; onAppearanceChanged()
                }
            }
        }

        SectionLabel("File management")
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                SettingsToggleRow(
                    Icons.Default.Visibility, "Show hidden files",
                    "Files and folders starting with a dot", showHidden
                ) {
                    showHidden = it
                    toolPrefs.edit().putBoolean("show_hidden_browser", it).apply()
                }
                HorizontalDivider(color = TcDividerNow)
                SettingsToggleRow(
                    Icons.Default.SortByAlpha, "Show file extensions",
                    "Display .pdf, .jpg and so on", showExtensions
                ) {
                    showExtensions = it
                    toolPrefs.edit().putBoolean("show_extensions", it).apply()
                }
                HorizontalDivider(color = TcDividerNow)
                Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Delete, null, tint = TcInkNow)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Use recycle bin", fontWeight = FontWeight.Medium)
                        Text("Deleted files are kept for 30 days", color = TcMutedNow, fontSize = 12.sp)
                    }
                    Switch(checked = true, onCheckedChange = null, enabled = false)
                }
                HorizontalDivider(color = TcDividerNow)
                SettingsToggleRow(
                    Icons.Default.Warning, "Confirm before deleting",
                    "Ask before removing files", confirmDeleting
                ) {
                    confirmDeleting = it
                    toolPrefs.edit().putBoolean("confirm_before_deleting", it).apply()
                }
            }
        }

        SectionLabel("Security")
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                SettingsToggleRow(
                    Icons.Default.Fingerprint, "App lock",
                    "Ask for fingerprint, face or screen lock to open TeleCloud",
                    appLock
                ) {
                    appLock = it; settings.appLock = it
                    Toast.makeText(
                        context,
                        if (it) "App lock on. It applies next time TeleCloud opens."
                        else "App lock off",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                HorizontalDivider(color = TcDividerNow)
                Box(Modifier.pressScaleClick(onClick = onOpenVault)) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Lock, null, tint = TcInkNow)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Private Vault", fontWeight = FontWeight.Medium)
                            Text("PIN-protected files kept privately on this device", color = TcMutedNow, fontSize = 12.sp)
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                    }
                }
            }
        }

        SectionLabel("Sharing")
        WhiteCard(Modifier.fillMaxWidth()) {
            Box(Modifier.pressScaleClick(onClick = {
                infoDialog = "File links" to
                    "File links are not available yet. TeleCloud has no server or bot to host a link, " +
                    "so a link cannot be created honestly. You can still download a file and share it " +
                    "with any app from the cloud viewer."
            })) {
                ToolRowContent(
                    Icons.Default.Link, "File links",
                    if (telegramConnected) "Create links people can open"
                    else "Connect Telegram to create file links"
                ) {
                    Text("Soon", color = TcMutedNow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        SectionLabel("Transfers")
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                SettingsToggleRow(
                    Icons.Default.Wifi, "Upload on Wi-Fi only",
                    "Avoid using mobile data for uploads",
                    wifiOnlyUploads
                ) {
                    wifiOnlyUploads = it
                    autoSync.wifiOnly = it
                    AutoSyncScheduler.schedule(context)
                }
                HorizontalDivider(color = TcDividerNow)
                SettingsToggleRow(
                    Icons.Default.HighQuality, "Original quality",
                    "Upload photos & videos with no compression",
                    originalQuality
                ) {
                    originalQuality = it; settings.originalQuality = it
                }
            }
        }

        SectionLabel("Folder sync")
        WhiteCard(Modifier.fillMaxWidth()) {
            Box(Modifier.pressScaleClick(onClick = onChooseSyncFolder)) {
                ToolRowContent(
                    Icons.Default.Sync, "Assign a folder to sync",
                    "Connect Telegram to back up a folder automatically."
                ) { Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow) }
            }
        }
        Spacer(Modifier.height(12.dp))
        AutoSyncCard(telegramConnected = telegramConnected, onConnectTelegram = onConnectTelegram)

        SectionLabel("TeleCloud storage in Telegram")
        TeleCloudStorageSetupCard(
            telegramConnected = telegramConnected,
            onConnectTelegram = onConnectTelegram
        )

        SectionLabel("Storage")
        WhiteCard(Modifier.fillMaxWidth()) {
            Box(Modifier.pressScaleClick(onClick = {
                scope.launch {
                    val freed = withContext(Dispatchers.IO) {
                        val before = directorySize(context.cacheDir)
                        context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                        before
                    }
                    cacheSize = 0L
                    Toast.makeText(
                        context, "Cleared ${tcFormatSize(freed)} of download cache",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            })) {
                ToolRowContent(
                    Icons.Default.CleaningServices, "Clear download cache",
                    when { cacheSize < 0 -> "Measuring…"; cacheSize == 0L -> "No downloaded cloud files on this phone yet."; else -> "${tcFormatSize(cacheSize)} in cache" }
                ) { Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow) }
            }
        }

        SectionLabel("Advanced")
        WhiteCard(Modifier.fillMaxWidth()) {
            Column {
                Box(Modifier.pressScaleClick(onClick = {
                    context.getSharedPreferences("telecloud_people", Context.MODE_PRIVATE)
                        .edit().clear().apply()
                    Toast.makeText(
                        context,
                        "File index will rebuild next time you open Gallery, People or Search.",
                        Toast.LENGTH_LONG
                    ).show()
                })) {
                    ToolRowContent(Icons.Default.Refresh, "Rebuild file index", "Rescan your device to refresh search results") {
                        Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                    }
                }
                HorizontalDivider(color = TcDividerNow, modifier = Modifier.padding(start = 82.dp))
                Box(Modifier.pressScaleClick(onClick = {
                    infoDialog = "Privacy policy" to
                        "Your files live in your own Telegram account and on this device. " +
                        "TeleCloud has no server storing your files, photos or face data. " +
                        "Face detection and photo sync run on this device; synced photos go " +
                        "to the TeleCloud All Backup group in your Telegram once storage " +
                        "setup is done, or to Saved Messages until then. The setup card " +
                        "above shows exactly which groups and topics exist."
                })) {
                    ToolRowContent(Icons.Default.PrivacyTip, "Privacy policy", "How TeleCloud handles your data") {
                        Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                    }
                }
                HorizontalDivider(color = TcDividerNow, modifier = Modifier.padding(start = 82.dp))
                Box(Modifier.pressScaleClick(onClick = {
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
                                putExtra(Intent.EXTRA_SUBJECT, "TeleCloud support")
                            }
                        )
                    } catch (_: Exception) {
                        Toast.makeText(context, "No email app found on this device.", Toast.LENGTH_SHORT).show()
                    }
                })) {
                    ToolRowContent(Icons.Default.SupportAgent, "Contact support", "Email the developer") {
                        Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        WhiteCard(Modifier.fillMaxWidth()) {
            Box(Modifier.pressScaleClick(onClick = {
                infoDialog = "About TeleCloud" to
                    "TeleCloud keeps your files in your own Telegram account and on this device. " +
                    "There is no TeleCloud server storing your files."
            })) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(TcDarkCard),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Cloud, null, tint = Color.White, modifier = Modifier.size(26.dp)) }
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text("About TeleCloud", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TcInkNow)
                        Text("Your files, in your own Telegram account", color = TcMutedNow, fontSize = 13.sp)
                    }
                    Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow.copy(alpha = 0.55f))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        WhiteCard(Modifier.fillMaxWidth()) {
            Box(Modifier.pressScaleClick(onClick = { UpdateUiState.manualCheckRequest++ })) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(TcDarkCard),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.SystemUpdate, null, tint = Color.White, modifier = Modifier.size(26.dp)) }
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Check for updates", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TcInkNow)
                        Text("A popup will show when a new version is available", color = TcMutedNow, fontSize = 13.sp)
                    }
                    Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow.copy(alpha = 0.55f))
                }
            }
        }
        SectionLabel("Account")
        WhiteCard(Modifier.fillMaxWidth()) {
            Column {
                if (telegramConnected) {
                    ToolRowContent(
                        Icons.Default.Send,
                        accountName.ifBlank { "Telegram connected" },
                        "Files live in your own Telegram account"
                    ) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(TcGreen))
                    }
                    HorizontalDivider(color = TcDividerNow, modifier = Modifier.padding(start = 82.dp))
                    Box(Modifier.pressScaleClick(onClick = onSignOut)) {
                        ToolRowContent(Icons.Default.Logout, "Sign out of Telegram", "Disconnect Telegram from TeleCloud") {
                            Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                        }
                    }
                } else {
                    Box(Modifier.pressScaleClick(onClick = onConnectTelegram)) {
                        ToolRowContent(Icons.Default.Send, "Connect Telegram", "Sign in to use your Telegram as a cloud drive") {
                            Icon(Icons.Default.ChevronRight, null, tint = TcMutedNow)
                        }
                    }
                }
            }
        }

    }

    infoDialog?.let { (title, body) ->
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { infoDialog = null },
            title = { TcWindowBackdropBlur(); Text(title) },
            text = { Text(body) },
            confirmButton = { TextButton(onClick = { infoDialog = null }) { Text("OK") } }
        )
    }
}

@Composable
fun ResponsibilityBullets() {
    val bullets = listOf(
        "Keep your Telegram account secure and turn on Two-Step Verification.",
        "Follow Telegram's Terms of Service when storing files.",
        "Stay active: Telegram may delete accounts that are inactive for a long time.",
        "If you lose your Telegram account, files stored only there are lost too."
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        bullets.forEach { bullet ->
            Row {
                Box(
                    Modifier.padding(top = 7.dp).size(7.dp).clip(CircleShape).background(TcSelectedNow)
                )
                Spacer(Modifier.width(10.dp))
                Text(bullet, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
    }
}

@Composable
private fun ThemePreviewCard(
    name: String, subtitle: String, selected: Boolean,
    topBar: Color, cardA: Color, cardB: Color, background: Color,
    modifier: Modifier = Modifier, onClick: () -> Unit
) {
    Column(
        modifier.clip(RoundedCornerShape(20.dp)).background(TcCardNow)
            .then(
                if (selected) Modifier.border(2.5.dp, TcInkNow, RoundedCornerShape(20.dp))
                else Modifier.border(1.dp, Color(0xFFE2E7F0), RoundedCornerShape(20.dp))
            )
            .pressScaleClick(onClick = onClick).padding(12.dp)
    ) {
        Box(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(background).padding(10.dp)
            ) {
                Box(Modifier.fillMaxWidth(0.72f).height(14.dp).clip(CircleShape).background(topBar))
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(10.dp)).background(cardA))
                    Box(Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(10.dp)).background(cardB))
                }
            }
            if (selected) {
                Box(
                    Modifier.align(Alignment.TopEnd).size(28.dp).clip(CircleShape).background(TcSelectedNow),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.Check, null, tint = TcSelectedFgNow, modifier = Modifier.size(16.dp)) }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(name, fontWeight = FontWeight.SemiBold)
        Text(subtitle, color = TcMutedNow, fontSize = 12.sp)
    }
}

@Composable
private fun SettingsToggleRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = TcInkNow)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(subtitle, color = TcMutedNow, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun directorySize(dir: File?): Long {
    if (dir == null || !dir.exists()) return 0L
    return try {
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (_: Exception) { 0L }
}
