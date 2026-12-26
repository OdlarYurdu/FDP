package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import kotlin.math.abs

/**
 * Makes room on a page: when a paragraph gets longer, what stands below it moves down, and frames around it get longer
 * too. Pages have no order of their own, so what belongs together is told by how it stands.
 *
 * @param lines all lines of text on the page
 * @param paragraph the paragraph that grows
 */
internal class Reflow(private val page: PDFPage, private val bounds: PRect, private val lines: List<TextLine>, private val paragraph: Paragraph) {

    /**
     * @property left where the first letter begins that can be seen
     * @property unit number of the paragraph the line is part of, -1 for the one that grows
     * @property letters where all its letters stand, and the blanks in front of them, too
     */
    class TextLine(val rect: PRect, val left: Float, val right: Float, val baseline: Float, val unit: Int, val letters: List<PPoint>)

    /** The paragraph as it was, from the [top] of its first line to the [baseline] of the last. */
    class Paragraph(val left: Float, val right: Float, val top: Float, val baseline: Float, val size: Float, val leading: Float) {
        val bottom get() = baseline + size * 0.22f
        /** How far down most letters reach. */
        val reach get() = baseline + size * 0.2f
    }

    private val content = PageContent(page)
    private val pieces = content.pieces { p -> p.box.y0 <= paragraph.reach && p.box.y1 > paragraph.top || p.box.height > bounds.height * 0.45f }

    /**
     * What begins below this stands below the paragraph. The lines of a table and the end of a frame can be so close
     * that the letters reach below them.
     */
    private val cut = pieces.filter { it.kind != PageContent.Kind.TEXT }.mapNotNull { p ->
        val sides = listOf(p.box.x0 < paragraph.left - 1f, p.box.x1 > paragraph.right + 1f).count { it }
        // A line that is not longer than the letters above it may be theirs.
        if (p.box.isBehind) p.box.y1 else if (sides == 2 || sides == 1 && p.box.y1 > paragraph.reach) p.box.y0 else null
    }.filter { it > paragraph.baseline + paragraph.size * 0.05f }.fold(paragraph.reach) { least, end -> minOf(least, end - 0.05f) }

    private val own = lines.filter { it.unit == -1 }

    private val PRect.isSolid get() = width > 2f && height > 2f
    /** Whether something is left of this where it is drawn. A line right at the edge of what limits the drawing can be a bit less than nothing. */
    private val PRect.isSeen get() = width > -0.01f && height > -0.01f
    private val PRect.isBehind get() = x0 <= paragraph.left + 2f && x1 >= paragraph.right - 2f && y0 <= paragraph.top + paragraph.size * 0.5f && y1 >= paragraph.baseline
    /** Large pictures on slides reach under a part of the text. */
    private val PRect.isUnder get() = height > paragraph.size * 4 && lines.any { it.unit == -1 && it.rect.inset(1f).intersects(this) }
    /** Whether this is a part of the paper and not of what stands on it. */
    private val PRect.isGround get() = y1 >= bounds.y1 - 1f || width >= bounds.width * 0.97f && height > bounds.height * 0.3f
    private fun PRect.isOver(o: PRect) = x0 < o.x1 - 0.5f && x1 > o.x0 + 0.5f || width < 1f && centerX in o.x0 - 1f..o.x1 + 1f || o.width < 1f && o.centerX in x0 - 1f..x1 + 1f

    /** Things that move together. */
    private class Group(var box: PRect, val units: HashSet<Int>, val pieces: ArrayList<PageContent.Piece>, val notes: ArrayList<Int>, var isFixed: Boolean) {
        val isDrawing get() = units.isEmpty()
        val isCurved = pieces.isNotEmpty() && pieces.all { it.kind == PageContent.Kind.PATH && !it.isPlain }
        var down = 0f
    }

    /** A line or a frame that starts above the end of the paragraph and ends below it. */
    private class Frame(val piece: PageContent.Piece, val holds: Boolean) { var down = 0f }

