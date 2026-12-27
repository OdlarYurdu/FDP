package az.odlaryurdu.fdp.table.old

import az.odlaryurdu.fdp.engine.word.old.Bytes
import az.odlaryurdu.fdp.table.Area
import az.odlaryurdu.fdp.table.Edge
import az.odlaryurdu.fdp.table.Rule
import az.odlaryurdu.fdp.table.Styles

/** Reads the conditions of an old workbook: up to three of each area, and those that newer Excels put beside them. */
internal class OldRules(private val all: OldGlobals) {
    private class Found(val group: Int, val number: Int, val areas: List<Area>, val isNew: Boolean) {
        var rule: Rule? = null
    }

    private val found = ArrayList<Found>()
    private var areas = emptyList<Area>()
    private var group = 0
    private var number = 0
    /** Conditions that come later for areas that were there before. */
    private var later: Int? = null
    private val groups = HashMap<Int, List<Area>>()
    val rules: List<Rule> get() = found.mapNotNull { it.rule }

    fun read(r: Record) {
        val b = r.body
        if (found.size > 1000) return
        when (r.id) {
            0x1B0 -> { group = b.u16(2) shr 1; areas = areas(b, 12); groups[group] = areas; number = 0; later = null }
            0x879 -> { group = -1; areas = areas(b, 24); number = 0; later = null }
            0x1B1 -> {
                val f = Found(group, number++, areas, false)
                val first = b.u16(2)
                val second = b.u16(4)
                val (change, at) = change(b, 6)
                f.rule = Rule(areas, if (b.u8(0) == 1) "cellIs" else "expression", 1000 + found.size, true, change, HOW.getOrNull(b.u8(1)), listOfNotNull(text(b, at, first), text(b, at + first, second)))
                found += f
            }
            0x87B -> {
                val id = b.u16(16)
                if (b.i32(12) != 0) { later = id; return }
                // A few words more about one that has been read: when its turn is, and whether it is the last one.
                val f = found.firstOrNull { it.group == id && it.number == b.u16(18) && !it.isNew } ?: return
                val o = f.rule ?: return
                val template = b.u8(21)
                f.rule = if (b.u8(24) and 1 == 0) null else Rule(o.areas, type(template) ?: o.type, b.u16(22), b.u8(24) and 2 != 0, o.change, o.how, o.formulas, lowest = template == 0x1A || template == 0x1E, equal = template == 0x1D || template == 0x1E)
            }
            0x87A -> new(b)
        }
    }

    private fun areas(b: Bytes, at: Int) = List(minOf(b.u16(at), (b.size - at - 2) / 8, 1000)) { i -> Area(b.u16(at + 2 + i * 8), b.u16(at + 6 + i * 8), b.u16(at + 4 + i * 8), b.u16(at + 8 + i * 8)) }

    private fun text(b: Bytes, at: Int, size: Int): String? = if (size == 0) null else all.formulas.text(b.from(at), size, base())
    private fun base() = (later?.let(groups::get) ?: areas).firstOrNull()?.let { OldFormulas.Base(it.top, it.left) }

    private fun type(template: Int) = when (template) { 5 -> "top10"; 7 -> "uniqueValues"; 0x1B -> "duplicateValues"; 0x19, 0x1A, 0x1D, 0x1E -> "aboveAverage"; else -> null }

