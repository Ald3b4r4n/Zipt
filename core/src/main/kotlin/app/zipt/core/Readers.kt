package app.zipt.core

import app.zipt.core.cab.CabReader
import app.zipt.core.disc.DiscEntry
import app.zipt.core.disc.DiscImage
import app.zipt.core.lha.LhaEntry
import app.zipt.core.lha.LhaReader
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
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.ar.ArArchiveInputStream
import org.apache.commons.compress.archivers.cpio.CpioArchiveEntry
import org.apache.commons.compress.archivers.cpio.CpioArchiveInputStream
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream

/** Recebe cada item selecionado e devolve onde gravar o conteúdo (null = pular). */
internal fun interface EntrySink {
    fun open(entry: ArchiveEntry): OutputStream?
}

internal interface ArchiveReader : Closeable {
    /** Precisa de senha para extrair. */
    val encrypted: Boolean get() = false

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
    override val encrypted = raw.any { it.generalPurposeBit.usesEncryption() }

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
    override val encrypted = raw.any { e -> runCatching { e.contentMethods?.any { it.method == SevenZMethod.AES256SHA256 } == true }.getOrDefault(false) }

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
    override val encrypted = headers.any { it.isEncrypted }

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
                // Com os nomes cifrados, o junrar usa este erro também quando nenhuma senha foi dada.
                is com.github.junrar.exception.WrongPasswordException -> if (password.isNullOrEmpty()) PasswordRequiredException() else WrongPasswordException(e)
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

/** Formatos lidos em sequência: TAR (puro ou comprimido), CPIO e AR/DEB. */
internal class SequentialReader(private val file: File, private val format: ArchiveFormat) : ArchiveReader {
    private fun open(): ArchiveInputStream<*> {
        val base = file.inputStream().buffered(256 * 1024)
        return when (format) {
            ArchiveFormat.CPIO -> CpioArchiveInputStream(base, "UTF-8")
            ArchiveFormat.AR -> ArArchiveInputStream(base)
            else -> TarArchiveInputStream(format.codec?.decode(base) ?: base, "UTF-8")
        }
    }

    private fun entryOf(e: org.apache.commons.compress.archivers.ArchiveEntry): ArchiveEntry {
        val link = when (e) {
            is TarArchiveEntry -> e.isSymbolicLink || e.isLink || (!e.isFile && !e.isDirectory)
            is CpioArchiveEntry -> !e.isRegularFile && !e.isDirectory
            else -> false
        }
        return ArchiveEntry(
            path = PathSafety.sanitize(e.name),
            isDirectory = e.isDirectory,
            size = if (e.isDirectory || link) 0 else e.size,
            modified = e.lastModifiedDate?.time,
            isLink = link,
        )
    }

    override fun entries(): List<ArchiveEntry> = open().use { input ->
        generateSequence { input.nextEntry }.map(::entryOf).toList()
    }

    override fun extract(sink: EntrySink) {
        open().use { input ->
            while (true) {
                val entry = entryOf(input.nextEntry ?: break)
                if (entry.isDirectory || entry.isLink) continue
                sink.open(entry)?.use { copyStream(input, it) }
            }
        }
    }

    override fun close() {}
}

/** GZ, BZ2, XZ, ZST… de um único arquivo. */
internal class SingleStreamReader(private val file: File, private val codec: Codec) : ArchiveReader {
    private val entry: ArchiveEntry by lazy {
        var name = PathSafety.splitExtension(file.name).first
        var size = -1L
        if (codec == Codec.GZIP) {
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
        out.use { o -> codec.decode(file.inputStream().buffered(256 * 1024)).use { copyStream(it, o) } }
    }

    override fun close() {}
}

internal class LhaArchiveReader(file: File) : ArchiveReader {
    private val lha = LhaReader(file)

    private fun entryOf(e: LhaEntry) =
        ArchiveEntry(PathSafety.sanitize(e.name), e.isDirectory, e.size, e.packed, e.modified, isLink = e.isLink)

    override fun entries(): List<ArchiveEntry> = lha.entries.map(::entryOf)

    override fun extract(sink: EntrySink) {
        for (e in lha.entries) {
            if (e.isDirectory || e.isLink) continue
            val out = sink.open(entryOf(e)) ?: continue
            out.use { o ->
                val input = lha.open(e)
                val buf = ByteArray(128 * 1024)
                var crc = 0
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    crc = LhaReader.crc16(crc, buf, 0, n)
                    total += n
                    o.write(buf, 0, n)
                }
                if (total != e.size || crc != e.crc) throw CorruptArchiveException("Falha de CRC em ${e.name}")
            }
        }
    }

    override fun close() = lha.close()
}

internal class DiscImageReader(file: File) : ArchiveReader {
    private val disc = DiscImage(file)

    private fun entryOf(e: DiscEntry) =
        ArchiveEntry(PathSafety.sanitize(e.path), e.isDirectory, e.size, modified = e.modified, isLink = e.isLink)

    override fun entries(): List<ArchiveEntry> = disc.entries.map(::entryOf)

    override fun extract(sink: EntrySink) {
        for (e in disc.entries) {
            if (e.isDirectory || e.isLink) continue
            sink.open(entryOf(e))?.use { disc.copy(e, it) }
        }
    }

    override fun close() = disc.close()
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