    private val annotations: List<Pair<PDFObject, PRect>> = page.`object`.get("Annots").let { all ->
        val toPage = Affine.from(page.transform)
        if (!all.isArray) emptyList() else (0 until all.size()).map(all::get).mapNotNull { a ->
            if (!a.isDictionary || a.get("Subtype").asName() == "Popup") null
            else a.get("Rect").asRect()?.let { r -> a to PRect.bounding(listOf(PPoint(r.x0, r.y0), PPoint(r.x1, r.y1)).map(toPage::apply)) }
        }
    }

    private val units = lines.filter { it.unit >= 0 }.groupBy { it.unit }
    private val isCrowded = units.size + pieces.size > MOST * 4

    /** Drawings beside the paragraph, whole: a part of one that begins further down must not move away from the rest. */
    private val drawings: List<Pair<PRect, Set<PageContent.Piece>>> = if (isCrowded) emptyList() else whole()
    private val fixed = drawings.flatMapTo(HashSet()) { it.second }

    /** Pictures, drawings, fields and notes that stand in the way of the paragraph and are not behind it. */
    private val obstacles: List<PRect> = pieces.filter { (it.kind == PageContent.Kind.PICTURE || it.kind == PageContent.Kind.FORM) && it.box.isSolid && !it.box.isBehind && !it.box.isUnder }.map { it.box } +
        pieces.filter { it.kind == PageContent.Kind.PATH && it !in fixed && it.box.isAlone }.map { it.box } + drawings.map { it.first } +
        annotations.filter { (a, box) -> a.get("Subtype").asName() !in FLOWING_NOTES && box.isAlone }.map { it.second }

    /** Whether this has nothing to do with the letters of the paragraph, like a line under them or a colour behind them. */
    private val PRect.isAlone get() = isSolid && !isBehind && !isGround && own.none { it.rect.inset(1f).intersects(this) }

    /** The columns of a chart do not touch, but they are one drawing. */
    private val near get() = maxOf(TOUCH, paragraph.size)

    private fun whole(): List<Pair<PRect, Set<PageContent.Piece>>> {
        val curved = pieces.filterTo(ArrayList()) { it.kind == PageContent.Kind.PATH && !it.isPlain && it.box.isAlone }
        val result = ArrayList<Pair<PRect, Set<PageContent.Piece>>>()
        while (true) {
            val first = curved.firstOrNull { it.box.y0 <= cut && it.box.y1 > paragraph.top } ?: return result
            curved.remove(first)
            var box = first.box
            val all = hashSetOf(first)
            while (true) {
                val next = curved.filter { it.box.x0 <= box.x1 + near && it.box.x1 >= box.x0 - near && it.box.y0 <= box.y1 + near && it.box.y1 >= box.y0 - near }
                if (next.isEmpty()) break
                next.forEach { box = box.union(it.box) }
                all += next
                curved.removeAll(next.toSet())
            }
            // What goes around the paragraph is no drawing beside it.
            if (box.isAlone) result += box to all
        }
    }

    /** What lies below the edge of the page, where nobody sees it. */
    private val PRect.isBeyond get() = y0 >= bounds.y1 - 1f
    private val groups: ArrayList<Group> = if (isCrowded) ArrayList() else grouped()
    private val frames: List<Frame> = pieces.filter { it.kind == PageContent.Kind.PATH && it.box.y0 <= cut && it.box.y1 > cut && !it.box.isGround }
        .mapNotNull { p -> if (p.box.isBehind) Frame(p, true) else if (p.isPlain) Frame(p, false) else null }

    /**
     * How far to the right the paragraph may reach before it meets a picture or the end of the frame it is in.
     * @param isCell whether [right] is already the end of that frame
     */
    fun rightLimit(right: Float, isCell: Boolean = false): Float {
        fun PRect.isBeside() = x0 >= paragraph.right - paragraph.size * 0.1f && y0 < paragraph.baseline && y1 > paragraph.top
        val picture = obstacles.filter { it.isBeside() }.minOfOrNull { it.x0 - paragraph.size * 0.4f }
        if (isCell) return minOf(right, maxOf(paragraph.right, picture ?: right))
        val drawn = pieces.filter { it.kind == PageContent.Kind.PATH }
        // The cells of a table have some room on both sides of their text, and so have round frames.
        val frame = drawn.map { it.box }.filter { it.isBehind && !it.isGround }.minOfOrNull { it.x1 - (paragraph.left - it.x0).coerceIn(0f, paragraph.size) }
        val line = drawn.filter { it.isPlain }.map { it.box }.filter { it.width < 3f && it.height > paragraph.size && it.isBeside() }.minOfOrNull { it.x0 - paragraph.size * 0.3f }
        return minOf(right, maxOf(paragraph.right, listOfNotNull(picture, frame, line).minOrNull() ?: right))
    }

