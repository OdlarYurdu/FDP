package az.odlaryurdu.fdp.table

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class TableTest {
    @get:Rule val folder = TemporaryFolder()

    private val demo = File("src/androidTest/assets/cedvel.xlsx")
    private val formats = NumberFormats(Locale.US)
    private fun show(value: Any?, format: String) = formats.show(value, format).text

    @Test fun namesCells() {
        assertEquals("A1 Z1 AA10 XFD1048576", listOf(0 to 0, 0 to 25, 9 to 26, 1048575 to 16383).joinToString(" ") { Names.cell(it.first, it.second) })
        for (n in listOf(0, 25, 26, 701, 702, 16383)) assertEquals(0 to n, Names.parse(Names.column(n) + "1"))
        assertEquals(4 to 1, Names.parse("\$B\$5"))
        for (bad in listOf("", "B", "5", "B0", "XFE1", "A1048577", "B5x", "AAAA1")) assertNull(bad, Names.parse(bad))
        assertEquals(Area(0, 1, 4, 3), Names.area("D5:B1"))
        assertEquals("SUM(B3:\$A3)+C\$1&\"A1\"+'A1'!C4+LOG10(C3)", Formulas.moved("SUM(A1:\$A1)+B\$1&\"A1\"+'A1'!B2+LOG10(B1)", 2, 1))
    }

    @Test fun writesNumbersLikeExcel() {
        for ((value, format, text) in listOf(
            Triple(1234.5, "General", "1234.5"), Triple(1 / 3.0, "General", "0.333333333"), Triple(-5.0, "General", "-5"), Triple(6.02214e23, "General", "6.02214E+23"), Triple(0.1 + 0.2, "General", "0.3"),
            Triple(123456789012.0, "General", "1.23457E+11"), Triple(1234.5, "0", "1235"), Triple(0.5, "#.##", ".5"), Triple(0.0, "#,##0.00", "0.00"), Triple(1234567.891, "#,##0.00", "1,234,567.89"),
            Triple(-1234.5, "#,##0.0;(#,##0.0)", "(1,234.5)"), Triple(0.0, "0;-0;\"yox\"", "yox"), Triple(0.1234, "0.0%", "12.3%"), Triple(-0.001, "0.00", "0.00"), Triple(-0.005, "0.00", "-0.01"),
            Triple(12345678.0, "#,##0,", "12,346"), Triple(1500000.0, "0.0,,\" M\"", "1.5 M"), Triple(501234567.0, "000-000-00-00", "050-123-45-67"), Triple(5.0, "000", "005"),
            Triple(12345.0, "0.00E+00", "1.23E+04"), Triple(0.00012345, "0.00E+00", "1.23E-04"), Triple(9.999, "0.0E+0", "1.0E+1"), Triple(12345.0, "##0.0E+0", "12.3E+3"),
            Triple(2.375, "# ?/?", "2 3/8"), Triple(0.5, "# ?/?", "1/2"), Triple(3.0, "# ??/??", "3      "), Triple(1.99, "# ?/?", "2    "), Triple(25.0, "#,##0.00 \"₼\"", "25.00 ₼"), Triple(5.0, "[$€-407] 0.0", "€ 5.0"),
            Triple(150.0, "[>=100]\"çox\";[<100]\"az\"", "çox"), Triple(-7.0, "[>=100]0.0;0", "-7"), Triple(3.0, ";;;", ""), Triple(3.0, "\"№\"General", "№3"),
        )) assertEquals("$value as $format", text, show(value, format))
        assertEquals("salam!", show("salam", "0;-0;0;@\"!\""))
        assertEquals("salam", show("salam", "0.00"))
        assertEquals("TRUE", show(true, "0"))
        assertEquals(0xFFFF0000.toInt(), formats.show(-1.0, "0;[Red]-0").colour)
        assertEquals("1.234,50", NumberFormats(Locale.GERMANY).show(1234.5, "#,##0.00").text)
    }

    @Test fun writesDatesLikeExcel() {
        val noon = 46383.5868055556
        for ((value, format, text) in listOf(
            Triple(noon, "dd.mm.yyyy hh:mm", "27.12.2026 14:05"), Triple(noon, "d-mmm-yy", "27-Dec-26"), Triple(noon, "dddd, mmmm d", "Sunday, December 27"), Triple(noon, "h:mm AM/PM", "2:05 PM"),
            Triple(1.0, "yyyy-mm-dd", "1900-01-01"), Triple(61.0, "yyyy-mm-dd", "1900-03-01"), Triple(1.75, "[h]:mm:ss", "42:00:00"), Triple(0.375 - 1e-12, "h:mm", "9:00"), Triple(0.0000347, "mm:ss.0", "00:03.0"),
            Triple(45292.0, "yyyy\\.m\\.d", "2024.1.1"), Triple(-1.0, "d.m.yyyy", "########"), Triple(noon, "mmm yyyy", "Dec 2026"), Triple(0.0208333333, "[mm]:ss", "30:00"),
        )) assertEquals("$value as $format", text, show(value, format))
        assertEquals("05.01.1904", NumberFormats(Locale.US, true).show(4.0, "dd.mm.yyyy").text)
        assertTrue(formats.isDate("[$-409]d/m/yy") && !formats.isDate("0.00\" gün\"") && !formats.isDate("General"))
        assertEquals("dd.mm.yy".length, NumberFormats.builtIn(14, Locale.forLanguageTag("az"))!!.length - 2)
        assertEquals("m/d/yyyy", NumberFormats.builtIn(14, Locale.US))
    }

    @Test fun readsAWorkbook() {
        val book = XlsxBook(demo, Locale.US)
        assertTrue(XlsxBook.isBook(demo))
        assertEquals(listOf("Nümunələr", "Hesabat", "Uzun siyahı"), book.tabs.map { it.name })
        assertEquals(0xFF1F9E89.toInt(), book.tabs[0].colour)
        val a = book.load(0)
        assertEquals(41 to 9, a.rowCount to a.columnCount)
        assertEquals(1 to 2, a.frozenRows to a.frozenColumns)
        assertEquals("Növ", a.cell(0, 1)!!.value)
        assertEquals("E2*H2", a.cell(1, 8)!!.formula)
        assertEquals((a.cell(1, 4)!!.value as Double) * (a.cell(1, 7)!!.value as Double), a.cell(1, 8)!!.value as Double, 1e-9)
        assertEquals("04.03.2026", show(a.cell(1, 3)!!.value, a.look(a.cell(1, 3), 1, 3).format))
        assertTrue(a.notes[Sheet.key(2, 1)]!!.contains("Təkrar çəkilməlidir"))
        assertEquals("https://example.com/nere", a.links[Sheet.key(1, 2)])
        val head = a.look(a.cell(0, 0), 0, 0)
        assertTrue(head.toString(), head.bold && head.fill != null && head.colour == -1)
        assertNotNull(a.look(a.cell(1, 0), 1, 0).fill)
        assertNull(a.look(a.cell(2, 0), 2, 0).fill)
        // Conditions: red for the heavy ones, a colour for every length, a bar for health.
        val heavy = (1..40).first { (a.cell(it, 4)!!.value as Double) > 18 }
        assertEquals(0xFF9C0006.toInt(), a.look(a.cell(heavy, 4), heavy, 4).colour)
        assertTrue((1..40).map { a.look(a.cell(it, 5), it, 5).fill }.distinct().size > 10)
        // The shortest bar fills a tenth of the cell and the longest one nine tenths.
        assertEquals(0.1f + 0.8f * (a.cell(5, 6)!!.value as Double).toFloat(), a.look(a.cell(5, 6), 5, 6).bar, 0.01f)
        val b = book.load(1)
        assertEquals(Area(0, 0, 0, 5), b.mergedAt(0, 3))
        assertEquals(1, b.drawings.size)
        assertEquals(Failure("#DIV/0!"), b.cell(20, 1)!!.value)
        assertEquals(listOf("12.34%", "-1,234,567.89", "1:30 PM", "42:00:00", "6.02E+23", "2 3/8", "27 December 2026, Sunday", "050-123-45-67", "TRUE"), (11..19).map { r -> b.cell(r, 1).let { show(it!!.value, b.look(it, r, 1).format) } })
        assertEquals(3001, book.load(2).rowCount)
    }

    private fun book(sheet: String, more: Map<String, String> = emptyMap()) = folder.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { zip ->
            for ((name, text) in mapOf(
                "xl/workbook.xml" to """<x:workbook xmlns:x="m" xmlns:r="r"><x:sheets><x:sheet name="A &amp; B" sheetId="1" r:id="r1"/></x:sheets></x:workbook>""",
                "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="r1" Type="t/worksheet" Target="/xl/s.xml"/><Relationship Id="r2" Type="t/sharedStrings" Target="w.xml"/></Relationships>""",
                "xl/w.xml" to """<sst><si><r><t>Bö</t></r><r><t xml:space="preserve">yük </t></r><rPh><t>x</t></rPh></si><si><t>a_x000D_&#10;b</t></si></sst>""",
                "xl/s.xml" to sheet,
            ) + more) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()) }
        }
    }

    @Test fun showsTheFirstRowsOfLargeSheetsEarly() {
        assertNull(XlsxBook(demo, Locale.US).glance(0))
        // The words of the first rows come first, except for one that is among the last.
        val words = (0 until 30_000).joinToString("", "<sst>", "</sst>") { "<si><t>w$it</t></si>" }
        val rows = (0 until 30_000).joinToString("", """<worksheet><sheetViews><sheetView><pane ySplit="1" state="frozen"/></sheetView></sheetViews><cols><col min="1" max="1" width="30"/></cols><sheetData>""", "</sheetData></worksheet>") {
            """<row r="${it + 1}"><c r="A${it + 1}" t="s"><v>$it</v></c><c r="B${it + 1}"><f>1+1</f></c><c r="C${it + 1}" t="s"><v>${29_999 - it}</v></c></row>"""
        }
        val book = XlsxBook(book(rows, mapOf("xl/w.xml" to words)), Locale.US)
        val early = book.glance(0)!!
        assertEquals(200, early.rowCount)
        assertEquals("w199" to "…", early.cell(199, 0)!!.value to early.cell(199, 2)!!.value)
        assertNull(early.cell(5, 1)!!.value)
        val whole = book.load(0)
        assertEquals(30_000, whole.rowCount)
        assertEquals("w29999" to "w29800", whole.cell(29_999, 0)!!.value to whole.cell(199, 2)!!.value)
        assertEquals(2.0, whole.cell(5, 1)!!.value)
        assertEquals(early.widths, whole.widths)
        // Where one has gone meanwhile stays.
        val formats = NumberFormats(Locale.US)
        val before = SheetView(early, formats, 2f, isWhole = false).apply { resize(800f, 1200f); zoomBy(1.5f, 0f, 0f); scrollBy(0f, 900f); choose(7, 0) }
        val after = SheetView(whole, formats, 2f).apply { follow(before) }
        assertEquals(listOf(before.y, before.zoom, before.choice), listOf(after.y, after.zoom, after.choice))
        assertTrue(after.isWhole && after.y > 0)
    }

    @Test fun readsWhatOtherProgramsWrite() {
        val s = XlsxBook(book("""<!DOCTYPE w [<!ENTITY a "aaaa"><!ENTITY b "&a;&a;">]><!-- x > y --><worksheet><sheetData><row><c t="s"><v>0</v></c><c t="s"><v>1</v></c><c><v>2.5</v></c></row>
            <row r="5"><c r="C5" t="inlineStr"><is><t>i&lt;j &b;</t></is></c><c r="B5"><v>9</v></c><c r="D5"><f>1+1</f></c></row><row r="3"><c r="A3" t="b"><v>1</v></c></row></sheetData></worksheet>""")).load(0)
        assertEquals("A & B", s.name)
        assertEquals(listOf("Böyük ", "a\nb", 2.5), s.rows[0].cells.map { it.value })
        assertEquals(listOf(0, 2, 4), s.rows.map { it.number })
        assertEquals("i<j &b", s.cell(4, 2)!!.value)
        assertNull(s.cell(4, 1))
        assertEquals("1+1" to 2.0, s.cell(4, 3)!!.run { formula to value })
    }

    @Test fun readsTablesOfText() {
        fun sheet(text: String) = TextBook(folder.newFile().apply { writeText(text) }, "a.csv", false, Locale.US).load(0)
        val s = sheet("Ad,Kod,Çəki\nNərə,007,2.50\nKütüm,12,1000\n")
        assertEquals(1, s.frozenRows)
        assertTrue(s.look(s.cell(0, 0), 0, 0).bold)
        assertEquals("007", s.cell(1, 1)!!.value)
        assertEquals("2.50" to 2.5, s.cell(1, 2)!!.run { value.toString() to number })
        assertEquals(1000.0, s.cell(2, 2)!!.value)
        assertEquals(0, sheet("1,2\n3,4").frozenRows)
        assertEquals(0, sheet("").rowCount)
    }

    @Test(timeout = 60_000) fun damagedWorkbooksAreHarmless() {
        val random = Random(5)
        val parts = ZipFile(demo).use { zip -> zip.entries().asSequence().filter { "sheet3" !in it.name }.associate { it.name to zip.getInputStream(it).readBytes() } }
        repeat(150) { n ->
            val f = folder.newFile()
            val hurt = parts.keys.filter { "xl/" in it }.random(random)
            ZipOutputStream(f.outputStream()).use { zip ->
                for ((name, bytes) in parts) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(if (name != hurt) bytes else bytes.copyOf().also { b -> repeat(random.nextInt(1, 40)) { b[random.nextInt(b.size)] = "<>/\"'&=09 a".random(random).code.toByte() } }.copyOf(if (n % 3 == 0) random.nextInt(bytes.size) else bytes.size))
                }
            }
            try {
                val book = XlsxBook(f, Locale.US)
                for (i in book.tabs.indices) book.load(i).run { for (r in rows) for ((k, c) in r.cells.withIndex()) formats.show(c.value, look(c, r.number, r.columns[k]).format) }
            } catch (_: IOException) {
                // That is what the app can tell.
            }
            f.delete()
        }
        for (format in List(3000) { buildString { repeat(random.nextInt(1, 14)) { append("0#?.,%/E+-;[]\"\\_*@ymdhsAP/$><= ".random(random)) } } }) for (v in listOf(0.0, -1.5, 45000.77, 1e300, "a")) formats.show(v, format)
    }

    @Test fun endsWithEveryFile() {
        val x = XmlScanner(ByteArrayInputStream("<a b='1' c=\"&quot;&#x41;\"><b/>x<![CDATA[<y>]]]>z</a>".toByteArray()))
        assertEquals(XmlScanner.Piece.START, x.next())
        assertEquals("1" to "\"A", x.attr("b") to x.attr("c"))
        assertEquals("x<y>]z", x.words())
        assertEquals(XmlScanner.Piece.NOTHING, x.next())
        // A hundred thousand signs of every place in a buffer.
        val long = "<a>" + "<b>12</b>".repeat(20_000) + "</a>"
        val y = XmlScanner(ByteArrayInputStream(long.toByteArray()))
        y.next()
        var n = 0
        y.inside { assertEquals("12", y.words()); n++ }
        assertEquals(20_000, n)
        assertFalse(XlsxBook.isBook(folder.newFile()))
    }
}
