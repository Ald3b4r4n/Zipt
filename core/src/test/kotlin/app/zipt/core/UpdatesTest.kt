package app.zipt.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class UpdatesTest {
    private val sample = """
        {"url":"x","html_url":"https://github.com/Ald3b4r4n/Zipt/releases/tag/v2.1.0",
         "tag_name":"v2.1.0","name":"Zipt 2.1.0",
         "author":{"login":"a","name":"nested-should-not-match"},
         "body":"## Novidades\n- \"Updater\" é novo",
         "assets":[
           {"name":"Zipt-2.1.0-android.apk","size":19428983,"uploader":{"name":"x"},
            "browser_download_url":"https://e/Zipt-2.1.0-android.apk"},
           {"name":"SHA256SUMS.txt","size":300,"browser_download_url":"https://e/SHA256SUMS.txt"}
         ]}
    """.trimIndent()

    @Test
    fun parsesRelease() {
        val r = assertNotNull(ReleaseClient("Ald3b4r4n/Zipt", "test").parse(sample))
        assertEquals(SemVer(2, 1, 0), r.version)
        assertEquals("https://github.com/Ald3b4r4n/Zipt/releases/tag/v2.1.0", r.pageUrl)
        assertEquals(2, r.assets.size)
        assertEquals(19428983L, r.assets[0].size)
        assertTrue(r.notes.contains("\"Updater\" é novo"))
        assertNotNull(r.asset { it.endsWith(".apk") })
    }

    @Test
    fun semver() {
        assertTrue(SemVer.parse("v2.0.1")!! > SemVer.parse("2.0.0-debug")!!)
        assertEquals(SemVer(1, 2, 0), SemVer.parse("1.2"))
    }
}
