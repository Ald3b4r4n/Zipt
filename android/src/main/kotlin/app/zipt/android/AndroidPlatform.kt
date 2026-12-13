package app.zipt.android

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.zipt.core.CrashLog
import app.zipt.core.PathSafety
import app.zipt.core.ReleaseAsset
import app.zipt.core.ReleaseInfo
import app.zipt.ui.AppState
import app.zipt.ui.CompressInput
import app.zipt.ui.PickedArchive
import app.zipt.ui.Platform
import app.zipt.ui.components.SectionTitle
import app.zipt.ui.components.SettingRow
import app.zipt.ui.components.ZiptCard
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidPlatform(private val app: ZiptApplication) : Platform {
    override val appVersion: String = BuildConfig.VERSION_NAME
    override val isDesktop = false
    override val canShare = true
    private var appInForeground = true

    fun setForeground(value: Boolean) {
        appInForeground = value
    }

    override suspend fun pickArchives(): List<PickedArchive> {
        val activity = app.activity ?: return emptyList()
        val uris = activity.pickDocuments() ?: return emptyList()
        return withContext(Dispatchers.IO) { materialize(uris) }
    }

    /**
     * Torna os documentos legíveis como arquivo: usa o caminho real quando dá; senão copia
     * todos para a mesma pasta temporária (volumes .partN.rar precisam ficar juntos).
     */
    fun materialize(uris: List<Uri>): List<PickedArchive> {
        val direct = uris.map { uri -> uri to realFile(uri)?.takeIf { it.isFile && it.canRead() } }
        if (direct.all { it.second != null }) {
            return direct.map { (_, f) -> PickedArchive(f!!, f.name, f.parentFile?.takeIf { it.canWrite() }?.absolutePath) }
        }
        val dir = File(app.cacheDir, "open/${System.currentTimeMillis()}").apply { mkdirs() }
        return uris.map { uri ->
            val (name, _) = UriInfo.query(app, uri)
            val target = File(dir, PathSafety.sanitize(name).replace('/', '_').ifBlank { "arquivo" })
            app.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it, 256 * 1024) } }
                ?: throw IOException("Não foi possível ler $name")
            PickedArchive(target, name, null, temporary = true)
        }
    }

    /** content://…externalstorage… ou downloads "raw:" → arquivo real. */
    private fun realFile(uri: Uri): File? = runCatching {
        if (uri.scheme == "file") return@runCatching uri.path?.let(::File)
        if (!DocumentsContract.isDocumentUri(app, uri)) return@runCatching null
        val docId = DocumentsContract.getDocumentId(uri)
        when (uri.authority) {
            "com.android.externalstorage.documents" -> {
                val (volume, rel) = docId.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                if (volume.equals("primary", true)) File(Environment.getExternalStorageDirectory(), rel) else null
            }
            "com.android.providers.downloads.documents" -> if (docId.startsWith("raw:")) File(docId.removePrefix("raw:")) else null
            else -> null
        }
    }.getOrNull()

    override suspend fun pickFiles(): List<CompressInput> {
        val activity = app.activity ?: return emptyList()
        val uris = activity.pickDocuments() ?: return emptyList()
        return withContext(Dispatchers.IO) { uris.map { UriFileInput(app, it) } }
    }

    override suspend fun pickFolder(): CompressInput? {
        val activity = app.activity ?: return null
        val tree = activity.pickTree() ?: return null
        return withContext(Dispatchers.IO) { TreeInput(app, tree) }
    }

    override suspend fun pickOutputDir(initial: String): String? {
        val activity = app.activity ?: return null
        val tree = activity.pickTree() ?: return null
        val path = treeUriToPath(tree)
        if (path == null) {
            app.state.message("Escolha uma pasta do armazenamento interno", long = true)
            return null
        }
        if (!canWriteAnywhere() && !path.startsWith(downloadsDir().absolutePath)) {
            app.state.message("Para salvar fora de Download, permita o acesso a todos os arquivos em Ajustes", long = true)
            return null
        }
        return path
    }

    override fun openFolder(path: String) {
        val f = File(path)
        val dir = if (f.isDirectory) f else f.parentFile ?: f
        val base = Environment.getExternalStorageDirectory().absolutePath
        val relative = dir.absolutePath.removePrefix(base).trimStart('/')
        val docUri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$relative")
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { app.startActivity(intent) }.onFailure {
            app.state.message("Salvo em ${dir.absolutePath}", long = true)
        }
    }

    override fun shareFile(path: String) {
        runCatching {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", File(path))
            val send = Intent(Intent.ACTION_SEND)
                .setType("application/octet-stream")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            app.startActivity(Intent.createChooser(send, "Compartilhar").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { app.state.message("Não foi possível compartilhar: ${it.message}") }
    }

    override fun onJobStarted(title: String) = WorkService.start(app, title)
    override fun onJobProgress(title: String, fraction: Float?) = WorkService.progress(app, title, fraction)
    override fun onJobFinished(title: String, message: String, success: Boolean) =
        WorkService.finish(app, title, message, success, notify = !appInForeground)

    override fun takeCrashReport(): String? = CrashLog.take(app.crashFile)

    override fun imageResource(name: String): ImageBitmap? = runCatching {
        app.assets.open(name).use { BitmapFactory.decodeStream(it).asImageBitmap() }
    }.getOrNull()

    override val updateDir: File get() = File(app.cacheDir, "updates").apply { mkdirs() }

    override fun pickUpdateAsset(release: ReleaseInfo): ReleaseAsset? = release.asset { it.endsWith(".apk") }

    override fun verifyUpdate(file: File) = verifyApk(file)

    override fun canInstallUpdates(): Boolean = app.packageManager.canRequestPackageInstalls()

    override fun requestInstallPermission() {
        runCatching {
            app.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    override fun installUpdate(file: File) {
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        app.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    @Composable
    override fun ExtraSettings(state: AppState) {
        if (Build.VERSION.SDK_INT < 30) return
        var granted by remember { mutableStateOf(canWriteAnywhere()) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = canWriteAnywhere() }
        Column {
            SectionTitle("Armazenamento")
            ZiptCard(Modifier.fillMaxWidth()) {
                SettingRow(
                    "Acesso a todas as pastas",
                    if (granted) {
                        "Permitido: extrai e salva em qualquer pasta, sem copiar o arquivo antes."
                    } else {
                        "Sem esta permissão o Zipt salva dentro de Download."
                    },
                ) {
                    if (!granted) {
                        FilledTonalButton(onClick = {
                            runCatching {
                                app.startActivity(
                                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${app.packageName}"))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        }) { Text("Permitir") }
                    }
                }
            }
        }
    }

    /** O APK baixado precisa ser deste app e ter a mesma assinatura do instalado. */
    private fun verifyApk(apk: File) {
        val pm = app.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0
        val archive = pm.getPackageArchiveInfo(apk.path, flags)
            ?: run { apk.delete(); throw IOException("O arquivo baixado não é um APK válido") }
        if (archive.packageName != app.packageName) {
            apk.delete()
            throw IOException("O APK é de outro aplicativo")
        }
        val a = signatures(archive)
        val b = signatures(pm.getPackageInfo(app.packageName, flags))
        if (a.isNotEmpty() && b.isNotEmpty() && a != b) {
            apk.delete()
            throw IOException("Assinatura diferente da instalada: atualização recusada")
        }
    }

    private fun signatures(info: PackageInfo): Set<String> {
        if (Build.VERSION.SDK_INT < 28) return emptySet()
        val signing = info.signingInfo ?: return emptySet()
        val sigs = if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        return sigs.orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    private fun downloadsDir(): File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    fun canWriteAnywhere(): Boolean = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    /** content://…/tree/primary:Download/Zipt → /storage/emulated/0/Download/Zipt */
    private fun treeUriToPath(uri: Uri): String? {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
        val (volume, rel) = docId.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        if (!volume.equals("primary", true)) return null
        return File(Environment.getExternalStorageDirectory(), rel).absolutePath
    }
}
