package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.table.Ground
import az.odlaryurdu.fdp.table.FontKind
import az.odlaryurdu.fdp.table.Letters
import az.odlaryurdu.fdp.table.NumberFormats
import az.odlaryurdu.fdp.table.Pen
import az.odlaryurdu.fdp.table.Route
import az.odlaryurdu.fdp.table.Side
import az.odlaryurdu.fdp.table.Stroke
import az.odlaryurdu.fdp.table.Styles
import az.odlaryurdu.fdp.table.draw
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * The smallest thing that a line is made of.
 * @property kind w for letters without a space, s for spaces, t for a tab, i for a picture, b for the sign of a list that takes no room, and l, p or c for the end of a line, page or column
 * @property joined whether no line may end before it
 * @property shift how far it stands above the line
 */
internal class Token(
    val kind: Char, val text: String, val look: RunLook, val letters: Letters, val width: Float, val rise: Float, val depth: Float, val joined: Boolean, val link: String? = null, val piece: Piece? = null, val shift: Float = 0f,
)

/** Makes lines of the pieces of a paragraph. */
internal class Setter(val pen: Pen, private val tabs: Float, val formats: NumberFormats) {
    var page = 1
    var total = 1
    var format: String? = null

    // ---- Pieces to tokens ---------------------------------------------------------------------

    private fun letters(l: RunLook) = Letters(l.size * (if (l.raised != 0) SMALL else 1f), l.bold, l.italic, l.colour, l.font, gap = l.gap)
    private val widths = HashMap<Pair<String, Letters>, Float>()
    fun width(text: String, l: RunLook) = width(text, letters(l))
    private fun width(text: String, l: Letters): Float = widths.getOrPut(text to l) { if (widths.size > 20_000) widths.clear(); pen.width(text, l) }
    private fun depth(l: RunLook) = DEPTH.getValue(l.font) * l.size * Pen.PX
    private fun rise(l: RunLook) = l.high * l.size * Pen.PX - depth(l)

    fun tokens(p: Para): ArrayList<Token> {
        p.tokens?.let { return it }
        val out = ArrayList<Token>()
        var open = false
        fun add(kind: Char, text: String, look: RunLook, link: String?, l: Letters = letters(look), piece: Piece? = null, w: Float = width(text, l)) {
            val shift = look.lift + when (look.raised) { 1 -> look.size * Pen.PX * 0.34f; -1 -> -look.size * Pen.PX * 0.14f; else -> 0f }
            val part = if (look.raised != 0) SMALL else 1f
            out += Token(kind, text, look, l, w, rise(look) * part + shift, depth(look) * part - shift, open && kind == 'w', link, piece, shift)
            open = kind == 'w'
        }
        fun words(all: String, look: RunLook, link: String?, piece: Piece? = null) {
            val usual = letters(look)
            val tiny = usual.copy(size = usual.size * 0.8f)
            val locale = look.language?.let(Locale::forLanguageTag) ?: Locale.ROOT
            fun put(s: String) {
                if (s.isEmpty()) return
                if (look.caps) return add('w', s.uppercase(locale), look, link, piece = piece)
                if (!look.small) return add('w', s, look, link, piece = piece)
                var i = 0
                while (i < s.length) {
                    val low = s[i].isLowerCase()
                    var j = i
                    while (j < s.length && s[j].isLowerCase() == low) j++
                    val part = s.substring(i, j)
                    add('w', if (low) part.uppercase(locale) else part, look, link, if (low) tiny else usual, piece)
                    i = j
                }
            }
            val word = StringBuilder()
            var i = 0
            while (i < all.length) {
                val c = all[i]
                when {
                    c == ' ' || c == '\n' || c == '\r' -> {
                        put(word.toString()); word.clear()
                        val from = i
                        while (i + 1 < all.length && all[i + 1].let { it == ' ' || it == '\n' || it == '\r' }) i++
                        add('s', " ".repeat(min(i - from + 1, 500)), look, link)
                    }
                    c == '\t' -> { put(word.toString()); word.clear(); add('t', "", look, link, w = 0f) }
                    c == '\u00AD' || c < ' ' -> Unit
                    // Between these signs a line may end anywhere.
                    c.code in 0x2E80..0xFFEF && !c.isSurrogate() -> {
                        put(word.toString()); word.clear()
                        if (c !in CLOSING) open = false
                        put(c.toString())
                        open = false
                    }
                    else -> {
                        word.append(c)
                        if ((c == '-' || c == '–' || c == '—') && word.length > 1 && i + 1 < all.length && !all[i + 1].isDigit()) { put(word.toString()); word.clear(); open = false }
                    }
                }
                i++
            }
            put(word.toString())
        }
        p.label?.let { l ->
            if (l.side == Side.LEFT) words(l.text.replace(' ', '\u00A0'), l.look, null) else if (l.text.isNotEmpty()) add('b', l.text, l.look, null)
            open = false
            if (l.then == 't') add('t', "", l.look, null, w = 0f) else if (l.then == 's') add('s', " ", l.look, null)
        }
        var changes = false
        for (n in p.pieces.drop(p.ends.size)) when (n) {
            is Piece.Words -> words(n.text, n.look, n.link)
            is Piece.Tab -> add('t', "", n.look, n.link, w = 0f)
            is Piece.Break -> add(n.kind, "", n.look, null, w = 0f)
            is Piece.Picture -> out += Token('i', "", n.look, letters(n.look), n.width, n.height + n.look.lift, max(0f, -n.look.lift), false, n.link, n, n.look.lift).also { open = n.joins }
            is Piece.Floating -> Unit
            is Piece.Note -> if (n.note.mark.isEmpty()) add('w', "", n.look, null, piece = n) else words(n.note.mark, n.look, null, n)
            is Piece.Number -> { changes = true; words(if (n.total) WordStyles.number(total, n.format) else WordStyles.number(page, n.format ?: format), n.look, null) }
        }
        if (!changes) p.tokens = out
        return out
    }

