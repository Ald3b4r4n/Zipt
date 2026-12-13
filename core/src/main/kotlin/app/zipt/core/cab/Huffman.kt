package app.zipt.core.cab

import app.zipt.core.CorruptArchiveException

/**
 * Tabela Huffman canônica (bits mais significativos primeiro), com consulta rápida
 * de [QUICK_BITS] bits e busca por limites alinhados à esquerda para códigos longos.
 */
internal class Huffman(lengths: IntArray, private val count: Int, private val maxBits: Int = 16) {
    private val decodeLen = IntArray(maxBits + 1)
    private val decodePos = IntArray(maxBits + 1)
    private val decodeNum = IntArray(count)
    val quickLen = ByteArray(1 shl QUICK_BITS)
    val quickNum = IntArray(1 shl QUICK_BITS)
    val empty: Boolean

    init {
        val lengthCount = IntArray(maxBits + 1)
        for (i in 0 until count) {
            val l = lengths[i]
            if (l < 0 || l > maxBits) throw CorruptArchiveException("Tabela Huffman inválida")
            lengthCount[l]++
        }
        lengthCount[0] = 0
        empty = (1..maxBits).all { lengthCount[it] == 0 }
        var upper = 0
        for (i in 1..maxBits) {
            upper += lengthCount[i]
            decodeLen[i] = upper shl (16 - i)
            upper *= 2
            decodePos[i] = decodePos[i - 1] + lengthCount[i - 1]
        }
        val fill = decodePos.copyOf()
        for (sym in 0 until count) {
            val l = lengths[sym]
            if (l != 0) decodeNum[fill[l]++] = sym
        }
        for (code in 0 until (1 shl QUICK_BITS)) {
            val field = code shl (16 - QUICK_BITS)
            var bits = 1
            while (bits < QUICK_BITS && field >= decodeLen[bits]) bits++
            if (field < decodeLen[bits]) {
                quickLen[code] = bits.toByte()
                quickNum[code] = symbolFor(field, bits)
            }
        }
    }

    private fun symbolFor(field: Int, bits: Int): Int {
        val dist = (field - decodeLen[bits - 1]) ushr (16 - bits)
        val pos = decodePos[bits] + dist
        return if (pos in 0 until count) decodeNum[pos] else 0
    }

    /** Decodifica a partir de 16 bits espiados; devolve (símbolo shl 8) or comprimento. */
    fun slowDecode(field: Int): Int {
        if (empty) throw CorruptArchiveException("Símbolo Huffman em tabela vazia")
        var bits = QUICK_BITS + 1
        while (bits < maxBits && field >= decodeLen[bits]) bits++
        return (symbolFor(field, bits) shl 8) or bits
    }

    companion object {
        const val QUICK_BITS = 10
    }
}
