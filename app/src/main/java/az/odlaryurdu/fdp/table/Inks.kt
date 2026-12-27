package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.table.XmlScanner.Node
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Colours, fills, lines and letters as DrawingML describes them.
 * @param names what else a slide calls a colour of the theme, as slides can be dark or light with the same one
 * @param own the colour that stands in the place of "phClr" in the styles of a theme
 */
internal class Inks(private val theme: List<Int>, private val names: Map<String, String> = emptyMap(), private val own: Int? = null) {
    fun with(own: Int?) = Inks(theme, names, own)

    /** A colour of the theme by its name, or null. */
    fun named(name: String?): Int? = if (name == "phClr") own else NAMES[names[name] ?: name]?.let(theme::getOrNull)

    /** The colours of the theme for those who know nothing of other [names]. */
    val plain get() = if (names.isEmpty()) theme else listOf("tx1", "bg1", "tx2", "bg2").mapIndexed { i, n -> named(n) ?: theme[i] } + theme.drop(4)


    /** The colour that is said by the first tag in [of]. */
    fun colour(of: Node?): Int? {
        val c = of?.children?.firstOrNull { it.name.endsWith("Clr") } ?: return null
        val base = when (c.name) {
            "srgbClr" -> c["val"]?.takeIf { it.length == 6 }?.toIntOrNull(16)?.or(Styles.BLACK)
            "schemeClr" -> named(c["val"])
            "sysClr" -> c["lastClr"]?.toIntOrNull(16)?.or(Styles.BLACK) ?: if (c["val"] == "window") Styles.WHITE else Styles.BLACK
            "prstClr" -> PRESET[c["val"]?.lowercase()]?.or(Styles.BLACK)
            "scrgbClr" -> linear(floatArrayOf(share(c["r"]), share(c["g"]), share(c["b"])))
            "hslClr" -> fromHsl((c.float("hue") ?: 0f) / 21_600_000f, share(c["sat"]), share(c["lum"]))
            else -> null
        } ?: return null
        return changed(base, c.children.map { it.name to share(it["val"]) })
    }

    private fun share(v: String?): Float = v?.let { if (it.endsWith("%")) it.dropLast(1).realFloat()?.div(100) else it.realFloat()?.div(100_000) }?.takeIf { it.isFinite() } ?: 0f

    /** The fill in [of], or that it is itself, [usual] when it says nothing, and null when there shall be none. */
    fun fill(of: Node?, usual: Ground? = null): Ground? {
        for (f in if (of?.name?.endsWith("Fill") == true) listOf(of) else of?.children.orEmpty()) when (f.name) {
            "noFill" -> return null
            "solidFill" -> return colour(f)?.let(::Ground) ?: usual
            "gradFill" -> {
                val stops = f.child("gsLst")?.all("gs").orEmpty().mapNotNull { g -> colour(g)?.let { share(g["pos"]).coerceIn(0f, 1f) to it } }.sortedBy { it.first }
                if (stops.isEmpty()) return usual
                return Ground(stops, if (f.child("path") != null) null else (f.child("lin")?.float("ang") ?: 0f) / 60_000)
            }
            "pattFill" -> {
                val front = colour(f.child("fgClr")) ?: Styles.BLACK
                val back = colour(f.child("bgClr")) ?: Styles.WHITE
                return Ground(Styles.mix(front, back, (f["prst"].orEmpty().removePrefix("pct").toIntOrNull() ?: if ("dk" in f["prst"].orEmpty() || "wd" in f["prst"].orEmpty()) 50 else 28) / 100f))
            }
            "blipFill", "grpFill" -> return usual
        }
        return usual
    }

    /** The line "ln" in [of]. */
    fun line(of: Node?, usual: Stroke? = null, colour: Int = usual?.colour ?: GREY): Stroke? {
        val l = (if (of?.name == "ln") of else of?.child("ln")) ?: return usual
        if (l.child("noFill") != null) return null
        val c = fill(l)?.colour ?: usual?.colour ?: colour
        return Stroke(
            c, l.float("w")?.div(EMU)?.coerceIn(0.5f, 60f) ?: usual?.width ?: 1f, if (l.child("prstDash") != null) Stroke.dash(l.value("prstDash")) else usual?.dash,
            l.child("headEnd")?.get("type").let { it != null && it != "none" }, l.child("tailEnd")?.get("type").let { it != null && it != "none" },
        )
    }

    /** What "rPr" or "defRPr" change in [base]. */
    fun letters(of: Node?, base: Letters): Letters {
        if (of == null) return base
        return Letters(
            of.float("sz")?.div(100)?.coerceIn(1f, 400f) ?: base.size, of.flag("b") ?: base.bold, of.flag("i") ?: base.italic, fill(of)?.colour ?: base.colour,
            of.child("latin")?.get("typeface")?.takeUnless { it.startsWith("+") }?.let(Styles::kind) ?: base.font, of["u"]?.let { it != "none" } ?: base.underline,
        )
    }

    /** Paragraphs of a "txBody" or "rich". */
    fun lines(of: Node?, base: Letters, side: Side = Side.USUAL): Lines? {
        val lines = ArrayList<Lines.Line>()
        for (p in of?.all("p").orEmpty()) {
            val usual = letters(p.at("pPr", "defRPr"), base)
            val where = when (p.child("pPr")?.get("algn")) { "ctr" -> Side.CENTRE; "r" -> Side.RIGHT; "l", "just", "dist" -> Side.LEFT; else -> side }
            var pieces = ArrayList<Pair<String, Letters>>()
            for (r in p.children) when (r.name) {
                "r", "fld" -> r.child("t")?.text?.takeIf { it.isNotEmpty() }?.let { pieces += it to letters(r.child("rPr"), usual) }
                "br" -> { lines += Lines.Line(pieces.ifEmpty { listOf("" to letters(r.child("rPr"), usual)) }, where); pieces = ArrayList() }
            }
            lines += Lines.Line(pieces.ifEmpty { listOf("" to letters(p.child("endParaRPr"), usual)) }, where)
        }
        return Lines(lines).takeIf { lines.isNotEmpty() }
    }

