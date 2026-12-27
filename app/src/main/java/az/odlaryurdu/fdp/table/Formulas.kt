package az.odlaryurdu.fdp.table

/** What can be said about a formula without computing it. */
object Formulas {
    private val PLACE = Regex("""(?<![\p{L}\d_.\$])(\$?)([A-Za-z]{1,3})(\$?)(\d{1,7})(?![\p{L}\d_(.!])""")

    /** The formula as it reads some cells further down and to the right. Places marked with a dollar sign stay. */
    fun moved(formula: String, down: Int, right: Int): String {
        if (down == 0 && right == 0) return formula
        val out = StringBuilder()
        var from = 0
        // Words in quotation marks and names of sheets are no places.
        for (quoted in Regex("\"[^\"]*\"|'[^']*'").findAll(formula)) {
            out.append(move(formula.substring(from, quoted.range.first), down, right)).append(quoted.value)
            from = quoted.range.last + 1
        }
        return out.append(move(formula.substring(from), down, right)).toString()
    }

    private fun move(text: String, down: Int, right: Int) = PLACE.replace(text) { m ->
        val (fixedColumn, column, fixedRow, row) = m.destructured
        val at = Names.parse(column + row) ?: return@replace m.value
        val c = if (fixedColumn.isEmpty()) at.second + right else at.second
        val r = if (fixedRow.isEmpty()) at.first + down else at.first
        if (c < 0 || r < 0) "#REF!" else fixedColumn + Names.column(c) + fixedRow + (r + 1)
    }
}
