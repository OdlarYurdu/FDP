package az.odlaryurdu.fdp.table.old

import az.odlaryurdu.fdp.engine.word.old.Bytes
import az.odlaryurdu.fdp.table.Failure
import java.io.IOException
import java.nio.charset.Charset
import java.security.MessageDigest

/** The workbook is protected with a password. */
class OldBookLocked : IOException("The workbook is protected with a password")

/** The workbook was made by an Excel before 1993. */
class OldBookTooOld : IOException("The workbook is too old")

internal fun Bytes.u32(i: Int) = i32(i).toLong() and 0xFFFFFFFFL
/** What is no number or beyond all measure can only be damage. */
internal fun Bytes.f64(i: Int) = Double.fromBits(u32(i) or (u32(i + 4) shl 32)).let { if (it.isFinite()) it else 0.0 }

/** One record of a workbook, with those that only go on where it was full. */
internal class Record(val id: Int, val place: Int, val parts: List<Bytes>) {
    val body get() = parts[0]
}

/** Goes from record to record. */
internal class Records(private val all: Bytes, private var at: Int) {
    private val waiting = ArrayDeque<Record>()

    fun peek(): Record? = waiting.firstOrNull() ?: read()?.also(waiting::addLast)
    fun next(): Record? = waiting.removeFirstOrNull() ?: read()

    private fun read(): Record? {
        if (at + 4 > all.size) return null
        val place = at
        val id = all.u16(at)
        val parts = arrayListOf(body())
        // Drawings and words go on after other records too, which is seen by whoever reads them.
        while (at + 4 <= all.size && all.u16(at) == CONTINUE) parts += body()
        return Record(id, place, parts)
    }

    private fun body(): Bytes {
        val size = minOf(all.u16(at + 2), all.size - at - 4)
        return all.part(at + 4, size).also { at += 4 + size }
    }

    companion object {
        const val CONTINUE = 0x3C
        const val BOF = 0x809
        const val EOF = 0x0A
    }
}

/** Reads one thing after the other out of a record and those that it goes on in. */
internal class Pieces(private val parts: List<Bytes>, private var at: Int = 0) {
    private var n = 0
    val hasMore: Boolean get() { settle(); return n < parts.size }

    private fun settle() {
        while (n < parts.size && at >= parts[n].size) { at -= parts[n].size; n++ }
    }

    fun u8(): Int {
        settle()
        return (parts.getOrNull(n) ?: throw IOException("Damaged document")).u8(at++)
    }
    fun u16() = u8() or (u8() shl 8)
    fun i32() = u16() or (u16() shl 16)
    fun skip(bytes: Int) {
        if (bytes < 0) throw IOException("Damaged document")
        at += bytes
        settle()
    }

    /** Letters, which begin with a new sign for their width in each record. */
    fun letters(count: Int, wideAtFirst: Boolean): String {
        val out = StringBuilder(minOf(count, 32_768))
        var wide = wideAtFirst
        while (out.length < count) {
            if (n < parts.size && at >= parts[n].size) {
                settle()
                wide = u8() and 1 != 0
            }
            val part = parts.getOrNull(n) ?: throw IOException("Damaged document")
            val some = minOf(count - out.length, (part.size - at) / if (wide) 2 else 1)
            if (some <= 0) throw IOException("Damaged document")
            if (wide) { out.append(part.utf16(at, some)); at += some * 2 } else { for (i in 0 until some) out.append(part.u8(at + i).toChar()); at += some }
        }
        return out.toString()
    }
}

/** The words of a workbook: since Excel 97 in Unicode, before that in the letters of one country. */
internal class Words(val isNew: Boolean, private val letters: Charset) {
    /** A text at [at] and the place behind it. [long] says that its length takes two bytes. */
    fun read(b: Bytes, at: Int, long: Boolean): Pair<String, Int> {
        val count = if (long) b.u16(at) else b.u8(at)
        return plain(b, at + if (long) 2 else 1, count)
    }

    /** [count] letters at [at], where new workbooks have a sign for the width first. */
    fun plain(b: Bytes, at: Int, count: Int): Pair<String, Int> {
        if (!isNew) return b.part(at, count).let { String(it.data, it.start, it.size, letters) } to at + count
        if (count == 0) return "" to minOf(at + 1, b.size)
        return if (b.u8(at) and 1 != 0) b.utf16(at + 1, count) to at + 1 + count * 2
        else b.part(at + 1, count).let { String(it.data, it.start, it.size, Charsets.ISO_8859_1) } to at + 1 + count
    }

