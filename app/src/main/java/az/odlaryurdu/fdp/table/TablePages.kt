package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.text.TextPages
import az.odlaryurdu.fdp.text.TextPages.escape
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Sheets as web pages that are then printed: for notes on them, for the printer, and for joining them with other documents. */
object TablePages {
    private const val MOST_ROWS = 20_000
    private const val MOST_CELLS = 300_000
    private const val MOST_COLUMNS = 256
    private const val MARGIN = 36
    private const val WIDEST_PAPER = 6000
    /** What needs more than an upright page has. */
    private const val WIDE = 1000
    private const val INK = 0x1b1b1f
    private const val BASE = "*{box-sizing:border-box}body{margin:0;color:#1b1b1f;-webkit-print-color-adjust:exact;print-color-adjust:exact}h2{font:600 13pt sans-serif;margin:0 0 10px}p{font:9pt sans-serif;color:#5b5b66}"

    /**
     * @param title above the table, or null
     * @param font the file of letters with this name, in Base64
     * @param measure how wide a text of a drawing is
     * @param picture makes a picture fit for a place, or gives null when it cannot be shown
     * @param more says that so many rows and columns are left out
     * @return null for a sheet with nothing in it
     */
    fun sheet(sheet: Sheet, formats: NumberFormats, title: String?, font: (String) -> String, measure: (String, Letters) -> Float = { t, l -> t.length * l.size * 0.66f }, picture: (ByteArray, Float, Float) -> ByteArray? = { b, _, _ -> b }, more: (rows: Int, columns: Int) -> String): TextPages.Sheet? {
        val faces = LinkedHashSet<String>()
        var pens = 0
        fun svg(w: Float, h: Float, place: String, draw: (Pen) -> Unit) = buildString {
            append("<svg width=\"").append(SvgPen.n(w)).append("\" height=\"").append(SvgPen.n(h)).append("\" style=\"").append(place).append("\">")
            draw(SvgPen(this, "g${pens++}_", faces, measure, picture))
            append("</svg>")
        }
        if (sheet.isChart) {
            val chart = sheet.drawings.firstOrNull() ?: return null
            val (wide, high) = TextPages.paper(WIDE)
            val body = title?.let { "<h2>${escape(it)}</h2>" }.orEmpty() + svg(wide - 2f * MARGIN, high - 2f * MARGIN - 40, "display:block") { chart.draw(it, wide - 2f * MARGIN, high - 2f * MARGIN - 40, formats) }
            return TextPages.Sheet("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>${letters(faces, font)}$BASE</style></head><body>$body</body></html>", wide, high, MARGIN)
        }
        val axis = Axis.columns(sheet)
        val heights = Axis.rows(sheet, axis)
        val places = sheet.drawings.map { it to it.anchor.box(axis, heights) }.filter { (_, b) -> b.width > 0 || b.height > 0 }
        val lastRow = maxOf(sheet.rows.lastOrNull { r -> !r.hidden && r.cells.any(::says) }?.number ?: -1, sheet.merged.maxOfOrNull { if (says(sheet.cell(it.top, it.left))) it.bottom else -1 } ?: -1, places.maxOfOrNull { heights.at(it.second.bottom - 1) } ?: -1)
        val used = maxOf(
            sheet.rows.maxOfOrNull { r -> r.cells.indexOfLast(::says).let { if (it < 0) -1 else r.columns[it] } } ?: -1,
            sheet.merged.maxOfOrNull { if (says(sheet.cell(it.top, it.left))) it.right else -1 } ?: -1, places.maxOfOrNull { axis.at(it.second.right - 1) } ?: -1,
            sheet.sparks.keys.maxOfOrNull { (it and 0xFFFFF).toInt() } ?: -1,
        )
        if (lastRow < 0 || used < 0) return null
        // Longer words may go on beyond the last column, as far as there is paper.
        val paperRoom = maxOf(TextPages.paper(WIDE).first - 2 * MARGIN - 2.0, axis.start(used + 1) * 1.2)
        var reach = axis.start(used + 1)
        for (r in sheet.rows.asSequence().filter { !it.hidden }.take(MOST_ROWS)) {
            val at = r.cells.indexOfLast(::says)
            if (at < 0) continue
            val value = r.cells[at].value as? CharSequence ?: continue
            val look = sheet.look(r.cells[at], r.number, r.columns[at])
            if (look.wrap || look.shrink || look.across || look.turn != 0 || look.side == Side.RIGHT) continue
            val start = axis.start(r.columns[at])
            // As wide as the widest letters could be.
            if (start + value.length * look.size * 2.0 < reach || sheet.mergedAt(r.number, r.columns[at]) != null) continue
            val wide = measure(value.toString().replace('\n', ' '), Letters(look.size, look.bold, look.italic, font = look.font)) * 1.05 + 12 + look.indent * 9
            reach = maxOf(reach, if (look.side == Side.CENTRE) start + (axis.size(r.columns[at]) + wide) / 2 else start + wide)
        }
        val lastColumn = if (reach <= axis.start(used + 1)) used else maxOf(used, axis.at(minOf(reach, paperRoom) - 1))
        val allColumns = (0..lastColumn).filterNot(axis::isHidden)
        val columns = allColumns.take(MOST_COLUMNS)
        if (columns.isEmpty()) return null
        val allRows = (0..lastRow).filterNot(heights::isHidden)
        val rows = allRows.take(minOf(MOST_ROWS, MOST_CELLS / columns.size))
        // What is joined, by its first cell that can be seen, and all the others that it covers.
        val spans = HashMap<Long, Area>()
        val covered = HashSet<Long>()
        val seenRows = rows.toHashSet()
        val seenColumns = columns.toHashSet()
        for (m in sheet.merged) {
            val r = (m.top..minOf(m.bottom, lastRow)).filter { it in seenRows }
            val c = (m.left..minOf(m.right, lastColumn)).filter { it in seenColumns }
            if (r.isEmpty() || c.isEmpty()) continue
            for (row in r) for (column in c) covered += Sheet.key(row, column)
            spans[Sheet.key(r[0], c[0])] = m
        }

        // Each drawing stands in the cell where it begins, and goes along with it when rows get higher.
        val drawn = HashMap<Long, StringBuilder>()
        for ((d, box) in places) {
            var row = heights.at(box.y)
            var column = axis.at(box.x)
            spans.entries.firstOrNull { it.value.has(row, column) }?.key?.let { row = (it shr 20).toInt(); column = (it and 0xFFFFF).toInt() }
            if (row !in seenRows || column !in seenColumns) continue
            val w = box.width.toFloat().coerceAtMost(WIDEST_PAPER.toFloat())
            val h = box.height.toFloat().coerceAtMost(WIDEST_PAPER.toFloat())
            val place = "position:absolute;z-index:1;overflow:visible;left:${SvgPen.n((box.x - axis.start(column)).toFloat())}px;top:${SvgPen.n((box.y - heights.start(row)).toFloat())}px"
            drawn.getOrPut(Sheet.key(row, column)) { StringBuilder() }.append(svg(w, h, place) { d.draw(it, w, h, formats) })
        }

        val classes = LinkedHashMap<String, String>()
        val body = StringBuilder()
        /** Places that are already taken by one before them. */
        val taken = HashSet<Long>()
        fun cell(row: Int, column: Int) {
            val key = Sheet.key(row, column)
            val span = spans[key]
            if (span == null && key in covered || taken.remove(key)) return
            val source = if (span != null) sheet.cell(span.top, span.left) else sheet.cell(row, column)
            val look = if (span != null) sheet.look(source, span.top, span.left) else sheet.look(source, row, column)
            val shown = formats.show(source?.value, look.format)
            val end = if (span != null) sheet.look(sheet.cell(span.bottom, span.right), span.bottom, span.right) else look
            val side = if (look.across) Side.CENTRE else if (look.side != Side.USUAL) look.side else if (source?.number != null) Side.RIGHT else if (source?.value is Boolean || source?.value is Failure) Side.CENTRE else Side.LEFT
            val style = style(look.copy(right = look.right ?: end.right, bottom = look.bottom ?: end.bottom), shown.colour ?: look.colour, side)
            val name = classes.getOrPut(style) { "c${classes.size}" }
            val wide = if (span != null) (span.left..span.right).sumOf { axis.size(it).toDouble() }.toFloat() else axis.size(column)
            val high = if (span != null) (span.top..span.bottom).sumOf { heights.size(it).toDouble() }.toFloat() else heights.size(row)
            // What lies in the cell without taking room there.
            val art = StringBuilder(drawn[key] ?: "")
            sheet.sparks[key]?.let { k -> art.append(svg(wide, high, "position:absolute;left:0;top:0") { CellArt.spark(it, k, wide, high) { c -> c } }) }
            val size = look.size * 4 / 3
            look.mark?.let { m -> art.append(svg(size, size, "position:absolute;left:2px;${if (look.level == Level.TOP) "top:1px" else if (look.level == Level.MIDDLE) "top:calc(50% - ${SvgPen.n(size / 2)}px)" else "bottom:1px"}") { CellArt.sign(it, m, size) }) }
            if (look.falling != null || look.rising != null) {
                art.append("<svg viewBox=\"0 0 100 100\" preserveAspectRatio=\"none\" style=\"position:absolute;left:0;top:0;width:100%;height:100%\">")
                for ((e, d) in listOf(look.falling to "M0 0L100 100", look.rising to "M0 100L100 0")) if (e != null) art.append("<path d=\"$d\" stroke=\"${rgb(e.colour ?: INK)}\" stroke-width=\"${e.width}\" vector-effect=\"non-scaling-stroke\"/>")
                art.append("</svg>")
            }
            body.append("<td class=\"").append(name).append(if (art.isEmpty() && (look.turn == 0 || abs(look.turn) == 90 || look.turn == Look.STACKED)) "" else " art")
            val names = body.length
            body.append('"')
            if (span != null) {
                val across = columns.count { it in span.left..span.right }
                val down = rows.count { it in span.top..span.bottom }
                if (across > 1) body.append(" colspan=\"").append(across).append('"')
                if (down > 1) body.append(" rowspan=\"").append(down).append('"')
            } else if (look.across && source?.value != null) {
                val more = columns.asSequence().dropWhile { it <= column }.takeWhile { c -> sheet.cell(row, c)?.value == null && Sheet.key(row, c) !in covered && Sheet.key(row, c) !in drawn && sheet.look(sheet.cell(row, c), row, c).across }.onEach { taken += Sheet.key(row, it) }.count()
                if (more > 0) body.append(" colspan=\"").append(more + 1).append('"')
            }
            if (look.bar > 0) {
                val from = SvgPen.n(look.barFrom * 100)
                val to = SvgPen.n((look.barFrom + look.bar) * 100)
                val c = rgb(look.barColour)
                body.append(" style=\"background:linear-gradient(90deg,transparent $from%,${c}99 $from%,$c${if (look.barFades) "33" else "99"} $to%,transparent $to%)\"")
            }
            body.append('>').append(art)
            var text = if (look.barAlone || look.mark?.alone == true) "" else shown.text
            if (text.isNotEmpty()) {
                faces += look.face
                val pad = if (look.mark != null) size + 2 else 0f
                val room = wide - 6 - pad - look.indent * 9
                val letters = Letters(look.size, look.bold, look.italic, font = look.font)
                fun need() = measure(text, letters)
                val value = source?.value
                val rich = (value as? Rich)?.takeIf { it.toString() == text }
                fun written(s: String) = if (rich != null) pieces(rich, look, s, faces) else escape(s)
                when {
                    look.turn == Look.STACKED -> body.append("<span style=\"writing-mode:vertical-rl;text-orientation:upright;letter-spacing:-.1em\">").append(written(text)).append("</span>")
                    abs(look.turn) == 90 -> body.append("<span style=\"display:inline-block;writing-mode:vertical-rl;max-height:").append(SvgPen.n(high)).append("px").append(if (look.turn > 0) ";transform:rotate(180deg)" else "").append("\">").append(written(text)).append("</span>")
                    look.turn != 0 -> {
                        val far = Math.toRadians(abs(look.turn).toDouble())
                        val tall = (need() * 1.05 * sin(far) + size * cos(far)).toFloat()
                        val from = if (side == Side.RIGHT) wide - 6 else if (side == Side.CENTRE) wide / 2 else size * 0.8f
                        val y = when (look.level) { Level.TOP -> "top:0"; Level.MIDDLE -> "top:calc(50% - ${SvgPen.n(tall / 2)}px)"; Level.BOTTOM -> "bottom:0" }
                        body.append("<div style=\"overflow:visible;position:absolute;left:0;$y;width:").append(SvgPen.n(from)).append("px;height:").append(SvgPen.n(tall)).append("px\"><span style=\"position:absolute;line-height:1.2;")
                            .append(if (look.turn > 0) "left:100%;bottom:0;transform-origin:0 100%" else "right:0;bottom:0;transform-origin:100% 100%").append(";transform:rotate(").append(-look.turn).append("deg)\">").append(written(text)).append("</span></div>")
                    }
                    value is Double && shown.gap in 0 until text.length && need() <= room -> body.append("<span style=\"display:flex;justify-content:space-between\"><span>").append(escape(text.take(shown.gap))).append("</span><span>").append(escape(text.drop(shown.gap))).append("</span></span>")
                    (value is Double || look.shrink && !look.wrap) && need() > room -> {
                        // Nothing of a number may be cut off.
                        if (value is Double && look.format == NumberFormats.GENERAL) for (places in 8 downTo 0) if (need() > room) text = formats.show(value, if (places == 0) "0" else "0." + "#".repeat(places)).text.trimEnd('.', ',')
                        val share = (room / need()).coerceIn(0.4f, 1f)
                        body.append("<span style=\"font-size:").append((share * 100).toInt()).append("%\">").append(if (value is Double) escape(text) else written(text)).append("</span>")
                    }
                    !look.wrap && span == null && !look.across && need() * 1.05f > room -> {
                        // Longer words go on over empty places beside them.
                        fun way(step: Int, most: Float): Float {
                            var over = 0f
                            var next = column + step
                            while (next in 0..lastColumn && over < most && sheet.cell(row, next)?.value == null && Sheet.key(row, next) !in covered && Sheet.key(row, next) !in spans) { over += axis.size(next); next += step }
                            return over
                        }
                        val more = need() * 1.05f + 12 - room
                        val before = if (side == Side.LEFT) 0f else way(-1, if (side == Side.CENTRE) more / 2 else more)
                        val after = if (side == Side.RIGHT) 0f else way(1, if (side == Side.CENTRE) more / 2 else more)
                        // In the middle both sides have to be the same, or the words would move away from it.
                        val even = if (side == Side.CENTRE) minOf(before, after) else 0f
                        val (l, r) = if (side == Side.CENTRE) even to even else before to after
                        body.insert(names, " out").append("<div style=\"position:relative;width:").append((room + l + r).roundToInt()).append("px;margin-left:").append(-l.roundToInt()).append("px\">")
                        // The thin lines of the sheet do not go through them.
                        if (sheet.grid) {
                            val start = 3 - l + if (side == Side.LEFT) look.indent * 9 + pad else 0f
                            val long = need() * 1.05f
                            val from = when (side) { Side.RIGHT -> start + room + l - long; Side.CENTRE -> start + l + (room - long) / 2; else -> start }
                            fun open(before: Int, x: Float) {
                                if (x < from || x > from + long || x !in start..start + room + l + r) return
                                val a = sheet.look(sheet.cell(row, before), row, before)
                                val b = sheet.look(sheet.cell(row, before + 1), row, before + 1)
                                if (a.fill == null && b.fill == null && a.right == null && b.left == null) body.append("<i style=\"left:").append(SvgPen.n(x - start - 1.5f)).append("px\"></i>")
                            }
                            var x = wide
                            var next = column
                            while (x < wide + r) { open(next, x); x += axis.size(++next) }
                            x = 0f
                            next = column
                            while (x > -l) { open(next - 1, x); x -= axis.size(--next) }
                        }
                        body.append("<b>").append(written(text.replace('\n', ' '))).append("</b></div>")
                    }
                    else -> body.append(written(if (look.wrap) text else text.replace('\n', ' ')))
                }
            }
            body.append("</td>")
        }
        fun row(row: Int) {
            body.append("<tr style=\"height:").append(ceil(heights.size(row)).toInt()).append("px\">")
            for (column in columns) cell(row, column)
            body.append("</tr>")
        }

        val width = columns.sumOf { axis.size(it).toDouble() }.roundToInt()
        if (title != null) body.append("<h2>").append(escape(title)).append("</h2>")
        body.append("<table style=\"width:").append(width).append("px\"><colgroup>")
        for (c in columns) body.append("<col style=\"width:").append(axis.size(c)).append("px\">")
        body.append("</colgroup>")
        // Headings that stand still are on every page.
        val still = rows.takeWhile { it < sheet.frozenRows }.let { h -> if (h.size in 1..8 && h.size < rows.size && sheet.merged.none { it.top < sheet.frozenRows && it.bottom >= sheet.frozenRows }) h.size else 0 }
        if (still > 0) {
            body.append("<thead>")
            for (r in rows.take(still)) row(r)
            body.append("</thead>")
        }
        // The rows below a drawing stay on one page with it, if they fit there.
        val paper = TextPages.paper(width + 2 * MARGIN + 2)
        val page = (paper.second - 2 * MARGIN) * 0.9 - rows.take(still).sumOf { heights.size(it).toDouble() }
        val index = HashMap<Int, Int>().also { m -> rows.forEachIndexed { i, r -> m[r] = i } }
        fun height(r: IntRange) = r.sumOf { heights.size(rows[it]).toDouble() }
        val together = ArrayList<IntRange>()
        for ((_, box) in places.sortedBy { it.second.y }) {
            var top = heights.at(box.y)
            var bottom = heights.at(box.bottom - 1)
            repeat(5) { for (m in sheet.merged) if (m.top <= bottom && m.bottom >= top) { top = minOf(top, m.top); bottom = maxOf(bottom, m.bottom) } }
            val range = (index[top] ?: continue)..(index[bottom] ?: continue)
            if (range.first < still || height(range) > page) continue
            val before = together.lastOrNull()
            if (before == null || range.first > before.last) together += range else {
                val both = before.first..maxOf(before.last, range.last)
                if (height(both) <= page) together[together.lastIndex] = both
            }
        }
        body.append("<tbody>")
        for (i in still until rows.size) {
            if (together.any { it.first == i }) body.append("</tbody><tbody class=\"one\">")
            row(rows[i])
            if (together.any { it.last == i }) body.append("</tbody><tbody>")
        }
        body.append("</tbody></table>")
        if (rows.size < allRows.size || columns.size < allColumns.size) body.append("<p>").append(escape(more(allRows.size - rows.size, allColumns.size - columns.size))).append("</p>")

        val needs = width + 2 * MARGIN + 2
        val style = buildString {
            append(letters(faces, font)).append(BASE)
            if (needs > WIDEST_PAPER) append("body{zoom:").append(String.format(Locale.ROOT, "%.4f", WIDEST_PAPER.toFloat() / needs)).append('}')
            append("table{border-collapse:collapse;table-layout:fixed}tr,.one{break-inside:avoid}td{padding:0 3px;line-height:1.22;overflow:hidden;white-space:nowrap")
            if (sheet.grid) append(";border:1px solid #e1e1e8")
            append("}td>div{overflow:hidden;position:relative}")
            append("td.out,td.art{overflow:visible}td.art{position:relative}div>i{position:absolute;top:0;bottom:0;width:2px;background:#fff}div>b{position:relative;font-weight:inherit}")
            for ((css, name) in classes) append("td.").append(name).append('{').append(css).append('}')
        }
        return TextPages.Sheet("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>$style</style></head><body>$body</body></html>", paper.first, paper.second, MARGIN)
    }

