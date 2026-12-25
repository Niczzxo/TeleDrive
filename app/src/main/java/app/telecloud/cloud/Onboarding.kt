package app.telecloud.cloud

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import kotlinx.coroutines.delay

fun onboardingDone(context: Context): Boolean =
    context.getSharedPreferences("telecloud_onboarding", Context.MODE_PRIVATE)
        .getBoolean("done", false)

private fun markOnboardingDone(context: Context) {
    context.getSharedPreferences("telecloud_onboarding", Context.MODE_PRIVATE)
        .edit().putBoolean("done", true).apply()
}

@Composable
fun OnboardingScreen(animationsEnabled: Boolean, onFinished: () -> Unit) {
    val context = LocalContext.current
    var page by remember { mutableIntStateOf(0) } // 0..3 pages, 4 = permission primer
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        markOnboardingDone(context)
        onFinished()
    }

    fun finish() {
        markOnboardingDone(context)
        onFinished()
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp).padding(top = 20.dp, bottom = 28.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(TcBlue),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.Cloud, null, tint = Color.White, modifier = Modifier.size(22.dp)) }
            Spacer(Modifier.width(10.dp))
            Text("TeleCloud", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.clip(CircleShape).background(TcCard)
                    .pressScaleClick(onClick = { if (page < 4) page = 4 else finish() })
                    .padding(horizontal = 18.dp, vertical = 9.dp)
            ) {
                Text(if (page < 4) "Skip" else "Not now", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
        }

        AnimatedContent(
            targetState = page,
            transitionSpec = {
                if (animationsEnabled) {
                    fadeIn(tween(250)) togetherWith fadeOut(tween(200))
                } else {
                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                }
            },
            label = "onboardingPage",
            modifier = Modifier.weight(1f)
        ) { current ->
            when (current) {
                0 -> OnboardingBackupPage(animationsEnabled)
                1 -> OnboardingSearchPage(animationsEnabled)
                2 -> OnboardingDevicesPage()
                3 -> OnboardingPrivatePage(animationsEnabled)
                else -> PermissionPrimerPage(animationsEnabled)
            }
        }

        if (page < 4) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    repeat(4) { i ->
                        val dotWidth by animateDpAsState(
                            if (i == page) 30.dp else 9.dp,
                            tween(if (animationsEnabled) 200 else 0), label = "pageDot"
                        )
                        Box(
                            Modifier.height(9.dp)
                                .width(dotWidth)
                                .clip(CircleShape)
                                .background(if (i == page) TcInk else Color(0xFFB9C2D0))
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                BlackCircleButton(
                    Icons.Default.ArrowForward, "Next", { page++ }, size = 64
                )
            }
        } else {
            Box(
                Modifier.fillMaxWidth().height(64.dp).clip(CircleShape).background(TcInk)
                    .pressScaleClick(onClick = {
                        val permissions = mutableListOf<String>()
                        if (Build.VERSION.SDK_INT >= 33) {
                            permissions += Manifest.permission.READ_MEDIA_IMAGES
                            permissions += Manifest.permission.READ_MEDIA_VIDEO
                            permissions += Manifest.permission.READ_MEDIA_AUDIO
                            permissions += Manifest.permission.POST_NOTIFICATIONS
                        } else {
                            permissions += Manifest.permission.READ_EXTERNAL_STORAGE
                        }
                        permissionLauncher.launch(permissions.toTypedArray())
                    }).padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Allow access", color = Color.White,
                        fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        Modifier.size(42.dp).clip(CircleShape).background(TcCard),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.ArrowForward, null, tint = TcInk) }
                }
            }
        }
    }
}

@Composable
private fun OnboardingText(heading: String, body: String) {
    Spacer(Modifier.height(28.dp))
    HandHeading(heading, size = 34)
    Spacer(Modifier.height(12.dp))
    Text(body, color = TcMuted, fontSize = 15.sp, lineHeight = 22.sp)
}

