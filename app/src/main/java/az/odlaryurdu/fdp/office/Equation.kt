package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.FontKind
import az.odlaryurdu.fdp.table.Ground
import az.odlaryurdu.fdp.table.Letters
import az.odlaryurdu.fdp.table.Pen
import az.odlaryurdu.fdp.table.Route
import az.odlaryurdu.fdp.table.Side
import az.odlaryurdu.fdp.table.Stroke
import az.odlaryurdu.fdp.table.Styles
import az.odlaryurdu.fdp.table.XmlScanner.Node
import kotlin.math.max
import kotlin.math.min

/**
 * Sets the equations of Word and PowerPoint. The measures are those of the mathematical font that comes with the app.
 * @param width how wide words are
 * @param look how the letters of a run look, by its node
 */
internal class Equation(private val width: (String, Letters) -> Float, private val look: (Node) -> RunLook) {
    private enum class Kind { USUAL, NAME, BINARY, RELATION, OPEN, CLOSE, COMMA }

    /** Something with its place on the line that the letters stand on. */
    private class Box(val width: Float, val rise: Float, val depth: Float, val kind: Kind = Kind.USUAL, val slant: Float = 0f, val draw: (Pen, Float, Float) -> Unit)

    /** @property size of the letters in points
     *  @property wide whether there is room for large signs with what belongs above and below them
     *  @property level how often something has been made smaller */
    private class Style(val size: Float, val colour: Int, val wide: Boolean, val level: Int = 0) {
        val em = size * Pen.PX
        /** The middle of signs like + and of the line in a fraction. */
        val axis = em * 0.258f
        val thin = em * 0.055f
        val letters = Letters(size, colour = colour, font = FontKind.MATH)
        fun script() = Style(size * if (level == 0) 0.7f else if (level == 1) 0.78f else 1f, colour, false, level + 1)
        fun narrow() = if (wide) Style(size, colour, false, level) else this
        fun sized(k: Float) = letters.copy(size = size * k)
    }

    /** Those of an "oMathPara", each of which has a line for itself. */
    fun lines(of: Node, to: MutableList<Piece>) {
        for (m in of.all("oMath")) {
            val all = pieces(m, wide = true).ifEmpty { continue }
            if (to.isNotEmpty() && to.last() !is Piece.Break) to += Piece.Break('l', all[0].look)
            to += all
        }
    }

    /** @param wide whether the equation has a line for itself
     *  @return its pieces, between which a line may end */
    fun pieces(of: Node, wide: Boolean): List<Piece> {
        val first = of.find("r")?.let(look) ?: look(of)
        val style = Style(first.size, first.colour ?: Styles.BLACK, wide)
        val all = atoms(of.children, style)
        val gaps = gaps(all, style)
        val out = ArrayList<Piece>()
        var from = 0
        for (i in 1..all.size) {
            if (i < all.size && all[i].kind != Kind.RELATION && all[i].kind != Kind.BINARY) continue
            val b = join(all.subList(from, i), gaps.copyOfRange(from, i))
            from = i
            if (b.width <= 0 || b.rise + b.depth <= 0) continue
            val room = if (wide) style.em * 0.12f else 0f
            out += Piece.Picture(listOf(Drawing.Part(Drawing.Inlay { pen, _, _ -> b.draw(pen, 0f, b.rise + room) })), b.width, b.rise + b.depth + room * 2, first.copy(lift = -b.depth - room, raised = 0, underline = false, strike = false), joins = i == all.size)
        }
        return out
    }

    // ---- Lines --------------------------------------------------------------------------------

    private fun line(nodes: List<Node>, s: Style): Box = atoms(nodes, s).let { join(it, gaps(it, s)) }
    private fun line(n: Node?, s: Style) = line(n?.children.orEmpty(), s)

    private fun join(all: List<Box>, gaps: FloatArray): Box {
        if (all.size == 1 && gaps[0] == 0f) return all[0]
        val at = FloatArray(all.size)
        var x = 0f
        for ((i, b) in all.withIndex()) { x += gaps[i]; at[i] = x; x += b.width }
        return Box(x, all.maxOfOrNull { it.rise } ?: 0f, all.maxOfOrNull { it.depth } ?: 0f, slant = all.lastOrNull()?.slant ?: 0f) { pen, px, y -> for ((i, b) in all.withIndex()) b.draw(pen, px + at[i], y) }
    }

