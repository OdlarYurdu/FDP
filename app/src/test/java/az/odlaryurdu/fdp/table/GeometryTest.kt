package az.odlaryurdu.fdp.table

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTest {
    @Test fun knowsTheShapesOfOffice() {
        val names = javaClass.getResource("/shapes.txt")!!.readText()
        assertTrue(names.length > 50_000)
        for (n in listOf("rect", "roundRect", "ellipse", "star5", "cloudCallout", "wedgeRectCallout", "gear9", "flowChartTerminator", "curvedConnector5")) {
            assertTrue(n, names.lines().any { it.startsWith(n) })
            Geometry.of(n).at(200f, 100f, emptyMap())
            // Without a size there is nothing to divide by.
            Geometry.of(n).at(0f, 0f, emptyMap())
        }
        // A shape that nobody knows is a box.
        assertEquals(Geometry.of("rect").at(200f, 100f, emptyMap()).second.toList(), Geometry.of("no such shape").at(200f, 100f, emptyMap()).second.toList())
    }
}
