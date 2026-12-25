package az.odlaryurdu.fdp.engine

/** What an eraser leaves of [stroke] when its edge is [reach] away from [path]; null when it does not touch the stroke. */
internal fun erased(stroke: List<PPoint>, path: List<PPoint>, reach: Float): List<List<PPoint>>? {
    var left = listOf(stroke)
    for ((from, to) in if (path.size == 1) listOf(path[0] to path[0]) else path.zipWithNext()) {
        left = left.flatMap { cut(it, from, to, reach) ?: listOf(it) }
    }
    if (left.size == 1 && left[0] === stroke) return null
    return left.filter { part -> part.zipWithNext().sumOf { (a, b) -> a.distanceTo(b).toDouble() } > CRUMB }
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
