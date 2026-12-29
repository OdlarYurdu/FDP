package az.odlaryurdu.fdp.engine

import kotlin.math.abs

/** What an eraser leaves of [stroke] when its edge is [reach] away from [path]; null when it does not touch the stroke. */
internal fun erased(stroke: List<PPoint>, path: List<PPoint>, reach: Float): List<List<PPoint>>? {
    var left = listOf(stroke)
    for ((from, to) in if (path.size == 1) listOf(path[0] to path[0]) else path.zipWithNext()) {
        left = left.flatMap { cut(it, from, to, reach) ?: listOf(it) }
    }
    if (left.size == 1 && left[0] === stroke) return null
    return left.filter { part -> part.zipWithNext().sumOf { (a, b) -> a.distanceTo(b).toDouble() } > CRUMB }
}

/** A letter of the page: where it is, and whether nothing is seen of it. */
class Letter(val quad: PQuad, val isSpace: Boolean)

/**
 * What an eraser leaves of [area], a marked piece of a line of text, or null when it does not touch it. Whole letters go, so
 * that no mark ends in the middle of one. A line goes only when the eraser is on it or reaches its middle: lines are close to
 * each other, and whoever rubs along one does not mean the next.
 */
internal fun rubbed(area: PQuad, path: List<PPoint>, reach: Float, letters: List<Letter>): List<PQuad>? {
    fun middle(a: PPoint, b: PPoint) = between(a, b, 0.5f)
    val from = middle(area.ul, area.ll)
    val to = middle(area.ur, area.lr)
    val width = from.distanceTo(to)
    if (width < 0.01f) return null
    val dx = (to.x - from.x) / width
    val dy = (to.y - from.y) / width
    val half = (area.ul.distanceTo(area.ll) + area.ur.distanceTo(area.lr)) / 4
    /** How far [p] is along the line, and how far from its middle. */
    fun onLine(p: PPoint) = PPoint((p.x - from.x) * dx + (p.y - from.y) * dy, (p.y - from.y) * dx - (p.x - from.x) * dy)
    val way = path.map { p -> onLine(p).let { if (abs(it.y) <= half) PPoint(it.x, 0f) else it } }
    val left = erased(listOf(PPoint(0f, 0f), PPoint(width, 0f)), way, reach)?.map { it.first().x to it.last().x } ?: return null
    fun piece(a: Float, b: Float) = (a / width).let { t -> (b / width).let { u -> PQuad(between(area.ul, area.ur, t), between(area.ul, area.ur, u), between(area.ll, area.lr, t), between(area.ll, area.lr, u)) } }

    class Place(val start: Float, val end: Float, val isSpace: Boolean)
    val own = letters.mapNotNull { l ->
        val q = l.quad
        if (onLine(middle(q.ul, q.lr)).let { it.x !in 0f..width || abs(it.y) > half }) return@mapNotNull null
        val ends = listOf(q.ul, q.ur, q.ll, q.lr).map { onLine(it).x }
        Place(ends.min(), ends.max(), l.isSpace)
    }.sortedBy { it.start }
    // A picture of a page has no letters.
    if (own.isEmpty()) return left.map { (a, b) -> piece(a, b) }
    val stays = own.map { l ->
        val x = (l.start + l.end) / 2
        left.any { (a, b) -> x in a..b } && way.none { it.y == 0f && it.x in l.start..l.end }
    }
    if (stays.all { it }) return null
    val pieces = ArrayList<PQuad>()
    var i = 0
    while (i < own.size) {
        if (!stays[i]) { i++; continue }
        var a = i
        while (i < own.size && stays[i]) i++
        var b = i - 1
        // The space beside a gap goes with it.
        while (a <= b && a > 0 && own[a].isSpace) a++
        while (b >= a && b < own.lastIndex && own[b].isSpace) b--
        if (a <= b) pieces += piece(if (a == 0) 0f else own[a].start.coerceIn(0f, width), if (b == own.lastIndex) width else own[b].end.coerceIn(0f, width))
    }
    return pieces
}

/** Whether an eraser touches the shape with these [corners], which is a closed one, or also what is inside when it [isFull]. */
internal fun touches(corners: List<PPoint>, path: List<PPoint>, reach: Float, isFull: Boolean): Boolean {
    if (corners.isEmpty()) return false
    if (erased(if (corners.size > 2) corners + corners[0] else corners, path, reach) != null) return true
    return isFull && path.any { p ->
        var inside = false
        for ((i, a) in corners.withIndex()) {
            val b = corners[(i + 1) % corners.size]
            if (a.y > p.y != b.y > p.y && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
        }
        inside
    }
}

/** Shorter leftovers would only look like dirt (pt). */
private const val CRUMB = 0.5

private fun cut(line: List<PPoint>, from: PPoint, to: PPoint, reach: Float): List<List<PPoint>>? {
    val near = PRect.of(from, to).inset(-reach)
    if (line.size == 1) return if (distance(line[0], from, to) <= reach) emptyList() else null
    val parts = ArrayList<List<PPoint>>()
    var part = arrayListOf(line[0])
    var touched = false
    for ((a, b) in line.zipWithNext()) {
        val gone = if (apart(a, b, near)) null else covered(a, b, from, to, reach)
        if (gone == null) {
            part += b
            continue
        }
        touched = true
        if (gone.start > 0f) part += between(a, b, gone.start)
        if (part.size > 1) parts += part
        part = if (gone.endInclusive < 1f) arrayListOf(between(a, b, gone.endInclusive), b) else arrayListOf(b)
    }
    if (part.size > 1) parts += part
    return parts.takeIf { touched }
}

private fun apart(a: PPoint, b: PPoint, r: PRect) = maxOf(a.x, b.x) < r.x0 || minOf(a.x, b.x) > r.x1 || maxOf(a.y, b.y) < r.y0 || minOf(a.y, b.y) > r.y1

/** Which part of the way from [a] to [b] lies within [reach] of the line [from]–[to]. The distance has one valley only, so it is one piece. */
private fun covered(a: PPoint, b: PPoint, from: PPoint, to: PPoint, reach: Float): ClosedFloatingPointRange<Float>? {
    fun isNear(t: Float) = distance(between(a, b, t), from, to) <= reach
    if (isNear(0f) && isNear(1f)) return 0f..1f
    var low = 0f
    var high = 1f
    repeat(STEPS) {
        val third = (high - low) / 3
        if (distance(between(a, b, low + third), from, to) <= distance(between(a, b, high - third), from, to)) high -= third else low += third
    }
    val nearest = (low + high) / 2
    if (!isNear(nearest)) return if (isNear(0f)) 0f..0f else if (isNear(1f)) 1f..1f else null
    fun edge(outside: Float): Float {
        if (isNear(outside)) return outside
        var out = outside
        var inside = nearest
        repeat(STEPS) { ((out + inside) / 2).let { if (isNear(it)) inside = it else out = it } }
        return out
    }
    return edge(0f)..edge(1f)
}

private const val STEPS = 24

private fun between(a: PPoint, b: PPoint, t: Float) = PPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
private fun distance(p: PPoint, from: PPoint, to: PPoint) = distanceToPolyline(p, listOf(from, to))
