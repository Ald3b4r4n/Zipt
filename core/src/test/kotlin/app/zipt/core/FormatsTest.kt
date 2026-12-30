package app.zipt.core

import app.zipt.core.rar.Rar5Encryption
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** RAR criado pelo Zipt e formatos só de leitura, conferidos com amostras reais, 7-Zip e tar.exe. */
class FormatsTest {
    private val work: File = Files.createTempDirectory("zipt-formats").toFile()
    private val samples = File(javaClass.getResource("/samples")!!.toURI())
    private fun sample(name: String) = File(samples, name)

    @AfterTest
    fun cleanup() {
        work.deleteRecursively()
    }

    private fun tree(): File {
        val root = File(work, "Entrada Ação").apply { mkdirs() }
        File(root, "texto.txt").writeText("Zipt e formatos. ".repeat(20_000))
        File(root, "vazio.dat").writeBytes(ByteArray(0))
        File(root, "sub/binário.bin").apply { parentFile.mkdirs() }.writeBytes(Random(9).nextBytes(200_003))
        File(root, "sub/nome 日本語.txt").writeText("unicode")
        File(root, "pasta vazia").mkdirs()
        return root
    }

    private fun files(root: File) = root.walkTopDown().filter { it.isFile }.associateBy { it.relativeTo(root).invariantSeparatorsPath }

    private fun assertSameFiles(expected: File, actual: File) {
        val exp = files(expected)
        val act = files(actual)
        assertEquals(exp.keys.sorted(), act.keys.sorted())
        for ((k, f) in exp) assertContentEquals(f.readBytes(), act.getValue(k).readBytes(), k)
    }

    // ------------------------------------------------------------------ RAR

    /** Vetor público do hashcat (modo 13000): senha "hashcat". */
    @Test
    fun rarPasswordCheckMatchesPublicVector() {
        val salt = hex("38466361001011015181344360681307")
        assertContentEquals(hex("cc7a30583e62676a"), Rar5Encryption("hashcat", salt).check)
    }

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun rarKeepsFoldersNamesAndTimes() {
        val root = tree()
        val stamp = 1_700_000_000_000L
        File(root, "texto.txt").setLastModified(stamp)
        val rar = File(work, "saida.rar")
        Archives.compress(Sources.fromFiles(listOf(root)), rar, ArchiveFormat.RAR)
        val listing = Archives.list(rar)
        assertFalse(listing.encrypted)
        assertEquals(stamp, listing.entries.single { it.name == "texto.txt" }.modified)
        assertTrue(listing.entries.single { it.name == "pasta vazia" }.isDirectory)
        val out = File(work, "x")
        Archives.extract(rar, out)
        assertSameFiles(root, File(out, root.name))
        assertEquals(stamp, File(out, "${root.name}/texto.txt").lastModified())
        sevenZip()?.let { run(it, "t", rar.absolutePath) }
    }

    @Test
    fun rarPasswordHidesNamesAndContent() {
        val root = tree()
        val rar = File(work, "secreto.rar")
        Archives.compress(Sources.fromFiles(listOf(root)), rar, ArchiveFormat.RAR, password = "s3nh@ ção")
        assertFalse(String(rar.readBytes(), Charsets.ISO_8859_1).contains("texto.txt"), "nome visível sem a senha")
        assertFailsWith<PasswordRequiredException> { Archives.list(rar) }
        assertFailsWith<WrongPasswordException> { Archives.list(rar, "errada") }
        assertTrue(Archives.list(rar, "s3nh@ ção").encrypted)
        val out = File(work, "x")
        Archives.extract(rar, out, password = "s3nh@ ção")
        assertSameFiles(root, File(out, root.name))

        val plain = File(work, "ascii.rar")
        Archives.compress(Sources.fromFiles(listOf(root)), plain, ArchiveFormat.RAR, password = "abc123")
        sevenZip()?.let { exe ->
            val ref = File(work, "ref")
            run(exe, "x", "-y", "-pabc123", "-o${ref.absolutePath}", plain.absolutePath)
            assertSameFiles(root, File(ref, root.name))
        }
        assertFailsWith<ArchiveException> {
            Archives.compress(Sources.fromFiles(listOf(root)), File(work, "longa.rar"), ArchiveFormat.RAR, password = "x".repeat(128))
        }
    }

    @Test
    fun corruptedRarIsReported() {
        val root = tree()
        val rar = File(work, "saida.rar")
        Archives.compress(Sources.fromFiles(listOf(root)), rar, ArchiveFormat.RAR)
        val bytes = rar.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
        rar.writeBytes(bytes)
        assertFailsWith<CorruptArchiveException> { Archives.test(rar) }
    }

