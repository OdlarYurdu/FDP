package az.odlaryurdu.fdp.table.old

import az.odlaryurdu.fdp.engine.word.old.Bytes
import az.odlaryurdu.fdp.engine.word.old.Drawings
import az.odlaryurdu.fdp.engine.word.old.OldForms
import az.odlaryurdu.fdp.engine.word.old.OldPicture
import az.odlaryurdu.fdp.engine.word.old.Shape
import az.odlaryurdu.fdp.table.Anchor
import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.Figure
import az.odlaryurdu.fdp.table.Ground
import az.odlaryurdu.fdp.table.Inks
import az.odlaryurdu.fdp.table.Letters
import az.odlaryurdu.fdp.table.Level
import az.odlaryurdu.fdp.table.Lines
import az.odlaryurdu.fdp.table.Outline
import az.odlaryurdu.fdp.table.Picture
import az.odlaryurdu.fdp.table.Rich
import az.odlaryurdu.fdp.table.Side
import az.odlaryurdu.fdp.table.Spot
import az.odlaryurdu.fdp.table.Stroke
import az.odlaryurdu.fdp.table.Styles

/** Puts together what lies over the cells of an old workbook: shapes say where it is, and records of their own what it is. */
internal class OldShapes(private val all: OldGlobals, private val picture: (Int) -> OldPicture?) {
    /** What could not be understood. */
    var lost = 0
        private set
    private var things = ArrayDeque<OldThing>()

    /** Where the parts of a group are in the whole. */
    private class Frame(val x: Float, val y: Float, val w: Float, val h: Float, val area: IntArray)

    fun read(drawing: Bytes, things: List<OldThing>): List<Drawing> {
        this.things = ArrayDeque(things)
        val out = ArrayList<Drawing>()
        if (all.isNew) Drawings.records(drawing) { type, _, body ->
            if (type == WHOLE) Drawings.records(body) { inner, _, group -> if (inner == GROUP) {
                var first = true
                Drawings.records(group) { kind, _, one ->
                    // The first shape stands for the sheet itself.
                    if (first && kind == SHAPE) first = false else if (kind == SHAPE || kind == GROUP) top(kind, one)?.let(out::add)
                }
            } }
        } else for (t in things) old(t)?.let(out::add)
        return out
    }

    private fun top(kind: Int, one: Bytes): Drawing? {
        val parts = ArrayList<Drawing.Part>()
        val head = if (kind == GROUP) first(one) ?: return null else one
        var anchor: Anchor? = null
        var name = ""
        Drawings.records(head) { type, _, b -> if (type == ANCHOR && b.size >= 18) anchor = anchor(b, 2) }
        Drawings.shape(head)?.let { name = it.text(0x381) ?: it.text(0x380) ?: "" }
        val size = anchor?.let { a -> (((a.right?.index ?: 0) - a.left.index + 1) * 64.0) to (((a.bottom?.index ?: 0) - a.top.index + 1) * 17.0) } ?: (64.0 to 64.0)
        if (kind == GROUP) group(one, 0f, 0f, 1f, 1f, size, parts, 0) else part(one, null, size, parts)
        return anchor?.takeIf { parts.isNotEmpty() }?.let { Drawing(it, parts, name) }
    }

    private fun first(group: Bytes): Bytes? {
        Drawings.records(group) { type, _, b -> if (type == SHAPE) return b }
        return null
    }

    private fun anchor(b: Bytes, at: Int): Anchor {
        fun spot(i: Int, parts: Float) = Spot(b.u16(at + i), share = (b.u16(at + i + 2) / parts).coerceIn(0f, 1f))
        return Anchor(spot(0, 1024f), spot(4, 256f), spot(8, 1024f), spot(12, 256f))
    }

    private fun group(of: Bytes, x: Float, y: Float, w: Float, h: Float, size: Pair<Double, Double>, to: MutableList<Drawing.Part>, depth: Int) {
        if (depth > 8) return
        var frame: Frame? = null
        Drawings.records(of) { type, _, one ->
            if (type != SHAPE && type != GROUP) return@records
            val f = frame
            if (f == null) {
                var area = IntArray(4)
                Drawings.records(one) { inner, _, b -> if (inner == AREA) area = IntArray(4) { b.i32(4 * it) } }
                frame = Frame(x, y, w, h, area)
                // The group has a record of its own too.
                if (has(one, DATA)) things.removeFirstOrNull()
            } else if (type == SHAPE) part(one, f, size, to) else {
                val p = place(first(one)?.let { place(it) }, f)
                group(one, p[0], p[1], p[2], p[3], size, to, depth + 1)
            }
        }
    }

