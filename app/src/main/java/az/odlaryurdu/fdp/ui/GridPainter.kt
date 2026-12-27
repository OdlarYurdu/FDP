package az.odlaryurdu.fdp.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import az.odlaryurdu.fdp.data.extractAsset
import az.odlaryurdu.fdp.table.Area
import az.odlaryurdu.fdp.table.Cell
import az.odlaryurdu.fdp.table.CellArt
import az.odlaryurdu.fdp.table.Choice
import az.odlaryurdu.fdp.table.Edge
import az.odlaryurdu.fdp.table.Failure
import az.odlaryurdu.fdp.table.Level
import az.odlaryurdu.fdp.table.Look
import az.odlaryurdu.fdp.table.Names
import az.odlaryurdu.fdp.table.NumberFormats
import az.odlaryurdu.fdp.table.Rich
import az.odlaryurdu.fdp.table.Sheet
import az.odlaryurdu.fdp.table.SheetView
import az.odlaryurdu.fdp.table.Side
import az.odlaryurdu.fdp.table.Tones
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The letters that come with the app. They are as wide as those of Office, so that everything fits its cell. */
class GridFonts(private val context: Context) {
    private val faces = ConcurrentHashMap<String, Typeface>()

    /** Reads what [looks] need, so that drawing never has to. */
    fun prepare(looks: List<Look>) = looks.distinctBy { it.face }.forEach(::of)

    fun of(l: Look): Typeface = l.face.let { face -> faces.getOrPut(face) { runCatching { Typeface.createFromFile(context.extractAsset("fonts/$face.ttf")) }.getOrDefault(Typeface.DEFAULT) } }
}

/** The colours of a sheet and of what stands around it. */
class GridColours(
    val paper: Int, val ink: Int, val line: Int, val head: Int, val headInk: Int, val headOn: Int, val headOnInk: Int, val accent: Int, val hit: Int, val hitNow: Int, val dark: Boolean,
) {
    /** Paper that somebody has painted white is only paper. On a dark ground pale colours become deep ones of the same kind, or they would dazzle. */
    fun ground(fill: Int?): Int? = when {
        fill == null -> null
        !dark -> onPaper(fill)
        min(fill shr 16 and 0xFF, min(fill shr 8 and 0xFF, fill and 0xFF)) > 240 -> null
        else -> deep(fill)
    }

    private fun deep(c: Int): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(c, hsl)
        hsl[1] *= 0.8f
        // The paler it was, the nearer to the paper it is now, so what stood out still does.
        hsl[2] = if (hsl[2] > 0.5f) 0.42f - (hsl[2] - 0.5f) * 0.56f else min(hsl[2], 0.42f)
        return ColorUtils.HSLToColor(hsl)
    }

    /** In the light of the paper, which can be a warm one. */
    private fun onPaper(c: Int): Int {
        fun one(shift: Int) = (c ushr shift and 0xFF) * (paper ushr shift and 0xFF) / 255 shl shift
        return (0xFF shl 24) or one(16) or one(8) or one(0)
    }

    /** For charts and figures. Their own colours stay, but white and grey ones become those of this paper. */
    val tones: Tones = object : Tones {
        override val isDark = this@GridColours.dark
        /** Grounds that are other ones here than in the file. */
        private val changed = ConcurrentHashMap.newKeySet<Int>().apply { add(paper and 0xFFFFFF) }
        override fun ground(c: Int) = when {
            c and 0xFFFFFF == 0xFFFFFF -> c and (0xFF shl 24) or (paper and 0xFFFFFF)
            !isDark -> c
            isGrey(c) && light(c) > 200 -> turned(c).also { changed += it and 0xFFFFFF }
            // One that was as dark as this paper from the start is told apart from it by a shade that nobody sees.
            c and 0xFFFFFF == paper and 0xFFFFFF -> c xor 0x010101
            else -> c
        }
        /** What was made for a ground that is still the same stays, too. */
        override fun ink(c: Int, on: Int): Int = if (!isDark || on and 0xFFFFFF !in changed) c else if (isGrey(c)) turned(c) else ColorUtils.setAlphaComponent(this@GridColours.ink(c, on or (0xFF shl 24)), c ushr 24)
        private fun light(c: Int) = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
        private fun isGrey(c: Int) = maxOf(Color.red(c), Color.green(c), Color.blue(c)) - minOf(Color.red(c), Color.green(c), Color.blue(c)) < 24
        /** As far from this paper as it was from a white one. */
        private fun turned(c: Int) = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(paper, ink, (255 - light(c)) / 255f), c ushr 24)
    }

    /** A colour for letters that can be read on [ground]. */
    fun ink(wanted: Int?, ground: Int?): Int {
        val under = ground ?: paper
        if (wanted == null) return if (ground == null || dark && ColorUtils.calculateLuminance(under) < 0.12) ink else if (ColorUtils.calculateLuminance(under) > 0.2) 0xFF1B1B21.toInt() else 0xFFFFFFFF.toInt()
        if (!dark) return wanted
        var c: Int = wanted
        val towards = if (ColorUtils.calculateLuminance(under) > 0.3) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        repeat(6) { if (ColorUtils.calculateContrast(c, under or (0xFF shl 24)) < 4) c = ColorUtils.blendARGB(c, towards, 0.25f) }
        return c
    }

    companion object {
        /** For the small picture in the list, where all pages are white. */
        val LIGHT = GridColours(-1, 0xFF1B1B21.toInt(), 0xFFDCDCE4.toInt(), 0xFFF0EFF6.toInt(), 0xFF5B5B66.toInt(), 0xFFE4DEFF.toInt(), 0xFF1D0061.toInt(), 0xFF6A46F0.toInt(), 0, 0, false)

        fun of(s: ColorScheme) = GridColours(
            s.surfaceContainerLowest.toArgb(), s.onSurface.toArgb(), s.outlineVariant.copy(alpha = 0.55f).toArgb(), s.surfaceContainer.toArgb(), s.onSurfaceVariant.toArgb(),
            s.primaryContainer.toArgb(), s.onPrimaryContainer.toArgb(), s.primary.toArgb(), 0x66FFD600, 0x99FF8F00.toInt(), s.isDark,
        )
    }
}

