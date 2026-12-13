package app.zipt.core

import java.io.IOException

/** Item listado dentro de um arquivo compactado. [path] usa "/" e já está saneado. */
data class ArchiveEntry(
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val compressedSize: Long = -1,
    val modified: Long? = null,
    val encrypted: Boolean = false,
    /** Link simbólico ou outro item especial que não é extraído como arquivo. */
    val isLink: Boolean = false,
) {
    val name: String get() = path.substringAfterLast('/')
    val parent: String get() = path.substringBeforeLast('/', "")
}

/** Resumo de um arquivo aberto (listagem completa). */
data class ArchiveListing(
    val format: ArchiveFormat,
    val entries: List<ArchiveEntry>,
    val encrypted: Boolean,
) {
    val files: Int get() = entries.count { !it.isDirectory }
    val totalSize: Long get() = entries.filter { !it.isDirectory }.sumOf { it.size.coerceAtLeast(0) }
}

/** Controle de uma tarefa longa: progresso e cancelamento. */
open class JobControl {
    @Volatile var cancelled: Boolean = false
        private set

    @Volatile var done: Long = 0
        private set

    @Volatile var total: Long = 0

    @Volatile var current: String = ""

    fun cancel() {
        cancelled = true
    }

    fun checkCancelled() {
        if (cancelled) throw CancelledException()
    }

    fun advance(bytes: Long) {
        done += bytes
    }

    val fraction: Float? get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
}

open class ArchiveException(message: String, cause: Throwable? = null) : IOException(message, cause)

class CancelledException : ArchiveException("Operação cancelada")

/** O arquivo está protegido e nenhuma senha foi informada. */
class PasswordRequiredException : ArchiveException("Este arquivo é protegido por senha")

/** A senha informada não confere (ou os dados estão corrompidos). */
class WrongPasswordException(cause: Throwable? = null) : ArchiveException("Senha incorreta", cause)

class UnsupportedArchiveException(message: String) : ArchiveException(message)

class CorruptArchiveException(message: String, cause: Throwable? = null) : ArchiveException(message, cause)
