package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.table.Chart.Gaps
import az.odlaryurdu.fdp.table.Chart.Group
import az.odlaryurdu.fdp.table.Chart.Kind
import az.odlaryurdu.fdp.table.Chart.Marker
import az.odlaryurdu.fdp.table.Chart.Part
import az.odlaryurdu.fdp.table.Chart.Ruler
import az.odlaryurdu.fdp.table.Chart.Series
import az.odlaryurdu.fdp.table.Chart.Stacking
import az.odlaryurdu.fdp.table.Chart.Tag
import az.odlaryurdu.fdp.table.Chart.Tags
import az.odlaryurdu.fdp.table.Chart.Title
import az.odlaryurdu.fdp.table.XmlScanner.Node
import kotlin.math.abs
import kotlin.math.sqrt

/** The values of cells with their formats, for charts that only name them. Null when they cannot be had. */
internal typealias Refer = (reference: String) -> List<Pair<Any?, String>>?

/** Reads the charts of Excel since 2007. */
internal class ChartReader(private val theme: List<Int>, private val isFramed: Boolean = true, private val refer: Refer) {
    private val inks = Inks(theme)
    private val dark = inks.named("tx1") ?: Styles.BLACK
    private val pale = inks.named("bg1") ?: Styles.WHITE
    private var style = 2

    fun read(root: Node): Chart {
        if (root.child("chartData") != null) return NewCharts(theme, refer).read(root)
        val chart = root.child("chart") ?: return Chart(emptyList(), unknown = "")
        style = (root.value("style")?.toIntOrNull() ?: 2).let { if (it > 100) it - 100 else it }.coerceIn(1, 48)
        val plot = chart.child("plotArea")
        val letters = inks.letters(root.at("txPr", "p", "pPr", "defRPr"), Letters(10f, colour = dark))
        val axes = plot?.children.orEmpty().filter { it.name in AXES }.map { ruler(it, letters) }
        val kinds = plot?.children.orEmpty().filter { it.name.endsWith("Chart") }
        val total = kinds.sumOf { it.all("ser").size }
        val groups = kinds.mapNotNull { group(it, letters, total) }
        val all = groups.flatMap { it.series }
        var title = chart.child("title")?.let { title(it, letters, 18f, all.singleOrNull()?.name) }
        if (title == null && chart.child("title") == null && chart.yes("autoTitleDeleted") != true && total == 1 && all.singleOrNull()?.name?.isNotBlank() == true) title = Title(Lines.of(all[0].name, letters.copy(size = letters.size * 1.8f, bold = true)))
        val night = style > 40
        return Chart(
            groups, axes, title, chart.child("legend")?.let { legend(it, letters) },
            inks.fill(root.child("spPr"), Ground(if (night) dark else pale).takeIf { isFramed || night }), inks.line(root.child("spPr"), Stroke(Styles.mix(pale, dark, 0.52f)).takeIf { isFramed }),
            inks.fill(plot?.child("spPr"), null), inks.line(plot?.child("spPr")),
            place(plot, true), plot?.at("layout", "manualLayout")?.value("layoutTarget") == "inner",
            if (night && root.child("txPr") == null) letters.copy(colour = pale) else letters,
            when (chart.value("dispBlanksAs")) { "gap" -> Gaps.GAP; "span" -> Gaps.SPAN; else -> Gaps.ZERO },
            root.yes("roundedCorners") == true, if (kinds.isEmpty() || groups.isEmpty() && total > 0) "" else null,
            plot?.child("dTable")?.let { t -> Chart.Table(t.yes("showKeys") == true, inks.letters(t.at("txPr", "p", "pPr", "defRPr"), letters), inks.line(t.child("spPr"), Stroke(Styles.mix(pale, dark, 0.52f))), t.yes("showHorzBorder") == true, t.yes("showVertBorder") == true, t.yes("showOutline") == true) },
        )
    }

