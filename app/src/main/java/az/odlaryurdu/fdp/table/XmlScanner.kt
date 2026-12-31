package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.KnownProblem
import az.odlaryurdu.fdp.R
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackInputStream

/** The number that is written here. "NaN" and what is beyond all measure are none. */
internal fun String.real(): Double? = toDoubleOrNull()?.takeIf { it.isFinite() }
internal fun String.realFloat(): Float? = toFloatOrNull()?.takeIf { it.isFinite() }

/**
 * Goes through XML piece by piece. It knows no entities but the five of the language itself, so there is nothing a file could
 * have expanded or fetched. Names come without their prefixes.
 * @param knows whether the newer way to write something, by its name, is one that the reader understands
 */
internal class XmlScanner(input: InputStream, private val knows: (String) -> Boolean = { it.startsWith("cx") }) : AutoCloseable {
    enum class Piece { START, END, TEXT, NOTHING }

    private val reader = PushbackInputStream(input, 2).let { i ->
        val a = i.read()
        val b = i.read()
        if (b >= 0) i.unread(b)
        if (a >= 0) i.unread(a)
        InputStreamReader(i, if (a == 0xFF && b == 0xFE || a == 0xFE && b == 0xFF) Charsets.UTF_16 else Charsets.UTF_8)
    }
    private val buffer = CharArray(1 shl 15)
    private var at = 0
    private var end = 0

    var name = ""
        private set
    /** The words between two tags, for [Piece.TEXT]. */
    val text = StringBuilder()
    private val names = arrayOfNulls<String>(1 shl 8)
    private val word = StringBuilder()
    private var keys = Array(16) { "" }
    private var values = Array(16) { "" }
    private var attributes = 0
    private var closes = false
    private var depth = 0

    fun attr(key: String): String? {
        for (i in 0 until attributes) if (keys[i] == key) return values[i]
        return null
    }

    fun flag(key: String): Boolean? = attr(key)?.let { it == "1" || it == "true" || it == "on" }
    fun int(key: String): Int? = attr(key)?.toIntOrNull()
    fun float(key: String): Float? = attr(key)?.realFloat()

    private fun read(): Int {
        if (at == end) {
            at = 0
            end = reader.read(buffer)
            if (end <= 0) {
                end = 0
                return -1
            }
        }
        return buffer[at++].code
    }

    private fun peek(): Int = read().also { if (it >= 0) at-- }

    fun next(): Piece {
        if (closes) {
            closes = false
            depth--
            return Piece.END
        }
        text.clear()
        if (begun) {
            begun = false
            return tag()
        }
        while (true) {
            val c = read()
            if (c < 0) return if (text.isEmpty()) Piece.NOTHING else Piece.TEXT
            if (c == '&'.code) entity(text) else if (c != '<'.code) put(text, c.toChar()) else when (peek()) {
                '!'.code -> special()
                '?'.code -> while (read().let { it >= 0 && it != '>'.code }) Unit
                else -> {
                    if (text.isEmpty()) return tag()
                    begun = true
                    return Piece.TEXT
                }
            }
        }
    }

    /** The sign that opens the next tag has been read already. */
    private var begun = false

    private fun put(to: StringBuilder, c: Char) {
        if (to.length < LONGEST) to.append(c)
    }

    private fun tag(): Piece {
        attributes = 0
        if (peek() == '/'.code) {
            read()
            name = word()
            while (read().let { it >= 0 && it != '>'.code }) Unit
            depth--
            return Piece.END
        }
        name = word()
        if (++depth > DEEPEST) throw IOException("Too deep")
        while (true) {
            val c = peek()
            when {
                c < 0 -> return Piece.START
                c == '>'.code -> { read(); return Piece.START }
                c == '/'.code -> { read(); closes = true }
                c <= 32 || c == '='.code -> read()
                else -> {
                    val key = word()
                    while (peek().let { it in 0..32 || it == '='.code }) read()
                    val quote = read()
                    if (quote != '"'.code && quote != '\''.code) continue
                    word.clear()
                    while (true) {
                        val v = read()
                        if (v < 0 || v == quote) break
                        if (v == '&'.code) entity(word) else put(word, v.toChar())
                    }
                    if (attributes == keys.size) {
                        if (attributes >= 256) continue
                        keys = keys.copyOf(attributes * 2).map { it ?: "" }.toTypedArray()
                        values = values.copyOf(attributes * 2).map { it ?: "" }.toTypedArray()
                    }
                    keys[attributes] = key
                    values[attributes++] = word.toString()
                }
            }
        }
    }

    /** A name without what stands before the colon. The same few come again and again, so they are kept. */
    private fun word(): String {
        word.clear()
        while (true) {
            val c = peek()
            if (c <= 32 || c == '>'.code || c == '/'.code || c == '='.code || c == '"'.code || c == '\''.code) break
            read()
            if (c == ':'.code) word.clear() else put(word, c.toChar())
        }
        // A quotation mark where a name should be would never end.
        if (word.isEmpty() && peek().let { it == '"'.code || it == '\''.code }) read()
        var hash = 0
        for (i in word.indices) hash = hash * 31 + word[i].code
        val slot = hash and 0xFF
        names[slot]?.let { if (it.contentEquals(word)) return it }
        return word.toString().also { names[slot] = it }
    }

