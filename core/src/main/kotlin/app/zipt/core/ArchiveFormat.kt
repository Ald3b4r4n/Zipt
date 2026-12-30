package app.zipt.core

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * Formatos suportados. É a única lista de extensões do projeto: seletores, menus do Explorador
 * e associações saem daqui (a DLL do menu e o manifesto do Android são conferidos nos testes).
 */
enum class ArchiveFormat(
    val label: String,
    /** Extensões reconhecidas, sem ponto; a primeira é a sugerida ao criar. */
    val suffixes: List<String>,
    val canCreate: Boolean = false,
    /** Aceita vários arquivos/pastas (os formatos de fluxo único só comprimem um arquivo). */
    val multiFile: Boolean = true,
    val supportsPassword: Boolean = false,
    /** Agrupa sem comprimir: o nível de compressão não se aplica. */
    val storeOnly: Boolean = false,
    /** Compressor usado sozinho ou em volta do TAR. */
    val codec: Codec? = null,
) {
    ZIP(
        "ZIP", listOf("zip", "zipx", "jar", "war", "ear", "apk", "apks", "apkm", "xapk", "aab", "ipa", "cbz"),
        canCreate = true, supportsPassword = true,
    ),
    SEVEN_Z("7Z", listOf("7z", "cb7"), canCreate = true),
    RAR("RAR", listOf("rar", "cbr"), canCreate = true, supportsPassword = true, storeOnly = true),
    TAR("TAR", listOf("tar", "cbt"), canCreate = true, storeOnly = true),
    TAR_GZ("TAR.GZ", listOf("tar.gz"), canCreate = true, codec = Codec.GZIP),
    TGZ("TGZ", listOf("tgz"), canCreate = true, codec = Codec.GZIP),
    GZ("GZ", listOf("gz"), canCreate = true, multiFile = false, codec = Codec.GZIP),
    CAB("CAB", listOf("cab"), canCreate = true),
    TAR_BZ2("TAR.BZ2", listOf("tar.bz2", "tbz2", "tbz"), canCreate = true, codec = Codec.BZIP2),
    TAR_XZ("TAR.XZ", listOf("tar.xz", "txz"), canCreate = true, codec = Codec.XZ),
    TAR_ZST("TAR.ZST", listOf("tar.zst", "tzst"), canCreate = true, codec = Codec.ZSTD),
    BZ2("BZ2", listOf("bz2"), canCreate = true, multiFile = false, codec = Codec.BZIP2),
    XZ("XZ", listOf("xz"), canCreate = true, multiFile = false, codec = Codec.XZ),
    ZST("ZST", listOf("zst"), canCreate = true, multiFile = false, codec = Codec.ZSTD),
    TAR_LZ4("TAR.LZ4", listOf("tar.lz4", "tlz4"), codec = Codec.LZ4),
    LZ4("LZ4", listOf("lz4"), multiFile = false, codec = Codec.LZ4),
    TAR_LZMA("TAR.LZMA", listOf("tar.lzma", "tlz"), codec = Codec.LZMA),
    LZMA("LZMA", listOf("lzma"), multiFile = false, codec = Codec.LZMA),
    TAR_LZ("TAR.LZ", listOf("tar.lz"), codec = Codec.LZIP),
    LZ("LZ", listOf("lz"), multiFile = false, codec = Codec.LZIP),
    TAR_Z("TAR.Z", listOf("tar.z", "taz"), codec = Codec.COMPRESS),
    Z("Z", listOf("z"), multiFile = false, codec = Codec.COMPRESS),
    LZH("LZH", listOf("lzh", "lha")),
    ISO("ISO", listOf("iso")),
    CPIO("CPIO", listOf("cpio")),
    AR("DEB/AR", listOf("deb", "ar")),
    ;

    val extension: String get() = suffixes.first()

    companion object {
        /** Formatos oferecidos na tela de compactação, na ordem de exibição. */
        val creatable: List<ArchiveFormat> = entries.filter { it.canCreate }

        private val bySuffix: List<Pair<String, ArchiveFormat>> =
            entries.flatMap { f -> f.suffixes.map { ".$it" to f } }.sortedByDescending { it.first.length }

        /** Extensões duplas (".tar.gz"), que contam como uma só ao separar o nome. */
        val compoundSuffixes: List<String> = bySuffix.map { it.first }.filter { it.count { c -> c == '.' } > 1 }

        /** Extensões que o Zipt oferece vincular no sistema (menus, "Abrir com" e Aplicativos padrão). */
        val associations: Map<String, String> = linkedMapOf(
            "zip" to "Arquivo ZIP", "7z" to "Arquivo 7-Zip", "rar" to "Arquivo RAR",
            "tar" to "Arquivo TAR", "gz" to "Arquivo GZIP", "tgz" to "Arquivo TAR.GZ",
            "cab" to "Arquivo CAB", "bz2" to "Arquivo BZIP2", "xz" to "Arquivo XZ",
            "tbz2" to "Arquivo TAR.BZ2", "tbz" to "Arquivo TAR.BZ2", "txz" to "Arquivo TAR.XZ",
            "zst" to "Arquivo Zstandard", "tzst" to "Arquivo TAR.ZST",
            "lz4" to "Arquivo LZ4", "lzma" to "Arquivo LZMA", "tlz" to "Arquivo TAR.LZMA", "lz" to "Arquivo LZIP",
            "z" to "Arquivo Z", "taz" to "Arquivo TAR.Z", "lzh" to "Arquivo LZH", "lha" to "Arquivo LHA",
            "iso" to "Imagem de disco ISO", "cpio" to "Arquivo CPIO", "deb" to "Pacote DEB",
            "zipx" to "Arquivo ZIPX", "jar" to "Arquivo JAR", "apk" to "Pacote APK",
            "cbz" to "Quadrinhos CBZ", "cbr" to "Quadrinhos CBR", "cb7" to "Quadrinhos CB7",
        )

        private val rarVolume = Regex(".*\\.r\\d\\d$")

        /** Pelo nome: o sufixo mais longo vence ("x.tar.gz" é TAR_GZ, não GZ). */
        fun fromName(name: String): ArchiveFormat? {
            val n = name.lowercase()
            return bySuffix.firstOrNull { n.endsWith(it.first) }?.second ?: RAR.takeIf { rarVolume.matches(n) }
        }

        /** Detecta pelo conteúdo (assinatura); o nome só desempata. */
        fun detect(file: File): ArchiveFormat? {
            val head = ByteArray(512)
            val n = file.inputStream().use { readFully(it, head) }
            val byName = fromName(file.name)
            fun at(offset: Int, vararg bytes: Int) =
                n >= offset + bytes.size && bytes.indices.all { head[offset + it] == bytes[it].toByte() }
            fun text(offset: Int, value: String) = at(offset, *value.map { it.code }.toIntArray())
            return when {
                at(0, 0x50, 0x4B, 0x03, 0x04) || at(0, 0x50, 0x4B, 0x05, 0x06) || at(0, 0x50, 0x4B, 0x07, 0x08) -> ZIP
                at(0, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> SEVEN_Z
                at(0, 0x52, 0x61, 0x72, 0x21, 0x1A, 0x07) -> RAR
                at(0, 0x4D, 0x53, 0x43, 0x46) -> CAB
                text(2, "-lh") && text(6, "-") || text(2, "-lz") && text(6, "-") -> LZH
                text(0, "!<arch>\n") -> AR
                text(0, "07070") || at(0, 0x71, 0xC7) || at(0, 0xC7, 0x71) -> CPIO
                text(257, "ustar") -> TAR
                else -> Codec.entries.firstOrNull { it.matches(head, n) }?.let { wrapping(it, byName, file) }
                    ?: ISO.takeIf { isDiscImage(file) }
                    // Sem assinatura na posição esperada: TAR antigo, LZMA, quadro extra no início de
                    // LZ4/ZST e autoextraíveis. Confia na extensão.
                    ?: byName?.takeIf { it in trustedByName }
            }
        }

        private val trustedByName = setOf(ZIP, RAR, SEVEN_Z, TAR, TAR_LZMA, LZMA, TAR_LZ4, LZ4, TAR_ZST, ZST)

        /** Um fluxo [codec] pode ser um arquivo só ou um TAR comprimido. */
        private fun wrapping(codec: Codec, byName: ArchiveFormat?, file: File): ArchiveFormat {
            if (byName?.codec == codec && byName.multiFile) return byName
            val tar = holdsTar(codec, file)
            return entries.first { it.codec == codec && it.multiFile == tar }
        }

        private fun holdsTar(codec: Codec, file: File): Boolean = runCatching {
            codec.decode(file.inputStream().buffered()).use { stream ->
                val head = ByteArray(512)
                readFully(stream, head) >= 262 && String(head, 257, 5, Charsets.ISO_8859_1) == "ustar"
            }
        }.getOrDefault(false)

        /** ISO 9660 ("CD001") ou UDF ("BEA01") no setor 16. */
        private fun isDiscImage(file: File): Boolean = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 32768 + 2048) return false
                raf.seek(32769)
                val id = ByteArray(5)
                raf.readFully(id)
                String(id, Charsets.ISO_8859_1) in setOf("CD001", "BEA01")
            }
        }.getOrDefault(false)

        internal fun readFully(input: InputStream, buf: ByteArray): Int {
            var total = 0
            while (total < buf.size) {
                val r = input.read(buf, total, buf.size - total)
                if (r < 0) break
                total += r
            }
            return total
        }
    }
}