    private fun place(of: Node?, whole: Boolean = false): FloatArray? {
        val l = of?.at("layout", "manualLayout") ?: return null
        fun one(name: String) = l.value(name)?.realFloat()
        val x = one("x") ?: return null
        val y = one("y") ?: return null
        val w = one("w") ?: 0f
        val h = one("h") ?: 0f
        if (l.value("xMode") != "edge" && !whole || x !in -1f..1f || y !in -1f..1f || whole && (w <= 0.02f || h <= 0.02f)) return null
        return floatArrayOf(x, y, w, h)
    }

    /** Degrees to the left, from the parts of degrees to the right that the file has. */
    private fun turn(of: Node?): Int? {
        val b = of?.child("bodyPr") ?: return null
        return when (b["vert"]) { "vert270" -> 90; "vert" -> -90; "wordArtVert", "wordArtVertRtl", "eaVert" -> Look.STACKED; else -> b.int("rot")?.let { -it / 60_000 }?.takeIf { it in -90..90 } }
    }

    private fun title(of: Node, base: Letters, size: Float, usual: String?): Title? {
        // Sizes of titles go along with those of the whole chart.
        val letters = inks.letters(of.at("txPr", "p", "pPr", "defRPr"), base.copy(size = if (size > 12) base.size * 1.8f else base.size, bold = true))
        val rich = of.at("tx", "rich")
        val words = if (rich != null) inks.lines(rich, letters, Side.CENTRE) else (text(of.child("tx")) ?: usual)?.let { Lines.of(it, letters) }
        if (words == null || words.isEmpty) return null
        return Title(words, place(of), of.yes("overlay") == true, turn(rich ?: of.child("txPr")), inks.fill(of.child("spPr")), inks.line(of.child("spPr")))
    }

    private fun legend(of: Node, base: Letters) = Chart.Legend(
        when (of.value("legendPos")) { "l" -> 'l'; "t" -> 't'; "b" -> 'b'; "tr" -> 'c'; else -> 'r' }, inks.letters(of.at("txPr", "p", "pPr", "defRPr"), base),
        of.all("legendEntry").filter { it.yes("delete") == true }.mapNotNull { it.value("idx")?.toIntOrNull() }.toSet(),
        of.yes("overlay") == true, place(of), inks.fill(of.child("spPr")), inks.line(of.child("spPr")),
    )

    // ---- Values -------------------------------------------------------------------------------

    private class Values(val all: List<Any?>, val format: String)

    /** @param numbers whether words count as nothing */
    private fun values(of: Node?, numbers: Boolean): Values {
        val source = of?.children?.firstOrNull { it.name.endsWith("Ref") || it.name.endsWith("Lit") } ?: return Values(emptyList(), NumberFormats.GENERAL)
        val kept = source.children.firstOrNull { it.name.endsWith("Cache") } ?: source.takeIf { it.name.endsWith("Lit") }
        val count = kept?.value("ptCount")?.toIntOrNull() ?: 0
        if (kept == null || count == 0 && kept.child("pt") == null) {
            val found = source.child("f")?.text?.let(refer).orEmpty().take(MOST_POINTS)
            return Values(found.map { (v, _) -> if (numbers) v as? Double else v }, found.firstOrNull { it.first is Double }?.second ?: NumberFormats.GENERAL)
        }
        val list = arrayOfNulls<Any>((kept.all("pt").maxOfOrNull { it.int("idx") ?: 0 }?.plus(1) ?: 0).coerceAtLeast(count).coerceIn(0, MOST_POINTS))
        val words = source.name.startsWith("str")
        for (p in kept.all("pt")) {
            val v = p.child("v")?.text ?: continue
            val i = p.int("idx") ?: continue
            if (i in list.indices) list[i] = if (words) v else v.trim().real() ?: if (numbers) null else v
        }
        return Values(list.toList(), kept.child("formatCode")?.text?.ifEmpty { null } ?: NumberFormats.GENERAL)
    }

    /** Names of places, which can be several for each. */
    private fun places(of: Node?): Pair<List<List<Any?>>, String> {
        val levels = of?.at("multiLvlStrRef", "multiLvlStrCache") ?: return values(of, false).let { v -> (if (v.all.isEmpty()) emptyList() else listOf(v.all)) to v.format }
        val count = (levels.value("ptCount")?.toIntOrNull() ?: 0).coerceIn(0, MOST_POINTS)
        return levels.all("lvl").take(5).map { l ->
            val list = arrayOfNulls<Any>(count)
            for (p in l.all("pt")) p.int("idx")?.let { i -> if (i in list.indices) list[i] = p.child("v")?.text }
            list.toList()
        } to NumberFormats.GENERAL
    }

