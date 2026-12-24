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
     * @property step how far the next text stands behind the place [resume] leads to, as a number for the operator TJ
     * @property bytes the operators [offset] counts in
     * @property path names of the drawings to go into, from the page on; empty for the page itself
     */
    class Slot(val offset: Int, val ctm: Affine, val resume: Affine?, val clip: PRect?, val bytes: ByteArray, val path: List<String>, val step: Float = 0f)

    /** A drawing within the page. Some programs put whole pages into one. [box] is what can be seen of it. */
    class Form(val bytes: ByteArray, val matrix: Affine, val box: PRect?, val forms: (String) -> Form?, val names: Names = Names())

    /**
     * What the names in the operators mean. Marked parts of a page can be read as another text than the one that is
     * drawn (ActualText).
     * @property replaces whether the marks with this name in the resources do that
     * @property replacesNumber the same for a number in the structure of the document
     * @property codeSize how many bytes a letter has in the font of this name, 0 when that is not clear
     */
    class Names(val replaces: (String) -> Boolean = { false }, val replacesNumber: (Int) -> Boolean = { false }, val codeSize: (String) -> Int = { 0 })

    private class Name(val text: String)

    /** The best slot so far and how far the text before it begins from the anchor. */
    private class Search(val anchor: PPoint?, val area: PRect?, val order: List<PPoint>?) {
        /** The anchor among all letters, and the one after the last that was found. */
        val target = if (order == null || anchor == null) -1 else order.indexOfLast { it.isAt(anchor) }
        var next = 0
        var best: Slot? = null
        var distance = Float.MAX_VALUE
        /** The new text would be cut off where it belongs, so it comes right behind the part of the page that does that. */
        var waits = false
        var drawings = 0
    }

    private class State(
        var ctm: Affine, var leading: Float, var clip: PRect?, var clipUnknown: Boolean,
        var size: Float = 0f, var stretch: Float = 1f, var rise: Float = 0f, var codeSize: Int = 0,
    ) {
        fun copy() = State(ctm, leading, clip, clipUnknown, size, stretch, rise, codeSize)
    }

    /**
     * The slot right after the text that starts on the same baseline as [anchor], at or before it.
     * With a null [anchor], the slot in front of the first text. All in default user space.
     * @param area where the new text will stand; what is painted there before the next text, like the colour
     *   behind marked words, comes before the slot
     * @param order where every letter of the page begins, in the order in which they are drawn. With that the slot is
     *   found for sure; the operators alone do not tell where a text ends.
     * @param forms finds the drawings of the page by name; they are only searched when the text is not in the page itself
     */
    fun slotAfter(anchor: PPoint?, area: PRect? = null, forms: ((String) -> Form?)? = null, names: Names = Names(), order: List<PPoint>? = null): Slot? {
        fun search(forms: ((String) -> Form?)?, order: List<PPoint>?): Slot? {
            val search = Search(anchor, area, order)
            if (order != null && search.target < 0) return null
            scan(search, State(IDENTITY, 0f, null, false), forms, emptyList(), names, false)
            return search.best
        }
        return order?.let { search(null, it) ?: forms?.let { f -> search(f, it) } } ?: search(null, null) ?: forms?.let { search(it, null) }
    }

    /** @param replaced whether all of this is read as another text */
    private fun scan(search: Search, start: State, forms: ((String) -> Form?)?, path: List<String>, names: Names, replaced: Boolean) {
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
        // Marked parts that are open, and whether each is read as another text. What is put into such a part is never
        // read, so the slot is in front of it, or behind it when it has the anchor in it.
        val marked = ArrayDeque<Boolean>()
        var hidden = if (replaced) 1 else 0
        var front: Slot? = null

        fun paint(x: Float, y: Float) {
            val p = state.ctm.apply(PPoint(x, y))
            painted = painted?.let { PRect(minOf(it.x0, p.x), minOf(it.y0, p.y), maxOf(it.x1, p.x), maxOf(it.y1, p.y)) } ?: PRect(p.x, p.y, p.x, p.y)
        }

        fun slot(at: Int, step: Float = 0f) = if (state.clipUnknown) null else Slot(at, state.ctm, if (inText) lineMatrix else null, state.clip, bytes, path, step)

        fun settle(at: Slot?) {
            search.best = at?.takeIf { it.clip == null || area == null || it.clip.inset(-1f).let { c -> c.contains(PPoint(area.x0, area.y0)) && c.contains(PPoint(area.x1, area.y1)) } }
            search.waits = search.best == null
            fresh = search.best != null
            pending = false
        }

        // Whether the place of the next text is told, and does not depend on how long the last one is.
        var moved = true
        // The letter after the last text, when its place among all letters is known.
        var end = -1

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
            if (pending && token.name in MOVES && (hidden == 0 || front != null)) {
                settle(if (hidden == 0) slot(opStart) else front)
            }
            when (token.name) {
                "BMC", "BDC" -> {
                    val name = (operands.lastOrNull() as? Name)?.text
                    val isReplaced = token.name == "BDC" && if (name != null) names.replaces(name) else String(bytes, opStart, reader.at - opStart, Charsets.ISO_8859_1).let { "/ActualText" in it || MCID.find(it)?.let { m -> names.replacesNumber(m.groupValues[1].toInt()) } == true }
                    if (isReplaced && hidden == 0) front = slot(opStart)
                    if (isReplaced) hidden++
                    marked.addLast(isReplaced)
                }
                "EMC" -> if (marked.removeLastOrNull() == true) hidden--
                "q" -> stack.addLast(state.copy())
                "Q" -> {
                    stack.removeLastOrNull()?.let { state = it }
                    if (search.waits && !inText && hidden == 0) settle(slot(reader.at))
                }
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
                    if (fresh && !inText && hidden == 0 && token.name in FILLS && area != null && painted?.intersects(area) == true) slot(reader.at)?.let { search.best = it }
                    painted = null
                }
                "BT" -> {
                    if (anchor == null) {
                        search.best = if (hidden == 0) slot(start) else front
                        return
                    }
                    inText = true
                    moved = true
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
                        ContentStream(form.bytes).scan(search, within, form.forms, path + name!!, form.names, hidden > 0)
                        if (anchor == null && search.best != null) return
                        if (search.waits && hidden == 0) settle(slot(reader.at))
                    }
                }
                "TL" -> state.leading = num(0)
                "Tf" -> {
                    state.size = num(1)
                    state.codeSize = if (search.order == null) 0 else names.codeSize((operands.firstOrNull() as? Name)?.text.orEmpty())
                }
                "Tz" -> state.stretch = num(0) / 100
                "Ts" -> state.rise = num(0)
                "Tm" -> lineMatrix = Affine(num(0), num(1), num(2), num(3), num(4), num(5))
                "Td", "TD" -> {
                    if (token.name == "TD") state.leading = -num(1)
                    lineMatrix = translate(num(0), num(1)).then(lineMatrix)
                }
                "T*", "'", "\"" -> lineMatrix = translate(0f, -state.leading).then(lineMatrix)
            }
            if (token.name in MOVES) moved = true
            if (anchor != null && token.name in SHOWS) {
                fresh = false
                val shown = Shown(bytes, opStart, reader.at)
                val local = lineMatrix.then(state.ctm)
                // From the beginning of the line to that of the text, in the units of the font.
                val lead = -shown.lead / 1000 * state.size * state.stretch
                val wasMoved = moved
                moved = false
                if (search.order != null && shown.bytes == 0) {
                    operands.clear()
                    continue
                }
                if (search.order != null && !wasMoved) {
                    // This text goes on where the last one ended.
                    if (pending && hidden == 0 && end == search.target + 1 && end < search.order.size && state.size * state.stretch != 0f) {
                        val from = local.inverted().apply(search.order[end])
                        settle(slot(opStart, -(from.x - lead) * 1000 / (state.size * state.stretch)))
                    } else if (pending && end >= 0 && split(search, shown, end, opStart, reader.at, token.name, local, state)?.let { (cut, at, step) ->
                            hidden == 0 && !state.clipUnknown && run { settle(Slot(at, state.ctm, lineMatrix, state.clip, cut, path, step)); true }
                        } == true) Unit
                    end = if (end >= 0 && state.codeSize > 0) end + shown.bytes / state.codeSize else -1
                    operands.clear()
                    continue
                }
                if (search.order != null) {
                    val begin = local.apply(PPoint(lead, state.rise))
                    val at = (search.next until search.order.size).firstOrNull { search.order[it].isAt(begin) }
                    end = if (at != null && state.codeSize > 0) at + shown.bytes / state.codeSize else -1
                    if (at != null) {
                        search.next = at + 1
                        if (at > search.target) {
                            if (hidden == 0 || front != null) pending = false
                            operands.clear()
                            continue
                        }
                        // The text before this one ended before the anchor.
                        search.distance = Float.MAX_VALUE
                    }
                }
                val origin = PPoint(local.e, local.f)
                val length = kotlin.math.hypot(local.a, local.b).coerceAtLeast(1e-6f)
                val along = ((anchor.x - origin.x) * local.a + (anchor.y - origin.y) * local.b) / length
                val across = kotlin.math.abs(((anchor.x - origin.x) * local.b - (anchor.y - origin.y) * local.a) / length)
                if (across < BASELINE_TOLERANCE && along > -BASELINE_TOLERANCE && along <= search.distance + 0.01f) {
                    // An accent can begin a little behind its letter. The letter comes later and is the one that counts.
                    search.distance = along.coerceAtLeast(0f)
                    search.waits = false
                    pending = true
                    front = null
                    if (search.order != null && hidden == 0 && !state.clipUnknown && end >= 0) {
                        split(search, shown, search.next - 1, opStart, reader.at, token.name, local, state)?.let { (cut, at, step) -> settle(Slot(at, state.ctm, lineMatrix, state.clip, cut, path, step)) }
                    }
                } else if (hidden == 0 || front != null) {
                    // Belongs to something else; a slot found so far stays where it is.
                    pending = false
                }
            }
            operands.clear()
        }
    }

    /**
     * When the anchor is in the middle of a text, that text becomes two, with the slot between them.
     * @param first the place of its first letter among all letters
     * @return the operators, where the slot is in them, and how far the second text stands behind the beginning of its line
     */
    private fun split(search: Search, shown: Shown, first: Int, from: Int, to: Int, operator: String, local: Affine, state: State): Triple<ByteArray, Int, Float>? {
        val order = search.order ?: return null
        val codes = search.target + 1 - first
        val unit = state.size * state.stretch
        if (state.codeSize == 0 || unit == 0f || codes <= 0 || codes >= shown.bytes / state.codeSize || search.target + 1 >= order.size) return null
        if (operator != "TJ" && operator != "Tj") return null
        val cut = shown.cut(codes * state.codeSize) ?: return null
        val text = String(bytes, from, to - from, Charsets.ISO_8859_1).trimEnd().dropLast(2)
        val array = if (operator == "Tj") "[$text]" else text
        val at = cut.at - from + if (operator == "Tj") 1 else 0
        val front = array.substring(0, at) + cut.close + "]TJ "
        val back = "[" + cut.open + array.substring(at) + "TJ"
        val rest = back.toByteArray(Charsets.ISO_8859_1)
        val next = local.inverted().apply(order[search.target + 1])
        val lead = -Shown(rest, 0, rest.size).lead / 1000 * unit
        return Triple(bytes.copyOfRange(0, from) + front.toByteArray(Charsets.ISO_8859_1) + rest + bytes.copyOfRange(to, bytes.size), from + front.length, -(next.x - lead) * 1000 / unit)
    }

    private class Operator(val name: String)

    /** A place in the operands of text, and what ends the string there and begins it again. */
    private class Cut(val at: Int, val close: String, val open: String)

    /** The operands of an operator that shows text: how many [bytes] of text, and the number in front of the first. */
    private class Shown(private val stream: ByteArray, private val from: Int, private val to: Int) {
        var bytes = 0
            private set
        var lead = 0f
            private set

        init { read(-1) }

        /** The place behind so many [bytes] of text. */
        fun cut(after: Int): Cut? {
            bytes = 0
            return read(after)
        }

        private fun read(until: Int): Cut? {
            var at = from
            var number = StringBuilder()
            fun endNumber() {
                if (bytes == 0) lead += number.toString().toFloatOrNull() ?: 0f
                number = StringBuilder()
            }
            var inArray = false
            while (at < to) {
                val c = stream[at++].toInt().toChar()
                if (c == '[') inArray = true
                if (inArray && (c.isDigit() || c in "+-.")) { number.append(c); continue }
                endNumber()
                if (c == '(') {
                    var depth = 1
                    while (at < to && depth > 0) {
                        if (bytes == until) return if (stream[at].toInt().toChar() == ')' && depth == 1) Cut(at + 1, "", "") else Cut(at, ")".repeat(depth), "(".repeat(depth)).takeIf { depth == 1 }
                        when (stream[at++].toInt().toChar()) {
                            '\\' -> {
                                val next = stream[at++].toInt().toChar()
                                if (next in '0'..'7') repeat(2) { if (at < to && stream[at].toInt().toChar() in '0'..'7') at++ }
                                if (next == '\r' && at < to && stream[at].toInt() == 10) at++
                                if (next != '\n' && next != '\r') bytes++
                            }
                            '(' -> { depth++; bytes++ }
                            ')' -> if (--depth > 0) bytes++
                            else -> bytes++
                        }
                    }
                } else if (c == '<') {
                    var digits = 0
                    while (at < to && stream[at].toInt().toChar() != '>') {
                        if (digits % 2 == 0 && bytes + digits / 2 == until) return Cut(at, ">", "<")
                        if (stream[at++].toInt() !in SPACES) digits++
                    }
                    at++
                    bytes += (digits + 1) / 2
                    if (bytes == until) return Cut(at, "", "")
                }
            }
            return null
        }
    }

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
        const val MOST_DRAWINGS = 400
        const val BASELINE_TOLERANCE = 0.75f
        val MCID = Regex("""/MCID\s+(\d{1,8})""")
        fun PPoint.isAt(o: PPoint) = kotlin.math.abs(x - o.x) < 0.1f && kotlin.math.abs(y - o.y) < 0.1f
        const val DELIMITERS = "()<>[]{}/%"
        val SPACES = setOf(0, 9, 10, 12, 13, 32)
        val SHOWS = setOf("Tj", "TJ", "'", "\"")
        val FILLS = setOf("f", "F", "f*", "B", "B*", "b", "b*")
        val MOVES = setOf("Tm", "Td", "TD", "T*", "'", "\"", "ET")
        fun translate(x: Float, y: Float) = Affine(1f, 0f, 0f, 1f, x, y)
    }
}
