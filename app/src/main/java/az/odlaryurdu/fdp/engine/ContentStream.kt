package az.odlaryurdu.fdp.engine

/**
 * Finds the place in a page's drawing operators where a piece of text belongs.
 *
 * Order in the file is reading order: selection, search, copy and screen readers follow it. Text
 * added at the end of the page would look right but read as the last thing on it, so replaced text
 * goes back to where the old text was.
 */
internal class ContentStream(private val bytes: ByteArray) {

    /**
     * @property offset where to insert, in bytes
     * @property ctm transform in force there, from local to default user space
     * @property resume text matrix to restore when the place is inside a text object, null outside one
     */
    class Slot(val offset: Int, val ctm: Affine, val resume: Affine?, val clip: PRect?)

    private class State(var ctm: Affine, var leading: Float, var clip: PRect?, var clipUnknown: Boolean) {
        fun copy() = State(ctm, leading, clip, clipUnknown)
    }

    /**
     * The slot right after the text that starts on the same baseline as [anchor], at or before it.
     * With a null [anchor], the slot in front of the first text. All in default user space.
     */
    fun slotAfter(anchor: PPoint?): Slot? {
        var state = State(IDENTITY, 0f, null, false)
        val stack = ArrayDeque<State>()
        val operands = ArrayList<Any?>()
        var lineMatrix = IDENTITY
        var inText = false
        var best: Slot? = null
        var bestDistance = Float.MAX_VALUE
        // The text last drawn is a match, and the slot is wherever the next positioning operator starts.
        var pending = false
        var pendingPath: PRect? = null
        var pathIsRect = true
        var clipNext = false

        fun slot(at: Int) = if (state.clipUnknown) null else Slot(at, state.ctm, if (inText) lineMatrix else null, state.clip)

        val reader = Reader()
        while (true) {
            val start = reader.skipSpace()
            val token = reader.next() ?: break
            if (token !is Operator) {
                operands += token.takeUnless { it === OTHER }
                continue
            }
            fun num(i: Int) = operands.getOrNull(i) as? Float ?: 0f
            val opStart = reader.operandStart.takeIf { operands.isNotEmpty() } ?: start
            if (pending && token.name in MOVES) {
                best = slot(opStart)
                pending = false
            }
            when (token.name) {
                "q" -> stack.addLast(state.copy())
                "Q" -> stack.removeLastOrNull()?.let { state = it }
                "cm" -> state.ctm = Affine(num(0), num(1), num(2), num(3), num(4), num(5)).then(state.ctm)
                "re" -> {
                    val r = listOf(PPoint(num(0), num(1)), PPoint(num(0) + num(2), num(1) + num(3))).map(state.ctm::apply)
                    if (pendingPath != null) pathIsRect = false
                    pendingPath = PRect.of(r[0], r[1])
                }
                "m", "l", "c", "v", "y" -> pathIsRect = false
                "W", "W*" -> clipNext = true
                "n", "f", "F", "f*", "S", "s", "B", "B*", "b", "b*" -> {
                    if (clipNext) {
                        val path = pendingPath
                        val old = state.clip
                        if (!pathIsRect || path == null) state.clipUnknown = true
                        else state.clip = if (old == null) path else PRect(
                            maxOf(old.x0, path.x0), maxOf(old.y0, path.y0), minOf(old.x1, path.x1), minOf(old.y1, path.y1),
                        )
                    }
                    clipNext = false
                    pendingPath = null
                    pathIsRect = true
                }
                "BT" -> {
                    if (anchor == null) return slot(start)
                    inText = true
                    lineMatrix = IDENTITY
                }
                "ET" -> inText = false
                "TL" -> state.leading = num(0)
                "Tm" -> lineMatrix = Affine(num(0), num(1), num(2), num(3), num(4), num(5))
                "Td", "TD" -> {
                    if (token.name == "TD") state.leading = -num(1)
                    lineMatrix = translate(num(0), num(1)).then(lineMatrix)
                }
                "T*", "'", "\"" -> lineMatrix = translate(0f, -state.leading).then(lineMatrix)
            }
            if (anchor != null && token.name in SHOWS) {
                val local = lineMatrix.then(state.ctm)
                val origin = PPoint(local.e, local.f)
                val length = kotlin.math.hypot(local.a, local.b).coerceAtLeast(1e-6f)
                val along = ((anchor.x - origin.x) * local.a + (anchor.y - origin.y) * local.b) / length
                val across = kotlin.math.abs(((anchor.x - origin.x) * local.b - (anchor.y - origin.y) * local.a) / length)
                if (across < BASELINE_TOLERANCE && along > -BASELINE_TOLERANCE && along <= bestDistance + 0.01f) {
                    // An accent can begin a little behind its letter. The letter comes later and is the one that counts.
                    bestDistance = along.coerceAtLeast(0f)
                    pending = true
                } else {
                    // Belongs to something else; a slot found so far stays where it is.
                    pending = false
                }
            }
            operands.clear()
        }
        return best
    }

    private class Operator(val name: String)

    /** Splits the stream into operands and operators. Only numbers matter as operands. */
    private inner class Reader {
        private var pos = 0
        /** Where the operands of the current operator begin. */
        var operandStart = 0
            private set
        private var fresh = true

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
            if (fresh) operandStart = pos
            fresh = false
            when (bytes[pos].toInt().toChar()) {
                '(' -> skipString()
                '<' -> if (peek(1) == '<') skipNested('<', '>') else while (pos < bytes.size && bytes[pos++].toInt() != '>'.code) Unit
                '[' -> skipArray()
                '/' -> { pos++; word() }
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
                    fresh = true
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
            pos++
            while (skipSpace() < bytes.size) {
                if (bytes[pos].toInt() == ']'.code) {
                    pos++
                    return
                }
                next()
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
    }

    private companion object {
        /** Marks an operand whose value does not matter. */
        val OTHER = Any()
        val IDENTITY = Affine(1f, 0f, 0f, 1f, 0f, 0f)
        const val BASELINE_TOLERANCE = 0.75f
        const val DELIMITERS = "()<>[]{}/%"
        val SPACES = setOf(0, 9, 10, 12, 13, 32)
        val SHOWS = setOf("Tj", "TJ", "'", "\"")
        val MOVES = setOf("Tm", "Td", "TD", "T*", "'", "\"", "ET")
        fun translate(x: Float, y: Float) = Affine(1f, 0f, 0f, 1f, x, y)
    }
}
