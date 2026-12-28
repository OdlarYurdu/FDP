package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.Picture
import az.odlaryurdu.fdp.table.XmlScanner.Node
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * A slide as it is shown to others.
 * @property pieces from the lowest to the topmost
 * @property whole all of it, for when nothing shall move
 * @property steps what moves as soon as the slide is there, and then what moves with each tap
 */
internal class ShownSlide(val pieces: List<Piece>, val whole: List<Drawing.Part>, val steps: List<List<Move>>, val turn: Turn) {
    /**
     * @property shape the number of the shape, when it moves
     * @property para the paragraph of the shape that this is, -1 for what is below its words, or null for all of it
     * @property band where that paragraph is in its box
     * @property film a picture that may move by itself
     */
    class Piece(val parts: List<Drawing.Part>, val shape: Int? = null, val para: Int? = null, val band: ClosedFloatingPointRange<Float>? = null, val film: Picture? = null) {
        /** What of the [steps] is meant for this piece, with the numbers of the steps. */
        fun moves(steps: List<List<Move>>): List<Pair<Int, Move>> {
            if (shape == null) return emptyList()
            val all = steps.flatMapIndexed { i, s -> s.filter { it.shape == shape }.map { i to it } }
            // Paragraphs that cannot be told apart come together with the first one.
            if (para == null) return all.filter { it.second.first == null }.ifEmpty { all.firstOrNull()?.second?.first.let { p -> all.filter { it.second.first == p } } }
            return all.filter { (_, m) -> m.first == null || para in m.first..(m.last ?: m.first) }
        }
    }
}

/** How a slide takes the place of the one before it, coming from where [dx] and [dy] say, in [length] milliseconds. */
internal class Turn(val kind: Kind, val dx: Int = 0, val dy: Int = 0, val length: Int = 0) {
    enum class Kind { NONE, FADE, PUSH, WIPE, COVER, UNCOVER, SPLIT, CIRCLE, ZOOM }
}

/**
 * Something that a shape or some paragraphs of it do.
 * @property first the first and the last paragraph, -1 for what is below the words, or null for the whole shape
 * @property dx from where it comes or to where it goes, -1 is left and 1 is right
 * @property begin milliseconds after the tap
 * @property times how often it is done, 0 for again and again
 * @property amount how far it turns in degrees, or how large it becomes
 * @property path places in parts of the slide, two numbers each
 */
internal class Move(
    val shape: Int, val first: Int?, val last: Int?, val role: Role, val kind: Kind, val dx: Int = 0, val dy: Int = 0, val begin: Int = 0, val length: Int = 0, val times: Int = 1, val amount: Float = 0f, val path: FloatArray? = null,
) {
    enum class Role { IN, OUT, STRESS }
    enum class Kind { APPEAR, FADE, FLY, WIPE, SPLIT, CIRCLE, ZOOM, SWIVEL, RISE, TURN, PULSE, SPIN, GROW, PATH }

    val end get() = begin + length * max(times, 1)
}

/**
 * How a piece looks at one moment.
 * @property clip what is seen of it, from left, top, right and bottom in parts of it, or null for all
 * @property round whether it is seen through a growing circle, which has this size from 0 to 1
 */
internal class Pose(var seen: Boolean = true, var alpha: Float = 1f, var x: Float = 0f, var y: Float = 0f, var wide: Float = 1f, var high: Float = 1f, var turn: Float = 0f, var clip: FloatArray? = null, var round: Float? = null)

/** Reads what moves on slides, and says where it is at a time. Rare effects are shown as the common one that is most like them. */
internal object SlideMotion {
    private const val LONGEST = 60_000
    private const val MOST = 2000

    // ---- Reading ------------------------------------------------------------------------------

