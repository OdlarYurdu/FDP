package az.odlaryurdu.fdp.engine.word

/** What the signs of formulas mean, by the names and the fonts they come from. */
internal object MathSigns {
    /** Height of the middle of a formula, where the minus stands, as a part of the size of the letters. */
    const val AXIS = 0.25f

    private val NAMES = mapOf(
        "integral" to 0x222B, "integ" to 0x222B, "contintegral" to 0x222E, "ointeg" to 0x222E, "iinteg" to 0x222C, "iiinteg" to 0x222D, "iiiinteg" to 0x2A0C, "dblcontinteg" to 0x222F, "tplcontinteg" to 0x2230, "clckwcontinteg" to 0x2232, "cntrclckwcontinteg" to 0x2233, "oiinteg" to 0x222F, "oiiinteg" to 0x2230,
        "summation" to 0x2211, "product" to 0x220F, "coproduct" to 0x2210, "union" to 0x22C3, "intersection" to 0x22C2, "unionmulti" to 0x2A04, "unionsq" to 0x2A06, "intersectionsq" to 0x2A05,
        "logicaland" to 0x22C0, "logicalor" to 0x22C1, "circledot" to 0x2A00, "circleplus" to 0x2A01, "circlemultiply" to 0x2A02,
        "parenleft" to '('.code, "parenright" to ')'.code, "bracketleft" to '['.code, "bracketright" to ']'.code, "braceleft" to '{'.code, "braceright" to '}'.code,
        "floorleft" to 0x230A, "floorright" to 0x230B, "ceilingleft" to 0x2308, "ceilingright" to 0x2309, "angbracketleft" to 0x27E8, "angbracketright" to 0x27E9, "slash" to '/'.code, "backslash" to '\\'.code,
        "vextendsingle" to '|'.code, "vextenddouble" to 0x2016, "bardbl" to 0x2016, "bar" to '|'.code,
        "parenlefttp" to 0x239B, "parenleftex" to 0x239C, "parenleftbt" to 0x239D, "parenrighttp" to 0x239E, "parenrightex" to 0x239F, "parenrightbt" to 0x23A0,
        "bracketlefttp" to 0x23A1, "bracketleftex" to 0x23A2, "bracketleftbt" to 0x23A3, "bracketrighttp" to 0x23A4, "bracketrightex" to 0x23A5, "bracketrightbt" to 0x23A6,
        "bracelefttp" to 0x23A7, "braceleftmid" to 0x23A8, "braceleftbt" to 0x23A9, "braceex" to 0x23AA, "bracerighttp" to 0x23AB, "bracerightmid" to 0x23AC, "bracerightbt" to 0x23AD,
        "radical" to 0x221A, "hatwide" to 0x0302, "hatwider" to 0x0302, "hatwidest" to 0x0302, "tildewide" to 0x0303, "tildewider" to 0x0303, "tildewidest" to 0x0303,
        "minus" to 0x2212, "minusplus" to 0x2213, "vector" to 0x20D7, "prime" to 0x2032, "element" to 0x2208, "arrownortheast" to 0x2197, "mapsto" to 0x21A6, "nabla" to 0x2207, "similar" to 0x223C, "openbullet" to 0x2218,
    )
    private val SIZE = Regex("(text|display|disp|tx|dis|big|Big|bigg|Bigg)$")
    /** Signs of the old Symbol font that make up tall brackets. */
    private val OLD = intArrayOf(0x239B, 0x239C, 0x239D, 0x23A1, 0x23A2, 0x23A3, 0x23A7, 0x23A8, 0x23A9, 0x23AA, 0x2320, 0x239E, 0x239F, 0x23A0, 0x23A4, 0x23A5, 0x23A6, 0x23AB, 0x23AC, 0x23AD)

    fun ofName(name: String): Int = NAMES[name] ?: NAMES[name.replace(SIZE, "")] ?: Regex("^u(?:ni)?([0-9A-F]{4,5})").find(name)?.groupValues?.get(1)?.toInt(16) ?: 0

    /** The sign Unicode knows for one from the private area of the Symbol font. */
    fun usual(c: Int) = when (c) {
        in 0xF8EB..0xF8FE -> OLD[c - 0xF8EB]
        0xF8E6 -> '|'.code
        else -> c
    }

    /** Fonts whose signs hang from the line of writing instead of standing on it. */
    fun isLarge(font: String) = font.lowercase().let { n -> listOf("cmex", "txex", "mathextension", "mathex", "pxex", "euex", "eufex", "mtex", "stixsizeonesym", "ntxexx", "lmex").any(n::contains) }