    // ------------------------------------------------------------------ Fluxos de um arquivo

    @Test
    fun singleFileStreams() {
        val f = File(work, "relatório.txt").apply { writeText("linha\n".repeat(50_000)) }
        for (format in ArchiveFormat.creatable.filter { !it.multiFile }) {
            for (level in CompressionLevel.entries) {
                val packed = File(work, Archives.suggestName(listOf(f.name), format))
                assertEquals("relatório.txt.${format.extension}", packed.name)
                Archives.compress(Sources.fromFiles(listOf(f)), packed, format, level)
                assertEquals(format, Archives.detect(packed))
                assertTrue(packed.length() < f.length() / 10, "$format/$level não comprimiu")
                val out = File(work, "out-$format-$level")
                Archives.extract(packed, out)
                assertContentEquals(f.readBytes(), File(out, "relatório.txt").readBytes())
                sevenZip()?.let { run(it, "t", packed.absolutePath) }
            }
        }
    }

    @Test
    fun lzipSamples() {
        for (name in listOf("test_compat_lzip_1.tlz", "test_compat_lzip_2.tlz", "test_compat_lzip_4.tlz")) {
            assertEquals(ArchiveFormat.TAR_LZ, Archives.detect(sample(name)), name)
            assertTrue(Archives.test(sample(name)) > 0, name)
        }
        assertEquals(ArchiveFormat.LZ, Archives.detect(sample("test_compat_lzip_3.lz")))
        assertEquals(1, Archives.test(sample("test_compat_lzip_3.lz")))
        val broken = File(work, "ruim.lz").apply { writeBytes(sample("test_compat_lzip_3.lz").readBytes().also { it[it.size / 2]++ }) }
        assertFailsWith<ArchiveException> { Archives.test(broken) }
    }

    @Test
    fun lz4WithSkippableFrame() {
        val original = sample("test_compat_lz4_1.tar.lz4")
        assertEquals(ArchiveFormat.TAR_LZ4, Archives.detect(original))
        val count = Archives.test(original)
        assertTrue(count > 0)
        // Quadro ignorável (0x184D2A50) antes dos dados: a assinatura não está no início.
        val skip = byteArrayOf(0x50, 0x2A, 0x4D, 0x18, 3, 0, 0, 0, 1, 2, 3)
        val f = File(work, "quadro.tar.lz4").apply { writeBytes(skip + original.readBytes()) }
        assertEquals(ArchiveFormat.TAR_LZ4, Archives.detect(f))
        assertEquals(count, Archives.test(f))
    }

    // ------------------------------------------------------------------ LZH, CPIO, AR, ZIPX

    @Test
    fun lzhSamples() {
        for (name in listOf("header0", "header1", "header2", "header3", "lh0", "lh6", "lh7", "withjunk")) {
            val f = sample("test_read_format_lha_$name.lzh")
            assertEquals(ArchiveFormat.LZH, Archives.detect(f), name)
            val l = Archives.list(f)
            assertEquals(setOf("dir", "dir2", "file1", "file2"), l.entries.filter { !it.isLink }.map { it.path }.toSet(), name)
            // A amostra de nível 3 é a única sem atalhos.
            val links = if (name == "header3") emptySet() else setOf("dir2/symlink1", "dir2/symlink2")
            assertEquals(links, l.entries.filter { it.isLink }.map { it.path }.toSet(), name)
            assertEquals(2, Archives.test(f), name)
        }
        // lh4 a lh7 com repetições além de 64 KB, que cobrem a janela inteira de cada método.
        assertEquals(4, Archives.test(sample("zipt_lh4567.lzh")))
        assertEquals(1, Archives.test(sample("test_read_format_lha_bugfix_0.lzh")))
        assertTrue(Archives.list(sample("test_read_format_lha_filename_utf16.lzh")).entries.any { "テスト" in it.path })
    }

    @Test
    fun cpioArAndCompressSamples() {
        assertEquals(listOf("foo1", "foo2", "bar1", "bar2"), Archives.list(sample("test_compat_cpio_1.cpio")).entries.map { it.path })
        assertEquals(1, Archives.test(sample("test_read_format_cpio_bin_be.cpio")))
        val ar = sample("test_read_format_ar.ar")
        assertEquals(ArchiveFormat.AR, Archives.detect(ar))
        assertEquals(listOf("yyytttsssaaafff.o", "gghh.o", "hhhhjjjjkkkkllll.o"), Archives.list(ar).entries.map { it.path })
        assertEquals(3, Archives.test(ar))
        assertEquals(ArchiveFormat.TAR_Z, Archives.detect(sample("test_compat_mac-1.tar.Z")))
        assertTrue(Archives.test(sample("test_compat_mac-1.tar.Z")) > 0)
    }

