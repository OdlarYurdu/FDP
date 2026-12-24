package az.odlaryurdu.fdp.engine.word

import az.odlaryurdu.fdp.engine.PRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Finds out how the signs of a printed formula belong together, from nothing but their places and sizes: small ones
 * beside a letter are its index or its power, what stands above and below a line is a fraction, and so on.
 */
internal class FormulaReader private constructor(chars: List<SourceChar>, rules: List<Rule>) {

    /** Something that is already understood, with the room it takes. [axis] is the height a minus would have. */
    private class Box(
        val parts: List<MathPart>, val ink: PRect, val x0: Float, val x1: Float, val axis: Float, val size: Float,
        /** The sign when it is only one, else 0. */
        val c: Int = 0, val kind: Kind = Kind.LETTER, val source: SourceChar? = null,
    ) {
        val base get() = axis + size * MathSigns.AXIS
        val tall get() = kind == Kind.LETTER && ink.height > size * 1.3f
        val large get() = tall || kind == Kind.LARGE || MathSigns.isOperator(c)
    }

    private enum class Kind { LETTER, LARGE, WORD, FUNCTION, OPERATOR }

    private class Unsure : RuntimeException(null, null, false, false)
    private fun unsure(): Nothing = throw Unsure()

    private val color = chars.first { it.c > 32 }.look.color
    private var boxes = pieces(chars.filter { it.c > 32 }.map(::box)).toMutableList()
    private val bars = rules.sortedBy { it.length }.toMutableList()

    // ---- Signs --------------------------------------------------------------------------------

    private fun box(c: SourceChar): Box {
        if (c.c == SourceChar.PICTURE || c.c == 0xFFFD || c.c in 0xE000..0xF8FF) unsure()
        val ink = c.ink ?: PRect(c.x0, c.base - c.size * (if (c.c in SMALL) 0.46f else 0.7f), c.x1, c.base + c.size * (if (c.c in BELOW) 0.21f else 0f))
        // The middle of a sum is as high as a minus, on whatever line the font puts it.
        val axis = if (MathSigns.isOperator(c.c)) ink.centerY else c.base - c.size * MathSigns.AXIS
        return Box(letter(c), ink, c.x0, max(c.x1, c.x0), axis, c.size, c.c, source = c)
    }

    private fun letter(c: SourceChar): List<MathPart> {
        val sign = when (c.c) {
            '-'.code -> 0x2212
            0xB7, 0x2219 -> 0x22C5
            '*'.code -> 0x2217
            0x2223 -> '|'.code
            0x131 -> if (c.mark != 0) 'i'.code else c.c
            0x237 -> if (c.mark != 0) 'j'.code else c.c
            // Unicode's own slanted letters are plain ones that Word slants.
            in 0x1D434..0x1D467 -> Character.codePointAt(java.text.Normalizer.normalize(String(Character.toChars(c.c)), java.text.Normalizer.Form.NFKC), 0)
            0x210E -> 'h'.code
            in 0x1D6E2..0x1D71B -> Character.codePointAt(java.text.Normalizer.normalize(String(Character.toChars(c.c)), java.text.Normalizer.Form.NFKC), 0)
            else -> c.c
        }
        val slanted = c.look.italic || sign != c.c && c.c > 0x1D000 || sign in 0x3B1..0x3F5 || c.c == 0x210E
        val style = when {
            !Character.isLetter(sign) || sign > 0x2000 -> if (c.look.bold) Style.BOLD else Style.UPRIGHT
            slanted -> if (c.look.bold) Style.BOLD_ITALIC else Style.ITALIC
            else -> if (c.look.bold) Style.BOLD else Style.UPRIGHT
        }
        val plain = listOf(Letters(String(Character.toChars(sign)), style))
        return if (c.mark == 0) plain else listOf(if (c.mark == 0x0304 || c.mark == 0x0305) Barred(true, plain) else Accent(c.mark, plain))
    }