    fun turn(n: Node?): Turn {
        val c = n?.children?.firstOrNull { it.name != "sndAc" && it.name != "extLst" } ?: return Turn(Turn.Kind.NONE)
        val length = n.int("dur")?.coerceIn(0, 10_000) ?: when (n["spd"]) { "slow" -> 1000; "med" -> 750; else -> 500 }
        // The way it goes: to the left means from the right.
        val dir = c["dir"] ?: "l"
        val dx = if ('l' in dir) 1 else if ('r' in dir) -1 else 0
        val dy = if ('u' in dir) 1 else if ('d' in dir) -1 else 0
        return when (c.name) {
            "cut" -> Turn(Turn.Kind.NONE)
            "push", "comb" -> Turn(Turn.Kind.PUSH, dx, if (dx == 0) dy else 0, length)
            "wipe", "strips", "blinds", "randomBar" -> Turn(Turn.Kind.WIPE, dx, if (dx == 0) dy else 0, length)
            "cover" -> Turn(Turn.Kind.COVER, dx, dy, length)
            "pull" -> Turn(Turn.Kind.UNCOVER, dx, dy, length)
            "split" -> if (c["orient"] == "vert") Turn(Turn.Kind.SPLIT, 1, 0, length) else Turn(Turn.Kind.SPLIT, 0, 1, length)
            "circle", "diamond", "plus", "wedge", "wheel" -> Turn(Turn.Kind.CIRCLE, length = length)
            "zoom", "newsflash" -> Turn(Turn.Kind.ZOOM, length = length)
            else -> Turn(Turn.Kind.FADE, length = length)
        }
    }

    /** What the "timing" of a slide says. The first step begins by itself and may be empty. */
    fun steps(timing: Node?): List<List<Move>> {
        val steps = arrayListOf(ArrayList<Move>())
        val main = timing?.at("tnLst", "par", "cTn", "childTnLst")?.children?.mapNotNull { it.child("cTn") }?.firstOrNull { it["nodeType"] == "mainSeq" } ?: return steps
        var left = MOST
        for (step in main.child("childTnLst")?.children.orEmpty()) {
            val moves = ArrayList<Move>()
            var tap = true
            fun walk(n: Node, before: Int, depth: Int) {
                val t = n.child("cTn") ?: return
                if (depth > 12 || left <= 0) return
                val begin = (before + wait(t)).coerceIn(0, LONGEST)
                if (t["presetClass"] != null) {
                    if (moves.isEmpty()) tap = t["nodeType"].let { it == null || it.startsWith("click") }
                    move(t, begin)?.let { moves += it; left-- }
                } else for (c in t.child("childTnLst")?.children.orEmpty()) walk(c, begin, depth + 1)
            }
            walk(step, 0, 0)
            if (moves.isEmpty()) continue
            // What follows by itself waits for what is before it.
            if (tap) steps += moves else {
                val after = steps.last().maxOfOrNull { it.end } ?: 0
                for (m in moves) steps.last() += Move(m.shape, m.first, m.last, m.role, m.kind, m.dx, m.dy, (after + m.begin).coerceAtMost(LONGEST), m.length, m.times, m.amount, m.path)
            }
        }
        return steps
    }

    private fun wait(t: Node) = t.child("stCondLst")?.children?.firstOrNull { it.name == "cond" }?.int("delay")?.coerceIn(0, LONGEST) ?: 0

