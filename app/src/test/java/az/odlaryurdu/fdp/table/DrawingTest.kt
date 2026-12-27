package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.table.old.OldBook
import az.odlaryurdu.fdp.table.old.OldBookTooOld
import az.odlaryurdu.fdp.text.TextPages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.random.Random

/** Charts, pictures and shapes over the cells, and the workbooks of the old Excel. */
class DrawingTest {
    @get:Rule val folder = TemporaryFolder()

    private val new = File("src/androidTest/assets/diaqram.xlsx")
    private val old = File("src/androidTest/assets/kohne.xls")
    private val formats = NumberFormats(Locale.US)
    private fun pages(s: Sheet) = TablePages.sheet(s, formats, s.name, { "" }) { r, c -> "$r $c" }?.html
    private fun svg(draw: (Pen) -> Unit) = StringBuilder().also { draw(SvgPen(it, "a", HashSet(), { t, l -> t.length * l.size })) }.toString()

    @Test fun readsDrawings() {
        val book = XlsxBook(new, Locale.US)
        val s = book.load(0)
        assertEquals(0, s.lost)
        assertEquals(listOf("Gəlir, ₼", "May ayında pay", "Satış, kq"), s.drawings.mapNotNull { it.chart?.label }.sorted())
        val sales = s.drawings.first { it.chart?.label == "Satış, kq" }.chart!!
        assertEquals(listOf("Karp", "Nərə", "Forel"), sales.groups.flatMap { it.series }.map { it.name })
        assertEquals(1, s.drawings.count { d -> d.parts.any { it.content is Picture } })
        assertEquals(1, s.drawings.count { d -> d.parts.any { it.content is Figure } })
        val last = book.load(2)
        assertTrue(last.isChart && last.drawings.single().chart != null)

        // A finger on a column reads it.
        val drawer = ChartDrawer(SvgPen(StringBuilder(), "a", HashSet(), { t, l -> t.length * l.size * 0.5f }), sales, 400f, 300f, formats)
        drawer.draw()
        assertEquals(18, drawer.marks.size)
        assertEquals(Triple("Karp", "Yanvar", "420"), drawer.say(drawer.marks.first()))
        assertEquals(0xFF5B3FD6.toInt(), drawer.colour(drawer.marks.first()))
    }

    @Test fun opensWhatLiesOverTheCells() {
        val s = XlsxBook(new, Locale.US).load(0)
        val v = SheetView(s, formats, 1f).apply { resize(3000f, 2000f) }
        fun middle(d: Drawing) = d.anchor.box(v.columns, v.rows).let { v.headWidth + (it.x + it.width / 2).toFloat() to v.headHeight + (it.y + it.height / 2).toFloat() }
        assertEquals(4, v.drawingsInSight().size)
        for (d in s.drawings) middle(d).let { (x, y) -> assertEquals(d.takeIf { it.opens }, v.drawingAt(x, y)) }
        assertNull(v.drawingAt(v.headWidth + 5, v.headHeight + 5))
        // One can go to the end of what lies beyond the last cell.
        assertTrue(v.columns.count >= s.drawings.maxOf { it.anchor.last.second })
    }

    @Test fun drawsLooksOfCells() {
        val s = XlsxBook(new, Locale.US).load(1)
        assertEquals(90, s.look(s.cell(0, 1), 0, 1).turn)
        assertEquals(45, s.look(s.cell(0, 4), 0, 4).turn)
        assertEquals(listOf("qırmızı", "maili"), (s.cell(1, 0)!!.value as Rich).run { runs.mapIndexed { i, r -> toString().substring(r.start, runs.getOrNull(i + 1)?.start ?: length) }.filter { it.trim() in setOf("qırmızı", "maili") } })
        assertTrue(s.look(s.cell(3, 0), 3, 0).shrink && s.look(s.cell(4, 0), 4, 0).across)
        assertTrue(s.look(s.cell(5, 1), 5, 1).bottom!!.double)
        assertNotNull(s.look(s.cell(5, 2), 5, 2).falling)
        for (r in 7..9) assertNotNull("Row $r", s.look(s.cell(r, 1), r, 1).mark)
        // Below zero the bar goes to the other side.
        val bars = (1..5).map { s.look(s.cell(10, it), 10, it) }
        assertTrue(bars[1].barFrom < bars[0].barFrom && bars[1].barColour != bars[0].barColour)
        assertEquals(3, s.sparks.size)
        val page = pages(s)!!
        for (part in listOf("rotate(-45deg)", "writing-mode:vertical-rl", "colspan=\"3\"", "vertical-align:sub", "double")) assertTrue(part, part in page)
    }

