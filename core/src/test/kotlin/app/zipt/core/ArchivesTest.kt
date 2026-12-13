package app.zipt.core

import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ArchivesTest {
    private val work: File = Files.createTempDirectory("zipt-test").toFile()

    @AfterTest
    fun cleanup() {
        work.deleteRecursively()
    }

    /** Árvore de teste: texto compressível, binário aleatório, vazio, acentos e subpastas. */
    private fun sampleTree(): File {
        val root = File(work, "Projeto Ação").apply { mkdirs() }
        File(root, "leia-me.txt").writeText("Zipt — compactador. ".repeat(20_000))
        File(root, "vazio.dat").writeBytes(ByteArray(0))
        File(root, "dados/binário.bin").apply { parentFile.mkdirs() }.writeBytes(Random(42).nextBytes(300_000))
        File(root, "dados/sub/pequeno.txt").apply { parentFile.mkdirs() }.writeText("olá mundo")
        File(root, "pasta vazia").mkdirs()
        return root
    }

    private fun assertSameTree(expected: File, actual: File, checkEmptyDirs: Boolean = true) {
        val exp = expected.walkTopDown().filter { it != expected }.associateBy { it.relativeTo(expected).invariantSeparatorsPath }
        val act = actual.walkTopDown().filter { it != actual }.associateBy { it.relativeTo(actual).invariantSeparatorsPath }
        val expKeys = if (checkEmptyDirs) exp.keys else exp.filterValues { it.isFile }.keys
        val actKeys = if (checkEmptyDirs) act.keys else act.filterValues { it.isFile }.keys
        assertEquals(expKeys.sorted(), actKeys.sorted())
        for ((k, f) in exp) if (f.isFile) assertContentEquals(f.readBytes(), act.getValue(k).readBytes(), "conteúdo de $k")
    }

    @Test
    fun roundTripAllCreatableFormats() {
        val root = sampleTree()
        val items = Sources.fromFiles(listOf(root))
        for (format in ArchiveFormat.creatable.filter { it.multiFile }) {
            for (level in CompressionLevel.entries) {
                val archive = File(work, "saida-${level.name}.${format.extension}")
                val result = Archives.compress(items, archive, format, level)
                assertTrue(result.outputBytes > 0, "$format/$level vazio")
                assertEquals(format, Archives.detect(archive), "detecção de $format")
                val listing = Archives.list(archive)
                assertTrue(listing.entries.any { it.path == "Projeto Ação/dados/sub/pequeno.txt" }, "listagem $format: ${listing.entries.map { it.path }}")
                val out = File(work, "x-${format.name}-${level.name}")
                val control = JobControl()
                val r = Archives.extract(archive, out, control = control)
                assertEquals(4, r.files, "arquivos extraídos de $format")
                // CAB não guarda pastas vazias.
                assertSameTree(root, File(out, "Projeto Ação"), checkEmptyDirs = format != ArchiveFormat.CAB)
                assertEquals(Archives.test(archive), 4)
                out.deleteRecursively()
                archive.delete()
            }
        }
    }

    @Test
    fun gzipSingleFile() {
        val f = File(work, "relatório.txt").apply { writeText("linha\n".repeat(50_000)) }
        val gz = File(work, "relatório.txt.gz")
        Archives.compress(Sources.fromFiles(listOf(f)), gz, ArchiveFormat.GZ)
        assertEquals(ArchiveFormat.GZ, Archives.detect(gz))
        val listing = Archives.list(gz)
        assertEquals("relatório.txt", listing.entries.single().path)
        assertEquals(f.length(), listing.entries.single().size)
        val out = File(work, "gz-out")
        Archives.extract(gz, out)
        assertContentEquals(f.readBytes(), File(out, "relatório.txt").readBytes())
        assertFailsWith<UnsupportedArchiveException> {
            Archives.compress(Sources.fromFiles(listOf(f, sampleTree())), File(work, "x.gz"), ArchiveFormat.GZ)
        }
    }

    @Test
    fun zipPassword() {
        val root = sampleTree()
        val zip = File(work, "secreto.zip")
        Archives.compress(Sources.fromFiles(listOf(root)), zip, ArchiveFormat.ZIP, password = "s3nh@")
        assertTrue(Archives.list(zip).encrypted)
        assertFailsWith<PasswordRequiredException> { Archives.extract(zip, File(work, "a")) }
        assertFailsWith<WrongPasswordException> { Archives.extract(zip, File(work, "b"), password = "errada") }
        val out = File(work, "c")
        Archives.extract(zip, out, password = "s3nh@")
        assertSameTree(root, File(out, "Projeto Ação"))
    }

    @Test
    fun selectiveExtraction() {
        val root = sampleTree()
        val z = File(work, "sel.7z")
        Archives.compress(Sources.fromFiles(listOf(root)), z, ArchiveFormat.SEVEN_Z)
        val out = File(work, "sel")
        val r = Archives.extract(z, out, selection = setOf("Projeto Ação/dados"))
        assertEquals(2, r.files)
        assertTrue(File(out, "Projeto Ação/dados/sub/pequeno.txt").isFile)
        assertTrue(!File(out, "Projeto Ação/leia-me.txt").exists())
    }

    @Test
    fun cancellationLeavesNoPartialFile() {
        val root = sampleTree()
        val target = File(work, "cancelado.zip")
        val control = object : JobControl() {}
        control.cancel()
        assertFailsWith<CancelledException> { Archives.compress(Sources.fromFiles(listOf(root)), target, ArchiveFormat.ZIP, control = control) }
        assertTrue(!target.exists())
        assertTrue(work.listFiles()!!.none { it.name.endsWith(".zipt-tmp") })
    }

    @Test
    fun pathSafety() {
        assertEquals("etc/passwd", PathSafety.sanitize("../../etc/passwd"))
        assertEquals("C/Windows/x.txt", PathSafety.sanitize("C:\\Windows\\x.txt"))
        assertEquals("a/_con.txt", PathSafety.sanitize("/a/con.txt"))
        assertEquals("a_b", PathSafety.sanitize("a?b"))
        assertEquals("foto" to ".tar.gz", PathSafety.splitExtension("foto.tar.gz"))
        assertEquals("filme", PathSafety.archiveBaseName("filme.part1.rar"))
    }
}
