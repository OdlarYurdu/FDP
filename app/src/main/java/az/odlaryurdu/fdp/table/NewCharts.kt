package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.table.Chart.Group
import az.odlaryurdu.fdp.table.Chart.Kind
import az.odlaryurdu.fdp.table.Chart.Part
import az.odlaryurdu.fdp.table.Chart.Ruler
import az.odlaryurdu.fdp.table.Chart.Series
import az.odlaryurdu.fdp.table.Chart.Stacking
import az.odlaryurdu.fdp.table.Chart.Tag
import az.odlaryurdu.fdp.table.Chart.Tags
import az.odlaryurdu.fdp.table.Chart.Title
import az.odlaryurdu.fdp.table.XmlScanner.Node
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/** Reads the kinds of charts that came with Excel 2016. Most of them are made of columns, some of which cannot be seen. */
internal class NewCharts(private val theme: List<Int>, private val refer: Refer) {
    private val inks = Inks(theme)
    private val dark = inks.named("tx1") ?: Styles.BLACK
    private val pale = inks.named("bg1") ?: Styles.WHITE
    private val soft = Styles.mix(dark, pale, 0.35f)
    private val letters = Letters(9f, colour = Styles.mix(dark, pale, 0.65f))

    private class Data(val levels: List<List<String?>>, val values: List<Double?>, val format: String) {
        val names get() = levels.firstOrNull().orEmpty()
    }

    fun read(root: Node): Chart {
        val chart = root.child("chart") ?: return Chart(emptyList(), unknown = "")
        val data = root.child("chartData")?.all("data").orEmpty().take(50).associate { it["id"] to data(it) }
        val region = chart.at("plotArea", "plotAreaRegion")
        val all = region?.all("series").orEmpty().filter { it.flag("hidden") != true || it["layoutId"] == "paretoLine" }.take(50)
        val first = all.firstOrNull()
        val rows = all.map { s -> data[s.value("dataId")] ?: Data(emptyList(), emptyList(), NumberFormats.GENERAL) }
        val base = inks.letters(root.at("txPr", "p", "pPr", "defRPr"), letters)
        val made = when (first?.get("layoutId")) {
            null -> emptyList()
            "waterfall" -> waterfall(first, rows[0], base)
            "funnel" -> funnel(first, rows[0], base)
            "clusteredColumn" -> columns(first, rows[0], all.any { it["layoutId"] == "paretoLine" }, base)
            "boxWhisker" -> boxes(all, rows, base)
            "treemap" -> listOf(Group(Kind.TREE, listOf(Series(0, name(first), rows[0].levels, "", rows[0].values, rows[0].format, look(first, 0), points(rows[0], true), tags = tags(first, base, rows[0].format, true))), varied = true))
            "sunburst" -> sunburst(rows[0], base)
            else -> listOf(Group(Kind.BAR, listOf(plain(first, 0, rows[0].names, rows[0], base)), x = X, y = Y, gap = 40))
        }
        val round = made.firstOrNull()?.kind in setOf(Kind.RING, Kind.TREE)
        val lying = made.firstOrNull()?.kind == Kind.BAR
        val nodes = chart.child("plotArea")?.all("axis").orEmpty()
        val places = nodes.firstOrNull { it.child("catScaling") != null }
        val values = nodes.firstOrNull { it.child("valScaling") != null }
        fun hidden(n: Node?) = n == null || n.flag("hidden") == true
        fun title(n: Node?) = n?.child("title")?.let { t -> words(t, base)?.let { Title(it) } }
        fun number(n: Node?, name: String) = n?.child("valScaling")?.get(name)?.toDoubleOrNull()?.takeIf { it.isFinite() }
        val axes = if (round || made.isEmpty()) emptyList() else listOf(
            Ruler(X, Ruler.Kind.PLACES, 'b', hidden(places), Y, reversed = lying, line = Stroke(soft), letters = inks.letters(places?.at("txPr", "p", "pPr", "defRPr"), base), ticks = "none", title = title(places)),
            Ruler(Y, Ruler.Kind.VALUES, 'l', hidden(values), X, number(values, "min"), number(values, "max"), number(values, "majorUnit"), grid = values?.child("majorGridlines")?.let { inks.line(it.child("spPr"), Stroke(Styles.mix(dark, pale, 0.15f))) }, line = null, letters = inks.letters(values?.at("txPr", "p", "pPr", "defRPr"), base), ticks = "none", title = title(values)),
        ) + if (made.any { it.y == SHARE }) listOf(Ruler(XX, Ruler.Kind.PLACES, 'b', true, SHARE), Ruler(SHARE, Ruler.Kind.VALUES, 'r', false, XX, 0.0, 1.0, 0.2, format = "0%", letters = base, ticks = "none", meets = "max")) else emptyList()
        val shown = chart.child("title")?.let { t -> words(t, base.copy(size = 14f)) ?: name(first).takeIf { it.isNotBlank() }?.let { Lines.of(it, base.copy(size = 14f)) } }
        val legend = chart.child("legend")?.takeIf { first?.get("layoutId") in setOf("waterfall", "boxWhisker") && all.size > 0 }?.let { l -> Chart.Legend(l["pos"]?.firstOrNull()?.takeIf { it in "rltb" } ?: 't', inks.letters(l.at("txPr", "p", "pPr", "defRPr"), base), if (first?.get("layoutId") == "waterfall") made[0].series.indices.filter { i -> i == 0 || made[0].series.indexOfFirst { it.name == made[0].series[i].name } < i }.toSet() else setOf(0, 2)) }
        return Chart(made, axes, shown?.let { Title(it) }, legend, inks.fill(root.child("spPr"), Ground(pale)), inks.line(root.child("spPr"), Stroke(Styles.mix(dark, pale, 0.15f))), letters = base, unknown = if (made.isEmpty()) "" else null)
    }

