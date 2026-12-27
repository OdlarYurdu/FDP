package az.odlaryurdu.fdp.table

/** What a formula says, as a tree. */
internal sealed interface Formula {
    class Value(val value: Any?) : Formula
    /** @property signs of the first and last row and column, those that stay where they are */
    class Place(val sheet: String?, val area: Area, val topStays: Boolean, val leftStays: Boolean, val bottomStays: Boolean, val rightStays: Boolean, val isWhole: Boolean) : Formula
    class Name(val name: String) : Formula
    class Join(val sign: String, val a: Formula, val b: Formula) : Formula
    class Sign(val sign: Char, val a: Formula) : Formula
    class Call(val name: String, val given: List<Formula>) : Formula
    class Rows(val rows: List<List<Any?>>) : Formula

    companion object {
        /** @throws IllegalArgumentException when it is none */
        fun of(text: String): Formula = Parser(text).whole()
    }

    private class Parser(private val s: String) {
        private var at = 0
        private var depth = 0

        fun whole(): Formula {
            require(s.length <= 20_000)
            if (s.startsWith("=")) at = 1
            return compare().also { space(); require(at == s.length) }
        }

        private fun space() { while (at < s.length && s[at].isWhitespace()) at++ }
        private fun take(vararg signs: String): String? {
            space()
            return signs.firstOrNull { s.startsWith(it, at) }?.also { at += it.length }
        }

        private inline fun chain(vararg signs: String, next: () -> Formula): Formula {
            var a = next()
            while (true) a = Join(take(*signs) ?: return a, a, next())
        }

        private fun compare(): Formula {
            require(++depth < 100)
            return chain("<>", "<=", ">=", "<", ">", "=") { chain("&") { chain("+", "-") { chain("*", "/") { power() } } } }.also { depth-- }
        }

        private fun power(): Formula {
            var a = signed()
            while (take("^") != null) a = Join("^", a, signed())
            return a
        }

        /** A sign before a number binds more tightly than the power. */
        private fun signed(): Formula {
            take("+", "-", "@")?.let { require(++depth < 100); return Sign(it[0], signed()).also { depth-- } }
            var a = reach()
            while (take("%") != null) a = Sign('%', a)
            return a
        }

        private fun reach(): Formula {
            var a = chain(":") { one() }
            // A blank between two places means what they have in common.
            while (at < s.length && s[at - 1].isWhitespace() && a.isPlace()) {
                if (s.getOrNull(at).let { it == null || !it.isLetter() && it != '$' && it != '\'' && it != '(' }) break
                a = Join(" ", a, chain(":") { one() })
            }
            return a
        }

        private fun Formula.isPlace() = this is Place || this is Name || this is Call || this is Join && sign in " :,"

        private fun one(): Formula {
            space()
            val c = s.getOrNull(at)
            requireNotNull(c)
            return when {
                c == '(' -> {
                    at++
                    var a = compare()
                    while (take(",") != null) a = Join(",", a, compare())
                    require(take(")") != null)
                    a
                }
                c == '"' -> Value(quoted('"'))
                c == '{' -> rows()
                c == '#' -> Value(failure())
                c.isDigit() || c == '.' -> rowsOnly() ?: Value(number())
                else -> named()
            }
        }

        private fun failure(): Failure {
            val f = FAILURES.first { s.startsWith(it, at) }
            at += f.length
            // A cell on a sheet that is gone still has its own name.
            if (f == "#REF!") LOST.matchAt(s, at)?.let { at = it.range.last + 1 }
            return Failure(f)
        }

        private fun quoted(sign: Char): String {
            val out = StringBuilder()
            at++
            while (true) {
                require(at < s.length)
                if (s[at] == sign) { if (s.getOrNull(at + 1) == sign) at++ else break }
                out.append(s[at++])
            }
            at++
            return out.toString()
        }

        private fun number(): Double {
            val m = requireNotNull(NUMBER.matchAt(s, at))
            at = m.range.last + 1
            return m.value.toDouble()
        }

        private fun rows(): Formula {
            at++
            val rows = arrayListOf(ArrayList<Any?>())
            while (true) {
                space()
                val c = requireNotNull(s.getOrNull(at))
                rows.last() += if (c == '"') quoted('"') else if (c == '#') failure() else if (s.startsWith("TRUE", at, true)) { at += 4; true } else if (s.startsWith("FALSE", at, true)) { at += 5; false } else if (c in ",;}") null else { val minus = take("-") != null; if (!minus) take("+"); number().let { if (minus) -it else it } }
                when (take(",", ";", "}")) { "," -> {}; ";" -> rows += ArrayList<Any?>(); "}" -> return Rows(rows); else -> throw IllegalArgumentException() }
            }
        }

