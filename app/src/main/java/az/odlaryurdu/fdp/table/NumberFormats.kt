package az.odlaryurdu.fdp.table

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/** Numbers and dates as the formats of Excel write them, with the signs and names of [locale]. */
class NumberFormats(private val locale: Locale, private val since1904: Boolean = false) {
    /**
     * @property colour what the format itself asks for, like red for what is below zero
     * @property gap where the words are drawn apart until they fill the cell, or -1
     */
    class Shown(val text: String, val colour: Int? = null, val gap: Int = -1)

    private fun shown(text: String, colour: Int?): Shown = text.indexOf(GAP).let { at -> if (at < 0) Shown(text, colour) else Shown(text.replace(GAP.toString(), ""), colour, at) }

    private val signs = DecimalFormatSymbols.getInstance(locale)
    private val point = signs.decimalSeparator
    private val group = signs.groupingSeparator.let { if (it.isWhitespace() || it == '\u202f') '\u00a0' else it }
    /** The search asks from a thread of its own. */
    private val made = java.util.concurrent.ConcurrentHashMap<String, List<Section>>()

    fun show(value: Any?, format: String): Shown = when (value) {
        null -> Shown("")
        is Double -> number(value, format)
        is Boolean -> Shown(if (format == TICK) (if (value) "☑" else "☐") else if (value) "TRUE" else "FALSE")
        is Failure -> Shown(value.text)
        else -> text(value.toString(), format)
    }

    private fun sections(format: String): List<Section> = made.getOrPut(format) { split(format.take(500)).take(4).map(::section) }

    private fun text(text: String, format: String): Shown {
        if (format == GENERAL || format == "@") return Shown(text)
        val all = sections(format)
        val section = all.getOrNull(3) ?: all.last().takeIf { s -> s.parts.any { it is Part.Text } } ?: return Shown(text)
        return shown(section.parts.joinToString("") { p -> if (p is Part.Text) text else (p as? Part.Plain)?.text.orEmpty() }, section.colour)
    }

    private fun number(value: Double, format: String): Shown {
        if (!value.isFinite()) return Shown("#NUM!")
        if (format == GENERAL) return Shown(general(value))
        val all = sections(format)
        val at = if (all.any { it.limit != null }) all.indexOfFirst { s -> s.limit?.holds(value) ?: true }.let { if (it < 0) (if (all.size == 1) return Shown(general(value)) else all.lastIndex) else it }
        else if (all.size == 1) 0 else if (value < 0) 1 else if (value == 0.0 && all.size > 2) 2 else 0
        val s = all[at]
        if (s.parts.isEmpty()) return Shown("", s.colour)
        if (s.isDate) return shown(date(value, s), s.colour)
        if (s.parts.any { it is Part.Text }) return Shown(general(value), s.colour)
        if (s.parts.any { it is Part.General }) return shown((if (value < 0 && at == 0) "-" else "") + s.parts.joinToString("") { p -> if (p is Part.General) general(abs(value)) else (p as? Part.Plain)?.text.orEmpty() }, s.colour)
        val written = digits(abs(value), s)
        // A section of its own for what is below zero brings its own sign. What is rounded to nothing has none.
        val minus = value < 0 && (if (all.any { it.limit != null }) s.limit?.let { it.sign.startsWith('<') && it.value <= 0 } != true else at == 0) && written.any { it in '1'..'9' }
        return shown(if (minus) "-$written" else written, s.colour)
    }

    /** Like Excel in a wide column: up to eleven signs, and very large or small numbers by powers of ten. */
    fun general(value: Double): String {
        if (value == 0.0) return "0"
        val size = abs(value)
        if (size >= 1e11 || size < 1e-9) {
            val (digits, power) = "%.5E".format(Locale.ROOT, value).split('E')
            val n = power.toInt()
            return digits.trimEnd('0').trimEnd('.').replace('.', point) + "E" + (if (n < 0) "-" else "+") + abs(n).toString().padStart(2, '0')
        }
        return BigDecimal(value).round(MathContext(10, RoundingMode.HALF_UP)).let { if (it.scale() > 9) it.setScale(9, RoundingMode.HALF_UP) else it }.stripTrailingZeros().toPlainString().replace('.', point)
    }