    /** The same for a line of the paragraph that ends at [end], which may be shorter than others. */
    fun rightLimit(end: Float, baseline: Float, right: Float): Float {
        fun PRect.isBeside() = x0 > end - paragraph.size * 0.1f && y0 < baseline && y1 > baseline - paragraph.size * 0.5f
        val next = obstacles.filter { it.isBeside() }.minOfOrNull { it.x0 - paragraph.size * 0.4f } ?: return right
        return minOf(right, maxOf(end, next))
    }

    private fun grouped(): ArrayList<Group> {
        val all = ArrayList<Group>()
        for ((unit, own) in units) {
            if (own.first().baseline <= paragraph.baseline + paragraph.size * 0.5f || own.all { it.rect.isBeyond }) continue
            all += Group(own.map { it.rect }.reduce(PRect::union), hashSetOf(unit), ArrayList(), ArrayList(), false)
        }
        // Page numbers and notes at the edge of the page stay where they are.
        val body = all.maxOfOrNull { g -> if (g.box.y1 < bounds.y1 - bounds.height * EDGE) g.box.y1 else paragraph.bottom } ?: paragraph.bottom
        all.forEach { g -> if (g.box.y0 > bounds.y1 - bounds.height * EDGE && g.box.y0 - body > paragraph.leading * 0.8f && units.getValue(g.units.first()).size <= 2) g.isFixed = true }
        tied(all)
        for (p in pieces) if (p.kind != PageContent.Kind.TEXT && p !in fixed && !p.box.isBeyond && p.box.y0 > cut && p.box.isSeen && p.box.x1 > bounds.x0 && p.box.x0 < bounds.x1) all += Group(p.box, HashSet(), arrayListOf(p), ArrayList(), p.box.isGround)
        annotations.forEachIndexed { i, (_, box) -> if (box.y0 > cut && !box.isBeyond) all += Group(box, HashSet(), ArrayList(), arrayListOf(i), false) }
        // Whatever touches belongs together, except for the ground it stands on.
        val result = ArrayList<Group>()
        val (ground, things) = all.partition { it.isFixed && it.isDrawing }
        for (g in things.sortedBy { it.box.y0 }) {
            var into = g
            while (true) {
                val other = result.lastOrNull { o -> o !== into && o.joins(into) } ?: break
                if (into in result) result.remove(into)
                other.take(into)
                into = other
            }
            if (into === g) result += g
        }
        marks(result)
        return ArrayList((ground + result).sortedBy { it.box.y0 })
    }

    /** The dots and boxes in front of the points of a list are often drawn. They go where their text goes. */
    private fun marks(all: ArrayList<Group>) {
        for (mark in all.filter { it.isDrawing }) {
            val line = lines.filter { l ->
                val height = l.rect.height
                l.unit >= 0 && mark.box.centerY in l.rect.y0..l.rect.y1 && mark.box.height < height && mark.box.width < height * 1.5f && l.left - mark.box.x1 in 0f..height * 2.5f
            }.minByOrNull { it.left - mark.box.x1 } ?: continue
            val text = all.firstOrNull { line.unit in it.units } ?: continue
            text.take(mark)
            all.remove(mark)
        }
    }

    private fun Group.take(o: Group) {
        box = box.union(o.box)
        units += o.units
        pieces += o.pieces
        notes += o.notes
        isFixed = isFixed || o.isFixed
    }

    /** Paragraphs under each other can touch and still be apart, but those of a formula stand beside each other. */
    private fun Group.joins(o: Group): Boolean {
        val across = maxOf(box.x0, o.box.x0) - minOf(box.x1, o.box.x1)
        val apart = maxOf(box.y0, o.box.y0) - minOf(box.y1, o.box.y1)
        return if (pieces.isEmpty() && o.pieces.isEmpty() && units.isNotEmpty() && o.units.isNotEmpty()) across < paragraph.size * 1.1f && -apart > minOf(box.height, o.box.height) * 0.4f
        else if (isCurved && o.isCurved) across <= near && apart <= near
        else across <= TOUCH && apart <= TOUCH
    }