    private fun entity(to: StringBuilder) {
        val name = StringBuilder()
        while (name.length < 10) {
            val c = peek()
            if (c < 0 || c == ';'.code || c == '<'.code || c == '&'.code || c <= 32) break
            name.append(read().toChar())
        }
        if (peek() == ';'.code) read()
        when (val n = name.toString()) {
            "amp" -> put(to, '&')
            "lt" -> put(to, '<')
            "gt" -> put(to, '>')
            "quot" -> put(to, '"')
            "apos" -> put(to, '\'')
            else -> {
                val code = if (n.startsWith("#x")) n.drop(2).toIntOrNull(16) else if (n.startsWith("#")) n.drop(1).toIntOrNull() else null
                if (code != null && Character.isValidCodePoint(code) && code > 0) { if (to.length < LONGEST) to.appendCodePoint(code) } else to.append('&').append(n)
            }
        }
    }

    /** What begins with an exclamation mark: a comment, raw text, or the description of a document type, of which nothing is used. */
    private fun special() {
        read()
        val start = StringBuilder()
        while (start.length < 7 && peek().let { it >= 0 && it != '>'.code } && !(start.length == 2 && start.contentEquals("--"))) start.append(read().toChar())
        val s = start.toString()
        if (s == "[CDATA[" || s == "--") {
            val last = if (s == "--") '-' else ']'
            var marks = 0
            while (true) {
                val c = read()
                if (c < 0) return
                if (c == '>'.code && marks >= 2) {
                    if (s != "--") text.setLength((text.length - 2).coerceAtLeast(0))
                    return
                }
                marks = if (c == last.code) marks + 1 else 0
                if (s != "--") put(text, c.toChar())
            }
        }
        var inner = s.count { it == '[' }
        while (true) {
            val c = read()
            if (c < 0) return
            if (c == '['.code) inner++ else if (c == ']'.code) inner-- else if (c == '>'.code && inner <= 0) return
        }
    }

    /** Goes to the tag around everything. */
    fun begin() {
        while (true) if (next().let { it == Piece.START || it == Piece.NOTHING }) return
    }

    /** Calls [each] at every tag that opens within the one that has just been opened, and ends behind it. */
    inline fun inside(each: (String) -> Unit) {
        val outer = depth
        while (true) when (next()) {
            Piece.START -> each(name)
            Piece.END -> if (depth < outer) return
            Piece.NOTHING -> return
            else -> Unit
        }
    }

    /** All words within the tag that has just been opened. */
    fun words(): String {
        val outer = depth
        var all: StringBuilder? = null
        var first = ""
        while (true) when (next()) {
            Piece.TEXT -> if (first.isEmpty()) first = text.toString() else (all ?: StringBuilder(first).also { all = it }).append(text)
            Piece.END -> if (depth < outer) return all?.toString() ?: first
            Piece.NOTHING -> return all?.toString() ?: first
            else -> Unit
        }
    }

    /** All of a small file at once. */
    fun tree(): Node {
        begin()
        return here()
    }

    /** Refuses what ended before all its tags were closed. A half may be all that is left, but it must not pass for the whole. */
    fun finish() { if (depth > 0) throw IOException("The document is cut off") }

    /** The tag that has just been opened with everything in it. */
    fun here(): Node {
        var left = MOST_NODES
        fun node(): Node {
            if (--left < 0) throw KnownProblem(R.string.too_heavy)
            val own = name
            val k = Array(attributes) { keys[it] }
            val v = Array(attributes) { values[it] }
            var children: ArrayList<Node>? = null
            var words = ""
            while (true) when (next()) {
                Piece.START -> node().let { n ->
                    // Of what is written twice, the newer way is only read where it is known.
                    val real = if (n.name != "AlternateContent") listOf(n) else (n.children.firstOrNull { it.name == "Choice" && knows(it["Requires"].orEmpty()) } ?: n.child("Fallback")?.takeIf { it.children.isNotEmpty() } ?: n.child("Choice"))?.children.orEmpty()
                    if (real.isNotEmpty()) (children ?: ArrayList<Node>().also { children = it }) += real
                }
                Piece.TEXT -> words += text
                Piece.END, Piece.NOTHING -> return Node(own, k, v, children.orEmpty(), words)
            }
        }
        return node()
    }

    /** A tag with all that is in it. */
    class Node(val name: String, val keys: Array<String>, val values: Array<String>, val children: List<Node>, val text: String) {
        operator fun get(key: String): String? = keys.indexOf(key).let { if (it < 0) null else values[it] }
        fun int(key: String) = get(key)?.toIntOrNull()
        fun float(key: String) = get(key)?.realFloat()
        fun flag(key: String) = get(key)?.let { it == "1" || it == "true" }

        fun child(name: String): Node? = children.firstOrNull { it.name == name }
        fun all(name: String): List<Node> = children.filter { it.name == name }
        fun at(vararg path: String): Node? = path.fold(this as Node?) { n, name -> n?.child(name) }

        /** The attribute "val" of the tag [name] in this one, which is how charts say most things. */
        fun value(name: String): String? = child(name)?.get("val")

        /** Of a tag that means yes when it says nothing else. */
        fun yes(name: String): Boolean? = child(name)?.let { it.flag("val") ?: true }
        fun find(name: String): Node? = children.firstNotNullOfOrNull { if (it.name == name) it else it.find(name) }
    }

    override fun close() = reader.close()

    private companion object {
        const val LONGEST = 1 shl 20
        const val DEEPEST = 500
        const val MOST_NODES = 1_000_000
    }
}

/** All bytes, or null when there are more than [most]. */
internal fun InputStream.upTo(most: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val some = ByteArray(1 shl 16)
    while (true) {
        val n = read(some)
        if (n < 0) return out.toByteArray()
        out.write(some, 0, n)
        if (out.size() > most) return null
    }
}
