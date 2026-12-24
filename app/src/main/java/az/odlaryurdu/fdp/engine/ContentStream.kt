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
     * @property bytes the operators [offset] counts in
     * @property path names of the drawings to go into, from the page on; empty for the page itself
     */
    class Slot(val offset: Int, val ctm: Affine, val resume: Affine?, val clip: PRect?, val bytes: ByteArray, val path: List<String>)

    /** A drawing within the page. Some programs put whole pages into one. [box] is what can be seen of it. */
    class Form(val bytes: ByteArray, val matrix: Affine, val box: PRect?, val forms: (String) -> Form?)

    private class Name(val text: String)

    /** The best slot so far and how far the text before it begins from the anchor. */
    private class Search(val anchor: PPoint?, val area: PRect?) {
        var best: Slot? = null
        var distance = Float.MAX_VALUE
        var drawings = 0
    }

    private class State(var ctm: Affine, var leading: Float, var clip: PRect?, var clipUnknown: Boolean) {
        fun copy() = State(ctm, leading, clip, clipUnknown)
    }

    /**
     * The slot right after the text that starts on the same baseline as [anchor], at or before it.
     * With a null [anchor], the slot in front of the first text. All in default user space.
     * @param area where the new text will stand; what is painted there before the next text, like the colour
     *   behind marked words, comes before the slot
     * @param forms finds the drawings of the page by name; they are only searched when the text is not in the page itself
     */
    fun slotAfter(anchor: PPoint?, area: PRect? = null, forms: ((String) -> Form?)? = null): Slot? {
        fun search(forms: ((String) -> Form?)?) = Search(anchor, area).also { scan(it, State(IDENTITY, 0f, null, false), forms, emptyList()) }.best
        return search(null) ?: forms?.let(::search)
    }

    private fun scan(search: Search, start: State, forms: ((String) -> Form?)?, path: List<String>) {
        val anchor = search.anchor
        val area = search.area
        var state = start
        val stack = ArrayDeque<State>()
        val operands = ArrayList<Any?>()
        var lineMatrix = IDENTITY
        var inText = false
        // The text last drawn is a match, and the slot is wherever the next positioning operator starts.
        var pending = false
        // No other text has come since the slot was found.
        var fresh = false
        var painted: PRect? = null
        var pendingPath: PRect? = null
        var pathIsRect = true
        var clipNext = false

        fun paint(x: Float, y: Float) {
            val p = state.ctm.apply(PPoint(x, y))
            painted = painted?.let { PRect(minOf(it.x0, p.x), minOf(it.y0, p.y), maxOf(it.x1, p.x), maxOf(it.y1, p.y)) } ?: PRect(p.x, p.y, p.x, p.y)
        }

        fun slot(at: Int) = if (state.clipUnknown) null else Slot(at, state.ctm, if (inText) lineMatrix else null, state.clip, bytes, path)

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
                search.best = slot(opStart)
                fresh = search.best != null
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
                    for (x in listOf(num(0), num(0) + num(2))) for (y in listOf(num(1), num(1) + num(3))) paint(x, y)
                }
                "m", "l", "c", "v", "y" -> {
                    pathIsRect = false
                    for (i in 0 until operands.size - 1 step 2) paint(num(i), num(i + 1))
                }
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
                    if (fresh && !inText && token.name in FILLS && area != null && painted?.intersects(area) == true) slot(reader.at)?.let { search.best = it }
                    painted = null
                }
                "BT" -> {
                    if (anchor == null) {
                        search.best = slot(start)
                        return
                    }
                    inText = true
                    lineMatrix = IDENTITY
                }
                "ET" -> inText = false
                "Do" -> {
                    val name = (operands.lastOrNull() as? Name)?.text
                    val form = if (forms == null || name == null || path.size >= DEEPEST || search.drawings >= MOST_DRAWINGS) null else forms(name)
                    if (form != null) {
                        search.drawings++
                        val within = state.copy()
                        within.ctm = form.matrix.then(state.ctm)
                        form.box?.let { b ->
                            val seen = PRect.bounding(listOf(PPoint(b.x0, b.y0), PPoint(b.x1, b.y0), PPoint(b.x0, b.y1), PPoint(b.x1, b.y1)).map(within.ctm::apply))
                            within.clip = state.clip?.let { PRect(maxOf(it.x0, seen.x0), maxOf(it.y0, seen.y0), minOf(it.x1, seen.x1), minOf(it.y1, seen.y1)) } ?: seen
                        }
                        fresh = false
                        ContentStream(form.bytes).scan(search, within, form.forms, path + name!!)
                        if (anchor == null && search.best != null) return
                    }
                }
                "TL" -> state.leading = num(0)
                "Tm" -> lineMatrix = Affine(num(0), num(1), num(2), num(3), num(4), num(5))
                "Td", "TD" -> {
                    if (token.name == "TD") state.leading = -num(1)
                    lineMatrix = translate(num(0), num(1)).then(lineMatrix)
                }
                "T*", "'", "\"" -> lineMatrix = translate(0f, -state.leading).then(lineMatrix)
            }
            if (anchor != null && token.name in SHOWS) {
                fresh = false
                val local = lineMatrix.then(state.ctm)
                val origin = PPoint(local.e, local.f)
                val length = kotlin.math.hypot(local.a, local.b).coerceAtLeast(1e-6f)
                val along = ((anchor.x - origin.x) * local.a + (anchor.y - origin.y) * local.b) / length
                val across = kotlin.math.abs(((anchor.x - origin.x) * local.b - (anchor.y - origin.y) * local.a) / length)
                if (across < BASELINE_TOLERANCE && along > -BASELINE_TOLERANCE && along <= search.distance + 0.01f) {
                    // An accent can begin a little behind its letter. The letter comes later and is the one that counts.
                    search.distance = along.coerceAtLeast(0f)
                    pending = true
                } else {
                    // Belongs to something else; a slot found so far stays where it is.
                    pending = false
                }
            }
            operands.clear()
        }
    }

    private class Operator(val name: String)

    /** Splits the stream into operands and operators. Only numbers matter as operands. */
    private inner class Reader {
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
        const val DEEPEST = 4
        const val MOST_DRAWINGS = 60
        const val BASELINE_TOLERANCE = 0.75f
        const val DELIMITERS = "()<>[]{}/%"
        val SPACES = setOf(0, 9, 10, 12, 13, 32)
        val SHOWS = setOf("Tj", "TJ", "'", "\"")
        val FILLS = setOf("f", "F", "f*", "B", "B*", "b", "b*")
        val MOVES = setOf("Tm", "Td", "TD", "T*", "'", "\"", "ET")
        fun translate(x: Float, y: Float) = Affine(1f, 0f, 0f, 1f, x, y)
    }
}
