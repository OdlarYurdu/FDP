package az.odlaryurdu.fdp.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RememberedTest {
    @Test fun rememberedAlsoWhenThereIsNothing() {
        val known = HashMap<Char, String?>()
        var made = 0
        repeat(3) { assertNull(known.remembered(' ') { made++; null }) }
        repeat(3) { assertEquals("ink", known.remembered('a') { made++; "ink" }) }
        assertEquals(2, made)
    }
}