    private fun data(of: Node): Data {
        fun kept(dim: Node?) = dim?.all("lvl").orEmpty().take(5).map { l ->
            val pts = l.all("pt")
            val list = arrayOfNulls<String>(maxOf(l.int("ptCount") ?: 0, (pts.maxOfOrNull { it.int("idx") ?: 0 } ?: -1) + 1).coerceIn(0, MOST))
            for (p in pts) p.int("idx")?.let { if (it in list.indices) list[it] = p.text }
            list.toList()
        }
        val names = of.all("strDim").firstOrNull { it["type"] == "cat" } ?: of.child("strDim")
        val numbers = of.children.filter { it.name == "numDim" }.let { all -> all.firstOrNull { it["type"] in setOf("val", "size", "colorVal") } ?: all.firstOrNull() }
        val values = kept(numbers).firstOrNull()?.map { it?.trim()?.toDoubleOrNull()?.takeIf(Double::isFinite) }?.takeIf { l -> l.any { it != null } }
        val found = if (values == null) numbers?.child("f")?.text?.let(refer).orEmpty().take(MOST) else emptyList()
        val levels = kept(names).takeIf { l -> l.any { x -> x.any { it != null } } } ?: names?.child("f")?.text?.let(refer)?.map { it.first?.toString() }?.let { listOf(it) }.orEmpty()
        return Data(levels, values ?: found.map { it.first as? Double }, numbers?.child("lvl")?.get("formatCode") ?: found.firstOrNull()?.second ?: NumberFormats.GENERAL)
    }

    private fun words(t: Node, base: Letters): Lines? = inks.lines(t.at("tx", "rich"), base, Side.CENTRE)?.takeUnless { it.isEmpty } ?: t.at("tx", "txData", "v")?.text?.takeIf { it.isNotBlank() }?.let { Lines.of(it, base) }
    private fun name(s: Node?) = s?.at("tx", "txData", "v")?.text.orEmpty()
    private fun colour(i: Int) = ChartReader.automatic(theme, 2, i, 6)
    private fun look(s: Node?, i: Int) = Part(inks.fill(s?.child("spPr"), Ground(colour(i))), inks.line(s?.child("spPr")))