    private fun move(t: Node, begin: Int): Move? {
        val parts = t.child("childTnLst")?.children.orEmpty()
        val target = parts.firstNotNullOfOrNull { it.at("cBhvr", "tgtEl", "spTgt") } ?: return null
        val shape = target["spid"]?.toIntOrNull() ?: return null
        val range = target.at("txEl", "pRg")
        val first = if (target.child("bg") != null) -1 else range?.int("st")
        val length = parts.filter { it.name != "set" }.maxOfOrNull { p -> p.at("cBhvr", "cTn")?.let { c -> wait(c) + (c.int("dur") ?: 0).coerceIn(0, LONGEST) } ?: 0 }?.coerceAtMost(LONGEST) ?: 0
        val times = t["repeatCount"].let { if (it == "indefinite") 0 else (it?.toIntOrNull()?.div(1000) ?: 1).coerceIn(1, 100) }
        val sub = t.int("presetSubtype") ?: 0
        val filter = parts.firstNotNullOfOrNull { p -> p["filter"]?.takeIf { p.name == "animEffect" } }.orEmpty()
        val preset = t.int("presetID") ?: 0
        fun made(role: Move.Role, kind: Move.Kind, dx: Int = 0, dy: Int = 0, times: Int = 1, amount: Float = 0f, path: FloatArray? = null) = Move(shape, first, range?.int("end"), role, kind, dx, dy, begin, if (kind == Move.Kind.APPEAR) 0 else length, times, amount, path)
        val dx = (if (sub and 2 != 0) 1 else 0) - (if (sub and 8 != 0) 1 else 0)
        val dy = (if (sub and 4 != 0) 1 else 0) - (if (sub and 1 != 0) 1 else 0)
        return when (t["presetClass"]) {
            "entr", "exit" -> {
                val role = if (t["presetClass"] == "entr") Move.Role.IN else Move.Role.OUT
                when {
                    length == 0 -> made(role, Move.Kind.APPEAR)
                    preset == 2 || preset == 7 -> made(role, Move.Kind.FLY, dx, if (dx == 0 && dy == 0) 1 else dy)
                    preset == 42 || preset == 37 || preset == 26 -> made(role, Move.Kind.RISE, 0, 1)
                    preset == 47 -> made(role, Move.Kind.RISE, 0, -1)
                    preset == 23 || preset == 53 || preset == 17 || preset == 50 -> made(role, Move.Kind.ZOOM)
                    preset == 31 || preset == 49 || preset == 35 -> made(role, Move.Kind.TURN)
                    preset == 19 || preset == 45 -> made(role, Move.Kind.SWIVEL)
                    filter.startsWith("barn") -> if ("ertical" in filter) made(role, Move.Kind.SPLIT, 1, 0) else made(role, Move.Kind.SPLIT, 0, 1)
                    filter.startsWith("wipe") || filter.startsWith("strips") || filter.startsWith("slide") || preset == 22 -> made(role, Move.Kind.WIPE, dx, if (dx == 0) (if (dy == 0) 1 else dy) else 0)
                    CIRCLES.any(filter::startsWith) -> made(role, Move.Kind.CIRCLE)
                    else -> made(role, Move.Kind.FADE)
                }
            }
            "emph" -> {
                val spin = parts.firstOrNull { it.name == "animRot" }?.float("by")?.div(60_000)
                val by = parts.firstOrNull { it.name == "animScale" }?.let { it.child("by") ?: it.child("to") }?.float("x")?.div(100_000)
                when {
                    preset == 26 || preset == 32 || preset == 36 -> made(Move.Role.STRESS, Move.Kind.PULSE, times = times)
                    spin != null -> made(Move.Role.STRESS, Move.Kind.SPIN, times = times, amount = spin.coerceIn(-36_000f, 36_000f))
                    by != null -> made(Move.Role.STRESS, Move.Kind.GROW, times = times, amount = by.coerceIn(0f, 20f))
                    else -> null
                }
            }
            "path" -> parts.firstOrNull { it.name == "animMotion" }?.get("path")?.let(::path)?.let { made(Move.Role.STRESS, Move.Kind.PATH, times = times, path = it) }
            else -> null
        }
    }

    private val CIRCLES = listOf("circle", "box", "diamond", "wheel", "wedge", "plus")

    /** A way like "M 0 0 L 0.25 0 E" as places that follow each other. */
    fun path(text: String): FloatArray? {
        val places = ArrayList<Float>()
        val words = Regex("[A-Za-z]|[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?").findAll(text.take(20_000)).map { it.value }.toList()
        var i = 0
        var x = 0f
        var y = 0f
        var sign = 'M'
        fun next() = words.getOrNull(i)?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(-10f, 10f)?.also { i++ }
        while (i < words.size && places.size < 4000) {
            if (words[i][0].isLetter()) sign = words[i++][0]
            val from = i
            val ox = if (sign.isLowerCase()) x else 0f
            val oy = if (sign.isLowerCase()) y else 0f
            when (sign.uppercaseChar()) {
                'M', 'L' -> { x = ox + (next() ?: continue); y = oy + (next() ?: break); places += x; places += y }
                'C' -> {
                    val c = FloatArray(6) { k -> (next() ?: return@FloatArray Float.NaN) + if (k % 2 == 0) ox else oy }
                    if (c.any { it.isNaN() }) break
                    for (k in 1..12) {
                        val t = k / 12f
                        val u = 1 - t
                        places += u * u * u * x + 3 * u * u * t * c[0] + 3 * u * t * t * c[2] + t * t * t * c[4]
                        places += u * u * u * y + 3 * u * u * t * c[1] + 3 * u * t * t * c[3] + t * t * t * c[5]
                    }
                    x = c[4]
                    y = c[5]
                }
                'Z' -> { if (places.size >= 2) { places += places[0]; places += places[1] }; break }
                else -> break
            }
            if (i == from) i++
        }
        return places.toFloatArray().takeIf { it.size >= 4 }
    }

