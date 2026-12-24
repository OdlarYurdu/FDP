package az.odlaryurdu.fdp.engine

/** Splits the stream into operands and operators. Only numbers matter as operands. */
internal class OperatorReader(private val bytes: ByteArray) {

    class Name(val text: String)
    class Operator(val name: String)

    private var pos = 0
    /** Behind the last operator. */
    val at get() = pos
    /** Where the operands of the current operator begin. */
    var operandStart = 0
        private set
    private var atStart = true

    fun skipSpace(): Int {
        while (pos < bytes.size) {
            val c = bytes[pos].toInt()
            if (c == '%'.code) while (pos < bytes.size && bytes[pos].toInt() != 10 && bytes[pos].toInt() != 13) pos++
            else if (c in SPACES) pos++
            else break
        }
        return pos
    }

    fun next(): Any? {
        if (pos >= bytes.size) return null
        if (atStart) operandStart = pos
        atStart = false
        when (bytes[pos].toInt().toChar()) {
            '(' -> skipString()
            '<' -> if (peek(1) == '<') skipNested('<', '>') else while (pos < bytes.size && bytes[pos++].toInt() != '>'.code) Unit
            '[' -> skipArray()
            '/' -> {
                pos++
                return Name(word())
            }
            else -> {
                val from = pos
                val w = word()
                if (w.isEmpty()) {
                    pos = from + 1
                    return OTHER
                }
                w.toFloatOrNull()?.let { return it }
                if (w == "true" || w == "false" || w == "null") return OTHER
                if (w == "ID") skipInlineImage()
                atStart = true
                return Operator(w)
            }
        }
        return OTHER
    }

    private fun peek(d: Int) = bytes.getOrNull(pos + d)?.toInt()?.toChar()

    private fun word(): String {
        val from = pos
        while (pos < bytes.size && bytes[pos].toInt() !in SPACES && bytes[pos].toInt().toChar() !in DELIMITERS) pos++
        return String(bytes, from, pos - from, Charsets.ISO_8859_1)
    }

    private fun skipString() {
        var depth = 0
        while (pos < bytes.size) {
            when (bytes[pos++].toInt().toChar()) {
                '\\' -> pos++
                '(' -> depth++
                ')' -> if (--depth == 0) return
            }
        }
    }

    private fun skipArray() {
        var depth = 0
        while (skipSpace() < bytes.size) {
            when (bytes[pos].toInt().toChar()) {
                '[' -> { depth++; pos++ }
                ']' -> { pos++; if (--depth == 0) return }
                else -> next()
            }
        }
    }

    private fun skipNested(open: Char, close: Char) {
        var depth = 0
        while (pos < bytes.size) {
            val c = bytes[pos].toInt().toChar()
            when {
                c == '(' -> { skipString(); continue }
                c == open && peek(1) == open -> { depth++; pos++ }
                c == close && peek(1) == close -> { depth--; pos++ }
            }
            pos++
            if (depth == 0) return
        }
    }

    private fun skipInlineImage() {
        while (pos + 2 < bytes.size) {
            if (bytes[pos].toInt() in SPACES && bytes[pos + 1].toInt() == 'E'.code && bytes[pos + 2].toInt() == 'I'.code &&
                (pos + 3 >= bytes.size || bytes[pos + 3].toInt() in SPACES)
            ) {
                pos += 3
                return
            }
            pos++
        }
        pos = bytes.size
    }

    companion object {
        /** Marks an operand whose value does not matter. */
        val OTHER = Any()
        val SPACES = setOf(0, 9, 10, 12, 13, 32)
        private const val DELIMITERS = "()<>[]{}/%"
    }
}
