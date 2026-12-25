package az.odlaryurdu.fdp.scan

import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Pixels
import az.odlaryurdu.fdp.reader.ScanMath
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.hypot
import kotlin.math.sin

/** The whole way of a scan with the real models, from a photo of a page with shadows to its text. */
class ScannerTest {
    private val lines = listOf(
        "Qaldırıcı qüvvə və hava axını", "Təyyarənin qanadı üzərində təzyiq azalır,", "altında isə artır. Bu fərq qanadı yuxarı", "qaldırır və uçuşu mümkün edir.",
        "Ölçmələr 2026-cı ildə aparılmışdır:", "sürət 245 km/saat, hündürlük 3200 m.", "The pilot reads these values on the display", "and corrects the course when needed.",
        "Şəkildə göstərilən cihaz sıxlığı ölçür.", "Növbəti fəsildə mühərriklər izah olunur.", "Hər bölmənin sonunda suallar verilir.", "Cavabları dəftərinizə yazın.",
    )

    private val page = page(lines)

    private fun page(lines: List<String>) = BufferedImage(1240, 1754, BufferedImage.TYPE_INT_RGB).run {
        val g = createGraphics()
        g.color = Color.WHITE
        g.fillRect(0, 0, width, height)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color(30, 30, 35)
        g.font = Font.createFont(Font.TRUETYPE_FONT, File("src/main/assets/fonts").listFiles()!!.first { it.name.startsWith("LiberationSans-Regular") }).deriveFont(46f)
        lines.forEachIndexed { i, l -> g.drawString(l, 130, 230 + i * 105) }
        g.color = Color(190, 30, 40)
        g.fillRect(130, 1500, 400, 90)
        Pixels(width, height, getRGB(0, 0, width, height, null, 0, width))
    }

    private val corners = listOf(PPoint(0.12f, 0.1f), PPoint(0.87f, 0.13f), PPoint(0.92f, 0.9f), PPoint(0.07f, 0.88f))

