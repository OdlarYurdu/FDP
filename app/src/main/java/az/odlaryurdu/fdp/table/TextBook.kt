package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.KnownProblem
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.text.DelimitedText
import az.odlaryurdu.fdp.text.TextPages
import java.io.File
import java.io.IOException
import java.text.DecimalFormatSymbols
import java.util.Locale

/** A table written as text, one line for each row. */
class TextBook(private val file: File, name: String, val isTabbed: Boolean, private val locale: Locale = Locale.getDefault()) : Book {
    override val tabs = listOf(Book.Tab(name, null))
    override val active = 0

    @Throws(IOException::class)
    override fun load(tab: Int): Sheet {
        if (file.length() > LIMIT) throw KnownProblem(R.string.too_heavy)
        val all = DelimitedText.rows(TextPages.decode(file.readBytes()), if (isTabbed) '\t' else null)
        val columns = (all.maxOfOrNull { it.size } ?: 0).coerceAtMost(Names.MOST_COLUMNS)
        val most = (MOST_CELLS / columns.coerceAtLeast(1)).coerceAtMost(Names.MOST_ROWS)
        val longest = IntArray(columns)
        val rows = all.take(most).mapIndexed { r, cells ->
            for (c in 0 until minOf(cells.size, columns)) longest[c] = maxOf(longest[c], cells[c].lineSequence().first().length)
            val filled = cells.indices.filter { it < columns && cells[it].isNotEmpty() }
            Row(r, filled.toIntArray(), Array(filled.size) { i -> Cell(value(cells[filled[i]]), 0) }, null, false)
        }
        val first = all.firstOrNull().orEmpty()
        val hasHead = all.size > 1 && first.size >= 2 && first.all { it.isNotBlank() && !TextPages.isNumber(it) } && all.drop(1).take(50).any { r -> r.any { TextPages.isNumber(it) || it.isBlank() } || r.size == first.size }
        return Sheet(
            tabs[0].name, rows.mapIndexed { i, r -> if (i == 0 && hasHead) Row(0, r.columns, Array(r.cells.size) { Cell(r.cells[it].value, 1) }, null, false) else r },
            listOf(Look(), Look(bold = true, fill = null, bottom = Edge(1, null))),
            widths = longest.withIndex().associate { (i, n) -> i to (n * 7f + 18).coerceIn(40f, 320f) },
            frozenRows = if (hasHead) 1 else 0, cut = rows.size < all.size,
        )
    }

    /** Numbers are what a program would write as such. "007" and long ones are names of something, and stay as they are. */
    private fun value(text: String): Any {
        val t = text.trim()
        if (t.length !in 1..15 || t.none { it in '0'..'9' }) return text
        if (!NUMBER.matches(t) || t.trimStart('-').let { it.length > 1 && it[0] == '0' && it[1].isDigit() }) return text
        val number = t.replace(',', '.').real() ?: return text
        // Only if it is shown as it was written.
        return if (NumberFormats(locale).general(number).replace(DecimalFormatSymbols.getInstance(locale).decimalSeparator, '.') == t.replace(',', '.')) number else Written(text, number)
    }

    /** A number with its own way of being written, like 2.50. */
    class Written(private val text: String, val number: Double) : CharSequence by text {
        override fun toString() = text
        override fun equals(other: Any?) = other is Written && other.text == text
        override fun hashCode() = text.hashCode()
    }

    private companion object {
        const val LIMIT = 32L * 1024 * 1024
        const val MOST_CELLS = 1_000_000
        val NUMBER = Regex("""-?\d+(?:[.,]\d+)?""")
    }
}
