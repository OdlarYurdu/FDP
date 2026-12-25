package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.DefaultColorSpaces
import com.artifex.mupdf.fitz.Device
import com.artifex.mupdf.fitz.DrawDevice
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Path
import com.artifex.mupdf.fitz.Pixmap
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.Shade
import com.artifex.mupdf.fitz.StrokeState
import com.artifex.mupdf.fitz.Text
import com.artifex.mupdf.fitz.TextWalker

/**
 * Draws a page on black paper with [screen]. Everything that is written or drawn gets a colour that suits it, and pictures
 * stay as they are. Only pictures that are the page itself, as in a scan, change with it.
 *
 * @param known what was found out about the page
 * @param page the whole page, in the space of [screen]
 * @param scale pixels of [screen] for a point of the page
 */
internal class OledDevice(private val screen: Device, private val known: Known, private val page: PRect, private val scale: Float) : Device() {

    /**
     * What has to be known about a page before it is drawn, and does not change until the page does.
     * @property lights where light letters stand, in points; what is behind those stays dark
     * @property written how much of the page real letters take up, in square points: hardly any in a scan
     */
    class Known(val lights: List<PRect>, val written: Float) {
        /** What the pictures are, by their number on the page. */
        val pictures = HashMap<Int, Picture>()
        /** The colour of shades that only have one. */
        val plain = HashMap<Int, Int>()
    }

    /** What happens to a picture or a shade: it stays, stays on a piece of white paper, is only a colour, gets darker, or changes like the letters. */
    enum class Picture {
        STAYS, STAYS_ON_PAPER, PLAIN, DIMS, TURNS, TURNS_IN_COLOR;

        val turns get() = this >= TURNS
    }

    /** Finds the light letters of a page. */
    class Lights : QuietDevice() {
        val found = ArrayList<PRect>()
        var written = 0f
            private set
        private val colors = Colors()
        override fun fillText(text: Text?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
            val box = text?.getBounds(HAIR, ctm ?: return)?.toPRect() ?: return
            written += box.width * box.height
            if (found.size < MOST && OledColors.isLight(colors.of(cs, color, cp) ?: return)) found += box
        }
    }

    /** Colours of any kind as red, green and blue. */
    private class Colors {
        private val known = HashMap<String, Int>()

        fun of(cs: ColorSpace?, color: FloatArray?, cp: Int): Int? {
            if (cs == null || color == null) return null
            fun byte(v: Float) = (v * 255 + 0.5f).toInt().coerceIn(0, 255)
            return when {
                cs.isGray && color.isNotEmpty() -> byte(color[0]) * 0x010101
                cs.isRGB && color.size >= 3 -> byte(color[0]) shl 16 or (byte(color[1]) shl 8) or byte(color[2])
                else -> known.getOrPut("$cs ${color.joinToString()}") { sample(1) { d -> d.fillPath(square, false, Matrix(), cs, color, 1f, cp) }[0] and 0xFFFFFF }
            }
        }
    }

    private val colors = Colors()
    /** Inside a mask colours say how much can be seen, not what it looks like. */
    private var masks = 0
    private var pictures = 0
    /** What letters may stand on, the last one on top: true for pictures. */
    private val grounds = ArrayList<Pair<PRect, Boolean>>()

    private fun floats(rgb: Int) = floatArrayOf((rgb shr 16 and 0xFF) / 255f, (rgb shr 8 and 0xFF) / 255f, (rgb and 0xFF) / 255f)

    /** Draws with the new colour, or the old one when that stays. */
    private inline fun recolor(cs: ColorSpace?, color: FloatArray?, cp: Int, new: (Int) -> Int, draw: (ColorSpace?, FloatArray?) -> Unit) {
        val old = if (masks > 0) null else colors.of(cs, color, cp)
        val now = old?.let(new)
        if (now == null || now == old) draw(cs, color) else draw(ColorSpace.DeviceRGB, floats(now))
    }

    /** Above 0 within an arrow, which is a line although it is drawn as a shape. */
    private var arrows = 0

