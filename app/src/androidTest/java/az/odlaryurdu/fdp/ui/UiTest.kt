package az.odlaryurdu.fdp.ui

import android.content.ContentValues
import android.content.Context
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inspector.WindowInspector
import android.webkit.WebView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.graphics.ColorUtils
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.MainActivity
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.Screen
import az.odlaryurdu.fdp.data.BundledFonts
import az.odlaryurdu.fdp.data.ThemeMode
import az.odlaryurdu.fdp.data.Updates
import az.odlaryurdu.fdp.engine.AnnotKind
import az.odlaryurdu.fdp.engine.Encryption
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.engine.Samples
import az.odlaryurdu.fdp.engine.SearchOptions
import az.odlaryurdu.fdp.isForeign
import az.odlaryurdu.fdp.reader.ColorMode
import az.odlaryurdu.fdp.reader.Engine
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.reader.FitMode
import az.odlaryurdu.fdp.reader.PageFlow
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.reader.Speech
import az.odlaryurdu.fdp.reader.Tool
import az.odlaryurdu.fdp.word.DOCX_TYPE
import az.odlaryurdu.fdp.word.OLD_SLIDES_TYPE
import az.odlaryurdu.fdp.word.OLD_WORD_TYPE
import az.odlaryurdu.fdp.word.SLIDES_TYPES
import az.odlaryurdu.fdp.word.SlidesModel
import az.odlaryurdu.fdp.word.WordFile
import az.odlaryurdu.fdp.word.WordModel
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.w3c.dom.Node
import org.w3c.dom.Text
import android.Manifest
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import az.odlaryurdu.fdp.engine.PictureLayout
import az.odlaryurdu.fdp.engine.PicturePdf
import az.odlaryurdu.fdp.scan.Filter
import az.odlaryurdu.fdp.table.Choice
import az.odlaryurdu.fdp.table.SheetView
import az.odlaryurdu.fdp.table.XlsxBook
import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.old.OldBook
import az.odlaryurdu.fdp.table.Names as CellNames

/** Walks through all of the app once more on a screen of another size. That takes long, so such tests run on a device of their own. */
annotation class OtherScreens

/**
 * Walks through the app like a user and keeps a picture of every step.
 * Runner argument "locale" chooses the language of the app (Android 13+).
 */
