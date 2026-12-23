package az.odlaryurdu.fdp.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.reader.PageBox
import az.odlaryurdu.fdp.reader.PageFlow
import az.odlaryurdu.fdp.reader.PageFold
import az.odlaryurdu.fdp.reader.Viewport
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Turns a sheet like in a book: it bends along a fold under the finger, shows its back and uncovers the
 * page below. With two pages side by side the back is the next page and lands on the other half.
 *
 * @param other the row that is being turned to
 * All of it is made of few and simple shapes, never one clip inside another turned one: that is quick
 * on every phone, and drivers have been seen to fail at more.
 *
 * @param paint draws a page at a place. The first flag tells whether it belongs to the row on screen,
 * the second whether it still has to be cut to its edges
 */
fun DrawScope.drawPageTurn(vp: Viewport, other: Int, colors: PageColors, paint: DrawScope.(PageBox, PRect, Boolean, Boolean) -> Unit) {
    val rtl = vp.layout.rtl
    val forward = other > vp.row
    // Going back is the same movement of the sheet before, played the other way.
    val done = (abs(vp.swipe) / vp.width).coerceIn(0f, 1f)
    val turned = if (forward) done else 1 - done
    val away = vp.transformFor(other)

    class Placed(val box: PageBox, val rect: PRect, val current: Boolean)

    fun row(index: Int): List<Placed> {
        val current = index == vp.row
        return vp.layout.rows[index].boxes.map { b ->
            val r = if (current) vp.toScreen(b, b.crop)
            else PRect(b.x * away.scale + away.ox, b.y * away.scale + away.oy, (b.x + b.w) * away.scale + away.ox, (b.y + b.h) * away.scale + away.oy)
            Placed(b, r, current)
        }
    }

    fun DrawScope.paint(p: Placed, cut: Boolean = true) = paint(p.box, p.rect, p.current, cut)

    val from = row(if (forward) vp.row else other)
    val to = row(if (forward) other else vp.row)
    val middle = size.width / 2
    val screen = PRect(0f, 0f, size.width, size.height)
    val isBook = vp.layout.flow != PageFlow.SINGLE && (from + to).all { it.rect.x0 >= -1f && it.rect.x1 <= size.width + 1f }

    if (!isBook) {
        val all = from.map { it.rect }.reduce(::around)
        val sheet = PRect(max(all.x0, 0f), max(all.y0, 0f), min(all.x1, size.width), min(all.y1, size.height))
        val fold = PageFold(sheet, !rtl, turned, vp.pull)
        val below = to.map { it.rect }.reduce(::around)
        uncovered(sheet, below, turned) {
            to.forEach { paint(it) }
            shadeBelow(fold, below)
        }
        clipPath(outline(fold.cut(corners(screen), turnedSide = false))) { from.forEach { paint(it) } }
        val over = Matrix().apply { mirror(fold.at.x, fold.at.y, fold.nx, fold.ny) }
        for (p in from) {
            val area = fold.cut(corners(p.rect).map(fold::over), turnedSide = false)
            edgeShadow(p.rect, toRight = !rtl, fold, fold::over)
            clipPath(outline(area)) { withTransform({ transform(over) }) { paint(p, cut = false) } }
            // The print shines through the paper a little.
            drawPath(outline(area), back(colors).copy(alpha = 0.9f))
            shadeBack(area, fold, sheet.width, colors)
        }
        return
    }

    fun outer(p: Placed) = ((p.rect.x0 + p.rect.x1) / 2 > middle) != rtl
    // A cover lies in the middle and moves to its half of the book while it opens.
    val cover = from.singleOrNull()?.takeIf { abs((it.rect.x0 + it.rect.x1) / 2 - middle) < 2f }
    val front = cover ?: from.firstOrNull(::outer) ?: from.last()
    val rest = from.filter { it !== front }
    val behind = to.firstOrNull { !outer(it) }
    val next = to.filter { it !== behind }
    val way = if (cover == null) 0f else (if (rtl) next.firstOrNull()?.rect?.x1 ?: middle else next.firstOrNull()?.rect?.x0 ?: middle) - (if (rtl) front.rect.x1 else front.rect.x0)
    val slide = way * min(1f, turned * 2).let { it * it * (3 - 2 * it) }
    val lying = PRect(front.rect.x0 + slide, front.rect.y0, front.rect.x1 + slide, front.rect.y1)
    val spine = if (cover != null) (if (rtl) lying.x1 else lying.x0) else middle
    val sheet = if (rtl) PRect(lying.x0, lying.y0, spine, lying.y1) else PRect(spine, lying.y0, lying.x1, lying.y1)
    val fold = PageFold(sheet, !rtl, turned, vp.pull)

    for (p in next) {
        // The page below stays under the cover while that moves.
        val lag = slide - way
        val place = PRect(p.rect.x0 + lag, p.rect.y0, p.rect.x1 + lag, p.rect.y1)
        uncovered(lying, place, turned) {
            translate(lag) { paint(p) }
            shadeBelow(fold, place)
        }
    }
    rest.forEach { paint(it) }
    clipPath(outline(fold.cut(corners(screen), turnedSide = false))) { translate(slide) { paint(front) } }
    // The back is drawn where it will lie in the end, mirrored at the spine and then at the fold.
    val over = Matrix().apply {
        mirror(spine, 0f, 1f, 0f)
        mirror(fold.at.x, fold.at.y, fold.nx, fold.ny)
    }
    val turnOver = { p: PPoint -> fold.over(PPoint(2 * spine - p.x, p.y)) }
    val paper = behind?.rect ?: PRect(2 * spine - sheet.x1, sheet.y0, 2 * spine - sheet.x0, sheet.y1)
    val area = fold.cut(corners(paper).map(turnOver), turnedSide = false)
    edgeShadow(paper, toRight = rtl, fold, turnOver)
    if (behind != null) clipPath(outline(area)) { withTransform({ transform(over) }) { paint(behind, cut = false) } }
    else drawPath(outline(area), back(colors))
    shadeBack(area, fold, sheet.width, colors)
}

