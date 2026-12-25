package az.odlaryurdu.fdp.engine

import kotlin.math.max
import kotlin.math.min

/**
 * An arrow as one shape, so that nothing shows through where the line meets the head. The head suits the length as well as
 * the [width]: a short arrow has a small one and keeps its line, and that of a long one is a little larger.
 */
internal fun arrow(from: PPoint, to: PPoint, width: Float): List<PPoint> {
    val length = from.distanceTo(to)
    if (length < 0.01f) return emptyList()
    val w = max(width, 1f)
    val head = min(length * 0.4f, min(w * 4.5f + length * 0.06f, w * 10))
    val side = head * 0.42f
    val line = min(width, head * 0.3f) / 2
    val x = (to.x - from.x) / length
    val y = (to.y - from.y) / length
    fun at(along: Float, aside: Float) = PPoint(from.x + x * along - y * aside, from.y + y * along + x * aside)
    val neck = length - head * 0.85f
    return listOf(at(0f, line), at(neck, line), at(length - head, side), to, at(length - head, -side), at(neck, -line), at(0f, -line))
}