    /** Units with lines that are printed in one go, across the gap between two columns, and so can only move together. */
    private fun sharing(): List<Pair<Int, Int>> {
        val starts = pieces.filter { it.kind == PageContent.Kind.TEXT }.mapNotNull { it.start }
        return lines.filter { it.unit >= 0 }.mapNotNull { line ->
            val beside = starts.filter { abs(it.y - line.baseline) < 0.6f && it.x < line.left + paragraph.size * 0.5f }
            if (beside.isEmpty() || beside.any { it.x > line.left - paragraph.size * 0.5f }) return@mapNotNull null
            lineAt(beside.maxBy { it.x })?.unit?.takeIf { it >= 0 && it != line.unit }?.let { it to line.unit }
        }
    }

    /** Joins the cells of a row, which stand on one line. The lines of two columns do that too, but by chance. */
    private fun tied(all: ArrayList<Group>) {
        val long = units.values.filter { it.size >= 3 }.map { own -> own.map { it.rect }.reduce(PRect::union) }
        val shared = sharing()
        var i = 0
        while (i < all.size) {
            val a = all[i]
            val line = units.getValue(a.units.first()).first()
            for (k in all.lastIndex downTo i + 1) {
                val b = all[k]
                val other = units.getValue(b.units.first()).first()
                val isShared = shared.any { (x, y) -> x in a.units && y in b.units || y in a.units && x in b.units }
                if (!isShared && abs(line.baseline - other.baseline) > 0.6f) continue
                val isShort = minOf(a.box.width, b.box.width) < paragraph.size * 2
                val isRow = units.getValue(a.units.first()).size <= 2 && units.getValue(b.units.first()).size <= 2 && long.none { it.isOver(a.box) != it.isOver(b.box) }
                if (isShared || isShort || isRow) { a.take(b); all.removeAt(k) }
            }
            i++
        }
    }

    /** What moves how far, and how much longer the page gets. */
    class Plan(val pieces: Map<Any, PageContent.Change>, val notes: Map<Int, Float>, val taller: Float = 0f) { val isEmpty get() = pieces.isEmpty() && notes.isEmpty() && taller == 0f }

    /**
     * How the page has to change so that the paragraph can end at [bottom] and reach from [x0] to [x1].
     * @param stretches whether the page itself may get longer
     * @return null when there is no way
     */
    fun plan(bottom: Float, x0: Float, x1: Float, stretches: Boolean = false): Plan? {
        val own = PRect(minOf(x0, paragraph.left), paragraph.top, maxOf(x1, paragraph.right), paragraph.bottom)
        if (bottom <= paragraph.bottom + 0.05f) return Plan(emptyMap(), emptyMap())
        if (!content.isClear || isCrowded || groups.size > MOST) return if (isFree(bottom, own)) Plan(emptyMap(), emptyMap()) else null
        val added = PRect(own.x0, paragraph.bottom, own.x1, bottom)
        if (obstacles.any { it.y0 <= cut && it.intersects(added) }) return null
        if (units.values.any { u -> u.first().baseline <= paragraph.baseline + paragraph.size * 0.5f && u.any { it.rect.inset(1f).intersects(added) && it.baseline > paragraph.baseline } }) return null
        return if (stretches) spread(own, bottom, KEEPS[0] * paragraph.leading, true) else KEEPS.firstNotNullOfOrNull { keep -> spread(own, bottom, keep * paragraph.leading, false) }
    }

    /** Whether the place down to [bottom] is empty anyway. */
    private fun isFree(bottom: Float, own: PRect): Boolean {
        val added = PRect(own.x0, paragraph.bottom, own.x1, bottom)
        return bottom < bounds.y1 && units.values.none { u -> u.any { it.baseline > paragraph.baseline && it.rect.intersects(added) } } && obstacles.none { it.intersects(added) } &&
            pieces.none { it.kind != PageContent.Kind.TEXT && it.box.y0 > cut && !it.box.isGround && it.box.intersects(added) } && annotations.none { (_, box) -> box.y0 > cut && box.intersects(added) }
    }