    override fun fillPath(path: Path, evenOdd: Boolean, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        val box = if (masks > 0) null else path.getBounds(HAIR, ctm)?.toPRect()
        if (box != null && arrows == 0 && alpha > 0.5f && box.width > SIGN * scale && box.height > SIGN * scale) stand(box, false)
        recolor(cs, color, cp, { rgb ->
            when {
                box == null -> rgb
                arrows > 0 || minOf(box.width, box.height) < LINE * scale -> OledColors.line(rgb)
                // A small dark shape is a sign of its own, or it is there to carry one.
                (OledColors.isDark(rgb) && box.isWithin(SIGN) || OledColors.luminance(rgb) < 0.14f && box.isWithin(DOT)) && !box.holdsLight -> OledColors.letter(rgb)
                else -> OledColors.area(rgb, isPaper = box.isMostOfPage)
            }
        }) { newCs, new -> to.fillPath(path, evenOdd, ctm, newCs, new, alpha, cp) }
    }

    private fun PRect.isWithin(points: Float) = width < points * scale && height < points * scale
    private val PRect.holdsLight get() = known.lights.any { l -> l.centerX * scale in x0..x1 && l.centerY * scale in y0..y1 }
    private val PRect.isMostOfPage get() = width * height > page.width * page.height * 0.6f

    override fun strokePath(path: Path, stroke: StrokeState, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) =
        recolor(cs, color, cp, OledColors::line) { newCs, new -> to.strokePath(path, stroke, ctm, newCs, new, alpha, cp) }

    override fun fillText(text: Text?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) = recolor(cs, color, cp, OledColors::letter) { newCs, new ->
        // Dark letters were chosen for a light picture. That stays light, so the letters need an edge.
        if (new !== color && text != null && ctm != null) text.getBounds(HAIR, ctm)?.toPRect()?.let { box ->
            if (isPictureAt(box)) {
                val edge = StrokeState(StrokeState.LINE_CAP_ROUND, StrokeState.LINE_JOIN_ROUND, sizeOf(text) * 0.12f, 4f)
                to.strokeText(text, edge, ctm, ColorSpace.DeviceRGB, floats(0), alpha * 0.55f, cp)
            }
        }
        to.fillText(text, ctm, newCs, new, alpha, cp)
    }

    private fun stand(box: PRect, isPicture: Boolean) {
        // Every letter looks through them.
        if (grounds.size >= MOST_GROUNDS) grounds.subList(0, MOST_GROUNDS / 2).clear()
        grounds += box to isPicture
    }

    private fun isPictureAt(box: PRect) = grounds.lastOrNull { (g, _) -> g.intersects(box) }?.second == true

    private fun sizeOf(text: Text): Float {
        var size = 0f
        text.walk(object : TextWalker {
            override fun showGlyph(font: Font?, trm: Matrix, glyph: Int, unicode: Int, wmode: Boolean) { size = maxOf(size, kotlin.math.hypot(trm.c, trm.d)) }
        })
        return size
    }

    override fun strokeText(text: Text?, stroke: StrokeState?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) =
        recolor(cs, color, cp, OledColors::letter) { newCs, new -> to.strokeText(text, stroke, ctm, newCs, new, alpha, cp) }

    override fun fillImageMask(image: Image?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        val box = ctm?.let(::boxOf)
        recolor(cs, color, cp, { if (box?.isMostOfPage == true && !OledColors.isDark(it)) OledColors.area(it, true) else OledColors.letter(it) }) { newCs, new ->
            to.fillImageMask(image, ctm, newCs, new, alpha, cp)
        }
    }

    private fun boxOf(ctm: Matrix) = PRect.bounding(listOf(PPoint(0f, 0f), PPoint(1f, 0f), PPoint(0f, 1f), PPoint(1f, 1f)).map(Affine.from(ctm)::apply))

    /** What the page is cut down to. */
    private val clips = arrayListOf(page)
    private fun clip(box: PRect? = null) { clips += box?.within(clips.last()) ?: clips.last() }