    /** Tall brackets are put together from several pieces. */
    private fun pieces(all: List<Box>): List<Box> {
        val loose = all.filter { it.c in 0x239B..0x23AD || it.c in STROKES && it.source?.math == true }.sortedBy { it.ink.y0 }
        if (loose.isEmpty()) return all
        val groups = ArrayList<ArrayList<Box>>()
        for (b in loose) {
            val group = groups.firstOrNull { g -> abs(g[0].x0 - b.x0) < b.size * 0.12f && (if (g[0].c in STROKES || b.c in STROKES) g[0].c == b.c else true) && b.ink.y0 < g.maxOf { it.ink.y1 } + b.size * 0.12f && b.ink.y0 > g.last().ink.y0 + b.size * 0.1f }
            if (group != null) group += b else groups += arrayListOf(b)
        }
        val used = groups.filter { it.size > 1 || it[0].c !in STROKES }
        return all - used.flatten().toSet() + used.map { g ->
            val sign = g.firstNotNullOfOrNull { PIECES[it.c] } ?: if (g[0].c == '|'.code) '|'.code else if (g[0].c in STROKES) 0x2016 else unsure()
            val ink = g.map { it.ink }.reduce(PRect::union)
            Box(listOf(Letters(String(Character.toChars(sign)), Style.UPRIGHT)), ink, g.minOf { it.x0 }, g.maxOf { it.x1 }, ink.centerY, g[0].size, sign)
        }
    }

    // ---- Lines: fractions and roots -----------------------------------------------------------

    private fun readBars() {
        while (bars.isNotEmpty()) {
            val bar = bars.removeAt(0)
            val size = boxes.filter { it.ink.x1 > bar.from && it.ink.x0 < bar.to }.maxOfOrNull { it.size } ?: unsure()
            val root = boxes.firstOrNull { it.c == ROOT && abs(it.ink.x1 - bar.from) < it.size * 0.2f && abs(it.ink.y0 - bar.at) < it.size * 0.2f }
            val inside = boxes.filter { it !== root && it.ink.centerX > bar.from - 1 && it.ink.centerX < bar.to + 1 && it.ink.x0 > bar.from - size * (if (root != null) 0.12f else 0.45f) && it.ink.x1 < bar.to + size * 0.45f && clear(bar, it) }
            val below = reach(inside.filter { it.ink.centerY > bar.at }, bar.at, down = true)
            if (root != null) {
                if (below.isEmpty()) unsure()
                val degree = boxes.filter { it !in below && it.size < root.size * 0.8f && it.ink.centerX < root.ink.centerX && it.ink.x1 > root.x0 - root.size * 0.5f && it.ink.centerY in root.ink.y0..root.ink.y1 && it.ink.x0 > root.x0 - root.size * 0.6f && it.ink.y1 < root.ink.y1 - root.ink.height * 0.3f }
                val box = below.map { it.ink }.reduce(PRect::union).union(root.ink).union(PRect(bar.from, bar.at, bar.to, bar.at))
                val main = main(below)
                put(below + degree + root, Box(listOf(Root(inside(degree), inside(below))), degree.fold(box) { b, d -> b.union(d.ink) }, min(root.x0, degree.minOfOrNull { it.x0 } ?: root.x0), bar.to, main.axis, main.size, kind = Kind.LARGE))
                continue
            }
            val above = reach(inside.filter { it.ink.centerY < bar.at }, bar.at, down = false)
            val line = PRect(bar.from, bar.at - bar.thick / 2, bar.to, bar.at + bar.thick / 2)
            val all = above + below
            if (all.isEmpty()) unsure()
            val ink = all.map { it.ink }.reduce(PRect::union).union(line)
            if (above.isNotEmpty() && below.isNotEmpty()) {
                put(all, Box(listOf(Fraction(inside(above), inside(below))), ink, bar.from, bar.to, bar.at, all.maxOf { it.size }, kind = Kind.LARGE))
            } else {
                val gap = if (above.isEmpty()) below.minOf { it.ink.y0 } - bar.at else bar.at - above.maxOf { it.ink.y1 }
                if (gap > size * 0.4f) unsure()
                val main = main(all)
                put(all, Box(listOf(Barred(above.isEmpty(), inside(all))), ink, all.minOf { it.x0 }, all.maxOf { it.x1 }, main.axis, main.size))
            }
        }
    }

