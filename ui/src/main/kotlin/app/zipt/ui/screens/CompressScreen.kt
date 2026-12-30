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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.zipt.core.ArchiveFormat
import app.zipt.core.CompressionLevel
import app.zipt.core.Format
import app.zipt.ui.AppState
import app.zipt.ui.components.FileTypeIcon
import app.zipt.ui.components.GradientButton
import app.zipt.ui.components.SectionTitle
import app.zipt.ui.components.Segmented
import app.zipt.ui.components.ZiptCard
import app.zipt.ui.theme.Brand

fun formatHint(f: ArchiveFormat): String = when (f) {
    ArchiveFormat.ZIP -> "Universal: abre em qualquer sistema. Aceita senha AES-256."
    ArchiveFormat.SEVEN_Z -> "Melhor compressão (LZMA2), ideal para guardar e enviar."
    ArchiveFormat.RAR -> "Abre no WinRAR e no 7-Zip. Agrupa sem comprimir: o algoritmo do RAR é proprietário. Aceita senha AES-256."
    ArchiveFormat.TAR -> "Só agrupa, sem comprimir. Preserva a estrutura (Linux)."
    ArchiveFormat.TAR_GZ -> "Padrão no Linux: TAR comprimido com gzip."
    ArchiveFormat.TGZ -> "O mesmo que TAR.GZ, com extensão curta."
    ArchiveFormat.GZ -> "Comprime um único arquivo com gzip."
    ArchiveFormat.CAB -> "Gabinete do Windows (MSZIP), abre no Explorador."
    ArchiveFormat.TAR_BZ2 -> "TAR com bzip2: comprime mais que gzip, mais lento."
    ArchiveFormat.TAR_XZ -> "TAR com XZ (LZMA2): compressão alta no Linux."
    ArchiveFormat.TAR_ZST -> "TAR com Zstandard: quase tão pequeno quanto XZ, muito mais rápido."
    ArchiveFormat.BZ2 -> "Comprime um único arquivo com bzip2."
    ArchiveFormat.XZ -> "Comprime um único arquivo com XZ (LZMA2)."
    ArchiveFormat.ZST -> "Comprime um único arquivo com Zstandard, muito rápido."
    else -> ""
}

@Composable
fun CompressScreen(state: AppState, compact: Boolean, wide: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 1100.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(if (compact) 16.dp else 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column {
                Text("Compactar", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Escolha os itens, o formato e onde salvar.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) { Items(state) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Options(state)
                        Submit(state)
                    }
                }
            } else {
                Items(state)
                Options(state)
                Submit(state)
            }
        }
    }
}

@Composable
private fun Items(state: AppState) {
    SectionTitle("Itens") {
        if (state.compressItems.isNotEmpty()) TextButton(onClick = { state.clearCompress() }) { Text("Limpar") }
    }
    ZiptCard(Modifier.fillMaxWidth()) {
        Column {
            if (state.compressItems.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(64.dp).clip(RoundedCornerShape(20.dp)).background(Brand.gradient),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.Archive, null, tint = Color.White, modifier = Modifier.size(32.dp)) }
                    Spacer(Modifier.height(12.dp))
                    Text("Nenhum item ainda", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (state.platform.isDesktop) "Adicione arquivos e pastas ou arraste-os para a janela." else "Adicione arquivos e pastas do aparelho.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                state.compressItems.forEach { item ->
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        FileTypeIcon(item.name, item.isDirectory)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (item.isDirectory) "Pasta" else Format.bytes(item.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { state.removeCompressInput(item) }) { Icon(Icons.Rounded.Close, "Remover") }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(onClick = { state.pickFilesToCompress() }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.NoteAdd, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Arquivos", maxLines = 1)
                }
                FilledTonalButton(onClick = { state.pickFolderToCompress() }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.CreateNewFolder, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Pasta", maxLines = 1)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Options(state: AppState) {
    SectionTitle("Formato")
    ZiptCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ArchiveFormat.creatable.forEach { f ->
                    val active = f == state.compressFormat
                    Text(
                        f.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (active) Color.White else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .then(
                                if (active) {
                                    Modifier.background(Brand.gradient)
                                } else {
                                    Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                                },
                            )
                            .clickable { state.setFormat(f) }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                    )
                }
            }
            Text(formatHint(state.compressFormat), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    SectionTitle("Compressão")
    ZiptCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val storeOnly = state.compressFormat.storeOnly
            val levels = if (storeOnly) listOf(CompressionLevel.STORE) else CompressionLevel.entries
            Segmented(levels, if (storeOnly) CompressionLevel.STORE else state.compressLevel, { it.label }, { if (!storeOnly) state.compressLevel = it }, Modifier.fillMaxWidth())
            Text(
                if (storeOnly) "${state.compressFormat.label} criado pelo Zipt só agrupa os arquivos, sem reduzir o tamanho." else state.compressLevel.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (state.compressFormat.supportsPassword) {
        SectionTitle("Proteção")
        ZiptCard(Modifier.fillMaxWidth()) {
            var visible by remember { mutableStateOf(false) }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.compressPassword,
                    onValueChange = { state.compressPassword = it },
                    label = { Text("Senha (opcional)") },
                    leadingIcon = { Icon(Icons.Rounded.Lock, null) },
                    singleLine = true,
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { visible = !visible }) {
                            Icon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (visible) "Ocultar" else "Mostrar")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    when {
                        state.compressPassword.isEmpty() -> "Sem senha, qualquer pessoa abre o arquivo."
                        state.compressFormat == ArchiveFormat.RAR -> "Criptografia AES-256 dos dados e dos nomes. Sem a senha não há como recuperar nada."
                        else -> "Criptografia AES-256. Sem a senha não há como recuperar os dados."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.compressPassword.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else Brand.Amber,
                )
            }
        }
    }

    SectionTitle("Destino")
    ZiptCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = state.compressName,
                onValueChange = {
                    state.compressName = it
                    state.compressNameEdited = it.isNotBlank()
                },
                label = { Text("Nome do arquivo") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Folder, null, tint = Brand.Amber)
                Spacer(Modifier.width(10.dp))
                Text(
                    state.compressDir ?: state.settingsStore.current.outputDir,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { state.pickCompressDir() }) { Text("Alterar") }
            }
        }
    }
}

@Composable
private fun Submit(state: AppState) {
    val problem = state.compressProblem()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)) {
        GradientButton(
            "Compactar em ${state.compressFormat.label}",
            onClick = { state.compress() },
            modifier = Modifier.fillMaxWidth(),
            icon = Icons.Rounded.Archive,
            enabled = problem == null,
        )
        if (problem != null && state.compressItems.isNotEmpty()) {
            Text(problem, style = MaterialTheme.typography.bodySmall, color = Brand.Amber)
        }
    }
}
