package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.engine.PPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/** Photos are computed here with a real perspective, so that the right answer is known exactly. */
class ScanMathTest {
    private val w = 240
    private val h = 320

    private fun rgb(r: Double, g: Double, b: Double): Int {
        fun c(v: Double) = v.toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
    }

    private fun picture(w: Int = this.w, h: Int = this.h, noise: Double = 3.0, color: (Double, Double) -> DoubleArray): Pixels {
        val random = Random(5)
        return Pixels(w, h, IntArray(w * h) {
            val c = color((it % w + 0.5) / w, (it / w + 0.5) / h)
            val n = random.nextGaussian() * noise
            rgb(c[0] + n, c[1] + n, c[2] + n)
        })
    }

    /** An A4 page with lines of text and a blue and green picture; [u] and [v] go from 0 to 1. */
    private fun page(u: Double, v: Double): DoubleArray {
        if (u in 0.1..0.6 && v in 0.42..0.6) return if (v < 0.52) doubleArrayOf(110.0, 165.0, 225.0) else doubleArrayOf(60.0, 130.0, 60.0)
        val text = u in 0.08..0.92 && v in 0.06..0.94 && v * 40 % 1 < 0.45 && (u * 53 % 1 < 0.6)
        return if (text) doubleArrayOf(40.0, 40.0, 45.0) else doubleArrayOf(236.0, 236.0, 234.0)
    }

    /** A camera with a focal length of 1.2 picture heights looks at a sheet that is turned and tilted. */
    private class Shot(val w: Int, val h: Int, tilt: Double, turn: Double, val distance: Double) {
        private val f = 1.2 * h
        private val ct = cos(tilt)
        private val st = sin(tilt)
        private val cz = cos(turn)
        private val sz = sin(turn)

        fun toPhoto(u: Double, v: Double): PPoint {
            val x0 = (u - 0.5) * A4
            val y0 = v - 0.5
            val x = x0 * cz - y0 * sz
            val y1 = x0 * sz + y0 * cz
            val z = distance + y1 * st
            return PPoint(((f * x / z + w / 2.0) / w).toFloat(), ((f * y1 * ct / z + h / 2.0) / h).toFloat())
        }

        /** Place on the sheet that a point of the photo shows. */
        fun toSheet(px: Double, py: Double): Pair<Double, Double> {
            val a = (px * w - w / 2.0) / f
            val b = (py * h - h / 2.0) / f
            val y1 = b * distance / (ct - b * st)
            val x = a * (distance + y1 * st)
            return (x * cz + y1 * sz) / A4 + 0.5 to (-x * sz + y1 * cz) + 0.5
        }

        val corners get() = listOf(toPhoto(0.0, 0.0), toPhoto(1.0, 0.0), toPhoto(1.0, 1.0), toPhoto(0.0, 1.0))
    }

    /** Taken three times as large and averaged, as the app does it: edges are soft then, not jagged. */
    private fun photo(shot: Shot, desk: DoubleArray, shadow: Boolean = true) = small(picture(shot.w * 3, shot.h * 3, 9.0) { x, y ->
        val (u, v) = shot.toSheet(x, y)
        val c = if (u in 0.0..1.0 && v in 0.0..1.0) page(u, v) else desk
        // Light falls off to one side, and the phone throws a hard shadow.
        val light = (1 - 0.35 * x) * if (shadow && x + 0.3 * y > 0.85) 0.62 else 1.0
        doubleArrayOf(c[0] * light, c[1] * light * 0.96, c[2] * light * 0.85)
    }, 3)

    private fun assertCorners(real: List<PPoint>, found: List<PPoint>?) {
        assertNotNull("no sheet found", found)
        real.zip(found!!).forEach { (r, f) ->
            assertEquals("$real $found", r.x, f.x, 0.012f)
            assertEquals("$real $found", r.y, f.y, 0.012f)
        }
    }

    private val brown = doubleArrayOf(105.0, 75.0, 50.0)

    @Test fun findsTheSheetInSpiteOfShadows() {
        for (turn in listOf(-0.25, 0.0, 0.15)) for (tilt in listOf(0.0, 0.5)) {
            val shot = Shot(w, h, tilt, turn, 1.85)
            assertCorners(shot.corners, ScanMath.findPaper(photo(shot, brown)))
        }
    }

    /** With a corner outside the photo it may give up, but it must not invent a side. */
    @Test fun doesNotGuessWhenACornerIsMissing() {
        for (distance in listOf(1.3, 1.5, 1.65)) {
            val shot = Shot(w, h, 0.5, -0.25, distance)
            ScanMath.findPaper(photo(shot, brown))?.let { assertCorners(shot.corners.map { c -> PPoint(c.x.coerceIn(0f, 1f), c.y.coerceIn(0f, 1f)) }, it) }
        }
    }