    private fun put(old: List<Box>, new: Box) {
        boxes.removeAll(old.toSet())
        boxes += new
    }

    /** Whether no other line stands between [bar] and [b]. */
    private fun clear(bar: Rule, b: Box) = bars.none { o -> o.to > b.ink.x0 && o.from < b.ink.x1 && (o.at > bar.at + 0.3f && o.at < b.ink.centerY || o.at < bar.at - 0.3f && o.at > b.ink.centerY) }

    /** What stands right above or below a line and is not already part of the next one. */
    private fun reach(near: List<Box>, at: Float, down: Boolean): List<Box> {
        val result = ArrayList<Box>()
        var edge = at
        for (b in near.sortedBy { if (down) it.ink.y0 else -it.ink.y1 }) {
            val gap = if (down) b.ink.y0 - edge else edge - b.ink.y1
            if (gap > b.size * (if (result.isEmpty()) 0.7f else 0.25f)) break
            // Letters as large as these that do not stand beside them are in another line.
            if (gap > -b.ink.height * 0.1f && result.isNotEmpty() && !b.large && b.size > result.maxOf { it.size } * 0.85f && result.none { it.large }) break
            result += b
            edge = if (down) max(edge, b.ink.y1) else min(edge, b.ink.y0)
        }
        return result
    }

    /** Hats and arrows over several letters. */
    private fun readWideAccents() {
        for (a in boxes.filter { MathSigns.accent(it.c) == it.c && it.c != 0 }.sortedBy { it.ink.width }) {
            val under = boxes.filter { it !== a && it.ink.centerX in a.ink.x0 - a.size * 0.15f..a.ink.x1 + a.size * 0.15f && it.ink.y0 > a.ink.y0 && it.ink.y0 - a.ink.y1 < it.size * 0.45f && it.ink.x0 < a.ink.x1 && it.ink.x1 > a.ink.x0 }
            if (under.isEmpty()) unsure()
            val main = main(under)
            put(under + a, Box(listOf(Accent(a.c, inside(under))), under.map { it.ink }.reduce(PRect::union).union(a.ink), under.minOf { it.x0 }, under.maxOf { it.x1 }, main.axis, main.size))
        }
    }

    // ---- Tall brackets ------------------------------------------------------------------------

    private fun readBrackets() {
        while (true) {
            val tall = boxes.filter { it.tall && it.ink.height > it.size * 1.45f && it.c != 0 && (it.c.toChar() in MathSigns.OPENING || it.c.toChar() in MathSigns.CLOSING || it.c == '|'.code || it.c == 0x2016) }.sortedBy { it.ink.centerX }
            if (tall.isEmpty()) return
            // The innermost pair comes first.
            val pair = tall.zipWithNext().firstOrNull { (a, b) -> a.c.toChar() !in MathSigns.CLOSING && b.c.toChar() !in MathSigns.OPENING && level(a, b) && !(a.c == '|'.code && b.c != '|'.code) && !(b.c == '|'.code && a.c != '|'.code) && between(a, b).isNotEmpty() }
            if (pair != null) {
                val (a, b) = pair
                enclose(between(a, b), a, b)
                continue
            }
            val single = tall.first()
            if (single.c.toChar() in MathSigns.OPENING) {
                val right = boxes.filter { it !== single && it.ink.centerX > single.ink.centerX && it.ink.centerY in single.ink.y0..single.ink.y1 }
                // It goes as far as there are several lines beside it.
                val end = right.filter { it.size > single.size * 0.85f && !it.tall && abs(it.axis - single.ink.centerY) > it.size * 0.45f }.maxOfOrNull { it.ink.x1 } ?: unsure()
                enclose(right.filter { it.ink.centerX < end + single.size * 0.3f }, single, null)
            } else if (single.c == '|'.code) {
                // The value of something at a place: it belongs to all since the last sign of equality.
                val left = boxes.filter { it !== single && it.ink.centerX < single.ink.centerX && it.ink.centerY in single.ink.y0 - single.size * 0.3f..single.ink.y1 + single.size * 0.3f }.sortedBy { it.x0 }
                val from = left.lastOrNull { MathSigns.isRelation(it.c) }?.ink?.x1 ?: Float.NEGATIVE_INFINITY
                val own = left.filter { it.ink.centerX > from }
                if (own.isEmpty()) unsure()
                enclose(own, null, single)
            } else unsure()
        }
    }

