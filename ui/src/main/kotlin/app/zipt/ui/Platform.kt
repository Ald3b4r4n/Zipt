package app.zipt.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import app.zipt.core.ReleaseAsset
import app.zipt.core.ReleaseInfo
import app.zipt.core.SourceItem
import java.io.File

/**
 * Arquivo compactado escolhido pelo usuário, já acessível como [File] local
 * (no Android, uma cópia em cache quando o original não é legível diretamente).
 */
class PickedArchive(
    val file: File,
    val displayName: String,
    /** Pasta do original, quando conhecida e gravável (para "salvar ao lado"). */
    val sourceDir: String?,
    /** Cópia temporária que deve ser apagada ao fechar. */
    val temporary: Boolean = false,
)

/** Raiz escolhida para compactar (arquivo ou pasta). */
interface CompressInput {
    val name: String
    val isDirectory: Boolean
    /** Tamanho conhecido (arquivos) ou -1 (pastas, até expandir). */
    val size: Long
    /** Pasta onde o item está, quando é um caminho real. */
    val parentDir: String?

    /** Itens com caminhos começando em [rootName]. Executado fora da thread de interface. */
    fun expand(rootName: String): List<SourceItem>
}

/** Recursos que dependem do sistema (seletores, pastas, atualização). */
interface Platform {
    val appVersion: String
    val isDesktop: Boolean

    suspend fun pickArchives(): List<PickedArchive>
    suspend fun pickFiles(): List<CompressInput>
    suspend fun pickFolder(): CompressInput?
    suspend fun pickOutputDir(initial: String): String?
    fun openFolder(path: String)
    fun shareFile(path: String) {}
    val canShare: Boolean get() = false

    /** Tarefa longa começou/terminou (no Android mantém um serviço em primeiro plano). */
    fun onJobStarted(title: String) {}
    fun onJobProgress(title: String, fraction: Float?) {}
    fun onJobFinished(title: String, message: String, success: Boolean) {}

    fun takeCrashReport(): String? = null
    fun imageResource(name: String): ImageBitmap?

    // ---- Atualização automática pelo GitHub Releases
    val updateDir: File
    fun pickUpdateAsset(release: ReleaseInfo): ReleaseAsset?
    fun verifyUpdate(file: File) {}
    fun canInstallUpdates(): Boolean = true
    fun requestInstallPermission() {}
    fun installUpdate(file: File)

    /** Itens extras em Ajustes (ex.: menu de contexto do Windows). */
    @Composable
    fun ExtraSettings(state: AppState) {
    }
}