    /** @param keep how much of the gaps between things stays; what is more than that takes up the change */
    private fun spread(own: PRect, bottom: Float, keep: Float, stretches: Boolean): Plan? {
        val grow = bottom - paragraph.bottom
        groups.forEach { it.down = 0f }
        frames.forEach { it.down = 0f }
        fun passed(down: Float, gap: Float, isRigid: Boolean) = if (isRigid) down else down - maxOf(0f, gap - keep)
        repeat(ROUNDS) {
            var isStable = true
            for ((i, g) in groups.withIndex()) {
                if (g.isFixed) continue
                var down = if (g.box.isOver(own)) passed(grow, g.box.y0 - paragraph.bottom, false) else 0f
                for (k in 0 until i) {
                    val a = groups[k]
                    // Points of a list stand beside each other when some of them are moved in, but they are one column.
                    val isAbove = a.box.isOver(g.box) || a.box.isOver(own) && g.box.isOver(own)
                    if (a.down > down && isAbove && a.box.y1 - g.box.y0 <= minOf(a.box.height, g.box.height) * 0.5f + 0.5f) down = maxOf(down, passed(a.down, g.box.y0 - a.box.y1, a.isDrawing && g.isDrawing))
                }
                for (f in frames) if (f.down > down && f.piece.box.isOver(g.box) && f.piece.box.y1 <= g.box.y0 + TOUCH) down = maxOf(down, passed(f.down, g.box.y0 - f.piece.box.y1, g.isDrawing))
                if (down > g.down + 0.01f) { g.down = down; isStable = false }
            }
            for (f in frames) {
                val box = f.piece.box
                var down = if (f.holds) passed(grow, box.y1 - paragraph.bottom, false) else 0f
                // All cells of a row end together.
                for (o in frames) if (o.down > down && f.piece.isPlain && o.piece.isPlain && abs(o.piece.box.y1 - box.y1) < 1f && o.piece.box.x1 >= box.x0 - TOUCH && o.piece.box.x0 <= box.x1 + TOUCH) down = o.down
                for (g in groups) if (g.down > down) {
                    if (f.holds && g.box.y1 <= box.y1 + TOUCH && g.box.x0 >= box.x0 - TOUCH && g.box.x1 <= box.x1 + TOUCH) down = maxOf(down, passed(g.down, box.y1 - g.box.y1, false))
                    // The lines of a table end at the next one, and that has moved.
                    if (!g.isFixed && g.pieces.isNotEmpty() && box.y1 in g.box.y0 - TOUCH..g.box.y1 + TOUCH && box.x1 >= g.box.x0 - TOUCH && box.x0 <= g.box.x1 + TOUCH) down = maxOf(down, g.down)
                }
                if (down > f.down + 0.01f) { f.down = down; isStable = false }
            }
            if (isStable) return if (tieMixed()) spread(own, bottom, keep, stretches) else checked(own, bottom, stretches)
        }
        return null
    }

    /** Joins things that would end up on top of each other, which happens where the lines of two paragraphs are mixed. */
    private fun tieMixed(): Boolean {
        val all = groups.flatMap { g -> g.units.flatMap { units.getValue(it) }.map { it to g } }.sortedBy { (line, _) -> line.rect.y0 }
        val into = HashMap<Group, Group>()
        fun homeOf(g: Group): Group { var h = g; while (true) h = into[h] ?: return h }
        for ((i, one) in all.withIndex()) for (k in i + 1 until all.size) {
            val (a, g) = one
            val (b, h) = all[k]
            if (g === h || g.isFixed || h.isFixed || g.down - h.down < 0.5f || !a.rect.isOver(b.rect) || a.rect.y1 - b.rect.y0 > minOf(a.rect.height, b.rect.height) * 0.5f) continue
            if (a.rect.y1 + g.down - b.rect.y0 - h.down <= minOf(a.rect.height, b.rect.height) * 0.4f) continue
            val x = homeOf(g)
            val y = homeOf(h)
            if (x !== y) into[y] = x
        }
        if (into.isEmpty()) return false
        for (g in into.keys) { homeOf(g).take(g); groups.remove(g) }
        groups.sortBy { it.box.y0 }
        return true
    }

