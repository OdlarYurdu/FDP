package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.text.TextPages
import az.odlaryurdu.fdp.text.TextPages.escape
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Sheets as web pages that are then printed: for notes on them, for the printer, and for joining them with other documents. */
object TablePages {
    private const val MOST_ROWS = 20_000
    private const val MOST_CELLS = 300_000
    private const val MOST_COLUMNS = 256
    private const val MARGIN = 36
    private const val WIDEST_PAPER = 6000
    /** Of digits, in parts of the size of letters. */
    private const val DIGIT = 0.507f

    /**
     * @param title above the table, or null
     * @param font the file of letters with this name, in Base64
     * @param more says that so many rows and columns are left out
     * @return null for a sheet with nothing in it
     */
    fun sheet(sheet: Sheet, formats: NumberFormats, title: String?, font: (String) -> String, more: (rows: Int, columns: Int) -> String): TextPages.Sheet? {
        val lastRow = maxOf(sheet.rows.lastOrNull { r -> !r.hidden && r.cells.any(::says) }?.number ?: -1, sheet.merged.maxOfOrNull { if (says(sheet.cell(it.top, it.left))) it.bottom else -1 } ?: -1)
        val lastColumn = maxOf(
            sheet.rows.maxOfOrNull { r -> r.cells.indexOfLast(::says).let { if (it < 0) -1 else r.columns[it] } } ?: -1,
            sheet.merged.maxOfOrNull { if (says(sheet.cell(it.top, it.left))) it.right else -1 } ?: -1,
        )
        if (lastRow < 0 || lastColumn < 0) return null
        val axis = Axis.columns(sheet)
        val heights = Axis.rows(sheet, axis)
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

        val classes = LinkedHashMap<String, String>()
        val faces = LinkedHashSet<String>()
        val body = StringBuilder()
        fun cell(row: Int, column: Int) {
            val key = Sheet.key(row, column)
            val span = spans[key]
            if (span == null && key in covered) return
            val source = if (span != null) sheet.cell(span.top, span.left) else sheet.cell(row, column)
            val look = if (span != null) sheet.look(source, span.top, span.left) else sheet.look(source, row, column)
            val shown = formats.show(source?.value, look.format)
            val end = if (span != null) sheet.look(sheet.cell(span.bottom, span.right), span.bottom, span.right) else look
            val side = if (look.side != Side.USUAL) look.side else if (source?.number != null) Side.RIGHT else if (source?.value is Boolean || source?.value is Failure) Side.CENTRE else Side.LEFT
            val style = style(look.copy(right = look.right ?: end.right, bottom = look.bottom ?: end.bottom), shown.colour ?: look.colour, side)
            val name = classes.getOrPut(style) { "c${classes.size}" }
            body.append("<td class=\"").append(name).append('"')
            if (span != null) {
                val across = columns.count { it in span.left..span.right }
                val down = rows.count { it in span.top..span.bottom }
                if (across > 1) body.append(" colspan=\"").append(across).append('"')
                if (down > 1) body.append(" rowspan=\"").append(down).append('"')
            }
            if (look.bar > 0) (look.bar * 100).roundToInt().let { body.append(" style=\"background:linear-gradient(90deg,${rgb(look.barColour)}88 $it%,transparent $it%)\"") }
            body.append('>')
            var text = shown.text
            if (text.isNotEmpty()) {
                faces += look.face
                val room = (if (span != null) (span.left..span.right).sumOf { axis.size(it).toDouble() }.toFloat() else axis.size(column)) - 6 - look.indent * 9
                val letter = look.size * 4 / 3 * DIGIT
                val value = source?.value
                if (value is Double && text.length * letter > room) {
                    // Nothing of a number may be cut off.
                    if (look.format == NumberFormats.GENERAL) for (places in 8 downTo 0) if (text.length * letter > room) text = formats.show(value, if (places == 0) "0" else "0." + "#".repeat(places)).text.trimEnd('.', ',')
                    val share = (room / (text.length * letter)).coerceIn(0.4f, 1f)
                    body.append("<span style=\"font-size:").append((share * 100).toInt()).append("%\">").append(escape(text)).append("</span>")
                } else if (!look.wrap && span == null && side == Side.LEFT && text.length * letter * 1.7f > room) {
                    // Longer words go on over empty places beside them.
                    var width = axis.size(column)
                    var next = column + 1
                    while (next <= lastColumn && width < text.length * letter * 2 && sheet.cell(row, next)?.value == null && Sheet.key(row, next) !in covered) width += axis.size(next++)
                    body.append("<div style=\"width:").append((width - 4).roundToInt()).append("px\">").append(escape(text.replace('\n', ' '))).append("</div>")
                } else body.append(escape(if (look.wrap) text else text.replace('\n', ' ')))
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
        body.append("<tbody>")
        for (r in rows.drop(still)) row(r)
        body.append("</tbody></table>")
        if (rows.size < allRows.size || columns.size < allColumns.size) body.append("<p>").append(escape(more(allRows.size - rows.size, allColumns.size - columns.size))).append("</p>")

        val needs = width + 2 * MARGIN + 2
        val paper = TextPages.paper(needs)
        val style = buildString {
            for (face in faces) append("@font-face{font-family:\"").append(face).append("\";src:url(data:font/ttf;base64,").append(font(face)).append(")}")
            append("*{box-sizing:border-box}body{margin:0;color:#1b1b1f;-webkit-print-color-adjust:exact;print-color-adjust:exact")
            if (needs > WIDEST_PAPER) append(";zoom:").append(String.format(Locale.ROOT, "%.4f", WIDEST_PAPER.toFloat() / needs))
            append("}h2{font:600 13pt sans-serif;margin:0 0 10px}p{font:9pt sans-serif;color:#5b5b66}")
            append("table{border-collapse:collapse;table-layout:fixed}tr{break-inside:avoid}td{padding:0 3px;line-height:1.22;overflow:hidden;white-space:nowrap")
            if (sheet.grid) append(";border:1px solid #e1e1e8")
            append("}td>div{overflow:hidden;position:relative}")
            append("td:has(>div){overflow:visible}")
            for ((css, name) in classes) append("td.").append(name).append('{').append(css).append('}')
        }
        return TextPages.Sheet("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>$style</style></head><body>$body</body></html>", paper.first, paper.second, MARGIN)
    }

    private fun says(cell: Cell?) = cell?.value?.toString()?.isNotBlank() == true

    private fun rgb(colour: Int) = String.format(Locale.ROOT, "#%06x", colour and 0xFFFFFF)

    private fun style(l: Look, colour: Int?, side: Side) = buildString {
        append("font-family:\"").append(l.face).append("\",sans-serif;font-size:").append(l.size).append("pt")
        if (colour != null) append(";color:").append(rgb(colour))
        if (l.fill != null) append(";background:").append(rgb(l.fill))
        when (side) { Side.RIGHT -> append(";text-align:right"); Side.CENTRE -> append(";text-align:center"); else -> Unit }
        append(when (l.level) { Level.TOP -> ";vertical-align:top"; Level.MIDDLE -> ";vertical-align:middle"; Level.BOTTOM -> ";vertical-align:bottom" })
        if (l.wrap) append(";white-space:pre-wrap;overflow-wrap:anywhere")
        if (l.indent > 0) append(if (side == Side.RIGHT) ";padding-right:" else ";padding-left:").append(3 + l.indent * 9).append("px")
        val lines = listOfNotNull("underline".takeIf { l.underline }, "line-through".takeIf { l.strike })
        if (lines.isNotEmpty()) append(";text-decoration:").append(lines.joinToString(" "))
        for ((name, e) in listOf("left" to l.left, "top" to l.top, "right" to l.right, "bottom" to l.bottom)) {
            if (e != null) append(";border-").append(name).append(':').append(e.width).append("px ").append(if (e.dashed) "dashed" else "solid").append(' ').append(rgb(e.colour ?: 0x1b1b1f))
        }
    }
}
