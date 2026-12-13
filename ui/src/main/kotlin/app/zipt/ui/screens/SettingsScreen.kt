package app.zipt.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.zipt.core.ArchiveFormat
import app.zipt.core.CompressionLevel
import app.zipt.core.ThemeMode
import app.zipt.ui.AppState
import app.zipt.ui.Screen
import app.zipt.ui.components.SectionTitle
import app.zipt.ui.components.Segmented
import app.zipt.ui.components.SettingRow
import app.zipt.ui.components.ZiptCard
import app.zipt.ui.theme.Brand

@Composable
fun SettingsScreen(state: AppState) {
    val s by state.settingsStore.settings.collectAsState()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 760.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Ajustes", style = MaterialTheme.typography.headlineMedium)

            SectionTitle("Aparência")
            ZiptCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Segmented(
                        listOf(ThemeMode.SYSTEM, ThemeMode.LIGHT, ThemeMode.DARK),
                        s.theme,
                        { when (it) { ThemeMode.SYSTEM -> "Sistema"; ThemeMode.LIGHT -> "Claro"; ThemeMode.DARK -> "Escuro" } },
                        { mode -> state.updateSettings { it.copy(theme = mode) } },
                        Modifier.fillMaxWidth(),
                    )
                }
            }

            SectionTitle("Compactação padrão")
            ZiptCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Formato", style = MaterialTheme.typography.titleSmall)
                    Segmented(
                        listOf(ArchiveFormat.ZIP, ArchiveFormat.SEVEN_Z, ArchiveFormat.TAR_GZ, ArchiveFormat.CAB),
                        s.defaultFormat.takeIf { it in listOf(ArchiveFormat.ZIP, ArchiveFormat.SEVEN_Z, ArchiveFormat.TAR_GZ, ArchiveFormat.CAB) } ?: ArchiveFormat.ZIP,
                        { it.label },
                        { state.setDefaultFormat(it) },
                        Modifier.fillMaxWidth(),
                    )
                    Text("Nível", style = MaterialTheme.typography.titleSmall)
                    Segmented(CompressionLevel.entries, s.defaultLevel, { it.label }, { state.setDefaultLevel(it) }, Modifier.fillMaxWidth())
                }
            }

            SectionTitle("Extração e saída")
            ZiptCard(Modifier.fillMaxWidth()) {
                Column {
                    SettingRow("Extrair em uma pasta nova", "Cria uma pasta com o nome do arquivo (ex.: Fotos/)") {
                        Switch(s.extractToSubfolder, { v -> state.updateSettings { it.copy(extractToSubfolder = v) } })
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingRow("Salvar ao lado do original", "Quando possível, o resultado fica na mesma pasta do arquivo de origem") {
                        Switch(s.saveNextToSource, { v -> state.updateSettings { it.copy(saveNextToSource = v) } })
                    }
                    if (state.platform.isDesktop) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingRow("Abrir a pasta ao concluir", "Mostra o resultado no Explorador de Arquivos") {
                            Switch(s.openFolderAfter, { v -> state.updateSettings { it.copy(openFolderAfter = v) } })
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Folder, null, tint = Brand.Amber)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Pasta de saída", style = MaterialTheme.typography.titleSmall)
                            Text(s.outputDir, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = { state.pickDefaultOutputDir() }) { Text("Alterar") }
                    }
                }
            }

            state.platform.ExtraSettings(state)

            SectionTitle("Atualizações")
            ZiptCard(Modifier.fillMaxWidth()) {
                SettingRow("Verificar ao abrir", "Avisa quando houver versão nova no GitHub") {
                    Switch(s.autoCheckUpdates, { v -> state.updateSettings { it.copy(autoCheckUpdates = v) } })
                }
            }
            UpdateCard(state.updater)

            ZiptCard(Modifier.fillMaxWidth().padding(top = 8.dp), onClick = { state.screen = Screen.ABOUT }) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Info, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Sobre o Zipt", style = MaterialTheme.typography.titleSmall)
                        Text("Versão ${state.platform.appVersion} · desenvolvedor e links", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.outline)
                }
            }
            Spacer(Modifier.padding(8.dp))
        }
    }
}