    private fun letters(faces: Set<String>, font: (String) -> String) = faces.joinToString("") { "@font-face{font-family:\"$it\";src:url(data:font/ttf;base64,${font(it)})}" }

    /** Words of which some look unlike the others. */
    private fun pieces(text: Rich, look: Look, shown: String, faces: MutableSet<String>) = buildString {
        val first = text.runs.firstOrNull()?.start?.coerceAtMost(shown.length) ?: shown.length
        append(escape(shown.take(first)))
        text.runs.forEachIndexed { i, run ->
            val end = (text.runs.getOrNull(i + 1)?.start ?: shown.length).coerceAtMost(shown.length)
            if (run.start >= end) return@forEachIndexed
            val l = run.on(look)
            faces += l.face
            append("<span style=\"font-family:'").append(l.face).append("',sans-serif;font-size:").append(if (run.rise == 0) l.size else l.size * 0.65f).append("pt;color:").append(rgb(l.colour ?: INK))
            append(";text-decoration:").append(listOfNotNull("underline".takeIf { l.underline }, "line-through".takeIf { l.strike }).joinToString(" ").ifEmpty { "none" })
            if (run.rise != 0) append(";vertical-align:").append(if (run.rise > 0) "super" else "sub").append(";line-height:0")
            append("\">").append(escape(shown.substring(run.start, end))).append("</span>")
        }
    }