    // ---- Moving -------------------------------------------------------------------------------

    /**
     * How a piece looks [time] milliseconds after step [step] began.
     * @param moves its own, with the numbers of their steps
     * @param box where it is on the slide, whose size is 1 × 1: left, top, right and bottom
     */
    fun pose(moves: List<Pair<Int, Move>>, step: Int, time: Float, box: FloatArray): Pose {
        val pose = Pose()
        pose.seen = moves.firstOrNull { it.second.role != Move.Role.STRESS }?.second?.role != Move.Role.IN
        for ((s, m) in moves) {
            if (s > step) break
            val past = if (s < step) Float.MAX_VALUE else time - m.begin
            if (past < 0) continue
            val done = if (m.length <= 0) 1f else if (m.times == 0) (past % m.length) / m.length else if (past >= m.length.toFloat() * m.times) 1f else (past / m.length) % 1f
            when (m.role) {
                Move.Role.IN -> { pose.seen = true; if (done < 1) part(pose, m, done, box) }
                Move.Role.OUT -> if (done < 1) part(pose, m, 1 - done, box) else pose.seen = false
                Move.Role.STRESS -> stress(pose, m, if (m.times == 0 && s < step) (time % max(m.length, 1)) / max(m.length, 1) else done)
            }
        }
        return pose
    }

    /** How something looks of which [p] has come. */
    private fun part(pose: Pose, m: Move, p: Float, box: FloatArray) {
        // Quick at first, soft at the end.
        val soft = 1 - (1 - p) * (1 - p) * (1 - p)
        when (m.kind) {
            Move.Kind.FLY -> {
                pose.x += (1 - soft) * if (m.dx > 0) 1 - box[0] else if (m.dx < 0) -box[2] else 0f
                pose.y += (1 - soft) * if (m.dy > 0) 1 - box[1] else if (m.dy < 0) -box[3] else 0f
            }
            Move.Kind.WIPE -> pose.clip = floatArrayOf(if (m.dx > 0) 1 - p else 0f, if (m.dy > 0) 1 - p else 0f, if (m.dx < 0) p else 1f, if (m.dy < 0) p else 1f)
            Move.Kind.SPLIT -> pose.clip = if (m.dx != 0) floatArrayOf((1 - p) / 2, 0f, (1 + p) / 2, 1f) else floatArrayOf(0f, (1 - p) / 2, 1f, (1 + p) / 2)
            Move.Kind.CIRCLE -> pose.round = p
            Move.Kind.ZOOM -> { pose.wide *= soft; pose.high *= soft; pose.alpha *= p }
            Move.Kind.SWIVEL -> { pose.wide *= sin(p * 2.5 * PI).toFloat(); pose.alpha *= p }
            Move.Kind.RISE -> { pose.y += (1 - soft) * 0.1f * m.dy; pose.alpha *= p }
            Move.Kind.TURN -> { pose.wide *= soft; pose.high *= soft; pose.turn += (1 - soft) * 90; pose.alpha *= p }
            else -> pose.alpha *= p
        }
    }

    private fun stress(pose: Pose, m: Move, p: Float) {
        when (m.kind) {
            Move.Kind.PULSE -> (1 + 0.05f * (1 - cos(p * 2 * PI).toFloat())).let { pose.wide *= it; pose.high *= it }
            Move.Kind.SPIN -> pose.turn += m.amount * p
            Move.Kind.GROW -> (1 + (m.amount - 1) * p).let { pose.wide *= it; pose.high *= it }
            Move.Kind.PATH -> m.path?.let { way ->
                val last = way.size / 2 - 1
                val at = p * last
                val i = at.toInt().coerceIn(0, last - 1)
                val t = at - i
                pose.x += way[i * 2] + (way[i * 2 + 2] - way[i * 2]) * t
                pose.y += way[i * 2 + 1] + (way[i * 2 + 3] - way[i * 2 + 1]) * t
            }
            else -> Unit
        }
    }
}
