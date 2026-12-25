package app.telecloud.cloud

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** TeleCloud shared look: light blue-grey gradient, white 24dp cards,
 *  black circular actions, handwritten-style (cursive fallback) headings. */
val TcInk = Color(0xFF111318)
val TcMuted = Color(0xFF7A7F8A)
val TcBlue = Color(0xFF2F6FED)
val TcGreen = Color(0xFF22B45E)
val TcCard = Color.White
val TcGradient = Brush.verticalGradient(
    listOf(Color(0xFFF2F5FA), Color(0xFFE3E9F2), Color(0xFFCBD6E6))
)

@Composable
fun TeleCloudBackground(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(TcGradient)) { content() }
}

@Composable
fun HandHeading(text: String, modifier: Modifier = Modifier, size: Int = 30) {
    Text(
        text, modifier = modifier, fontFamily = FontFamily.Cursive,
        fontWeight = FontWeight.Bold, fontSize = size.sp, color = TcInk, lineHeight = (size + 6).sp
    )
}

@Composable
fun BlackCircleButton(
    icon: ImageVector, description: String, onClick: () -> Unit,
    modifier: Modifier = Modifier, size: Int = 46, enabled: Boolean = true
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
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, tween(120), label = "pressScale")
    return this.graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(interactionSource = interaction, indication = null, enabled = enabled) { onClick() }
}

@Composable
fun WhiteCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    var m = modifier.clip(RoundedCornerShape(24.dp)).background(TcCard)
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
            Modifier.size(92.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.75f)),
            contentAlignment = Alignment.Center
        ) { Icon(icon, null, tint = TcMuted, modifier = Modifier.size(42.dp)) }
        Spacer(Modifier.height(18.dp))
        HandHeading(title, size = 24)
        Spacer(Modifier.height(6.dp))
        Text(subtitle, color = TcMuted, fontSize = 14.sp)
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
    FileKind.Docs -> Color(0xFF2F6FED)
    FileKind.Apps -> Color(0xFF3FA34D)
    FileKind.Archives -> Color(0xFFB7791F)
    FileKind.Folders -> Color(0xFF2F6FED)
    FileKind.Other -> Color(0xFF7A7F8A)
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
    Box(
        Modifier.clip(CircleShape)
            .background(if (selected) TcInk else Color.White)
            .pressScaleClick(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        Text(label, color = if (selected) Color.White else TcInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun ToolRowContent(icon: ImageVector, title: String, subtitle: String, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(54.dp).clip(CircleShape).background(Color(0xFFF0F2F6)),
            contentAlignment = Alignment.Center
        ) { Icon(icon, null, tint = TcInk, modifier = Modifier.size(26.dp)) }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TcInk)
            Text(subtitle, fontSize = 13.sp, color = TcMuted, lineHeight = 18.sp)
        }
        trailing()
    }
}