    private fun says(cell: Cell?) = cell?.value?.toString()?.isNotBlank() == true

    private fun rgb(colour: Int) = String.format(Locale.ROOT, "#%06x", colour and 0xFFFFFF)

    private fun style(l: Look, colour: Int?, side: Side) = buildString {
        append("font-family:\"").append(l.face).append("\",sans-serif;font-size:").append(l.size).append("pt")
        if (colour != null) append(";color:").append(rgb(colour))
        // A ground covers the thin lines of the sheet.
        if (l.fill != null) rgb(l.fill).let { append(";background:").append(it).append(";border-color:").append(it) }
        when (side) { Side.RIGHT -> append(";text-align:right"); Side.CENTRE -> append(";text-align:center"); else -> Unit }
        append(when (l.level) { Level.TOP -> ";vertical-align:top"; Level.MIDDLE -> ";vertical-align:middle"; Level.BOTTOM -> ";vertical-align:bottom" })
        if (l.wrap) append(";white-space:pre-wrap;overflow-wrap:anywhere")
        val aside = l.indent * 9 + if (l.mark != null && side == Side.LEFT) l.size * 4 / 3 + 2 else 0f
        if (aside > 0) append(if (side == Side.RIGHT) ";padding-right:" else ";padding-left:").append(SvgPen.n(3 + aside)).append("px")
        val lines = listOfNotNull("underline".takeIf { l.underline }, "line-through".takeIf { l.strike })
        if (lines.isNotEmpty()) append(";text-decoration:").append(lines.joinToString(" "))
        for ((name, e) in listOf("left" to l.left, "top" to l.top, "right" to l.right, "bottom" to l.bottom)) {
            if (e != null) append(";border-").append(name).append(':').append(e.width).append("px ").append(if (e.double) "double" else if (e.dashed) "dashed" else "solid").append(' ').append(rgb(e.colour ?: 0x1b1b1f))
        }
    }
}
