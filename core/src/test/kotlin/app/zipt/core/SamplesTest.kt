package app.zipt.core

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Amostras reais (suíte de testes do libarchive) e validação cruzada com ferramentas do sistema. */
class SamplesTest {
    private val work: File = Files.createTempDirectory("zipt-samples").toFile()
    private val samples = File(javaClass.getResource("/samples")!!.toURI())
    private fun sample(name: String) = File(samples, name)

    @AfterTest
    fun cleanup() {
        work.deleteRecursively()
    }

    private fun runWithTimeout(name: String, block: () -> Unit) {
        var error: Throwable? = null
        val t = Thread {
            try {
                block()
            } catch (e: Throwable) {
                error = e
            }
        }
        t.isDaemon = true
        t.start()
        t.join(20_000)
        if (t.isAlive) fail("$name travou")
        error?.let { throw AssertionError("$name: ${it.javaClass.simpleName}: ${it.message}", it) }
    }

    @Test
    fun validRarArchivesExtractWithCrc() {
        val expected = mapOf(
            "test_read_format_rar.rar" to 3,
            "test_read_format_rar5_stored.rar" to 1,
            "test_read_format_rar5_compressed.rar" to 1,
            "test_read_format_rar5_multiple_files.rar" to 4,
            "test_read_format_rar5_multiple_files_solid.rar" to 4,
            "test_read_format_rar5_solid.rar" to 7,
            "test_read_format_rar5_win32.rar" to 7,
            "test_read_format_rar5_arm.rar" to 1,
            "test_read_format_rar5_blake2.rar" to 1,
            "test_read_format_rar5_stored_manyfiles.rar" to 3,
        )
        for ((name, files) in expected) {
            runWithTimeout(name) {
                val f = sample(name)
                assertEquals(ArchiveFormat.RAR, Archives.detect(f), name)
                val count = Archives.test(f)
                assertTrue(count >= files, "$name: $count arquivos (esperado ≥ $files)")
                val out = File(work, name)
                Archives.extract(f, out)
                assertTrue(out.walkTopDown().any { it.isFile }, name)
            }
        }
    }

    @Test
    fun multiVolumeRar() {
        runWithTimeout("multivolume") {
            val dir = File(work, "vol").apply { mkdirs() }
            for (i in 1..4) sample("test_read_format_rar5_multiarchive_solid.part0$i.rar").copyTo(File(dir, "test_read_format_rar5_multiarchive_solid.part0$i.rar"))
            val n = Archives.test(File(dir, "test_read_format_rar5_multiarchive_solid.part01.rar"))
            assertTrue(n >= 9, "volumes: $n")
        }
    }

    @Test
    fun encryptedRarAsksForPassword() {
        runWithTimeout("rar cifrado") {
            try {
                Archives.test(sample("test_read_format_rar5_encrypted.rar"))
                fail("deveria pedir senha")
            } catch (e: PasswordRequiredException) {
            } catch (e: WrongPasswordException) {
            }
            // A senha da suíte do libarchive é "password".
            // d.txt usa "password2"; os demais, "password".
            val out = File(work, "rar-cifrado")
            Archives.extract(sample("test_read_format_rar5_encrypted.rar"), out, password = "password", selection = setOf("a.txt", "b.txt", "c.txt"))
            assertEquals(3, out.listFiles()!!.count { it.isFile })
        }
    }

    @Test
    fun malformedArchivesFailCleanly() {
        val bad = listOf(
            "test_read_format_rar5_bad_tables.rar",
            "test_read_format_rar5_decode_number_out_of_bounds_read.rar",
            "test_read_format_rar5_distance_overflow.rar",
            "test_read_format_rar5_invalid_dict_reference.rar",
            "test_read_format_rar5_leftshift1.rar",
            "test_read_format_rar5_loop_bug.rar",
            "test_read_format_rar5_readtables_overflow.rar",
        )
        for (name in bad) {
            runWithTimeout(name) {
                try {
                    Archives.test(sample(name))
                } catch (e: ArchiveException) {
                    // esperado
                }
            }
        }
    }

    @Test
    fun cabSamples() {
        val expected = mapOf(
            "test_read_format_cab_1.cab" to 3,
            "test_read_format_cab_2.cab" to 4,
            "test_read_format_cab_3.cab" to 4,
            "test_read_format_cab_lzx_e8.cab" to 1,
        )
        for ((name, files) in expected) {
            runWithTimeout(name) {
                val f = sample(name)
                assertEquals(ArchiveFormat.CAB, Archives.detect(f))
                assertEquals(files, Archives.list(f).files, name)
                Archives.test(f)
                val out = File(work, name)
                Archives.extract(f, out)
                // Mesmo conteúdo que o 7-Zip extrai, quando disponível.
                sevenZip()?.let { exe ->
                    val ref = File(work, "$name-ref")
                    run(exe, "x", "-y", "-o${ref.absolutePath}", f.absolutePath)
                    compareTrees(ref, out)
                }
            }
        }
    }