    /** All the digits that the file has, as they are in the line for writing. */
    fun full(value: Double): String = if (abs(value) in 1e-9..1e15 || value == 0.0) BigDecimal(value).round(MathContext(15)).stripTrailingZeros().toPlainString().replace('.', point) else value.toString().replace('.', point)

    fun isDate(format: String) = format != GENERAL && sections(format).first().isDate

    // ---- Formats ------------------------------------------------------------------------------

    private sealed interface Part {
        class Plain(val text: String) : Part
        /** A place for a digit: 0, # or ?. */
        class Digit(val sign: Char) : Part
        data object Point : Part
        data object Comma : Part
        data object Percent : Part
        class Power(val plus: Boolean) : Part
        data object Slash : Part
        data object Text : Part
        data object General : Part
        class Time(val letter: Char, val count: Int, val elapsed: Boolean = false) : Part
        class Half(val short: Boolean) : Part
        /** Parts of a second. */
        class Split(val count: Int) : Part
    }

    private class Limit(val sign: String, val value: Double) {
        fun holds(v: Double) = when (sign) { "<" -> v < value; "<=" -> v <= value; ">" -> v > value; ">=" -> v >= value; "=" -> v == value; else -> v != value }
    }

    private class Section(val parts: List<Part>, val colour: Int?, val limit: Limit?) {
        val isDate = parts.any { it is Part.Time || it is Part.Half }
    }

    /** At each semicolon that is not in quotation marks. */
    private fun split(format: String): List<String> {
        val all = ArrayList<String>()
        var from = 0
        var i = 0
        while (i < format.length) {
            when (format[i]) {
                '\\', '_', '*' -> i++
                '"' -> i = format.indexOf('"', i + 1).let { if (it < 0) format.length else it }
                '[' -> i = format.indexOf(']', i).let { if (it < 0) format.length else it }
                ';' -> { all += format.substring(from, i); from = i + 1 }
            }
            i++
        }
        return all + format.substring(from.coerceAtMost(format.length))
    }