    /** What can be seen of the next picture, which says whether that needs paper behind it. */
    private var mask: Pair<Image?, Matrix?>? = null
    /** Everything but a picture goes here. */
    private val to: Device
        get() {
            mask?.let { (image, ctm) -> mask = null; screen.clipImageMask(image, ctm) }
            return screen
        }

    override fun clipImageMask(image: Image?, ctm: Matrix?) {
        val out = to
        clip(ctm?.let(::boxOf))
        if (masks > 0) out.clipImageMask(image, ctm) else mask = image to ctm
    }

    override fun fillImage(image: Image?, ctm: Matrix?, alpha: Float, cp: Int) {
        if (image == null || ctm == null || masks > 0) return to.fillImage(image, ctm, alpha, cp)
        val box = boxOf(ctm)
        val shape = mask?.first?.takeIf { image.mask != null }
        val kind = known.pictures.getOrPut(pictures++) {
            val whole = Matrix(SAMPLE.toFloat(), SAMPLE.toFloat())
            if (shape == null && !box.isMostOfPage) Picture.STAYS
            else Look(sample(SAMPLE) { if (shape != null) it.clipImageMask(shape, whole); it.fillImage(image, whole, 1f, cp); if (shape != null) it.popClip() }).let {
                if (if (shape != null) it.isDarkOnNothing else it.isPaper(isScan = known.written * scale * scale < page.width * page.height * 0.03f)) it.turns else if (shape != null && it.needsPaper) Picture.STAYS_ON_PAPER else Picture.STAYS
            }
        }
        if (kind.turns) return turned(box, alpha, kind) { to.fillImage(image, ctm, 1f, cp) }
        val isOnPicture = isPictureAt(box)
        stand(box, true)
        if (kind == Picture.STAYS_ON_PAPER && !isOnPicture) screen.fillPath(square, false, ctm, ColorSpace.DeviceRGB, floats(0xFFFFFF), alpha, 0)
        to.fillImage(image, ctm, alpha, cp)
    }

    override fun fillShade(shade: Shade?, ctm: Matrix?, alpha: Float, cp: Int) {
        val box = if (shade == null || ctm == null || masks > 0) null else shade.getBounds(ctm)?.toPRect()?.let(clips.last()::within)
        if (box == null) return to.fillShade(shade, ctm, alpha, cp)
        val number = pictures++
        if (box.width <= 0 || box.height <= 0) return
        val kind = known.pictures.getOrPut(number) {
            val fit = Affine.from(ctm!!).then(Affine(SAMPLE / box.width, 0f, 0f, SAMPLE / box.height, -box.x0 * SAMPLE / box.width, -box.y0 * SAMPLE / box.height))
            Look(sample(SAMPLE) { it.fillShade(shade, Matrix(fit.a, fit.b, fit.c, fit.d, fit.e, fit.f), 1f, cp) }).let {
                val only = it.only
                if (only != null) known.plain[number] = only
                if (only != null) Picture.PLAIN else if (!it.isBright) Picture.STAYS else if (it.isStrong) Picture.DIMS else it.turns
            }
        }
        if (kind.turns) return turned(box, alpha, kind) { to.fillShade(shade, ctm, 1f, cp) }
        if (kind == Picture.PLAIN) {
            val color = OledColors.area(known.plain.getValue(number), isPaper = true)
            return to.fillPath(rectangle(box), false, Matrix(), ColorSpace.DeviceRGB, floats(color), alpha, 0)
        }
        to.fillShade(shade, ctm, alpha, cp)
        if (kind == Picture.DIMS) to.fillPath(rectangle(box), false, Matrix(), ColorSpace.DeviceRGB, floats(0), alpha * 0.5f, 0)
    }