    private fun level(a: Box, b: Box) = abs(a.ink.centerY - b.ink.centerY) < a.size * 0.3f && abs(a.ink.height - b.ink.height) < a.size * 0.35f
    private fun between(a: Box, b: Box) = boxes.filter { it !== a && it !== b && it.ink.centerX > a.ink.centerX && it.ink.centerX < b.ink.centerX && it.ink.centerY in a.ink.y0 - a.size * 0.3f..a.ink.y1 + a.size * 0.3f }

    private fun enclose(own: List<Box>, a: Box?, b: Box?) {
        val sides = listOfNotNull(a, b)
        val ink = (own + sides).map { it.ink }.reduce(PRect::union)
        put(own + sides, Box(listOf(Brackets(a?.c ?: 0, b?.c ?: 0, inside(own))), ink, a?.x0 ?: own.minOf { it.x0 }, b?.x1 ?: own.maxOf { it.x1 }, sides[0].ink.centerY, sides[0].size, kind = Kind.LARGE))
    }

    // ---- Lines of signs -----------------------------------------------------------------------

    private class Row(val boxes: List<Box>, val axis: Float, val size: Float)

    private fun main(all: List<Box>) = rows(all).let { r -> r[(r.size - 1) / 2] }

    private fun inside(all: List<Box>): List<MathPart> {
        if (all.isEmpty()) return emptyList()
        val rows = rows(all)
        if (rows.size == 1) return line(rows[0])
        // Columns are divided by strips without any ink.
        val size = rows.maxOf { it.size }
        val strips = ArrayList<Float>()
        var end = Float.NaN
        for (b in all.sortedBy { it.ink.x0 }) {
            if (!end.isNaN() && b.ink.x0 - end > size * 0.65f) strips += (end + b.ink.x0) / 2
            end = if (end.isNaN()) b.ink.x1 else max(end, b.ink.x1)
        }
        val edges = listOf(Float.NEGATIVE_INFINITY) + strips + Float.POSITIVE_INFINITY
        val cells = rows.map { r -> edges.zipWithNext { a, b -> r.boxes.filter { it.ink.centerX > a && it.ink.centerX <= b } } }
        val left = strips.indices.plus(strips.size).map { k -> cells.map { it[k] }.filter { it.isNotEmpty() }.map { c -> c.minOf { it.ink.x0 } }.let { it.max() - it.min() < size * 0.35f } }
        return listOf(Matrix(rows.mapIndexed { i, r -> cells[i].map { if (it.isEmpty()) emptyList() else line(Row(it, r.axis, r.size)) } }, left))
    }

