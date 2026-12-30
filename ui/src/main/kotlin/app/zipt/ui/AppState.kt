package app.zipt.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.zipt.core.ActivityKind
import app.zipt.core.ActivityRecord
import app.zipt.core.ArchiveFormat
import app.zipt.core.ArchiveListing
import app.zipt.core.Archives
import app.zipt.core.CancelledException
import app.zipt.core.CompressionLevel
import app.zipt.core.Format
import app.zipt.core.HistoryStore
import app.zipt.core.JobControl
import app.zipt.core.PasswordRequiredException
import app.zipt.core.PathSafety
import app.zipt.core.SettingsStore
import app.zipt.core.SourceItem
import app.zipt.core.WrongPasswordException
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { HOME, COMPRESS, SETTINGS, ABOUT }

/** Arquivo aberto no visualizador. */
class OpenArchive(val picked: PickedArchive, val listing: ArchiveListing, val password: String?)

/** Tarefa em andamento (diálogo de progresso). */
class RunningJob(val title: String, val kind: ActivityKind, val control: JobControl) {
    val started: Long = System.currentTimeMillis()
}

/** Resultado mostrado ao fim de uma tarefa. */
class JobResult(
    val kind: ActivityKind,
    val title: String,
    val lines: List<String>,
    val path: String?,
    /** Arquivo criado (para compartilhar no Android). */
    val file: String? = null,
)

/** Pedido de senha para abrir/extrair. */
class PasswordPrompt(val picked: PickedArchive, val wrong: Boolean, val onPassword: (String) -> Unit)

