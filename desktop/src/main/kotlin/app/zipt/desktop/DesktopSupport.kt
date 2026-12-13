package app.zipt.desktop

import java.io.File
import java.io.PrintWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

object Paths {
    private val os = System.getProperty("os.name").lowercase()
    val isWindows = "windows" in os
    val isMac = "mac" in os
    private val home = File(System.getProperty("user.home"))

    val dataDir: File by lazy {
        val dir = when {
            isWindows -> File(System.getenv("APPDATA") ?: home.path, "Zipt")
            isMac -> File(home, "Library/Application Support/Zipt")
            else -> File(System.getenv("XDG_DATA_HOME") ?: File(home, ".local/share").path, "zipt")
        }
        dir.apply { mkdirs() }
    }

    val defaultOutput: String by lazy {
        val docs = File(home, "Documents").takeIf { it.isDirectory } ?: home
        File(docs, "Zipt").absolutePath
    }

    /** Executável instalado (jpackage), ou null quando roda pelo Gradle/portátil sem launcher. */
    val appExe: String? get() = System.getProperty("jpackage.app-path")?.takeIf { it.endsWith(".exe", true) && File(it).isFile }
}

/**
 * Garante uma única instância: a primeira abre um socket local; as seguintes
 * enviam seus argumentos (arquivos) para ela e encerram.
 */
class SingleInstance(private val port: Int = 47_517) {
    private var server: ServerSocket? = null

    fun acquire(args: List<String>): Boolean {
        return try {
            server = ServerSocket(port, 10, InetAddress.getLoopbackAddress())
            true
        } catch (_: Exception) {
            runCatching {
                Socket(InetAddress.getLoopbackAddress(), port).use { s ->
                    PrintWriter(s.getOutputStream().bufferedWriter(Charsets.UTF_8), true).use { w ->
                        w.println("ZIPT")
                        if (args.isEmpty()) w.println("--show") else args.forEach { w.println(it) }
                    }
                }
            }
            false
        }
    }

    fun listen(onMessage: (List<String>) -> Unit) {
        val s = server ?: return
        thread(isDaemon = true, name = "zipt-instance") {
            while (!s.isClosed) {
                runCatching {
                    s.accept().use { client ->
                        val lines = client.getInputStream().bufferedReader(Charsets.UTF_8).readLines()
                        if (lines.firstOrNull() == "ZIPT") onMessage(lines.drop(1).filter { it.isNotBlank() })
                    }
                }
            }
        }
    }

    fun release() = runCatching { server?.close() }
}

/**
 * Itens do menu de contexto do Explorador (usuário atual, sem admin):
 * "Compactar com Zipt" em arquivos e pastas; "Extrair aqui" e "Abrir com Zipt" nos compactados.
 */
object ExplorerMenu {
    private const val CLASSES = "HKCU\\Software\\Classes"
    private val archiveExts = listOf("zip", "7z", "rar", "tar", "gz", "tgz", "cab", "bz2", "xz")

    fun isRegistered(): Boolean = runCatching {
        ProcessBuilder("reg", "query", "$CLASSES\\*\\shell\\ZiptCompress").redirectErrorStream(true).start().waitFor() == 0
    }.getOrDefault(false)

    fun register(): Result<Unit> = runCatching {
        val exe = Paths.appExe ?: error("Disponível apenas na versão instalada")
        for (base in listOf("$CLASSES\\*\\shell\\ZiptCompress", "$CLASSES\\Directory\\shell\\ZiptCompress")) {
            reg("add", base, "/ve", "/d", "Compactar com Zipt", "/f")
            reg("add", base, "/v", "Icon", "/d", "\"$exe\",0", "/f")
            reg("add", "$base\\command", "/ve", "/d", "\"$exe\" --compress \"%1\"", "/f")
        }
        for (ext in archiveExts) {
            val base = "$CLASSES\\SystemFileAssociations\\.$ext\\shell"
            reg("add", "$base\\ZiptExtractHere", "/ve", "/d", "Extrair aqui com Zipt", "/f")
            reg("add", "$base\\ZiptExtractHere", "/v", "Icon", "/d", "\"$exe\",0", "/f")
            reg("add", "$base\\ZiptExtractHere\\command", "/ve", "/d", "\"$exe\" --extract-here \"%1\"", "/f")
            reg("add", "$base\\ZiptOpen", "/ve", "/d", "Abrir com Zipt", "/f")
            reg("add", "$base\\ZiptOpen", "/v", "Icon", "/d", "\"$exe\",0", "/f")
            reg("add", "$base\\ZiptOpen\\command", "/ve", "/d", "\"$exe\" \"%1\"", "/f")
        }
    }

    fun unregister(): Result<Unit> = runCatching {
        val keys = listOf("$CLASSES\\*\\shell\\ZiptCompress", "$CLASSES\\Directory\\shell\\ZiptCompress") +
            archiveExts.flatMap { listOf("$CLASSES\\SystemFileAssociations\\.$it\\shell\\ZiptExtractHere", "$CLASSES\\SystemFileAssociations\\.$it\\shell\\ZiptOpen") }
        keys.forEach { runCatching { reg("delete", it, "/f") } }
    }

    private fun reg(vararg args: String) {
        val p = ProcessBuilder(listOf("reg") + args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (p.waitFor() != 0) error(out.trim())
    }
}
