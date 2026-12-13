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
        // Arquivo .reg em vez de "reg add": o Java não repassa corretamente ao reg.exe
        // argumentos que já contêm aspas, como "C:\...\Zipt.exe" --compress "%1".
        val icon = "\"$exe\",0"
        val sb = StringBuilder("Windows Registry Editor Version 5.00\r\n\r\n")
        fun key(path: String, title: String, command: String) {
            sb.append("[HKEY_CURRENT_USER\\Software\\Classes\\$path]\r\n")
            sb.append("@=${regString(title)}\r\n\"Icon\"=${regString(icon)}\r\n\r\n")
            sb.append("[HKEY_CURRENT_USER\\Software\\Classes\\$path\\command]\r\n")
            sb.append("@=${regString(command)}\r\n\r\n")
        }
        for (base in listOf("*", "Directory")) {
            key("$base\\shell\\ZiptCompress", "Compactar com Zipt", "\"$exe\" --compress \"%1\"")
        }
        for (ext in archiveExts) {
            key("SystemFileAssociations\\.$ext\\shell\\ZiptExtractHere", "Extrair aqui com Zipt", "\"$exe\" --extract-here \"%1\"")
            key("SystemFileAssociations\\.$ext\\shell\\ZiptOpen", "Abrir com Zipt", "\"$exe\" \"%1\"")
        }
        importReg(sb.toString())
        runCatching { createSendTo(exe) }
        runCatching { marker.writeText(exe) }
    }

    private fun regString(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun importReg(content: String) {
        val file = File.createTempFile("zipt-menu", ".reg")
        try {
            // UTF-16 LE com BOM: o formato que o reg.exe lê com acentos.
            file.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + content.toByteArray(Charsets.UTF_16LE))
            reg("import", file.absolutePath)
        } finally {
            file.delete()
        }
    }

    /** Atalho em "Enviar para": o Explorer passa todos os itens selecionados de uma vez. */
    private val sendToLink: File?
        get() = System.getenv("APPDATA")?.let { File(it, "Microsoft\\Windows\\SendTo\\Zipt (compactar).lnk") }

    private fun createSendTo(exe: String) {
        val link = sendToLink ?: return
        link.parentFile?.mkdirs()
        fun q(v: String) = "'" + v.replace("'", "''") + "'"
        val script = "\$s=(New-Object -ComObject WScript.Shell).CreateShortcut(${q(link.path)});" +
            "\$s.TargetPath=${q(exe)};\$s.Arguments='--compress';\$s.IconLocation=${q("$exe,0")};" +
            "\$s.Description='Compactar com Zipt';\$s.Save()"
        val p = ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", script).redirectErrorStream(true).start()
        p.inputStream.readAllBytes()
        p.waitFor()
    }

    private val marker get() = File(Paths.dataDir, "explorer-menu.txt")

    /**
     * Na primeira execução da versão instalada (e quando o caminho do .exe muda),
     * ativa o menu de contexto e o "Enviar para" sem precisar ir em Ajustes.
     * Se o usuário removeu os itens, respeita a escolha.
     */
    fun autoRegister() {
        val exe = Paths.appExe ?: return
        val state = runCatching { marker.readText().trim() }.getOrDefault("")
        if (state == "off" || state == exe) return
        register().onSuccess { runCatching { marker.writeText(exe) } }
    }

    fun unregister(): Result<Unit> = runCatching {
        runCatching { sendToLink?.delete() }
        runCatching { marker.writeText("off") }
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
