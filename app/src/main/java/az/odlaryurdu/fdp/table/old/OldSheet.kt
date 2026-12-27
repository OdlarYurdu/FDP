package az.odlaryurdu.fdp.table.old

import az.odlaryurdu.fdp.engine.word.old.Bytes
import az.odlaryurdu.fdp.table.Anchor
import az.odlaryurdu.fdp.table.Area
import az.odlaryurdu.fdp.table.Cell
import az.odlaryurdu.fdp.table.Chart
import az.odlaryurdu.fdp.table.Compute
import az.odlaryurdu.fdp.table.Conditions
import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.Dress
import az.odlaryurdu.fdp.table.Free
import az.odlaryurdu.fdp.table.Names
import az.odlaryurdu.fdp.table.References
import az.odlaryurdu.fdp.table.Row
import az.odlaryurdu.fdp.table.Sheet
import az.odlaryurdu.fdp.table.Styles
import java.io.IOException
import kotlin.math.roundToInt

/** A thing over the cells as its own record describes it, beside the shape that says where it is. */
internal class OldThing(val number: Int, val kind: Int, val body: Bytes) {
    var words: CharSequence? = null
    var side = 1
    var level = 1
    var chart: Chart? = null
    /** A picture that stands right behind it, in books before Excel 97. */
    var image: Bytes? = null

    /** Whether it is described as before Excel 97. */
    val isOld = body.size >= 4 && (body.u16(0) != 0x15 || body.u16(2) == 0)

    /** Whether somebody has set the tick, for a box or a button to choose with. */
    val isChecked: Boolean get() {
        var at = 0
        while (at + 6 <= body.size) { if (body.u16(at) == 0x12) return body.u16(at + 4) != 0; at += 4 + body.u16(at + 2) }
        return false
    }
}

/** Reads one sheet of an old workbook. [picture] fetches a picture by its number. */
internal class OldSheet(private val all: OldGlobals, private val b: Bytes, private val name: String, private val references: References, private val compute: Compute, private val whole: Boolean, private val picture: (Int) -> az.odlaryurdu.fdp.engine.word.old.OldPicture?) {
    private class Line(val height: Float?, val hidden: Boolean, val look: Int)
    private class Shared(val area: Area, val formula: Bytes, val size: Int)

    private val lines = HashMap<Int, Line>()
    private val cells = java.util.TreeMap<Int, ArrayList<Pair<Int, Cell>>>()
    private var count = 0
    private var cut = false
    private val widths = HashMap<Int, Float>()
    private val columnLooks = HashMap<Int, Int>()
    private var usualWidth = Styles.usualWidth(8, all.digit)
    private var usualHeight = 17f
    private val merged = ArrayList<Area>()
    private var grid = true
    private var frozen = false
    private var pane = 0 to 0
    private val links = HashMap<Long, String>()
    private val notes = HashMap<Long, String>()
    private val noted = ArrayList<Triple<Int, Int, Int>>()
    private val shared = HashMap<Pair<Int, Int>, Shared>()
    private val things = ArrayList<OldThing>()
    private val drawing = java.io.ByteArrayOutputStream()
    private val rules = OldRules(all)

    fun chart(place: Int): Sheet {
        val records = Records(b, place)
        records.next()
        val chart = runCatching { OldChart(all, references).read(records) }.getOrNull()
        return Sheet(name, emptyList(), all.looks, drawings = listOfNotNull(chart?.let { Drawing(Anchor(Free(0f), Free(0f), width = 960f, height = 600f), listOf(Drawing.Part(it))) }), lost = if (chart == null) 1 else 0, isChart = true)
    }

