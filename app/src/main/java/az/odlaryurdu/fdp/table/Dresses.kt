package az.odlaryurdu.fdp.table

/** What Excel calls a table: a head, and rows in stripes. Its files only name the style, of which there are sixty. */
internal class TableDress(private val area: Area, private val head: Int, private val foot: Int, style: String?, private val rows: Boolean, private val columns: Boolean, private val first: Boolean, private val last: Boolean, theme: List<Int>) : Dress {
    override val areas = listOf(area)
    private val number = style.orEmpty().takeLastWhile { it.isDigit() }.toIntOrNull() ?: 0
    private val group = style.orEmpty().removePrefix("TableStyle").dropLastWhile { it.isDigit() }
    /** Seven to a row: the first one grey, then one for each accent. */
    private val base = ((number - 1).mod(7)).let { if (it == 0) null else theme[3 + it] }
    private val main = base ?: 0xFF595959.toInt()
    private val pale = Styles.tinted(main, if (base == null) 0.85f else 0.8f)
    private val line = Styles.tinted(main, 0.4f)
    private val row = (number - 1) / 7

    override fun on(look: Look, cell: Cell?, row: Int, column: Int): Look {
        if (group.isEmpty() || number == 0) return look
        val isHead = row < area.top + head
        val isFoot = row > area.bottom - foot
        val filled = isHead && (group != "Light" || this.row == 1)
        val dark = group == "Dark"
        val stripe = !isHead && !isFoot && (rows && (row - area.top - head) % 2 == 0 || columns && (column - area.left) % 2 == 0)
        val ground = when {
            filled -> if (dark && base == null) Styles.BLACK else main
            dark -> if (stripe) Styles.tinted(main, 0.2f) else Styles.tinted(main, 0.45f)
            isHead || isFoot -> null
            stripe -> if (group == "Medium" && this.row == 1) Styles.tinted(main, 0.6f) else pale
            group == "Medium" && this.row == 1 -> pale
            group == "Medium" && this.row == 3 -> Styles.tinted(main, 0.9f)
            else -> null
        }
        val bold = isHead || isFoot || first && column == area.left || last && column == area.right
        val thin = Edge(1, line)
        val strong = Edge(if (group == "Light") 1 else 2, main)
        return look.copy(
            fill = look.fill ?: ground,
            colour = look.colour ?: if (filled) Styles.WHITE else null,
            bold = look.bold || bold,
            top = look.top ?: if (isFoot && row == area.bottom - foot + 1) strong else if (row == area.top || group == "Medium" && this.row == 0) thin else null,
            bottom = look.bottom ?: if (isHead && !filled) strong else if (row == area.bottom || group == "Medium" && this.row == 0) thin else null,
            left = look.left ?: thin.takeIf { column == area.left && group != "Light" },
            right = look.right ?: thin.takeIf { column == area.right && group != "Light" },
        )
    }
}

/** Conditions of which every cell can be asked alone. */
internal class ConditionDress(override val areas: List<Area>, private val change: Styles.Change, private val holds: (Any?) -> Boolean) : Dress {
    override fun on(look: Look, cell: Cell?, row: Int, column: Int) = if (holds(cell?.value)) change.on(look) else look
}

/** A colour between two or three others, by where a number is among all. */
internal class ScaleDress(override val areas: List<Area>, private val stops: List<Pair<Double, Int>>) : Dress {
    override fun on(look: Look, cell: Cell?, row: Int, column: Int): Look {
        val v = cell?.value as? Double ?: return look
        val after = stops.indexOfFirst { v <= it.first }
        val colour = if (after == 0) stops.first().second else if (after < 0) stops.last().second else {
            val (a, b) = stops[after - 1] to stops[after]
            Styles.mix(b.second, a.second, if (b.first == a.first) 1f else ((v - a.first) / (b.first - a.first)).toFloat())
        }
        return look.copy(fill = colour)
    }
}

/** A bar behind the number that shows how large it is. */
internal class BarDress(override val areas: List<Area>, private val least: Double, private val most: Double, private val colour: Int) : Dress {
    override fun on(look: Look, cell: Cell?, row: Int, column: Int): Look {
        val v = cell?.value as? Double ?: return look
        return look.copy(bar = (if (most > least) ((v - least) / (most - least)).toFloat() else 1f).coerceIn(0f, 1f), barColour = colour)
    }
}
