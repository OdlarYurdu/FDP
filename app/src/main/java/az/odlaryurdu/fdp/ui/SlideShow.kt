package az.odlaryurdu.fdp.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import az.odlaryurdu.fdp.office.Move
import az.odlaryurdu.fdp.office.ShownSlide
import az.odlaryurdu.fdp.office.SlideMotion
import az.odlaryurdu.fdp.office.SlidesLayout
import az.odlaryurdu.fdp.office.Turn
import az.odlaryurdu.fdp.office.Written
import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.Picture
import az.odlaryurdu.fdp.table.draw
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The slides of a presentation with all that moves on them. What cannot be read here is null, and then the slide is shown as
 * the page that it has in the PDF.
 */
class SlideShow(private val context: Context, private val file: File) {
    private val fonts = GridFonts(context)
    private val one = Mutex()
    private var layout: SlidesLayout? = null
    private var failed = false
    /** The slides that were shown last, by their numbers and widths. */
    private val ready = LinkedHashMap<Pair<Int, Int>, Slide>()

    /** The slide with the number [index], as large as fits into [width] × [height] pixels. */
    internal suspend fun slide(index: Int, width: Int, height: Int): Slide? = one.withLock {
        ready[index to width]?.let { return it }
        val made = withContext(Dispatchers.Default) { make(index, width, height) } ?: return null
        while (ready.size >= KEPT) ready.remove(ready.keys.maxBy { abs(it.first - index) })
        ready[index to width] = made
        made
    }

