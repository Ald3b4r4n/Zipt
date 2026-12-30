package app.zipt.desktop

import app.zipt.core.ArchiveFormat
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
 * Submenu "Zipt" no menu de contexto clássico do Explorador (usuário atual, sem admin).
 * Nos compactados: abrir, extrair aqui, extrair em pasta, extrair para…, testar.
 * Em qualquer arquivo ou pasta: compactar com opções, direto em ZIP ou 7Z.
 */
object ExplorerMenu {
    private const val CLASSES = "HKCU\\Software\\Classes"
    private val archiveExts = ArchiveFormat.associations.keys.toList()

    fun isRegistered(): Boolean = runCatching {
        ProcessBuilder("reg", "query", "$CLASSES\\Directory\\shell\\Zipt").redirectErrorStream(true).start().waitFor() == 0
    }.getOrDefault(false)

    /** Chaves de versões anteriores e as atuais (relativas a HKCU\Software\Classes). */
    private fun allKeys(): List<String> =
        listOf("*\\shell\\ZiptCompress", "Directory\\shell\\ZiptCompress", "*\\shell\\Zipt", "Directory\\shell\\Zipt") +
            archiveExts.flatMap { listOf("SystemFileAssociations\\.$it\\shell\\ZiptExtractHere", "SystemFileAssociations\\.$it\\shell\\ZiptOpen", "SystemFileAssociations\\.$it\\shell\\Zipt") }

    private class Item(val id: String, val label: String, val args: String, val separatorBefore: Boolean = false)

    fun register(): Result<Unit> = runCatching {
        val exe = Paths.appExe ?: error("Disponível apenas na versão instalada")
        // Arquivo .reg em vez de "reg add": o Java não repassa corretamente ao reg.exe
        // argumentos que já contêm aspas, como "C:\...\Zipt.exe" --compress "%1".
        val icon = "\"$exe\",0"
        val sb = StringBuilder("Windows Registry Editor Version 5.00\r\n\r\n")
        allKeys().forEach { sb.append("[-HKEY_CURRENT_USER\\Software\\Classes\\$it]\r\n\r\n") }

        fun menu(path: String, items: List<Item>, appliesTo: String? = null) {
            val root = "HKEY_CURRENT_USER\\Software\\Classes\\$path"
            sb.append("[$root]\r\n\"MUIVerb\"=${regString("Zipt")}\r\n\"Icon\"=${regString(icon)}\r\n\"SubCommands\"=\"\"\r\n")
            appliesTo?.let { sb.append("\"AppliesTo\"=${regString(it)}\r\n") }
            sb.append("\r\n")
            items.forEachIndexed { i, item ->
                val key = "$root\\shell\\%02d%s".format(i + 1, item.id)
                sb.append("[$key]\r\n\"MUIVerb\"=${regString(item.label)}\r\n")
                if (item.separatorBefore) sb.append("\"CommandFlags\"=dword:00000020\r\n")
                sb.append("\r\n[$key\\command]\r\n@=${regString("\"$exe\" ${item.args} \"%1\"".replace("  ", " "))}\r\n\r\n")
            }
        }