    private fun rows(all: List<Box>): List<Row> {
        val usual = all.filter { !MathSigns.isOperator(it.c) && it.kind != Kind.OPERATOR }.maxOfOrNull { it.size } ?: all.maxOf { it.size }
        // When there is nothing else than a sum with its limits, the limits are still small.
        val size = all.filter { MathSigns.isOperator(it.c) }.maxOfOrNull { it.size }?.takeIf { usual < it * 0.68f }?.let { it * 0.85f } ?: usual
        val lines = ArrayList<ArrayList<Box>>()
        val sure = all.filter { it.size >= size * 0.85f || it.large && it.kind != Kind.LARGE }
        // A small fraction beside a line belongs to it as a power; far from any it is in a line of its own.
        val alone = all.filter { b -> b.kind == Kind.LARGE && b !in sure && sure.isNotEmpty() && sure.minOf { abs(it.axis - b.axis) } > size }
        val large = (sure + alone).sortedBy { it.axis }.ifEmpty { all.sortedBy { it.axis } }
        for (b in large) {
            val last = lines.lastOrNull()
            if (last != null && b.axis - last.map { it.axis }.average() < size * 0.45f) last += b else lines += arrayListOf(b)
        }
        val heights = lines.map { l -> l.filter { !it.large }.ifEmpty { l }.map { it.axis }.sorted().let { it[it.size / 2] } }
        if (lines.size == 1) return listOf(Row(all, heights[0], size))
        val whole = lines.map { ArrayList(it) }
        for (b in all - large.toSet()) whole[heights.indices.minBy { abs(heights[it] - b.ink.centerY) }] += b
        return whole.mapIndexed { i, r -> Row(r, heights[i], size) }
    }

    /** What stands next to each other, and how it goes with its neighbours. */
    private class Unit(var parts: List<MathPart>, val x0: Float, var x1: Float, val sort: Sort, val c: Int = 0)
    private enum class Sort { LETTER, BINARY, RELATION, OPEN, CLOSE, MARK, FUNCTION, OPERATOR, WORD, LARGE }

    private fun line(row: Row): List<MathPart> = together(units(row), row.size)

    private fun units(row: Row): List<Unit> {
        val size = row.size
        val level = row.axis + size * MathSigns.AXIS
        val all = limits(words(integrals(row.boxes.sortedBy { it.x0 }, size), row), row)
        val units = ArrayList<Unit>()
        val sub = ArrayList<Box>()
        val sup = ArrayList<Box>()
        fun flush() {
            if (sub.isEmpty() && sup.isEmpty()) return
            var last = units.removeAt(units.lastIndex)
            // A power belongs to the whole number.
            while (last.c in DIGITS && units.lastOrNull()?.let { it.c in DIGITS && last.x0 - it.x1 < size * 0.08f } == true) {
                val before = units.removeAt(units.lastIndex)
                last = Unit(before.parts + last.parts, before.x0, last.x1, Sort.LETTER, last.c)
            }
            val operator = last.parts.singleOrNull() as? Operator
            last.parts = listOf(
                if (operator != null && operator.sub.isEmpty() && operator.sup.isEmpty()) operator.copy(sub = inside(sub), sup = inside(sup))
                else Scripts(merge(last.parts), inside(sub), inside(sup)),
            )
            last.x1 = max(last.x1, (sub + sup).maxOf { it.x1 })
            units += last
            sub.clear()
            sup.clear()
        }
        for (b in all) {
            val shift = b.base - level
            val main = b.kind == Kind.OPERATOR || b.kind == Kind.WORD || b.kind == Kind.FUNCTION || b.large && abs(b.axis - row.axis) < size * (if (b.size >= size * 0.85f) 0.35f else 0.1f) ||
                b.size >= size * 0.85f && abs(b.axis - row.axis) < size * 0.16f || shift > -size * 0.1f && shift < size * 0.03f && b.size > size * 0.6f
            if (!main) {
                if (units.isEmpty()) units += Unit(emptyList(), b.x0, b.x0, Sort.LETTER)
                if (shift < 0) sup += b else sub += b
                continue
            }
            flush()
            // Two signs in one place are something this does not know.
            units.lastOrNull()?.let { last -> if (b.ink.x0 < last.x0 + (last.x1 - last.x0) * 0.3f - size * 0.05f && b.c != 0x338) unsure() }
            if (b.c == 0x338) unsure()
            units += Unit(b.parts, b.x0, b.x1, sort(b), b.c)
        }
        flush()
        return units
    }

