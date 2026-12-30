package app.zipt.core.rar

import app.zipt.core.ArchiveException
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Grava arquivos RAR 5.0 seguindo a especificação pública do contêiner
 * (https://www.rarlab.com/technote.htm). Os dados entram com o método 0, sem compressão: o
 * algoritmo de compressão do RAR é proprietário e a licença do UnRAR proíbe recriá-lo.
 *
 * Com senha, dados e cabeçalhos são cifrados com AES-256: sem ela nem os nomes aparecem.
 */
internal class Rar5Writer(file: File, password: String?) : Closeable {
    private val out = RandomAccessFile(file, "rw").apply { setLength(0) }
    private val crypt = password?.takeIf { it.isNotEmpty() }?.let(::Rar5Encryption)

    init {
        out.write(SIGNATURE)
        if (crypt != null) {
            out.write(block(TYPE_ENCRYPTION) { write(crypt.headerFields()) })
        }
        writeHeader(block(TYPE_MAIN) { vint(0) })
    }

    fun addDirectory(path: String, modified: Long) =
        writeHeader(fileHeader(path.trimEnd('/'), modified, directory = true, size = 0, packed = 0, crc = 0, iv = null))

    /** Grava um arquivo; [content] recebe o destino dos dados. O tamanho e o CRC são medidos na escrita. */
    fun addFile(path: String, modified: Long, content: (OutputStream) -> Unit) {
        val iv = crypt?.randomIv()
        // O cabeçalho vem antes dos dados, mas depende deles: reserva o espaço (os campos de
        // tamanho têm largura fixa) e volta para preencher no fim.
        val headerAt = out.filePointer
        val reserved = encoded(fileHeader(path, modified, directory = false, size = 0, packed = 0, crc = 0, iv = iv)).size
        out.write(ByteArray(reserved))
        val dataAt = out.filePointer
        val crc = CRC32()
        var size = 0L
        val cipher = iv?.let { crypt.cipher(it) }
        val sink = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) {
                crc.update(b, off, len)
                size += len
                if (cipher == null) out.write(b, off, len) else cipher.update(b, off, len)?.let(out::write)
            }
        }
        content(sink)
        if (cipher != null) {
            // AES-CBC trabalha em blocos de 16 bytes: completa com zeros.
            cipher.doFinal(ByteArray((-size and 15).toInt()))?.let(out::write)
        }
        val end = out.filePointer
        val header = encoded(fileHeader(path, modified, directory = false, size = size, packed = end - dataAt, crc = crc.value, iv = iv))
        check(header.size == reserved) { "Cabeçalho RAR com tamanho inesperado" }
        out.seek(headerAt)
        out.write(header)
        out.seek(end)
    }

    fun finish() = writeHeader(block(TYPE_END) { vint(0) })

    override fun close() = out.close()

    private fun fileHeader(path: String, modified: Long, directory: Boolean, size: Long, packed: Long, crc: Long, iv: ByteArray?): ByteArray {
        val name = path.toByteArray(Charsets.UTF_8)
        if (name.size > MAX_NAME) throw ArchiveException("Nome longo demais para o RAR: ${path.takeLast(60)}")
        val seconds = modified / 1000
        val hasTime = seconds in 1..0xFFFFFFFFL
        val extra = if (iv == null) null else crypt!!.fileRecord(iv)
        return block(TYPE_FILE, extra, dataSize = if (directory) null else packed) {
            vint((if (directory) FILE_DIRECTORY else FILE_CRC) or (if (hasTime) FILE_TIME else 0))
            vint(size, SIZE_WIDTH)
            vint(if (directory) 0x10 else 0x20) // atributos do Windows: pasta / arquivo
            if (hasTime) uint32(seconds)
            if (!directory) uint32(crc)
            vint(0) // algoritmo versão 0, método 0 (sem compressão), dicionário mínimo
            vint(0) // sistema: Windows
            vint(name.size.toLong())
            write(name)
        }
    }

    /** Monta um bloco: CRC-32, tamanho, tipo, flags e os campos específicos, com a área extra no fim. */
    private fun block(type: Long, extra: ByteArray? = null, dataSize: Long? = null, fields: ByteArrayOutputStream.() -> Unit): ByteArray {
        val body = ByteArrayOutputStream()
        body.vint(type)
        body.vint((if (extra != null) FLAG_EXTRA else 0) or (if (dataSize != null) FLAG_DATA else 0))
        extra?.let { body.vint(it.size.toLong()) }
        dataSize?.let { body.vint(it, SIZE_WIDTH) }
        body.fields()
        extra?.let(body::write)
        val sized = ByteArrayOutputStream()
        sized.vint(body.size().toLong())
        body.writeTo(sized)
        val bytes = sized.toByteArray()
        return ByteArrayOutputStream().apply {
            uint32(CRC32().apply { update(bytes) }.value)
            write(bytes)
        }.toByteArray()
    }

    /** Com senha, cada cabeçalho é precedido por um IV próprio e completado até 16 bytes. */
    private fun encoded(header: ByteArray): ByteArray {
        val c = crypt ?: return header
        val iv = c.randomIv()
        return iv + c.cipher(iv).doFinal(header.copyOf((header.size + 15) and 15.inv()))
    }

    private fun writeHeader(header: ByteArray) = out.write(encoded(header))

    private companion object {
        val SIGNATURE = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)
        const val TYPE_MAIN = 1L
        const val TYPE_FILE = 2L
        const val TYPE_ENCRYPTION = 4L
        const val TYPE_END = 5L
        const val FLAG_EXTRA = 1L
        const val FLAG_DATA = 2L
        const val FILE_DIRECTORY = 1L
        const val FILE_TIME = 2L
        const val FILE_CRC = 4L

        /** 9 grupos de 7 bits: qualquer tamanho até 2^63 cabe com largura constante. */
        const val SIZE_WIDTH = 9
        const val MAX_NAME = 4096
    }
}