    /** How wide the text must be at least, and how wide it would like to be. */
    fun wants(p: Para): Pair<Float, Float> {
        var least = 0f
        var most = 0f
        var word = 0f
        var line = 0f
        for (t in tokens(p)) {
            word = if (t.joined) word + t.width else if (t.kind == 'w' || t.kind == 'i') t.width else 0f
            least = max(least, word)
            if (t.kind in "lpc") line = 0f else line += if (t.kind == 't') 20f else t.width
            most = max(most, line)
        }
        val more = max(p.look.left + max(p.look.first, 0f), 0f) + max(p.look.right, 0f)
        return least + more to most + more
    }

    // ---- Lines --------------------------------------------------------------------------------

    /** @property end l, p or c for what has ended it, e for the end of the paragraph and a space when it was full */
    class Line(val from: Int, val to: Int, val end: Char, val places: FloatArray, val start: Float, val wide: Float, val room: Float, val rise: Float, val depth: Float, val height: Float, val base: Float)

    /** The line that begins with the token [from], between [left] and [right]. Words that are too long are cut in [all]. */
    fun line(p: Para, all: ArrayList<Token>, from: Int, left: Float, right: Float): Line {
        val places = ArrayList<Float>()
        var x = left
        var wide = left
        var i = from
        var end = 'e'
        var full = false
        while (i < all.size) {
            val t = all[i]
            if (t.kind == 'l' || t.kind == 'p' || t.kind == 'c') { places += x; i++; end = t.kind; break }
            if (t.kind == 's') { places += x; x += t.width; i++; continue }
            if (t.kind == 'b') { places += x - if (p.label?.side == Side.RIGHT) t.width else t.width / 2; i++; continue }
            if (t.kind == 't') {
                val to = stop(p.look, all, i, x, right)
                if (to > right + 1 && i > from && x > left) { end = ' '; break }
                places += x
                x = min(to, max(right, x))
                wide = x
                i++
                full = true
                continue
            }
            var j = i + 1
            while (j < all.size && all[j].joined) j++
            var sum = 0f
            for (k in i until j) sum += all[k].width
            if (x + sum > right + 0.1f && t.kind == 'w') {
                if (wide > left || full && i > from) { end = ' '; break }
                // A word that is wider than the whole line is cut where the line ends.
                while (i < all.size && x + all[i].width <= right + 0.1f) { places += x; x += all[i].width; i++ }
                if (i < all.size) {
                    val w = all[i]
                    var n = 0
                    while (n < w.text.length && x + width(w.text.take(n + 1), w.letters) <= right) n++
                    if (n > 0 && n < w.text.length && w.text[n].isLowSurrogate()) n--
                    if (n == 0 && i == from) n = if (w.text.length > 1 && w.text[1].isLowSurrogate()) 2 else 1
                    if (n in 1 until w.text.length) {
                        fun part(s: String, joined: Boolean) = Token('w', s, w.look, w.letters, width(s, w.letters), w.rise, w.depth, joined, w.link, w.piece.takeIf { joined }, w.shift)
                        all[i] = part(w.text.take(n), w.joined)
                        all.add(i + 1, part(w.text.drop(n), true))
                    }
                    if (n > 0) { places += x; x += all[i].width; i++ }
                }
                wide = x
                end = if (i < all.size) ' ' else 'e'
                break
            }
            if (t.kind == 'i' && wide > left && x + sum > right + 0.1f) { end = ' '; break }
            for (k in i until j) { places += x; x += if (all[k].kind == 'i') min(all[k].width, max(right - x, 1f)).let { w -> if (all[k].width == Float.MAX_VALUE) w else all[k].width } else all[k].width }
            wide = x
            i = j
        }
        var rise = 0f
        var depth = 0f
        for (k in from until i) { val t = all[k]; if (t.kind != 's' || t.look.raised == 0) { rise = max(rise, t.rise); depth = max(depth, t.depth) } }
        if (end == 'e' && all.getOrNull(i - 1)?.kind != 'i' || rise + depth == 0f) { rise = max(rise, rise(p.mark)); depth = max(depth, depth(p.mark)) }
        val own = rise + depth
        val height = when (p.look.rule) { LineRule.TIMES -> own * p.look.line; LineRule.EXACT -> max(p.look.line, 1f); LineRule.LEAST -> max(own, p.look.line) }
        val base = when (p.look.rule) { LineRule.TIMES -> if (height < own) height - depth else rise; LineRule.EXACT -> height * 0.8f; LineRule.LEAST -> height - depth }
        return Line(from, i, end, places.toFloatArray(), left, wide, right, rise, depth, height, base)
    }

