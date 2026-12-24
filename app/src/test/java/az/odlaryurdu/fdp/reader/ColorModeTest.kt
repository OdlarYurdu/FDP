package az.odlaryurdu.fdp.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorModeTest {
    /** What a colour of the page looks like, 0..255 each. */
    private fun ColorMode.shows(r: Int, g: Int, b: Int, comfort: Float = ColorMode.COMFORT_DEFAULT): List<Int> {
        val m = matrix(comfort)!!.values
        return (0..2).map { i -> (m[i * 5] * r + m[i * 5 + 1] * g + m[i * 5 + 2] * b + m[i * 5 + 4]).toInt().coerceIn(0, 255) }
    }

    @Test fun comfortHoldsBlueLightBack() {
        assertEquals(0, ColorMode.COMFORT.shows(255, 255, 255, comfort = 1f)[2])
        val (r, g, b) = ColorMode.COMFORT.shows(255, 255, 255)
        assertTrue("warm but not yellow: $r $g $b", r > g && g > b && r - g > (g - b) / 3 && b > 215)
        assertEquals("print stays black", listOf(0, 0, 0), ColorMode.COMFORT.shows(0, 0, 0))
        val steps = listOf(0.1f, 0.3f, 0.5f, 0.8f, 1f).map { ColorMode.COMFORT.shows(255, 255, 255, it)[2] }
        assertEquals(steps.sortedDescending(), steps)
    }

    @Test fun contrastTurnsEverythingPrintedBlack() {
        val mode = ColorMode.HIGH_CONTRAST
        for ((r, g, b) in listOf(Triple(255, 0, 0), Triple(0, 0, 255), Triple(0, 160, 0), Triple(160, 160, 160), Triple(90, 90, 90))) {
            assertEquals("$r $g $b", listOf(0, 0, 0), mode.shows(r, g, b))
        }
        assertEquals(listOf(255, 255, 255), mode.shows(240, 240, 240))
    }

    @Test fun oledPagesAreDrawnInTheirColors() {
        assertNull("a filter would change pictures too", ColorMode.OLED.matrix(1f))
        assertNull(ColorMode.NORMAL.matrix(1f))
    }

    @Test fun formerModesHaveASuccessor() {
        for (name in listOf("PAPER", "SEPIA", "NIGHT", "BLACK", "INVERT")) assertTrue(name, name in ColorMode.FORMER && ColorMode.entries.none { it.name == name })
    }
}