    private fun sort(b: Box) = when {
        b.kind == Kind.WORD -> Sort.WORD
        b.kind == Kind.FUNCTION -> Sort.FUNCTION
        b.kind == Kind.OPERATOR -> Sort.OPERATOR
        b.kind == Kind.LARGE -> Sort.LARGE
        b.source?.mark ?: 0 != 0 || b.c == 0 -> Sort.LETTER
        MathSigns.isPunctuation(b.c) -> Sort.MARK
        MathSigns.isRelation(b.c) -> Sort.RELATION
        MathSigns.isBinary(b.c) -> Sort.BINARY
        b.c < 0xFFFF && b.c.toChar() in MathSigns.OPENING -> Sort.OPEN
        b.c < 0xFFFF && b.c.toChar() in MathSigns.CLOSING -> Sort.CLOSE
        else -> Sort.LETTER
    }

    /** A double integral is often printed as two that nearly touch. */
    private fun integrals(row: List<Box>, size: Float): List<Box> {
        val result = ArrayList<Box>()
        var i = 0
        while (i < row.size) {
            val b = row[i]
            if (!MathSigns.isOperator(b.c)) { result += b; i++; continue }
            var end = i + 1
            if (b.c == 0x222B) while (end < row.size && end - i < 4 && row[end].c == 0x222B && row[end].x0 - row[end - 1].x1 < size * 0.12f) end++
            val group = row.subList(i, end)
            val sign = if (b.c != 0x222B) b.c else intArrayOf(0x222B, 0x222C, 0x222D, 0x2A0C)[group.size - 1]
            result += Box(listOf(Operator(sign, emptyList(), emptyList(), false, emptyList())), group.map { it.ink }.reduce(PRect::union), b.x0, group.last().x1, b.axis, b.size, sign, Kind.OPERATOR)
            i = end
        }
        return result
    }

    /** Upright letters next to each other are the name of a function or a word. */
    private fun words(row: List<Box>, line: Row): List<Box> {
        fun part(b: Box) = b.source?.let { s -> s.mark == 0 && Character.isLetter(s.c) && s.c < 0x250 && !s.look.italic && !s.look.bold || s.mark == 0 && !s.math && Character.isLetter(s.c) && s.c < 0x250 } == true &&
            b.size >= line.size * 0.85f && abs(b.axis - line.axis) < line.size * 0.05f
        val letters = row.filter(::part)
        val used = HashSet<Box>()
        val result = ArrayList<Box>()
        var i = 0
        while (i < letters.size) {
            var end = i + 1
            while (end < letters.size && letters[end].x0 - letters[end - 1].x1 < line.size * 0.1f && letters[end].source!!.look == letters[i].source!!.look) end++
            val word = letters.subList(i, end)
            val text = buildString { word.forEach { appendCodePoint(it.c) } }
            val italic = word[0].source!!.look.italic
            i = end
            if (word.size < 2 || italic && (word.size < 4 || word.any { it.c !in 'a'.code..'z'.code })) continue
            val known = text in MathSigns.FUNCTIONS && !italic
            result += Box(listOf(Letters(text, if (known) Style.UPRIGHT else Style.WORDS)), word.map { it.ink }.reduce(PRect::union), word[0].x0, word.last().x1, line.axis, word[0].size, kind = if (known) Kind.FUNCTION else Kind.WORD)
            used += word
        }
        return (row.filter { it !in used } + result).sortedBy { it.x0 }
    }

