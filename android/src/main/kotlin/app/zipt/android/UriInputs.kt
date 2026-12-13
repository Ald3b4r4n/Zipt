package app.zipt.android

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import app.zipt.core.SourceItem
import app.zipt.ui.CompressInput
import java.io.InputStream

/** Item vindo do seletor de documentos (content://). */
class UriSource(
    private val context: Context,
    private val uri: Uri,
    override val path: String,
    override val isDirectory: Boolean,
    override val size: Long,
    override val modified: Long,
) : SourceItem {
    override fun open(): InputStream =
        context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Não foi possível ler $path")
}

object UriInfo {
    /** Nome e tamanho de um documento; o tamanho cai para o descritor quando o provedor não informa. */
    fun query(context: Context, uri: Uri): Pair<String, Long> {
        var name: String? = null
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        if (size < 0) {
            size = runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L
        }
        return (name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "arquivo") to size
    }

    fun lastModified(context: Context, uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }.getOrNull() ?: System.currentTimeMillis()
}

class UriFileInput(private val context: Context, private val uri: Uri) : CompressInput {
    private val info = UriInfo.query(context, uri)
    override val name: String = info.first
    override val isDirectory = false
    override val size: Long = info.second
    override val parentDir: String? = null

    override fun expand(rootName: String): List<SourceItem> {
        // Sem tamanho confiável não dá para gravar o cabeçalho (TAR/ZIP sem compressão): mede lendo.
        val real = if (size >= 0) size else context.contentResolver.openInputStream(uri)?.use { s -> s.skip(Long.MAX_VALUE) } ?: 0L
        return listOf(UriSource(context, uri, rootName, false, real, UriInfo.lastModified(context, uri)))
    }
}

/** Pasta escolhida pelo seletor de árvore (OpenDocumentTree). */
class TreeInput(private val context: Context, private val treeUri: Uri) : CompressInput {
    private val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
    override val name: String = runCatching {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: rootDocId.substringAfterLast(':').substringAfterLast('/').ifBlank { "Pasta" }
    override val isDirectory = true
    override val size: Long = -1
    override val parentDir: String? = null

    override fun expand(rootName: String): List<SourceItem> {
        val out = mutableListOf<SourceItem>()
        fun walk(docId: String, rel: String) {
            out += UriSource(context, DocumentsContract.buildDocumentUriUsingTree(treeUri, docId), rel, true, 0, System.currentTimeMillis())
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
            val rows = mutableListOf<Array<Any?>>()
            context.contentResolver.query(children, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    rows += arrayOf(c.getString(0), c.getString(1), c.getString(2), if (c.isNull(3)) -1L else c.getLong(3), if (c.isNull(4)) 0L else c.getLong(4))
                }
            }
            rows.sortedBy { (it[1] as String?)?.lowercase() }.forEach { r ->
                val id = r[0] as String
                val childName = (r[1] as String?)?.replace('/', '_') ?: return@forEach
                if (r[2] == DocumentsContract.Document.MIME_TYPE_DIR) {
                    walk(id, "$rel/$childName")
                } else {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                    var size = r[3] as Long
                    if (size < 0) size = UriInfo.query(context, uri).second.coerceAtLeast(0)
                    out += UriSource(context, uri, "$rel/$childName", false, size, (r[4] as Long).takeIf { it > 0 } ?: System.currentTimeMillis())
                }
            }
        }
        walk(rootDocId, rootName)
        return out
    }
}
