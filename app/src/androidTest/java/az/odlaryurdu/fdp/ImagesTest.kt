package az.odlaryurdu.fdp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.reader.Ocr
import az.odlaryurdu.fdp.reader.ScanSession
import az.odlaryurdu.fdp.scan.Filter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The scanner as the app uses it: photos come in, pages are made ready behind the scenes. */
@RunWith(AndroidJUnit4::class)
class ImagesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "scan-test-${System.nanoTime()}")
    private val ocr = Ocr(context)
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var bad = 0

    @After fun cleanUp() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        folder.deleteRecursively()
    }

    private fun <T> onMain(block: suspend () -> T): T = runBlocking { withContext(Dispatchers.Main) { block() } }

    private fun session() = onMain { ScanSession(folder, ocr.scanner, scope, { Filter.BLACK_WHITE }) { bad++ } }

    /** The app is ended and started again. */
    private fun restart(): ScanSession {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        return session()
    }

    private fun until(what: String, condition: () -> Boolean) = runBlocking {
        try {
            withTimeout(120_000) { while (!withContext(Dispatchers.Main) { condition() }) delay(100) }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("Timed out: $what", e)
        }
    }

    /** A sheet of paper lying at an angle on a dark table. */
    private fun photo(title: String = "Skan") = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888).also { b ->
        b.eraseColor(Color.rgb(70, 55, 45))
        Canvas(b).apply {
            rotate(5f, 600f, 800f)
            drawRect(200f, 220f, 1000f, 1350f, Paint().apply { color = Color.rgb(205, 200, 190) })
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 44f; color = Color.rgb(40, 40, 50) }
            drawText(title, 270f, 320f, ink)
            for (i in 1..13) drawText("Qaldırıcı qüvvə və hava axını $i", 270f, 340f + i * 66, ink)
        }
    }

    private fun gallery(vararg titles: String): List<(File) -> Unit> = titles.map { t -> { to -> to.writeBytes(Images.encode(photo(t))) } }

    @Test fun makesPagesReadyByItself() {
        val scan = session()
        onMain { scan.bring(listOf(Images.encode(photo("Birinci")), ByteArray(50), Images.encode(photo("İkinci"))).map { p -> { it.writeBytes(p) } }) }
        until("pages") { scan.pending == 0 && scan.pages.size == 2 && scan.pages.all(scan::isReady) }
        assertEquals("the broken one is told", 1, bad)
        val first = runBlocking { scan.finished(scan.pages[0]) }!!
        val text = first.words.joinToString(" ") { it.text }
        assertTrue(text, "Birinci" in text && "Qaldırıcı qüvvə" in text)
        assertEquals("one channel with a few greys", 1 to 4, first.picture.channels to first.picture.bits)
        val seen = scan.picture(scan.pages[0], 1400)
        val px = IntArray(seen.width * seen.height).also { seen.getPixels(it, 0, seen.width, 0, 0, seen.width, seen.height) }
        assertTrue("white paper", px.count { Color.red(it) > 245 } > px.size * 0.8)
        assertTrue("no strip of the table", (0 until seen.height).count { Color.red(seen.getPixel(1, it)) < 150 } < seen.height / 30)

        // Another look, another place, and all alike.
        onMain { scan.replace(0, scan.pages[0].copy(filter = Filter.DOCUMENT, turns = 1)); scan.move(0, 1) }
        until("changed page") { scan.pages.all(scan::isReady) }
        val changed = runBlocking { scan.finished(scan.pages[1]) }!!
        assertTrue(changed.picture.width > changed.picture.height && changed.picture.channels == 3)
        onMain { scan.filterAll(Filter.GRAY) }
        assertTrue(scan.pages.all { it.filter == Filter.GRAY })
    }

    @Test fun aRetakenPageKeepsItsPlace() {
        val scan = session()
        onMain { scan.bring(gallery("Birinci", "İkinci")) }
        until("pages") { scan.pages.size == 2 }
        val second = scan.pages[1]
        onMain { scan.retaking = scan.pages[0]; scan.newPhoto().let { it.writeBytes(Images.encode(photo("Yenisi"))); scan.taken(it, scan.takeRetaking()) } }
        until("new page") { scan.pending == 0 && scan.pages.all(scan::isReady) }
        assertEquals(listOf(second), scan.pages.drop(1))
        assertTrue(runBlocking { scan.finished(scan.pages[0]) }!!.words.any { it.text == "Yenisi" })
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
        val scan = session()
        onMain { scan.bring(listOf { it.writeBytes(Images.encode(photo, 95)) }) }
        until("page") { scan.pages.size == 1 && scan.isReady(scan.pages[0]) }
        val page = scan.pages[0]
        assertNull(page.corners)
        assertEquals(Filter.ORIGINAL, page.filter)
        val made = runBlocking { scan.finished(page) }!!.picture
        val result = BitmapFactory.decodeByteArray(made.data, 0, made.data.size)
        assertEquals(1200 to 900, result.width to result.height)
        for ((x, y) in listOf(50 to 50, 900 to 200, 300 to 750, 1100 to 850)) {
            val a = photo.getPixel(x, y)
            val b = result.getPixel(x, y)
            assertEquals(Color.red(a).toFloat(), Color.red(b).toFloat(), 6f)
            assertEquals(Color.green(a).toFloat(), Color.green(b).toFloat(), 6f)
            assertEquals(Color.blue(a).toFloat(), Color.blue(b).toFloat(), 6f)
        }
    }

    /** The next run of the app may not read the pictures of the gallery any more. */
    @Test fun picturesOfTheGallerySurviveARestart() {
        val before = session()
        onMain { before.bring(gallery("Birinci", "İkinci", "Yenisi")) }
        assertEquals("told at once", 3, onMain { before.pending })
        until("copies") { folder.list()!!.let { all -> all.none { it.endsWith(".part") } && all.count { it.endsWith(".photo") } + before.pages.size >= 3 } }
        val after = restart()
        until("all pages") { after.pages.size == 3 && after.pending == 0 && after.pages.all(after::isReady) }
        for ((title, page) in listOf("Birinci", "İkinci", "Yenisi").zip(after.pages)) {
            val words = runBlocking { after.finished(page) }!!.words.map { it.text }
            assertTrue("$title in $words", title in words)
        }
    }

    /** The system may end the app at any time, also while a photo is being worked on. */
    @Test fun scannedPagesSurviveARestart() {
        val before = session()
        onMain { before.bring(gallery("Birinci")) }
        until("page") { before.pages.size == 1 && before.isReady(before.pages[0]) }
        onMain {
            val shot = before.newPhoto()
            shot.writeBytes(Images.encode(photo("İkinci")))
            before.taken(shot, null)
            // One that the camera had not finished.
            before.newPhoto().writeBytes(ByteArray(10))
        }
        val after = restart()
        until("both pages") { after.pages.size == 2 && after.pending == 0 }
        assertEquals(before.pages[0], after.pages[0])
        assertTrue("what was ready still is", after.isReady(after.pages[0]))
        assertNotNull(runBlocking { after.finished(after.pages[1]) })
        assertTrue(folder.list()!!.none { it.endsWith(".part") || it.endsWith(".photo") })
        onMain { after.clear() }
        assertTrue(restart().pages.isEmpty())
        assertEquals(listOf("pages.json"), folder.list()!!.toList())
        assertEquals(0, bad)
    }
}
