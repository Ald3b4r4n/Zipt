package app.zipt.core.disc

import app.zipt.core.CorruptArchiveException
import app.zipt.core.UnsupportedArchiveException
import java.util.Calendar
import java.util.TimeZone

/** UDF de uma partição (1.02 a 2.01), usado nas imagens do Windows e em DVDs (ECMA-167). */
internal class Udf(private val source: DiscSource) {
    private var blockSize = SECTOR
    private var partitionStart = 0L
    private val out = mutableListOf<DiscEntry>()

    /** Descritor de um arquivo ou pasta já resolvido em trechos da imagem. */
    private class Node(val type: Int, val size: Long, val modified: Long?, val extents: List<Extent>, val inline: ByteArray?)

    fun read(): List<DiscEntry> {
        val anchor = anchor()
        val volume = descriptors(anchor.u32(20), anchor.u32(16))
        val partition = volume.firstOrNull { it.u16(0) == TAG_PARTITION } ?: throw CorruptArchiveException("Partição UDF não encontrada")
        val logical = volume.firstOrNull { it.u16(0) == TAG_LOGICAL_VOLUME } ?: throw CorruptArchiveException("Volume UDF não encontrado")
        blockSize = logical.u32(212).toInt().takeIf { it in 512..32768 && it and (it - 1) == 0 } ?: SECTOR
        // Mapa tipo 1 é a partição direta; o tipo 2 (metadados, virtual) é do UDF 2.50 e de discos regraváveis.
        if (logical.u32(268) < 1 || logical.u8(440) != 1) throw UnsupportedArchiveException("Este tipo de UDF (2.50 ou regravável) não é suportado")
        partitionStart = partition.u32(188) * SECTOR
        val fileSet = block(logical.u32(252))
        if (fileSet.u16(0) != TAG_FILE_SET) throw CorruptArchiveException("Conjunto de arquivos UDF inválido")
        walk(fileSet.u32(404), "", 0, mutableSetOf())
        return out
    }

    private fun anchor(): ByteArray {
        for (sector in longArrayOf(256, source.length / SECTOR - 257, source.length / SECTOR - 1, 512)) {
            if (sector < 16) continue
            val d = runCatching { source.bytes(sector * SECTOR, SECTOR) }.getOrNull() ?: continue
            if (d.u16(0) == TAG_ANCHOR) return d
        }
        throw CorruptArchiveException("Âncora UDF não encontrada")
    }

    private fun descriptors(sector: Long, length: Long): List<ByteArray> =
        (0 until (length / SECTOR).coerceAtMost(256)).map { source.bytes((sector + it) * SECTOR, SECTOR) }.takeWhile { it.u16(0) != TAG_TERMINATOR }

    private fun offsetOf(block: Long) = partitionStart + block * blockSize

    private fun block(number: Long) = source.bytes(offsetOf(number), blockSize)

    private fun node(number: Long): Node {
        val d = block(number)
        // Descritor simples (261) ou estendido (266): mesmos campos em posições diferentes.
        val extended = when (d.u16(0)) {
            TAG_FILE -> false
            TAG_EXTENDED_FILE -> true
            else -> throw CorruptArchiveException("Descritor de arquivo UDF inválido")
        }
        val attributes = d.u32(if (extended) 208 else 168)
        val allocation = d.u32(if (extended) 212 else 172)
        val start = (if (extended) 216 else 176) + attributes
        if (start + allocation > d.size) throw CorruptArchiveException("Descritor de arquivo UDF inválido")
        val area = d.copyOfRange(start.toInt(), (start + allocation).toInt())
        val size = d.u32(56) or (d.u32(60) shl 32)
        if (size < 0) throw CorruptArchiveException("Tamanho inválido no UDF")
        val kind = d.u16(34) and 7
        return Node(d.u8(27), size, time(d, if (extended) 92 else 84), if (kind == 3) emptyList() else extents(area, kind), area.takeIf { kind == 3 })
    }

    /** Lista de trechos: descritores curtos (8 bytes) ou longos (16), encadeados em blocos extras. */
    private fun extents(first: ByteArray, kind: Int): List<Extent> {
        val step = when (kind) {
            0 -> 8
            1 -> 16
            else -> throw UnsupportedArchiveException("Alocação UDF não suportada")
        }
        val list = mutableListOf<Extent>()
        var area = first
        var chained = 0
        while (true) {
            var next: Long? = null
            var at = 0
            while (at + step <= area.size) {
                val raw = area.u32(at)
                val length = raw and 0x3FFFFFFF
                val position = area.u32(at + 4)
                at += step
                if (length == 0L) break
                when ((raw ushr 30).toInt()) {
                    0 -> list += Extent(offsetOf(position), length)
                    3 -> {
                        next = position
                        break
                    }
                    // Reservado mas não gravado: lê como zeros.
                    else -> list += Extent(-1, length)
                }
            }
            val block = block(next ?: return list)
            if (block.u16(0) != TAG_ALLOCATION || ++chained > 100_000) throw CorruptArchiveException("Alocação UDF inválida")
            area = block.copyOfRange(24, (24 + block.u32(20)).coerceAtMost(block.size.toLong()).toInt())
        }
    }