    /** Draws something that fills [box] with its light turned round. */
    private fun turned(box: PRect, alpha: Float, kind: Picture, draw: () -> Unit) {
        val area = Rect(box.x0, box.y0, box.x1, box.y1)
        fun group(blend: Int, alpha: Float, block: () -> Unit) {
            to.beginGroup(area, ColorSpace.DeviceRGB, true, false, blend, alpha)
            block()
            to.endGroup()
        }
        group(BLEND_NORMAL, alpha) {
            draw()
            group(BLEND_DIFFERENCE, 1f) { to.fillPath(rectangle(box), false, Matrix(), ColorSpace.DeviceRGB, floats(0xFFFFFF), 1f, 0) }
            // That has turned the hues round as well. This takes a while, and grey has none.
            if (kind == Picture.TURNS_IN_COLOR) group(BLEND_COLOR, 1f, draw)
        }
    }

    /** What a small picture of something shows. */
    private class Look(pixels: IntArray) {
        private var seen = 0
        private var dark = 0
        private var light = 0f
        private var colorful = 0
        private var hued = 0
        private val all = pixels.size
        init {
            for (p in pixels) {
                if (p ushr 24 < 128) continue
                seen++
                val l = OledColors.luminance(p)
                val r = p shr 16 and 0xFF
                val g = p shr 8 and 0xFF
                val b = p and 0xFF
                val hue = maxOf(r, g, b) - minOf(r, g, b)
                if (hue > 70) colorful++
                if (hue > 14) hued++
                light += l
                if (OledColors.isDark(p)) dark++
            }
        }
        val isBright get() = light > seen * 0.3f
        val isStrong get() = colorful > seen * 0.35f
        val turns get() = if (hued > seen * 0.02f) Picture.TURNS_IN_COLOR else Picture.TURNS
        private val lights = pixels.filter { it ushr 24 >= 128 }.map(OledColors::luminance).sorted()
        /**
         * Paper and no photo. Print on it is too small to be seen here and makes it darker, as [isScan] allows for.
         * When the page has letters of its own, only a picture that is light everywhere is nothing but their paper.
         */
        fun isPaper(isScan: Boolean): Boolean {
            val paper = lights.getOrElse(lights.size * 9 / 10) { 0f }
            fun share(least: Float) = lights.count { it > paper * least } / lights.size.toFloat()
            return paper > 0.3f && colorful < seen * 0.15f && if (isScan) share(0.8f) > 0.2f && share(0.35f) > 0.7f else share(0.7f) > 0.85f
        }
        /** Dark lines or letters with nothing behind them. Shadows and pictures that fade out are not as thin. */
        val needsPaper: Boolean = run {
            fun isThere(x: Int, y: Int) = x in 0 until SAMPLE && y in 0 until SAMPLE && pixels[y * SAMPLE + x] ushr 24 > 20
            fun isThin(x: Int, y: Int, dx: Int, dy: Int): Boolean {
                val before = (1..THIN).takeWhile { isThere(x - dx * it, y - dy * it) }.size
                return before + (1..THIN).takeWhile { isThere(x + dx * it, y + dy * it) }.size < THIN
            }
            pixels.indices.count { i ->
                val x = i % SAMPLE
                val y = i / SAMPLE
                isThere(x, y) && OledColors.isDark(pixels[i]) && (isThin(x, y, 1, 0) || isThin(x, y, 0, 1))
            } > all * 0.004f
        }
        /** The colour of all of it, when it has the same everywhere. */
        val only = pixels.firstOrNull()?.takeIf { first -> pixels.all { p -> p ushr 24 > 250 && (0..16 step 8).all { kotlin.math.abs((p shr it and 0xFF) - (first shr it and 0xFF)) < 4 } } }?.and(0xFFFFFF)
        /** Dark writing with nothing behind it, which nobody could see on black. */
        val isDarkOnNothing get() = seen < all * 0.6f && dark > seen * 0.7f
    }