    private fun section(code: String): Section {
        val parts = ArrayList<Part>()
        var colour: Int? = null
        var limit: Limit? = null
        val plain = StringBuilder()
        fun add(p: Part) {
            if (plain.isNotEmpty()) parts += Part.Plain(plain.toString())
            plain.clear()
            parts += p
        }
        val isTime = code.replace(Regex("\"[^\"]*\"|\\\\.|\\[[^\\]]*\\]"), "").any { it in "yYdDhHsS" } || Regex("(?i)\\[(h+|m+|s+)\\]").containsMatchIn(code) || Regex("(?i)^[^0#?]*m+[^0#?]*$").matches(code.replace(Regex("\"[^\"]*\"|\\\\.|\\[[^\\]]*\\]|(?i)General"), ""))
        var i = 0
        while (i < code.length) {
            val c = code[i]
            var next = i + 1
            when {
                c == '"' -> { next = code.indexOf('"', i + 1).let { if (it < 0) code.length else it }; plain.append(code, i + 1, next); next++ }
                c == '\\' -> { code.getOrNull(i + 1)?.let(plain::append); next = i + 2 }
                // As wide as the sign that follows.
                c == '_' -> { plain.append(' '); next = i + 2 }
                c == '*' -> { plain.append(GAP); next = i + 2 }
                c == '[' -> {
                    val end = code.indexOf(']', i).let { if (it < 0) code.length else it }
                    val inner = code.substring(i + 1, end)
                    next = end + 1
                    val low = inner.lowercase()
                    val sum = Regex("(<=|>=|<>|<|>|=)\\s*(-?[\\d.]+)").matchEntire(inner)
                    when {
                        inner.startsWith("$") -> plain.append(inner.drop(1).substringBefore('-'))
                        sum != null -> limit = sum.groupValues[2].toDoubleOrNull()?.let { Limit(sum.groupValues[1], it) }
                        low.isNotEmpty() && low.all { it == low[0] } && low[0] in "hms" -> add(Part.Time(low[0], low.length, elapsed = true))
                        else -> (COLOURS[low] ?: if (low.startsWith("color")) INDEXED.getOrNull((low.drop(5).trim().toIntOrNull() ?: -9) + 7) else null)?.let { colour = it }
                    }
                }
                code.startsWith("general", i, ignoreCase = true) -> { add(Part.General); next = i + 7 }
                isTime && c.lowercaseChar() in "ymdhs" -> {
                    while (next < code.length && code[next].equals(c, ignoreCase = true)) next++
                    add(Part.Time(c.lowercaseChar(), next - i))
                }
                isTime && code.startsWith("am/pm", i, ignoreCase = true) -> { add(Part.Half(false)); next = i + 5 }
                isTime && code.startsWith("a/p", i, ignoreCase = true) -> { add(Part.Half(true)); next = i + 3 }
                isTime && (c == '.' || c == ',') && code.getOrNull(i + 1) == '0' -> {
                    while (next < code.length && code[next] == '0') next++
                    add(Part.Split(next - i - 1))
                }
                isTime -> plain.append(c)
                c == '0' || c == '#' || c == '?' -> add(Part.Digit(c))
                c == '.' -> add(Part.Point)
                c == ',' -> add(Part.Comma)
                c == '%' -> add(Part.Percent)
                (c == 'E' || c == 'e') && code.getOrNull(i + 1).let { it == '+' || it == '-' } -> { add(Part.Power(code[i + 1] == '+')); next = i + 2 }
                c == '/' && parts.lastOrNull() is Part.Digit && plain.isEmpty() -> add(Part.Slash)
                c == '@' -> add(Part.Text)
                else -> plain.append(c)
            }
            i = next
        }
        if (plain.isNotEmpty()) parts += Part.Plain(plain.toString())
        return Section(parts, colour, limit)
    }

    // ---- Numbers ------------------------------------------------------------------------------

