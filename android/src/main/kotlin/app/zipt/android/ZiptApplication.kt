package app.zipt.android

import android.app.Application
import android.os.Environment
import app.zipt.core.CrashLog
import app.zipt.core.HistoryStore
import app.zipt.core.SettingsStore
import app.zipt.ui.AppState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * O estado do app vive aqui (não na Activity): uma extração continua mesmo que a
 * Activity seja recriada ou vá para segundo plano (com o WorkService segurando o processo).
 */
class ZiptApplication : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val crashFile: File get() = File(filesDir, "last-crash.txt")
    var activity: MainActivity? = null

    val defaultOutput: String by lazy {
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Zipt").absolutePath
    }

    val platform by lazy { AndroidPlatform(this) }
    val state: AppState by lazy {
        AppState(
            platform,
            SettingsStore(File(filesDir, "settings.properties"), defaultOutput),
            HistoryStore(File(filesDir, "history.tsv")),
            scope,
        )
    }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(crashFile, "Zipt ${BuildConfig.VERSION_NAME} · Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
        // Cópias de arquivos abertos em sessões anteriores.
        runCatching { File(cacheDir, "open").deleteRecursively() }
    }
}
