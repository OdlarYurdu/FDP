package az.odlaryurdu.fdp.text

/** Tables as text: a line for each row, with a sign between the cells. */
object DelimitedText {
    private const val SIGNS = ",;\t|"

    /** @param by the sign between the cells, or null to find out */
    fun rows(text: String, by: Char? = null): List<List<String>> {
        // Excel can be told the sign in the first line.
        val told = Regex("""\A"?sep=(.)"?\n""", RegexOption.IGNORE_CASE).find(text)
        val body = if (told != null) text.substring(told.range.last + 1) else text
        return split(body, told?.groupValues?.get(1)?.single() ?: by ?: signOf(body))
    }

    /** The one that cuts most of the first rows into the same number of cells, more than one. */
    private fun signOf(text: String): Char {
        val start = text.take(20_000)
        return SIGNS.maxBy { sign ->
            val rows = split(start, sign).take(30)
            val usual = rows.groupingBy { it.size }.eachCount().filterKeys { it > 1 }.maxByOrNull { it.value } ?: return@maxBy 0.0
            usual.value.toDouble() / rows.size * 100 + minOf(usual.key, 50) / 100.0
        }
    }

    private fun split(text: String, by: Char): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cell = StringBuilder()
        var i = 0
        fun endCell() {
            row.add(cell.toString())
            cell.clear()
        }
        fun endRow() {
            endCell()
            if (row.size > 1 || row[0].isNotEmpty()) rows.add(row)
            row = ArrayList()
        }
        while (i < text.length) {
            val c = text[i++]
            when {
                c == '"' && cell.isEmpty() -> {
                    // Quoted, up to the next single quotation mark. Without one the sign is only a letter.
                    val end = endOfQuoted(text, i)
                    if (end < 0) cell.append(c) else {
                        cell.append(text.substring(i, end).replace("\"\"", "\""))
                        i = end + 1
                    }
                }
                c == by -> endCell()
                c == '\n' -> endRow()
                else -> cell.append(c)
            }
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }

    /** Looks only so far: a text full of lone signs would be read again and again. */
    private fun endOfQuoted(text: String, from: Int): Int {
        var i = from
        val limit = minOf(text.length, from + 32_768)
        while (i < limit) {
            if (text[i] != '"') i++ else if (i + 1 < text.length && text[i + 1] == '"') i += 2 else return i
        }
        return -1
    }
}
