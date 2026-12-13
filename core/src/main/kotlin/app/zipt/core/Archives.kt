package app.zipt.core

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/** Resultado de uma extração. */
data class ExtractResult(val outputDir: File, val files: Int, val bytes: Long, val skippedLinks: Int)

/** Resultado de uma compactação. */
data class CompressResult(val file: File, val inputBytes: Long, val outputBytes: Long) {
    val ratio: Float get() = if (inputBytes > 0) outputBytes.toFloat() / inputBytes else 1f
}

/** Ponto de entrada do núcleo: abrir, listar, extrair, testar e compactar. */
object Archives {

    fun detect(file: File): ArchiveFormat =
        ArchiveFormat.detect(file) ?: throw UnsupportedArchiveException("Formato não reconhecido: ${file.name}")

    private fun open(file: File, format: ArchiveFormat, password: String?): ArchiveReader = when (format) {
        ArchiveFormat.ZIP -> ZipReader(file, password)
        ArchiveFormat.SEVEN_Z -> SevenZipReader(file, password)
        ArchiveFormat.RAR -> RarReader(file, password)
        ArchiveFormat.TAR, ArchiveFormat.TAR_GZ, ArchiveFormat.TGZ, ArchiveFormat.TAR_BZ2, ArchiveFormat.TAR_XZ -> TarReader(file, format)
        ArchiveFormat.GZ, ArchiveFormat.BZ2, ArchiveFormat.XZ -> SingleStreamReader(file, format)
        ArchiveFormat.CAB -> CabArchiveReader(file)
    }

    private inline fun <T> guarded(password: String?, block: () -> T): T = try {
        block()
    } catch (e: ArchiveException) {
        throw e
    } catch (e: OutOfMemoryError) {
        throw ArchiveException("Memória insuficiente para abrir este arquivo", e)
    } catch (e: java.io.IOException) {
        val msg = e.message.orEmpty()
        if (!password.isNullOrEmpty() && (msg.contains("password", true) || msg.contains("checksum", true) || msg.contains("crc", true))) {
            throw WrongPasswordException(e)
        }
        throw CorruptArchiveException(if (msg.isNotBlank()) "Arquivo inválido ou corrompido: $msg" else "Arquivo inválido ou corrompido", e)
    } catch (e: RuntimeException) {
        throw CorruptArchiveException("Arquivo inválido ou corrompido: ${e.message ?: e.javaClass.simpleName}", e)
    }

    /** Lista o conteúdo, completando pastas implícitas (ex.: "a/b.txt" sem a entrada "a/"). */
    fun list(file: File, password: String? = null, format: ArchiveFormat = detect(file)): ArchiveListing = guarded(password) {
        open(file, format, password).use { reader ->
            val raw = reader.entries().filter { it.path.isNotEmpty() }
            val byPath = LinkedHashMap<String, ArchiveEntry>()
            for (e in raw) {
                var parent = e.parent
                val missing = mutableListOf<String>()
                while (parent.isNotEmpty() && parent !in byPath) {
                    missing += parent
                    parent = parent.substringBeforeLast('/', "")
                }
                missing.asReversed().forEach { byPath[it] = ArchiveEntry(it, true, 0) }
                val existing = byPath[e.path]
                if (existing == null || !e.isDirectory) byPath[e.path] = e
            }
            val encrypted = when (reader) {
                is ZipReader -> reader.encrypted
                is SevenZipReader -> reader.encrypted
                is RarReader -> reader.encrypted
                else -> false
            }
            ArchiveListing(format, byPath.values.toList(), encrypted)
        }
    }

