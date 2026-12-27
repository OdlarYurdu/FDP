package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.table.Pen

/** Draws something whose corner is at [x] and [y]. */
internal fun interface Mark {
    fun draw(pen: Pen, x: Float, y: Float)
}

/** Leads from a place to [to], which is an address or, after a #, a name in the document. */
internal class Way(val left: Float, val top: Float, val right: Float, val bottom: Float, val to: String)

/** A name in the document or, with a [level], a heading at some height. */
internal class Name(val at: Float, val text: String, val level: Int? = null)

/** A line of text or a row of a table, which is always on one page as a whole. */
internal class Strip(val height: Float, val marks: List<Mark>, val notes: List<Footnote> = emptyList(), val ways: List<Way> = emptyList(), val names: List<Name> = emptyList()) {
    /** Gives what fits into some height and the rest, or null when that cannot be. Rows of tables can do it. */
    var divide: ((Float) -> Pair<Strip, Strip>?)? = null
}

internal class Placed(val strip: Strip, val x: Float, var y: Float) {
    fun draw(pen: Pen, dx: Float = 0f, dy: Float = 0f) { for (m in strip.marks) m.draw(pen, x + dx, y + dy) }
}

/** A page with everything on it, in pixels of which 96 make an inch. */
internal class Leaf(val width: Float, val height: Float) {
    val behind = ArrayList<Placed>()
    val main = ArrayList<Placed>()
    val front = ArrayList<Placed>()

    fun draw(pen: Pen) { for (l in listOf(behind, main, front)) for (p in l) p.draw(pen) }

    val ways get() = (behind + main + front).flatMap { p -> p.strip.ways.map { Way(p.x + it.left, p.y + it.top, p.x + it.right, p.y + it.bottom, it.to) } }
    val names get() = main.flatMap { p -> p.strip.names.map { Name(p.y + it.at, it.text, it.level) } }
}