    /** The room before each of them. */
    private fun gaps(all: List<Box>, s: Style): FloatArray {
        val out = FloatArray(all.size)
        for (i in 1 until all.size) {
            val a = all[i - 1].kind
            val b = all[i].kind
            // A sign that has nothing before it belongs to what follows, as in -1.
            fun binary(k: Int) = all[k].kind == Kind.BINARY && k > 0 && all[k - 1].kind.let { it == Kind.USUAL || it == Kind.CLOSE || it == Kind.NAME } && k + 1 < all.size
            out[i] = s.em * when {
                s.level > 0 -> if (a == Kind.NAME && b == Kind.USUAL) 0.17f else 0f
                a == Kind.RELATION && b == Kind.RELATION -> 0f
                a == Kind.RELATION || b == Kind.RELATION -> 0.28f
                binary(i - 1) || binary(i) -> 0.22f
                a == Kind.COMMA -> 0.17f
                a == Kind.NAME && b != Kind.OPEN && b != Kind.CLOSE || b == Kind.NAME && (a == Kind.USUAL || a == Kind.CLOSE) -> 0.17f
                else -> 0f
            }
        }
        return out
    }

    private var deep = 0

    private fun atoms(nodes: List<Node>, s: Style): List<Box> {
        if (++deep > DEEPEST) throw NotSimpleException("equation")
        val out = ArrayList<Box>()
        for (n in nodes) when (n.name) {
            "r" -> run(n, s, out)
            "f" -> out += fraction(n, s)
            "sSup", "sSub", "sSubSup" -> out += scripts(line(n.child("e"), s), n.child("sup"), n.child("sub"), s)
            "sPre" -> out += before(n, s)
            "rad" -> out += root(n, s)
            "nary" -> { out += sign(n, s); out += atoms(n.child("e")?.children.orEmpty(), s) }
            "d" -> out += fenced(n, s)
            "func" -> { out += line(n.child("fName"), s).let { Box(it.width, it.rise, it.depth, Kind.NAME, it.slant, it.draw) }; out += line(n.child("e"), s) }
            "limLow" -> out += limits(line(n.child("e"), s), null, n.child("lim"), s)
            "limUpp" -> out += limits(line(n.child("e"), s), n.child("lim"), null, s)
            "acc" -> out += accent(n, s)
            "bar" -> out += line(n.child("e"), s).let { b -> if (n.child("barPr")?.value("pos") == "top") over(b, s) else under(b, s) }
            "groupChr" -> out += grouped(n, s)
            "borderBox" -> out += framed(n, s)
            "box" -> out += line(n.child("e"), s)
            "phant" -> out += line(n.child("e"), s).let { b -> if (n.child("phantPr")?.yes("show") == false) Box(b.width, b.rise, b.depth) { _, _, _ -> } else b }
            "m" -> out += matrix(n, s)
            "eqArr" -> out += lines(n, s)
            "oMath", "ins", "moveTo", "sdt", "sdtContent", "smartTag", "customXml" -> out += atoms(n.children, s)
        }
        deep--
        return out
    }

    // ---- Letters ------------------------------------------------------------------------------

    private fun text(t: String, l: Letters, kind: Kind = Kind.USUAL, slant: Float = 0f, seen: String = t): Box {
        val em = l.size * Pen.PX
        var rise = 0f
        var depth = 0f
        for (c in seen) {
            if (c == ' ') continue
            rise = max(rise, if (c in LOW) 0.48f else if (c in SIGNS) 0.56f else 0.71f)
            depth = max(depth, if (c in DEEP) 0.225f else if (c in SIGNS) 0.04f else 0.01f)
        }
        return Box(width(t, l), rise * em, depth * em, kind, slant * em) { pen, x, y -> pen.write(t, x, y, l) }
    }