    private fun has(one: Bytes, wanted: Int): Boolean {
        Drawings.records(one) { type, _, _ -> if (type == wanted) return true }
        return false
    }

    /** The rectangle of a shape in its group. */
    private fun place(one: Bytes): IntArray? {
        Drawings.records(one) { type, _, b -> if (type == CHILD) return IntArray(4) { b.i32(4 * it) } }
        return null
    }

    private fun place(a: IntArray?, f: Frame): FloatArray {
        val wide = (f.area[2].toLong() - f.area[0]).toFloat()
        val high = (f.area[3].toLong() - f.area[1]).toFloat()
        if (a == null || wide <= 0 || high <= 0) return floatArrayOf(f.x, f.y, f.w, f.h)
        return floatArrayOf(f.x + (a[0].toLong() - f.area[0]) / wide * f.w, f.y + (a[1].toLong() - f.area[1]) / high * f.h, (a[2].toLong() - a[0]) / wide * f.w, (a[3].toLong() - a[1]) / high * f.h)
    }

    private fun part(one: Bytes, f: Frame?, size: Pair<Double, Double>, to: MutableList<Drawing.Part>) {
        val thing = if (has(one, DATA)) things.removeFirstOrNull() else null
        val s = Drawings.shape(one) ?: return
        if (to.size > 500 || thing?.kind == OldSheet.NOTE || s.flag(0x3BF, 1) == true) return
        val p = if (f == null) floatArrayOf(0f, 0f, 1f, 1f) else place(place(one), f)
        val content = when (thing?.kind) {
            CHART -> thing.chart ?: run { lost++; return }
            OldSheet.PICTURE -> picture(s) ?: run { lost++; return }
            // Lists, bars and arrows to choose with have nothing to be read.
            in 0x10..0x14 -> return
            BUTTON -> Figure.button(thing?.let(::words))
            0x0B, 0x0C -> Figure.choice(thing!!.kind == 0x0C, thing.isChecked, words(thing))
            in 0x0D..0x0F -> thing?.let(::words)?.let { Figure("rect", null, null, it, Level.MIDDLE, FloatArray(4) { 2f }) } ?: return
            else -> (if (s.value(PICTURE_NUMBER) != null && s.kind == 75) picture(s) else null) ?: figure(s, thing, size.first * p[2], size.second * p[3]) ?: return
        }
        val turn = if (content is Figure || content is Picture) (s.value(4) ?: 0) / 65536f else 0f
        to += Drawing.Part(content, p[0], p[1], p[2], p[3], turn, s.turnedOver, s.upsideDown)
    }

    private fun picture(s: Shape): Picture? {
        val n = s.value(PICTURE_NUMBER)?.takeIf { it > 0 } ?: return null
        fun cut(id: Int) = ((s.value(id) ?: 0) / 65536f).coerceIn(0f, 0.99f)
        val cut = floatArrayOf(cut(0x102), cut(0x100), cut(0x103), cut(0x101)).takeIf { c -> c.any { it > 0 } && c[0] + c[2] < 1 && c[1] + c[3] < 1 }
        return Picture("", cut, if (s.flag(0x1FF, 3) == true) line(s) else null) { picture(n)?.bytes }
    }

    private fun colour(v: Int?, usual: Int): Int = when {
        v == null -> usual
        // Of the workbook, where the last two are those for letters and the ground.
        v ushr 24 and 8 != 0 -> (v and 0xFFFF).let { n -> if (n == 64) Styles.BLACK else if (n == 65 || n == 80) Styles.WHITE else all.colour(n) ?: usual }
        v ushr 24 and 0x10 != 0 -> usual
        else -> Styles.BLACK or (v and 0xFF shl 16) or (v and 0xFF00) or (v shr 16 and 0xFF)
    }

