package app.zipt.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.zipt.core.ArchiveFormat
import app.zipt.core.Archives
import app.zipt.core.HistoryStore
import app.zipt.core.ActivityKind
import app.zipt.core.ActivityRecord
import app.zipt.core.SettingsStore
import app.zipt.core.Sources
import app.zipt.core.ThemeMode
import app.zipt.ui.AppState
import app.zipt.ui.Screen
import app.zipt.ui.ZiptApp
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat

/** Renderiza as telas principais em PNG (sem janela) para revisão visual. Uso: gradlew :desktop:screenshots */
fun main(args: Array<String>) {
    val out = File(args.firstOrNull() ?: "build/screenshots").apply { mkdirs() }
    val tmp = Files.createTempDirectory("zipt-shots").toFile()
    val src = File(tmp, "Fotos da viagem").apply { mkdirs() }
    File(src, "roteiro.txt").writeText("dia 1 ".repeat(5000))
    File(src, "praia/IMG_0001.jpg").apply { parentFile.mkdirs() }.writeBytes(ByteArray(180_000) { (it % 251).toByte() })
    File(src, "praia/IMG_0002.jpg").writeBytes(ByteArray(220_000) { (it % 13).toByte() })
    File(src, "videos/chegada.mp4").apply { parentFile.mkdirs() }.writeBytes(ByteArray(400_000) { (it % 7).toByte() })
    File(src, "musica.mp3").writeBytes(ByteArray(90_000))
    File(src, "relatorio.pdf").writeBytes(ByteArray(50_000))
    val zip = File(tmp, "Fotos da viagem.zip")
    Archives.compress(Sources.fromFiles(listOf(src)), zip, ArchiveFormat.ZIP)

    for (dark in listOf(false, true)) {
        val settings = SettingsStore(File(tmp, "s-$dark.properties"), "C:\\Users\\voce\\Documents\\Zipt")
        settings.update { it.copy(theme = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, autoCheckUpdates = false) }
        val history = HistoryStore(File(tmp, "h-$dark.tsv"))
        val now = System.currentTimeMillis()
        history.add(ActivityRecord(now - 3_600_000, ActivityKind.COMPRESS, "Projeto final.7z", "1,24 GB → 402 MB (67% menor)", tmp.path, true))
        history.add(ActivityRecord(now - 600_000, ActivityKind.EXTRACT, "drivers.rar", "214 arquivos extraídos · 88,1 MB", tmp.path, true))
        val platform = DesktopPlatform()
        val state = AppState(platform, settings, history, CoroutineScope(Dispatchers.Unconfined))
        state.crashReport = null

        fun shot(name: String, w: Int, h: Int) {
            val scene = ImageComposeScene(w, h, Density(1.25f)) { ZiptApp(state) }
            repeat(6) { scene.render(it * 400_000_000L) }
            val img = scene.render(3_000_000_000L)
            File(out, "$name-${if (dark) "escuro" else "claro"}.png").writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            scene.close()
        }
        state.screen = Screen.HOME
        shot("inicio-desktop", 1400, 900)
        shot("inicio-celular", 480, 1000)
        state.openArchive(pickedFromFile(zip))
        repeat(100) { if (state.archive == null) Thread.sleep(50) }
        shot("arquivo-desktop", 1400, 900)
        shot("arquivo-celular", 480, 1000)
        state.closeArchive()
        state.addCompressInputs(listOf(FileInput(src), FileInput(File(src, "relatorio.pdf"))))
        shot("compactar-desktop", 1400, 1000)
        shot("compactar-celular", 480, 1400)
        state.setFormat(ArchiveFormat.RAR)
        shot("compactar-rar-desktop", 1400, 1000)
        state.setFormat(ArchiveFormat.ZIP)
        state.screen = Screen.SETTINGS
        shot("ajustes-tablet", 900, 1900)
        state.screen = Screen.ABOUT
        shot("sobre-celular", 480, 1300)
    }
    tmp.deleteRecursively()
    println("Capturas em ${out.absolutePath}")
}