class AppState(
    val platform: Platform,
    val settingsStore: SettingsStore,
    val history: HistoryStore,
    private val scope: CoroutineScope,
) {
    var screen by mutableStateOf(Screen.HOME)
    var archive by mutableStateOf<OpenArchive?>(null)
        private set
    var opening by mutableStateOf(false)
        private set
    var job by mutableStateOf<RunningJob?>(null)
        private set
    var result by mutableStateOf<JobResult?>(null)
    var passwordPrompt by mutableStateOf<PasswordPrompt?>(null)
    var crashReport by mutableStateOf(platform.takeCrashReport())
    val snackbar = SnackbarHostState()
    val updater = Updater(platform, scope)
    val logo = platform.imageResource(if (platform.isDesktop) "zipt.png" else "zipt_logo.png")

    // ---- Compactação
    val compressItems = mutableStateListOf<CompressInput>()
    var compressFormat by mutableStateOf(settingsStore.current.defaultFormat)
    var compressLevel by mutableStateOf(settingsStore.current.defaultLevel)
    var compressPassword by mutableStateOf("")
    var compressName by mutableStateOf("")
    var compressNameEdited by mutableStateOf(false)
    var compressDir by mutableStateOf<String?>(null)

    init {
        if (settingsStore.current.autoCheckUpdates) updater.check(silent = true)
    }

    fun message(text: String, long: Boolean = false) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text, duration = if (long) SnackbarDuration.Long else SnackbarDuration.Short)
        }
    }

    /** Voltar: fecha o visualizador ou volta ao início. Devolve false se não há para onde voltar. */
    fun onBack(): Boolean {
        when {
            passwordPrompt != null -> passwordPrompt = null
            archive != null -> closeArchive()
            screen == Screen.ABOUT -> screen = Screen.SETTINGS
            screen != Screen.HOME -> screen = Screen.HOME
            else -> return false
        }
        return true
    }

    // ------------------------------------------------------------------ Abrir

    fun pickAndOpenArchive() {
        scope.launch {
            val picked = runCatching { platform.pickArchives() }.getOrElse {
                message("Não foi possível abrir: ${it.message}", long = true)
                return@launch
            }
            if (picked.isEmpty()) return@launch
            // Vários volumes (.part1.rar, .part2.rar…): abre o primeiro, os demais ficam ao lado.
            val first = picked.sortedBy { it.displayName.lowercase() }.let { sorted ->
                sorted.firstOrNull { ArchiveFormat.fromName(it.displayName) != null } ?: sorted.first()
            }
            openArchive(first)
        }
    }

    /** Abre e lista [picked]; [then] roda depois de aberto (ex.: "Extrair aqui"). */
    fun openArchive(picked: PickedArchive, password: String? = null, then: (() -> Unit)? = null) {
        scope.launch {
            opening = true
            val result = withContext(Dispatchers.IO) { runCatching { Archives.list(picked.file, password) } }
            opening = false
            result.onSuccess { listing ->
                closeArchive(keep = picked)
                archive = OpenArchive(picked, listing, password)
                then?.invoke()
            }.onFailure { e ->
                when (e) {
                    is PasswordRequiredException, is WrongPasswordException -> passwordPrompt =
                        PasswordPrompt(picked, wrong = e is WrongPasswordException) { pwd -> openArchive(picked, pwd, then) }
                    else -> {
                        message(e.message ?: "Não foi possível abrir ${picked.displayName}", long = true)
                        if (picked.temporary && archive?.picked != picked) runCatching { picked.file.parentFile?.deleteRecursively() }
                    }
                }
            }
        }
    }

    fun closeArchive(keep: PickedArchive? = null) {
        val current = archive
        archive = null
        // Cópias temporárias (Android) ficam numa pasta própria, com todos os volumes.
        if (current != null && current.picked != keep && current.picked.temporary) {
            runCatching { current.picked.file.parentFile?.deleteRecursively() }
        }
    }

    // ------------------------------------------------------------------ Extrair

    private fun baseOutputDir(picked: PickedArchive): File {
        val s = settingsStore.current
        val src = picked.sourceDir?.let(::File)
        return if (s.saveNextToSource && src != null && src.isDirectory && src.canWrite()) src else File(s.outputDir)
    }

    /** Extrai o arquivo aberto (ou só a [selection]). [targetDir] força a pasta base. */
    fun extract(selection: Set<String>? = null, targetDir: String? = null, subfolder: Boolean? = null) {
        val open = archive ?: return
        val base = targetDir?.let(::File) ?: baseOutputDir(open.picked)
        val name = PathSafety.archiveBaseName(open.picked.displayName)
        val dest = if (subfolder ?: settingsStore.current.extractToSubfolder) PathSafety.uniqueChild(base, name, isDirectory = true) else base
        runJob(
            title = "Extraindo ${open.picked.displayName}",
            kind = ActivityKind.EXTRACT,
            work = { control -> Archives.extract(open.picked.file, dest, open.password, selection, control, open.listing.format, open.listing) },
            onSuccess = { r ->
                val lines = buildList {
                    add(Format.count(r.files, "arquivo extraído", "arquivos extraídos") + " · " + Format.bytes(r.bytes))
                    if (r.skippedLinks > 0) add(Format.count(r.skippedLinks, "atalho ignorado", "atalhos ignorados") + " (links simbólicos)")
                    add(r.outputDir.absolutePath)
                }
                history.add(ActivityRecord(System.currentTimeMillis(), ActivityKind.EXTRACT, open.picked.displayName, lines.first(), r.outputDir.absolutePath, true))
                if (settingsStore.current.openFolderAfter && platform.isDesktop) platform.openFolder(r.outputDir.absolutePath)
                JobResult(ActivityKind.EXTRACT, "Extração concluída", lines, r.outputDir.absolutePath)
            },
            onFailure = { e ->
                // Não deixa pasta vazia/parcial de uma extração que falhou logo no início.
                if (dest != base && dest.exists() && dest.walkTopDown().none { it.isFile }) dest.deleteRecursively()
                if (e is PasswordRequiredException || e is WrongPasswordException) {
                    passwordPrompt = PasswordPrompt(open.picked, e is WrongPasswordException) { pwd ->
                        archive = OpenArchive(open.picked, open.listing, pwd)
                        extract(selection, targetDir, subfolder)
                    }
                    true
                } else {
                    false
                }
            },
        )
    }

    fun extractTo(selection: Set<String>? = null) {
        val open = archive ?: return
        scope.launch {
            val dir = platform.pickOutputDir(baseOutputDir(open.picked).absolutePath) ?: return@launch
            extract(selection, dir)
        }
    }

    fun testArchive() {
        val open = archive ?: return
        runJob(
            title = "Testando ${open.picked.displayName}",
            kind = ActivityKind.TEST,
            work = { control -> Archives.test(open.picked.file, open.password, control, open.listing.format) },
            onSuccess = { n ->
                val line = "${Format.count(n, "arquivo verificado", "arquivos verificados")}, nenhum erro encontrado"
                history.add(ActivityRecord(System.currentTimeMillis(), ActivityKind.TEST, open.picked.displayName, line, open.picked.sourceDir ?: "", true))
                JobResult(ActivityKind.TEST, "Arquivo íntegro", listOf(line), null)
            },
            onFailure = { e ->
                if (e is PasswordRequiredException || e is WrongPasswordException) {
                    passwordPrompt = PasswordPrompt(open.picked, e is WrongPasswordException) { pwd ->
                        archive = OpenArchive(open.picked, open.listing, pwd)
                        testArchive()
                    }
                    true
                } else {
                    false
                }
            },
        )
    }

    // ------------------------------------------------------------------ Compactar

    fun addCompressInputs(inputs: List<CompressInput>) {
        if (inputs.isEmpty()) return
        val known = compressItems.map { it.parentDir + "/" + it.name }.toSet()
        compressItems += inputs.filter { (it.parentDir + "/" + it.name) !in known }
        if (compressDir == null) {
            val s = settingsStore.current
            compressDir = inputs.firstNotNullOfOrNull { it.parentDir }?.takeIf { s.saveNextToSource && File(it).canWrite() } ?: s.outputDir
        }
        refreshName()
        screen = Screen.COMPRESS
        closeArchive()
    }

    /** Compacta direto (menu do Explorer), sem passar pela tela de opções. */
    fun quickCompress(inputs: List<CompressInput>, format: ArchiveFormat, dir: String) {
        if (inputs.isEmpty()) return
        clearCompress()
        addCompressInputs(inputs)
        compressFormat = format
        compressLevel = settingsStore.current.defaultLevel
        compressDir = dir
        // Mesmo nome que o menu do Explorer mostra: o item (pastas com o nome inteiro)
        // ou, com vários itens, o nome da pasta onde eles estão.
        val single = inputs.singleOrNull()
        val base = when {
            single == null -> File(dir).name
            single.isDirectory -> single.name
            else -> PathSafety.splitExtension(single.name).first
        }
        val clean = PathSafety.sanitize(base).replace('/', '_')
        if (clean.isNotBlank()) {
            compressName = "$clean.${format.extension}"
            compressNameEdited = true
        } else {
            refreshName()
        }
        compress()
    }

    fun removeCompressInput(input: CompressInput) {
        compressItems.remove(input)
        if (compressItems.isEmpty()) {
            compressDir = null
            compressNameEdited = false
        }
        refreshName()
    }

    fun clearCompress() {
        compressItems.clear()
        compressDir = null
        compressNameEdited = false
        compressPassword = ""
        refreshName()
    }

    fun setFormat(format: ArchiveFormat) {
        compressFormat = format
        if (!format.supportsPassword) compressPassword = ""
        if (compressNameEdited) {
            // Troca só a extensão do nome digitado.
            compressName = PathSafety.splitExtension(compressName).first + "." + format.extension
        }
        refreshName()
    }

    fun refreshName() {
        if (compressNameEdited) return
        compressName = if (compressItems.isEmpty()) "" else Archives.suggestName(compressItems.map { it.name }, compressFormat)
    }

    fun pickFilesToCompress() {
        scope.launch { addCompressInputs(runCatching { platform.pickFiles() }.getOrDefault(emptyList())) }
    }

    fun pickFolderToCompress() {
        scope.launch { platform.pickFolder()?.let { addCompressInputs(listOf(it)) } }
    }

    fun pickCompressDir() {
        scope.launch {
            platform.pickOutputDir(compressDir ?: settingsStore.current.outputDir)?.let { compressDir = it }
        }
    }

    /** Validação antes de compactar; null = ok. */
    fun compressProblem(): String? {
        val singleFile = compressItems.size == 1 && !compressItems.first().isDirectory
        return when {
            compressItems.isEmpty() -> "Adicione arquivos ou pastas"
            !compressFormat.multiFile && !singleFile -> "${compressFormat.label} compacta um único arquivo; use TAR.${compressFormat.label} para pastas"
            compressName.isBlank() -> "Dê um nome ao arquivo"
            else -> null
        }
    }

    fun compress() {
        compressProblem()?.let { message(it); return }
        val format = compressFormat
        val level = if (format.storeOnly) CompressionLevel.STORE else compressLevel
        val password = compressPassword.takeIf { format.supportsPassword && it.isNotEmpty() }
        val dir = File(compressDir ?: settingsStore.current.outputDir)
        var name = PathSafety.sanitize(compressName.trim()).replace('/', '_')
        if (!name.lowercase().endsWith("." + format.extension)) name += "." + format.extension
        val target = PathSafety.uniqueChild(dir, name, isDirectory = false)
        val inputs = compressItems.toList()
        runJob(
            title = "Criando ${target.name}",
            kind = ActivityKind.COMPRESS,
            work = { control ->
                control.current = "Lendo a lista de arquivos…"
                val used = mutableSetOf<String>()
                val items: List<SourceItem> = inputs.flatMap { input ->
                    var root = PathSafety.sanitize(input.name).replace('/', '_').ifBlank { "item" }
                    val base = root
                    var i = 2
                    while (!used.add(root.lowercase())) root = "$base (${i++})"
                    input.expand(root)
                }
                Archives.compress(items, target, format, level, password, control)
            },
            onSuccess = { r ->
                val lines = listOf(
                    "${Format.bytes(r.inputBytes)} → ${Format.bytes(r.outputBytes)} (${Format.saving(r.ratio)})",
                    format.label + (if (password != null) " · protegido com AES-256" else "") + " · " + level.label,
                    r.file.absolutePath,
                )
                history.add(ActivityRecord(System.currentTimeMillis(), ActivityKind.COMPRESS, r.file.name, lines.first(), r.file.absolutePath, true))
                if (settingsStore.current.openFolderAfter && platform.isDesktop) platform.openFolder(r.file.absolutePath)
                clearCompress()
                JobResult(ActivityKind.COMPRESS, "Arquivo criado", lines, r.file.absolutePath, file = r.file.absolutePath)
            },
            onFailure = { false },
        )
    }

    // ------------------------------------------------------------------ Tarefas

    private fun <T> runJob(
        title: String,
        kind: ActivityKind,
        work: (JobControl) -> T,
        onSuccess: (T) -> JobResult,
        /** Devolve true se tratou o erro (ex.: pediu senha). */
        onFailure: (Throwable) -> Boolean,
    ) {
        if (job != null) {
            message("Aguarde a tarefa atual terminar")
            return
        }
        val control = JobControl()
        job = RunningJob(title, kind, control)
        platform.onJobStarted(title)
        scope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching { work(control) } }
            job = null
            outcome.onSuccess { value ->
                val r = onSuccess(value)
                result = r
                platform.onJobFinished(r.title, r.lines.first(), true)
            }.onFailure { e ->
                when {
                    e is CancelledException || control.cancelled -> {
                        platform.onJobFinished(title, "Cancelado", false)
                        message("Operação cancelada")
                    }
                    onFailure(e) -> platform.onJobFinished(title, "Aguardando senha", false)
                    else -> {
                        val text = e.message ?: e.javaClass.simpleName
                        platform.onJobFinished(title, text, false)
                        history.add(ActivityRecord(System.currentTimeMillis(), kind, title.substringAfter(' '), text, "", false))
                        message(text, long = true)
                    }
                }
            }
        }
    }

    fun cancelJob() {
        job?.control?.cancel()
    }

    fun updateSettings(transform: (app.zipt.core.ZiptSettings) -> app.zipt.core.ZiptSettings) = settingsStore.update(transform)

    fun setDefaultLevel(level: CompressionLevel) {
        settingsStore.update { it.copy(defaultLevel = level) }
        compressLevel = level
    }

    fun setDefaultFormat(format: ArchiveFormat) {
        settingsStore.update { it.copy(defaultFormat = format) }
        setFormat(format)
    }

    fun pickDefaultOutputDir() {
        scope.launch {
            platform.pickOutputDir(settingsStore.current.outputDir)?.let { dir -> settingsStore.update { it.copy(outputDir = dir) } }
        }
    }
}
