package app.zipt.core.cab

import app.zipt.core.CorruptArchiveException

/** Fonte de bytes comprimidos contínua (os blocos CFDATA de uma pasta, em sequência). */
internal fun interface ByteSource {
    /** Próximo byte (0..255) ou -1 no fim. */
    fun read(): Int
}

/**
 * Descompressor LZX do formato CAB (janela de 2^15 a 2^21), estruturado como o
 * libmspack: quadros de 32 KiB, árvores com comprimentos delta, blocos verbatim,
 * alinhados e sem compressão, e a tradução E8 de chamadas x86.
 */
internal class LzxDecoder(windowBits: Int, private val src: ByteSource) {
    private val windowSize = 1 shl windowBits
    private val windowMask = windowSize - 1
    private val window = ByteArray(windowSize)
    private val numOffsets = POSITION_SLOTS[windowBits - 15] shl 3
    private val mainLens = IntArray(NUM_CHARS + 50 * 8 + 64)
    private val lengthLens = IntArray(NUM_SECONDARY_LENGTHS + 64)
    private val alignedLens = IntArray(8)
    private var mainTree: Huffman? = null
    private var lengthTree: Huffman? = null
    private var alignedTree: Huffman? = null

    private var r0 = 1
    private var r1 = 1
    private var r2 = 1
    private var headerRead = false
    private var intelFileSize = 0
    private var intelStarted = false
    private var blockType = 0
    private var blockLength = 0
    private var blockRemaining = 0
    private var frame = 0
    private var outPos = 0L
    private var frameEnd = 0L

    // Leitor de bits: palavras de 16 bits little-endian, bit mais significativo primeiro.
    private var bitBuf = 0
    private var bitsLeft = 0
    private var eofWords = 0

    private fun readWord(): Int {
        val a = src.read()
        val b = src.read()
        if (a < 0 || b < 0) {
            if (++eofWords > 16) throw CorruptArchiveException("Dados LZX truncados")
            return 0
        }
        return a or (b shl 8)
    }

    private fun ensure(n: Int) {
        while (bitsLeft < n) {
            bitBuf = bitBuf or (readWord() shl (16 - bitsLeft))
            bitsLeft += 16
        }
    }

    private fun peek(n: Int): Int = bitBuf ushr (32 - n)

    private fun remove(n: Int) {
        bitBuf = bitBuf shl n
        bitsLeft -= n
    }

    private fun bits(n: Int): Int {
        if (n == 0) return 0
        ensure(n)
        val v = peek(n)
        remove(n)
        return v
    }

    private fun sym(h: Huffman?): Int {
        val t = h ?: throw CorruptArchiveException("Tabela LZX ausente")
        ensure(16)
        val field = peek(16)
        val q = field ushr (16 - Huffman.QUICK_BITS)
        val l = t.quickLen[q].toInt()
        if (l > 0) {
            remove(l)
            return t.quickNum[q]
        }
        val r = t.slowDecode(field)
        remove(r and 0xFF)
        return r ushr 8
    }

    private fun rawByte(): Int {
        val b = src.read()
        if (b < 0) throw CorruptArchiveException("Dados LZX truncados")
        return b
    }

    private fun readLengths(lens: IntArray, first: Int, last: Int) {
        val pre = IntArray(20) { bits(4) }
        val preTree = Huffman(pre, 20)
        var x = first
        while (x < last) {
            var z = sym(preTree)
            when (z) {
                17 -> repeat(bits(4) + 4) { if (x < lens.size) lens[x++] = 0 }
                18 -> repeat(bits(5) + 20) { if (x < lens.size) lens[x++] = 0 }
                19 -> {
                    val run = bits(1) + 4
                    z = sym(preTree)
                    var v = lens[x] - z
                    if (v < 0) v += 17
                    repeat(run) { if (x < lens.size) lens[x++] = v }
                }
                else -> {
                    var v = lens[x] - z
                    if (v < 0) v += 17
                    lens[x++] = v
                }
            }
        }
    }

    private fun readBlockHeader() {
        if (blockType == BLOCK_UNCOMPRESSED && (blockLength and 1) == 1) rawByte()
        blockType = bits(3)
        val hi = bits(16)
        val lo = bits(8)
        blockLength = (hi shl 8) or lo
        blockRemaining = blockLength
        when (blockType) {
            BLOCK_ALIGNED, BLOCK_VERBATIM -> {
                if (blockType == BLOCK_ALIGNED) {
                    for (i in 0 until 8) alignedLens[i] = bits(3)
                    alignedTree = Huffman(alignedLens, 8)
                }
                readLengths(mainLens, 0, 256)
                readLengths(mainLens, 256, NUM_CHARS + numOffsets)
                mainTree = Huffman(mainLens, NUM_CHARS + numOffsets)
                if (mainLens[0xE8] != 0) intelStarted = true
                readLengths(lengthLens, 0, NUM_SECONDARY_LENGTHS)
                lengthTree = Huffman(lengthLens, NUM_SECONDARY_LENGTHS)
            }
            BLOCK_UNCOMPRESSED -> {
                intelStarted = true
                if (bitsLeft == 0) ensure(16)
                // As palavras já lidas e não usadas são descartadas (alinhamento de 16 bits).
                bitsLeft = 0
                bitBuf = 0
                val buf = IntArray(12) { rawByte() }
                fun le(i: Int) = buf[i] or (buf[i + 1] shl 8) or (buf[i + 2] shl 16) or (buf[i + 3] shl 24)
                r0 = le(0)
                r1 = le(4)
                r2 = le(8)
            }
            else -> throw CorruptArchiveException("Tipo de bloco LZX inválido ($blockType)")
        }
    }

