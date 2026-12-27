package az.odlaryurdu.fdp.table

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.roundToInt

/** A workbook of Excel since 2007. It is only read: macros never run, and nothing that a file links to is fetched. */
class XlsxBook(private val file: File, private val locale: Locale = Locale.getDefault()) : Book {
    private class Part(val name: String, val path: String?)

    /** Letters that can still be unpacked. A small file can claim to hold petabytes. */
    private var left = MOST_UNPACKED
    private val parts: List<Part>
    override val tabs: List<Book.Tab>
    override val active: Int
    private val since1904: Boolean
    private val words: List<String>
    private val theme: List<Int>
    private val styles: Styles

    init {
        ZipFile(file).use { zip ->
            val main = links(zip, "").values.firstOrNull { it.type.endsWith("/officeDocument") }?.path ?: "xl/workbook.xml"
            val links = links(zip, main)
            fun one(type: String) = links.values.firstOrNull { it.type.endsWith(type) }?.path
            theme = open(zip, one("/theme"))?.use(Styles::theme) ?: Styles.USUAL_THEME
            styles = Styles(theme, locale)
            open(zip, one("/styles"))?.use(styles::read)
            words = open(zip, one("/sharedStrings"))?.use(::words).orEmpty()
            val found = ArrayList<Part>()
            var front = 0
            var old = false
            val hidden = HashSet<Int>()
            (open(zip, main) ?: throw IOException("No workbook")).use { xml ->
                xml.begin()
                xml.inside {
                    when (it) {
                        "workbookPr" -> old = xml.flag("date1904") == true
                        "workbookView" -> front = xml.int("activeTab") ?: 0
                        "sheet" -> {
                            val link = links[xml.attr("id")]
                            if (xml.attr("state").let { s -> s != null && s != "visible" }) hidden += found.size
                            found += Part(xml.attr("name").orEmpty(), link?.path?.takeIf { link.type.endsWith("/worksheet") })
                        }
                    }
                }
            }
            // What the author has hidden stays so, unless there would be nothing left.
            val shown = found.indices.filter { it !in hidden || hidden.size == found.size }.take(MOST_TABS)
            if (shown.isEmpty()) throw IOException("No sheets")
            parts = shown.map(found::get)
            active = shown.indexOf(front).coerceAtLeast(0)
            since1904 = old
            tabs = parts.map { p -> Book.Tab(p.name, p.path?.let { open(zip, it) }?.use(::tabColour)) }
        }
    }

    // ---- Files in the file --------------------------------------------------------------------

    private class Link(val type: String, val path: String, val outside: Boolean)

