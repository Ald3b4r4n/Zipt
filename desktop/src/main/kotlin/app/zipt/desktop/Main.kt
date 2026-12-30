package app.zipt.desktop

import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.zipt.core.ArchiveFormat
import app.zipt.core.CrashLog
import app.zipt.core.HistoryStore
import app.zipt.core.ReleaseAsset
import app.zipt.core.ReleaseInfo
import app.zipt.core.SettingsStore
import app.zipt.core.SourceItem
import app.zipt.core.Sources
import app.zipt.ui.AppState
import app.zipt.ui.CompressInput
import app.zipt.ui.PickedArchive
import app.zipt.ui.Platform
import app.zipt.ui.Screen
import app.zipt.ui.ZiptApp
import app.zipt.ui.components.SectionTitle
import app.zipt.ui.components.SettingRow
import app.zipt.ui.components.ZiptCard
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.datatransfer.DataFlavor
import java.io.File
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.UIManager
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Arquivo ou pasta do disco a compactar. */
class FileInput(private val file: File) : CompressInput {
    override val name: String = file.name.ifBlank { file.absolutePath }
    override val isDirectory: Boolean = file.isDirectory
    override val size: Long = if (file.isDirectory) -1 else file.length()
    override val parentDir: String? = file.absoluteFile.parentFile?.absolutePath

    override fun expand(rootName: String): List<SourceItem> {
        val items = Sources.fromFiles(listOf(file))
        // Sources usa o nome original como raiz; troca pelo nome único decidido pela interface.
        if (rootName == name) return items
        return items.map { item ->
            object : SourceItem by item {
                override val path: String = rootName + item.path.removePrefix(name)
            }
        }
    }
}

fun pickedFromFile(f: File) = PickedArchive(f, f.name, f.absoluteFile.parentFile?.absolutePath)

class DesktopPlatform : Platform {
    override val appVersion: String = BuildInfo.VERSION
    override val isDesktop = true
    var frame: Frame? = null
    var onQuit: () -> Unit = {}

    override fun imageResource(name: String): ImageBitmap? = runCatching {
        DesktopPlatform::class.java.getResourceAsStream("/$name")?.use { ImageIO.read(it).toComposeImageBitmap() }
    }.getOrNull()

    override fun takeCrashReport(): String? = CrashLog.take(File(Paths.dataDir, "last-crash.txt"))

    override val updateDir: File get() = File(Paths.dataDir, "updates").apply { mkdirs() }

    /** Só a versão instalada no Windows se atualiza sozinha (o instalador substitui a instalação). */
    override fun pickUpdateAsset(release: ReleaseInfo): ReleaseAsset? =
        if (Paths.isWindows && Paths.appExe != null) release.asset { it.endsWith("-windows-setup.exe") } else null

    override fun installUpdate(file: File) {
        ProcessBuilder(file.absolutePath).directory(file.parentFile).start()
        onQuit()
    }

    private suspend fun fileDialog(title: String, multiple: Boolean, filter: ((String) -> Boolean)? = null): List<File> = withContext(Dispatchers.Main) {
        val dialog = FileDialog(frame, title, FileDialog.LOAD)
        dialog.isMultipleMode = multiple
        if (filter != null) dialog.setFilenameFilter { _, name -> filter(name) }
        dialog.isVisible = true
        dialog.files?.toList().orEmpty()
    }

    override suspend fun pickArchives(): List<PickedArchive> =
        fileDialog("Abrir arquivo compactado", multiple = false) { ArchiveFormat.fromName(it) != null }.map(::pickedFromFile)

    override suspend fun pickFiles(): List<CompressInput> = fileDialog("Escolher arquivos para compactar", multiple = true).map(::FileInput)

    override suspend fun pickFolder(): CompressInput? = chooseDirectory("Escolher pasta para compactar", null)?.let(::FileInput)

    override suspend fun pickOutputDir(initial: String): String? = chooseDirectory("Escolher pasta de destino", initial)?.absolutePath

    private suspend fun chooseDirectory(title: String, initial: String?): File? = withContext(Dispatchers.Main) {
        val chooser = JFileChooser(initial?.let(::File)?.takeIf { it.isDirectory } ?: File(System.getProperty("user.home")))
        chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        chooser.dialogTitle = title
        chooser.approveButtonText = "Selecionar"
        if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
    }

    override fun openFolder(path: String) {
        thread {
            val f = File(path)
            runCatching {
                if (Paths.isWindows) {
                    if (f.isFile) ProcessBuilder("explorer.exe", "/select,", f.absolutePath).start() else ProcessBuilder("explorer.exe", f.absolutePath).start()
                } else {
                    Desktop.getDesktop().open(if (f.isDirectory) f else f.parentFile)
                }
            }
        }
    }

