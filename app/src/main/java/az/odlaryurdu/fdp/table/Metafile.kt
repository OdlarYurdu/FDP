package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.engine.word.old.OldSigns
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A picture that is a list of commands for Windows, as EMF or WMF files are. It has no ground of its own. */
class Metafile private constructor(private val b: ByteArray, private val isNew: Boolean) {
    /** What a point of the commands becomes on the paper: a·x + c·y + e and b·x + d·y + f. */
    private class Way(val a: Float = 1f, val b: Float = 0f, val c: Float = 0f, val d: Float = 1f, val e: Float = 0f, val f: Float = 0f) {
        fun x(x: Float, y: Float) = a * x + c * y + e
        fun y(x: Float, y: Float) = b * x + d * y + f
        fun then(o: Way) = Way(a * o.a + b * o.c, a * o.b + b * o.d, c * o.a + d * o.c, c * o.b + d * o.d, e * o.a + f * o.c + o.e, e * o.b + f * o.d + o.f)
        val size get() = hypot(a, b)
        val high get() = hypot(c, d)
    }

    private class PenOf(val style: Int, val width: Float, val colour: Int)
    /** @property colour null for one that does not fill */
    private class Brush(val colour: Int?)
    private class Font(val height: Float, val turn: Float, val weight: Int, val italic: Boolean, val underline: Boolean, val charset: Int, val name: String) {
        val isSigns = charset == 2 || OldSigns.isSigns(name)
        val text: Charset = runCatching { Charset.forName(CHARSETS[charset] ?: "windows-1252") }.getOrDefault(Charsets.ISO_8859_1)
    }

    /** All that is kept and brought back by a pair of commands. */
    private data class State(
        val pen: PenOf = PenOf(0, 0f, Styles.BLACK), val brush: Brush = Brush(Styles.WHITE), val font: Font = Font(-13f, 0f, 400, false, false, 0, "Arial"),
        val ink: Int = Styles.BLACK, val ground: Int = Styles.WHITE, val isOpaque: Boolean = true, val align: Int = 0, val winding: Boolean = false, val mode: Int = 1,
        val windowX: Float = 0f, val windowY: Float = 0f, val windowW: Float = 1f, val windowH: Float = 1f, val viewX: Float = 0f, val viewY: Float = 0f, val viewW: Float = 1f, val viewH: Float = 1f,
        val world: Way = Way(), val clip: FloatArray? = null, val x: Float = 0f, val y: Float = 0f, val back: Boolean = false,
    )

    private var s = State()
    private val kept = ArrayList<State>()
    private val things = HashMap<Int, Any?>()
    private var toPaper = Way()
    /** Of the device that the commands were meant for. */
    private var perMillimetre = 3.78f
    private var way = Way()
    private lateinit var pen: Pen
    private var route: Route? = null
    private var isOpen = false
    private val done = ArrayList<Pair<FloatArray?, () -> Unit>>()
    /** A picture of which only the dark parts are drawn, until it is known whether another one belongs into them. */
    private var mask: Mask? = null
    private class Mask(val image: Pixels, val box: FloatArray)
    private var pixels = 0L

    private fun u8(at: Int) = if (at in b.indices) b[at].toInt() and 0xFF else 0
    private fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
    private fun i16(at: Int) = u16(at).toShort().toInt()
    private fun i32(at: Int) = u16(at) or (u16(at + 2) shl 16)
    private fun f32(at: Int) = Float.fromBits(i32(at)).let { if (it.isFinite()) it.coerceIn(-1e6f, 1e6f) else 0f }
    private fun colour(at: Int) = Styles.BLACK or (u8(at) shl 16) or (u8(at + 1) shl 8) or u8(at + 2)

    /** Width divided by height, or null when the file does not say it. */
    val shape: Float? get() {
        val (w, h) = if (isNew) (i32(32) - i32(24)).toFloat() to (i32(36) - i32(28)).toFloat() else if (i32(0) == PLACED) (i16(10) - i16(6)).toFloat() to (i16(12) - i16(8)).toFloat() else return null
        return if (w > 0 && h > 0) w / h else null
    }

    /** Draws everything into [w] × [h]. */
    fun draw(pen: Pen, w: Float, h: Float) {
        this.pen = pen
        s = State(); kept.clear(); things.clear(); done.clear(); route = null; isOpen = false; mask = null; pixels = 0
        if (isNew) commands(w, h) else oldCommands(w, h)
        unmask()
        // Neighbours that are cut alike are drawn at once.
        var i = 0
        while (i < done.size) {
            val clip = done[i].first
            var to = i
            while (to < done.size && done[to].first.let { it === clip || it != null && clip != null && it.contentEquals(clip) }) to++
            val part = done.subList(i, to)
            if (clip == null) part.forEach { it.second() } else if (clip[2] > clip[0] && clip[3] > clip[1]) pen.within(clip[0], clip[1], clip[2], clip[3]) { part.forEach { it.second() } }
            i = to
        }
        done.clear()
    }