    /** Accents that stand on their own before the letter they belong to. */
    fun accent(c: Int): Int = when (c) {
        0xAF, 0x2C9, 0x203E -> 0x0304
        0x2C6, '^'.code -> 0x0302
        0x2DC, '~'.code, 0x223C -> 0x0303
        0x2D9 -> 0x0307
        0xA8 -> 0x0308
        0xB4, 0x2CA -> 0x0301
        '`'.code, 0x2CB -> 0x0300
        0x2D8 -> 0x0306
        0x2C7 -> 0x030C
        0x2DA -> 0x030A
        0x2DD -> 0x030B
        in 0x0300..0x030C, 0x20D6, 0x20D7, 0x20D8, 0x20DB, 0x20DC -> c
        // Some fonts have an arrow of their own for this.
        0x20D1 -> 0x20D7
        else -> 0
    }

    /** Letters of a font whose shapes carry a meaning of their own. */
    fun letter(font: String, c: Int): Int {
        when (c) {
            0xB5 -> return 0x3BC
            0x2126 -> return 0x3A9
            0x2206 -> return 0x394
            // Symbol fonts call the two forms of phi the other way round.
            0x3C6, 0x3D5 -> return if (listOf("symbol", "standardsym").any(font.lowercase()::contains)) 0x3C6 + 0x3D5 - c else c
        }
        if (c !in 'A'.code..'Z'.code && c !in 'a'.code..'z'.code && c !in '0'.code..'9'.code) return c
        val n = font.lowercase()
        val upper = c in 'A'.code..'Z'.code
        return when {
            listOf("msbm", "bbm", "bbold", "dsrom", "txsyb", "ntxsyb").any(n::contains) -> if (upper) DOUBLE[c - 'A'.code].takeIf { it != 0 } ?: (0x1D538 + c - 'A'.code) else if (c in 'a'.code..'z'.code) 0x1D552 + c - 'a'.code else 0x1D7D8 + c - '0'.code
            upper && listOf("cmsy", "cmbsy", "txsy", "rsfs", "eusm", "mathsymbols", "mathcal").any(n::contains) -> SCRIPT[c - 'A'.code].takeIf { it != 0 } ?: (0x1D49C + c - 'A'.code)
            "eufm" in n || "eufb" in n -> if (upper) FRAKTUR[c - 'A'.code].takeIf { it != 0 } ?: (0x1D504 + c - 'A'.code) else if (c >= 'a'.code) 0x1D51E + c - 'a'.code else c
            else -> c
        }
    }

    private fun own(vararg letters: Pair<Char, Int>) = IntArray(26).also { a -> letters.forEach { (c, v) -> a[c - 'A'] = v } }
    private val DOUBLE = own('C' to 0x2102, 'H' to 0x210D, 'N' to 0x2115, 'P' to 0x2119, 'Q' to 0x211A, 'R' to 0x211D, 'Z' to 0x2124)
    private val SCRIPT = own('B' to 0x212C, 'E' to 0x2130, 'F' to 0x2131, 'H' to 0x210B, 'I' to 0x2110, 'L' to 0x2112, 'M' to 0x2133, 'R' to 0x211B)
    private val FRAKTUR = own('C' to 0x212D, 'H' to 0x210C, 'I' to 0x2111, 'R' to 0x211C, 'Z' to 0x2128)

    val INTEGRALS = setOf(0x222B, 0x222C, 0x222D, 0x222E, 0x222F, 0x2230, 0x2232, 0x2233, 0x2A0C)
    val SUMS = setOf(0x2211, 0x220F, 0x2210, 0x22C3, 0x22C2, 0x2A04, 0x2A06, 0x2A05, 0x22C0, 0x22C1, 0x2A00, 0x2A01, 0x2A02)
    fun isOperator(c: Int) = c in INTEGRALS || c in SUMS

    private val RELATIONS = "=<>≠≤≥⩽⩾≪≫≈∼≃≅≡≢∝≔≐≜→←⇒⇐⇔↦↔∈∉∋⊂⊆⊃⊇⊥≺≻⊢⊨:".map { it.code }.toSet()
    private val BINARY = "+−-±∓·×÷∗∘∙•⋆⊕⊖⊗⊙∩∪∧∨∖/*".map { it.code }.toSet()
    fun isRelation(c: Int) = c in RELATIONS
    fun isBinary(c: Int) = c in BINARY
    fun isPunctuation(c: Int) = c == ','.code || c == ';'.code || c == '.'.code || c == ':'.code

    val FUNCTIONS = ("sin cos tan cot sec csc sinh cosh tanh coth arcsin arccos arctan ln log lg exp lim max min sup inf limsup liminf det dim ker deg gcd arg Pr div rot grad curl tg ctg arctg arcctg sh ch th cth sgn sign Re Im tr Tr rank const").split(' ').toSet()
    /** Functions that have what they run over below them. */
    val WITH_LIMITS = setOf("lim", "max", "min", "sup", "inf", "det", "gcd", "Pr", "limsup", "liminf", "argmax", "argmin")

    const val OPENING = "([{⟨⌊⌈"
    const val CLOSING = ")]}⟩⌋⌉"
}