    private fun run(n: Node, s: Style, out: MutableList<Box>) {
        val text = n.all("t").joinToString("") { it.text }.take(MOST).ifEmpty { return }
        val says = n.all("rPr")
        fun says(name: String) = says.firstNotNullOfOrNull { it.child(name) }
        val own = look(n)
        if (own.hidden) return
        val l = s.letters.copy(colour = own.colour ?: s.colour)
        if (says("nor") != null) { out += text(text, l.copy(bold = own.bold, italic = own.italic, font = if (own.font == FontKind.SANS) FontKind.SANS else FontKind.SERIF)); return }
        val sty = says("sty")?.get("val") ?: "i"
        val script = says("scr")?.get("val")
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val kind = kindOf(c)
            when {
                // Where parts of an equation stand in line is said elsewhere.
                c == '&' || c == '\n' || c == '\r' -> i++
                kind != Kind.USUAL -> { out += text(when (c) { '-' -> "−"; '*' -> "∗"; else -> "$c" }, l, kind); i++ }
                else -> {
                    val from = i
                    while (i < text.length && text[i].let { it != '&' && it != '\n' && it != '\r' && kindOf(it) == Kind.USUAL }) i++
                    val part = text.substring(from, i)
                    val italic = sty == "i" || sty == "bi"
                    out += text(alphabet(part, italic, sty == "b" || sty == "bi", script), l, slant = if (italic && part.last() in SLANTED) 0.09f else 0f, seen = part)
                }
            }
        }
    }

    private fun kindOf(c: Char) = when (c) {
        in RELATIONS, in '←'..'⇿', in '≁'..'⊋', in '⟵'..'⟿' -> Kind.RELATION
        in BINARIES -> Kind.BINARY
        '(', '[', '{', '⟨', '⌈', '⌊' -> Kind.OPEN
        ')', ']', '}', '⟩', '⌉', '⌋' -> Kind.CLOSE
        ',', ';' -> Kind.COMMA
        else -> Kind.USUAL
    }

    /** Letters of the alphabets that Unicode has for mathematics. */
    private fun alphabet(t: String, italic: Boolean, bold: Boolean, script: String?): String {
        val out = StringBuilder(t.length * 2)
        for (c in t) {
            val old = when (script) { "double-struck" -> OLD_DOUBLE; "script" -> if (bold) null else OLD_SCRIPT; "fraktur" -> if (bold) null else OLD_FRAKTUR; else -> null }?.let { o -> o.indexOf(c).let { if (it >= 0 && it % 2 == 0) o[it + 1] else null } }
            if (old != null) { out.append(old); continue }
            val latin = when (script) {
                "double-struck" -> 0x1D538
                "script" -> if (bold) 0x1D4D0 else 0x1D49C
                "fraktur" -> if (bold) 0x1D56C else 0x1D504
                "sans-serif" -> if (bold && italic) 0x1D63C else if (bold) 0x1D5D4 else if (italic) 0x1D608 else 0x1D5A0
                "monospace" -> 0x1D670
                else -> if (bold && italic) 0x1D468 else if (bold) 0x1D400 else if (italic) 0x1D434 else 0
            }
            val greek = if (bold && italic) 0x1D71C else if (bold) 0x1D6A8 else if (italic) 0x1D6E2 else 0
            val code = when {
                c == 'h' && latin == 0x1D434 -> 0x210E
                c in 'A'..'Z' && latin != 0 -> latin + (c - 'A')
                c in 'a'..'z' && latin != 0 -> latin + 26 + (c - 'a')
                c in '0'..'9' && script == "double-struck" -> 0x1D7D8 + (c - '0')
                c in '0'..'9' && bold -> 0x1D7CE + (c - '0')
                greek == 0 -> c.code
                c in 'Α'..'Ω' && c.code != 0x3A2 -> greek + (c - 'Α')
                c in 'α'..'ω' -> greek + 26 + (c - 'α')
                else -> MORE_GREEK.indexOf(c).let { if (it < 0) c.code else greek + 51 + it }
            }
            out.appendCodePoint(code)
        }
        return out.toString()
    }

    // ---- What is built of others --------------------------------------------------------------

    private fun stroke(s: Style, width: Float = s.thin) = Stroke(s.colour, width)
    private fun Pen.rule(x1: Float, x2: Float, y: Float, s: Style) = draw(Route().rect(x1, y - s.thin / 2, x2, y + s.thin / 2), Ground(s.colour), null)

    private fun fraction(n: Node, s: Style): Box {
        val type = n.child("fPr")?.value("type")
        if (type == "lin" || type == "skw") {
            val small = if (type == "skw") s.script() else s
            val a = line(n.child("num"), small)
            val b = line(n.child("den"), small)
            val up = if (type == "skw") s.em * 0.3f else 0f
            val slash = text("/", s.letters)
            return Box(a.width + slash.width + b.width, max(max(a.rise + up, b.rise), slash.rise), max(max(a.depth, b.depth + up / 2), slash.depth)) { pen, x, y ->
                a.draw(pen, x, y - up)
                slash.draw(pen, x + a.width, y)
                b.draw(pen, x + a.width + slash.width, y + up / 2)
            }
        }
        // Beside words a fraction is small, or it would push the lines apart.
        val inner = if (s.wide) s.narrow() else s.script()
        val a = line(n.child("num"), inner)
        val b = line(n.child("den"), inner)
        val gap = s.em * if (s.wide) 0.15f else 0.09f
        val wide = max(max(a.width, b.width), s.em * 0.3f) + s.em * 0.1f
        val up = s.axis + s.thin / 2 + gap + a.depth
        val down = gap + s.thin / 2 - s.axis + b.rise
        return Box(wide + s.em * 0.12f, up + a.rise, down + b.depth) { pen, x, y ->
            val from = x + s.em * 0.06f
            a.draw(pen, from + (wide - a.width) / 2, y - up)
            b.draw(pen, from + (wide - b.width) / 2, y + down)
            if (type != "noBar") pen.rule(from, from + wide, y - s.axis, s)
        }
    }

    private fun scripts(base: Box, sup: Node?, sub: Node?, s: Style, back: Float = 0f): Box {
        val small = s.script()
        val p = sup?.let { line(it, small) }
        val q = sub?.let { line(it, small) }
        val isTall = base.rise > s.em * 0.8f
        val up = max(s.em * if (s.wide) 0.41f else 0.36f, if (isTall) base.rise - s.em * 0.3f else 0f).let { u -> max(u, s.em * 0.12f + (p?.depth ?: 0f)) }
        var down = max(s.em * 0.21f, if (base.depth > s.em * 0.3f) base.depth + s.em * 0.1f else 0f)
        if (p != null && q != null) down = max(down, s.em * 0.12f + q.rise - up + p.depth)
        val after = s.em * 0.04f
        val wide = base.width + max((p?.width ?: 0f) + base.slant, (q?.width ?: 0f) - back) + after
        return Box(wide, max(base.rise, p?.let { it.rise + up } ?: 0f), max(base.depth, q?.let { it.depth + down } ?: 0f), base.kind.takeIf { it == Kind.NAME } ?: Kind.USUAL) { pen, x, y ->
            base.draw(pen, x, y)
            p?.draw(pen, x + base.width + base.slant, y - up)
            q?.draw(pen, x + base.width - back, y + down)
        }
    }

    /** Small ones before a letter, as in chemistry. */
    private fun before(n: Node, s: Style): Box {
        val small = s.script()
        val p = line(n.child("sup"), small)
        val q = line(n.child("sub"), small)
        val base = line(n.child("e"), s)
        val up = max(s.em * 0.38f, base.rise - s.em * 0.35f)
        val down = max(s.em * 0.21f, s.em * 0.12f + q.rise - up + p.depth)
        val wide = max(p.width, q.width)
        return Box(wide + base.width, max(base.rise, p.rise + up), max(base.depth, q.depth + down), slant = base.slant) { pen, x, y ->
            p.draw(pen, x + wide - p.width, y - up)
            q.draw(pen, x + wide - q.width, y + down)
            base.draw(pen, x + wide, y)
        }
    }

    private fun limits(base: Box, sup: Node?, sub: Node?, s: Style): Box {
        val small = s.script()
        val p = sup?.let { line(it, small) }
        val q = sub?.let { line(it, small) }
        val gap = s.em * 0.12f
        val wide = max(base.width, max(p?.width ?: 0f, q?.width ?: 0f))
        val up = base.rise + gap + (p?.depth ?: 0f)
        val down = base.depth + gap + (q?.rise ?: 0f)
        return Box(wide, p?.let { it.rise + up } ?: base.rise, q?.let { it.depth + down } ?: base.depth, Kind.NAME) { pen, x, y ->
            base.draw(pen, x + (wide - base.width) / 2, y)
            p?.draw(pen, x + (wide - p.width) / 2, y - up)
            q?.draw(pen, x + (wide - q.width) / 2, y + down)
        }
    }

    /** The large sign of a sum or an integral. */
    private fun sign(n: Node, s: Style): Box {
        val pr = n.child("naryPr")
        val c = pr?.value("chr")?.takeIf { it.isNotEmpty() } ?: "∫"
        val isIntegral = c[0] in '∫'..'∳' || c[0] == '⨌'
        val k = if (isIntegral) if (s.wide) 2.1f else 1.35f else if (s.wide) 1.45f else 1.05f
        val l = s.sized(k)
        val em = s.em * k
        // Its middle is where the middle of all other signs is.
        val low = em * (if (isIntegral) 0.25f else 0.267f) - s.axis
        val half = em * if (isIntegral) 0.477f else 0.515f
        val glyph = Box(width(c, l), half + s.axis, half - s.axis, Kind.NAME, if (isIntegral) em * 0.05f else 0f) { pen, x, y -> pen.write(c, x, y + low, l) }
        val sup = n.child("sup")?.takeIf { pr?.yes("supHide") != true && it.children.isNotEmpty() }
        val sub = n.child("sub")?.takeIf { pr?.yes("subHide") != true && it.children.isNotEmpty() }
        if (sup == null && sub == null) return glyph
        val around = (pr?.value("limLoc") ?: if (isIntegral) "subSup" else "undOvr") == "undOvr"
        return if (around && s.wide) limits(glyph, sup, sub, s) else scripts(glyph, sup, sub, s, if (isIntegral) em * 0.22f else 0f)
    }

    private fun root(n: Node, s: Style): Box {
        val b = line(n.child("e"), s)
        val degree = n.child("deg")?.takeIf { n.child("radPr")?.yes("degHide") != true && it.children.isNotEmpty() }?.let { line(it, s.script().script()) }
        val top = max(b.rise, s.em * 0.5f) + s.em * (if (s.wide) 0.14f else 0.09f) + s.thin
        val high = top + b.depth + s.em * 0.03f
        val hook = min(high, s.em * 1.4f)
        val before = degree?.let { max(0f, it.width - s.em * 0.28f) } ?: 0f
        val sign = s.em * 0.62f
        val up = hook * 0.5f + s.em * 0.1f
        return Box(before + sign + b.width + s.em * 0.08f, max(top + s.thin, degree?.let { up - b.depth + it.rise + it.depth } ?: 0f), b.depth + s.em * 0.05f) { pen, x, y ->
            val left = x + before
            val low = y + b.depth + s.em * 0.03f
            pen.draw(Route().move(left + s.em * 0.04f, low - hook * 0.42f).line(left + s.em * 0.16f, low - hook * 0.5f), null, stroke(s))
            pen.draw(Route().move(left + s.em * 0.16f, low - hook * 0.5f).line(left + s.em * 0.34f, low - s.thin), null, stroke(s, s.thin * 1.7f))
            pen.draw(Route().move(left + s.em * 0.34f, low).line(left + sign - s.em * 0.02f, y - top + s.thin / 2).line(left + sign + b.width + s.em * 0.06f, y - top + s.thin / 2), null, stroke(s))
            degree?.draw(pen, x, low - up - degree.depth)
            b.draw(pen, left + sign, y)
        }
    }

    // ---- Brackets -----------------------------------------------------------------------------

    private fun fenced(n: Node, s: Style): Box {
        val pr = n.child("dPr")
        val parts = n.all("e").map { line(it, s) }
        val half = parts.maxOfOrNull { max(it.rise - s.axis, it.depth + s.axis) } ?: 0f
        fun sign(name: String, usual: String, kind: Kind) = (pr?.child(name)?.let { it["val"].orEmpty() } ?: usual).firstOrNull()?.takeIf { it != ' ' }?.let { bracket(it, half, s, kind) }
        val all = ArrayList<Box>()
        sign("begChr", "(", Kind.OPEN)?.let(all::add)
        for ((i, p) in parts.withIndex()) {
            if (i > 0) sign("sepChr", "|", Kind.COMMA)?.let(all::add)
            all += p
        }
        sign("endChr", ")", Kind.CLOSE)?.let(all::add)
        return join(all, FloatArray(all.size))
    }

    /** @param half how far it must reach up and down from the middle of the line */
    private fun bracket(c: Char, half: Float, s: Style, kind: Kind): Box {
        val em = s.em
        if (half <= em * 0.52f || c !in "()[]{}|‖⌈⌉⌊⌋⟨⟩〈〉") return text("$c", s.letters, kind, seen = "(")
        val h = half + em * 0.06f
        val wide = em * when (c) { '|' -> 0.27f; '‖' -> 0.43f; '{', '}' -> 0.54f; '(', ')' -> 0.42f; else -> 0.38f }
        val right = c in ")]}⌉⌋⟩〉"
        return Box(wide, h + s.axis, h - s.axis, kind) { pen, left, y ->
            val m = y - s.axis
            // All are drawn as the ones that open.
            fun x(v: Float) = if (right) left + wide - v * em else left + v * em
            when (c) {
                '(', ')' -> pen.draw(Route().move(x(0.37f), m - h).curve(x(-0.02f), m - h * 0.55f, x(-0.02f), m + h * 0.55f, x(0.37f), m + h).curve(x(0.1f), m + h * 0.5f, x(0.1f), m - h * 0.5f, x(0.37f), m - h).close(), Ground(s.colour), null)
                '|' -> pen.draw(Route().move(x(0.135f), m - h).line(x(0.135f), m + h), null, stroke(s))
                '‖' -> for (v in floatArrayOf(0.13f, 0.3f)) pen.draw(Route().move(x(v), m - h).line(x(v), m + h), null, stroke(s))
                '{', '}' -> {
                    val q = min(h * 0.5f, em * 0.45f)
                    pen.draw(
                        Route().move(x(0.44f), m - h).curve(x(0.26f), m - h, x(0.26f), m - h + q * 0.4f, x(0.26f), m - h + q).line(x(0.26f), m - q).curve(x(0.26f), m - q * 0.35f, x(0.2f), m - q * 0.05f, x(0.06f), m)
                            .curve(x(0.2f), m + q * 0.05f, x(0.26f), m + q * 0.35f, x(0.26f), m + q).line(x(0.26f), m + h - q).curve(x(0.26f), m + h - q * 0.4f, x(0.26f), m + h, x(0.44f), m + h),
                        null, stroke(s, s.thin * 1.2f),
                    )
                }
                '⟨', '⟩', '〈', '〉' -> pen.draw(Route().move(x(0.32f), m - h).line(x(0.08f), m).line(x(0.32f), m + h), null, stroke(s))
                else -> pen.draw(
                    Route().apply { if (c in "[]⌈⌉") move(x(0.33f), m - h).line(x(0.13f), m - h) else move(x(0.13f), m - h) }.line(x(0.13f), m + h).apply { if (c in "[]⌊⌋") line(x(0.33f), m + h) },
                    null, stroke(s, s.thin * 1.2f),
                )
            }
        }
    }

    // ---- Above and below ----------------------------------------------------------------------

    private fun over(b: Box, s: Style) = Box(b.width, b.rise + s.em * 0.17f, b.depth, slant = b.slant) { pen, x, y -> b.draw(pen, x, y); pen.rule(x + s.em * 0.03f, x + b.width, y - b.rise - s.em * 0.1f, s) }
    private fun under(b: Box, s: Style) = Box(b.width, b.rise, b.depth + s.em * 0.17f) { pen, x, y -> b.draw(pen, x, y); pen.rule(x, x + b.width, y + b.depth + s.em * 0.1f, s) }

    private fun accent(n: Node, s: Style): Box {
        val b = line(n.child("e"), s)
        val c = n.child("accPr")?.value("chr")?.firstOrNull() ?: '\u0302'
        if (c == '\u0304' || c == '\u0305' || c == '\u00AF') return over(b, s)
        val em = s.em
        return Box(b.width, b.rise + em * 0.24f, b.depth, slant = b.slant) { pen, x, y ->
            b.draw(pen, x, y)
            val m = x + b.width / 2 + b.slant / 2
            val low = y - b.rise - em * 0.06f
            val top = low - em * 0.15f
            val w = (b.width * 0.42f).coerceIn(em * 0.16f, em * 0.6f)
            fun line(r: Route) = pen.draw(r, null, stroke(s))
            fun dots(vararg at: Float) = at.forEach { d -> (low - em * 0.07f).let { v -> pen.draw(Route().ellipse(m + (d - 0.055f) * em, v - em * 0.055f, m + (d + 0.055f) * em, v + em * 0.055f), Ground(s.colour), null) } }
            when (c) {
                '\u0302', '^' -> line(Route().move(m - w, low).line(m, top).line(m + w, low))
                '\u030C' -> line(Route().move(m - w, top).line(m, low).line(m + w, top))
                '\u0303', '~' -> line(Route().move(m - w, low - em * 0.03f).curve(m - w * 0.5f, top - em * 0.06f, m + w * 0.5f, low + em * 0.08f, m + w, top + em * 0.02f))
                '\u0306' -> line(Route().move(m - w, top).curve(m - w * 0.6f, low + em * 0.03f, m + w * 0.6f, low + em * 0.03f, m + w, top))
                '\u0301' -> line(Route().move(m - em * 0.03f, low).line(m + em * 0.1f, top))
                '\u0300' -> line(Route().move(m + em * 0.03f, low).line(m - em * 0.1f, top))
                '\u0307' -> dots(0f)
                '\u0308' -> dots(-0.11f, 0.11f)
                '\u20DB' -> dots(-0.2f, 0f, 0.2f)
                '\u20D7', '\u20D6', '\u20E1', '→', '←', '↔' -> {
                    val v = low - em * 0.07f
                    val half = max(b.width * 0.46f, em * 0.2f)
                    line(Route().move(m - half, v).line(m + half, v))
                    if (c != '\u20D6' && c != '←') line(Route().move(m + half - em * 0.1f, v - em * 0.07f).line(m + half, v).line(m + half - em * 0.1f, v + em * 0.07f))
                    if (c != '\u20D7' && c != '→') line(Route().move(m - half + em * 0.1f, v - em * 0.07f).line(m - half, v).line(m - half + em * 0.1f, v + em * 0.07f))
                }
                else -> pen.write("$c", m, low + em * 0.55f, s.letters)
            }
        }
    }

    /** A brace or an arrow over or under something. */
    private fun grouped(n: Node, s: Style): Box {
        val b = line(n.child("e"), s)
        val pr = n.child("groupChrPr")
        val c = pr?.value("chr")?.firstOrNull() ?: '⏟'
        val top = pr?.value("pos") == "top"
        val em = s.em
        val room = em * 0.34f
        return Box(b.width, b.rise + if (top) room else 0f, b.depth + if (top) 0f else room) { pen, x, y ->
            b.draw(pen, x, y)
            // From the edge that is near to what it holds together outwards.
            fun v(k: Float) = if (top) y - b.rise - k * em else y + b.depth + k * em
            val r = x + b.width
            val m = x + b.width / 2
            val q = min(b.width / 4, em * 0.3f)
            pen.draw(
                when (c) {
                    '⏞', '⏟' -> Route().move(x, v(0.07f)).curve(x, v(0.18f), x + q * 0.4f, v(0.18f), x + q, v(0.18f)).line(m - q, v(0.18f)).curve(m - q * 0.4f, v(0.18f), m, v(0.2f), m, v(0.31f))
                        .curve(m, v(0.2f), m + q * 0.4f, v(0.18f), m + q, v(0.18f)).line(r - q, v(0.18f)).curve(r - q * 0.4f, v(0.18f), r, v(0.18f), r, v(0.07f))
                    '⏜', '⏝' -> Route().move(x, v(0.07f)).curve(x + b.width * 0.25f, v(0.3f), r - b.width * 0.25f, v(0.3f), r, v(0.07f))
                    '⎴', '⎵' -> Route().move(x, v(0.07f)).line(x, v(0.2f)).line(r, v(0.2f)).line(r, v(0.07f))
                    else -> Route().move(x, v(0.18f)).line(r, v(0.18f)).apply {
                        if (c in "→⇒↔⇔⟶⟹") move(r - em * 0.12f, v(0.1f)).line(r, v(0.18f)).line(r - em * 0.12f, v(0.26f))
                        if (c in "←⇐↔⇔⟵⟸") move(x + em * 0.12f, v(0.1f)).line(x, v(0.18f)).line(x + em * 0.12f, v(0.26f))
                    }
                },
                null, stroke(s),
            )
        }
    }

    private fun framed(n: Node, s: Style): Box {
        val b = line(n.child("e"), s)
        val pr = n.child("borderBoxPr")
        val pad = s.em * 0.2f
        fun has(name: String) = pr?.yes(name) == true
        return Box(b.width + pad * 2, b.rise + pad, b.depth + pad) { pen, x, y ->
            b.draw(pen, x + pad, y)
            val t = y - b.rise - pad + s.thin
            val l = y + b.depth + pad - s.thin
            val left = x + s.thin
            val right = x + b.width + pad * 2 - s.thin
            fun line(no: Boolean, x1: Float, y1: Float, x2: Float, y2: Float) { if (!no) pen.draw(Route().move(x1, y1).line(x2, y2), null, stroke(s)) }
            line(has("hideTop"), left, t, right, t)
            line(has("hideBot"), left, l, right, l)
            line(has("hideLeft"), left, t, left, l)
            line(has("hideRight"), right, t, right, l)
            line(!has("strikeH"), left, (t + l) / 2, right, (t + l) / 2)
            line(!has("strikeV"), (left + right) / 2, t, (left + right) / 2, l)
            line(!has("strikeBLTR"), left, l, right, t)
            line(!has("strikeTLBR"), left, t, right, l)
        }
    }

    // ---- Tables -------------------------------------------------------------------------------

    private fun matrix(n: Node, s: Style): Box {
        val sides = n.child("mPr")?.child("mcs")?.all("mc").orEmpty().flatMap { c -> List((c.child("mcPr")?.value("count")?.toIntOrNull() ?: 1).coerceIn(1, 100)) { c.child("mcPr")?.value("mcJc") } }
        val inner = s.narrow()
        return table(n.all("mr").take(MOST).map { r -> r.all("e").take(MOST).map { line(it, inner) } }, s, s.em * 0.9f, s.em * 0.3f) { when (sides.getOrNull(it)) { "left" -> 0f; "right" -> 1f; else -> 0.5f } }
    }

    /** Equations one below the other. The signs & say where they stand in line, and where the next group of them begins. */
    private fun lines(n: Node, s: Style): Box {
        val rows = n.all("e").take(MOST).map { e ->
            val parts = arrayListOf(ArrayList<Node>())
            for (c in e.children) {
                val text = if (c.name == "r") c.all("t").joinToString("") { it.text } else ""
                if ('&' !in text) { parts.last() += c; continue }
                for ((i, t) in text.split('&').withIndex()) {
                    if (i > 0) parts += ArrayList<Node>()
                    if (t.isNotEmpty()) parts.last() += Node("r", emptyArray(), emptyArray(), c.children.filter { it.name != "t" } + Node("t", emptyArray(), emptyArray(), emptyList(), t), "")
                }
            }
            parts
        }
        val several = rows.any { it.size > 1 }
        val made = rows.map { r ->
            r.mapIndexed { i, cell ->
                val all = atoms(cell, s)
                val gaps = gaps(all, s)
                // Nearly always the sign before the second part stands before an = and the like.
                if (i > 0 && all.isNotEmpty() && s.level == 0) gaps[0] = s.em * when (all[0].kind) { Kind.RELATION -> 0.28f; Kind.BINARY -> 0.22f; else -> 0f }
                join(all, gaps)
            }
        }
        return table(made, s, 0f, s.em * 0.25f) { if (several && it % 2 == 0) 1f else 0f }
    }

    /** @param side of a column, from 0 for the left one to 1 for the right one */
    private fun table(rows: List<List<Box>>, s: Style, across: Float, down: Float, side: (Int) -> Float): Box {
        val widths = FloatArray(rows.maxOfOrNull { it.size } ?: 0) { c -> rows.maxOf { it.getOrNull(c)?.width ?: 0f } }
        val rises = rows.map { r -> max(r.maxOfOrNull { it.rise } ?: 0f, s.em * 0.6f) }
        val depths = rows.map { r -> max(r.maxOfOrNull { it.depth } ?: 0f, s.em * 0.15f) }
        val high = rises.sum() + depths.sum() + down * (rows.size - 1).coerceAtLeast(0)
        val wide = widths.sum() + across * (widths.size - 1).coerceAtLeast(0)
        return Box(wide, high / 2 + s.axis, high / 2 - s.axis) { pen, x, y ->
            var v = y - s.axis - high / 2
            for ((i, r) in rows.withIndex()) {
                v += rises[i]
                var h = x
                for ((c, b) in r.withIndex()) {
                    b.draw(pen, h + (widths[c] - b.width) * side(c), v)
                    h += widths[c] + across
                }
                v += depths[i] + down
            }
        }
    }

    companion object {
        /** Where a paragraph stands that holds nothing but equations with lines for themselves. Others say it on their own. */
        fun side(p: Node): Side? {
            val all = p.children.filter { it.name !in BESIDE }.flatMap { if (it.name == "m") it.children else listOf(it) }
            if (all.isEmpty() || all.any { it.name != "oMathPara" }) return null
            return when (all[0].child("oMathParaPr")?.value("jc")) { "left" -> Side.LEFT; "right" -> Side.RIGHT; else -> Side.CENTRE }
        }

        private val BESIDE = setOf("pPr", "endParaRPr", "bookmarkStart", "bookmarkEnd", "proofErr")
        private const val MOST = 2000
        private const val DEEPEST = 60
        private const val RELATIONS = "=<>≤≥≠≈≡∼≃≅∝∈∉∋⊂⊃⊆⊇⊢⊨⊥∥:"
        private const val BINARIES = "+-−±∓×÷·∙⋅∗*∘∧∨∩∪⊕⊖⊗⊙"
        /** Letters without anything that rises above the others. */
        private const val LOW = "acegmnopqrsuvwxyzıəαγεηικμνοπρςστυφχψωϵ.,…"
        private const val DEEP = "gjpqyçşfβγηζξμρςφχψ,;Q()[]{}|/"
        private const val SIGNS = "=<>≤≥≠≈≡∼≃≅+-−±∓×÷·∙⋅∗*∘"
        private const val SLANTED = "fdTVWYFPUHNKEXMJγΓΨΥ"
        /** Those that Unicode had before it got whole alphabets. */
        private const val OLD_DOUBLE = "CℂHℍNℕPℙQℚRℝZℤ"
        private const val OLD_SCRIPT = "BℬEℰFℱHℋIℐLℒMℳRℛeℯgℊoℴ"
        private const val OLD_FRAKTUR = "CℭHℌIℑRℜZℨ"
        /** They follow the small letters in each alphabet. */
        private const val MORE_GREEK = "∂ϵϑϰϕϱϖ"
    }
}
