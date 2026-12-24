package az.odlaryurdu.fdp.scan

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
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
    private val sessions = HashMap<String, OrtSession>()
    /** A model in use must not be closed. */
    private val use = ReentrantReadWriteLock()

    /** Runs [name] with numbers of the given [shape]. Can be called from several threads. */
    fun run(name: String, input: FloatArray, vararg shape: Int): Answer = use.read {
        val session = session(name)
        val buffer: FloatBuffer = ByteBuffer.allocateDirect(input.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(input)
        buffer.rewind()
        OnnxTensor.createTensor(environment, buffer, LongArray(shape.size) { shape[it].toLong() }).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val out = result[0] as OnnxTensor
                Answer(FloatArray(out.info.numElements.toInt()).also { out.floatBuffer.get(it) }, IntArray(out.info.shape.size) { out.info.shape[it].toInt() })
            }
        }
    }

    private fun session(name: String) = synchronized(sessions) {
        sessions.getOrPut(name) {
            OrtSession.SessionOptions().use { o ->
                // Lines of text are read side by side instead.
                o.setIntraOpNumThreads(if (name == "letters") 1 else threads)
                // Memory goes back to the system after every use: the phone needs it for the pictures.
                o.setCPUArenaAllocator(false)
                o.setMemoryPatternOptimization(false)
                environment.createSession(read("scan/$name.onnx"), o)
            }
        }
    }

    /** A text file that belongs to a model. */
    fun text(name: String) = String(read("scan/$name"), Charsets.UTF_8)

    /** Gives the memory back. What is needed again is loaded again. */
    override fun close() = use.write {
        synchronized(sessions) {
            sessions.values.forEach { it.close() }
            sessions.clear()
        }
    }

    private companion object {
        val environment: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    }
}
