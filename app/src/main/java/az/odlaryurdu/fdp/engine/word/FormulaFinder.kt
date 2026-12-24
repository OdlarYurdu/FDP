package az.odlaryurdu.fdp.engine.word

import az.odlaryurdu.fdp.engine.PRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A formula that stands in lines of its own, with the numbers printed beside them. */
internal class FormulaItem(override val box: PRect, val lines: List<Pair<Formula, Segment?>>) : Item

/** Tells formulas apart from running text, and takes accents to the letters they belong to. */
internal object FormulaFinder {

    /** Formulas print an accent as a sign of its own over the letter. Here it becomes a part of the letter. */
    fun joinAccents(lines: List<List<SourceChar>>): List<List<SourceChar>> {
        fun isAccent(c: SourceChar) = MathSigns.accent(c.c) != 0 && (c.c > 127 || c.math)
        if (lines.none { l -> l.any(::isAccent) }) return lines
        val letters by lazy { lines.flatten().filter { Character.isLetterOrDigit(it.c) } }
        return lines.map { line ->
            if (line.none(::isAccent)) return@map line
            val marks = HashMap<SourceChar, SourceChar>()
            val used = HashSet<SourceChar>()
            line.forEachIndexed { i, a ->
                if (!isAccent(a)) return@forEachIndexed
                val near = (max(0, i - 3)..min(line.lastIndex, i + 3)).map { line[it] }.filter { it !== a && Character.isLetterOrDigit(it.c) && it !in marks }
                val under = near.filter { over(a, it) }
                val own = under.minByOrNull { abs(center(it) - center(a)) } ?: return@forEachIndexed
                // A hat over several letters is no matter of a single one.
                val wide = a.ink != null && own.ink != null && a.ink.width > own.ink.width * 1.35f && letters.count { it.ink != null && it.ink.centerX in a.ink.x0..a.ink.x1 && over(a, it, wide = true) } > 1
                if (wide) return@forEachIndexed
                marks[own] = a
                used += a
            }
            line.mapNotNull { c -> if (c in used) null else marks[c]?.let { c.marked(MathSigns.accent(it.c), it.ink) } ?: c }
        }
    }

    /**
     * Cuts printed lines where signs of the same size go on at another height, as at a fraction, and puts spaces
     * where there is only a gap between a sign and a word.
     */
    fun tidy(lines: List<List<SourceChar>>): List<List<SourceChar>> = lines.flatMap { line ->
        if (line.none { it.math || it.mark != 0 }) return@flatMap listOf(line)
        val result = arrayListOf(ArrayList<SourceChar>())
        var last: SourceChar? = null
        for (c in line) {
            val before = last
            if (c.c > 32 && before != null) {
                val size = min(c.size, before.size)
                if (size > max(c.size, before.size) * 0.85f && abs(c.base - before.base) > size * 0.45f) result += ArrayList<SourceChar>()
                else if (result.last().last() === before && (Character.isLetterOrDigit(c.c) && Character.isLetterOrDigit(before.c)) && (c.math || c.mark != 0) != (before.math || before.mark != 0) && c.x0 - before.x1 > size * 0.2f && abs(c.base - before.base) < size * 0.02f)
                    result.last() += SourceChar(32, before.x1, c.x0, before.base, before.size, before.look)
            }
            result.last() += c
            if (c.c > 32) last = c
        }
        result
    }

    private fun center(c: SourceChar) = c.ink?.centerX ?: c.centerX

    private fun over(accent: SourceChar, letter: SourceChar, wide: Boolean = false): Boolean {
        if (abs(accent.size - letter.size) > letter.size * 0.25f) return false
        val a = accent.ink
        val l = letter.ink
        if (a == null || l == null) return abs(accent.base - letter.base) < letter.size * 0.75f && min(accent.x1, letter.x1) - max(accent.x0, letter.x0) > min(accent.x1 - accent.x0, letter.x1 - letter.x0) * 0.6f
        return (wide || abs(a.centerX - l.centerX) < max(l.width * 0.5f, letter.size * 0.2f)) && a.centerY < l.y0 + l.height * 0.35f && a.y1 > l.y0 - letter.size * 0.4f
    }