    private fun line(s: Shape) = Stroke(colour(s.value(0x1C0), Styles.BLACK), ((s.value(0x1CB) ?: 9525) / 9525f).coerceIn(0.5f, 60f), Stroke.dash(DASHES.getOrNull(s.value(0x1CE) ?: 0)), (s.value(0x1D0) ?: 0) != 0, (s.value(0x1D1) ?: 0) != 0)

    private fun figure(s: Shape, thing: OldThing?, width: Double, height: Double): Figure? {
        val name = OldForms.NAMES.getOrNull(s.kind)?.ifEmpty { null } ?: "rect"
        val open = name == "line" || "Connector" in name || name == "arc"
        val words = thing?.let(::words)
        val drawn = s.flag(0x1FF, 3) ?: true
        val filled = !open && s.flag(0x1BF, 4) ?: true
        val front = colour(s.value(0x181), Styles.WHITE)
        val ground = if (!filled) null else if ((s.value(0x180) ?: 0) in 4..7) Ground(listOf(0f to front, 1f to colour(s.value(0x183), Styles.WHITE)), if (s.value(0x180) == 5 || s.value(0x180) == 6) null else 90f - (s.value(0x18B) ?: 0) / 65536f) else Ground(front)
        // Letters that are drawn as a picture.
        val art = s.text(Drawings.TEXT)
        if (art != null) return Figure("rect", null, null, Lines(art.split('\r', '\n').map { Lines.Line(listOf(it to Letters(((s.value(0xC3) ?: (36 shl 16)) / 65536f).coerceIn(6f, 72f), true, colour = front)), Side.CENTRE) }), Level.MIDDLE, FloatArray(4), wrap = false)
        if (ground == null && !drawn && words == null) return null
        val hand = if (s.kind == 0 || s.kind == 0xFFF) OldForms.byHand(s, IntArray(4)) else null
        val outline = hand?.takeIf { it.width > 0 || it.height > 0 }?.let { l -> listOf(Outline(l.width.coerceAtLeast(1).toFloat(), l.height.coerceAtLeast(1).toFloat(), l.steps.map { (k, at) -> Outline.Step(k, FloatArray(at.size) { at[it].toFloat() }) })) }.orEmpty()
        fun pad(id: Int, usual: Int) = ((s.value(id) ?: usual) / 9525f).coerceIn(0f, 500f)
        val values = OldForms.values(s, name, width.coerceAtLeast(1.0), height.coerceAtLeast(1.0))
        return Figure(
            if (outline.isEmpty()) name else "", ground, if (drawn) line(s) else null, words,
            when (thing?.level) { 2 -> Level.MIDDLE; 3 -> Level.BOTTOM; else -> Level.TOP }, floatArrayOf(pad(0x81, 91440), pad(0x82, 45720), pad(0x83, 91440), pad(0x84, 45720)), outline,
            values.withIndex().mapNotNull { (i, v) -> v?.let { (if (values.size == 1) "adj" else "adj${i + 1}") to it.toFloat() } }.toMap(), s.value(0x85) != 2,
        )
    }

    private fun words(t: OldThing): Lines? {
        val text = t.words ?: return null
        val side = when (t.side) { 2 -> Side.CENTRE; 3 -> Side.RIGHT; else -> Side.LEFT }
        return lines(text, all.font(0)?.look ?: az.odlaryurdu.fdp.table.Look(), side)
    }

    // ---- Before Excel 97 ----------------------------------------------------------------------

