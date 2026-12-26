package az.odlaryurdu.fdp.scan

/**
 * ONNX Runtime with only what the models of the scanner need: libscan.so, see scan/engine in the repository. A model is
 * the number that [open] gives. Nothing here checks whether it is still open; that is up to [Models].
 */
internal object OnnxRuntime {
    init {
        System.loadLibrary("scan")
    }

    /** Opens a model that scan/engine/pack.py has made. */
    external fun open(file: ByteArray, threads: Int): Long

    /** Gives the numbers of the answer as a FloatArray and then their dimensions as an IntArray. */
    external fun run(model: Long, input: FloatArray, shape: IntArray): Array<Any>

    external fun close(model: Long)
}
