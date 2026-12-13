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

    internal fun regString(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    internal fun importReg(content: String) {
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

/**
 * Registra o Zipt como programa para os formatos suportados (usuário atual, sem admin):
 * aparece em "Abrir com" e em Configurações > Aplicativos padrão. O Windows não deixa um app
 * se tornar padrão sozinho: o usuário confirma em "Abrir com > Sempre" ou nos Apps padrão.
 */
object FileAssociations {
    private const val APP = "Zipt"
    private val types = linkedMapOf(
        "zip" to "Arquivo ZIP", "7z" to "Arquivo 7-Zip", "rar" to "Arquivo RAR",
        "tar" to "Arquivo TAR", "gz" to "Arquivo GZIP", "tgz" to "Arquivo TAR.GZ",
        "cab" to "Arquivo CAB", "bz2" to "Arquivo BZIP2", "xz" to "Arquivo XZ",
        "tbz2" to "Arquivo TAR.BZ2", "txz" to "Arquivo TAR.XZ",
    )

    private val marker get() = File(Paths.dataDir, "file-associations.txt")

    /** Registra na primeira execução e sempre que o caminho do .exe mudar (atualização, portátil movido). */
    fun ensureRegistered() {
        val exe = Paths.appExe ?: return
        if (runCatching { marker.readText().trim() }.getOrNull() == exe) return
        register(exe).onSuccess { runCatching { marker.writeText(exe) } }
    }

    fun register(exe: String): Result<Unit> = runCatching {
        val r = ExplorerMenu
        val icon = "\"$exe\",0"
        val open = "\"$exe\" \"%1\""
        val sb = StringBuilder("Windows Registry Editor Version 5.00\r\n\r\n")
        fun key(path: String, vararg values: Pair<String, String>) {
            sb.append("[HKEY_CURRENT_USER\\Software\\$path]\r\n")
            values.forEach { (name, value) -> sb.append(if (name == "@") "@" else r.regString(name)).append('=').append(r.regString(value)).append("\r\n") }
            sb.append("\r\n")
        }
        // Aplicativo em "Abrir com".
        key("Classes\\Applications\\Zipt.exe", "FriendlyAppName" to APP)
        key("Classes\\Applications\\Zipt.exe\\DefaultIcon", "@" to icon)
        key("Classes\\Applications\\Zipt.exe\\shell\\open\\command", "@" to open)
        key("Classes\\Applications\\Zipt.exe\\SupportedTypes", *types.keys.map { ".$it" to "" }.toTypedArray())
        // Um ProgID por formato, ligado à extensão por OpenWithProgids (não rouba o padrão atual).
        for ((ext, label) in types) {
            val progId = "Zipt.$ext"
            key("Classes\\$progId", "@" to "$label (Zipt)", "FriendlyTypeName" to label)
            key("Classes\\$progId\\DefaultIcon", "@" to icon)
            key("Classes\\$progId\\shell\\open", "FriendlyAppName" to APP)
            key("Classes\\$progId\\shell\\open\\command", "@" to open)
            key("Classes\\.$ext\\OpenWithProgids", progId to "")
        }
        // Capacidades: lista o Zipt em Configurações > Aplicativos > Aplicativos padrão.
        key(
            "Zipt\\Capabilities",
            "ApplicationName" to APP,
            "ApplicationDescription" to "Compactador e descompactador de arquivos",
            "ApplicationIcon" to icon,
        )
        key("Zipt\\Capabilities\\FileAssociations", *types.keys.map { ".$it" to "Zipt.$it" }.toTypedArray())
        key("RegisteredApplications", APP to "Software\\Zipt\\Capabilities")
        r.importReg(sb.toString())
        notifyShell()
    }

    /** Abre a página do Zipt em Aplicativos padrão para o usuário escolher os formatos. */
    fun openDefaultAppsSettings() {
        val uri = "ms-settings:defaultapps?registeredAppUser=$APP"
        runCatching { ProcessBuilder("cmd", "/c", "start", "", uri).start() }
    }

    /** Pede ao Explorer para recarregar as associações (SHChangeNotify via ie4uinit). */
    private fun notifyShell() {
        runCatching { ProcessBuilder("ie4uinit.exe", "-show").start().waitFor() }
    }
}
