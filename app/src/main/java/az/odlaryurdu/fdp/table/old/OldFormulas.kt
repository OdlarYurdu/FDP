package az.odlaryurdu.fdp.table.old

import az.odlaryurdu.fdp.engine.word.old.Bytes
import az.odlaryurdu.fdp.table.Names
import az.odlaryurdu.fdp.table.NumberFormats
import java.io.IOException
import java.util.Locale

/**
 * Writes the formulas of old workbooks as people do. They are kept as a list in which signs stand behind what they join.
 * @param sheets the name of the sheet or sheets that a number stands for, ready for a formula, or null
 * @param name what a number stands for in the list of names, or in that of another workbook
 */
internal class OldFormulas(private val words: Words, private val sheets: (Bytes, Int) -> String?, private val name: (link: Int?, number: Int) -> String?) {
    /** Where relative places are counted from. */
    class Base(val row: Int, val column: Int)

    /** The formula in the first [size] bytes of [of], behind which lists may follow, or null when something in it is unknown. */
    fun text(of: Bytes, size: Int, base: Base? = null): String? = try {
        read(of, size, base)
    } catch (_: IOException) {
        null
    }

    /** The cell whose formula is meant when one only says that it is the same as there. */
    fun sameAs(of: Bytes, size: Int): Pair<Int, Int>? = if (size >= 5 && of.u8(0) == 1) of.u16(1) to of.u16(3) else null

    private fun read(b: Bytes, size: Int, base: Base?): String? {
        val done = ArrayList<String>()
        var at = 0
        var lists = size
        fun pop() = done.removeLastOrNull() ?: throw IOException("Damaged document")
        fun call(name: String, count: Int) {
            if (count > done.size) throw IOException("Damaged document")
            val given = done.subList(done.size - count, done.size)
            val text = given.joinToString(",", "$name(", ")")
            given.clear()
            done += text
        }
        while (at < size) {
            val sign = b.u8(at++)
            val kind = if (sign >= 0x40) sign and 0x1F or 0x20 else sign
            if (done.size > 2000 || done.isNotEmpty() && done.last().length > 20_000) return null
            when (kind) {
                in 3..0x11 -> { val second = pop(); done += pop() + JOINING[kind - 3] + second }
                0x12 -> done += "+" + pop()
                0x13 -> done += "-" + pop()
                0x14 -> done += pop() + "%"
                0x15 -> done += "(" + pop() + ")"
                0x16 -> done += ""
                0x17 -> words.read(b, at, false).let { (text, next) -> done += '"' + text.replace("\"", "\"\"") + '"'; at = next }
                0x19 -> {
                    val flags = b.u8(at)
                    val data = b.u16(at + 1)
                    at += 3
                    if (flags and 4 != 0) at += (data + 1) * 2
                    if (flags and 0x10 != 0) call("SUM", 1)
                }
                0x1C -> done += Words.failure(b.u8(at++)).text
                0x1D -> done += if (b.u8(at++) != 0) "TRUE" else "FALSE"
                0x1E -> { done += b.u16(at).toString(); at += 2 }
                0x1F -> { done += number(b.f64(at)); at += 8 }
                0x20 -> { at += 7; list(b, lists).let { (text, next) -> done += text; lists = next } }
                0x21 -> { val f = FUNCTIONS[b.u16(at)] ?: return null; at += 2; call(f.first, f.second ?: return null) }
                0x22 -> {
                    val count = b.u8(at) and 0x7F
                    val id = b.u16(at + 1) and 0x7FFF
                    at += 3
                    if (id == 255) {
                        // The first one given is the name of the function itself.
                        if (count == 0 || count > done.size) return null
                        val given = done.subList(done.size - count, done.size).toList()
                        repeat(count) { pop() }
                        done += given.drop(1).joinToString(",", given[0].removePrefix("_xlfn.").removePrefix("_xlws.") + "(", ")")
                    } else call(FUNCTIONS[id]?.first ?: return null, count)
                }
                0x23 -> { done += name(null, b.u16(at)) ?: return null; at += if (words.isNew) 4 else 14 }
                0x24, 0x2C -> { done += place(b, at, kind == 0x2C, base); at += if (words.isNew) 4 else 3 }
                0x25, 0x2D -> { done += area(b, at, kind == 0x2D, base); at += if (words.isNew) 8 else 6 }
                0x26, 0x27, 0x28 -> at += 6
                0x29, 0x2E, 0x2F -> at += 2
                0x2A -> { done += "#REF!"; at += if (words.isNew) 4 else 3 }
                0x2B -> { done += "#REF!"; at += if (words.isNew) 8 else 6 }
                0x39 -> if (words.isNew) { done += name(b.u16(at), b.u16(at + 2)) ?: return null; at += 6 } else { done += name(b.s16(at), b.u16(at + 10)) ?: return null; at += 24 }
                0x3A, 0x3B, 0x3C, 0x3D -> {
                    val on = sheets(b, at) ?: return null
                    val skip = if (words.isNew) 2 else 14
                    val long = kind == 0x3B || kind == 0x3D
                    done += on + if (kind >= 0x3C) "#REF!" else if (long) area(b, at + skip, false, base) else place(b, at + skip, false, base)
                    at += skip + if (words.isNew) (if (long) 8 else 4) else if (long) 6 else 3
                }
                else -> return null
            }
        }
        return done.singleOrNull()
    }