    private fun later(what: () -> Unit) { if (done.size < MOST_COMMANDS) done += s.clip to what }

    // ---- Places -------------------------------------------------------------------------------

    private fun moved() {
        val page = if (!isNew) Way(1 / s.windowW, 0f, 0f, 1 / s.windowH, -s.windowX / s.windowW, -s.windowY / s.windowH) else {
            val (sx, sy) = when (s.mode) {
                1 -> 1f to 1f
                2 -> perMillimetre / 10 to -perMillimetre / 10
                3 -> perMillimetre / 100 to -perMillimetre / 100
                4 -> perMillimetre * 0.254f to -perMillimetre * 0.254f
                5 -> perMillimetre * 0.0254f to -perMillimetre * 0.0254f
                6 -> perMillimetre * 25.4f / 1440 to -perMillimetre * 25.4f / 1440
                else -> s.viewW / s.windowW to s.viewH / s.windowH
            }
            Way(sx, 0f, 0f, sy, s.viewX - s.windowX * sx, s.viewY - s.windowY * sy)
        }
        way = s.world.then(page).then(toPaper)
    }

    private fun set(new: State) { s = new; moved() }
    private fun size(v: Float) = if (v == 0f) 1f else v

    private fun box(l: Float, t: Float, r: Float, b: Float): FloatArray {
        val xs = floatArrayOf(way.x(l, t), way.x(r, t), way.x(l, b), way.x(r, b))
        val ys = floatArrayOf(way.y(l, t), way.y(r, t), way.y(l, b), way.y(r, b))
        return floatArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
    }

    private fun cut(to: FloatArray) { s = s.copy(clip = s.clip?.let { c -> floatArrayOf(max(c[0], to[0]), max(c[1], to[1]), min(c[2], to[2]), min(c[3], to[3])) } ?: to) }

    // ---- Lines and grounds --------------------------------------------------------------------

    private fun stroke(): Stroke? {
        val p = s.pen
        val kind = p.style and 15
        if (kind == 5) return null
        return Stroke(p.colour, max(p.width * way.size, 0.7f), when (kind) { 1 -> floatArrayOf(4f, 2f); 2 -> floatArrayOf(1f, 2f); 3 -> floatArrayOf(4f, 2f, 1f, 2f); 4 -> floatArrayOf(4f, 2f, 1f, 2f, 1f, 2f); else -> null })
    }

    /** Draws what [build] makes, or adds it to the outline that is being collected. */
    private fun shape(filled: Boolean, build: Route.() -> Unit) {
        unmask()
        val open = route.takeIf { isOpen }
        if (open != null) { if (open.size < MOST_POINTS) open.build(); return }
        val r = Route(!s.winding).apply(build)
        val fill = if (filled) s.brush.colour?.let(::Ground) else null
        val line = stroke()
        if (r.size > 0 && (fill != null || line != null)) later { pen.draw(r, fill, line) }
    }

    private fun Route.to(x: Float, y: Float, first: Boolean = false) { if (first) move(way.x(x, y), way.y(x, y)) else line(way.x(x, y), way.y(x, y)) }
    private fun Route.bend(p: FloatArray) { curve(way.x(p[0], p[1]), way.y(p[0], p[1]), way.x(p[2], p[3]), way.y(p[2], p[3]), way.x(p[4], p[5]), way.y(p[4], p[5])) }

    /** Lines from one point to the next one. */
    private fun lines(p: FloatArray, closed: Boolean) = shape(closed) { line(p, closed) }
    private fun Route.line(p: FloatArray, closed: Boolean) {
        for (i in 0 until p.size - 1 step 2) to(p[i], p[i + 1], i == 0)
        if (closed && p.isNotEmpty()) close()
    }

    /** From where the last line has ended. */
    private fun onward(p: FloatArray, bent: Boolean) {
        if (p.size < 2) return
        val begins = !isOpen || route?.kinds.isNullOrEmpty()
        shape(false) {
            if (begins) to(s.x, s.y, true)
            if (bent) for (i in 0..p.size - 6 step 6) bend(p.copyOfRange(i, i + 6)) else for (i in 0 until p.size - 1 step 2) to(p[i], p[i + 1])
        }
        s = s.copy(x = p[p.size - 2], y = p[p.size - 1])
    }

