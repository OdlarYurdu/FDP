package az.odlaryurdu.fdp.engine

import az.odlaryurdu.fdp.engine.word.DocxWriter
import az.odlaryurdu.fdp.engine.word.FontNames
import az.odlaryurdu.fdp.engine.word.Look
import az.odlaryurdu.fdp.engine.word.MathSigns
import az.odlaryurdu.fdp.engine.word.PageItems
import az.odlaryurdu.fdp.engine.word.PageReader
import az.odlaryurdu.fdp.engine.word.Picture
import az.odlaryurdu.fdp.engine.word.SourceChar
import az.odlaryurdu.fdp.engine.word.SourceImage
import az.odlaryurdu.fdp.engine.word.SourceLink
import az.odlaryurdu.fdp.engine.word.SourcePage
import az.odlaryurdu.fdp.engine.word.SourceVector
import az.odlaryurdu.fdp.engine.word.WordDocument
import az.odlaryurdu.fdp.engine.word.Written
import az.odlaryurdu.fdp.reader.Pixels
import az.odlaryurdu.fdp.reader.ScanMath
import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.DrawDevice
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.Pixmap
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Quad
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.StructuredTextWalker
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Turns a document into a Word document with paragraphs, lists, tables and pictures. Pages are added
 * one by one on the engine thread; [write] needs the engine no more. Pictures wait in [folder].
 *
 * @param slides the pages are slides of a presentation. Of other documents they are when they have such a shape.
 */
class WordExport(private val folder: File, private val slides: Boolean = false) : Closeable {
    private val pages = ArrayList<PageItems>()
    private var files = 0
    /** The pictures so far. Letterheads and the backgrounds of slides come again on every page. */
    private val known = HashMap<String, Picture>()

    /** Letters found so far. A scan without recognized text has none. */
    var letters = 0
        private set

    init {
        folder.mkdirs()
    }

    fun add(session: PdfSession, index: Int) {
        val page = session.page(index)
        val text = page.toStructuredText("preserve-whitespace,preserve-images,collect-styles")
        try {
            val walker = Walker()
            text.walk(walker)
            val written = if (walker.lines.none { l -> l.any { TextFormula.isCode(it.c) } }) emptyMap() else (page as? PDFPage)?.let { TextFormula.on(it.`object`) }.orEmpty()
            val lines = (if (walker.lines.none { l -> l.any(::fromFormula) }) walker.lines else known(page, walker))
                .let { all -> if (written.isEmpty()) all else all.map { l -> l.map { c -> written[c.c]?.let { equation(page, c, it) } ?: c } } }
            val bounds = page.bounds
            val drawn = drawn(page)
            val shapes = framed(shapes(page, drawn), lines)
            val source = SourcePage(
                bounds.x1 - bounds.x0, bounds.y1 - bounds.y0, lines, shapes,
                walker.images.mapNotNull { (box, matrix, image) ->
                    val seen = drawn.cropped.firstOrNull { (all, _) -> abs(all.x0 - box.x0) < 1 && abs(all.y0 - box.y0) < 1 && abs(all.x1 - box.x1) < 1 && abs(all.y1 - box.y1) < 1 }?.second
                    if (seen == null) SourceImage(box) { load(image, matrix) } else if (seen.width < 1 || seen.height < 1) null else SourceImage(seen) { null }
                },
                page.links.orEmpty().mapNotNull { l -> l.uri?.takeIf { l.isExternal }?.let { SourceLink(l.bounds.toPRect(), it) } },
                walker.turned, scanned = walker.hidden > walker.shown, photos = { photos(page) }, render = { render(page, it) }, picture = { render(page, it) { to -> SlideDevice(to, 1f, emptyList(), emptyList()) } }, ground = { box -> draw(page, box, min(1f, sqrt(MAX_PIXELS / max(1f, box.width * box.height))), { GroundDevice(it, box.width * box.height * 0.3f) }, ::encode) },
                backdrop = if (lines.size < MOST_LINES && (slides || isSlide(bounds.x1 - bounds.x0, bounds.y1 - bounds.y0) && walker.hidden <= walker.shown)) { keep, tables -> backdrop(page, keep, tables) } else null,
                fromSlides = slides,
            )
            letters += walker.lines.sumOf { l -> l.count { it.c > 32 } }
            pages += PageReader.read(source)
        } finally {
            text.destroy()
        }
    }