        /** Rows alone, like 2:5. */
        private fun rowsOnly(sheet: String? = null): Formula? {
            val m = ROWS.matchAt(s, at) ?: return null
            val a = m.groupValues[2].toInt() - 1
            val b = m.groupValues[4].toInt() - 1
            require(a in 0 until Names.MOST_ROWS && b in 0 until Names.MOST_ROWS)
            at = m.range.last + 1
            return Place(sheet, Area(minOf(a, b), 0, maxOf(a, b), Names.MOST_COLUMNS - 1), m.groupValues[1] != "", true, m.groupValues[3] != "", true, true)
        }

        private fun named(): Formula {
            // A name before an exclamation mark is that of a sheet.
            var sheet: String? = null
            if (s[at] == '\'') {
                sheet = quoted('\'')
                require(s.getOrNull(at) == '!')
                at++
            } else SHEET.matchAt(s, at)?.let { sheet = it.groupValues[1]; at = it.range.last + 1 }
            sheet = sheet?.let { if (it.startsWith("[0]")) it.drop(3) else it }
            if (s.getOrNull(at) == '#') return Value(failure())
            rowsOnly(sheet)?.let { return it }
            COLUMNS.matchAt(s, at)?.let { m ->
                val a = Names.parse(m.groupValues[2] + "1")
                val b = Names.parse(m.groupValues[4] + "1")
                if (a != null && b != null) {
                    at = m.range.last + 1
                    return Place(sheet, Area(0, minOf(a.second, b.second), Names.MOST_ROWS - 1, maxOf(a.second, b.second)), true, m.groupValues[1] != "", true, m.groupValues[3] != "", true)
                }
            }
            CELL.matchAt(s, at)?.let { m ->
                val p = Names.parse(m.groupValues[2] + m.groupValues[4])
                if (p != null) {
                    at = m.range.last + 1
                    val left = m.groupValues[1] != ""
                    val top = m.groupValues[3] != ""
                    val other = if (s.getOrNull(at) == ':') CELL.matchAt(s, at + 1) else null
                    val q = other?.let { Names.parse(it.groupValues[2] + it.groupValues[4]) }
                    if (q == null) return Place(sheet, Area(p.first, p.second, p.first, p.second), top, left, top, left, false)
                    at = other.range.last + 1
                    val right = other.groupValues[1] != ""
                    val bottom = other.groupValues[3] != ""
                    val down = p.first <= q.first
                    val on = p.second <= q.second
                    return Place(sheet, Area(minOf(p.first, q.first), minOf(p.second, q.second), maxOf(p.first, q.first), maxOf(p.second, q.second)), if (down) top else bottom, if (on) left else right, if (down) bottom else top, if (on) right else left, false)
                }
            }
            val name = requireNotNull(NAME.matchAt(s, at)).value
            at += name.length
            if (s.getOrNull(at) == '(') {
                at++
                val given = ArrayList<Formula>()
                if (take(")") == null) while (true) {
                    space()
                    given += if (s.getOrNull(at) == ',' || s.getOrNull(at) == ')') Value(Missing) else compare()
                    if (take(",", ")").also { require(it != null) } == ")") break
                    require(given.size < 300)
                }
                return Call(name.uppercase().removePrefix("_XLFN.").removePrefix("_XLWS."), given)
            }
            return when (name.uppercase()) { "TRUE" -> Value(true); "FALSE" -> Value(false); else -> Name(name) }
        }

        private companion object {
            val FAILURES = listOf("#NULL!", "#DIV/0!", "#VALUE!", "#REF!", "#NAME?", "#NUM!", "#N/A", "#GETTING_DATA", "#SPILL!", "#CALC!")
            val NUMBER = Regex("""(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?""")
            val ROWS = Regex("""(\$?)(\d{1,7}):(\$?)(\d{1,7})(?![\p{L}\d_.])""")
            val COLUMNS = Regex("""(\$?)([A-Za-z]{1,3}):(\$?)([A-Za-z]{1,3})(?![\p{L}\d_.(])""")
            val CELL = Regex("""(\$?)([A-Za-z]{1,3})(\$?)(\d{1,7})(?![\p{L}\d_.(!])""")
            val LOST = Regex("""\$?[A-Za-z]{1,3}\$?\d{1,7}(:\$?[A-Za-z]{1,3}\$?\d{1,7})?""")
            val SHEET = Regex("""([\p{L}\d_.\[\]\-]+)!""")
            val NAME = Regex("""[\p{L}_\\][\p{L}\d_.\\?]*""")
        }
    }

    /** Stands for something that was left out between two commas. */
    object Missing
}