/**
 * Draws the part of a sheet that is on the screen.
 * @param scope where charts and pictures are made ready, or null to wait for them
 */
class GridPainter(private val fonts: GridFonts, scope: CoroutineScope? = null) {
    /**
     * The words of a cell, ready to be drawn.
     * @property wide and [high] what they need, in pixels of the sheet, before they are turned
     * @property gap where they are drawn apart until they fill the cell, or -1
     * @property room at the left that a sign takes
     */
    private class Drawn(val look: Look, val text: String, val ink: Int, val ground: Int?, val side: Side, val wide: Float, val high: Float, val block: StaticLayout? = null, val squeeze: Float = 1f, val size: Float = 1f, val gap: Int = -1, val wraps: Boolean = false, val room: Float = 0f)

    private val drawn = HashMap<Long, Drawn>()
    private var drawnFor: List<Any?> = emptyList()
    private val drawings = DrawingPainter(fonts, scope)
    private val letters = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
    private val fill = Paint()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val box = RectF()
    private val shape = Path()

    /** @param hits places that were found, by [Sheet.key], and the current one of them */
    fun draw(canvas: Canvas, width: Float, height: Float, v: SheetView, c: GridColours, hits: Set<Long> = emptySet(), hit: Long = -1) {
        val now = listOf(v, v.columns, c)
        if (now != drawnFor || drawn.size > 40_000) {
            drawn.clear()
            drawnFor = now
        }
        canvas.drawColor(c.paper)
        val x = v.headWidth + v.frozenWidth
        val y = v.headHeight + v.frozenHeight
        pane(canvas, v, c, x, y, width, height, false, false, hits, hit)
        if (v.frozenColumns > 0) pane(canvas, v, c, v.headWidth, y, x, height, true, false, hits, hit)
        if (v.frozenRows > 0) pane(canvas, v, c, x, v.headHeight, width, y, false, true, hits, hit)
        if (v.frozenRows > 0 && v.frozenColumns > 0) pane(canvas, v, c, v.headWidth, v.headHeight, x, y, true, true, hits, hit)
        // What stands still throws a shadow on what goes away below it.
        val d = v.density
        fun shade(l: Float, t: Float, r: Float, b: Float) { fill.color = if (c.dark) 0x55FFFFFF else 0x33000000; canvas.drawRect(l, t, r, b, fill) }
        if (v.frozenColumns > 0) shade(x - d / 2, v.headHeight, x + if (v.x > 0) 2 * d else d / 2, height)
        if (v.frozenRows > 0) shade(v.headWidth, y - d / 2, width, y + if (v.y > 0) 2 * d else d / 2)
        heads(canvas, v, c, width, height)
        handles(canvas, v, c, width, height)
    }

