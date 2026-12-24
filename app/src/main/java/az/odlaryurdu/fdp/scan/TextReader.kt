package az.odlaryurdu.fdp.scan

import az.odlaryurdu.fdp.engine.OcrWord
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.reader.Pixels
import java.util.stream.Collectors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Reads printed text in a picture, in every language that writes with Latin letters, with Greek letters and signs of mathematics. */
class TextReader(private val models: Models) {
    /** A line of text in the picture; [corners] in px from where the text starts, clockwise. */
    class Line(val corners: List<PPoint>) {
        val width = hypot(corners[1].x - corners[0].x, corners[1].y - corners[0].y)
        val height = hypot(corners[3].x - corners[0].x, corners[3].y - corners[0].y)
        val x0 = corners.minOf { it.x }
        val x1 = corners.maxOf { it.x }
        val y0 = corners.minOf { it.y }
        val y1 = corners.maxOf { it.y }
        val middle get() = (y0 + y1) / 2
    }

    /** @property sure from 0 to 1 */
    class Text(val line: Line, val words: List<OcrWord>, val sure: Float) {
        val text get() = words.joinToString(" ") { it.text }
    }

    private val letters by lazy { models.text("letters.txt").codePoints().toArray().map { String(Character.toChars(it)) } }

    /** All words in the order in which one reads them, with their places in px. */
    fun read(picture: Pixels, goOn: () -> Unit = {}): List<OcrWord> = readLines(picture, goOn).flatMap { it.words }

    fun readLines(picture: Pixels, goOn: () -> Unit = {}): List<Text> = readAll(picture, inReadingOrder(lines(picture)), goOn).filter { it.sure > 0.5f && it.words.isNotEmpty() }

    /** Several lines at the same time: the model is too small to be shared out itself. */
    private fun readAll(picture: Pixels, lines: List<Line>, goOn: () -> Unit = {}): List<Text> = lines.parallelStream().map {
        goOn()
        read(picture, it)
    }.collect(Collectors.toList())

    /** Quarters by which the picture has to be turned clockwise so that its text stands upright. */
    fun turnsToUpright(picture: Pixels): Int {
        val lines = lines(picture).filter { max(it.width, it.height) > 3 * min(it.width, it.height) }
        if (lines.size < 3) return 0
        // Lines are always found along their longer side, so their direction tells whether the page lies on its side.
        val lying = lines.sumOf { (if (abs(it.corners[1].y - it.corners[0].y) > abs(it.corners[1].x - it.corners[0].x)) it.width else -it.width).toDouble() } > 0
        val some = lines.sortedByDescending { it.width * min(it.height, 60f) }.take(6)
        fun score(l: List<Line>) = readAll(picture, l).sumOf { t -> (t.sure * t.words.sumOf { it.text.count(Char::isLetterOrDigit) }).toDouble() }
        val asIs = score(some)
        val over = score(some.map { Line(it.corners.drop(2) + it.corners.take(2)) })
        val down = lying && some.first().run { corners[1].y > corners[0].y }
        // Text that runs downwards needs three quarters, or one when it is upside down besides.
        val turns = if (!lying) 0 else if (down) 3 else 1
        return if (over > asIs * 1.25) (turns + 2) % 4 else if (asIs > over * 1.25) turns else 0
    }

    // ---- Finding lines ------------------------------------------------------------------------

    fun lines(picture: Pixels): List<Line> {
        val k = min(1f, SIDE / max(picture.w, picture.h))
        val w = ((picture.w * k / 32).roundToInt() * 32).coerceAtLeast(32)
        val h = ((picture.h * k / 32).roundToInt() * 32).coerceAtLeast(32)
        val x = picture.resized(w, h).planes()
        val n = w * h
        for (c in 0..2) for (i in 0 until n) x[c * n + i] = (x[c * n + i] - MEAN[c]) / SPREAD[c]
        val map = models.run("lines", x, 1, 3, h, w).data
        val sx = picture.w.toFloat() / w
        val sy = picture.h.toFloat() / h
        return spots(map, w, h).map { box -> Line(box.map { PPoint(it.x * sx, it.y * sy) }) }.filter { it.width >= 4 && it.height >= 4 }
    }