    /** How much of [s] is prose, and how many of its signs only occur in formulas. */
    private class Content(s: List<SourceChar>) {
        val signs = s.count { it.c > 32 }
        val prose: Int
        val proof = s.count { it.math && it.c > 32 || it.mark != 0 || it.c in 0x391..0x3F5 || it.c in 0x2190..0x22FF }
        val relations = s.count { MathSigns.isRelation(it.c) && it.c != ':'.code }
        val digits = s.count { it.c in '0'.code..'9'.code || it.c == '.'.code }

        init {
            var count = 0
            var names = 0
            var word = ArrayList<SourceChar>()
            fun flush(next: Int = 0) {
                val text = buildString { word.forEach { appendCodePoint(it.c) } }
                val slanted = word.firstOrNull()?.look?.italic == true
                if (word.size > (if (slanted) 2 else 1) && text !in MathSigns.FUNCTIONS && (!slanted || !DIFFERENTIALS.matches(text) && (word.all { Character.isLowerCase(it.c) } || word.size > 4))) { count += word.size; if (next == '('.code) names += word.size }
                word = ArrayList()
            }
            for (c in s) {
                val last = word.lastOrNull()
                if (!Character.isLetter(c.c) || c.math || c.mark != 0 || c.c in 0x391..0x3F5) { flush(c.c); continue }
                if (last != null && (c.x0 - last.x1 > c.size * 0.12f || abs(c.base - last.base) > c.size * 0.05f || c.look != last.look)) flush()
                word += c
            }
            flush()
            // Formulas have functions with long names of their own.
            prose = if (proof > 1 && relations > 0) count - names else count
        }
        val isProse get() = prose >= 12 || prose > signs * 0.34f
    }

    /** Something a formula can be made of. */
    private class Part(val chars: List<SourceChar>, val box: PRect, val size: Float, val segment: Segment?) {
        val content = Content(chars)
        var group = this
        fun root(): Part { var r = this; while (r.group !== r) r = r.group; return r }
    }

    private fun ink(c: SourceChar) = c.ink ?: PRect(c.x0, c.base - c.size * 0.65f, c.x1, c.base + c.size * 0.1f)
    private fun ink(all: List<SourceChar>) = all.filter { it.c > 32 }.map(::ink).reduce(PRect::union)

    private fun isTall(c: SourceChar) = c.math && (c.c in 0x239B..0x23AD || c.ink != null && c.ink.height > c.size * 1.3f || c.c == 0x221A || MathSigns.isOperator(c.c))

    /** What was found: the formulas, those that are better shown as a picture, and the rest of the page. */
    class Found(val items: List<FormulaItem>, val pictures: List<PRect>, val rest: List<List<SourceChar>>)

