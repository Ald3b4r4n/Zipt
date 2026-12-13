package app.zipt.core.cab

import app.zipt.core.CorruptArchiveException
import app.zipt.core.UnsupportedArchiveException
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Calendar
import java.util.zip.DataFormatException
import java.util.zip.Inflater

internal class CabFolder(val dataOffset: Long, val blocks: Int, val compression: Int, val reserveData: Int)

internal class CabFileEntry(
    val name: String,
    val size: Long,
    val offset: Long,
    val folder: Int,
    val modified: Long?,
    val attributes: Int,
) {
    /** Arquivo continuado de/para outro volume do conjunto (não suportado). */
    val spansCabinets: Boolean get() = folder >= 0xFFFD
}

/** Leitor de gabinetes Microsoft CAB (um único volume): sem compressão, MSZIP e LZX. */
internal class CabReader(file: File) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    val folders = mutableListOf<CabFolder>()
    val files = mutableListOf<CabFileEntry>()

    init {
        try {
            parse()
        } catch (e: EOFException) {
            raf.close()
            throw CorruptArchiveException("Arquivo CAB truncado", e)
        } catch (e: Throwable) {
            raf.close()
            throw e
        }
    }

    private fun u8() = raf.readUnsignedByte()
    private fun u16() = u8() or (u8() shl 8)
    private fun u32() = (u16().toLong() or (u16().toLong() shl 16))

    private fun asciiz(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val b = u8()
            if (b == 0) break
            out.write(b)
            if (out.size() > 4096) throw CorruptArchiveException("Nome inválido no CAB")
        }
        return out.toByteArray()
    }

    private fun parse() {
        val sig = ByteArray(4)
        raf.readFully(sig)
        if (String(sig, Charsets.ISO_8859_1) != "MSCF") throw CorruptArchiveException("Não é um arquivo CAB")
        u32() // reservado
        u32() // tamanho do gabinete
        u32()
        val filesOffset = u32()
        u32()
        u8()
        val major = u8()
        if (major != 1) throw UnsupportedArchiveException("Versão de CAB não suportada ($major)")
        val numFolders = u16()
        val numFiles = u16()
        val flags = u16()
        u16() // setID
        u16() // iCabinet
        var reserveFolder = 0
        var reserveData = 0
        if (flags and 0x4 != 0) {
            val reserveHeader = u16()
            reserveFolder = u8()
            reserveData = u8()
            raf.skipBytes(reserveHeader)
        }
        if (flags and 0x1 != 0) {
            asciiz()
            asciiz()
        }
        if (flags and 0x2 != 0) {
            asciiz()
            asciiz()
        }
        repeat(numFolders) {
            val dataOffset = u32()
            val blocks = u16()
            val type = u16()
            raf.skipBytes(reserveFolder)
            folders += CabFolder(dataOffset, blocks, type, reserveData)
        }
        raf.seek(filesOffset)
        repeat(numFiles) {
            val size = u32()
            val offset = u32()
            val folder = u16()
            val date = u16()
            val time = u16()
            val attribs = u16()
            val rawName = asciiz()
            val name = if (attribs and 0x80 != 0) {
                String(rawName, Charsets.UTF_8)
            } else {
                String(rawName, OEM)
            }
            files += CabFileEntry(name, size, offset, folder, dosTime(date, time), attribs)
        }
    }

    /** Fluxo com os dados descomprimidos de uma pasta inteira. */
    fun openFolder(index: Int): InputStream {
        val f = folders.getOrNull(index) ?: throw CorruptArchiveException("Pasta CAB inexistente")
        return FolderStream(f)
    }

    override fun close() = raf.close()

    private inner class FolderStream(private val folder: CabFolder) : InputStream() {
        private var blockIndex = 0
        private var nextBlockPos = folder.dataOffset
        private val type = folder.compression and 0x0F
        private var buf = ByteArray(0)
        private var bufPos = 0
        private var bufLen = 0

        // MSZIP
        private val history = ByteArray(32768)
        private var historyLen = 0
        private val inflater = if (type == 1) Inflater(true) else null

        // LZX: os blocos formam um único fluxo de bits.
        private var lzxChunk = ByteArray(0)
        private var lzxChunkPos = 0
        private var lzxChunkLen = 0
        private var pendingSizes = ArrayDeque<Int>()
        private val lzx = if (type == 3) {
            val windowBits = (folder.compression ushr 8) and 0x1F
            if (windowBits !in 15..21) throw CorruptArchiveException("Janela LZX inválida ($windowBits)")
            LzxDecoder(windowBits) { nextLzxByte() }
        } else {
            null
        }

        init {
            if (type != 0 && type != 1 && type != 3) {
                throw UnsupportedArchiveException(if (type == 2) "CAB com compressão Quantum não é suportado" else "Compressão CAB desconhecida ($type)")
            }
        }

        /** Lê o próximo CFDATA: (dados comprimidos, tamanho descomprimido) ou null no fim. */
        private fun readBlock(): Pair<ByteArray, Int>? {
            if (blockIndex >= folder.blocks) return null
            raf.seek(nextBlockPos)
            val stored = u32().toInt()
            val packed = u16()
            val unpacked = u16()
            raf.skipBytes(folder.reserveData)
            val data = ByteArray(packed)
            raf.readFully(data)
            // Checksum é opcional (0 = ausente); com área reservada o cálculo varia entre geradores.
            if (stored != 0 && folder.reserveData == 0) {
                val sizes = byteArrayOf(packed.toByte(), (packed ushr 8).toByte(), unpacked.toByte(), (unpacked ushr 8).toByte())
                if (CabWriter.checksum(sizes, 0, 4, CabWriter.checksum(data, 0, packed, 0)) != stored) {
                    throw CorruptArchiveException("Bloco CAB corrompido (checksum)")
                }
            }
            nextBlockPos = raf.filePointer
            blockIndex++
            return data to unpacked
        }

        private fun nextLzxByte(): Int {
            while (lzxChunkPos >= lzxChunkLen) {
                val (data, _) = readBlockForLzx() ?: return -1
                lzxChunk = data
                lzxChunkPos = 0
                lzxChunkLen = data.size
            }
            return lzxChunk[lzxChunkPos++].toInt() and 0xFF
        }

        /** No LZX o tamanho de cada quadro vem do CFDATA; os bytes alimentam o fluxo contínuo. */
        private fun readBlockForLzx(): Pair<ByteArray, Int>? {
            val b = readBlock() ?: return null
            pendingSizes.addLast(b.second)
            return b
        }

        private fun fill(): Boolean {
            when (type) {
                0 -> {
                    val (data, unpacked) = readBlock() ?: return false
                    if (data.size != unpacked) throw CorruptArchiveException("Bloco CAB inválido")
                    buf = data
                    bufLen = data.size
                }
                1 -> {
                    val (data, unpacked) = readBlock() ?: return false
                    if (data.size < 2 || data[0] != 'C'.code.toByte() || data[1] != 'K'.code.toByte()) {
                        throw CorruptArchiveException("Bloco MSZIP inválido")
                    }
                    val inf = inflater!!
                    inf.reset()
                    if (historyLen > 0) inf.setDictionary(history, 0, historyLen)
                    // Byte extra: o zlib pode precisar dele no modo sem cabeçalho.
                    val input = ByteArray(data.size - 1).also { System.arraycopy(data, 2, it, 0, data.size - 2) }
                    inf.setInput(input)
                    val out = ByteArray(unpacked)
                    var n = 0
                    try {
                        while (n < unpacked) {
                            val r = inf.inflate(out, n, unpacked - n)
                            if (r == 0 && (inf.finished() || inf.needsInput() || inf.needsDictionary())) break
                            n += r
                        }
                    } catch (e: DataFormatException) {
                        throw CorruptArchiveException("Dados MSZIP corrompidos", e)
                    }
                    if (n != unpacked) throw CorruptArchiveException("Dados MSZIP corrompidos")
                    // Histórico de 32 KiB para o próximo bloco.
                    if (unpacked >= history.size) {
                        System.arraycopy(out, unpacked - history.size, history, 0, history.size)
                        historyLen = history.size
                    } else {
                        val keep = minOf(historyLen, history.size - unpacked)
                        System.arraycopy(history, historyLen - keep, history, 0, keep)
                        System.arraycopy(out, 0, history, keep, unpacked)
                        historyLen = keep + unpacked
                    }
                    buf = out
                    bufLen = unpacked
                }
                3 -> {
                    // O tamanho do quadro é o do próximo CFDATA; se ainda não foi lido, lê agora.
                    if (pendingSizes.isEmpty()) {
                        val b = readBlockForLzx() ?: return false
                        lzxChunk = b.first
                        lzxChunkPos = 0
                        lzxChunkLen = b.first.size
                    }
                    val size = pendingSizes.removeFirst()
                    if (size > LzxDecoder.FRAME_SIZE) throw CorruptArchiveException("Quadro LZX grande demais")
                    if (buf.size < LzxDecoder.FRAME_SIZE) buf = ByteArray(LzxDecoder.FRAME_SIZE)
                    lzx!!.decodeFrame(size, buf)
                    bufLen = size
                }
            }
            bufPos = 0
            return true
        }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (bufPos >= bufLen) if (!fill()) return -1
            val n = minOf(len, bufLen - bufPos)
            System.arraycopy(buf, bufPos, b, off, n)
            bufPos += n
            return n
        }

        override fun close() {
            inflater?.end()
        }
    }

    companion object {
        private val OEM = runCatching { charset("IBM437") }.getOrDefault(Charsets.ISO_8859_1)

        fun dosTime(date: Int, time: Int): Long? {
            if (date == 0) return null
            val c = Calendar.getInstance()
            c.clear()
            c.set(
                ((date ushr 9) and 0x7F) + 1980,
                ((date ushr 5) and 0x0F) - 1,
                date and 0x1F,
                (time ushr 11) and 0x1F,
                (time ushr 5) and 0x3F,
                (time and 0x1F) * 2,
            )
            return c.timeInMillis
        }
    }
}
