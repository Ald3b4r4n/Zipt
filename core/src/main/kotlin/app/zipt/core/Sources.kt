package app.zipt.core

import java.io.File
import java.io.InputStream

/** Item a compactar: caminho relativo dentro do arquivo ("pasta/arq.txt") e o conteúdo. */
interface SourceItem {
    val path: String
    val isDirectory: Boolean
    val size: Long
    val modified: Long
    fun open(): InputStream
}

class FileSource(private val file: File, override val path: String) : SourceItem {
    override val isDirectory: Boolean get() = file.isDirectory
    override val size: Long get() = if (file.isDirectory) 0 else file.length()
    override val modified: Long get() = file.lastModified()
    override fun open(): InputStream = file.inputStream()
}

object Sources {
    /** Expande arquivos e pastas (recursivamente) em itens; cada raiz entra pelo próprio nome. */
    fun fromFiles(roots: List<File>, exclude: File? = null): List<SourceItem> {
        val out = mutableListOf<SourceItem>()
        val excludePath = exclude?.absoluteFile
        fun walk(f: File, rel: String) {
            if (excludePath != null && f.absoluteFile == excludePath) return
            if (f.isDirectory) {
                out += FileSource(f, rel)
                f.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { walk(it, "$rel/${it.name}") }
            } else if (f.isFile) {
                out += FileSource(f, rel)
            }
        }
        val used = mutableSetOf<String>()
        for (root in roots) {
            var name = root.name.ifBlank { root.absolutePath.trimEnd(':', '\\', '/').ifBlank { "raiz" } }
            // Duas raízes com o mesmo nome não podem colidir dentro do arquivo.
            var i = 2
            val base = name
            while (!used.add(name.lowercase())) name = "$base ($i)".also { i++ }
            walk(root, name)
        }
        return out
    }
}
