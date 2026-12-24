package az.odlaryurdu.fdp.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class OperatorReaderTest {
    private fun operators(text: String): List<String> {
        val reader = OperatorReader(text.toByteArray())
        return generateSequence { reader.skipSpace(); reader.next() }.filterIsInstance<OperatorReader.Operator>().map { it.name }.toList()
    }

    @Test fun passesOverArrays() {
        assertEquals(listOf("TJ", "d", "Tj"), operators("[(a]b) -20 [1 [2]] <41>] TJ [3 2]0 d (x) Tj"))
        assertEquals(emptyList<String>(), operators("[1 2 (x) Tj"))
    }

    /** Made to use up the memory for calls. */
    @Test fun endlessArraysAreNoProblem() {
        val deep = 200_000
        assertEquals(listOf("TJ"), operators("[".repeat(deep) + "]".repeat(deep) + " TJ"))
        assertEquals(emptyList<String>(), operators("[".repeat(deep)))
    }
}
