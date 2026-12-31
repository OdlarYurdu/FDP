package az.odlaryurdu.fdp.engine.word.old

import az.odlaryurdu.fdp.KnownProblem
import az.odlaryurdu.fdp.R
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Bytes of a file that anyone may have made: reading past their end is an [IOException]. All numbers are little endian. */
internal class Bytes(val data: ByteArray, val start: Int = 0, val size: Int = data.size - start) {
    init {
        if (start < 0 || size < 0 || start > data.size - size) throw IOException("Damaged document")
    }

    private fun at(i: Int, length: Int): Int {
        if (i < 0 || i > size - length) throw IOException("Damaged document")
        return start + i
    }

    fun u8(i: Int) = data[at(i, 1)].toInt() and 0xFF
    fun u16(i: Int) = at(i, 2).let { (data[it].toInt() and 0xFF) or (data[it + 1].toInt() and 0xFF shl 8) }
    fun s16(i: Int) = u16(i).toShort().toInt()
    fun i32(i: Int) = u16(i) or (u16(i + 2) shl 16)
    fun part(from: Int, length: Int): Bytes {
        if (length < 0) throw IOException("Damaged document")
        return Bytes(data, at(from, length), length)
    }
    fun from(i: Int) = part(i, size - i)
    fun utf16(i: Int, letters: Int): String {
        if (letters < 0 || letters > size / 2) throw IOException("Damaged document")
        return String(data, at(i, letters * 2), letters * 2, Charsets.UTF_16LE)
    }
    fun copy() = data.copyOfRange(start, start + size)
}

/** The kind of file that Office kept its documents in before 2007: a small file system with folders and streams. */
internal class CompoundFile(file: File) : Closeable {
    private class Entry(val name: String, val type: Int, val left: Int, val right: Int, val child: Int, val first: Int, val size: Long)

    private val input = RandomAccessFile(file, "r")
    private val sector: Int
    private val small: Int
    private val limit: Int
    private val table: IntArray
    private val smallTable: IntArray
    private val entries: List<Entry>
    private val smallData: ByteArray

    init {
        try {
            val head = Bytes(ByteArray(512).also { input.readFully(it) })
            if (head.i32(0) != -0x1FEE3030) throw IOException("Not a compound file")
            sector = 1 shl head.u16(30).coerceIn(7, 12)
            small = 1 shl head.u16(32).coerceIn(4, 9)
            limit = head.i32(56)
            val most = (input.length() / sector + 1).toInt()
            val places = ArrayList<Int>()
            for (i in 0 until 109) head.i32(76 + 4 * i).let { if (it >= 0) places += it }
            var next = head.i32(68)
            var steps = 0
            while (next >= 0 && steps++ < most) {
                val more = Bytes(read(next))
                for (i in 0 until sector / 4 - 1) more.i32(4 * i).let { if (it >= 0) places += it }
                next = more.i32(sector - 4)
            }
            if (places.size > most) throw IOException("Damaged document")
            table = IntArray(places.size * (sector / 4))
            places.forEachIndexed { n, place ->
                val part = Bytes(read(place))
                for (i in 0 until sector / 4) table[n * (sector / 4) + i] = part.i32(4 * i)
            }
            val folder = Bytes(chain(head.i32(48), Long.MAX_VALUE))
            entries = List(folder.size / 128) { n ->
                val e = folder.part(n * 128, 128)
                Entry(e.utf16(0, (e.u16(64) / 2 - 1).coerceIn(0, 31)), e.u8(66), e.i32(68), e.i32(72), e.i32(76), e.i32(116), e.i32(120).toLong() and 0xFFFFFFFFL)
            }
            if (entries.isEmpty()) throw IOException("Damaged document")
            val links = Bytes(chain(head.i32(60), Long.MAX_VALUE))
            smallTable = IntArray(links.size / 4) { links.i32(4 * it) }
            smallData = if (smallTable.isEmpty()) ByteArray(0) else chain(entries[0].first, entries[0].size)
        } catch (e: Throwable) {
            input.close()
            throw e
        }
    }

    /** The last sector of a file may be cut off. */
    private fun read(n: Int): ByteArray {
        val place = (n + 1L) * sector
        if (n < 0 || place >= input.length()) throw IOException("Damaged document")
        input.seek(place)
        val part = ByteArray(sector)
        input.readFully(part, 0, minOf(sector.toLong(), input.length() - place).toInt())
        return part
    }

    /** All sectors from [first] on, no more than [size] bytes of them. */
    private fun chain(first: Int, size: Long): ByteArray {
        val places = ArrayList<Int>()
        var n = first
        while (n >= 0 && places.size.toLong() * sector < size) {
            if (n >= table.size || places.size > table.size) throw IOException("Damaged document")
            places += n
            n = table[n]
        }
        val length = minOf(size, places.size.toLong() * sector)
        if (length > LARGEST) throw KnownProblem(R.string.too_heavy)
        val all = ByteArray(length.toInt())
        places.forEachIndexed { i, p -> read(p).copyInto(all, i * sector, 0, minOf(sector, all.size - i * sector)) }
        return all
    }

    private fun children(of: Entry): Map<String, Entry> {
        val found = HashMap<String, Entry>()
        val open = arrayListOf(of.child)
        val seen = HashSet<Int>()
        while (open.isNotEmpty()) {
            val n = open.removeAt(open.lastIndex)
            val e = entries.getOrNull(n) ?: continue
            if (!seen.add(n)) continue
            // Some programs write them in small letters only.
            found[e.name.lowercase()] = e
            open += e.left
            open += e.right
        }
        return found
    }

    /** What is in the stream at [path], or null when there is none. */
    fun stream(vararg path: String): Bytes? {
        var e = entries[0]
        for (name in path) e = children(e)[name.lowercase()] ?: return null
        if (e.type != STREAM) return null
        if (e.size >= limit) return Bytes(chain(e.first, e.size))
        if (e.size > smallTable.size.toLong() * small) throw IOException("Damaged document")
        val all = ByteArray(e.size.toInt())
        var n = e.first
        var done = 0
        while (done < all.size) {
            if (n !in smallTable.indices || n.toLong() * small >= smallData.size) throw IOException("Damaged document")
            val some = minOf(small, all.size - done)
            // The last piece may be cut off, like the last sector.
            smallData.copyInto(all, done, n * small, minOf(n * small + some, smallData.size))
            done += some
            n = smallTable[n]
        }
        return Bytes(all)
    }

    override fun close() = input.close()

    private companion object {
        const val STREAM = 2
        const val LARGEST = 200L * 1024 * 1024
    }
}