    companion object {
        const val EMU = 9525f
        const val GREY = 0xFF868686.toInt()
        private val NAMES = mapOf("dk1" to 0, "tx1" to 0, "lt1" to 1, "bg1" to 1, "dk2" to 2, "tx2" to 2, "lt2" to 3, "bg2" to 3, "hlink" to 10, "folHlink" to 11) + (1..6).associate { "accent$it" to 3 + it }
        private val PRESET = mapOf(
            "black" to 0, "white" to 0xFFFFFF, "red" to 0xFF0000, "green" to 0x008000, "blue" to 0x0000FF, "yellow" to 0xFFFF00, "cyan" to 0x00FFFF, "aqua" to 0x00FFFF, "magenta" to 0xFF00FF, "fuchsia" to 0xFF00FF,
            "gray" to 0x808080, "grey" to 0x808080, "ltgray" to 0xD3D3D3, "lightgray" to 0xD3D3D3, "dkgray" to 0xA9A9A9, "darkgray" to 0xA9A9A9, "silver" to 0xC0C0C0, "orange" to 0xFFA500, "purple" to 0x800080, "brown" to 0xA52A2A,
            "navy" to 0x000080, "teal" to 0x008080, "lime" to 0x00FF00, "maroon" to 0x800000, "olive" to 0x808000, "pink" to 0xFFC0CB, "gold" to 0xFFD700, "dkblue" to 0x00008B, "dkred" to 0x8B0000, "dkgreen" to 0x006400,
        )

        private fun toLinear(v: Int) = (v / 255f).let { if (it <= 0.04045f) it / 12.92f else ((it + 0.055f) / 1.055f).pow(2.4f) }
        private fun linear(c: FloatArray): Int {
            fun one(v: Float) = v.coerceIn(0f, 1f).let { ((if (it <= 0.0031308f) it * 12.92f else 1.055f * it.pow(1 / 2.4f) - 0.055f) * 255).roundToInt() }
            return Styles.BLACK or (one(c[0]) shl 16) or (one(c[1]) shl 8) or one(c[2])
        }

        private fun toHsl(c: Int): FloatArray {
            val r = (c shr 16 and 0xFF) / 255f
            val g = (c shr 8 and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            val high = maxOf(r, g, b)
            val low = minOf(r, g, b)
            val l = (high + low) / 2
            if (high == low) return floatArrayOf(0f, 0f, l)
            val d = high - low
            val h = when (high) { r -> (g - b) / d + (if (g < b) 6 else 0); g -> (b - r) / d + 2; else -> (r - g) / d + 4 } / 6
            return floatArrayOf(h, d / (1 - abs(2 * l - 1)), l)
        }

        private fun fromHsl(h: Float, s: Float, l: Float): Int {
            val c = (1 - abs(2 * l.coerceIn(0f, 1f) - 1)) * s.coerceIn(0f, 1f)
            fun one(n: Int): Int {
                val k = (n + (h - kotlin.math.floor(h)) * 12) % 12
                return ((l.coerceIn(0f, 1f) - c / 2 * maxOf(-1f, minOf(k - 3, 9 - k, 1f))) * 255).roundToInt().coerceIn(0, 255)
            }
            return Styles.BLACK or (one(0) shl 16) or (one(8) shl 8) or one(4)
        }

        /** What the [changes] make of a colour, one after the other. */
        fun changed(colour: Int, changes: List<Pair<String, Float>>): Int {
            var c = colour
            var alpha = colour ushr 24
            fun light(by: (FloatArray) -> Unit) { val v = toHsl(c); by(v); c = fromHsl(v[0], v[1], v[2]) }
            fun each(by: (Float) -> Float) { c = linear(floatArrayOf(by(toLinear(c shr 16 and 0xFF)), by(toLinear(c shr 8 and 0xFF)), by(toLinear(c and 0xFF)))) }
            for ((name, v) in changes) when (name) {
                "lumMod" -> light { it[2] = (it[2] * v).coerceIn(0f, 1f) }
                "lumOff" -> light { it[2] = (it[2] + v).coerceIn(0f, 1f) }
                "satMod" -> light { it[1] = (it[1] * v).coerceIn(0f, 1f) }
                "satOff" -> light { it[1] = (it[1] + v).coerceIn(0f, 1f) }
                "hueMod" -> light { it[0] *= v }
                "tint" -> each { it * v + 1 - v }
                "shade" -> each { it * v }
                "gray" -> { val g = ((c shr 16 and 0xFF) * 0.3f + (c shr 8 and 0xFF) * 0.59f + (c and 0xFF) * 0.11f).roundToInt(); c = Styles.BLACK or (g shl 16) or (g shl 8) or g }
                "inv" -> c = c xor 0xFFFFFF
                "alpha" -> alpha = (v * 255).roundToInt().coerceIn(0, 255)
                "alphaMod" -> alpha = (alpha * v).roundToInt().coerceIn(0, 255)
            }
            return c and 0xFFFFFF or (alpha shl 24)
        }
    }
}
