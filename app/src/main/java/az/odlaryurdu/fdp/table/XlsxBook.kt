package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.table.XmlScanner.Node
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.roundToInt

/** A workbook of Excel since 2007. It is only read: macros never run, and nothing that a file links to is fetched. */
class XlsxBook(private val file: File, private val locale: Locale = Locale.getDefault()) : Book {
    private class Part(val name: String, val path: String?, val isChart: Boolean)

    /** Letters that can still be unpacked. A small file can claim to hold petabytes. */
    private var left = MOST_UNPACKED
    /** The sheets that are shown, and all with the hidden ones, from which formulas and charts may take their values. */
    private val parts: List<Part>
    private val all: List<Part>
    override val tabs: List<Book.Tab>
    override val active: Int
    private val since1904: Boolean
    private val words: List<CharSequence>
    private val theme: List<Int>
    private val styles: Styles
    /** Names that the author has given to cells. */
    private val names = HashMap<String, String>()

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
                            val isChart = link?.type?.endsWith("/chartsheet") == true
                            found += Part(xml.attr("name").orEmpty(), link?.path?.takeIf { isChart || link.type.endsWith("/worksheet") }, isChart)
                        }
                        "definedName" -> xml.attr("name")?.lowercase()?.let { n -> if (names.size < MOST_NAMES) names[n] = xml.words() }
                    }
                }
            }
            // What the author has hidden stays so, unless there would be nothing left.
            val shown = found.indices.filter { it !in hidden || hidden.size == found.size }.take(MOST_TABS)
            if (shown.isEmpty()) throw IOException("No sheets")
            parts = shown.map(found::get)
            all = found
            active = shown.indexOf(front).coerceAtLeast(0)
            since1904 = old
            tabs = parts.map { p -> Book.Tab(p.name, p.path?.let { open(zip, it) }?.use(::tabColour)) }
        }
    }

    // ---- Files in the file --------------------------------------------------------------------

    private class Link(val type: String, val path: String, val outside: Boolean)

    /** Some programs write the names of the parts as on Windows, or in small letters only. */
    @Volatile private var plain: Map<String, String>? = null

    private fun entry(zip: ZipFile, path: String): ZipEntry? {
        zip.getEntry(path)?.let { return it }
        fun plain(name: String) = name.replace('\\', '/').trimStart('/').lowercase()
        val all = plain ?: zip.entries().asSequence().take(MOST_PARTS).associate { plain(it.name) to it.name }.also { plain = it }
        return all[plain(path)]?.let(zip::getEntry)
    }

    private fun open(zip: ZipFile, path: String?): XmlScanner? {
        val entry = entry(zip, path ?: return null) ?: return null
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

    private fun words(xml: XmlScanner): List<CharSequence> {
        val all = ArrayList<CharSequence>()
        xml.begin()
        xml.inside { if (it == "si") all += rich(xml) }
        return all
    }

    /** The words of a text that may come in pieces of different looks, without the hints for reading that Japanese has. */
    private fun rich(xml: XmlScanner): CharSequence {
        var whole = ""
        var runs: ArrayList<Rich.Run>? = null
        xml.inside {
            when (it) {
                "t" -> whole += plain(xml.words())
                "r" -> {
                    val r = xml.here()
                    val look = r.child("rPr")
                    if (look != null || runs != null) runs = (runs ?: ArrayList()).also { l -> l += styles.run(whole.length, look) }
                    whole += plain(r.child("t")?.text.orEmpty())
                }
                "rPh" -> xml.inside { }
            }
        }
        return runs?.let { Rich(whole, it) } ?: whole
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
            if (it == "tabColor") return styles.colour(xml::attr, true)
            // It is the first thing in a sheet, if it is there at all.
            if (it != "sheetPr" && it != "outlinePr" || ++tags > 5) return null
        }
        return null
    }

    // ---- A sheet ------------------------------------------------------------------------------

    @Throws(IOException::class)
    override fun load(tab: Int): Sheet {
        val part = parts[tab]
        val path = part.path ?: return Sheet(part.name, emptyList(), styles.looks, lost = 1)
        left = MOST_UNPACKED
        return ZipFile(file).use { zip -> if (part.isChart) chart(zip, path, part.name) else read(zip, path, part.name, true) }
    }

    /** @param whole or only the cells, for others that name them */
    private fun read(zip: ZipFile, path: String, name: String, whole: Boolean): Sheet = (open(zip, path) ?: throw IOException("No sheet")).use { SheetReader(zip, path, name, it, whole).read() }

    /** A sheet with nothing but a chart. */
    private fun chart(zip: ZipFile, path: String, name: String): Sheet {
        val link = open(zip, path)?.use { it.tree() }?.find("drawing")?.get("id")
        val (drawings, lost) = links(zip, path)[link]?.let { l -> val others = sheets(null); drawings(zip, l.path, Compute(names, since1904, sheet = others), others) } ?: (emptyList<Drawing>() to 1)
        return Sheet(name, emptyList(), styles.looks, drawings = drawings, lost = lost, isChart = true)
    }

    /** Finds sheets by their names, each of which is read only once. [own] is the one that is being looked at. */
    private fun sheets(own: Sheet?): (String?) -> Sheet? {
        val known = HashMap<String?, Sheet?>()
        return { name ->
            if (own != null && (name == null || name.equals(own.name, ignoreCase = true))) own
            else synchronized(known) { known.getOrPut(name?.lowercase()) { all.firstOrNull { it.name.equals(name, ignoreCase = true) && !it.isChart }?.let { p -> try { ZipFile(file).use { zip -> read(zip, p.path ?: return@use null, p.name, false) } } catch (_: IOException) { null } } } }
        }
    }

    private fun drawings(zip: ZipFile, path: String, compute: Compute, sheets: (String?) -> Sheet?, controls: Map<Int, String> = emptyMap()): Pair<List<Drawing>, Int> {
        val others = links(zip, path)
        val references = References(names, compute, sheets)
        val reader = DrawingReader(theme, { id -> others[id]?.takeIf { !it.outside }?.path }, { p -> chartAt(zip, p, references) }, ::bytes) { n -> controls[n]?.let { open(zip, it) }?.use { it.tree() } }
        val all = open(zip, path)?.use { reader.read(it.tree()) }.orEmpty()
        return all to reader.lost
    }

    private fun chartAt(zip: ZipFile, path: String, references: References): Chart? = try {
        open(zip, path)?.use { ChartReader(theme, references::values).read(it.tree()) }
    } catch (_: RuntimeException) {
        // One that is damaged leaves its place empty, and all the rest is there.
        null
    }

    /** Of a picture, whenever it is looked at. */
    private fun bytes(path: String): ByteArray? = try {
        ZipFile(file).use { zip ->
            val entry = entry(zip, path)
            if (entry == null || entry.size > MOST_PICTURE) null else zip.getInputStream(entry).use { it.upTo(MOST_PICTURE) }
        }
    } catch (_: IOException) {
        null
    }

    private inner class SheetReader(private val zip: ZipFile, private val path: String, private val name: String, private val xml: XmlScanner, private val whole: Boolean) {
        private val rows = ArrayList<Row>()
        private val widths = HashMap<Int, Float>()
        private val columnLooks = HashMap<Int, Int>()
        private var usualWidth = Styles.usualWidth(8, styles.digit)
        private var usualHeight = 20f
        private val merged = ArrayList<Area>()
        private var frozenRows = 0
        private var frozenColumns = 0
        private var grid = true
        private val links = HashMap<Long, String>()
        private val tables = ArrayList<String>()
        private val rules = ArrayList<Rule>()
        /** What newer files say about bars that older ones know too, by their ids. */
        private val bars = HashMap<String, Node>()
        private val linked = HashMap<Rule, String>()
        private val sparks = ArrayList<Node>()
        private var drawing: String? = null
        /** Things to press or tick, by the numbers of their shapes. */
        private val controls = HashMap<Int, String>()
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
                        usualWidth = xml.float("defaultColWidth")?.let(::width) ?: Styles.usualWidth(xml.int("baseColWidth") ?: 8, styles.digit)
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
                    "conditionalFormatting" -> if (whole) conditions(xml.here())
                    "sparklineGroup" -> if (whole && sparks.size < 1000) sparks += xml.here()
                    "hyperlink" -> xml.attr("ref")?.let(Names::area)?.let { a -> addresses += Triple(a, xml.attr("id"), xml.attr("location")) }
                    "drawing" -> drawing = xml.attr("id")
                    "control" -> if (controls.size < 2000) xml.int("shapeId")?.let { controls[it] = xml.attr("id").orEmpty() }
                    "tablePart" -> tableIds = tableIds + xml.attr("id").orEmpty()
                }
            }
            val others = links(zip, path)
            for ((area, id, _) in addresses.take(20_000)) others[id]?.takeIf { it.outside }?.let { links[Sheet.key(area.top, area.left)] = it.path }
            for (id in tableIds.take(200)) others[id]?.path?.let(tables::add)
            val notes = HashMap<Long, String>()
            others.values.firstOrNull { it.type.endsWith("/comments") }?.let { l -> open(zip, l.path)?.use { notes(it, notes) } }
            val dresses = tables.mapNotNull { p -> open(zip, p)?.use(::table) }
            fun sheet(dresses: List<Dress>, drawings: List<Drawing>, sparks: Map<Long, Spark>, lost: Int) = Sheet(name, rows, styles.looks, widths, usualWidth, usualHeight, merged, frozenRows, frozenColumns, grid, dresses, notes, links, drawings, sparks, lost, cut, since1904, columnLooks)
            val plain = sheet(emptyList(), emptyList(), emptyMap(), 0)
            if (!whole) return plain
            val sheets = sheets(plain)
            val compute = Compute(names, since1904, sheet = sheets)
            compute.fill(plain)
            val path = others[drawing]?.path
            val (drawings, lost) = if (path == null) emptyList<Drawing>() to 0 else drawings(zip, path, compute, sheets, controls.mapNotNull { (n, id) -> others[id]?.takeIf { it.type.endsWith("/ctrlProp") }?.let { n to it.path } }.toMap())
            val effects = Conditions(plain, compute).dresses(rules.map { r -> linked[r]?.let(bars::get)?.let { bar(r, it) } ?: r })
            return sheet(dresses + effects, drawings, sparks(sparks, References(names, compute, sheets)), lost)
        }

        /** Widths are counted in digits of the usual font. */
        private fun width(digits: Float) = (digits.coerceIn(0f, 255f) * styles.digit).roundToInt().toFloat()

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
            var value: CharSequence? = null
            var formula: String? = null
            var isTable = false
            xml.inside {
                when (it) {
                    "v" -> value = xml.words()
                    "is" -> value = rich(xml)
                    "f" -> {
                        isTable = xml.attr("t") == "array"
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
                    // Programs that cannot compute leave the result out.
                    formula != null && (v == null || v.isEmpty() && type != "str") -> if (isTable) Cell.OPEN_TABLE else Cell.OPEN
                    v == null -> null
                    type == "s" -> v.toString().trim().toIntOrNull()?.let(words::getOrNull) ?: ""
                    type == "b" -> v.trim() == "1" || v.toString().trim().equals("true", ignoreCase = true)
                    type == "e" -> Failure(v.toString())
                    type == "inlineStr" -> v
                    type == "str" || type == "d" -> plain(v.toString())
                    else -> v.toString().trim().real() ?: v.ifBlank { null }
                }.let { if (it is CharSequence && it.isEmpty()) null else it },
                look, formula,
            )
        }

        private fun notes(xml: XmlScanner, notes: HashMap<Long, String>) {
            xml.begin()
            xml.inside { if (it == "comment") xml.attr("ref")?.let(Names::parse).let { at -> val text = rich2(xml); if (at != null && notes.size < 20_000) notes[Sheet.key(at.first, at.second)] = text.trim() } }
        }

        private fun rich2(xml: XmlScanner): String {
            var whole = ""
            xml.inside { if (it == "text") whole += rich(xml).toString() }
            return whole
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

        private fun conditions(of: Node) {
            // Newer ones have their place behind them, the older ones as an attribute.
            val areas = (of["sqref"] ?: of.child("sqref")?.text).orEmpty().trim().split(' ').mapNotNull(Names::area)
            for (n in of.all("cfRule")) {
                if (rules.size >= 1000) return
                val type = n["type"] ?: continue
                val id = n["id"]
                if (id != null && type == "dataBar" && of["sqref"] == null) bars[id] = n
                if (areas.isEmpty()) continue
                val graded = n.child(type)
                val rank = n.int("priority") ?: if (id != null && type == "dataBar") continue else 0
                val rule = Rule(
                    areas, type, rank, n.flag("stopIfTrue") == true,
                    n.int("dxfId")?.let(styles.changes::getOrNull) ?: n.child("dxf")?.let(styles::change),
                    n["operator"] ?: n["timePeriod"], (n.all("formula").ifEmpty { n.all("f") }).map { it.text }, n["text"],
                    graded?.all("cfvo").orEmpty().map(::limit), graded?.all("color").orEmpty().mapNotNull { styles.colour(it::get, true) },
                    n.int("rank") ?: 10, n.flag("percent") == true, n.flag("bottom") == true || n.flag("aboveAverage") == false, n.flag("equalAverage") == true, n.int("stdDev") ?: 0,
                    graded?.get("iconSet") ?: "3TrafficLights1", graded?.takeIf { it.flag("custom") == true }?.all("cfIcon")?.map { it["iconSet"].orEmpty() to (it.int("iconId") ?: 0) }, graded?.flag("showValue") == false, graded?.flag("reverse") == true,
                )
                rules += rule
                n.find("id")?.text?.trim()?.let { linked[rule] = it }
            }
        }

        private fun limit(n: Node) = Rule.Limit(n["type"].orEmpty(), n["val"] ?: n.child("f")?.text, n.flag("gte") != false)

        /** The same rule with what newer files add to it. */
        private fun bar(r: Rule, of: Node): Rule {
            val b = of.child("dataBar") ?: return r
            val limits = b.all("cfvo").map(::limit).takeIf { it.size == 2 } ?: r.limits
            val negative = if (b.flag("negativeBarColorSameAsPositive") == true) null else b.child("negativeFillColor")?.let { styles.colour(it::get, true) }
            val colour = b.child("fillColor")?.let { styles.colour(it::get, true) }?.let(::listOf) ?: r.colours
            return Rule(r.areas, r.type, r.rank, limits = limits, colours = colour, alone = r.alone || b.flag("showValue") == false, bar = Rule.Bar(b.int("minLength") ?: 10, b.int("maxLength") ?: 90, b.flag("gradient") != false, negative, b["axisPosition"] ?: "automatic", b["direction"] == "rightToLeft"))
        }

        // ---- Charts in cells ------------------------------------------------------------------

        private fun sparks(groups: List<Node>, references: References): Map<Long, Spark> {
            val all = HashMap<Long, Spark>()
            for (g in groups) {
                fun colour(name: String) = g.child(name)?.let { styles.colour(it::get, true) }
                fun mark(flag: String, name: String) = if (g.flag(flag) == true) colour(name) else null
                val places = g.child("sparklines")?.all("sparkline").orEmpty().take(10_000).mapNotNull { s ->
                    val at = s.child("sqref")?.text?.trim()?.let(Names::parse) ?: return@mapNotNull null
                    at to s.child("f")?.text?.let(references::values).orEmpty().take(2000).map { it.first as? Double }.let { l -> if (g["displayEmptyCellsAs"] == "zero") l.map { it ?: 0.0 } else if (g["displayEmptyCellsAs"] == "span") l.filterNotNull() else l }
                }
                val known = places.flatMap { it.second }.filterNotNull()
                val least = when (g["minAxisType"]) { "group" -> known.minOrNull(); "custom" -> g["manualMin"]?.real(); else -> null }
                val most = when (g["maxAxisType"]) { "group" -> known.maxOrNull(); "custom" -> g["manualMax"]?.real(); else -> null }
                for ((at, values) in places) all[Sheet.key(at.first, at.second)] = Spark(
                    when (g["type"]) { "column" -> Spark.Kind.COLUMN; "stacked" -> Spark.Kind.WIN; else -> Spark.Kind.LINE }, values, colour("colorSeries") ?: Styles.BLACK,
                    mark("negative", "colorNegative"), mark("first", "colorFirst"), mark("last", "colorLast"), mark("high", "colorHigh"), mark("low", "colorLow"), mark("markers", "colorMarkers"), mark("displayXAxis", "colorAxis"), least, most, g.float("lineWeight") ?: 0.75f,
                )
            }
            return all
        }
    }

    companion object {
        private const val MOST_UNPACKED = 400L * 1024 * 1024
        private const val MOST_CELLS = 1_000_000
        private const val MOST_MERGED = 20_000
        private const val MOST_TABS = 500
        private const val MOST_PARTS = 20_000
        private const val MOST_NAMES = 20_000
        private const val MOST_PICTURE = 60 * 1024 * 1024
        private const val PX_PER_POINT = 4f / 3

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