    companion object {
        /** By the number that Windows has for the letters of a country. */
        fun letters(page: Int): Charset = runCatching { Charset.forName(when (page) { 10000, 0x8000 -> "x-MacRoman"; 0x8001 -> "windows-1252"; 932 -> "windows-31j"; 936 -> "GBK"; 949 -> "x-windows-949"; 950 -> "Big5"; 367 -> "US-ASCII"; in 1250..1258, 874 -> "windows-$page"; else -> "IBM$page" }) }.getOrDefault(Charset.forName("windows-1252"))

        val FAILURES = mapOf(0x00 to "#NULL!", 0x07 to "#DIV/0!", 0x0F to "#VALUE!", 0x17 to "#REF!", 0x1D to "#NAME?", 0x24 to "#NUM!", 0x2A to "#N/A", 0x2B to "#GETTING_DATA")
        fun failure(code: Int) = Failure(FAILURES[code] ?: "#N/A")
    }
}

/** Opens workbooks that Excel has locked with the password that it uses when nobody has set one. What is locked that way can be read by everyone. */
internal object Unlocking {
    private const val USUAL = "VelvetSweatshop"
    private const val FILEPASS = 0x2F
    private const val BLOCK = 1024
    /** Records that are never locked. */
    private val OPEN = setOf(Records.BOF, FILEPASS, 0xE1, 0x138, 0x194, 0x195, 0x196)

    /** The same bytes, or readable ones if they were locked. */
    fun open(all: Bytes): Bytes {
        var at = 0
        while (at + 4 <= all.size) {
            val id = all.u16(at)
            val size = all.u16(at + 2)
            if (id == FILEPASS) return open(all, all.part(at + 4, minOf(size, all.size - at - 4)))
            // It stands near the beginning, before the first sheet.
            if (id == 0x85 || id == Records.EOF) return all
            at += 4 + size
        }
        return all
    }

    private fun open(all: Bytes, pass: Bytes): Bytes {
        if (pass.size < 6 || pass.u16(0) != 1) throw OldBookLocked()
        val key: (Int) -> ByteArray
        val sure: ByteArray
        val proof: ByteArray
        val sum: String
        if (pass.u16(2) == 1) {
            sum = "MD5"
            val salt = pass.part(6, 16).copy()
            sure = pass.part(22, 16).copy()
            proof = pass.part(38, 16).copy()
            val first = digest(sum, USUAL.toByteArray(Charsets.UTF_16LE)).copyOf(5)
            val again = MessageDigest.getInstance(sum)
            repeat(16) { again.update(first); again.update(salt) }
            val base = again.digest().copyOf(5)
            key = { block -> digest(sum, base + number(block)) }
        } else {
            sum = "SHA-1"
            val size = pass.i32(10)
            val bits = pass.i32(14 + 16).let { if (it == 0) 40 else it }
            if (pass.i32(14 + 8) != 0x6801 || bits !in 40..128) throw OldBookLocked()
            val rest = pass.from(14 + size)
            val salt = rest.part(4, 16).copy()
            sure = rest.part(20, 16).copy()
            proof = rest.part(40, 20).copy()
            val base = digest(sum, salt + USUAL.toByteArray(Charsets.UTF_16LE))
            key = { block -> digest(sum, base + number(block)).copyOf(bits / 8).let { if (bits == 40) it.copyOf(16) else it } }
        }
        val check = Stream(key(0))
        val a = ByteArray(sure.size) { check.next(sure[it]) }
        val b = ByteArray(proof.size) { check.next(proof[it]) }
        if (!digest(sum, a).contentEquals(b)) throw OldBookLocked()

        val out = all.copy()
        var at = 0
        var block = -1
        var stream = check
        var done = 0
        fun byte(i: Int): Byte {
            if (i / BLOCK != block) { block = i / BLOCK; stream = Stream(key(block)); done = block * BLOCK }
            while (done < i) { stream.next(0); done++ }
            done++
            return stream.next(out[i])
        }
        while (at + 4 <= out.size) {
            val id = all.u16(at)
            val end = minOf(at + 4 + all.u16(at + 2), out.size)
            if (id !in OPEN) for (i in at + 4 + (if (id == 0x85) 4 else 0) until end) out[i] = byte(i)
            at = end
        }
        return Bytes(out)
    }

    private fun digest(name: String, of: ByteArray) = MessageDigest.getInstance(name).digest(of)
    private fun number(n: Int) = ByteArray(4) { (n shr 8 * it).toByte() }

    /** RC4, which these workbooks are locked with. */
    private class Stream(key: ByteArray) {
        private val s = IntArray(256) { it }
        private var i = 0
        private var j = 0

        init {
            var k = 0
            for (n in 0..255) { k = k + s[n] + (key[n % key.size].toInt() and 0xFF) and 0xFF; s[n] = s[k].also { s[k] = s[n] } }
        }

        fun next(of: Byte): Byte {
            i = i + 1 and 0xFF
            j = j + s[i] and 0xFF
            s[i] = s[j].also { s[j] = s[i] }
            return (of.toInt() xor s[s[i] + s[j] and 0xFF]).toByte()
        }
    }
}
