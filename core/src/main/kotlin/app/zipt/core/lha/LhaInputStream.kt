package app.zipt.core.lha

import app.zipt.core.CorruptArchiveException
import app.zipt.core.cab.Huffman
import java.io.InputStream

/**
 * Descompressor dos métodos lh4 a lh7: LZSS com janela de 2^[windowBits] bytes e tabelas
 * Huffman renovadas a cada bloco (literais/comprimentos e posições).
 */
internal class LhaInputStream(private val input: InputStream, windowBits: Int, private val size: Long) : InputStream() {
    private val window = ByteArray(1 shl windowBits) { 0x20 }
    private val mask = window.size - 1
    private val positionSymbols = if (windowBits <= 13) 14 else windowBits + 1
    private val positionCountBits = if (windowBits <= 13) 4 else 5

    private var bits = 0L
    private var available = 0
    private var padding = 0

    private var blockLeft = 0
    private lateinit var codes: Table
    private lateinit var positions: Table

    private var at = 0
    private var produced = 0L
    private var copyLeft = 0
    private var copyFrom = 0

    /** Tabela Huffman, ou um único símbolo sem gastar bits quando o bloco só usa um. */
    private class Table(val huffman: Huffman?, val single: Int)

    private fun peek16(): Int {
        while (available < 16) {
            var b = input.read()
            if (b < 0) {
                // O fim do fluxo pode exigir alguns bits a mais; muito além disso falta dado.
                if (++padding > 4) throw CorruptArchiveException("Dados LZH truncados")
                b = 0
            }
            bits = (bits shl 8) or b.toLong()
            available += 8
        }
        return ((bits ushr (available - 16)) and 0xFFFF).toInt()
    }

    private fun skip(n: Int) {
        available -= n
    }

    private fun take(n: Int): Int {
        if (n == 0) return 0
        val v = peek16() ushr (16 - n)
        skip(n)
        return v
    }

    private fun decode(t: Table): Int {
        val h = t.huffman ?: return t.single
        val field = peek16()
        val quick = field ushr (16 - Huffman.QUICK_BITS)
        val length = h.quickLen[quick].toInt()
        if (length > 0) {
            skip(length)
            return h.quickNum[quick]
        }
        val r = h.slowDecode(field)
        skip(r and 0xFF)
        return r ushr 8
    }

    /** Comprimentos de código em 3 bits (7 = continua em unário); usado para posições e para a tabela auxiliar. */
    private fun readLengths(symbols: Int, countBits: Int, gapAfter: Int): Table {
        val n = take(countBits)
        if (n == 0) return Table(null, take(countBits).also { if (it >= symbols) throw invalid() })
        if (n > symbols) throw invalid()
        val lengths = IntArray(symbols)
        var i = 0
        while (i < n) {
            var l = take(3)
            if (l == 7) while (take(1) == 1) if (++l > 16) throw invalid()
            lengths[i++] = l
            if (i == gapAfter) i += take(2)
        }
        return Table(Huffman(lengths, symbols), 0)
    }

    private fun readCodes(): Table {
        val aux = readLengths(AUX_SYMBOLS, 5, gapAfter = 3)
        val n = take(9)
        if (n == 0) return Table(null, take(9).also { if (it >= CODE_SYMBOLS) throw invalid() })
        if (n > CODE_SYMBOLS) throw invalid()
        val lengths = IntArray(CODE_SYMBOLS)
        var i = 0
        while (i < n) {
            when (val c = decode(aux)) {
                0 -> i++
                1 -> i += take(4) + 3
                2 -> i += take(9) + 20
                else -> lengths[i++] = c - 2
            }
        }
        return Table(Huffman(lengths, CODE_SYMBOLS), 0)
    }

    private fun invalid() = CorruptArchiveException("Tabela Huffman inválida no LZH")

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (produced >= size) return -1
        var n = 0
        while (n < len && produced < size) {
            val value: Byte
            if (copyLeft > 0) {
                value = window[copyFrom]
                copyFrom = (copyFrom + 1) and mask
                copyLeft--
            } else {
                if (blockLeft == 0) {
                    blockLeft = take(16)
                    if (blockLeft == 0) throw CorruptArchiveException("Bloco vazio no LZH")
                    codes = readCodes()
                    positions = readLengths(positionSymbols, positionCountBits, gapAfter = -1)
                }
                blockLeft--
                val c = decode(codes)
                if (c >= 256) {
                    val p = decode(positions)
                    val distance = if (p <= 1) p else (1 shl (p - 1)) + take(p - 1)
                    copyLeft = c - 256 + MIN_MATCH
                    copyFrom = (at - distance - 1) and mask
                    continue
                }
                value = c.toByte()
            }
            window[at] = value
            at = (at + 1) and mask
            b[off + n++] = value
            produced++
        }
        return n
    }

    override fun close() = input.close()

    private companion object {
        /** 256 literais + comprimentos de 3 a 256. */
        const val CODE_SYMBOLS = 510
        const val AUX_SYMBOLS = 19
        const val MIN_MATCH = 3
    }
}
