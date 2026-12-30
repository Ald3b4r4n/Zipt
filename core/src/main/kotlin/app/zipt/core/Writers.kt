package app.zipt.core

import app.zipt.core.cab.CabInput
import app.zipt.core.cab.CabWriter
import app.zipt.core.rar.Rar5Writer
import java.io.File
import java.io.OutputStream
import java.nio.file.attribute.FileTime
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.tukaani.xz.LZMA2Options

enum class CompressionLevel(val label: String, val description: String) {
    STORE("Nenhuma", "Só agrupa, sem comprimir: o mais rápido"),
    FAST("Rápido", "Menos espera, arquivo maior"),
    NORMAL("Normal", "Equilíbrio entre tempo e tamanho"),
    MAX("Máximo", "Menor arquivo, mais lento"),
    ;

    /** Nível 0..9 dos compressores do tipo deflate/bzip2. */
    val deflate: Int get() = when (this) {
        STORE -> 0
        FAST -> 1
        NORMAL -> 6
        MAX -> 9
    }

    /** Preset do LZMA2/XZ. O 7 limita a memória do codificador (~190 MB) para caber no Android. */
    val lzma: Int get() = when (this) {
        STORE -> 0
        FAST -> 1
        NORMAL -> 5
        MAX -> 7
    }

    /** Nível do Zstandard; o 19 é o mais alto que descompacta sem exigir memória extra. */
    val zstd: Int get() = when (this) {
        STORE, FAST -> 1
        NORMAL -> 6
        MAX -> 19
    }
}

/** Repassa a escrita contando bytes e conferindo o cancelamento. */
internal class ProgressOutputStream(private val out: OutputStream, private val control: JobControl) : OutputStream() {
    override fun write(b: Int) {
        control.checkCancelled()
        out.write(b)
        control.advance(1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        control.checkCancelled()
        out.write(b, off, len)
        control.advance(len.toLong())
    }

    override fun flush() = out.flush()
    override fun close() = out.close()
}

internal object Writers {
    fun write(items: List<SourceItem>, temp: File, format: ArchiveFormat, level: CompressionLevel, password: String?, control: JobControl) {
        when (format) {
            ArchiveFormat.ZIP -> zip(items, temp, level, password, control)
            ArchiveFormat.SEVEN_Z -> sevenZ(items, temp, level, control)
            ArchiveFormat.RAR -> rar(items, temp, password, control)
            ArchiveFormat.CAB -> cab(items, temp, level, control)
            else -> if (format.multiFile) tar(items, temp, format, level, control) else single(items, temp, format, level, control)
        }
    }

    private fun copyItem(item: SourceItem, out: OutputStream, control: JobControl) {
        control.current = item.path
        item.open().use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                control.checkCancelled()
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                control.advance(n.toLong())
            }
        }
    }

    private fun zip(items: List<SourceItem>, temp: File, level: CompressionLevel, password: String?, control: JobControl) {
        val encrypt = !password.isNullOrEmpty()
        temp.outputStream().buffered(256 * 1024).use { file ->
            ZipOutputStream(file, if (encrypt) password.toCharArray() else null).use { zip ->
                for (item in items) {
                    control.checkCancelled()
                    val params = ZipParameters().apply {
                        fileNameInZip = if (item.isDirectory) item.path.trimEnd('/') + "/" else item.path
                        lastModifiedFileTime = item.modified.coerceAtLeast(315_532_800_000L)
                        if (item.isDirectory || level == CompressionLevel.STORE) {
                            compressionMethod = CompressionMethod.STORE
                            entrySize = item.size
                        } else {
                            compressionMethod = CompressionMethod.DEFLATE
                            compressionLevel = when (level) {
                                CompressionLevel.FAST -> net.lingala.zip4j.model.enums.CompressionLevel.FASTEST
                                CompressionLevel.MAX -> net.lingala.zip4j.model.enums.CompressionLevel.MAXIMUM
                                else -> net.lingala.zip4j.model.enums.CompressionLevel.NORMAL
                            }
                        }
                        if (encrypt && !item.isDirectory) {
                            isEncryptFiles = true
                            encryptionMethod = EncryptionMethod.AES
                            aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                        }
                    }
                    zip.putNextEntry(params)
                    if (!item.isDirectory) copyItem(item, zip, control)
                    zip.closeEntry()
                }
            }
        }
    }

    private fun sevenZ(items: List<SourceItem>, temp: File, level: CompressionLevel, control: JobControl) {
        SevenZOutputFile(temp).use { sz ->
            sz.setContentMethods(
                listOf(
                    if (level == CompressionLevel.STORE) {
                        SevenZMethodConfiguration(SevenZMethod.COPY)
                    } else {
                        SevenZMethodConfiguration(SevenZMethod.LZMA2, LZMA2Options(level.lzma))
                    },
                ),
            )
            val stream = object : OutputStream() {
                override fun write(b: Int) = sz.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) = sz.write(b, off, len)
            }
            for (item in items) {
                control.checkCancelled()
                val entry = SevenZArchiveEntry().apply {
                    name = item.path
                    isDirectory = item.isDirectory
                    lastModifiedTime = FileTime.fromMillis(item.modified)
                }
                sz.putArchiveEntry(entry)
                if (!item.isDirectory) copyItem(item, stream, control)
                sz.closeArchiveEntry()
            }
            sz.finish()
        }
    }

    private fun tar(items: List<SourceItem>, temp: File, format: ArchiveFormat, level: CompressionLevel, control: JobControl) {
        temp.outputStream().buffered(256 * 1024).use { file ->
            val compressed = format.codec?.encode(file, level) ?: file
            TarArchiveOutputStream(compressed, "UTF-8").use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                tar.setAddPaxHeadersForNonAsciiNames(true)
                for (item in items) {
                    control.checkCancelled()
                    val entry = TarArchiveEntry(if (item.isDirectory) item.path.trimEnd('/') + "/" else item.path)
                    entry.setModTime(item.modified)
                    if (!item.isDirectory) entry.size = item.size
                    tar.putArchiveEntry(entry)
                    if (!item.isDirectory) copyItem(item, tar, control)
                    tar.closeArchiveEntry()
                }
                tar.finish()
            }
        }
    }

    /** Um arquivo só, comprimido direto (GZ, BZ2, XZ, ZST). */
    private fun single(items: List<SourceItem>, temp: File, format: ArchiveFormat, level: CompressionLevel, control: JobControl) {
        val item = items.filter { !it.isDirectory }.singleOrNull()
            ?: throw UnsupportedArchiveException("${format.label} compacta um único arquivo. Para pastas ou vários arquivos use TAR.${format.label}.")
        temp.outputStream().buffered(256 * 1024).use { file ->
            format.codec!!.encode(file, level, item.path.substringAfterLast('/'), item.modified).use { copyItem(item, it, control) }
        }
    }

    private fun rar(items: List<SourceItem>, temp: File, password: String?, control: JobControl) {
        Rar5Writer(temp, password).use { rar ->
            for (item in items) {
                control.checkCancelled()
                if (item.isDirectory) rar.addDirectory(item.path, item.modified) else rar.addFile(item.path, item.modified) { copyItem(item, it, control) }
            }
            rar.finish()
        }
    }

    private fun cab(items: List<SourceItem>, temp: File, level: CompressionLevel, control: JobControl) {
        val inputs = items.filter { !it.isDirectory }.map { CabInput(it.path, it.size, it.modified, it::open) }
        CabWriter.write(temp, inputs, level.deflate, control)
    }
}
