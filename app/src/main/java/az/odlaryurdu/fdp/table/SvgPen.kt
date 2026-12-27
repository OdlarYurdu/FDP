package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.text.TextPages.escape
import java.util.Base64
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws into a web page, from which it is printed.
 * @param measure how wide a text is
 * @param faces gets the names of the letters that are used
 * @param ready makes a picture fit for a place of some width and height, or gives null when it cannot be shown
 */
class SvgPen(private val out: StringBuilder, private val prefix: String, private val faces: MutableSet<String>, private val measure: (String, Letters) -> Float, private val ready: (ByteArray, Float, Float) -> ByteArray? = { b, _, _ -> b }) : Pen {
    private var ids = 0

    override fun width(text: String, letters: Letters) = measure(text, letters)

    override fun draw(route: Route, fill: Ground?, line: Stroke?, box: FloatArray?) {
        if (route.size == 0 || fill == null && line == null) return
        val paint = if (fill == null) "none" else if (fill.isPlain) rgb(fill.stops[0].second) else gradient(fill, box ?: route.bounds())
        path(route)
        out.append(" fill=\"").append(paint).append('"')
        if (route.holes) out.append(" fill-rule=\"evenodd\"")
        if (fill != null && fill.isPlain) opacity("fill-opacity", fill.stops[0].second)
        if (line != null) {
            out.append(" stroke=\"").append(rgb(line.colour)).append("\" stroke-width=\"").append(n(line.width)).append("\" stroke-linejoin=\"round\"")
            opacity("stroke-opacity", line.colour)
            line.dash?.let { d -> out.append(" stroke-dasharray=\"").append(d.joinToString(" ") { n(it * line.width.coerceAtLeast(1f)) }).append('"') }
        }
        out.append("/>")
    }

    private fun path(route: Route) {
        out.append("<path d=\"")
        route.each { kind, p, at ->
            out.append(kind)
            for (i in 0 until when (kind) { 'C' -> 6; 'Z' -> 0; else -> 2 }) { if (i > 0) out.append(' '); out.append(n(p[at + i])) }
        }
        out.append('"')
    }

    private fun opacity(name: String, colour: Int) { if (colour ushr 24 != 255) out.append(' ').append(name).append("=\"").append(n((colour ushr 24) / 255f)).append('"') }

    private fun gradient(g: Ground, b: FloatArray): String {
        val id = "$prefix${ids++}"
        val cx = (b[0] + b[2]) / 2
        val cy = (b[1] + b[3]) / 2
        if (g.angle == null) out.append("<radialGradient id=\"$id\" gradientUnits=\"userSpaceOnUse\" cx=\"${n(cx)}\" cy=\"${n(cy)}\" r=\"${n(maxOf(b[2] - b[0], b[3] - b[1]) * 0.7f)}\">") else {
            val (dx, dy) = way(g.angle, b)
            out.append("<linearGradient id=\"$id\" gradientUnits=\"userSpaceOnUse\" x1=\"${n(cx - dx)}\" y1=\"${n(cy - dy)}\" x2=\"${n(cx + dx)}\" y2=\"${n(cy + dy)}\">")
        }
        for ((at, c) in g.stops) { out.append("<stop offset=\"${n(at)}\" stop-color=\"${rgb(c)}\""); opacity("stop-opacity", c); out.append("/>") }
        out.append(if (g.angle == null) "</radialGradient>" else "</linearGradient>")
        return "url(#$id)"
    }

    override fun write(text: String, x: Float, y: Float, letters: Letters, turn: Float) {
        if (text.isBlank()) return
        val face = face(letters)
        faces += face
        out.append("<text x=\"${n(x)}\" y=\"${n(y)}\" font-family=\"$face\" font-size=\"${n(letters.size * Pen.PX)}\" fill=\"${rgb(letters.colour ?: Styles.BLACK)}\" xml:space=\"preserve\"")
        if (turn != 0f) out.append(" transform=\"rotate(${n(-turn)} ${n(x)} ${n(y)})\"")
        if (letters.gap != 0f) out.append(" letter-spacing=\"${n(letters.gap)}\"")
        if (letters.underline) out.append(" text-decoration=\"underline\"")
        out.append('>').append(escape(text)).append("</text>")
    }

    override fun picture(bytes: ByteArray, left: Float, top: Float, right: Float, bottom: Float, alpha: Float): Boolean {
        val fit = ready(bytes, right - left, bottom - top) ?: return false
        val type = type(fit) ?: return false
        out.append("<image x=\"${n(left)}\" y=\"${n(top)}\" width=\"${n(right - left)}\" height=\"${n(bottom - top)}\" preserveAspectRatio=\"none\" opacity=\"${n(alpha)}\" href=\"data:$type;base64,").append(Base64.getEncoder().encodeToString(fit)).append("\"/>")
        return true
    }

    override fun at(x: Float, y: Float, w: Float, h: Float, turn: Float, flipX: Boolean, flipY: Boolean, what: () -> Unit) {
        out.append("<g transform=\"translate(${n(x)} ${n(y)})")
        if (turn != 0f) out.append(" rotate(${n(turn)} ${n(w / 2)} ${n(h / 2)})")
        if (flipX || flipY) out.append(" translate(${n(if (flipX) w else 0f)} ${n(if (flipY) h else 0f)}) scale(${if (flipX) -1 else 1} ${if (flipY) -1 else 1})")
        out.append("\">")
        what()
        out.append("</g>")
    }

    override fun within(left: Float, top: Float, right: Float, bottom: Float, what: () -> Unit) {
        val id = "$prefix${ids++}"
        out.append("<clipPath id=\"$id\"><rect x=\"${n(left)}\" y=\"${n(top)}\" width=\"${n((right - left).coerceAtLeast(0f))}\" height=\"${n((bottom - top).coerceAtLeast(0f))}\"/></clipPath><g clip-path=\"url(#$id)\">")
        what()
        out.append("</g>")
    }

    override fun through(route: Route, what: () -> Unit) {
        val id = "$prefix${ids++}"
        out.append("<clipPath id=\"$id\">")
        path(route)
        out.append("/></clipPath><g clip-path=\"url(#$id)\">")
        what()
        out.append("</g>")
    }

    companion object {
        private fun type(b: ByteArray) = when (b.firstOrNull()?.toInt()?.and(0xFF)) { 0x89 -> "image/png"; 0xFF -> "image/jpeg"; 0x47 -> "image/gif"; 0x42 -> "image/bmp"; 0x52 -> "image/webp"; else -> null }

        fun face(l: Letters) = Look(bold = l.bold, italic = l.italic, font = l.font).face
        fun n(v: Float): String = if (v == Math.rint(v.toDouble()).toFloat() && abs(v) < 1e7) v.toInt().toString() else String.format(Locale.ROOT, "%.2f", v)
        private fun rgb(c: Int) = String.format(Locale.ROOT, "#%06x", c and 0xFFFFFF)

        /** From the middle of a box to where a fill of several colours ends that goes in the direction [angle]. */
        fun way(angle: Float, b: FloatArray): Pair<Float, Float> {
            val a = angle * PI.toFloat() / 180
            val half = (abs(cos(a)) * (b[2] - b[0]) + abs(sin(a)) * (b[3] - b[1])) / 2
            return cos(a) * half to sin(a) * half
        }
    }
}
