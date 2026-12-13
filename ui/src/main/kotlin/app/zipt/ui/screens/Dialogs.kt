package app.zipt.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.zipt.core.ActivityKind
import app.zipt.core.Format
import app.zipt.ui.AppState
import app.zipt.ui.JobResult
import app.zipt.ui.PasswordPrompt
import app.zipt.ui.RunningJob
import app.zipt.ui.components.GradientProgressBar
import app.zipt.ui.components.ZiptCard
import app.zipt.ui.components.ZiptLogo
import app.zipt.ui.theme.Brand
import app.zipt.ui.theme.MonoNumbers
import kotlinx.coroutines.delay

/** Progresso da tarefa atual: arquivo, porcentagem, velocidade e cancelar. */
@Composable
fun JobDialog(state: AppState, job: RunningJob) {
    var done by remember { mutableLongStateOf(0L) }
    var total by remember { mutableLongStateOf(0L) }
    var speed by remember { mutableLongStateOf(0L) }
    var current by remember { mutableStateOf("") }
    LaunchedEffect(job) {
        var lastDone = 0L
        var lastTime = System.nanoTime()
        var tick = 0
        while (true) {
            val c = job.control
            done = c.done
            total = c.total
            current = c.current
            val now = System.nanoTime()
            if (now - lastTime >= 500_000_000L) {
                val inst = ((done - lastDone) * 1_000_000_000L / (now - lastTime)).coerceAtLeast(0)
                speed = if (speed == 0L) inst else (speed * 6 + inst * 4) / 10
                lastDone = done
                lastTime = now
            }
            if (++tick % 8 == 0) state.platform.onJobProgress(job.title, c.fraction)
            delay(120)
        }
    }
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        ZiptCard(Modifier.widthIn(max = 480.dp).fillMaxWidth()) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ZiptLogo(state.logo, 44.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(job.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            when (job.kind) {
                                ActivityKind.EXTRACT -> "Extraindo arquivos"
                                ActivityKind.COMPRESS -> "Compactando"
                                ActivityKind.TEST -> "Verificando integridade"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
                GradientProgressBar(fraction ?: 0f, indeterminate = fraction == null)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        fraction?.let { Format.percent(it) } ?: Format.bytes(done),
                        style = MaterialTheme.typography.headlineSmall.merge(MonoNumbers),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.weight(1f))
                    Column(horizontalAlignment = Alignment.End) {
                        if (total > 0) Text("${Format.bytes(done)} de ${Format.bytes(total)}", style = MaterialTheme.typography.bodySmall.merge(MonoNumbers))
                        if (speed > 0) {
                            val eta = if (total > 0 && speed > 0) " · ${formatEta((total - done) / speed)}" else ""
                            Text(Format.speed(speed) + eta, style = MaterialTheme.typography.bodySmall.merge(MonoNumbers), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Text(
                    current.ifBlank { "Preparando…" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = { state.cancelJob() }, enabled = !job.control.cancelled) { Text("Cancelar") }
                }
            }
        }
    }
}

private fun formatEta(seconds: Long): String = when {
    seconds <= 0 -> "terminando"
    seconds < 60 -> "${seconds}s restantes"
    seconds < 3600 -> "${seconds / 60}min ${seconds % 60}s restantes"
    else -> "${seconds / 3600}h ${(seconds % 3600) / 60}min restantes"
}

@Composable
fun OpeningDialog() {
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        ZiptCard {
            Row(Modifier.padding(horizontal = 28.dp, vertical = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 3.dp)
                Spacer(Modifier.width(18.dp))
                Text("Lendo o conteúdo…", style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

@Composable
fun ResultDialog(state: AppState, result: JobResult) {
    Dialog(onDismissRequest = { state.result = null }) {
        ZiptCard(Modifier.widthIn(max = 480.dp).fillMaxWidth()) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(Brand.Green.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = Brand.Green, modifier = Modifier.size(34.dp))
                }
                Text(result.title, style = MaterialTheme.typography.headlineSmall)
                result.lines.forEachIndexed { i, line ->
                    Text(
                        line,
                        style = if (i == 0) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodySmall,
                        color = if (i == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { state.result = null }) { Text("Fechar") }
                    if (result.file != null && state.platform.canShare) {
                        OutlinedButton(onClick = { state.platform.shareFile(result.file) }) {
                            Icon(Icons.Rounded.Share, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Compartilhar")
                        }
                    }
                    if (result.path != null) {
                        Button(onClick = {
                            state.platform.openFolder(result.path)
                            state.result = null
                        }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Abrir pasta")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PasswordDialog(state: AppState, prompt: PasswordPrompt) {
    var password by remember(prompt) { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(prompt) { runCatching { focus.requestFocus() } }
    fun submit() {
        if (password.isEmpty()) return
        state.passwordPrompt = null
        prompt.onPassword(password)
    }
    AlertDialog(
        onDismissRequest = { state.passwordPrompt = null },
        icon = { Icon(if (prompt.wrong) Icons.Rounded.Warning else Icons.Rounded.Lock, null, tint = if (prompt.wrong) Brand.Amber else MaterialTheme.colorScheme.primary) },
        title = { Text(if (prompt.wrong) "Senha incorreta" else "Arquivo protegido") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (prompt.wrong) "A senha não abriu ${prompt.picked.displayName}. Tente de novo." else "Digite a senha de ${prompt.picked.displayName}.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Senha") },
                    singleLine = true,
                    isError = prompt.wrong && password.isEmpty(),
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    trailingIcon = {
                        IconButton(onClick = { visible = !visible }) {
                            Icon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (visible) "Ocultar" else "Mostrar")
                        }
                    },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
        },
        confirmButton = { Button(onClick = { submit() }, enabled = password.isNotEmpty()) { Text("Desbloquear") } },
        dismissButton = { TextButton(onClick = { state.passwordPrompt = null }) { Text("Cancelar") } },
    )
}

@Composable
fun CrashDialog(state: AppState, report: String) {
    AlertDialog(
        onDismissRequest = { state.crashReport = null },
        icon = { Icon(Icons.Rounded.Warning, null, tint = Brand.Amber) },
        title = { Text("O Zipt fechou inesperadamente") },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                Text("Detalhes do erro da última execução:", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.size(8.dp))
                Text(report.take(4000), style = MaterialTheme.typography.bodySmall.merge(MonoNumbers))
            }
        },
        confirmButton = { TextButton(onClick = { state.crashReport = null }) { Text("Fechar") } },
    )
}