    fun write(out: OutputStream, title: String = "") = DocxWriter(WordDocument(pages).build(), title).write(out)

    override fun close() {
        folder.listFiles()?.forEach { it.delete() }
        folder.delete()
    }

    // ---- Formulas -----------------------------------------------------------------------------

    /** A formula that was written into the line with this app: as an equation, or else as a little picture. */
    private fun equation(page: Page, c: SourceChar, formula: TextFormula): SourceChar {
        val box = PRect(c.x0, c.base - formula.ascent * c.size, c.x1, c.base + formula.descent * c.size)
        val known = Written.of(formula.omml)?.let { az.odlaryurdu.fdp.engine.word.Formula(listOf(it), box, c.base, c.size, c.look.color) }
        val picture = if (known == null) render(page, box) else null
        return SourceChar(SourceChar.PICTURE, c.x0, c.x1, c.base, c.size, c.look, picture = picture?.let { box to it }, formula = known)
    }

    private val ink = PrintedInk.Shapes()
    private val names = GlyphNames()

    private fun fromFormula(c: SourceChar) = c.math || c.c == UNKNOWN || c.c > 32 && MathSigns.accent(c.c) != 0 && c.c > 127

    private fun isCombining(c: Int) = c in 0x300..0x36F || c in 0x20D0..0x20F0

    /** Finds out where the letters of formulas have their ink and what the signs are that have no letter. */
    private fun known(page: Page, walker: Walker): List<List<SourceChar>> {
        val printed = PrintedInk(ink)
        try {
            page.run(printed, Matrix(), null)
            printed.close()
        } finally {
            printed.destroy()
        }
        (page as? PDFPage)?.let { names.read(it.`object`) { font -> MathSigns.isLarge(font) || font in walker.unknown } }
        return walker.lines.map { line ->
            line.map { c ->
                val font = walker.fonts[c].orEmpty()
                val glyph = if (c.c <= 32) null else if (isCombining(c.c)) printed.accent(c.c, c.x0, c.base, font, c.size) else printed.at(c.x0, c.base, font, c.c)
                val where = glyph?.ink ?: return@map c
                val large = MathSigns.isLarge(glyph.font)
                val sign = if (c.c == UNKNOWN || large) names.of(glyph.font, glyph.number)?.let(MathSigns::ofName)?.takeIf { it != 0 } ?: MathSigns.usual(c.c) else MathSigns.letter(glyph.font, c.c)
                // Large signs hang from the line; their middle is as high as that of a minus.
                val on = if (large && MathSigns.accent(sign) == 0) where.centerY + c.size * MathSigns.AXIS else c.base
                if (sign == c.c && !large) c.inked(where) else c.known(sign, on, where)
            }
        }
    }

    /** A frame with round corners around running text is one of straight lines in Word; around a few words it belongs to a drawing. */
    private fun framed(all: List<SourceVector>, lines: List<List<SourceChar>>): List<SourceVector> {
        val texts = all.mapNotNull { it.frame }.distinct().associateWith { f -> lines.any { l -> l.count { it.c > 32 && it.centerX in f.x0..f.x1 && it.centerY in f.y0..f.y1 } > 24 } }
        return all.flatMap { v ->
            val f = v.frame
            if (f == null || !texts.getValue(f)) listOf(v)
            else if (!v.stroked) listOf(SourceVector(f, v.color, stroked = false, rectangle = true))
            else if (v.rectangle) listOf(v)
            else {
                val y = if (v.box.centerY < f.centerY) f.y0 else f.y1
                val x = if (v.box.centerX < f.centerX) f.x0 else f.x1
                listOf(PRect(v.box.x0, y - 0.3f, v.box.x1, y + 0.3f), PRect(x - 0.3f, v.box.y0, x + 0.3f, v.box.y1)).map { SourceVector(it, v.color, stroked = true, rectangle = true) }
            }
        }
    }

    private fun drawn(page: Page): DrawnShapes {
        val device = DrawnShapes()
        try {
            page.run(device, Matrix(), null)
            device.close()
        } finally {
            device.destroy()
        }
        return device
    }