    private fun make(index: Int, width: Int, height: Int): Slide? = try {
        if (failed) null else {
            val all = layout ?: SlidesLayout(file, CanvasPen(Canvas(), fonts, DETAIL, plain = true), once = false).also { layout = it }
            if (index !in 0 until all.count) null else Slide(all, all.shown(index), min(width / all.width, height / all.height))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // One slide may be too unusual, but when not even the presentation can be read there is no use in trying again.
        if (layout == null) failed = true
        null
    } catch (_: StackOverflowError) {
        null
    } catch (_: OutOfMemoryError) {
        ready.clear()
        null
    }

    suspend fun close() = one.withLock {
        ready.clear()
        failed = true
        withContext(Dispatchers.IO) { layout?.close() }
        layout = null
    }

    /** A slide that has been drawn in pieces, [scale] pixels for one in which it is laid out. */
    internal inner class Slide(private val all: SlidesLayout, shown: ShownSlide, private val scale: Float) {
        val width = max((all.width * scale).roundToInt(), 1)
        val height = max((all.height * scale).roundToInt(), 1)
        val turn: Turn = shown.turn
        private val layers: List<Layer>
        val steps: List<List<Move>>
        /** Counts what has to be drawn anew because a film goes on. */
        var frame by mutableIntStateOf(0)
            private set

        init {
            fun layers(pieces: List<ShownSlide.Piece>, steps: List<List<Move>>) = pieces.mapNotNull { p -> box(p)?.let { Layer(p, p.moves(steps), it) } }
            var made = layers(shown.pieces, shown.steps)
            var moves = shown.steps
            // Each piece is a picture of its own. When there are too many, it is better that nothing moves than that nothing is shown.
            if (made.sumOf { it.weight } > MOST_SCREENS * 4L * width * height) {
                moves = listOf(emptyList())
                made = layers(listOf(ShownSlide.Piece(shown.whole)), moves)
            }
            for (l in made) l.draw()
            layers = made
            steps = moves
        }

        fun length(step: Int): Int = steps.getOrNull(step)?.maxOfOrNull { it.end } ?: 0
        /** Whether something on it never stops after [step]. */
        fun goesOn(step: Int) = steps.take(step + 1).any { s -> s.any { it.times == 0 } }

        fun play(on: Boolean) { for (l in layers) l.play(on) }

        /** As it is [time] milliseconds after [step] began. */
        fun draw(canvas: Canvas, step: Int, time: Float) {
            canvas.save()
            canvas.clipRect(0, 0, width, height)
            for (l in layers) l.show(canvas, step, time)
            canvas.restore()
        }

        /** The place of a piece in pixels of the slide, with room for lines, shadows and words that are larger than their box. */
        private fun box(p: ShownSlide.Piece): RectF? {
            if (p.shape == null && p.film == null) return RectF(0f, 0f, width.toFloat(), height.toFloat())
            val r = RectF()
            for (part in p.parts) {
                val w = part.width * all.width
                val h = part.height * all.height
                val x = part.left * all.width
                val y = part.top * all.height
                val bands = (part.content as? Written)?.bands.orEmpty()
                val top = min(0f, bands.minOfOrNull { it.start } ?: 0f)
                val low = max(h, bands.maxOfOrNull { it.endInclusive } ?: 0f)
                val a = part.turn * Math.PI.toFloat() / 180
                val wide = if (part.turn == 0f) w / 2 else (abs(w * cos(a)) + abs((low - top) * sin(a))) / 2
                val high = if (part.turn == 0f) (low - top) / 2 else (abs(w * sin(a)) + abs((low - top) * cos(a))) / 2
                r.union(RectF(x + w / 2 - wide, y + (top + low) / 2 - high, x + w / 2 + wide, y + (top + low) / 2 + high))
            }
            if (p.film == null) r.inset(-ROOM, -ROOM)
            p.band?.let { b ->
                val y = p.parts[0].top * all.height
                r.top = y + b.start
                r.bottom = y + b.endInclusive
            }
            val out = RectF(floor(r.left * scale), floor(r.top * scale), ceil(r.right * scale), ceil(r.bottom * scale))
            return out.takeIf { it.intersect(0f, 0f, width.toFloat(), height.toFloat()) && it.width() >= 1 && it.height() >= 1 }
        }

        private inner class Layer(private val piece: ShownSlide.Piece, private val moves: List<Pair<Int, Move>>, private val place: RectF) {
            val weight = place.width().toLong() * place.height().toLong() * 4
            private var picture: Bitmap? = null
            private var film: AnimatedImageDrawable? = null
            private val part = floatArrayOf(place.left / width, place.top / height, place.right / width, place.bottom / height)
            private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

            fun draw() {
                film = piece.film?.let(::film)
                if (film != null) return
                val bitmap = Bitmap.createBitmap(place.width().toInt(), place.height().toInt(), Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.translate(-place.left, -place.top)
                canvas.scale(scale, scale)
                piece.parts.draw(CanvasPen(canvas, fonts, scale, plain = true), all.width, all.height, all.formats)
                picture = bitmap
            }

            private fun film(p: Picture): AnimatedImageDrawable? = try {
                val part = piece.parts[0]
                val decoded = if (part.turn != 0f || part.flipX || part.flipY || p.alpha != 1f) null else p.bytes()?.let { b ->
                    ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(b))) { d, info, _ ->
                        val cut = p.cut ?: NOTHING
                        val share = min(1f, max(part.width * width / (1 - cut[0] - cut[2]) / info.size.width, part.height * height / (1 - cut[1] - cut[3]) / info.size.height))
                        d.setTargetSize(max((info.size.width * share).roundToInt(), 1), max((info.size.height * share).roundToInt(), 1))
                    }
                }
                decoded as? AnimatedImageDrawable
            } catch (_: Exception) {
                null
            }

            fun play(on: Boolean) {
                val f = film ?: return
                if (on) {
                    f.callback = object : Drawable.Callback {
                        override fun invalidateDrawable(who: Drawable) { frame++ }
                        override fun scheduleDrawable(who: Drawable, what: Runnable, at: Long) { MAIN.postAtTime(what, who, at) }
                        override fun unscheduleDrawable(who: Drawable, what: Runnable) = MAIN.removeCallbacks(what, who)
                    }
                    f.start()
                } else {
                    f.stop()
                    f.callback = null
                    MAIN.removeCallbacksAndMessages(f)
                }
            }

            fun show(canvas: Canvas, step: Int, time: Float) {
                val pose = SlideMotion.pose(moves, step, time, part)
                if (!pose.seen || pose.alpha <= 0) return
                canvas.save()
                canvas.translate(pose.x * width, pose.y * height)
                if (pose.turn != 0f) canvas.rotate(pose.turn, place.centerX(), place.centerY())
                if (pose.wide != 1f || pose.high != 1f) canvas.scale(pose.wide, pose.high, place.centerX(), place.centerY())
                pose.clip?.let { c -> canvas.clipRect(place.left + c[0] * place.width(), place.top + c[1] * place.height(), place.left + c[2] * place.width(), place.top + c[3] * place.height()) }
                pose.round?.let { canvas.clipPath(circle(place, it)) }
                val alpha = (pose.alpha * 255).roundToInt().coerceIn(0, 255)
                val f = film
                if (f == null) picture?.let { paint.alpha = alpha; canvas.drawBitmap(it, place.left, place.top, paint) } else {
                    val p = piece.parts[0]
                    val x = p.left * width
                    val y = p.top * height
                    val w = p.width * width
                    val h = p.height * height
                    val cut = piece.film?.cut ?: NOTHING
                    val wide = w / (1 - cut[0] - cut[2])
                    val high = h / (1 - cut[1] - cut[3])
                    canvas.clipRect(x, y, x + w, y + h)
                    canvas.translate(x - cut[0] * wide, y - cut[1] * high)
                    f.setBounds(0, 0, wide.roundToInt(), high.roundToInt())
                    f.alpha = alpha
                    f.draw(canvas)
                }
                canvas.restore()
            }
        }
    }

