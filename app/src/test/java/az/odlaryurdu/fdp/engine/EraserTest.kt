package az.odlaryurdu.fdp.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class EraserTest {
    private fun line(vararg xy: Float) = xy.toList().chunked(2).map { (x, y) -> PPoint(x, y) }
    private fun List<List<PPoint>>.rounded() = map { part -> part.map { PPoint(round(it.x * 100) / 100, round(it.y * 100) / 100) } }

    @Test fun cutsAHole() {
        val parts = erased(line(0f, 0f, 100f, 0f), line(50f, 0f), 10f)!!
        assertEquals(listOf(0f, 40f, 60f, 100f), parts.rounded().flatten().map { it.x })
    }

    @Test fun leavesWhatItDoesNotTouch() {
        assertNull(erased(line(0f, 0f, 100f, 0f), line(50f, 10.5f), 10f))
        assertNull(erased(line(0f, 0f, 100f, 0f), line(120f, -50f, 120f, 50f), 10f))
        assertNull(erased(line(5f, 5f), line(50f, 5f), 10f))
    }

    @Test fun takesEndsAndDots() {
        assertEquals(listOf(line(0f, 0f, 50f, 0f, 80f, 0f)), erased(line(0f, 0f, 50f, 0f, 100f, 0f), line(90f, 0f, 130f, 0f), 10f)!!.rounded())
        assertEquals(emptyList<List<PPoint>>(), erased(line(5f, 5f), line(8f, 5f), 10f))
        assertEquals(emptyList<List<PPoint>>(), erased(line(5f, 5f, 5.1f, 5f), line(8f, 5f), 10f))
        assertEquals(emptyList<List<PPoint>>(), erased(line(0f, 0f, 20f, 0f, 0f, 1f), line(-5f, 0f, 25f, 0f), 10f))
    }

    /** Ten letters of 10 × 12 at [y], the fifth of which is a space. */
    private fun letters(y: Float = 0f) = List(10) { i -> Letter(PQuad(PPoint(i * 10f, y), PPoint(i * 10f + 10, y), PPoint(i * 10f, y + 12), PPoint(i * 10f + 10, y + 12)), i == 4) }
    private val area = PQuad(PPoint(-1f, 0f), PPoint(101f, 0f), PPoint(-1f, 12f), PPoint(101f, 12f))
    private fun List<PQuad>?.ends() = this?.map { it.ul.x.roundToInt() to it.lr.x.roundToInt() }

    @Test fun takesWholeLettersOfAMark() {
        assertEquals(listOf(-1 to 60, 80 to 101), rubbed(area, line(70f, 6f), 7f, letters()).ends())
        // However small the eraser, the letter below it goes. The space beside a gap goes too.
        assertEquals(listOf(-1 to 40, 60 to 101), rubbed(area, line(52f, 1f), 1f, letters()).ends())
        assertEquals(listOf(-1 to 30, 50 to 101), rubbed(area, line(32f, 1f), 1f, letters()).ends())
        assertEquals(emptyList<PQuad>(), rubbed(area, line(-5f, 3f, 110f, 9f), 5f, letters()))
        // A scanned page has a mark but no letters.
        assertEquals(listOf(-1 to 43, 57 to 101), rubbed(area, line(50f, 6f), 7f, emptyList()).ends())
    }

    @Test fun sparesTheLinesBeside() {
        assertNull(rubbed(area, line(0f, 17f, 100f, 17f), 10f, letters()))
        assertNull(rubbed(area, line(0f, -5f, 100f, -5f), 10f, letters()))
        assertEquals(emptyList<PQuad>(), rubbed(area, line(0f, 14f, 100f, 14f), 10f, letters()))
        assertNull(rubbed(area, line(130f, 6f), 10f, letters()))
    }

    @Test fun marksGoInAnyDirection() {
        fun turned(p: PPoint) = PPoint(-p.y, p.x)
        fun turned(q: PQuad) = PQuad(turned(q.ul), turned(q.ur), turned(q.ll), turned(q.lr))
        val left = rubbed(turned(area), listOf(turned(PPoint(70f, 6f))), 7f, letters().map { Letter(turned(it.quad), it.isSpace) })!!
        assertEquals(listOf(-1 to 60, 80 to 101), left.map { it.ul.y.roundToInt() to it.lr.y.roundToInt() })
    }

    @Test fun touchesShapes() {
        val square = line(0f, 0f, 100f, 0f, 100f, 100f, 0f, 100f)
        assertTrue(touches(square, line(3f, 50f), 5f, isFull = false))
        assertTrue(!touches(square, line(50f, 50f), 5f, isFull = false))
        assertTrue(touches(square, line(50f, 50f), 5f, isFull = true))
        assertTrue(!touches(square, line(120f, 50f), 5f, isFull = true))
        assertTrue(touches(line(0f, 0f, 100f, 100f), line(50f, 53f), 5f, isFull = false))
        assertTrue(!touches(line(0f, 0f, 100f, 100f), line(50f, 90f), 5f, isFull = false))
    }

    /** Whatever the shapes, nothing under the eraser stays and nothing else goes. */
    @Test fun keepsExactlyWhatIsOutside() {
        val random = Random(7)
        repeat(300) { round ->
            fun scribble(n: Int) = generateSequence(PPoint(random.nextFloat() * 200, random.nextFloat() * 200)) {
                val turn = random.nextFloat() * 6.283f
                val step = random.nextFloat() * 40
                PPoint(it.x + step * cos(turn), it.y + step * sin(turn))
            }.take(n).toList()
            val stroke = scribble(12)
            val path = scribble(1 + round % 6)
            val reach = 3f + random.nextFloat() * 15
            val parts = erased(stroke, path, reach) ?: listOf(stroke)
            for ((a, b) in stroke.zipWithNext()) for (i in 0..20) {
                val p = PPoint(a.x + (b.x - a.x) * i / 20, a.y + (b.y - a.y) * i / 20)
                val away = if (path.size == 1) p.distanceTo(path[0]) else distanceToPolyline(p, path)
                if (away > reach + 0.6f) assertTrue("round $round: $p is gone", parts.any { distanceToPolyline(p, it) < 0.01f })
            }
            for (part in parts) for ((a, b) in part.zipWithNext()) for (i in 0..10) {
                val p = PPoint(a.x + (b.x - a.x) * i / 10, a.y + (b.y - a.y) * i / 10)
                assertTrue("round $round: $p is left", distanceToPolyline(p, path) > reach - 0.05f)
            }
        }
    }
}
