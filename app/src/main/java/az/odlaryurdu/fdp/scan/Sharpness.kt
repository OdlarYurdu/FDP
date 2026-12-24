package az.odlaryurdu.fdp.scan

import az.odlaryurdu.fdp.reader.Pixels
import az.odlaryurdu.fdp.reader.ScanMath
import kotlin.math.abs

/** Tells whether a photo was shaken or out of focus. */
object Sharpness {
    /**
     * How many px the edges of the letters are wide, for a page about 2200 px high. Sharp ones have about 2, and with
     * more than [BLURRED] small letters run into each other. Null when there are no letters.
     */
    fun edges(p: Pixels): Float? {
        if (p.w <= REACH) return null
        val rises = IntArray(256)
        fun each(look: (Int, Int) -> Unit) {
            // Every third row says enough.
            for (y in 0 until p.h step 3) {
                val row = IntArray(p.w) { ScanMath.luma(p.data[y * p.w + it]) }
                for (x in 0 until p.w - REACH) {
                    val rise = abs(row[x + REACH] - row[x])
                    var steepest = 0
                    if (rise >= LEAST) for (k in x until x + REACH) steepest = maxOf(steepest, abs(row[k + 1] - row[k]))
                    look(rise, steepest)
                }
            }
        }
        var all = 0
        each { rise, _ -> rises[rise]++; all++ }
        var left = all / 50
        var strong = 255
        while (strong > 0 && left > rises[strong]) left -= rises[strong--]
        val enough = maxOf(LEAST, strong * 3 / 5)
        val widths = ArrayList<Float>()
        each { rise, steepest -> if (rise > enough && steepest > 0) widths += rise.toFloat() / steepest }
        if (widths.size < 200) return null
        widths.sort()
        return widths[widths.size / 2]
    }

    fun isBlurred(p: Pixels) = (edges(p) ?: 0f) * (2200f / maxOf(p.w, p.h)) > BLURRED

    private const val REACH = 8
    private const val LEAST = 25
    const val BLURRED = 4.3f
}
