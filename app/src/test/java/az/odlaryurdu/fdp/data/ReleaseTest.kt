package az.odlaryurdu.fdp.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ReleaseTest {
    private fun json(vararg names: String, size: Long = 7) = """{"tag_name":"v1.10.0","body":"## New\n- **Fast** scrolling\n","assets":[""" +
        names.joinToString(",") { """{"name":"$it","size":$size,"browser_download_url":"https://example.com/$it"}""" } + "]}"

    @Test fun choosesTheApkForTheProcessor() {
        val all = json("notes.txt", "FDP-1.10.0-universal.apk", "FDP-1.10.0-armeabi-v7a.apk", "FDP-1.10.0-arm64-v8a.apk")
        val r = Release.parse(all, listOf("arm64-v8a", "armeabi-v7a"))!!
        assertEquals("1.10.0", r.version)
        assertEquals("https://example.com/FDP-1.10.0-arm64-v8a.apk", r.url)
        assertEquals("New\n• Fast scrolling", r.notes)
        assertTrue(Release.parse(all, listOf("riscv64"))!!.url.endsWith("universal.apk"))
        assertNull(Release.parse(json("source.zip"), listOf("arm64-v8a")))
    }

    /** Such an answer is a mistake, and the storage of the phone is not to be filled because of it. */
    @Test fun refusesAnImpossibleSize() {
        for (size in listOf(0L, -5L, 3L shl 40)) assertThrows(IOException::class.java) { Release.parse(json("FDP-1.10.0-universal.apk", size = size), emptyList()) }
    }

    private fun zip(vararg names: String, size: Int = 9) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> for (n in names) { z.putNextEntry(ZipEntry(n)); z.write(ByteArray(size)) } }
    }.toByteArray()

    private fun about(file: ByteArray) = Release.Profile("https://example.com/a.dm", file.size, MessageDigest.getInstance("SHA-256").digest(file).joinToString("") { "%02x".format(it) })

    /** The profile comes with a hash, or it is as if it were not there. */
    @Test fun findsTheProfile() {
        val hash = "0123456789abcdef".repeat(4)
        fun profile(digest: String, size: Long = 5) = Release.parse("""{"tag_name":"v3","assets":[{"name":"FDP-3-universal.apk","size":7,"browser_download_url":"a"},{"name":"FDP-3.dm","size":$size,"browser_download_url":"b"$digest}]}""", emptyList())!!.profile
        assertEquals(Release.Profile("b", 5, hash), profile(""","digest":"sha256:$hash""""))
        assertNull(profile(""))
        assertNull(profile(""","digest":null"""))
        assertNull(profile(""","digest":"md5:$hash""""))
        assertNull(profile(""","digest":"sha256:$hash"""", size = 2L shl 20))
        assertNull(Release.parse(json("FDP-3-universal.apk"), emptyList())!!.profile)
    }

    /** It has no signature, so nothing may come along with it. */
    @Test fun acceptsNothingButAProfile() {
        val good = zip("primary.prof", "primary.profm")
        assertTrue(Release.isProfile(good, about(good)))
        assertFalse(Release.isProfile(good, about(good).copy(hash = "0".repeat(64))))
        assertFalse(Release.isProfile(good, about(good).copy(size = good.size + 1)))
        for (bad in listOf(zip("primary.prof", "primary.vdex"), zip("primary.profm"), zip("primary.prof", "primary.prof/x"), zip("primary.prof", size = 2 shl 20), ByteArray(40), ByteArray(0), good + 0, zip("classes.dex") + good, good + good, good + zip("primary.prof", "primary.vdex")))
            assertFalse(Release.isProfile(bad, about(bad)))
        // One of the two lists of its contents names less than the other.
        val less = good.copyOf().also { it[it.size - 12] = 1 }
        assertFalse(Release.isProfile(less, about(less)))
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
