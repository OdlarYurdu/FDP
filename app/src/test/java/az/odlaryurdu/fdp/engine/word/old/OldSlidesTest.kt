package az.odlaryurdu.fdp.engine.word.old

import az.odlaryurdu.fdp.word.WordFile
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

class OldSlidesTest {
    @get:Rule val folder = TemporaryFolder()

    private val old = File("src/androidTest/assets/teqdimat.ppt")
    private val new = File("src/androidTest/assets/teqdimat.pptx")

    private fun parts(file: File) = ZipFile(file).use { zip -> zip.entries().toList().associate { it.name to zip.getInputStream(it).readBytes() } }

    /** The words of slide [n], in any order: a table is a group of shapes in the old format. */
    private fun words(parts: Map<String, ByteArray>, n: Int) = parts.getValue("ppt/slides/slide$n.xml").decodeToString().split("</a:p>")
        .map { p -> Regex("<a:t>([^<]*)</a:t>").findAll(p).joinToString("") { it.groupValues[1] }.trim() }.filter(String::isNotEmpty).sorted()

    @Test fun keepsTheWordsAndTheirLooks() {
        val made = folder.newFile("a.pptx")
        assertTrue(OldSlides.isOldSlides(old))
        OldSlides.convert(old, made)
        assertTrue(WordFile.isSlides(made))
        WordFile.check(made)
        val (before, after) = parts(new) to parts(made)
        for (n in 1..6) assertEquals(words(before, n), words(after, n))
        assertFalse("ppt/slides/slide7.xml" in after)
        val slides = (1..6).map { after.getValue("ppt/slides/slide$it.xml").decodeToString() }
        for (part in listOf(""" b="1"""", """ i="1"""", """ u="sng"""", """typeface="Times New Roman"""", "<a:buChar ", "<p:grpSp>", "<p:pic>", "<a:custGeom>")) assertTrue(part, slides.any { part in it })
        // A form of which all points are in one place could not be seen.
        for (form in slides.flatMap { Regex("<a:custGeom>.*?</a:custGeom>").findAll(it).map(MatchResult::value) }) assertTrue(form, Regex("<a:pt [^>]*>").findAll(form).map { it.value }.distinct().count() > 1)
        // Everything that is named is there, and every part can be read.
        for ((name, bytes) in after) if (name.endsWith(".xml") || name.endsWith(".rels")) DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(bytes.inputStream())
        for ((name, bytes) in after) if (name.endsWith(".rels")) {
            val from = File("/" + name.substringBeforeLast("_rels/"))
            for (link in Regex("""<Relationship [^>]*>""").findAll(bytes.decodeToString()).map { it.value }) {
                if ("TargetMode=\"External\"" in link) continue
                val to = Regex(""" Target="([^"]*)"""").find(link)!!.groupValues[1]
                assertTrue("$name: $to", from.resolve(to).normalize().path.removePrefix("/") in after)
            }
        }
    }

    @Test fun knowsWhatIsNoOldPresentation() {
        val assets = File("src/androidTest/assets")
        for (name in listOf("teqdimat.pptx", "hesabat.doc", "hesabat.docx", "locked.docx")) assertFalse(name, OldSlides.isOldSlides(assets.resolve(name)))
        assertFalse(OldWord.isOldWord(old))
        assertFalse(OldSlides.isOldSlides(folder.newFile("empty.ppt")))
    }

    /** Anyone may have made the file: whatever is in it, nothing worse than an [IOException] may happen. */
    @Test fun damagedPresentationsAreHarmless() {
        val good = old.readBytes()
        val file = folder.newFile("bad.ppt")
        val made = folder.newFile("bad.pptx")
        val random = Random(2003)
        var read = 0
        repeat(400) { n ->
            val bad = good.copyOf(if (n % 5 == 0) random.nextInt(512, good.size) else good.size)
            repeat(random.nextInt(1, 60)) { bad[random.nextInt(bad.size)] = random.nextInt().toByte() }
            file.writeBytes(bad)
            try {
                OldSlides.convert(file, made)
                read++
            } catch (_: IOException) {
                // As it should be.
            }
        }
        assertTrue("$read", read in 1..399)
    }
}