    internal companion object {
        /** Pixels of a picture for one of the layout, which only counts for what is measured. */
        private const val DETAIL = 1f
        private const val KEPT = 3
        /** Around things that move, for their lines and shadows. */
        private const val ROOM = 24f
        /** So many times what a whole slide takes may its pieces take together. */
        private const val MOST_SCREENS = 12
        private val NOTHING = FloatArray(4)
        private val MAIN = Handler(Looper.getMainLooper())

        private fun circle(r: RectF, size: Float) = Path().apply { addCircle(r.centerX(), r.centerY(), size * hypot(r.width(), r.height()) / 2, Path.Direction.CW) }

        /** Draws [new] at the time when [done] of it has come and [old] goes, both in a place of [w] × [h]. */
        fun turn(canvas: Canvas, turn: Turn, done: Float, w: Float, h: Float, old: (Canvas) -> Unit, new: (Canvas) -> Unit) {
            val soft = 1 - (1 - done) * (1 - done) * (1 - done)
            val rest = 1 - soft
            fun at(x: Float, y: Float, what: (Canvas) -> Unit) { canvas.save(); canvas.translate(x, y); what(canvas); canvas.restore() }
            fun faint(alpha: Float, what: (Canvas) -> Unit) { canvas.saveLayerAlpha(0f, 0f, w, h, (alpha * 255).roundToInt().coerceIn(0, 255)); what(canvas); canvas.restore() }
            canvas.save()
            canvas.clipRect(0f, 0f, w, h)
            when (turn.kind) {
                Turn.Kind.NONE -> new(canvas)
                Turn.Kind.FADE -> { old(canvas); faint(done, new) }
                Turn.Kind.PUSH -> { at(-turn.dx * soft * w, -turn.dy * soft * h, old); at(turn.dx * rest * w, turn.dy * rest * h, new) }
                Turn.Kind.COVER -> { old(canvas); at(turn.dx * rest * w, turn.dy * rest * h, new) }
                Turn.Kind.UNCOVER -> { new(canvas); at(-turn.dx * soft * w, -turn.dy * soft * h, old) }
                Turn.Kind.WIPE -> { old(canvas); canvas.clipRect(if (turn.dx > 0) rest * w else 0f, if (turn.dy > 0) rest * h else 0f, if (turn.dx < 0) soft * w else w, if (turn.dy < 0) soft * h else h); new(canvas) }
                Turn.Kind.SPLIT -> { old(canvas); canvas.clipRect(if (turn.dx != 0) rest * w / 2 else 0f, if (turn.dy != 0) rest * h / 2 else 0f, if (turn.dx != 0) w - rest * w / 2 else w, if (turn.dy != 0) h - rest * h / 2 else h); new(canvas) }
                Turn.Kind.CIRCLE -> { old(canvas); canvas.clipPath(circle(RectF(0f, 0f, w, h), soft)); new(canvas) }
                Turn.Kind.ZOOM -> { old(canvas); faint(done) { c -> c.scale(0.6f + 0.4f * soft, 0.6f + 0.4f * soft, w / 2, h / 2); new(c) } }
            }
            canvas.restore()
        }
    }
}