    private fun bent(p: FloatArray) { if (p.size >= 8) shape(false) { to(p[0], p[1], true); for (i in 2..p.size - 6 step 6) bend(p.copyOfRange(i, i + 6)) } }

    private fun ellipse(l: Float, t: Float, r: Float, b: Float) = shape(true) { round(l, t, r, b, 0f, 360f, true); close() }

    /** In the space of the commands, so that it is turned as they say. Angles in degrees, downwards. */
    private fun Route.round(l: Float, t: Float, r: Float, b: Float, from: Float, sweep: Float, begins: Boolean) {
        val own = Route().arc((l + r) / 2, (t + b) / 2, (r - l) / 2, (b - t) / 2, from, sweep, begins)
        own.each { k, p, i -> if (k == 'C') bend(p.copyOfRange(i, i + 6)) else to(p[i], p[i + 1], k == 'M' && begins) }
    }

    /** @param end 0 for a line, 1 for a chord and 2 for a slice */
    private fun arc(l: Float, t: Float, r: Float, b: Float, x1: Float, y1: Float, x2: Float, y2: Float, end: Int) = shape(end > 0) {
        val rx = size(abs(r - l) / 2)
        val ry = size(abs(b - t) / 2)
        fun angle(x: Float, y: Float) = atan2((y - (t + b) / 2) / ry, (x - (l + r) / 2) / rx) * 180 / PI.toFloat()
        val from = angle(x1, y1)
        // Backwards, unless it is said otherwise.
        var sweep = angle(x2, y2) - from
        val right = s.back
        if (right) { if (sweep <= 0) sweep += 360 } else if (sweep >= 0) sweep -= 360
        round(min(l, r), min(t, b), max(l, r), max(t, b), from, sweep, true)
        if (end == 2) to((l + r) / 2, (t + b) / 2)
        if (end > 0) close()
    }

    private fun roundRect(l: Float, t: Float, r: Float, b: Float, w: Float, h: Float) = shape(true) {
        val x = min(abs(w), abs(r - l)) / 2
        val y = min(abs(h), abs(b - t)) / 2
        val (x0, x1) = min(l, r) to max(l, r)
        val (y0, y1) = min(t, b) to max(t, b)
        round(x1 - 2 * x, y0, x1, y0 + 2 * y, -90f, 90f, true)
        round(x1 - 2 * x, y1 - 2 * y, x1, y1, 0f, 90f, false)
        round(x0, y1 - 2 * y, x0 + 2 * x, y1, 90f, 90f, false)
        round(x0, y0, x0 + 2 * x, y0 + 2 * y, 180f, 90f, false)
        close()
    }

    private fun rectangle(l: Float, t: Float, r: Float, b: Float) = lines(floatArrayOf(l, t, r, t, r, b, l, b), true)

    /** Fills or draws the outline that was collected. */
    private fun outline(filled: Boolean, drawn: Boolean) {
        val r = route ?: return
        route = null
        val fill = if (filled) s.brush.colour?.let(::Ground) else null
        val line = if (drawn) stroke() else null
        if (r.size > 0 && (fill != null || line != null)) later { pen.draw(r, fill, line) }
    }

    /** A rectangle in the colour of the brush, or as the command [how] says. */
    private fun patch(l: Float, t: Float, w: Float, h: Float, how: Int) {
        val c = when (how) { 0x42 -> Styles.BLACK; 0xFF0062 -> Styles.WHITE; 0xF00021 -> s.brush.colour; else -> null } ?: return
        unmask()
        val p = floatArrayOf(l, t, l + w, t, l + w, t + h, l, t + h)
        val r = Route().apply { line(p, true) }
        later { pen.draw(r, Ground(c), null) }
    }

    // ---- Words --------------------------------------------------------------------------------