/** Inteiro de tamanho variável (7 bits por byte); [width] completa com zeros até a largura pedida. */
private fun ByteArrayOutputStream.vint(value: Long, width: Int = 1) {
    var v = value
    var written = 0
    do {
        val low = (v and 0x7F).toInt()
        v = v ushr 7
        written++
        val more = v != 0L || written < width
        write(if (more) low or 0x80 else low)
    } while (more)
}

private fun ByteArrayOutputStream.uint32(value: Long) {
    for (i in 0 until 4) write((value ushr (8 * i)).toInt() and 0xFF)
}

/**
 * Chaves do RAR 5.0: PBKDF2-HMAC-SHA256 com 2^15 iterações dá a chave AES-256, e mais 32
 * iterações dão o valor que confere a senha sem precisar decifrar nada.
 */
internal class Rar5Encryption(password: String, private val salt: ByteArray = randomBytes(16)) {
    private val key: SecretKeySpec
    internal val check: ByteArray

    init {
        // Limite do próprio WinRAR: uma senha maior não poderia ser digitada nele.
        if (password.length > 127) throw ArchiveException("No RAR a senha pode ter no máximo 127 caracteres")
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(password.toByteArray(Charsets.UTF_8), "HmacSHA256")) }
        var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val acc = u.copyOf()
        fun rounds(n: Int) = repeat(n) {
            u = mac.doFinal(u)
            for (i in acc.indices) acc[i] = (acc[i].toInt() xor u[i].toInt()).toByte()
        }
        rounds((1 shl KDF_LOG2) - 1)
        key = SecretKeySpec(acc.copyOf(), "AES")
        rounds(32)
        check = ByteArray(8)
        for (i in acc.indices) check[i % 8] = (check[i % 8].toInt() xor acc[i].toInt()).toByte()
    }

    private fun checkValue() = check + MessageDigest.getInstance("SHA-256").digest(check).copyOf(4)

    fun randomIv(): ByteArray = randomBytes(16)

    fun cipher(iv: ByteArray): Cipher = Cipher.getInstance("AES/CBC/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(iv)) }

    /** Campos do cabeçalho de criptografia do arquivo (nomes ocultos). */
    fun headerFields(): ByteArray = ByteArrayOutputStream().apply {
        vint(0) // AES-256
        vint(1) // traz o valor de conferência da senha
        write(KDF_LOG2)
        write(salt)
        write(checkValue())
    }.toByteArray()

    /** Registro de criptografia de um arquivo, com o [iv] dos dados. */
    fun fileRecord(iv: ByteArray): ByteArray {
        val record = ByteArrayOutputStream().apply {
            vint(1) // tipo: criptografia
            vint(0)
            vint(1)
            write(KDF_LOG2)
            write(salt)
            write(iv)
            write(checkValue())
        }
        return ByteArrayOutputStream().apply {
            vint(record.size().toLong())
            record.writeTo(this)
        }.toByteArray()
    }

    private companion object {
        const val KDF_LOG2 = 15
        fun randomBytes(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
    }
}