    /** Points that the author has given a look of their own, or one for each that belongs together. */
    private fun points(d: Data, grouped: Boolean): Map<Int, Part> {
        val top = d.levels.lastOrNull()?.takeIf { grouped } ?: return emptyMap()
        var k = -1
        return d.values.indices.associateWith { i -> if (top.getOrNull(i) != null) k++; Part(Ground(colour(k.coerceAtLeast(0))), Stroke(pale)) }
    }

    private fun tags(s: Node, base: Letters, format: String, usual: Boolean = false): Tags? {
        val l = s.child("dataLabels") ?: return null
        val v = l.child("visibility")
        val own = inks.letters(l.at("txPr", "p", "pPr", "defRPr"), base)
        return Tags(Tag(v?.flag("value") ?: !usual, v?.flag("categoryName") ?: usual, v?.flag("seriesName") ?: false, between = l.child("separator")?.text ?: ", ", where = l["pos"], format = l.child("numFmt")?.get("formatCode") ?: format, letters = own), l.all("dataLabelHidden").mapNotNull { it.int("idx") }.associateWith { null })
    }

    private fun plain(s: Node, number: Int, names: List<Any?>, d: Data, base: Letters, values: List<Double?> = d.values) = Series(
        number, name(s), listOf(names), NumberFormats.GENERAL, values, d.format, look(s, number),
        s.all("dataPt").mapNotNull { p -> p.int("idx")?.let { it to Part(inks.fill(p.child("spPr"), look(s, number).fill), inks.line(p.child("spPr"))) } }.toMap(), tags = tags(s, base, d.format),
    )

    private fun hiddenOne(names: List<Any?>, values: List<Double?>) = Series(0, " ", listOf(names), NumberFormats.GENERAL, values, NumberFormats.GENERAL, Part(null, null))

    /** Each column begins where the last one ended, but for the sums. */
    private fun waterfall(s: Node, d: Data, base: Letters): List<Group> {
        val sums = s.at("layoutPr", "subtotals")?.all("idx").orEmpty().mapNotNull { it.int("val") }.toSet()
        var at = 0.0
        val from = DoubleArray(d.values.size)
        val to = DoubleArray(d.values.size)
        d.values.forEachIndexed { i, v -> if (i in sums) { from[i] = 0.0; at = v ?: at } else { from[i] = at; at += v ?: 0.0 }; to[i] = at }
        val kinds = d.values.indices.map { i -> if (i in sums) 2 else if (to[i] >= from[i]) 0 else 1 }
        val own = plain(s, 0, d.names, d, base.copy(colour = pale))
        // Where a column goes through zero it is made of two, one above and one below.
        val series = ArrayList<Series>()
        series += hiddenOne(d.names, from.indices.map { i -> if (from[i] * to[i] <= 0) 0.0 else if (abs(from[i]) < abs(to[i])) from[i] else to[i] })
        val placed = HashSet<Int>()
        for ((k, name) in listOf("Increase", "Decrease", "Total").withIndex()) for (upper in listOf(true, false)) {
            val part = d.values.indices.map { i ->
                if (kinds[i] != k || d.values[i] == null) null else {
                    val high = maxOf(from[i], to[i])
                    val low = minOf(from[i], to[i])
                    (if (upper) maxOf(high, 0.0) - maxOf(low, 0.0) else minOf(low, 0.0) - minOf(high, 0.0)).takeIf { it != 0.0 }
                }
            }
            if (!upper && part.all { it == null } && k < 2) continue
            if (part.all { it == null }) continue
            // The words are in the larger one of the two.
            val said = part.indices.filter { i -> part[i]?.let { abs(it) * 2 >= abs(to[i] - from[i]) } == true && placed.add(i) }
            val words = said.associateWith { i -> own.tags?.at(i)?.let { t -> Tag(true, where = "inEnd", letters = t.letters, words = Lines.of(NumberFormats(Locale.getDefault()).show(d.values[i], t.format ?: d.format).text, t.letters)) } }
            series += Series(series.size, name, listOf(d.names), NumberFormats.GENERAL, part, d.format, Part(Ground(colour(k)), null), own.points, tags = own.tags?.let { Tags(null, words) })
        }
        return listOf(Group(Kind.COLUMN, series, Stacking.STACKED, X, Y, 50, 100))
    }