    private fun shapes(page: Page, device: DrawnShapes): List<SourceVector> {
        // A gradient becomes an area of its middle colour, so that white text on it stays readable.
        val shades = device.shades.distinct().filter { it.width > 3 && it.height > 3 }.take(MAX_SHADES).mapNotNull { box ->
            val scale = 6f / max(box.width, box.height)
            draw(page, box, scale) { pix ->
                val s = pix.samples
                fun mean(k: Int) = (k until s.size step 3).sumOf { s[it].toInt() and 255 } / (s.size / 3)
                SourceVector(box, (mean(0) shl 16) or (mean(1) shl 8) or mean(2), stroked = false, rectangle = true, gradient = true)
            }
        }
        return shades + device.vectors
    }

    // ---- Pictures -----------------------------------------------------------------------------

    /** The picture itself, without what is printed over it. Null when only drawing the page shows it as it is. */
    private fun load(image: Image, matrix: Matrix): Picture? {
        val upright = matrix.a > 0 && matrix.d > 0 && abs(matrix.b) < 0.01f && abs(matrix.c) < 0.01f
        if (!upright || image.imageMask || image.mask != null) return null
        if (image.width.toLong() * image.height > MAX_PIXELS || image.width < 2 || image.height < 2) return null
        val raw = image.toPixmap()
        return try {
            if (raw.alpha || raw.colorSpace == null) return null
            if (raw.numberOfComponents == 3) encode(raw) else raw.convertToColorSpace(ColorSpace.DeviceRGB, null, null, 0, false).let { rgb ->
                try { encode(rgb) } finally { rgb.destroy() }
            }
        } finally {
            raw.destroy()
        }
    }

    private fun render(page: Page, box: PRect, through: ((DrawDevice) -> QuietDevice)? = null): Picture? = draw(page, box, min(SCALE, sqrt(MAX_PIXELS / max(1f, box.width * box.height))), through, ::encode)

    /** The shapes that presentations have: 4:3, 16:10 and 16:9. No paper is like that. */
    private fun isSlide(width: Float, height: Float) = (width / height).let { r -> abs(r - 4 / 3f) < 0.012f || abs(r - 1.6f) < 0.012f || abs(r - 16 / 9f) < 0.02f }

    /** Everything on a slide but its text. */
    private fun backdrop(page: Page, keep: List<PRect>, tables: List<PRect>): Picture? {
        val box = page.bounds.toPRect()
        val scale = min(SCALE, SLIDE / max(box.width, box.height))
        return draw(page, box, scale, { SlideDevice(it, scale, keep, tables) }) { pix -> if (pix.samples.all { it == (-1).toByte() }) null else encode(pix) }
    }

    /** @param through what decides which parts of the page are drawn */
    private fun <T> draw(page: Page, box: PRect, scale: Float, through: ((DrawDevice) -> QuietDevice)? = null, use: (Pixmap) -> T): T? {
        val x0 = (box.x0 * scale).toInt()
        val y0 = (box.y0 * scale).toInt()
        val w = (box.width * scale).toInt()
        val h = (box.height * scale).toInt()
        if (w < 1 || h < 1) return null
        val pix = Pixmap(ColorSpace.DeviceRGB, x0, y0, w, h)
        return try {
            pix.clear(255)
            val device = DrawDevice(pix)
            if (through == null) page.run(device, Matrix(scale, scale), null) else through(device).let { g -> page.run(g, Matrix(scale, scale), null); g.destroy() }
            device.close()
            device.destroy()
            use(pix)
        } finally {
            pix.destroy()
        }
    }

    /** Drawings stay exact; photos would be far too large that way. */
    private fun photos(page: Page): List<PRect> {
        val box = page.bounds.toPRect()
        return draw(page, box, LOOK / max(box.width, box.height)) { pix ->
            val s = pix.samples
            val pixels = Pixels(pix.width, pix.height, IntArray(pix.width * pix.height) { ((s[it * 3].toInt() and 255) shl 16) or ((s[it * 3 + 1].toInt() and 255) shl 8) or (s[it * 3 + 2].toInt() and 255) })
            ScanMath.photos(pixels).map { PRect(it.x0 * box.width, it.y0 * box.height, it.x1 * box.width, it.y1 * box.height) }
        }.orEmpty()
    }

