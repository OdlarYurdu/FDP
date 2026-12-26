package az.odlaryurdu.fdp.reader

import android.content.Context
import android.graphics.Bitmap
import az.odlaryurdu.fdp.engine.OcrWord
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.scan.Models
import az.odlaryurdu.fdp.scan.Scanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

/** The scanner with the models that come with the app. Everything stays on the device. */
class Ocr(context: Context) {
    private val models = Models { name -> context.assets.open(name).use { it.readBytes() } }
    val scanner = Scanner(models)

    /** @param scale px of [bitmap] per unit of the page, on which the words are placed */
    suspend fun read(bitmap: Bitmap, scale: Float): List<OcrWord> = withContext(Dispatchers.Default) {
        scanner.text.read(Images.pixels(bitmap)) { ensureActive() }.map { w -> w.copy(rect = w.rect.run { PRect(x0 / scale, y0 / scale, x1 / scale, y1 / scale) }) }
    }

    /** Gives back the memory of the models, which are loaded again when they are needed. */
    suspend fun rest() = withContext(Dispatchers.Default) { models.close() }

    /** The same at the end of the app's screen. It has to wait for a model that is at work, which nobody else should. */
    fun close() { thread { models.close() } }
}