    /** Boxes around the connected parts of the map where there is text. */
    private fun spots(map: FloatArray, w: Int, h: Int): List<List<PPoint>> {
        val done = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val boxes = ArrayList<List<PPoint>>()
        for (start in map.indices) {
            if (done[start] || map[start] <= 0.3f) continue
            var top = 0
            var size = 0
            var sum = 0f
            // Of every row only the first and the last point can be a corner.
            val first = HashMap<Int, Int>()
            val last = HashMap<Int, Int>()
            stack[top++] = start
            done[start] = true
            while (top > 0) {
                val i = stack[--top]
                val px = i % w
                val py = i / w
                size++
                sum += map[i]
                first[py] = min(first[py] ?: px, px)
                last[py] = max(last[py] ?: px, px)
                for (dy in -1..1) for (dx in -1..1) {
                    val xx = px + dx
                    val yy = py + dy
                    if (xx !in 0 until w || yy !in 0 until h) continue
                    val j = yy * w + xx
                    if (!done[j] && map[j] > 0.3f) {
                        done[j] = true
                        stack[top++] = j
                    }
                }
            }
            if (sum / size < 0.55f) continue
            val points = first.map { PPoint(it.value.toFloat(), it.key.toFloat()) } + last.map { PPoint(it.value.toFloat(), it.key.toFloat()) }
            boxes += box(hull(points)) ?: continue
        }
        return boxes
    }

    private fun hull(points: List<PPoint>): List<PPoint> {
        val p = points.distinct().sortedWith(compareBy({ it.x }, { it.y }))
        if (p.size < 3) return p
        fun half(from: List<PPoint>) = ArrayList<PPoint>().apply {
            for (c in from) {
                while (size >= 2 && (this[size - 1].x - this[size - 2].x) * (c.y - this[size - 2].y) - (this[size - 1].y - this[size - 2].y) * (c.x - this[size - 2].x) <= 0) removeAt(size - 1)
                add(c)
            }
            removeAt(size - 1)
        }
        return half(p) + half(p.reversed())
    }

    /** The smallest box around the points, made wider all around because the model marks only the core of the letters. */
    private fun box(hull: List<PPoint>): List<PPoint>? {
        if (hull.size < 3) return null
        var best = Float.MAX_VALUE
        var found: List<PPoint>? = null
        for (i in hull.indices) {
            val a = hull[i]
            val b = hull[(i + 1) % hull.size]
            var angle = atan2(b.y - a.y, b.x - a.x)
            // Along the longer side, and that from left to right.
            val c0 = cos(angle)
            val s0 = sin(angle)
            val u = hull.map { it.x * c0 + it.y * s0 }
            val v = hull.map { -it.x * s0 + it.y * c0 }
            var w = u.max() - u.min()
            var h = v.max() - v.min()
            if (w * h >= best) continue
            best = w * h
            val mu = (u.max() + u.min()) / 2
            val mv = (v.max() + v.min()) / 2
            val cx = mu * c0 - mv * s0
            val cy = mu * s0 + mv * c0
            if (h > w) {
                angle += (Math.PI / 2).toFloat()
                w = h.also { h = w }
            }
            var c = cos(angle)
            var s = sin(angle)
            if (abs(c) >= abs(s) && c < 0 || abs(c) < abs(s) && s < 0) {
                c = -c
                s = -s
            }
            if (h < 2.5f) {
                found = null
                continue
            }
            val more = w * h * 1.5f / (2 * (w + h))
            val hw = w / 2 + more
            val hh = h / 2 + more
            fun p(du: Float, dv: Float) = PPoint(cx + du * c - dv * s + 0.5f, cy + du * s + dv * c + 0.5f)
            found = listOf(p(-hw, -hh), p(hw, -hh), p(hw, hh), p(-hw, hh))
            // A lone letter is higher than wide and stands upright all the same.
            if (w < 1.6f * h && abs(c) < abs(s)) found = found.let { if (s > 0) listOf(it[3], it[0], it[1], it[2]) else listOf(it[1], it[2], it[3], it[0]) }
        }
        return found
    }

    /**
     * Columns one after the other, and in them lines from the top and words from the left. What stands beside each other
     * in a table stays in one row.
     */
    private fun inReadingOrder(lines: List<Line>): List<Line> {
        if (lines.size < 2) return lines
        val height = lines.map { min(it.height, it.y1 - it.y0) }.sorted()[lines.size / 2]
        columns(lines, height)?.let { (left, right) -> return inReadingOrder(left) + inReadingOrder(right) }
        // A gap over the whole width parts what can be read on its own, like a title over two columns.
        val down = lines.sortedBy { it.y0 }
        var end = down[0].y1
        for (i in 1 until down.size) {
            if (down[i].y0 > end - 0.25f * height) {
                val above = down.subList(0, i)
                val below = down.subList(i, down.size)
                if (below.size > 8 && columns(below, height) != null) return rows(above) + inReadingOrder(below)
            }
            end = max(end, down[i].y1)
        }
        return rows(lines)
    }