    /** Bars around a middle. */
    private fun funnel(s: Node, d: Data, base: Letters): List<Group> {
        val most = d.values.maxOfOrNull { abs(it ?: 0.0) } ?: 0.0
        val own = plain(s, 0, d.names, d, base.copy(colour = pale))
        val shown = Series(1, own.name, own.places, own.placeFormat, own.values, own.format, own.look, own.points, tags = own.tags?.let { t -> Tags(t.all?.let { a -> Tag(a.value, a.place, a.series, where = "ctr", between = a.between, format = a.format, letters = a.letters) }, t.own) })
        return listOf(Group(Kind.BAR, listOf(hiddenOne(d.names, d.values.map { (most - abs(it ?: 0.0)) / 2 }), shown), Stacking.STACKED, X, Y, 6, 100))
    }

    /** How often values are in which range, or their sums, with a line of all together if it is a Pareto chart. */
    private fun columns(s: Node, d: Data, pareto: Boolean, base: Letters): List<Group> {
        val bins = s.at("layoutPr", "binning")
        val known = d.values.filterNotNull()
        val formats = NumberFormats(Locale.getDefault())
        val (names, values) = if (bins == null || known.isEmpty()) {
            val sums = LinkedHashMap<String, Double>()
            d.values.forEachIndexed { i, v -> sums.merge(d.names.getOrNull(i) ?: "", v ?: 0.0, Double::plus) }
            sums.entries.let { e -> if (pareto) e.sortedByDescending { it.value } else e.toList() }.let { e -> e.map { it.key } to e.map { it.value } }
        } else {
            val low = known.min()
            val high = known.max()
            val mean = known.average()
            val spread = sqrt(known.sumOf { (it - mean) * (it - mean) } / (known.size - 1).coerceAtLeast(1))
            // The usual width is that of Scott's rule.
            val width = (bins.value("binSize")?.toDoubleOrNull() ?: bins.value("binCount")?.toDoubleOrNull()?.let { (high - low) / it } ?: (3.5 * spread / cbrt(known.size.toDouble()))).takeIf { it > 0 && it.isFinite() } ?: 1.0
            val n = ceil((high - low) / width - 1e-9).toInt().coerceIn(1, 200)
            val counts = DoubleArray(n)
            for (v in known) counts[(ceil((v - low) / width - 1e-9).toInt() - 1).coerceIn(0, n - 1)]++
            fun show(v: Double) = formats.show(v, if (width >= 10) "0" else "0.##").text.trimEnd('.', ',')
            List(n) { i -> (if (i == 0) "[" else "(") + show(low + i * width) + ", " + show(low + (i + 1) * width) + "]" } to counts.toList()
        }
        val group = Group(Kind.COLUMN, listOf(plain(s, 0, names, d, base, values)), x = X, y = Y, gap = if (bins != null) 5 else 20)
        if (!pareto) return listOf(group)
        val all = values.sum().takeIf { it != 0.0 } ?: 1.0
        var sum = 0.0
        return listOf(group, Group(Kind.LINE, listOf(Series(1, "", listOf(names), NumberFormats.GENERAL, values.map { sum += it; sum / all }, "0%", Part(null, Stroke(colour(1), 3f)))), x = XX, y = SHARE))
    }

