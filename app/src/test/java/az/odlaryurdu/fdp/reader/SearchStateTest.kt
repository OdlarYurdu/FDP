package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.engine.SearchHit
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchStateTest {
    @Test fun findsTheMatchesOfAPage() {
        val state = SearchState("a", hits = listOf(0, 0, 2, 3, 3, 3, 7).map { SearchHit(it, emptyList(), "") })
        assertEquals(listOf(0, 1), state.on(0).map { it.index })
        assertEquals(emptyList<Int>(), state.on(1).map { it.index })
        assertEquals(listOf(3, 4, 5), state.on(3).map { it.index })
        assertEquals(listOf(6), state.on(7).map { it.index })
        assertEquals(emptyList<Int>(), state.on(8).map { it.index })
        assertEquals(emptyList<Int>(), SearchState().on(0).map { it.index })
    }
}
