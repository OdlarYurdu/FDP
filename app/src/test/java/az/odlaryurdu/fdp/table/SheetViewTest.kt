package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.engine.SearchOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class SheetViewTest {
    private val book = XlsxBook(File("src/androidTest/assets/cedvel.xlsx"), Locale.US)
    private val formats = NumberFormats(Locale.US)
    private fun view(sheet: Sheet, w: Float = 400f, h: Float = 600f) = SheetView(sheet, formats, 1f).apply { resize(w, h) }
    private fun sheet(vararg rows: List<Any?>, merged: List<Area> = emptyList(), looks: List<Look> = listOf(Look())) = Sheet(
        "a", rows.mapIndexed { r, cells -> Row(r, cells.indices.toList().toIntArray(), Array(cells.size) { Cell(cells[it], 0) }, null, false) }, looks, merged = merged,
    )

    @Test fun findsPlacesOnAnAxis() {
        val axis = Axis(1_000_000) { if (it == 3) 0f else 20.25f }
        assertEquals(999_998 * 20.25, axis.start(999_999), 0.0)
        for (i in listOf(0, 1, 2, 4, 5, 77_777, 999_999)) {
            assertEquals(i, axis.at(axis.start(i)))
            assertEquals(i, axis.at(axis.start(i) + 20))
        }
        assertEquals(0, axis.at(-50.0))
        assertEquals(999_999, axis.at(1e9))
        assertTrue(axis.isHidden(3) && !axis.isHidden(4))
        assertEquals(4, axis.next(2, 1))
        assertEquals(2, axis.next(4, -1))
        assertEquals(0, axis.next(0, -1))
    }

    @Test fun staysAtItsPlaceWhileItGrows() {
        val v = view(book.load(2))
        assertEquals(1f, v.zoom)
        v.scrollBy(0f, 9000f)
        val row = v.rowAt(300f)
        val y = v.screenY(row)
        v.zoomBy(1.7f, 200f, y)
        assertEquals(y, v.screenY(row), 0.5f)
        v.zoomBy(100f, 200f, 300f)
        assertEquals(SheetView.MOST_ZOOM, v.zoom)
        v.zoomBy(0.0001f, 200f, 300f)
        assertEquals(SheetView.LEAST_ZOOM, v.zoom)
        // Beyond the end there is nothing to see.
        v.scrollBy(1e9f, 1e9f)
        assertEquals(1f, v.progress)
        assertTrue(v.rowAt(599f) in v.sheet.rowCount..v.sheet.rowCount + 2)
        assertEquals(false to false, v.scrollBy(5f, 5f))
    }

    @Test fun keepsHeadingsInSight() {
        val v = view(book.load(0))
        assertTrue(v.frozenRows == 1 && v.frozenColumns == 2)
        v.scrollBy(150f, 400f)
        assertEquals(v.headHeight, v.screenY(0))
        assertEquals(v.headWidth, v.screenX(0))
        assertEquals(0, v.rowAt(v.headHeight + 2))
        assertTrue(v.rowAt(v.headHeight + v.frozenHeight + 2) > 5)
        // A cell far away comes into sight, and one in sight stays.
        val (dx, dy) = v.wayTo(1, 3)
        v.scrollBy(dx, dy)
        assertTrue(v.screenY(1) >= v.headHeight + v.frozenHeight && v.screenX(3) >= v.headWidth + v.frozenWidth)
        assertEquals(0f to 0f, v.wayTo(1, 3))
        assertEquals(0f to 0f, v.wayTo(0, 0))
        // On a very narrow screen they would leave no room.
        v.resize(120f, 600f)
        assertEquals(0, v.frozenColumns)
    }

    @Test fun cellStaysAboveWhatIsSaidAboutIt() {
        val v = view(book.load(2))
        val row = v.rowAt(590f)
        v.choose(row, 1)
        v.resize(400f, 480f)
        assertTrue(v.screenY(row) + 20 <= 480f && v.screenY(row) > 400f)
    }

    @Test fun choosesAndAddsUp() {
        val v = view(sheet(listOf("a", 0.1, 5.0), listOf("b\tc", 0.2, true), listOf(null, -4.0, "x"), merged = listOf(Area(0, 0, 0, 1), Area(2, 1, 2, 2))))
        v.choose(0, 1)
        assertEquals(Area(0, 0, 0, 1), v.area)
        v.choice = Choice(1, 1, 2, 1)
        assertEquals("B2:C3", v.area.toString())
        v.choice = Choice(0, 1, 0, 1, Choice.Kind.COLUMNS)
        val t = v.totals(v.area!!)
        assertEquals(3, t.numbers)
        assertEquals(-3.7, t.sum, 0.0)
        assertEquals(-4.0 to 0.2, t.least to t.most)
        v.choice = Choice(0, 0, kind = Choice.Kind.ALL)
        assertEquals(8, v.totals(v.area!!).filled)
        assertEquals("a\t0.1\t5\n\"b\tc\"\t0.2\tTRUE\n\t-4\tx", v.copy(v.area!!))
        assertEquals("b\tc", v.copy(Area(1, 0, 1, 0)))
        assertNull(v.copy(Area(0, 0, 100_000, 60), 1000))
        // One step goes past all of a joined cell.
        v.choose(0, 0)
        v.step(0, 1)
        assertEquals(0 to 2, v.choice!!.row to v.choice!!.column)
        assertEquals("0.1  ·  0.1".substringBefore(" "), v.fullText(v.sheet.cell(0, 1), 0, 1))
    }

    @Test fun searchesWhatIsShown() {
        val v = view(sheet(listOf("İstilik", 1234.0), listOf("Istilikölçən", "ılıq"), listOf("çay", "ÇAYLAQ")))
        fun find(q: String, o: SearchOptions = SearchOptions()) = TableModel.search(v, 0, q, o, 100).joinToString(" ") { Names.cell(it.row, it.column) }
        assertEquals("A1 A2", find("istilik", SearchOptions(ignoreDiacritics = true)))
        assertEquals("A1", find("istilik", SearchOptions(ignoreDiacritics = true, wholeWord = true)))
        assertEquals("B1", find("234"))
        assertEquals("A3 B3", find("çay"))
        assertEquals("A3", find("çay", SearchOptions(matchCase = true)))
        assertEquals("", find("cay", SearchOptions(ignoreDiacritics = false)))
        assertEquals("A3 B3", find("cay", SearchOptions(ignoreDiacritics = true)))
    }

    @Test fun printsSheets() {
        val out = File("build/table-pages").apply { mkdirs() }
        val font = { face: String -> Base64.getEncoder().encodeToString(File("src/main/assets/fonts/$face.ttf").readBytes()) }
        for (tab in book.tabs.indices) {
            val page = TablePages.sheet(book.load(tab), formats, book.tabs[tab].name, font) { r, c -> "$r $c" }!!
            File(out, "$tab.html").writeText(page.html)
            File(out, "$tab.size").writeText("${page.width} ${page.height} ${page.margin}")
        }
        val html = TablePages.sheet(sheet(listOf("<b>&", 1e-7), merged = listOf(Area(0, 0, 5, 0))), formats, null, font) { _, _ -> "" }!!.html
        assertTrue(html, "&lt;b&gt;&amp;" in html && "<b>" !in html && "<thead>" !in html)
        assertNull(TablePages.sheet(sheet(listOf(null, " ")), formats, "x", font) { _, _ -> "" })
    }

    @Test fun printsWordsThatAreLongerThanTheirPlace() {
        val long = "Words that are much longer than one place"
        fun html(side: Side, vararg row: Any?) = TablePages.sheet(sheet(row.toList(), looks = listOf(Look(side = side))), formats, null, { "" }) { _, _ -> "" }!!.html
        fun places(html: String) = Regex("<col ").findAll(html).count()
        fun left(html: String) = Regex("margin-left:(-?\\d+)px").find(html)!!.groupValues[1].toInt()
        // The paper goes on as far as the words do.
        val alone = html(Side.LEFT, long)
        assertTrue(alone, places(alone) in 4..8)
        assertEquals(0, left(alone))
        // They begin in the places before them when they stand at the right or in the middle.
        assertTrue(left(html(Side.RIGHT, null, null, null, null, null, long)) < -128)
        assertTrue(left(html(Side.CENTRE, null, null, null, null, null, long)) < -64)
        assertEquals(1, places(html(Side.RIGHT, long)))
        // What is beside them stops them, and thin lines are taken away only below them.
        val stopped = html(Side.LEFT, long, 5.0)
        assertTrue(places(stopped) == 2 && "<i style" !in stopped)
        assertTrue("<i style" in alone)
        // The browsers of older phones do not know ":has".
        assertTrue(" out\"><div" in alone && ":has" !in alone)
        // However long they are, everything else can still be read.
        assertTrue(places(html(Side.LEFT, long.repeat(50))) < 20)
    }

    @Test fun readsPartsWithNamesAsOnWindows() {
        val file = File.createTempFile("names", ".xlsx")
        try {
            ZipFile(File("src/androidTest/assets/cedvel.xlsx")).use { from ->
                ZipOutputStream(file.outputStream()).use { to ->
                    for (e in from.entries()) {
                        to.putNextEntry(ZipEntry(e.name.lowercase().replace('/', '\\')))
                        from.getInputStream(e).use { it.copyTo(to) }
                    }
                }
            }
            val other = XlsxBook(file, Locale.US)
            assertEquals(book.tabs.map { it.name }, other.tabs.map { it.name })
            for (i in book.tabs.indices) assertEquals(book.load(i).rows.map { r -> r.cells.map { it.value.toString() } }, other.load(i).rows.map { r -> r.cells.map { it.value.toString() } })
        } finally {
            file.delete()
        }
    }
}