    /** @param gaps how far each letter leads to the next one, or null */
    private fun write(text: String, atX: Float, atY: Float, gaps: FloatArray?) {
        if (text.isEmpty()) return
        unmask()
        val f = s.font
        val high = way.high
        // A height below zero is that of the letters, one above it that of the line.
        val size = (if (f.height == 0f) 13f else if (f.height < 0) -f.height else f.height / 1.17f) * high / Pen.PX
        if (size < 0.5f) return
        val letters = Letters(size.coerceAtMost(2000f), f.weight >= 600, f.italic, s.ink, Styles.kind(f.name), f.underline)
        val shown = if (f.isSigns) buildString { for (c in text) append(OldSigns.meaning(if (OldSigns.isSigns(f.name)) f.name else "Symbol", c.code and 0xFF) ?: c) } else text
        val turn = f.turn - atan2(way.b, way.a) * 180 / PI.toFloat()
        val rad = turn * PI.toFloat() / 180
        val across = way.size
        val wide = gaps?.sum()?.times(across)?.takeIf { it > 0 } ?: pen.width(shown, letters)
        val (fromX, fromY) = if (s.align and 1 != 0) s.x to s.y else atX to atY
        val back = when (s.align and 6) { 2 -> wide; 6 -> wide / 2; else -> 0f }
        val down = when (s.align and 24) { 24 -> 0f; 8 -> -pen.depth(letters); else -> pen.rise(letters) }
        val x = way.x(fromX, fromY) - back * kotlin.math.cos(rad) + down * kotlin.math.sin(rad)
        val y = way.y(fromX, fromY) + back * kotlin.math.sin(rad) + down * kotlin.math.cos(rad)
        fun at(far: Float, part: String) { if (part.isNotBlank()) later { pen.write(part, x + far * kotlin.math.cos(rad), y - far * kotlin.math.sin(rad), letters, turn) } }
        if (s.isOpaque && turn == 0f) { val c = s.ground; later { pen.draw(Route().rect(x, y - pen.rise(letters), x + wide, y + pen.depth(letters)), Ground(c), null) } }
        if (gaps == null || shown.length != gaps.size) at(0f, shown) else {
            // Word by word, so that other letters than those that were meant do not add up to another width.
            var far = 0f
            var i = 0
            while (i < shown.length) {
                var to = i + 1
                while (to < shown.length && (shown[to] != ' ' && shown[to - 1] != ' ')) to++
                at(far, shown.substring(i, to))
                while (i < to) far += gaps[i++] * across
            }
        }
        if (s.align and 1 != 0) s = s.copy(x = s.x + wide / size(across))
    }

    private fun font(at: Int, wide: Boolean): Font {
        fun n(k: Int) = if (wide) i32(at + 4 * k) else i16(at + 2 * k)
        val rest = at + if (wide) 20 else 10
        val name = buildString { for (i in 0 until 32) { val c = if (wide) u16(rest + 8 + 2 * i) else u8(rest + 8 + i); if (c == 0) break; append(c.toChar()) } }
        return Font(n(0).toFloat(), n(2) / 10f, n(4), u8(rest) != 0, u8(rest + 1) != 0, u8(rest + 3), name)
    }

    // ---- Pictures within ----------------------------------------------------------------------

    /** Brings the picture that waited for another one. */
    private fun unmask() {
        val m = mask ?: return
        mask = null
        // White changes nothing in such a picture.
        val c = IntArray(m.image.colours.size) { i -> if (m.image.colours[i] and 0xFFFFFF == 0xFFFFFF) 0 else m.image.colours[i] }
        place(Pixels(m.image.width, m.image.height, c), m.box)
    }

    private fun place(p: Pixels, box: FloatArray) = later { pen.picture(p.png(), box[0], box[1], box[2], box[3]) }

    /** @param how the way in which it is laid over what is there */
    private fun picture(p: Pixels?, to: FloatArray, how: Int) {
        if (p == null) return
        val waiting = mask
        when (how) {
            // First a mask, white where nothing shall change, and then what belongs into its black parts.
            0x8800C6 -> { unmask(); mask = Mask(p, to) }
            0xEE0086, 0x660046 -> {
                if (waiting != null && waiting.image.width == p.width && waiting.image.height == p.height && waiting.box.contentEquals(to)) {
                    mask = null
                    place(Pixels(p.width, p.height, IntArray(p.colours.size) { i -> if (waiting.image.colours[i] and 0xFFFFFF == 0xFFFFFF) 0 else p.colours[i] }), to)
                } else {
                    unmask()
                    place(Pixels(p.width, p.height, IntArray(p.colours.size) { i -> if (p.colours[i] and 0xFFFFFF == 0) 0 else p.colours[i] }), to)
                }
            }
            else -> { unmask(); place(p, to) }
        }
    }

    /** The part of a picture of dots that begins at [head] and has its dots at [data]. A new one for each use, so the sum of all is limited. */
    private fun dots(head: Int, data: Int, alpha: Boolean = false, part: IntArray? = null): Pixels? {
        val p = runCatching { Pixels.read(b, head, data, alpha, part, MOST_PIXELS - pixels) }.getOrNull() ?: return null
        pixels += p.colours.size
        return p
    }

    // ---- EMF ----------------------------------------------------------------------------------