    private fun text(of: Node?): String? = of?.let { t -> t.child("v")?.text ?: t.child("strRef")?.let { _ -> values(t, false).all.filterNotNull().joinToString(" ") { v -> if (v is Double && v == Math.rint(v) && abs(v) < 1e15) v.toLong().toString() else v.toString() } } }?.takeIf { it.isNotBlank() }

    // ---- Series -------------------------------------------------------------------------------

    private fun group(of: Node, letters: Letters, total: Int): Group? {
        val kind = when (of.name) {
            "barChart", "bar3DChart" -> if (of.value("barDir") == "bar") Kind.BAR else Kind.COLUMN
            "lineChart", "line3DChart", "stockChart" -> Kind.LINE
            "areaChart", "area3DChart" -> Kind.AREA
            "pieChart", "pie3DChart", "ofPieChart" -> Kind.PIE
            "doughnutChart" -> Kind.RING
            "scatterChart" -> Kind.SCATTER
            "bubbleChart" -> Kind.BUBBLE
            "radarChart" -> Kind.RADAR
            "surfaceChart", "surface3DChart" -> Kind.SURFACE
            else -> return null
        }
        val nodes = of.all("ser").sortedBy { it.value("order")?.toIntOrNull() ?: 0 }.take(MOST_SERIES)
        val round = kind == Kind.PIE || kind == Kind.RING
        val varied = (of.yes("varyColors") ?: round) && (round || total == 1)
        val scatterLines = of.value("scatterStyle")
        val series = nodes.mapIndexed { i, n -> series(n, i, kind, of, letters, varied, total, scatterLines) }
        val axes = of.all("axId").mapNotNull { it.int("val") ?: it["val"]?.toLongOrNull()?.toInt() }
        val stacking = when (of.value("grouping")) { "stacked" -> Stacking.STACKED; "percentStacked" -> Stacking.PERCENT; else -> Stacking.NONE }
        val stock = of.name == "stockChart"
        return Group(
            kind, series, stacking, axes.getOrElse(0) { 0 }, axes.getOrElse(1) { 0 },
            (of.value("gapWidth")?.removeSuffix("%")?.toIntOrNull() ?: 150).coerceIn(0, 500), (of.value("overlap")?.removeSuffix("%")?.toIntOrNull() ?: if (stacking != Stacking.NONE) 100 else 0).coerceIn(-100, 100),
            varied, (of.value("holeSize")?.removeSuffix("%")?.toIntOrNull() ?: 50).coerceIn(10, 90), (of.value("firstSliceAng")?.toIntOrNull() ?: 0).coerceIn(0, 360),
            of.value("radarStyle") == "filled", (of.value("bubbleScale")?.removeSuffix("%")?.toIntOrNull() ?: 100).coerceIn(0, 300), of.value("sizeRepresents") == "w",
            of.child("dropLines")?.let { inks.line(it.child("spPr"), Stroke(dark)) }, of.child("hiLowLines")?.let { inks.line(it.child("spPr"), Stroke(dark)) },
            of.child("upDownBars")?.let { u ->
                fun part(name: String, usual: Int) = u.child(name)?.child("spPr").let { Part(inks.fill(it, Ground(usual)), inks.line(it, Stroke(dark))) }
                Chart.Steps(part("upBars", pale), part("downBars", if (stock) dark else Styles.mix(pale, dark, 0.35f)), (u.value("gapWidth")?.toIntOrNull() ?: 150).coerceIn(0, 500))
            },
            "3D" in of.name,
        )
    }

