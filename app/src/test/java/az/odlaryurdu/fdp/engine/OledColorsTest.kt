package az.odlaryurdu.fdp.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OledColorsTest {
    private val colors = listOf(0x000000, 0xFFFFFF, 0x808080, 0xC0C0C0, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0x000080, 0xB00000, 0xCCE5FF, 0xFFCCCC, 0x4472C4)

    @Test fun blackOnWhiteBecomesWhiteOnBlack() {
        assertEquals(0xFFFFFF, OledColors.letter(0))
        assertEquals(0, OledColors.area(0xFFFFFF, isPaper = true))
        assertEquals(0, OledColors.area(0xFFFFFF, isPaper = false))
        assertEquals("light letters stay", 0xFFFFFF, OledColors.letter(0xFFFFFF))
    }

    /** As the WCAG reckons it: 4.5 is enough for any text. */
    @Test fun everythingCanBeRead() {
        fun contrast(a: Int, b: Int) = listOf(a, b).map(OledColors::luminance).sorted().let { (dark, light) -> (light + 0.05f) / (dark + 0.05f) }
        for (c in colors) {
            assertTrue("letters ${c.toString(16)}", contrast(OledColors.letter(c), 0) >= 5.5f)
            assertTrue("on ${c.toString(16)}", contrast(0xFFFFFF, OledColors.area(c, isPaper = false)) >= 3.5f)
            assertTrue("line ${c.toString(16)}", contrast(OledColors.line(c), 0) >= 1.4f)
        }
    }

    /** The colours of circuit diagrams: dark red once became pink, and blue lines could not be seen. */
    @Test fun strongColoursStayStrong() {
        for (c in listOf(0x880000, 0xCC0000, 0x008800, 0x0000FF, 0x000080, 0x800080)) for (new in listOf(OledColors.letter(c), OledColors.line(c))) {
            val name = "${c.toString(16)} ${new.toString(16)}"
            assertTrue("$name is no pastel", OledColors.spread(new) >= 160)
            assertTrue("$name can be seen", OledColors.luminance(new) > 0.2f)
        }
        val red = OledColors.line(0x880000)
        assertTrue("red and not pink: ${red.toString(16)}", red shr 16 > 0xF0 && (red shr 8 and 0xFF) < 0x50 && (red and 0xFF) < 0x50)
        assertEquals("greys have no hue", 0, OledColors.spread(OledColors.letter(0x606060)))
        assertEquals("what is bright enough stays", 0xFFFF00, OledColors.letter(0xFFFF00))
    }

    @Test fun huesStay() {
        fun order(c: Int) = listOf(c shr 16 and 0xFF, c shr 8 and 0xFF, c and 0xFF).let { v -> v.indexOf(v.max()) }
        for (c in listOf(0xB00000, 0x006000, 0x000080, 0xFFCCCC, 0xCCE5FF, 0x4472C4)) {
            for (new in listOf(OledColors.letter(c), OledColors.line(c), OledColors.area(c, isPaper = false))) assertEquals(c.toString(16) + " " + new.toString(16), order(c), order(new))
        }
    }
}