    private fun checked(own: PRect, bottom: Float, stretches: Boolean): Plan? {
        val moving = groups.filterTo(ArrayList()) { it.down > 0.05f }
        val ends = moving.map { it.box.offset(0f, it.down) to it.box } + (PRect(own.x0, own.y0, own.x1, bottom) to own)
        val limit = minOf(bounds.y1 - 1f, maxOf(groups.filter { !it.isFixed }.maxOfOrNull { it.box.y1 } ?: 0f, bounds.y1 - maxOf(paragraph.size, bounds.height * 0.035f)))
        // What stays must not be run into.
        val excess = maxOf(ends.maxOf { (new, _) -> new.y1 - limit }, groups.filter { it.isFixed }.maxOfOrNull { g -> ends.maxOf { (new, old) -> if (new.isOver(g.box) && old.y1 <= g.box.y0 + TOUCH) new.y1 - g.box.y0 else 0f } } ?: 0f)
        if (excess > 0f && !stretches || excess > bounds.height * LONGEST) return null
        val taller = maxOf(0f, excess)

        val changes = java.util.IdentityHashMap<Any, PageContent.Change>()
        val byUnit = HashMap<Int, Float>()
        if (taller > 0f) {
            // A coloured band at the end of the page goes down with the end, and so does all that stands on it.
            val bands = groups.filter { it.isFixed && it.isDrawing }
            for (g in groups) if (g.isFixed || bands.any { g.box.y0 >= it.box.y0 - TOUCH && g.box.isOver(it.box) }) { g.down = maxOf(g.down, taller); moving += g }
            // What was cut off below the page stays out of sight.
            for (p in pieces) if ((p.start?.y ?: p.box.y0) >= bounds.y1 - 1f) changes[p] = PageContent.Change(taller)
            // What lies behind the whole page gets as long as the page.
            for (p in pieces) if (p !in changes && p.box.y0 <= cut && p.box.y1 >= bounds.y1 - 1f && p.kind != PageContent.Kind.TEXT && p.box.height > 0f) changes[p] = PageContent.Change(taller + (p.box.y1 - bounds.y1).coerceIn(-1f, 0f), p.box.y0, p.box.height, cut.takeIf { p.isPlain })
        }
        for (g in moving) {
            g.units.forEach { byUnit[it] = g.down }
            g.pieces.forEach { if (it !in changes) changes[it] = PageContent.Change(g.down) }
        }
        for ((p, line) in homes) if (p !in changes) byUnit[line.unit]?.let { changes[p] = PageContent.Change(it) }
        // A line gets no thicker, it moves.
        for (f in frames) if (f.down > 0.05f && f.piece.box.height > 0f) changes[f.piece] = if (f.piece.box.height < PageContent.THIN) PageContent.Change(f.down) else PageContent.Change(f.down, f.piece.box.y0, f.piece.box.height, cut)
        if (changes.keys.any { (it as PageContent.Piece).isBound && !it.box.isGround }) return null
        if (!clip(changes)) return null
        val notes = groups.flatMap { g -> g.notes.map { it to g.down } }.filter { it.second > 0.05f }.toMap(HashMap())
        if (taller > 0f) annotations.forEachIndexed { i, (_, box) -> if (box.isBeyond) notes[i] = taller }
        return Plan(changes, notes, taller)
    }