    private fun series(of: Node, at: Int, kind: Kind, group: Node, letters: Letters, varied: Boolean, total: Int, scatterLines: String?): Series {
        val number = (of.value("idx")?.toIntOrNull() ?: at).coerceIn(0, 10_000)
        val colour = automatic(theme, style, number, total)
        val sp = of.child("spPr")
        val byLine = kind == Kind.LINE || kind == Kind.SCATTER || kind == Kind.RADAR && group.value("radarStyle") != "filled"
        val stock = group.name == "stockChart"
        fun part(n: Node?, usual: Part) = Part(inks.fill(n, usual.fill), inks.line(n, usual.line, usual.fill?.colour ?: colour))
        val thick = Stroke(colour, 3f)
        val look = part(sp, if (!byLine) Part(Ground(colour), if (kind == Kind.SURFACE) Stroke(pale) else null) else Part(Ground(colour), if (stock || kind == Kind.SCATTER && scatterLines in setOf("marker", "none")) null else thick))
        val values = values(of.child("val") ?: of.child("yVal"), true)
        val (places, placeFormat) = places(of.child("cat") ?: of.child("xVal"))
        val count = maxOf(values.all.size, places.firstOrNull()?.size ?: 0)

        val marks = group.yes("marker") ?: (kind == Kind.SCATTER || kind == Kind.RADAR && group.value("radarStyle") == "marker")
        fun marker(n: Node?, before: Marker?, line: Int): Marker? {
            val sign = n?.value("symbol")
            if (sign == "none" || before == null && n == null) return null
            val auto = before?.takeIf { sign == null || sign == "auto" }
            val spot = n?.child("spPr")
            return Marker(
                if (sign == null || sign == "auto") auto?.sign ?: SIGNS[number % SIGNS.size] else sign, ((n?.value("size")?.realFloat() ?: auto?.size ?: if (sign == null || sign == "auto") 7f else 5f)).coerceIn(2f, 72f) * Pen.PX,
                inks.fill(spot, auto?.fill ?: Ground(line)), inks.line(spot, auto?.line ?: Stroke(line)),
            )
        }
        val usualMark = Marker(SIGNS[number % SIGNS.size], 7f * Pen.PX, Ground(colour), Stroke(colour)).takeIf { byLine && marks && !stock }
        val marker = if (!byLine) null else if (of.child("marker") != null) marker(of.child("marker"), usualMark, look.line?.colour ?: colour) else usualMark?.let { m -> if (sp != null && look.line != null) Marker(m.sign, m.size, Ground(look.line.colour), Stroke(look.line.colour)) else m }

        val points = HashMap<Int, Part>()
        val markers = HashMap<Int, Marker?>()
        val apart = HashMap<Int, Int>()
        if (varied) for (i in 0 until count.coerceAtMost(2000)) points[i] = automatic(theme, style, i, count).let { c -> part(sp, if (byLine) Part(Ground(c), look.line?.let { Stroke(c, it.width) }) else Part(Ground(c), look.line)) }
        for (d in of.all("dPt")) {
            val i = d.value("idx")?.toIntOrNull() ?: continue
            if (d.child("spPr") != null) points[i] = part(d.child("spPr"), points[i] ?: look)
            if (d.child("marker") != null) markers[i] = marker(d.child("marker"), marker, look.line?.colour ?: colour)
            d.value("explosion")?.toIntOrNull()?.let { apart[i] = it.coerceIn(0, 400) }
        }
        val name = text(of.child("tx")).orEmpty()
        return Series(
            number, name, places, placeFormat, values.all.map { it as? Double }, values.format, look, points, marker, markers,
            values(of.child("bubbleSize"), true).all.map { it as? Double },
            of.yes("smooth") ?: (kind == Kind.SCATTER && scatterLines.orEmpty().startsWith("smooth")),
            tags(of.child("dLbls") ?: group.child("dLbls"), letters, values.format), of.all("trendline").map { trend(it, letters, colour) }, of.all("errBars").map { errors(it, values.all.map { v -> v as? Double }, kind) },
            apart, (of.value("explosion")?.toIntOrNull() ?: 0).coerceIn(0, 400),
            // What the file calls "invert if negative" is white with a line, unless it says another colour.
            if (of.yes("invertIfNegative") == true && sp?.child("solidFill") != null) inks.fill(of.find("invertSolidFillFmt")?.child("spPr"), Ground(pale)) else null,
        )
    }