    /** What stands right below and above a sum or the word lim. */
    private fun limits(row: List<Box>, line: Row): List<Box> {
        val rest = row.toMutableList()
        for (b in row.filter { it.kind == Kind.OPERATOR || it.kind == Kind.FUNCTION && (it.parts[0] as Letters).text in MathSigns.WITH_LIMITS }) {
            fun side(below: Boolean): List<Box> {
                val near = rest.filter { it !== b && it.size < line.size * 0.85f && it.kind != Kind.OPERATOR && if (below) it.ink.y0 > b.ink.y1 - line.size * 0.15f else it.ink.y1 < b.ink.y0 + line.size * 0.15f }.sortedBy { it.x0 }
                var from = near.indexOfFirst { it.ink.centerX in b.ink.x0..b.ink.x1 }.takeIf { it >= 0 } ?: return emptyList()
                var to = from
                while (from > 0 && near[from].x0 - near[from - 1].x1 < line.size * 0.3f) from--
                while (to < near.lastIndex && near[to + 1].x0 - near[to].x1 < line.size * 0.3f) to++
                return near.subList(from, to + 1).toList()
            }
            val below = side(true)
            val above = side(false)
            if (below.isEmpty() && above.isEmpty()) continue
            // Limits stand in the middle; an index of an integral does not.
            val middle = (b.ink.x0 + b.ink.x1) / 2
            if (listOf(below, above).any { l -> l.isNotEmpty() && abs((l.minOf { it.ink.x0 } + l.maxOf { it.ink.x1 }) / 2 - middle) > max(b.ink.width, line.size) * 0.45f }) continue
            val own = b.parts[0]
            val part = if (own is Operator) own.copy(sub = inside(below), sup = inside(above), stacked = true) else Limits(b.parts, inside(below), inside(above))
            rest.removeAll((below + above).toSet())
            // The limits can be wider than the sign, which leaves room beside it.
            val x0 = min(b.x0, (below + above).minOf { it.x0 })
            val x1 = max(b.x1, (below + above).maxOf { it.x1 })
            rest[rest.indexOf(b)] = Box(listOf(part), (below + above).fold(b.ink) { r, l -> r.union(l.ink) }, x0, x1, b.axis, b.size, 0, b.kind)
        }
        return rest.sortedBy { it.x0 }
    }

    /** Joins neighbours: what a sum is over, what a function is of, and the spaces that Word would not leave itself. */
    private fun together(units: List<Unit>, size: Float): List<MathPart> {
        val out = ArrayList<MathPart>()
        var i = 0
        var last: Unit? = null
        while (i < units.size) {
            val u = units[i]
            last?.let { space(it, u, size) }?.let { out += it }
            val operator = u.parts.singleOrNull() as? Operator
            if (operator != null) {
                val end = reachOf(units, i, operator.sign !in MathSigns.INTEGRALS, size)
                out += operator.copy(over = together(units.subList(i + 1, end), size))
                last = units[end - 1]
                i = end
                continue
            }
            if (u.sort == Sort.FUNCTION) {
                val end = argument(units, i + 1, size)
                if (end > i + 1) {
                    out += Applied(merge(u.parts), together(units.subList(i + 1, end), size))
                    last = units[end - 1]
                    i = end
                    continue
                }
            }
            out += u.parts
            last = u
            i++
        }
        return merge(out)
    }

    private fun reachOf(units: List<Unit>, at: Int, sum: Boolean, size: Float): Int {
        var depth = 0
        var i = at + 1
        while (i < units.size) {
            val u = units[i]
            if (u.sort == Sort.OPEN) depth++
            if (u.sort == Sort.CLOSE && --depth < 0) break
            if (depth == 0) {
                if (u.sort == Sort.RELATION || u.sort == Sort.WORD || u.sort == Sort.MARK) break
                if (u.x0 - units[i - 1].x1 > size * 0.8f && i > at + 1) break
                // "... dx + ..." is over at the plus.
                if (u.c in SIGNS && i > at + 1 && (sum || (units.getOrNull(i - 2)?.c == 'd'.code && units[i - 1].sort == Sort.LETTER))) break
            }
            i++
        }
        return i
    }

