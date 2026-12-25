package app.telecloud.cloud

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** TeleCloud shared look, sampled from the reference videos (clean-room):
 *  blue-grey gradient with a soft top glow, near-white 24-28dp cards,
 *  black pills/circles, normal sans headings. */
val TcInk = Color(0xFF12171B)          // black pill / selected chip / icon circle
val TcMuted = Color(0xFF656C72)        // secondary text
val TcBlue = Color(0xFF5A8DFF)         // single accent blue everywhere
val TcGreen = Color(0xFF1F9D55)        // checks / connected dot
val TcCard = Color(0xFFFCFEFB)         // card / pill white
val TcDarkCard = Color(0xFF20252B)     // dark connect / summary cards
val TcDarkPill = Color(0xFF3D4248)     // secondary pill on a dark card
val TcSkeleton = Color(0xFFE7ECF0)     // skeleton bars / placeholder tiles
val TcPale = Color(0xFFF3F7FA)         // pale inset tiles
val TcSegmentTrack = Color(0xFFECF0F3) // segmented-control track
val TcFolderYellow = Color(0xFFF3B539) // permission-primer folder
val TcNowPlaying = Color(0xFF090F1B)   // now-playing background
val TcMiniPlayer = Color(0xFF00124D)   // mini-player navy
val TcPauseBlue = TcBlue               // now-playing pause circle
val TcDivider = Color(0xFFE9EEF2)
val TcGradient = Brush.verticalGradient(
    0f to Color(0xFFECF0F3),
    0.45f to Color(0xFFE1E6EA),
    0.78f to Color(0xFFC2CBD4),
    1f to Color(0xFF9BA7B3)
)

/** Animations setting, provided at the app root so press scale, shimmer and
 *  chip colour changes honour the Tools/Settings toggle everywhere. */
val LocalTcAnimationsEnabled = compositionLocalOf { true }

@Composable
fun TeleCloudBackground(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(TcGradient)) {
        TcTopGlow()
        content()
    }
}

/** Soft bright glow in the upper centre of the background gradient. */
@Composable
fun TcTopGlow() {
    Box(
        Modifier.fillMaxWidth().height(440.dp).background(
            Brush.radialGradient(
                listOf(Color.White.copy(alpha = 0.55f), Color.Transparent)
            )
        )
    )
}

/** Skeleton shimmer: gentle pulse between the sampled skeleton grey and a
 *  paler tint; static when animations are off. */
@Composable
fun Modifier.tcShimmer(): Modifier {
    if (!LocalTcAnimationsEnabled.current) return this.background(TcSkeleton)
    val transition = rememberInfiniteTransition(label = "tcShimmer")
    val color by transition.animateColor(
        initialValue = TcSkeleton,
        targetValue = Color(0xFFF3F7FA),
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "tcShimmerColor"
    )
    return this.background(color)
}

@Composable
fun HandHeading(text: String, modifier: Modifier = Modifier, size: Int = 30) {
    Text(
        text, modifier = modifier, fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold, fontSize = size.sp, color = TcInk, lineHeight = (size + 6).sp
    )
}

@Composable
fun BlackCircleButton(
    icon: ImageVector, description: String, onClick: () -> Unit,
    modifier: Modifier = Modifier, size: Int = 42, enabled: Boolean = true
) {
    Box(
        modifier.size(size.dp).clip(CircleShape)
            .background(if (enabled) TcInk else TcInk.copy(alpha = 0.35f))
            .pressScaleClick(enabled, onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, description, tint = Color.White, modifier = Modifier.size((size / 2).dp))
    }
}

/** Card press scale animation, matching the reference motion. */
@Composable
fun Modifier.pressScaleClick(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val animationsEnabled = LocalTcAnimationsEnabled.current
    val scale by animateFloatAsState(
        if (pressed && animationsEnabled) 0.96f else 1f,
        tween(if (animationsEnabled) 120 else 0), label = "pressScale"
    )
    return this.graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(interactionSource = interaction, indication = null, enabled = enabled) { onClick() }
}

@Composable
fun WhiteCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    var m = modifier.shadow(5.dp, RoundedCornerShape(24.dp), clip = false)
        .clip(RoundedCornerShape(24.dp)).background(TcCard)
    if (onClick != null) m = m.pressScaleClick(onClick = onClick)
    Box(m) { content() }
}

@Composable
fun LoadingState(label: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator(color = TcInk, modifier = Modifier.size(42.dp), strokeWidth = 4.dp)
        Spacer(Modifier.height(16.dp))
        Text(label, color = TcMuted, fontSize = 14.sp)
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, subtitle: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(84.dp).clip(CircleShape).background(Color(0xFFDEE4EA)),
            contentAlignment = Alignment.Center
        ) { Icon(icon, null, tint = TcMuted, modifier = Modifier.size(42.dp)) }
        Spacer(Modifier.height(18.dp))
        HandHeading(title, size = 24)
        Spacer(Modifier.height(6.dp))
        Text(subtitle, color = TcMuted, fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}

