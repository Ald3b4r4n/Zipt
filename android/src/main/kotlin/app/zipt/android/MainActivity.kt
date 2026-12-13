package app.zipt.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import app.zipt.core.ArchiveFormat
import app.zipt.ui.ZiptApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val app get() = application as ZiptApplication
    private var pendingDocs: CompletableDeferred<List<Uri>?>? = null
    private var pendingTree: CompletableDeferred<Uri?>? = null

    private val docsPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        pendingDocs?.complete(uris.takeIf { it.isNotEmpty() })
    }
    private val treePicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        pendingTree?.complete(uri)
    }
    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    suspend fun pickDocuments(): List<Uri>? {
        val d = CompletableDeferred<List<Uri>?>()
        pendingDocs = d
        docsPicker.launch(arrayOf("*/*"))
        return d.await()
    }

    suspend fun pickTree(): Uri? {
        val d = CompletableDeferred<Uri?>()
        pendingTree = d
        treePicker.launch(null)
        return d.await()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        app.activity = this
        requestPermissionsIfNeeded()
        if (savedInstanceState == null) handleIntent(intent)

        onBackPressedDispatcher.addCallback(this) {
            if (!app.state.onBack()) {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        }
        setContent { ZiptApp(app.state) }
    }

    override fun onResume() {
        super.onResume()
        app.platform.setForeground(true)
    }

    override fun onPause() {
        super.onPause()
        app.platform.setForeground(false)
    }

    override fun onDestroy() {
        if (app.activity === this) app.activity = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Arquivo aberto por outro app (VIEW) ou compartilhado (SEND / SEND_MULTIPLE). */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(streamExtra(intent))
            Intent.ACTION_SEND_MULTIPLE -> streamListExtra(intent)
            else -> emptyList()
        }
        if (uris.isEmpty()) return
        val view = intent.action == Intent.ACTION_VIEW
        intent.action = null
        app.scope.launch {
            val single = uris.singleOrNull()
            val name = single?.let { withContext(Dispatchers.IO) { UriInfo.query(app, it).first } }
            if (single != null && (view || ArchiveFormat.fromName(name ?: "") != null)) {
                val picked = withContext(Dispatchers.IO) { runCatching { app.platform.materialize(listOf(single)) } }
                picked.onSuccess { it.firstOrNull()?.let(app.state::openArchive) }
                    .onFailure { app.state.message("Não foi possível abrir: ${it.message}", long = true) }
            } else {
                val inputs = withContext(Dispatchers.IO) { uris.map { UriFileInput(app, it) } }
                app.state.addCompressInputs(inputs)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun streamExtra(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streamListExtra(intent: Intent): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM))
            .orEmpty()

    private fun requestPermissionsIfNeeded() {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT <= 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) permissionRequest.launch(needed.toTypedArray())
    }
}
