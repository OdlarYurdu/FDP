package az.odlaryurdu.fdp.scan

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Tells i, ı, I and İ apart. The model has mostly seen languages with only two of them and likes to read İkinci as ikinci.
 * How high the letter is beside the others of its line, and whether there is a dot above it, settles the matter.
 * @param light of a line of text, [w] px wide and [h] px high
 */
class DottedLetters(private val light: FloatArray, private val w: Int, private val h: Int) {
    /** A letter that was read, with the middle of its place in px. */
    class Read(val sign: String, val x: Float)

    private class Spot(val x0: Int, val x1: Int, val y0: Int, val y1: Int) {
        val height get() = y1 - y0 + 1
        val width get() = x1 - x0 + 1
    }

    private val spots = find()

    private val stems = spots.filter { it.height >= h * 0.2f }.sortedBy { it.x0 }

    /** The parts with a space before them, wide enough to be between two words. */
    private val starts = stems.filter { s -> stems.none { it !== s && it.x0 < s.x0 && it.x1 > s.x0 - h * GAP } }

    /** The first letter of a word whose place the model gives as [x]. */
    private fun start(x: Float): Spot? = starts.filter { abs((it.x0 + it.x1) / 2f - x) < h * 0.4f }.minByOrNull { abs((it.x0 + it.x1) / 2f - x) }

    /** The letter at [x], if only one is there. */
    private fun stem(x: Float): Spot? = stems.filter { x >= it.x0 && x <= it.x1 }.singleOrNull()

    private fun height(letters: List<Read>, like: String): Float? =
        letters.filter { it.sign in like }.mapNotNull { stem(it.x)?.height }.sorted().let { if (it.isEmpty()) null else it[it.size / 2].toFloat() }

    /** A small round thing just above [stem]; false also when it cannot be told. */
    private fun dot(stem: Spot) = spots.any { s ->
        s !== stem && s.y1 <= stem.y0 + 1 && s.height < stem.height * 0.45f && s.width < stem.height * 0.45f && s.height >= 2 &&
            s.x1 >= stem.x0 - stem.height * 0.1f && s.x0 <= stem.x1 + stem.height * 0.3f && stem.y0 - s.y1 < stem.height * 0.4f
    }

    /** The words of a line, each a list of letters, with the right letters in place of the wrong ones. */
    fun correct(words: List<List<Read>>): List<String> {
        val all = words.flatten()
        if (all.none { it.sign in KIN || it.sign == "ə" || it.sign == "Í" }) return words.map { it.text() }
        val small = height(all, SMALL)
        val large = height(all, LARGE)
        // In most typefaces small letters are about 0.72 of the large ones.
        val middle = if (small != null) (if (large != null && large > small * 1.15f) (small + large) / 2 else small * 1.19f) else if (large != null) large * 0.86f else null
        // Letters of Azerbaijani and Turkish.
        val ours = all.any { it.sign in "əƏğĞşŞı" }
        return words.map { word ->
            val rest = word.filter { it.sign !in KIN && it.sign != "ə" && it.sign != "Í" && it.sign[0].isLetter() }
            val shouts = rest.isNotEmpty() && rest.all { it.sign[0].isUpperCase() }
            word.withIndex().joinToString("") { (i, l) ->
                val first = i == 0 || !word[i - 1].sign[0].isLetter()
                when {
                    l.sign == "Í" -> if (ours) "İ" else l.sign
                    l.sign == "ə" -> if (shouts && middle != null && (stem(l.x)?.height ?: 0) > middle) "Ə" else l.sign
                    l.sign !in KIN -> l.sign
                    // A word of large letters has no small ones, whatever their height seems to be.
                    shouts && rest.size > 1 -> if (l.sign == "i") "İ" else if (l.sign == "ı") "I" else l.sign
                    middle == null -> l.sign
                    // Inside a word there are only small ones.
                    !first -> {
                        val near = stems.filter { abs((it.x0 + it.x1) / 2f - l.x) < h * 0.2f }
                        val stem = near.filter { it.height <= middle && it.width <= it.height * 0.7f }.singleOrNull()
                        if (!ours || stem == null || l.sign !in "iı") l.sign else if (dot(stem)) "i" else "ı"
                    }
                    else -> {
                        val stem = start(l.x)
                        if (stem == null || stem.width > stem.height * 0.7f) l.sign else {
                            val dot = dot(stem)
                            val isLarge = stem.height > middle
                            when {
                                dot -> if (isLarge) "İ" else "i"
                                // In a blurred picture the dot and the stem are one, and then the height says nothing.
                                // In other languages there is no ı, and a dot can be lost in a bad photo.
                                l.sign == "i" || l.sign == "İ" -> if (l.sign == "i" && !isLarge && ours) "ı" else l.sign
                                isLarge -> "I"
                                else -> if (ours) "ı" else l.sign
                            }
                        }
                    }
                }
            }
        }
    }

    private fun List<Read>.text() = joinToString("") { it.sign }

    private fun find(): List<Spot> {
        val sorted = light.copyOf().also { it.sort() }
        val dark = sorted[sorted.size / 50]
        val paper = sorted[sorted.size * 3 / 4]
        if (paper - dark < 0.1f) return emptyList()
        val limit = (dark + paper) / 2
        val done = BooleanArray(w * h) { light[it] > limit }
        val stack = IntArray(w * h)
        val found = ArrayList<Spot>()
        for (start in done.indices) {
            if (done[start]) continue
            var top = 0
            var x0 = w
            var x1 = 0
            var y0 = h
            var y1 = 0
            stack[top++] = start
            done[start] = true
            while (top > 0) {
                val i = stack[--top]
                val x = i % w
                val y = i / w
                x0 = min(x0, x)
                x1 = max(x1, x)
                y0 = min(y0, y)
                y1 = max(y1, y)
                for (yy in max(0, y - 1)..min(h - 1, y + 1)) for (xx in max(0, x - 1)..min(w - 1, x + 1)) {
                    val j = yy * w + xx
                    if (!done[j]) {
                        done[j] = true
                        stack[top++] = j
                    }
                }
            }
            found += Spot(x0, x1, y0, y1)
        }
        return found
    }

    private companion object {
        const val KIN = "iıIİ"

        /** The smallest space between two words, of the height of the line. */
        const val GAP = 0.13f
        const val SMALL = "acemnorsuvwxz"
        const val LARGE = "bdhklABCDEFGHKLMNOPRSTUVXZƏ"
    }
}