    /** Where the text goes on after the tab at [at], when it comes from [x]. */
    private fun stop(p: ParaLook, all: List<Token>, at: Int, x: Float, right: Float): Float {
        val next = place(p, x) ?: return x + 1
        if (next.kind == 'l') return next.at
        var w = 0f
        var whole = 0f
        for (k in at + 1 until all.size) {
            val t = all[k]
            if (t.kind == 't' || t.kind in "lpc") break
            if (next.kind == 'd') t.text.indexOfAny(charArrayOf('.', ',')).let { if (it >= 0) { w = whole + width(t.text.take(it), t.letters); return max(x, next.at - w) } }
            whole += t.width
            if (t.kind != 's') w = whole
        }
        // What does not fit before the place still ends within the line.
        return max(x, min(next.at, max(right, x)) - if (next.kind == 'c') w / 2 else w)
    }

    private fun place(p: ParaLook, x: Float): TabStop? {
        val own = p.tabs.firstOrNull { it.at > x + 0.5f }
        if (p.first < 0 && p.left > x + 0.5f && (own == null || own.at > p.left)) return TabStop(p.left, 'l')
        return own ?: TabStop(((x + 0.5f) / tabs).toInt() * tabs + tabs, 'l')
    }

    /** The line as something to put on a page. */
    fun strip(p: Para, all: List<Token>, l: Line, names: List<Name>): Strip {
        val marks = ArrayList<Mark>()
        val ways = ArrayList<Way>()
        val notes = ArrayList<Footnote>()
        val free = l.room - l.wide
        var spread = 0f
        var from = l.from
        if (p.look.spread && l.end == ' ' && free > 0) {
            for (k in l.from until l.to) if (all[k].kind == 't') from = k + 1
            var last = l.to - 1
            while (last > from && all[last].kind == 's') last--
            var count = 0
            for (k in from..last) if (all[k].kind == 's') count += all[k].text.length
            if (count > 0) spread = free / count
        }
        val move = when (p.look.side) { Side.CENTRE -> free / 2; Side.RIGHT -> free; else -> 0f }
        val xs = FloatArray(l.to - l.from + 1)
        var more = move
        for (k in l.from until l.to) { xs[k - l.from] = l.places[k - l.from] + more; if (spread > 0 && k >= from && all[k].kind == 's') more += spread * all[k].text.length }
        xs[l.to - l.from] = l.wide + more
        // Spaces at the end are not seen, not even with a line below them.
        var to = l.to
        while (to > l.from && all[to - 1].kind == 's' && l.end != 'e') to--
        fun endOf(k: Int) = if (k + 1 < l.to && all[k].kind != 'i') xs[k + 1 - l.from] else xs[k - l.from] + if (all[k].kind == 'i') min(all[k].width, l.room - l.places[k - l.from]).let { w -> if (all[k].width == Float.MAX_VALUE) w else all[k].width } else all[k].width

        fun together(what: (Token) -> Any?, each: (Any, Token, Float, Float) -> Unit) {
            var k = l.from
            while (k < to) {
                val v = what(all[k])
                var j = k + 1
                if (v != null) { while (j < to && what(all[j]) == v) j++; each(v, all[k], xs[k - l.from], endOf(j - 1)) }
                k = j
            }
        }
        together({ it.look.ground }) { c, _, a, b -> marks += block(a, l.base - l.rise, b, l.base + l.depth, c as Int) }
        var k = l.from
        while (k < to) {
            val t = all[k]
            val x = xs[k - l.from]
            (t.piece as? Piece.Note)?.let { notes += it.note }
            when (t.kind) {
                'w', 'b' -> {
                    // Words that stand as they were measured are written at once.
                    val s = StringBuilder(t.text)
                    var j = k + 1
                    if (t.kind == 'w') while (j < to && all[j].let { (it.kind == 'w' || it.kind == 's' && spread == 0f) && it.letters == t.letters && it.shift == t.shift && it.piece == null }) s.append(all[j++].text)
                    if (spread > 0 && j < to && all[j].kind == 's' && all[j].letters == t.letters) s.append(' ')
                    val text = s.toString()
                    if (text.isNotBlank()) marks += Mark { pen, dx, dy -> pen.write(text, dx + x, dy + l.base - t.shift, t.letters) }
                    k = j - 1
                }
                'i' -> {
                    val pic = t.piece as Piece.Picture
                    val w = endOf(k) - x
                    marks += Mark { pen, dx, dy -> pen.at(dx + x, dy + l.base - t.shift - pic.height, w, pic.height) { pic.parts.draw(pen, w, pic.height, formats) } }
                }
                't' -> place(p.look, l.places[k - l.from])?.leader?.let { c ->
                    val one = width(c.toString(), t.letters)
                    val end = endOf(k)
                    val count = if (one > 0) ((end - x - one) / one).toInt() else 0
                    if (count in 1..2000) marks += Mark { pen, dx, dy -> pen.write(c.toString().repeat(count), dx + end - one / 2 - count * one, dy + l.base, t.letters) }
                }
            }
            k++
        }
        fun lined(t: Token) = t.kind != 'i' && t.kind != 'b'
        together({ t -> if (t.look.underline && lined(t)) t.look.colour ?: Styles.BLACK else null }) { c, t, a, b -> marks += rule(a, l.base + t.look.size * Pen.PX * 0.12f - min(t.shift, 0f), b, t.look.size * Pen.PX * (if (t.look.bold) 0.09f else 0.055f), c as Int) }
        together({ t -> if (t.look.strike && lined(t)) t.look.colour ?: Styles.BLACK else null }) { c, t, a, b -> marks += rule(a, l.base - t.shift - t.letters.size * Pen.PX * 0.27f, b, t.letters.size * Pen.PX * 0.055f, c as Int) }
        together({ it.link }) { to, _, a, b -> ways += Way(a, l.base - l.rise, b, l.base + l.depth, to as String) }
        return Strip(l.height, marks, notes.distinct(), ways, names)
    }