    private fun columns(lines: List<Line>, height: Float): Pair<List<Line>, List<Line>>? {
        if (lines.size < 8) return null
        val across = lines.sortedBy { it.x0 }
        var end = across[0].x1
        for (i in 1 until across.size) {
            if (across[i].x0 - end > 0.8f * height) {
                val left = across.subList(0, i)
                val right = across.subList(i, across.size)
                // Numbers in a table are short, lines of a column long.
                fun isColumn(l: List<Line>) = l.size >= 4 && l.map { it.x1 - it.x0 }.sorted()[l.size / 2] > 7 * height
                if (isColumn(left) && isColumn(right)) return left to right
            }
            end = max(end, across[i].x1)
        }
        return null
    }

    private fun rows(lines: List<Line>): List<Line> {
        val rows = ArrayList<ArrayList<Line>>()
        for (l in lines.sortedBy { it.middle }) {
            val row = rows.lastOrNull()?.takeIf { r -> abs(r.last().middle - l.middle) < 0.5f * min(r.last().y1 - r.last().y0, l.y1 - l.y0) && r.none { min(it.x1, l.x1) - max(it.x0, l.x0) > 0.5f * min(it.x1 - it.x0, l.x1 - l.x0) } }
            if (row != null) row += l else rows += arrayListOf(l)
        }
        return rows.flatMap { r -> r.sortedBy { it.x0 } }
    }

    // ---- Reading ------------------------------------------------------------------------------

    private fun read(picture: Pixels, line: Line): Text {
        // Very long lines in pieces would lose the letters at the cuts, and the model takes any length.
        val w = ceil(ROW * line.width / line.height).toInt().coerceIn(16, 4800)
        val x = FloatArray(3 * ROW * w)
        val (a, b, _, d) = line.corners
        // When the letters are much larger than needed, all of their pixels count.
        val fine = ceil(line.height / ROW).toInt().coerceIn(1, 4)
        for (py in 0 until ROW) for (px in 0 until w) {
            var r = 0
            var g = 0
            var bl = 0
            for (sy in 0 until fine) for (sx in 0 until fine) {
                val u = (px + (sx + 0.5f) / fine) / w
                val v = (py + (sy + 0.5f) / fine) / ROW
                val c = picture.at(a.x + (b.x - a.x) * u + (d.x - a.x) * v - 0.5f, a.y + (b.y - a.y) * u + (d.y - a.y) * v - 0.5f)
                r += c shr 16 and 0xff
                g += c shr 8 and 0xff
                bl += c and 0xff
            }
            val i = py * w + px
            val k = fine * fine * 127.5f
            x[i] = bl / k - 1
            x[ROW * w + i] = g / k - 1
            x[2 * ROW * w + i] = r / k - 1
        }
        val y = models.run("letters", x, 1, 3, ROW, w)
        val steps = y.shape[1]
        val kinds = y.shape[2]
        /** @property from the first and [to] the last place of the letters among the answers of the model */
        class Found(val letters: MutableList<DottedLetters.Read> = ArrayList(), var from: Int = 0, var to: Int = 0)
        val found = arrayListOf(Found())
        var before = 0
        var sum = 0f
        var count = 0
        for (t in 0 until steps) {
            var best = 0
            for (c in 1 until kinds) if (y.data[t * kinds + c] > y.data[t * kinds + best]) best = c
            if (best != 0 && best != before) {
                sum += y.data[t * kinds + best]
                count++
                // The last kind is the space.
                if (best > letters.size) found += Found() else {
                    val word = found.last()
                    if (word.letters.isEmpty()) word.from = t
                    word.letters += DottedLetters.Read(letters[best - 1], (t + 0.5f) / steps * w)
                }
            }
            if (best != 0 && best <= letters.size) found.last().to = t
            before = best
        }
        fun place(t: Float) = t.coerceIn(0f, steps.toFloat()) / steps
        val filled = found.filter { it.letters.isNotEmpty() }
        val light = FloatArray(ROW * w) { x[it] + 2 * x[ROW * w + it] + x[2 * ROW * w + it] }
        val words = DottedLetters(light, w, ROW).correct(filled.map { it.letters }).zip(filled).filter { it.first.isNotBlank() }.map { (text, word) ->
            val u0 = place(word.from - 0.6f)
            val u1 = place(word.to + 1.6f)
            val p = listOf(0f, 1f).flatMap { v -> listOf(u0, u1).map { u -> PPoint(a.x + (b.x - a.x) * u + (d.x - a.x) * v, a.y + (b.y - a.y) * u + (d.y - a.y) * v) } }
            OcrWord(text.trim(), PRect(p.minOf { it.x }, p.minOf { it.y }, p.maxOf { it.x }, p.maxOf { it.y }))
        }
        return Text(line, words, if (count == 0) 0f else sum / count)
    }

    private companion object {
        const val SIDE = 1280f
        const val ROW = 48
        val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        val SPREAD = floatArrayOf(0.229f, 0.224f, 0.225f)
    }
}
