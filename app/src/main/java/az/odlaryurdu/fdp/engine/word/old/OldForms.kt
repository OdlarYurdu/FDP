package az.odlaryurdu.fdp.engine.word.old

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** The forms of shapes as Office described them before 2007. */
internal object OldForms {
    /** How far a ready form of the size [width] × [height] is pulled, as parts of the whole like in new files. Null stands for what nobody has changed. */
    fun values(shape: Shape, form: String, width: Double, height: Double): List<Double?> {
        val short = min(width, height)
        fun old(n: Int) = shape.value(0x147 + n)
        // In a square of 21600, while the new forms measure by their shorter side.
        return when (form) {
            "roundRect", "plaque", "plus", "octagon", "bevel", "foldedCorner", "can", "cube" -> listOf(old(0)?.let { a -> (if (form == "foldedCorner") 21600 - a else a) / 21600.0 * (if (form == "can") height / short else 1.0) })
            "triangle" -> listOf(old(0)?.let { it / 21600.0 })
            "parallelogram", "trapezoid", "hexagon" -> listOf(old(0)?.let { it / 21600.0 * width / short })
            "rightArrow", "notchedRightArrow", "stripedRightArrow" -> arrow(21600 - (old(0) ?: 16200), old(1), width / short)
            "leftArrow", "leftRightArrow" -> arrow(old(0) ?: if (form == "leftArrow") 5400 else 4320, old(1), width / short)
            "downArrow" -> arrow(21600 - (old(0) ?: 16200), old(1), height / short)
            "upArrow" -> arrow(old(0) ?: 5400, old(1), height / short)
            "upDownArrow" -> arrow(old(1) ?: 4320, old(0), height / short)
            "wedgeRectCallout", "wedgeRoundRectCallout", "wedgeEllipseCallout", "cloudCallout" -> if (old(0) == null && old(1) == null) emptyList() else listOf(((old(0) ?: 1350) - 10800) / 21600.0, ((old(1) ?: 25920) - 10800) / 21600.0)
            "bentConnector3", "curvedConnector3" -> listOf(old(0)?.let { it / 21600.0 })
            else -> emptyList()
        }
    }

    /** How thick the shaft is, and how long the head. */
    private fun arrow(head: Int, side: Int?, stretch: Double) = listOf((21600 - 2 * (side ?: 5400)) / 21600.0, head / 21600.0 * stretch)

    class Numbers(list: Bytes) {
        val count = list.u16(0)
        val size = list.u16(4).let { if (it == 0xFFF0) 4 else it }
        private val all = list.from(6)
        fun pair(n: Int): Pair<Int, Int> = if (size == 8) all.i32(8 * n) to all.i32(8 * n + 4) else all.s16(4 * n) to all.s16(4 * n + 2)
        fun one(n: Int) = all.u16(2 * n)
        fun long(n: Int) = all.i32(size * n) to all.i32(size * n + 4)
        /** What is to be done, and with which three numbers. */
        fun formula(n: Int) = all.u16(8 * n) to IntArray(3) { all.s16(8 * n + 2 + 2 * it) }
    }

    /** The numbers that points are made from. */
    private fun formulas(shape: Shape): DoubleArray {
        val list = shape.list(0x156)?.let(::Numbers)?.takeIf { it.size == 8 } ?: return DoubleArray(0)
        val all = DoubleArray(list.count)
        for (i in all.indices) {
            val (what, given) = list.formula(i)
            // A number itself, a property of the shape, or an earlier formula. The largest number stands for the whole, which is too large for it.
            val (a, b, c) = List(3) { n ->
                val v = given[n]
                if (what shr (13 + n) and 1 == 0) (if (v == 0x7FFF) 100_000.0 else v.toDouble()) else if (v in 0x400..0x47F) all.getOrElse(v - 0x400) { 0.0 } else (shape.value(v) ?: 0).toDouble()
            }
            fun angle(v: Double) = Math.toRadians(v / 65536)
            all[i] = when (what and 0x1FFF) {
                0 -> a + b - c
                1 -> if (c == 0.0) 0.0 else a * b / c
                2 -> (a + b) / 2
                3 -> abs(a)
                4 -> min(a, b)
                5 -> max(a, b)
                6 -> if (a > 0) b else c
                7 -> sqrt(a * a + b * b + c * c)
                8 -> Math.toDegrees(atan2(b, a)) * 65536
                9 -> a * sin(angle(b))
                10 -> a * cos(angle(b))
                11 -> a * cos(atan2(c, b))
                12 -> a * sin(atan2(c, b))
                13 -> sqrt(max(a, 0.0))
                14 -> a + (b - c) * 65536
                15 -> if (b == 0.0) 0.0 else c * sqrt(max(1 - a / b * (a / b), 0.0))
                16 -> a * tan(angle(b))
                else -> 0.0
            }
        }
        return all
    }

    /** @property steps M to go somewhere, L for a line, C for a curve, Z back to the beginning, each with its points */
    class Line(val width: Int, val height: Int, val steps: List<Pair<Char, IntArray>>)