    /** CABs LZX e MSZIP grandes gerados pelo makecab do Windows. */
    @Test
    fun makecabGeneratedCabs() {
        val makecab = File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\makecab.exe")
        if (!makecab.isFile) return
        val src = File(work, "src").apply { mkdirs() }
        val rnd = kotlin.random.Random(7)
        val text = File(src, "texto.txt").apply { writeText((1..60_000).joinToString("\n") { "linha $it ${it * 31 % 977}" }) }
        val bin = File(src, "aleatorio.bin").apply { writeBytes(rnd.nextBytes(500_000)) }
        // Executável real: exercita a tradução E8.
        val exe = File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\notepad.exe").takeIf { it.isFile }?.copyTo(File(src, "notepad.exe"))
        val files = listOfNotNull(text, bin, exe)
        for ((label, opts) in listOf("lzx21" to "LZX\n.Set CompressionMemory=21", "lzx15" to "LZX\n.Set CompressionMemory=15", "mszip" to "MSZIP", "none" to "MSZIP\n.Set Compress=off")) {
            val ddf = File(work, "$label.ddf")
            ddf.writeText(
                ".Set CabinetNameTemplate=$label.cab\n.Set DiskDirectoryTemplate=${work.absolutePath}\n.Set CompressionType=$opts\n" +
                    ".Set MaxDiskSize=0\n.Set Cabinet=on\n" + (if ("Compress=" in opts) "" else ".Set Compress=on\n") + files.joinToString("\n") { "\"${it.absolutePath}\"" } + "\n",
            )
            run(makecab.absolutePath, "/F", ddf.absolutePath)
            val cab = File(work, "$label.cab")
            assertTrue(cab.isFile, "makecab não gerou $label")
            runWithTimeout(label) {
                val out = File(work, "out-$label")
                Archives.extract(cab, out)
                for (f in files) assertContentEquals(f.readBytes(), File(out, f.name).readBytes(), "$label/${f.name}")
            }
        }
    }

    /** O que o Zipt cria precisa abrir no 7-Zip e no expand.exe. */
    @Test
    fun outputsOpenInExternalTools() {
        val exe = sevenZip() ?: return
        val root = File(work, "Entrada").apply { mkdirs() }
        File(root, "a.txt").writeText("conteúdo ".repeat(10_000))
        File(root, "sub/b.bin").apply { parentFile.mkdirs() }.writeBytes(kotlin.random.Random(1).nextBytes(100_000))
        File(root, "sub/ç.txt").writeText("acentuação")
        for (format in ArchiveFormat.creatable.filter { it.multiFile }) {
            val archive = File(work, "ext.${format.extension}")
            Archives.compress(Sources.fromFiles(listOf(root)), archive, format)
            val out = File(work, "ref-${format.name}")
            run(exe, "x", "-y", "-o${out.absolutePath}", archive.absolutePath)
            val extracted = if (format.extension.startsWith("tar.") || format == ArchiveFormat.TGZ) {
                // O 7-Zip extrai primeiro o .tar de dentro do .gz/.xz/.bz2.
                val tar = out.listFiles()!!.single()
                val out2 = File(work, "ref2-${format.name}")
                run(exe, "x", "-y", "-o${out2.absolutePath}", tar.absolutePath)
                out2
            } else {
                out
            }
            compareTrees(root, File(extracted, "Entrada"), filesOnly = true)
            if (format == ArchiveFormat.CAB) {
                val expand = File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\expand.exe")
                if (expand.isFile) {
                    val o = File(work, "expand").apply { mkdirs() }
                    run(expand.absolutePath, archive.absolutePath, "-F:*", o.absolutePath)
                    assertTrue(o.walkTopDown().count { it.isFile } == 3, "expand.exe extraiu ${o.walkTopDown().count { it.isFile }}")
                }
            }
        }
        // ZIP com senha AES-256 abre no 7-Zip.
        val zip = File(work, "senha.zip")
        Archives.compress(Sources.fromFiles(listOf(root)), zip, ArchiveFormat.ZIP, password = "abc123")
        run(exe, "t", "-pabc123", zip.absolutePath)
    }

    private fun sevenZip(): String? = listOf("C:\\Program Files\\7-Zip\\7z.exe", "/usr/bin/7z").firstOrNull { File(it).isFile }

    private fun run(vararg cmd: String) {
        // Pasta de trabalho temporária: o makecab grava setup.inf e setup.rpt onde é executado.
        val p = ProcessBuilder(*cmd).directory(work).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(120, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            fail("${cmd.first()} travou")
        }
        if (p.exitValue() != 0) fail("${cmd.joinToString(" ")} falhou (${p.exitValue()}):\n$out")
    }

    private fun compareTrees(expected: File, actual: File, filesOnly: Boolean = true) {
        val exp = expected.walkTopDown().filter { it.isFile }.associateBy { it.relativeTo(expected).invariantSeparatorsPath }
        val act = actual.walkTopDown().filter { it.isFile }.associateBy { it.relativeTo(actual).invariantSeparatorsPath }
        assertEquals(exp.keys.sorted(), act.keys.sorted(), "arquivos em ${actual.name}")
        for ((k, f) in exp) assertContentEquals(f.readBytes(), act.getValue(k).readBytes(), k)
    }
}
