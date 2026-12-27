package az.odlaryurdu.fdp.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Picture
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import az.odlaryurdu.fdp.table.Box
import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.NumberFormats
import az.odlaryurdu.fdp.table.draw
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.max

/**
 * Draws what lies over the cells. Everything is made ready once, away from the screen, and then only shown again.
 * @param scope where that happens, or null to wait for it
 */
internal class DrawingPainter(private val fonts: GridFonts, private val scope: CoroutineScope?) {
    private class Ready(val picture: Picture, val width: Float, val height: Float, val margin: Float, val colours: GridColours, val detail: Float, val weight: Long) { var used = 0L }

    private val ready = LinkedHashMap<Drawing, Ready>(16, 0.75f, true)
    private val waiting = HashSet<Drawing>()
    /** Changes when something new can be shown, so that whoever looks at it draws again. */
    private var version by mutableIntStateOf(0)
    private val faint = Paint()

    /** @param scale pixels of the screen for one of the sheet */
    fun draw(canvas: Canvas, d: Drawing, formats: NumberFormats, c: GridColours, x: Float, y: Float, place: Box, scale: Float) {
        if (scope != null) version
        val w = place.width.toFloat().coerceIn(0f, MOST_SIDE)
        val h = place.height.toFloat().coerceIn(0f, MOST_SIDE)
        if (w <= 0 && h <= 0) return
        val old = ready[d]
        val fits = old != null && old.width == w && old.height == h && old.colours === c && (old.weight == 0L || old.detail >= scale * 0.7f)
        val now = if (fits || scope == null) old.takeIf { fits } ?: make(d, formats, c, w, h, scale).also { ready[d] = it } else {
            if (waiting.add(d)) scope.launch {
                try {
                    val new = withContext(Dispatchers.Default) { make(d, formats, c, w, h, scale) }
                    ready[d] = new
                    clear()
                    version++
                } finally {
                    waiting -= d
                }
            }
            old
        }
        if (now == null) {
            faint.color = c.line
            canvas.drawRect(x, y, x + w * scale, y + h * scale, faint)
            return
        }
        now.used = System.nanoTime()
        canvas.save()
        canvas.translate(x, y)
        // While it is made anew for another size, the old one is stretched.
        canvas.scale(scale * if (now.width > 0 && w > 0) w / now.width else 1f, scale * if (now.height > 0 && h > 0) h / now.height else 1f)
        canvas.translate(-now.margin, -now.margin)
        canvas.drawPicture(now.picture)
        canvas.restore()
    }

    private fun make(d: Drawing, formats: NumberFormats, c: GridColours, w: Float, h: Float, detail: Float): Ready {
        // Shadows, arrows and the tips of speech bubbles are outside of the place.
        val margin = max(w, h) + 20
        val picture = Picture()
        var pen: CanvasPen? = null
        try {
            val canvas = picture.beginRecording(ceil(w + 2 * margin).toInt(), ceil(h + 2 * margin).toInt())
            canvas.translate(margin, margin)
            pen = CanvasPen(canvas, fonts, detail)
            d.draw(pen, w, h, formats, c.tones)
        } catch (e: Throwable) {
            if (e !is Exception && e !is OutOfMemoryError && e !is StackOverflowError) throw e
            // One that is damaged or too large must not take the sheet with it.
            Log.w("FDP", "Cannot draw a drawing", e)
        } finally {
            picture.endRecording()
        }
        return Ready(picture, w, h, margin, c, detail, pen?.weight ?: 0)
    }

    /** Lets go of pictures that have not been seen for the longest time when all of them are too heavy. */
    private fun clear() {
        var all = ready.values.sumOf { it.weight }
        val old = System.nanoTime() - 1_000_000_000
        val each = ready.values.iterator()
        while (all > MOST_WEIGHT && each.hasNext()) { val r = each.next(); if (r.weight > 0 && r.used != 0L && r.used < old) { all -= r.weight; each.remove() } }
    }

    private companion object {
        const val MOST_SIDE = 20_000f
        const val MOST_WEIGHT = 96L * 1024 * 1024
    }
}