    /** Boxes from the first to the third quarter, with lines to the least and the most. */
    private fun boxes(all: List<Node>, rows: List<Data>, base: Letters): List<Group> {
        val names = ArrayList<String>()
        val five = ArrayList<DoubleArray>()
        for (place in rows.flatMap { it.names.filterNotNull() }.distinct().ifEmpty { listOf("") }.take(200)) rows.forEachIndexed { k, d ->
            val v = d.values.filterIndexed { i, _ -> d.names.isEmpty() || d.names.getOrNull(i) == place }.filterNotNull().sorted()
            if (v.isEmpty()) return@forEachIndexed
            val inclusive = all[k].at("layoutPr", "statistics")?.get("quartileMethod") == "inclusive"
            fun at(q: Double): Double {
                val p = if (inclusive) q * (v.size - 1) else (q * (v.size + 1) - 1).coerceIn(0.0, v.size - 1.0)
                val i = floor(p).toInt()
                return v[i] + (p - i) * (v[minOf(i + 1, v.lastIndex)] - v[i])
            }
            val far = 1.5 * (at(0.75) - at(0.25))
            names += listOf(place, name(all[k]).takeIf { all.size > 1 }.orEmpty()).filter { it.isNotEmpty() }.joinToString("\n")
            five += doubleArrayOf(v.first { it >= at(0.25) - far }, at(0.25), at(0.5), at(0.75), v.last { it <= at(0.75) + far })
        }
        val dark = Stroke(this.dark)
        fun one(number: Int, name: String, low: Int, high: Int, errors: List<Chart.Errors>) = Series(number, name, listOf(names), NumberFormats.GENERAL, five.map { it[high] - it[low] }, rows.firstOrNull()?.format ?: NumberFormats.GENERAL, Part(look(all[0], 0).fill, dark), errors = errors)
        return listOf(Group(Kind.COLUMN, listOf(
            Series(0, " ", listOf(names), NumberFormats.GENERAL, five.map { it[1] }, NumberFormats.GENERAL, Part(null, null), errors = listOf(Chart.Errors(true, emptyList(), five.map { it[1] - it[0] }, true, dark))),
            one(1, name(all[0]), 1, 2, emptyList()), one(2, " ", 2, 3, listOf(Chart.Errors(true, five.map { it[4] - it[3] }, emptyList(), true, dark))),
        ), Stacking.STACKED, X, Y, 80, 100))
    }

    /** One ring for each level, the first names inside. */
    private fun sunburst(d: Data, base: Letters): List<Group> {
        val n = d.values.size
        val outer = d.levels.reversed()
        val rings = outer.indices.map { k ->
            // A name stands for all rows until the next one, and until one before it changes.
            val names = ArrayList<String>()
            val sums = ArrayList<Double>()
            val colours = ArrayList<Int>()
            var top = -1
            for (i in 0 until n) {
                val starts = (0..k).any { outer[it].getOrNull(i) != null }
                if (outer[0].getOrNull(i) != null) top++
                if (starts || names.isEmpty()) { names += outer[k].getOrNull(i).orEmpty(); sums += 0.0; colours += colour(top.coerceAtLeast(0)) }
                sums[sums.lastIndex] += abs(d.values[i] ?: 0.0)
            }
            Series(k, "", listOf(names), NumberFormats.GENERAL, sums, d.format, Part(null, null), colours.indices.associateWith { i -> if (names[i].isEmpty()) Part(null, null) else Part(Ground(colours[i]), Stroke(pale)) }, tags = Tags(Tag(false, place = true, letters = base.copy(colour = pale)), names.indices.filter { names[it].isEmpty() }.associateWith { null }))
        }
        return listOf(Group(Kind.RING, rings, varied = true, hole = 15))
    }

    private companion object {
        const val X = 1
        const val Y = 2
        const val XX = 3
        const val SHARE = 4
        const val MOST = 32_000
    }
}
