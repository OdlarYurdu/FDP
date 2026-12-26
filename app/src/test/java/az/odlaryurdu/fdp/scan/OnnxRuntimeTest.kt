package az.odlaryurdu.fdp.scan

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** What the engine of the scanner must refuse without taking the app down, and that several threads can use it at once. */
class OnnxRuntimeTest {
    private val corners = File("src/main/assets/scan/corners.bin").readBytes()
    private val shape = intArrayOf(1, 3, 256, 256)

    private fun picture(seed: Int) = FloatArray(3 * 256 * 256) { (it * 31 + seed * 7919) % 1009 / 1009f }

    /** Opens the model and closes it again. */
    private fun open(file: ByteArray, threads: Int = 1) = OnnxRuntime.close(OnnxRuntime.open(file, threads))

    /** [corners] with another number at [at]. */
    private fun changed(at: Int, number: Int) = corners.copyOf().also { for (i in 0..3) it[at + i] = (number shr 8 * i).toByte() }

    @Test fun refusesWhatIsNoModel() {
        val others = listOf(ByteArray(0), ByteArray(3), ByteArray(5000) { it.toByte() }, File("../scan/models/corners.onnx").readBytes())
        for (file in others) assertThrows(IllegalArgumentException::class.java) { open(file) }
        for (threads in listOf(-1, 0, 1000)) assertThrows(IllegalArgumentException::class.java) { open(corners, threads) }
    }

    @Test fun refusesADamagedModel() {
        for (length in listOf(4, 11, 12, 27, 100, 5000, corners.size / 2, corners.size - 1)) {
            assertThrows("cut off after $length", IllegalArgumentException::class.java) { open(corners.copyOf(length)) }
        }
        assertThrows("too long", IllegalArgumentException::class.java) { open(corners.copyOf(corners.size + 1)) }
        // The size, the number of tables, and of the first table the start, the count, the channels and the run.
        for (at in 4..24 step 4) for (number in listOf(0, 1, 3, 1 shl 20, Int.MAX_VALUE, Int.MIN_VALUE, -4, -1)) {
            // A shorter run fits into the table as well: that is a model too, only not a good one.
            if (at == 24 && number in 1..3) open(changed(at, number))
            else assertThrows("$number at $at", RuntimeException::class.java) { open(changed(at, number)) }
        }
    }

    @Test fun refusesAShapeThatDoesNotFit() {
        val model = OnnxRuntime.open(corners, 2)
        val right = OnnxRuntime.run(model, picture(1), shape)
        val wrong = listOf(
            intArrayOf(), intArrayOf(1, 3, 256, 255), intArrayOf(1, 3, 0, 256), intArrayOf(-1, -3, 256, 256), intArrayOf(65536, 65536, 65536, 65536), intArrayOf(1, 1, 1, 1, 1, 1, 3, 256, 256),
        )
        for (sides in wrong) assertThrows(sides.contentToString(), IllegalArgumentException::class.java) { OnnxRuntime.run(model, picture(1), sides) }
        // As many numbers as there should be, but not arranged as the model expects them.
        for (sides in listOf(intArrayOf(3 * 256 * 256), intArrayOf(1, 1, 256, 768), intArrayOf(1, 3, 1, 65536))) {
            assertThrows(sides.contentToString(), RuntimeException::class.java) { OnnxRuntime.run(model, picture(1), sides) }
        }
        assertThrows(IllegalArgumentException::class.java) { OnnxRuntime.run(0, picture(1), shape) }
        // None of that has left anything behind.
        assertSame(right, OnnxRuntime.run(model, picture(1), shape))
        OnnxRuntime.close(model)
    }

    @Test fun answersSeveralThreadsAtOnce() {
        val model = OnnxRuntime.open(corners, 2)
        val right = List(4) { OnnxRuntime.run(model, picture(it), shape) }
        val pool = Executors.newFixedThreadPool(8)
        val answers = pool.invokeAll(List(40) { Callable { OnnxRuntime.run(model, picture(it % 4), shape) } }, 60, TimeUnit.SECONDS)
        answers.forEachIndexed { i, answer -> assertSame(right[i % 4], answer.get()) }
        pool.shutdown()
        OnnxRuntime.close(model)
    }

    private fun assertSame(right: Array<Any>, answer: Array<Any>) {
        assertArrayEquals(right[0] as FloatArray, answer[0] as FloatArray, 0f)
        assertArrayEquals(right[1] as IntArray, answer[1] as IntArray)
    }
}
