package app.zipt.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipParameters
import org.apache.commons.compress.compressors.lz4.FramedLZ4CompressorInputStream
import org.apache.commons.compress.compressors.lzma.LZMACompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.apache.commons.compress.compressors.z.ZCompressorInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.LZMAInputStream

/** Compressores de um único fluxo: sozinhos (`.gz`) ou em volta de um TAR (`.tar.gz`). */
enum class Codec(private vararg val magic: Int) {
    GZIP(0x1F, 0x8B),
    BZIP2(0x42, 0x5A, 0x68),
    XZ(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00),
    ZSTD(0x28, 0xB5, 0x2F, 0xFD),
    LZ4(0x04, 0x22, 0x4D, 0x18),
    LZIP(0x4C, 0x5A, 0x49, 0x50),
    COMPRESS(0x1F, 0x9D),

    /** O `.lzma` antigo não tem assinatura: só é reconhecido pela extensão. */
    LZMA,
    ;

    internal fun matches(head: ByteArray, n: Int): Boolean =
        magic.isNotEmpty() && n >= magic.size && magic.indices.all { head[it] == magic[it].toByte() }

    /** Abre a descompressão; se o cabeçalho for inválido, fecha [input] antes de lançar o erro. */
    internal fun decode(input: InputStream): InputStream = try {
        when (this) {
            GZIP -> GzipCompressorInputStream.builder().setInputStream(input).setDecompressConcatenated(true).get()
            BZIP2 -> BZip2CompressorInputStream(input, true)
            XZ -> XZCompressorInputStream.builder().setInputStream(input).setDecompressConcatenated(true).get()
            ZSTD -> ZstdCompressorInputStream(input)
            LZ4 -> FramedLZ4CompressorInputStream(input, true)
            LZIP -> LzipInputStream(input)
            COMPRESS -> ZCompressorInputStream(input)
            LZMA -> LZMACompressorInputStream(input)
        }
    } catch (e: Throwable) {
        runCatching { input.close() }
        throw e
    }

    /** [name] e [modified] só são gravados pelo gzip, que os guarda no cabeçalho. */
    internal fun encode(out: OutputStream, level: CompressionLevel, name: String? = null, modified: Long? = null): OutputStream = when (this) {
        GZIP -> GzipCompressorOutputStream(
            out,
            GzipParameters().apply {
                compressionLevel = level.deflate.coerceAtLeast(1)
                name?.let { fileName = it }
                modified?.let { modificationTime = it }
            },
        )
        BZIP2 -> BZip2CompressorOutputStream(out, level.deflate.coerceIn(1, 9))
        XZ -> XZCompressorOutputStream.builder().setOutputStream(out).setLzma2Options(LZMA2Options(level.lzma.coerceAtLeast(1))).get()
        ZSTD -> ZstdCompressorOutputStream.builder().setOutputStream(out).setLevel(level.zstd).setChecksum(true).get()
        else -> throw UnsupportedArchiveException("Não é possível criar arquivos com este compressor")
    }
}

/**
 * lzip (`.lz`): um ou mais membros, cada um com cabeçalho de 6 bytes, dados LZMA com marca
 * de fim e rodapé de 20 bytes (CRC-32, tamanho original e tamanho do membro).
 */
internal class LzipInputStream(private val input: InputStream) : InputStream() {
    private var member: LZMAInputStream? = null
    private val crc = CRC32()
    private var size = 0L
    private var finished = false

    init {
        if (!openMember()) throw IOException("não é um arquivo lzip")
    }

    private fun openMember(): Boolean {
        val head = ByteArray(6)
        // Depois do último membro pode haver enchimento: o que não é outro cabeçalho encerra.
        if (ArchiveFormat.readFully(input, head) < 6 || !Codec.LZIP.matches(head, 6)) return false
        if (head[4].toInt() != 1) throw IOException("versão do lzip não suportada")
        val coded = head[5].toInt() and 0xFF
        val base = 1L shl (coded and 0x1F)
        val dictionary = base - base / 16 * (coded shr 5)
        if (dictionary !in MIN_DICTIONARY..MAX_DICTIONARY) throw IOException("dicionário do lzip inválido")
        crc.reset()
        size = 0
        member = LZMAInputStream(input, -1L, LZMA_PROPS, dictionary.toInt())
        return true
    }

    private fun checkTrailer() {
        val t = ByteArray(20)
        if (ArchiveFormat.readFully(input, t) < 20) throw IOException("lzip truncado")
        fun le(offset: Int, bytes: Int) = (0 until bytes).fold(0L) { acc, i -> acc or ((t[offset + i].toLong() and 0xFF) shl (8 * i)) }
        if (le(0, 4) != crc.value || le(4, 8) != size) throw IOException("falha de CRC no lzip")
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (!finished) {
            val n = member!!.read(b, off, len)
            if (n > 0) {
                crc.update(b, off, n)
                size += n
                return n
            }
            checkTrailer()
            finished = !openMember()
        }
        return -1
    }

    override fun close() = input.close()

    private companion object {
        /** lc=3, lp=0, pb=2: fixos no formato. */
        const val LZMA_PROPS: Byte = 0x5D
        const val MIN_DICTIONARY = 1L shl 12
        const val MAX_DICTIONARY = 1L shl 29
    }
}
