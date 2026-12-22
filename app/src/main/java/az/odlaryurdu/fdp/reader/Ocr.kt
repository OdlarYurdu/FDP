package az.odlaryurdu.fdp.reader

import android.content.Context
import android.graphics.Bitmap
import az.odlaryurdu.fdp.data.extractAsset
import az.odlaryurdu.fdp.engine.OcrWord
import az.odlaryurdu.fdp.engine.PRect
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Text recognition with Tesseract. Works offline: nothing leaves the device. */
class Ocr(private val context: Context) {
    private var api: TessBaseAPI? = null

    suspend fun start(languages: List<String>) = withContext(Dispatchers.Default) {
        val data = languages.map { context.extractAsset("tessdata/$it.traineddata") }.first().parentFile!!.parentFile!!
        val tess = TessBaseAPI()
        check(tess.init(data.path, languages.joinToString("+"), TessBaseAPI.OEM_LSTM_ONLY)) { "Tesseract did not start" }
        tess.pageSegMode = TessBaseAPI.PageSegMode.PSM_AUTO
        api = tess
    }

    /** Words in [image], placed in points; the image has [scale] px per point. */
    suspend fun read(image: Bitmap, scale: Float): List<OcrWord> = withContext(Dispatchers.Default) {
        val tess = checkNotNull(api)
        tess.setImage(image)
        // Runs the recognition; the iterator below reads its result.
        tess.utF8Text
        val words = ArrayList<OcrWord>()
        val it = tess.resultIterator ?: return@withContext words
        it.begin()
        val level = TessBaseAPI.PageIteratorLevel.RIL_WORD
        do {
            val text = it.getUTF8Text(level)?.trim().orEmpty()
            val r = it.getBoundingRect(level) ?: continue
            if (text.isNotEmpty() && it.confidence(level) > MIN_CONFIDENCE && !r.isEmpty) {
                words += OcrWord(text, PRect(r.left / scale, r.top / scale, r.right / scale, r.bottom / scale))
            }
        } while (it.next(level))
        it.delete()
        tess.clear()
        words
    }

    suspend fun stop() = withContext(Dispatchers.Default) {
        api?.recycle()
        api = null
    }

    companion object {
        val LANGUAGES = listOf("aze", "eng", "tur")
        private const val MIN_CONFIDENCE = 30f
    }
}