    /** Finds the formulas that stand in lines of their own. [segments] puts printed lines together. */
    fun displays(lines: List<List<SourceChar>>, rules: Rules.Found, grids: List<PRect>, drawings: List<PRect>, segments: (List<List<SourceChar>>) -> List<Segment>): Found {
        val none = Found(emptyList(), emptyList(), lines)
        if (lines.sumOf { l -> l.count { it.math || it.mark != 0 } } < 2) return none
        val tall = lines.flatten().filter(::isTall).toSet()
        val usual = segments(lines.map { l -> l.filter { it !in tall } }.filter { l -> l.any { it.c > 32 } })
        val (prose, free) = usual.map { Part(it.chars, ink(it.chars), it.size, it) }.partition { it.content.isProse }
        val parts = free + tall.map { Part(listOf(it), ink(it), it.size, null) }
        if (parts.isEmpty()) return none

        // Where the columns of the text begin.
        val columns = prose.filter { it.content.signs > 15 }.groupBy { (it.box.x0 / 3).toInt() }.values.filter { it.size > 3 }.map { c -> c.minOf { it.box.x0 } }.let { all -> all.filter { it > all.min() + 90 } }
        fun divided(from: Float, to: Float) = columns.any { it > from - 2 && it < to + 2 }
        fun join(a: Part, b: Part) { val x = a.root(); val y = b.root(); if (x !== y) x.group = y }
        val sorted = parts.sortedBy { it.box.y0 }
        for (i in sorted.indices) for (k in i + 1 until sorted.size) {
            val a = sorted[i]
            val b = sorted[k]
            val size = max(a.size, b.size)
            if (b.box.y0 - a.box.y1 > size * 0.4f && b.box.y0 > a.box.y1) { if (b.box.y0 - a.box.y1 > 30f) break else continue }
            val across = max(a.box.x0, b.box.x0) - min(a.box.x1, b.box.x1)
            val down = max(a.box.y0, b.box.y0) - min(a.box.y1, b.box.y1)
            if (down < -min(a.box.height, b.box.height) * 0.25f && across < size * APART && !divided(min(a.box.x1, b.box.x1), max(a.box.x0, b.box.x0)) || across < 0 && down < size * 0.3f) if (!isNumber(a) && !isNumber(b)) join(a, b)
        }
        val bars = ArrayList<Pair<Rule, List<Part>>>()
        for (r in rules.single.filter { it.length in 2.5f..450f && it.thick < 1.6f }) {
            fun side(below: Boolean) = parts.filter { p -> p.box.centerX in r.from - 2..r.to + 2 && p.box.x1 < r.to + p.size && p.box.x0 > r.from - p.size && (if (below) p.box.y0 - r.at else r.at - p.box.y1) in -p.size * 0.4f..p.size * 0.75f }
            // What stands beside a tall sign can be far from the line.
            fun whole(side: List<Part>, below: Boolean): List<Part> {
                val tall = side.filter { it.segment == null }
                if (tall.isEmpty()) return side
                val y0 = tall.minOf { it.box.y0 }
                val y1 = tall.maxOf { it.box.y1 }
                return side + parts.filter { p -> p !in side && !isNumber(p) && p.box.x0 > r.from - p.size * 0.5f && p.box.x1 < r.to + p.size * 0.5f && p.box.centerY in y0..y1 && (p.box.centerY > r.at) == below }
            }
            val sides = listOf(whole(side(true), true), whole(side(false), false))
            // A line of a table is longer than what stands at it, or the words there are far apart.
            val fits = sides.any { s ->
                val row = s.sortedBy { it.box.x0 }
                row.isNotEmpty() && row.last().box.x1 - row[0].box.x0 > r.length * 0.72f - 3 && row.zipWithNext().all { (a, b) -> b.box.x0 - a.box.x1 < b.size * 1.3f }
            }
            val root = parts.firstOrNull { p -> p.chars.any { it.c == 0x221A && abs(ink(it).x1 - r.from) < it.size * 0.25f && abs(ink(it).y0 - r.at) < it.size * 0.25f } }
            // Bars within a part need nothing to join.
            val within = parts.filter { r.at in it.box.y0 - 1..it.box.y1 + 1 && r.from > it.box.x0 - it.size * 0.3f && r.to < it.box.x1 + it.size * 0.3f }
            // What stands at the ends of a fraction goes on with it.
            val beside = if (fits) parts.filter { p -> (r.at in p.box.y0 - p.size * 0.1f..p.box.y1 + p.size * 0.1f || p.segment != null && abs(p.segment.base - p.size * MathSigns.AXIS - r.at) < p.size * 0.15f) && (p.box.x0 - r.to in -1f..p.size * APART && !divided(r.to, p.box.x0) || r.from - p.box.x1 in -1f..p.size * APART && !divided(p.box.x1, r.from)) && !isNumber(p) } else emptyList()
            val own = beside + (if (fits) sides.flatten() else emptyList()) + listOfNotNull(root) + within
            if (own.isEmpty()) continue
            own.forEach { join(own[0], it) }
            bars += r to own
        }

        val items = ArrayList<FormulaItem>()
        val pictures = ArrayList<PRect>()
        val taken = HashSet<SourceChar>()
        for (group in parts.groupBy { it.root() }.values) {
            val all = group.flatMap { it.chars }.filter { it.c > 32 }
            val content = Content(group.flatMap { it.chars })
            val own = bars.filter { it.second[0].root() === group[0].root() }.map { it.first }
            val box = own.fold(ink(all)) { b, r -> b.union(PRect(r.from, r.at, r.to, r.at)) }
            val size = group.maxOf { it.size }
            val large = own.isNotEmpty() || group.any { it.segment == null }
            if (content.proof < 2 || content.relations == 0 && !large) continue
            if (content.prose > content.signs * 0.5f || content.digits > content.signs * 0.6f && !large) continue
            if (grids.any { it.intersects(box) } || drawings.any { it.contains(az.odlaryurdu.fdp.engine.PPoint(box.centerX, box.centerY)) }) continue
            if (inTable(box, rules, own)) continue
            // Signs in the middle of running text stay in it.
            val beside = prose.any { p ->
                val level = p.segment!!.base - p.size * MathSigns.AXIS
                level in box.y0..box.y1 && p.box.x0 < box.x1 + size * 1.6f && p.box.x1 > box.x0 - size * 1.6f
            }
            if (beside || !large && goesOn(box, size, prose)) continue
            val rows = FormulaReader.read(all, own)
            val lone = parts.filter { it.root() !== group[0].root() && isNumber(it) && it.segment!!.base in box.y0..box.y1 + size * 0.3f && it.box.x0 > box.x1 || it.root() !== group[0].root() && isNumber(it) && it.segment!!.base in box.y0..box.y1 + size * 0.3f && it.box.x1 < box.x0 }
            // Two columns of text can have formulas side by side, each with its number.
            val numbers = lone.filter { n -> parts.none { o -> o.root() !== group[0].root() && o !== n && o.content.signs > 2 && o.box.y0 < n.box.y1 && o.box.y1 > n.box.y0 && o.box.centerX in min(n.box.x0, box.x1)..max(n.box.x1, box.x0) } && prose.none { o -> o.box.y0 < n.box.y1 && o.box.y1 > n.box.y0 && o.box.centerX in min(n.box.centerX, box.centerX)..max(n.box.centerX, box.centerX) } }
            val whole = numbers.fold(box) { b, n -> b.union(n.box) }
            if (rows == null) {
                if (!large) continue
                pictures += whole
                continue
            }
            val left = numbers.toMutableList()
            items += FormulaItem(whole, rows.map { f ->
                val n = left.filter { it.segment!!.base in f.box.y0 - 2..f.box.y1 + size * 0.3f || rows.size == 1 }.minByOrNull { abs(it.segment!!.base - f.base) }
                left -= setOfNotNull(n)
                f to n?.segment
            })
            taken += all
            numbers.forEach { taken += it.chars }
        }
        if (taken.isEmpty() && pictures.isEmpty()) return none
        // The spaces that stood between the signs go with them.
        val rest = lines.map { l -> if (l.none { it in taken }) l else l.filterIndexed { i, c -> c !in taken && (c.c > 32 || l.getOrNull(i - 1)?.let { it in taken } != true) } }.filter { l -> l.any { it.c > 32 } }
        return Found(items, pictures, rest)
    }

