package az.odlaryurdu.fdp.scan

import az.odlaryurdu.fdp.engine.OcrWord
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.reader.Pixels
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What a scanned page is to look like. */
enum class Filter {
    /** As in the photo. */
    ORIGINAL,
    /** White paper and the colours of what is on it. */
    DOCUMENT,
    /** The same without colours. */
    GRAY,
    /** Black letters on white, as if the page came straight from Word. */
    BLACK_WHITE,
}

/** The whole way from a photo to a page. All of it is slow, and none of it needs Android. */
class Scanner(models: Models) {
    val text = TextReader(models)
    val finder = PaperFinder(models)
    private val flattener = Flattener(models, text)
    private val cleaner = Cleaner(models)

    /** @property grey when the page has no colours, a byte for every pixel in place of [pixels] */
    class Page(val w: Int, val h: Int, val pixels: Pixels?, val grey: ByteArray?, val words: List<OcrWord>)

    /** Where the flat page is in the photo; null when the photo is the page. */
    fun shape(photo: Pixels, corners: List<PPoint>?, flatten: Boolean): Flattener.Shape? = flattener.shape(photo.shrunk(1400), corners, flatten)

    /** The flat page in the colours of the photo. */
    fun flat(photo: Pixels, corners: List<PPoint>?, shape: Flattener.Shape?, turns: Int, side: Int, enlarge: Boolean = true): Pixels {
        val (w, h) = Flattener.size(photo.w, photo.h, corners, side)
        // Letters of small photos are easier to clean and to read when they are larger.
        val k = if (enlarge) min(2f, min(side, ENOUGH).toFloat() / max(w, h)).coerceAtLeast(1f) else 1f
        val outW = (w * k).roundToInt()
        val outH = (h * k).roundToInt()
        return (shape?.draw(photo, outW, outH) ?: photo.resized(outW, outH)).turned(turns)
    }

    /** Quickly about what [flat] gives, for as long as the page is not ready. */
    fun rough(photo: Pixels, corners: List<PPoint>?, turns: Int, side: Int): Pixels = flat(photo, corners, corners?.let { flattener.rough(photo, it) }, turns, side, enlarge = false)

    /** @param words those of the page, if they are known already */
    fun finish(flat: Pixels, filter: Filter, words: List<OcrWord> = text.read(flat), goOn: () -> Unit = {}): Page {
        if (filter == Filter.ORIGINAL) return Page(flat.w, flat.h, flat, null, words)
        val ink = cleaner.ink(flat, tones = filter != Filter.BLACK_WHITE, goOn)
        return when (filter) {
            Filter.DOCUMENT -> Page(flat.w, flat.h, cleaner.coloured(flat, ink), null, words)
            Filter.GRAY -> Page(flat.w, flat.h, null, ink, words)
            else -> Page(flat.w, flat.h, null, cleaner.even(ByteArray(ink.size) { (((ink[it].toInt() and 0xff) - 50) * 255 / 155).coerceIn(0, 255).toByte() }, flat.w, flat.h), words)
        }
    }

    /** Quarters to turn the flat page clockwise so that one can read it. */
    fun turnsToUpright(flat: Pixels): Int = text.turnsToUpright(flat.shrunk(1400))

    /** Whether the photo should better be taken again. */
    fun isBlurred(flat: Pixels) = Sharpness.isBlurred(flat)

    companion object {
        private const val ENOUGH = 2000
        const val SIDE = 2500
    }
}

/** Quarters clockwise. */
fun Pixels.turned(turns: Int): Pixels = when (Math.floorMod(turns, 4)) {
    0 -> this
    1 -> Pixels(h, w, IntArray(data.size) { i -> data[(h - 1 - i % h) * w + i / h] })
    2 -> Pixels(w, h, IntArray(data.size) { i -> data[data.size - 1 - i] })
    else -> Pixels(h, w, IntArray(data.size) { i -> data[i % h * w + w - 1 - i / h] })
}

/** The words of a picture [w] px wide on a page [pageW] units wide. */
fun List<OcrWord>.onPage(w: Int, pageW: Float): List<OcrWord> = (pageW / w).let { k -> map { it.copy(rect = PRect(it.rect.x0 * k, it.rect.y0 * k, it.rect.x1 * k, it.rect.y1 * k)) } }