    private fun encode(pix: Pixmap): Picture {
        val png = pix.asPNG().let { b -> b.asByteArray().also { _ -> b.destroy() } }
        if (png.size < 150_000) return keep(png, "png")
        val jpeg = pix.asJPEG(88, false).let { b -> b.asByteArray().also { _ -> b.destroy() } }
        return if (jpeg.size < png.size * 0.6) keep(jpeg, "jpeg") else keep(png, "png")
    }

    private fun keep(bytes: ByteArray, type: String): Picture {
        val id = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
        return known.getOrPut(id) { Picture(bytes, type, File(folder, "${files++}"), id) }
    }

    // ---- Page content -------------------------------------------------------------------------

    private class Walker : StructuredTextWalker {
        val lines = ArrayList<List<SourceChar>>()
        val images = ArrayList<Triple<PRect, Matrix, Image>>()
        val turned = ArrayList<PRect>()
        /** Fonts with signs that have no letter, and the font of every letter. */
        val unknown = HashSet<String>()
        val fonts = java.util.IdentityHashMap<SourceChar, String>()
        var hidden = 0
        var shown = 0
        private var line = ArrayList<SourceChar>()
        private var level = true
        private var box: PRect? = null
        private var fontOf: Triple<Font, Int, Look>? = null

        override fun beginLine(bbox: Rect?, wmode: Int, dir: Point) {
            line = ArrayList()
            level = wmode == 0 && dir.x > 0.999f
            box = bbox?.toPRect()
        }

        override fun endLine() {
            if (line.none { it.c > 32 }) return
            if (level) lines += line else box?.let { turned += it }
        }

        override fun onChar(c: Int, origin: Point, font: Font, size: Float, quad: Quad, argb: Int, flags: Int, bidi: Int) {
            if (c > 32) if (flags and (FILLED or STROKED) == 0) hidden++ else shown++
            val name = font.name.orEmpty()
            val color = argb and 0xFFFFFF
            val known = fontOf?.takeIf { it.first === font && it.second == (color or (flags and BOLD shl 24)) }?.third
            val look = known ?: name.lowercase().let { low ->
                Look(
                    FontNames.family(name, font.isMono, font.isSerif),
                    bold = flags and BOLD != 0 || font.isBold || "bold" in low || low.endsWith("medi"),
                    italic = font.isItalic || "cmmi" in low || "txmi" in low || "italic" in low || "oblique" in low || low.endsWith("ital"), color,
                )
            }.also { fontOf = Triple(font, color or (flags and BOLD shl 24), it) }
            if (c == UNKNOWN) unknown += name
            val letter = SourceChar(
                if (Character.isSpaceChar(c)) 32 else c, min(quad.ll_x, quad.ul_x), max(quad.lr_x, quad.ur_x), origin.y, (size * 100 + 0.5f).toInt() / 100f, look,
                math = FontNames.isMath(name, c),
            )
            fonts[letter] = name
            line += letter
        }

        override fun onImageBlock(bbox: Rect?, transform: Matrix?, image: Image?) {
            if (bbox != null && transform != null && image != null) images += Triple(bbox.toPRect(), transform, image)
        }

        /** Must never be called, see [DrawnShapes]. */
        override fun onVector(bbox: Rect?, info: StructuredTextWalker.VectorInfo?, argb: Int) = Unit
        override fun beginTextBlock(bbox: Rect?, flags: Int) = Unit
        override fun endTextBlock() = Unit
        override fun beginStruct(standard: String?, raw: String?, index: Int) = Unit
        override fun endStruct() = Unit
    }

    private companion object {
        const val UNKNOWN = 0xFFFD
        const val BOLD = 8
        const val FILLED = 16
        const val STROKED = 32
        const val SCALE = 200f / 72f
        const val MAX_PIXELS = 6_000_000f
        const val MAX_SHADES = 12
        /** No slide has as many, and each is compared with all others. */
        const val MOST_LINES = 1500
        /** The longer side of the picture of a slide. */
        const val SLIDE = 1920f
        /** The longer side of the picture in which photographs are looked for. */
        const val LOOK = 900f
    }
}
