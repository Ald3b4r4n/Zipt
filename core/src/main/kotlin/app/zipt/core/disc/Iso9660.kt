package app.zipt.core.disc

import app.zipt.core.CorruptArchiveException
import java.util.Calendar
import java.util.TimeZone

/** ISO 9660. Prefere os nomes do Rock Ridge (Linux), depois Joliet (Windows) e por fim os 8.3 originais. */
internal class Iso9660(private val source: DiscSource) {
    private var blockSize = SECTOR
    private var joliet = false
    private var rockRidge = false
    private var suspSkip = 0
    private val out = mutableListOf<DiscEntry>()

    private class Record(
        val name: ByteArray,
        val block: Long,
        val size: Long,
        val flags: Int,
        val modified: Long?,
        val systemUse: ByteArray,
    ) {
        val isDirectory get() = flags and 0x02 != 0
        val isAssociated get() = flags and 0x04 != 0
        val continues get() = flags and 0x80 != 0
        val isSelfOrParent get() = name.size == 1 && name[0] in 0..1
    }

    /** Atributos do Rock Ridge de um registro. */
    private class RockRidge {
        var name: String? = null
        var link = false
        var childBlock: Long? = null
        var relocated = false
        var zisofs: Long? = null
    }

    /** Devolve os itens, ou null se a imagem não tem ISO 9660. */
    fun read(): List<DiscEntry>? {
        var primary: ByteArray? = null
        var supplementary: ByteArray? = null
        var sector = 16L
        while (sector < 16 + 64 && (sector + 1) * SECTOR <= source.length) {
            val d = source.bytes(sector * SECTOR, SECTOR)
            if (String(d, 1, 5, Charsets.ISO_8859_1) != "CD001") break
            when (d.u8(0)) {
                1 -> if (primary == null) primary = d
                // Joliet: conjunto de caracteres UCS-2 ("%/@", "%/C" ou "%/E").
                2 -> if (d.u8(88) == 0x25 && d.u8(89) == 0x2F && d.u8(90) in intArrayOf(0x40, 0x43, 0x45)) supplementary = d
                255 -> break
            }
            sector++
        }
        val volume = primary ?: supplementary ?: return null
        val root = rootOf(volume)
        rockRidge = detectRockRidge(root)
        if (!rockRidge && supplementary != null) {
            joliet = true
            walk(rootOf(supplementary), "", 0, mutableSetOf())
        } else {
            walk(root, "", 0, mutableSetOf())
        }
        return out
    }

    private fun rootOf(volume: ByteArray): Record {
        blockSize = volume.u16(128).takeIf { it in 512..SECTOR && it and (it - 1) == 0 } ?: SECTOR
        return record(volume, 156) ?: throw CorruptArchiveException("Pasta raiz inválida na imagem")
    }

    private fun record(d: ByteArray, at: Int): Record? {
        val length = d.u8(at)
        if (length < 34 || at + length > d.size) return null
        val nameLength = d.u8(at + 32)
        if (33 + nameLength > length) return null
        val systemUse = at + 33 + nameLength + (if (nameLength % 2 == 0) 1 else 0)
        return Record(
            name = d.copyOfRange(at + 33, at + 33 + nameLength),
            // Os dados começam depois dos atributos estendidos, quando existem.
            block = d.u32(at + 2) + d.u8(at + 1),
            size = d.u32(at + 10),
            flags = d.u8(at + 25),
            modified = date(d, at + 18),
            systemUse = if (systemUse < at + length) d.copyOfRange(systemUse, at + length) else ByteArray(0),
        )
    }

    private fun records(directory: Record): List<Record> {
        if (directory.size > MAX_DIRECTORY) throw CorruptArchiveException("Pasta grande demais na imagem")
        val d = source.bytes(directory.block * blockSize, directory.size.toInt())
        val list = mutableListOf<Record>()
        var at = 0
        while (at < d.size) {
            val length = d.u8(at)
            if (length == 0) {
                // Um registro nunca cruza setores: o resto deste é enchimento.
                at = (at / SECTOR + 1) * SECTOR
                continue
            }
            list += record(d, at) ?: throw CorruptArchiveException("Registro de pasta inválido na imagem")
            at += length
        }
        return list
    }

    private fun detectRockRidge(root: Record): Boolean = runCatching {
        val self = records(root).first().systemUse
        // Campo "SP": marca que há extensões e quantos bytes pular nos demais registros.
        if (self.size >= 7 && self[0] == 'S'.code.toByte() && self[1] == 'P'.code.toByte() && self.u8(4) == 0xBE && self.u8(5) == 0xEF) {
            suspSkip = self.u8(6)
            true
        } else {
            false
        }
    }.getOrDefault(false)