    private fun tags(of: Node?, base: Letters, format: String): Tags? {
        if (of == null) return null
        fun one(n: Node, usual: Tag?): Tag? {
            if (n.yes("delete") == true) return null
            fun has(name: String, before: Boolean?) = n.yes(name) ?: before ?: false
            val letters = inks.letters(n.at("txPr", "p", "pPr", "defRPr"), usual?.letters ?: base)
            val tag = Tag(
                has("showVal", usual?.value), has("showCatName", usual?.place), has("showSerName", usual?.series), has("showPercent", usual?.percent), has("showBubbleSize", usual?.size), has("showLegendKey", usual?.key),
                n.value("dLblPos") ?: usual?.where, n.child("separator")?.text ?: usual?.between ?: ", ",
                n.child("numFmt")?.let { f -> f["formatCode"].takeIf { f.flag("sourceLinked") != true } } ?: usual?.format ?: format.takeIf { it != NumberFormats.GENERAL },
                letters, inks.lines(n.at("tx", "rich"), letters, Side.CENTRE), inks.fill(n.child("spPr"), usual?.ground), inks.line(n.child("spPr"), usual?.edge), turn(n.child("txPr") ?: n.at("tx", "rich")) ?: usual?.turn ?: 0,
                n.at("layout", "manualLayout")?.let { l -> floatArrayOf(l.value("x")?.realFloat() ?: 0f, l.value("y")?.realFloat() ?: 0f) }?.takeIf { m -> m.all { it.isFinite() } },
                n.at("layout", "manualLayout")?.value("xMode") == "edge",
            )
            return tag.takeIf { it.value || it.place || it.series || it.percent || it.size || it.words?.isEmpty == false }
        }
        val all = one(of, null)
        val own = of.all("dLbl").take(2000).mapNotNull { d -> d.value("idx")?.toIntOrNull()?.let { it to one(d, all) } }.toMap()
        return if (all == null && own.values.all { it == null }) null else Tags(all, own)
    }

    private fun trend(of: Node, base: Letters, colour: Int) = Chart.Trend(
        of.value("trendlineType") ?: "linear", (of.value("order")?.toIntOrNull() ?: 2).coerceIn(2, 6), (of.value("period")?.toIntOrNull() ?: 2).coerceIn(2, 255),
        of.value("forward")?.real() ?: 0.0, of.value("backward")?.real() ?: 0.0, of.value("intercept")?.real(),
        inks.line(of.child("spPr"), Stroke(if (of.child("spPr") == null) dark else colour, 1f)) ?: Stroke(0, 0f), of.yes("dispEq") == true, of.yes("dispRSqr") == true, of.child("name")?.text, inks.letters(of.at("trendlineLbl", "txPr", "p", "pPr", "defRPr"), base),
    )

    private fun errors(of: Node, values: List<Double?>, kind: Kind): Chart.Errors {
        val known = values.filterNotNull()
        val v = of.value("val")?.real() ?: 0.0
        val mean = if (known.isEmpty()) 0.0 else known.average()
        val spread = if (known.size < 2) 0.0 else sqrt(known.sumOf { (it - mean) * (it - mean) } / (known.size - 1))
        val by = of.value("errValType") ?: "fixedVal"
        fun side(name: String): List<Double?> = when (by) {
            "percentage" -> values.map { it?.let { x -> abs(x) * v / 100 } }
            "stdDev" -> values.map { spread * v }
            "stdErr" -> values.map { if (known.isEmpty()) null else spread / sqrt(known.size.toDouble()) }
            "cust" -> values(of.child(name), true).all.map { it as? Double }.let { l -> if (l.size == 1) values.map { l[0] } else l }
            else -> values.map { v }
        }
        val which = of.value("errBarType") ?: "both"
        return Chart.Errors(of.value("errDir") != "x", if (which == "minus") emptyList() else side("plus"), if (which == "plus") emptyList() else side("minus"), of.yes("noEndCap") != true, inks.line(of.child("spPr"), Stroke(dark)) ?: Stroke(0, 0f))
    }

    // ---- Axes ---------------------------------------------------------------------------------