    /** Where what a function is of ends: at the closing bracket, or at the first gap. */
    private fun argument(units: List<Unit>, from: Int, size: Float): Int {
        val first = units.getOrNull(from) ?: return from
        if (first.x0 - units[from - 1].x1 > size * 0.8f) return from
        if (first.sort == Sort.OPEN) {
            var depth = 0
            for (i in from until units.size) {
                if (units[i].sort == Sort.OPEN) depth++
                if (units[i].sort == Sort.CLOSE && --depth == 0) return i + 1
            }
            return from
        }
        if (first.sort == Sort.LARGE) return from + 1
        if (first.sort != Sort.LETTER || first.c == '|'.code) return from
        var i = from + 1
        while (i < units.size && units[i].sort == Sort.LETTER && units[i].c != '|'.code && units[i].x0 - units[i - 1].x1 < size * 0.1f) i++
        return i
    }

    private fun space(a: Unit, b: Unit, size: Float): Letters? {
        val gap = (b.x0 - a.x1) / size
        if (gap > 0.8f) return Letters("\u2003".repeat(gap.roundToInt().coerceIn(1, 4)), Style.UPRIGHT)
        if (a.sort == Sort.WORD || b.sort == Sort.WORD) return if (gap > 0.12f) Letters(" ", Style.WORDS) else null
        val quiet = setOf(Sort.LETTER, Sort.CLOSE, Sort.OPEN, Sort.LARGE)
        if (a.sort !in quiet || b.sort !in quiet) return null
        val least = if (a.sort == Sort.LARGE || b.sort == Sort.LARGE) 0.24f else if (b.sort == Sort.OPEN || b.sort == Sort.CLOSE) 0.22f else 0.13f
        return if (gap < least) null else Letters(if (gap < 0.21f) "\u2009" else if (gap < 0.4f) "\u2005" else "\u2002", Style.UPRIGHT)
    }

    private fun merge(parts: List<MathPart>): List<MathPart> {
        val out = ArrayList<MathPart>(parts.size)
        for (p in parts) {
            val last = out.lastOrNull()
            if (p is Letters && last is Letters && p.style == last.style) out[out.lastIndex] = Letters(last.text + p.text, p.style) else out += p
        }
        return out
    }

    private fun formulas(): List<Formula> {
        readBars()
        readWideAccents()
        readBrackets()
        return rows(boxes).map { r -> Formula(line(r), r.boxes.map { it.ink }.reduce(PRect::union), r.axis + r.size * MathSigns.AXIS, r.size, color) }
    }

    companion object {
        private const val ROOT = 0x221A
        private val DIGITS = '0'.code..'9'.code
        private val STROKES = setOf('|'.code, 0x2016, 0x2225)
        private val SIGNS = setOf('+'.code, '-'.code, 0x2212)
        private val SMALL = "acegmnopqrsuvwxyzαγεικμνοπρςστυω,.;:-=+−·".map { it.code }.toSet()
        private val BELOW = "gjpqy()[]{}|,;βγζημξρφχψ".map { it.code }.toSet()
        private val PIECES = (0x239B..0x239D).associateWith { '('.code } + (0x239E..0x23A0).associateWith { ')'.code } + (0x23A1..0x23A3).associateWith { '['.code } + (0x23A4..0x23A6).associateWith { ']'.code } +
            (0x23A7..0x23A9).associateWith { '{'.code } + (0x23AB..0x23AD).associateWith { '}'.code }

        /** The signs of a sum or integral within a line of text, with what stands above and below at their right. */
        fun operator(signs: List<SourceChar>, up: List<SourceChar>, down: List<SourceChar>): Formula? = try {
            val whole = FormulaReader(signs, emptyList()).formulas().single()
            fun part(chars: List<SourceChar>) = if (chars.isEmpty()) emptyList() else FormulaReader(chars, emptyList()).formulas().single().parts
            val sign = whole.parts.single() as Operator
            Formula(listOf(sign.copy(sub = part(down), sup = part(up))), whole.box, whole.base, signs[0].size, whole.color)
        } catch (_: Unsure) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

        /** The lines of a formula from top to bottom, or null when not all of it is understood. */
        fun read(chars: List<SourceChar>, rules: List<Rule>): List<Formula>? = try {
            if (chars.none { it.c > 32 }) null else FormulaReader(chars, rules).formulas()
        } catch (_: Unsure) {
            null
        }
    }
}
