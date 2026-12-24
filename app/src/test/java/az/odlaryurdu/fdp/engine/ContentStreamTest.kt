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

    /** What is written into a part with a text of its own would never be read again. */
    @Test fun textStaysOutOfPartsThatAreReadAsSomethingElse() {
        val stream = "BT /F1 12 Tf 1 0 0 1 50 700 Tm (before) Tj /Span <</ActualText <FEFF0009>>> BDC ( ) Tj EMC ET"
        assertEquals("/Span <</ActualText <FEFF0009>>> BDC ( ) Tj EMC ET", rest(stream, null))
        val within = "/Span <</ActualText (x)>> BDC BT /F1 12 Tf 1 0 0 1 50 700 Tm (before) Tj ET EMC\n$after"
        assertEquals(after.trim(), rest(within, null))
        // Other marks do no harm.
        val plain = "/P <</MCID 0>> BDC BT /F1 12 Tf 1 0 0 1 50 700 Tm (before) Tj ET EMC"
        assertEquals("ET EMC", rest(plain, null))
    }

    /** Only the equations that this app makes itself get into a Word document. */
    @Test fun equationsFromAFileAreChecked() {
        fun kept(omml: String) = az.odlaryurdu.fdp.engine.word.Written.of(omml)?.with("")
        val font = "<w:rPr><w:rFonts w:ascii=\"Cambria Math\" w:hAnsi=\"Cambria Math\"/></w:rPr>"
        val good = "<m:nary><m:naryPr><m:chr m:val=\"∫\"/></m:naryPr><m:e><m:r><m:rPr><m:sty m:val=\"i\"/></m:rPr>$font<m:t xml:space=\"preserve\">a &lt; b</m:t></m:r></m:e></m:nary>"
        assertEquals(good, kept("<m:oMath xmlns:m=\"m\">$good</m:oMath>"))
        assertEquals("a < b", az.odlaryurdu.fdp.engine.word.Written.of(good)?.text)
        for (bad in listOf("", "text", "<m:r><m:t>x</m:r></m:t>", "<m:r>", "<w:p/>", "<m:r><m:t>&evil;</m:t></m:r>", "<m:r onclick=\"x\"/>", "<m:r><m:t>x</m:t></m:r><script/>", "$good</m:oMath><w:p/>")) assertEquals(bad, null, kept(bad))
    }

    @Test fun glyphsCanStandForSeveralLetters() {
        val letters = mapOf(3 to "ti", 4 to "a", 9 to "\uD835\uDC65", 12 to "ffi")
        assertEquals(letters, UnicodeTable.read(UnicodeTable.write(letters)))
        assertEquals(mapOf(1 to "fa", 2 to "fb"), UnicodeTable.read("1 beginbfrange <0001> <0002> <00660061> endbfrange"))
    }
}
