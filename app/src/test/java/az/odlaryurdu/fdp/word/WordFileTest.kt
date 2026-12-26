package az.odlaryurdu.fdp.word

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class WordFileTest {
    @get:Rule val folder = TemporaryFolder()

    private fun zip(vararg parts: Pair<String, (ZipOutputStream) -> Unit>): File = folder.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { zip ->
            for ((name, write) in parts) {
                zip.putNextEntry(ZipEntry(name))
                write(zip)
            }
        }
    }

    @Test fun aNewDocumentIsAWordFile() {
        val file = folder.newFile("yeni.docx")
        WordFile.createBlank(file)
        assertTrue(WordFile.isWord(file))
        assertFalse(WordFile.isEncrypted(file, "yeni.docx"))
        WordFile.check(file)
    }

    /** Word on the web writes such files. */
    @Test fun findsTheTextUnderAnotherName() {
        val blank = folder.newFile().also(WordFile::createBlank)
        val parts = ZipFile(blank).use { zip -> zip.entries().asSequence().associate { it.name to zip.getInputStream(it).readBytes() } }
        val file = zip(*parts.map { (name, bytes) ->
            val text = if (name == "[Content_Types].xml" || name == "_rels/.rels") bytes.decodeToString().replace("document.xml\"", "document2.xml\"").encodeToByteArray() else bytes
            name.replace("document.xml", "document2.xml") to { z: ZipOutputStream -> z.write(text) }
        }.toTypedArray())
        assertTrue(ZipFile(file).use { it.getEntry("word/document.xml") == null })
        assertTrue(WordFile.isWord(file))
        WordFile.check(file)
        WordFile.useUsualNames(file)
        val now = ZipFile(file).use { zip -> zip.entries().asSequence().associate { it.name to zip.getInputStream(it).readBytes() } }
        assertEquals(parts.keys, now.keys)
        for ((name, bytes) in parts) assertArrayEquals(name, bytes, now[name])
        assertFalse(File(file.path + ".part").exists())
    }

    @Test fun otherFilesAreNot() {
        assertFalse(WordFile.isWord(folder.newFile().apply { writeText("%PDF-1.7") }))
        assertFalse(WordFile.isWord(folder.newFile()))
        assertFalse(WordFile.isWord(zip("page1.jpg" to { it.write(1) })))
    }

    @Test fun knowsProtectedDocuments() {
        val file = folder.newFile().apply { writeBytes(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 1, 2)) }
        assertTrue(WordFile.isEncrypted(file, "Gizli.DOCX"))
        assertFalse(WordFile.isEncrypted(file, "kohne.doc"))
    }

    @Test fun knowsPresentations() {
        val slides = zip("[Content_Types].xml" to { it.write(1) }, "ppt/presentation.xml" to { it.write(1) })
        assertTrue(WordFile.isSlides(slides))
        assertFalse(WordFile.isWord(slides))
        WordFile.check(slides)
        assertFalse(WordFile.isSlides(folder.newFile().also(WordFile::createBlank)))
        assertFalse(WordFile.isSlides(folder.newFile()))
    }

    @Test fun knowsTheKindOfAPresentation() {
        fun kind(type: String) = WordFile.slidesExtension(zip("[Content_Types].xml" to { it.write("<Override PartName=\"/ppt/presentation.xml\" ContentType=\"$type.main+xml\"/>".toByteArray()) }))
        assertEquals("pptx", kind("application/vnd.openxmlformats-officedocument.presentationml.presentation"))
        assertEquals("potx", kind("application/vnd.openxmlformats-officedocument.presentationml.template"))
        assertEquals("pptm", kind("application/vnd.ms-powerpoint.presentation.macroEnabled"))
        assertEquals("ppsm", kind("application/vnd.ms-powerpoint.slideshow.macroEnabled"))
    }

    @Test fun changesOnlyWhatIsNew() {
        val file = zip("ppt/presentation.xml" to { it.write(1) }, "ppt/slides/slide1.xml" to { it.write("old".toByteArray()) }, "ppt/media/a.png" to { it.write(ByteArray(3000) { i -> i.toByte() }) })
        val to = folder.newFile()
        WordFile.replaceParts(file, to, mapOf("ppt/slides/slide1.xml" to "yeni mətn"))
        fun parts(f: File) = ZipFile(f).use { zip -> zip.entries().asSequence().map { it.name to zip.getInputStream(it).readBytes().toList() }.toList() }
        val (old, new) = parts(file) to parts(to)
        assertEquals(old.map { it.first }, new.map { it.first })
        assertEquals("yeni mətn", new[1].second.toByteArray().decodeToString())
        assertEquals(old - old[1], new - new[1])
        assertThrows(IOException::class.java) { WordFile.replaceParts(file, folder.newFile(), mapOf("ppt/vbaProject.bin" to "x")) }
    }

    @Test fun knowsOldAndProtectedDocuments() {
        val old = folder.newFile().apply { writeBytes(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 1, 2)) }
        assertTrue(WordFile.isCompound(old))
        assertTrue(WordFile.isEncrypted(old, "Hesabat.DOCX"))
        assertFalse(WordFile.isEncrypted(old, "Hesabat.doc"))
        assertFalse(WordFile.isSlides(old) || WordFile.isWord(old))
        assertFalse(WordFile.isCompound(folder.newFile()))
    }

    /** A small file can hold a drawing that would fill the memory. */
    @Test fun refusesAGiantDrawing() {
        val file = zip("word/media/a.emf" to { it.write(byteArrayOf(7, 8, 9)) }, "word/media/b.emf" to { z -> repeat(40) { z.write(ByteArray(1 shl 20)) } })
        assertTrue(file.length() < 1 shl 20)
        assertArrayEquals(byteArrayOf(7, 8, 9), WordFile.drawing(file, "word/media/a.emf"))
        for (name in listOf("b", "c")) assertThrows(IOException::class.java) { WordFile.drawing(file, "word/media/$name.emf") }
    }

    /** Nobody unpacks a film, until the presentation is written anew with other words in it. */
    @Test fun aFilmCannotFillTheStorage() {
        val real = ByteArray(3 shl 20).also { Random(1).nextBytes(it) }
        fun slides(film: (OutputStream) -> Unit) = zip("ppt/presentation.xml" to { it.write(1) }, "ppt/slides/slide1.xml" to { it.write(2) }, "ppt/media/media1.mp4" to film)
        val changes = mapOf("ppt/slides/slide1.xml" to "<new/>")
        val out = folder.newFile()
        WordFile.replaceParts(slides { it.write(real) }, out, changes)
        ZipFile(out).use { zip ->
            fun read(name: String) = zip.getInputStream(zip.getEntry(name)).use { it.readBytes() }
            assertArrayEquals(real, read("ppt/media/media1.mp4"))
            assertEquals("<new/>", read("ppt/slides/slide1.xml").decodeToString())
        }
        val zeros = ByteArray(1 shl 20)
        val bomb = slides { z -> repeat(450) { z.write(zeros) } }
        WordFile.check(bomb)
        assertThrows(IOException::class.java) { WordFile.replaceParts(bomb, out, changes) }
    }

    /** A few hundred kilobytes that would unpack to more than the memory of a phone. */
    @Test fun refusesAZipBomb() {
        val zeros = ByteArray(1 shl 20)
        val file = zip("word/document.xml" to { z -> repeat(100) { z.write(zeros) } })
        assertTrue(file.length() < 200_000)
        assertThrows(IOException::class.java) { WordFile.check(file) }
        val slides = zip("ppt/presentation.xml" to { it.write(1) }, "ppt/slides/slide1.xml" to { z -> repeat(100) { z.write(zeros) } })
        assertThrows(IOException::class.java) { WordFile.check(slides) }
        // A film may be as long as it likes, for nobody unpacks it.
        WordFile.check(zip("ppt/presentation.xml" to { it.write(1) }, "ppt/media/media1.MP4" to { z -> repeat(450) { z.write(zeros) } }))
        val pictures = zip("word/document.xml" to { it.write(1) }, "word/media/a.bmp" to { z -> repeat(450) { z.write(zeros) } })
        assertThrows(IOException::class.java) { WordFile.check(pictures) }
    }
}
