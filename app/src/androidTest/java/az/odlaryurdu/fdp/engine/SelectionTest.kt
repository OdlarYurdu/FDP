package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.Rect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.io.File

/** Selecting text with a finger, which never is exactly where it is meant to be. */
class SelectionTest {
    private lateinit var dir: File

    @get:Rule val engineThread = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                var failure: Throwable? = null
                PdfSession.newThread("engine-test") { failure = runCatching { base.evaluate() }.exceptionOrNull() }.apply { start(); join() }
                failure?.let { throw it }
            }
        }
    }

    @Before fun setUp() { dir = File(TestEnv.tempDir, "l${System.nanoTime()}").apply { mkdirs() } }
    @After fun tearDown() { dir.deleteRecursively() }

    /** A table: numbers, names and points in columns, 14 pt from row to row. */
    private val names = listOf(
        "Classification of radar transmitters", "Types of antennas", "Purpose and applications of Surface Movement Radar (SMR)",
        "Active radar method, its principle", "Passive radar method", "Radar range parameters",
    )

    private fun page(rows: List<List<Pair<Int, String>>>, rotate: Int = 0, step: Int = 14): PdfSession {
        val pdf = PDFDocument()
        val res = pdf.newDictionary().apply { put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) }) }
        val body = rows.withIndex().joinToString("\n") { (i, row) ->
            row.joinToString("\n") { (x, t) -> "BT /F1 10 Tf $x ${742 - i * step} Td (${t.replace("(", "\\(").replace(")", "\\)")}) Tj ET" }
        }
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), rotate, res, body))
        val file = File(dir, "in${System.nanoTime()}.pdf")
        pdf.save(file.path, "")
        pdf.destroy()
        return PdfSession.open(file, null, TestEnv.fonts)
    }

    private fun table() = page(names.mapIndexed { i, n -> listOf(40 to "${45 + i}.", 80 to n, 480 to "10 b") })

    private fun PdfSession.find(text: String) = search(0, text, SearchOptions(matchCase = true)).first().quads.first().bounds

    @Test fun aWordIsFoundWhereverTheFingerIsInItsRow() = table().use { s ->
        val l = s.pageText(0)
        for (word in listOf("transmitters", "antennas", "Surface", "Passive", "range")) {
            val b = s.find(word)
            for (dy in -6..6) for (part in listOf(0.05f, 0.5f, 0.95f)) {
                val at = PPoint(b.x0 + b.width * part, b.centerY + dy)
                assertEquals("$word $dy $part", word, l.wordAt(at, 20f)?.let(l::copy))
            }
        }
        // Beside the row, and where nothing is.
        val end = s.find("parameters")
        assertEquals("parameters", l.wordAt(PPoint(end.x1 + 10, end.centerY), 20f)?.let(l::copy))
        assertNull(l.wordAt(PPoint(end.x1 + 60, end.centerY), 20f))
        assertNull(l.wordAt(PPoint(300f, 600f), 20f))
    }

    @Test fun signsAroundAWordStayOutside() = table().use { s ->
        val l = s.pageText(0)
        fun at(text: String) = s.find(text).let { PPoint(it.centerX, it.centerY) }
        assertEquals("SMR", l.copy(l.wordAt(at("SMR"), 5f)!!))
        assertEquals("method", l.copy(l.wordAt(at("method,"), 5f)!!))
        assertEquals("(SMR", l.copy(l.wordAt(s.find("(SMR").let { PPoint(it.x0 + 1, it.centerY) }, 5f)!!))
    }

    @Test fun aFingerThatStraysStaysInItsRow() = table().use { s ->
        val l = s.pageText(0)
        val a = s.find("Purpose")
        val b = s.find("SMR")
        for (dy in -7..7) {
            // Both ends a little below the middle of the row used to select nothing.
            val from = l.wordAt(PPoint(a.centerX, a.centerY + dy.coerceIn(-5, 5)), 20f)!!
            val range = l.between(from, PPoint(b.centerX, b.centerY + dy), 4f, words = true)
            assertEquals("$dy", "Purpose and applications of Surface Movement Radar (SMR", l.copy(range!!))
            assertEquals(1, l.areas(range).size)
        }
        // Backwards, and by letters.
        val from = l.wordAt(PPoint(b.centerX, b.centerY), 20f)!!
        assertEquals("Radar (SMR", l.copy(l.between(from, s.find("Radar (SMR").let { PPoint(it.x0 + 12, it.centerY + 6) }, 4f, words = true)!!))
        assertEquals("Mov", l.copy(l.between(s.find("Mov").let { l.wordAt(PPoint(it.x0 + 2, it.centerY), 1f)!!.first.let { i -> i..i } }, s.find("Mov").let { PPoint(it.x1 - 1, it.centerY) }, 4f, words = false)!!))
    }

    @Test fun furtherDownOtherRowsFollow() = table().use { s ->
        val l = s.pageText(0)
        val from = s.find("method, its").let { l.wordAt(PPoint(it.x0 + 3, it.centerY), 20f)!! }
        val text = l.copy(l.between(from, s.find("range").let { PPoint(it.centerX, it.centerY) }, 4f, words = true)!!)
        assertTrue(text, text.startsWith("method, its principle") && text.endsWith("Radar range") && "Passive radar method" in text)
    }

    @Test fun theEndsMoveByLetters() = table().use { s ->
        val l = s.pageText(0)
        val b = s.find("antennas")
        val word = l.wordAt(PPoint(b.centerX, b.centerY), 5f)!!
        fun x(text: String) = s.find(text).x1
        assertEquals("ant", l.copy(l.upTo(word.first, PPoint(x("Types of ant") + 0.5f, b.centerY + 5))!!))
        assertEquals("of antennas", l.copy(l.upTo(word.last, PPoint(s.find("of antennas").x0 - 0.5f, b.centerY - 5))!!))
        // One end past the other: the letter that stays is never lost.
        assertEquals("Types of a", l.copy(l.upTo(word.first, PPoint(s.find("Types").x0 - 3, b.centerY))!!))
        assertEquals("a", l.copy(l.upTo(word.first, PPoint(b.x0 + 0.5f, b.centerY))!!))
    }

    @Test fun everythingAsMuPdfHasIt() {
        for (rotate in listOf(0, 90)) page(names.map { listOf(80 to it) }, rotate).use { s ->
            val l = s.pageText(0)
            val all = 0..<l.size
            assertEquals(names, l.copy(all).lines())
            assertEquals(s.plainText(0).trim(), l.text.trim())
            for (n in names) {
                val hit = s.find(n.substringBefore(" (")).let { PPoint(it.centerX, it.centerY) }
                val row = l.areas(all).single { it.bounds.contains(hit) }.bounds
                assertTrue("$rotate $row", if (rotate == 0) row.width > 80 && row.height < 20 else row.height > 80 && row.width < 20)
            }
        }
    }

    @Test fun whatIsReadHasItsPlace() = table().use { s ->
        val l = s.pageText(0)
        val at = l.text.indexOf("Surface Movement")
        val area = l.areasOfText(at..<at + "Surface Movement".length).single().bounds
        val hit = s.find("Surface Movement")
        assertTrue("$area $hit", kotlin.math.abs(area.x0 - hit.x0) < 1 && kotlin.math.abs(area.x1 - hit.x1) < 1 && area.contains(PPoint(hit.centerX, hit.centerY)))
        val word = l.wordAt(PPoint(hit.x0 + 2, hit.centerY), 5f)!!
        assertEquals("Surface", l.text.substring(l.placesOf(word)))
        // Below the third row the fourth is the first that can be seen.
        assertEquals(l.text.indexOf("48."), l.placeBelow(hit.y1 + 1))
        assertEquals(0, l.placeBelow(0f))
    }

    /** MuPDF makes a block of each line when they are far from each other, and then no sentence was read to its end. */
    @Test fun sentencesGoOnInLinesThatAreFarApart() = page(
        listOf(
            "1. Lift", "The wing of an aircraft pushes the air down, and because of that a force", "that points up appears. It grows with the square of the speed and with the",
            "Mach number as well.", "1.1 Units", "Speed", "Altitude", "Range",
        ).map { listOf(40 to it) }, step = 20,
    ).use { s ->
        val l = s.pageText(0)
        assertTrue(l.text, "a force\nthat points up" in l.text && "with the\nMach number as well.\n\n1.1" in l.text)
        // Headings and short entries stay on their own.
        assertTrue(l.text, l.text.startsWith("1. Lift\n\nThe wing") && "1.1 Units\n\nSpeed\n\nAltitude\n\nRange" in l.text)
        for (word in listOf("Lift", "wing", "points", "Mach", "Altitude", "Range")) {
            val at = l.text.indexOf(word)
            val hit = s.find(word)
            val area = l.areasOfText(at..<at + word.length).single().bounds
            assertTrue("$word $area $hit", kotlin.math.abs(area.x0 - hit.x0) < 1 && area.contains(PPoint(hit.centerX, hit.centerY)))
            assertEquals(word, l.text.substring(l.placesOf(l.wordAt(PPoint(hit.centerX, hit.centerY), 5f)!!)))
        }
    }

    @Test fun anEmptyPageHasNothing() = page(emptyList()).use { s ->
        val l = s.pageText(0)
        assertNull(l.wordAt(PPoint(100f, 100f), 500f))
        assertEquals(0, l.size)
        assertEquals(0, l.placeBelow(10f))
        assertTrue(l.areasOfText(0..3).isEmpty())
        assertNotNull(l.text)
    }
}