    @Composable
    override fun ExtraSettings(state: AppState) {
        if (!Paths.isWindows) return
        var registered by remember { mutableStateOf(ExplorerMenu.isRegistered()) }
        val scope = rememberCoroutineScope()
        Column {
            SectionTitle("Integração com o Windows")
            ZiptCard(Modifier.fillMaxWidth()) {
                Column {
                    SettingRow(
                        "Menu de contexto clássico",
                        when {
                            Paths.appExe == null -> "Disponível na versão instalada do Zipt."
                            registered -> "Ativo: submenu \"Zipt\" (extrair aqui, extrair em pasta, compactar em ZIP/7Z…) e \"Enviar para > Zipt\". " +
                                "No Windows 11 ele fica em \"Mostrar mais opções\" (Shift+F10)."
                            else -> "Adiciona o submenu \"Zipt\" e \"Enviar para > Zipt\" ao botão direito do mouse."
                        },
                    ) {
                        if (registered) {
                            OutlinedButton(onClick = {
                                ExplorerMenu.unregister()
                                registered = ExplorerMenu.isRegistered()
                                state.message("Itens removidos do menu de contexto")
                            }) { Text("Remover") }
                        } else {
                            FilledTonalButton(
                                enabled = Paths.appExe != null,
                                onClick = {
                                    ExplorerMenu.register()
                                        .onSuccess { state.message("Menu de contexto ativado") }
                                        .onFailure { state.message("Falha ao registrar: ${it.message}", long = true) }
                                    registered = ExplorerMenu.isRegistered()
                                },
                            ) { Text("Ativar") }
                        }
                    }
                    androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    SettingRow(
                        "Programa padrão para compactados",
                        if (Paths.appExe == null) {
                            "Disponível na versão instalada do Zipt."
                        } else {
                            "Abre ZIP, RAR, 7Z, TAR, GZ, CAB, ZST, LZH e outros com dois cliques. O Windows pede para você confirmar cada formato."
                        },
                    ) {
                        FilledTonalButton(
                            enabled = Paths.appExe != null,
                            onClick = {
                                val exe = Paths.appExe ?: return@FilledTonalButton
                                scope.launch {
                                    withContext(Dispatchers.IO) { FileAssociations.register(exe) }
                                        .onSuccess { FileAssociations.openDefaultAppsSettings() }
                                        .onFailure { state.message("Falha ao registrar: ${it.message}", long = true) }
                                }
                            },
                        ) { Text("Tornar padrão") }
                    }
                    if (Win11Menu.isWindows11) {
                        androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        Win11MenuRow(state)
                    }
                }
            }
        }
    }
}

private val incoming = Channel<List<String>>(Channel.UNLIMITED)

/** Argumentos vindos da linha de comando, de outra instância ou do arrastar e soltar. */
private fun dispatch(state: AppState, args: List<String>) {
    var mode = "open"
    val files = mutableListOf<File>()
    for (raw in args) {
        val a = raw.trim().removeSurrounding("\"")
        when (a) {
            "--show" -> Unit
            "--compress", "--extract-here", "--extract-folder", "--extract-to", "--test", "--zip", "--7z" -> mode = a.removePrefix("--")
            else -> File(a).takeIf { it.exists() }?.let { files += it.absoluteFile }
        }
    }
    if (files.isEmpty()) return
    val single = files.singleOrNull()
    val isArchive = single != null && single.isFile && runCatching { ArchiveFormat.detect(single) }.getOrNull() != null
    val parent = files.first().parent
    when {
        mode == "extract-here" && single != null -> state.openArchive(pickedFromFile(single)) { state.extract(targetDir = parent, subfolder = false) }
        mode == "extract-folder" && single != null -> state.openArchive(pickedFromFile(single)) { state.extract(targetDir = parent, subfolder = true) }
        mode == "extract-to" && single != null -> state.openArchive(pickedFromFile(single)) { state.extractTo() }
        mode == "test" && single != null -> state.openArchive(pickedFromFile(single)) { state.testArchive() }
        mode == "zip" -> state.quickCompress(files.map(::FileInput), ArchiveFormat.ZIP, parent)
        mode == "7z" -> state.quickCompress(files.map(::FileInput), ArchiveFormat.SEVEN_Z, parent)
        // Na tela de compactação, um .zip arrastado entra na lista em vez de abrir.
        mode == "open" && isArchive && !(state.screen == Screen.COMPRESS && state.archive == null) -> state.openArchive(pickedFromFile(single!!))
        else -> state.addCompressInputs(files.map(::FileInput))
    }
}

/**
 * O menu clássico do Explorer abre um processo por item selecionado; junta os pedidos
 * de "compactar direto" que chegam em sequência para gerar um único arquivo.
 */
private suspend fun nextBatch(first: List<String>): List<List<String>> {
    val quick = first.any { it == "--zip" || it == "--7z" }
    if (!quick) return listOf(first)
    val merged = first.toMutableList()
    val others = mutableListOf<List<String>>()
    while (true) {
        val next = kotlinx.coroutines.withTimeoutOrNull(900) { incoming.receive() } ?: break
        if (next.firstOrNull { it.startsWith("--") } == first.firstOrNull { it.startsWith("--") }) {
            merged += next.filterNot { it.startsWith("--") }
        } else {
            others += next
        }
    }
    return listOf(merged) + others
}

