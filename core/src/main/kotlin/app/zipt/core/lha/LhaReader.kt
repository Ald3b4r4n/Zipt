package app.zipt.core.lha

import app.zipt.core.CorruptArchiveException
import app.zipt.core.UnsupportedArchiveException
import app.zipt.core.zipLegacyCharset
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.Calendar

internal class LhaEntry(
    val name: String,
    val method: String,
    val packed: Long,
    val size: Long,
    val offset: Long,
    val crc: Int,
    val modified: Long?,
    val isDirectory: Boolean,
    val isLink: Boolean,
)

/** Leitor de LZH/LHA: cabeçalhos de nível 0 a 3 e métodos lh0 e lh4 a lh7. */
internal class LhaReader(file: File) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    val entries = mutableListOf<LhaEntry>()

    init {
        try {
            var at = 0L
            while (true) at = readHeader(at) ?: break
            if (entries.isEmpty()) throw CorruptArchiveException("Nenhum item no LZH")
        } catch (e: EOFException) {
            raf.close()
            throw CorruptArchiveException("Arquivo LZH truncado", e)
        } catch (e: Throwable) {
            raf.close()
            throw e
        }
    }

    /** Campos acumulados do cabeçalho base e dos estendidos. */
    private class Fields {
        var file: ByteArray = ByteArray(0)
        var directory: ByteArray? = null
        var unicodeFile: String? = null
        var unicodeDirectory: String? = null
        var charset: Charset? = null
        var modified: Long? = null
        var unixMode = 0
        var packed = 0L
        var size = 0L
    }

    private fun le(b: ByteArray, off: Int, n: Int): Long {
        if (off + n > b.size) throw CorruptArchiveException("Cabeçalho LZH inválido")
        var v = 0L
        for (i in 0 until n) v = v or ((b[off + i].toLong() and 0xFF) shl (8 * i))
        return v
    }

    private fun bytes(at: Long, n: Int): ByteArray {
        raf.seek(at)
        return ByteArray(n).also(raf::readFully)
    }

    /** Lê o cabeçalho em [at] e devolve a posição do próximo, ou null no fim. */
    private fun readHeader(at: Long): Long? {
        // Byte zero (ou fim do arquivo) encerra; lixo depois do último item também.
        if (at + MIN_HEADER > raf.length()) return null
        val base = bytes(at, MIN_HEADER)
        val method = String(base, 2, 5, Charsets.ISO_8859_1)
        if (base[0].toInt() == 0 && base[20].toInt() != 2) return null
        if (!METHOD.matches(method)) {
            if (entries.isEmpty()) throw CorruptArchiveException("Não é um arquivo LZH")
            return null
        }
        val f = Fields()
        f.packed = le(base, 7, 4)
        f.size = le(base, 11, 4)
        val level = base[20].toInt()
        val crc: Int
        val data: Long
        when (level) {
            0, 1 -> {
                val headerEnd = at + 2 + (base[0].toInt() and 0xFF)
                val header = bytes(at, (headerEnd - at).toInt())
                val nameLength = le(header, 21, 1).toInt()
                f.file = header.copyOfRange(22, (22 + nameLength).coerceAtMost(header.size))
                f.modified = dosTime(le(header, 15, 4))
                crc = le(header, 22 + nameLength, 2).toInt()
                if (level == 1) {
                    // No nível 1 o tamanho compactado inclui os cabeçalhos estendidos.
                    data = readExtended(f, headerEnd, le(header, header.size - 2, 2), sizeBytes = 2, limit = headerEnd + f.packed)
                    f.packed -= data - headerEnd
                } else {
                    data = headerEnd
                }
            }
            2 -> {
                data = at + le(base, 0, 2)
                f.modified = le(base, 15, 4) * 1000
                crc = le(bytes(at + 21, 2), 0, 2).toInt()
                readExtended(f, at + 26, le(bytes(at + 24, 2), 0, 2), sizeBytes = 2, limit = data)
            }
            3 -> {
                val header = bytes(at, 32)
                data = at + le(header, 24, 4)
                f.modified = le(base, 15, 4) * 1000
                crc = le(header, 21, 2).toInt()
                readExtended(f, at + 32, le(header, 28, 4), sizeBytes = 4, limit = data)
            }
            else -> throw UnsupportedArchiveException("Cabeçalho LZH de nível $level não suportado")
        }
        if (f.packed < 0 || data <= at || data + f.packed > raf.length()) throw CorruptArchiveException("Arquivo LZH truncado")

        val unix = f.unixMode and 0xF000
        val stored = path(f)
        val link = unix == 0xA000 || (method == DIRECTORY && '|' in stored)
        entries += LhaEntry(
            // Atalhos do Unix guardam "nome|destino".
            name = if (link) stored.substringBefore('|') else stored,
            method = method,
            packed = f.packed,
            size = f.size,
            offset = data,
            crc = crc,
            modified = f.modified?.takeIf { it > 0 },
            isDirectory = !link && (method == DIRECTORY || unix == 0x4000),
            isLink = link,
        )
        return data + f.packed
    }

    /** Percorre os cabeçalhos estendidos a partir de [start]; devolve onde eles terminam. */
    private fun readExtended(f: Fields, start: Long, firstSize: Long, sizeBytes: Int, limit: Long): Long {
        var pos = start
        var size = firstSize
        while (size != 0L) {
            if (size < 1 + sizeBytes || size > MAX_EXTENDED || pos + size > limit) throw CorruptArchiveException("Cabeçalho estendido inválido no LZH")
            val h = bytes(pos, size.toInt())
            val body = h.copyOfRange(1, h.size - sizeBytes)
            when (h[0].toInt() and 0xFF) {
                0x01 -> f.file = body
                0x02 -> f.directory = body
                0x41 -> if (body.size >= 24) f.modified = le(body, 8, 8) / 10_000 - FILETIME_EPOCH
                0x42 -> if (body.size >= 16) {
                    f.packed = le(body, 0, 8)
                    f.size = le(body, 8, 8)
                }
                0x44 -> f.unicodeFile = String(body, Charsets.UTF_16LE)
                0x45 -> f.unicodeDirectory = String(body, Charsets.UTF_16LE)
                0x46 -> if (body.size >= 4) f.charset = codePage(le(body, 0, 4).toInt())
                0x50 -> if (body.size >= 2) f.unixMode = le(body, 0, 2).toInt()
                0x54 -> if (body.size >= 4) f.modified = le(body, 0, 4) * 1000
            }
            pos += size
            size = le(h, h.size - sizeBytes, sizeBytes)
        }
        return pos
    }

    private fun path(f: Fields): String {
        fun text(b: ByteArray) = b.takeWhile { it.toInt() != 0 }.toByteArray().let { decode(it, f.charset) }
        val name = f.unicodeFile ?: text(f.file)
        // Pastas usam 0xFF (ou 0xFFFF em Unicode) como separador.
        val dir = f.unicodeDirectory?.replace('\uFFFF', '/')
            ?: f.directory?.let { raw -> text(ByteArray(raw.size) { if (raw[it] == 0xFF.toByte()) '/'.code.toByte() else raw[it] }) }
            ?: return name
        return dir.trimEnd('/') + "/" + name
    }

    /** UTF-8 quando for válido; senão a página de código do arquivo ou a do DOS. */
    private fun decode(b: ByteArray, declared: Charset?): String = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString()
    } catch (_: CharacterCodingException) {
        String(b, declared ?: zipLegacyCharset)
    }

    private fun codePage(number: Int): Charset? = runCatching {
        Charset.forName(if (number == 932) "Shift_JIS" else "windows-$number")
    }.getOrNull()

    private fun dosTime(v: Long): Long? {
        if (v == 0L) return null
        val date = (v shr 16).toInt()
        val time = (v and 0xFFFF).toInt()
        return Calendar.getInstance().apply {
            clear()
            set(1980 + (date shr 9), ((date shr 5) and 15) - 1, date and 31, time shr 11, (time shr 5) and 63, (time and 31) * 2)
        }.timeInMillis
    }

    /** Conteúdo descomprimido de [e], sem conferir o CRC. */
    fun open(e: LhaEntry): InputStream {
        raf.seek(e.offset)
        val packed = object : InputStream() {
            var left = e.packed
            override fun read(): Int = if (left <= 0) -1 else raf.read().also { left-- }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) return -1
                return raf.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
            }
        }
        return when (e.method) {
            "-lh0-", "-lz4-" -> packed
            "-lh4-" -> LhaInputStream(packed.buffered(), 12, e.size)
            "-lh5-" -> LhaInputStream(packed.buffered(), 13, e.size)
            "-lh6-" -> LhaInputStream(packed.buffered(), 15, e.size)
            "-lh7-" -> LhaInputStream(packed.buffered(), 16, e.size)
            else -> throw UnsupportedArchiveException("Método ${e.method.trim('-')} do LZH não suportado em ${e.name}")
        }
    }

    override fun close() = raf.close()

    companion object {
        private const val MIN_HEADER = 21
        private const val MAX_EXTENDED = 1 shl 20
        private const val DIRECTORY = "-lhd-"
        private const val FILETIME_EPOCH = 11_644_473_600_000L
        private val METHOD = Regex("-l[hz][0-9a-z]-")

        private val crcTable = IntArray(256) { i ->
            var c = i
            repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xA001 else c ushr 1 }
            c
        }

        /** CRC-16 (polinômio 0xA001), usado pelo LZH sobre os dados originais. */
        fun crc16(crc: Int, b: ByteArray, off: Int, len: Int): Int {
            var c = crc
            for (i in off until off + len) c = (c ushr 8) xor crcTable[(c xor b[i].toInt()) and 0xFF]
            return c
        }
    }
}