@Composable
private fun OnboardingBackupPage(animationsEnabled: Boolean) {
    var ticked by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        if (!animationsEnabled) { ticked = 3; return@LaunchedEffect }
        while (true) {
            ticked = 0
            delay(600); ticked = 1
            delay(700); ticked = 2
            delay(700); ticked = 3
            delay(1800)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Spacer(Modifier.height(26.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(190.dp).clip(CircleShape)
                    .border(3.dp, TcInk, CircleShape)
                    .background(Color.White.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Cloud, null, tint = TcBlue, modifier = Modifier.size(74.dp))
                Icon(
                    Icons.Default.Send, null, tint = Color.White,
                    modifier = Modifier.size(30.dp).offset(x = 4.dp, y = 6.dp)
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Backing up to Telegram", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text("$ticked/3", color = TcMuted, fontSize = 13.sp)
                }
                Spacer(Modifier.height(12.dp))
                val samples = listOf(
                    Triple("Photo.jpg", "2.4 MB", FileKind.Images),
                    Triple("Notes.pdf", "310 KB", FileKind.Docs),
                    Triple("Clip.mp4", "48 MB", FileKind.Videos)
                )
                samples.forEachIndexed { index, (name, size, kind) ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(42.dp).clip(RoundedCornerShape(13.dp))
                                .background(fileKindColor(kind).copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(fileKindIcon(kind, name), null, tint = fileKindColor(kind), modifier = Modifier.size(21.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            Text(size, color = TcMuted, fontSize = 12.sp)
                            if (index == 2 && ticked < 3) {
                                Spacer(Modifier.height(5.dp))
                                LinearProgressIndicator(
                                    progress = { 0.93f },
                                    modifier = Modifier.fillMaxWidth(0.85f).height(5.dp).clip(CircleShape),
                                    color = TcInk, trackColor = TcSkeleton
                                )
                            }
                        }
                        AnimatedVisibility(visible = ticked > index, enter = fadeIn()) {
                            Box(
                                Modifier.size(30.dp).clip(CircleShape).background(TcGreen),
                                contentAlignment = Alignment.Center
                            ) { Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(17.dp)) }
                        }
                        if (index == 2 && ticked < 3) {
                            Text("93%", color = TcMuted, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        OnboardingText(
            "Your Telegram,\nnow a cloud drive.",
            "Limitless storage for files of any size. Photos, videos and documents live in your own Telegram account."
        )
    }
}

@Composable
private fun OnboardingSearchPage(animationsEnabled: Boolean) {
    var phase by remember { mutableIntStateOf(0) } // 0 skeleton, 1 typed, 2 results
    LaunchedEffect(Unit) {
        if (!animationsEnabled) { phase = 2; return@LaunchedEffect }
        while (true) {
            phase = 0; delay(1100)
            phase = 1; delay(900)
            phase = 2; delay(2200)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Spacer(Modifier.height(34.dp))
        Row(
            Modifier.fillMaxWidth().clip(CircleShape).background(TcCard).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Search, null, tint = TcMuted)
            Spacer(Modifier.width(10.dp))
            Text(
                if (phase == 0) "Search files and folders" else "sample",
                color = if (phase == 0) TcMuted else TcInk, fontSize = 15.sp
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillChip("All", true) {}
            PillChip("Photos", false) {}
            PillChip("Docs", false) {}
            PillChip("Videos", false) {}
        }
        Spacer(Modifier.height(16.dp))
        WhiteCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                if (phase < 2) {
                    repeat(4) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.size(44.dp).clip(RoundedCornerShape(13.dp)).tcShimmer())
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Box(Modifier.width(150.dp).height(13.dp).clip(CircleShape).tcShimmer())
                                Spacer(Modifier.height(7.dp))
                                Box(Modifier.width(90.dp).height(10.dp).clip(CircleShape).tcShimmer())
                            }
                        }
                    }
                } else {
                    val samples = listOf(
                        Triple("Folder", "Folder", FileKind.Folders),
                        Triple("Photo.jpg", "2.4 MB", FileKind.Images),
                        Triple("Notes.pdf", "310 KB", FileKind.Docs),
                        Triple("Clip.mp4", "48 MB", FileKind.Videos)
                    )
                    samples.forEach { (name, size, kind) ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(44.dp).clip(RoundedCornerShape(13.dp))
                                    .background(fileKindColor(kind).copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(fileKindIcon(kind, name), null, tint = fileKindColor(kind), modifier = Modifier.size(22.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(name, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                Text(size, color = TcMuted, fontSize = 12.sp)
                            }
                            Icon(Icons.Default.ChevronRight, null, tint = TcMuted)
                        }
                    }
                }
            }
        }
        OnboardingText(
            "Everything,\nin its place.",
            "Search across your files, photos and folders, and find anything in seconds."
        )
    }
}

@Composable
private fun OnboardingDevicesPage() {
    Column(Modifier.fillMaxSize()) {
        Spacer(Modifier.height(40.dp))
        Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
            val platforms = listOf(
                Triple(Icons.Default.PhoneAndroid, "Android", Alignment.TopStart),
                Triple(Icons.Default.PhoneIphone, "iOS", Alignment.TopEnd),
                Triple(Icons.Default.LaptopWindows, "Windows", Alignment.BottomStart),
                Triple(Icons.Default.LaptopMac, "macOS", Alignment.BottomEnd)
            )
            platforms.forEach { (icon, label, alignment) ->
                Column(
                    Modifier.align(alignment).padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(contentAlignment = Alignment.TopEnd) {
                        Box(
                            Modifier.size(78.dp).clip(RoundedCornerShape(22.dp)).background(TcCard),
                            contentAlignment = Alignment.Center
                        ) { Icon(icon, null, tint = TcInk, modifier = Modifier.size(38.dp)) }
                        Box(
                            Modifier.size(26.dp).clip(CircleShape).background(TcFolderYellow),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Default.Star, null, tint = Color.White, modifier = Modifier.size(15.dp)) }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(label, fontSize = 13.sp, color = TcMuted, fontWeight = FontWeight.Medium)
                }
            }
            Box(
                Modifier.size(112.dp).clip(CircleShape).background(TcInk),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.Cloud, null, tint = Color.White, modifier = Modifier.size(54.dp)) }
        }
        OnboardingText(
            "Starred once,\nsynced everywhere.",
            "Your folders follow your Telegram account, so your files are there on every device you sign in on."
        )
    }
}

@Composable
private fun OnboardingPrivatePage(animationsEnabled: Boolean) {
    var shown by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        if (!animationsEnabled) { shown = 4; return@LaunchedEffect }
        shown = 0
        repeat(4) { delay(420); shown++ }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(30.dp))
        Box(
            Modifier.size(190.dp).clip(CircleShape)
                .border(2.dp, Color.White.copy(alpha = 0.8f), CircleShape)
                .background(Color.White.copy(alpha = 0.35f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.Shield, null, tint = TcInk, modifier = Modifier.size(118.dp))
            Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(52.dp))
        }
        Spacer(Modifier.height(26.dp))
        val benefits = listOf(
            "Limitless storage, files of any size",
            "Lives in your own Telegram",
            "Sign in with Telegram, no new password",
            "Never stored on our servers"
        )
        benefits.forEachIndexed { index, text ->
            AnimatedVisibility(visible = shown > index, enter = fadeIn()) {
                Row(
                    Modifier.clip(CircleShape).background(TcCard)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(24.dp).clip(CircleShape).background(TcGreen),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(14.dp)) }
                    Spacer(Modifier.width(9.dp))
                    Text(text, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        Box(Modifier.fillMaxWidth()) {
            Column {
                OnboardingText(
                    "Private\nby design.",
                    "Files stay in your own Telegram account, never on our servers. Only you hold the keys."
                )
            }
        }
    }
}

/** AnimatedVisibility without a ColumnScope receiver (for use inside Box). */
@Composable
private fun FadeInVisibility(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(visible = visible, enter = fadeIn()) { content() }
}

@Composable
private fun PermissionPrimerPage(animationsEnabled: Boolean) {
    var unlocked by remember { mutableStateOf(!animationsEnabled) }
    LaunchedEffect(Unit) {
        if (animationsEnabled) { delay(700); unlocked = true }
    }
    Column(Modifier.fillMaxSize()) {
        Spacer(Modifier.height(36.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Default.Folder, null, tint = TcFolderYellow,
                    modifier = Modifier.size(210.dp)
                )
                FadeInVisibility(visible = unlocked) {
                    Row(
                        Modifier.offset(y = (-58).dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(FileKind.Images, FileKind.Videos, FileKind.Docs).forEach { kind ->
                            Box(
                                Modifier.size(46.dp).clip(RoundedCornerShape(13.dp)).background(TcCard),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(fileKindIcon(kind, null), null, tint = fileKindColor(kind), modifier = Modifier.size(23.dp))
                            }
                        }
                    }
                }
                Box(
                    Modifier.align(Alignment.BottomEnd).size(56.dp).clip(CircleShape)
                        .background(if (unlocked) TcGreen else TcInk),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (unlocked) Icons.Default.LockOpen else Icons.Default.Lock,
                        null, tint = Color.White, modifier = Modifier.size(27.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            "Your files · Photos · Videos · Docs",
            color = TcMuted, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
        OnboardingText(
            "One last thing.",
            "TeleCloud needs access to photos, videos, audio and documents on this device to browse, search and back them up. You can change this anytime in Settings."
        )
    }
}