    private fun pane(canvas: Canvas, v: SheetView, c: GridColours, l: Float, t: Float, r: Float, b: Float, stillX: Boolean, stillY: Boolean, hits: Set<Long>, hit: Long) {
        if (r <= l || b <= t) return
        val scale = v.scale
        val ox = v.originX(stillX)
        val oy = v.originY(stillY)
        fun sx(column: Int) = (ox + v.columns.start(column) * scale).toFloat()
        fun sy(row: Int) = (oy + v.rows.start(row) * scale).toFloat()
        val left = v.columnAt(l + 0.5f)
        val right = v.columnAt(r - 0.5f)
        val top = v.rowAt(t + 0.5f)
        val bottom = v.rowAt(b - 0.5f)
        val sheet = v.sheet
        val seen = Area(top, left, bottom, right)
        val joined = sheet.merged.filter { it.touches(seen) }
        canvas.save()
        canvas.clipRect(l, t, r, b)
        if (sheet.grid) {
            fill.color = c.line
            val thin = max(1f, v.density * 0.75f)
            for (column in left..right) if (!v.columns.isHidden(column)) sx(column + 1).let { canvas.drawRect(it - thin, t, it, b, fill) }
            for (row in top..bottom) if (!v.rows.isHidden(row)) sy(row + 1).let { canvas.drawRect(l, it - thin, r, it, fill) }
        }
        val rows = (top..bottom).filterNot(v.rows::isHidden)
        val columns = (left..right).filterNot(v.columns::isHidden)
        // Grounds first, so that no cell covers the words of another one.
        for (row in rows) {
            val cells = sheet.row(row)
            for (column in columns) {
                if (joined.any { it.has(row, column) }) continue
                val cell = cells?.at(column)
                if (cell == null && !hasLook(sheet, row, column)) continue
                box.set(sx(column), sy(row), sx(column + 1), sy(row + 1))
                ground(canvas, prepared(v, c, cell, row, column), v)
            }
        }
        for (m in joined) {
            box.set(sx(m.left), sy(m.top), sx(m.right + 1), sy(m.bottom + 1))
            fill.color = c.paper
            canvas.drawRect(box.left, box.top, box.right - v.density * 0.75f, box.bottom - v.density * 0.75f, fill)
            ground(canvas, prepared(v, c, sheet.cell(m.top, m.left), m.top, m.left), v)
        }
        // What was found is marked below its words, as with a pen.
        if (hits.isNotEmpty()) for (row in rows) for (column in columns) {
            val key = Sheet.key(row, column)
            if (key !in hits) continue
            val m = joined.firstOrNull { it.has(row, column) } ?: Area(row, column, row, column)
            box.set(sx(m.left), sy(m.top), sx(m.right + 1), sy(m.bottom + 1))
            fill.color = if (key == hit) c.hitNow else c.hit
            canvas.drawRect(box, fill)
        }
        for (row in rows) {
            val line = sheet.row(row) ?: continue
            val at = line.columns.binarySearch(left).let { if (it < 0) -it - 1 else it }
            // Words of cells outside may reach in here.
            for (k in (at - 1).coerceAtLeast(0) until line.cells.size) {
                val column = line.columns[k]
                val cell = line.cells[k]
                if ((cell.value != null || cell.formula != null) && joined.none { it.has(row, column) } && !v.columns.isHidden(column)) {
                    val d = prepared(v, c, cell, row, column)
                    box.set(sx(column), sy(row), sx(column + 1), sy(row + 1))
                    val need = (d.wide + 6 + d.room + d.look.indent * 9) * scale
                    if (d.look.across) {
                        // In the middle of all places after it that are empty and alike.
                        var to = column
                        while (to + 1 < v.columns.count && isFree(v, joined, row, to + 1) && sheet.look(sheet.cell(row, to + 1), row, to + 1).across) to++
                        box.right = sx(to + 1)
                        words(canvas, d, v, box.left, box.right)
                    } else if (!d.wraps && d.look.turn == 0 && d.squeeze == 1f && need > box.width() && (cell.value == null || cell.value is CharSequence)) {
                        // Longer words go on over empty places beside them.
                        var from = column
                        var to = column
                        if (d.side != Side.RIGHT) while (sx(to + 1) - box.left < need && to + 1 < v.columns.count && isFree(v, joined, row, to + 1)) to++
                        if (d.side != Side.LEFT) while (box.right - sx(from) < need && from > 0 && isFree(v, joined, row, from - 1)) from--
                        if (sheet.grid) open(canvas, v, c, row, from, to, when (d.side) {
                            Side.RIGHT -> box.right - need..box.right
                            Side.CENTRE -> box.centerX() - need / 2..box.centerX() + need / 2
                            else -> box.left..box.left + need
                        }, ::sx)
                        words(canvas, d, v, sx(from), sx(to + 1))
                    } else words(canvas, d, v, box.left, box.right)
                }
                if (column > right) break
            }
        }
        for (m in joined) {
            box.set(sx(m.left), sy(m.top), sx(m.right + 1), sy(m.bottom + 1))
            words(canvas, prepared(v, c, sheet.cell(m.top, m.left), m.top, m.left), v, box.left, box.right)
        }
        if (sheet.sparks.isNotEmpty()) for (row in rows) for (column in columns) {
            val spark = sheet.sparks[Sheet.key(row, column)] ?: continue
            val m = sheet.mergedAt(row, column) ?: Area(row, column, row, column)
            box.set(sx(m.left), sy(m.top), sx(m.right + 1), sy(m.bottom + 1))
            val ground = c.ground(sheet.look(sheet.cell(row, column), row, column).fill)
            canvas.save()
            canvas.translate(box.left, box.top)
            canvas.scale(scale, scale)
            CellArt.spark(CanvasPen(canvas, fonts, scale), spark, box.width() / scale, box.height() / scale) { c.ink(it, ground) }
            canvas.restore()
        }
        for (row in rows) for (column in columns) {
            val cell = sheet.cell(row, column)
            if (cell == null && !hasLook(sheet, row, column)) continue
            val look = prepared(v, c, cell, row, column).look
            if (look.left == null && look.top == null && look.right == null && look.bottom == null && look.rising == null && look.falling == null) continue
            val m = joined.firstOrNull { it.has(row, column) }
            box.set(sx(column), sy(row), sx(column + 1), sy(row + 1))
            if (m == null || row == m.top && column == m.left) {
                if (m != null) box.set(sx(m.left), sy(m.top), sx(m.right + 1), sy(m.bottom + 1))
                edge(canvas, look.falling, c, v, box.left, box.top, box.right, box.bottom)
                edge(canvas, look.rising, c, v, box.left, box.bottom, box.right, box.top)
                box.set(sx(column), sy(row), sx(column + 1), sy(row + 1))
            }
            if (m == null || column == m.left) edge(canvas, look.left, c, v, box.left, box.top, box.left, box.bottom)
            if (m == null || row == m.top) edge(canvas, look.top, c, v, box.left, box.top, box.right, box.top)
            if (m == null || column == m.right) edge(canvas, look.right, c, v, box.right, box.top, box.right, box.bottom)
            if (m == null || row == m.bottom) edge(canvas, look.bottom, c, v, box.left, box.bottom, box.right, box.bottom)
        }
        if (sheet.notes.isNotEmpty()) for (row in rows) for (column in columns) {
            if (Sheet.key(row, column) in sheet.notes) {
                val m = joined.firstOrNull { it.has(row, column) } ?: Area(row, column, row, column)
                box.set(sx(m.left), sy(m.top), sx(m.right + 1), sy(m.bottom + 1))
                val s = 7 * scale
                shape.rewind()
                shape.moveTo(box.right - s, box.top)
                shape.lineTo(box.right, box.top)
                shape.lineTo(box.right, box.top + s)
                shape.close()
                fill.color = 0xFFE5484D.toInt()
                canvas.drawPath(shape, fill)
            }
        }
        for (d in sheet.drawings) {
            val place = d.anchor.box(v.columns, v.rows)
            val dx = (ox + place.x * scale).toFloat()
            val dy = (oy + place.y * scale).toFloat()
            // Arrows and tips may reach a little beyond their place.
            val more = 40 * scale
            if (dx < r + more && dy < b + more && dx + place.width * scale > l - more && dy + place.height * scale > t - more) drawings.draw(canvas, d, v.formats, c, dx, dy, place, scale)
        }
        v.area?.let { a ->
            // Far beyond the edges a rectangle would lose its corners.
            box.set(sx(a.left).coerceIn(l - 99, r + 99), sy(a.top).coerceIn(t - 99, b + 99), sx(a.right + 1).coerceIn(l - 99, r + 99), sy(a.bottom + 1).coerceIn(t - 99, b + 99))
            if (!a.isOne) {
                fill.color = ColorUtils.setAlphaComponent(c.accent, if (c.dark) 0x44 else 0x26)
                canvas.drawRect(box, fill)
            }
            line.color = c.accent
            line.strokeWidth = 2 * v.density
            line.pathEffect = null
            canvas.drawRect(box, line)
        }
        canvas.restore()
    }

