package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportTest {
    private val a4 = PRect(0f, 0f, 595f, 842f)
    private val wide = PRect(0f, 0f, 1684f, 1191f)

    private fun viewport(sizes: List<PRect> = List(10) { a4 }, flow: PageFlow = PageFlow.SINGLE, continuous: Boolean = true, rtl: Boolean = false) =
        Viewport().apply {
            resize(1080, 2000, 100f, 80f)
            configure(DocLayout(sizes, flow, rtl), continuous, ReadingPosition(0))
        }

    @Test fun rowsHaveTheSameWidthWhateverThePaper() {
        val l = DocLayout(listOf(a4, wide, a4))
        assertTrue(l.rows.all { it.right - it.left == DocLayout.WIDTH })
        assertEquals(1684f, l.boxOf(1).crop.width, 0f)
    }

    @Test fun facingLayouts() {
        fun rows(flow: PageFlow, rtl: Boolean = false) = DocLayout(List(5) { a4 }, flow, rtl).rows.map { r -> r.boxes.map { it.page } }
        assertEquals(listOf(listOf(0, 1), listOf(2, 3), listOf(4)), rows(PageFlow.FACING))
        assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3, 4)), rows(PageFlow.FACING_COVER))
        assertEquals(listOf(listOf(1, 0), listOf(3, 2), listOf(4)), rows(PageFlow.FACING, rtl = true))
    }

    @Test fun rowsBetweenFindsExactlyTheTouchedOnes() {
        val l = DocLayout(List(1000) { a4 })
        val r = l.rows[500]
        assertEquals(listOf(500), l.rowsBetween(r.top + 1, r.bottom - 1).map { it.index })
        assertEquals(listOf(499, 500), l.rowsBetween(l.rows[499].bottom - 1, r.top + 1).map { it.index })
        assertEquals(listOf(501), l.rowsBetween(r.bottom + 1, l.rows[501].top + 1).map { it.index })
        assertTrue(l.rowsBetween(l.height + 10, l.height + 20).isEmpty())
    }

    @Test fun startsBelowTheTopBarAndStopsAtTheEnds() {
        val v = viewport()
        val top = v.toScreen(v.layout.boxOf(0), PPoint(0f, 0f)).y
        assertTrue("page starts under the bar: $top", top >= 100f)
        assertEquals(500f, v.panBy(0f, 500f).y, 0.01f)
        v.panBy(0f, -1e7f)
        val bottom = v.toScreen(v.layout.boxOf(9), PPoint(0f, 842f)).y
        assertTrue("last page ends above the lower bar: $bottom", bottom <= 1920f)
        assertEquals(9, v.currentPage)
    }

    @Test fun betterKnownSizesMoveNothingOnScreen() {
        val real = List(20) { if (it < 2 || it == 13) wide else a4 }
        for (flow in PageFlow.entries) for (zoomed in listOf(false, true)) {
            val v = viewport(List(20) { a4 }, flow)
            v.moveTo(0f, -v.layout.boxOf(5).y * v.scale - 200f)
            if (zoomed) {
                v.zoomBy(2f, 200f, 900f)
                v.panBy(130f, -40f)
            }
            val page = v.currentPage
            fun place() = v.layout.boxOf(page).let { v.toScreen(it, PPoint(100f, 300f)) }
            val before = place()
            val height = v.layout.height
            v.refine(DocLayout(real, flow))
            assertTrue(v.layout.height != height)
            assertEquals(page, v.currentPage)
            assertEquals(before.x, place().x, 0.5f)
            assertEquals(before.y, place().y, 0.5f)
        }
        // A page that is being turned stays in hand.
        val book = viewport(List(20) { a4 }, continuous = false)
        book.showRow(5)
        book.swipe = -300f
        book.refine(DocLayout(real))
        assertEquals(-300f, book.swipe, 0f)
        assertEquals(5, book.currentPage)
    }

    @Test fun progressGoesFromTheStartToTheEnd() {
        val v = viewport()
        assertEquals(0f, v.progress, 0.001f)
        v.panBy(0f, -1e7f)
        assertEquals(1f, v.progress, 0.001f)
        val book = viewport(continuous = false)
        book.showRow(9)
        assertEquals(1f, book.progress, 0f)
        assertEquals(0f, viewport(listOf(a4), continuous = false).progress, 0f)
    }

    @Test fun zoomKeepsThePointUnderTheFingers() {
        val v = viewport()
        v.moveTo(0f, -3000f)
        val (box, before) = v.pageAt(600f, 900f)!!
        v.zoomBy(2.5f, 600f, 900f)
        val after = v.pageAt(600f, 900f)!!.second
        assertEquals(before.x, after.x, 0.1f)
        assertEquals(before.y, after.y, 0.1f)
        assertEquals(FitMode.FREE, v.fit)
        assertEquals(box.page, v.pageAt(600f, 900f)!!.first.page)
    }

    @Test fun rotationKeepsTheReadingPlace() {
        val v = viewport(List(50) { a4 })
        v.restore(ReadingPosition(20, 0.4f))
        val before = v.position()
        v.resize(2000, 1080, 100f, 80f)
        val after = v.position()
        assertEquals(before.page, after.page)
        assertEquals(before.fraction, after.fraction, 0.01f)
        assertEquals(1f, v.zoom, 0.001f)
    }

    @Test fun aSheetStaysInHandWhenTheBarsComeAndGo() {
        val v = viewport(continuous = false)
        v.showRow(3)
        v.swipe = -400f
        v.resize(1080, 2000, 0f, 0f)
        assertEquals(-400f, v.swipe, 0f)
        assertEquals(3, v.row)
        // On a turned phone it lies flat again.
        v.resize(2000, 1080, 0f, 0f)
        assertEquals(0f, v.swipe, 0f)
    }

    @Test fun theGapAboveAPageBelongsToThatPage() {
        val v = viewport()
        assertEquals(0, v.position().page)
        v.restore(ReadingPosition(4))
        assertEquals(4, v.position().page)
        assertEquals(4, v.currentPage)
    }

    @Test fun theSizeMayComeAfterTheDocument() {
        val v = Viewport()
        v.configure(DocLayout(List(10) { a4 }), true, ReadingPosition(6, 0.5f))
        assertEquals(6, v.currentPage)
        v.resize(1080, 2000, 100f, 80f)
        assertEquals(1f, v.zoom, 0.001f)
        assertEquals(6, v.position().page)
        assertEquals(0.5f, v.position().fraction, 0.01f)
    }

    @Test fun pagedModeShowsOneRowAndFitsIt() {
        val v = viewport(continuous = false)
        v.applyFit(FitMode.PAGE)
        v.showRow(3)
        assertEquals(listOf(3), v.visibleBoxes().map { it.page })
        assertEquals(3, v.currentPage)
        val r = v.toScreen(v.layout.boxOf(3), a4)
        assertTrue(r.y0 >= 99f && r.y1 <= 1921f && r.x0 >= 0f && r.x1 <= 1080f)
        assertNull(v.pageAt(5f, 5f))
    }

    @Test fun commonCropIsTheUnionOfTheSamples() {
        val sizes = List(20) { a4 }
        val samples = DocLayout.sampleForCrop(sizes).associateWith { PRect(60f + it, 70f, 500f, 700f + it) }
        val crops = DocLayout.commonCrops(sizes, samples)
        assertEquals(20, crops.size)
        assertEquals(60f, crops[0].x0, 0f)
        assertEquals(61f, crops[1].x0, 0f)
        assertTrue(samples.size <= 14 && crops[0].y1 >= 718f)
    }

    @Test fun oneFullPageDoesNotStopTheTrimmingOfTheOthers() {
        val sizes = List(20) { a4 }
        val text = PRect(60f, 70f, 500f, 700f)
        val crops = DocLayout.commonCrops(sizes, DocLayout.sampleForCrop(sizes).associateWith { if (it == 0) a4 else text })
        assertEquals(a4, crops[0])
        assertEquals(text, crops[2])
        assertEquals(text, crops[1])
        // An empty page follows the others, and a wide page seen later is not cut.
        val wide = PRect(20f, 70f, 580f, 700f)
        val later = DocLayout.commonCrops(sizes, List(20) { if (it == 4) null else if (it == 6) wide else text }.withIndex().associate { it.index to it.value })
        assertEquals(text, later[4])
        assertEquals(wide, later[6])
        assertEquals(text, later[8])
    }

    @Test fun aFewWordsAreNotBlownUp() {
        val c = DocLayout.commonCrops(listOf(a4), mapOf(0 to PRect(60f, 70f, 90f, 90f)))[0]
        assertEquals(a4.width * 0.45f, c.width, 0.1f)
        assertTrue(c.x0 <= 60f && c.x1 >= 90f && c.y0 <= 70f && c.y1 >= 90f && c.x0 >= 0f && c.y0 >= 0f)
        assertEquals(listOf(a4), DocLayout.commonCrops(listOf(a4), mapOf(0 to null)))
    }

    /** A floating window can be lower than the two bars together. */
    @Test fun aTinyWindowStillShowsThePage() {
        for (continuous in listOf(true, false)) for (h in listOf(1, 40, 300)) {
            val v = viewport(continuous = continuous)
            v.resize(400, h, 200f, 260f)
            v.applyFit(FitMode.PAGE)
            v.panBy(0f, -500f)
            v.zoomBy(3f, 100f, 10f)
            assertTrue(v.scale > 0f && v.visibleBoxes().isNotEmpty())
        }
    }

    @Test fun aPanelMovesThePageButDoesNotShrinkIt() {
        for (continuous in listOf(true, false)) for (mode in listOf(FitMode.WIDTH, FitMode.PAGE)) {
            val v = viewport(List(2) { a4 }, continuous = continuous)
            v.applyFit(mode)
            v.restore(ReadingPosition(1))
            val scale = v.scale
            val y = v.oy
            val last = PRect(60f, 800f, 500f, 815f)
            v.coverBy(1200f)
            assertEquals(scale, v.scale, 0f)
            assertEquals(y, v.oy, 0.5f)
            v.offsetToReveal(1, last).let { v.moveTo(it.first, it.second) }
            val box = v.visibleBoxes().single { it.page == 1 }
            assertTrue("$continuous $mode", v.toScreen(box, last).let { it.y0 >= 100f && it.y1 <= 800f })
            // What is in sight already does not move.
            assertEquals(v.ox to v.oy, v.offsetToReveal(1, last))
            // All of the paragraph comes along when there is room for it.
            val paragraph = PRect(60f, 700f, 500f, 815f)
            v.moveTo(v.ox, v.oy - 600f)
            v.offsetToReveal(1, last, paragraph).let { v.moveTo(it.first, it.second) }
            assertTrue("$continuous $mode", v.toScreen(v.visibleBoxes().single { it.page == 1 }, paragraph).let { it.y0 >= 100f && it.y1 <= 800f })
            v.coverBy(0f)
            assertEquals("$continuous $mode", y, v.oy, 0.5f)
        }
    }
}
