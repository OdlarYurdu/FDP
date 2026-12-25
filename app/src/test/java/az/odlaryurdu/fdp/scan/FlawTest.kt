package az.odlaryurdu.fdp.scan

import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Pixels
import az.odlaryurdu.fdp.reader.ScanMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FlawTest {
    private fun corners(x0: Float, y0: Float, x1: Float, y1: Float) = listOf(PPoint(x0, y0), PPoint(x1, y0), PPoint(x1, y1), PPoint(x0, y1))
    private val good = corners(0.1f, 0.1f, 0.9f, 0.9f)

    /** A written sheet on a table with a pattern. [light] is that of the paper. */
    private fun photo(sheet: List<PPoint>, light: Int = 215): Pixels {
        val w = 600
        val h = 800
        return Pixels(w, h, IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val inside = x >= sheet[0].x * w && x < sheet[2].x * w && y >= sheet[0].y * h && y < sheet[2].y * h
            val grey = if (!inside) light / 2 * ((x / 5 + y / 7) % 3) / 3 else if (y % 24 in 8..12 && x % 9 < 6) light / 5 else light
            (0xff shl 24) or (grey * 0x010101)
        })
    }

    private fun flaw(q: List<PPoint>, photo: Pixels = photo(q), blurred: Boolean = false) = Flaw.of(photo, q, true, blurred)

    @Test fun aGoodPhotoHasNone() {
        assertNull(flaw(good))
        assertNull(flaw(corners(0.02f, 0.02f, 0.98f, 0.98f)))
        // A little from the side is how everybody takes photos.
        assertNull(flaw(listOf(PPoint(0.2f, 0.1f), PPoint(0.8f, 0.1f), PPoint(0.9f, 0.9f), PPoint(0.1f, 0.9f)), photo(good)))
    }

    @Test fun tellsWhatIsWrong() {
        assertEquals(Flaw.NO_PAGE, Flaw.of(photo(good), null, isDocument = false, blurred = false))
        assertEquals(Flaw.BLURRED, flaw(good, blurred = true))
        assertEquals(Flaw.DARK, flaw(good, photo(good, 60)))
        assertEquals(Flaw.CUT, flaw(corners(0.1f, 0.1f, 0.9f, 1f)))
        assertEquals(Flaw.SLANTED, flaw(listOf(PPoint(0.35f, 0.2f), PPoint(0.65f, 0.2f), PPoint(0.95f, 0.9f), PPoint(0.05f, 0.9f)), photo(good)))
        assertEquals(Flaw.FAR, flaw(corners(0.35f, 0.35f, 0.7f, 0.7f)))
    }

    @Test fun aSheetThatLeavesThePictureIsCutButAPictureFullOfPaperIsNot() {
        val cut = photo(corners(0.05f, 0.15f, 0.92f, 1f))
        assertEquals(true, ScanMath.looksLikeDocument(cut))
        assertEquals(Flaw.CUT, Flaw.of(cut, null, isDocument = true, blurred = false))
        assertNull(Flaw.of(photo(corners(0f, 0f, 1f, 1f)), null, isDocument = true, blurred = false))
    }
}