    private fun open(zip: ZipFile, path: String?): XmlScanner? {
        val entry = zip.getEntry(path ?: return null) ?: return null
        return XmlScanner(object : FilterInputStream(zip.getInputStream(entry)) {
            override fun read(): Int = super.read().also { if (it >= 0) used(1) }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) used(it) }
            private fun used(n: Int) {
                left -= n
                if (left < 0) throw IOException("The document is too large")
            }
        })
    }

    private fun links(zip: ZipFile, of: String): Map<String, Link> {
        val folder = of.substringBeforeLast('/', "")
        val all = HashMap<String, Link>()
        open(zip, (if (folder.isEmpty()) "" else "$folder/") + "_rels/" + of.substringAfterLast('/') + ".rels")?.use { xml ->
            xml.begin()
            xml.inside {
                val target = xml.attr("Target").orEmpty()
                val outside = xml.attr("TargetMode") == "External"
                all[xml.attr("Id").orEmpty()] = Link(xml.attr("Type").orEmpty(), if (outside) target else resolve(folder, target), outside)
            }
        }
        return all
    }

    private fun resolve(folder: String, target: String): String {
        if (target.startsWith("/")) return target.drop(1)
        val path = ArrayList(folder.split('/').filter { it.isNotEmpty() })
        for (step in target.split('/')) if (step == "..") path.removeLastOrNull() else if (step != "." && step.isNotEmpty()) path += step
        return path.joinToString("/")
    }

    private fun words(xml: XmlScanner): List<String> {
        val all = ArrayList<String>()
        xml.begin()
        xml.inside { if (it == "si") all += rich(xml) }
        return all
    }

    /** The words of a text that may come in pieces of different looks, without the hints for reading that Japanese has. */
    private fun rich(xml: XmlScanner): String {
        var whole = ""
        xml.inside { if (it == "t") whole += plain(xml.words()) else if (it == "rPh") xml.inside { } }
        return whole
    }

    /** Signs that XML does not allow are written like _x000D_. */
    private fun plain(text: String): String {
        val clean = if ("_x" in text) text.replace(Regex("_x([0-9A-Fa-f]{4})_")) { it.groupValues[1].toInt(16).toChar().toString() } else text
        return if ('\r' in clean) clean.replace("\r\n", "\n").replace('\r', '\n') else clean
    }

    private fun tabColour(xml: XmlScanner): Int? {
        xml.begin()
        var tags = 0
        xml.inside {
            if (it == "tabColor") return styles.colour(xml, true)
            // It is the first thing in a sheet, if it is there at all.
            if (it != "sheetPr" && it != "outlinePr" || ++tags > 5) return null
        }
        return null
    }

    // ---- A sheet ------------------------------------------------------------------------------

    @Throws(IOException::class)
    override fun load(tab: Int): Sheet {
        val part = parts[tab]
        val path = part.path ?: return Sheet(part.name, emptyList(), styles.looks, drawings = 1)
        left = MOST_UNPACKED
        return ZipFile(file).use { zip -> (open(zip, path) ?: throw IOException("No sheet")).use { SheetReader(zip, path, part.name, it).read() } }
    }

    private inner class SheetReader(private val zip: ZipFile, private val path: String, private val name: String, private val xml: XmlScanner) {
        private val rows = ArrayList<Row>()
        private val widths = HashMap<Int, Float>()
        private val columnLooks = HashMap<Int, Int>()
        private var usualWidth = 64f
        private var usualHeight = 20f
        private val merged = ArrayList<Area>()
        private var frozenRows = 0
        private var frozenColumns = 0
        private var grid = true
        private val links = HashMap<Long, String>()
        private val tables = ArrayList<String>()
        private val conditions = ArrayList<Condition>()
        private var drawing: String? = null
        private var cells = 0
        private var cut = false
        /** Formulas that other cells only refer to: the text, and the place it was written for. */
        private val shared = HashMap<Int, Triple<String, Int, Int>>()

        fun read(): Sheet {
            var tableIds = emptyList<String>()
            val addresses = ArrayList<Triple<Area, String?, String?>>()
            xml.begin()
            xml.inside { it ->
                when (it) {
                    "sheetView" -> grid = xml.flag("showGridLines") ?: true
                    "pane" -> if (xml.attr("state").orEmpty().startsWith("frozen")) {
                        frozenRows = (xml.float("ySplit") ?: 0f).toInt().coerceIn(0, 100)
                        frozenColumns = (xml.float("xSplit") ?: 0f).toInt().coerceIn(0, 50)
                    }
                    "sheetFormatPr" -> {
                        usualHeight = (xml.float("defaultRowHeight") ?: 15f).coerceIn(4f, 409f) * PX_PER_POINT
                        usualWidth = width(xml.float("defaultColWidth") ?: ((xml.float("baseColWidth") ?: 8f) + 1.14f))
                    }
                    "col" -> {
                        val from = (xml.int("min") ?: 1) - 1
                        val to = (xml.int("max") ?: (from + 1)) - 1
                        val w = if (xml.flag("hidden") == true) 0f else xml.float("width")?.let(::width)
                        val look = xml.int("style") ?: 0
                        if (look != 0) for (c in from.coerceAtLeast(0)..minOf(to, from + 300, Names.MOST_COLUMNS - 1)) columnLooks[c] = look
                        // A width for all that follow is the usual one.
                        if (w != null) if (to >= Names.MOST_COLUMNS - 1 && to - from > 1000) {
                            for (c in from..minOf(from + 200, to)) widths[c] = w
                        } else for (c in from.coerceAtLeast(0)..minOf(to, Names.MOST_COLUMNS - 1)) widths[c] = w
                    }
                    "sheetData" -> rows()
                    "mergeCell" -> xml.attr("ref")?.let(Names::area)?.let { a -> if (!a.isOne && merged.size < MOST_MERGED) merged += a }
                    "conditionalFormatting" -> condition()
                    "hyperlink" -> xml.attr("ref")?.let(Names::area)?.let { a -> addresses += Triple(a, xml.attr("id"), xml.attr("location")) }
                    "drawing" -> drawing = xml.attr("id")
                    "tablePart" -> tableIds = tableIds + xml.attr("id").orEmpty()
                }
            }
            val others = links(zip, path)
            for ((area, id, _) in addresses.take(20_000)) others[id]?.takeIf { it.outside }?.let { links[Sheet.key(area.top, area.left)] = it.path }
            for (id in tableIds.take(200)) others[id]?.path?.let(tables::add)
            val notes = HashMap<Long, String>()
            others.values.firstOrNull { it.type.endsWith("/comments") }?.let { l -> open(zip, l.path)?.use { notes(it, notes) } }
            val drawings = others[drawing]?.let { l -> open(zip, l.path)?.use(::drawings) } ?: 0
            val dresses = tables.mapNotNull { p -> open(zip, p)?.use(::table) } + conditions.sortedByDescending { it.rank }.mapNotNull { runCatching { it.dress() }.getOrNull() }
            return Sheet(name, rows, styles.looks, widths, usualWidth, usualHeight, merged, frozenRows, frozenColumns, grid, dresses, notes, links, drawings, cut, since1904, columnLooks)
        }

        /** Widths are counted in digits of the usual font. */
        private fun width(digits: Float) = (digits.coerceIn(0f, 255f) * PX_PER_DIGIT).roundToInt().toFloat()

        private fun rows() {
            var number = -1
            var inOrder = true
            xml.inside { tag ->
                if (tag != "row") return@inside
                number = (xml.int("r") ?: (number + 2)) - 1
                val height = xml.float("ht")?.let { it * PX_PER_POINT }
                val hidden = xml.flag("hidden") == true
                val look = if (xml.flag("customFormat") == true) xml.int("s") ?: 0 else 0
                if (number !in 0 until Names.MOST_ROWS || cells >= MOST_CELLS) {
                    cut = true
                    xml.inside { }
                    return@inside
                }
                val columns = ArrayList<Int>()
                val list = ArrayList<Cell>()
                var column = -1
                xml.inside { inner ->
                    if (inner == "c") {
                        column = xml.attr("r")?.let(Names::parse)?.second ?: (column + 1)
                        val cell = cell(number, column)
                        // Out of order it could not be found again.
                        if (column < Names.MOST_COLUMNS && (columns.isEmpty() || columns.last() < column)) {
                            columns += column
                            list += cell
                        }
                    }
                }
                cells += list.size
                if (rows.isNotEmpty() && rows.last().number >= number) inOrder = false
                if (list.isNotEmpty() || height != null || hidden || look != 0) rows += Row(number, columns.toIntArray(), list.toTypedArray(), height, hidden, look)
            }
            if (!inOrder) {
                val sorted = rows.distinctBy { it.number }.sortedBy { it.number }
                rows.clear()
                rows += sorted
            }
        }

        private fun cell(row: Int, column: Int): Cell {
            val look = xml.int("s") ?: 0
            val type = xml.attr("t")
            var value: String? = null
            var formula: String? = null
            xml.inside {
                when (it) {
                    "v" -> value = xml.words()
                    "is" -> value = rich(xml)
                    "f" -> {
                        val group = if (xml.attr("t") == "shared") xml.int("si") else null
                        val text = xml.words()
                        formula = if (text.isNotEmpty()) text.replace("_xlfn.", "").replace("_xlws.", "").also { f -> if (group != null) shared[group] = Triple(f, row, column) }
                        else group?.let(shared::get)?.let { (f, r, c) -> Formulas.moved(f, row - r, column - c) }
                    }
                }
            }
            val v = value
            return Cell(
                when {
                    v == null -> null
                    type == "s" -> v.trim().toIntOrNull()?.let(words::getOrNull).orEmpty()
                    type == "b" -> v.trim() == "1" || v.trim().equals("true", ignoreCase = true)
                    type == "e" -> Failure(v)
                    type == "str" || type == "inlineStr" || type == "d" -> plain(v)
                    else -> v.trim().toDoubleOrNull() ?: v.ifBlank { null }
                }.let { if (it is String && it.isEmpty()) null else it },
                look, formula,
            )
        }

        private fun notes(xml: XmlScanner, notes: HashMap<Long, String>) {
            xml.begin()
            xml.inside { if (it == "comment") xml.attr("ref")?.let(Names::parse).let { at -> val text = rich2(xml); if (at != null && notes.size < 20_000) notes[Sheet.key(at.first, at.second)] = text.trim() } }
        }

        private fun rich2(xml: XmlScanner): String {
            var whole = ""
            xml.inside { if (it == "text") whole += rich(xml) }
            return whole
        }

        private fun drawings(xml: XmlScanner): Int {
            var n = 0
            xml.begin()
            xml.inside { if (it == "graphicFrame" || it == "pic" || it == "sp") n++ }
            return n
        }

        private fun table(xml: XmlScanner): Dress? {
            xml.begin()
            val area = xml.attr("ref")?.let(Names::area) ?: return null
            val head = xml.int("headerRowCount") ?: 1
            val foot = xml.int("totalsRowCount") ?: 0
            xml.inside {
                if (it == "tableStyleInfo") return TableDress(
                    area, head, foot, xml.attr("name"), xml.flag("showRowStripes") == true, xml.flag("showColumnStripes") == true,
                    xml.flag("showFirstColumn") == true, xml.flag("showLastColumn") == true, theme,
                )
            }
            return null
        }

        // ---- Conditions -----------------------------------------------------------------------

        private inner class Condition(val areas: List<Area>, val rank: Int, val dress: () -> Dress?)

        private fun condition() {
            val areas = xml.attr("sqref").orEmpty().split(' ').mapNotNull(Names::area)
            xml.inside { tag ->
                if (tag != "cfRule") return@inside
                val type = xml.attr("type")
                val rank = xml.int("priority") ?: 0
                val change = xml.int("dxfId")?.let(styles.changes::getOrNull)
                val how = xml.attr("operator")
                val text = xml.attr("text")
                val formulas = ArrayList<String>()
                val limits = ArrayList<Pair<String, Double?>>()
                val colours = ArrayList<Int>()
                xml.inside {
                    when (it) {
                        "formula" -> formulas += xml.words()
                        "cfvo" -> limits += xml.attr("type").orEmpty() to xml.attr("val")?.toDoubleOrNull()
                        "color" -> styles.colour(xml, true)?.let(colours::add)
                    }
                }
                if (areas.isEmpty() || conditions.size >= 500) return@inside
                when (type) {
                    "cellIs" -> {
                        val values = formulas.map(::constant)
                        if (change != null && values.isNotEmpty() && values.none { it == null }) conditions += Condition(areas, rank) { ConditionDress(areas, change, compare(how, values)) }
                    }
                    "containsText", "notContainsText", "beginsWith", "endsWith" -> if (change != null && text != null) conditions += Condition(areas, rank) {
                        ConditionDress(areas, change) { v ->
                            val s = v as? String ?: (v as? Double)?.toString().orEmpty()
                            when (type) { "containsText" -> s.contains(text, true); "notContainsText" -> !s.contains(text, true); "beginsWith" -> s.startsWith(text, true); else -> s.endsWith(text, true) }
                        }
                    }
                    "containsBlanks", "notContainsBlanks" -> if (change != null) conditions += Condition(areas, rank) { ConditionDress(areas, change) { v -> (v == null || v is String && v.isBlank()) == (type == "containsBlanks") } }
                    "duplicateValues", "uniqueValues" -> if (change != null) conditions += Condition(areas, rank) {
                        val counts = values(areas).groupingBy { it }.eachCount()
                        ConditionDress(areas, change) { v -> v != null && (counts[v] ?: 0).let { if (type == "uniqueValues") it == 1 else it > 1 } }
                    }
                    "colorScale" -> if (colours.size == limits.size && colours.size >= 2) conditions += Condition(areas, rank) {
                        val all = numbers(areas)
                        if (all.isEmpty()) null else ScaleDress(areas, limits.zip(colours) { (t, v), c -> place(t, v, all) to c })
                    }
                    "dataBar" -> if (limits.size == 2 && colours.isNotEmpty()) conditions += Condition(areas, rank) {
                        val all = numbers(areas)
                        if (all.isEmpty()) null else BarDress(areas, place(limits[0].first, limits[0].second, all).let { if (limits[0].first == "min") minOf(it, 0.0) else it }, place(limits[1].first, limits[1].second, all), colours[0])
                    }
                }
            }
        }

        private fun constant(formula: String): Any? = formula.toDoubleOrNull() ?: formula.takeIf { it.length >= 2 && it.startsWith('"') && it.endsWith('"') }?.run { substring(1, length - 1).replace("\"\"", "\"") }

        private fun compare(how: String?, with: List<Any?>): (Any?) -> Boolean {
            val a = with[0]
            val b = with.getOrNull(1)
            fun order(v: Any?, o: Any?): Int? = if (v is Double && o is Double) v.compareTo(o) else if (v is String && o is String) v.compareTo(o, ignoreCase = true) else null
            return { v ->
                val x = order(v, a)
                when (how) {
                    "equal" -> x == 0
                    "notEqual" -> v != null && x != 0
                    "greaterThan" -> x != null && x > 0
                    "greaterThanOrEqual" -> x != null && x >= 0
                    "lessThan" -> x != null && x < 0
                    "lessThanOrEqual" -> x != null && x <= 0
                    "between", "notBetween" -> { val y = order(v, b); x != null && y != null && (x >= 0 && y <= 0) == (how == "between") }
                    else -> false
                }
            }
        }

        private fun values(areas: List<Area>): List<Any> = rows.flatMap { r ->
            if (areas.none { r.number in it.top..it.bottom }) emptyList() else r.cells.filterIndexed { i, c -> c.value != null && areas.any { it.has(r.number, r.columns[i]) } }.map { it.value!! }
        }

        private fun numbers(areas: List<Area>) = values(areas).filterIsInstance<Double>().sorted()

        private fun place(type: String, value: Double?, all: List<Double>): Double = when (type) {
            "min" -> all.first()
            "max" -> all.last()
            "percent" -> all.first() + (all.last() - all.first()) * (value ?: 0.0) / 100
            "percentile" -> all[((all.size - 1) * (value ?: 0.0).coerceIn(0.0, 100.0) / 100).roundToInt()]
            else -> value ?: if (type == "autoMin") minOf(all.first(), 0.0) else all.last()
        }
    }

    companion object {
        private const val MOST_UNPACKED = 400L * 1024 * 1024
        private const val MOST_CELLS = 1_000_000
        private const val MOST_MERGED = 20_000
        private const val MOST_TABS = 500
        private const val PX_PER_POINT = 4f / 3
        private const val PX_PER_DIGIT = 7f

        /** The extensions, with the types that other apps know them by. They differ only in macros, which never run here. */
        val TYPES = mapOf(
            "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "xlsm" to "application/vnd.ms-excel.sheet.macroenabled.12",
            "xltx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
            "xltm" to "application/vnd.ms-excel.template.macroenabled.12",
        )

        fun isBook(file: File): Boolean = try {
            ZipFile(file).use { zip -> zip.getEntry("xl/workbook.xml") != null || zip.getEntry("xl/workbook2.xml") != null }
        } catch (_: IOException) {
            false
        }
    }
}