    /** Moves what limits the drawing together with what is drawn. */
    private fun clip(changes: MutableMap<Any, PageContent.Change>): Boolean {
        val active = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>()).also { it.addAll(pieces) }
        for (clip in pieces.flatMapTo(LinkedHashSet()) { it.clips }) {
            val own = clip.pieces.filter { it in active && (it.kind != PageContent.Kind.TEXT || it.start != null) }
            val all = own.filter { it.kind == PageContent.Kind.TEXT || it.box.isSeen }.map { changes[it] }.distinct()
            if (all.all { it == null }) continue
            val single = all.singleOrNull()
            if (single != null && !single.grows) {
                changes[clip] = single
                // What is cut off here must not come into sight.
                for (p in own) if (p !in changes) changes[p] = single
                continue
            }
            val box = clip.box ?: return false
            val lowest = own.maxOf { p -> changes[p]?.let { c -> (if (p.kind == PageContent.Kind.TEXT) homes[p]?.rect?.y1 ?: p.box.y1 else minOf(p.box.y1, box.y1)) + c.down } ?: 0f }
            if (lowest <= box.y1 + 0.5f) continue
            // A picture that is cut off here would show more of itself.
            if (!clip.isPlain || box.height <= 0f || own.any { it.kind == PageContent.Kind.PICTURE && changes[it] == null && it.box.y1 >= box.y1 - 0.5f }) return false
            changes[clip] = PageContent.Change(lowest - box.y1, box.y0, box.height)
        }
        return true
    }

    /** The lines that texts are printed in. */
    private val homes: Map<PageContent.Piece, TextLine> by lazy {
        java.util.IdentityHashMap<PageContent.Piece, TextLine>().also { all -> for (p in pieces) if (p.kind == PageContent.Kind.TEXT && p.start != null) lineAt(p.start)?.let { all[p] = it } }
    }

    /** The line with a letter at [at]. Where there is none the nearest one is meant, or the one that follows after blanks. */
    private fun lineAt(at: PPoint): TextLine? {
        val beside = lines.filter { at.y in it.rect.y0 - 1f..it.rect.y1 + 1f }
        return beside.firstOrNull { line -> line.letters.any { abs(it.x - at.x) < 0.2f && abs(it.y - at.y) < 0.2f } }
            ?: beside.filter { at.x > it.left - paragraph.size * 3 && at.x < it.right + paragraph.size }.minByOrNull { abs(it.baseline - at.y) + maxOf(0f, it.left - at.x, at.x - it.right) }
            ?: beside.filter { at.x < it.left && abs(it.baseline - at.y) < 0.6f }.minByOrNull { it.left }
    }

    /** How far the letter at [at] moves. */
    fun moves(plan: Plan, at: PPoint): Float {
        val line = lineAt(at) ?: return 0f
        return pieces.firstOrNull { homes[it]?.unit == line.unit }?.let { plan.pieces[it]?.down } ?: 0f
    }

    fun apply(pdf: PDFDocument, plan: Plan) {
        if (plan.isEmpty) return
        content.write(pdf) { plan.pieces[it] }
        val toPdf = Affine.from(page.transform).inverted()
        if (plan.taller > 0f) {
            val end = PRect(bounds.x0, bounds.y0, bounds.x1, bounds.y1 + plan.taller).let { listOf(PPoint(it.x0, it.y0), PPoint(it.x1, it.y1)) }.map(toPdf::apply).let(PRect::bounding)
            for (key in listOf("MediaBox", "CropBox")) page.`object`.getInheritable(key).asRect()?.union(end)?.let { r ->
                page.`object`.put(key, pdf.newArray().also { a -> listOf(r.x0, r.y0, r.x1, r.y1).forEach(a::push) })
            }
        }
        for ((i, down) in plan.notes) {
            val a = annotations[i].first
            val zero = toPdf.apply(PPoint(0f, 0f))
            val step = toPdf.apply(PPoint(0f, down)) - zero
            for (key in POINTS) a.get(key).takeIf { it.isArray }?.let { a.put(key, shifted(pdf, it, step)) }
        }
    }

    private fun shifted(pdf: PDFDocument, points: PDFObject, step: PPoint): PDFObject = pdf.newArray().also { new ->
        for (i in 0 until points.size()) {
            val p = points.get(i)
            if (p.isArray) new.append(shifted(pdf, p, step)) else new.push(p.asFloat() + if (i % 2 == 0) step.x else step.y)
        }
    }

    private companion object {
        /** What stands in this part of the page at its lower edge may be a page number. */
        const val EDGE = 0.09f
        /** Things that are not further apart than this touch each other. */
        const val TOUCH = 1.2f
        /** How much of the gaps stays, in lines of text: as much as possible first. */
        val KEEPS = listOf(2f, 0.8f, 0.3f)
        /** How much longer a page may get, as a share of its height. */
        const val LONGEST = 1f
        const val ROUNDS = 12
        /** With more things than this a page is a drawing. */
        const val MOST = 1500
        val POINTS = listOf("Rect", "QuadPoints", "InkList", "Vertices", "L", "CL")
    }
}
