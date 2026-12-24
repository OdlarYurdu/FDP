package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.Rect
import java.util.Locale

/**
 * A formula that stands in a line of text. The page has it as the only letter of a font of its own, so it moves, wraps
 * and goes with the words around it, in every reader. All measures are for letters of size 1.
 * @property code the letter that stands for it, in an area Unicode leaves free
 * @property reference its font when it is on a page already
 * @property drawing what it looks like when it is new
 */
internal class TextFormula(
    val code: Int, val latex: String, val width: Float, val ascent: Float, val descent: Float, val reference: PDFObject? = null, private val drawing: Formula? = null,
    /** The same as an equation for Word, or empty. */
    val omml: String = drawing?.omml.orEmpty(),
) {
    /** Adds the font to the document. */
    fun write(pdf: PDFDocument): PDFObject {
        val f = checkNotNull(drawing)
        fun n(v: Float) = String.format(Locale.ROOT, "%.2f", v * UNIT)
        val glyph = "${n(width)} 0 0 ${n(-descent)} ${n(width)} ${n(ascent)} d1\nq 1 0 0 1 ${String.format(Locale.ROOT, "%.2f", SIDE - f.x)} 0 cm\n${f.drawing}\nQ"
        val font = pdf.newDictionary()
        font.put("Type", pdf.newName("Font"))
        font.put("Subtype", pdf.newName("Type3"))
        font.put("Name", pdf.newName(NAME))
        font.put("FontBBox", Rect(0f, -descent * UNIT, width * UNIT, ascent * UNIT))
        font.put("FontMatrix", pdf.newArray().apply { for (v in listOf(1 / UNIT, 0f, 0f, 1 / UNIT, 0f, 0f)) append(pdf.newReal(v)) })
        font.put("CharProcs", pdf.newDictionary().apply { put(NAME, pdf.addStream(glyph)) })
        font.put("Encoding", pdf.newDictionary().apply {
            put("Type", pdf.newName("Encoding"))
            put("Differences", pdf.newArray().apply { append(pdf.newInteger(BYTE)); append(pdf.newName(NAME)) })
        })
        font.put("FirstChar", BYTE)
        font.put("LastChar", BYTE)
        font.put("Widths", pdf.newArray().apply { append(pdf.newReal(width * UNIT)) })
        font.put("Resources", pdf.newDictionary())
        val letter = String(Character.toChars(code)).map { String.format(Locale.ROOT, "%04X", it.code) }.joinToString("")
        font.put("ToUnicode", pdf.addStream(
            "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n/CIDSystemInfo <</Registry(Adobe)/Ordering(UCS)/Supplement 0>> def\n/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n" +
                "1 begincodespacerange\n<00> <FF>\nendcodespacerange\n1 beginbfchar\n<${String.format(Locale.ROOT, "%02X", BYTE)}> <$letter>\nendbfchar\nendcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n",
        ))
        font.put(LATEX, pdf.newString(latex))
        if (omml.isNotEmpty()) font.put(OMML, pdf.newString(omml))
        font.put(CODE, code)
        return pdf.addIndirect(font)
    }

    companion object {
        const val NAME = "FDPFormula"
        private const val LATEX = "FDP_Formula"
        private const val OMML = "FDP_Word"
        private const val CODE = "FDP_Code"
        private const val UNIT = 1000f
        /** Free space on both sides. */
        private const val SIDE = 60f
        /** What stands for the formula in the operators of the page. */
        const val BYTE = 0x66
        const val FIRST = 0x100000
        const val LAST = 0x10FFFD

        fun isCode(c: Int) = c in FIRST..LAST

        fun of(code: Int, f: Formula) = TextFormula(code, f.latex, (f.width + 2 * SIDE) / UNIT, (f.bottom + f.height) / UNIT, -f.bottom / UNIT, drawing = f)

        /** The formulas in the text of a page, by their letters. */
        fun on(page: PDFObject): Map<Int, TextFormula> {
            val result = HashMap<Int, TextFormula>()
            for (resources in page.getInheritable("Resources").withForms()) for (font in resources.get("Font").values()) {
                val latex = font.get(LATEX)
                val code = font.get(CODE)
                val box = font.get("FontBBox")
                if (!latex.isString || !code.isInteger || !isCode(code.asInteger()) || !box.isArray || box.size() != 4) continue
                result.getOrPut(code.asInteger()) { TextFormula(code.asInteger(), latex.asString(), box.get(2).asFloat() / UNIT, box.get(3).asFloat() / UNIT, -box.get(1).asFloat() / UNIT, font, omml = font.get(OMML).let { if (it.isString) it.asString() else "" }) }
            }
            return result
        }

        /** [text] without the letters that stand for formulas, which mean nothing anywhere else. */
        fun without(text: String) = if (text.none(Char::isSurrogate)) text else buildString { text.codePoints().forEach { if (!isCode(it)) appendCodePoint(it) } }
    }
}
