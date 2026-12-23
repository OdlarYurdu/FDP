package az.odlaryurdu.fdp.word

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

    /** A few hundred kilobytes that would unpack to more than the memory of a phone. */
    @Test fun refusesAZipBomb() {
        val zeros = ByteArray(1 shl 20)
        val file = zip("word/document.xml" to { z -> repeat(100) { z.write(zeros) } })
        assertTrue(file.length() < 200_000)
        assertThrows(IOException::class.java) { WordFile.check(file) }
        val pictures = zip("word/document.xml" to { it.write(1) }, "word/media/a.bmp" to { z -> repeat(450) { z.write(zeros) } })
        assertThrows(IOException::class.java) { WordFile.check(pictures) }
    }
}
