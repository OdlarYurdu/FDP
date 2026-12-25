package az.odlaryurdu.fdp.engine.word.old

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.random.Random

class OldWordTest {
    @get:Rule val folder = TemporaryFolder()

    private val old = File("src/androidTest/assets/hesabat.doc")
    private val new = File("src/androidTest/assets/hesabat.docx")

    private fun parts(file: File) = ZipFile(file).use { zip -> zip.entries().toList().associate { it.name to zip.getInputStream(it).readBytes() } }

    /** The words of every paragraph that has some. */
    private fun words(file: File) = parts(file).getValue("word/document.xml").decodeToString().split("</w:p>")
        .map { p -> Regex("<w:t(?: [^>]*)?>([^<]*)</w:t>").findAll(p).joinToString("") { it.groupValues[1] }.trim() }.filter(String::isNotEmpty)

    @Test fun keepsTheWordsAndTheirLooks() {
        val made = folder.newFile("a.docx")
        assertTrue(OldWord.isOldWord(old))
        OldWord.convert(old, made)
        assertEquals(words(new), words(made))
        val document = parts(made).getValue("word/document.xml").decodeToString()
        val styles = parts(made).getValue("word/styles.xml").decodeToString()
        val ids = Regex("""w:styleId="([^"]*)"""").findAll(styles).map { it.groupValues[1] }.toList()
        assertEquals(ids.size, ids.map(String::lowercase).toSet().size)
        assertTrue("$ids", ids.containsAll(listOf("Normal", "Heading1", "Title")))
        for (part in listOf("<w:tbl>", "<w:b/>", "<w:sectPr")) assertTrue(part, part in document)
        for ((name, bytes) in parts(made)) if (name.endsWith(".xml") || name.endsWith(".rels")) DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(bytes.inputStream())
    }

    @Test fun knowsWhatIsNoOldDocument() {
        assertFalse(OldWord.isOldWord(new))
        // Protected with a password, a DOCX is in the same kind of file.
        assertFalse(OldWord.isOldWord(File("src/androidTest/assets/locked.docx")))
        assertFalse(OldWord.isOldWord(folder.newFile("empty.doc")))
    }

    /** Anyone may have made the file: whatever is in it, nothing worse than an [IOException] may happen. */
    @Test fun damagedDocumentsAreHarmless() {
        val good = old.readBytes()
        val file = folder.newFile("bad.doc")
        val made = folder.newFile("bad.docx")
        val random = Random(1997)
        var read = 0
        repeat(400) { n ->
            val bad = good.copyOf(if (n % 5 == 0) random.nextInt(512, good.size) else good.size)
            repeat(random.nextInt(1, 40)) { bad[random.nextInt(bad.size)] = random.nextInt().toByte() }
            file.writeBytes(bad)
            try {
                OldWord.convert(file, made)
                read++
            } catch (_: IOException) {
                // As it should be.
            }
        }
        assertTrue("$read", read in 1..399)
    }

    @Test fun findsPartsHoweverTheirNamesAreWritten() {
        val bytes = old.readBytes()
        val name = "WordDocument".toByteArray(Charsets.UTF_16LE)
        val at = (0..bytes.size - name.size).first { i -> name.indices.all { bytes[i + it] == name[it] } }
        "worddocument".toByteArray(Charsets.UTF_16LE).copyInto(bytes, at)
        assertTrue(OldWord.isOldWord(folder.newFile("small.doc").apply { writeBytes(bytes) }))
    }
}