enum class FileKind(val label: String) {
    Images("Images"), Videos("Videos"), Audio("Audio"), Docs("Docs"),
    Apps("Apps"), Archives("Archives"), Folders("Folders"), Other("Other")
}

fun fileKindOf(name: String?, isDirectory: Boolean): FileKind {
    if (isDirectory) return FileKind.Folders
    return when (name?.substringAfterLast('.', "")?.lowercase()) {
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "svg" -> FileKind.Images
        "mp4", "mkv", "mov", "avi", "webm", "3gp" -> FileKind.Videos
        "mp3", "wav", "ogg", "m4a", "flac", "aac" -> FileKind.Audio
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv", "rtf" -> FileKind.Docs
        "apk", "aab", "xapk" -> FileKind.Apps
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz" -> FileKind.Archives
        else -> FileKind.Other
    }
}

fun fileKindIcon(kind: FileKind, name: String?): ImageVector = when (kind) {
    FileKind.Images -> Icons.Default.Image
    FileKind.Videos -> Icons.Default.Videocam
    FileKind.Audio -> Icons.Default.MusicNote
    FileKind.Docs -> if (name?.endsWith(".pdf", true) == true) Icons.Default.PictureAsPdf else Icons.Default.Description
    FileKind.Apps -> Icons.Default.Android
    FileKind.Archives -> Icons.Default.Archive
    FileKind.Folders -> Icons.Default.Folder
    FileKind.Other -> Icons.Default.InsertDriveFile
}

fun fileKindColor(kind: FileKind): Color = when (kind) {
    FileKind.Images -> Color(0xFF2FA36B)
    FileKind.Videos -> Color(0xFFE4572E)
    FileKind.Audio -> Color(0xFF8E44AD)
    FileKind.Docs -> TcBlue
    FileKind.Apps -> Color(0xFF3FA34D)
    FileKind.Archives -> Color(0xFFB7791F)
    FileKind.Folders -> TcBlue
    FileKind.Other -> TcMuted
}

@Composable
fun FileTypeBadge(name: String?, isDirectory: Boolean, size: Int = 52) {
    val kind = fileKindOf(name, isDirectory)
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape(16.dp))
            .background(fileKindColor(kind).copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(fileKindIcon(kind, name), null, tint = fileKindColor(kind), modifier = Modifier.size((size / 2).dp))
    }
}

fun tcFormatSize(bytes: Long): String = when {
    bytes < 0 -> "Unknown size"
    bytes < 1024 -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

@Composable
fun SectionLabel(text: String) {
    Text(
        text.uppercase(), color = TcMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold,
        letterSpacing = 1.2.sp, modifier = Modifier.padding(start = 8.dp, top = 22.dp, bottom = 10.dp)
    )
}

@Composable
fun PillChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val animationsEnabled = LocalTcAnimationsEnabled.current
    val bg by animateColorAsState(
        if (selected) TcInk else TcCard,
        tween(if (animationsEnabled) 200 else 0), label = "chipBg"
    )
    val fg by animateColorAsState(
        if (selected) Color.White else TcInk,
        tween(if (animationsEnabled) 200 else 0), label = "chipFg"
    )
    Box(
        Modifier.clip(CircleShape)
            .background(bg)
            .pressScaleClick(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        Text(label, color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Pastel icon-tile pairs (background, glyph) for tool/library rows. */
private val TcPastelTiles = listOf(
    Color(0xFFE3ECFF) to TcBlue,
    Color(0xFFE2F4E9) to TcGreen,
    Color(0xFFFFF1D6) to Color(0xFFB7791F),
    Color(0xFFFBE7E2) to Color(0xFFD95436),
    Color(0xFFECE7FB) to Color(0xFF7A5FD0),
    Color(0xFFDFF3F5) to Color(0xFF1E8A99),
    Color(0xFFFBEAF2) to Color(0xFFC24E7E),
    Color(0xFFEAF3E2) to Color(0xFF5B8C3E)
)

@Composable
fun ToolRowContent(icon: ImageVector, title: String, subtitle: String, trailing: @Composable () -> Unit = {}) {
    val (tileBg, tileFg) = TcPastelTiles[(title.hashCode() and Int.MAX_VALUE) % TcPastelTiles.size]
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(tileBg),
            contentAlignment = Alignment.Center
        ) { Icon(icon, null, tint = tileFg, modifier = Modifier.size(24.dp)) }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TcInk)
            Text(subtitle, fontSize = 13.sp, color = TcMuted, lineHeight = 18.sp)
        }
        trailing()
    }
}
