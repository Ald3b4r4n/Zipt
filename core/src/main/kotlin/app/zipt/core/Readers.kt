package app.zipt.core

import app.zipt.core.cab.CabReader
import com.github.junrar.Archive
import com.github.junrar.exception.CrcErrorException
import com.github.junrar.exception.MissingNextVolumeException
import com.github.junrar.exception.RarException
import com.github.junrar.exception.UnsupportedRarEncryptedException
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.zip.CRC32
import net.lingala.zip4j.exception.ZipException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream

/** Recebe cada item selecionado e devolve onde gravar o conteúdo (null = pular). */
internal fun interface EntrySink {
    fun open(entry: ArchiveEntry): OutputStream?
}

internal interface ArchiveReader : Closeable {
    fun entries(): List<ArchiveEntry>

    /** Percorre os arquivos (não pastas) e grava os aceitos por [sink]. */
    fun extract(sink: EntrySink)
}

internal fun copyStream(input: InputStream, out: OutputStream) {
    val buf = ByteArray(128 * 1024)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
    }
}

/** Charset dos nomes em ZIP sem a marca UTF-8: CP850 (Windows em português), senão CP437. */
internal val zipLegacyCharset: Charset = runCatching { Charset.forName("IBM850") }
    .recoverCatching { Charset.forName("IBM437") }
    .getOrDefault(Charsets.ISO_8859_1)

internal class ZipReader(private val file: File, private val password: String?) : ArchiveReader {
    private val zip = ZipFile.builder().setFile(file).setCharset(zipLegacyCharset).setUseUnicodeExtraFields(true).get()
    private val raw = zip.entriesInPhysicalOrder.toList()
    val encrypted = raw.any { it.generalPurposeBit.usesEncryption() }

    override fun entries(): List<ArchiveEntry> = raw.map { e ->
        ArchiveEntry(
            path = PathSafety.sanitize(e.name),
            isDirectory = e.isDirectory,
            size = e.size,
            compressedSize = e.compressedSize,
            modified = e.time.takeIf { it > 0 },
            encrypted = e.generalPurposeBit.usesEncryption(),
            isLink = e.isUnixSymlink,
        )
    }

    override fun extract(sink: EntrySink) {
        if (encrypted) return extractEncrypted(sink)
        for (e in raw) {
            if (e.isDirectory || e.isUnixSymlink) continue
            val entry = ArchiveEntry(PathSafety.sanitize(e.name), false, e.size, e.compressedSize, e.time.takeIf { it > 0 })
            val out = sink.open(entry) ?: continue
            if (!zip.canReadEntryData(e)) {
                out.close()
                throw UnsupportedArchiveException("Método de compressão não suportado em ${entry.name} (${e.method})")
            }
            val crc = CRC32()
            out.use { o ->
                zip.getInputStream(e).use { input ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        crc.update(buf, 0, n)
                        o.write(buf, 0, n)
                    }
                }
            }
            if (e.crc != -1L && crc.value != e.crc) throw CorruptArchiveException("Falha de CRC em ${entry.path}")
        }
    }

    /** Itens cifrados (ZipCrypto ou AES) ficam com o zip4j. */
    private fun extractEncrypted(sink: EntrySink) {
        if (password.isNullOrEmpty()) throw PasswordRequiredException()
        val z = net.lingala.zip4j.ZipFile(file, password.toCharArray())
        // Os nomes vêm do Commons Compress (respeita a marca UTF-8 e o charset legado);
        // os dois leem o diretório central na mesma ordem.
        val names = zip.entries.toList().map { it.name }
        z.use {
            val headers = z.fileHeaders
            for ((i, h) in headers.withIndex()) {
                if (h.isDirectory) continue
                val name = if (names.size == headers.size) names[i] else h.fileName
                val entry = ArchiveEntry(
                    PathSafety.sanitize(name), false, h.uncompressedSize, h.compressedSize,
                    h.lastModifiedTimeEpoch.takeIf { it > 0 }, h.isEncrypted,
                )
                val out = sink.open(entry) ?: continue
                try {
                    out.use { o -> z.getInputStream(h).use { copyStream(it, o) } }
                } catch (e: ZipException) {
                    if (e.type == ZipException.Type.WRONG_PASSWORD || e.message?.contains("crc", true) == true) {
                        throw WrongPasswordException(e)
                    }
                    throw CorruptArchiveException(e.message ?: "Erro no ZIP", e)
                }
            }
        }
    }

    override fun close() = zip.close()
}

internal class SevenZipReader(file: File, private val password: String?) : ArchiveReader {
    private val sz: SevenZFile = try {
        SevenZFile.builder().setFile(file).apply { if (!password.isNullOrEmpty()) setPassword(password.toCharArray()) }.get()
    } catch (e: org.apache.commons.compress.PasswordRequiredException) {
        throw PasswordRequiredException()
    } catch (e: java.io.IOException) {
        if (!password.isNullOrEmpty()) throw WrongPasswordException(e)
        throw e
    }
    private val raw = sz.entries.toList()
    val encrypted = raw.any { e -> runCatching { e.contentMethods?.any { it.method == SevenZMethod.AES256SHA256 } == true }.getOrDefault(false) }