    fun read(place: Int): Sheet {
        val records = Records(b, place)
        if (records.next()?.id != Records.BOF) throw IOException("Damaged document")
        sharedFormulas(place)
        try {
            while (true) {
                val r = records.next() ?: break
                if (r.id == Records.EOF) break
                one(r, records)
            }
        } catch (e: IOException) {
            // What was read before the damage is still worth to be seen.
            if (cells.isEmpty()) throw e
        }
        for ((row, column, id) in noted) things.firstOrNull { it.number == id && it.kind == NOTE }?.words?.let { notes[Sheet.key(row, column)] = it.toString().trim() }
        val rows = (cells.keys + lines.keys).toSortedSet().map { n ->
            val list = cells[n].orEmpty().let { l -> if (l.zipWithNext().all { (a, c) -> a.first < c.first }) l else l.asReversed().distinctBy { it.first }.sortedBy { it.first } }
            val line = lines[n]
            Row(n, IntArray(list.size) { list[it].first }, Array(list.size) { list[it].second }, line?.height, line?.hidden == true, line?.look ?: 0)
        }
        fun sheet(drawings: List<Drawing>, lost: Int, dresses: List<Dress>) = Sheet(name, rows, all.looks, widths, usualWidth, usualHeight, merged, if (frozen) pane.first.coerceIn(0, 100) else 0, if (frozen) pane.second.coerceIn(0, 50) else 0, grid, dresses, notes, links, drawings, emptyMap(), lost, cut, all.since1904, columnLooks)
        val plain = sheet(emptyList(), 0, emptyList())
        if (!whole) return plain
        val shapes = OldShapes(all, picture)
        val drawings = runCatching { shapes.read(Bytes(drawing.toByteArray()), things) }.getOrDefault(emptyList())
        return sheet(drawings, shapes.lost, Conditions(plain, compute).dresses(rules.rules))
    }

    /** Formulas that many cells have in common stand behind the first of them. */
    private fun sharedFormulas(place: Int) {
        val records = Records(b, place)
        var depth = 0
        var at = 0 to 0
        while (true) {
            val r = records.next() ?: return
            when (r.id) {
                Records.BOF -> depth++
                Records.EOF -> if (--depth <= 0) return
                0x06, 0x206, 0x406 -> if (r.body.size >= 4) at = r.body.u16(0) to r.body.u16(2)
                0x4BC, 0xBC -> if (r.body.size > 10) shared[at] = Shared(area(r.body, 0), r.body.from(10), minOf(r.body.u16(8), r.body.size - 10))
                0x221 -> if (r.body.size > 14) shared[at] = Shared(area(r.body, 0), r.body.from(14), minOf(r.body.u16(12), r.body.size - 14))
            }
        }
    }

    private fun area(b: Bytes, at: Int) = Area(b.u16(at), b.u8(at + 4), b.u16(at + 2), b.u8(at + 5))

    private fun put(row: Int, column: Int, look: Int, value: Any?, formula: String? = null) {
        if (count >= OldBook.MOST_CELLS) { cut = true; return }
        if (column >= Names.MOST_COLUMNS) return
        count++
        cells.getOrPut(row) { ArrayList() } += column to Cell(value.let { if (it is CharSequence && it.isEmpty()) null else it }, look, formula)
    }