    private fun new(b: Bytes) {
        val on = later?.let(groups::get) ?: areas
        val kind = b.u8(12)
        val first = b.u16(14)
        val second = b.u16(16)
        val size = b.i32(18)
        val change = if (size > 0) runCatching { change(b, 22).first }.getOrNull() else null
        var at = 22 + if (size > 0) size else 2
        val formulas = listOfNotNull(text(b, at, first), text(b, at + first, second))
        at += first + second
        at += 2 + b.u16(at)
        val stops = b.u8(at) and 2 != 0
        val rank = b.u16(at + 1)
        val template = b.u16(at + 3)
        at += 6 + b.u8(at + 5)

        fun limit(): Rule.Limit {
            val type = when (b.u8(at)) { 2 -> "min"; 3 -> "max"; 4 -> "percent"; 5 -> "percentile"; 7 -> "formula"; else -> "num" }
            val length = b.u16(at + 1)
            val own = text(b, at + 3, length)
            at += 3 + length
            if (length == 0 && type != "min" && type != "max") { at += 8; return Rule.Limit(type, b.f64(at - 8).toString()) }
            return Rule.Limit(type, own)
        }
        fun colour(): Int? {
            val tint = b.f64(at + 8).toFloat().takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
            val c = when (b.i32(at)) {
                1 -> all.colour(b.i32(at + 4) and 0x7F)
                2 -> Styles.BLACK or (b.u8(at + 4) shl 16) or (b.u8(at + 5) shl 8) or b.u8(at + 6)
                3 -> b.i32(at + 4).let { all.theme.getOrNull(if (it in 0..3) it xor 1 else it) }
                else -> null
            }
            at += 16
            return c?.let { Styles.tinted(it, tint) }
        }

        val rule = when (kind) {
            3 -> {
                val stops3 = b.u8(at + 3)
                val curve = b.u8(at + 4)
                at += 6
                if (stops3 !in 2..3 || curve !in 2..3) return
                val limits = List(stops3) { limit().also { at += 8 } }
                Rule(on, "colorScale", rank, limits = limits, colours = List(curve) { at += 8; colour() ?: return })
            }
            4 -> {
                val flags = b.u8(at + 3)
                val shortest = b.u8(at + 4)
                val longest = b.u8(at + 5)
                at += 6
                val c = colour() ?: return
                Rule(on, "dataBar", rank, limits = listOf(limit(), limit()), colours = listOf(c), alone = flags and 2 == 0, bar = Rule.Bar(shortest.coerceIn(0, 100), longest.coerceIn(0, 100)))
            }
            6 -> {
                val states = b.u8(at + 3)
                val set = SIGNS.getOrNull(b.u8(at + 4)) ?: return
                val flags = b.u8(at + 5)
                at += 6
                if (states !in 3..5) return
                Rule(on, "iconSet", rank, limits = List(states) { limit().let { l -> Rule.Limit(l.type, l.value, b.u8(at) != 0).also { at += 5 } } }, signs = set, alone = flags and 1 != 0, reversed = flags and 4 != 0)
            }
            5 -> Rule(on, "top10", rank, stops, change, count = b.u16(at + 4), percent = b.u8(at + 3) and 2 != 0, lowest = b.u8(at + 3) and 1 == 0)
            else -> Rule(on, type(template) ?: if (kind == 1) "cellIs" else "expression", rank, stops, change, HOW.getOrNull(b.u8(13)), formulas, lowest = template == 0x1A || template == 0x1E, equal = template == 0x1D || template == 0x1E)
        }
        found += Found(-1, 0, on, true).also { it.rule = rule }
        later = null
    }

    /** What changes, and the place behind its description. */
    private fun change(b: Bytes, from: Int): Pair<Styles.Change, Int> {
        val flags = b.i32(from)
        val more = b.u16(from + 4)
        var at = from + 6
        fun says(bit: Int) = flags ushr bit and 1 != 0
        fun counts(bit: Int) = !says(bit)
        var format: String? = null
        if (says(25)) if (more and 1 != 0) { if (counts(19)) format = all.words.read(b, at + 2, true).first; at += b.u16(at).coerceAtLeast(2) } else { if (counts(19)) format = all.format(b.u8(at + 1)); at += 2 }
        var bold: Boolean? = null
        var italic: Boolean? = null
        var underline: Boolean? = null
        var strike: Boolean? = null
        var colour: Int? = null
        if (says(26)) {
            val style = b.i32(at + 68)
            val same = b.i32(at + 88)
            if (same and 2 == 0) italic = style and 2 != 0
            if (same and 0x80 == 0) strike = style and 0x80 != 0
            if (b.i32(at + 100) == 0) bold = b.u16(at + 72) >= 600
            if (b.i32(at + 96) == 0) underline = b.u8(at + 76) != 0
            colour = b.i32(at + 80).takeIf { it in 0..63 }?.let(all::colour)
            at += 118
        }
        if (says(27)) at += 8
        var edges = arrayOfNulls<Edge>(4)
        if (says(28)) {
            val x = b.i32(at)
            val y = b.i32(at + 4)
            edges = arrayOf(all.edge(x and 0xF, x shr 16 and 0x7F).takeIf { counts(10) }, all.edge(x shr 8 and 0xF, y and 0x7F).takeIf { counts(12) }, all.edge(x shr 4 and 0xF, x shr 23 and 0x7F).takeIf { counts(11) }, all.edge(x shr 12 and 0xF, y shr 7 and 0x7F).takeIf { counts(13) })
            at += 8
        }
        var fill: Int? = null
        if (says(29)) {
            val pattern = b.u16(at) shr 10
            val c = b.u16(at + 2)
            // The colours stand the other way round here when the ground is plain.
            val front = if (counts(17)) all.colour(c and 0x7F) else null
            val back = if (counts(18)) all.colour(c shr 7 and 0x7F) else null
            fill = if (counts(16) && pattern > 1) all.ground(pattern, c and 0x7F, c shr 7 and 0x7F) else back ?: front
            at += 4
        }
        if (says(30)) at += 2
        return Styles.Change(bold, italic, underline, strike, colour, fill, edges[0], edges[1], edges[2], edges[3], format) to at
    }

    private companion object {
        val HOW = listOf(null, "between", "notBetween", "equal", "notEqual", "greaterThan", "lessThan", "greaterThanOrEqual", "lessThanOrEqual")
        val SIGNS = listOf("3Arrows", "3ArrowsGray", "3Flags", "3TrafficLights1", "3TrafficLights2", "3Signs", "3Symbols", "3Symbols2", "4Arrows", "4ArrowsGray", "4RedToBlack", "4Rating", "4TrafficLights", "5Arrows", "5ArrowsGray", "5Rating", "5Quarters")
    }
}
