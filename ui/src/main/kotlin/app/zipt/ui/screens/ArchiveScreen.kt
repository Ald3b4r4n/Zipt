package app.zipt.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DriveFolderUpload
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.zipt.core.ArchiveEntry
import app.zipt.core.Format
import app.zipt.ui.AppState
import app.zipt.ui.OpenArchive
import app.zipt.ui.components.FileTypeIcon
import app.zipt.ui.components.GradientButton
import app.zipt.ui.components.Pill
import app.zipt.ui.components.StatTile
import app.zipt.ui.components.ZiptCard
import app.zipt.ui.theme.Brand
import app.zipt.ui.theme.MonoNumbers

/** Índice em árvore do conteúdo: filhos de cada pasta e tamanho total de cada pasta. */
private class Tree(entries: List<ArchiveEntry>) {
    val children: Map<String, List<ArchiveEntry>> = entries.groupBy { it.parent }
        .mapValues { (_, list) -> list.sortedWith(compareBy<ArchiveEntry>({ !it.isDirectory }, { it.name.lowercase() })) }
    val dirSize: Map<String, Long> = HashMap<String, Long>().also { map ->
        entries.filter { !it.isDirectory && it.size > 0 }.forEach { e ->
            var p = e.parent
            while (p.isNotEmpty()) {
                map[p] = (map[p] ?: 0L) + e.size
                p = p.substringBeforeLast('/', "")
            }
        }
    }
    val dirCount: Map<String, Int> = children.mapValues { it.value.size }
}

@Composable
fun ArchiveScreen(state: AppState, open: OpenArchive, compact: Boolean, wide: Boolean) {
    val listing = open.listing
    val tree = remember(listing) { Tree(listing.entries) }
    var folder by remember(listing) { mutableStateOf("") }
    var query by remember(listing) { mutableStateOf("") }
    var selected by remember(listing) { mutableStateOf(setOf<String>()) }

    val rows: List<ArchiveEntry> = remember(listing, folder, query) {
        if (query.isBlank()) {
            tree.children[folder].orEmpty()
        } else {
            val q = query.trim().lowercase()
            listing.entries.filter { it.name.lowercase().contains(q) }.sortedWith(compareBy({ !it.isDirectory }, { it.path.lowercase() })).take(2000)
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Barra superior
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (folder.isNotEmpty() && query.isBlank()) folder = folder.substringBeforeLast('/', "") else state.closeArchive() }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Voltar")
            }
            FileTypeIcon(open.picked.displayName, false, size = 38.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(open.picked.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${listing.format.label} · ${Format.count(listing.files, "arquivo", "arquivos")} · ${Format.bytes(listing.totalSize)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (listing.encrypted) Pill("Protegido", Brand.Amber, icon = Icons.Rounded.Lock)
            IconButton(onClick = { state.closeArchive() }) { Icon(Icons.Rounded.Close, "Fechar arquivo") }
        }

        Row(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = if (compact) 12.dp else 20.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Buscar no arquivo") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, "Limpar busca") } },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (query.isBlank()) Breadcrumb(open.picked.displayName, folder) { folder = it }
                // Seleção da visão atual
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    val visible = rows.map { it.path }
                    val all = visible.isNotEmpty() && visible.all { it in selected }
                    Checkbox(checked = all, onCheckedChange = { checked -> selected = if (checked) selected + visible else selected - visible.toSet() })
                    Text(
                        if (selected.isEmpty()) "Selecionar tudo" else Format.count(selected.size, "item selecionado", "itens selecionados"),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected.isNotEmpty()) TextButton(onClick = { selected = emptySet() }) { Text("Limpar") }
                }
                ZiptCard(Modifier.weight(1f).fillMaxWidth()) {
                    if (rows.isEmpty()) {
                        Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Icon(Icons.Rounded.SearchOff, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(40.dp))
                            Text(if (query.isBlank()) "Pasta vazia" else "Nada encontrado para \"$query\"", style = MaterialTheme.typography.titleSmall)
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(rows, key = { it.path }) { e ->
                                EntryRow(
                                    entry = e,
                                    size = if (e.isDirectory) tree.dirSize[e.path] ?: 0 else e.size,
                                    count = if (e.isDirectory) tree.dirCount[e.path] ?: 0 else 0,
                                    showPath = query.isNotBlank(),
                                    checked = e.path in selected,
                                    onCheck = { selected = if (it) selected + e.path else selected - e.path },
                                    onOpen = {
                                        if (e.isDirectory) {
                                            folder = e.path
                                            query = ""
                                        } else {
                                            selected = if (e.path in selected) selected - e.path else selected + e.path
                                        }
                                    },
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), modifier = Modifier.padding(start = 66.dp))
                            }
                        }
                    }
                }
                if (!wide) {
                    Actions(state, selected, Modifier.fillMaxWidth().padding(vertical = 12.dp), compact)
                }
            }
            if (wide) {
                Column(
                    Modifier.width(340.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(end = 20.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Details(open)
                    Actions(state, selected, Modifier.fillMaxWidth(), compact = true)
                }
            }
        }
    }
}