    private fun digits(value: Double, s: Section): String {
        val parts = s.parts
        val last = parts.indexOfLast { it is Part.Digit }
        if (last < 0) return parts.joinToString("") { (it as? Part.Plain)?.text ?: if (it is Part.Percent) "%" else "" }
        if (parts.any { it is Part.Slash }) return fraction(value, parts)
        var number = BigDecimal(value.toString()).movePointRight(2 * parts.count { it is Part.Percent })
        val power = parts.indexOfFirst { it is Part.Power }
        val end = if (power < 0) parts.size else power
        val dot = parts.indexOfFirst { it is Part.Point }.let { if (it in 0 until end) it else -1 }
        val first = parts.indexOfFirst { it is Part.Digit }
        val whole = if (dot < 0) end else dot
        if (first >= end) return parts.joinToString("") { (it as? Part.Plain)?.text.orEmpty() }
        // Commas behind the last place each cut off three digits; between places they ask for groups.
        var i = (first until end).last { parts[it] is Part.Digit } + 1
        while (parts.getOrNull(i) is Part.Comma) { number = number.movePointLeft(3); i++ }
        val groups = (first until whole).any { k -> parts[k] is Part.Comma && (k + 1 until whole).any { parts[it] is Part.Digit } }
        val places = if (dot < 0) emptyList() else (dot + 1 until end).mapNotNull { parts[it] as? Part.Digit }
        var exponent = 0
        if (power >= 0 && number.signum() != 0) {
            val before = (first until whole).count { parts[it] is Part.Digit }.coerceAtLeast(1)
            exponent = number.precision() - number.scale() - 1
            // Two or three places before the point mean powers that can be divided by that.
            exponent -= if (before > 1) Math.floorMod(exponent, before) else 0
            val rounded = number.movePointLeft(exponent).setScale(places.size, RoundingMode.HALF_UP)
            if (before == 1 && rounded >= BigDecimal.TEN) exponent++
            number = number.movePointLeft(exponent)
        }
        number = number.setScale(places.size, RoundingMode.HALF_UP)
        val plain = number.toPlainString()
        val wholes = plain.substringBefore('.').let { if (it == "0") "" else it }
        val rest = plain.substringAfter('.', "")
        val out = StringBuilder()
        // From the right to the left: each place takes a digit, and the first one all that are left.
        var left = wholes.length
        var count = 0
        fun put(c: Char) {
            if (groups && count > 0 && count % 3 == 0) out.append(group)
            out.append(c)
            count++
        }
        val firstWhole = (0 until whole).firstOrNull { parts[it] is Part.Digit }
        for (k in whole - 1 downTo 0) when (val p = parts[k]) {
            is Part.Digit -> {
                if (left > 0) put(wholes[--left]) else if (p.sign == '0') put('0') else if (p.sign == '?') out.append('\u2007')
                if (k == firstWhole) while (left > 0) put(wholes[--left])
            }
            is Part.Plain -> out.append(p.text.reversed())
            is Part.Percent -> out.append('%')
            else -> Unit
        }
        if (firstWhole == null) while (left > 0) put(wholes[--left])
        out.reverse()
        if (dot >= 0) {
            var used = places.size
            while (used > 0 && places[used - 1].sign != '0' && rest[used - 1] == '0') used--
            out.append(point)
            var n = 0
            for (k in dot + 1 until end) when (val p = parts[k]) {
                is Part.Digit -> { if (n < used) out.append(rest[n]) else if (p.sign == '?') out.append('\u2007'); n++ }
                is Part.Plain -> out.append(p.text)
                is Part.Percent -> out.append('%')
                else -> Unit
            }
        }
        if (power >= 0) {
            out.append('E').append(if (exponent < 0) "-" else if ((parts[power] as Part.Power).plus) "+" else "")
            out.append(abs(exponent).toString().padStart((power + 1 until parts.size).count { parts[it] is Part.Digit }, '0'))
            for (k in power + 1 until parts.size) (parts[k] as? Part.Plain)?.let { out.append(it.text) }
        }
        return out.toString()
    }

    private fun fraction(value: Double, parts: List<Part>): String {
        val slash = parts.indexOfFirst { it is Part.Slash }
        val below = parts.drop(slash + 1)
        val fixed = ((below.firstOrNull() as? Part.Plain)?.text ?: "").trim().takeWhile { it.isDigit() }.toIntOrNull()
        var start = slash
        while (start > 0 && parts[start - 1] is Part.Digit) start--
        val hasWhole = parts.take(start).any { it is Part.Digit }
        var whole = if (hasWhole) floor(value).toLong() else 0
        val rest = value - whole
        val most = when (val n = below.takeWhile { it is Part.Digit }.size) { 0, 1 -> 9; else -> (1..n.coerceAtMost(9)).fold(1L) { a, _ -> a * 10 } - 1 }
        val bottom = fixed?.coerceIn(1, 9999)?.toLong() ?: below(rest, most.toLong())
        var top = (rest * bottom).roundToLong()
        if (hasWhole && top == bottom) { whole++; top = 0 }
        val before = parts.take(parts.indexOfFirst { it is Part.Digit }).joinToString("") { (it as? Part.Plain)?.text.orEmpty() }
        // Question marks keep the place of digits that are not there, so that the lines of a column stand under each other.
        val above = parts.subList(start, slash).count { (it as? Part.Digit)?.sign == '?' }
        val under = below.count { (it as? Part.Digit)?.sign == '?' }
        if (hasWhole && top == 0L) return "$before$whole" + if (above > 0) " ".repeat(above + 2 + under) else ""
        return before + (if (hasWhole && whole > 0) "$whole " else "") + top.toString().padStart(above) + "/" + bottom.toString().padEnd(under)
    }