    private fun points(at: Int, count: Int, small: Boolean, end: Int): FloatArray {
        val step = if (small) 4 else 8
        val n = count.coerceIn(0, max(0, end - at) / step)
        return FloatArray(n * 2) { i -> if (small) i16(at + 2 * i).toFloat() else i32(at + 4 * i).toFloat() }
    }

    private fun commands(w: Float, h: Float) {
        // The frame is in hundredths of millimetres, all else in dots of a device that is described, too.
        val across = i32(72) / size(i32(80).toFloat())
        val down = i32(76) / size(i32(84).toFloat())
        perMillimetre = across.takeIf { it > 0 } ?: 3.78f
        var l = i32(24) / 100f * across
        var t = i32(28) / 100f * down
        var wide = (i32(32) - i32(24)) / 100f * across
        var high = (i32(36) - i32(28)) / 100f * down
        if (wide <= 0 || high <= 0) { l = i32(8).toFloat(); t = i32(12).toFloat(); wide = size((i32(16) - i32(8)).toFloat()); high = size((i32(20) - i32(12)).toFloat()) }
        toPaper = Way(w / wide, 0f, 0f, h / high, -l * w / wide, -t * h / high)
        moved()
        var at = 0
        var left = MOST_COMMANDS
        while (at + 8 <= b.size && left-- > 0) {
            val size = i32(at + 4)
            if (size < 8 || size > b.size - at || i32(at) == 14) break
            command(i32(at), at + 8, at + size)
            at += size
        }
    }