    /** Takes away the thin lines of the sheet between the places [from] and [to] where [words] go through them. */
    private fun open(canvas: Canvas, v: SheetView, c: GridColours, row: Int, from: Int, to: Int, words: ClosedFloatingPointRange<Float>, x: (Int) -> Float) {
        val thin = max(1f, v.density * 0.75f)
        fill.color = c.paper
        for (column in from until to) {
            val at = x(column + 1)
            if (at !in words || v.sheet.look(v.sheet.cell(row, column), row, column).fill != null) continue
            canvas.drawRect(at - thin, box.top, at, box.bottom - thin, fill)
        }
    }

    /** Whether a place without a cell can have a look all the same. */
    private fun hasLook(sheet: Sheet, row: Int, column: Int) =
        sheet.columnLooks[column] != null || sheet.row(row)?.look?.let { it != 0 } == true || sheet.dresses.any { d -> d.areas.any { it.has(row, column) } }

    private fun isFree(v: SheetView, joined: List<Area>, row: Int, column: Int) = v.sheet.cell(row, column)?.value == null && joined.none { it.has(row, column) }

    private fun set(look: Look, size: Float) {
        letters.typeface = fonts.of(look)
        letters.textSize = look.size * PX_PER_POINT * size
        letters.isUnderlineText = look.underline
        letters.isStrikeThruText = look.strike
        letters.textScaleX = 1f
    }