    private fun old(t: OldThing): Drawing? {
        val b = t.body
        if (b.size < 34 || b.u16(8) and 0x100 != 0) return null
        val at = 34 + b.u16(26).let { if (it % 2 == 1) it + 1 else it }
        fun line(at: Int) = if (b.u8(at + 3) and 1 != 0) Stroke(Styles.BLACK) else if (b.u8(at + 1) == 5) null else Stroke(all.colour(b.u8(at)) ?: Styles.BLACK, (b.u8(at + 2) + 0.5f).coerceAtMost(4f), Stroke.dash(listOf(null, "dash", "sysDot", "dashDot", "lgDashDotDot").getOrNull(b.u8(at + 1))))
        fun fill(at: Int) = if (b.u8(at + 3) and 1 != 0) Ground(Styles.WHITE) else all.ground(b.u8(at + 2), b.u8(at + 1), b.u8(at))?.let(::Ground)
        val content: Drawing.Content = when (t.kind) {
            CHART -> t.chart ?: run { lost++; return null }
            OldSheet.PICTURE -> t.image?.let { i -> bitmap(i)?.let { bytes -> Picture("bmp") { bytes } } } ?: run { lost++; return null }
            1 -> if (b.size < at + 8) return null else Figure("line", null, line(at).let { l -> if (l == null) null else Stroke(l.colour, l.width, l.dash, false, b.u16(at + 4) and 0xF != 0) })
            2, 3 -> if (b.size < at + 8) return null else Figure(if (t.kind == 3) "ellipse" else "rect", fill(at), line(at + 4))
            6 -> {
                if (b.size < at + 34) return null
                val letters = b.u16(at + 10)
                val runs = b.u16(at + 14)
                val start = at + 34
                val words = if (letters == 0) "" else all.words.plain(b, start, minOf(letters, b.size - start)).first
                val from = start + letters + letters % 2
                val looks = List(runs / 8) { b.u16(from + it * 8) to b.u16(from + it * 8 + 2) }.dropLast(1)
                Figure("rect", fill(at), line(at + 4), lines(all.rich(words, looks), all.font(0)?.look ?: az.odlaryurdu.fdp.table.Look(), when (b.u16(at + 18) shr 1 and 7) { 2 -> Side.CENTRE; 3 -> Side.RIGHT; else -> Side.LEFT }), pads = FloatArray(4) { 3f })
            }
            in 7..0x19 -> return null
            else -> { if (t.kind != 0) lost++; return null }
        }
        // Lines go from one corner to another, which is said beside.
        val way = if (t.kind == 1) b.u8(at + 6) else 0
        return Drawing(anchor(b, 10), listOf(Drawing.Part(content, flipX = way == 1 || way == 2, flipY = way == 2 || way == 3)))
    }

    /** A picture of Windows without the head that its file would have. */
    private fun bitmap(b: Bytes): ByteArray? {
        if (b.size < 20 || b.u16(0) != 9) return null
        val body = b.from(8)
        val head = body.i32(0)
        val depth = if (head == 12) body.u16(10) else body.u16(14)
        val colours = if (head == 12) (if (depth <= 8) (1 shl depth) * 3 else 0) else body.i32(32).let { if (it == 0 && depth <= 8) 1 shl depth else it.coerceIn(0, 256) } * 4
        val size = 14 + body.size
        val from = 14 + head + colours
        fun number(n: Int) = ByteArray(4) { (n shr 8 * it).toByte() }
        return byteArrayOf('B'.code.toByte(), 'M'.code.toByte()) + number(size) + number(0) + number(from) + body.copy()
    }

    companion object {
        const val CHART = 5
        private const val BUTTON = 7
        private const val WHOLE = 0xF002
        private const val GROUP = 0xF003
        private const val SHAPE = 0xF004
        private const val AREA = 0xF009
        private const val CHILD = 0xF00F
        private const val ANCHOR = 0xF010
        private const val DATA = 0xF011
        private const val PICTURE_NUMBER = 0x104
        private val DASHES = listOf("solid", "sysDash", "sysDot", "sysDashDot", "sysDashDotDot", "dot", "dash", "lgDash", "dashDot", "lgDashDot", "lgDashDotDot")

        /** Words with runs of different letters as lines. */
        fun lines(text: CharSequence, usual: az.odlaryurdu.fdp.table.Look, side: Side): Lines {
            fun letters(l: az.odlaryurdu.fdp.table.Look) = Letters(l.size, l.bold, l.italic, l.colour ?: Styles.BLACK, l.font, l.underline)
            val s = text.toString()
            val runs = (text as? Rich)?.runs.orEmpty()
            val out = ArrayList<Lines.Line>()
            var at = 0
            for (line in s.split('\n')) {
                val end = at + line.length
                val cuts = (listOf(at, end) + runs.map { it.start }.filter { it in at + 1 until end }).distinct().sorted()
                fun look(i: Int) = letters(runs.lastOrNull { it.start <= i }?.on(usual) ?: usual)
                out += Lines.Line(if (cuts.size < 2) listOf("" to look(at)) else cuts.zipWithNext { a, b -> s.substring(a, b).trimEnd('\r') to look(a) }, side)
                at = end + 1
            }
            return Lines(out)
        }
    }
}