@RunWith(AndroidJUnit4::class)
class UiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()
    private val device = UiDevice.getInstance(instrumentation)
    private val target: Context = instrumentation.targetContext
    private val shots = File(arguments.getString("additionalTestOutputDir") ?: target.getExternalFilesDir("shots")!!.path).apply { mkdirs() }
    private val language = arguments.getString("locale") ?: "en"
    private val strings = target.createConfigurationContext(Configuration(target.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) })
    private lateinit var app: AppModel
    private val model: ReaderModel get() = app.reader!!

    @Before fun prepare() {
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        closeForeignDialog()
        if (Build.VERSION.SDK_INT >= 33) device.executeShellCommand("cmd locale set-app-locales ${target.packageName} --locales $language")
        File(target.filesDir, "recovery").listFiles()?.forEach { it.deleteRecursively() }
    }

    @After fun discardAndLeave() {
        if (::app.isInitialized) onMain { while (app.reader != null) app.closeReader() }
        leave()
    }

    /** What happens when the app is swiped away. */
    private fun leave() {
        instrumentation.runOnMainSync {
            Stage.entries.flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }.forEach { it.finishAndRemoveTask() }
        }
        instrumentation.waitForIdleSync()
    }

    // ---- Helpers ------------------------------------------------------------------------------

    private fun s(id: Int, vararg args: Any) = strings.getString(id, *args)

    private fun find(what: BySelector): UiObject2 =
        device.wait(Until.findObject(what), TIMEOUT)
            ?: (if (closeForeignDialog()) device.wait(Until.findObject(what), TIMEOUT) else null)
            ?: run {
                shot("missing")
                throw AssertionError("Not on screen: $what")
            }

    /** A slow emulator's launcher "isn't responding" now and then and covers FDP. FDP's own such dialog stays, and fails the test. */
    private fun closeForeignDialog(): Boolean {
        val wait = device.findObject(By.res("android", "aerr_wait")) ?: return false
        if (device.hasObject(By.res("android", "alertTitle").textContains("FDP"))) return false
        wait.click()
        return device.wait(Until.gone(By.res("android", "aerr_wait")), TIMEOUT)
    }

    /** A list or bar that is just being laid out can replace what was found: then it is looked for again. */
    private fun click(what: BySelector) {
        repeat(6) {
            try {
                return settled(find(what)).click()
            } catch (_: StaleObjectException) {
                device.waitForIdle(1000)
            }
        }
        settled(find(what)).click()
    }

    /** A dialog moves up when the keyboard opens; a tap on where its button was would close it. */
    private fun settled(it: UiObject2): UiObject2 {
        var at = it.visibleBounds
        var still = 0
        repeat(20) { _ ->
            Thread.sleep(100)
            val now = it.visibleBounds
            // A slow device may stop in the middle of a movement.
            still = if (now == at) still + 1 else 0
            if (still == 3) return it
            at = now
        }
        return it
    }

    /** The field for printed text. Its keyboard may come a good while later, and the panel moves up with it. */
    private fun textField(): UiObject2 {
        val field = find(By.clazz("android.widget.EditText"))
        for (i in 1..50) {
            if (onMain(::hasKeyboard)) break
            Thread.sleep(100)
        }
        return settled(field)
    }

    private fun hasKeyboard() =
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).any { it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }

    /** For what the keyboard covers, or what makes room for it. */
    private fun closeKeyboard() {
        if (onMain(::hasKeyboard)) device.pressBack()
        until("no keyboard") { !hasKeyboard() }
    }

    /** The button of a sheet that is named like the sheet itself, whose title stands above. */
    private fun confirm(id: Int) {
        find(By.text(s(id)))
        for (i in 1..50) if (device.findObjects(By.text(s(id))).size > 1) break else Thread.sleep(100)
        settled(device.findObjects(By.text(s(id))).maxBy { it.visibleBounds.top }).click()
    }

    private fun tap(id: Int) = click(By.text(s(id)))
    private fun press(id: Int) = click(By.desc(s(id)))

    /** The middle of a key on the screen as the web page itself has it, or null when it has no such key. */
    private fun placeOfKey(label: String): Point? {
        fun View.pages(): List<WebView> = if (this is WebView) listOf(this) else if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).pages() } else emptyList()
        val script = """(() => { const key = [...document.querySelectorAll('button')].find((b) => b.getAttribute('aria-label') === ${org.json.JSONObject.quote(label)} && b.offsetWidth);
            if (!key) return null; const r = key.getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2].map((v) => v * devicePixelRatio) })()"""
        for (page in onMain { WindowInspector.getGlobalWindowViews().flatMap { it.pages() }.filter { it.isShown } }) {
            var answer: String? = null
            onMain { page.evaluateJavascript(script) { answer = it } }
            until("an answer") { answer != null }
            if (answer == "null") continue
            val at = org.json.JSONArray(answer)
            val corner = onMain { IntArray(2).also(page::getLocationOnScreen) }
            return Point(corner[0] + at.getDouble(0).toInt(), corner[1] + at.getDouble(1).toInt())
        }
        return null
    }

    /** A key of the formula editor. Web views name their buttons in the text or in the description. */
    private fun webKey(label: String, press: Boolean = true) {
        val begun = System.currentTimeMillis()
        fun look() = device.findObject(By.text(label)) ?: device.findObject(By.desc(label))
        while (true) {
            val key = look()
            if (key != null) try {
                if (!press) return
                // Right after a panel has changed, older web views tell places where its keys do not stand.
                device.waitForIdle(1500)
                val at = settled(key).visibleBounds
                Thread.sleep(400)
                val again = look()
                if (again?.visibleBounds == at) return placeOfKey(label)?.let { device.click(it.x, it.y); Unit } ?: again.click()
            } catch (_: StaleObjectException) {
                // The page was drawn anew in the meantime: the key is looked for again.
            }
            val waited = System.currentTimeMillis() - begun
            // Once in a while the emulator hears nothing of a page for minutes, while its keys can be seen and pressed.
            val at = if (key == null && waited > TIMEOUT) placeOfKey(label) else null
            if (at != null) {
                if (press) device.click(at.x, at.y)
                return
            }
            if (waited > SLOW) {
                shot("missing")
                throw AssertionError("No key $label")
            }
            Thread.sleep(200)
        }
    }

    private fun shot(name: String) {
        // Panels and sheets slide in, and thumbnails are drawn a moment later.
        Thread.sleep(900)
        device.waitForIdle(1500)
        device.takeScreenshot(File(shots, "$language-$name.png"))
    }

    /** How long something took, kept with the pictures. */
    private fun speed(line: String) = File(shots, "$language-speed.txt").appendText(line + "\n")

    private fun until(what: String, limit: Long = TIMEOUT, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + limit
        while (!onMain(condition)) {
            if (System.currentTimeMillis() > end) {
                val state = if (finger.isEmpty()) "" else onMain { ", finger $finger, row ${model.viewport.row}, swipe ${model.viewport.swipe}, selection ${model.letters.selection != null}, tool ${model.marks.tool}" }
                shot("timeout")
                throw AssertionError("Timed out: $what$state")
            }
            Thread.sleep(100)
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun start(intent: Intent) {
        fun resumed() = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
        // The old window stays for a moment, and what it knows is of no use.
        val old = onMain { resumed() }
        target.startActivity(intent.setClass(target, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        until("activity") {
            val a = resumed().takeIf { it !== old }
            if (a is MainActivity) app = ViewModelProvider(a)[AppModel::class.java]
            a is MainActivity
        }
    }

    private fun demoFile(name: String = "avionika.pdf") = File(target.cacheDir, name).also { f ->
        instrumentation.context.assets.open(name).use { i -> f.outputStream().use { i.copyTo(it) } }
    }

    /** Hands [file] over like a file manager would. */
    private fun open(file: File, title: String = "Avionika.pdf", type: String = "application/pdf") {
        val uri = store(file, title, type)
        start(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        until("document", SLOW) { app.reader?.let { it.phase == ReaderModel.Phase.Ready && it.viewport.isReady } == true }
        find(By.text(s(R.string.bar_tools)))
        // The app may know the file from another test and continue where that one stopped.
        if (onMain { model.currentPage != 0 }) goTo(0)
    }

    private fun store(file: File, title: String, type: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, title)
            put(MediaStore.Downloads.MIME_TYPE, type)
        }
        val uri: Uri = target.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        target.contentResolver.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
        return uri
    }

    private fun note(words: String) {
        onMain {
            model.marks.choose(Tool.NOTE)
            model.marks.newText = 0 to PPoint(100f, 100f)
            model.marks.addText(words)
            model.marks.choose(Tool.VIEW)
        }
        until("note") { model.isDirty }
    }

    /** Where [words] are on screen, in the document [name] as it was opened. */
    private fun at(words: String, page: Int, name: String = "avionika.pdf"): Point {
        val r = runBlocking(Engine.dispatcher) {
            PdfSession.open(demoFile(name), fonts = BundledFonts(target)).run { search(page, words, SearchOptions()).first().quads.first().bounds.also { close() } }
        }
        return onMain {
            val vp = model.viewport
            val q = vp.toScreen(vp.visibleBoxes().first { it.page == page }, r)
            Point(q.centerX.toInt(), ((q.y0 + q.y1) / 2).toInt())
        }
    }

    /** Where a place on a page is on the screen. */
    private fun place(page: Int, x: Float, y: Float): Point = onMain {
        val vp = model.viewport
        vp.toScreen(vp.visibleBoxes().first { it.page == page }, PRect(x, y, x, y)).let { Point(it.x0.toInt(), it.y0.toInt()) }
    }

    private fun goTo(page: Int) {
        onMain { model.goTo(page) }
        until("page $page") { model.currentPage == page && model.scrollRequest == null }
        device.waitForIdle(1500)
    }

    private fun annotations(page: Int) = runBlocking { model.marks.notesOf(page).map { it.annot } }

    // ---- Tests --------------------------------------------------------------------------------

    @Test fun reads() {
        open(demoFile())
        shot("01-reader")
        tap(R.string.bar_contents)
        find(By.textContains("Qaldırıcı"))
        shot("02-contents")
        press(R.string.panel_thumbnails)
        find(By.desc(s(R.string.page_n, 2)))
        shot("03-thumbnails")
        press(R.string.panel_contents)
        click(By.textStartsWith("3. Qald"))
        until("chapter 3") { model.currentPage == 3 }
        shot("04-chapter")

        tap(R.string.bar_view)
        shot("05-view")
        tap(R.string.mode_oled)
        device.pressBack()
        assertEquals(ColorMode.OLED, onMain { app.settings.colorMode })
        shot("06-oled")
        onMain { app.settings.colorMode = ColorMode.NORMAL }

        press(R.string.search)
        find(By.clazz("android.widget.EditText")).text = "sürət"
        until("search results") { model.finder.search.hits.size > 10 && !model.finder.search.running }
        shot("07-search")
        // What is found is not behind the bar, and the search key goes on only when it is pressed again.
        until("the match in sight") { model.viewport.coverTop > model.viewport.topInset && model.finder.isHitVisible }
        val match = onMain { model.finder.search.current }
        device.pressEnter()
        device.waitForIdle(1000)
        assertEquals(match, onMain { model.finder.search.current })
        device.pressEnter()
        until("the next match") { model.finder.search.current == (match + 1) % model.finder.search.hits.size && model.finder.isHitVisible }
        // Alone it stands there ten times, and three times as often inside of longer words.
        val everywhere = onMain { model.finder.search.hits.size }
        click(By.text(s(R.string.search_word)))
        until("whole words") { model.finder.search.options.wholeWord && !model.finder.search.running && model.finder.search.hits.size in 1 until everywhere }
        click(By.desc(s(R.string.search_options)))
        find(By.text(s(R.string.search_case_hint)))
        shot("08-search-options")
        device.pressBack()
        find(By.res("search-text")).text = "yoxdurbelə"
        find(By.text(s(R.string.search_none)))
        device.pressBack()
        device.pressBack()
    }

    @Test fun findsAndReplaces() {
        open(demoFile())
        fun count(word: String) = runBlocking { (0 until model.pageCount).sumOf { p -> Regex(word, RegexOption.IGNORE_CASE).findAll(model.plainText(p)).count() } }
        val before = count("qüvvə")
        // Asked for while the search is open already, it is what the bar becomes.
        press(R.string.search)
        textField()
        closeKeyboard()
        tap(R.string.bar_tools)
        tap(R.string.find_replace)
        find(By.res("replace-text"))
        find(By.res("search-text")).text = "qüvvə"
        until("search results") { model.finder.search.hits.size == before && !model.finder.search.running }
        find(By.res("replace-text")).text = "təsir"
        tap(R.string.replace)
        until("one replaced", SLOW) { model.isDirty && model.finder.search.hits.size == before - 1 }
        assertEquals(before - 1, count("qüvvə"))
        shot("09-replace")
        tap(R.string.replace_all)
        until("all replaced", SLOW) { model.busy == null && !model.finder.search.running && model.finder.search.hits.isEmpty() }
        assertEquals(0, count("qüvvə"))
        shot("09-replaced-all")
        // All of them were one step.
        onMain { model.undo() }
        until("undone", SLOW) { model.busy == null && !model.finder.search.running && model.finder.search.hits.size == before - 1 }
        assertEquals(before - 1, count("qüvvə"))
        onMain { model.undo() }
        until("as before") { !model.isDirty }
        assertEquals(before, count("qüvvə"))
        device.pressBack()
    }

    @Test fun findsAndReplacesInWord() {
        open(demoFile("hesabat.docx"), "Hesabat.docx", DOCX_TYPE)
        tap(R.string.bar_edit_text)
        until("editor", SLOW) { app.word?.phase == WordModel.Phase.Ready }
        press(R.string.search)
        find(By.res("search-text")).text = "qanadın"
        until("found", SLOW) { app.word!!.found > 3 }
        val before = onMain { app.word!!.found }
        shot("65-word-search")
        press(R.string.search_options)
        tap(R.string.find_replace)
        find(By.res("replace-text")).text = "KANAT"
        tap(R.string.replace_all)
        until("replaced", SLOW) { app.word!!.found == 0 && app.word!!.isDirty }
        val xml = wordText()
        assertEquals(before, Regex("KANAT").findAll(xml).count())
        assertFalse("qanadın" in xml)
        press(R.string.close)
        press(R.string.undo)
        assertFalse("KANAT" in wordText())
    }

    /** Every switch of the view sheet has to do what it says when it is tapped. */
    @Test fun changesTheView() {
        try {
            open(demoFile())
            goTo(2)
            fun box(page: Int) = model.viewport.visibleBoxes().first { it.page == page }
            val size = onMain { box(2).factor }
            tap(R.string.bar_view)
            tap(R.string.trim)
            until("trimmed") { app.settings.trimMargins && box(2).crop.x0 > 20f }
            device.pressBack()
            shot("23-trimmed")
            assertEquals(2, onMain { model.currentPage })
            assertTrue("larger text", onMain { box(2).factor } > size * 1.15f)

            tap(R.string.bar_view)
            // In one column of pages there is no left and right.
            tap(R.string.rtl)
            assertFalse(onMain { app.settings.rtl })
            tap(R.string.flow_facing)
            tap(R.string.rtl)
            until("right to left") { app.settings.rtl && model.viewport.layout.rtl }
            device.pressBack()
            assertTrue(onMain { box(2).x > box(3).x })
            shot("24-right-to-left")
        } finally {
            onMain {
                app.settings.trimMargins = false
                app.settings.rtl = false
                app.settings.flow = PageFlow.SINGLE
                model.relayout()
            }
        }
        press(R.string.back)

        // Tapped is the small picture of the theme, not its name.
        press(R.string.settings)
        tap(R.string.theme)
        val name = settled(find(By.text(s(R.string.theme_oled)))).visibleBounds
        device.click(name.centerX(), name.top - name.height() * 3)
        until("theme") { app.settings.theme == ThemeMode.OLED }
        shot("09-themes")
        device.pressBack()
        onMain { app.settings.theme = ThemeMode.SYSTEM }
    }

    /** Where the last sweep began, for the message of a test that fails. */
    private var finger = ""

    /** A finger that goes sideways to [to], given as parts of the screen, and may rest there. [y] is a part of the space between the bars. */
    private fun sweep(from: Float, to: Float, y: Float, rest: Long = 200, atRest: () -> Unit = {}) {
        val start = SystemClock.uptimeMillis()
        val steps = 24
        val page = find(By.res("page")).visibleBounds
        val height = onMain { model.viewport.run { topInset + (this.height - topInset - bottomInset) * y } }
        finger = "from ${page.left + page.width() * from}, $height on $page"
        fun send(action: Int, part: Float) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, page.left + page.width() * (from + (to - from) * part), height, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.uiAutomation.injectInputEvent(event, true)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        for (i in 1..steps) {
            SystemClock.sleep(8)
            send(MotionEvent.ACTION_MOVE, i / steps.toFloat())
        }
        // Long enough for the speed of the finger to be forgotten.
        if (rest > 0) {
            SystemClock.sleep(rest)
            send(MotionEvent.ACTION_MOVE, 1f)
        }
        atRest()
        send(MotionEvent.ACTION_UP, 1f)
    }

    /** A touch that arrives late because the app was busy can still become a swipe. */
    @Test fun swipesCountWhenThePhoneIsSlow() {
        open(demoFile())
        goTo(2)
        onMain {
            app.settings.continuous = false
            model.relayout()
        }
        try {
            val page = find(By.res("page")).visibleBounds
            var start = SystemClock.uptimeMillis()
            // The page is seen only between the bars, but its touches count from the top of the screen.
            var y = page.top + page.height() * 0.4f
            fun send(action: Int, part: Float, wait: Boolean) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, page.left + page.width() * (0.8f - 0.5f * part), y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                instrumentation.uiAutomation.injectInputEvent(event, wait)
                event.recycle()
            }
            // The touch itself is heard of too late, and the finger goes on after that.
            Handler(Looper.getMainLooper()).post { SystemClock.sleep(900) }
            send(MotionEvent.ACTION_DOWN, 0f, wait = true)
            for (i in 1..20) {
                SystemClock.sleep(20)
                send(MotionEvent.ACTION_MOVE, i / 20f, wait = true)
            }
            send(MotionEvent.ACTION_UP, 1f, wait = true)
            until("turned") { model.viewport.swipe == 0f && model.currentPage == 3 }
            assertNull(onMain { model.letters.selection })

            // The touch is heard of at once, but what the finger does next only after the time of a long press.
            start = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_DOWN, 0f, wait = true)
            Handler(Looper.getMainLooper()).post { SystemClock.sleep(900) }
            for (i in 1..20) {
                SystemClock.sleep(10)
                send(MotionEvent.ACTION_MOVE, i / 20f, wait = false)
            }
            send(MotionEvent.ACTION_UP, 1f, wait = true)
            until("turned again") { model.viewport.swipe == 0f && model.currentPage == 4 }
            assertNull(onMain { model.letters.selection })

            // The page follows the finger already when the app gets busy, as with drawing the next one.
            start = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_DOWN, 0f, wait = true)
            for (i in 1..2) {
                SystemClock.sleep(10)
                send(MotionEvent.ACTION_MOVE, i / 20f, wait = true)
            }
            Handler(Looper.getMainLooper()).post { SystemClock.sleep(900) }
            for (i in 3..20) {
                SystemClock.sleep(10)
                send(MotionEvent.ACTION_MOVE, i / 20f, wait = false)
            }
            send(MotionEvent.ACTION_UP, 1f, wait = true)
            until("turned once more") { model.viewport.swipe == 0f && model.currentPage == 5 }
            assertNull(onMain { model.letters.selection })

            // Below the page there is nothing to select, however long the finger rests there before it moves.
            onMain { model.viewport.applyFit(FitMode.PAGE) }
            y = onMain { val vp = model.viewport; val box = vp.visibleBoxes().single(); vp.toScreen(box, box.crop).y1 + 12 }
            start = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_DOWN, 0f, wait = true)
            SystemClock.sleep(900)
            for (i in 1..20) {
                SystemClock.sleep(10)
                send(MotionEvent.ACTION_MOVE, i / 20f, wait = true)
            }
            send(MotionEvent.ACTION_UP, 1f, wait = true)
            until("turned from below") { model.viewport.swipe == 0f && model.currentPage == 6 }
        } finally {
            onMain {
                app.settings.continuous = true
                model.relayout()
            }
        }
    }

    /** A finger that goes [by] px to the left until the system takes it. */
    private fun takenAway(x: Float, y: Float, by: Float) {
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, part: Float) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x - by * part, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.uiAutomation.injectInputEvent(event, true)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        if (by > 0) for (i in 1..10) {
            SystemClock.sleep(8)
            send(MotionEvent.ACTION_MOVE, i / 10f)
        }
        send(MotionEvent.ACTION_CANCEL, 1f)
    }

    /** The button with the page number lies where the thumb starts to turn a page. */
    @Test fun theNumberButtonLeavesSwipesToThePage() {
        open(demoFile())
        goTo(4)
        try {
            onMain {
                app.settings.continuous = false
                model.relayout()
            }
            fun button() = find(By.text("${onMain { model.currentPage } + 1}")).visibleBounds
            var at = button()
            // At the very edge the swipe would belong to Android and go back.
            val gestures = target.getSystemService(WindowManager::class.java).currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.systemGestures()).right
            device.swipe(minOf(at.centerX(), device.displayWidth - gestures - 12), at.centerY(), device.displayWidth / 4, at.centerY(), 20)
            until("turned from the button") { model.viewport.swipe == 0f && model.currentPage == 5 }
            at = button()
            device.swipe(at.centerX(), at.centerY(), at.centerX(), at.centerY() + device.displayHeight / 4, 40)
            until("went through the pages") { model.currentPage > 6 }
            at = button()
            device.click(at.centerX(), at.centerY())
            find(By.clazz("android.widget.EditText")).text = "3"
            tap(R.string.ok)
            until("went to the page") { model.currentPage == 2 }

            // Android takes a touch away when it becomes its own gesture. That is no tap, no swipe and no stroke of the pen.
            find(By.text(s(R.string.bar_tools)))
            at = button()
            takenAway(at.exactCenterX(), at.exactCenterY(), 0f)
            val y = at.exactCenterY() - 200
            takenAway(device.displayWidth * 0.8f, y, device.displayWidth * 0.5f)
            onMain { model.marks.choose(Tool.INK) }
            takenAway(device.displayWidth * 0.7f, y, device.displayWidth * 0.2f)
            onMain { model.marks.choose(Tool.VIEW) }
            Thread.sleep(1_000)
            assertFalse("The button was not tapped", device.hasObject(By.clazz("android.widget.EditText")))
            assertEquals(2, onMain { model.currentPage })
            assertEquals(0f, onMain { model.viewport.swipe })
            assertFalse(onMain { model.isDirty })
        } finally {
            onMain {
                app.settings.continuous = true
                model.relayout()
            }
        }
    }

    @Test fun turnsPagesLikeABook() {
        fun set(flow: PageFlow) = onMain {
            app.settings.continuous = false
            app.settings.flow = flow
            model.relayout()
        }
        try {
            open(demoFile())
            goTo(2)
            set(PageFlow.SINGLE)
            val vp = model.viewport
            sweep(0.9f, 0.4f, 0.8f) {
                assertTrue("the page follows the finger", onMain { vp.swipe } < -vp.width * 0.4f)
                assertEquals("the page is still in hand", 2, onMain { model.currentPage })
                shot("25-turning")
            }
            until("turned") { vp.swipe == 0f && model.currentPage == 3 }
            // Let go too early, the page falls back.
            sweep(0.9f, 0.75f, 0.8f)
            until("fallen back") { vp.swipe == 0f }
            assertEquals(3, onMain { model.currentPage })
            sweep(0.1f, 0.6f, 0.2f) { shot("26-turning-back") }
            until("turned back") { vp.swipe == 0f && model.currentPage == 2 }
            // Before the first page there is nothing to turn.
            goTo(0)
            sweep(0.1f, 0.9f, 0.5f)
            until("stays") { vp.swipe == 0f }
            assertEquals(0, onMain { model.currentPage })
            // Swipes in quick succession turn a page each, even while the last one is still falling.
            repeat(5) { sweep(0.8f, 0.3f, 0.7f, rest = 0) }
            until("five pages on") { vp.swipe == 0f && model.currentPage == 5 }

            goTo(0)
            set(PageFlow.FACING_COVER)
            sweep(0.9f, 0.35f, 0.8f) { shot("27-turning-cover") }
            until("opened") { vp.swipe == 0f && model.currentPage == 1 }
            sweep(0.9f, 0.4f, 0.8f) { shot("28-turning-two") }
            until("turned two") { vp.swipe == 0f && model.currentPage == 3 }

            // Through the whole document and back, at every height of the finger, on dark paper too.
            for (flow in listOf(PageFlow.SINGLE, PageFlow.FACING)) {
                goTo(0)
                set(flow)
                onMain { app.settings.colorMode = if (flow == PageFlow.SINGLE) ColorMode.NORMAL else ColorMode.OLED }
                val rows = onMain { vp.layout.rows.size }
                for (i in 1 until rows) {
                    sweep(0.9f, 0.3f, 0.1f + 0.8f * i / rows, rest = 0)
                    until("row $i") { vp.swipe == 0f && vp.row == i }
                }
                for (i in rows - 2 downTo 0) {
                    sweep(0.1f, 0.7f, 0.1f + 0.8f * i / rows, rest = 0)
                    until("back at row $i") { vp.swipe == 0f && vp.row == i }
                }
            }
        } finally {
            onMain {
                app.settings.colorMode = ColorMode.NORMAL
                app.settings.continuous = true
                app.settings.flow = PageFlow.SINGLE
                model.relayout()
            }
        }
    }

    /** Another app may hand over documents of its own, but not name FDP's private files. */
    @Test fun keepsItsFilesToItself() {
        val own = "content://${target.packageName}.files/documents/x.pdf".toUri()
        assertFalse(isForeign(own, target.packageName))
        assertFalse(isForeign(own.toString().replace("://", "://0@").toUri(), target.packageName))
        assertFalse(isForeign("file:///data/user/0/${target.packageName}/files/x.pdf".toUri(), target.packageName))
        assertTrue(isForeign("content://com.android.externalstorage.documents/document/x".toUri(), target.packageName))
        for (good in listOf("https://github.com", "HTTP://example.org", "mailto:a@example.org", "tel:123")) assertTrue(good, isWebLink(good))
        for (bad in listOf("file:///sdcard/a.pdf", "content://x/y", "intent://x#Intent;end", "javascript:alert(1)", "market://details", "x")) assertFalse(bad, isWebLink(bad))
    }

    /**
     * A quick flick of the finger. The times are those of a real screen that reports every 8 ms: with
     * UiDevice.swipe the speed would depend on how fast the emulator happens to be.
     */
    private fun flick(x: Float, from: Float, to: Float) {
        val start = SystemClock.uptimeMillis()
        val steps = 12
        fun send(action: Int, step: Int) {
            val time = start + step * 8L
            SystemClock.sleep((time - SystemClock.uptimeMillis()).coerceAtLeast(0))
            val event = MotionEvent.obtain(start, time, action, x, from + (to - from) * step / steps, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.uiAutomation.injectInputEvent(event, action != MotionEvent.ACTION_MOVE)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0)
        for (i in 1..steps) send(MotionEvent.ACTION_MOVE, i)
        send(MotionEvent.ACTION_UP, steps)
        SystemClock.sleep(250)
    }

    /** A finger that is at each place of [path] at its time (ms). Between two of them it moves evenly. */
    private fun touch(vararg path: Triple<Int, Float, Float>) {
        touch({ instrumentation.uiAutomation.injectInputEvent(it, it.action != MotionEvent.ACTION_MOVE) }, path)
        SystemClock.sleep(300)
    }

    /** The same without a pause after it and straight to the window, so that the next touch can still be a second tap. */
    private fun touchDirectly(vararg path: Triple<Int, Float, Float>) = touch({ event ->
        onMain {
            WindowInspector.getGlobalWindowViews().last { it.isShown }.let { window ->
                val corner = IntArray(2).also(window::getLocationOnScreen)
                event.offsetLocation(-corner[0].toFloat(), -corner[1].toFloat())
                window.dispatchTouchEvent(event)
            }
        }
    }, path)

    private fun touch(give: (MotionEvent) -> Unit, path: Array<out Triple<Int, Float, Float>>) {
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, after: Long, x: Float, y: Float) {
            SystemClock.sleep((start + after - SystemClock.uptimeMillis()).coerceAtLeast(0))
            val event = MotionEvent.obtain(start, start + after, action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            give(event)
            event.recycle()
        }
        path.first().let { (time, x, y) -> send(MotionEvent.ACTION_DOWN, time.toLong(), x, y) }
        for ((a, b) in path.toList().zipWithNext()) {
            val steps = ((b.first - a.first) / 16).coerceAtLeast(1)
            for (i in 1..steps) {
                val k = i / steps.toFloat()
                send(MotionEvent.ACTION_MOVE, a.first + ((b.first - a.first) * k).toLong(), a.second + (b.second - a.second) * k, a.third + (b.third - a.third) * k)
            }
        }
        path.last().let { (time, x, y) -> send(MotionEvent.ACTION_UP, time + 16L, x, y) }
    }

    /** Fingers are thick and never quite still. */
    @Test fun selectsWithAnUnsteadyFinger() {
        open(demoFile())
        goTo(1)
        val dp = target.resources.displayMetrics.density
        val word = at("qüvvə", 1)
        val x = word.x.toFloat()
        val y = word.y.toFloat()
        // Pressed down it rolls a little, further than what counts as moving otherwise. It also may miss the letters.
        for ((dx, dy) in listOf(0f to 0f, 12f to 0f, 0f to 11f, -8f to -8f)) {
            touch(Triple(0, x, y), Triple(200, x, y), Triple(380, x + dx * dp, y + dy * dp), Triple(900, x + dx * dp, y + dy * dp))
            until("selected in spite of $dx, $dy") { model.letters.selection?.text == "qüvvə" }
            onMain { model.letters.clearSelection() }
        }
        // A finger that moves at once still moves the page.
        val before = onMain { model.viewport.oy }
        touch(Triple(0, x, y), Triple(160, x, y - 120 * dp), Triple(900, x, y - 120 * dp))
        assertTrue(onMain { model.letters.selection == null && model.viewport.oy < before - 60 * dp })

        // Along a line, a little below its middle: nothing was marked this way.
        goTo(1)
        val place = at("qüvvə", 1)
        val line = onMain { model.viewport.scale * 5 }
        for (tool in listOf(Tool.HIGHLIGHT, Tool.REDACT)) {
            val count = annotations(1).size
            onMain { model.marks.choose(tool) }
            touch(Triple(0, place.x.toFloat(), place.y + line), Triple(300, place.x + 60 * dp, place.y + line))
            until("$tool") { annotations(1).size == count + 1 }
            assertTrue(annotations(1).last().rect.let { it.width > it.height })
        }
        onMain { model.marks.choose(Tool.VIEW) }
        shot("16-unsteady")
    }

    /** Drawing a page full of pictures takes seconds, and all that time no word could be selected. */
    @Test fun selectsWhileTheEngineIsBusy() {
        open(demoFile())
        goTo(1)
        // Far enough down for the buttons to float above it.
        val word = at("etmir. Təyyarənin qanadı", 1)
        val x = word.x.toFloat()
        val y = word.y.toFloat()
        until("its letters are known") { !model.letters.lacksText(1) }
        val release = CountDownLatch(1)
        val busy = thread { runBlocking(Engine.dispatcher) { release.await(60, TimeUnit.SECONDS) } }
        try {
            touch(Triple(0, x, y), Triple(1_200, x, y))
            until("selected at once", 3_000) { model.letters.selection?.text == "Təyyarənin" }
            assertTrue(busy.isAlive)
        } finally {
            release.countDown()
            busy.join()
        }

        // Beside the handle at the end: held there, the finger means the word below it. It was taken for the handle, and nothing happened.
        val dp = target.resources.displayMetrics.density
        val (at, meant) = onMain {
            val vp = model.viewport
            val box = vp.visibleBoxes().first { it.page == 1 }
            val end = vp.toScreen(box, model.letters.selection!!.quads.last().lr)
            Offset(end.x + 25 * dp, end.y + 9 * dp).let { it to vp.toPage(box, it.x, it.y) }
        }
        val reach = onMain { 32 * dp / model.viewport.let { vp -> vp.scale * vp.visibleBoxes().first { it.page == 1 }.factor } }
        val expected = runBlocking(Engine.dispatcher) { PdfSession.open(demoFile(), fonts = BundledFonts(target)).use { it.pageText(1).run { copy(wordAt(meant, reach)!!) } } }
        assertNotEquals("Təyyarənin", expected)
        touch(Triple(0, at.x, at.y), Triple(1_200, at.x, at.y))
        until("$expected beside the handle") { model.letters.selection?.text == expected }
        shot("16-beside-the-handle")
        // Moved at once, it still pulls the end of the selection.
        val (from, length) = onMain {
            val vp = model.viewport
            val end = vp.toScreen(vp.visibleBoxes().first { it.page == 1 }, model.letters.selection!!.quads.last().lr)
            Offset(end.x + 6 * dp, end.y + 9 * dp) to model.letters.selection!!.text.length
        }
        touch(Triple(0, from.x, from.y), Triple(300, from.x - 12 * dp, from.y + 40 * dp), Triple(500, from.x - 12 * dp, from.y + 40 * dp))
        until("a longer selection") { model.letters.selection!!.text.length > length }
    }

    /** What impatient fingers do. Each of these did nothing, or zoomed. */
    @Test fun selectsForHastyFingers() {
        open(demoFile())
        goTo(1)
        val dp = target.resources.displayMetrics.density
        val word = at("etmir. Təyyarənin qanadı", 1)
        val x = word.x.toFloat()
        val y = word.y.toFloat()
        val scale = onMain { model.viewport.scale }
        fun bars() = device.wait(Until.hasObject(By.desc(s(R.string.more))), 2_000) == true
        fun selected(what: String) {
            until(what) { model.letters.selection?.text == "Təyyarənin" }
            onMain { model.letters.clearSelection() }
            assertEquals(what, scale, onMain { model.viewport.scale }, 0.001f)
        }
        // A tap, and the same place again at once, this time held.
        touchDirectly(Triple(0, x, y), Triple(40, x, y))
        touchDirectly(Triple(0, x, y), Triple(1_200, x, y))
        selected("the second touch")
        assertTrue("the bars stay", bars())
        // A tap elsewhere, and then the word.
        touchDirectly(Triple(0, x, y + 150 * dp), Triple(40, x, y + 150 * dp))
        touchDirectly(Triple(0, x, y), Triple(1_200, x, y))
        selected("a touch soon after one elsewhere")
        assertFalse("the first tap counts as well", bars())
        // It slips when it comes down, which moves the page a little, and then rests.
        touchDirectly(Triple(0, x, y - 14 * dp), Triple(100, x, y), Triple(1_400, x, y))
        until("after slipping") { model.letters.selection != null }
        shot("16-hasty")
        onMain { model.letters.clearSelection() }
        // Two quick taps still zoom.
        touchDirectly(Triple(0, x, y), Triple(40, x, y))
        touchDirectly(Triple(0, x, y), Triple(40, x, y))
        until("zoomed") { model.viewport.scale > scale * 1.2f }
        assertNull(onMain { model.letters.selection })
    }

    /** The voice of the emulator may be missing, so what it would say is told here. */
    @Test fun showsWhatIsReadAloud() {
        open(demoFile())
        val text = runBlocking { model.aloud.textOf(1) }
        val sentence = onMain { Speech.sentences(text) }.first { "qüvvə" in it.text }
        val word = sentence.text.indexOf("qüvvə").let { sentence.placeOf(it, it + 5) }
        onMain { model.aloud.show(Speech.Said(1, sentence.whole, word)) }
        until("the page turns to it") { model.aloud.spoken?.word?.size == 1 && model.viewport.isVisible(1, model.aloud.spoken!!.word.single().bounds) }
        val at = at("qüvvə", 1)
        shot("17-read-aloud")
        assertTrue(onMain { model.viewport.run { toScreen(visibleBoxes().first { it.page == 1 }, model.aloud.spoken!!.word.single().bounds) } }.inset(-4f).contains(PPoint(at.x.toFloat(), at.y.toFloat())))

        // Whoever looks at something else is left alone, until they are back.
        goTo(4)
        onMain { model.aloud.show(Speech.Said(1, sentence.whole, null)) }
        until("shown") { model.aloud.spoken?.word?.isEmpty() == true }
        Thread.sleep(1_000)
        assertEquals(4, onMain { model.currentPage })
        goTo(1)
        onMain { model.aloud.show(Speech.Said(1, sentence.whole, word)) }
        until("in sight again") { !model.aloud.looksElsewhere }
        onMain { model.aloud.show(null) }
        until("the end") { model.aloud.spoken == null }

        // With a voice or without one: it says something or tells that it cannot.
        onMain { app.speech.read(1..1, 1f, model.aloud) }
        until("a voice or a message", SLOW) { model.aloud.spoken != null || app.speech.state == Speech.State.OFF }
        speed("reading aloud: ${onMain { app.speech.state }}")
        if (onMain { app.speech.state != Speech.State.OFF }) {
            shot("18-voice")
            onMain { app.speech.stop() }
        }
        until("silence") { model.aloud.spoken == null && app.speech.state == Speech.State.OFF }
    }

    /** The first page must not wait for all others, and pages of another size must find their place afterwards. */
    @Test fun opensLongDocumentsAtOnce() {
        val long = File(target.cacheDir, "thick.pdf")
        val count = 3000
        long.outputStream().buffered().use { out ->
            val places = ArrayList<Int>()
            var at = 0
            fun write(text: String) = text.toByteArray(Charsets.ISO_8859_1).let { at += it.size; out.write(it) }
            fun add(text: String) {
                places += at
                write("${places.size} 0 obj\n$text\nendobj\n")
            }
            write("%PDF-1.7\n")
            add("<</Type/Catalog/Pages 2 0 R>>")
            add("<</Type/Pages/Count $count/Resources<</Font<</F1 3 0 R>>>>/Kids[${(0 until count).joinToString(" ") { "${it + 5} 0 R" }}]>>")
            add("<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>")
            val text = "BT /F1 40 Tf 72 400 Td (FDP) Tj ET"
            add("<</Length ${text.length}>>stream\n$text\nendstream")
            for (i in 0 until count) add("<</Type/Page/Parent 2 0 R/Contents 4 0 R/MediaBox[0 0 ${if (i > 20 && i % 10 == 3) "842 595" else "595 842"}]>>")
            val table = at
            write("xref\n0 ${places.size + 1}\n0000000000 65535 f \n" + places.joinToString("") { "%010d 00000 n \n".format(Locale.ROOT, it) })
            write("trailer<</Size ${places.size + 1}/Root 1 0 R>>\nstartxref\n$table\n%%EOF")
        }
        val start = SystemClock.uptimeMillis()
        open(long, "Qalın.pdf")
        until("first page") { model.renderer.base.isNotEmpty() }
        speed("3000 pages: first page after ${SystemClock.uptimeMillis() - start} ms")
        until("all sizes") { model.pageSizes[2993].width == 842f }
        assertEquals(0, onMain { model.currentPage })
        goTo(2502)
        until("shown") { model.renderer.base[2502] != null }
        shot("29-long")
        assertEquals(listOf(595f, 842f), onMain { listOf(model.pageSizes[2502].width, model.viewport.layout.boxOf(2503).crop.width) })
    }

    /** A Word document that has not changed is not laid out twice, and a changed one is. */
    @Test fun opensWordDocumentsFasterTheSecondTime() {
        val kept = File(target.cacheDir, "word")
        kept.listFiles()?.forEach { it.delete() }
        var start = SystemClock.uptimeMillis()
        open(demoFile("hesabat.docx"), "Tez.docx", DOCX_TYPE)
        val first = SystemClock.uptimeMillis() - start
        val pages = onMain { model.pageCount }
        val uri = onMain { model.uri }
        val name = kept.list()!!.single()
        fun again() {
            onMain { app.closeReader() }
            onMain { app.open(uri) }
            until("document again", SLOW) { app.reader?.let { it.phase == ReaderModel.Phase.Ready && it.viewport.isReady } == true }
        }
        start = SystemClock.uptimeMillis()
        again()
        speed("Word document: $first ms, again: ${SystemClock.uptimeMillis() - start} ms")
        assertEquals(pages, onMain { model.pageCount })
        assertEquals(name, kept.list()!!.single())
        val blank = File(target.cacheDir, "blank.docx").also(WordFile::createBlank)
        target.contentResolver.openOutputStream(uri, "wt")!!.use { o -> blank.inputStream().use { it.copyTo(o) } }
        again()
        assertTrue(name != kept.list()!!.single())
        assertEquals(1, onMain { model.pageCount })
        assertNotNull(onMain { model.word })
    }

    /** What Word wrote before 2007 is read like any other document, and never written over. */
    @Test fun readsOldWordDocuments() {
        val old = demoFile("hesabat.doc")
        open(old, "Köhnə.doc", OLD_WORD_TYPE)
        shot("04-old-word")
        assertTrue(onMain { model.title.startsWith("Köhnə") && model.title.endsWith(".doc") && model.pageCount > 1 })
        assertTrue("Uçuş idarəetmə sistemləri" in runBlocking { model.plainText(0) })
        val shared = runBlocking(Dispatchers.Main) { model.saving.sharedCopy() }!!
        assertTrue(shared.name.endsWith(".doc") && shared.readBytes().contentEquals(old.readBytes()))
        tap(R.string.bar_edit_text)
        until("editor", SLOW) { app.word?.phase == WordModel.Phase.Ready }
        assertNull(onMain { app.word!!.uri })
        assertTrue(onMain { app.word!!.title.endsWith(".docx") })
        shot("04-old-word-edited")
        onMain { app.closeEditor(reopen = false) }
        until("reader") { app.screen == Screen.READER }
    }

    /** Several documents are open at once, and each keeps its place and its changes while another is read. */
    @Test fun goesFromOneOpenDocumentToAnother() {
        open(demoFile(), "Mühazirə.pdf")
        goTo(4)
        val first = onMain { model }
        val second = store(demoFile("hesabat.docx"), "Hesabat işi.docx", DOCX_TYPE)
        onMain { app.library.update(second.toString(), "Hesabat işi.docx") }
        press(R.string.open_another)
        shot("05-open-another")
        click(By.text("Hesabat işi.docx"))
        until("the second document", SLOW) { app.reader !== first && app.reader?.let { it.phase == ReaderModel.Phase.Ready && it.viewport.isReady } == true }
        assertEquals(2, onMain { app.readers.size })
        note("İkinci")
        shot("05-two-documents")
        val other = onMain { model }
        // A document that the app knows already keeps the name that it has there.
        val name = onMain { first.title }
        click(By.text(name))
        until("the first document") { app.reader === first }
        until("its page") { first.viewport.isReady && first.currentPage == 4 && first.renderer.base[4] != null }
        shot("05-first-again")
        note("Birinci")
        // The work on both is kept when the app is left.
        onMain { app.safe.onBackground() }
        until("copies") { listOf("document.pdf", "document-2.pdf").all { File(target.filesDir, "recovery/$it").exists() } }
        // Documents without changes make room for others, and only those.
        for (n in 1..5) {
            // The same contents would be the same document.
            val file = demoFile("formula.pdf").apply { appendText("\n%$n\n") }
            val next = store(file, "Əlavə $n.pdf", "application/pdf")
            onMain { app.open(next) }
            until("document $n", SLOW) { app.reader?.let { it.title.startsWith("Əlavə $n") && it.phase == ReaderModel.Phase.Ready } == true }
        }
        assertEquals(AppModel.MOST_OPEN, onMain { app.readers.size })
        assertTrue(onMain { first in app.readers && other in app.readers && app.readers.none { it.title.startsWith("Əlavə 1") } })
        shot("05-many-documents")
        // When memory is short, only the page on the screen stays.
        onMain { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).first().onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) }
        assertTrue(onMain { app.readers.all { it === app.reader || it.renderer.base.isEmpty() } })
        assertTrue(onMain { model.renderer.base.isNotEmpty() })
        onMain { app.switchTo(first) }
        until("the first document again") { first.renderer.base[first.currentPage] != null }
        click(By.descStartsWith(s(R.string.close_document, name)))
        find(By.text(s(R.string.unsaved_title)))
        tap(R.string.discard)
        until("closed") { first !in app.readers && app.screen == Screen.READER }
        assertEquals(1, runBlocking { other.marks.notesOf(0).size })
        assertFalse(File(target.filesDir, "recovery/document.pdf").exists())
        while (onMain { app.reader != null }) onMain { app.closeReader() }
        assertEquals(Screen.HOME, onMain { app.screen })
    }

    /** Scrolling must never show empty paper, however fast it goes. */
    @Test fun scrollsWithoutGaps() {
        val long = File(target.cacheDir, "long.pdf")
        runBlocking(Engine.dispatcher) {
            val demo = demoFile()
            PdfSession.open(demo, fonts = BundledFonts(target)).run {
                repeat(9) { pages.insertDocument(pageCount, demo) }
                saver.save(long)
                close()
            }
        }
        open(long, "Uzun.pdf")
        assertEquals(110, onMain { model.pageCount })
        device.waitForIdle(3000)

        var frames = 0
        var empty = 0
        var blurred = 0
        var steps = 0
        var longest = 0L
        var last = 0L
        var position = Triple(0, 0f, 0f)
        val watch = object : Choreographer.FrameCallback {
            override fun doFrame(now: Long) {
                val vp = model.viewport
                val pages = vp.visibleBoxes().map { it.page }
                frames++
                if (pages.any { model.renderer.base[it] == null && model.renderer.cachedThumbnail(it) == null }) empty++
                if (pages.any { model.renderer.base[it] == null }) blurred++
                val at = Triple(model.currentPage, vp.ox, vp.oy)
                if (at != position) steps++
                position = at
                if (last != 0L) longest = maxOf(longest, now - last)
                last = now
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
        val ready = onMain { (0..30).count { model.renderer.cachedThumbnail(it) != null } }
        onMain { Choreographer.getInstance().postFrameCallback(watch) }
        val x = device.displayWidth / 2f
        val h = device.displayHeight
        repeat(4) { flick(x, h * 0.7f, h * 0.35f) }
        Thread.sleep(2500)
        val reached = onMain { model.currentPage }
        repeat(2) { flick(x, h * 0.35f, h * 0.7f) }
        Thread.sleep(2500)
        onMain { Choreographer.getInstance().removeFrameCallback(watch) }
        val report = "$ready previews before, reached page $reached, $frames frames, $steps steps, $empty with empty paper, $blurred with a preview, longest ${longest / 1_000_000} ms"
        Log.i("FDP-scroll", report)
        File(shots, "$language-scroll.txt").writeText(report)
        assertTrue(report, reached >= 10)
        assertTrue(report, onMain { model.currentPage } < reached)
        // A fling is a movement in many small steps, also when the phone's animations are off.
        assertTrue(report, steps > 60)
        assertTrue(report, empty <= frames / 50)
        until("sharp page") { model.viewport.visibleBoxes().all { model.renderer.base[it.page] != null } }
        shot("09-after-fling")
    }

    @Test fun turnsWithTheDevice() {
        open(demoFile())
        goTo(4)
        try {
            device.setOrientationLeft()
            until("landscape") { model.viewport.width > model.viewport.height }
            assertEquals(4, onMain { model.currentPage })
            shot("08-landscape")
            press(R.string.more)
            // The menu is taller than the screen now.
            val item = find(By.text(s(R.string.share))).visibleCenter
            device.swipe(item.x, device.displayHeight * 3 / 4, item.x, device.displayHeight / 5, 30)
            tap(R.string.properties)
            find(By.text("210 × 297 mm"))
            device.pressBack()
            device.wait(Until.gone(By.text("210 × 297 mm")), TIMEOUT)
            tap(R.string.bar_tools)
            tap(R.string.tool_pages)
            find(By.desc(s(R.string.page_n, 5)))
            shot("09-landscape-pages")
            press(R.string.back)
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    @Test fun erasesAWholeStrokeOrAPartOfIt() {
        open(demoFile())
        goTo(1)
        tap(R.string.bar_annotate)
        press(R.string.tool_ink)
        val a = at("Əsas anlayışlar", 1)
        val left = device.displayWidth / 5
        val middle = device.displayWidth / 2
        val right = device.displayWidth * 4 / 5
        device.swipe(left, a.y, right, a.y, 20)
        until("a line") { annotations(1).size == 1 }
        val full = annotations(1).single().rect.width

        press(R.string.tool_eraser)
        tap(R.string.eraser_part)
        find(By.desc(s(R.string.eraser_size)))
        device.swipe(middle, a.y, right + 40, a.y, 30)
        until("half a line") { annotations(1).singleOrNull()?.rect?.width?.let { it > full * 0.3f && it < full * 0.6f } == true }
        shot("11-eraser")
        // One movement, one undo.
        press(R.string.undo)
        until("the line again") { annotations(1).single().rect.width.let { kotlin.math.abs(it - full) < 1f } }
        tap(R.string.eraser_stroke)
        device.click(middle, a.y)
        until("no line") { annotations(1).isEmpty() }
        press(R.string.undo)
        until("undo") { annotations(1).size == 1 }
    }

    /** The eraser takes marks on text too, and each tool has one that takes only its own. */
    @Test fun erasesMarksWithTheirOwnEraser() {
        open(demoFile())
        goTo(1)
        tap(R.string.bar_annotate)
        // A line that is as wide as the text. The bar begins with highlighting.
        val a = at("Müasir avionika", 1)
        val left = device.displayWidth / 5
        val right = device.displayWidth * 4 / 5
        fun of(kind: AnnotKind) = annotations(1).filter { it.kind == kind }
        device.swipe(left, a.y, right, a.y, 20)
        until("a highlight") { of(AnnotKind.HIGHLIGHT).size == 1 }
        val marked = of(AnnotKind.HIGHLIGHT).single().rect.width
        press(R.string.tool_underline)
        device.swipe(left, a.y, right, a.y, 20)
        until("a line below") { of(AnnotKind.UNDERLINE).size == 1 }
        val full = of(AnnotKind.UNDERLINE).single().rect.width

        val own = s(R.string.eraser_of, s(R.string.tool_underline))
        click(By.desc(own))
        tap(R.string.eraser_part)
        val r = of(AnnotKind.UNDERLINE).single().rect
        val end = place(1, r.x1, r.centerY)
        device.swipe(end.x - 60, end.y, end.x + 40, end.y, 30)
        until("a shorter line below") { of(AnnotKind.UNDERLINE).singleOrNull()?.rect?.width?.let { it < full - 5 } == true }
        shot("11-own-eraser")
        assertEquals(marked, of(AnnotKind.HIGHLIGHT).single().rect.width, 0.1f)
        tap(R.string.eraser_stroke)
        val rest = of(AnnotKind.UNDERLINE).single().rect.let { place(1, it.x0 + 8, it.centerY) }
        device.click(rest.x, rest.y)
        until("no line below") { of(AnnotKind.UNDERLINE).isEmpty() }
        assertEquals(1, of(AnnotKind.HIGHLIGHT).size)
        press(R.string.tool_eraser)
        device.click(rest.x, rest.y)
        until("nothing") { annotations(1).isEmpty() }
        press(R.string.undo)
        until("undo") { of(AnnotKind.HIGHLIGHT).size == 1 }
        // Another tool begins with drawing.
        press(R.string.tool_highlight)
        assertFalse(onMain { model.marks.erases })
        val bar = find(By.desc(s(R.string.tool_ink))).visibleCenter
        device.swipe(device.displayWidth * 3 / 4, bar.y, device.displayWidth / 5, bar.y, 30)
        press(R.string.tool_rectangle)
        click(By.desc(s(R.string.eraser_of, s(R.string.tool_rectangle))))
        find(By.text(s(R.string.eraser_only, s(R.string.tool_rectangle))))
        shot("11-tool-eraser")
    }

    @Test fun annotates() {
        open(demoFile())
        goTo(1)
        val word = at("qüvvə", 1)
        device.swipe(word.x, word.y, word.x, word.y, 200)
        find(By.desc(s(R.string.copy)))
        shot("10-selection")
        press(R.string.tool_highlight)
        until("highlight") { model.canUndo && model.isDirty }

        tap(R.string.bar_annotate)
        press(R.string.tool_ink)
        val a = at("Əsas anlayışlar", 1)
        device.swipe(arrayOf(Point(a.x - 100, a.y), Point(a.x + 100, a.y + 60), Point(a.x + 300, a.y - 20), Point(a.x + 420, a.y + 40)), 12)
        // The bar has more tools than fit on a phone.
        val bar = find(By.desc(s(R.string.tool_ink))).visibleCenter
        device.swipe(device.displayWidth * 3 / 4, bar.y, device.displayWidth / 5, bar.y, 30)
        press(R.string.tool_rectangle)
        val b = at("Ölçülər", 1)
        device.drag(b.x + 60, b.y - 50, b.x + 500, b.y + 60, 20)
        until("three annotations") { annotations(1).size == 3 }
        press(R.string.tool_arrow)
        device.drag(b.x + 700, b.y + 200, b.x + 520, b.y + 40, 20)
        shot("11-annotation-bar")
        device.swipe(device.displayWidth / 5, bar.y, device.displayWidth * 3 / 4, bar.y, 30)
        press(R.string.tool_text)
        device.click(a.x + 250, a.y - 230)
        find(By.clazz("android.widget.EditText")).text = "Yoxlanıldı: Əli"
        shot("12-text-dialog")
        tap(R.string.ok)
        until("text box") { annotations(1).any { it.kind == AnnotKind.FREE_TEXT && it.contents == "Yoxlanıldı: Əli" } }
        press(R.string.done)
        shot("13-annotated")
        assertEquals(setOf(AnnotKind.HIGHLIGHT, AnnotKind.INK, AnnotKind.SQUARE, AnnotKind.LINE, AnnotKind.FREE_TEXT), annotations(1).map { it.kind }.toSet())

        press(R.string.undo)
        until("undo") { annotations(1).none { it.kind == AnnotKind.FREE_TEXT } }
        press(R.string.redo)
        until("redo") { annotations(1).any { it.kind == AnnotKind.FREE_TEXT } }

        device.click(word.x, word.y)
        click(By.desc(s(R.string.style)))
        shot("14-style")
        device.pressBack()

        press(R.string.save)
        until("saved") { !model.isDirty }
        tap(R.string.bar_contents)
        press(R.string.panel_annotations)
        shot("15-annotation-list")
        // The text box and the note say something; a drawing alone does not.
        tap(R.string.notes_written)
        find(By.text("Yoxlanıldı: Əli"))
        press(R.string.notes_export)
        find(By.text(s(R.string.notes_word)))
        shot("15-notes-export")
        device.pressBack()
        device.pressBack()
    }

    @Test fun splitsAndShrinksADocument() {
        open(demoFile(), "Bölünən.pdf")
        // After saving nothing is unsaved, and the parts must still be those of the changed document.
        val whole = onMain { model.pageCount }
        onMain { model.pages.delete(listOf(0)) }
        until("page gone") { model.pageCount == whole - 1 }
        onMain { model.saving.save() }
        until("saved", SLOW) { !model.isDirty && model.busy == null }
        val count = onMain { model.pageCount }
        val before = onMain { app.library.entries.size }
        tap(R.string.bar_tools)
        tap(R.string.split)
        shot("16-split")
        tap(R.string.split_pages)
        find(By.res("split-field")).text = "1, 2-$count"
        shot("16-split-pages")
        confirm(R.string.split)
        until("two documents", SLOW) { model.copies.made?.files?.size == 2 }
        shot("16-split-done")
        val parts = onMain { model.copies.made!!.files }
        val pages = runBlocking(Engine.dispatcher) { parts.map { f -> PdfSession.open(f, fonts = BundledFonts(target)).run { pageCount.also { close() } } } }
        assertEquals(listOf(1, count - 1), pages)
        assertEquals(before + 2, onMain { app.library.entries.size })
        tap(R.string.close)

        tap(R.string.bar_tools)
        tap(R.string.shrink)
        shot("16-shrink")
        tap(R.string.shrink_strong)
        // The document has hardly any pictures, so there may be nothing to gain: then no file is left behind.
        until("shrunk", SLOW) { model.busy == null }
        shot("16-shrink-done")
        val made = onMain { model.copies.made }
        assertEquals(before + if (made == null) 2 else 3, onMain { app.library.entries.size })
        if (made != null) assertTrue("${made.before} -> ${made.after}", made.after < made.before)
        onMain {
            model.copies.made = null
            app.remove(app.library.entries.filter { e -> (parts + made?.files.orEmpty()).any { Uri.fromFile(it).toString() == e.uri } })
        }
        assertFalse(onMain { model.isDirty })
    }

    @Test fun joinsDocuments() {
        val first = store(demoFile(), "Birinci.pdf", "application/pdf")
        val second = store(demoFile("hesabat.docx"), "İkinci.docx", DOCX_TYPE)
        start(Intent(Intent.ACTION_MAIN))
        until("home") { app.screen == Screen.HOME }
        onMain { listOf(second to "İkinci.docx", first to "Birinci.pdf").forEach { (uri, name) -> app.library.update(uri.toString(), name) } }
        settled(find(By.text("Birinci.pdf"))).longClick()
        click(By.text("İkinci.docx"))
        press(R.string.merge)
        shot("17-merge")
        confirm(R.string.merge)
        until("joined", 3 * SLOW) { app.reader?.let { it.phase == ReaderModel.Phase.Ready && it.viewport.isReady } == true }
        shot("17-merged")
        val alone = runBlocking(Engine.dispatcher) { PdfSession.open(demoFile(), fonts = BundledFonts(target)).run { pageCount.also { close() } } }
        assertTrue(onMain { model.pageCount } > alone)
        val made = onMain { app.library.entries.first() }
        assertEquals("Birinci +1.pdf", made.title)
        onMain {
            app.closeReader()
            app.remove(app.library.entries.filter { it.uri in listOf(first.toString(), second.toString(), made.uri) })
        }
    }

    @Test fun editsPrintedText() {
        open(demoFile())
        goTo(1)
        tap(R.string.bar_edit_text)
        shot("19-edit-choice")
        tap(R.string.edit_in_place)
        val p = at("bir neçə müstəqil", 1)
        device.click(p.x, p.y)
        val field = textField()
        shot("20-edit-sheet")
        press(R.string.math_symbols)
        find(By.res("symbols"))
        shot("20-edit-symbols")
        press(R.string.math_symbols)
        assertTrue(field.text, field.text.startsWith("Təyyarənin qanadı") || field.text.startsWith("Müasir"))
        field.click()
        shot("21-edit-keyboard")
        field.text = field.text.replace("bir neçə müstəqil", "yeddi müstəqil və etibarlı")
        until("the page shows it") { model.writing.textEdit?.step != null }
        shot("21-edit-live")
        device.pressBack()
        press(R.string.done)
        until("new text") { model.writing.textEdit == null && model.isDirty }
        val text = runBlocking { model.plainText(1) }.replace(Regex("\\s+"), " ")
        assertTrue(text, "yeddi müstəqil və etibarlı mənbədən" in text)
        shot("22-edited")
        tap(R.string.done)
        press(R.string.save)
        until("saved") { !model.isDirty }
    }

    /** The page shows what is written at once, gives the old text back, and nothing written is lost by a tap somewhere else. */
    @Test fun showsPrintedTextWhileItIsWritten() {
        open(demoFile())
        goTo(1)
        tap(R.string.bar_edit_text)
        tap(R.string.edit_in_place)
        val p = at("bir neçə müstəqil", 1)
        device.click(p.x, p.y)
        textField()
        fun words() = runBlocking { model.plainText(1) }.replace(Regex("\\s+"), " ")
        val old = words()
        // The caret is where the finger was.
        val caret = onMain { model.writing.textEdit!!.text.let { it.text.substring(0, it.selection.start).length } }
        val place = onMain { model.writing.textEdit!!.text.text.indexOf("bir neçə müstəqil") }
        assertTrue("$caret of $place", caret in place..place + 17)
        onMain { model.writing.textEdit!!.insert(" QWZ ") }
        until("shown") { "QWZ" in words() }
        until("a change") { model.writing.textEdit != null && model.isDirty }
        press(R.string.edit_color)
        shot("21-edit-color")
        press(R.string.text_size)
        shot("21-edit-size")
        press(R.string.edit_look)
        shot("21-edit-look")
        press(R.string.cancel)
        until("closed") { model.writing.textEdit == null }
        assertEquals(old, words())
        assertFalse(onMain { model.isDirty })

        onMain { model.writing.editTextAt(1, model.viewport.pageAt(p.x.toFloat(), p.y.toFloat())!!.second) }
        until("open again") { model.writing.textEdit != null }
        onMain { model.writing.textEdit!!.insert(" QWZ "); model.writing.chooseText(whole = false) }
        until("the line") { model.writing.textEdit?.whole == false }
        assertTrue("QWZ" in words())
        onMain { model.writing.textEdit!!.insert(" XYQ ") }
        // The bar at the top has such a button too.
        device.findObjects(By.desc(s(R.string.more))).maxBy { it.visibleBounds.top }.click()
        shot("21-edit-more")
        device.pressBack()
        // Leaving by Back keeps the text too; the first one only puts the keyboard away.
        repeat(2) { if (onMain { model.writing.textEdit != null }) { device.pressBack(); SystemClock.sleep(500) } }
        until("kept") { model.writing.textEdit == null && "XYQ" in words() && "QWZ" in words() }
        // One tap too many on "Delete" takes only one paragraph away.
        onMain { model.undo() }
        until("one step back") { "XYQ" !in words() && "QWZ" in words() }
        onMain { model.undo() }
        until("two steps back") { words() == old }
        onMain { model.writing.editTextAt(1, model.viewport.pageAt(p.x.toFloat(), p.y.toFloat())!!.second) }
        until("open") { model.writing.textEdit != null }
        val gone = onMain { model.writing.textEdit!!.target.text.trim().length }
        onMain {
            // The keyboard may still send what was there before.
            val edit = model.writing.textEdit!!
            val before = edit.text
            repeat(3) { model.writing.deleteText() }
            edit.write(before)
        }
        until("deleted") { model.writing.textEdit == null && words().length < old.length }
        assertEquals("one paragraph", (old.length - gone).toFloat(), words().length.toFloat(), 5f)
        onMain { model.undo() }
        until("back") { words() == old }
        until("nothing to save") { !model.isDirty }
    }

    /** An integral with its limits, written into the middle of a line, and opened again. */
    @Test fun writesIntegralsIntoPrintedText() {
        open(demoFile())
        goTo(1)
        tap(R.string.bar_edit_text)
        tap(R.string.edit_in_place)
        val p = at("bir neçə müstəqil", 1)
        device.click(p.x, p.y)
        textField()
        press(R.string.math_symbols)
        click(By.text(s(R.string.math_operators)))
        shot("20-edit-operators")
        click(By.text("∫"))
        webKey("0", press = false)
        shot("20-edit-integral")
        webKey("0")
        webKey(s(R.string.key_next))
        webKey("7")
        webKey(s(R.string.key_next))
        webKey("x")
        until("written") { model.writing.textEdit?.formula?.latex?.contains("x") == true }
        tap(R.string.insert)
        until("back in the text") { model.writing.textEdit?.formula == null && model.writing.textEdit?.formulas?.size == 1 }
        textField()
        shot("20-edit-with-integral")
        press(R.string.done)
        until("new text") { model.writing.textEdit == null && model.isDirty }
        shot("20-edited-with-integral")
        // The panel has moved the page up, and there it stays.
        val q = at("müstəqil mənbədən", 1)
        device.click(q.x, q.y)
        until("the same text") { model.writing.textEdit != null }
        val latex = onMain { model.writing.textEdit!!.formulas.single().second }
        assertTrue(latex, Regex("\\\\int_\\{?0\\}?\\^\\{?7\\}?x").matches(latex.replace(" ", "")))
        find(By.textContains(s(R.string.formula) + " 1"))
        shot("20-edit-integral-again")
    }

    /** The formula editor on a PDF page: write, put in place, change. */
    @Test fun writesFormulas() {
        open(demoFile())
        goTo(1)
        tap(R.string.bar_tools)
        tap(R.string.formula)
        webKey("7", press = false)
        shot("23-formula-empty")
        webKey(s(R.string.math_operators))
        webKey("\\int_{□}^{□}□")
        shot("24-formula-integral")
        webKey(s(R.string.math_numbers))
        webKey("0")
        webKey(s(R.string.key_next))
        webKey("7")
        webKey(s(R.string.key_next))
        webKey("x")
        shot("25-formula-written")
        until("written") { model.marks.formula?.latex?.contains("x") == true }
        // What is written outlives a turn of the phone.
        try {
            device.setOrientationLeft()
            until("on its side") { model.viewport.width > model.viewport.height }
            webKey("8", press = false)
            shot("25-formula-landscape")
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
        until("upright") { model.viewport.width < model.viewport.height }
        webKey("8", press = false)
        tap(R.string.insert)
        until("formula", SLOW) { model.marks.selectedAnnot?.formula != null }
        val made = annotations(1).single { it.formula != null }
        assertTrue(made.formula!!, Regex("\\\\int_\\{?0\\}?\\^\\{?7\\}?x").matches(made.formula!!.replace(" ", "")))
        shot("26-formula-placed")
        press(R.string.formula)
        webKey("8")
        until("changed") { model.marks.formula?.latex != made.formula }
        tap(R.string.apply)
        until("new formula", SLOW) { model.marks.formula == null && model.marks.selectedAnnot?.formula?.contains("8") == true }
        shot("27-formula-changed")
        // The next one does not land on the first, and neither covers the text.
        val first = model.marks.selectedAnnot!!.rect
        tap(R.string.bar_tools)
        tap(R.string.formula)
        webKey("7", press = false)
        webKey("7")
        until("second written") { model.marks.formula?.latex?.contains("7") == true }
        tap(R.string.insert)
        until("second formula", SLOW) { annotations(1).count { it.formula != null } == 2 && model.marks.selectedAnnot?.formula == "7" }
        val second = model.marks.selectedAnnot!!.rect
        assertFalse("$first $second", first.intersects(second))
        until("second on screen") { model.viewport.isVisible(1, second) }
        shot("28-second-formula")
        press(R.string.save)
        until("saved") { !model.isDirty }
    }

    @Test fun managesPages() {
        open(demoFile())
        fun marks() = model.bookmarks.list.map { it.page }
        onMain {
            model.bookmarks.toggle(1)
            model.bookmarks.toggle(3)
            model.finder.find("qüvvə", jump = false)
        }
        tap(R.string.bar_tools)
        shot("30-tools")
        tap(R.string.tool_pages)
        click(By.desc(s(R.string.page_n, 2)))
        click(By.desc(s(R.string.page_n, 3)))
        shot("31-pages-selected")
        press(R.string.rotate_right)
        until("rotated") { model.pageSizes[1].width > model.pageSizes[1].height && model.pageSizes[2].width > model.pageSizes[2].height }
        press(R.string.delete)
        click(By.text(s(R.string.delete)))
        until("deleted") { model.pageCount == 9 }
        // Bookmarks and matches go with their pages.
        until("bookmark") { marks() == listOf(1) }
        until("search") { !model.finder.search.running && model.finder.search.hits.isNotEmpty() }
        val found = onMain { model.finder.search.hits.map { it.page }.distinct() }
        assertTrue("$found", found.all { p -> runBlocking { model.plainText(p) }.contains("qüvvə", ignoreCase = true) })

        // Hold the first page and drop it on the third.
        val from = find(By.desc(s(R.string.page_n, 1))).visibleCenter
        val to = find(By.desc(s(R.string.page_n, 3))).visibleCenter
        device.swipe(arrayOf(from, from, from, Point((from.x + to.x) / 2, to.y), to, to), 60)
        until("moved") { model.isDirty && !runBlocking { model.plainText(0) }.contains("Avionikanın əsasları") }
        assertTrue(runBlocking { model.plainText(2) }.contains("Avionikanın əsasları"))
        shot("32-pages-moved")
        press(R.string.add_pages)
        shot("33-add-pages")
        tap(R.string.blank_page)
        until("blank page") { model.pageCount == 10 }
        press(R.string.back)
        find(By.text(s(R.string.bar_tools)))
        press(R.string.undo)
        until("undo") { model.pageCount == 9 }
        until("moved bookmark") { marks() == listOf(0) }
        press(R.string.undo)
        until("moved back") { marks() == listOf(1) }
        press(R.string.undo)
        until("all pages") { model.pageCount == 11 && marks() == listOf(1, 3) }
    }

    @Test fun movesPages() {
        open(demoFile())
        fun texts() = runBlocking { (0..3).map { model.plainText(it) } }
        val before = texts()
        tap(R.string.bar_tools)
        tap(R.string.tool_pages)
        val to = find(By.desc(s(R.string.page_n, 3))).visibleCenter
        settled(find(By.desc(s(R.string.page_n, 1)))).drag(to, 1500)
        until("moved", SLOW) { model.isDirty && model.busy == null }
        assertEquals(listOf(before[1], before[2], before[0], before[3]), texts())
        assertEquals(11, onMain { model.pageCount })
        // Another one, taken from where the grid has put it.
        settled(find(By.desc(s(R.string.page_n, 2)))).drag(find(By.desc(s(R.string.page_n, 1))).visibleCenter, 1500)
        until("moved back and forth", SLOW) { model.busy == null && runBlocking { model.plainText(0) } == before[2] }
        assertEquals(listOf(before[2], before[1], before[0], before[3]), texts())
        shot("32-pages-moved")
        press(R.string.undo)
        press(R.string.undo)
        until("as before", SLOW) { !model.isDirty && model.busy == null }
        assertEquals(before, texts())
        press(R.string.back)
    }

    /** Two fingers move apart, the first of them on what is selected, which it has already pulled a little. */
    private fun spread(at: Offset) {
        val start = SystemClock.uptimeMillis()
        val fingers = Array(2) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun send(action: Int, count: Int, first: Float, second: Float) {
            val places = Array(2) { MotionEvent.PointerCoords().apply { x = at.x + if (it == 0) first else second; y = at.y; pressure = 1f; size = 1f } }
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, count, fingers, places, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            instrumentation.uiAutomation.injectInputEvent(event, true)
            event.recycle()
            SystemClock.sleep(12)
        }
        val other = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_DOWN, 1, 0f, 0f)
        for (i in 1..6) send(MotionEvent.ACTION_MOVE, 1, i * 10f, 0f)
        send(MotionEvent.ACTION_POINTER_DOWN or other, 2, 60f, 160f)
        for (i in 1..12) send(MotionEvent.ACTION_MOVE, 2, 60f - i * 8f, 160f + i * 8f)
        send(MotionEvent.ACTION_POINTER_UP or other, 2, -36f, 256f)
        send(MotionEvent.ACTION_UP, 1, -36f, 0f)
    }

    /** A finger that takes hold of what is selected, goes to the last of [way], and lifts when [there] is true. */
    private fun carry(way: List<Offset>, shot: String? = null, there: () -> Boolean) {
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, at: Offset) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.uiAutomation.injectInputEvent(event, true)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, way.first())
        for ((from, to) in way.zipWithNext()) for (i in 1..12) {
            SystemClock.sleep(12)
            send(MotionEvent.ACTION_MOVE, from + (to - from) * (i / 12f))
        }
        try {
            until("carried", SLOW) { there() }
            if (shot != null) shot(shot)
        } finally {
            send(MotionEvent.ACTION_UP, way.last())
        }
    }

    /** A signature goes wherever it is dragged, also to pages that were not on the screen before. */
    @Test fun carriesASignatureToAnyPage() {
        open(demoFile())
        val bitmap = Bitmap.createBitmap(600, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 30, 60)) }
        onMain { model.marks.addImage(Images.encode(bitmap), 0.35f) }
        until("picture") { model.marks.selectedAnnot?.kind == AnnotKind.STAMP }
        val page = find(By.res("page")).visibleBounds
        fun middle(): Offset = onMain {
            val a = model.marks.selectedAnnot!!
            val r = model.viewport.run { toScreen(visibleBoxes().first { it.page == a.id.page }, a.rect) }
            Offset(page.left + r.centerX, page.top + r.centerY)
        }
        fun pages() = (0 until onMain { model.pageCount }).filter { annotations(it).any { a -> a.kind == AnnotKind.STAMP } }
        assertEquals(listOf(0), pages())
        // Two fingers zoom the page, whatever is under them.
        val place = onMain { model.marks.selectedAnnot!!.rect }
        val zoom = onMain { model.viewport.zoom }
        spread(middle())
        until("zoomed") { model.viewport.zoom > zoom * 1.3f && model.marks.carried == null }
        assertEquals(place, onMain { model.marks.selectedAnnot!!.rect })
        assertFalse("nothing was moved", onMain { model.canRedo })
        onMain { model.viewport.applyFit(FitMode.WIDTH) }
        device.waitForIdle(1000)
        val size = onMain { model.marks.selectedAnnot!!.rect.width }
        // Held at the lower edge, the pages move on under it.
        val low = Offset(page.exactCenterX(), page.top + onMain { model.viewport.run { height - bottomInset } } - 20)
        carry(listOf(middle(), Offset(low.x, page.exactCenterY()), low), "44-carried") {
            // Around the mark nothing is drawn, or it would cover the text on its way.
            model.marks.carried?.picture?.let { assertEquals(0, it.image.asAndroidBitmap().getPixel(0, 0)) }
            model.marks.carried?.page == 3 && model.marks.carried?.picture != null
        }
        until("on another page") { model.marks.carried == null && model.marks.selectedAnnot?.id?.page?.let { it >= 3 } == true }
        val there = onMain { model.marks.selectedAnnot!!.id.page }
        assertEquals(listOf(there), pages())
        assertEquals(size, onMain { model.marks.selectedAnnot!!.rect.width }, 1f)
        shot("45-put-down")

        // One step back brings it home.
        press(R.string.undo)
        until("undone") { annotations(0).any { it.kind == AnnotKind.STAMP } }
        assertEquals(listOf(0), pages())
        press(R.string.redo)
        until("done again") { annotations(there).any { it.kind == AnnotKind.STAMP } }

        // In the book the sheet is turned at its side.
        try {
            onMain {
                app.settings.continuous = false
                model.relayout()
            }
            goTo(there)
            onMain { model.viewport.applyFit(FitMode.PAGE) }
            val id = annotations(there).first { it.kind == AnnotKind.STAMP }.id
            onMain { model.marks.select(id) }
            until("selected") { model.marks.selectedAnnot?.id?.page == there }
            device.waitForIdle(1500)
            val from = middle()
            carry(listOf(from, Offset(page.exactCenterX(), from.y), Offset(page.left + 12f, from.y))) { model.marks.carried?.page == there - 1 }
            until("on the page before") { model.marks.carried == null && model.marks.selectedAnnot?.id?.page?.let { it < there } == true }
            assertEquals(listOf(onMain { model.marks.selectedAnnot!!.id.page }), pages())
        } finally {
            onMain {
                app.settings.continuous = true
                model.relayout()
            }
        }
    }

    /** One of the documents for tests with other parts in it. */
    private fun changed(name: String, more: Map<String, ByteArray> = emptyMap(), change: (part: String, text: String) -> String?) = File(target.cacheDir, "changed-$name").also { f ->
        ZipFile(demoFile(name)).use { from ->
            ZipOutputStream(f.outputStream()).use { to ->
                for (e in from.entries()) {
                    val bytes = from.getInputStream(e).readBytes()
                    to.putNextEntry(ZipEntry(e.name))
                    to.write(change(e.name, bytes.decodeToString())?.encodeToByteArray() ?: bytes)
                }
                for ((part, bytes) in more) { to.putNextEntry(ZipEntry(part)); to.write(bytes) }
            }
        }
    }

    /** What moves in PowerPoint moves here too: paragraphs come with taps, slides push each other away, and films play. */
    @Test fun playsPresentations() {
        fun effect(para: Int) = """<p:par><p:cTn id="${para * 2 + 5}" fill="hold"><p:stCondLst><p:cond delay="indefinite"/></p:stCondLst><p:childTnLst><p:par><p:cTn id="${para * 2 + 6}" presetID="2" presetClass="entr" presetSubtype="8" nodeType="clickEffect"><p:childTnLst><p:anim><p:cBhvr><p:cTn dur="600"/>""" +
            """<p:tgtEl><p:spTgt spid="3"><p:txEl><p:pRg st="$para" end="$para"/></p:txEl></p:spTgt></p:tgtEl></p:cBhvr></p:anim></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par>"""
        val timing = """<p:timing><p:tnLst><p:par><p:cTn id="1" nodeType="tmRoot"><p:childTnLst><p:seq><p:cTn id="2" nodeType="mainSeq"><p:childTnLst>${effect(0)}${effect(1)}</p:childTnLst></p:cTn></p:seq></p:childTnLst></p:cTn></p:par></p:tnLst></p:timing>"""
        val film = """<p:pic><p:nvPicPr><p:cNvPr id="40" name="Film"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr><p:blipFill><a:blip xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" r:embed="film"/><a:stretch><a:fillRect/></a:stretch></p:blipFill><p:spPr><a:xfrm><a:off x="3000000" y="2400000"/><a:ext cx="3144000" cy="2058000"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic>"""
        val file = changed("teqdimat.pptx", mapOf("ppt/media/film.gif" to android.util.Base64.decode("R0lGODlhCAAIAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQAPAAAACwAAAAACAAIAAAIDwABCBxIsKDBgwgTKkwYEAAh+QQBPAABACwAAAAACAAIAIEAAP8AAAAAAAAAAAAIDwABCBxIsKDBgwgTKkwYEAA7", 0))) { part, x ->
            when (part) {
                "ppt/slides/slide1.xml" -> x.replace("</p:sld>", "$timing</p:sld>")
                "ppt/slides/slide2.xml" -> x.replace("</p:spTree>", "$film</p:spTree>").replace("</p:sld>", """<p:transition spd="slow"><p:push dir="l"/></p:transition></p:sld>""")
                "ppt/slides/_rels/slide2.xml.rels" -> x.replace("</Relationships>", """<Relationship Id="film" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/film.gif"/></Relationships>""")
                else -> null
            }
        }
        open(file, "Animasiya.pptx", SLIDES_TYPES.getValue("pptx"))
        press(R.string.presentation)
        fun isWide() = device.displayWidth > device.displayHeight
        until("the phone held sideways") { isWide() }
        // Older Androids explain once how to leave a full screen, and that covers it until one has agreed.
        device.wait(Until.findObject(By.res("android", "ok")), 2000)?.let {
            it.click()
            device.wait(Until.gone(By.res("android", "ok")), TIMEOUT)
        }
        find(By.desc(s(R.string.page_of, 1, 6)))
        shot("72-slides-begin")
        fun on() { device.click(device.displayWidth * 85 / 100, device.displayHeight / 2); Thread.sleep(400) }
        on()
        on()
        shot("72-slides-came")
        assertNotNull(device.findObject(By.desc(s(R.string.page_of, 1, 6))))
        on()
        find(By.desc(s(R.string.page_of, 2, 6)))
        var red = false
        var blue = false
        val end = SystemClock.uptimeMillis() + TIMEOUT
        while (!(red && blue) && SystemClock.uptimeMillis() < end) {
            val c = instrumentation.uiAutomation.takeScreenshot()!!.copy(Bitmap.Config.ARGB_8888, false).run { getPixel(width / 2, height / 2) }
            if (Color.red(c) > 200 && Color.blue(c) < 60) red = true
            if (Color.blue(c) > 200 && Color.red(c) < 60) blue = true
        }
        shot("72-slides-film")
        assertTrue("The film does not play: $red $blue", red && blue)
        // Going back shows a slide as one has left it, and takes away again what came last.
        fun back() { device.click(device.displayWidth * 15 / 100, device.displayHeight / 2); Thread.sleep(400) }
        back()
        find(By.desc(s(R.string.page_of, 1, 6)))
        shot("72-slides-back")
        back()
        assertNotNull(device.findObject(By.desc(s(R.string.page_of, 1, 6))))
        on()
        on()
        find(By.desc(s(R.string.page_of, 2, 6)))
        repeat(3) { on() }
        find(By.desc(s(R.string.page_of, 5, 6)))
        repeat(3) { device.click(device.displayWidth * 15 / 100, device.displayHeight / 2) }
        find(By.desc(s(R.string.page_of, 2, 6)))
        device.pressBack()
        until("the phone upright again") { !isWide() }
        until("the same slide") { model.currentPage == 1 }
    }

    /** Ten taps on the name show what is only there for fun. */
    @Test fun hasADarkSide() {
        start(Intent(Intent.ACTION_MAIN))
        until("home") { app.screen == Screen.HOME }
        val name = find(By.text("FDP")).visibleCenter
        // It lasts four seconds. Looking for the words would wait until nothing moves any more, and then they are gone, and a slow
        // device needs a second for a few pictures. So these are taken from before it begins, and written when it is over.
        var darkest = 256
        var best: Bitmap? = null
        val isOver = AtomicBoolean()
        val watch = thread {
            while (!isOver.get()) {
                val now = instrumentation.uiAutomation.takeScreenshot()?.copy(Bitmap.Config.ARGB_8888, false) ?: continue
                val c = now.getPixel(now.width / 20, now.height * 3 / 5)
                val light = maxOf(Color.red(c), Color.green(c), Color.blue(c))
                // Of those that are equally dark the last one has all the letters.
                if (light <= darkest + 4) {
                    darkest = minOf(light, darkest)
                    best = now
                }
                Thread.sleep(100)
            }
        }
        repeat(40) { if (!onMain { app.settings.darkSide }) device.click(name.x, name.y) }
        assertTrue(onMain { app.settings.darkSide })
        Thread.sleep(4500)
        isOver.set(true)
        watch.join()
        File(shots, "$language-73-dark-side.png").outputStream().use { best!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("Nothing gets dark: $darkest", darkest < 160)
        assertTrue(device.wait(Until.gone(By.desc(s(R.string.dark_side))), TIMEOUT))
        open(demoFile("teqdimat.pptx"), "Yoxla.pptx", SLIDES_TYPES.getValue("pptx"))
        press(R.string.more)
        tap(R.string.ai_check)
        find(By.text(s(R.string.ai_note)))
        assertTrue(device.wait(Until.gone(By.text(s(R.string.ai_looking))), SLOW))
        shot("74-ai-check")
        device.pressBack()
        onMain { app.settings.darkSide = false }
        press(R.string.more)
        find(By.text(s(R.string.properties)))
        assertNull(device.findObject(By.text(s(R.string.ai_check))))
    }

    /** The first slide or page is there long before all of them are, and one can go back meanwhile. */
    @Test fun showsDocumentsWhileTheyAreBeingMade() {
        File(target.cacheDir, "word").listFiles()?.forEach { it.delete() }
        fun begin(file: File, title: String, type: String): Long {
            val uri = store(file, title, type)
            val from = SystemClock.uptimeMillis()
            start(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            until("the first page of $title", SLOW) { app.preview?.page != null }
            return SystemClock.uptimeMillis() - from
        }
        // Only a document with something unusual in it takes the longer way.
        val text = changed("hesabat.docx") { part, x ->
            if (part == "word/document.xml") x.replaceFirst("<w:body>", """<w:body><w:p><w:pPr><w:bidi/></w:pPr><w:r><w:rPr><w:rtl/></w:rPr><w:t>אב</w:t></w:r></w:p>""") else null
        }
        // Bent words, and so many slides that the first one is seen for a while. FDP knows a document again by what is in it, so each is another one.
        fun slides(times: Int) = changed("teqdimat.pptx") { part, x ->
            when (part) {
                "ppt/slides/slide2.xml" -> x.replaceFirst("<a:bodyPr/>", """<a:bodyPr><a:prstTxWarp prst="textPlain"/></a:bodyPr>""")
                "ppt/presentation.xml" -> x.replace(Regex("(?<=<p:sldIdLst>).*(?=</p:sldIdLst>)")) { it.value.repeat(times) }
                else -> null
            }
        }
        for ((file, title, type) in listOf(Triple(slides(6), "Erkən.pptx", SLIDES_TYPES.getValue("pptx")), Triple(text, "Erkən.docx", DOCX_TYPE))) {
            val seen = begin(file, title, type)
            // That the page is there does not mean yet that anything of it is seen.
            if (title.endsWith(".pptx")) {
                val from = SystemClock.uptimeMillis()
                fun isWhite() = instrumentation.uiAutomation.takeScreenshot()!!.copy(Bitmap.Config.ARGB_8888, false).run { getPixel(width / 2, height * 16 / 100) } == Color.WHITE
                var white = isWhite()
                while (!white && onMain { app.preview != null }) white = isWhite()
                speed("first slide on the screen: $seen ms and ${SystemClock.uptimeMillis() - from} ms")
                assertTrue("Nothing is seen of the first slide", white && onMain { app.preview != null })
            }
            shot("55-early-${title.substringAfter('.')}")
            until("document", SLOW) { app.preview == null && app.reader?.let { it.phase == ReaderModel.Phase.Ready && it.title == title } == true }
            Log.i("FDP", "Seen early: $title $seen ms, ready before ${SystemClock.uptimeMillis()}")
            assertTrue(onMain { !app.opening && model.currentPage == 0 })
            onMain { app.closeReader() }
        }
        begin(slides(7), "Geri.pptx", SLIDES_TYPES.getValue("pptx"))
        onMain { app.preview?.cancel?.invoke() }
        until("home") { !app.opening && app.preview == null }
        assertTrue(onMain { app.told.isEmpty() && app.reader?.title != "Geri.pptx" })
    }

    /** A presentation is read like any other document, under its own name. */
    @Test fun readsPresentations() {
        val kept = File(target.cacheDir, "word")
        kept.listFiles()?.forEach { it.delete() }
        var start = SystemClock.uptimeMillis()
        open(demoFile("teqdimat.pptx"), "Dərs 1 – Akvakultura.pptx", SLIDES_TYPES.getValue("pptx"))
        val first = SystemClock.uptimeMillis() - start
        assertEquals("Dərs 1 – Akvakultura.pptx" to 6, onMain { model.title to model.pageCount })
        find(By.textStartsWith("Dərs 1 – Akvakultura"))
        shot("46-slides")
        // The last ones fit on the screen together, so that none of them ever counts as the current one.
        goTo(3)
        shot("47-slides-charts")
        val uri = onMain { model.uri }
        onMain { app.closeReader() }
        shot("48-home-slides")
        start = SystemClock.uptimeMillis()
        onMain { app.open(uri) }
        until("slides again", SLOW) { app.reader?.let { it.phase == ReaderModel.Phase.Ready && it.viewport.isReady } == true }
        speed("Presentation: $first ms, again: ${SystemClock.uptimeMillis() - start} ms")
        assertEquals("Dərs 1 – Akvakultura.pptx", onMain { model.title })
        // The text can be changed in the presentation itself, and what is written on its pages in the PDF.
        tap(R.string.bar_edit_text)
        find(By.text(s(R.string.edit_in_place)))
        find(By.text(s(R.string.edit_slides)))
        device.pressBack()
        onMain { assertFalse(model.saving.canSaveInPlace()) }
        val shared = runBlocking(Dispatchers.Main) { model.saving.sharedCopy() }!!
        assertEquals("Dərs 1 – Akvakultura.pptx", shared.name)
        assertTrue(shared.readBytes().contentEquals(demoFile("teqdimat.pptx").readBytes()))
    }

    private fun written(name: String, text: String) = File(target.cacheDir, name).apply { writeText(text) }

    /** Laid out on pages like a PDF, while the file itself stays what it was. */
    @Test fun readsTextAndMarkdown() {
        val md = written("qeyd.md", "# Xəzər dənizi\n\nBurada **nərə** və *kütüm* yaşayır, [sayt](https://example.com/x).\n\n| Növ | Çəki |\n|---|--:|\n| Nərə | 25 |\n\n- [x] Nümunə\n- [ ] Hesabat\n\n```\nkod  {}\n```\n")
        open(md, "Qeyd.md", "text/markdown")
        shot("51-markdown")
        assertTrue(onMain { model.title.startsWith("Qeyd") && model.title.endsWith(".md") && model.isText && model.pageCount == 1 })
        val text = runBlocking { model.plainText(0) }
        assertTrue(text, "Xəzər dənizi" in text && "nərə" in text && "**" !in text && "|" !in text)
        val shared = runBlocking(Dispatchers.Main) { model.saving.sharedCopy() }!!
        assertTrue(shared.name.endsWith(".md") && shared.readText() == md.readText())
        // What is changed is the PDF, and it says so.
        note("Yoxla")
        until("marked") { model.isDirty }
        assertTrue(runBlocking(Dispatchers.Main) { model.saving.sharedCopy() }!!.name.endsWith(".pdf"))
        assertFalse(onMain { model.saving.canSaveInPlace() })

        val long = (1..400).joinToString("\n") { "Sətir $it: çay axır, göl durur." }
        open(written("uzun.txt", long), "Uzun.txt", "text/plain")
        shot("51-text")
        assertTrue(onMain { model.title.endsWith(".txt") && model.pageCount in 6..14 })
        val all = runBlocking { (0 until model.pageCount).map { model.plainText(it) }.joinToString("\n") }
        for (n in listOf(1, 57, 199, 400)) assertTrue("$n", "Sətir $n: çay axır, göl durur." in all)
    }

    @Test fun readsTablesOfText() {
        val rows = (1..90).joinToString("\n") { "Nərə $it;Acipenser gueldenstaedtii;\"Kür; Mingəçevir\";${it * 3},5;Qeyd nömrə $it" }
        openTable(written("cedvel.csv", "Növ;Latınca;Bölgə;Çəki;Qeyd\n$rows\n"), "Cədvəl.csv", "text/csv")
        assertTrue(onMain { grid.sheet.run { rowCount == 91 && columnCount == 5 && frozenRows == 1 } })
        shot("51-csv")
        showPages()
        shot("51-table")
        assertTrue(onMain { model.pageCount in 2..6 })
        val last = runBlocking { model.plainText(model.pageCount - 1) }
        assertTrue(last, "Latınca" in last && "Kür; Mingəçevir" in last && "270,5" in last && "Qeyd nömrə 90" in last)
    }

    private val grid: SheetView get() = model.table!!.view!!

    private fun openTable(file: File, title: String, type: String) {
        val uri = store(file, title, type)
        start(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        until("table", SLOW) { app.reader?.let { it.phase == ReaderModel.Phase.Table && it.table?.view?.isReady == true } == true }
    }

    private fun showPages() {
        press(R.string.table_pages)
        until("pages", SLOW) { model.phase == ReaderModel.Phase.Ready && model.viewport.isReady && model.busy == null }
        find(By.text(s(R.string.bar_tools)))
    }

    /** The middle of a cell on the screen. */
    private fun cell(name: String): Point {
        val (row, column) = CellNames.parse(name)!!
        val corner = find(By.res("table")).visibleBounds
        return onMain { grid.run { Point(corner.left + (screenX(column) + columns.size(column) * scale / 2).toInt(), corner.top + (screenY(row) + rows.size(row) * scale / 2).toInt()) } }
    }

    private fun tapCell(name: String) = cell(name).let { device.click(it.x, it.y) }

    /** The middle of a chart or picture on the screen, which is brought there first. */
    private fun drawing(which: (Drawing) -> Boolean): Point {
        val corner = find(By.res("table")).visibleBounds
        return onMain {
            val d = grid.sheet.drawings.first(which)
            val box = d.anchor.box(grid.columns, grid.rows)
            grid.scrollBy(((box.x + box.width / 2 - grid.x) * grid.scale).toFloat() - (corner.width() - grid.headWidth) / 2, ((box.y + box.height / 2 - grid.y) * grid.scale).toFloat() - (corner.height() - grid.headHeight) / 2)
            Point(corner.left + grid.screenX(0).toInt() + (((box.x + box.width / 2) * grid.scale).toInt()), corner.top + grid.screenY(0).toInt() + (((box.y + box.height / 2) * grid.scale).toInt()))
        }
    }

    private fun open(which: (Drawing) -> Boolean) {
        val at = drawing(which)
        device.click(at.x, at.y)
        until("something alone on the screen") { model.table!!.opened != null }
    }

    @Test fun writesReadableLettersOnDarkCharts() {
        val tones = GridColours(Color.BLACK, Color.WHITE, 0, 0, 0, 0, 0, 0, 0, 0, true).tones
        val inks = listOf(Color.BLACK, Color.GRAY, Color.RED, 0xFF1F3864.toInt())
        for (letters in inks) for (ground in listOf(Color.WHITE, 0xFFF2F2F2.toInt())) {
            val on = tones.ground(ground)
            assertTrue("$letters on $ground", ColorUtils.calculateContrast(tones.ink(letters, on), on) > 3)
        }
        // Whoever has chosen a dark ground has chosen the letters for it as well.
        for (letters in inks + Color.WHITE) for (ground in listOf(Color.BLACK, 0xFF262626.toInt(), 0xFF5B3FD6.toInt())) assertEquals(letters, tones.ink(letters, tones.ground(ground)))
    }

    /** Charts, pictures and shapes over the cells, which open when they are touched. */
    @Test fun showsChartsAndPictures() {
        val file = demoFile("diaqram.xlsx")
        openTable(file, "Təsərrüfat.xlsx", XlsxBook.TYPES["xlsx"]!!)
        shot("53-charts")
        onMain { grid.fitScreen() }
        shot("53-sheet")
        onMain { app.settings.theme = ThemeMode.OLED }
        shot("53-sheet-dark")
        open { it.chart?.label == "May ayında pay" }
        find(By.text(s(R.string.chart_hint)))
        shot("53-pie-dark")
        device.pressBack()
        until("the dark sheet") { model.table!!.opened == null }
        open { it.chart?.label == "Satış, kq" }
        find(By.text(s(R.string.chart_hint)))
        shot("53-chart-dark")
        onMain { app.settings.theme = ThemeMode.SYSTEM }
        val chart = find(By.res("chart")).visibleBounds
        // The finger goes over the columns until it finds one.
        device.swipe(chart.centerX() - 60, chart.centerY() + chart.height() / 5, chart.centerX(), chart.centerY() + chart.height() / 5, 20)
        assertTrue(device.wait(Until.gone(By.text(s(R.string.chart_hint))), SLOW))
        shot("53-chart")
        device.pressBack()
        until("the sheet") { model.table!!.opened == null }
        open { it.chart?.label == "May ayında pay" }
        shot("53-pie")
        device.setOrientationLeft()
        try {
            find(By.res("chart"))
            shot("53-pie-wide")
        } finally {
            device.setOrientationNatural()
        }
        find(By.res("chart"))
        device.pressBack()
        until("the sheet again") { model.table!!.opened == null }
        open { it.chart == null && it.opens }
        val picture = find(By.res("picture"))
        shot("53-picture")
        picture.pinchOpen(0.6f)
        shot("53-picture-large")
        device.pressBack()
        until("the sheet after the picture") { model.table!!.opened == null }

        click(By.res("sheet-tab").hasDescendant(By.text("Görünüş")))
        until("the looks of cells") { model.table!!.tab == 1 && model.table!!.view?.isReady == true }
        shot("53-looks")
        onMain { grid.fitScreen() }
        onMain { app.settings.theme = ThemeMode.OLED }
        shot("53-looks-dark")
        onMain { app.settings.theme = ThemeMode.SYSTEM }
        click(By.res("sheet-tab").hasDescendant(By.text("Yalnız diaqram")))
        find(By.res("chart"))
        shot("53-chart-sheet")

        showPages()
        shot("53-pages")
        // Two pages for the first sheet, as no chart is cut in two.
        assertEquals(4, onMain { model.pageCount })
        val text = runBlocking { model.plainText(0) }
        assertTrue(text, "Satış, kq" in text && "Hovuzlar" in text)
        goTo(2)
        shot("53-pages-looks")
        // The last page is lower than the screen, so the one before it still takes up most of it.
        onMain { model.goTo(3) }
        until("the last page") { model.scrollRequest == null && model.viewport.visibleBoxes().any { it.page == 3 } }
        shot("53-pages-chart")
    }

    /** What Excel wrote before 2007 is read like any other workbook. */
    @Test fun readsOldWorkbooks() {
        val old = demoFile("kohne.xls")
        openTable(old, "Köhnə.xls", OldBook.TYPE)
        shot("54-old")
        assertTrue(onMain { model.title.startsWith("Köhnə") && model.title.endsWith(".xls") && grid.sheet.drawings.size == 4 })
        val shared = runBlocking(Dispatchers.Main) { model.saving.sharedCopy() }!!
        assertTrue(shared.name.endsWith(".xls") && shared.readBytes().contentEquals(old.readBytes()))
        open { it.chart?.label == "Gəlir, ₼" }
        shot("54-old-chart")
        device.pressBack()
        until("the sheet") { model.table!!.opened == null }
        showPages()
        shot("54-old-pages")
        assertTrue("Yanvar" in runBlocking { model.plainText(0) })
        // A bank may call a page of the web a workbook.
        open(written("hesab.xls", "<html><body><table><tr><td>Hesab</td><td>125</td></tr></table></body></html>"), "Hesab.xls", OldBook.TYPE)
        assertTrue("125" in runBlocking { model.plainText(0) })
    }

    @Test fun readsWorkbooks() {
        val file = demoFile("cedvel.xlsx")
        openTable(file, "Balıqlar.xlsx", XlsxBook.TYPES["xlsx"]!!)
        assertTrue(onMain { model.isTable && !model.isDirty && grid.frozenRows == 1 && grid.frozenColumns == 2 })
        assertEquals(3, device.findObjects(By.res("sheet-tab")).size)
        shot("52-xlsx")
        // To be there is not enough: the drawing of the table must not cover the bar above it.
        val name = find(By.text("Balıqlar.xlsx")).visibleBounds
        val screen = instrumentation.uiAutomation.takeScreenshot()!!.copy(Bitmap.Config.ARGB_8888, false)
        val colours = (name.left until name.right step 2).map { screen.getPixel(it, name.centerY()) }.toSet()
        assertTrue("Nothing is seen of the name", colours.size > 3)

        // One cell, with how it is computed, and its note.
        tapCell("B3")
        until("a cell") { grid.area?.toString() == "B3" }
        find(By.text("B3"))
        shot("52-cell")
        // Several, by a finger that rests and then goes on.
        val from = cell("A5")
        val to = cell("C12")
        assertTrue(device.swipe(arrayOf(from, from, from, to), 60))
        until("several cells") { grid.area?.toString() == "A5:C12" }
        find(By.text(s(R.string.table_sum)))
        shot("52-range")
        // A whole column by its letter.
        val head = cell("A2").let { Point(it.x, find(By.res("table")).visibleBounds.top + onMain { grid.headHeight / 2 }.toInt()) }
        device.click(head.x, head.y)
        until("a column") { grid.choice?.kind == Choice.Kind.COLUMNS && grid.area?.left == 0 }
        find(By.text(s(R.string.table_average)))
        shot("52-column")
        val width = onMain { grid.columns.size(0) }
        press(R.string.table_fit)
        until("another width") { grid.columns.size(0) != width }

        // Moving and growing.
        val middle = find(By.res("table")).visibleBounds
        device.swipe(middle.centerX(), middle.bottom - 100, middle.centerX(), middle.top + 200, 12)
        until("further down") { grid.y > 100 }
        find(By.res("table")).pinchOpen(0.6f)
        until("larger") { grid.zoom > 1.1f }
        shot("52-larger")
        device.pressBack()
        assertEquals(null, onMain { grid.choice })

        press(R.string.search)
        find(By.res("search-text")).text = "nərə"
        until("found") { model.table!!.run { !state.running && count > 3 && hit != null } }
        shot("52-search")
        // The first one may only put the keyboard away.
        for (i in 1..3) {
            device.pressBack()
            val end = SystemClock.uptimeMillis() + 3000
            while (onMain { model.table!!.count } != 0 && SystemClock.uptimeMillis() < end) Thread.sleep(100)
            if (onMain { model.table!!.count } == 0) break
        }
        until("the end of the search") { model.table!!.count == 0 }

        // Another sheet, with joined cells and lines.
        click(By.res("sheet-tab").hasDescendant(By.text("Hesabat")))
        until("the report") { model.table!!.tab == 1 && model.table!!.view != null }
        shot("52-report")
        device.setOrientationLeft()
        try {
            until("across") { grid.isReady && model.table!!.tab == 1 }
            shot("52-wide")
        } finally {
            device.setOrientationNatural()
        }
        until("upright again") { app.reader?.table?.view?.isReady == true }
        onMain { app.settings.theme = ThemeMode.OLED }
        click(By.res("sheet-tab").hasDescendant(By.text("Nümunələr")))
        until("the first sheet") { model.table!!.tab == 0 }
        onMain { grid.choice = null; grid.fitScreen() }
        shot("52-dark")
        onMain { app.settings.theme = ThemeMode.SYSTEM }

        val shared = runBlocking(Dispatchers.Main) { model.saving.sharedCopy() }!!
        assertTrue(shared.name.endsWith(".xlsx") && shared.readBytes().contentEquals(file.readBytes()))

        // As pages it can do all that a PDF can.
        showPages()
        shot("52-pages")
        assertTrue(onMain { model.pageCount > 10 && model.isText && model.canAnnotate })
        val text = runBlocking { model.plainText(0) }
        assertTrue(text, "Kütüm" in text && "Acipenser" in text)
        press(R.string.table_view)
        until("the table") { model.phase == ReaderModel.Phase.Table }
        showPages()
        note("Yoxla")
        press(R.string.table_view)
        // What was written on the pages is asked about first.
        tap(R.string.discard)
        until("the table again") { model.phase == ReaderModel.Phase.Table && !model.isDirty }
        // The list has a picture of it.
        assertTrue(app.files.thumbnail(model.uri.toString()).exists())
    }

    /** A page from anywhere can neither run anything, nor call home, nor go elsewhere, nor see files. */
    @Test fun webPagesAreCutOff() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            val calls = java.util.concurrent.atomic.AtomicInteger()
            thread(isDaemon = true) { while (!server.isClosed) runCatching { server.accept().use { calls.incrementAndGet() } } }
            val here = "http://127.0.0.1:${server.localPort}"
            val html = """<!DOCTYPE html><html><head><meta charset="utf-8"><meta http-equiv="refresh" content="0;url=$here/r"><link rel="stylesheet" href="$here/c.css">
                <style>@import "$here/i.css"; h1 { color: #2f5bb7 } body { background: url($here/b.png) }</style><script src="$here/s.js"></script></head>
                <body onload="document.body.textContent='SKRIPT'"><h1>Göllər</h1><p>Göygöl və Maralgöl</p><img src="$here/p.png"><iframe src="file:///system/etc/hosts"></iframe><iframe src="$here/f"></iframe>
                <img src="data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='80' height='40'%3E%3Crect width='80' height='40' fill='green'/%3E%3C/svg%3E">
                <script>document.body.append("SKRIPT")</script></body></html>"""
            open(written("sehife.html", html), "Səhifə.html", "text/html")
            shot("51-web")
            val text = runBlocking { model.plainText(0) }
            assertTrue(text, "Göllər" in text && "Göygöl və Maralgöl" in text && "SKRIPT" !in text && "localhost" !in text)
            Thread.sleep(500)
            assertEquals(0, calls.get())
        }
    }

    /** What PowerPoint wrote before 2007 is read like any other presentation. Its text goes to a new file when it is changed. */
    @Test fun readsOldPresentations() {
        val old = demoFile("teqdimat.ppt")
        open(old, "Köhnə.ppt", OLD_SLIDES_TYPE)
        shot("46-old-slides")
        assertTrue(onMain { model.title.startsWith("Köhnə") && model.title.endsWith(".ppt") && model.pageCount == 6 })
        assertTrue("Akvakultura və su bioresursları" in runBlocking { model.plainText(0) })
        val shared = runBlocking(Dispatchers.Main) { model.saving.sharedCopy() }!!
        assertTrue(shared.name.endsWith(".ppt") && shared.readBytes().contentEquals(old.readBytes()))
        goTo(2)
        shot("46-old-slides-forms")
        goTo(0)
        tap(R.string.bar_edit_text)
        tap(R.string.edit_slides)
        until("slides", SLOW) { app.slides?.phase == SlidesModel.Phase.Ready && app.slides!!.texts > 0 }
        val slides = onMain { app.slides!! }
        assertEquals(6, onMain { slides.count })
        assertNull(onMain { slides.uri })
        assertTrue(onMain { slides.title.endsWith(".pptx") })
        onMain { slides.next(1) }
        until("a text") { slides.chosen != null }
        assertEquals("Akvakultura və su bioresursları", onMain { slides.chosen!!.value.text })
        find(By.res("slide-text")).text = "Yeni başlıq"
        until("written") { slides.canUndo && slides.isDirty }
        shot("49-old-slides-edited")
        val copy = File(target.cacheDir, "copy.pptx")
        assertTrue(runBlocking(Dispatchers.Main) { slides.snapshot(copy) })
        val parts = java.util.zip.ZipInputStream(copy.inputStream()).use { zip -> generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes().decodeToString() } }
        assertTrue("Yeni başlıq</a:t>" in parts.getValue("ppt/slides/slide1.xml"))
        copy.delete()
        onMain { app.closeEditor(reopen = false) }
        until("reader") { app.screen == Screen.READER }
    }

    /** What lives in the app can get another name, and stays where it was read last. */
    @Test fun changesTheTextOfSlides() {
        open(demoFile("teqdimat.pptx"), "Slaydlar.pptx", SLIDES_TYPES.getValue("pptx"))
        val uri = onMain { model.uri }
        tap(R.string.bar_edit_text)
        shot("49-slides-edit-choice")
        tap(R.string.edit_slides)
        until("slides", SLOW) { app.slides?.phase == SlidesModel.Phase.Ready && app.slides!!.texts > 0 }
        val slides = onMain { app.slides!! }
        assertEquals(6, onMain { slides.count })
        shot("49-slides-edit")
        // The title is in the upper half of the first slide, which stands in the middle.
        onMain { slides.next(1) }
        until("a text") { slides.chosen != null }
        assertEquals("Akvakultura və su bioresursları", onMain { slides.chosen!!.value.text })
        find(By.res("slide-text")).text = "Yeni başlıq\nikinci sətir"
        until("written") { slides.canUndo && slides.isDirty }
        shot("49-slides-writing")
        press(R.string.undo)
        until("taken back") { slides.canRedo && slides.chosen?.value?.text == "Akvakultura və su bioresursları" }
        press(R.string.redo)
        until("written again") { slides.chosen?.value?.text == "Yeni başlıq\nikinci sətir" }
        press(R.string.done)
        until("panel gone") { slides.chosen == null }
        press(R.string.next)
        until("second slide") { slides.slide == 1 }
        // Kept for the case that the system ends the app.
        val copy = File(target.cacheDir, "copy.pptx")
        assertTrue(runBlocking(Dispatchers.Main) { slides.snapshot(copy) })
        press(R.string.save)
        until("saved", SLOW) { !slides.isDirty && slides.busy == null }

        fun parts(open: () -> java.io.InputStream) = java.util.zip.ZipInputStream(open()).use { zip -> generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes().toList() } }
        val old = parts { demoFile("teqdimat.pptx").inputStream() }
        for (new in listOf(parts { copy.inputStream() }, parts { target.contentResolver.openInputStream(uri)!! })) {
            assertEquals(old.keys, new.keys)
            assertEquals(listOf("ppt/slides/slide1.xml"), old.keys.filter { old[it] != new[it] })
            assertTrue("Yeni başlıq</a:t>" in new.getValue("ppt/slides/slide1.xml").toByteArray().decodeToString())
        }
        copy.delete()
        // What was open before stays in sight until the new document has been read.
        val before = onMain { app.reader }
        press(R.string.back)
        until("read again", SLOW) { app.screen == Screen.READER && app.reader?.takeIf { it !== before }?.let { it.phase == ReaderModel.Phase.Ready && it.viewport.isReady } == true }
        assertTrue(runBlocking { model.plainText(0) }.orEmpty().contains("Yeni başlıq"))
        shot("49-slides-changed")
    }

    /** A document that arrives while the open one is being worked on waits for the end of that work. */
    @Test fun aNewDocumentWaitsForTheWorkOnTheOldOne() {
        open(demoFile("avionika.pdf"))
        val old = model
        var made: File? = null
        val next = store(demoFile("teqdimat.pptx"), "Sonra.pptx", SLIDES_TYPES.getValue("pptx"))
        onMain {
            old.copies.toWord { made = it }
            assertNotNull(old.busy)
            app.open(next)
            assertSame(old, app.reader)
        }
        until("the other document", SLOW) { app.reader !== old && app.reader?.phase == ReaderModel.Phase.Ready }
        assertTrue(made!!.length() > 0)
        made!!.delete()
    }

    @Test fun picturesWaitForTheWorkOnADocument() {
        open(demoFile())
        val old = model
        var made: File? = null
        val picture = File(target.cacheDir, "wait.png").apply { writeBytes(Images.encode(Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888))) }
        val uri = store(picture, "Gözləyən.png", "image/png")
        onMain {
            old.copies.toWord { made = it }
            assertNotNull(old.busy)
            app.maker.addPictures(listOf(uri))
            assertSame(old, app.reader)
        }
        until("the pictures", SLOW) { app.screen == Screen.PICTURES && app.maker.pictures.items.size == 1 }
        assertTrue("the work was finished", made!!.length() > 0)
        made!!.delete()
        onMain { app.maker.pictures.change(emptyList()); app.screen = Screen.HOME }
    }

    /** The copy in the app is all there is of an attachment, also while it waits for its password and is tapped once more. */
    @Test fun aLockedDocumentOpenedTwiceIsNotLost() {
        val locked = File(target.cacheDir, "locked.pdf")
        runBlocking(Engine.dispatcher) { PdfSession.open(demoFile(), null, BundledFonts(target)).use { it.saver.save(locked, Encryption.Password("gizli")) } }
        val uri = store(locked, "Kilidli.pdf", "application/pdf")
        start(Intent(Intent.ACTION_MAIN))
        onMain { app.open(uri) }
        until("password question") { app.reader?.phase is ReaderModel.Phase.Password }
        val first = onMain { model }
        onMain { app.open(uri) }
        until("asks again") { app.reader !== first && app.reader?.phase is ReaderModel.Phase.Password }
        assertEquals(1, onMain { app.readers.size })
        assertTrue(onMain { model.uri }.toFile().exists())
        find(By.clazz("android.widget.EditText")).text = "gizli"
        tap(R.string.ok)
        until("unlocked") { model.phase == ReaderModel.Phase.Ready }
        assertTrue(onMain { model.uri }.toFile().exists())
    }

    @Test fun givesDocumentsNames() {
        start(Intent(Intent.ACTION_MAIN))
        onMain { app.maker.createBlank("Adsız.pdf") }
        until("new document") { app.reader?.phase == ReaderModel.Phase.Ready }
        val old = onMain { model.uri.toString() }
        press(R.string.back)
        until("home") { app.screen == Screen.HOME }
        onMain { app.library.entries.filter { it.uri != old }.forEach(app::remove) }
        press(R.string.more)
        tap(R.string.rename)
        find(By.clazz("android.widget.EditText")).text = "Laboratoriya işi 2"
        tap(R.string.ok)
        val name = By.textStartsWith("Laboratoriya işi 2")
        find(name)
        assertNull(onMain { app.library[old] })
        shot("49-renamed")
        click(name)
        until("opened under its new name") { app.reader?.let { it.phase == ReaderModel.Phase.Ready && it.title == "Laboratoriya işi 2.pdf" } == true }
        press(R.string.back)
        until("home") { app.screen == Screen.HOME }
        onMain { app.library.entries.forEach(app::remove) }
        // WhatsApp gives a number in place of the name, but the document knows how it is called.
        open(demoFile("teqdimat.pptx"), "DOC-20250409-WA0009.pptx", SLIDES_TYPES.getValue("pptx"))
        assertEquals("Uçuş aparatları: 2026-cı il.pptx", onMain { model.title })
    }

    @Test fun signsAndRecognizesText() {
        open(demoFile())
        tap(R.string.bar_tools)
        tap(R.string.signature)
        val pad = find(By.res("signature-pad")).visibleBounds
        fun p(x: Float, y: Float) = Point((pad.left + pad.width() * x).toInt(), (pad.top + pad.height() * y).toInt())
        device.swipe(arrayOf(p(.2f, .6f), p(.3f, .2f), p(.35f, .7f), p(.45f, .4f), p(.55f, .65f), p(.7f, .35f), p(.85f, .6f)), 8)
        shot("40-signature")
        tap(R.string.place)
        until("signature") { annotations(0).any { it.kind == AnnotKind.STAMP } }
        shot("41-signature-placed")

        // A page that is only a picture.
        val image = Bitmap.createBitmap(1240, 700, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 60f }
            android.graphics.Canvas(this).apply {
                drawText("Salam dünya, bu səhifə şəkildir", 80f, 200f, paint)
                drawText("Aviation electronics 2026", 80f, 320f, paint)
            }
        }
        onMain { app.closeReader() }
        val pdf = File(target.cacheDir, "picture.pdf")
        PicturePdf(pdf.outputStream(), PictureLayout.PICTURE).use { it.add(Images.jpeg(image, 90), 0); it.finish() }
        open(pdf, "Şəkil.pdf")
        assertTrue(runBlocking { model.plainText(0) }.isBlank())
        tap(R.string.bar_tools)
        tap(R.string.tool_ocr)
        shot("42-ocr")
        tap(R.string.start)
        until("recognized", SLOW) { model.isDirty && model.busy == null }
        val text = runBlocking { model.plainText(0) }
        assertTrue(text, "Salam" in text && "dünya" in text && "səhifə" in text && "electronics" in text)
        shot("43-ocr-done")
    }

    @Test fun fillsAForm() {
        open(Samples.form(File(target.cacheDir, "form.pdf")), "Form.pdf")
        fun field(index: Int) = onMain {
            val f = model.pageInfo[0]!!.fields[index]
            model.viewport.toScreen(model.viewport.layout.boxOf(0), f.rect).let { Point(it.centerX.toInt(), ((it.y0 + it.y1) / 2).toInt()) }
        }
        until("form fields") { model.pageInfo[0]?.fields?.size == 3 }
        field(0).let { device.click(it.x, it.y) }
        find(By.clazz("android.widget.EditText")).text = "Əli Şükürov"
        tap(R.string.ok)
        until("name") { model.pageInfo[0]?.fields?.get(0)?.value == "Əli Şükürov" }
        field(1).let { device.click(it.x, it.y) }
        until("check box") { model.pageInfo[0]?.fields?.get(1)?.value == "Yes" }
        field(2).let { device.click(it.x, it.y) }
        shot("50-form-list")
        click(By.text("Gəncə"))
        until("city") { model.pageInfo[0]?.fields?.get(2)?.value == "Gəncə" }
        shot("51-form")
    }

    @Test fun protectsWithAPassword() {
        open(demoFile())
        press(R.string.more)
        shot("60-menu")
        tap(R.string.properties)
        shot("61-properties")
        device.pressBack()
        press(R.string.more)
        tap(R.string.password)
        find(By.clazz("android.widget.EditText")).text = "gizli"
        shot("62-password")
        tap(R.string.password_set)
        until("encrypted") { model.isEncrypted && model.busy == null }
        val uri = onMain { model.uri }
        onMain { app.closeReader(); app.open(uri) }
        until("password question") { app.reader?.phase is ReaderModel.Phase.Password }
        shot("63-locked")
        find(By.clazz("android.widget.EditText")).text = "gizli"
        tap(R.string.ok)
        until("unlocked") { model.phase == ReaderModel.Phase.Ready }
        assertEquals(11, onMain { model.pageCount })
        // Keeping the work safe ends the history of a protected document, and the button must not promise otherwise.
        note("Qeyd")
        until("can undo") { model.canUndo }
        // Twice at once, as when the app is left while the work is being kept anyway.
        onMain { app.safe.onBackground(); app.safe.onBackground() }
        until("kept") { !model.canUndo }
        val copy = File(target.filesDir, "recovery/document.pdf")
        until("copy") { copy.exists() && !File(copy.path + ".part").exists() }
        runBlocking(Engine.dispatcher) { PdfSession.open(copy, "gizli", BundledFonts(target)).use { assertEquals(11, it.pageCount) } }
        assertTrue(onMain { model.isDirty })
        assertEquals(1, annotations(0).size)
    }

    @Test fun presentsAndShowsOtherScreens() {
        open(demoFile())
        tap(R.string.bar_tools)
        tap(R.string.presentation)
        click(By.desc(s(R.string.next)))
        click(By.desc(s(R.string.next)))
        find(By.desc(s(R.string.page_of, 3, 11)))
        shot("70-presentation")
        press(R.string.close)
        until("same page") { model.currentPage == 2 }
        press(R.string.back)
        until("home") { app.screen == Screen.HOME }
        assertNotNull(find(By.textStartsWith("Avionika")))
        shot("71-home")
        onMain { app.settings.theme = ThemeMode.DARK }
        shot("75-home-dark")
        click(By.textStartsWith("Avionika"))
        click(By.text(s(R.string.bar_tools)))
        shot("76-reader-dark")
        device.pressBack()
        press(R.string.back)
        onMain { app.settings.theme = ThemeMode.OLED }
        shot("77-home-oled")
        click(By.textStartsWith("Avionika"))
        click(By.text(s(R.string.bar_view)))
        tap(R.string.mode_comfort)
        shot("78-view-oled")
        device.pressBack()
        assertEquals(ColorMode.COMFORT, onMain { app.settings.colorMode })
        shot("79-reader-comfort")
        onMain { app.settings.colorMode = ColorMode.NORMAL }
        press(R.string.back)
        onMain { app.settings.theme = ThemeMode.SYSTEM }
        press(R.string.settings)
        shot("72-settings")
        click(By.text(s(R.string.about_app)))
        shot("73-about")
        device.pressBack()
        device.pressBack()
        assertEquals(Screen.HOME, onMain { app.screen })
        assertFalse(onMain { app.reader != null })
    }

    /** A sheet on a table, as the camera would deliver it. */
    private fun sheet(title: String, turn: Float = 4f) = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.rgb(95, 70, 50))
        android.graphics.Canvas(this).apply {
            rotate(turn, 600f, 800f)
            drawRect(200f, 220f, 1000f, 1350f, android.graphics.Paint().apply { shader = android.graphics.LinearGradient(200f, 220f, 1000f, 1350f, Color.rgb(225, 220, 205), Color.rgb(130, 125, 115), android.graphics.Shader.TileMode.CLAMP) })
            val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 44f; color = Color.rgb(40, 40, 45) }
            drawText(title, 270f, 320f, ink)
            for (i in 1..14) drawText("Qaldırıcı qüvvə və hava axını $i", 270f, 330f + i * 64, ink)
        }
    }

    @Test fun scansPagesIntoADocument() {
        start(Intent(Intent.ACTION_MAIN))
        onMain { app.maker.endScan(); app.settings.scanFilter = Filter.DOCUMENT }
        // The camera explains itself before Android asks, and works once it may.
        tap(R.string.scan)
        find(By.res("scan-camera"))
        val camera = target.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        if (camera && target.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            find(By.text(s(R.string.camera_why)))
            shot("74-camera-asks")
            instrumentation.uiAutomation.grantRuntimePermission(target.packageName, Manifest.permission.CAMERA)
            device.pressHome()
            start(Intent(Intent.ACTION_MAIN))
            tap(R.string.scan)
        }
        val shutter = if (camera) device.wait(Until.findObject(By.desc(s(R.string.camera_shoot)).enabled(true)), TIMEOUT) else null
        speed("camera: ${shutter != null}")
        if (shutter != null) {
            shot("74-camera")
            shutter.click()
            until("a photo", SLOW) { app.maker.scan.pages.size == 1 && app.maker.scan.pending == 0 }
            find(By.res("scan-count"))
            // What this camera sees is no page. How to do better is told once, and never again if one does not want that.
            if (onMain { app.maker.scan.checked?.flaw } != null) {
                find(By.res("scan-tip"))
                shot("74-camera-tip")
                tap(R.string.tips_off)
                assertTrue(device.wait(Until.gone(By.res("scan-tip")), TIMEOUT))
                assertFalse(onMain { app.settings.scanTips.also { app.settings.scanTips = true } })
            }
            shot("74-camera-one")
            tap(R.string.done)
            until("the page of the photo", SLOW) { app.maker.scan.pages.all(app.maker.scan::isReady) }
            onMain { app.maker.scan.remove(0) }
        } else press(R.string.close)

        onMain {
            app.screen = Screen.SCAN
            app.maker.scan.bring(listOf("Birinci", "İkinci").mapIndexed { i, t -> { to -> to.writeBytes(Images.encode(sheet(t, 4f - i * 3))) } })
            // What is added while others are still being worked on comes after them.
            app.maker.scan.bring(listOf { it.writeBytes(Images.encode(sheet("Üçüncü", -2f))) })
        }
        until("three pages", SLOW) { app.maker.scan.pages.size == 3 && app.maker.scan.pending == 0 }
        val began = System.currentTimeMillis()
        until("ready pages", SLOW * 2) { app.maker.scan.pages.all(app.maker.scan::isReady) }
        speed("three scanned pages were ready after ${System.currentTimeMillis() - began} ms more")
        shot("74-scan-page")
        assertTrue(onMain { app.maker.scan.pages.all { it.filter == Filter.DOCUMENT && it.corners != null && it.flaw == null && it.turns == 0 } })
        tap(R.string.filter_bw)
        click(By.text(s(R.string.filter_all)))
        until("all like Word", SLOW * 2) { app.maker.scan.pages.all { it.filter == Filter.BLACK_WHITE && app.maker.scan.isReady(it) } }
        shot("74-scan-word")
        assertEquals("the next scans too", Filter.BLACK_WHITE, onMain { app.settings.scanFilter })
        tap(R.string.crop)
        shot("74-scan-corners")
        tap(R.string.done)
        press(R.string.arrange)
        find(By.res("scan-grid"))
        shot("74-scan-order")
        onMain { app.maker.scan.move(2, 0) }
        press(R.string.arrange)
        until("ready", SLOW) { app.maker.scan.pages.all(app.maker.scan::isReady) }
        tap(R.string.create_pdf)
        speed("after the tap: " + onMain { "making ${app.maker.making?.done}, opening ${app.opening}, reader ${app.reader?.phase}, pending ${app.maker.scan.pending}, pages ${app.maker.scan.pages.size}" })
        shot("74-scan-making")
        until("the document", SLOW) { app.reader?.let { it.phase == ReaderModel.Phase.Ready && it.viewport.isReady } == true && app.maker.making == null }
        assertEquals(3, onMain { model.pageCount })
        assertFalse("already saved", onMain { model.isDirty })
        val texts = runBlocking { (0..2).map { model.plainText(it) } }
        listOf("Üçüncü", "Birinci", "İkinci").zip(texts).forEach { (title, text) -> assertTrue("$title in $text", title in text && "Qaldırıcı qüvvə" in text) }
        assertTrue(onMain { app.maker.scan.pages.isEmpty() })
        shot("74-scan-document")
        onMain { app.settings.scanFilter = Filter.DOCUMENT }
    }

    @Test fun makesADocumentOfManyPictures() {
        val folder = File(target.cacheDir, "share").apply { mkdirs() }
        val count = 500
        val pictures = (1..count).map { n ->
            File(folder, "Şəkil $n.jpg").also { f ->
                val lying = n % 5 == 0
                // Some are as large as the photos of a phone.
                val k = if (n % 25 == 0) 2.5f else 1f
                val b = Bitmap.createBitmap(((if (lying) 1600 else 1200) * k).toInt(), ((if (lying) 1200 else 1600) * k).toInt(), Bitmap.Config.ARGB_8888)
                b.eraseColor(Color.HSVToColor(floatArrayOf(n * 360f / count, 0.35f, 0.95f)))
                android.graphics.Canvas(b).drawText("$n", 200f, 800f, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 500f })
                f.writeBytes(Images.encode(b, 85))
                b.recycle()
            }
        }
        start(Intent(Intent.ACTION_MAIN))
        onMain {
            app.maker.pictures.change(emptyList())
            app.settings.pictureQuality = Images.Quality.MEDIUM
            app.settings.pictureLayout = PictureLayout.PICTURE
            // In the order in which file managers like to give them.
            app.maker.addPictures(pictures.sortedBy { it.name }.map(app.files::shareUri))
        }
        until("names", SLOW) { app.maker.pictures.items.size == count && app.maker.pictures.items.all { it.size > 0 && it.name.isNotEmpty() } }
        press(R.string.sort)
        tap(R.string.sort_name)
        until("sorted") { app.maker.pictures.items.map { it.name } == (1..count).map { "Şəkil $it.jpg" } }
        until("size") { device.hasObject(By.res("expected").textContains("B")) }
        shot("80-pictures")
        // One is turned, one is left out.
        click(By.desc(s(R.string.picture_n, 2)))
        press(R.string.rotate_right)
        click(By.desc(s(R.string.picture_n, 2)))
        click(By.desc(s(R.string.picture_n, 1)))
        shot("81-pictures-chosen")
        press(R.string.remove)
        until("one less") { app.maker.pictures.items.size == count - 1 && app.maker.pictures.items[0].turns == 1 }
        val began = System.currentTimeMillis()
        tap(R.string.create_pdf)
        shot("82-pictures-making")
        until("the document", SLOW * 2) { app.reader?.let { it.phase == ReaderModel.Phase.Ready && it.viewport.isReady } == true && app.maker.making == null }
        speed("$count pictures in ${System.currentTimeMillis() - began} ms")
        assertEquals(count - 1, onMain { model.pageCount })
        assertTrue(onMain { app.maker.pictures.items.isEmpty() })
        shot("83-pictures-document")
        val sizes = runBlocking(Engine.dispatcher) { PdfSession.open(File(checkNotNull(onMain { model.uri }.path)), fonts = BundledFonts(target)).use { it.pageSizes() } }
        sizes.forEachIndexed { i, p -> assertEquals("page ${i + 1}", (i + 2) % 5 == 0 || i == 0, p.width > p.height) }
        pictures.forEach { it.delete() }
    }

    /** The user's wish: hold one, choose more, delete them together. */
    @Test fun choosesManyDocumentsAtHome() {
        start(Intent(Intent.ACTION_MAIN))
        onMain { app.library.entries.forEach(app::remove) }
        for (name in listOf("Birinci", "İkinci", "Üçüncü", "Dördüncü")) {
            // The same content received again would be the same document.
            open(demoFile().apply { appendText("\n% $name\n") }, "$name.pdf")
            press(R.string.back)
            until("home") { app.screen == Screen.HOME }
        }
        fun entry(name: String) = settled(find(By.textStartsWith(name)))
        entry("Birinci").longClick()
        find(By.text(s(R.string.selected_n, 1)))
        entry("Üçüncü").click()
        find(By.text(s(R.string.selected_n, 2)))
        assertEquals("a tap chooses and does not open", Screen.HOME, onMain { app.screen })
        shot("84-home-chosen")
        press(R.string.delete)
        shot("85-home-delete")
        assertEquals("nothing goes without a question", 4, onMain { app.library.entries.size })
        click(By.text(Pattern.compile(Pattern.quote(s(R.string.remove)) + "|" + Pattern.quote(s(R.string.delete)))))
        until("two left") { app.library.entries.size == 2 }
        assertEquals(setOf("İkinci", "Dördüncü"), onMain { app.library.entries.map { it.title.substringBefore('.').substringBefore(" (") }.toSet() })
        entry("İkinci").longClick()
        press(R.string.select_all)
        find(By.text(s(R.string.selected_n, 2)))
        device.pressBack()
        assertTrue("back only ends the selection", device.wait(Until.gone(By.text(s(R.string.selected_n, 2))), TIMEOUT))
        assertEquals(2, onMain { app.library.entries.size })
    }

    /** The name of a file and what its sender says about it prove nothing. FDP looks at the file itself, and goes on when it is something else. */
    @Test fun filesThatAreNotWhatTheySayAreHarmless() {
        start(Intent(Intent.ACTION_MAIN))
        fun file(name: String, bytes: ByteArray) = File(target.cacheDir, name).apply { writeBytes(bytes) }
        val whole = demoFile("teqdimat.pptx").readBytes()
        val web = "<html><script>location='https://example.com'</script><img src='../shared_prefs/settings.xml'><p>Web page</p></html>".toByteArray()
        for ((n, sent) in listOf(
            Triple("page.pdf", web, "application/pdf"),
            Triple("text.docx", "Only a text".toByteArray(), DOCX_TYPE),
            Triple("half.pptx", whole.copyOf(whole.size / 2), "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
            Triple("empty.pdf", ByteArray(0), "application/pdf"),
            Triple("cut.pdf", demoFile("formula.pdf").readBytes().copyOf(700), "application/pdf"),
        ).withIndex()) {
            val uri = store(file(sent.first, sent.second), sent.first, sent.third)
            onMain { app.open(uri) }
            until("an end of ${sent.first}", SLOW) { !app.opening && app.reader?.phase != ReaderModel.Phase.Loading }
            println("wrong file $n: ${onMain { app.reader?.title }}")
        }
        // Nothing of this one can be shown. That is told in plain words, and what the system calls it only to who asks.
        val noise = store(file("noise.pdf", "%PDF-1.7\nnoise".toByteArray()), "noise.pdf", "application/pdf")
        onMain { app.open(noise) }
        until("no document", SLOW) { !app.opening && app.reader?.phase is ReaderModel.Phase.Failed }
        find(By.text(s(R.string.msg_damaged)))
        val detail = onMain { (app.reader!!.phase as ReaderModel.Phase.Failed).detail!! }
        assertFalse(device.hasObject(By.text(detail)))
        shot("87-not-opened")
        tap(R.string.details)
        find(By.text(detail))
        tap(R.string.back)
        val good = store(demoFile("formula.pdf"), "Düzgün.pdf", "application/pdf")
        onMain { app.open(good) }
        until("a good document", SLOW) { app.reader?.let { it.title.startsWith("Düzgün") && it.phase == ReaderModel.Phase.Ready } == true }
    }

    /** Libraries bring permissions along that FDP has no use for. */
    @Test fun asksForNoMorePermissionsThanItNeeds() {
        val asked = target.packageManager.getPackageInfo(target.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertEquals(
            setOf(Manifest.permission.INTERNET, Manifest.permission.REQUEST_INSTALL_PACKAGES, Manifest.permission.CAMERA),
            asked.filterNot { it.startsWith(target.packageName) }.toSet(),
        )
    }

    /** A server on the device plays GitHub. The new version is this app itself, so the last question is answered with no. */
    @Test fun offersAnUpdate() {
        device.executeShellCommand("appops set ${target.packageName} REQUEST_INSTALL_PACKAGES allow")
        val apk = File(target.packageCodePath)
        val profile = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { it.putNextEntry(ZipEntry("primary.prof")); it.write("pro\u0000015\u0000".toByteArray()) }
        }.toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(profile).joinToString("") { "%02x".format(it) }
        val asked = Collections.synchronizedList(ArrayList<String>())
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            val here = "http://127.0.0.1:${server.localPort}"
            val json = """{"tag_name":"v99.0.0","body":"- **Faster** scrolling\n- OLED theme","assets":[""" +
                """{"name":"FDP-99.0.0.dm","size":${profile.size},"digest":"sha256:$hash","browser_download_url":"$here/profile"},""" +
                """{"name":"FDP-99.0.0-universal.apk","size":${apk.length()},"browser_download_url":"$here/apk"}]}"""
            thread(isDaemon = true) {
                while (true) runCatching {
                    val connection = server.accept()
                    // One that says nothing must not keep the others waiting.
                    thread(isDaemon = true) { runCatching { connection.use { s ->
                        val asks = s.getInputStream().bufferedReader()
                        val path = asks.readLine()
                        while (!asks.readLine().isNullOrEmpty()) Unit
                        val out = s.getOutputStream()
                        asked += path.split(' ')[1]
                        val answer = if ("/profile" in path) profile else json.toByteArray()
                        val length = if ("/apk" in path) apk.length() else answer.size.toLong()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: $length\r\nConnection: close\r\n\r\n".toByteArray())
                        if ("/apk" in path) apk.inputStream().use { it.copyTo(out) } else out.write(answer)
                        out.flush()
                    } } }
                }.onFailure { if (server.isClosed) return@thread }
            }
            start(Intent(Intent.ACTION_MAIN))
            onMain { app.settings.updatePostponed = "" }
            onMain { app.updates.address = "$here/latest"; app.updates.check(asked = false) }
            find(By.text(s(R.string.update_title)))
            find(By.textContains("99.0.0"))
            shot("90-update")
            tap(R.string.update_later)
            until("put off") { app.updates.state == Updates.State.None }
            // Not again today, unless the user asks for it.
            onMain { app.updates.check(asked = false) }
            until("checked") { app.updates.state != Updates.State.Checking }
            assertEquals(Updates.State.None, onMain { app.updates.state })
            press(R.string.settings)
            tap(R.string.update_check)
            tap(R.string.update_now)
            assertNotNull("Android does not ask", device.wait(Until.findObject(By.pkg(Pattern.compile(".*packageinstaller"))), 60_000))
            shot("91-update-android")
            assertEquals(listOf("/profile", "/apk"), asked.takeLast(2))
            // Left with the home button, that question gets no answer. Who asks again is not kept waiting for one.
            onMain { app.updates.check(asked = true) }
            until("offered again") { app.updates.state is Updates.State.Offered }
            // An answer that comes after all is about something that does not matter any more.
            device.pressBack()
            find(By.text(s(R.string.update_title)))
            tap(R.string.update_now)
            assertNotNull("Android does not ask again", device.wait(Until.findObject(By.pkg(Pattern.compile(".*packageinstaller"))), 60_000))
            device.pressBack()
            // A no and a phone that blocks the installation look the same from here, so FDP tells what may be the reason.
            find(By.text(s(R.string.update_stopped)))
            shot("92-update-stopped")
            tap(R.string.close)
            until("closed") { app.updates.state == Updates.State.None }
            // No answer at all: the question is left behind, and FDP does not wait for ever.
            tap(R.string.update_check)
            tap(R.string.update_now)
            assertNotNull("Android does not ask a third time", device.wait(Until.findObject(By.pkg(Pattern.compile(".*packageinstaller"))), 60_000))
            device.pressHome()
            target.startActivity(Intent(target, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            find(By.text(s(R.string.update_stopped)))
            tap(R.string.close)
            // An Android that does not like the profile gets the update without it, and the user hears nothing of that.
            tap(R.string.update_check)
            tap(R.string.update_now)
            assertNotNull("Android does not ask a fourth time", device.wait(Until.findObject(By.pkg(Pattern.compile(".*packageinstaller"))), 60_000))
            assertEquals(listOf("/profile", "/apk"), asked.takeLast(2))
            val installer = target.packageManager.packageInstaller
            target.sendBroadcast(
                Intent("az.odlaryurdu.fdp.UPDATE_RESULT").setPackage(target.packageName).putExtra(PackageInstaller.EXTRA_SESSION_ID, installer.mySessions.maxOf { it.sessionId })
                    .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_INVALID).putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "INSTALL_FAILED_BAD_DEX_METADATA"),
            )
            until("the app alone", SLOW) { asked.takeLast(2) == listOf("/apk", "/apk") }
            until("Android's work", SLOW) { app.updates.state == Updates.State.Installing }
            assertTrue(onMain { app.told.isEmpty() })
            onMain { app.updates.cancel() }
            repeat(3) { if (device.hasObject(By.pkg(Pattern.compile(".*packageinstaller")))) { device.pressBack(); Thread.sleep(700) } }
            find(By.text(s(R.string.update_check)))
        }
    }

    /** The document as it is saved. A copy alone would not finish the word that is being written, and its look comes at the end. */
    private fun wordText(): String {
        ask("fdp.copy(); 1")
        val file = File(target.cacheDir, "saved.docx")
        runBlocking(Dispatchers.Main) { assertTrue(app.word!!.snapshot(file)) }
        return textOf(file)
    }

    private fun textOf(file: File) = ZipFile(file).use { zip ->
        // Word refuses a file with a single part that is no proper XML.
        val parser = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
        for (part in zip.entries()) {
            assertFalse("${part.name} is a folder", part.name.endsWith("/"))
            if (part.name.endsWith(".xml") || part.name.endsWith(".rels")) try {
                zip.getInputStream(part).use(parser::parse)
            } catch (e: org.xml.sax.SAXException) {
                throw AssertionError("${part.name}: ${e.message}", e)
            }
        }
        zip.getInputStream(zip.getEntry("word/document.xml")).readBytes().decodeToString()
    }

    /** The page answers a script. */
    private fun ask(script: String): String {
        var answer: String? = null
        onMain { app.word!!.page.evaluateJavascript(script) { answer = it } }
        until("an answer") { answer != null }
        return answer!!
    }

    private fun tapEquation(element: String) {
        val at = org.json.JSONArray(org.json.JSONTokener(ask("(() => { const r = $element.getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2].map((v) => v * devicePixelRatio); })()")).nextValue().toString())
        val view = IntArray(2).also { onMain { app.word!!.page.getLocationOnScreen(it) } }
        device.click(view[0] + at.getInt(0), view[1] + at.getInt(1))
        until("formula editor", SLOW) { app.word!!.formula != null }
    }

    /** Like [until], for what only the page knows: its answer comes later, so the main thread must stay free. */
    private fun untilPage(what: String, script: String, limit: Long = SLOW) {
        val end = SystemClock.uptimeMillis() + limit
        while (ask(script) != "true") {
            if (SystemClock.uptimeMillis() > end) {
                shot("timeout")
                throw AssertionError("Timed out: $what")
            }
            Thread.sleep(50)
        }
    }

    /**
     * The web view hands its connection only to the keyboard and to a class of this name, which its own tests use.
     * Writes like a phone keyboard: a word takes shape letter by letter and only then is finished.
     */
    private inner class TestInputMethodManagerWrapper {
        private val keyboard = onMain { app.word!!.page.onCreateInputConnection(EditorInfo()) }!!

        /** @param pause the letter after which the writer thinks for a while */
        fun write(word: String, pause: Int = 0, finish: Boolean = true) {
            for (i in 1..word.length) {
                asKeyboard { keyboard.setComposingText(word.take(i), 1) }
                untilPage("the letters ${word.take(i)} on the page", "[...document.querySelectorAll('.superdoc-page')].some(e => e.textContent.includes('${word.take(i)}'))")
                if (i == pause) Thread.sleep(6_000)
            }
            if (!finish) return
            asKeyboard {
                keyboard.commitText(word, 1)
                keyboard.commitText(" ", 1)
            }
        }

        fun erase(asKey: Boolean) {
            if (!asKey) asKeyboard { keyboard.deleteSurroundingText(1, 0) }
            else for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) keyboard.sendKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DEL))
        }

        /** The web view answers questions only where the system lets keyboards ask them. */
        private fun <T> asKeyboard(act: () -> T): T = FutureTask(act).also { keyboard.handler!!.post(it) }.get(TIMEOUT, TimeUnit.MILLISECONDS)

        /** What keyboards do with selected text when their delete key is pressed: put nothing there, or delete as many letters. */
        fun eraseSelected(counted: Boolean) = asKeyboard {
            if (!counted) keyboard.commitText("", 1)
            else {
                val letters = keyboard.getSelectedText(0)!!.length
                val end = keyboard.getExtractedText(ExtractedTextRequest(), 0)!!.run { startOffset + selectionEnd }
                keyboard.setSelection(end, end)
                keyboard.deleteSurroundingText(letters, 0)
            }
        }

        fun enter() {
            asKeyboard { keyboard.finishComposingText() }
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) keyboard.sendKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ENTER))
        }
    }

    /** With two keyboards at one text each finishes the words of the other, so for a while there is one that does nothing. */
    private fun withoutKeyboard(block: () -> Unit) {
        val ime = "settings get secure default_input_method"
        val current = device.executeShellCommand(ime).trim()
        val silent = "${instrumentation.context.packageName}/${SilentKeyboard::class.java.name}"
        // The system changes keyboards a moment later, and turning one off can still undo the next choice.
        fun choose(keyboard: String) {
            val end = System.currentTimeMillis() + TIMEOUT
            do {
                device.executeShellCommand("ime set $keyboard")
                Thread.sleep(500)
            } while (device.executeShellCommand(ime).trim() != keyboard && System.currentTimeMillis() < end)
            assertEquals(keyboard, device.executeShellCommand(ime).trim())
        }
        device.executeShellCommand("ime enable $silent")
        try {
            choose(silent)
            Thread.sleep(2_000)
            block()
        } finally {
            device.executeShellCommand("ime set $current")
            device.executeShellCommand("ime disable $silent")
        }
    }

    /** The middle of a key of the system's keyboard. */
    private fun keyOf(letter: Char): Point {
        val key = By.pkg(Pattern.compile(".*inputmethod.*")).desc(Pattern.compile("$letter", Pattern.CASE_INSENSITIVE))
        device.wait(Until.findObject(key), TIMEOUT)?.let { return it.visibleCenter }
        shot("keyboard")
        device.dumpWindowHierarchy(File(shots, "$language-keyboard.xml"))
        throw AssertionError("No key $letter")
    }

    /** The same with the keyboard that is on the phone, touched key by key. */
    @Test fun writesWithTheKeysOfThePhone() {
        open(demoFile("hesabat.docx"), "Hesabat.docx", DOCX_TYPE)
        tap(R.string.bar_edit_text)
        until("editor", SLOW) { app.word?.phase == WordModel.Phase.Ready }
        until("pages", SLOW) { app.word!!.pages == 3 }
        val view = onMain { app.word!!.page.let { v -> IntArray(2).also(v::getLocationOnScreen) + v.width + v.height } }
        device.click(view[0] + view[2] / 2, view[1] + view[3] / 3)
        until("caret") { app.word!!.page.hasFocus() }
        // What the keyboard sends is kept beside the pictures.
        ask("""window.sent = []; for (const t of ['keydown', 'beforeinput', 'compositionstart', 'compositionupdate', 'compositionend'])
            document.addEventListener(t, (e) => sent.push([t, e.inputType ?? e.key ?? '', JSON.stringify(e.data ?? null), e.cancelable, fdp.touch.editor.state.selection.head].join(' ')), true); 1""")
        try {
            touchKeys(view)
        } finally {
            File(shots, "$language-keys.txt").writeText(ask("sent.join('\\n')").replace("\\n", "\n") + "\n" + ask(WORDS))
        }
    }

    private fun touchKeys(view: IntArray) {
        val row = keyOf('z').y
        val space = Point(device.displayWidth / 2, row + (row - keyOf('a').y))
        val enter = Point(device.displayWidth * 92 / 100, space.y)
        fun write(word: String, after: String = "") = word.forEachIndexed { i, c ->
            keyOf(c).let { device.click(it.x, it.y) }
            untilPage("the letters $after${word.take(i + 1)}", "$WORDS.includes('$after${word.take(i + 1)}')")
            if (i == 2) {
                // A pause, in which the unsaved work is kept safe. The keyboard must not notice.
                Thread.sleep(6_000)
                val copy = File(target.cacheDir, "copy.docx")
                assertTrue(runBlocking(Dispatchers.Main) { app.word!!.snapshot(copy) })
                assertTrue("The copy has all letters", word.take(3) in textOf(copy).lowercase())
            }
        }
        device.pressKeyCode(KeyEvent.KEYCODE_MOVE_END)
        Thread.sleep(1_000)
        device.click(enter.x, enter.y)
        write("hello")
        device.click(space.x, space.y)
        write("world")
        // A new look in the middle of a word is for the letters that follow.
        press(R.string.word_bold)
        until("bold") { "bold" in app.word!!.state.on }
        write("wide", after = "world")
        shot("66-word-keys")
        assertTrue("Bold went out in the word", "bold" in onMain { app.word!!.state.on })
        // The End key goes to the end of the line, and more of the paragraph may follow there.
        untilPage("a new paragraph with two words", "$WORDS.includes('¶hello worldwide')")
        // The usual way: a word, a space, another look, and the next word.
        press(R.string.word_bold)
        until("not bold") { "bold" !in app.word!!.state.on }
        device.click(space.x, space.y)
        press(R.string.word_bold)
        until("bold again") { "bold" in app.word!!.state.on }
        write("more", after = "worldwide ")
        // A keyboard that is disturbed in a word goes on with a capital letter.
        assertEquals("ello worldwide more", ask("fdp.touch.editor.state.doc.textContent.match(/hello worldwide more/i)[0]").trim('"').drop(1))
        device.click(view[0] + view[2] / 2, view[1] + view[3] / 5)
        untilPage("the caret elsewhere", "!fdp.touch.editor.state.selection.${'$'}head.parent.textContent.toLowerCase().includes('wide')")
        until("the look at the new place") { "bold" !in app.word!!.state.on }
        write("again")
        shot("67-word-keys-elsewhere")
        untilPage("all words once", "['hello', 'worldwide', 'again'].every(w => $WORDS.split(w).length === 2)")
        val text = wordText()
        for (word in listOf("wide", "more")) assertTrue("$word is bold", Regex("<w:b ?/>(?:(?!</w:r>).)*<w:t[^>]*>$word<").containsMatchIn(text))
        val again = Regex("<w:r[ >](?:(?!</w:r>).)*[Aa]gain(?:(?!</w:r>).)*</w:r>").find(text)
        assertFalse("Bold went along to the new place", Regex("<w:b ?/>").containsMatchIn(again!!.value))
    }

    /** A Word document is read like a PDF and edited like in Word. */
    @Test fun readsAndEditsAWordDocument() {
        open(demoFile("hesabat.docx"), "Hesabat.docx", DOCX_TYPE)
        assertEquals(3, onMain { model.pageCount })
        shot("60-word-reading")
        tap(R.string.bar_edit_text)
        until("editor", SLOW) { app.word?.phase == WordModel.Phase.Ready }
        until("pages", SLOW) { app.word!!.pages == 3 }
        shot("61-word-editor")
        // Somewhere in the first paragraph: the caret goes there and the keyboard opens.
        val view = onMain { app.word!!.page.let { v -> IntArray(2).also(v::getLocationOnScreen) + v.width + v.height } }
        val column = onMain { app.word!!.page.scrollX }
        device.click(view[0] + view[2] / 2, view[1] + view[3] / 3)
        until("caret") { app.word!!.page.hasFocus() }
        // The bar moves up with the keyboard; a touch before that would miss it.
        keyOf('a')
        press(R.string.word_bold)
        until("bold") { "bold" in app.word!!.state.on }
        shot("62-word-bold")
        // The keyboard must not push the text sideways.
        assertEquals(column.toFloat(), onMain { app.word!!.page.scrollX }.toFloat(), 6f)
        device.executeShellCommand("input text SALAMFDP")
        until("typed", SLOW) { app.word!!.isDirty }
        shot("63-word-typed")
        val xml = wordText()
        assertTrue("SALAMFDP" in xml)
        assertTrue(Regex("<w:b ?/>(?:(?!</w:r>).)*SALAMFDP").containsMatchIn(xml))
        // A new style, then a word from the keyboard of a phone: every letter is seen at once and comes once.
        press(R.string.word_italic)
        until("italic") { "italic" in app.word!!.state.on }
        withoutKeyboard {
            TestInputMethodManagerWrapper().run {
                write("QWZLAR", pause = 3)
                write("QWZDA")
            }
            shot("63-word-composed")
            untilPage("finished words", "fdp.touch.editor.state.doc.textContent.includes('QWZLAR QWZDA')")
            assertTrue("FDPQWZLAR QWZDA " in ask("fdp.touch.editor.state.doc.textContent"))
            assertTrue(Regex("<w:i ?/>(?:(?!</w:r>).)*QWZLAR").containsMatchIn(wordText()))
            // Enter begins a paragraph, and a tap somewhere else leaves the word that is not finished yet.
            val paragraphs = "[...fdp.touch.editor.state.doc.textBetween(0, fdp.touch.editor.state.doc.content.size, '¶')].filter(c => c === '¶').length"
            val before = ask(paragraphs).toInt()
            TestInputMethodManagerWrapper().run {
                enter()
                untilPage("a new paragraph", "$paragraphs === ${before + 1}")
                write("QWZBIR", finish = false)
            }
            device.click(view[0] + view[2] / 2, view[1] + view[3] / 5)
            untilPage("the caret elsewhere", "!fdp.touch.editor.state.selection.${'$'}head.parent.textContent.includes('QWZBIR') && !fdp.touch.editor.view.composing")
            TestInputMethodManagerWrapper().write("QWZIKI")
            shot("63-word-paragraph")
            untilPage("both words", "['QWZBIR', 'QWZIKI'].every(w => fdp.touch.editor.state.doc.textContent.split(w).length === 2)")
        }
        withoutKeyboard {
            // Another word over a bold one behind plain text is as bold as that one was.
            ask("""(() => { const e = fdp.touch.editor; let at = -1;
                e.state.doc.descendants((n, p) => { if (n.isText && n.text === 'qalın') at = p; });
                e.view.focus(); e.commands.setTextSelection({ from: at, to: at + 5 }); return at; })()""")
            TestInputMethodManagerWrapper().write("QWZTUND")
            assertTrue(Regex("<w:b ?/>(?:(?!</w:r>).)*QWZTUND").containsMatchIn(wordText()))
        }
        press(R.string.undo)
        until("undone") { app.word!!.state.canRedo }
        press(R.string.redo)
        until("redone") { !app.word!!.state.canRedo }
        val bar = find(By.desc(s(R.string.word_bold))).visibleCenter
        repeat(4) { if (!device.hasObject(By.desc(s(R.string.formula)))) device.swipe(device.displayWidth * 4 / 5, bar.y, device.displayWidth / 5, bar.y, 30) }
        press(R.string.formula)
        webKey(s(R.string.math_operators))
        webKey("\\int_{□}^{□}□")
        webKey(s(R.string.math_numbers))
        webKey("7")
        until("written") { app.word!!.formula?.latex?.contains("7") == true }
        tap(R.string.insert)
        until("equation", SLOW) { app.word!!.formula == null }
        var drawn = false
        until("equation on the page", SLOW) {
            app.word!!.page.evaluateJavascript("!!document.querySelector('.sd-math svg')") { drawn = it == "true" }
            drawn
        }
        shot("63-word-formula")
        assertTrue("<m:nary>" in wordText())
        // The system ends the web view when memory is short; what was written stays.
        val page = onMain { app.word!!.page.also { it.loadUrl("chrome://crash") } }
        until("restarted", SLOW) { app.word!!.page !== page && app.word!!.phase == WordModel.Phase.Ready }
        assertTrue(onMain { app.word!!.isDirty })
        assertTrue("SALAMFDP" in wordText())
        // When that happens again at once the editor gives up, but not what was written.
        onMain { app.word!!.page.loadUrl("chrome://crash") }
        until("stopped", SLOW) { app.word!!.phase is WordModel.Phase.Failed }
        tap(R.string.back)
        find(By.text(s(R.string.unsaved_title)))
        shot("63-word-stopped")
        tap(R.string.cancel)
        tap(R.string.try_again)
        until("tried again", SLOW) { app.word!!.phase == WordModel.Phase.Ready }
        assertTrue(onMain { app.word!!.isDirty })
        assertTrue("SALAMFDP" in wordText())
        onMain { app.closeEditor(reopen = false) }
        until("reader") { app.word == null && app.reader != null }
    }

    /** Deleting, tables, styles and lists change what they are meant to and nothing beside it. */
    @Test fun editsWordDocumentsWithoutLosingAnything() {
        open(demoFile("hesabat.docx"), "Hesabat.docx", DOCX_TYPE)
        tap(R.string.bar_edit_text)
        until("editor", SLOW) { app.word?.phase == WordModel.Phase.Ready }
        until("pages", SLOW) { app.word!!.pages == 3 }
        // Web views take words from a keyboard only once they have been touched.
        val view = onMain { app.word!!.page.let { v -> IntArray(2).also(v::getLocationOnScreen) + v.width + v.height } }
        device.click(view[0] + view[2] / 2, view[1] + view[3] / 3)
        until("caret") { app.word!!.page.hasFocus() }
        ask("""window.t = {
            state: () => fdp.touch.editor.state,
            at: (text, by = 0) => { let at = -1; t.state().doc.descendants((n, p) => { if (at < 0 && n.isText && n.text.includes(text)) at = p + n.text.indexOf(text) + by; }); return at; },
            select: (from, to = from) => { const e = fdp.touch.editor; e.view.focus(); e.commands.setTextSelection({ from, to }); },
            cells: () => { const all = []; t.state().doc.descendants((n) => { if (n.type.name === 'tableRow') { const row = []; n.forEach((c) => row.push(c.textContent)); all.push(row.join('|')); } }); return all.join('/'); },
            lines: () => { const all = []; t.state().doc.descendants((n) => { if (n.type.name === 'paragraph') { all.push(n.textContent); return false; } }); return all; },
        }; 1""")
        fun undo() = ask("fdp.run('undo'), 1")
        // Some keyboards send a key to delete, others only the wish to change the text, in different ways.
        val problems = mutableListOf<String>()
        ask("""window.sent = []; for (const t of ['keydown', 'compositionstart', 'beforeinput', 'input', 'compositionend']) document.addEventListener(t, (e) => sent.push([t, e.inputType ?? e.key ?? '', JSON.stringify(e.data ?? null)].join(' ')), true);
            t.now = () => { const s = getSelection(), n = (x) => x?.nodeName ?? ''; return JSON.stringify([sent, t.state().selection.toJSON(), n(s.anchorNode) + s.anchorOffset, n(s.focusNode) + s.focusOffset, n(document.activeElement), t.lines().length, t.lines().slice(0, 24), document.querySelector('.superdoc-page').textContent.slice(0, 40)]); }; 1""")
        // What was sent and what became of it is kept beside the pictures.
        val trace = File(shots, "$language-delete.txt").apply { delete() }
        fun note(what: String) = trace.appendText("$what: ${ask("t.now()")}\n")
        fun erase(selection: String, what: String, gone: String, back: String, caret: Boolean = false) {
            for (way in if (caret) listOf("key", "one letter") else listOf("key", "nothing instead", "as many letters")) {
                ask("$selection, sent.length = 0, 1")
                Thread.sleep(800)
                note("before $what, $way")
                TestInputMethodManagerWrapper().run {
                    when (way) {
                        "key" -> erase(asKey = true)
                        "one letter" -> erase(asKey = false)
                        "nothing instead" -> eraseSelected(counted = false)
                        else -> eraseSelected(counted = true)
                    }
                }
                try {
                    untilPage("$what, $way", gone, TIMEOUT)
                } catch (e: AssertionError) {
                    problems += "$what, $way: $e"
                }
                note("$what, $way")
                repeat(5) { if (ask(back) != "true") undo().also { Thread.sleep(800) } }
                untilPage("not $what, $way", back)
            }
        }

        val cells = ask("t.cells()")
        assertTrue(cells, "Sensor 1|5|hPa|" in cells)
        val lines = ask("t.lines().length").toInt()
        withoutKeyboard {
            // Over several cells only their text goes.
            erase("t.select(t.at('Sensor 1', 2), t.at('hPa', 3))", "empty cells", "t.cells().includes('Se|||±0.5%/Sensor 2|42|hPa|')", "t.cells() === $cells")
            // At its start a paragraph joins the one before it.
            erase("t.select(t.at('Burada'))", "one paragraph fewer", "t.lines().length === ${lines - 1}", "t.lines().length === $lines", caret = true)
            // Everything can be deleted, and comes back.
            erase("fdp.touch.editor.view.focus(), fdp.selectAll()", "nothing", "t.lines().join('') === ''", "t.lines().length === $lines && t.cells() === $cells")
            // A word written over everything has each letter once. Taken back, however slowly it came, it gives everything back.
            ask("fdp.touch.editor.view.focus(), fdp.selectAll(), sent.length = 0, 1")
            Thread.sleep(800)
            note("before a word over everything")
            try {
                TestInputMethodManagerWrapper().write("QWZHAMI", pause = 7)
                untilPage("only that word", "t.lines().join('') === 'QWZHAMI '", TIMEOUT)
            } catch (e: AssertionError) {
                problems += "a word over everything: $e"
            }
            note("a word over everything")
            repeat(5) { if (ask("t.cells() === $cells") != "true") undo().also { Thread.sleep(800) } }
            untilPage("all the rest", "t.lines().length === $lines && t.cells() === $cells")
        }
        assertEquals("", problems.joinToString("\n"))

        // A new column is in the file, and so are those that were there.
        ask("t.select(t.at('Sensor 1', 2)), fdp.run('table-add-column-after'), 1")
        untilPage("a column", "t.cells().includes('Sensor 1||5|hPa|±0.5%')")
        val table = wordText().substringAfter("<w:tbl>").substringBefore("</w:tbl>")
        assertEquals(5, Regex("<w:gridCol ").findAll(table).count())
        assertTrue("The last column is in the file", "±0.5%" in table)
        undo()
        untilPage("no column", "t.cells() === $cells")

        // A style leaves a bold word bold, and one item leaves its list alone.
        ask("t.select(t.at('Burada', 2)), fdp.run('linked-style', 'Heading2'), 1")
        assertTrue(Regex("<w:b ?/>(?:(?!</w:r>).)*<w:t[^>]*>qalın<").containsMatchIn(wordText()))
        undo()
        val listed = "t.state().doc.content.content.filter((n) => n.attrs.listRendering).length"
        val items = ask(listed).toInt()
        ask("t.select(t.at('Giroskop', 2)), fdp.run('bullet-list'), 1")
        untilPage("one item fewer", "$listed === ${items - 1}")
        undo()
        untilPage("the item again", "$listed === $items")
        shot("68-word-edited")
        onMain { app.closeEditor(reopen = false) }
        until("reader") { app.word == null && app.reader != null }
    }

    /** Marks are not part of a Word document: whoever gives them up gets the editor and a page without them. */
    @Test fun settlesMarksBeforeEditingWord() {
        open(demoFile("hesabat.docx"), "Hesabat.docx", DOCX_TYPE)
        note("Qeyd")
        tap(R.string.bar_edit_text)
        tap(R.string.discard)
        until("editor", SLOW) { app.word?.phase == WordModel.Phase.Ready }
        until("without the note") { model.phase == ReaderModel.Phase.Ready && !model.isDirty }
        onMain { app.closeEditor(reopen = false) }
        assertTrue(annotations(0).isEmpty())
        assertTrue(onMain { model.word != null })
    }

    private fun Node.dropSpaces() {
        for (n in (0 until childNodes.length).map(childNodes::item)) if (n is Text && n.data.isBlank()) removeChild(n) else n.dropSpaces()
    }

    /**
     * A Word document is edited itself and not made anew from the PDF that shows it: what the PDF could not give
     * back, such as headers and the picture as it was, is still there after a change.
     */
    @Test fun aWordDocumentStaysTheOneItWas() {
        val original = demoFile("hesabat.docx")
        open(original, "Hesabat.docx", DOCX_TYPE)
        tap(R.string.bar_edit_text)
        until("editor", SLOW) { app.word?.phase == WordModel.Phase.Ready }
        onMain { app.word!!.page.evaluateJavascript("(() => { const v = fdp.touch.editor.view; v.dispatch(v.state.tr.insertText('QWZYENI ', 1)) })()", null) }
        until("changed") { app.word!!.isDirty }
        assertTrue("QWZYENI" in wordText())
        fun part(file: File, name: String) = ZipFile(file).use { zip -> zip.getEntry(name)?.let { zip.getInputStream(it).readBytes() } }
        fun words(file: File, name: String) = part(file, name)?.decodeToString()?.replace(Regex("<[^>]*>"), " ")?.trim()?.replace(Regex("\\s+"), " ")
        val saved = File(target.cacheDir, "saved.docx")
        for (name in listOf("word/header1.xml", "word/footer1.xml")) assertEquals(name, words(original, name), words(saved, name))
        assertTrue(part(original, "word/media/image1.png").contentEquals(part(saved, "word/media/image1.png")))
        // The editor writes the colours and fonts of the document again, without the spaces between the elements.
        fun tree(file: File) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(part(file, "word/theme/theme1.xml")!!.inputStream()).documentElement.apply { dropSpaces() }
        assertTrue("the theme", tree(original).isEqualNode(tree(saved)))
        val before = textOf(original)
        val after = textOf(saved)
        for (piece in listOf("<w:tbl>", "<w:tr[ >]", "<w:drawing", "<w:pict", "<w:numPr>", "<m:oMath>", "<w:headerReference", "<w:footerReference", "<w:sectPr")) {
            assertEquals(piece, Regex(piece).findAll(before).count(), Regex(piece).findAll(after).count())
        }
        // What the reader has read is older now than the file. Who goes on editing must not undo what was saved.
        onMain { app.word!!.save(app.reader!!.uri) }
        until("saved", SLOW) { app.word!!.run { busy == null && !isDirty } }
        onMain { app.closeEditor(reopen = false); app.editWord() }
        until("editor again", SLOW) { app.word?.phase == WordModel.Phase.Ready }
        assertTrue("QWZYENI" in ask("fdp.touch.editor.state.doc.textContent"))
        // And while it is being read anew there is nothing to edit yet.
        onMain { app.closeEditor(reopen = false); app.open(app.reader!!.uri); app.editWord() }
        until("read anew", SLOW) { !app.opening && app.reader?.phase == ReaderModel.Phase.Ready }
        assertNull(onMain { app.word })
        assertTrue(runBlocking { model.plainText(0) }.contains("QWZYENI"))
    }

    /** A PDF of a new Word document is a copy: the document itself still has to be saved. */
    @Test fun aNewWordDocumentIsNotSavedByItsPdf() {
        start(Intent(Intent.ACTION_MAIN))
        onMain { app.maker.createWord("Yeni.docx") }
        until("editor", SLOW) { app.word?.phase == WordModel.Phase.Ready }
        onMain { app.word!!.page.evaluateJavascript("(() => { const v = fdp.touch.editor.view; v.dispatch(v.state.tr.insertText('Salam')) })()", null) }
        until("changed") { app.word!!.isDirty }
        val pdf = store(demoFile(), "Yeni.pdf", "application/pdf")
        onMain { app.word!!.savePdf(pdf) }
        until("pdf", SLOW) { app.word!!.busy == null }
        assertEquals(pdf, onMain { app.word!!.savedAs })
        assertTrue(onMain { app.word!!.isDirty })
        val word = store(demoFile("hesabat.docx"), "Yeni.docx", DOCX_TYPE)
        onMain { app.word!!.save(word) }
        until("saved", SLOW) { app.word!!.busy == null }
        assertFalse(onMain { app.word!!.isDirty })
        // Nothing is left to keep safe, so the text is looked for in the file itself.
        val file = File(target.cacheDir, "written.docx")
        target.contentResolver.openInputStream(word)!!.use { from -> file.outputStream().use(from::copyTo) }
        assertTrue("salam" in textOf(file).lowercase())
        onMain { app.closeEditor(reopen = false) }
    }

    /** The PDF becomes a Word copy; the PDF itself is not touched. */
    @Test fun editsAPdfLikeWord() {
        open(demoFile())
        tap(R.string.bar_edit_text)
        tap(R.string.edit_word)
        until("editor", SLOW) { app.word?.phase == WordModel.Phase.Ready }
        until("pages", SLOW) { app.word!!.pages >= 6 }
        shot("64-pdf-as-word")
        assertTrue("Avionikanın əsasları" in wordText())
        press(R.string.save)
        find(By.text(s(R.string.word_save_pdf)))
        shot("65-word-save")
        device.pressBack()
        device.pressBack()
        find(By.text(s(R.string.discard)))
        tap(R.string.discard)
        until("reader") { app.word == null && app.reader != null }
        assertFalse(onMain { model.isDirty })
    }

    /** Printed formulas, edited in place and as a Word document. */
    @Test fun editsPrintedFormulas() {
        open(demoFile("latex.pdf"), "Formulas.pdf")
        tap(R.string.bar_edit_text)
        tap(R.string.edit_in_place)
        val p = at("cos", 0, "latex.pdf")
        device.click(p.x, p.y)
        val field = find(By.clazz("android.widget.EditText"))
        shot("28-printed-formula")
        field.text = field.text.replace("cos", "sin")
        press(R.string.done)
        until("new text") { model.writing.textEdit == null && model.isDirty }
        val text = runBlocking { model.plainText(0) }
        assertTrue(text, "sin" in text && "cos" !in text)
        shot("29-printed-formula-edited")
        tap(R.string.done)
        tap(R.string.bar_edit_text)
        tap(R.string.edit_word)
        until("editor", SLOW) { app.word?.phase == WordModel.Phase.Ready }
        until("pages", SLOW) { app.word!!.pages >= 1 }
        untilPage("drawn formulas", "document.querySelectorAll('.sd-math svg').length >= 6")
        shot("69-formulas-as-word")
        val xml = wordText()
        for (part in listOf("<m:nary>", "<m:rad>", "<m:bar>", "<m:f>", "sin")) assertTrue("$part is missing", part in xml)
        // Every formula that stands alone keeps a paragraph of its own.
        assertEquals(3, Regex("<w:p[ >](?:(?!</w:p>).)*<m:oMathPara>").findAll(xml).count())
        // One letter is deleted, another written, and both the page and the file have the new formula.
        val first = "document.querySelector('.sd-math')"
        val label = "$first.querySelector('svg').getAttribute('aria-label')"
        val old = ask(label)
        val math = "(() => { let n = 0; fdp.touch.editor.state.doc.descendants((e) => { if (/^math/.test(e.type.name)) n++; }); return n; })()"
        val count = ask(math)
        tapEquation(first)
        webKey(s(R.string.delete))
        until("a letter less") { app.word!!.formula.let { it != null && it.latex.isNotBlank() && it.latex.replace(" ", "") != it.original.replace(" ", "") } }
        webKey("7")
        until("a letter more") { app.word!!.formula?.latex?.contains("7") == true }
        shot("69-formula-of-word")
        tap(R.string.apply)
        until("applied", SLOW) { app.word!!.formula == null }
        untilPage("the new formula on the page", "$label !== $old && $label.includes('7')")
        shot("69-formula-applied")
        assertEquals(count, ask(math))
        // The delete key behind a formula opens it. Keyboards send it as a key or as a wish to change the text.
        for (key in listOf(true, false)) {
            ask("""(() => { const e = fdp.touch.editor, S = e.state.selection.constructor, at = +$first.dataset.pmStart;
                e.view.focus(); e.view.dispatch(e.state.tr.setSelection(S.findFrom(e.state.doc.resolve(at + 1), 1, true))); return at; })()""")
            TestInputMethodManagerWrapper().erase(key)
            until("the formula instead of its end", SLOW) { app.word!!.formula?.latex?.contains("7") == true }
            press(R.string.cancel)
            until("closed") { app.word!!.formula == null }
            assertEquals(count, ask(math))
        }
        onMain { app.closeEditor(reopen = false) }
    }

    @Test fun recoversUnsavedWork() {
        open(demoFile())
        goTo(1)
        val word = at("qüvvə", 1)
        device.swipe(word.x, word.y, word.x, word.y, 200)
        press(R.string.tool_underline)
        until("changed") { model.isDirty }
        device.pressHome()
        until("snapshot") { File(target.filesDir, "recovery/document.pdf").exists() }
        leave()
        start(Intent(Intent.ACTION_MAIN))
        find(By.text(s(R.string.recover)))
        shot("80-recover")
        // Another document comes and goes before the question is answered.
        val other = store(demoFile(), "Başqa.pdf", "application/pdf")
        onMain { app.open(other) }
        until("another document", SLOW) { app.reader?.phase == ReaderModel.Phase.Ready }
        onMain { app.closeReader() }
        tap(R.string.recover)
        until("recovered") { app.reader?.phase == ReaderModel.Phase.Ready && model.isDirty }
        assertEquals(AnnotKind.UNDERLINE, annotations(1).single().kind)
    }

    // ---- Other screens --------------------------------------------------------------------------

    private val PLAIN = setOf("reader", "contents", "changed", "annotate", "unsaved", "home", "settings", "pages", "word", "slides", "slides-edit", "table", "table-cell", "scan", "pictures")

    @OtherScreens @Test fun fitsASmallPhone() = walk("small", 720, 1280, 360, 1.15f)

    @OtherScreens @Test fun fitsAPhoneHeldSideways() = walk("low", 1480, 720, 320, 1f)

    @OtherScreens @Test fun fitsVeryLargeLetters() = walk("letters", 1080, 2340, 420, 2f)

    @OtherScreens @Test fun fitsATablet() = walk("tablet", 1920, 1200, 240, 1f)

    /** Scrolls the sheet or the list that is open until [id] can be seen. */
    private fun reach(id: Int, x: Int = device.displayWidth / 2): UiObject2 {
        repeat(8) {
            device.wait(Until.findObject(By.text(s(id))), 700)?.let { return settled(it) }
            device.swipe(x, device.displayHeight * 3 / 4, x, device.displayHeight * 2 / 5, 30)
        }
        return find(By.text(s(id)))
    }

    /**
     * All of the app on a screen of [width] × [height] with letters that are [letters] times as large. What goes wrong in one part
     * does not hide what is to be seen of the others: all of it is told at the end.
     */
    private fun walk(prefix: String, width: Int, height: Int, density: Int, letters: Float) {
        val wrong = ArrayList<String>()

        fun named(o: UiObject2, depth: Int = 0): Boolean =
            !o.contentDescription.isNullOrBlank() || !o.text.isNullOrBlank() || depth < 6 && o.children.any { named(it, depth + 1) }

        fun show(name: String) {
            shot("$prefix-$name")
            // What is partly behind something else has lost its name, so this is for screens on which nothing lies over another.
            if (prefix == "low" || name !in PLAIN) return
            for (o in device.findObjects(By.pkg(target.packageName).clazz("android.widget.Button"))) try {
                // The name may stand on what is around the button.
                if (!named(o) && o.parent?.let { named(it) } != true) wrong += "$name: nothing tells what the button at ${o.visibleBounds} does"
            } catch (_: StaleObjectException) {
                // It has just been replaced.
            }
        }

        fun part(name: String, block: () -> Unit) {
            runCatching(block).onFailure {
                wrong += "$name: $it"
                runCatching { shot("$prefix-$name-failed") }
            }
            onMain {
                if (app.word != null || app.slides != null) app.closeEditor(reopen = false)
                while (app.reader != null) app.closeReader()
                app.maker.endScan()
                app.maker.pictures.change(emptyList())
            }
            leave()
        }

        /** Its beginning and its end. */
        fun panel(name: String, isLong: Boolean = true) {
            show(name)
            if (isLong) {
                val x = device.displayWidth / 2
                device.swipe(x, device.displayHeight * 4 / 5, x, device.displayHeight / 4, 12)
                show("$name-end")
            }
            device.pressBack()
            Thread.sleep(700)
        }

        fun tool(id: Int) {
            tap(R.string.bar_tools)
            reach(id).click()
        }

        try {
            device.executeShellCommand("wm size ${width}x$height")
            device.executeShellCommand("wm density $density")
            device.executeShellCommand("settings put system font_scale $letters")
            Thread.sleep(3000)
            val place = runBlocking(Engine.dispatcher) {
                PdfSession.open(demoFile(), fonts = BundledFonts(target)).run { search(1, "bir neçə müstəqil", SearchOptions()).first().quads.first().bounds.also { close() } }
            }.let { PPoint(it.centerX, (it.y0 + it.y1) / 2) }

            part("reader") {
                open(demoFile(), "Avionika və uçuş idarəetmə sistemləri.pdf")
                show("reader")
                tap(R.string.bar_view)
                find(By.text(s(R.string.mode_contrast)))
                panel("view")
                tap(R.string.bar_tools)
                panel("tools")
                press(R.string.more)
                panel("menu", isLong = false)
                tap(R.string.bar_contents)
                show("contents")
                press(R.string.panel_thumbnails)
                find(By.text(s(R.string.panel_thumbnails)))
                show("thumbnails")
                if (onMain { model.viewport.width } == device.displayWidth) device.pressBack() else tap(R.string.bar_contents)
                Thread.sleep(700)
                goTo(1)
                onMain { model.letters.selectWord(1, place, 20f) {} }
                until("a word") { model.letters.selection != null }
                show("selection")
                onMain { model.letters.clearSelection() }
                note("Yadda saxla")
                show("changed")
                tap(R.string.bar_annotate)
                show("annotate")
                press(R.string.tool_ink)
                show("annotate-ink")
                onMain { model.marks.choose(Tool.VIEW) }
                press(R.string.back)
                find(By.text(s(R.string.discard)))
                show("unsaved")
                tap(R.string.discard)
                until("home") { app.screen == Screen.HOME }
                show("home")
                press(R.string.settings)
                panel("settings")
            }
            part("search") {
                open(demoFile())
                press(R.string.search)
                textField().text = "qüvvə"
                until("search results") { model.finder.search.hits.isNotEmpty() && !model.finder.search.running }
                show("search")
                // A phone held sideways has room for the page once the keyboard is gone.
                if (prefix != "low") assertTrue("what is found is out of sight", onMain { model.finder.isHitVisible })
                closeKeyboard()
                until("what is found in sight") { model.finder.isHitVisible }
                press(R.string.search_options)
                show("search-options")
            }
            part("text") {
                open(demoFile())
                goTo(1)
                tap(R.string.bar_edit_text)
                show("edit-choice")
                reach(R.string.edit_in_place).click()
                Thread.sleep(700)
                onMain { model.writing.editTextAt(1, place) }
                textField()
                show("edit")
                press(R.string.edit_look)
                show("edit-look")
                press(R.string.math_symbols)
                show("edit-signs")
                // At least a row of them.
                val signs = find(By.res("symbols")).visibleBounds
                assertTrue("the signs are out of sight: $signs", signs.height() >= 40 * density / 160)
                onMain { model.writing.cancelText() }
            }
            part("sheets") {
                open(demoFile())
                for ((name, id) in listOf("split" to R.string.split, "shrink" to R.string.shrink, "signature" to R.string.signature, "ocr" to R.string.tool_ocr)) {
                    tool(id)
                    Thread.sleep(700)
                    panel(name, isLong = false)
                }
                tool(R.string.tool_pages)
                find(By.desc(s(R.string.page_n, 1)))
                show("pages")
                press(R.string.back)
                press(R.string.more)
                reach(R.string.password, find(By.text(s(R.string.share))).visibleCenter.x).click()
                textField()
                show("password")
            }
            part("word") {
                open(demoFile("hesabat.docx"), "Hesabat.docx", DOCX_TYPE)
                tap(R.string.bar_edit_text)
                until("editor", SLOW) { app.word?.phase == WordModel.Phase.Ready }
                until("pages", SLOW) { app.word!!.pages > 0 }
                show("word")
                val view = onMain { app.word!!.page.let { v -> IntArray(2).also(v::getLocationOnScreen) + v.width + v.height } }
                device.click(view[0] + view[2] / 2, view[1] + view[3] / 3)
                until("caret") { app.word!!.page.hasFocus() }
                Thread.sleep(2000)
                show("word-keyboard")
            }
            part("slides") {
                open(demoFile("teqdimat.pptx"), "Slaydlar.pptx", SLIDES_TYPES.getValue("pptx"))
                show("slides")
                tap(R.string.bar_edit_text)
                reach(R.string.edit_slides).click()
                until("slides", SLOW) { app.slides?.phase == SlidesModel.Phase.Ready && app.slides!!.texts > 0 }
                show("slides-edit")
                onMain { app.slides!!.next(1) }
                until("a text") { app.slides!!.chosen != null }
                textField()
                show("slides-writing")
            }
            part("table") {
                openTable(demoFile("cedvel.xlsx"), "Balıqlar.xlsx", XlsxBook.TYPES["xlsx"]!!)
                show("table")
                onMain { grid.choose(2, 1) }
                show("table-cell")
                onMain { grid.choice = Choice(4, 0, 11, 2) }
                find(By.text(s(R.string.table_sum)))
                show("table-range")
                press(R.string.search)
                textField()
                show("table-search")
            }
            part("chart") {
                openTable(demoFile("diaqram.xlsx"), "Təsərrüfat.xlsx", XlsxBook.TYPES["xlsx"]!!)
                show("chart-sheet")
                open { it.chart?.label == "Satış, kq" }
                find(By.res("chart"))
                show("chart")
            }
            part("scan") {
                start(Intent(Intent.ACTION_MAIN))
                onMain {
                    app.maker.endScan()
                    app.screen = Screen.SCAN
                    app.maker.scan.bring(listOf("Birinci", "İkinci").map { t -> { to -> to.writeBytes(Images.encode(sheet(t))) } })
                }
                until("two pages", SLOW) { app.maker.scan.pages.size == 2 && app.maker.scan.pending == 0 }
                until("ready pages", SLOW * 2) { app.maker.scan.pages.all(app.maker.scan::isReady) }
                // Started without a page, the screen shows the camera, or asks for it.
                if (device.hasObject(By.res("scan-camera"))) {
                    show("camera")
                    device.pressBack()
                }
                find(By.res("scan-pages"))
                show("scan")
            }
            part("pictures") {
                val folder = File(target.cacheDir, "share").apply { mkdirs() }
                val pictures = (1..3).map { n -> File(folder, "Şəkil $n.jpg").apply { writeBytes(Images.encode(sheet("Şəkil $n"))) } }
                start(Intent(Intent.ACTION_MAIN))
                onMain { app.maker.addPictures(pictures.map(app.files::shareUri)) }
                until("pictures", SLOW) { app.maker.pictures.items.size == 3 && app.maker.pictures.items.all { it.size > 0 } }
                show("pictures")
                pictures.forEach { it.delete() }
            }
        } finally {
            device.executeShellCommand("wm size reset")
            device.executeShellCommand("wm density reset")
            device.executeShellCommand("settings put system font_scale 1.0")
            Thread.sleep(2000)
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    private companion object {
        const val TIMEOUT = 20_000L
        /** Laying out a Word document takes long on an emulator without a graphics card. */
        const val SLOW = 120_000L

        /** The text of the Word document in the editor. */
        const val WORDS = "fdp.touch.editor.state.doc.textBetween(0, fdp.touch.editor.state.doc.content.size, '¶').toLowerCase()"
    }
}
