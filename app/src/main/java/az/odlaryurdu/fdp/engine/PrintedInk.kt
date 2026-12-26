package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.DrawDevice
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Path
import com.artifex.mupdf.fitz.PathWalker
import com.artifex.mupdf.fitz.Pixmap
import com.artifex.mupdf.fitz.StrokeState
import com.artifex.mupdf.fitz.Text
import com.artifex.mupdf.fitz.TextWalker
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Notes where every letter of a page has its ink. Structured text only knows the height of the font, which says
 * nothing about an integral or an accent.
 * @param withRules whether to note straight lines too, like those over letters, in fractions and between the cells of tables
 */
internal class PrintedInk(private val shapes: Shapes, private val withRules: Boolean = false) : QuietDevice() {
    class Glyph(val x: Float, val y: Float, val number: Int, val c: Int, val font: String, val ink: PRect?)

    /** The size of the glyphs of a document, kept because every one is needed many times. That includes spaces, which have no ink. */
    class Shapes {
        private val known = HashMap<Pair<String, Int>, PRect?>()
        private val thin = StrokeState(StrokeState.LINE_CAP_BUTT, StrokeState.LINE_JOIN_MITER, 0f, 1f)

        /** The ink of a glyph a thousand units high. */
        fun of(font: Font, name: String, glyph: Int): PRect? = known.remembered(name to glyph) {
            val box = box(font, glyph)
            // For fonts with very many glyphs MuPDF gives the same box for all of them.
            if (box != null && box == same.remembered(name) { box(font, 1).takeIf { it == box(font, 2) && it == box(font, 3) } }) drawn(font, glyph) else box
        }

        private val same = HashMap<String, PRect?>()

        /** Measures a glyph by drawing it. */
        private fun drawn(font: Font, glyph: Int): PRect? {
            val pixels = Pixmap(ColorSpace.DeviceGray, 0, 0, FIELD * 3, FIELD * 3)
            val text = Text()
            try {
                pixels.clear(255)
                text.showGlyph(font, Matrix(FIELD.toFloat(), 0f, 0f, FIELD.toFloat(), FIELD.toFloat(), FIELD.toFloat()), glyph, 0)
                val device = DrawDevice(pixels)
                try {
                    device.fillText(text, Matrix(), ColorSpace.DeviceGray, floatArrayOf(0f), 1f, 0)
                    device.close()
                } finally {
                    device.destroy()
                }
                val samples = pixels.samples
                val stride = pixels.stride
                var x0 = Int.MAX_VALUE
                var x1 = -1
                var y0 = Int.MAX_VALUE
                var y1 = -1
                for (y in 0 until FIELD * 3) for (x in 0 until FIELD * 3) if (samples[y * stride + x].toInt() and 255 < 128) {
                    x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y)
                }
                fun unit(v: Int) = (v - FIELD) * 1000f / FIELD
                return if (x1 < 0) null else PRect(unit(x0), unit(y0), unit(x1 + 1), unit(y1 + 1))
            } finally {
                text.destroy()
                pixels.destroy()
            }
        }