@OptIn(ExperimentalComposeUiApi::class)
fun main(args: Array<String>) {
    val instance = SingleInstance()
    if (!instance.acquire(args.toList())) return
    if (args.isNotEmpty()) incoming.trySend(args.toList())
    CrashLog.install(
        File(Paths.dataDir, "last-crash.txt"),
        "Zipt ${BuildInfo.VERSION} · ${System.getProperty("os.name")} ${System.getProperty("os.version")} · Java ${System.getProperty("java.version")}",
    )
    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }

    val settings = SettingsStore(File(Paths.dataDir, "settings.properties"), Paths.defaultOutput)
    val history = HistoryStore(File(Paths.dataDir, "history.tsv"))
    val icon = BitmapPainter(ImageIO.read(DesktopPlatform::class.java.getResourceAsStream("/zipt.png")).toComposeImageBitmap())
    val platform = DesktopPlatform()
    if (Paths.isWindows) Thread { runCatching { FileAssociations.ensureRegistered() }; runCatching { ExplorerMenu.autoRegister() }; runCatching { Win11Menu.refreshIfEnabled() } }.apply { isDaemon = true }.start()
    // Restos de atualizações anteriores.
    runCatching { platform.updateDir.listFiles()?.forEach { it.delete() } }

    application(exitProcessOnExit = true) {
        val scope = rememberCoroutineScope()
        val state = remember { AppState(platform, settings, history, scope) }
        val windowState = rememberWindowState(size = DpSize(1180.dp, 800.dp), position = WindowPosition.PlatformDefault)

        fun quit() {
            state.cancelJob()
            instance.release()
            exitApplication()
        }
        platform.onQuit = { quit() }

        LaunchedEffect(Unit) {
            instance.listen { incoming.trySend(it) }
            for (first in incoming) {
                for (batch in nextBatch(first)) runCatching { dispatch(state, batch) }
                SwingUtilities.invokeLater {
                    platform.frame?.let { f ->
                        if (f.state == Frame.ICONIFIED) f.state = Frame.NORMAL
                        f.toFront()
                        f.requestFocus()
                    }
                }
            }
        }

        Window(onCloseRequest = { quit() }, state = windowState, title = "Zipt", icon = icon) {
            DisposableEffect(Unit) {
                platform.frame = window
                window.minimumSize = java.awt.Dimension(400, 600)
                onDispose { platform.frame = null }
            }
            val dropTarget = remember {
                object : DragAndDropTarget {
                    override fun onDrop(event: DragAndDropEvent): Boolean {
                        val t = event.awtTransferable
                        if (!t.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return false
                        return runCatching {
                            @Suppress("UNCHECKED_CAST")
                            val files = t.getTransferData(DataFlavor.javaFileListFlavor) as List<File>
                            incoming.trySend(files.map { it.absolutePath })
                            true
                        }.getOrDefault(false)
                    }
                }
            }
            Box(Modifier.fillMaxSize().dragAndDropTarget(shouldStartDragAndDrop = { true }, target = dropTarget)) {
                ZiptApp(state)
            }
        }
    }
}

@Composable
private fun Win11MenuRow(state: AppState) {
    var installed by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { installed = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { Win11Menu.isInstalled() }.getOrDefault(false) } }
    val scope = rememberCoroutineScope()
    SettingRow(
        "Menu do Windows 11",
        when {
            !Win11Menu.available -> "Disponível na versão instalada do Zipt."
            installed == true -> "Ativo: \"Extrair com Zipt\" e \"Compactar com Zipt\" direto no botão direito, sem \"Mostrar mais opções\"."
            else -> "Coloca \"Extrair com Zipt\" e \"Compactar com Zipt\" no menu principal. Na primeira vez o Windows pede permissão de administrador para confiar no Zipt."
        },
    ) {
        if (installed == true) {
            OutlinedButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    kotlinx.coroutines.withContext(Dispatchers.IO) { Win11Menu.disable() }
                    installed = kotlinx.coroutines.withContext(Dispatchers.IO) { Win11Menu.isInstalled() }
                    busy = false
                    state.message("Removido do menu do Windows 11")
                }
            }) { Text("Remover") }
        } else {
            FilledTonalButton(enabled = !busy && installed != null && Win11Menu.available, onClick = {
                busy = true
                scope.launch {
                    val r = kotlinx.coroutines.withContext(Dispatchers.IO) { Win11Menu.enable() }
                    installed = kotlinx.coroutines.withContext(Dispatchers.IO) { Win11Menu.isInstalled() }
                    busy = false
                    r.onSuccess { state.message("Pronto: clique com o botão direito em um arquivo", long = true) }
                        .onFailure { state.message("Não foi possível ativar: ${it.message}", long = true) }
                }
            }) { Text(if (busy) "Ativando…" else "Ativar") }
        }
    }
}