    private fun one(row: Int, column: Int, signs: Int, near: Boolean, base: Base?): String {
        val freeColumn = signs and 0x4000 != 0
        val freeRow = signs and 0x8000 != 0
        var r = row
        var c = column
        if (near && base != null) {
            // Relative places are counted from the cell and go round at the edges.
            val rows = if (words.isNew) 0x10000 else 0x4000
            if (freeRow) r = Math.floorMod(base.row + row, rows)
            if (freeColumn) c = Math.floorMod(base.column + column, 256)
        }
        return (if (freeColumn) "" else "$") + Names.column(c) + (if (freeRow) "" else "$") + (r + 1)
    }

    private fun place(b: Bytes, at: Int, near: Boolean, base: Base?): String =
        if (words.isNew) b.u16(at + 2).let { one(b.u16(at), it and 0xFF, it, near, base) } else b.u16(at).let { one(it and 0x3FFF, b.u8(at + 2), it, near, base) }

    private fun area(b: Bytes, at: Int, near: Boolean, base: Base?): String {
        val top = b.u16(at)
        val bottom = b.u16(at + 2)
        val left = if (words.isNew) b.u16(at + 4) else b.u8(at + 4)
        val right = if (words.isNew) b.u16(at + 6) else b.u8(at + 5)
        val last = if (words.isNew) 0xFFFF else 0x3FFF
        fun dollar(signs: Int, bit: Int) = if (signs and bit != 0) "" else "$"
        // Whole columns and rows are written without the other half.
        if (!near && top and last == 0 && bottom and last == last) {
            val signs = if (words.isNew) left to right else top to bottom
            return dollar(signs.first, 0x4000) + Names.column(left and 0xFF) + ":" + dollar(signs.second, 0x4000) + Names.column(right and 0xFF)
        }
        if (words.isNew) return one(top, left and 0xFF, left, near, base) + ":" + one(bottom, right and 0xFF, right, near, base)
        return one(top and last, left, top, near, base) + ":" + one(bottom and last, right, bottom, near, base)
    }

    private fun list(b: Bytes, from: Int): Pair<String, Int> {
        var at = from + 3
        val columns = if (words.isNew) b.u8(from) + 1 else b.u8(from).let { if (it == 0) 256 else it }
        val rows = b.u16(from + 1) + if (words.isNew) 1 else 0
        if (columns.toLong() * rows > 10_000) throw IOException("Damaged document")
        val text = List(rows) {
            List(columns) {
                when (b.u8(at++)) {
                    1 -> number(b.f64(at)).also { at += 8 }
                    2 -> words.read(b, at, words.isNew).let { (text, next) -> at = next; '"' + text.replace("\"", "\"\"") + '"' }
                    4 -> (if (b.u8(at) != 0) "TRUE" else "FALSE").also { at += 8 }
                    16 -> Words.failure(b.u8(at)).text.also { at += 8 }
                    else -> "".also { at += 8 }
                }
            }.joinToString(",")
        }.joinToString(";", "{", "}")
        return text to at
    }

    private fun number(v: Double) = if (v == Math.rint(v) && Math.abs(v) < 1e15) v.toLong().toString() else NUMBERS.show(v, NumberFormats.GENERAL).text.takeIf { it.toDoubleOrNull() == v } ?: v.toString()