private fun corners(r: PRect) = listOf(PPoint(r.x0, r.y0), PPoint(r.x1, r.y0), PPoint(r.x1, r.y1), PPoint(r.x0, r.y1))

private fun outline(points: List<PPoint>) = Path().apply {
    points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
    close()
}

private fun around(a: PRect, b: PRect) = PRect(min(a.x0, b.x0), min(a.y0, b.y0), max(a.x1, b.x1), max(a.y1, b.y1))

/** The blank back of a sheet: a shade off the paper, so that it can be told from the page below. */
private fun back(colors: PageColors): Color {
    val paper = colors.mode.paper
    val to = if (colors.mode.isDark) 0.62f else 0.35f
    val k = if (colors.mode.isDark) 0.16f else 0.06f
    return Color(paper.red + (to - paper.red) * k, paper.green + (to - paper.green) * k, paper.blue + (to - paper.blue) * k)
}

/** A page of another size must not stick out from under the sheet from the first moment on. */
private inline fun DrawScope.uncovered(sheet: PRect, page: PRect, turned: Float, block: DrawScope.() -> Unit) {
    val k = min(1f, turned * 2)
    val edge = 2f * density
    clipRect(
        sheet.x0 + (page.x0 - sheet.x0) * k - edge, sheet.y0 + (page.y0 - sheet.y0) * k - edge,
        sheet.x1 + (page.x1 - sheet.x1) * k + edge, sheet.y1 + (page.y1 - sheet.y1) * k + edge,
    ) { block() }
}

/** Adds a reflection at the line through ([x], [y]) with the normal ([nx], [ny]); it is applied after what is there already. */
internal fun Matrix.mirror(x: Float, y: Float, nx: Float, ny: Float) {
    val d = 2 * (x * nx + y * ny)
    val m = Matrix()
    m[0, 0] = 1 - 2 * nx * nx
    m[0, 1] = -2 * nx * ny
    m[1, 0] = -2 * nx * ny
    m[1, 1] = 1 - 2 * ny * ny
    m[3, 0] = d * nx
    m[3, 1] = d * ny
    this *= m
}

/** The raised sheet keeps the light from the page below. */
private fun DrawScope.shadeBelow(fold: PageFold, page: PRect) {
    val from = Offset(fold.at.x, fold.at.y)
    val length = page.width * 0.16f * min(1f, 0.25f + 3 * fold.turned * (1 - fold.turned))
    drawPath(
        outline(fold.cut(corners(page), turnedSide = true)),
        Brush.linearGradient(
            0f to Color.Black.copy(alpha = 0.34f * fold.bend), 0.35f to Color.Black.copy(alpha = 0.12f * fold.bend), 1f to Color.Transparent,
            start = from, end = from + Offset(fold.nx, fold.ny) * length,
        ),
    )
}

/** Shadow of the free edge on what it moves over. [place] tells where a point of the paper is now. */
private fun DrawScope.edgeShadow(paper: PRect, toRight: Boolean, fold: PageFold, place: (PPoint) -> PPoint) {
    val length = paper.width * 0.05f
    val x = if (toRight) paper.x1 else paper.x0
    val end = if (toRight) x + length else x - length
    val strip = listOf(PPoint(x, paper.y0), PPoint(end, paper.y0), PPoint(end, paper.y1), PPoint(x, paper.y1)).map(place)
    drawPath(
        outline(fold.cut(strip, turnedSide = false)),
        Brush.linearGradient(
            listOf(Color.Black.copy(alpha = 0.22f * fold.bend), Color.Transparent),
            start = Offset(strip[0].x, strip[0].y), end = Offset(strip[1].x, strip[1].y),
        ),
    )
}

/** Light on the bent sheet: dark where it turns over, a gleam beside that, then flat paper. */
private fun DrawScope.shadeBack(area: List<PPoint>, fold: PageFold, width: Float, colors: PageColors) {
    val shade = { a: Float -> Color.Black.copy(alpha = a * fold.bend) }
    val gleam = Color.White.copy(alpha = (if (colors.mode.isDark) 0.16f else 0.5f) * fold.bend)
    val from = Offset(fold.at.x, fold.at.y)
    val path = outline(area)
    drawPath(
        path,
        Brush.linearGradient(
            0f to shade(0.30f), 0.10f to shade(0.10f), 0.24f to gleam, 0.45f to shade(0.03f), 1f to shade(0.08f),
            start = from, end = from - Offset(fold.nx, fold.ny) * (width * 0.42f),
        ),
    )
    drawPath(path, colors.shadow, style = Stroke(density))
}
