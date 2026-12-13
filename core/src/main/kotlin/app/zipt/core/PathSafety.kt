package app.zipt.core

import java.io.File

/**
 * Normaliza nomes vindos de arquivos compactados: sem barras invertidas, sem raiz,
 * sem "..", sem caracteres proibidos no Windows. Impede "zip slip".
 */
object PathSafety {
    private val forbidden = Regex("[<>:\"|?*\\u0000-\\u001F]")
    private val reserved = setOf(
        "con", "prn", "aux", "nul",
        "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
        "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9",
    )

    fun sanitize(raw: String): String {
        val parts = raw.replace('\\', '/').split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .mapIndexed { i, part ->
                var p = part
                // "C:" no início vira só "C".
                if (i == 0 && p.length == 2 && p[1] == ':') p = p.substring(0, 1)
                p = forbidden.replace(p, "_").trimEnd('.', ' ')
                if (p.isEmpty()) p = "_"
                if (p.substringBefore('.').lowercase() in reserved) p = "_$p"
                p
            }
        return parts.joinToString("/")
    }

    /** Arquivo de destino dentro de [root]; lança erro se escaparia da pasta. */
    fun resolve(root: File, safePath: String): File {
        val target = File(root, safePath)
        val rootPath = root.canonicalPath
        val targetPath = target.canonicalPath
        if (targetPath != rootPath && !targetPath.startsWith(rootPath + File.separator)) {
            throw ArchiveException("Caminho inseguro no arquivo: $safePath")
        }
        return target
    }

    /** "nome", "nome (2)", "nome (3)"… o primeiro que não existe em [dir]. */
    fun uniqueChild(dir: File, name: String, isDirectory: Boolean): File {
        val first = File(dir, name)
        if (!first.exists()) return first
        val (base, ext) = if (isDirectory) name to "" else splitExtension(name)
        var i = 2
        while (true) {
            val candidate = File(dir, "$base ($i)$ext")
            if (!candidate.exists()) return candidate
            i++
        }
    }

    /** Separa a extensão, preservando sufixos compostos como ".tar.gz". */
    fun splitExtension(name: String): Pair<String, String> {
        val lower = name.lowercase()
        val compound = listOf(".tar.gz", ".tar.bz2", ".tar.xz").firstOrNull { lower.endsWith(it) }
        if (compound != null) return name.dropLast(compound.length) to name.takeLast(compound.length)
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
    }

    /** Nome do arquivo sem a extensão de arquivo compactado (e sem ".part1" de volumes). */
    fun archiveBaseName(name: String): String {
        var base = splitExtension(name).first
        base = base.replace(Regex("\\.part0*1$", RegexOption.IGNORE_CASE), "")
        return base.ifBlank { "arquivo" }
    }
}
