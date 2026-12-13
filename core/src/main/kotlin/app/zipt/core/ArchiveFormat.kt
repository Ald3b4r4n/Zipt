package app.zipt.core

import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** Formatos suportados. [extension] é a extensão sugerida ao criar. */
enum class ArchiveFormat(
    val label: String,
    val extension: String,
    val canCreate: Boolean,
    /** Aceita vários arquivos/pastas (os formatos de fluxo único só comprimem um arquivo). */
    val multiFile: Boolean = true,
    val supportsPassword: Boolean = false,
) {
    ZIP("ZIP", "zip", canCreate = true, supportsPassword = true),
    SEVEN_Z("7Z", "7z", canCreate = true),
    RAR("RAR", "rar", canCreate = false),
    TAR("TAR", "tar", canCreate = true),
    TAR_GZ("TAR.GZ", "tar.gz", canCreate = true),
    TGZ("TGZ", "tgz", canCreate = true),
    GZ("GZ", "gz", canCreate = true, multiFile = false),
    CAB("CAB", "cab", canCreate = true),
    TAR_BZ2("TAR.BZ2", "tar.bz2", canCreate = true),
    TAR_XZ("TAR.XZ", "tar.xz", canCreate = true),
    BZ2("BZ2", "bz2", canCreate = false, multiFile = false),
    XZ("XZ", "xz", canCreate = false, multiFile = false),
    ;

    companion object {
        /** Formatos oferecidos na tela de compactação, na ordem de exibição. */
        val creatable: List<ArchiveFormat> = entries.filter { it.canCreate }

        /** Extensões reconhecidas para abrir (seletores de arquivo e associação). */
        val openableExtensions = listOf(
            "zip", "7z", "rar", "tar", "gz", "tgz", "cab", "bz2", "tbz2", "tbz", "xz", "txz", "jar", "apk",
        )

        /** Pelo nome: o sufixo composto mais longo vence ("x.tar.gz" é TAR_GZ, não GZ). */
        fun fromName(name: String): ArchiveFormat? {
            val n = name.lowercase()
            return when {
                n.endsWith(".tar.gz") -> TAR_GZ
                n.endsWith(".tgz") -> TGZ
                n.endsWith(".tar.bz2") || n.endsWith(".tbz2") || n.endsWith(".tbz") -> TAR_BZ2
                n.endsWith(".tar.xz") || n.endsWith(".txz") -> TAR_XZ
                n.endsWith(".zip") || n.endsWith(".jar") || n.endsWith(".apk") -> ZIP
                n.endsWith(".7z") -> SEVEN_Z
                n.endsWith(".rar") || Regex(".*\\.r\\d\\d$").matches(n) -> RAR
                n.endsWith(".tar") -> TAR
                n.endsWith(".gz") -> GZ
                n.endsWith(".cab") -> CAB
                n.endsWith(".bz2") -> BZ2
                n.endsWith(".xz") -> XZ
                else -> null
            }
        }

        /** Detecta pelo conteúdo (assinatura); o nome só desempata. */
        fun detect(file: File): ArchiveFormat? {
            val head = ByteArray(512)
            val n = file.inputStream().use { readFully(it, head) }
            val byName = fromName(file.name)
            fun at(offset: Int, vararg bytes: Int) =
                n >= offset + bytes.size && bytes.indices.all { head[offset + it] == bytes[it].toByte() }
            return when {
                at(0, 0x50, 0x4B, 0x03, 0x04) || at(0, 0x50, 0x4B, 0x05, 0x06) || at(0, 0x50, 0x4B, 0x07, 0x08) -> ZIP
                at(0, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> SEVEN_Z
                at(0, 0x52, 0x61, 0x72, 0x21, 0x1A, 0x07) -> RAR
                at(0, 0x4D, 0x53, 0x43, 0x46) -> CAB
                at(0, 0x1F, 0x8B) -> if (byName == TGZ) TGZ else if (gzipHoldsTar(file)) TAR_GZ else GZ
                at(0, 0x42, 0x5A, 0x68) -> if (byName == TAR_BZ2) TAR_BZ2 else BZ2
                at(0, 0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> if (byName == TAR_XZ) TAR_XZ else XZ
                at(257, 0x75, 0x73, 0x74, 0x61, 0x72) -> TAR
                byName == TAR -> TAR
                // Executáveis autoextraíveis e afins: confia na extensão.
                else -> byName?.takeIf { it == ZIP || it == RAR || it == SEVEN_Z }
            }
        }

        private fun gzipHoldsTar(file: File): Boolean = runCatching {
            GZIPInputStream(file.inputStream().buffered()).use { gz ->
                val head = ByteArray(512)
                readFully(gz, head) >= 262 && String(head, 257, 5, Charsets.ISO_8859_1) == "ustar"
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