    override fun entries(): List<ArchiveEntry> = raw.filterNot { it.isAntiItem }.map { e ->
        ArchiveEntry(
            path = PathSafety.sanitize(e.name ?: "sem_nome"),
            isDirectory = e.isDirectory,
            size = e.size,
            modified = if (e.hasLastModifiedDate) e.lastModifiedTime.toMillis() else null,
            encrypted = encrypted,
        )
    }

    override fun extract(sink: EntrySink) {
        if (encrypted && password.isNullOrEmpty()) throw PasswordRequiredException()
        try {
            while (true) {
                val e = sz.nextEntry ?: break
                if (e.isDirectory || e.isAntiItem || !e.hasStream()) {
                    if (!e.isDirectory && !e.isAntiItem) {
                        // Arquivo vazio.
                        sink.open(ArchiveEntry(PathSafety.sanitize(e.name ?: "sem_nome"), false, 0))?.close()
                    }
                    continue
                }
                val entry = ArchiveEntry(
                    PathSafety.sanitize(e.name ?: "sem_nome"), false, e.size,
                    modified = if (e.hasLastModifiedDate) e.lastModifiedTime.toMillis() else null,
                )
                val out = sink.open(entry) ?: continue
                out.use { o ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        val n = sz.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                    }
                }
            }
        } catch (e: org.apache.commons.compress.PasswordRequiredException) {
            throw PasswordRequiredException()
        } catch (e: CancelledException) {
            throw e
        } catch (e: java.io.IOException) {
            if (encrypted) throw WrongPasswordException(e)
            throw CorruptArchiveException(e.message ?: "Erro no 7z", e)
        }
    }

    override fun close() = sz.close()
}

internal class RarReader(file: File, password: String?) : ArchiveReader {
    private val archive: Archive = try {
        Archive(file, password?.ifEmpty { null })
    } catch (e: Throwable) {
        throw mapRar(e, password)
    }
    private val pwd = password
    private val headers = try {
        archive.fileHeaders.filterNot { it.isSplitBefore }
    } catch (e: Throwable) {
        archive.close()
        throw mapRar(e, password)
    }
    val encrypted = headers.any { it.isEncrypted }

    private fun entryOf(h: com.github.junrar.rarfile.FileHeader) = ArchiveEntry(
        path = PathSafety.sanitize(h.fileName ?: "sem_nome"),
        isDirectory = h.isDirectory,
        size = h.fullUnpackSize,
        compressedSize = h.fullPackSize,
        modified = h.mTime?.time,
        encrypted = h.isEncrypted,
        isLink = runCatching { h.redirection != null }.getOrDefault(false),
    )

    override fun entries(): List<ArchiveEntry> = headers.map(::entryOf)

    override fun extract(sink: EntrySink) {
        if (encrypted && pwd.isNullOrEmpty()) throw PasswordRequiredException()
        for (h in headers) {
            val entry = entryOf(h)
            if (entry.isDirectory || entry.isLink) continue
            val out = sink.open(entry) ?: continue
            try {
                out.use { archive.extractFile(h, it) }
            } catch (e: Throwable) {
                throw mapRar(e, pwd)
            }
        }
    }

    override fun close() = archive.close()

    companion object {
        fun mapRar(e: Throwable, password: String?): Throwable {
            var c: Throwable? = e
            while (c != null) {
                if (c is ArchiveException) return c
                c = c.cause
            }
            return when (e) {
                is com.github.junrar.exception.WrongPasswordException -> WrongPasswordException(e)
                is UnsupportedRarEncryptedException -> if (password.isNullOrEmpty()) PasswordRequiredException() else WrongPasswordException(e)
                is CrcErrorException -> if (!password.isNullOrEmpty()) WrongPasswordException(e) else CorruptArchiveException("Falha de CRC no RAR", e)
                is MissingNextVolumeException -> CorruptArchiveException("Falta o próximo volume do RAR (.part2.rar…) na mesma pasta", e)
                is RarException -> {
                    val msg = e.message.orEmpty()
                    if (password.isNullOrEmpty() && (msg.contains("password", true) || msg.contains("encrypt", true))) {
                        PasswordRequiredException()
                    } else {
                        CorruptArchiveException("RAR inválido ou corrompido${if (msg.isNotBlank()) ": $msg" else ""}", e)
                    }
                }
                is java.io.IOException -> CorruptArchiveException(e.message ?: "Erro de leitura", e)
                else -> CorruptArchiveException(e.message ?: e.javaClass.simpleName, e)
            }
        }
    }
}

