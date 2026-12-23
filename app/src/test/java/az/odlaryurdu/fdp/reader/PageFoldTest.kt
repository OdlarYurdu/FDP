package az.odlaryurdu.fdp.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Matrix
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.ui.mirror
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class PageFoldTest {
    private val sheet = PRect(100f, 50f, 500f, 650f)
    private val pulls = listOf(-1f, -0.4f, 0f, 0.4f, 1f)

    private fun forAll(check: (PageFold, freeRight: Boolean, turned: Float) -> Unit) {
        for (right in listOf(true, false)) for (pull in pulls) for (i in 0..100) check(PageFold(sheet, right, i / 100f, pull), right, i / 100f)
    }

    @Test
    fun startsFlatAndEndsTurnedOver() = forAll { fold, right, turned ->
        val free = if (right) sheet.x1 else sheet.x0
        val spine = if (right) sheet.x0 else sheet.x1
        if (turned == 0f) for (y in listOf(50f, 300f, 650f)) assertTrue(fold.side(PPoint(free, y)) < 0.2f)
        if (turned == 1f) for (y in listOf(50f, 300f, 650f)) {
            assertEquals(0f, fold.side(PPoint(spine, y)), 0.01f)
            assertEquals(2 * spine - free, fold.over(PPoint(free, y)).x, 0.01f)
        }
    }

    /** Paper neither stretches nor tears: what is at the spine stays there, and the free corners stay within reach. */
    @Test
    fun staysBoundAtTheSpine() = forAll { fold, right, _ ->
        val free = if (right) sheet.x1 else sheet.x0
        val spine = if (right) sheet.x0 else sheet.x1
        for (y in listOf(50f, 650f)) {
            assertTrue(fold.side(PPoint(spine, y)) <= 0.01f)
            val now = fold.over(PPoint(free, y))
            for (at in listOf(50f, 650f)) {
                val reach = hypot(free - spine, y - at)
                if (fold.side(PPoint(free, y)) > 0) assertTrue(hypot(now.x - spine, now.y - at) <= reach + 0.01f)
            }
        }
    }

    @Test
    fun followsTheFingerWithoutJumps() {
        for (pull in pulls) {
            var last = PageFold(sheet, true, 0f, pull).at.x
            for (i in 1..100) PageFold(sheet, true, i / 100f, pull).at.x.let {
                assertTrue(last - it in 3.9f..4.1f || i == 1)
                last = it
            }
        }
        // From the lower to the upper corner the fold only tilts.
        val a = PageFold(sheet, true, 0.5f, 0.001f)
        val b = PageFold(sheet, true, 0.5f, -0.001f)
        for (y in listOf(50f, 650f)) assertEquals(a.over(PPoint(500f, y)).x, b.over(PPoint(500f, y)).x, 1f)
    }

    /** The two parts make up the whole, and neither reaches over the fold. */
    @Test
    fun cutsAlongTheFold() = forAll { fold, _, _ ->
        fun area(p: List<PPoint>) = p.indices.sumOf { i -> p[(i + 1) % p.size].let { q -> (p[i].x * q.y - q.x * p[i].y).toDouble() } } / 2
        val whole = listOf(PPoint(100f, 50f), PPoint(500f, 50f), PPoint(500f, 650f), PPoint(100f, 650f))
        val flat = fold.cut(whole, turnedSide = false)
        val over = fold.cut(whole, turnedSide = true)
        assertTrue(flat.all { fold.side(it) < 0.05f } && over.all { fold.side(it) > -0.05f })
        assertEquals(area(whole), area(flat) + area(over), 5.0)
        assertTrue(flat.size <= 6 && over.size <= 6)
    }

    @Test
    fun drawsWhereThePaperIs() = forAll { fold, _, _ ->
        val m = Matrix().apply { mirror(fold.at.x, fold.at.y, fold.nx, fold.ny) }
        val p = fold.over(PPoint(420f, 610f))
        val q = m.map(Offset(420f, 610f))
        assertEquals(p.x, q.x, 0.05f)
        assertEquals(p.y, q.y, 0.05f)
        // The back is mirrored twice: at the spine first.
        val twice = Matrix().apply {
            mirror(100f, 0f, 1f, 0f)
            mirror(fold.at.x, fold.at.y, fold.nx, fold.ny)
        }
        val r = twice.map(Offset(-220f, 610f))
        assertEquals(p.x, r.x, 0.05f)
        assertEquals(p.y, r.y, 0.05f)
    }
}
