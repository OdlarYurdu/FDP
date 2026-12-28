package az.odlaryurdu.fdp

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.engine.TestEnv
import az.odlaryurdu.fdp.reader.PageRenderer
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Pages as they get to the screen. */
@RunWith(AndroidJUnit4::class)
class PaperTest {
    private val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "paper-${System.nanoTime()}.pdf")

    private fun Bitmap.count(test: (Int) -> Boolean) = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }.count(test)

    @Test fun lettersCanBeReadOnBothPapers() {
        val pdf = PDFDocument()
        val fonts = pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) }
        val body = "BT /F1 40 Tf 20 100 Td (Letters) Tj ET"
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 200f, 200f), 0, pdf.newDictionary().apply { put("Font", fonts) }, body))
        pdf.save(file.path, "")
        pdf.destroy()
        try {
            PdfSession.open(file, null, TestEnv.fonts).use { s ->
                // The same memory is used for one page after the other.
                val white = PageRenderer.draw(s, 0, s.pageSize(0), 2f)
                assertEquals(Color.WHITE, white.getPixel(5, 5))
                val dark = white.count { it == Color.BLACK }
                assertTrue("$dark", dark > 500)
                val black = PageRenderer.draw(s, 0, s.pageSize(0), 2f, reuse = white, oled = true)
                assertEquals(Color.BLACK, black.getPixel(5, 5))
                val light = black.count { it == Color.WHITE }
                assertTrue("$light", light > 500)
                assertEquals(400 * 400, black.count { Color.alpha(it) == 255 })
            }
        } finally {
            file.delete()
        }
    }

    /** Several threads draw one page together, and nobody may see where their parts meet. */
    @Test fun partsMakeTheSamePage() {
        InstrumentationRegistry.getInstrumentation().context.assets.open("latex.pdf").use { from -> file.outputStream().use { from.copyTo(it) } }
        try {
            PdfSession.open(file, null, TestEnv.fonts).use { s ->
                val size = s.pageSize(0)
                val scale = 2.3f
                val list = checkNotNull(s.sheet(0, null) { false })
                try {
                    val whole = PageRenderer.draw(s, 0, size, scale)
                    for (parts in 1..4) {
                        val made = Bitmap.createBitmap(whole.width, whole.height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                        PageRenderer.drawInParts(made, list, size, scale, null, parts)
                        assertTrue("$parts parts", made.sameAs(whole))
                    }
                } finally {
                    list.destroy()
                }
            }
        } finally {
            file.delete()
        }
    }
}
