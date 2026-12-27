package az.odlaryurdu.fdp.text

import az.odlaryurdu.fdp.text.TextPages.escape

/** Markdown as most people write it: that of CommonMark with the tables, crossed out words and tasks of GitHub. */
object Markdown {
    private val FENCE = Regex("""^ {0,3}(`{3,}|~{3,})([^`]*)$""")
    private val HEADING = Regex("""^ {0,3}(#{1,6})(?:[ \t]+(.*))?$""")
    private val UNDERLINE = Regex("""^ {0,3}(=+|-+)[ \t]*$""")
    private val ITEM = Regex("""^( {0,3})([-*+]|\d{1,9}[.)])( +|\t|$)""")
    private val QUOTE = Regex("""^ {0,3}> ?""")
    private val PLACE = Regex("""^ {0,3}\[([^\]\[]{1,200})\]:[ \t]*<?([^\s>]+)>?(?:[ \t]+["'(].*["')])?[ \t]*$""")
    private val TASK = Regex("""^\[([ xX])\] +""")
    private const val DEEPEST = 16

    fun html(text: String): String {
        // These two signs stand for finished pieces below.
        val lines = text.replace(OPEN, ' ').replace(CLOSE, ' ').split('\n').map(::spaced)
        val places = HashMap<String, String>()
        val rest = ArrayList<String>()
        var fence: String? = null
        for (line in lines) {
            val mark = FENCE.find(line)?.groupValues?.get(1)
            if (fence == null) fence = mark else if (mark != null && mark.startsWith(fence)) fence = null
            val place = if (fence == null) PLACE.find(line) else null
            if (place != null) places.putIfAbsent(place.groupValues[1].lowercase(), place.groupValues[2]) else rest += line
        }
        return Writer(places).run {
            val begin = head(rest)
            blocks(rest.subList(begin, rest.size), 0, false)
            out.toString()
        }
    }

    /** With spaces for the tabs at the beginning. */
    private fun spaced(line: String): String {
        if ('\t' !in line) return line
        val n = line.indexOfFirst { it != ' ' && it != '\t' }.let { if (it < 0) line.length else it }
        return buildString {
            for (i in 0 until n) if (line[i] == '\t') repeat(4 - length % 4) { append(' ') } else append(' ')
            append(line, n, line.length)
        }
    }

    private fun indent(line: String) = line.indexOfFirst { it != ' ' }.let { if (it < 0) line.length else it }

    /** Three or more of the same sign and nothing else. Without a pattern, for which a long line may be too much. */
    private fun isRule(line: String): Boolean {
        val sign = line.getOrNull(indent(line).also { if (it > 3) return false }) ?: return false
        return sign in "*-_" && line.all { it == sign || it == ' ' || it == '\t' } && line.count { it == sign } >= 3
    }

    /** The line between the head of a table and its rows. */
    private fun isUnderHead(line: String): Boolean {
        if (indent(line) > 3 || '-' !in line || line.any { it !in "|:- \t" }) return false
        return line.trim().removePrefix("|").removeSuffix("|").split('|').all { c -> c.trim().removePrefix(":").removeSuffix(":").let { it.isNotEmpty() && it.all { d -> d == '-' } } }
    }

    /** Whether a paragraph ends before this line. */
    private fun begins(line: String) = HEADING.matches(line) || isRule(line) || QUOTE.containsMatchIn(line) || FENCE.matches(line) ||
        ITEM.find(line)?.let { it.groupValues[2].let { m -> !m[0].isDigit() || m.length == 2 && m[0] == '1' } && it.range.last + 1 < line.length } == true

    private class Writer(private val places: Map<String, String>) {
        val out = StringBuilder()
        private val end = System.nanoTime() + 10_000_000_000

        /** The properties that some programs write before the text. Returns where the text begins. */
        fun head(lines: List<String>): Int {
            if (lines.firstOrNull()?.trimEnd() != "---") return 0
            val end = (1 until minOf(lines.size, 100)).firstOrNull { lines[it].trimEnd().let { l -> l == "---" || l == "..." } } ?: return 0
            if (end == 1 || lines.subList(1, end).none { Regex("""^[\w-]+:""").containsMatchIn(it) }) return 0
            code(lines.subList(1, end))
            return end + 1
        }

        private fun code(lines: List<String>) {
            out.append("<pre><code>")
            for (l in lines) out.append(escape(l)).append('\n')
            out.append("</code></pre>")
        }

