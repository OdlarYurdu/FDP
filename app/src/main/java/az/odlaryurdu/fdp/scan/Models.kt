package az.odlaryurdu.fdp.scan

import java.io.Closeable
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/** What a model answers: numbers with their dimensions. */
class Answer(val data: FloatArray, val shape: IntArray)

/**
 * The small neural networks of the scanner. They come with the app and run on the device; nothing is ever sent anywhere.
 * Each is loaded when it is first needed.
 * @param read gives the contents of a file that comes with the app
 */
class Models(private val threads: Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4), private val read: (String) -> ByteArray) : Closeable {
    private val open = HashMap<String, Long>()
    /** A model in use must not be closed. */
    private val use = ReentrantReadWriteLock()

    /** Runs [name] with numbers of the given [shape]. Can be called from several threads. */
    fun run(name: String, input: FloatArray, vararg shape: Int): Answer = use.read {
        val (data, dimensions) = OnnxRuntime.run(model(name), input, shape)
        Answer(data as FloatArray, dimensions as IntArray)
    }

    // Lines of text are read side by side instead of with several threads each.
    private fun model(name: String) = synchronized(open) {
        open.getOrPut(name) { OnnxRuntime.open(read("scan/$name.bin"), if (name == "letters") 1 else threads) }
    }

    /** A text file that belongs to a model. */
    fun text(name: String) = String(read("scan/$name"), Charsets.UTF_8)

    /** Gives the memory back. What is needed again is loaded again. */
    override fun close() = use.write {
        synchronized(open) {
            open.values.forEach(OnnxRuntime::close)
            open.clear()
        }
    }
}
