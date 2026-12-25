package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.engine.OutlineNode

/** Ways to take a document apart. Pages count from zero here and from one for the user. */
object PageParts {
    /** Each becomes a document of its own, so there must be an end. */
    const val MOST = 100

    fun every(size: Int, count: Int): List<IntRange> = if (size < 1) emptyList() else (0 until count step size).map { it..minOf(it + size, count) - 1 }

    /** "1-3, 5, 8-" as the user writes it. Null when it is not understood or a page does not exist. */
    fun parse(text: String, count: Int): List<IntRange>? {
        val parts = text.split(',', ';', '\n').map(String::trim).filter(String::isNotEmpty)
        if (parts.isEmpty()) return null
        return parts.map { part ->
            val m = PART.matchEntire(part) ?: return null
            val from = m.groupValues[1].toIntOrNull() ?: return null
            val to = if (m.groupValues[2].isEmpty()) from else if (m.groupValues[3].isEmpty()) count else m.groupValues[3].toIntOrNull() ?: return null
            if (from < 1 || to > count || from > to) return null
            from - 1..to - 1
        }
    }

    /** One part for every chapter; what is before the first one stands alone. */
    fun chapters(outline: List<OutlineNode>, count: Int): List<IntRange> {
        val starts = outline.filter { it.depth == 0 && it.page in 0 until count }.map { it.page }.distinct().sorted()
        if (starts.isEmpty() || starts == listOf(0)) return emptyList()
        val all = if (starts[0] == 0) starts else listOf(0) + starts
        return all.mapIndexed { i, start -> start..(all.getOrNull(i + 1) ?: count) - 1 }
    }

    /** What the name of a part ends with. */
    fun name(part: IntRange) = if (part.first == part.last) "${part.first + 1}" else "${part.first + 1}-${part.last + 1}"

    private val PART = Regex("""(\d+)(?:\s*([-–—])\s*(\d*))?""")
}