        /** @param tight whether paragraphs are only lines, as in a list without empty lines */
        fun blocks(lines: List<String>, depth: Int, tight: Boolean) {
            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                val fence = FENCE.find(line)
                val heading = HEADING.find(line)
                val item = ITEM.find(line)
                when {
                    line.isBlank() -> i++
                    indent(line) >= 4 -> {
                        val from = i
                        while (i < lines.size && (lines[i].isBlank() || indent(lines[i]) >= 4)) i++
                        code(lines.subList(from, i).dropLastWhile { it.isBlank() }.map { it.drop(4) })
                    }
                    fence != null -> {
                        val mark = fence.groupValues[1]
                        val own = indent(line)
                        val from = ++i
                        while (i < lines.size && !(FENCE.find(lines[i])?.let { it.groupValues[1].startsWith(mark) && it.groupValues[2].isBlank() } ?: false)) i++
                        code(lines.subList(from, i).map { it.drop(minOf(own, indent(it))) })
                        i++
                    }
                    heading != null -> {
                        val level = heading.groupValues[1].length
                        out.append("<h$level>").append(inline(withoutEnd(heading.groupValues[2].trim()))).append("</h$level>")
                        i++
                    }
                    isRule(line) -> {
                        out.append("<hr>")
                        i++
                    }
                    QUOTE.containsMatchIn(line) && depth < DEEPEST -> {
                        val inner = ArrayList<String>()
                        while (i < lines.size && (QUOTE.containsMatchIn(lines[i]) || lines[i].isNotBlank() && inner.last().isNotBlank() && !begins(lines[i]))) inner += lines[i++].replaceFirst(QUOTE, "")
                        out.append("<blockquote>")
                        blocks(inner, depth + 1, false)
                        out.append("</blockquote>")
                    }
                    item != null && depth < DEEPEST -> i = list(lines, i, depth)
                    '|' in line && i + 1 < lines.size && isUnderHead(lines[i + 1]) && cells(line).size == cells(lines[i + 1]).size -> i = table(lines, i)
                    else -> i = paragraph(lines, i, tight)
                }
            }
        }

        /** A heading may be closed by the signs that open it. */
        private fun withoutEnd(heading: String) = heading.trimEnd('#').let { if (it.isEmpty() || it.last().isWhitespace()) it.trimEnd() else heading }

        private fun paragraph(lines: List<String>, from: Int, tight: Boolean): Int {
            var i = from + 1
            while (i < lines.size && lines[i].isNotBlank() && !UNDERLINE.matches(lines[i]) && !begins(lines[i])) i++
            val text = inline(lines.subList(from, i).joinToString("\n") { it.trimStart() }.trimEnd())
            val under = lines.getOrNull(i)?.let { UNDERLINE.find(it) }?.groupValues?.get(1)
            when {
                under != null -> (if (under[0] == '=') 1 else 2).let { out.append("<h$it>").append(text).append("</h$it>") }
                tight -> out.append(text).append('\n')
                else -> out.append("<p>").append(text).append("</p>")
            }
            return if (under != null) i + 1 else i
        }

        private fun list(lines: List<String>, from: Int, depth: Int): Int {
            fun kind(marker: String) = marker.last()
            val first = ITEM.find(lines[from])!!.groupValues[2]
            val items = ArrayList<List<String>>()
            var loose = false
            var i = from
            while (i < lines.size) {
                val m = ITEM.find(lines[i]) ?: break
                if (kind(m.groupValues[2]) != kind(first) || isRule(lines[i])) break
                val gap = m.groupValues[3].length
                // More than four spaces are code in the item.
                val width = m.groupValues[1].length + m.groupValues[2].length + if (gap in 1..4) gap else 1
                val inner = arrayListOf(lines[i++].drop(width))
                while (i < lines.size) {
                    val l = lines[i]
                    if (l.isBlank()) {
                        val next = (i until lines.size).firstOrNull { lines[it].isNotBlank() } ?: lines.size
                        if (next == lines.size) { i = next; break }
                        val goesOn = indent(lines[next]) >= width
                        if (goesOn || ITEM.find(lines[next])?.let { kind(it.groupValues[2]) == kind(first) } == true && !isRule(lines[next])) loose = true
                        if (!goesOn) { i = next; break }
                        while (i < next) { inner += ""; i++ }
                    } else if (indent(l) >= width) {
                        inner += l.drop(width)
                        i++
                    } else if (inner.last().isNotBlank() && ITEM.find(l) == null && !begins(l)) {
                        inner += l.trimStart()
                        i++
                    } else break
                }
                items += inner
            }
            val tag = if (first[0].isDigit()) "ol" else "ul"
            out.append('<').append(tag)
            if (tag == "ol" && first.dropLast(1).toInt() != 1) out.append(" start=\"").append(first.dropLast(1).toInt()).append('"')
            out.append('>')
            for (item in items) {
                val task = TASK.find(item[0])
                out.append(if (task != null) "<li class=\"task\">" + (if (task.groupValues[1] == " ") "☐ " else "☑ ") else "<li>")
                blocks(if (task == null) item else listOf(item[0].substring(task.value.length)) + item.drop(1), depth + 1, !loose)
                out.append("</li>")
            }
            out.append("</").append(tag).append('>')
            return i
        }

