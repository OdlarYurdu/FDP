package az.odlaryurdu.fdp

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.reader.ScanSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ImagesTest {
    private val corners = listOf(PPoint(0.2f, 0.15f), PPoint(0.85f, 0.2f), PPoint(0.8f, 0.9f), PPoint(0.12f, 0.85f))

    /** A sheet of paper lying at an angle on a dark table. */
    private fun photo() = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888).also { b ->
        b.eraseColor(Color.rgb(70, 55, 45))
        val c = Canvas(b)
        val p = corners.map { it.x * 900 to it.y * 1200 }
        c.drawPath(Path().apply { moveTo(p[0].first, p[0].second); p.drop(1).forEach { lineTo(it.first, it.second) }; close() }, Paint().apply { color = Color.rgb(205, 200, 190) })
        val ink = Paint().apply { color = Color.rgb(40, 40, 50); strokeWidth = 6f }
        for (i in 1..8) c.drawLine(280f, 280f + i * 80, 620f, 290f + i * 80, ink)
    }

    @Test fun findsTheSheet() = Images.findPaper(photo()).zip(corners).forEach { (found, real) ->
        assertEquals(real.x, found.x, 0.03f)
        assertEquals(real.y, found.y, 0.03f)
    }

    /** The user's complaint about the first version: photos were cut, bent and bleached. */
    @Test fun leavesAnOrdinaryPhotoAsItIs() {
        val photo = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b)
            c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 0f, 900f, Color.rgb(120, 170, 225), Color.rgb(200, 215, 230), Shader.TileMode.CLAMP) })
            c.drawCircle(900f, 200f, 70f, Paint().apply { color = Color.rgb(255, 240, 180) })
            c.drawOval(-300f, 560f, 1000f, 1400f, Paint().apply { color = Color.rgb(70, 120, 60) })
            c.drawOval(500f, 620f, 1700f, 1500f, Paint().apply { color = Color.rgb(50, 95, 50) })
        }
        inFolder { folder ->
            val page = ScanSession(folder).prepare(Images.encode(photo, 95))
            assertEquals(Images.WHOLE, page.corners)
            assertEquals(Images.Filter.ORIGINAL, page.filter)
            val result = page.render(3000)
            assertEquals(1200 to 900, result.width to result.height)
            for ((x, y) in listOf(50 to 50, 900 to 200, 300 to 750, 1100 to 850)) {
                val a = photo.getPixel(x, y)
                val b = result.getPixel(x, y)
                assertEquals(Color.red(a).toFloat(), Color.red(b).toFloat(), 6f)
                assertEquals(Color.green(a).toFloat(), Color.green(b).toFloat(), 6f)
                assertEquals(Color.blue(a).toFloat(), Color.blue(b).toFloat(), 6f)
            }
        }
    }

    /** The system may end the app while the camera is open. */
    @Test fun scannedPagesSurviveARestart() = inFolder { folder ->
        val before = ScanSession(folder)
        val page = before.prepare(Images.encode(photo()))
        assertEquals(Images.Filter.DOCUMENT, page.filter)
        before.add(page.copy(turns = 1))
        val shot = before.newPhoto()
        shot.writeBytes(Images.encode(photo()))

        val after = ScanSession(folder)
        assertEquals(before.pages.toList(), after.pages.toList())
        assertEquals(shot, after.takePhoto())
        assertNull(after.takePhoto())
        after.clear()
        assertTrue(ScanSession(folder).pages.isEmpty())
        assertEquals(listOf("pages.json"), folder.list()!!.toList())
    }

    private fun inFolder(block: (File) -> Unit) {
        val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "scan-test-${System.nanoTime()}")
        try {
            block(folder)
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun leavesNoStripOfTheDesk() {
        val flat = Images.straighten(photo(), Images.findPaper(photo()))
        val dark = (0 until 200).sumOf { k ->
            val x = (flat.width - 1) * k / 199
            val y = (flat.height - 1) * k / 199
            listOf(flat.getPixel(x, 1), flat.getPixel(x, flat.height - 2), flat.getPixel(1, y), flat.getPixel(flat.width - 2, y)).count { Color.red(it) < 150 }
        }
        assertTrue("$dark of 800 points at the edge show the desk", dark < 24)
    }

    @Test fun flattensAndCleansTheSheet() {
        val flat = Images.straighten(photo(), corners)
        assertTrue("${flat.width}x${flat.height}", flat.height > flat.width)
        val clean = Images.enhance(flat, Images.Filter.BLACK_WHITE)
        val px = IntArray(clean.width * clean.height).also { clean.getPixels(it, 0, clean.width, 0, 0, clean.width, clean.height) }
        val white = px.count { Color.red(it) > 240 } / px.size.toFloat()
        val black = px.count { Color.red(it) < 80 } / px.size.toFloat()
        assertTrue("white $white black $black", white > 0.8f && black > 0.005f)
    }
}