    @Test fun fillsTheRoomBetweenSignAndNumber() {
        val a = formats.show(1234.5, "_($* #,##0.00_)")
        assertTrue(a.text, a.text.take(a.gap).trim() == "$" && a.text.drop(a.gap).trim() == "1,234.50")
        assertEquals(-1, formats.show(1234.5, "0.00").gap)
    }

    @Test fun printsDrawings() {
        val book = XlsxBook(new, Locale.US)
        val first = pages(book.load(0))!!
        assertEquals(5, Regex("<svg ").findAll(first).count())
        assertTrue("data:image/png;base64," in first && "class=\"one\"" in first && "Hovuzlar" in first)
        assertTrue("Bütün balıqlar" in pages(book.load(2))!!)
        // Whatever a file says cannot become a part of the page.
        val chart = Chart(emptyList(), title = Chart.Title(Lines.of("<script>\"&", Letters())))
        assertFalse("<script>" in svg { ChartDrawer(it, chart, 100f, 100f, formats).draw() })
    }

    @Test fun keepsWholeWhatStandsAtTheEdge() {
        val look = Chart.Part(Ground(0xFF5B3FD6.toInt()), null)
        fun drawn(c: Chart): Pair<ChartDrawer, String> { val out = StringBuilder(); return ChartDrawer(SvgPen(out, "a", HashSet(), { t, l -> t.length * l.size * 0.5f }), c, 400f, 300f, formats).also { it.draw() } to out.toString() }
        // Months take their whole width at both ends, so no column is cut in two.
        val months = List(12) { 42005.0 + it * 30.4 }
        val sales = Chart.Series(0, "a", listOf(months), "mmm", List(12) { 5.0 }, "0", look)
        val bars = drawn(Chart(listOf(Chart.Group(Chart.Kind.COLUMN, listOf(sales), x = 1, y = 2)), listOf(Chart.Ruler(1, Chart.Ruler.Kind.DATES, 'b', days = "months"), Chart.Ruler(2, Chart.Ruler.Kind.VALUES, 'l')))).first
        val boxes = bars.marks.map { it.box!! }
        assertEquals(12, boxes.size)
        assertTrue(boxes.all { abs(it[2] - it[0] - (boxes[5][2] - boxes[5][0])) < 0.1f } && boxes[0][0] > 0 && boxes[11][2] < 400)
        // Words of a slice stand where somebody has put them, white on what is dark, and are tied to it.
        val tags = Chart.Tags(null, mapOf(0 to Chart.Tag(true, letters = Letters(10f), moved = floatArrayOf(0.7f, 0.1f), placed = true), 1 to Chart.Tag(true, where = "ctr", letters = Letters(10f))))
        val pie = drawn(Chart(listOf(Chart.Group(Chart.Kind.PIE, listOf(Chart.Series(0, "a", listOf(listOf("x", "y")), "", listOf(31.0, 69.0), "0", look, tags = tags)))), ground = Ground(Styles.WHITE))).second
        fun word(s: String) = Regex("<text x=\"([\\d.]+)\" y=\"([\\d.]+)\"[^>]*fill=\"([^\"]+)\"[^>]*>$s<").find(pie)!!.groupValues
        assertTrue(pie, word("31").let { it[1].toFloat() in 279f..281f && it[2].toFloat() in 30f..46f })
        assertTrue(pie, word("69")[3].lowercase() in setOf("#fff", "#ffffff", "white"))
    }