    @Test
    fun zipxMethods() {
        for (name in listOf("zstd", "xz_multi", "bzip2")) {
            assertTrue(Archives.test(sample("test_read_format_zip_$name.zipx")) > 0, name)
        }
        // Métodos sem suporte precisam dizer isso, não falar em arquivo corrompido.
        for (name in listOf("lzma", "ppmd8")) {
            assertFailsWith<UnsupportedArchiveException>(name) { Archives.test(sample("test_read_format_zip_$name.zipx")) }
        }
    }

    // ------------------------------------------------------------------ Imagens de disco

    /** As amostras ISO vêm em .iso.Z, o que também exercita o formato Z. */
    private fun iso(name: String): File {
        val packed = sample("$name.iso.Z")
        assertEquals(ArchiveFormat.Z, Archives.detect(packed), name)
        Archives.extract(packed, work)
        return File(work, "$name.iso").also { assertTrue(it.isFile, name) }
    }

    @Test
    fun isoSamples() {
        for (name in listOf("iso_joliet", "iso_joliet_long", "iso_multi_extent")) {
            val f = iso("test_read_format_$name")
            assertEquals(ArchiveFormat.ISO, Archives.detect(f), name)
            val out = File(work, name)
            Archives.extract(f, out)
            sevenZip()?.let { exe ->
                val ref = File(work, "$name-ref")
                run(exe, "x", "-y", "-o${ref.absolutePath}", f.absolutePath)
                // O 7-Zip grava atalhos como arquivos vazios; o Zipt os ignora.
                val links = Archives.list(f).entries.filter { it.isLink }.map { it.path }.toSet()
                val expected = files(ref).filterKeys { it !in links }
                val actual = files(out)
                assertEquals(expected.keys.sorted(), actual.keys.sorted(), name)
                for ((k, r) in expected) assertContentEquals(r.readBytes(), actual.getValue(k).readBytes(), "$name/$k")
            }
        }
        // Nomes que continuam em outra área (CE): mesmos tamanhos que o libarchive lê; o 7-Zip os corta.
        val long = Archives.list(iso("test_read_format_iso_rockridge_ce")).entries.map { it.path }.filter { it.startsWith("aaa") }
        assertEquals(listOf(151, 152, 153), long.map { it.length }.sorted())
        // Pastas realocadas pelo limite de 8 níveis voltam ao lugar original (o 7-Zip as mostra em rr_moved).
        val moved = iso("test_read_format_iso_rockridge_rr_moved")
        val paths = Archives.list(moved).entries.filter { !it.isDirectory }.map { it.path }
        assertEquals(setOf("file", "dir1/dir2/dir3/dir4/dir5/dir6/dir7/dir8/dir9/dir10/deep"), paths.toSet())
        assertEquals(2, Archives.test(moved))
        assertFailsWith<UnsupportedArchiveException> { Archives.test(iso("test_read_format_iso_zisofs")) }
    }

    @Test
    fun udfImages() {
        for (name in listOf("zipt_udf102", "zipt_udf201", "zipt_ponte")) {
            Archives.extract(sample("$name.iso.gz"), work)
            val image = File(work, "$name.iso")
            assertEquals(ArchiveFormat.ISO, Archives.detect(image), name)
            val out = File(work, name)
            assertEquals(4, Archives.extract(image, out).files, name)
            assertEquals("olá do UDF\n", File(out, "leia-me.txt").readText())
            assertEquals(70_000, File(out, "Pasta Ação/dados.bin").length())
            assertEquals("nome 日本 longo", File(out, "Pasta Ação/sub/arquivo com nome 日本語.txt").readText())
            sevenZip()?.let { exe ->
                val ref = File(work, "$name-ref")
                run(exe, "x", "-y", "-o${ref.absolutePath}", image.absolutePath)
                assertSameFiles(ref, out)
            }
        }
    }

    /** Arquivos hostis devem falhar com erro tratado, sem travar nem estourar memória. */
    @Test
    fun malformedInputsFailCleanly() {
        val inputs = listOf("test_fuzz_1", "test_read_format_iso_rockridge_ce_loop", "test_read_format_iso_rockridge_cl_re_cycle", "test_read_format_iso_joliet_utf16be_cycle")
            .map(::iso) + sample("test_fuzz.lzh") + sample("test_read_format_lha_symlink_missing_target.lzh")
        val truncated = listOf("test_read_format_lha_lh6.lzh", "test_compat_lzip_3.lz", "test_compat_lz4_1.tar.lz4", "test_compat_cpio_1.cpio", "test_read_format_ar.ar")
            .map { n -> File(work, "corte-$n").apply { writeBytes(sample(n).readBytes().let { it.copyOf(it.size * 2 / 3) }) } }
        for (f in inputs + truncated) {
            var error: Throwable? = null
            val t = Thread { try { Archives.test(f) } catch (e: Throwable) { error = e } }.apply { isDaemon = true; start() }
            t.join(20_000)
            if (t.isAlive) fail("${f.name} travou")
            error?.let { assertTrue(it is ArchiveException, "${f.name}: $it") }
        }
    }

