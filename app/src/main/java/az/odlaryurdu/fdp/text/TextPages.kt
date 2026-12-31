package az.odlaryurdu.fdp.text

import az.odlaryurdu.fdp.KnownProblem
import az.odlaryurdu.fdp.R
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/** Files of plain text, Markdown, web pages and tables, made into a web page that is then printed into a PDF. */
object TextPages {
    /**
     * @property html without anything that would have to be loaded from elsewhere, unless it is a web page itself
     * @property width of the paper, in the pixels of a web page (96 to the inch)
     * @property margin of the paper
     */
    class Sheet(val html: String, val width: Int = A4_WIDTH, val height: Int = A4_HEIGHT, val margin: Int = 72)

    private const val A4_WIDTH = 794
    private const val A4_HEIGHT = 1123
    /** A novel has one megabyte. */
    private const val LIMIT = 8L * 1024 * 1024

    /** The kinds of files by their extensions, with the type that other apps know them by. */
    val TYPES = mapOf(
        "txt" to "text/plain", "md" to "text/markdown", "markdown" to "text/markdown", "html" to "text/html", "htm" to "text/html",
        "xhtml" to "application/xhtml+xml", "csv" to "text/csv", "tsv" to "text/tab-separated-values",
    )

    /** Banks and web shops like to give tables this extension that are web pages or plain text. */
    private val DISGUISED = setOf("xls", "xlt")
    private val HTML = Regex("(?i)<(html|table|!doctype html)\\b")

    /** The kind of a file called [name], or null when it is none of these, whatever it is called. Blocking. */
    fun kindOf(file: File, name: String): String? {
        val end = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (end !in TYPES && end !in DISGUISED) return null
        val head = file.inputStream().use { i -> ByteArray(8192).let { it.copyOf(i.read(it).coerceAtLeast(0)) } }
        val begin = String(head, 0, min(head.size, 1024), Charsets.ISO_8859_1)
        if ("%PDF-" in begin || begin.startsWith("PK\u0003\u0004")) return null
        if (bomOf(head) == null && 0 in head) return null
        if (end in TYPES) return end
        val text = decode(head).trimStart()
        return when {
            HTML.containsMatchIn(text) -> "html"
            text.isEmpty() || text.startsWith("<") || head[0] == 0xD0.toByte() -> null
            '\t' in text.lineSequence().first() -> "tsv"
            else -> "csv".takeIf { text.lineSequence().first().any { it == ',' || it == ';' } }
        }
    }

    /** @param more says that so many rows and columns of a table are left out */
    fun sheet(file: File, kind: String, more: (rows: Int, columns: Int) -> String): Sheet {
        if (file.length() > LIMIT) throw KnownProblem(R.string.too_heavy)
        val bytes = file.readBytes()
        return when (kind) {
            // Pages within the page are never loaded, and would only say so.
            "html", "htm", "xhtml" -> Sheet(decode(bytes, declared(bytes)) + "<style>iframe,frame,object,embed{display:none!important}</style>", margin = 48)
            "md", "markdown" -> Sheet(page(Markdown.html(decode(bytes)), MARKDOWN))
            "csv", "tsv" -> table(DelimitedText.rows(decode(bytes), if (kind == "tsv") '\t' else null), more)
            else -> decode(bytes).let { text -> Sheet(page(plain(text), if (isColumns(text)) COLUMNS else TEXT)) }
        }
    }

    // ---- Letters ------------------------------------------------------------------------------

    private fun bomOf(b: ByteArray): Pair<Charset, Int>? = when {
        b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte() -> Charsets.UTF_8 to 3
        b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> Charsets.UTF_16LE to 2
        b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> Charsets.UTF_16BE to 2
        else -> null
    }

