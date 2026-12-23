package az.odlaryurdu.fdp.engine

import kotlin.math.abs

/** Tells ink from paper in a gray picture of a page. The most frequent shade of gray is taken for the paper. */
internal class Ink(private val gray: ByteArray, private val w: Int, private val h: Int, private val stride: Int) {
    private val paper: Int
    // White paper from a file is exactly white; scanned or coloured paper varies.
    private val tolerance: Int

    init {
        val count = IntArray(256)
        for (y in 0 until h) for (x in 0 until w) count[gray[y * stride + x].toInt() and 0xFF]++
        paper = count.indices.maxBy { g -> (maxOf(0, g - 12)..minOf(255, g + 12)).sumOf { count[it] } }.let { g -> if (count[255] > w * h / 4 && g >= 243) 255 else g }
        tolerance = if (paper >= 250) 10 else 36
    }

    fun at(x: Int, y: Int) = x in 0 until w && y in 0 until h && abs((gray[y * stride + x].toInt() and 0xFF) - paper) > tolerance
}

/** Left, top, right and bottom of what is printed in a gray picture of a page, or null if it is empty. */
internal fun printedArea(gray: ByteArray, w: Int, h: Int, stride: Int): IntArray? {
    val ink = Ink(gray, w, h, stride)::at

    // What only runs along the edge is the shadow of a scan. A picture that fills the page goes on inside.
    val edgeX = w / 40
    val edgeY = h / 40
    var x0 = w
    var y0 = h
    var x1 = 0
    var y1 = 0
    for (y in edgeY until h - edgeY) for (x in edgeX until w - edgeX) {
        if (!ink(x, y)) continue
        if (x in x0 until x1 && y in y0 until y1) continue
        var neighbours = 0
        for (dy in -1..1) for (dx in -1..1) if ((dx != 0 || dy != 0) && ink(x + dx, y + dy)) neighbours++
        if (neighbours < 2) continue
        x0 = minOf(x0, x)
        y0 = minOf(y0, y)
        x1 = maxOf(x1, x + 1)
        y1 = maxOf(y1, y + 1)
    }
    if (x1 == 0) return null
    return intArrayOf(if (x0 == edgeX) 0 else x0, if (y0 == edgeY) 0 else y0, if (x1 == w - edgeX) w else x1, if (y1 == h - edgeY) h else y1)
}
