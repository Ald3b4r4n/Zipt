package app.zipt.core.disc

import app.zipt.core.CorruptArchiveException
import app.zipt.core.UnsupportedArchiveException
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/** Trecho contínuo de um arquivo dentro da imagem; [offset] negativo são zeros (área não gravada). */
internal class Extent(val offset: Long, val length: Long)

internal class DiscEntry(
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val modified: Long?,
    val isLink: Boolean,
    val extents: List<Extent>,
    /** Conteúdo guardado no próprio descritor (arquivos pequenos em UDF). */
    val inline: ByteArray? = null,
    /** Compressão transparente do Linux (zisofs), que não é extraída. */
    val zisofs: Boolean = false,
)

/** Leitor de imagens de disco: UDF (Windows, DVD) e ISO 9660 com nomes longos Rock Ridge ou Joliet. */
internal class DiscImage(file: File) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    val entries: List<DiscEntry> = try {
        read()
    } catch (e: EOFException) {
        raf.close()
        throw CorruptArchiveException("Imagem de disco truncada", e)
    } catch (e: Throwable) {
        raf.close()
        throw e
    }

    /**
     * Uma imagem pode ter os dois sistemas. O UDF vem primeiro: nos discos do Windows o
     * ISO 9660 só traz um aviso dizendo que o conteúdo está no UDF.
     */
    private fun read(): List<DiscEntry> {
        val source = DiscSource(raf)
        val udf = if (Udf.isPresent(source)) runCatching { Udf(source).read() } else null
        udf?.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        return Iso9660(source).read() ?: throw (udf?.exceptionOrNull() ?: CorruptArchiveException("Imagem de disco inválida"))
    }

    fun copy(entry: DiscEntry, out: OutputStream) {
        if (entry.zisofs) throw UnsupportedArchiveException("Arquivo com compressão zisofs não suportado: ${entry.path}")
        entry.inline?.let { return out.write(it, 0, minOf(entry.size, it.size.toLong()).toInt()) }
        val buf = ByteArray(128 * 1024)
        var left = entry.size
        for (e in entry.extents) {
            var pos = e.offset
            var n = minOf(e.length, left)
            left -= n
            if (e.offset < 0) buf.fill(0)
            while (n > 0) {
                val chunk = minOf(n, buf.size.toLong()).toInt()
                if (e.offset >= 0) {
                    raf.seek(pos)
                    try {
                        raf.readFully(buf, 0, chunk)
                    } catch (x: EOFException) {
                        throw CorruptArchiveException("Imagem truncada em ${entry.path}", x)
                    }
                }
                out.write(buf, 0, chunk)
                pos += chunk
                n -= chunk
            }
        }
        if (left > 0) throw CorruptArchiveException("Imagem incompleta em ${entry.path}")
    }

    override fun close() = raf.close()
}

/** Leitura em posições absolutas e inteiros little-endian. */
internal class DiscSource(private val raf: RandomAccessFile) {
    val length: Long get() = raf.length()

    fun bytes(offset: Long, size: Int): ByteArray {
        if (offset < 0 || size < 0 || offset + size > raf.length()) throw CorruptArchiveException("Imagem de disco truncada")
        raf.seek(offset)
        return ByteArray(size).also(raf::readFully)
    }
}

internal fun ByteArray.u8(at: Int): Int = if (at in indices) this[at].toInt() and 0xFF else throw CorruptArchiveException("Descritor de disco inválido")
internal fun ByteArray.u16(at: Int): Int = u8(at) or (u8(at + 1) shl 8)
internal fun ByteArray.u32(at: Int): Long = u16(at).toLong() or (u16(at + 2).toLong() shl 16)

/** Teto para listas de diretório lidas de uma vez, contra imagens malformadas. */
internal const val MAX_DIRECTORY = 64L * 1024 * 1024
internal const val MAX_DEPTH = 64
internal const val MAX_ENTRIES = 2_000_000
