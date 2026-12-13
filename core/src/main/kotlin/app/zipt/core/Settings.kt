package app.zipt.core

import java.io.File
import java.util.Properties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { SYSTEM, DARK, LIGHT }

data class ZiptSettings(
    val outputDir: String,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val defaultFormat: ArchiveFormat = ArchiveFormat.ZIP,
    val defaultLevel: CompressionLevel = CompressionLevel.NORMAL,
    /** Extrair para uma pasta nova com o nome do arquivo (senão, direto na pasta de saída). */
    val extractToSubfolder: Boolean = true,
    /** Salvar ao lado do arquivo original quando possível (desktop). */
    val saveNextToSource: Boolean = true,
    val openFolderAfter: Boolean = false,
    val autoCheckUpdates: Boolean = true,
)

/** Configurações persistidas num arquivo .properties simples. */
class SettingsStore(private val file: File, defaultOutputDir: String) {
    private val defaults = ZiptSettings(outputDir = defaultOutputDir)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<ZiptSettings> = _settings.asStateFlow()
    val current: ZiptSettings get() = _settings.value

    fun update(transform: (ZiptSettings) -> ZiptSettings) {
        val next = transform(_settings.value).let { it.copy(outputDir = it.outputDir.ifBlank { defaults.outputDir }) }
        _settings.value = next
        save(next)
    }

    private fun load(): ZiptSettings {
        if (!file.isFile) return defaults
        val p = Properties()
        runCatching { file.inputStream().use { p.load(it) } }.onFailure { return defaults }
        fun bool(key: String, def: Boolean) = p.getProperty(key)?.toBooleanStrictOrNull() ?: def
        return ZiptSettings(
            outputDir = p.getProperty("outputDir")?.ifBlank { null } ?: defaults.outputDir,
            theme = runCatching { ThemeMode.valueOf(p.getProperty("theme") ?: "") }.getOrDefault(defaults.theme),
            defaultFormat = runCatching { ArchiveFormat.valueOf(p.getProperty("defaultFormat") ?: "") }.getOrNull()
                ?.takeIf { it.canCreate } ?: defaults.defaultFormat,
            defaultLevel = runCatching { CompressionLevel.valueOf(p.getProperty("defaultLevel") ?: "") }.getOrDefault(defaults.defaultLevel),
            extractToSubfolder = bool("extractToSubfolder", defaults.extractToSubfolder),
            saveNextToSource = bool("saveNextToSource", defaults.saveNextToSource),
            openFolderAfter = bool("openFolderAfter", defaults.openFolderAfter),
            autoCheckUpdates = bool("autoCheckUpdates", defaults.autoCheckUpdates),
        )
    }

    private fun save(s: ZiptSettings) {
        val p = Properties()
        p["outputDir"] = s.outputDir
        p["theme"] = s.theme.name
        p["defaultFormat"] = s.defaultFormat.name
        p["defaultLevel"] = s.defaultLevel.name
        p["extractToSubfolder"] = s.extractToSubfolder.toString()
        p["saveNextToSource"] = s.saveNextToSource.toString()
        p["openFolderAfter"] = s.openFolderAfter.toString()
        p["autoCheckUpdates"] = s.autoCheckUpdates.toString()
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.outputStream().use { p.store(it, "Zipt") }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }
}

enum class ActivityKind { EXTRACT, COMPRESS, TEST }

/** Item do histórico de atividades ("Recentes"). */
data class ActivityRecord(
    val time: Long,
    val kind: ActivityKind,
    val title: String,
    val detail: String,
    /** Pasta ou arquivo resultante, para "Abrir pasta". */
    val path: String,
    val success: Boolean,
)

/** Histórico persistido (um registro por linha, campos separados por tabulação). */
class HistoryStore(private val file: File, private val max: Int = 40) {
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<ActivityRecord>> = _items.asStateFlow()

    fun add(record: ActivityRecord) {
        val next = (listOf(record) + _items.value).take(max)
        _items.value = next
        save(next)
    }

    fun clear() {
        _items.value = emptyList()
        save(emptyList())
    }

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    private fun load(): List<ActivityRecord> = runCatching {
        if (!file.isFile) return emptyList()
        file.readLines(Charsets.UTF_8).mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 6) return@mapNotNull null
            ActivityRecord(
                f[0].toLongOrNull() ?: return@mapNotNull null,
                runCatching { ActivityKind.valueOf(f[1]) }.getOrNull() ?: return@mapNotNull null,
                f[2], f[3], f[4], f[5] == "1",
            )
        }.take(max)
    }.getOrDefault(emptyList())

    private fun save(list: List<ActivityRecord>) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(
                list.joinToString("\n") { r ->
                    listOf(r.time.toString(), r.kind.name, clean(r.title), clean(r.detail), clean(r.path), if (r.success) "1" else "0").joinToString("\t")
                },
                Charsets.UTF_8,
            )
        }
    }
}
