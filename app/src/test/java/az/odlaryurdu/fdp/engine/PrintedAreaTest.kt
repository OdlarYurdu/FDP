package az.odlaryurdu.fdp.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class PrintedAreaTest {
    private val w = 300
    private val h = 420

    private fun page(paper: Int, noise: Int = 0) = Random(1).let { r -> ByteArray(w * h) { (paper + r.nextInt(-noise, noise + 1)).coerceIn(0, 255).toByte() } }
    private fun ByteArray.fill(x0: Int, y0: Int, x1: Int, y1: Int, gray: Int = 20) = apply { for (y in y0 until y1) for (x in x0 until x1) this[y * w + x] = gray.toByte() }

    @Test fun findsTextOnWhiteAndOnColouredPaper() {
        val text = intArrayOf(40, 50, 260, 300)
        assertArrayEquals(text, printedArea(page(255).fill(40, 50, 260, 300), w, h, w))
        assertArrayEquals(text, printedArea(page(225, 12).fill(40, 50, 260, 300, 60), w, h, w))
        // White letters on black paper.
        assertArrayEquals(intArrayOf(80, 100, 200, 200), printedArea(page(10).fill(80, 100, 200, 200, 240), w, h, w))
    }

    @Test fun ignoresSpecksAndDarkEdgesOfAScan() {
        val scan = page(235, 8).fill(0, 0, 4, h).fill(0, h - 5, w, h).fill(20, 20, 21, 21).fill(290, 400, 291, 401).fill(60, 80, 240, 300)
        assertArrayEquals(intArrayOf(60, 80, 240, 300), printedArea(scan, w, h, w))
    }

    @Test fun keepsPicturesThatReachTheEdge() {
        assertArrayEquals(intArrayOf(0, 0, w, 150), printedArea(page(255).fill(0, 0, w, 150), w, h, w))
    }

    @Test fun anEmptyPageHasNoArea() {
        assertNull(printedArea(page(255), w, h, w))
        assertNull(printedArea(page(230, 10), w, h, w))
    }
}
