package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.table.XmlScanner.Node
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Reads what lies over the cells of a sheet since Excel 2007, in a text or on a slide.
 * @param target the path of a part of the file, by the name that the drawing has for it
 * @param chart reads a chart at a path
 * @param picture fetches the bytes at a path
 * @param words what is written in a shape, when it is not the usual text of a drawing, or what is in a frame that has no chart
 * @param control what the sheet says about a button or a box to tick, by the number of its shape
 * @param formats the "fmtScheme" of the theme, whose fills, lines and shadows shapes can name by their numbers
 * @param under the shapes whose place and look one takes over where it says nothing itself, the nearest one first
 */
internal class DrawingReader(
    private val inks: Inks, private val target: (String) -> String?, private val chart: (String) -> Chart?, private val picture: (String) -> ByteArray?, private val words: (Node, Form, w: Float, h: Float) -> Drawing.Content? = { _, _, _, _ -> null },
    private val control: (Int) -> Node? = { null }, private val formats: Node? = null, private val under: (Node) -> List<Node> = { emptyList() },
) {
    /** The shape of something, with the values that are adjusted. */
    class Form(val name: String, val own: Geometry?, val adjust: Map<String, Float>) {
        /** Where the words are in [w] × [h]. */
        fun room(w: Float, h: Float) = (own ?: Geometry.of(name)).at(w, h, adjust).second
    }

    private val dark = inks.named("tx1") ?: Styles.BLACK
    /** Whether something is drawn, but not in its true colours. */
    var isOdd = false
        private set
    /** What could not be understood. */
    var lost = 0
        private set

    fun read(root: Node): List<Drawing> {
        val all = ArrayList<Drawing>()
        for (a in root.children) {
            if (all.size >= MOST || !a.name.endsWith("Anchor")) continue
            val anchor = anchor(a) ?: continue
            for (thing in a.children) {
                val parts = ArrayList<Drawing.Part>()
                part(thing, Frame.WHOLE, parts, 0)
                if (parts.isNotEmpty()) all += Drawing(anchor, parts, thing.child("nvPicPr")?.child("cNvPr").let { it ?: thing.children.firstOrNull { n -> n.name.startsWith("nv") }?.child("cNvPr") }?.let { it["descr"] ?: it["name"] }.orEmpty())
            }
        }
        return all
    }

    /** One thing alone that others say the place of. Empty when nothing of it is known. */
    fun one(thing: Node): List<Drawing.Part> = ArrayList<Drawing.Part>().also { part(thing, Frame.WHOLE, it, 0) }

    /** Things with places of their own on something that is [wide] × [high], in the units of the file. */
    fun all(things: List<Node>, wide: Double, high: Double): List<Drawing.Part> = ArrayList<Drawing.Part>().also { for (t in things) part(t, Frame(0f, 0f, 1f, 1f, 0.0, 0.0, wide, high), it, 0) }

    private fun anchor(a: Node): Anchor? {
        fun px(v: String?) = (v?.toLongOrNull() ?: 0L).coerceIn(-100_000_000L, 1_000_000_000L) / EMU
        fun spot(n: Node?, row: Boolean): Spot? = n?.child(if (row) "row" else "col")?.text?.trim()?.toIntOrNull()?.takeIf { it in 0 until Names.MOST_ROWS }?.let { Spot(it, px(n.child(if (row) "rowOff" else "colOff")?.text?.trim())) }
        val from = a.child("from")
        val size = a.child("ext")
        val pos = a.child("pos")
        if (pos != null) return Anchor(Free(px(pos["x"])), Free(px(pos["y"])), null, null, px(size?.get("cx")), px(size?.get("cy")))
        val left = spot(from, false) ?: return null
        val top = spot(from, true) ?: return null
        val to = a.child("to")
        val right = spot(to, false)
        val bottom = spot(to, true)
        return if (right != null && bottom != null) Anchor(left, top, right, bottom) else Anchor(left, top, null, null, px(size?.get("cx")), px(size?.get("cy")))
    }

    /** Where the parts of a group are in the whole.
     *  @property ground what those are filled with that take it from their group */
    private class Frame(val x: Float, val y: Float, val w: Float, val h: Float, val fromX: Double, val fromY: Double, val overX: Double, val overY: Double, val flipX: Boolean = false, val flipY: Boolean = false, val ground: Node? = null) {
        fun x(v: Double, wide: Float) = (((v - fromX) / overX).toFloat() * w).let { if (flipX) x + w - it - wide else x + it }
        fun y(v: Double, high: Float) = (((v - fromY) / overY).toFloat() * h).let { if (flipY) y + h - it - high else y + it }
        fun w(v: Double) = (v / overX).toFloat() * w
        fun h(v: Double) = (v / overY).toFloat() * h

        companion object {
            val WHOLE = Frame(0f, 0f, 1f, 1f, 0.0, 0.0, 0.0, 0.0)
        }
    }

    private fun part(n: Node, f: Frame, to: MutableList<Drawing.Part>, depth: Int) {
        if (to.size > MOST || depth > 10) return
        val all = listOf(n) + under(n)
        val own = all.firstNotNullOfOrNull { when (it.name) { "graphicFrame" -> it.child("xfrm"); "grpSp", "wgp" -> it.at("grpSpPr", "xfrm"); else -> it.at("spPr", "xfrm") } }
        fun num(tag: String, key: String) = own?.child(tag)?.get(key)?.real() ?: 0.0
        // The anchor says where the outermost one is; only those in groups or on a slide have places of their own.
        val inside = f !== Frame.WHOLE && own != null
        val w = if (inside) f.w(num("ext", "cx")) else 1f
        val h = if (inside) f.h(num("ext", "cy")) else 1f
        val x = if (inside) f.x(num("off", "x"), w) else 0f
        val y = if (inside) f.y(num("off", "y"), h) else 0f
        val flipX = (own?.flag("flipH") == true) != f.flipX
        val flipY = (own?.flag("flipV") == true) != f.flipY
        val turn = (own?.float("rot") ?: 0f) / 60_000 * if (f.flipX != f.flipY) -1 else 1
        fun add(c: Drawing.Content, turn: Float = 0f) { to += Drawing.Part(c, x, y, w, h, turn, flipX, flipY) }
        val name = n.children.firstOrNull { it.name.startsWith("nv") }?.child("cNvPr")
        // Things to press or tick are hidden here, so that programs that do not know them leave them out.
        if (name?.flag("hidden") == true) { name.int("id")?.let(control)?.let { control(it, n) }?.let(::add); return }
        when (n.name) {
            "graphicFrame", "chart" -> {
                val link = (if (n.name == "chart") n else n.find("chart"))?.get("id")
                val c = if (link != null) link.let(target)?.let(chart) else words(n, NONE, w, h)
                if (c != null) add(c) else lost++
            }
            "pic" -> {
                val form = form(all)
                picture(n, all, form)?.let { add(it, turn) } ?: lost++
                words(n, form, w, h)?.let { add(it, turn) }
            }
            "sp", "cxnSp", "wsp" -> {
                val form = form(all)
                val words = words(n, form, w, h)
                figure(n, all, form, f.ground, words == null)?.let { add(it, turn) }
                // Words are never seen in a mirror, but they stand on their head with their shape.
                words?.let { to += Drawing.Part(it, x, y, w, h, turn + if (flipY) 180f else 0f) }
            }
            "grpSp", "wgp" -> {
                if (own == null && f !== Frame.WHOLE) { for (c in n.children) part(c, f, to, depth + 1); return }
                val cx = num("chExt", "cx").takeIf { it > 0 } ?: num("ext", "cx").takeIf { it > 0 } ?: return
                val cy = num("chExt", "cy").takeIf { it > 0 } ?: num("ext", "cy").takeIf { it > 0 } ?: return
                val ground = n.child("grpSpPr")?.takeIf { g -> g.children.any { it.name in FILLS && it.name != "grpFill" } } ?: f.ground
                fun parts(l: Float, t: Float, w: Float, h: Float, to: MutableList<Drawing.Part>) {
                    val frame = Frame(l, t, w, h, num("chOff", "x"), num("chOff", "y"), cx, cy, flipX, flipY, ground)
                    for (c in n.children) part(c, frame, to, depth + 1)
                }
                if (turn == 0f) parts(x, y, w, h, to) else to += Drawing.Part(Drawing.Group(ArrayList<Drawing.Part>().also { parts(0f, 0f, 1f, 1f, it) }), x, y, w, h, turn)
            }
        }
    }

    private fun control(what: Node, n: Node): Figure? {
        val words = inks.lines(n.child("txBody"), Letters(10f, colour = dark))?.takeUnless { it.isEmpty }
        return when (what["objectType"]) {
            "CheckBox", "Radio" -> Figure.choice(what["objectType"] == "Radio", what["checked"] == "Checked", words)
            "Button" -> Figure.button(words)
            "Label", "GBox" -> words?.let { Figure("rect", null, null, it) }
            else -> null
        }
    }

    private fun form(all: List<Node>): Form {
        for (n in all) {
            val sp = n.child("spPr") ?: continue
            sp.child("custGeom")?.let { return Form("", Geometry.of(it), emptyMap()) }
            val shape = sp.child("prstGeom") ?: continue
            return Form(shape["prst"] ?: "rect", null, shape.child("avLst")?.all("gd").orEmpty().mapNotNull { g -> g["fmla"]?.trim()?.removePrefix("val ")?.trim()?.realFloat()?.let { g["name"].orEmpty() to it / 100_000 } }.toMap())
        }
        return if (all[0].name == "cxnSp") Form("line", null, emptyMap()) else NONE
    }

    private fun picture(n: Node, all: List<Node>, form: Form): Picture? = picture(n.child("blipFill") ?: return null, figure(n, all, form, null, withWords = false, always = true) as? Figure)

    /** What a "blipFill" describes, in a [frame]. */
    fun picture(fill: Node, frame: Figure?): Picture? {
        val blip = fill.child("blip") ?: return null
        val path = blip["embed"]?.let(target) ?: return null
        if (blip.children.any { it.name in RECOLOURS && (it.name != "lum" || it.float("bright").let { b -> b != null && b != 0f } || it.float("contrast").let { c -> c != null && c != 0f }) }) isOdd = true
        fun sides(n: Node?) = listOf("l", "t", "r", "b").map { ((n?.float(it) ?: 0f) / 100_000).coerceIn(-20f, 0.99f) }
        val s = sides(fill.child("srcRect")).let { s -> if (s[0] + s[2] < 1 && s[1] + s[3] < 1) s else listOf(0f, 0f, 0f, 0f) }
        val to = sides(fill.at("stretch", "fillRect")).let { s -> if (s[0] + s[2] < 1 && s[1] + s[3] < 1) s else listOf(0f, 0f, 0f, 0f) }
        // The part that is shown fills a part of the frame, which says how large the whole is.
        fun cut(a: Int): Pair<Float, Float> {
            val whole = (1 - to[a] - to[a + 2]) / (1 - s[a] - s[a + 2])
            val before = (s[a] * whole - to[a]) / whole
            return before to 1 - 1 / whole - before
        }
        val (l, r) = cut(0)
        val (t, b) = cut(1)
        val alpha = blip.child("alphaModFix")?.let { (it.float("amt") ?: 100_000f) / 100_000 } ?: 1f
        return Picture(path.substringAfterLast('.').lowercase(), floatArrayOf(l, t, r, b).takeIf { c -> c.any { abs(it) > 1e-4f } }, frame, alpha.coerceIn(0f, 1f)) { picture(path) }
    }

    /** What the theme has under this number, with the colour that the shape says. Without the theme only the colour counts. */
    private fun styled(ref: Node?): Ground? {
        val n = ref?.int("idx")?.takeIf { it > 0 } ?: return null
        val c = inks.colour(ref)
        val fill = formats?.child(if (n > 1000) "bgFillStyleLst" else "fillStyleLst")?.children?.getOrNull((n - 1) % 1000) ?: return c?.let(::Ground)
        return inks.with(c).fill(fill, c?.let(::Ground))
    }

    /** The fill that a "bgRef" or "fillRef" names, or the picture that it is. */
    fun fill(ref: Node): Drawing.Content? {
        val n = ref.int("idx") ?: 0
        val fill = formats?.child(if (n > 1000) "bgFillStyleLst" else "fillStyleLst")?.children?.getOrNull((n - 1) % 1000)
        if (fill?.name == "blipFill") { lost++; return null }
        return styled(ref)?.let { Figure("rect", it, null) }
    }

    private fun figure(n: Node, all: List<Node>, form: Form, ground: Node?, withWords: Boolean, always: Boolean = false): Drawing.Content? {
        val style = n.child("style")
        val sp = all.mapNotNull { it.child("spPr") }
        val from = sp.firstOrNull { s -> s.children.any { it.name in FILLS } }
        val fill = if (from == null) styled(style?.child("fillRef")) else inks.fill(if (from.child("grpFill") != null && from.child("solidFill") == null) ground else from)
        // The style names a line of the theme by its number; 0 is none.
        val usual = style?.child("lnRef")?.takeIf { it["idx"] != "0" }?.let { r ->
            val c = inks.colour(r)
            val l = formats?.child("lnStyleLst")?.children?.getOrNull((r.int("idx") ?: 1) - 1)
            if (l != null) inks.with(c).line(l) else c?.let { Stroke(it, when (r["idx"]) { "1" -> 0.67f; "2" -> 1.33f; else -> 2f }) }
        }
        // A line of which nobody says the colour is not there. Programs that make files write an empty "ln" for every shape.
        val line = sp.asReversed().fold(usual) { l, s -> if (l == null && s.child("ln")?.children.orEmpty().none { it.name in FILLS }) null else inks.line(s, l) }
        val effects = sp.firstNotNullOfOrNull { it.child("effectLst") } ?: style?.child("effectRef")?.int("idx")?.let { formats?.child("effectStyleLst")?.children?.getOrNull(it - 1)?.child("effectLst") }
        val shadow = effects?.child("outerShdw")?.let { s ->
            val far = ((s.float("dist") ?: 0f) / EMU).coerceIn(0f, 200f)
            val to = (s.float("dir") ?: 0f) / 60_000 * PI.toFloat() / 180
            inks.with(inks.colour(style?.child("effectRef"))).colour(s)?.let { Shadow(it, far * cos(to), far * sin(to), ((s.float("blurRad") ?: 0f) / EMU).coerceIn(0f, 100f)) }
        }
        val body = n.child("txBody")
        val pr = body?.child("bodyPr")
        val words = if (!withWords) null else inks.lines(body, Letters(11f, colour = inks.colour(style?.child("fontRef")) ?: dark))?.takeUnless { it.isEmpty }
        fun pad(key: String, usual: Float) = pr?.float(key)?.div(EMU)?.coerceIn(0f, 500f) ?: usual
        fun figure(fill: Ground?) = Figure(
            form.name, fill, line, words, when (pr?.get("anchor")) { "ctr" -> Level.MIDDLE; "b" -> Level.BOTTOM; else -> Level.TOP }, floatArrayOf(pad("lIns", 9.6f), pad("tIns", 4.8f), pad("rIns", 9.6f), pad("bIns", 4.8f)),
            adjust = form.adjust, wrap = pr?.get("wrap") != "none", form = form.own, shadow = shadow,
        )
        val image = (if (from?.child("grpFill") != null) ground else from)?.child("blipFill")
        if (image != null && !always) {
            if (image.child("tile") != null) isOdd = true
            picture(image, figure(null))?.let { return it }
        }
        return if (fill == null && line == null && words == null && (!always || shadow == null && form.name == "rect")) null else figure(fill)
    }

    private companion object {
        const val EMU = Inks.EMU
        val NONE = Form("rect", null, emptyMap())
        val FILLS = setOf("noFill", "solidFill", "gradFill", "pattFill", "blipFill", "grpFill")
        /** What changes the colours of a picture. */
        val RECOLOURS = setOf("duotone", "lum", "grayscl", "biLevel", "clrChange", "clrRepl", "hsl", "tint", "fillOverlay")
        const val MOST = 2000
    }
}
