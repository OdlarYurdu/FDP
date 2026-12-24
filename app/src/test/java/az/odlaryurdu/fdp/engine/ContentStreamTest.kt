package az.odlaryurdu.fdp.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class ContentStreamTest {

    private val before = "BT /F1 12 Tf 1 0 0 1 50 700 Tm (before) Tj ET\n"
    private val colour = "q 1 1 0 rg 90 695 60 16 re f Q\n"
    private val after = "BT /F1 12 Tf 1 0 0 1 160 700 Tm (after) Tj ET\n"

    private fun rest(stream: String, area: PRect?): String =
        ContentStream(stream.toByteArray()).slotAfter(PPoint(55f, 700f), area)!!.let { stream.substring(it.offset).trim() }

    @Test fun textComesAfterTheColourBehindIt() {
        val stream = before + colour + after
        assertEquals("Q\n$after".trim(), rest(stream, PRect(91f, 698f, 140f, 708f)))
        assertEquals("Q\n$after".trim(), rest(stream.replace("90 695 60 16 re", "90 695 m 150 695 l 150 711 l 90 711 l h"), PRect(91f, 698f, 140f, 708f)))
    }

    @Test fun colourElsewhereOrBehindTheNextTextDoesNotMatter() {
        assertEquals("ET\n$colour$after".trim(), rest(before + colour + after, PRect(91f, 500f, 140f, 510f)))
        assertEquals("ET\n$after$colour".trim(), rest(before + after + colour, PRect(91f, 698f, 140f, 708f)))
    }

    @Test fun glyphsCanStandForSeveralLetters() {
        val letters = mapOf(3 to "ti", 4 to "a", 9 to "\uD835\uDC65", 12 to "ffi")
        assertEquals(letters, UnicodeTable.read(UnicodeTable.write(letters)))
        assertEquals(mapOf(1 to "fa", 2 to "fb"), UnicodeTable.read("1 beginbfrange <0001> <0002> <00660061> endbfrange"))
    }
}