    private fun one(r: Record, records: Records) {
        val x = r.body
        when (r.id) {
            0x208 -> {
                val flags = x.i32(12)
                val height = x.u16(6)
                lines[x.u16(0)] = Line(if (height and 0x8000 != 0 || flags and 0x40 == 0 && height == 0) null else height * PX_PER_TWIP, flags and 0x20 != 0, if (flags and 0x80 != 0) flags shr 16 and 0xFFF else 0)
            }
            0x225 -> usualHeight = ((if (x.size >= 4) x.u16(2) else x.u16(0)) * PX_PER_TWIP).coerceIn(4f, 546f)
            0x55 -> usualWidth = Styles.usualWidth(x.u16(0), all.digit)
            0x99 -> usualWidth = width(x.u16(0))
            0x7D -> {
                val from = x.u16(0)
                val to = minOf(x.u16(2), 255)
                val w = if (x.u16(8) and 1 != 0) 0f else width(x.u16(4))
                val look = x.u16(6)
                for (c in from..to) { widths[c] = w; if (look != 15 && look != 0) columnLooks[c] = look }
            }
            0x27E, 0x7E -> put(x.u16(0), x.u16(2), x.u16(4), short(x.i32(6)))
            0xBD -> for (i in 0 until (x.size - 6) / 6) put(x.u16(0), x.u16(2) + i, x.u16(4 + i * 6), short(x.i32(6 + i * 6)))
            0x203, 0x03 -> put(x.u16(0), x.u16(2), x.u16(4), x.f64(6))
            0xFD -> put(x.u16(0), x.u16(2), x.u16(4), all.texts.getOrNull(x.i32(6)))
            0x204, 0x04 -> put(x.u16(0), x.u16(2), x.u16(4), all.words.read(x, 6, true).first)
            0xD6 -> {
                val (s, next) = all.words.read(x, 6, true)
                val runs = if (next >= x.size) emptyList() else if (all.isNew) List(x.u16(next)) { x.u16(next + 2 + it * 4) to x.u16(next + 4 + it * 4) } else List(x.u8(next)) { x.u8(next + 1 + it * 2) to x.u8(next + 2 + it * 2) }
                put(x.u16(0), x.u16(2), x.u16(4), all.rich(s, runs))
            }
            0x205, 0x05 -> put(x.u16(0), x.u16(2), x.u16(4), if (x.u8(7) != 0) Words.failure(x.u8(6)) else x.u8(6) != 0)
            0x201, 0x01 -> put(x.u16(0), x.u16(2), x.u16(4), null)
            0xBE -> for (i in 0 until (x.size - 6) / 2) put(x.u16(0), x.u16(2) + i, x.u16(4 + i * 2), null)
            0x06, 0x206, 0x406 -> formula(x, records)
            0xE5 -> for (i in 0 until minOf(x.u16(0), (x.size - 2) / 8)) { val a = Area(x.u16(2 + i * 8), x.u16(6 + i * 8), x.u16(4 + i * 8), x.u16(8 + i * 8)); if (!a.isOne && a.bottom >= a.top && a.right >= a.left && merged.size < 20_000) merged += a }
            0x23E -> { val flags = x.u16(0); grid = flags and 2 != 0; frozen = flags and 8 != 0 }
            0x41 -> pane = x.u16(2) to x.u16(0)
            0x1B8 -> runCatching { link(x) }
            0x1C -> if (all.isNew) noted += Triple(x.u16(0), x.u16(2), x.u16(6)) else note(x)
            0xEC -> r.parts.forEach { drawing.write(it.data, it.start, it.size) }
            0x5D -> thing(r, records)
            0x1B6 -> if (things.isNotEmpty() && x.size >= 14) {
                val t = things.last()
                val (letters, runs) = x.u16(10) to x.u16(12)
                t.side = x.u16(0) shr 1 and 7
                t.level = x.u16(0) shr 4 and 7
                if (letters > 0 && r.parts.size > 1) runCatching {
                    val p = Pieces(r.parts.drop(1))
                    val s = p.letters(letters, p.u8() and 1 != 0)
                    t.words = all.rich(s, List(runs / 8) { (p.u16() to p.u16()).also { p.skip(4) } }.dropLast(1))
                }
                for (extra in r.parts.drop(3)) drawing.write(extra.data, extra.start, extra.size)
            }
            0x1B0, 0x1B1, 0x879, 0x87A, 0x87B -> runCatching { rules.read(r) }
            // A chart that lies on the sheet stands right behind its frame.
            Records.BOF -> if (x.u16(2) == 0x20 && whole) {
                val chart = runCatching { OldChart(all, references).read(records) }.getOrNull()
                things.lastOrNull()?.chart = chart
            } else skip(records)
        }
    }