    @Test fun findsTheSheetOnALightDesk() = Shot(w, h, 0.2, 0.05, 1.6).let {
        assertCorners(it.corners, ScanMath.findPaper(photo(it, doubleArrayOf(178.0, 172.0, 165.0))))
    }

    @Test fun keepsTheProportionsOfTheSheet() {
        for (tilt in listOf(0.0, 0.35, 0.7)) {
            val q = Shot(w, h, tilt, 0.1, 1.8).corners.map { PPoint(it.x * w, it.y * h) }
            assertEquals("tilt $tilt", A4.toFloat(), ScanMath.aspect(q, w, h), 0.02f)
        }
    }

    private fun landscape(x: Double, y: Double): DoubleArray = when {
        y > 0.55 + 0.08 * sin(x * 7) -> doubleArrayOf(70.0 + 40 * sin(x * 40), 125.0, 55.0)
        (x - 0.75) * (x - 0.75) + (y - 0.2) * (y - 0.2) < 0.006 -> doubleArrayOf(255.0, 240.0, 170.0)
        else -> doubleArrayOf(90 + 110 * y, 150 + 70 * y, 225.0)
    }

    /** What used to go wrong: ordinary photos were cut and bent along whatever was bright in them. */
    @Test fun leavesOrdinaryPhotosAlone() {
        val white = doubleArrayOf(236.0, 238.0, 240.0)
        val photos = mapOf(
            "landscape" to picture { x, y -> landscape(x, y) },
            "white sky" to picture { x, y -> if (y < 0.4 - 0.15 * x) white else landscape(x, y) },
            "plate" to picture { x, y -> if ((x - 0.5) * (x - 0.5) + (y - 0.5) * (y - 0.5) * 1.8 < 0.09) white else brown },
            "person at a wall" to picture { x, y ->
                val wall = 1 - 0.25 * x
                when {
                    y > 0.6 && x in 0.2..0.8 -> doubleArrayOf(60.0, 80.0, 140.0)
                    (x - 0.5) * (x - 0.5) * 3 + (y - 0.38) * (y - 0.38) < 0.04 -> doubleArrayOf(205.0, 160.0, 130.0)
                    else -> doubleArrayOf(222 * wall, 219 * wall, 212 * wall)
                }
            },
        )
        for ((name, p) in photos) {
            assertNull(name, ScanMath.findPaper(p))
            assertFalse(name, ScanMath.looksLikeDocument(p))
        }
        val p = photos.getValue("landscape")
        assertTrue("cleaning must not touch it", ScanMath.clean(p).data.contentEquals(p.data))
    }

    @Test fun doesNotCutAPageThatFillsThePhoto() {
        val p = picture(720, 960) { x, y -> page(0.02 + 0.96 * x, 0.02 + 0.96 * y).let { c -> DoubleArray(3) { k -> c[k] * (1 - 0.3 * x) } } }
        assertNull(ScanMath.findPaper(small(p, 3)))
        assertTrue(ScanMath.looksLikeDocument(p))
    }

    private fun small(p: Pixels, k: Int) = Pixels(p.w / k, p.h / k, IntArray(p.w / k * (p.h / k)) { i ->
        val x = i % (p.w / k) * k
        val y = i / (p.w / k) * k
        val c = (0 until k * k).map { p.data[(y + it / k) * p.w + x + it % k] }
        rgb(c.sumOf { it shr 16 and 0xFF }.toDouble() / c.size, c.sumOf { it shr 8 and 0xFF }.toDouble() / c.size, c.sumOf { it and 0xFF }.toDouble() / c.size)
    })

    @Test fun cleansThePaperAndKeepsThePicture() {
        val p = picture(720, 960) { x, y ->
            val light = (1 - 0.35 * x) * if (x > 0.7) 0.65 else 1.0
            page(x, y).let { doubleArrayOf(it[0] * light, it[1] * light * 0.95, it[2] * light * 0.8) }
        }
        val c = ScanMath.clean(p)
        fun mean(u: ClosedFloatingPointRange<Double>, v: ClosedFloatingPointRange<Double>): List<Double> {
            val all = (0 until p.w * p.h).filter { (it % p.w + 0.5) / p.w in u && (it / p.w + 0.5) / p.h in v }.map { c.data[it] }
            return listOf(16, 8, 0).map { s -> all.sumOf { it shr s and 0xFF }.toDouble() / all.size }
        }
        // Lit and shaded margins are both white, without the yellow of the lamp.
        for (margin in listOf(mean(0.01..0.06, 0.1..0.9), mean(0.94..0.99, 0.1..0.9))) assertTrue("$margin", margin.all { it > 245 })
        // The sky in the picture stays blue and does not fade.
        val sky = mean(0.15..0.55, 0.45..0.5)
        assertEquals(110.0 * 255 / 236, sky[0], 22.0)
        assertEquals(165.0 * 255 / 236, sky[1], 22.0)
        assertEquals(225.0 * 255 / 236, sky[2], 22.0)
    }

    private companion object {
        const val A4 = 0.7071
    }
}