        private fun cells(line: String): List<String> {
            val body = line.trim().removePrefix("|").let { if (it.endsWith("|") && !it.endsWith("\\|")) it.dropLast(1) else it }
            val result = ArrayList<String>()
            val cell = StringBuilder()
            var i = 0
            while (i < body.length) {
                if (body[i] == '\\' && body.getOrNull(i + 1) == '|') { cell.append('|'); i += 2; continue }
                if (body[i] == '|') { result += cell.toString().trim(); cell.clear() } else cell.append(body[i])
                i++
            }
            result += cell.toString().trim()
            return result
        }

        private fun table(lines: List<String>, from: Int): Int {
            val sides = cells(lines[from + 1]).map { if (it.endsWith(':')) if (it.startsWith(':')) "center" else "right" else null }
            fun row(line: String, tag: String) {
                val cells = cells(line)
                out.append("<tr>")
                sides.forEachIndexed { k, side ->
                    out.append('<').append(tag)
                    if (side != null) out.append(" style=\"text-align:").append(side).append('"')
                    out.append('>').append(inline(cells.getOrElse(k) { "" })).append("</").append(tag).append('>')
                }
                out.append("</tr>")
            }
            out.append("<table><thead>")
            row(lines[from], "th")
            out.append("</thead><tbody>")
            var i = from + 2
            while (i < lines.size && lines[i].isNotBlank() && !begins(lines[i])) row(lines[i++], "td")
            out.append("</tbody></table>")
            return i
        }

        // ---- Within a line --------------------------------------------------------------------

