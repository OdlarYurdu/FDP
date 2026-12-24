package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.PDFObject
import kotlin.math.abs

/**
 * The PostScript fonts of a page, as LaTeX embeds them. They cannot be put into the file a second time in a form other
 * readers accept, but the page can go on using the ones it has, with the codes they were given there.
 */
internal class SimpleFonts(page: PDFObject) {
    /** A font of the page and what it calls a glyph. */
    class Code(val reference: PDFObject, val code: Int)

    /** @property codes how the page writes each glyph */
    class Face(val codes: Map<Int, Code>)

    /** By name. LaTeX uses one font file with several sets of codes. */
    private val fonts = HashMap<String, ArrayList<PDFObject>>()

    init { page.getInheritable("Resources").withForms().forEach(::read) }

    private fun read(resources: PDFObject) {
        resources.get("Font").values().forEach { font ->
            val descriptor = font.get("FontDescriptor")
            if (!descriptor.get("FontFile").isStream) return@forEach
            val name = descriptor.get("FontName").takeIf { it.isName }?.asName()?.take(GlyphNames.LONGEST) ?: return@forEach
            val all = fonts.getOrPut(name) { ArrayList(1) }
            if (all.none { it.toString() == font.toString() }) all.add(font)
        }
    }

    /** Whether [font] is of this kind, so that nothing else can be done with it. */
    fun has(font: Font) = font.name.orEmpty() in fonts

    fun face(font: Font): Face? = try {
        val files = fonts[font.name.orEmpty()].orEmpty()
        // Different files of the same name number their glyphs differently.
        if (files.map { it.get("FontDescriptor").get("FontFile").toString() }.distinct().size > 1) null
        else files.map { read(it, font) }.reduceOrNull { a, b -> b + a }?.takeIf { it.isNotEmpty() }?.let(::Face)
    } catch (_: RuntimeException) {
        // A damaged font cannot be used again. Another one is taken then.
        null
    }

    private fun read(dictionary: PDFObject, font: Font): Map<Int, Code> {
        val file = dictionary.get("FontDescriptor").get("FontFile").readStream()
        val names = HashMap(GlyphNames.Type1.encoding(file))
        val encoding = dictionary.get("Encoding")
        val changes = encoding.takeIf { it.isDictionary }?.get("Differences")
        if (changes != null && changes.isArray) {
            var code = 0
            for (i in 0 until changes.size()) changes.get(i).let { if (it.isName) names[code++] = it.asName() else code = it.asInteger() }
        }
        val glyphs = GlyphNames.Type1.names(file).withIndex().associate { (i, name) -> name to i }
        val first = dictionary.get("FirstChar").asInteger()
        val widths = dictionary.get("Widths")
        val codes = HashMap<Int, Code>()
        for ((code, name) in names) {
            val glyph = glyphs[name]?.takeIf { it > 0 } ?: continue
            val width = if (code - first in 0 until widths.size()) widths.get(code - first).asFloat() else continue
            // The number of the glyph was only counted, so its width has to agree.
            if (abs(font.advanceGlyph(glyph) * 1000 - width) < 3f) codes[glyph] = Code(dictionary, code)
        }
        return codes
    }
}

/** These resources and those of the drawings within the page. Drawings can contain each other, so every one counts once. */
internal fun PDFObject?.withForms(): List<PDFObject> {
    val result = ArrayList<PDFObject>()
    val seen = HashSet<String>()
    fun visit(resources: PDFObject?, depth: Int) {
        if (resources == null || !resources.isDictionary || depth > 4 || seen.size > MOST_FORMS) return
        result.add(resources)
        resources.get("XObject").values().take(200).forEach {
            if (it.get("Subtype").asName() == "Form" && seen.size <= MOST_FORMS && (!it.isIndirect || seen.add(it.toString()))) visit(it.get("Resources"), depth + 1)
        }
    }
    visit(this, 0)
    return result
}

private const val MOST_FORMS = 500

internal fun PDFObject?.keys(): List<String> = if (this == null || !isDictionary) emptyList() else map { it.asName() }

internal fun PDFObject?.values(): List<PDFObject> = if (this == null || !isDictionary) emptyList() else map { key -> get(key.asName()) }
