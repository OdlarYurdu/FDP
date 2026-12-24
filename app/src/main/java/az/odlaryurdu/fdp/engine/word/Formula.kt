package az.odlaryurdu.fdp.engine.word

import az.odlaryurdu.fdp.engine.PRect

/** One line of a formula, taken apart so that Word can write it itself. [base] is the line its letters stand on. */
class Formula internal constructor(internal val parts: List<MathPart>, val box: PRect, val base: Float, val size: Float, val color: Int) {

    /** The formula the way Word keeps it. [look] is put into every run, for the size and the colour. */
    fun omml(look: String = ""): String = StringBuilder().also { out -> Writer(out, look).all(parts) }.toString()

    /** What can be read of it, for searching and for tests. */
    val text: String get() = StringBuilder().also { plain(parts, it) }.toString()

    private fun plain(parts: List<MathPart>, out: StringBuilder) {
        for (p in parts) when (p) {
            is Letters -> out.append(p.text)
            is Fraction -> { out.append('('); plain(p.top, out); out.append(if (p.line) ")/(" else ")¦("); plain(p.bottom, out); out.append(')') }
            is Root -> { out.append('√'); if (p.degree.isNotEmpty()) { out.append('['); plain(p.degree, out); out.append(']') }; out.append('('); plain(p.inside, out); out.append(')') }
            is Scripts -> { plain(p.base, out); script('_', p.sub, out); script('^', p.sup, out) }
            is Operator -> { out.appendCodePoint(p.sign); script(if (p.stacked) '↓' else '_', p.sub, out); script(if (p.stacked) '↑' else '^', p.sup, out); out.append('⟦'); plain(p.over, out); out.append('⟧') }
            is Brackets -> { if (p.open != 0) out.appendCodePoint(p.open) else out.append('.'); plain(p.inside, out); if (p.close != 0) out.appendCodePoint(p.close) else out.append('.') }
            is Matrix -> p.rows.forEachIndexed { i, r -> if (i > 0) out.append(" ; "); r.forEachIndexed { k, c -> if (k > 0) out.append(" & "); plain(c, out) } }
            is Accent -> { plain(p.inside, out); out.appendCodePoint(p.sign) }
            is Barred -> { out.append(if (p.above) "over(" else "under("); plain(p.inside, out); out.append(')') }
            is Limits -> { plain(p.base, out); script('↓', p.below, out); script('↑', p.above, out) }
            is Written -> out.append(p.text)
            is Applied -> { plain(p.name, out); out.append('⟨'); plain(p.to, out); out.append('⟩') }
        }
    }

    private fun script(sign: Char, parts: List<MathPart>, out: StringBuilder) {
        if (parts.isEmpty()) return
        out.append(sign).append('{')
        plain(parts, out)
        out.append('}')
    }

    private class Writer(private val out: StringBuilder, private val look: String) {
        fun all(parts: List<MathPart>) = parts.forEach(::one)

        private inline fun tag(name: String, inside: () -> Unit) {
            out.append("<m:").append(name).append('>')
            inside()
            out.append("</m:").append(name).append('>')
        }
        private fun value(name: String, v: String) { out.append("<m:").append(name).append(" m:val=\"").append(DocxWriter.escape(v)).append("\"/>") }
        private fun sign(c: Int) = if (c == 0) "" else String(Character.toChars(c))
        private fun part(name: String, parts: List<MathPart>) = tag(name) { all(parts) }

        private fun one(p: MathPart) {
            when (p) {
                is Letters -> tag("r") {
                    tag("rPr") { if (p.style == Style.WORDS) out.append("<m:nor/>") else value("sty", p.style.word) }
                    out.append("<w:rPr><w:rFonts w:ascii=\"Cambria Math\" w:hAnsi=\"Cambria Math\"/>").append(look).append("</w:rPr>")
                    out.append("<m:t xml:space=\"preserve\">").append(DocxWriter.escape(p.text)).append("</m:t>")
                }
                is Fraction -> tag("f") {
                    if (!p.line) tag("fPr") { value("type", "noBar") }
                    part("num", p.top)
                    part("den", p.bottom)
                }
                is Root -> tag("rad") {
                    if (p.degree.isEmpty()) tag("radPr") { value("degHide", "1") }
                    part("deg", p.degree)
                    part("e", p.inside)
                }
                is Scripts -> when {
                    p.sup.isEmpty() -> tag("sSub") { part("e", p.base); part("sub", p.sub) }
                    p.sub.isEmpty() -> tag("sSup") { part("e", p.base); part("sup", p.sup) }
                    else -> tag("sSubSup") { part("e", p.base); part("sub", p.sub); part("sup", p.sup) }
                }
                // Without anything to work on, Word would show an empty box beside the sign.
                is Operator -> if (p.over.isEmpty()) {
                    val sign = listOf(Letters(sign(p.sign), Style.UPRIGHT))
                    all(if (p.sub.isEmpty() && p.sup.isEmpty()) sign else listOf(if (p.stacked) Limits(sign, p.sub, p.sup) else Scripts(sign, p.sub, p.sup)))
                } else tag("nary") {
                    tag("naryPr") {
                        value("chr", sign(p.sign))
                        value("limLoc", if (p.stacked) "undOvr" else "subSup")
                        value("grow", "1")
                        if (p.sub.isEmpty()) value("subHide", "1")
                        if (p.sup.isEmpty()) value("supHide", "1")
                    }
                    part("sub", p.sub)
                    part("sup", p.sup)
                    part("e", p.over)
                }
                is Brackets -> tag("d") {
                    tag("dPr") { value("begChr", sign(p.open)); value("endChr", sign(p.close)); value("grow", "1") }
                    part("e", p.inside)
                }
                is Matrix -> tag("m") {
                    tag("mPr") {
                        value("plcHide", "1")
                        tag("mcs") { p.left.forEach { tag("mc") { tag("mcPr") { value("count", "1"); value("mcJc", if (it) "left" else "center") } } } }
                    }
                    p.rows.forEach { r -> tag("mr") { r.forEach { part("e", it) } } }
                }
                is Accent -> tag("acc") { tag("accPr") { value("chr", sign(p.sign)) }; part("e", p.inside) }
                is Barred -> tag("bar") { tag("barPr") { value("pos", if (p.above) "top" else "bot") }; part("e", p.inside) }
                is Limits -> {
                    if (p.above.isEmpty()) tag("limLow") { part("e", p.base); part("lim", p.below) }
                    else tag("limUpp") { tag("e") { if (p.below.isEmpty()) all(p.base) else one(Limits(p.base, p.below, emptyList())) }; part("lim", p.above) }
                }
                is Written -> out.append(p.with(look))
                is Applied -> tag("func") { part("fName", p.name); part("e", p.to) }
            }
        }
    }
}