    private fun ruler(of: Node, base: Letters): Ruler {
        val scale = of.child("scaling")
        val line = Styles.mix(pale, dark, 0.52f)
        val letters = inks.letters(of.at("txPr", "p", "pPr", "defRPr"), base)
        fun id(name: String) = of.value(name)?.toLongOrNull()?.toInt() ?: 0
        fun number(n: Node?, name: String) = n?.value(name)?.real()
        val unit = of.child("dispUnits")
        return Ruler(
            id("axId"), when (of.name) { "valAx" -> Ruler.Kind.VALUES; "dateAx" -> Ruler.Kind.DATES; else -> Ruler.Kind.PLACES }, of.value("axPos")?.firstOrNull() ?: 'b', of.yes("delete") == true, id("crossAx"),
            number(scale, "min"), number(scale, "max"), number(of, "majorUnit"), number(of, "minorUnit"), number(scale, "logBase")?.takeIf { it > 1 && it <= 1000 }, scale?.value("orientation") == "maxMin",
            of.child("majorGridlines")?.let { inks.line(it.child("spPr"), Stroke(line)) }, of.child("minorGridlines")?.let { inks.line(it.child("spPr"), Stroke(Styles.mix(pale, line, 0.4f))) },
            inks.line(of.child("spPr"), Stroke(line)), inks.fill(of.child("spPr")), letters, of.child("numFmt")?.let { f -> f["formatCode"].takeIf { f.flag("sourceLinked") != true } }, turn(of.child("txPr")),
            of.value("majorTickMark") ?: "out", of.value("minorTickMark") ?: "none", of.value("tickLblPos") ?: "nextTo",
            of.value("crosses"), number(of, "crossesAt"), of.value("crossBetween") != "midCat", of.value("tickLblSkip")?.toIntOrNull()?.takeIf { it > 0 }, of.value("tickMarkSkip")?.toIntOrNull()?.takeIf { it > 0 },
            of.child("title")?.let { title(it, base, 10f, null) },
            unit?.let { u -> number(u, "custUnit") ?: UNITS[u.value("builtInUnit")] }?.takeIf { it > 0 }, unit?.child("dispUnitsLbl")?.let { l -> l.at("tx", "rich")?.let { inks.lines(it, letters)?.text } ?: unit.value("builtInUnit")?.let { n -> if (n.startsWith("ten") || n.startsWith("hundredT") || n.startsWith("hundredM")) "x ${UNITS[n]?.toLong()}" else n.replaceFirstChar(Char::uppercase) } },
            if (of.name == "dateAx") of.value("baseTimeUnit") ?: "" else null,
        )
    }

    companion object {
        private val AXES = setOf("valAx", "catAx", "dateAx", "serAx")
        private const val MOST_POINTS = 32_000
        private const val MOST_SERIES = 255
        val SIGNS = listOf("diamond", "square", "triangle", "x", "star", "circle", "plus", "dot", "dash")
        val UNITS = mapOf("hundreds" to 1e2, "thousands" to 1e3, "tenThousands" to 1e4, "hundredThousands" to 1e5, "millions" to 1e6, "tenMillions" to 1e7, "hundredMillions" to 1e8, "billions" to 1e9, "trillions" to 1e12)

        /** The colour of a series or point that has none of its own. */
        fun automatic(theme: List<Int>, style: Int, number: Int, total: Int): Int {
            val column = (style - 1) % 8
            if (column == 1) {
                // The six of the theme, then darker and paler ones.
                val base = theme[4 + number % 6]
                return when (number / 6 % 5) {
                    0 -> base
                    1 -> Inks.changed(base, listOf("lumMod" to 0.6f))
                    2 -> Inks.changed(base, listOf("lumMod" to 0.8f, "lumOff" to 0.2f))
                    3 -> Inks.changed(base, listOf("lumMod" to 0.8f))
                    else -> Inks.changed(base, listOf("lumMod" to 0.6f, "lumOff" to 0.4f))
                }
            }
            // One colour from dark to pale.
            val base = if (column == 0) 0xFF7F7F7F.toInt() else theme[2 + column]
            val at = if (total <= 1) 0.5f else (number % total).toFloat() / (total - 1)
            return Styles.tinted(base, -0.4f + 0.9f * at)
        }
    }
}
