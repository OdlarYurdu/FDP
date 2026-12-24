package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.PDFObject

/**
 * The names of the glyphs in the fonts of a page. The large signs of TeX, such as integrals and tall brackets, have
 * no letter that could be read from the page; only the font file itself still says what they are.
 */
internal class GlyphNames {
    private val known = HashMap<String, List<String>>()

    /** Reads the fonts of [page] for which [wanted] says so; those already known are not read again. */
    fun read(page: PDFObject, wanted: (String) -> Boolean) {
        visit(page.getInheritable("Resources"), wanted, 0)
    }

    /** Name of glyph [glyph] of the font called [font], or null. */
    fun of(font: String, glyph: Int): String? = known[font]?.getOrNull(glyph)

    private fun visit(resources: PDFObject?, wanted: (String) -> Boolean, depth: Int) {
        if (resources == null || !resources.isDictionary || depth > 4) return
        resources.get("Font").values().forEach { font(it, wanted) }
        resources.get("XObject").values().take(200).forEach { if (it.get("Subtype").asName() == "Form") visit(it.get("Resources"), wanted, depth + 1) }
    }

    private fun font(font: PDFObject, wanted: (String) -> Boolean) {
        val descriptor = font.get("FontDescriptor")
        val name = descriptor.get("FontName").takeIf { it.isName }?.asName()?.take(LONGEST) ?: return
        if (name in known || !wanted(name)) return
        known[name] = try {
            val old = descriptor.get("FontFile")
            val compact = descriptor.get("FontFile3")
            when {
                old.isStream && old.isIndirect -> Type1.names(old.readStream())
                compact.isStream && compact.get("Subtype").asName() == "Type1C" -> Cff.names(compact.readStream())
                else -> emptyList()
            }
        } catch (_: RuntimeException) {
            // A damaged font only means that its signs stay unknown.
            emptyList()
        }
    }

    companion object {
        /** MuPDF cuts longer names of fonts. */
        const val LONGEST = 31
    }

    /** Fonts in the first format of PostScript. Their glyphs are encrypted, with a key everyone knows. */
    internal object Type1 {
        private val GLYPH = Regex("""/([^\s/{}\[\]()<>]+) (\d+) (?:RD|-\||\S{1,4}) """)

        private val CODE = Regex("""\bdup\s+(\d+)\s*/([^\s/{}\[\]()<>]+)\s+put""")
        private val STANDARD = "space exclam quotedbl numbersign dollar percent ampersand quoteright parenleft parenright asterisk plus comma hyphen period slash zero one two three four five six seven eight nine colon semicolon less equal greater question at".split(' ')

        /** The names of the glyphs by the codes the font gives them itself. */
        fun encoding(file: ByteArray): Map<Int, String> {
            val head = String(file, 0, minOf(file.size, 60_000), Charsets.ISO_8859_1).substringBefore("eexec")
            if (Regex("""/Encoding\s+StandardEncoding\s+def""").containsMatchIn(head)) {
                return STANDARD.withIndex().associate { (i, name) -> 32 + i to name } + (('A'..'Z') + ('a'..'z')).associate { it.code to it.toString() }
            }
            return CODE.findAll(head).associate { it.groupValues[1].toInt() to it.groupValues[2] }.filterKeys { it < 256 }
        }

        fun names(file: ByteArray): List<String> {
            val text = String(file, Charsets.ISO_8859_1)
            val start = text.indexOf("eexec").takeIf { it >= 0 }?.plus(5) ?: return emptyList()
            var from = start
            while (from < file.size && file[from].toInt().toChar() in " \t\r\n") from++
            val head = text.substring(from, minOf(text.length, from + 4))
            val body = if (head.length == 4 && head.all { it.digitToIntOrNull(16) != null }) hex(text, from) else file.copyOfRange(from, file.size)
            val plain = String(decrypt(body), Charsets.ISO_8859_1)
            val names = ArrayList<String>()
            var at = plain.indexOf("/CharStrings").takeIf { it >= 0 }?.plus(12) ?: return emptyList()
            while (names.size < 5000) {
                val m = GLYPH.find(plain, at) ?: break
                // Between two glyphs there are only a few signs.
                if (names.isNotEmpty() && m.range.first - at > 12) break
                names += m.groupValues[1]
                at = m.range.last + 1 + m.groupValues[2].toInt()
            }
            // The missing glyph always gets number 0, whatever stood there.
            val missing = names.indexOf(".notdef")
            if (missing > 0) names[missing] = names[0].also { names[0] = names[missing] }
            else if (missing < 0) names.add(0, ".notdef")
            return names
        }