    private fun rockRidge(record: Record): RockRidge {
        val r = RockRidge()
        val name = StringBuilder()
        var area = record.systemUse
        var at = suspSkip.coerceAtMost(area.size)
        var continuations = 0
        while (true) {
            var next: ByteArray? = null
            while (at + 4 <= area.size) {
                val length = area.u8(at + 2)
                if (length < 4 || at + length > area.size) break
                when (String(area, at, 2, Charsets.ISO_8859_1)) {
                    "NM" -> if (length > 5 && area.u8(at + 4) and 0x06 == 0) name.append(String(area, at + 5, length - 5, Charsets.UTF_8))
                    "SL" -> r.link = true
                    "PX" -> if (length >= 8 && area.u32(at + 4).toInt() and 0xF000 !in setOf(0x4000, 0x8000)) r.link = true
                    "CL" -> if (length >= 8) r.childBlock = area.u32(at + 4)
                    "RE" -> r.relocated = true
                    "ZF" -> if (length >= 16) r.zisofs = area.u32(at + 8)
                    "CE" -> if (length >= 28) {
                        val size = area.u32(at + 20)
                        if (size <= SECTOR) next = source.bytes(area.u32(at + 4) * blockSize + area.u32(at + 12), size.toInt())
                    }
                    "ST" -> at = area.size
                }
                at += length
            }
            // Continuações em ciclo aparecem em imagens malformadas.
            area = next ?: break
            if (++continuations > 32) break
            at = 0
        }
        if (name.isNotEmpty()) r.name = name.toString()
        return r
    }

    private fun walk(directory: Record, prefix: String, depth: Int, open: MutableSet<Long>) {
        if (depth > MAX_DEPTH || !open.add(directory.block)) throw CorruptArchiveException("Pastas em ciclo na imagem")
        var extents = mutableListOf<Extent>()
        for (r in records(directory)) {
            if (r.isSelfOrParent || r.isAssociated) continue
            val rr = if (rockRidge) rockRidge(r) else null
            // Pasta movida pelo limite de profundidade: aparece no lugar original, pelo "CL".
            if (rr?.relocated == true) continue
            val path = prefix + (rr?.name ?: plainName(r)).replace('/', '_')
            if (out.size >= MAX_ENTRIES) throw CorruptArchiveException("Itens demais na imagem")
            val moved = rr?.childBlock
            if (r.isDirectory || moved != null) {
                out += DiscEntry(path, true, 0, r.modified, false, emptyList())
                val target = if (moved != null) selfOf(moved) else r
                walk(target, "$path/", depth + 1, open)
                continue
            }
            extents += Extent(r.block * blockSize, r.size)
            // Arquivos com mais de 4 GB ocupam vários registros seguidos.
            if (r.continues) continue
            val link = rr?.link == true
            val size = rr?.zisofs ?: extents.sumOf { it.length }
            out += DiscEntry(path, false, if (link) 0 else size, r.modified, link, extents, zisofs = rr?.zisofs != null)
            extents = mutableListOf()
        }
        open.remove(directory.block)
    }

    /** O registro "." de uma pasta informa o tamanho dela. */
    private fun selfOf(block: Long): Record =
        record(source.bytes(block * blockSize, SECTOR), 0) ?: throw CorruptArchiveException("Pasta inválida na imagem")

    private fun plainName(r: Record): String {
        val raw = if (joliet) String(r.name, Charsets.UTF_16BE) else String(r.name, Charsets.ISO_8859_1)
        // "ARQUIVO.TXT;1": o número da versão não faz parte do nome.
        val name = raw.replace(VERSION, "")
        return if (joliet) name else name.trimEnd('.')
    }

    private fun date(d: ByteArray, at: Int): Long? {
        if (d.u8(at + 1) == 0) return null
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).run {
            clear()
            set(1900 + d.u8(at), d.u8(at + 1) - 1, d.u8(at + 2), d.u8(at + 3), d.u8(at + 4), d.u8(at + 5))
            // Deslocamento do fuso em quartos de hora.
            timeInMillis - d[at + 6] * 15L * 60_000
        }.takeIf { it > 0 }
    }

    private companion object {
        const val SECTOR = 2048
        val VERSION = Regex(";\\d*$")
    }
}