    /** Letters of a part of a cell that look unlike the others. */
    private class Piece(val face: Typeface, val size: Float, val ink: Int, val underline: Boolean, val strike: Boolean, val rise: Int) : MetricAffectingSpan() {
        override fun updateMeasureState(p: TextPaint) {
            p.typeface = face
            p.textSize = if (rise == 0) size else size * 0.65f
            if (rise != 0) p.baselineShift -= (size * if (rise > 0) 0.35f else -0.12f).toInt()
        }

        override fun updateDrawState(p: TextPaint) {
            updateMeasureState(p)
            p.color = ink
            p.isUnderlineText = underline
            p.isStrikeThruText = strike
        }
    }

    private fun pieces(text: Rich, shown: String, look: Look, c: GridColours, ground: Int?): CharSequence {
        val out = SpannableStringBuilder(shown)
        text.runs.forEachIndexed { i, run ->
            val end = (text.runs.getOrNull(i + 1)?.start ?: shown.length).coerceAtMost(shown.length)
            val l = run.on(look)
            if (run.start < end) out.setSpan(Piece(fonts.of(l), l.size * PX_PER_POINT, c.ink(l.colour, ground), l.underline, l.strike, run.rise), run.start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }

    private fun block(text: CharSequence, ink: Int, room: Float, side: Side, most: Int = 200) =
        StaticLayout.Builder.obtain(text, 0, text.length, TextPaint(letters).apply { color = ink }, room.toInt().coerceAtLeast(1))
            .setAlignment(when (side) { Side.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE; Side.CENTRE -> Layout.Alignment.ALIGN_CENTER; else -> Layout.Alignment.ALIGN_NORMAL })
            .setIncludePad(false).setMaxLines(most).build()

    private fun prepared(v: SheetView, c: GridColours, cell: Cell?, row: Int, column: Int): Drawn = drawn.getOrPut(Sheet.key(row, column)) {
        val look = v.sheet.look(cell, row, column)
        val shown = v.formats.show(cell?.value, look.format)
        val ground = c.ground(look.fill)
        val value = cell?.value
        // Some formulas have no value in the file and are none that can be computed here.
        val open = value == null && cell?.formula != null
        val ink = if (open) ColorUtils.setAlphaComponent(c.ink(null, ground), 0x88) else c.ink(shown.colour ?: look.colour, ground)
        val side = if (look.across) Side.CENTRE else if (look.side != Side.USUAL) look.side else if (cell?.number != null) Side.RIGHT else if (value is Boolean || value is Failure) Side.CENTRE else Side.LEFT
        val sign = if (look.mark != null) look.size * PX_PER_POINT + 2 else 0f
        if (look.barAlone || look.mark?.alone == true) return@getOrPut Drawn(look, "", ink, ground, side, 0f, 0f)
        var text = if (open) "=" + cell.formula else shown.text
        // What nobody can see need not be measured.
        if (text.length > MOST_LETTERS) text = text.take(MOST_LETTERS)
        set(look, 1f)
        val line = letters.descent() - letters.ascent()
        val area = v.sheet.mergedAt(row, column) ?: Area(row, column, row, column)
        val isUp = look.turn == 90 || look.turn == -90
        val room = if (isUp) (v.rows.start(area.bottom + 1) - v.rows.start(area.top)).toFloat() - 4 else (v.columns.start(area.right + 1) - v.columns.start(area.left)).toFloat() - 6 - sign - look.indent * 9
        val isText = value is CharSequence
        val rich = (value as? Rich)?.takeIf { shown.text == it.toString() }
        if (look.turn == Look.STACKED) {
            val tall = text.filter { it != '\n' }.take(200).toList().joinToString("\n")
            val wide = text.maxOfOrNull { letters.measureText(it.toString()) } ?: 0f
            return@getOrPut block(tall, ink, wide + 1, Side.CENTRE).let { Drawn(look, text, ink, ground, if (look.side == Side.USUAL) Side.CENTRE else side, it.width.toFloat(), it.height.toFloat(), it, wraps = true) }
        }
        if (look.wrap && isText && room > 8 && (look.turn == 0 || isUp)) {
            // Along the way of turned words lies what is above and below in others.
            val along = if (!isUp) side else when (look.level) { Level.MIDDLE -> Side.CENTRE; Level.BOTTOM -> if (look.turn > 0) Side.LEFT else Side.RIGHT; Level.TOP -> if (look.turn > 0) Side.RIGHT else Side.LEFT }
            val b = block(if (rich != null) pieces(rich, text, look, c, ground) else text, ink, room, along)
            return@getOrPut Drawn(look, text, ink, ground, side, room, b.height.toFloat(), b, wraps = true, room = sign)
        }
        text = text.replace('\n', ' ')
        if (rich != null) {
            val whole = pieces(rich, text, look, c, ground)
            val b = block(whole, ink, Layout.getDesiredWidth(whole, letters) + 2, Side.LEFT, 1)
            val size = if (look.shrink && b.width > room) (room / b.width).coerceAtLeast(0.2f) else 1f
            return@getOrPut Drawn(look, text, ink, ground, side, b.width * size, b.height * size, b, size = size, room = sign)
        }
        var width = letters.measureText(text)
        var squeeze = 1f
        if (look.shrink && width > room) {
            val size = (room / width).coerceAtLeast(0.2f)
            return@getOrPut Drawn(look, text, ink, ground, side, width * size, line * size, size = size, room = sign)
        }
        if (value is Double && width > room && room > 0 && look.turn == 0) {
            // Half a number would be a wrong one: fewer places, then narrower digits, and at last only a hint.
            if (look.format == NumberFormats.GENERAL) for (places in 8 downTo 0) {
                if (width <= room) break
                text = v.formats.show(value, if (places == 0) "0" else "0." + "#".repeat(places)).text.trimEnd('.', ',')
                width = letters.measureText(text)
            }
            if (width > room) squeeze = room / width
            if (squeeze < 0.7f) {
                text = "#".repeat((room / letters.measureText("#")).toInt().coerceAtLeast(1))
                width = letters.measureText(text)
                squeeze = 1f
            }
        }
        Drawn(look, text, ink, ground, side, width * squeeze, line, squeeze = squeeze, gap = if (squeeze == 1f && text == shown.text) shown.gap else -1, room = sign)
    }

    private fun ground(canvas: Canvas, d: Drawn, v: SheetView) {
        if (d.ground != null) {
            fill.color = d.ground
            canvas.drawRect(box, fill)
        }
        val look = d.look
        val gap = 2 * v.scale
        if (look.bar > 0) {
            val left = box.left + gap + (box.width() - 2 * gap) * look.barFrom
            val right = left + (box.width() - 2 * gap) * look.bar
            fill.color = ColorUtils.setAlphaComponent(look.barColour, 0x99)
            if (look.barFades) fill.shader = LinearGradient(left, 0f, right, 0f, ColorUtils.setAlphaComponent(look.barColour, 0xBB), ColorUtils.setAlphaComponent(look.barColour, 0x33), Shader.TileMode.CLAMP)
            canvas.drawRoundRect(left, box.top + gap, right, box.bottom - gap, gap / 2, gap / 2, fill)
            fill.shader = null
        }
        look.mark?.let { m ->
            val size = min(look.size * PX_PER_POINT, box.height() / v.scale - 2)
            if (size < 3) return
            val x = if (m.alone && d.side == Side.CENTRE) box.centerX() - size * v.scale / 2 else if (m.alone && d.side == Side.RIGHT) box.right - gap - size * v.scale else box.left + gap
            val y = when (look.level) { Level.TOP -> box.top + v.scale; Level.MIDDLE -> box.centerY() - size * v.scale / 2; Level.BOTTOM -> box.bottom - v.scale * 1.5f - size * v.scale }
            canvas.save()
            canvas.translate(x, y)
            canvas.scale(v.scale, v.scale)
            CellArt.sign(CanvasPen(canvas, fonts, v.scale), m, size)
            canvas.restore()
        }
    }

    /** Writes the words of a cell that is at [box], and nothing beyond [from] and [to]. */
    private fun words(canvas: Canvas, d: Drawn, v: SheetView, from: Float, to: Float) {
        if (d.text.isEmpty()) return
        val scale = v.scale
        val gap = 3 * scale
        val indent = d.look.indent * 9 * scale
        val w = d.wide * scale
        val h = d.high * scale
        val turn = d.look.turn.takeIf { it != Look.STACKED } ?: 0
        val rad = Math.toRadians(turn.toDouble())
        val sin = abs(sin(rad)).toFloat()
        val cos = cos(rad).toFloat()
        val wide = w * cos + h * sin
        val high = w * sin + h * cos
        val slants = turn != 0 && abs(turn) != 90
        val x = when {
            // The end that is at the bottom stands in the middle.
            slants && d.side == Side.CENTRE -> if (turn > 0) box.centerX() - h * sin / 2 else box.centerX() + h * sin / 2 - wide
            d.side == Side.RIGHT -> box.right - gap - indent - wide
            d.side == Side.CENTRE -> box.centerX() - wide / 2 + d.room * scale / 2
            else -> box.left + gap + indent + d.room * scale
        }
        var y = when (d.look.level) { Level.TOP -> box.top + scale; Level.MIDDLE -> box.centerY() - high / 2; Level.BOTTOM -> box.bottom - scale - high }
        // Of several lines that do not fit, the first ones are seen.
        if (d.wraps && turn == 0 && h >= box.height()) y = box.top
        val clips = turn != 0 || d.wraps || x < from || x + wide > to || high > box.height() + 2 * scale
        if (clips) {
            canvas.save()
            canvas.clipRect(if (slants) box.left - v.density * 2000 else from, box.top, if (slants) box.right + v.density * 2000 else to, box.bottom)
        }
        if (turn == 0) content(canvas, d, x, y, scale) else {
            canvas.translate(x + wide / 2, y + high / 2)
            canvas.rotate(-turn.toFloat())
            content(canvas, d, -w / 2, -h / 2, scale)
        }
        if (clips) canvas.restore()
    }

    private fun content(canvas: Canvas, d: Drawn, x: Float, y: Float, scale: Float) {
        if (d.block != null) {
            canvas.save()
            canvas.translate(x, y)
            canvas.scale(scale * d.size, scale * d.size)
            d.block.draw(canvas)
            canvas.restore()
            return
        }
        set(d.look, scale * d.size)
        letters.color = d.ink
        letters.textScaleX = d.squeeze
        val line = y - letters.ascent()
        val inner = box.width() - (6 + d.look.indent * 9 + d.room) * scale
        if (d.gap in 0 until d.text.length && d.look.turn == 0 && d.wide * scale < inner) {
            // What is before the gap stands at the left, and the rest at the right.
            val left = box.left + (3 + d.room) * scale
            canvas.drawText(d.text, 0, d.gap, left, line, letters)
            canvas.drawText(d.text, d.gap, d.text.length, box.right - 3 * scale - letters.measureText(d.text, d.gap, d.text.length), line, letters)
        } else canvas.drawText(d.text, x, line, letters)
    }

    private fun edge(canvas: Canvas, e: Edge?, c: GridColours, v: SheetView, x1: Float, y1: Float, x2: Float, y2: Float) {
        if (e == null) return
        line.color = c.ink(e.colour, null).let { if (e.colour == null) ColorUtils.setAlphaComponent(it, 0xCC) else it }
        line.strokeWidth = max(1f, e.width * v.density * v.zoom.coerceIn(0.6f, 1.5f))
        line.pathEffect = if (e.dashed) DashPathEffect(floatArrayOf(4 * v.scale, 3 * v.scale), 0f) else null
        if (!e.double) return canvas.drawLine(x1, y1, x2, y2, line)
        // Two thin lines with a gap that can still be seen.
        line.strokeWidth = max(1f, line.strokeWidth / 3)
        val far = max(line.strokeWidth * 2, 1.2f * v.scale) / 2
        val dx = if (abs(x2 - x1) < abs(y2 - y1)) far else 0f
        val dy = if (dx == 0f) far else 0f
        canvas.drawLine(x1 - dx, y1 - dy, x2 - dx, y2 - dy, line)
        canvas.drawLine(x1 + dx, y1 + dy, x2 + dx, y2 + dy, line)
    }

    // ---- Around the sheet ---------------------------------------------------------------------

    private fun heads(canvas: Canvas, v: SheetView, c: GridColours, width: Float, height: Float) {
        val a = v.area
        val d = v.density
        val scale = v.scale
        letters.typeface = Typeface.DEFAULT
        letters.isUnderlineText = false
        letters.isStrikeThruText = false
        letters.textScaleX = 1f
        fill.color = c.head
        canvas.drawRect(0f, 0f, width, v.headHeight, fill)
        canvas.drawRect(0f, 0f, v.headWidth, height, fill)

        fun columns(from: Float, to: Float) {
            if (to <= from) return
            canvas.save()
            canvas.clipRect(from, 0f, to, v.headHeight)
            letters.textSize = 12 * d
            val y = v.headHeight / 2 - (letters.ascent() + letters.descent()) / 2
            for (column in v.columnAt(from + 0.5f)..v.columnAt(to - 0.5f)) {
                val w = v.columns.size(column) * scale
                if (w == 0f) continue
                val x = v.screenX(column)
                val on = a != null && column in a.left..a.right
                if (on) { fill.color = c.headOn; canvas.drawRect(x, 0f, x + w, v.headHeight, fill) }
                fill.color = c.line
                canvas.drawRect(x + w - d, 0f, x + w, v.headHeight, fill)
                letters.color = if (on) c.headOnInk else c.headInk
                val name = Names.column(column)
                val n = letters.measureText(name)
                if (n < w - 2 * d) canvas.drawText(name, x + (w - n) / 2, y, letters)
            }
            canvas.restore()
        }

        fun rows(from: Float, to: Float) {
            if (to <= from) return
            canvas.save()
            canvas.clipRect(0f, from, v.headWidth, to)
            for (row in v.rowAt(from + 0.5f)..v.rowAt(to - 0.5f)) {
                val h = v.rows.size(row) * scale
                if (h == 0f) continue
                val y = v.screenY(row)
                val on = a != null && row in a.top..a.bottom
                if (on) { fill.color = c.headOn; canvas.drawRect(0f, y, v.headWidth, y + h, fill) }
                fill.color = c.line
                canvas.drawRect(0f, y + h - d, v.headWidth, y + h, fill)
                letters.textSize = min(12 * d, h * 0.85f)
                letters.color = if (on) c.headOnInk else c.headInk
                val name = (row + 1).toString()
                if (letters.textSize > 5 * d) canvas.drawText(name, (v.headWidth - letters.measureText(name)) / 2, y + h / 2 - (letters.ascent() + letters.descent()) / 2, letters)
            }
            canvas.restore()
        }

        val x = v.headWidth + v.frozenWidth
        val y = v.headHeight + v.frozenHeight
        columns(x, width)
        columns(v.headWidth, x)
        rows(y, height)
        rows(v.headHeight, y)
        fill.color = if (v.choice?.kind == Choice.Kind.ALL) c.headOn else c.head
        canvas.drawRect(0f, 0f, v.headWidth, v.headHeight, fill)
        // The corner chooses everything.
        shape.rewind()
        shape.moveTo(v.headWidth - 6 * d, v.headHeight - 16 * d)
        shape.lineTo(v.headWidth - 6 * d, v.headHeight - 6 * d)
        shape.lineTo(v.headWidth - 16 * d, v.headHeight - 6 * d)
        shape.close()
        fill.color = ColorUtils.setAlphaComponent(c.headInk, 0x66)
        canvas.drawPath(shape, fill)
        fill.color = ColorUtils.setAlphaComponent(c.headInk, 0x44)
        canvas.drawRect(0f, v.headHeight - d / 2, width, v.headHeight + d / 2, fill)
        canvas.drawRect(v.headWidth - d / 2, 0f, v.headWidth + d / 2, height, fill)
    }

    /** Two dots to draw what is chosen wider, or a grip for the width of a column. */
    private fun handles(canvas: Canvas, v: SheetView, c: GridColours, width: Float, height: Float) {
        for ((x, y) in listOfNotNull(v.startHandle(), v.endHandle())) {
            if (x > width || y > height) continue
            fill.isAntiAlias = true
            fill.color = c.paper
            canvas.drawCircle(x, y, 8 * v.density, fill)
            fill.color = c.accent
            canvas.drawCircle(x, y, 6 * v.density, fill)
            fill.isAntiAlias = false
        }
        v.grip()?.let { x ->
            if (x < v.headWidth) return@let
            fill.isAntiAlias = true
            fill.color = c.accent
            val d = v.density
            canvas.drawRoundRect(x - 9 * d, 4 * d, x + 9 * d, v.headHeight - 4 * d, 9 * d, 9 * d, fill)
            fill.color = c.paper
            canvas.drawRect(x - 3 * d, 9 * d, x - 1.5f * d, v.headHeight - 9 * d, fill)
            canvas.drawRect(x + 1.5f * d, 9 * d, x + 3 * d, v.headHeight - 9 * d, fill)
            fill.isAntiAlias = false
        }
    }

    /** How wide a column must be for everything in it. */
    fun widthFor(v: SheetView, column: Int): Float {
        var most = 0f
        for ((n, row) in v.sheet.rows.withIndex()) {
            if (n > 20_000) break
            val cell = row.at(column)?.takeIf { it.value != null } ?: continue
            if (v.sheet.mergedAt(row.number, column) != null) continue
            val look = v.sheet.look(cell, row.number, column)
            set(look, 1f)
            for (part in v.text(cell, row.number, column).take(500).split('\n')) most = max(most, letters.measureText(part) + look.indent * 9)
        }
        return if (most == 0f) v.sheet.usualWidth else (most + 10).coerceIn(24f, 600f)
    }

    private companion object {
        const val PX_PER_POINT = 4f / 3
        const val MOST_LETTERS = 2000
    }
}

/** Where the dots are that change what is chosen. None for one that is chosen by its row or column, and none below what stands still. */
internal fun SheetView.startHandle(): Pair<Float, Float>? = handle { dot(it.top, it.left, screenX(it.left), screenY(it.top)) }
internal fun SheetView.endHandle(): Pair<Float, Float>? = handle { dot(it.bottom, it.right, screenX(it.right) + columns.size(it.right) * scale, screenY(it.bottom) + rows.size(it.bottom) * scale) }
private fun SheetView.handle(place: (Area) -> Pair<Float, Float>?) = area?.takeIf { choice?.kind == Choice.Kind.CELLS }?.let(place)
private fun SheetView.dot(row: Int, column: Int, x: Float, y: Float): Pair<Float, Float>? {
    val left = headWidth + if (column < frozenColumns) 0f else frozenWidth
    val top = headHeight + if (row < frozenRows) 0f else frozenHeight
    return if (x < left - 1 || y < top - 1) null else x to y
}

/** Where the width of the chosen column can be changed. */
internal fun SheetView.grip(): Float? = area?.takeIf { choice?.kind == Choice.Kind.COLUMNS }?.let { screenX(it.right) + columns.size(it.right) * scale }
