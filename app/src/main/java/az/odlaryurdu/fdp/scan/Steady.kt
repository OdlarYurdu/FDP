package az.odlaryurdu.fdp.scan

import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Pixels
import az.odlaryurdu.fdp.reader.ScanMath
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** Decides when the camera takes a photo by itself: when a page is held still that has not been photographed yet. */
class Steady {
    enum class State { SEARCHING, HOLD, SHOOT, DONE }

    private class Seen(val at: Long, val corners: List<PPoint>)

    private val seen = ArrayDeque<Seen>()
    private var last: FloatArray? = null
    private var pageOfFrame: FloatArray? = null
    private var lost = 0L
    private var here: List<PPoint>? = null
    private var waiting: List<PPoint>? = null

    /** How far the time of holding still has gone, from 0 to 1. */
    var progress = 0f
        private set

    /**
     * A new picture from the camera.
     * @param now in milliseconds
     * @param corners of the sheet in it, or null when none is seen
     */
    fun look(now: Long, picture: Pixels, corners: List<PPoint>?): State {
        progress = 0f
        here = corners
        if (corners == null) {
            // One missed picture does not matter, the model may have been unsure.
            if (now - lost > FORGIVEN) {
                seen.clear()
                waiting = null
            }
            return State.SEARCHING
        }
        lost = now
        waiting?.let { old ->
            if (old.zip(corners).none { (a, b) -> hypot(a.x - b.x, a.y - b.y) > TURNED }) return State.DONE
            waiting = null
        }
        seen.addLast(Seen(now, corners))
        while (seen.size > 1 && now - seen[1].at >= HOLD) seen.removeFirst()
        // From the last picture backwards: how long has the sheet been where it is now?
        var since = now
        for (s in seen.reversed()) {
            if (s.corners.zip(corners).any { (a, b) -> hypot(a.x - b.x, a.y - b.y) > MOVED }) break
            since = s.at
        }
        val page = sketch(picture, corners).also { pageOfFrame = it }
        if (last?.let { likeness(it, page) > SAME } == true) return State.DONE
        progress = ((now - since).toFloat() / HOLD).coerceAtMost(1f)
        return if (now - since >= HOLD) State.SHOOT else State.HOLD
    }

    /** A photo has been taken, by itself or by hand; this page is done. */
    fun taken() {
        last = pageOfFrame ?: last
        waiting = null
        seen.clear()
        progress = 0f
    }

    /** The camera starts anew. Only the page of the last photo is still known; how long it was held still before does not count. */
    fun rest() {
        waiting = null
        here = null
        seen.clear()
        progress = 0f
    }

    /** The page of the last photo may be photographed again, as after a photo that has failed. */
    fun forget() {
        last = null
        waiting = null
    }

    /**
     * The next photo is to replace an earlier one, so it waits until the camera is turned to that page: what it looks
     * at now may be another.
     * @param same whether that is the page of the last photo, which else stays done
     */
    fun again(same: Boolean) {
        if (same) forget()
        waiting = here
        seen.clear()
        progress = 0f
    }

    companion object {
        const val HOLD = 900L
        private const val FORGIVEN = 400L
        private const val MOVED = 0.018f
        private const val TURNED = 0.08f
        const val SAME = 0.5f
        private const val W = 48
        private const val H = 64
        private const val SHIFT = 2

        /** What is on the page, small and without the light, so that the same page is known again from another side. */
        fun sketch(p: Pixels, corners: List<PPoint>): FloatArray {
            val k = 4
            val to = Perspective.toCorners(corners.map { PPoint(it.x * p.w, it.y * p.h) })
            val cells = FloatArray(W * H)
            for (y in 0 until H * k) for (x in 0 until W * k) {
                // A little inside, or the desk would be a part of the page.
                val u = 0.03 + 0.94 * (x + 0.5) / (W * k)
                val v = 0.03 + 0.94 * (y + 0.5) / (H * k)
                cells[y / k * W + x / k] += ScanMath.luma(p.at(to.x(u, v).toFloat(), to.y(u, v).toFloat())).toFloat() / (k * k)
            }
            return FloatArray(W * H) { i ->
                val x = i % W
                val y = i / W
                var sum = 0f
                var n = 0
                for (v in max(0, y - 4)..minOf(H - 1, y + 4)) for (u in max(0, x - 4)..minOf(W - 1, x + 4)) {
                    sum += cells[v * W + u]
                    n++
                }
                (cells[i] - sum / n) / max(20f, sum / n)
            }
        }

        /** From about 0 for two pages that have nothing in common to 1 for the same. */
        fun likeness(a: FloatArray, b: FloatArray): Float {
            var best = -1f
            for (dy in -SHIFT..SHIFT) for (dx in -SHIFT..SHIFT) {
                var ab = 0f
                var aa = 0f
                var bb = 0f
                for (y in SHIFT until H - SHIFT) for (x in SHIFT until W - SHIFT) {
                    val p = a[y * W + x]
                    val q = b[(y + dy) * W + x + dx]
                    ab += p * q
                    aa += p * p
                    bb += q * q
                }
                // Two empty pages are alike.
                val quiet = 0.0004f * W * H
                best = max(best, (ab + quiet) / sqrt((aa + quiet) * (bb + quiet)))
            }
            return best
        }
    }
}
