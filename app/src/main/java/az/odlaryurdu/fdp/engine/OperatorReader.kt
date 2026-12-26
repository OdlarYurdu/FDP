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
            val c = bytes[pos]
            if (c.toInt() == '%'.code) while (pos < bytes.size && bytes[pos].toInt() != 10 && bytes[pos].toInt() != 13) pos++
            else if (isSpace(c)) pos++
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
        while (pos < bytes.size && !isSpace(bytes[pos]) && !isDelimiter(bytes[pos])) pos++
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
            if (isSpace(bytes[pos]) && bytes[pos + 1].toInt() == 'E'.code && bytes[pos + 2].toInt() == 'I'.code &&
                (pos + 3 >= bytes.size || isSpace(bytes[pos + 3]))
            ) {
                pos += 3
                return
            }
            pos++
        }
        pos = bytes.size
    }

    /**
     * What an operator shows.
     * @property items the codes of letters, as bytes, and the numbers between them, just as they are written
     * @property numbers those in front of a string that is not in an array
     */
    class Shown(val items: List<Any>, val numbers: List<String>)

    companion object {
        /** What the operator in [bytes] from [from] until [to] shows, or null when that is not clear. */
        fun shown(bytes: ByteArray, from: Int, to: Int): Shown? {
            val items = ArrayList<Any>()
            val numbers = ArrayList<String>()
            var inArray = false
            var at = from
            fun char(i: Int) = if (i < to) bytes[i].toInt().toChar() else ' '
            while (at < to) {
                val c = char(at)
                when {
                    isSpace(bytes[at]) -> at++
                    c == '%' -> while (at < to && char(at) != '\n' && char(at) != '\r') at++
                    c == '[' -> { inArray = true; at++ }
                    c == ']' -> { inArray = false; at++ }
                    c == '<' -> {
                        val digits = StringBuilder()
                        while (++at < to && char(at) != '>') if (!isSpace(bytes[at])) digits.append(char(at))
                        at++
                        if (digits.length % 2 == 1) digits.append('0')
                        if (digits.any { it.digitToIntOrNull(16) == null }) return null
                        items += ByteArray(digits.length / 2) { digits.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
                    }
                    c == '(' -> {
                        val codes = java.io.ByteArrayOutputStream()
                        var depth = 1
                        at++
                        while (at < to) {
                            val b = bytes[at++].toInt()
                            when (b.toChar()) {
                                '(' -> { depth++; codes.write(b) }
                                ')' -> if (--depth == 0) break else codes.write(b)
                                // However a line ends, it counts as one sign.
                                '\r' -> { if (char(at) == '\n') at++; codes.write(10) }
                                '\\' -> when (val next = char(at++)) {
                                    'n' -> codes.write(10)
                                    'r' -> codes.write(13)
                                    't' -> codes.write(9)
                                    'b' -> codes.write(8)
                                    'f' -> codes.write(12)
                                    '\n' -> Unit
                                    '\r' -> if (char(at) == '\n') at++
                                    in '0'..'7' -> {
                                        var code = next - '0'
                                        repeat(2) { if (char(at) in '0'..'7') code = code * 8 + (char(at++) - '0') }
                                        codes.write(code)
                                    }
                                    else -> codes.write(next.code)
                                }
                                else -> codes.write(b)
                            }
                        }
                        if (depth > 0) return null
                        items += codes.toByteArray()
                    }
                    else -> {
                        val start = at
                        while (at < to && !isSpace(bytes[at]) && char(at) !in "[]()<>/%") at++
                        val word = String(bytes, start, at - start, Charsets.ISO_8859_1)
                        val isNumber = word.isNotEmpty() && word.all { it in "+-.0123456789" } && word.toFloatOrNull() != null
                        if (inArray) items += word.takeIf { isNumber } ?: return null
                        else if (isNumber) numbers += word
                        else return Shown(items, numbers)
                    }
                }
            }
            return null
        }

        /** Marks an operand whose value does not matter. */
        val OTHER = Any()

        // These two are asked about every byte of a page, so they look nothing up.
        fun isSpace(c: Byte) = when (c.toInt()) { 0, 9, 10, 12, 13, 32 -> true; else -> false }
        private fun isDelimiter(c: Byte) = when (c.toInt().toChar()) { '(', ')', '<', '>', '[', ']', '{', '}', '/', '%' -> true; else -> false }
    }
}