@Composable
private fun Breadcrumb(root: String, folder: String, onNavigate: (String) -> Unit) {
    val parts = if (folder.isEmpty()) emptyList() else folder.split('/')
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 10.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Crumb(root, parts.isEmpty()) { onNavigate("") }
        parts.forEachIndexed { i, name ->
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
            Crumb(name, i == parts.lastIndex) { onNavigate(parts.take(i + 1).joinToString("/")) }
        }
    }
}

@Composable
private fun Crumb(text: String, current: Boolean, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = if (current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
        fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 4.dp),
    )
}

@Composable
private fun EntryRow(
    entry: ArchiveEntry,
    size: Long,
    count: Int,
    showPath: Boolean,
    checked: Boolean,
    onCheck: (Boolean) -> Unit,
    onOpen: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .background(if (checked) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f) else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onOpen)
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FileTypeIcon(entry.name, entry.isDirectory, isLink = entry.isLink)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (entry.encrypted) {
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Rounded.Lock, "Protegido", tint = Brand.Amber, modifier = Modifier.size(14.dp))
                }
            }
            val detail = buildList {
                if (showPath && entry.parent.isNotEmpty()) add(entry.parent)
                if (entry.isDirectory) add(Format.count(count, "item", "itens"))
                if (size > 0 || !entry.isDirectory) add(Format.bytes(size))
                if (entry.isLink) add("atalho (não extraído)")
                entry.modified?.let { add(Format.date(it)) }
            }.joinToString(" · ")
            Text(detail, style = MaterialTheme.typography.bodySmall.merge(MonoNumbers), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Checkbox(checked = checked, onCheckedChange = onCheck)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Details(open: OpenArchive) {
    val l = open.listing
    val packed = open.picked.file.length()
    ZiptCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Detalhes", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile("Formato", l.format.label)
                StatTile("Arquivos", l.files.toString())
                StatTile("Pastas", l.entries.count { it.isDirectory }.toString())
                StatTile("Original", Format.bytes(l.totalSize))
                StatTile("Compactado", Format.bytes(packed))
                if (l.totalSize > 0) StatTile("Redução", Format.saving(packed.toFloat() / l.totalSize), accent = Brand.Green)
            }
            if (l.encrypted) Pill("Protegido por senha", Brand.Amber, icon = Icons.Rounded.Lock)
        }
    }
}

@Composable
private fun Actions(state: AppState, selected: Set<String>, modifier: Modifier, compact: Boolean) {
    val partial = selected.isNotEmpty()
    val label = if (partial) "Extrair seleção (${selected.size})" else "Extrair tudo"
    if (compact) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GradientButton(label, { state.extract(selected.takeIf { partial }) }, Modifier.fillMaxWidth(), icon = Icons.Rounded.Unarchive)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { state.extractTo(selected.takeIf { partial }) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.DriveFolderUpload, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Extrair para…", maxLines = 1)
                }
                OutlinedButton(onClick = { state.testArchive() }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.FactCheck, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Testar", maxLines = 1)
                }
            }
        }
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { state.testArchive() }) {
                Icon(Icons.Rounded.FactCheck, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Testar")
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { state.extractTo(selected.takeIf { partial }) }) {
                Icon(Icons.Rounded.DriveFolderUpload, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Extrair para…")
            }
            GradientButton(label, { state.extract(selected.takeIf { partial }) }, icon = Icons.Rounded.Unarchive)
        }
    }
}