    private fun isNumber(p: Part) = p.segment != null && NUMBER.matches(p.segment.text.trim())

    /** The last line of a paragraph can be nothing but signs. It begins where the line above does and is not set apart. */
    private fun goesOn(box: PRect, size: Float, prose: List<Part>) = prose.any { p -> abs(p.box.x0 - box.x0) < size * 0.25f && p.box.y1 < box.y1 && box.y0 - p.box.y1 < size * 0.75f }

    /** Between the long lines of a table, signs are the content of cells. */
    private fun inTable(box: PRect, rules: Rules.Found, own: List<Rule>): Boolean {
        val long = rules.horizontal.filter { r -> r.length > 90f && r.length > box.width * 0.9f && r.from < box.centerX && r.to > box.centerX && own.none { abs(it.at - r.at) < 1f } }
        return long.any { a -> a.at < box.y0 && long.any { b -> b.at > box.y1 && abs(a.from - b.from) < 3 && abs(a.to - b.to) < 3 && b.at - a.at < 400f } }
    }

    /** Formulas in one line can have this much room between them, in letters. */
    private const val APART = 2.8f
    /** Such as dx dy. */
    private val DIFFERENTIALS = Regex("""^\p{L}?(d\p{L})+$""")
    private val NUMBER = Regex("""^[(\[]\s?[A-Z]?\.?\d+([.–-]\d+)*\s?[a-z]?'?\s?[)\]]$""")
}
