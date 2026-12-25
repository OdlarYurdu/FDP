package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.engine.OutlineNode
import org.junit.Assert.assertEquals
import org.junit.Test

class PagePartsTest {
    @Test fun readsWhatIsWritten() {
        assertEquals(listOf(0..2, 4..4, 7..9), PageParts.parse(" 1-3, 5; 8 – ", 10))
        for (bad in listOf("", ",", "0-2", "3-1", "9-11", "a", "1-2-3", "4 5", "99999999999", "-3")) assertEquals(bad, null, PageParts.parse(bad, 10))
        assertEquals(listOf("1-3", "5"), listOf(0..2, 4..4).map(PageParts::name))
    }

    @Test fun everyPageIsInOnePart() {
        assertEquals(listOf(0..3, 4..7, 8..9), PageParts.every(4, 10))
        assertEquals(10, PageParts.every(1, 10).size)
        assertEquals(emptyList<IntRange>(), PageParts.every(0, 10))
    }

    @Test fun chaptersBeginWhereTheContentsSay() {
        fun node(page: Int, depth: Int = 0) = OutlineNode("x", page, null, depth, false)
        assertEquals(listOf(0..1, 2..4, 5..9), PageParts.chapters(listOf(node(2), node(3, 1), node(5), node(5), node(-1)), 10))
        assertEquals(emptyList<IntRange>(), PageParts.chapters(listOf(node(0)), 10))
        assertEquals(emptyList<IntRange>(), PageParts.chapters(emptyList(), 10))
    }
}
