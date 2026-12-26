package app.telecloud.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** App-wide appearance / behaviour settings, persisted on device. */
class AppSettings(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("telecloud_app_settings", Context.MODE_PRIVATE)

    // Finish: Paper or Silver Glass. Silver Glass is the UI file default.
    var themeName: String
        get() = prefs.getString("theme", "Silver Glass") ?: "Silver Glass"
        set(value) = prefs.edit().putString("theme", value).apply()
    // Mode: Light, Dark or System default (Theme sheet in Settings).
    var themeMode: String
        get() = prefs.getString("theme_mode", "Light") ?: "Light"
        set(value) = prefs.edit().putString("theme_mode", value).apply()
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

    /** App lock PIN is stored only as a salted SHA-256 hash. */
    fun setAppLockPin(pin: String?) {
        if (pin == null) {
            prefs.edit().remove("app_lock_pin_hash").apply()
        } else {
            prefs.edit().putString("app_lock_pin_hash", appLockPinHash(pin)).apply()
        }
    }

    fun checkAppLockPin(pin: String): Boolean {
        val stored = prefs.getString("app_lock_pin_hash", null) ?: return false
        return stored == appLockPinHash(pin)
    }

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

private fun appLockPinHash(pin: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest("telecloud_app_lock:$pin".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

@OptIn(ExperimentalMaterial3Api::class)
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
    val palette = tcCurrentPalette()
    val settings = remember { AppSettings(context) }
    val toolPrefs = remember { context.getSharedPreferences("telecloud_tool_settings", Context.MODE_PRIVATE) }
    val appVersion = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (_: Exception) { null } ?: "0.4.3"
    }

    var themeName by remember { mutableStateOf(settings.themeName) }
    var themeMode by remember { mutableStateOf(settings.themeMode) }
    var dynamicColours by remember { mutableStateOf(settings.dynamicColours) }
    var animations by remember { mutableStateOf(settings.animations) }
    var appLock by remember { mutableStateOf(settings.appLock) }
    var showHidden by remember { mutableStateOf(toolPrefs.getBoolean("show_hidden_browser", false)) }
    var showExtensions by remember { mutableStateOf(toolPrefs.getBoolean("show_extensions", true)) }
    var useRecycleBin by remember { mutableStateOf(toolPrefs.getBoolean("use_recycle_bin", true)) }
    var confirmDeleting by remember { mutableStateOf(toolPrefs.getBoolean("confirm_before_deleting", true)) }
    var wifiOnly by remember { mutableStateOf(toolPrefs.getBoolean("upload_wifi_only", true)) }
    var originalQuality by remember { mutableStateOf(settings.originalQuality) }
    var responsibilityOpen by remember { mutableStateOf(false) }
    var themeSheetOpen by remember { mutableStateOf(false) }
    var infoPage by remember { mutableStateOf<String?>(null) }
    var cacheSize by remember { mutableLongStateOf(-1L) }
    // App lock PIN flow: null, "set", "confirm" or "off".
    var pinStep by remember { mutableStateOf<String?>(null) }
    var pinEntry by remember { mutableStateOf("") }
    var firstPin by remember { mutableStateOf("") }

    fun toast(message: String) =
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    LaunchedEffect(Unit) {
        cacheSize = withContext(Dispatchers.IO) { directorySize(context.cacheDir) }
    }

    // Info screens (Privacy, About, Support, File links) sit one level
    // above Settings; back returns here, not Home.
    BackHandler(enabled = infoPage != null) { infoPage = null }
    if (infoPage != null) {
        SettingsInfoPage(
            page = infoPage!!,
            appVersion = appVersion,
            telegramConnected = telegramConnected,
            onBack = { infoPage = null },
            onConnectTelegram = onConnectTelegram
        )
        return
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp).padding(bottom = 184.dp)
    ) {
        // Back alone on its row, title 42 below it (UI file settings).
        Box(Modifier.padding(top = 18.dp)) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack, size = 52)
        }
        Text(
            "Settings",
            fontWeight = FontWeight.ExtraBold, fontSize = 42.sp,
            lineHeight = 44.sp, letterSpacing = (-0.84).sp, color = palette.ink,
            modifier = Modifier.padding(start = 2.dp, top = 20.dp, bottom = 22.dp)
        )

        // Responsibility banner: outlined glass card, tap opens dialog.
        Box(
            Modifier.fillMaxWidth()
                .border(
                    1.5.dp,
                    if (palette.dark) Color.White.copy(alpha = 0.28f)
                    else Color(0xFF5A697A).copy(alpha = 0.55f),
                    RoundedCornerShape(26.dp)
                )
                .tcPressableGlass(
                    RoundedCornerShape(26.dp),
                    { responsibilityOpen = true },
                    fillColors = if (palette.dark) null else listOf(
                        Color.White.copy(alpha = 0.34f), Color.White.copy(alpha = 0.34f)
                    ),
                    pressedScale = 0.985f
                )
                .padding(horizontal = 18.dp, vertical = 17.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(54.dp).clip(RoundedCornerShape(17.dp))
                        .background(Color(0xFFFBE8CD)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Shield, null,
                        tint = Color(0xFFE07F13), modifier = Modifier.size(28.dp)
                    )
                }
                Spacer(Modifier.width(15.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Your Telegram account, your responsibility",
                        fontSize = 19.5.sp, lineHeight = 24.sp,
                        fontWeight = FontWeight.Bold, color = palette.ink
                    )
                    Text(
                        "4 things to know · 1 min read",
                        fontSize = 15.5.sp, color = palette.muted
                    )
                }
                Icon(
                    Icons.Default.KeyboardArrowDown, null,
                    tint = Color(0xFF7C8896), modifier = Modifier.size(22.dp)
                )
            }
        }

        SettingsLabel("Appearance")
        SettingsGlassRow(
            icon = Icons.Default.DarkMode, title = "Theme", subtitle = themeMode,
            onClick = { themeSheetOpen = true }
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(13.dp),
            modifier = Modifier.padding(bottom = 12.dp)
        ) {
            ThemePreviewCard(
                name = "Paper", subtitle = "TeleCloud default",
                selected = themeName == "Paper",
                preview = listOf(Color(0xFFF4F1EA), Color(0xFFE9E4D8)),
                bar = Color(0xFF171D24), tile = Color.White,
                modifier = Modifier.weight(1f)
            ) {
                themeName = "Paper"; settings.themeName = "Paper"; onAppearanceChanged()
            }
            ThemePreviewCard(
                name = "Silver Glass", subtitle = "Frosted glass finish",
                selected = themeName == "Silver Glass",
                preview = listOf(Color(0xFFDFE8F1), Color(0xFF9DB2C6), Color(0xFF7E97AE)),
                bar = Color(0xFF14202D).copy(alpha = 0.82f),
                tile = Color.White.copy(alpha = 0.52f),
                modifier = Modifier.weight(1f)
            ) {
                themeName = "Silver Glass"; settings.themeName = "Silver Glass"; onAppearanceChanged()
            }
        }
        SettingsToggleRow(
            Icons.Default.Palette, "Dynamic colours",
            "Use colours from your wallpaper (Android 12+)",
            dynamicColours
        ) {
            dynamicColours = it; settings.dynamicColours = it; onAppearanceChanged()
            toast(if (it) "Dynamic colours on, wallpaper palette applied" else "Dynamic colours off")
        }
        SettingsToggleRow(
            Icons.Default.AutoAwesome, "Animations",
            "Motion and transitions",
            animations
        ) {
            animations = it; settings.animations = it; onAppearanceChanged()
            toast(if (it) "Animations on" else "Animations off, motion stopped")
        }

        SettingsLabel("File management")
        SettingsToggleRow(
            Icons.Default.Visibility, "Show hidden files",
            "Files and folders starting with a dot", showHidden
        ) {
            showHidden = it
            toolPrefs.edit().putBoolean("show_hidden_browser", it).apply()
            toast(if (it) "Hidden files now show in Files" else "Hidden files hidden in Files")
        }
        SettingsToggleRow(
            Icons.Default.SortByAlpha, "Show file extensions",
            "Display .pdf, .jpg and so on", showExtensions
        ) {
            showExtensions = it
            toolPrefs.edit().putBoolean("show_extensions", it).apply()
            toast(if (it) "File extensions shown" else "File extensions hidden")
        }
        SettingsToggleRow(
            Icons.Default.Delete, "Use recycle bin",
            "Deleted files are kept for 30 days", useRecycleBin
        ) {
            useRecycleBin = it
            toolPrefs.edit().putBoolean("use_recycle_bin", it).apply()
            toast(
                if (it) "Deleted files go to the recycle bin"
                else "Recycle bin off, deletes are permanent"
            )
        }
        SettingsToggleRow(
            Icons.Default.Warning, "Confirm before deleting",
            "Ask before removing files", confirmDeleting
        ) {
            confirmDeleting = it
            toolPrefs.edit().putBoolean("confirm_before_deleting", it).apply()
            toast(if (it) "TeleCloud will ask before deleting" else "Delete confirmation off")
        }

        SettingsLabel("Security")
        SettingsToggleRow(
            Icons.Default.Fingerprint, "App lock",
            "Ask for fingerprint, face or screen lock to open TeleCloud",
            appLock
        ) { turningOn ->
            if (turningOn) {
                pinEntry = ""; firstPin = ""; pinStep = "set"
            } else {
                // Turning app lock off asks for the PIN first (UI file).
                pinEntry = ""; firstPin = ""; pinStep = "off"
            }
        }
        SettingsGlassRow(
            icon = Icons.Default.Lock, title = "Private Vault",
            subtitle = "End-to-end encrypted files · enter PIN to open",
            onClick = onOpenVault
        )

        SettingsLabel("Sharing")
        SettingsGlassRow(
            icon = Icons.Default.Link, title = "File links",
            subtitle = if (telegramConnected) "Links you created: copy, see downloads, or turn them off"
            else "Connect Telegram to create file links",
            onClick = { infoPage = "filelinks" }
        )

        SettingsLabel("Transfers")
        SettingsToggleRow(
            Icons.Default.Wifi, "Upload on Wi-Fi only",
            "Avoid using mobile data for uploads", wifiOnly
        ) {
            wifiOnly = it
            toolPrefs.edit().putBoolean("upload_wifi_only", it).apply()
            toast(if (it) "Uploads on Wi-Fi only" else "Uploads allowed on mobile data")
        }
        SettingsToggleRow(
            Icons.Default.HighQuality, "Original quality",
            "Upload photos & videos with no compression",
            originalQuality
        ) {
            originalQuality = it; settings.originalQuality = it
            toast(if (it) "Original quality on, no compression" else "Original quality off, uploads compressed")
        }

        SettingsLabel("Folder sync")
        SettingsGlassRow(
            icon = Icons.Default.Sync, title = "Assign a folder to sync",
            subtitle = if (telegramConnected) "Keep a device folder backed up automatically."
            else "Connect Telegram to back up a folder automatically.",
            onClick = onChooseSyncFolder
        )
        SettingsLabel("Backup")
        AutoSyncCard(telegramConnected = telegramConnected, onConnectTelegram = onConnectTelegram)

        SettingsLabel("TeleCloud storage in Telegram")
        TeleCloudStorageSetupCard(
            telegramConnected = telegramConnected,
            onConnectTelegram = onConnectTelegram
        )

        SettingsLabel("Storage")
        SettingsGlassRow(
            icon = Icons.Default.CleaningServices, title = "Clear download cache",
            subtitle = when {
                cacheSize < 0 -> "Measuring…"
                cacheSize == 0L -> "No downloaded cloud files on this phone yet."
                else -> "Using ${tcFormatSize(cacheSize)} · Opened cloud files kept on this phone. Your files stay safe in Telegram."
            },
            onClick = {
                if (cacheSize == 0L) {
                    toast("Download cache is already empty")
                    return@SettingsGlassRow
                }
                scope.launch {
                    val freed = withContext(Dispatchers.IO) {
                        val before = directorySize(context.cacheDir)
                        context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                        before
                    }
                    cacheSize = 0L
                    toast("Cleared ${tcFormatSize(freed)} of download cache")
                }
            }
        )

        SettingsLabel("Advanced")
        SettingsGlassRow(
            icon = Icons.Default.Refresh, title = "Rebuild file index",
            subtitle = "Rescan your device to refresh search results",
            onClick = {
                context.getSharedPreferences("telecloud_people", Context.MODE_PRIVATE)
                    .edit().clear().apply()
                Toast.makeText(
                    context,
                    "File index will rebuild next time you open Gallery, People or Search.",
                    Toast.LENGTH_LONG
                ).show()
            }
        )
        SettingsGlassRow(
            icon = Icons.Default.PrivacyTip, title = "Privacy policy",
            subtitle = "How TeleCloud handles your data",
            onClick = { infoPage = "privacy" }
        )
        SettingsGlassRow(
            icon = Icons.Default.SupportAgent, title = "Contact support",
            subtitle = "Message the developer · replies appear in the app",
            onClick = { infoPage = "support" }
        )
        SettingsGlassRow(
            icon = null, title = "About TeleCloud",
            subtitle = "Version $appVersion",
            onClick = { infoPage = "about" },
            tileContent = { TeleCloudLogo(Modifier.size(47.dp)) }
        )
        Spacer(Modifier.height(10.dp))
        if (telegramConnected) {
            Box(
                Modifier.fillMaxWidth().heightIn(min = 58.dp)
                    .border(1.5.dp, TcRed.copy(alpha = 0.42f), CircleShape)
                    .tcPressableGlass(
                        CircleShape, onSignOut,
                        fillColors = listOf(
                            Color.White.copy(alpha = 0.34f),
                            Color.White.copy(alpha = 0.34f)
                        ),
                        borderColor = TcRed, pressedScale = 0.975f
                    )
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Sign out of Telegram", color = TcRed, fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        } else {
            TcActionPill(
                text = "Connect Telegram",
                onClick = onConnectTelegram,
                badgeIcon = Icons.Default.Send,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    if (responsibilityOpen) {
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { responsibilityOpen = false },
            title = {
                TcWindowBackdropBlur()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(54.dp).clip(RoundedCornerShape(17.dp))
                            .background(Color(0xFFFBE8CD)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Shield, null,
                            tint = Color(0xFFE07F13), modifier = Modifier.size(28.dp)
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(
                        "Your Telegram account, your responsibility",
                        fontSize = 19.5.sp, lineHeight = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            text = { ResponsibilityBullets() },
            confirmButton = {
                TcBlackPill(
                    text = "I understand",
                    onClick = {
                        responsibilityOpen = false
                        settings.responsibilityShown = true
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        )
    }

    if (themeSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { themeSheetOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = TcSheetNow,
            dragHandle = null
        ) {
            TcWindowBackdropBlur()
            Column(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 22.dp).padding(top = 22.dp, bottom = 30.dp)
            ) {
                Text(
                    "Theme", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold,
                    color = palette.ink
                )
                Text(
                    "Paper / Silver Glass is the finish; this is light or dark",
                    fontSize = 14.5.sp, color = palette.muted,
                    modifier = Modifier.padding(top = 4.dp, bottom = 16.dp)
                )
                listOf(
                    "Light" to null,
                    "Dark" to null,
                    "System default" to "Follows your phone"
                ).forEach { (mode, sub) ->
                    SettingsGlassRow(
                        icon = when (mode) {
                            "Light" -> Icons.Default.LightMode
                            "Dark" -> Icons.Default.DarkMode
                            else -> Icons.Default.PhoneAndroid
                        },
                        title = mode,
                        subtitle = sub ?: "",
                        onClick = {
                            themeMode = mode; settings.themeMode = mode
                            themeSheetOpen = false
                            onAppearanceChanged()
                            toast("Theme: $mode")
                        },
                        trailing = {
                            if (themeMode == mode) {
                                Box(
                                    Modifier.size(30.dp).clip(CircleShape)
                                        .background(TcSelectedNow),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.Check, null,
                                        tint = TcSelectedFgNow,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    if (pinStep != null) {
        val confirming = pinStep == "confirm"
        AlertDialog(
            shape = RoundedCornerShape(28.dp), containerColor = TcSheetNow,
            onDismissRequest = { pinStep = null; pinEntry = ""; firstPin = "" },
            title = {
                TcWindowBackdropBlur()
                Text(
                    when {
                        pinStep == "off" -> "Turn off app lock"
                        confirming -> "Confirm your PIN"
                        else -> "Set an app lock PIN"
                    }
                )
            },
            text = {
                Column {
                    Text(
                        when {
                            pinStep == "off" -> "Enter your PIN to confirm."
                            confirming -> "Enter the same PIN again to turn app lock on."
                            else -> "Choose a PIN of at least 4 digits. TeleCloud will " +
                                "also ask for fingerprint, face or screen lock when it opens."
                        },
                        fontSize = 14.sp, lineHeight = 20.sp
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = pinEntry,
                        onValueChange = { value ->
                            pinEntry = value.filter { it.isDigit() }.take(8)
                        },
                        label = { Text("PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    when {
                        pinStep == "off" -> {
                            if (settings.checkAppLockPin(pinEntry)) {
                                appLock = false; settings.appLock = false
                                settings.setAppLockPin(null)
                                pinStep = null; pinEntry = ""; firstPin = ""
                                toast("App lock off")
                            } else {
                                toast("Wrong PIN, try again")
                                pinEntry = ""
                            }
                        }
                        pinEntry.length < 4 -> toast("PIN must be at least 4 digits")
                        !confirming -> {
                            firstPin = pinEntry; pinEntry = ""; pinStep = "confirm"
                        }
                        pinEntry != firstPin -> {
                            toast("PINs do not match, try again")
                            pinEntry = ""; firstPin = ""; pinStep = "set"
                        }
                        else -> {
                            settings.setAppLockPin(pinEntry)
                            appLock = true; settings.appLock = true
                            pinStep = null; pinEntry = ""; firstPin = ""
                            toast("App lock is on")
                        }
                    }
                }) { Text(when { pinStep == "off" -> "Turn off"; confirming -> "Turn on"; else -> "Continue" }) }
            },
            dismissButton = {
                TextButton(onClick = {
                    pinStep = null; pinEntry = ""; firstPin = ""
                }) { Text("Cancel") }
            }
        )
    }
}

/** Full info screen for Privacy, About, Support and File links. */
@Composable
private fun SettingsInfoPage(
    page: String,
    appVersion: String,
    telegramConnected: Boolean,
    onBack: () -> Unit,
    onConnectTelegram: () -> Unit
) {
    val context = LocalContext.current
    val palette = tcCurrentPalette()
    var supportText by remember { mutableStateOf("") }
    val title = when (page) {
        "privacy" -> "Privacy policy"
        "about" -> "About TeleCloud"
        "support" -> "Contact support"
        else -> "File links"
    }
    val subtitle = when (page) {
        "privacy" -> "How TeleCloud handles your data"
        "about" -> "Version $appVersion"
        "support" -> "Replies appear in the app"
        else -> "Anyone with the link can download"
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp).padding(bottom = 184.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BlackCircleButton(Icons.Default.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HandHeading(title, size = 27)
                Text(subtitle, color = palette.muted, fontSize = 13.5.sp)
            }
        }
        when (page) {
            "privacy" -> Text(
                "Your files stay in your Telegram account. TeleCloud organises " +
                    "them into folders, but does not keep copies on its own servers.\n\n" +
                    "Face grouping happens on this phone. Face data never leaves " +
                    "the device and is not uploaded.\n\n" +
                    "Private Vault files are encrypted on-device before upload. " +
                    "Only your PIN or recovery key can open them.\n\n" +
                    "File links only work while you keep them turned on. Turn one " +
                    "off and downloads stop immediately.",
                fontSize = 15.5.sp, lineHeight = 23.sp, color = palette.muted
            )
            "about" -> {
                TeleCloudLogo(Modifier.size(72.dp))
                Spacer(Modifier.height(16.dp))
                Text(
                    "Version $appVersion", fontSize = 17.sp,
                    fontWeight = FontWeight.Bold, color = palette.ink
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "TeleCloud turns your Telegram account into a cloud drive: " +
                        "folders, search, gallery, music and automatic photo backup, " +
                        "free, with no storage cap from us.",
                    fontSize = 15.5.sp, lineHeight = 23.sp, color = palette.muted
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Version: $appVersion\nStorage: your own Telegram account",
                    fontSize = 15.5.sp, lineHeight = 23.sp, color = palette.muted
                )
                Spacer(Modifier.height(22.dp))
                TcBlackPill(
                    text = "Check for updates",
                    onClick = { UpdateUiState.manualCheckRequest++ },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            "support" -> {
                Text(
                    "Message the developer. Include what you tapped and what happened, screenshots help.",
                    fontSize = 15.5.sp, lineHeight = 23.sp, color = palette.muted
                )
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = supportText,
                    onValueChange = { supportText = it },
                    placeholder = { Text("How can we help?") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(16.dp))
                TcBlackPill(
                    text = "Send message",
                    onClick = {
                        if (supportText.isBlank()) {
                            Toast.makeText(
                                context, "Write a message first", Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            try {
                                context.startActivity(
                                    Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
                                        putExtra(Intent.EXTRA_SUBJECT, "TeleCloud support")
                                        putExtra(Intent.EXTRA_TEXT, supportText)
                                    }
                                )
                            } catch (_: Exception) {
                                Toast.makeText(
                                    context,
                                    "No email app found on this device.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            else -> {
                Text(
                    "Anyone with the link can download. " +
                        if (telegramConnected) {
                            "File links are not available yet. TeleCloud has no server " +
                                "or bot to host a link, so a link cannot be created " +
                                "honestly. You can still download a file and share it " +
                                "with any app from the cloud viewer."
                        } else {
                            "Connect Telegram to create file links."
                        },
                    fontSize = 15.5.sp, lineHeight = 23.sp, color = palette.muted
                )
                Spacer(Modifier.height(22.dp))
                if (telegramConnected) {
                    TcBlackPill(
                        text = "Create file link",
                        onClick = {
                            Toast.makeText(
                                context,
                                "File links are not available yet",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    TcActionPill(
                        text = "Connect Telegram",
                        onClick = onConnectTelegram,
                        badgeIcon = Icons.Default.Send,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
fun ResponsibilityBullets() {
    val palette = tcCurrentPalette()
    val bullets = listOf(
        "Keep your Telegram account secure and turn on Two-Step Verification.",
        "Follow Telegram's Terms of Service when storing files.",
        "Stay active: Telegram may delete accounts that are inactive for a long time.",
        "If you lose your Telegram account, files stored only there are lost too."
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        bullets.forEach { bullet ->
            Row {
                Box(
                    Modifier.size(22.dp).clip(CircleShape).background(TcGreen),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Check, null, tint = Color.White,
                        modifier = Modifier.size(12.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    bullet, fontSize = 14.5.sp, lineHeight = 20.sp,
                    color = palette.ink, modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/** Settings section label: 12.5sp, letter spacing .14em, uppercase. */
@Composable
private fun SettingsLabel(text: String) {
    val palette = tcCurrentPalette()
    Text(
        text.uppercase(),
        color = if (palette.dark) palette.faint else Color(0xFF75828F),
        fontSize = 12.5.sp, fontWeight = FontWeight.Bold,
        letterSpacing = 1.75.sp,
        modifier = Modifier.padding(start = 4.dp, top = 30.dp, bottom = 13.dp)
    )
}

/**
 * One setting, its own glass row: radius 26, padding 15 by 18,
 * min height 80, 12 gap below, press scale .985, icon tile 47
 * radius 15, title 20, subtitle 15.5, chevron 20.
 */
@Composable
private fun SettingsGlassRow(
    icon: ImageVector?,
    title: String,
    subtitle: String,
    onClick: (() -> Unit)?,
    tileContent: (@Composable () -> Unit)? = null,
    trailing: @Composable () -> Unit = {
        Icon(
            Icons.Default.ChevronRight, null,
            tint = Color(0xFF9AA6B2), modifier = Modifier.size(20.dp)
        )
    }
) {
    val palette = tcCurrentPalette()
    val shape = RoundedCornerShape(26.dp)
    Box(
        Modifier.fillMaxWidth().padding(bottom = 12.dp)
            .then(
                if (onClick != null) {
                    Modifier.tcPressableGlass(shape, onClick, pressedScale = 0.985f)
                } else {
                    Modifier.tcGlassSurface(shape)
                }
            )
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 80.dp)
                .padding(horizontal = 18.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (tileContent != null) {
                tileContent()
            } else if (icon != null) {
                Box(
                    Modifier.size(47.dp).clip(RoundedCornerShape(15.dp))
                        .background(
                            if (palette.dark) Color.White.copy(alpha = 0.08f)
                            else Color.White.copy(alpha = 0.55f)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, null, tint = palette.ink, modifier = Modifier.size(24.dp))
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title, fontSize = 20.sp, lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold, color = palette.ink
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle, fontSize = 15.5.sp, lineHeight = 20.sp,
                        color = palette.muted
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            trailing()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    icon: ImageVector,
    title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit
) {
    SettingsGlassRow(
        icon = icon, title = title, subtitle = subtitle,
        onClick = { onChange(!checked) },
        trailing = { SettingsSwitch(checked) { onChange(it) } }
    )
}

/** Switch 64 by 37, knob 29, dark glass when on. */
@Composable
private fun SettingsSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    val palette = tcCurrentPalette()
    val knobOffset by animateDpAsState(
        if (checked) 30.dp else 3.dp,
        tween(200, easing = TcEase), label = "settingsSwitchKnob"
    )
    Box(
        Modifier.size(width = 64.dp, height = 37.dp).clip(CircleShape)
            .background(
                if (checked) {
                    Brush.linearGradient(palette.selected)
                } else {
                    Brush.linearGradient(
                        listOf(
                            Color(0xFFCBD5E0).copy(alpha = 0.85f),
                            Color(0xFFCBD5E0).copy(alpha = 0.85f)
                        )
                    )
                }
            )
            .pressScaleClick(pressedScale = 0.96f) { onChange(!checked) }
    ) {
        Box(
            Modifier.align(Alignment.CenterStart).offset(x = knobOffset)
                .size(29.dp).clip(CircleShape)
                .background(if (checked) palette.selectedBadge else Color.White)
        )
    }
}

@Composable
private fun ThemePreviewCard(
    name: String, subtitle: String, selected: Boolean,
    preview: List<Color>, bar: Color, tile: Color,
    modifier: Modifier = Modifier, onClick: () -> Unit
) {
    val palette = tcCurrentPalette()
    Box(modifier) {
        Column(
            Modifier.fillMaxWidth()
                .then(
                    if (selected) {
                        Modifier.border(2.5.dp, palette.ink, RoundedCornerShape(26.dp))
                    } else Modifier
                )
                .tcPressableGlass(
                    RoundedCornerShape(26.dp), onClick, pressedScale = 0.985f
                )
                .padding(12.dp)
        ) {
            Column(
                Modifier.fillMaxWidth().height(92.dp)
                    .clip(RoundedCornerShape(17.dp))
                    .background(Brush.verticalGradient(preview))
                    .padding(12.dp)
            ) {
                Box(
                    Modifier.fillMaxWidth(0.78f).height(15.dp)
                        .clip(RoundedCornerShape(6.dp)).background(bar)
                )
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Box(
                        Modifier.size(40.dp).clip(RoundedCornerShape(11.dp))
                            .background(tile)
                    )
                    Box(
                        Modifier.size(40.dp).clip(RoundedCornerShape(11.dp))
                            .background(tile)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                name, fontSize = 19.5.sp, fontWeight = FontWeight.Bold,
                color = palette.ink
            )
            Text(subtitle, color = palette.muted, fontSize = 14.5.sp)
        }
        if (selected) {
            Box(
                Modifier.align(Alignment.TopEnd)
                    .padding(top = 20.dp, end = 20.dp)
                    .size(30.dp).clip(CircleShape).background(TcSelectedNow),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Check, null, tint = TcSelectedFgNow,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

private fun directorySize(dir: File?): Long {
    if (dir == null || !dir.exists()) return 0L
    return try {
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (_: Exception) { 0L }
}