        private fun box(font: Font, glyph: Int): PRect? {
            val text = Text()
            return try {
                text.showGlyph(font, Matrix(1000f, 1000f), glyph, 0)
                text.getBounds(thin, Matrix())?.toPRect()?.takeIf { it.width > 0 && it.width < 20_000 && it.height < 20_000 }
            } finally {
                text.destroy()
            }
        }
    }

    private val places = HashMap<Long, ArrayList<Glyph>>()

    /**
     * A line drawn around letters, which some programs make them bold with.
     * @property width in points
     * @property color RGB, null when that is not clear
     */
    class Edge(val width: Float, val color: Int?)

    private val edges = HashMap<Long, Edge>()

    /** The line around the letter that starts at this point. */
    fun edge(x: Float, y: Float): Edge? {
        if (edges.isNotEmpty()) for (dx in NEAR) for (dy in NEAR) edges[cell(x + dx, y + dy)]?.let { return it }
        return null
    }

    private fun cell(x: Float, y: Float) = (floor(x).toLong() shl 32) xor (floor(y).toLong() and 0xFFFFFFFFL)

    /** The glyph that starts at this point. An accent and its letter can start together; [c] tells them apart. */
    fun at(x: Float, y: Float, font: String, c: Int): Glyph? {
        var best: Glyph? = null
        for (dx in NEAR) for (dy in NEAR) places[cell(x + dx, y + dy)]?.forEach { g ->
            if (abs(g.x - x) < 0.05f && abs(g.y - y) < 0.05f && g.font == font && (best == null || best?.c != c && g.c == c)) best = g
        }
        return best
    }

    /** Structured text moves a combining accent to the end of the letter before it. This finds where it really is. */
    fun accent(c: Int, x: Float, y: Float, font: String, reach: Float): Glyph? {
        var best: Glyph? = null
        var least = Float.MAX_VALUE
        if (!(reach < MOST_REACH)) return null
        // After an index the line of writing is another one.
        for (at in floor(x - reach).toInt()..floor(x + reach).toInt()) for (down in floor(y - reach * 1.6f).toInt()..floor(y + reach * 1.6f).toInt()) {
            places[cell(at.toFloat(), down.toFloat())]?.forEach { g ->
                val far = abs(g.x - x) + abs(g.y - y) * 0.5f
                if (g.c == c && g.font == font && far < least) { best = g; least = far }
            }
        }
        return best
    }

    private fun walk(text: Text?, ctm: Matrix?, edge: Edge? = null) {
        if (text == null || ctm == null) return
        text.walk(object : TextWalker {
            override fun showGlyph(font: Font, trm: Matrix, glyph: Int, unicode: Int, wmode: Boolean) {
                if (glyph <= 0) return
                fun x(px: Float, py: Float) = (px * trm.a + py * trm.c + trm.e).let { u -> val v = px * trm.b + py * trm.d + trm.f; u * ctm.a + v * ctm.c + ctm.e }
                fun y(px: Float, py: Float) = (px * trm.a + py * trm.c + trm.e).let { u -> val v = px * trm.b + py * trm.d + trm.f; u * ctm.b + v * ctm.d + ctm.f }
                val name = font.name.orEmpty()
                val box = shapes.of(font, name, glyph)?.let { b -> PRect(b.x0 / 1000, b.y0 / 1000, b.x1 / 1000, b.y1 / 1000) }
                val ink = box?.let { b -> PRect.bounding(listOf(b.x0 to b.y0, b.x1 to b.y0, b.x0 to b.y1, b.x1 to b.y1).map { (u, v) -> PPoint(x(u, v), y(u, v)) }) }
                val g = Glyph(x(0f, 0f), y(0f, 0f), glyph, unicode, name, ink)
                places.getOrPut(cell(g.x, g.y)) { ArrayList(1) } += g
                if (edge != null) edges[cell(g.x, g.y)] = edge
            }
        })
    }

    override fun fillText(text: Text?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) = walk(text, ctm)
    override fun strokeText(text: Text?, stroke: StrokeState?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (stroke == null || ctm == null) return walk(text, ctm)
        val rgb = when (color?.size) { 1 -> listOf(color[0], color[0], color[0]); 3 -> color.toList(); else -> null }
        walk(text, ctm, Edge(stroke.lineWidth * sizeOf(ctm), rgb?.fold(0) { all, part -> (all shl 8) or (part.coerceIn(0f, 1f) * 255).roundToInt() }))
    }

    /** Thin level lines. */
    val rules = ArrayList<PRect>()
    /** Thin upright lines and the upright sides of frames. */
    val uprights = ArrayList<PRect>()
    /** The level sides of frames. */
    val sides = ArrayList<PRect>()
    private var walked = 0
    /** A width of nothing would count as one point. */
    private val hair = StrokeState(StrokeState.LINE_CAP_BUTT, StrokeState.LINE_JOIN_MITER, 0.001f, 1f)

    private fun rule(box: PRect?) {
        if (box != null && rules.size < MOST_RULES && box.height < 1.6f && box.width > 1.2f && box.width > box.height * 2) rules += box
        if (box != null && uprights.size < MOST_RULES && box.width < 1.6f && box.height > 4f) uprights += box
    }

    override fun fillPath(path: Path, evenOdd: Boolean, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (withRules) rule(path.getBounds(hair, ctm)?.toPRect())
    }
    override fun strokePath(path: Path, stroke: StrokeState, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (!withRules) return
        val half = stroke.lineWidth * sizeOf(ctm) / 2
        val box = path.getBounds(hair, ctm)?.toPRect() ?: return
        rule(if (box.width < box.height) PRect(box.x0 - half, box.y0, box.x1 + half, box.y1) else PRect(box.x0, box.y0 - half, box.x1, box.y1 + half))
        if (box.width > 4f && box.height > 4f && walked < MOST_RULES * 4) path.walk(object : PathWalker {
            private var start = PPoint(0f, 0f)
            private var at = start
            private fun onPage(x: Float, y: Float) = PPoint(x * ctm.a + y * ctm.c + ctm.e, x * ctm.b + y * ctm.d + ctm.f).also { walked++ }
            private fun to(p: PPoint) {
                val side = PRect(minOf(at.x, p.x), minOf(at.y, p.y), maxOf(at.x, p.x), maxOf(at.y, p.y))
                if (walked < MOST_RULES * 4) if (side.width < 0.05f && side.height > 4f) uprights += side else if (side.height < 0.05f && side.width > 4f) sides += side
                at = p
            }
            override fun moveTo(x: Float, y: Float) { at = onPage(x, y); start = at }
            override fun lineTo(x: Float, y: Float) = to(onPage(x, y))
            override fun curveTo(cx1: Float, cy1: Float, cx2: Float, cy2: Float, ex: Float, ey: Float) { at = onPage(ex, ey) }
            override fun closePath() = to(start)
        })
    }

    /** How large something of one point is under [ctm]. */
    private fun sizeOf(ctm: Matrix) = sqrt(abs(ctm.a * ctm.d - ctm.b * ctm.c))

    private companion object {
        const val MOST_RULES = 3000
        /** Letters larger than this are no text with accents, and looking around them would take long. */
        const val MOST_REACH = 400f
        /** Pixels for the size of a letter. */
        const val FIELD = 64
        val NEAR = floatArrayOf(0f, -0.05f, 0.05f)
    }
}

/** What [make] gives for [key], made only once. Unlike getOrPut this also remembers when it gives nothing. */
internal inline fun <K, V> MutableMap<K, V>.remembered(key: K, make: () -> V): V {
    if (key !in this) put(key, make())
    return getValue(key)
}