    private fun contents(n: Node): ByteArray {
        n.inline?.let { return it }
        if (n.size > MAX_DIRECTORY) throw CorruptArchiveException("Pasta grande demais na imagem")
        val d = ByteArray(n.size.toInt())
        var at = 0
        for (e in n.extents) {
            val chunk = minOf(e.length, (d.size - at).toLong()).toInt()
            if (e.offset >= 0) source.bytes(e.offset, chunk).copyInto(d, at)
            at += chunk
        }
        return d
    }

    private fun walk(icb: Long, prefix: String, depth: Int, open: MutableSet<Long>) {
        if (depth > MAX_DEPTH || !open.add(icb)) throw CorruptArchiveException("Pastas em ciclo na imagem")
        val d = contents(node(icb))
        var at = 0
        while (at + 38 <= d.size) {
            if (d.u16(at) != TAG_FILE_ID) break
            val flags = d.u8(at + 18)
            val nameLength = d.u8(at + 19)
            val child = d.u32(at + 24)
            val nameAt = at + 38 + d.u16(at + 36)
            if (nameAt + nameLength > d.size) throw CorruptArchiveException("Nome inválido no UDF")
            // Ignora o ponteiro para a pasta de cima e os itens apagados.
            if (flags and (FLAG_PARENT or FLAG_DELETED) == 0 && nameLength > 1) {
                if (out.size >= MAX_ENTRIES) throw CorruptArchiveException("Itens demais na imagem")
                val path = prefix + name(d, nameAt, nameLength).replace('/', '_')
                val n = node(child)
                if (flags and FLAG_DIRECTORY != 0) {
                    out += DiscEntry(path, true, 0, n.modified, false, emptyList())
                    walk(child, "$path/", depth + 1, open)
                } else {
                    out += DiscEntry(path, false, n.size, n.modified, n.type == TYPE_LINK, n.extents, n.inline)
                }
            }
            at = (nameAt + nameLength + 3) and 3.inv()
        }
        open.remove(icb)
    }

    /** O primeiro byte diz se cada caractere ocupa 8 ou 16 bits. */
    private fun name(d: ByteArray, at: Int, length: Int): String =
        String(d, at + 1, length - 1, if (d.u8(at) == 16) Charsets.UTF_16BE else Charsets.ISO_8859_1)

    private fun time(d: ByteArray, at: Int): Long? {
        val year = d.u16(at + 2)
        if (year !in 1970..2200 || d.u8(at + 4) !in 1..12) return null
        // Fuso em minutos, com sinal, nos 12 bits de baixo; -2047 é "não informado".
        val offset = (d.u16(at) and 0xFFF).let { if (it >= 0x800) it - 0x1000 else it }.takeIf { it in -1440..1440 } ?: 0
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).run {
            clear()
            set(year, d.u8(at + 4) - 1, d.u8(at + 5), d.u8(at + 6), d.u8(at + 7), d.u8(at + 8))
            timeInMillis - offset * 60_000L
        }
    }

    companion object {
        private const val SECTOR = 2048
        private const val TAG_ANCHOR = 2
        private const val TAG_PARTITION = 5
        private const val TAG_LOGICAL_VOLUME = 6
        private const val TAG_TERMINATOR = 8
        private const val TAG_FILE_SET = 256
        private const val TAG_FILE_ID = 257
        private const val TAG_ALLOCATION = 258
        private const val TAG_FILE = 261
        private const val TAG_EXTENDED_FILE = 266
        private const val TYPE_LINK = 12
        private const val FLAG_DIRECTORY = 0x02
        private const val FLAG_DELETED = 0x04
        private const val FLAG_PARENT = 0x08

        /** Procura "NSR02"/"NSR03" na sequência de reconhecimento, a partir do setor 16. */
        fun isPresent(source: DiscSource): Boolean = (16L until 48L).any { sector ->
            (sector + 1) * SECTOR <= source.length && String(source.bytes(sector * SECTOR, 6), 1, 4, Charsets.ISO_8859_1) == "NSR0"
        }
    }
}