    /** The page on a table, with a lamp at one side and the shadow of a hand. */
    private fun photo(wave: Double = 0.0): Pixels {
        val w = 1800
        val h = 2400
        val back = Perspective.toCorners(corners.map { PPoint(it.x * w, it.y * h) }).inverse()
        return Pixels(w, h, IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val u = back.x(x.toDouble(), y.toDouble())
            val v = back.y(x.toDouble(), y.toDouble()) + wave * sin(u * Math.PI)
            val light = (1f - 0.35f * x / w) * if (hypot(x - w * 0.8, y - h * 0.75) < h * 0.22) 0.7f else 1f
            val c = if (u in 0.0..1.0 && v in 0.0..1.0) page.at((u * page.w).toFloat(), (v * page.h).toFloat()) else 0xff5f4632.toInt()
            rgb((c shr 16 and 0xff) * light * 0.95f, (c shr 8 and 0xff) * light * 0.92f, (c and 0xff) * light * 0.8f)
        })
    }

    private fun mistakes(found: String): Int {
        val real = lines.joinToString(" ")
        var row = IntArray(found.length + 1) { it }
        for (i in 1..real.length) {
            val next = IntArray(found.length + 1)
            next[0] = i
            for (j in 1..found.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (real[i - 1] == found[j - 1]) 0 else 1)
            row = next
        }
        return row[found.length]
    }

    @Test fun makesACleanPageOfAPhoto() {
        val photo = photo()
        val found = scanner.finder.find(photo.shrunk(1000))
        assertNotNull(found)
        found!!.zip(corners).forEach { (a, b) -> assertEquals(0f, hypot(a.x - b.x, a.y - b.y), 0.012f) }
        val flat = scanner.flat(photo, found, scanner.shape(photo, found, true), 0, Scanner.SIDE)
        assertEquals("the proportions of A4", 1.414f, flat.h.toFloat() / flat.w, 0.02f)
        assertEquals(0, scanner.turnsToUpright(flat))
        assertTrue(!scanner.isBlurred(flat))

        val word = scanner.finish(flat, Filter.BLACK_WHITE)
        val text = word.words.joinToString(" ") { it.text }
        assertTrue("${mistakes(text)} mistakes in $text", mistakes(text) <= 8)
        val grey = checkNotNull(word.grey)
        val white = grey.count { it.toInt() and 0xff == 255 } / grey.size.toFloat()
        assertTrue("white like paper from a printer: $white", white > 0.85f)
        assertTrue("black letters", grey.count { it.toInt() and 0xff < 30 } > grey.size / 100)

        val colours = checkNotNull(scanner.finish(flat, Filter.DOCUMENT).pixels)
        val red = colours.data[(colours.h * 0.88f).toInt() * colours.w + (colours.w * 0.25f).toInt()]
        assertTrue("the red box stays red: ${red.toUInt().toString(16)}", (red shr 16 and 0xff) > 130 && (red shr 8 and 0xff) < 110)
        val paper = colours.data.count { it == -1 } / colours.data.size.toFloat()
        assertTrue("the shadows are gone from the paper: $paper", paper > 0.8f)
    }

    @Test fun flattensABentPage() {
        val photo = photo(wave = 0.045)
        val found = scanner.finder.find(photo.shrunk(1000))
        val shape = scanner.shape(photo, found, true)
        assertTrue(shape!!.isBent)
        val flat = scanner.flat(photo, found, shape, 0, Scanner.SIDE)
        val slopes = scanner.text.lines(flat).filter { it.width > 6 * it.height }.map { l -> kotlin.math.abs(l.corners[1].y - l.corners[0].y) / (l.corners[1].x - l.corners[0].x) }
        assertTrue("lines lie level: $slopes", slopes.size >= 10 && slopes.average() < 0.008)
        val text = scanner.finish(flat, Filter.BLACK_WHITE).words.joinToString(" ") { it.text }
        assertTrue("${mistakes(text)} mistakes in $text", mistakes(text) <= 10)
    }

    @Test fun knowsWhichWayIsUp() {
        val small = page.shrunk(1400)
        for (turns in 0..3) assertEquals((4 - turns) % 4, scanner.turnsToUpright(small.turned(turns)))
    }

    /** The model alone takes most of the large İ for small ones. */
    @Test fun tellsLettersWithAndWithoutADotApart() {
        val titles = listOf("İkinci", "İnteqral və istifadə", "İl ərzində iki dəfə", "İsmayıl ilə İran", "Işıq və ılıq hava", "Bakı", "It is important if I am in Italy")
        assertEquals(titles, scanner.text.readLines(page(titles)).map { it.text })
    }

    @Test fun greyLettersBecomeBlackAndPicturesStay() {
        // Letters are strokes on white, at the left black and at the right grey. Below is a grey picture and a faint mark.
        val w = 480
        val before = ByteArray(w * 480) { i ->
            val x = i % w
            val y = i / w
            (if (y < 200) (if (x % 12 < 3 && y % 40 < 24) (if (x < w / 2) 0 else 120) else 255) else if (y > 280 && x < 200) 140 else if (y in 380..390 && x in 400..410) 235 else 255).toByte()
        }
        val after = Cleaner(models).even(before, w, 480)
        fun at(p: ByteArray, x: Int, y: Int) = p[y * w + x].toInt() and 0xff
        assertEquals(120, at(before, 361, 90))
        assertTrue("grey letters: ${at(after, 361, 90)}", at(after, 361, 90) < 25)
        for ((x, y) in listOf(1 to 90, 365 to 90, 100 to 400, 405 to 385)) assertEquals("$x $y", at(before, x, y), at(after, x, y))
    }

    @Test fun noticesABlurredPhoto() {
        val blurred = page.shrunk(260).resized(1240, 1754)
        assertTrue(scanner.isBlurred(blurred))
        assertTrue(!scanner.isBlurred(page))
        assertTrue("nothing to read is not blurred", !scanner.isBlurred(Pixels(300, 300, IntArray(90_000) { -1 })))
        assertTrue(ScanMath.looksLikeDocument(page.shrunk(1000)))
    }

    private companion object {
        val models = Models(2) { File("src/main/assets", it).readBytes() }
        val scanner = Scanner(models)

        @AfterClass @JvmStatic fun close() = models.close()
    }
}
