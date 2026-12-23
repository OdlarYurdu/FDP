package az.odlaryurdu.fdp.engine.word

/** Names of PDF fonts the way Word knows them. Fonts nobody else has are replaced by a usual one of their kind. */
internal object FontNames {
    private val KNOWN = listOf(
        "Times New Roman", "Arial Narrow", "Arial Black", "Arial", "Courier New", "Calibri Light", "Calibri", "Cambria Math", "Cambria", "Aptos Display", "Aptos", "Candara", "Consolas",
        "Constantia", "Corbel", "Verdana", "Tahoma", "Trebuchet MS", "Georgia", "Garamond", "Palatino Linotype", "Book Antiqua", "Bookman Old Style", "Century Gothic", "Century Schoolbook",
        "Comic Sans MS", "Impact", "Segoe UI", "Franklin Gothic Book", "Gill Sans MT", "Lucida Console", "Lucida Sans", "Microsoft Sans Serif", "Sylfaen", "Roboto", "Open Sans", "Lato", "Montserrat", "Noto Sans", "Noto Serif",
    ).associateBy { it.filter(Char::isLetter).lowercase() }

    private val SAME = mapOf(
        "helvetica" to "Arial", "helveticaneue" to "Arial", "arialmt" to "Arial", "arimo" to "Arial", "liberationsans" to "Arial", "nimbussans" to "Arial", "timesnewromanps" to "Times New Roman", "timesnewromanpsmt" to "Times New Roman",
        "times" to "Times New Roman", "tinos" to "Times New Roman", "liberationserif" to "Times New Roman", "nimbusroman" to "Times New Roman", "nimbusromno" to "Times New Roman", "courier" to "Courier New", "couriernewps" to "Courier New", "couriernewpsmt" to "Courier New",
        "cousine" to "Courier New", "liberationmono" to "Courier New", "nimbusmono" to "Courier New", "carlito" to "Calibri", "caladea" to "Cambria", "trebuchet" to "Trebuchet MS", "segoe" to "Segoe UI", "comicsans" to "Comic Sans MS",
        "palatino" to "Palatino Linotype", "dejavusansmono" to "Consolas", "menlo" to "Consolas", "robotomono" to "Consolas",
    )
    private val STYLE = Regex("""(bold|italic|oblique|regular|roman|medium|semibold|demibold|semi|demi|light|black|heavy|book|thin|condensed|cond|extra|ultra|obli|ital|regu|medi)+$""")
    private val SERIF = listOf("serif", "cmr", "cmb", "cmti", "sfrm", "lmroman", "minion", "garamond", "book", "roman", "baskerville", "charter", "utopia", "merriweather", "playfair", "libertine", "stix", "newtx", "ptserif", "song", "ming")
    private val SANS = listOf("sans", "gothic", "cmss", "lmsans", "inter", "ubuntu", "myriad", "frutiger", "futura", "univers", "poppins", "nunito", "raleway", "helv", "grotesk", "ptsans")

    private val MATH = listOf("cmmi", "cmsy", "cmex", "cmbsy", "msam", "msbm", "math", "mtsy", "mtex", "txsy", "txex", "txmi", "stixsize", "eufm", "rsfs", "bbm")

    /** Whether letter [c] of this font belongs to a formula. */
    fun isMath(pdfName: String, c: Int) = c in 0x2200..0x22FF || c in 0x1D400..0x1D7FF || pdfName.lowercase().let { n -> MATH.any(n::contains) }

    /** Font with the large signs of formulas; it only marks them until they have become pictures. */
    const val LARGE_SIGNS = "Cambria Math"

    fun family(pdfName: String, mono: Boolean, serif: Boolean): String {
        if ("cmex" in pdfName.lowercase()) return LARGE_SIGNS
        val plain = pdfName.substringAfter('+').substringBefore(',').substringBefore('-')
        val key = plain.lowercase().filter(Char::isLetter)
        KNOWN[key]?.let { return it }
        SAME[key]?.let { return it }
        val root = key.removeSuffix("mt").removeSuffix("ps").replace(STYLE, "")
        KNOWN[root]?.let { return it }
        SAME[root]?.let { return it }
        val all = pdfName.lowercase()
        return when {
            mono || "mono" in all || "courier" in all || "cmtt" in all || "code" in all -> "Courier New"
            SANS.any(all::contains) && "serif" !in all.replace("sansserif", "") -> "Arial"
            serif || SERIF.any(all::contains) -> "Times New Roman"
            else -> "Arial"
        }
    }

    /** Height of a single line in Word as a multiple of the letter size. */
    fun lineHeight(family: String) = when (family) {
        "Calibri", "Calibri Light" -> 1.2207f
        "Cambria", "Consolas" -> 1.1719f
        "Aptos", "Aptos Display" -> 1.28f
        "Verdana" -> 1.2154f
        "Tahoma" -> 1.207f
        "Segoe UI" -> 1.33f
        "Georgia" -> 1.136f
        "Courier New" -> 1.1328f
        else -> 1.1499f
    }
}