        val compressItems = listOf(
            Item("compress", "Compactar com Zipt…", "--compress"),
            Item("zip", "Compactar em ZIP", "--zip"),
            Item("7z", "Compactar em 7Z", "--7z"),
        )
        val archiveItems = listOf(
            Item("open", "Abrir com Zipt", ""),
            Item("here", "Extrair aqui", "--extract-here"),
            Item("folder", "Extrair em pasta com o mesmo nome", "--extract-folder"),
            Item("to", "Extrair para…", "--extract-to"),
            Item("test", "Testar integridade", "--test"),
            Item("compress", "Compactar com Zipt…", "--compress", separatorBefore = true),
        )
        // Nos compactados o submenu de extração substitui o genérico.
        val notArchive = archiveExts.joinToString(" OR ") { "System.FileExtension:=.$it" }.let { "NOT ($it)" }
        menu("*\\shell\\Zipt", compressItems, appliesTo = notArchive)
        menu("Directory\\shell\\Zipt", compressItems)
        archiveExts.forEach { menu("SystemFileAssociations\\.$it\\shell\\Zipt", archiveItems) }
        importReg(sb.toString())
        runCatching { createSendTo(exe) }
        runCatching { marker.writeText(MENU_VERSION + exe) }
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
        if (state == "off" || state == MENU_VERSION + exe) return
        register()
    }

    fun unregister(): Result<Unit> = runCatching {
        runCatching { sendToLink?.delete() }
        runCatching { marker.writeText("off") }
        importReg("Windows Registry Editor Version 5.00\r\n\r\n" + allKeys().joinToString("") { "[-HKEY_CURRENT_USER\\Software\\Classes\\$it]\r\n\r\n" })
    }

    private const val MENU_VERSION = "v3|"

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
    private val types = ArchiveFormat.associations

    /** Muda quando a lista de formatos cresce, para registrar de novo em quem já tinha o Zipt. */
    private const val VERSION = "v2|"

    private val marker get() = File(Paths.dataDir, "file-associations.txt")

    /** Registra na primeira execução e sempre que o caminho do .exe mudar (atualização, portátil movido). */
    fun ensureRegistered() {
        val exe = Paths.appExe ?: return
        if (runCatching { marker.readText().trim() }.getOrNull() == VERSION + exe) return
        register(exe).onSuccess { runCatching { marker.writeText(VERSION + exe) } }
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
            // Extensão sem nenhum programa: o duplo clique já abre o Zipt. As demais ficam como estão.
            if (!hasDefault(ext)) key("Classes\\.$ext", "@" to progId)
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

    /** Algum programa (ou o próprio Windows) já responde por .[ext]? */
    private fun hasDefault(ext: String): Boolean {
        val p = ProcessBuilder("reg", "query", "HKCR\\.$ext", "/ve").redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        // Sem valor o reg.exe responde "(valor não definido)", traduzido conforme o idioma do Windows.
        val value = Regex("REG_\\w+\\s+(.+)").find(out)?.groupValues?.get(1)?.trim().orEmpty()
        return value.isNotEmpty() && !value.startsWith("(")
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

/**
 * Item "Extrair com Zipt" / "Compactar com Zipt" no menu novo do Windows 11 (sem "Mostrar mais
 * opções"). O Windows só aceita ali apps com identidade de pacote: registramos um MSIX esparso
 * (só o manifesto, apontando para a pasta do Zipt) com a DLL winshell/ZiptShell.cpp.
 * O MSIX é assinado com certificado próprio; o Windows precisa confiar nele, o que pede
 * administrador uma única vez por computador.
 */
object Win11Menu {
    private const val PACKAGE = "Zipt.ExplorerMenu"
    private val resources: File? get() = System.getProperty("compose.application.resources.dir")?.let(::File)
    private val msix get() = resources?.let { File(it, "Zipt-ExplorerMenu.msix") }
    private val cer get() = resources?.let { File(it, "zipt-shell.cer") }
    private val marker get() = File(Paths.dataDir, "win11-menu.txt")

    /** Pasta do Zipt.exe, que é a "ExternalLocation" do pacote. */
    private val appRoot: File? get() = Paths.appExe?.let { File(it).parentFile }

    val isWindows11: Boolean by lazy {
        Paths.isWindows && runCatching {
            val p = ProcessBuilder("reg", "query", "HKLM\\SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion", "/v", "CurrentBuildNumber")
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            Regex("REG_SZ\\s+(\\d+)").find(out)!!.groupValues[1].toInt() >= 22000
        }.getOrDefault(false)
    }

    val available: Boolean get() = isWindows11 && appRoot != null && msix?.isFile == true && cer?.isFile == true

    private val thumbprint: String? by lazy {
        cer?.takeIf { it.isFile }?.let { f ->
            java.security.MessageDigest.getInstance("SHA-1").digest(f.readBytes()).joinToString("") { "%02X".format(it) }
        }
    }

    private fun q(v: String) = "'" + v.replace("'", "''") + "'"

    private fun powershell(script: String): Pair<Int, String> {
        val p = ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", script)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
        return p.waitFor() to out.trim()
    }

    fun isInstalled(): Boolean =
        powershell("if (Get-AppxPackage -Name $PACKAGE) { 'sim' }").second.contains("sim")

    // O dllhost que hospeda o menu fica aberto depois do primeiro uso e prende a remoção do pacote
    // até ser encerrado. O CLSID (o mesmo do AppxManifest) garante que é só o do Zipt.
    private const val CLSID = "875F8822-2535-4AFD-BF65-45778F8CA527"
    private const val STOP_HOST =
        "Get-CimInstance Win32_Process -Filter 'Name=''dllhost.exe''' | Where-Object { \$_.CommandLine -like '*$CLSID*' } | " +
            "ForEach-Object { Stop-Process -Id \$_.ProcessId -Force -ErrorAction SilentlyContinue }; "

    // Reinstalar/atualizar o Zipt recria a pasta e o pacote perde o acesso a ela (E_ACCESSDENIED):
    // por isso remove e registra de novo, em vez de só atualizar.
    private fun addPackageScript(): String =
        STOP_HOST + "Get-AppxPackage -Name $PACKAGE | Remove-AppxPackage -ErrorAction SilentlyContinue; " +
            "Add-AppxPackage -Path ${q(msix!!.path)} -ExternalLocation ${q(appRoot!!.path)} -ForceUpdateFromAnyVersion -ErrorAction Stop"

    /** Muda a cada instalação (versão, pasta e data do Zipt.exe). */
    private fun stamp() = "${BuildInfo.VERSION}|${appRoot?.path}|${Paths.appExe?.let { File(it).lastModified() }}"

    /**
     * Confia no certificado (UAC, só se ainda não confiar) e registra o pacote.
     * Bloqueia até terminar: chame fora da thread da interface.
     */
    fun enable(): Result<Unit> = runCatching {
        check(available) { "Disponível na versão instalada do Zipt no Windows 11." }
        val store = "Cert:\\LocalMachine\\TrustedPeople\\$thumbprint"
        val importCmd = "Import-Certificate -FilePath ${q(cer!!.path)} -CertStoreLocation Cert:\\LocalMachine\\TrustedPeople"
        val script = buildString {
            append("\$ErrorActionPreference='Stop';")
            append("if (-not (Test-Path ${q(store)})) {")
            append(" try { Start-Process powershell -Verb RunAs -Wait -WindowStyle Hidden -ArgumentList '-NoProfile','-Command',${q(importCmd)} } catch { };")
            append(" if (-not (Test-Path ${q(store)})) { Write-Output 'CERT_NEGADO'; exit 2 } };")
            append(addPackageScript())
        }
        val (code, out) = powershell(script)
        when {
            "CERT_NEGADO" in out -> error("É preciso permitir (administrador) para o Windows confiar no Zipt.")
            code != 0 -> error(out.lines().firstOrNull { it.isNotBlank() } ?: "código $code")
        }
        marker.writeText(stamp())
    }

    fun disable(): Result<Unit> = runCatching {
        powershell(STOP_HOST + "Get-AppxPackage -Name $PACKAGE | Remove-AppxPackage")
        marker.delete()
    }

    /** Depois de uma atualização (ou de mover o portátil), registra a nova versão sem pedir nada. */
    fun refreshIfEnabled() {
        if (!available || !marker.isFile) return
        if (runCatching { marker.readText() }.getOrNull() == stamp()) return
        val (code, _) = powershell(addPackageScript())
        if (code == 0) marker.writeText(stamp())
    }
}