        fun inline(text: String, depth: Int = 0): String {
            // Nobody writes so much without a break, and a file made to be slow ends here.
            if (text.length > 20_000 || System.nanoTime() > end) return escape(text)
            val done = ArrayList<String>()
            val rest = StringBuilder()
            fun keep(html: String) {
                rest.append(OPEN).append(done.size).append(CLOSE)
                done += html
            }
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c == '\\' && i + 1 < text.length && (text[i + 1] == '\n' || text[i + 1] in SIGNS) -> {
                        keep(if (text[i + 1] == '\n') "<br>" else escape(text[i + 1].toString()))
                        i += 2
                    }
                    c == '`' -> {
                        var n = 1
                        while (i + n < text.length && text[i + n] == '`') n++
                        val end = closing(text, i + n, n)
                        if (end < 0) rest.append(text, i, i + n) else {
                            val code = text.substring(i + n, end).replace('\n', ' ')
                            keep("<code>" + escape(if (code.length > 2 && code.first() == ' ' && code.last() == ' ' && code.isNotBlank()) code.substring(1, code.length - 1) else code) + "</code>")
                        }
                        i = if (end < 0) i + n else end + n
                    }
                    c == '<' -> i = tag(text, i, ::keep) { rest.append(it) }
                    (c == '[' || c == '!' && text.getOrNull(i + 1) == '[') && depth < 4 -> {
                        val end = link(text, i, depth, ::keep)
                        if (end < 0) rest.append(c)
                        i = if (end < 0) i + 1 else end
                    }
                    c == 'h' && (i == 0 || !text[i - 1].isLetterOrDigit()) && depth == 0 && (text.startsWith("http://", i) || text.startsWith("https://", i)) -> {
                        var end = i
                        while (end < text.length && !text[end].isWhitespace() && text[end] !in "<>\"`|") end++
                        while (text[end - 1] in ".,:;!?*_~'" || text[end - 1] == ')' && text.substring(i, end).let { u -> u.count { it == ')' } > u.count { it == '(' } }) end--
                        val url = escape(text.substring(i, end))
                        keep("<a href=\"$url\">$url</a>")
                        i = end
                    }
                    else -> {
                        rest.append(c)
                        i++
                    }
                }
            }
            var html = escape(rest.toString())
            for ((sign, tags) in EMPHASIS) html = sign.replace(html) { m -> tags.first + m.groupValues[1] + tags.second }
            return html.replace(Regex(" {2,}\n"), "<br>").replace(PIECE) { m -> done[m.groupValues[1].toInt()] }
        }

        private fun closing(text: String, from: Int, n: Int): Int {
            var i = from
            while (i < text.length) {
                i = text.indexOf('`', i).also { if (it < 0) return -1 }
                var k = 0
                while (i + k < text.length && text[i + k] == '`') k++
                if (k == n) return i
                i += k
            }
            return -1
        }

        /** An address in angle brackets, or HTML: of that only a few harmless tags stay. Returns where the text goes on. */
        private fun tag(text: String, at: Int, keep: (String) -> Unit, plain: (String) -> Unit): Int {
            ADDRESS.matchAt(text, at)?.let { m ->
                val url = escape(m.groupValues[1])
                keep("<a href=\"${if (':' in url) "" else "mailto:"}$url\">$url</a>")
                return m.range.last + 1
            }
            if (text.startsWith("<!--", at)) return text.indexOf("-->", at).let { if (it < 0) text.length else it + 3 }
            val m = TAG.matchAt(text, at) ?: return (at + 1).also { plain("<") }
            val name = m.groupValues[2].lowercase()
            if (name in HARMLESS) keep(if (name == "br") "<br>" else "<${m.groupValues[1]}$name>")
            return m.range.last + 1
        }

        /** A link or a picture that begins at [at]. Returns where it ends, or -1 when it is none. */
        private fun link(text: String, at: Int, depth: Int, keep: (String) -> Unit): Int {
            val isPicture = text[at] == '!'
            val from = if (isPicture) at + 2 else at + 1
            var open = 1
            var end = from
            while (end < text.length && end - from < 1000) {
                when (text[end]) {
                    '\\' -> end++
                    '[' -> open++
                    ']' -> if (--open == 0) break
                }
                end++
            }
            if (end >= text.length || open != 0) return -1
            val label = text.substring(from, end)
            val direct = TARGET.matchAt(text, end + 1)
            val named = if (direct == null) NAMED.matchAt(text, end + 1) else null
            val url = direct?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } } ?: places[(named?.groupValues?.get(1)?.ifEmpty { null } ?: label).lowercase()] ?: return -1
            val scheme = url.substringBefore(':', "").lowercase()
            keep(
                when {
                    isPicture -> if (url.startsWith("data:image/")) "<img src=\"${escape(url)}\" alt=\"\">" else escape(label)
                    // Within the document or beside it there is nothing to go to.
                    scheme in SCHEMES -> "<a href=\"${escape(url)}\">${inline(label, depth + 1)}</a>"
                    else -> inline(label, depth + 1)
                },
            )
            return (direct ?: named)?.let { it.range.last + 1 } ?: (end + 1)
        }
    }

    private const val OPEN = '\uE000'
    private const val CLOSE = '\uE001'
    private const val SIGNS = "\\`*_{}[]()<>#+-.!|~\"'&$%,/:;=?@^"
    private val PIECE = Regex("$OPEN(\\d+)$CLOSE")
    private val SCHEMES = setOf("http", "https", "mailto", "tel")
    private val HARMLESS = setOf("br", "sub", "sup", "kbd")
    private val ADDRESS = Regex("""<((?:https?://|mailto:)[^\s<>]+|[\w.+-]+@[\w-]+(?:\.[\w-]+)+)>""")
    private val TAG = Regex("""<(/?)([a-zA-Z][a-zA-Z0-9-]*)(?:\s[^<>]*)?/?>""")
    private val TARGET = Regex("""\([ \t\n]*(?:<([^<>\n]*)>|([^\s()]*(?:\([^\s()]*\)[^\s()]*){0,20}))(?:[ \t\n]+(?:"[^"]*"|'[^']*'|\([^()]*\)))?[ \t\n]*\)""")
    private val NAMED = Regex("""\[([^\[\]]{0,200})\]""")
    private val EMPHASIS = listOf(
        Regex("""(?s)\*\*\*(?=\S)(.+?)(?<=\S)\*\*\*""") to ("<strong><em>" to "</em></strong>"),
        Regex("""(?s)\*\*(?=\S)(.+?)(?<=\S)\*\*""") to ("<strong>" to "</strong>"),
        Regex("""(?s)(?<![\p{L}\p{N}_])__(?=\S)(.+?)(?<=\S)__(?![\p{L}\p{N}_])""") to ("<strong>" to "</strong>"),
        Regex("""(?s)\*(?=[^\s*])(.+?)(?<=[^\s*])\*""") to ("<em>" to "</em>"),
        Regex("""(?s)(?<![\p{L}\p{N}_])_(?=[^\s_])(.+?)(?<=[^\s_])_(?![\p{L}\p{N}_])""") to ("<em>" to "</em>"),
        Regex("""(?s)~~(?=\S)(.+?)(?<=\S)~~""") to ("<del>" to "</del>"),
    )
}