    private fun command(kind: Int, p: Int, end: Int) {
        fun n(i: Int) = i32(p + 4 * i).toFloat()
        when (kind) {
            2, 85 -> bent(points(p + 20, i32(p + 16), kind == 85, end))
            3, 86 -> lines(points(p + 20, i32(p + 16), kind == 86, end), true)
            4, 87 -> lines(points(p + 20, i32(p + 16), kind == 87, end), false)
            5, 88 -> onward(points(p + 20, i32(p + 16), kind == 88, end), true)
            6, 89 -> onward(points(p + 20, i32(p + 16), kind == 89, end), false)
            7, 8, 90, 91 -> {
                val many = i32(p + 16).coerceIn(0, (end - p) / 4)
                val closed = kind == 8 || kind == 91
                val small = kind >= 90
                var at = p + 24 + 4 * many
                shape(closed) { for (i in 0 until many) { val part = points(at, i32(p + 24 + 4 * i), small, end); line(part, closed); at += part.size * if (small) 2 else 4 } }
            }
            9 -> set(s.copy(windowW = size(n(0)), windowH = size(n(1))))
            10 -> set(s.copy(windowX = n(0), windowY = n(1)))
            11 -> set(s.copy(viewW = size(n(0)), viewH = size(n(1))))
            12 -> set(s.copy(viewX = n(0), viewY = n(1)))
            17 -> set(s.copy(mode = i32(p)))
            18 -> s = s.copy(isOpaque = i32(p) == 2)
            19 -> s = s.copy(winding = i32(p) == 2)
            22 -> s = s.copy(align = i32(p))
            24 -> s = s.copy(ink = colour(p))
            25 -> s = s.copy(ground = colour(p))
            27 -> { s = s.copy(x = n(0), y = n(1)); route?.takeIf { isOpen }?.to(s.x, s.y, true) }
            30 -> cut(box(n(0), n(1), n(2), n(3)))
            31 -> set(s.copy(viewW = size(s.viewW * n(0) / size(n(1))), viewH = size(s.viewH * n(2) / size(n(3)))))
            32 -> set(s.copy(windowW = size(s.windowW * n(0) / size(n(1))), windowH = size(s.windowH * n(2) / size(n(3)))))
            33 -> if (kept.size < 500) kept += s
            34 -> restore(i32(p))
            35 -> set(s.copy(world = way(p)))
            36 -> set(s.copy(world = when (i32(p + 24)) { 1 -> Way(); 2 -> way(p).then(s.world); 3 -> s.world.then(way(p)); else -> way(p) }))
            37 -> select(i32(p))
            38 -> things[i32(p)] = PenOf(i32(p + 4), n(2), colour(p + 16))
            39 -> things[i32(p)] = brush(i32(p + 4), colour(p + 8))
            40 -> things.remove(i32(p))
            42 -> ellipse(n(0), n(1), n(2), n(3))
            43 -> rectangle(n(0), n(1), n(2), n(3))
            44 -> roundRect(n(0), n(1), n(2), n(3), n(4), n(5))
            45, 46, 47 -> arc(n(0), n(1), n(2), n(3), n(4), n(5), n(6), n(7), kind - 45)
            54 -> onward(floatArrayOf(n(0), n(1)), false)
            57 -> s = s.copy(back = i32(p) == 2)
            59 -> { unmask(); route = Route(!s.winding); isOpen = true }
            60 -> isOpen = false
            61 -> route?.takeIf { isOpen && it.kinds.isNotEmpty() }?.close()
            62 -> outline(true, false)
            63 -> outline(true, true)
            64 -> outline(false, true)
            67 -> route?.let { r -> route = null; if (r.size > 0) r.bounds().let { if (i32(p) == 5) s = s.copy(clip = it) else cut(it) } }
            68 -> { route = null; isOpen = false }
            75 -> {
                val whole = i32(p) < 16 + 32 || p + 8 + 32 > end
                // A cut is kept in dots of the device.
                if (whole) { if (i32(p + 4) == 5) s = s.copy(clip = null) } else {
                    val q = p + 8 + 16
                    val c = floatArrayOf(toPaper.x(i32(q).toFloat(), 0f), toPaper.y(0f, i32(q + 4).toFloat()), toPaper.x(i32(q + 8).toFloat(), 0f), toPaper.y(0f, i32(q + 12).toFloat()))
                    when (i32(p + 4)) { 5 -> s = s.copy(clip = c); 1 -> cut(c) }
                }
            }
            76, 77 -> {
                val to = box(n(4), n(5), n(4) + n(6), n(5) + n(7))
                val how = i32(p + 32)
                val head = i32(p + 76)
                if (head <= 0 || i32(p + 80) <= 0) patch(n(4), n(5), n(6), n(7), how) else
                    picture(dots(p - 8 + head, p - 8 + i32(p + 84), part = if (kind == 77) intArrayOf(i32(p + 36), i32(p + 40), i32(p + 92), i32(p + 96)) else intArrayOf(i32(p + 36), i32(p + 40), i32(p + 24), i32(p + 28))), to, how)
            }
            80 -> picture(dots(p - 8 + i32(p + 40), p - 8 + i32(p + 48)), box(n(4), n(5), n(4) + n(8), n(5) + n(9)), 0xCC0020)
            81 -> picture(dots(p - 8 + i32(p + 40), p - 8 + i32(p + 48), part = intArrayOf(i32(p + 24), i32(p + 28), i32(p + 32), i32(p + 36)).also { flip(it, p - 8 + i32(p + 40)) }), box(n(4), n(5), n(4) + n(16), n(5) + n(17)), i32(p + 60))
            82 -> things[i32(p)] = font(p + 4, true)
            83, 84 -> {
                val count = i32(p + 36).coerceIn(0, (end - p) / if (kind == 84) 2 else 1)
                val at = p - 8 + i32(p + 40)
                val how = i32(p + 44)
                if (at < 0 || at > end) return
                if (how and 2 != 0) { val c = s.ground; val r = box(n(12), n(13), n(14), n(15)); unmask(); if (r[2] > r[0]) later { pen.draw(Route().rect(r[0], r[1], r[2], r[3]), Ground(c), null) } }
                // Numbers of the shapes of letters in a font that is not here say nothing.
                if (how and 0x10 != 0) return
                val text = if (kind == 84) buildString { for (i in 0 until count) append(u16(at + 2 * i).toChar()) } else String(b, at.coerceAtMost(b.size), min(count, b.size - at).coerceAtLeast(0), s.font.text)
                val gaps = p - 8 + i32(p + 64)
                val pairs = if (how and 0x2000 != 0) 8 else 4
                write(text, n(7), n(8), if (i32(p + 64) > 0 && gaps + pairs * count <= end && text.length == count) FloatArray(count) { i32(gaps + pairs * it).toFloat() } else null)
            }
            94 -> things[i32(p)] = Brush(dots(p - 8 + i32(p + 8), p - 8 + i32(p + 16))?.mean() ?: Inks.GREY)
            93 -> things[i32(p)] = Brush(Inks.GREY)
            95 -> things[i32(p)] = PenOf(i32(p + 20), n(6), colour(p + 32))
            108 -> {
                val how = i32(p + 12)
                val at = p + 28 + if (how and 0x100 != 0) 0 else 16
                val count = i32(p + 8).coerceIn(0, max(0, end - at))
                if (how and 0x10 == 0) write(if (how and 0x200 != 0) String(b, at, min(count, b.size - at).coerceAtLeast(0), s.font.text) else buildString { for (i in 0 until min(count, (end - at) / 2)) append(u16(at + 2 * i).toChar()) }, n(0), n(1), null)
            }
            114, 116 -> {
                if (i32(p + 76) > 0) picture(dots(p - 8 + i32(p + 76), p - 8 + i32(p + 84), alpha = kind == 114 && u8(p + 35) == 1, part = intArrayOf(i32(p + 36), i32(p + 40), i32(p + 92), i32(p + 96))), box(n(4), n(5), n(4) + n(6), n(5) + n(7)), 0xCC0020)
            }
        }
    }