/** TAR puro ou dentro de gzip/bzip2/xz. */
internal class TarReader(private val file: File, private val format: ArchiveFormat) : ArchiveReader {
    private fun open(): TarArchiveInputStream {
        val base = file.inputStream().buffered(256 * 1024)
        val inner: InputStream = when (format) {
            ArchiveFormat.TAR_GZ, ArchiveFormat.TGZ -> GzipCompressorInputStream.builder().setInputStream(base).setDecompressConcatenated(true).get()
            ArchiveFormat.TAR_BZ2 -> BZip2CompressorInputStream(base, true)
            ArchiveFormat.TAR_XZ -> XZCompressorInputStream(base, true)
            else -> base
        }
        return TarArchiveInputStream(inner, "UTF-8")
    }

    override fun entries(): List<ArchiveEntry> = open().use { tar ->
        generateSequence { tar.nextEntry }.map { e ->
            ArchiveEntry(
                path = PathSafety.sanitize(e.name),
                isDirectory = e.isDirectory,
                size = if (e.isFile) e.size else 0,
                modified = e.modTime?.time,
                isLink = e.isSymbolicLink || e.isLink || (!e.isFile && !e.isDirectory),
            )
        }.toList()
    }

    override fun extract(sink: EntrySink) {
        open().use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                if (!e.isFile || e.isLink || e.isSymbolicLink) continue
                val entry = ArchiveEntry(PathSafety.sanitize(e.name), false, e.size, modified = e.modTime?.time)
                val out = sink.open(entry) ?: continue
                out.use { copyStream(tar, it) }
            }
        }
    }

    override fun close() {}
}

/** GZ, BZ2 ou XZ de um único arquivo. */
internal class SingleStreamReader(private val file: File, private val format: ArchiveFormat) : ArchiveReader {
    private fun open(): InputStream {
        val base = file.inputStream().buffered(256 * 1024)
        return when (format) {
            ArchiveFormat.GZ -> GzipCompressorInputStream.builder().setInputStream(base).setDecompressConcatenated(true).get()
            ArchiveFormat.BZ2 -> BZip2CompressorInputStream(base, true)
            else -> XZCompressorInputStream(base, true)
        }
    }

    private val entry: ArchiveEntry by lazy {
        var name = PathSafety.splitExtension(file.name).first
        var size = -1L
        if (format == ArchiveFormat.GZ) {
            runCatching {
                GzipCompressorInputStream(file.inputStream().buffered()).use { gz ->
                    gz.metaData.fileName?.takeIf { it.isNotBlank() }?.let { name = it }
                }
            }
            // ISIZE: tamanho original módulo 2^32 nos últimos 4 bytes.
            runCatching {
                RandomAccessFile(file, "r").use { raf ->
                    if (raf.length() >= 18) {
                        raf.seek(raf.length() - 4)
                        val b = ByteArray(4)
                        raf.readFully(b)
                        size = (b[0].toLong() and 0xFF) or ((b[1].toLong() and 0xFF) shl 8) or
                            ((b[2].toLong() and 0xFF) shl 16) or ((b[3].toLong() and 0xFF) shl 24)
                    }
                }
            }
        }
        ArchiveEntry(PathSafety.sanitize(name).ifBlank { "arquivo" }, false, size, file.length(), file.lastModified())
    }

    override fun entries(): List<ArchiveEntry> = listOf(entry)

    override fun extract(sink: EntrySink) {
        val out = sink.open(entry) ?: return
        out.use { o -> open().use { copyStream(it, o) } }
    }

    override fun close() {}
}

internal class CabArchiveReader(file: File) : ArchiveReader {
    private val cab = CabReader(file)

    private fun entryOf(f: app.zipt.core.cab.CabFileEntry) =
        ArchiveEntry(PathSafety.sanitize(f.name), false, f.size, modified = f.modified)

    override fun entries(): List<ArchiveEntry> = cab.files.map(::entryOf)

    override fun extract(sink: EntrySink) {
        val byFolder = cab.files.groupBy { it.folder }
        for ((folder, files) in byFolder.toSortedMap()) {
            val targets = files.sortedBy { it.offset }.mapNotNull { f -> sink.open(entryOf(f))?.let { f to it } }
            if (targets.isEmpty()) continue
            if (folder >= 0xFFFD) {
                targets.forEach { it.second.close() }
                throw UnsupportedArchiveException("Arquivo dividido entre vários CABs não é suportado: ${targets.first().first.name}")
            }
            cab.openFolder(folder).use { stream ->
                var pos = 0L
                val buf = ByteArray(128 * 1024)
                for ((f, out) in targets) {
                    out.use { o ->
                        if (f.offset < pos) throw CorruptArchiveException("Arquivos sobrepostos no CAB")
                        var skip = f.offset - pos
                        while (skip > 0) {
                            val n = stream.read(buf, 0, minOf(buf.size.toLong(), skip).toInt())
                            if (n < 0) throw CorruptArchiveException("CAB truncado")
                            skip -= n
                        }
                        var left = f.size
                        while (left > 0) {
                            val n = stream.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) throw CorruptArchiveException("CAB truncado em ${f.name}")
                            o.write(buf, 0, n)
                            left -= n
                        }
                        pos = f.offset + f.size
                    }
                }
            }
        }
    }

    override fun close() = cab.close()
}
