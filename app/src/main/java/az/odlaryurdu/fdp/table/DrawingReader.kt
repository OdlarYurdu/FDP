package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.table.XmlScanner.Node

/**
 * Reads what lies over the cells of a sheet since Excel 2007.
 * @param target the path of a part of the file, by the name that the drawing has for it
 * @param chart reads a chart at a path
 * @param picture fetches the bytes at a path
 * @param words what is written in a shape, when it is not the usual text of a drawing
 * @param control what the sheet says about a button or a box to tick, by the number of its shape
 */
internal class DrawingReader(theme: List<Int>, private val target: (String) -> String?, private val chart: (String) -> Chart?, private val picture: (String) -> ByteArray?, private val words: (Node) -> Drawing.Content? = { null }, private val control: (Int) -> Node? = { null }) {
    private val inks = Inks(theme)
    private val dark = inks.named("tx1") ?: Styles.BLACK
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

    /** Where the parts of a group are in the whole. */
    private class Frame(val x: Float, val y: Float, val w: Float, val h: Float, val fromX: Double, val fromY: Double, val overX: Double, val overY: Double) {
        fun x(v: Double) = x + ((v - fromX) / overX).toFloat() * w
        fun y(v: Double) = y + ((v - fromY) / overY).toFloat() * h
        fun w(v: Double) = (v / overX).toFloat() * w
        fun h(v: Double) = (v / overY).toFloat() * h

        companion object {
            val WHOLE = Frame(0f, 0f, 1f, 1f, 0.0, 0.0, 0.0, 0.0)
        }
    }