    /** Such a command counts the lines of a picture from below. */
    private fun flip(part: IntArray, head: Int) { val high = i32(head + 8); if (high > 0) part[1] = high - part[1] - part[3] }

    private fun way(at: Int) = Way(f32(at), f32(at + 4), f32(at + 8), f32(at + 12), f32(at + 16), f32(at + 20))
    private fun brush(style: Int, colour: Int) = Brush(when (style) { 1 -> null; 2 -> Styles.mix(colour, s.ground, 0.3f); else -> colour })

    private fun restore(steps: Int) {
        val to = if (steps < 0) kept.size + steps else steps - 1
        if (to !in kept.indices) return
        val old = kept[to]
        while (kept.size > to) kept.removeAt(kept.size - 1)
        set(old)
    }

    private fun select(n: Int) {
        // Some things are always there.
        val thing = if (n < 0) when (n and 0xFF) {
            0 -> Brush(Styles.WHITE); 1 -> Brush(0xFFC0C0C0.toInt()); 2 -> Brush(0xFF808080.toInt()); 3 -> Brush(0xFF404040.toInt()); 4 -> Brush(Styles.BLACK); 5 -> Brush(null)
            6 -> PenOf(0, 0f, Styles.WHITE); 7 -> PenOf(0, 0f, Styles.BLACK); 8 -> PenOf(5, 0f, 0); in 10..17 -> State().font; else -> null
        } else things[n]
        when (thing) { is PenOf -> s = s.copy(pen = thing); is Brush -> s = s.copy(brush = thing); is Font -> s = s.copy(font = thing) }
    }

    // ---- WMF ----------------------------------------------------------------------------------

    private fun oldCommands(w: Float, h: Float) {
        toPaper = Way(w, 0f, 0f, h)
        var at = 0
        if (i32(0) == PLACED) {
            s = s.copy(windowX = i16(6).toFloat(), windowY = i16(8).toFloat(), windowW = size((i16(10) - i16(6)).toFloat()), windowH = size((i16(12) - i16(8)).toFloat()))
            at = 22
        }
        moved()
        at += u16(at + 2).coerceIn(9, 32) * 2
        var left = MOST_COMMANDS
        while (at + 6 <= b.size && left-- > 0) {
            val size = i32(at).toLong() * 2
            val kind = u16(at + 4)
            if (size < 6 || size > b.size - at || kind == 0) break
            oldCommand(kind, at + 6, at + size.toInt())
            at += size.toInt()
        }
    }

    /** A new thing takes the first free number. */
    private fun keep(thing: Any) { var n = 0; while (n in things) n++; things[n] = thing }