    /** What is under the line of the fraction that comes nearest to [value], and is no more than [most]. */
    private fun below(value: Double, most: Long): Long {
        // Fractions whose parts come one after another, as Euclid found them, of which each is the best of its size.
        var (a, b) = 0L to 1L
        if (value < 1e-12) return 1
        var x = 1 / value
        while (true) {
            val whole = floor(x)
            val next = whole * b + a
            if (next > most) {
                // One of those in between can be nearer still.
                val between = a + (most - a) / b * b
                fun off(d: Long) = abs(value - (value * d).roundToLong().toDouble() / d)
                return if (between > 0 && off(between) < off(b)) between else b
            }
            a = b.also { b = next.toLong() }
            if (abs(value - (value * b).roundToLong().toDouble() / b) < 1e-11 || x - whole < 1e-12) return b
            x = 1 / (x - whole)
        }
    }

    // ---- Dates --------------------------------------------------------------------------------

    private fun date(value: Double, s: Section): String {
        val serial = if (since1904) value + 1462 else value
        if (serial < 0 || serial >= 2958466) return "########"
        val parts = s.parts
        val split = parts.filterIsInstance<Part.Split>().maxOfOrNull { it.count.coerceAtMost(3) } ?: 0
        val unit = when (split) { 0 -> 1000L; 1 -> 100L; 2 -> 10L; else -> 1L }
        // The last unit shown is rounded, or 9:00 could become 8:59.
        val millis = (serial * 86_400_000 / unit).roundToLong() * unit
        // Excel counts a 29 February 1900 that never was.
        val days = millis / 86_400_000 - if (millis / 86_400_000 < 60) 25_568 else 25_569
        val time = LocalDateTime.ofEpochSecond(days * 86_400 + millis % 86_400_000 / 1000, (millis % 1000).toInt() * 1_000_000, java.time.ZoneOffset.UTC)
        val half = parts.any { it is Part.Half }
        val times = parts.filterIsInstance<Part.Time>()
        val out = StringBuilder()
        fun two(n: Int, count: Int) { if (count > 1 && n < 10) out.append('0'); out.append(n) }
        for (p in parts) when (p) {
            is Part.Plain -> out.append(p.text)
            is Part.Half -> out.append(if (time.hour < 12) (if (p.short) "A" else "AM") else if (p.short) "P" else "PM")
            is Part.Split -> out.append(point).append((millis % 1000).toString().padStart(3, '0').padEnd(p.count, '0').take(p.count))
            is Part.Time -> if (p.elapsed) out.append(((if (since1904) millis - 1462 * 86_400_000L else millis) / when (p.letter) { 'h' -> 3_600_000; 'm' -> 60_000; else -> 1000 }).toString().padStart(p.count, '0')) else when (p.letter) {
                'y' -> if (p.count <= 2) two(time.year % 100, 2) else out.append(time.year)
                'd' -> when (p.count) { 1, 2 -> two(time.dayOfMonth, p.count); 3 -> out.append(time.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)); else -> out.append(time.dayOfWeek.getDisplayName(TextStyle.FULL, locale)) }
                'h' -> two(if (half) (time.hour + 11) % 12 + 1 else time.hour, p.count)
                's' -> two(time.second, p.count)
                else -> {
                    // The same letter means minutes behind hours or before seconds, and months anywhere else.
                    val n = times.indexOf(p)
                    if (p.count <= 2 && (times.getOrNull(n - 1)?.letter == 'h' || times.getOrNull(n + 1)?.letter == 's')) two(time.minute, p.count) else when (p.count) {
                        1, 2 -> two(time.monthValue, p.count)
                        3 -> out.append(time.month.getDisplayName(TextStyle.SHORT_STANDALONE, locale))
                        // The name as it is used beside a day.
                        4 -> out.append(time.month.getDisplayName(if (times.any { it.letter == 'd' }) TextStyle.FULL else TextStyle.FULL_STANDALONE, locale))
                        else -> out.append(time.month.getDisplayName(TextStyle.NARROW, locale))
                    }
                }
            }
            else -> Unit
        }
        return out.toString()
    }

    companion object {
        const val GENERAL = "General"
        /** Stands in a text that is being made for a place that takes all the room there is. */
        private const val GAP = '\uE0FF'
        /** Not from Excel: yes and no are shown as a box with a tick or without one. */
        const val TICK = "☑"
        private val COLOURS = mapOf("black" to 0xFF000000.toInt(), "blue" to 0xFF0000FF.toInt(), "cyan" to 0xFF00FFFF.toInt(), "green" to 0xFF00B050.toInt(), "magenta" to 0xFFFF00FF.toInt(), "red" to 0xFFFF0000.toInt(), "white" to 0xFFFFFFFF.toInt(), "yellow" to 0xFFFFFF00.toInt())

        /** The colours of Excel 97, by numbers from 0 to 63. */
        val INDEXED = ("000000 FFFFFF FF0000 00FF00 0000FF FFFF00 FF00FF 00FFFF 000000 FFFFFF FF0000 00FF00 0000FF FFFF00 FF00FF 00FFFF 800000 008000 000080 808000 800080 008080 C0C0C0 808080 " +
            "9999FF 993366 FFFFCC CCFFFF 660066 FF8080 0066CC CCCCFF 000080 FF00FF FFFF00 00FFFF 800080 800000 008080 0000FF 00CCFF CCFFFF CCFFCC FFFF99 99CCFF FF99CC CC99FF FFCC99 " +
            "3366FF 33CCCC 99CC00 FFCC00 FF9900 FF6600 666699 969696 003366 339966 003300 333300 993300 993366 333399 333333").split(' ').map { (0xFF000000 or it.toLong(16)).toInt() }

        /** The day that is [months] after [serial], as tables count days. */
        fun addMonths(serial: Double, months: Int): Double = LocalDate.ofEpochDay(serial.coerceIn(-1e6, 1e7).toLong() - 25_569).plusMonths(months.toLong()).toEpochDay() + 25_569.0

        /** The formats that files only name by a number. Dates follow the custom of the place. */
        fun builtIn(id: Int, locale: Locale): String? = when (id) {
            0 -> GENERAL; 1 -> "0"; 2 -> "0.00"; 3 -> "#,##0"; 4 -> "#,##0.00"
            5, 37 -> minus("#,##0", "", locale); 6, 38 -> minus("#,##0", "[Red]", locale); 7, 39 -> minus("#,##0.00", "", locale); 8, 40 -> minus("#,##0.00", "[Red]", locale)
            9 -> "0%"; 10 -> "0.00%"; 11 -> "0.00E+00"; 12 -> "# ?/?"; 13 -> "# ??/??"
            14 -> day(locale); 15 -> "d-mmm-yy"; 16 -> "d-mmm"; 17 -> "mmm-yy"
            18 -> "h:mm AM/PM"; 19 -> "h:mm:ss AM/PM"; 20 -> "h:mm"; 21 -> "h:mm:ss"; 22 -> day(locale) + " h:mm"
            41, 42 -> "#,##0;-#,##0;\"-\";@"; 43, 44 -> "#,##0.00;-#,##0.00;\"-\";@"
            // In East Asia these are dates in the ways of each country.
            in 27..31, in 34..36, in 50..58 -> day(locale); 32 -> "h:mm"; 33 -> "h:mm:ss"
            45 -> "mm:ss"; 46 -> "[h]:mm:ss"; 47 -> "mm:ss.0"; 48 -> "##0.0E+0"; 49 -> "@"
            else -> null
        }

        /** What is less than nothing stands in brackets where people count in dollars, and has a minus elsewhere. */
        private fun minus(number: String, colour: String, locale: Locale) = if (locale.language == "en" && locale.country in setOf("", "US", "CA", "AU")) "${number}_);$colour($number)" else "$number;$colour-$number"

        private fun day(locale: Locale): String {
            val pattern = DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.SHORT, null, IsoChronology.INSTANCE, locale)
            val simple = pattern.replace(Regex("'[^']*'"), "").replace(Regex("y+"), "yyyy").replace('M', 'm').trim()
            return if (Regex("[ymd]+[./ -]+[ymd]+[./ -]+[ymd]+[. ]*").matches(simple)) simple else "yyyy-mm-dd"
        }
    }
}