    private fun part(n: Node, f: Frame, to: MutableList<Drawing.Part>, depth: Int) {
        if (to.size > 500 || depth > 10) return
        val own = when (n.name) { "graphicFrame" -> n.child("xfrm"); "grpSp", "wgp" -> n.at("grpSpPr", "xfrm"); else -> n.at("spPr", "xfrm") }
        fun num(tag: String, key: String) = own?.child(tag)?.get(key)?.real() ?: 0.0
        // The anchor says where the outermost one is; only those in groups have places of their own.
        val inside = f !== Frame.WHOLE && own != null
        val x = if (inside) f.x(num("off", "x")) else 0f
        val y = if (inside) f.y(num("off", "y")) else 0f
        val w = if (inside) f.w(num("ext", "cx")) else 1f
        val h = if (inside) f.h(num("ext", "cy")) else 1f
        val turn = (own?.float("rot") ?: 0f) / 60_000
        fun add(c: Drawing.Content) { to += Drawing.Part(c, x, y, w, h, turn, own?.flag("flipH") == true, own?.flag("flipV") == true) }
        val name = n.children.firstOrNull { it.name.startsWith("nv") }?.child("cNvPr")
        // Things to press or tick are hidden here, so that programs that do not know them leave them out.
        if (name?.flag("hidden") == true) { name.int("id")?.let(control)?.let { control(it, n) }?.let(::add); return }
        when (n.name) {
            "graphicFrame", "chart" -> {
                val link = (if (n.name == "chart") n else n.find("chart"))?.get("id")
                val c = link?.let(target)?.let(chart)
                if (c != null) add(c) else lost++
            }
            "pic" -> picture(n)?.let(::add) ?: lost++
            "sp", "cxnSp", "wsp" -> {
                figure(n)?.let(::add)
                words(n)?.let { to += Drawing.Part(it, x, y, w, h, turn) }
            }
            "grpSp", "wgp" -> {
                val cx = num("chExt", "cx").takeIf { it > 0 } ?: num("ext", "cx").takeIf { it > 0 } ?: return
                val cy = num("chExt", "cy").takeIf { it > 0 } ?: num("ext", "cy").takeIf { it > 0 } ?: return
                val frame = Frame(x, y, w, h, num("chOff", "x"), num("chOff", "y"), cx, cy)
                for (c in n.children) part(c, frame, to, depth + 1)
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

    private fun picture(n: Node): Picture? {
        val fill = n.child("blipFill") ?: return null
        val path = fill.child("blip")?.get("embed")?.let(target) ?: return null
        val cut = fill.child("srcRect")?.let { r -> floatArrayOf(r.float("l") ?: 0f, r.float("t") ?: 0f, r.float("r") ?: 0f, r.float("b") ?: 0f) }?.map { (it / 100_000).coerceIn(0f, 0.99f) }?.toFloatArray()?.takeIf { c -> c.any { it > 0 } && c[0] + c[2] < 1 && c[1] + c[3] < 1 }
        return Picture(path.substringAfterLast('.').lowercase(), cut, inks.line(n.child("spPr"))) { picture(path) }
    }

    private fun figure(n: Node): Figure? {
        val sp = n.child("spPr")
        val style = n.child("style")
        // The style names a line of the theme by its number; 0 is none.
        val fill = inks.fill(sp, style?.child("fillRef")?.takeIf { it["idx"] != "0" }?.let(inks::colour)?.let(::Ground))
        val line = inks.line(sp, style?.child("lnRef")?.takeIf { it["idx"] != "0" }?.let { r -> inks.colour(r)?.let { Stroke(it, when (r["idx"]) { "1" -> 0.67f; "2" -> 1.33f; else -> 2f }) } })
        val body = n.child("txBody")
        val pr = body?.child("bodyPr")
        val words = inks.lines(body, Letters(11f, colour = inks.colour(style?.child("fontRef")) ?: dark))?.takeUnless { it.isEmpty }
        if (fill == null && line == null && words == null) return null
        fun pad(key: String, usual: Float) = pr?.float(key)?.div(EMU)?.coerceIn(0f, 500f) ?: usual
        val outline = sp?.child("custGeom")?.child("pathLst")?.all("path").orEmpty().take(50).map(::outline)
        return Figure(
            if (outline.isNotEmpty()) "" else sp?.child("prstGeom")?.get("prst") ?: if (n.name == "cxnSp") "line" else "rect", fill, line, words,
            when (pr?.get("anchor")) { "ctr" -> Level.MIDDLE; "b" -> Level.BOTTOM; else -> Level.TOP }, floatArrayOf(pad("lIns", 9.6f), pad("tIns", 4.8f), pad("rIns", 9.6f), pad("bIns", 4.8f)), outline,
            sp?.at("prstGeom", "avLst")?.all("gd").orEmpty().mapNotNull { g -> g["fmla"]?.removePrefix("val ")?.realFloat()?.let { g["name"].orEmpty() to it / 100_000 } }.toMap(), pr?.get("wrap") != "none",
        )
    }

    private fun outline(p: Node): Outline {
        val steps = ArrayList<Outline.Step>()
        fun points(n: Node) = n.all("pt").flatMap { listOf(it.float("x") ?: 0f, it.float("y") ?: 0f) }.toFloatArray()
        var x = 0f
        var y = 0f
        for (s in p.children) {
            val at = points(s)
            when (s.name) {
                "moveTo" -> if (at.size >= 2) steps += Outline.Step('M', at.copyOf(2))
                "lnTo" -> if (at.size >= 2) steps += Outline.Step('L', at.copyOf(2))
                "cubicBezTo" -> if (at.size >= 6) steps += Outline.Step('C', at.copyOf(6))
                "quadBezTo" -> if (at.size >= 4) steps += Outline.Step('C', floatArrayOf(x + (at[0] - x) * 2 / 3, y + (at[1] - y) * 2 / 3, at[2] + (at[0] - at[2]) * 2 / 3, at[3] + (at[1] - at[3]) * 2 / 3, at[2], at[3]))
                "close" -> steps += Outline.Step('Z', FloatArray(0))
            }
            if (at.size >= 2) { x = at[at.size - 2]; y = at[at.size - 1] }
        }
        return Outline(p.float("w")?.takeIf { it > 0 } ?: 1f, p.float("h")?.takeIf { it > 0 } ?: 1f, steps, p["fill"] != "none", p.flag("stroke") != false)
    }

    private companion object {
        const val EMU = Inks.EMU
        const val MOST = 2000
    }
}
