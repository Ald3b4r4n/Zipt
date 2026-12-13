package app.zipt.core.cab

import app.zipt.core.ArchiveException
import app.zipt.core.JobControl
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.Calendar
import java.util.zip.Deflater

/** Arquivo a gravar no CAB: caminho relativo com "/" e o conteúdo. */
internal class CabInput(val path: String, val size: Long, val modified: Long, val open: () -> InputStream)

/**
 * Cria gabinetes CAB de um volume com compressão MSZIP (ou sem compressão), compatíveis
 * com o expand.exe do Windows e com o 7-Zip. Os dados vão para um temporário e o
 * cabeçalho é escrito depois, quando todos os deslocamentos são conhecidos.
 */
internal object CabWriter {
    private const val BLOCK = 32768
    private const val MAX_BLOCKS_PER_FOLDER = 65535
    private const val MAX_FOLDER_BYTES = MAX_BLOCKS_PER_FOLDER.toLong() * BLOCK

    private class FolderInfo(var relStart: Long, var blocks: Int = 0, var uncompressed: Long = 0)
    private class FileInfo(val name: ByteArray, val utf: Boolean, val size: Long, val offset: Long, val folder: Int, val modified: Long)

    fun write(target: File, inputs: List<CabInput>, level: Int, control: JobControl) {
        if (inputs.size > 65535) throw ArchiveException("O CAB aceita no máximo 65.535 arquivos")
        val temp = File(target.parentFile, ".${target.name}.data.tmp")
        val folders = mutableListOf<FolderInfo>()
        val files = mutableListOf<FileInfo>()
        val compress = level > 0
        try {
            RandomAccessFile(temp, "rw").use { data ->
                data.setLength(0)
                var folder = FolderInfo(0).also { folders += it }
                val encoder = BlockEncoder(level, compress) { packed, packedLen, unpackedLen ->
                    val header = ByteArray(8)
                    val csum = checksum(header.also { putU16(it, 4, packedLen); putU16(it, 6, unpackedLen) }, 4, 4, checksum(packed, 0, packedLen, 0))
                    putU32(header, 0, csum)
                    data.write(header)
                    data.write(packed, 0, packedLen)
                    folders.last().blocks++
                }
                for (input in inputs) {
                    control.checkCancelled()
                    control.current = input.path
                    if (input.size >= MAX_FOLDER_BYTES) throw ArchiveException("O CAB não aceita arquivos acima de 2 GB: ${input.path}")
                    if (folder.uncompressed + input.size > MAX_FOLDER_BYTES) {
                        encoder.flushFinal()
                        folder = FolderInfo(data.filePointer).also { folders += it }
                        encoder.reset()
                    }
                    val name = input.path.replace('/', '\\')
                    val utf = name.any { it.code > 0x7F }
                    files += FileInfo(name.toByteArray(if (utf) Charsets.UTF_8 else Charsets.US_ASCII), utf, input.size, folder.uncompressed, folders.lastIndex, input.modified)
                    var written = 0L
                    input.open().use { stream ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            control.checkCancelled()
                            val n = stream.read(buf)
                            if (n < 0) break
                            encoder.write(buf, 0, n)
                            written += n
                            control.advance(n.toLong())
                        }
                    }
                    if (written != input.size) throw ArchiveException("O arquivo mudou durante a compactação: ${input.path}")
                    folder.uncompressed += written
                }
                encoder.flushFinal()
                encoder.end()

                // Cabeçalho: CFHEADER (36) + CFFOLDER (8 cada) + CFFILE (16 + nome + 0).
                val filesOffset = 36L + folders.size * 8L
                val headerSize = filesOffset + files.sumOf { 17L + it.name.size }
                val total = headerSize + data.length()
                if (total > 0xFFFFFFFFL) throw ArchiveException("O CAB ficaria maior que 4 GB")
                target.outputStream().buffered(256 * 1024).use { out ->
                    val h = ByteArray(36)
                    "MSCF".toByteArray(Charsets.US_ASCII).copyInto(h)
                    putU32(h, 8, total.toInt())
                    putU32(h, 16, filesOffset.toInt())
                    h[24] = 3
                    h[25] = 1
                    putU16(h, 26, folders.size)
                    putU16(h, 28, files.size)
                    out.write(h)
                    val type = if (compress) 1 else 0
                    for (f in folders) {
                        val b = ByteArray(8)
                        putU32(b, 0, (headerSize + f.relStart).toInt())
                        putU16(b, 4, f.blocks)
                        putU16(b, 6, type)
                        out.write(b)
                    }
                    for (f in files) {
                        val b = ByteArray(16)
                        putU32(b, 0, f.size.toInt())
                        putU32(b, 4, f.offset.toInt())
                        putU16(b, 8, f.folder)
                        val (date, time) = dos(f.modified)
                        putU16(b, 10, date)
                        putU16(b, 12, time)
                        putU16(b, 14, 0x20 or (if (f.utf) 0x80 else 0))
                        out.write(b)
                        out.write(f.name)
                        out.write(0)
                    }
                    data.seek(0)
                    copy(data, out, control)
                }
            }
        } finally {
            temp.delete()
        }
    }

    private fun copy(src: RandomAccessFile, out: OutputStream, control: JobControl) {
        val buf = ByteArray(256 * 1024)
        while (true) {
            control.checkCancelled()
            val n = src.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
    }

    /** Agrupa a entrada em blocos de 32 KiB e comprime cada um (MSZIP usa o bloco anterior como dicionário). */
    private class BlockEncoder(level: Int, private val compress: Boolean, private val emit: (ByteArray, Int, Int) -> Unit) {
        private val block = ByteArray(BLOCK)
        private var fill = 0
        private val deflater = Deflater(level.coerceIn(1, 9), true)
        private val history = ByteArray(BLOCK)
        private var hasHistory = false
        private val packed = ByteArray(BLOCK + 8192)

        fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var l = len
            while (l > 0) {
                val n = minOf(l, BLOCK - fill)
                System.arraycopy(b, o, block, fill, n)
                fill += n
                o += n
                l -= n
                if (fill == BLOCK) flushBlock()
            }
        }

        private fun flushBlock() {
            if (fill == 0) return
            if (!compress) {
                emit(block, fill, fill)
            } else {
                deflater.reset()
                if (hasHistory) deflater.setDictionary(history, 0, BLOCK)
                deflater.setInput(block, 0, fill)
                deflater.finish()
                packed[0] = 'C'.code.toByte()
                packed[1] = 'K'.code.toByte()
                var n = 2
                while (!deflater.finished()) {
                    if (n >= packed.size) throw ArchiveException("Bloco MSZIP excedeu o limite")
                    n += deflater.deflate(packed, n, packed.size - n)
                }
                emit(packed, n, fill)
                // Só blocos cheios viram histórico; um bloco parcial é sempre o último da pasta.
                if (fill == BLOCK) {
                    System.arraycopy(block, 0, history, 0, BLOCK)
                    hasHistory = true
                }
            }
            fill = 0
        }

        fun flushFinal() = flushBlock()

        fun reset() {
            fill = 0
            hasHistory = false
        }

        fun end() = deflater.end()
    }

    /** Checksum do CFDATA (algoritmo da especificação MS-CAB). */
    fun checksum(data: ByteArray, off: Int, len: Int, seed: Int): Int {
        var csum = seed
        var i = off
        var words = len / 4
        while (words-- > 0) {
            val v = (data[i].toInt() and 0xFF) or ((data[i + 1].toInt() and 0xFF) shl 8) or
                ((data[i + 2].toInt() and 0xFF) shl 16) or ((data[i + 3].toInt() and 0xFF) shl 24)
            csum = csum xor v
            i += 4
        }
        var v = 0
        when (len % 4) {
            3 -> v = ((data[i].toInt() and 0xFF) shl 16) or ((data[i + 1].toInt() and 0xFF) shl 8) or (data[i + 2].toInt() and 0xFF)
            2 -> v = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            1 -> v = data[i].toInt() and 0xFF
        }
        return csum xor v
    }

    private fun dos(millis: Long): Pair<Int, Int> {
        val c = Calendar.getInstance().apply { timeInMillis = millis }
        val year = c.get(Calendar.YEAR).coerceIn(1980, 2107)
        val date = ((year - 1980) shl 9) or ((c.get(Calendar.MONTH) + 1) shl 5) or c.get(Calendar.DAY_OF_MONTH)
        val time = (c.get(Calendar.HOUR_OF_DAY) shl 11) or (c.get(Calendar.MINUTE) shl 5) or (c.get(Calendar.SECOND) / 2)
        return date to time
    }

    private fun putU16(b: ByteArray, off: Int, v: Int) {
        b[off] = v.toByte()
        b[off + 1] = (v ushr 8).toByte()
    }

    private fun putU32(b: ByteArray, off: Int, v: Int) {
        b[off] = v.toByte()
        b[off + 1] = (v ushr 8).toByte()
        b[off + 2] = (v ushr 16).toByte()
        b[off + 3] = (v ushr 24).toByte()
    }
}
