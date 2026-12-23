package az.odlaryurdu.fdp.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseTest {
    private fun json(vararg names: String) = """{"tag_name":"v1.10.0","body":"## New\n- **Fast** scrolling\n","assets":[""" +
        names.joinToString(",") { """{"name":"$it","size":7,"browser_download_url":"https://example.com/$it"}""" } + "]}"

    @Test fun choosesTheApkForTheProcessor() {
        val all = json("notes.txt", "FDP-1.10.0-universal.apk", "FDP-1.10.0-armeabi-v7a.apk", "FDP-1.10.0-arm64-v8a.apk")
        val r = Release.parse(all, listOf("arm64-v8a", "armeabi-v7a"))!!
        assertEquals("1.10.0", r.version)
        assertEquals("https://example.com/FDP-1.10.0-arm64-v8a.apk", r.url)
        assertEquals("New\n• Fast scrolling", r.notes)
        assertTrue(Release.parse(all, listOf("riscv64"))!!.url.endsWith("universal.apk"))
        assertNull(Release.parse(json("source.zip"), listOf("arm64-v8a")))
    }

    @Test fun comparesVersionsAsNumbers() {
        assertTrue(Release.isNewer("1.10.0", "1.9.9"))
        assertTrue(Release.isNewer("2.0", "1.99.99"))
        assertTrue(Release.isNewer("1.2.1", "1.2"))
        assertFalse(Release.isNewer("1.2.0", "1.2"))
        assertFalse(Release.isNewer("1.2.0", "1.2.0"))
        assertFalse(Release.isNewer("1.1.9", "1.2.0"))
    }
}
