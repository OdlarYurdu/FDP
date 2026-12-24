package az.odlaryurdu.fdp.reader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PictureListTest {
    @Test fun countsLikePeople() {
        val names = listOf("Şəkil 10.jpg", "şəkil 9.jpg", "IMG_20260102_1.jpg", "IMG_20260101_12.jpg", "IMG_20260101_2.jpg", "a", "IMG_20260101_002b.jpg", "7", "007x", "")
        assertEquals(listOf("", "7", "007x", "a", "IMG_20260101_2.jpg", "IMG_20260101_002b.jpg", "IMG_20260101_12.jpg", "IMG_20260102_1.jpg", "şəkil 9.jpg", "Şəkil 10.jpg"), names.sortedWith(BY_NAME))
    }

    /** Hundreds of pictures must never be in the memory together, and must come out in their order. */
    @Test fun worksAheadInOrderAndNotTooFar() = runBlocking(Dispatchers.Default) {
        for (atOnce in 1..4) {
            val held = AtomicInteger()
            var most = 0
            val taken = ArrayList<Int>()
            workAhead((0 until 300).toList(), atOnce, { i ->
                synchronized(taken) { most = maxOf(most, held.incrementAndGet()) }
                delay(if (i % 7 == 0) 3 else 0)
                i * 2
            }) { i, r ->
                assertEquals(i * 2, r)
                taken += i
                held.decrementAndGet()
            }
            assertEquals((0 until 300).toList(), taken)
            assertTrue("$most at once instead of $atOnce", most <= maxOf(atOnce, 2) + 1)
        }
    }
}