        private fun hex(text: String, from: Int): ByteArray {
            val digits = text.substring(from).asSequence().mapNotNull { it.digitToIntOrNull(16) }.toList()
            return ByteArray(digits.size / 2) { (digits[it * 2] * 16 + digits[it * 2 + 1]).toByte() }
        }

        private fun decrypt(bytes: ByteArray): ByteArray {
            var key = 55665
            val plain = ByteArray(bytes.size)
            for (i in bytes.indices) {
                val c = bytes[i].toInt() and 255
                plain[i] = (c xor (key shr 8)).toByte()
                key = (c + key) * 52845 + 22719 and 0xFFFF
            }
            return if (plain.size > 4) plain.copyOfRange(4, plain.size) else ByteArray(0)
        }
    }

    /** Fonts in the compact format. */
    internal object Cff {
        private class Index(val offsets: List<Int>, val end: Int) { val size get() = offsets.size - 1 }

        fun names(file: ByteArray): List<String> {
            fun u8(at: Int) = file[at].toInt() and 255
            fun u16(at: Int) = u8(at) * 256 + u8(at + 1)
            fun index(at: Int): Index {
                val count = u16(at)
                if (count == 0) return Index(listOf(at + 2), at + 2)
                val size = u8(at + 2)
                val data = at + 3 + (count + 1) * size - 1
                val offsets = List(count + 1) { i -> (0 until size).fold(0) { v, k -> v * 256 + u8(at + 3 + i * size + k) } + data }
                return Index(offsets, offsets.last())
            }
            val fonts = index(u8(2))
            val tops = index(fonts.end)
            val strings = index(tops.end)
            // Only two entries of the font's own table are needed: where the names and where the glyphs are.
            var charset = 0
            var glyphs = 0
            var at = tops.offsets[0]
            val operands = ArrayList<Int>()
            while (at < tops.offsets[1]) {
                val b = u8(at++)
                when {
                    b == 12 -> { if (u8(at++) == 30) return emptyList(); operands.clear() }
                    b <= 21 -> { if (b == 15) charset = operands.lastOrNull() ?: 0 else if (b == 17) glyphs = operands.lastOrNull() ?: 0; operands.clear() }
                    b == 28 -> { operands += u16(at).toShort().toInt(); at += 2 }
                    b == 29 -> { operands += (u16(at) shl 16) or u16(at + 2); at += 4 }
                    b == 30 -> { while (u8(at) and 15 != 15 && u8(at) shr 4 != 15) at++; at++; operands += 0 }
                    b in 32..246 -> operands += b - 139
                    b in 247..250 -> operands += (b - 247) * 256 + u8(at++) + 108
                    b in 251..254 -> operands += -(b - 251) * 256 - u8(at++) - 108
                }
            }
            if (charset <= 2 || glyphs == 0) return emptyList()
            val count = u16(glyphs)
            val ids = arrayListOf(0)
            at = charset + 1
            when (val format = u8(charset)) {
                0 -> while (ids.size < count) { ids += u16(at); at += 2 }
                1, 2 -> while (ids.size < count) {
                    val first = u16(at)
                    val left = if (format == 1) u8(at + 2) else u16(at + 2)
                    at += if (format == 1) 3 else 4
                    for (i in 0..left) if (ids.size < count) ids += first + i
                }
                else -> return emptyList()
            }
            // The numbers below 391 are common names of letters, which MuPDF knows itself.
            return ids.map { id ->
                val i = id - 391
                if (i in 0 until strings.size) String(file, strings.offsets[i], strings.offsets[i + 1] - strings.offsets[i], Charsets.ISO_8859_1) else ""
            }
        }
    }
}