    override fun clipPath(path: Path, evenOdd: Boolean, ctm: Matrix) { clip(path.getBounds(HAIR, ctm)?.toPRect()); to.clipPath(path, evenOdd, ctm) }
    override fun clipStrokePath(path: Path, stroke: StrokeState, ctm: Matrix) { clip(); to.clipStrokePath(path, stroke, ctm) }
    override fun clipText(text: Text?, ctm: Matrix?) { clip(); to.clipText(text, ctm) }
    override fun clipStrokeText(text: Text?, stroke: StrokeState?, ctm: Matrix?) { clip(); to.clipStrokeText(text, stroke, ctm) }
    override fun ignoreText(text: Text?, ctm: Matrix?) = to.ignoreText(text, ctm)
    override fun popClip() { clips.removeAt(clips.lastIndex); to.popClip() }
    override fun beginMask(area: Rect?, luminosity: Boolean, cs: ColorSpace?, backdrop: FloatArray?, cp: Int) { masks++; to.beginMask(area, luminosity, cs, backdrop, cp) }
    override fun endMask() { masks--; clip(); to.endMask() }

    /** Ink that made paper darker makes black paper lighter. */
    override fun beginGroup(area: Rect?, cs: ColorSpace?, isolated: Boolean, knockout: Boolean, blendmode: Int, alpha: Float) = to.beginGroup(
        area, cs, isolated, knockout,
        if (masks > 0) blendmode else when (blendmode) { BLEND_MULTIPLY, BLEND_COLOR_BURN -> BLEND_SCREEN; BLEND_DARKEN -> BLEND_LIGHTEN; else -> blendmode }, alpha,
    )
    override fun endGroup() = to.endGroup()
    /** Without a number the tile is not taken from those that were drawn in other colours. */
    override fun beginTile(area: Rect?, view: Rect?, xstep: Float, ystep: Float, ctm: Matrix?, id: Int, docId: Int) = to.beginTile(area, view, xstep, ystep, ctm, 0, docId)
    override fun endTile() = to.endTile()
    override fun renderFlags(set: Int, clear: Int) = to.renderFlags(set, clear)
    override fun setDefaultColorSpaces(dcs: DefaultColorSpaces?) = to.setDefaultColorSpaces(dcs)
    override fun beginLayer(name: String?) = Unit
    override fun endLayer() = Unit
    override fun beginStructure(standard: Int, raw: String?, idx: Int) = Unit
    override fun endStructure() = Unit
    override fun beginMetatext(meta: Int, text: String?) { if (arrows > 0 || meta == METATEXT_ALT && text == AnnotationEditor.ARROW) arrows++ }
    override fun endMetatext() { if (arrows > 0) arrows-- }
    override fun close() = Unit

    private companion object {
        /** A width of nothing would count as one point. */
        val HAIR = StrokeState(StrokeState.LINE_CAP_BUTT, StrokeState.LINE_JOIN_MITER, 0.001f, 1f)
        /** Points: thinner shapes are lines, and shapes smaller than a sign carry nothing. */
        const val LINE = 2.5f
        const val SIGN = 30f
        /** Dots and the heads of arrows, which belong to lines. */
        const val DOT = 12f
        const val MOST_GROUNDS = 2000
        /** More light text than this is not looked for. */
        const val MOST = 2000
        const val SAMPLE = 64
        const val THIN = 3

        val square = rectangle(PRect(0f, 0f, 1f, 1f))

        fun rectangle(r: PRect) = Path().apply { moveTo(r.x0, r.y0); lineTo(r.x1, r.y0); lineTo(r.x1, r.y1); lineTo(r.x0, r.y1); closePath() }

        /** Draws on [size] × [size] empty pixels. */
        fun sample(size: Int, draw: (Device) -> Unit): IntArray {
            val pixels = Pixmap(ColorSpace.DeviceRGB, size, size, true)
            try {
                pixels.clear()
                val device = DrawDevice(pixels)
                try { draw(device); device.close() } finally { device.destroy() }
                val bytes = pixels.samples
                return IntArray(size * size) { i ->
                    val at = i * 4
                    fun part(k: Int) = bytes[at + k].toInt() and 0xFF
                    val a = part(3)
                    fun full(v: Int) = if (a == 0) 0 else minOf(255, v * 255 / a)
                    a shl 24 or (full(part(0)) shl 16) or (full(part(1)) shl 8) or full(part(2))
                }
            } finally {
                pixels.destroy()
            }
        }
    }
}
