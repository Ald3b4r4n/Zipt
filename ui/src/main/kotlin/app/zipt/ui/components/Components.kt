package app.zipt.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.zipt.core.ArchiveFormat
import app.zipt.ui.theme.Brand
import app.zipt.ui.theme.LocalZiptColors

/** Logotipo: a própria arte do ícone; sem a imagem, um quadrado com o gradiente da marca e "Z". */
@Composable
fun ZiptLogo(image: ImageBitmap?, size: Dp, modifier: Modifier = Modifier) {
    if (image != null) {
        Image(image, contentDescription = "Zipt", modifier = modifier.size(size))
    } else {
        Box(
            modifier.size(size).clip(RoundedCornerShape(size * 0.24f)).background(Brand.gradient),
            contentAlignment = Alignment.Center,
        ) { Text("Z", color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.headlineMedium) }
    }
}

/** Barra de progresso com gradiente da marca. */
@Composable
fun GradientProgressBar(progress: Float, modifier: Modifier = Modifier, height: Dp = 10.dp, indeterminate: Boolean = false) {
    val animated by animateFloatAsState(progress.coerceIn(0f, 1f), tween(350), label = "progress")
    val track = LocalZiptColors.current.track
    val shimmer = if (indeterminate) {
        val t = rememberInfiniteTransition(label = "indet")
        t.animateFloat(-0.4f, 1.1f, infiniteRepeatable(tween(1_300, easing = LinearEasing), RepeatMode.Restart), label = "x").value
    } else {
        0f
    }
    Canvas(modifier.fillMaxWidth().height(height)) {
        val r = CornerRadius(size.height / 2, size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        if (indeterminate) {
            val w = size.width * 0.35f
            val x = size.width * shimmer
            val start = x.coerceAtLeast(0f)
            drawRoundRect(
                brush = Brand.progressGradient,
                topLeft = Offset(start, 0f),
                size = Size((w + minOf(0f, x)).coerceIn(0f, size.width - start), size.height),
                cornerRadius = r,
            )
        } else if (animated > 0f) {
            drawRoundRect(Brand.progressGradient, size = Size(maxOf(size.height, size.width * animated), size.height), cornerRadius = r)
        }
    }
}

@Composable
fun ZiptCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val v = LocalZiptColors.current
    Box(
        modifier
            .clip(RoundedCornerShape(22.dp))
            .background(v.card)
            .border(1.dp, v.cardBorder, RoundedCornerShape(22.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
    ) { content() }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

/** Botão principal com o gradiente da marca. */
@Composable
fun GradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 22.dp, vertical = 14.dp),
) {
    Row(
        modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (enabled) Brand.gradient else Brush.linearGradient(listOf(Brand.Slate, Brand.Slate)))
            .alpha(if (enabled) 1f else 0.6f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(contentPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(text, color = Color.White, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
fun Pill(text: String, color: Color, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Row(
        modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = color, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, color = color, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Ícone colorido conforme o tipo do arquivo. */
@Composable
fun FileTypeIcon(name: String, isDirectory: Boolean, modifier: Modifier = Modifier, size: Dp = 40.dp, isLink: Boolean = false) {
    val (icon, color) = fileVisual(name, isDirectory, isLink)
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(color.copy(alpha = 0.15f)),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = color, modifier = Modifier.size(size * 0.55f)) }
}

fun fileVisual(name: String, isDirectory: Boolean, isLink: Boolean = false): Pair<ImageVector, Color> {
    if (isLink) return Icons.Rounded.Link to Brand.Slate
    if (isDirectory) return Icons.Rounded.Folder to Brand.Amber
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "heic", "ico", "tif", "tiff" -> Icons.Rounded.Image to Color(0xFFEC4899)
        "mp4", "mkv", "avi", "mov", "webm", "wmv", "m4v" -> Icons.Rounded.VideoFile to Color(0xFFF43F5E)
        "mp3", "wav", "flac", "ogg", "m4a", "aac", "opus" -> Icons.Rounded.AudioFile to Color(0xFF14B8A6)
        "pdf" -> Icons.Rounded.PictureAsPdf to Brand.Red
        "txt", "md", "doc", "docx", "odt", "rtf", "xls", "xlsx", "csv", "ppt", "pptx", "log" -> Icons.Rounded.Description to Brand.Sky
        "kt", "java", "py", "js", "ts", "c", "cpp", "h", "cs", "go", "rs", "html", "css", "json", "xml", "yml", "yaml", "gradle", "kts" ->
            Icons.Rounded.Code to Brand.Green
        "exe", "msi", "bat", "cmd", "sh", "ps1", "dll" -> Icons.Rounded.Terminal to Brand.Indigo
        "apk", "aab" -> Icons.Rounded.Android to Color(0xFF22C55E)
        else -> if (ArchiveFormat.fromName(name) != null) Icons.Rounded.FolderZip to Brand.Violet else Icons.AutoMirrored.Rounded.InsertDriveFile to Brand.Slate
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, accent: Color? = null) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = LocalZiptColors.current.muted, maxLines = 1)
        Text(
            value,
            style = MaterialTheme.typography.titleSmall,
            color = accent ?: MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Linha de configuração: título, descrição e um controle à direita. */
@Composable
fun SettingRow(title: String, subtitle: String? = null, modifier: Modifier = Modifier, control: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(12.dp))
        control()
    }
}

/** Seletor segmentado (opções lado a lado). */
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { option ->
            val active = option == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable { onSelect(option) }
                    .padding(vertical = 10.dp, horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                val style = MaterialTheme.typography.labelLarge
                // Reduz a fonte quando a opção não cabe (telas estreitas) em vez de cortar.
                androidx.compose.foundation.text.BasicText(
                    label(option),
                    style = style.copy(
                        color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(
                        minFontSize = 10.sp,
                        maxFontSize = style.fontSize,
                        stepSize = 0.5.sp,
                    ),
                )
            }
        }
    }
}