internal enum class Style(val word: String) { UPRIGHT("p"), ITALIC("i"), BOLD("b"), BOLD_ITALIC("bi"), WORDS("p") }

internal sealed interface MathPart
internal data class Letters(val text: String, val style: Style) : MathPart
internal data class Fraction(val top: List<MathPart>, val bottom: List<MathPart>, val line: Boolean = true) : MathPart
internal data class Root(val degree: List<MathPart>, val inside: List<MathPart>) : MathPart
internal data class Scripts(val base: List<MathPart>, val sub: List<MathPart>, val sup: List<MathPart>) : MathPart
/** An integral or a sum. Its limits are [stacked] above and below it or stand to its right. */
internal data class Operator(val sign: Int, val sub: List<MathPart>, val sup: List<MathPart>, val stacked: Boolean, val over: List<MathPart>) : MathPart
/** Brackets as high as what is in them; 0 where there is none on one side. */
internal data class Brackets(val open: Int, val close: Int, val inside: List<MathPart>) : MathPart
/** [left] says for every column whether its cells begin at the left; otherwise they are centered. */
internal data class Matrix(val rows: List<List<List<MathPart>>>, val left: List<Boolean>) : MathPart
internal data class Accent(val sign: Int, val inside: List<MathPart>) : MathPart
internal data class Barred(val above: Boolean, val inside: List<MathPart>) : MathPart
internal data class Limits(val base: List<MathPart>, val below: List<MathPart>, val above: List<MathPart>) : MathPart
/** An equation that was made for Word already. */
internal class Written private constructor(private val inside: String) : MathPart {
    val text get() = TEXT.findAll(inside).joinToString("") { it.groupValues[1] }.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")
    fun with(look: String) = inside.replace(LOOK, "<w:rPr>$FONT$look</w:rPr>")

    companion object {
        /** Stands for the look of the letters while the rest is checked. */
        private const val LOOK = "\u0001"
        private const val FONT = """<w:rFonts w:ascii="Cambria Math" w:hAnsi="Cambria Math"/>"""
        private const val WORDS = """(?:[^<>&"\u0000-\u001F]|&(?:amp|lt|gt|quot);)*"""
        private val TAG = Regex("""<(/?)(m:[A-Za-z]{1,20})((?: (?:m:val|xml:space)="$WORDS")*)(/?)>""")
        private val TEXT = Regex("""<m:t(?: [^<>]*)?>($WORDS)</m:t>""")
        private val PLAIN = Regex(WORDS)

        /** The equation in [omml], or null when there is anything else in it. It comes from a file that anyone may have made. */
        fun of(omml: String): Written? {
            if (LOOK in omml || omml.length > 200_000) return null
            val inside = omml.replaceFirst(Regex("^<m:oMath( [^<>]*)?>"), "").removeSuffix("</m:oMath>").replace("<w:rPr>$FONT</w:rPr>", LOOK)
            val open = ArrayDeque<String>()
            var at = 0
            for (tag in TAG.findAll(inside)) {
                val between = inside.substring(at, tag.range.first)
                if (between != LOOK && !(if (open.lastOrNull() == "m:t") PLAIN.matches(between) else between.isEmpty())) return null
                if (between == LOOK && open.lastOrNull() != "m:r") return null
                val (closes, name, _, empty) = tag.destructured
                if (closes.isNotEmpty()) { if (open.removeLastOrNull() != name) return null } else if (empty.isEmpty()) open += name
                at = tag.range.last + 1
            }
            return if (at == inside.length && at > 0 && open.isEmpty()) Written(inside) else null
        }
    }
}
/** A function such as cos and what it is of. */
internal data class Applied(val name: List<MathPart>, val to: List<MathPart>) : MathPart