    private fun oldCommand(kind: Int, p: Int, end: Int) {
        fun n(i: Int) = i16(p + 2 * i).toFloat()
        fun points(at: Int, count: Int) = points(at, count, true, end)
        when (kind) {
            0x201 -> s = s.copy(ground = colour(p))
            0x102 -> s = s.copy(isOpaque = u16(p) == 2)
            0x106 -> s = s.copy(winding = u16(p) == 2)
            0x209 -> s = s.copy(ink = colour(p))
            0x12E -> s = s.copy(align = u16(p))
            0x20B -> set(s.copy(windowX = n(1), windowY = n(0)))
            0x20C -> set(s.copy(windowW = size(n(1)), windowH = size(n(0))))
            0x20F -> set(s.copy(windowX = s.windowX + n(1), windowY = s.windowY + n(0)))
            0x213 -> onward(floatArrayOf(n(1), n(0)), false)
            0x214 -> s = s.copy(x = n(1), y = n(0))
            0x416 -> cut(box(n(3), n(2), n(1), n(0)))
            0x12C -> s = s.copy(clip = null)
            0x1E -> if (kept.size < 500) kept += s
            0x127 -> restore(i16(p))
            0x12D -> select(u16(p))
            0x1F0 -> things.remove(u16(p))
            0x2FA -> keep(PenOf(u16(p), n(1), colour(p + 6)))
            0x2FB -> keep(font(p, false))
            0x2FC -> keep(brush(u16(p), colour(p + 2)))
            0x142 -> keep(Brush(dots(p + 4, -1)?.mean() ?: Inks.GREY))
            0x1F9 -> keep(Brush(Inks.GREY))
            0xF7, 0x6FF -> keep(Unit)
            0x324, 0x325 -> lines(points(p + 2, u16(p)), kind == 0x324)
            0x538 -> {
                val many = u16(p)
                var at = p + 2 + 2 * many
                shape(true) { for (i in 0 until many) { if (at >= end) break; val part = points(at, u16(p + 2 + 2 * i)); line(part, true); at += part.size * 2 } }
            }
            0x418 -> ellipse(n(3), n(2), n(1), n(0))
            0x41B -> rectangle(n(3), n(2), n(1), n(0))
            0x61C -> roundRect(n(5), n(4), n(3), n(2), n(1), n(0))
            0x817, 0x830, 0x81A -> arc(n(7), n(6), n(5), n(4), n(3), n(2), n(1), n(0), when (kind) { 0x817 -> 0; 0x830 -> 1; else -> 2 })
            0x521 -> { val count = u16(p); val at = p + 2; val q = at + (count + 1) / 2 * 2; if (q + 4 <= end) write(String(b, at, count, s.font.text), i16(q + 2).toFloat(), i16(q).toFloat(), null) }
            0xA32 -> {
                val count = u16(p + 4)
                val how = u16(p + 6)
                val at = p + 8 + if (how and 6 != 0) 8 else 0
                if (at + count > end) return
                if (how and 2 != 0) { val c = s.ground; val r = box(n(4), n(5), n(6), n(7)); unmask(); later { pen.draw(Route().rect(r[0], r[1], r[2], r[3]), Ground(c), null) } }
                val text = String(b, at, count, s.font.text)
                val gaps = at + (count + 1) / 2 * 2
                write(text, n(1), n(0), if (gaps + 2 * count <= end && text.length == count) FloatArray(count) { i16(gaps + 2 * it).toFloat() } else null)
            }
            0x61D -> patch(n(5), n(4), n(3), n(2), i32(p))
            0x940 -> if (end - p > 24) picture(dots(p + 16, -1), box(n(7), n(6), n(7) + n(5), n(6) + n(4)), i32(p)) else patch(n(8), n(7), n(6), n(5), i32(p))
            0xB41 -> if (end - p > 28) picture(dots(p + 20, -1, part = intArrayOf(i16(p + 10), i16(p + 8), i16(p + 6), i16(p + 4))), box(n(9), n(8), n(9) + n(7), n(8) + n(6)), i32(p)) else patch(n(9), n(8), n(7), n(6), i32(p))
            0xF43 -> picture(dots(p + 22, -1, part = intArrayOf(i16(p + 12), i16(p + 10), i16(p + 8), i16(p + 6)).also { flip(it, p + 22) }), box(n(10), n(9), n(10) + n(8), n(9) + n(7)), i32(p))
            0xD33 -> picture(dots(p + 18, -1), box(n(8), n(7), n(8) + n(6), n(7) + n(5)), 0xCC0020)
        }
    }

    companion object {
        private const val PLACED = 0x9AC6CDD7.toInt()
        private const val MOST_COMMANDS = 200_000
        private const val MOST_POINTS = 2_000_000
        private const val MOST_PIXELS = 16_000_000L
        private const val MOST_BYTES = 64 shl 20
        private val CHARSETS = mapOf(128 to "Shift_JIS", 129 to "EUC-KR", 134 to "GBK", 136 to "Big5", 161 to "windows-1253", 162 to "windows-1254", 163 to "windows-1258", 177 to "windows-1255", 178 to "windows-1256", 186 to "windows-1257", 204 to "windows-1251", 222 to "windows-874", 238 to "windows-1250")

        /** What [bytes] are, or null when they are another kind of picture. */
        fun of(bytes: ByteArray): Metafile? {
            val b = if (bytes.size > 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) runCatching { GZIPInputStream(bytes.inputStream()).use { it.upTo(MOST_BYTES) } }.getOrNull() ?: return null else bytes
            fun i32(at: Int) = (0..3).fold(0) { n, i -> n or ((b[at + i].toInt() and 0xFF) shl 8 * i) }
            return when {
                b.size >= 88 && i32(0) == 1 && i32(40) == 0x464D4520 -> Metafile(b, true)
                b.size >= 40 && i32(0) == PLACED || b.size >= 24 && i32(0).let { it == 0x90001 || it == 0x90002 } && i32(4) and 0xFFFF in intArrayOf(0x100, 0x300) -> Metafile(b, false)
                else -> null
            }
        }
    }
}
