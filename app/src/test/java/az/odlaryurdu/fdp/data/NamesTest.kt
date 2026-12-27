package az.odlaryurdu.fdp.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NamesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun aNameIsKeptAsItIs() {
        for (name in listOf("Avionika mühazirə 3.docx", "Hesabat v2.1.pdf", "Mühazirə.PPTX", "şəkil (2).pdf", "2024.pdf", "a..b.pdf", "Blank.dotx", "Hesabat.docm", "Şablon.potm", "Dərs.ppt", "Slaydlar.PPS")) {
            assertEquals(name, Names.tidy(name, Names.extension(name)))
            assertFalse(name, Names.saysNothing(name))
        }
    }

    @Test fun addsTheExtensionThatIsMissing() {
        assertEquals("DOC-20250409-WA0009.docx", Names.tidy("DOC-20250409-WA0009.", "docx"))
        assertEquals("DOC-20250409-WA0009.pdf", Names.tidy("DOC-20250409-WA0009..pdf", "pdf"))
        assertEquals("Hesabat v2.1.pdf", Names.tidy("Hesabat v2.1", "pdf"))
        assertEquals("Hesabat", Names.tidy(" Hesabat ", null))
        assertEquals("FDP.pdf", Names.tidy("", "pdf"))
        assertEquals("FDP.pdf", Names.tidy(".pdf", null))
    }

    /** Such letters would show "gnp.exe" as "exe.png". */
    @Test fun nothingUnseenStays() = assertEquals("abcd.pdf", Names.tidy("ab\u202Ecd\u0007.pdf\n", null))

    @Test fun knowsNamesThatSayNothing() {
        for (name in listOf("DOC-20250409-WA0009.", "DOC-20261218-WA0023.docx", "DOC-20261218-WA0023 (1).docx", "1000023", "msf:1000023", "3f2504e0-4f89-11d3-9a0c-0305e82c3301.pdf")) assertTrue(name, Names.saysNothing(name))
        for (name in listOf("DOC-Avionika.docx", "Doc 3.docx", "20250409.pdf", "IMG-20250409-WA0009 izahı.pdf")) assertFalse(name, Names.saysNothing(name))
    }

    @Test fun takesATitleOnlyWhenItIsOne() {
        assertEquals("Uçuş aparatları", Names.fromTitle("  Uçuş\n aparatları "))
        assertEquals("Kurs işi", Names.fromTitle("Microsoft Word - Kurs işi.docx"))
        assertEquals("Kurs işi", Names.fromTitle("Kurs işi.docx.pdf"))
        assertEquals("Kurs işi", Names.fromTitle("C:\\Users\\Ali\\Desktop\\Kurs işi.docx"))
        assertEquals("Kurs işi", Names.fromTitle("file:///C:/Users/Ali/Kurs işi.html"))
        assertEquals("Fizika 1/2: mexanika", Names.fromTitle("Fizika 1/2: mexanika"))
        for (junk in listOf("", "file:///C:/Kurs%20i%C5%9Fi.html", "PowerPoint Presentation", "Təqdimat PowerPoint", "Slide 1", "Document1", "untitled", "Microsoft Word - Document2", "12.3", "DOC-20250409-WA0009")) assertNull(junk, Names.fromTitle(junk))
        assertEquals(100, Names.fromTitle("a".repeat(500))!!.length)
    }

    @Test fun readsTheTitleOfAnOfficeDocument() {
        val file = folder.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("docProps/core.xml"))
            zip.write("<cp:coreProperties><dc:title>Q &amp; A &#601;&lt;b&gt;</dc:title></cp:coreProperties>".toByteArray())
        }
        assertEquals("Q & A ə<b>", Names.officeTitle(file))
        assertNull(Names.officeTitle(folder.newFile()))
    }
}