    /** What a web page says about its letters. */
    private fun declared(bytes: ByteArray): Charset? {
        val head = String(bytes, 0, min(bytes.size, 2048), Charsets.ISO_8859_1)
        val name = Regex("""(?i)(?:charset|encoding)\s*=\s*["']?([\w-]{2,30})""").find(head)?.groupValues?.get(1) ?: return null
        // Those who can read this line do not have two bytes per letter.
        return runCatching { Charset.forName(name) }.getOrNull()?.takeUnless { it.name().startsWith("UTF-16") || it.name().startsWith("UTF-32") }
    }

    /** The text without a mark at the beginning and with simple line ends. */
    fun decode(bytes: ByteArray, declared: Charset? = null): String {
        val bom = bomOf(bytes)
        val text = when {
            bom != null -> String(bytes, bom.second, bytes.size - bom.second, bom.first)
            declared != null && declared != Charsets.UTF_8 -> String(bytes, declared)
            else -> try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                String(bytes, old(bytes))
            }
        }
        return text.replace("\r\n", "\n").replace('\r', '\n').replace('\u0000', ' ')
    }

    /** From before Unicode. In Cyrillic nearly all letters are beyond ASCII, in Azerbaijani and Turkish only a few. */
    private fun old(bytes: ByteArray): Charset {
        val beyond = bytes.count { it in -64..-1 }
        val plain = bytes.count { (it.toInt() or 0x20) in 'a'.code..'z'.code }
        return runCatching { Charset.forName(if (beyond > plain) "windows-1251" else "windows-1254") }.getOrDefault(Charsets.ISO_8859_1)
    }

    fun escape(text: String): String {
        if (text.none { it == '&' || it == '<' || it == '>' || it == '"' }) return text
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    }

    // ---- Pages --------------------------------------------------------------------------------

    private fun page(body: String, style: String) = "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>$BASE$style</style></head><body>$body</body></html>"

    /** In pieces, because a single one of thousands of lines takes long to lay out. A form feed begins a new page. */
    private fun plain(text: String) = buildString {
        text.split('\u000c').forEachIndexed { i, sheet ->
            append(if (i == 0) "<section>" else "<section class=\"new\">")
            for (part in sheet.split('\n').chunked(100)) {
                append("<div>")
                for (line in part) append(escape(line)).append('\n')
                append("</div>")
            }
            append("</section>")
        }
    }

    private val GAP = Regex("""\S(?: {3,}|\t+)\S""")

    /** Whether things stand below each other in it, for which all letters have to be equally wide. */
    fun isColumns(text: String): Boolean {
        val lines = text.lineSequence().filter { it.isNotBlank() }.take(2000).toList()
        val aligned = lines.count { it.length < 1000 && GAP.containsMatchIn(it.trim()) }
        return aligned >= 3 && aligned * 5 >= lines.size || lines.any { l -> l.any { it in '─'..'╿' } }
    }

    private const val MOST_ROWS = 20_000
    private const val MOST_CELLS = 300_000
    private const val MOST_COLUMNS = 256
    private val NUMBER = Regex("""[-+]?[\d\s.,'’]*\d(?:[eE][-+]?\d+)?\s?[%₼€\$£₺]?|[₼€\$£₺]\s?[\d\s.,]*\d""")

    fun isNumber(text: String) = text.length in 1..40 && NUMBER.matches(text.trim())

    /** A table on paper that is as wide as it needs. */
    fun table(rows: List<List<String>>, more: (Int, Int) -> String): Sheet {
        val all = rows.maxOfOrNull { it.size } ?: 0
        val columns = min(all, MOST_COLUMNS)
        if (columns == 0) return Sheet(page("", TABLE))
        val shown = rows.take(min(MOST_ROWS, MOST_CELLS / columns).coerceAtLeast(1))
        val widths = IntArray(columns)
        for (row in shown) for ((i, cell) in row.take(columns).withIndex()) widths[i] = maxOf(widths[i], min(cell.length, WIDEST))
        val needs = widths.sumOf { it * 6.6 + 17 }.roundToInt() + 2 * NARROW_MARGIN
        val first = shown.first()
        val hasHead = shown.size > 1 && first.size >= columns && first.none { it.isBlank() || isNumber(it) }
        val html = buildString {
            append("<table>")
            fun row(cells: List<String>, tag: String) {
                append("<tr>")
                for (i in 0 until columns) {
                    val cell = cells.getOrElse(i) { "" }
                    append(if (isNumber(cell)) "<$tag class=\"n\">" else "<$tag>").append(escape(cell)).append("</").append(tag).append('>')
                }
                append("</tr>")
            }
            if (hasHead) {
                append("<thead>")
                row(first, "th")
                append("</thead>")
            }
            append("<tbody>")
            for (row in if (hasHead) shown.drop(1) else shown) row(row, "td")
            append("</tbody></table>")
            if (shown.size < rows.size || columns < all) append("<p>").append(escape(more(rows.size - shown.size, all - columns))).append("</p>")
        }
        val (width, height) = paper(needs)
        return Sheet(page(html, TABLE), width, height, NARROW_MARGIN)
    }

    /** Width and height of paper for something this wide: upright, across, or larger than any printer has. */
    fun paper(needs: Int): Pair<Int, Int> = when {
        needs <= A4_WIDTH -> A4_WIDTH to A4_HEIGHT
        needs <= A4_HEIGHT -> A4_HEIGHT to A4_WIDTH
        else -> min(needs, WIDEST_PAPER).let { it to it * A4_WIDTH / A4_HEIGHT }
    }

    /** Letters in a cell until the line breaks. */
    private const val WIDEST = 44
    private const val WIDEST_PAPER = 6000
    private const val NARROW_MARGIN = 36

    private const val BASE = "*{box-sizing:border-box}body{margin:0;color:#1b1b1f;font:11pt/1.5 sans-serif;overflow-wrap:anywhere}"
    private const val TEXT = "div{white-space:pre-wrap;tab-size:4;orphans:2;widows:2}.new{break-before:page}"
    private const val COLUMNS = "div{white-space:pre-wrap;tab-size:8;font:9pt/1.45 monospace}.new{break-before:page}"
    private const val TABLE =
        "table{border-collapse:collapse;font-size:9pt;line-height:1.35}th,td{border:1px solid #c5c6d0;padding:3px 8px;text-align:left;vertical-align:top;white-space:pre-wrap}" +
            "th{background:#e8e7f3}.n{text-align:right}tr{break-inside:avoid}p{color:#5b5b66}"
    private const val MARKDOWN =
        "h1,h2,h3,h4,h5,h6{line-height:1.25;margin:1.3em 0 .5em;break-after:avoid}h1{font-size:21pt}h2{font-size:16pt}h3{font-size:13pt}h4,h5,h6{font-size:11pt}" +
            "h1,h2{border-bottom:1px solid #d8d8e0;padding-bottom:.2em}body>:first-child{margin-top:0}p,ul,ol,pre,table,blockquote{margin:0 0 .8em}ul,ol{padding-left:1.8em}" +
            "li>p{margin:0 0 .4em}li>ul,li>ol{margin:0}.task{list-style:none;margin-left:-1.4em}" +
            "code,pre{font-family:monospace;font-size:9.5pt}code{background:#f0f0f5;border-radius:3px;padding:.1em .3em}pre{background:#f0f0f5;border-radius:6px;padding:10px 12px;white-space:pre-wrap;line-height:1.4}pre code{padding:0;background:none}" +
            "blockquote{border-left:4px solid #c5c6d0;padding-left:12px;color:#55555f}table{border-collapse:collapse}th,td{border:1px solid #c5c6d0;padding:4px 9px;text-align:left;vertical-align:top}" +
            "th{background:#f0f0f5}tr{break-inside:avoid}a{color:#2f5bb7}hr{border:0;border-top:1px solid #c5c6d0;margin:1.4em 0}img{max-width:100%}"
}
