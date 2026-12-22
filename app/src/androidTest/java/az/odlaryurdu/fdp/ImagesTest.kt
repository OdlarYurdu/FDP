package az.odlaryurdu.fdp

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.test.ext.junit.runners.AndroidJUnit4
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Images
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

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
