package az.odlaryurdu.fdp.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNameTest {
    @Test fun ordinaryNamesStayAsTheyAre() {
        assertEquals("Avionika" to ".pdf", fileName("Avionika.pdf"))
        assertEquals("v1.2 Final" to ".DOCX", fileName("v1.2 Final.DOCX"))
        assertEquals("a_b" to "", fileName("a/b"))
        assertEquals("Fizika: mexanika \"1\"?" to ".pdf", fileName("Fizika: mexanika \"1\"?.pdf"))
        assertEquals("FDP" to ".pdf", fileName(".pdf"))
        // What follows the last dot is not always an extension.
        assertEquals("1. Giriş və məqsəd" to "", fileName("1. Giriş və məqsəd"))
    }

    @Test fun longNamesFitAndKeepTheirExtension() {
        for (title in listOf("ə".repeat(300), "第".repeat(200), "😀".repeat(100), "a".repeat(400))) {
            val (base, ext) = fileName("$title.docx")
            assertEquals(".docx", ext)
            assertTrue((base + " (12)" + ext + ".part").toByteArray().size <= 255)
            assertTrue(title.startsWith(base) && base.toByteArray().size > 220)
            assertFalse(base.last().isHighSurrogate())
        }
    }
}