    companion object {
        /** What is left of letters that stand high or low. */
        private const val SMALL = 0.65f
        /** How deep letters go under the line, in parts of their size. */
        private val DEPTH = mapOf(FontKind.SANS to 0.269f, FontKind.SERIF to 0.216f, FontKind.MONO to 0.3f, FontKind.ARIAL to 0.212f, FontKind.CAMBRIA to 0.222f, FontKind.MATH to 0.238f)
        private const val CLOSING = "、。，．）」』】》〉！？：；・ー々’”"

        fun block(l: Float, t: Float, r: Float, b: Float, colour: Int) = Mark { pen, x, y -> pen.draw(Route().rect(x + l, y + t, x + r, y + b), Ground(colour), null) }
        private fun rule(l: Float, y: Float, r: Float, high: Float, colour: Int) = block(l, y - high / 2, r, y + high / 2, colour)

        /** A line around something, which may be two thin ones. */
        fun edge(b: Border, x1: Float, y1: Float, x2: Float, y2: Float) = Mark { pen, x, y ->
            val s = b.line
            if (!b.double) pen.draw(Route().move(x + x1, y + y1).line(x + x2, y + y2), null, s) else {
                val d = max(s.width, 0.8f)
                val (dx, dy) = if (y1 == y2) 0f to d else d to 0f
                val thin = Stroke(s.colour, s.width * 0.8f)
                for (q in listOf(-1, 1)) pen.draw(Route().move(x + x1 + dx * q, y + y1 + dy * q).line(x + x2 + dx * q, y + y2 + dy * q), null, thin)
            }
        }
    }
}