    @Test fun readsOldWorkbooks() {
        assertTrue(OldBook.isOldBook(old) && !OldBook.isOldBook(new) && !OldBook.isOldBook(File("src/androidTest/assets/teqdimat.ppt")))
        val book = OldBook(old, Locale.US)
        val same = XlsxBook(new, Locale.US)
        assertEquals(same.tabs.map { it.name }, book.tabs.map { it.name })
        val s = book.load(0)
        val other = same.load(0)
        for (r in 0..8) for (c in 0..4) {
            assertEquals("$r $c", other.cell(r, c)?.value?.toString(), s.cell(r, c)?.value?.toString())
            assertEquals("$r $c", other.cell(r, c)?.formula, s.cell(r, c)?.formula)
        }
        assertEquals(other.look(other.cell(2, 0), 2, 0).fill, s.look(s.cell(2, 0), 2, 0).fill)
        assertEquals(listOf("Gəlir, ₼", "May ayında pay", "Satış, kq"), s.drawings.mapNotNull { it.chart?.label }.sorted())
        assertNotNull(s.drawings.firstNotNullOf { d -> d.parts.firstOrNull { it.content is Picture } }.let { (it.content as Picture).bytes() })
        assertEquals(90, book.load(1).run { look(cell(0, 1), 0, 1).turn })
        val ancient = folder.newFile().apply { writeBytes(byteArrayOf(9, 4, 6, 0, 0, 0, 16, 0, 0, 0)) }
        assertTrue(OldBook.isOldBook(ancient))
        assertThrows(OldBookTooOld::class.java) { OldBook(ancient) }
    }

    /** Many programs give their web pages and texts the extension of a workbook. */
    @Test fun knowsTablesThatPretend() {
        fun kind(text: String) = TextPages.kindOf(folder.newFile().apply { writeText(text) }, "Hesab.xls")
        assertEquals("html", kind("\uFEFF<html xmlns:x=\"urn\"><body><table><tr><td>1"))
        assertEquals("html", kind("\n<TABLE border=1><tr>"))
        assertEquals("tsv", kind("Ad\tMəbləğ\nA\t5"))
        assertEquals("csv", kind("Ad;Məbləğ\nA;5"))
        assertNull(kind("<?xml version=\"1.0\"?><Workbook/>"))
        assertNull(TextPages.kindOf(old, "a.xls"))
    }

    /** A red rectangle, as Windows keeps drawings. */
    private fun metafile(): ByteArray = ByteBuffer.allocate(400).order(ByteOrder.LITTLE_ENDIAN).run {
        fun record(id: Int, vararg words: Int) { putInt(id); putInt(8 + words.size * 4); words.forEach(::putInt) }
        val head = IntArray(23).also { it[2] = 100; it[3] = 50; it[6] = 2646; it[7] = 1323; it[8] = 0x464D4520; it[9] = 0x10000; it[16] = 1000; it[17] = 1000; it[18] = 265; it[19] = 265 }
        record(1, *head.copyOf(23))
        record(39, 1, 0, 0x0000FF, 0)
        record(37, 1)
        record(43, 10, 5, 90, 45)
        record(14, 0, 16, 20)
        array().copyOf(position())
    }

    @Test fun drawsMetafiles() {
        val m = Metafile.of(metafile())!!
        val out = svg { m.draw(it, 200f, 100f) }
        assertTrue(out, "#ff0000" in out.lowercase())
        assertNull(Metafile.of("This is no drawing".toByteArray()))
    }

    @Test(timeout = 60_000) fun damagedDrawingsAreHarmless() {
        val random = Random(7)
        fun hurt(b: ByteArray) = b.copyOf().also { c -> repeat(random.nextInt(1, 12)) { c[random.nextInt(c.size)] = listOf(0, -1, 0x7F, random.nextInt()).random(random).toByte() } }
        fun look(book: Book) { for (i in book.tabs.indices) book.load(i).let { s -> pages(s); SheetView(s, formats, 1f).apply { resize(500f, 500f); fitScreen(); drawingsInSight() } } }
        val f = folder.newFile()
        val bytes = old.readBytes()
        val parts = ZipFile(new).use { zip -> zip.entries().asSequence().associate { it.name to zip.getInputStream(it).readBytes() } }
        val drawn = parts.keys.filter { "charts/" in it || "drawings/" in it || "media/" in it }
        repeat(250) {
            try {
                f.writeBytes(hurt(bytes))
                look(OldBook(f, Locale.US))
            } catch (_: IOException) {
                // That is what the app can tell.
            }
            try {
                val one = drawn.random(random)
                ZipOutputStream(f.outputStream()).use { zip -> for ((name, b) in parts) { zip.putNextEntry(ZipEntry(name)); zip.write(if (name == one) hurt(b) else b) } }
                look(XlsxBook(f, Locale.US))
            } catch (_: IOException) {
                // As above.
            }
            try { Metafile.of(hurt(metafile()))?.let { m -> svg { m.draw(it, 100f, 100f) } } } catch (_: IOException) { }
        }
    }
}
