package az.odlaryurdu.fdp.scan

import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Pixels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class SteadyTest {
    private val sheet = listOf(PPoint(0.1f, 0.1f), PPoint(0.9f, 0.12f), PPoint(0.88f, 0.9f), PPoint(0.12f, 0.88f))

    /** Paragraphs with lines of different length, for every [seed] another page. */
    private fun page(seed: Long): Pixels {
        val r = Random(seed)
        val ends = List(40) { if (r.nextInt(4) == 0) 0.0 else 0.35 + r.nextDouble() * 0.5 }
        return Pixels(480, 640, IntArray(480 * 640) { i ->
            val x = i % 480 / 480.0
            val y = i / 480 / 640.0
            val line = ((y - 0.15) / 0.7 * 40)
            val ink = line >= 0 && line < 40 && line % 1 < 0.6 && x > 0.18 && x < ends[line.toInt()]
            if (ink) 0xff505050.toInt() else 0xffe0e0e0.toInt()
        })
    }

    private fun moved(by: Float) = sheet.map { PPoint(it.x + by, it.y) }

    /** Shows the camera a page for [ms] and tells whether it would take a photo. */
    private fun Steady.shoots(from: Long, ms: Long, page: Pixels, corners: (Long) -> List<PPoint>? = { sheet }): Boolean {
        for (t in from until from + ms step 100) if (look(t, page, corners(t)) == Steady.State.SHOOT) return true.also { taken() }
        return false
    }

    @Test fun shootsOnceForEveryPage() {
        val s = Steady()
        assertFalse(s.shoots(0, 800, page(1)))
        assertTrue(s.shoots(800, 500, page(1)))
        assertFalse("the same page again", s.shoots(2000, 5000, page(1)))
        assertEquals(Steady.State.DONE, s.look(7000, page(1), moved(0.03f)))
        assertTrue("the next page at the same place", s.shoots(7100, 1500, page(2)))
    }

    @Test fun waitsUntilTheHandIsStill() {
        val s = Steady()
        assertFalse(s.shoots(0, 4000, page(1)) { t -> moved(t % 1000 / 1000f * 0.08f) })
        assertTrue(s.shoots(4000, 1500, page(1)) { t -> moved(if (t % 200 == 0L) 0.004f else 0f) })
    }

    @Test fun forgivesASinglePictureWithoutASheet() {
        assertTrue(Steady().shoots(0, 1100, page(1)) { t -> sheet.takeIf { t != 500L } })
        assertFalse(Steady().shoots(0, 1100, page(1)) { t -> sheet.takeIf { t !in 300L..800L } })
    }

    /** A tap on "Retake" while the camera looks at the next page must not put that one in the place of the bad one. */
    @Test fun waitsForThePageThatIsTakenAgain() {
        val s = Steady()
        assertTrue(s.shoots(0, 1500, page(1)))
        assertTrue(s.shoots(2000, 1500, page(2)))
        s.again(same = false)
        assertFalse("still at the next page", s.shoots(4000, 5000, page(2)))
        assertFalse("moved, but still the next page", s.shoots(9000, 3000, page(2)) { moved(0.1f) })
        assertTrue("back at the bad page", s.shoots(12000, 1500, page(1)))
        s.again(same = true)
        assertFalse(s.shoots(14000, 3000, page(1)))
        assertTrue("held anew", s.shoots(17000, 1500, page(1)) { moved(0.1f) })
    }

    /** Opened again, the camera still knows the page it has taken, but the next one has to be held still anew. */
    @Test fun startsAnewWhenTheCameraIsOpenedAgain() {
        val s = Steady()
        assertTrue(s.shoots(0, 1500, page(1)))
        assertFalse(s.shoots(2000, 500, page(1)))
        s.rest()
        assertFalse("taken already", s.shoots(60_000, 3000, page(1)))
        assertFalse(s.shoots(64_000, 500, page(2)) { moved(0.1f) })
        s.rest()
        assertFalse("not held still yet", s.shoots(90_000, 800, page(2)) { moved(0.1f) })
        assertTrue(s.shoots(90_800, 500, page(2)) { moved(0.1f) })
    }

    @Test fun triesAgainAfterAFailure() {
        val s = Steady()
        assertTrue(s.shoots(0, 1500, page(1)))
        s.forget()
        assertTrue(s.shoots(2000, 1500, page(1)))
        // The same goes for a page that is chosen from the pages, whatever was asked for in the camera before.
        s.again(same = false)
        s.forget()
        assertTrue(s.shoots(4000, 1500, page(1)))
    }
}