    companion object {
        private val NUMBERS = NumberFormats(Locale.ROOT)
        private val JOINING = listOf("+", "-", "*", "/", "^", "&", "<", "<=", "=", ">=", ">", "<>", " ", ",", ":")

        /** The functions by their numbers, with how many values they are given if that is always the same. A number stands before those that do not follow the last one. */
        private val FUNCTIONS: Map<Int, Pair<String, Int?>> = buildMap {
            var n = 0
            for (word in (
            "COUNT IF ISNA/1 ISERROR/1 SUM AVERAGE MIN MAX ROW COLUMN NA/0 NPV STDEV DOLLAR FIXED SIN/1 COS/1 TAN/1 ATAN/1 PI/0 SQRT/1 EXP/1 LN/1 LOG10/1 ABS/1 INT/1 SIGN/1 ROUND/2 LOOKUP INDEX REPT/2 MID/3 LEN/1 " +
            "VALUE/1 TRUE/0 FALSE/0 AND OR NOT/1 MOD/2 DCOUNT/3 DSUM/3 DAVERAGE/3 DMIN/3 DMAX/3 DSTDEV/3 VAR DVAR/3 TEXT/2 LINEST TREND LOGEST GROWTH 56:PV FV NPER PMT RATE MIRR/3 IRR RAND/0 MATCH DATE/3 TIME/3 " +
            "DAY/1 MONTH/1 YEAR/1 WEEKDAY HOUR/1 MINUTE/1 SECOND/1 NOW/0 AREAS/1 ROWS/1 COLUMNS/1 OFFSET 82:SEARCH TRANSPOSE/1 86:TYPE/1 92:SERIESSUM/4 97:ATAN2/2 ASIN/1 ACOS/1 CHOOSE HLOOKUP VLOOKUP 105:ISREF/1 " +
            "109:LOG 111:CHAR/1 LOWER/1 UPPER/1 PROPER/1 LEFT RIGHT EXACT/2 TRIM/1 REPLACE/4 SUBSTITUTE CODE/1 124:FIND CELL ISERR/1 ISTEXT/1 ISNUMBER/1 ISBLANK/1 T/1 N/1 140:DATEVALUE/1 TIMEVALUE/1 SLN/3 SYD/4 " +
            "DDB 148:INDIRECT 162:CLEAN/1 MDETERM/1 MINVERSE/1 MMULT/2 167:IPMT PPMT COUNTA 183:PRODUCT FACT/1 189:DPRODUCT/3 ISNONTEXT/1 193:STDEVP VARP DSTDEVP/3 DVARP/3 TRUNC ISLOGICAL/1 DCOUNTA/3 204:USDOLLAR " +
            "FINDB SEARCHB REPLACEB/4 LEFTB RIGHTB MIDB/3 LENB/1 ROUNDUP/2 ROUNDDOWN/2 ASC/1 DBCS/1 RANK 219:ADDRESS DAYS360 TODAY/0 VDB 227:MEDIAN SUMPRODUCT SINH/1 COSH/1 TANH/1 ASINH/1 ACOSH/1 ATANH/1 DGET/3 " +
            "244:INFO/1 247:DB 252:FREQUENCY/2 261:ERROR.TYPE/1 269:AVEDEV BETADIST GAMMALN/1 BETAINV BINOMDIST/4 CHIDIST/2 CHIINV/2 COMBIN/2 CONFIDENCE/3 CRITBINOM/3 EVEN/1 EXPONDIST/3 FDIST/3 FINV/3 FISHER/1 " +
            "FISHERINV/1 FLOOR/2 GAMMADIST/4 GAMMAINV/3 CEILING/2 HYPGEOMDIST/4 LOGNORMDIST/3 LOGINV/3 NEGBINOMDIST/3 NORMDIST/4 NORMSDIST/1 NORMINV/3 NORMSINV/1 STANDARDIZE/3 ODD/1 PERMUT/2 POISSON/3 TDIST/3 " +
            "WEIBULL/4 SUMXMY2/2 SUMX2MY2/2 SUMX2PY2/2 CHITEST/2 CORREL/2 COVAR/2 FORECAST/3 FTEST/2 INTERCEPT/2 PEARSON/2 RSQ/2 STEYX/2 SLOPE/2 TTEST/4 PROB DEVSQ GEOMEAN HARMEAN SUMSQ KURT SKEW ZTEST LARGE/2 " +
            "SMALL/2 QUARTILE/2 PERCENTILE/2 PERCENTRANK MODE TRIMMEAN/2 TINV/2 336:CONCATENATE POWER/2 342:RADIANS/1 DEGREES/1 SUBTOTAL SUMIF COUNTIF/2 COUNTBLANK/1 350:ISPMT/4 DATEDIF/3 DATESTRING/1 " +
            "NUMBERSTRING/2 ROMAN 358:GETPIVOTDATA/2 HYPERLINK PHONETIC/1 AVERAGEA MAXA MINA STDEVPA VARPA STDEVA VARA BAHTTEXT/1 THAIDAYOFWEEK/1 THAIDIGIT/1 THAIMONTHOFYEAR/1 THAINUMSOUND/1 THAINUMSTRING/1 " +
            "THAISTRINGLENGTH/1 ISTHAIDIGIT/1 ROUNDBAHTDOWN/1 ROUNDBAHTUP/1 THAIYEAR/1 RTD "
            ).trim().split(' ')) {
                val name = word.substringAfter(':')
                if (':' in word) n = word.substringBefore(':').toInt()
                put(n++, name.substringBefore('/') to name.substringAfter('/', "").toIntOrNull())
            }
        }
    }
}