    /**
     * Extrai para [destination] (já a pasta final). [selection] restringe a caminhos
     * (pastas incluem tudo abaixo); null extrai tudo.
     */
    fun extract(
        file: File,
        destination: File,
        password: String? = null,
        selection: Set<String>? = null,
        control: JobControl = JobControl(),
        format: ArchiveFormat = detect(file),
        listing: ArchiveListing? = null,
    ): ExtractResult = guarded(password) {
        val all = listing ?: list(file, password, format)
        fun selected(path: String): Boolean {
            if (selection == null) return true
            var p = path
            while (true) {
                if (p in selection) return true
                if (!p.contains('/')) return false
                p = p.substringBeforeLast('/')
            }
        }
        val chosen = all.entries.filter { selected(it.path) }
        control.total = chosen.filter { !it.isDirectory }.let { files ->
            if (files.any { it.size < 0 }) 0 else files.sumOf { it.size }
        }
        destination.mkdirs()
        if (!destination.isDirectory) throw ArchiveException("Não foi possível criar a pasta ${destination.path}")
        val dirs = chosen.filter { it.isDirectory }
        dirs.forEach { PathSafety.resolve(destination, it.path).mkdirs() }
        var files = 0
        var bytes = 0L
        val pendingTimes = mutableListOf<Pair<File, Long>>()
        open(file, format, password).use { reader ->
            reader.extract { entry ->
                if (entry.isLink || !selected(entry.path) || entry.path.isEmpty()) return@extract null
                control.checkCancelled()
                control.current = entry.path
                val target = PathSafety.resolve(destination, entry.path)
                target.parentFile?.mkdirs()
                if (target.isDirectory) target.deleteRecursively()
                files++
                val fos = FileOutputStream(target)
                object : OutputStream() {
                    override fun write(b: Int) {
                        control.checkCancelled()
                        fos.write(b)
                        control.advance(1)
                        bytes++
                    }

                    override fun write(b: ByteArray, off: Int, len: Int) {
                        control.checkCancelled()
                        fos.write(b, off, len)
                        control.advance(len.toLong())
                        bytes += len
                    }

                    override fun close() {
                        fos.close()
                        entry.modified?.let { pendingTimes += target to it }
                    }
                }
            }
        }
        pendingTimes.forEach { (f, t) -> runCatching { f.setLastModified(t) } }
        dirs.forEach { d -> d.modified?.let { t -> runCatching { PathSafety.resolve(destination, d.path).setLastModified(t) } } }
        ExtractResult(destination, files, bytes, chosen.count { it.isLink })
    }

    /** Lê tudo sem gravar, conferindo CRC/integridade. Devolve a quantidade de arquivos verificados. */
    fun test(file: File, password: String? = null, control: JobControl = JobControl(), format: ArchiveFormat = detect(file)): Int = guarded(password) {
        val listing = list(file, password, format)
        control.total = listing.entries.filter { !it.isDirectory }.let { f -> if (f.any { it.size < 0 }) 0 else f.sumOf { it.size } }
        var count = 0
        open(file, format, password).use { reader ->
            reader.extract { entry ->
                if (entry.isLink) return@extract null
                count++
                control.current = entry.path
                object : OutputStream() {
                    override fun write(b: Int) {
                        control.checkCancelled()
                        control.advance(1)
                    }

                    override fun write(b: ByteArray, off: Int, len: Int) {
                        control.checkCancelled()
                        control.advance(len.toLong())
                    }
                }
            }
        }
        count
    }

    /**
     * Compacta [items] em [target]. Grava num temporário ao lado e só renomeia no fim:
     * um cancelamento ou erro não deixa arquivo pela metade.
     */
    fun compress(
        items: List<SourceItem>,
        target: File,
        format: ArchiveFormat,
        level: CompressionLevel = CompressionLevel.NORMAL,
        password: String? = null,
        control: JobControl = JobControl(),
    ): CompressResult {
        if (!format.canCreate) throw UnsupportedArchiveException("Não é possível criar arquivos ${format.label}")
        if (items.isEmpty()) throw ArchiveException("Nada para compactar")
        if (!password.isNullOrEmpty() && !format.supportsPassword) throw UnsupportedArchiveException("${format.label} não suporta senha")
        val inputBytes = items.filter { !it.isDirectory }.sumOf { it.size }
        control.total = inputBytes
        target.absoluteFile.parentFile?.mkdirs()
        val temp = File(target.absoluteFile.parentFile, ".${target.name}.zipt-tmp")
        try {
            Writers.write(items, temp, format, level, password, control)
            control.checkCancelled()
            if (target.exists() && !target.delete()) throw ArchiveException("Não foi possível substituir ${target.name}")
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        } catch (e: ArchiveException) {
            temp.delete()
            throw e
        } catch (e: OutOfMemoryError) {
            temp.delete()
            throw ArchiveException("Memória insuficiente; tente um nível de compressão menor", e)
        } catch (e: Throwable) {
            temp.delete()
            throw ArchiveException(e.message ?: "Falha ao compactar", e)
        }
        return CompressResult(target, inputBytes, target.length())
    }

    /** Nome de arquivo sugerido para compactar [items]. */
    fun suggestName(rootNames: List<String>, format: ArchiveFormat): String {
        val base = when {
            rootNames.size == 1 -> PathSafety.splitExtension(rootNames.first()).first.ifBlank { rootNames.first() }
            else -> "Arquivos"
        }
        val clean = PathSafety.sanitize(base).replace('/', '_').ifBlank { "Arquivos" }
        return if (format == ArchiveFormat.GZ && rootNames.size == 1) "${rootNames.first()}.gz" else "$clean.${format.extension}"
    }
}