    private fun skip(records: Records) {
        var depth = 1
        while (depth > 0) when ((records.next() ?: return).id) { Records.BOF -> depth++; Records.EOF -> depth-- }
    }

    private fun width(parts: Int) = (parts / 256f * all.digit).roundToInt().toFloat().coerceIn(0f, 1800f)

    /** Numbers that fit are packed into four bytes. */
    private fun short(v: Int): Double {
        val n = if (v and 2 != 0) (v shr 2).toDouble() else Double.fromBits(v.toLong() and 0xFFFFFFFCL shl 32).let { if (it.isFinite()) it else 0.0 }
        return if (v and 1 != 0) n / 100 else n
    }

    private fun formula(x: Bytes, records: Records) {
        val row = x.u16(0)
        val column = x.u16(2)
        val behind = x.from(22)
        val size = minOf(x.u16(20), behind.size)
        val same = all.formulas.sameAs(behind, size)
        val text = if (same == null) all.formulas.text(behind, size) else shared[same]?.let { s -> all.formulas.text(s.formula, s.size, OldFormulas.Base(row, column)) }
        val value: Any? = if (x.u16(12) != 0xFFFF) x.f64(6) else when (x.u8(6)) {
            0 -> {
                // The words come in a record of their own, sometimes behind that of a formula for many cells.
                while (records.peek()?.id in BETWEEN) records.next()
                records.peek()?.takeIf { it.id == 0x207 || it.id == 0x07 }?.let { r ->
                    records.next()
                    if (all.isNew) Pieces(r.parts).let { p -> val n = p.u16(); if (n == 0) "" else p.letters(n, p.u8() and 1 != 0) } else all.words.read(r.body, 0, true).first
                }
            }
            1 -> x.u8(8) != 0
            2 -> Words.failure(x.u8(8))
            else -> null
        }
        put(row, column, x.u16(4), value, text)
    }

    private fun thing(r: Record, records: Records) {
        val x = r.body
        val t = OldThing(if (x.size >= 8) x.u16(6) else 0, if (x.size >= 8) x.u16(4) else 0, x)
        if (things.size < 5000) things += t
        for (extra in r.parts.drop(1)) drawing.write(extra.data, extra.start, extra.size)
        if (t.isOld && t.kind == PICTURE && records.peek()?.id == 0x7F) records.next()?.let { i ->
            val out = java.io.ByteArrayOutputStream()
            i.parts.forEach { out.write(it.data, it.start, it.size) }
            t.image = Bytes(out.toByteArray())
        }
    }

    /** Notes of books before Excel 97, which are cut into pieces when they are long. */
    private fun note(x: Bytes) {
        val again = x.u16(0) == 0xFFFF
        val s = all.words.plain(x, 6, minOf(x.u16(4), x.size - 6)).first
        val key = if (again) lastNote ?: return else Sheet.key(x.u16(0), x.u16(2))
        notes[key] = (if (again) notes[key].orEmpty() else "") + s
        lastNote = key
    }

    private var lastNote: Long? = null

    private fun link(x: Bytes) {
        var at = 32
        val flags = x.i32(28)
        fun words() { at += 4 + x.i32(at) * 2 }
        if (flags and 0x10 != 0) words()
        if (flags and 0x80 != 0) words()
        if (flags and 1 == 0) return
        val address = if (flags and 0x100 != 0) x.utf16(at + 4, x.i32(at)) else if (x.i32(at) == 0x79EAC9E0) x.utf16(at + 20, x.i32(at + 16) / 2) else return
        val area = Area(x.u16(0), x.u16(4), x.u16(2), x.u16(6))
        links[Sheet.key(area.top, area.left)] = address.substringBefore('\u0000')
    }

    companion object {
        const val PICTURE = 8
        const val NOTE = 25
        private const val PX_PER_TWIP = 4f / 60
        private val BETWEEN = setOf(0x4BC, 0xBC, 0x221, 0x236, 0x23C)
    }
}