    /** Decodifica o próximo quadro de [frameSize] bytes em [out]. */
    fun decodeFrame(frameSize: Int, out: ByteArray) {
        if (!headerRead) {
            var i = 0
            var j = 0
            if (bits(1) == 1) {
                i = bits(16)
                j = bits(16)
            }
            intelFileSize = (i shl 16) or j
            headerRead = true
        }
        val frameStart = frameEnd
        frameEnd += frameSize
        while (outPos < frameEnd) {
            if (blockRemaining == 0) readBlockHeader()
            var thisRun = minOf(blockRemaining.toLong(), frameEnd - outPos).toInt()
            blockRemaining -= thisRun
            when (blockType) {
                BLOCK_VERBATIM, BLOCK_ALIGNED -> {
                    val aligned = blockType == BLOCK_ALIGNED
                    while (thisRun > 0) {
                        val main = sym(mainTree)
                        if (main < NUM_CHARS) {
                            window[(outPos and windowMask.toLong()).toInt()] = main.toByte()
                            outPos++
                            thisRun--
                            continue
                        }
                        val m = main - NUM_CHARS
                        var length = m and NUM_PRIMARY_LENGTHS
                        if (length == NUM_PRIMARY_LENGTHS) length += sym(lengthTree)
                        length += MIN_MATCH
                        var offset = m ushr 3
                        if (offset > 2) {
                            val extra = if (offset >= 36) 17 else EXTRA_BITS[offset]
                            if (aligned) {
                                offset = POSITION_BASE[offset] - 2
                                when {
                                    extra > 3 -> {
                                        offset += bits(extra - 3) shl 3
                                        offset += sym(alignedTree)
                                    }
                                    extra == 3 -> offset += sym(alignedTree)
                                    extra > 0 -> offset += bits(extra)
                                    else -> offset = 1
                                }
                            } else {
                                offset = if (offset != 3) POSITION_BASE[offset] - 2 + bits(extra) else 1
                            }
                            r2 = r1
                            r1 = r0
                            r0 = offset
                        } else if (offset == 0) {
                            offset = r0
                        } else if (offset == 1) {
                            offset = r1
                            r1 = r0
                            r0 = offset
                        } else {
                            offset = r2
                            r2 = r0
                            r0 = offset
                        }
                        if (offset <= 0 || offset > windowSize) throw CorruptArchiveException("Distância LZX inválida")
                        var dst = (outPos and windowMask.toLong()).toInt()
                        var srcIdx = (dst - offset) and windowMask
                        for (k in 0 until length) {
                            window[dst] = window[srcIdx]
                            dst = (dst + 1) and windowMask
                            srcIdx = (srcIdx + 1) and windowMask
                        }
                        outPos += length
                        thisRun -= length
                    }
                }
                BLOCK_UNCOMPRESSED -> {
                    while (thisRun > 0) {
                        window[(outPos and windowMask.toLong()).toInt()] = rawByte().toByte()
                        outPos++
                        thisRun--
                    }
                }
                else -> throw CorruptArchiveException("Bloco LZX inválido")
            }
            if (thisRun < 0) {
                if (-thisRun > blockRemaining) throw CorruptArchiveException("Correspondência LZX além do bloco")
                blockRemaining -= -thisRun
            }
        }
        // Realinha o fluxo de bits ao fim do quadro.
        if (bitsLeft > 0) ensure(16)
        if ((bitsLeft and 15) != 0) remove(bitsLeft and 15)

        var p = (frameStart and windowMask.toLong()).toInt()
        for (k in 0 until frameSize) {
            out[k] = window[p]
            p = (p + 1) and windowMask
        }
        if (intelStarted && intelFileSize != 0 && frame < 32768 && frameSize > 10) {
            translateE8(out, frameSize, frame * FRAME_SIZE)
        }
        frame++
    }

    private fun translateE8(data: ByteArray, size: Int, startPos: Int) {
        var curPos = startPos
        var i = 0
        val end = size - 10
        while (i < end) {
            if (data[i++] != 0xE8.toByte()) {
                curPos++
                continue
            }
            val abs = (data[i].toInt() and 0xFF) or ((data[i + 1].toInt() and 0xFF) shl 8) or
                ((data[i + 2].toInt() and 0xFF) shl 16) or (data[i + 3].toInt() shl 24)
            if (abs >= -curPos && abs < intelFileSize) {
                val rel = if (abs >= 0) abs - curPos else abs + intelFileSize
                data[i] = rel.toByte()
                data[i + 1] = (rel ushr 8).toByte()
                data[i + 2] = (rel ushr 16).toByte()
                data[i + 3] = (rel ushr 24).toByte()
            }
            i += 4
            curPos += 5
        }
    }

    companion object {
        const val FRAME_SIZE = 32768
        private const val NUM_CHARS = 256
        private const val NUM_PRIMARY_LENGTHS = 7
        private const val NUM_SECONDARY_LENGTHS = 249
        private const val MIN_MATCH = 2
        private const val BLOCK_VERBATIM = 1
        private const val BLOCK_ALIGNED = 2
        private const val BLOCK_UNCOMPRESSED = 3
        private val POSITION_SLOTS = intArrayOf(30, 32, 34, 36, 38, 42, 50)
        private val EXTRA_BITS = IntArray(52)
        private val POSITION_BASE = IntArray(52)

        init {
            var j = 0
            var i = 0
            while (i < 51) {
                EXTRA_BITS[i] = j
                EXTRA_BITS[i + 1] = j
                if (i != 0 && j < 17) j++
                i += 2
            }
            j = 0
            for (k in 0 until 51) {
                POSITION_BASE[k] = j
                j += 1 shl EXTRA_BITS[k]
            }
        }
    }
}
