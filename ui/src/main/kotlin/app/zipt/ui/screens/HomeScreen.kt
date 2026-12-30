package app.zipt.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.zipt.core.ActivityKind
import app.zipt.core.ActivityRecord
import app.zipt.core.ArchiveFormat
import app.zipt.core.Format
import app.zipt.ui.AppState
import app.zipt.ui.Screen
import app.zipt.ui.Updater
import app.zipt.ui.components.Pill
import app.zipt.ui.components.SectionTitle
import app.zipt.ui.components.ZiptCard
import app.zipt.ui.components.ZiptLogo
import app.zipt.ui.theme.Brand
import app.zipt.ui.theme.LocalZiptColors

@Composable
fun HomeScreen(state: AppState, compact: Boolean, wide: Boolean) {
    val history by state.history.items.collectAsState()
    val update by state.updater.state.collectAsState()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 1100.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(if (compact) 16.dp else 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Hero(state, compact)
            if (update is Updater.State.Available) {
                val u = update as Updater.State.Available
                ZiptCard(Modifier.fillMaxWidth(), onClick = { state.screen = Screen.ABOUT }) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.NewReleases, null, tint = Brand.Cyan)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Zipt ${u.release.version} disponível", style = MaterialTheme.typography.titleSmall)
                            Text("Toque para ver as novidades e atualizar", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.outline)
                    }
                }
            }
            val actions = @Composable { mod: Modifier ->
                ActionTile(
                    Icons.Rounded.Unarchive, "Abrir arquivo", "Veja o conteúdo e extraia ZIP, RAR, 7Z, TAR, ZST, ISO, LZH…",
                    listOf(Brand.Cyan, Brand.Blue), mod,
                ) { state.pickAndOpenArchive() }
                ActionTile(
                    Icons.Rounded.Archive, "Compactar", "Crie ZIP e RAR (com senha), 7Z, TAR.GZ, ZST e mais",
                    listOf(Brand.Indigo, Brand.Violet), mod,
                ) { state.screen = Screen.COMPRESS }
            }
            if (compact) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { actions(Modifier.fillMaxWidth()) }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { actions(Modifier.weight(1f)) }
            }
            if (state.platform.isDesktop) DropHint()

            if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.weight(1.4f)) { Recent(state, history) }
                    Column(Modifier.weight(1f)) { Formats() }
                }
            } else {
                Recent(state, history)
                Formats()
            }
        }
    }
}

@Composable
private fun Hero(state: AppState, compact: Boolean) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Brand.heroGradient),
    ) {
        Row(Modifier.padding(if (compact) 20.dp else 28.dp), verticalAlignment = Alignment.CenterVertically) {
            ZiptLogo(state.logo, if (compact) 76.dp else 104.dp)
            Spacer(Modifier.width(if (compact) 16.dp else 24.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Compacte e extraia em segundos",
                    style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                )
                Text(
                    "Rápido, seguro e sem anúncios. Seus arquivos não saem do seu ${if (state.platform.isDesktop) "computador" else "celular"}.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.85f),
                )
                if (!compact) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        Pill("AES-256", Color.White, icon = Icons.Rounded.VerifiedUser)
                        Pill("${ArchiveFormat.entries.size} formatos", Color.White)
                        Pill("Código aberto", Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionTile(icon: ImageVector, title: String, subtitle: String, colors: List<Color>, modifier: Modifier, onClick: () -> Unit) {
    ZiptCard(modifier, onClick = onClick) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(androidx.compose.ui.graphics.Brush.linearGradient(colors)),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(30.dp)) }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun DropHint() {
    val v = LocalZiptColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = if (v.isDark) 0.06f else 0.04f))
            .padding(vertical = 22.dp, horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.CloudUpload, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Text(
            "Arraste para cá: um arquivo compactado para abrir, ou arquivos e pastas para compactar",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Recent(state: AppState, history: List<ActivityRecord>) {
    SectionTitle("Atividade recente") {
        if (history.isNotEmpty()) TextButton(onClick = { state.history.clear() }) { Text("Limpar") }
    }
    ZiptCard(Modifier.fillMaxWidth()) {
        if (history.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(36.dp))
                Spacer(Modifier.height(8.dp))
                Text("Nada por aqui ainda", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Suas extrações e compactações aparecem aqui.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Column {
                history.take(8).forEach { r ->
                    val (icon, color) = when {
                        !r.success -> Icons.Rounded.ErrorOutline to Brand.Red
                        r.kind == ActivityKind.EXTRACT -> Icons.Rounded.Unarchive to Brand.Cyan
                        r.kind == ActivityKind.COMPRESS -> Icons.Rounded.Archive to Brand.Violet
                        else -> Icons.Rounded.CheckCircle to Brand.Green
                    }
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable(enabled = r.path.isNotBlank()) { state.platform.openFolder(r.path) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                            Icon(icon, null, tint = color, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(r.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.width(8.dp))
                        Column(horizontalAlignment = Alignment.End) {
                            Text(Format.date(r.time), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                            if (r.path.isNotBlank()) Icon(Icons.Rounded.FolderOpen, "Abrir pasta", tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Formats() {
    SectionTitle("Formatos")
    ZiptCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Extrair", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ArchiveFormat.entries.forEach { Pill(it.label, Brand.Cyan) }
            }
            Text("Criar", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ArchiveFormat.creatable.forEach { Pill(it.label, Brand.Violet) }
            }
            Text(
                "O RAR criado pelo Zipt abre no WinRAR e no 7-Zip, mas não reduz o tamanho: o algoritmo de compressão é proprietário.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Normal,
            )
        }
    }
}