    /** A line through points, straight or curved. */
    fun byHand(shape: Shape, area: IntArray): Line? {
        val points = shape.list(0x145)?.let(::Numbers)?.takeIf { it.count > 0 && (it.size == 4 || it.size == 8) } ?: return null
        val parts = shape.list(0x146)?.let(::Numbers)?.takeIf { it.count > 0 && it.size == 2 }
        val left = shape.value(0x140) ?: 0
        val top = shape.value(0x141) ?: 0
        var width = (shape.value(0x142) ?: 21600) - left
        var height = (shape.value(0x143) ?: 21600) - top
        // LibreOffice writes none, and counts in hundredths of a millimetre.
        if (width == 0 && height == 0) { width = abs(area[2] - area[0]) * 2540 / 576; height = abs(area[3] - area[1]) * 2540 / 576 }
        if (width < 0 || height < 0) return null
        val formulas = formulas(shape)
        fun number(v: Int): Int = when {
            points.size == 8 && v ushr 16 == 0x8000 -> formulas.getOrElse(v and 0xFFFF) { 0.0 }.coerceIn(-1e8, 1e8).roundToInt()
            points.size == 4 && v + 0x8000 in formulas.indices -> formulas[v + 0x8000].coerceIn(-1e8, 1e8).roundToInt()
            else -> v
        }
        // LibreOffice writes some ready forms with all points in one place. Then the plain form at least shows where it is.
        val start = points.pair(0).let { number(it.first) to number(it.second) }
        if ((1 until points.count).all { n -> points.pair(n).let { number(it.first) to number(it.second) } == start }) return null
        val steps = ArrayList<Pair<Char, IntArray>>()
        var next = 0
        fun go(kind: Char, n: Int) {
            if (next + n > points.count) return
            steps += kind to IntArray(n * 2).also { for (i in 0 until n) { val (x, y) = points.pair(next++); it[2 * i] = number(x) - left; it[2 * i + 1] = number(y) - top } }
        }
        if (parts == null) {
            // Without parts it goes from point to point, or by curves.
            go('M', 1)
            val curved = (shape.value(0x144) ?: 1).let { it == 2 || it == 3 }
            while (next < points.count) if (curved && next + 3 <= points.count) go('C', 3) else go('L', 1)
            if ((shape.value(0x144) ?: 1).let { it == 1 || it == 3 }) steps += 'Z' to IntArray(0)
        } else for (i in 0 until parts.count) {
            val part = parts.one(i)
            val count = part and 0x1FFF
            when (part shr 13) {
                // No number at all means one.
                0 -> repeat(min(max(count, 1), points.count - next)) { go('L', 1) }
                1 -> repeat(min(max(count, 1), (points.count - next) / 3)) { go('C', 3) }
                2 -> go('M', 1)
                3 -> steps += 'Z' to IntArray(0)
                // Arcs, which only ready forms have. A plain form is better than lines that run anywhere.
                5 -> if (part shr 8 and 0x1F in 1..9) return null
            }
        }
        // LibreOffice writes the arcs of ready forms as if they were lines, and nobody can read that.
        if (parts != null && next < points.count) return null
        if (steps.firstOrNull()?.first != 'M') return null
        return Line(width, height, steps)
    }

    /** The new names of the forms by their old numbers. */
    val NAMES = (" rect roundRect ellipse diamond triangle rtTriangle parallelogram trapezoid hexagon octagon plus star5 rightArrow rightArrow homePlate cube wedgeRoundRectCallout star16 arc line plaque can donut" +
        " rect".repeat(8) + " straightConnector1 bentConnector2 bentConnector3 bentConnector4 bentConnector5 curvedConnector2 curvedConnector3 curvedConnector4 curvedConnector5 callout1 callout2 callout3 accentCallout1 accentCallout2 accentCallout3" +
        " borderCallout1 borderCallout2 borderCallout3 accentBorderCallout1 accentBorderCallout2 accentBorderCallout3 ribbon ribbon2 chevron pentagon noSmoking star8 star16 star32 wedgeRectCallout wedgeRoundRectCallout wedgeEllipseCallout wave foldedCorner" +
        " leftArrow downArrow upArrow leftRightArrow upDownArrow irregularSeal1 irregularSeal2 lightningBolt heart rect quadArrow leftArrowCallout rightArrowCallout upArrowCallout downArrowCallout leftRightArrowCallout upDownArrowCallout quadArrowCallout" +
        " bevel leftBracket rightBracket leftBrace rightBrace leftUpArrow bentUpArrow bentArrow star24 stripedRightArrow notchedRightArrow blockArc smileyFace verticalScroll horizontalScroll circularArrow circularArrow uturnArrow curvedRightArrow curvedLeftArrow" +
        " curvedUpArrow curvedDownArrow cloudCallout ellipseRibbon ellipseRibbon2 flowChartProcess flowChartDecision flowChartInputOutput flowChartPredefinedProcess flowChartInternalStorage flowChartDocument flowChartMultidocument flowChartTerminator" +
        " flowChartPreparation flowChartManualInput flowChartManualOperation flowChartConnector flowChartPunchedCard flowChartPunchedTape flowChartSummingJunction flowChartOr flowChartCollate flowChartSort flowChartExtract flowChartMerge flowChartOfflineStorage" +
        " flowChartOnlineStorage flowChartMagneticTape flowChartMagneticDisk flowChartMagneticDrum flowChartDisplay flowChartDelay" + " rect".repeat(40) + " flowChartAlternateProcess flowChartOffpageConnector callout1 accentCallout1 borderCallout1 accentBorderCallout1" +
        " leftRightUpArrow sun moon bracketPair bracePair star4 doubleWave actionButtonBlank actionButtonHome actionButtonHelp actionButtonInformation actionButtonForwardNext actionButtonBackPrevious actionButtonEnd actionButtonBeginning actionButtonReturn" +
        " actionButtonDocument actionButtonSound actionButtonMovie rect rect").split(' ')
}