    // ------------------------------------------------------------------ Validação cruzada com o tar.exe do Windows (libarchive)

    @Test
    fun readsWhatLibarchiveCreates() {
        val tar = File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\tar.exe")
        if (!tar.isFile) return
        val root = File(work, "Origem").apply { mkdirs() }
        File(root, "a.txt").writeText("conteúdo repetido ".repeat(30_000))
        File(root, "sub/b.bin").apply { parentFile.mkdirs() }.writeBytes(Random(3).nextBytes(150_001))
        File(root, "sub/vazio").writeBytes(ByteArray(0))
        val cases = mapOf(
            "t.tar.lzma" to listOf("--lzma", "--format", "ustar"),
            "t.tar.lz" to listOf("--lzip", "--format", "ustar"),
            "t.tar.Z" to listOf("--compress", "--format", "ustar"),
            "t.tar.zst" to listOf("--zstd", "--format", "pax"),
            "t.tar.xz" to listOf("--xz", "--format", "ustar"),
            "t.cpio" to listOf("--format", "newc"),
            "odc.cpio" to listOf("--format", "cpio"),
            "t.iso" to listOf("--format", "iso9660"),
        )
        for ((name, options) in cases) {
            val archive = File(work, name)
            run(tar.absolutePath, "-c", "-f", archive.absolutePath, *options.toTypedArray(), "-C", work.absolutePath, root.name)
            assertEquals(ArchiveFormat.fromName(name), Archives.detect(archive), name)
            val out = File(work, "saida-$name")
            Archives.extract(archive, out)
            assertSameFiles(root, File(out, root.name))
        }
    }

    // ------------------------------------------------------------------ Nomes e listas de extensões

    @Test
    fun namesAndSuffixes() {
        val expected = mapOf(
            "a.tar.zst" to ArchiveFormat.TAR_ZST, "a.TZST" to ArchiveFormat.TAR_ZST, "a.zst" to ArchiveFormat.ZST,
            "a.tar.Z" to ArchiveFormat.TAR_Z, "a.cbr" to ArchiveFormat.RAR, "a.r07" to ArchiveFormat.RAR,
            "a.zipx" to ArchiveFormat.ZIP, "a.lha" to ArchiveFormat.LZH, "a.deb" to ArchiveFormat.AR,
            "a.tar.gz" to ArchiveFormat.TAR_GZ, "a.tgz" to ArchiveFormat.TGZ, "a.gz" to ArchiveFormat.GZ,
        )
        for ((name, format) in expected) assertEquals(format, ArchiveFormat.fromName(name), name)
        assertEquals(null, ArchiveFormat.fromName("foto.jpg"))
        assertEquals("foto" to ".tar.zst", PathSafety.splitExtension("foto.tar.zst"))
        for (ext in ArchiveFormat.associations.keys) assertNotNull(ArchiveFormat.fromName("x.$ext"), ext)
    }

    /** O menu do Windows 11 é C++ e não enxerga esta lista: se uma mudar, a outra precisa acompanhar. */
    @Test
    fun explorerMenuKnowsTheSameExtensions() {
        val source = File("../winshell/ZiptShell.cpp").readText()
        fun array(name: String) = Regex("""\b$name\[]\s*=\s*\{(.*?)}""", RegexOption.DOT_MATCHES_ALL).find(source)!!.groupValues[1]
            .let { body -> Regex("L\"(.*?)\"").findAll(body).map { it.groupValues[1] }.toSet() }
        assertEquals(ArchiveFormat.associations.keys.map { ".$it" }.toSet(), array("kArchiveExts"))
        assertEquals(ArchiveFormat.compoundSuffixes.toSet(), array("compound"))
    }

    private fun sevenZip(): String? = listOf("C:\\Program Files\\7-Zip\\7z.exe", "/usr/bin/7z").firstOrNull { File(it).isFile }

    private fun run(vararg cmd: String) {
        val p = ProcessBuilder(*cmd).directory(work).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(120, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            fail("${cmd.first()} travou")
        }
        if (p.exitValue() != 0) fail("${cmd.joinToString(" ")} falhou (${p.exitValue()}):\n$out")
    }
}
