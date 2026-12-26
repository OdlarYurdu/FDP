package az.odlaryurdu.fdp.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import az.odlaryurdu.fdp.engine.OcrWord
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.engine.Picture
import az.odlaryurdu.fdp.scan.Filter
import az.odlaryurdu.fdp.scan.Flaw
import az.odlaryurdu.fdp.scan.Flattener
import az.odlaryurdu.fdp.scan.Scanner
import az.odlaryurdu.fdp.scan.Steady
import az.odlaryurdu.fdp.scan.shrunk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * A photographed page before it goes into the document.
 * @property file the photo itself
 * @property corners of the sheet in it as fractions, or null when the photo is the page
 * @property turns quarters clockwise
 * @property flatten whether a bent page is to be made flat
 * @property flaw why the photo should better be taken again
 */
data class ScannedPage(
    val file: File, val corners: List<PPoint>?, val filter: Filter, val turns: Int = 0, val flatten: Boolean = true, val flaw: Flaw? = null,
) {
    /** Tells the finished page from what it was before a change. */
    internal val key get() = "${file.nameWithoutExtension}-${"$corners $filter $turns $flatten".hashCode().toUInt().toString(16)}"
}

/** A page as it goes into the document, with the words that can be found on it. */
class FinishedPage(val picture: Picture, val words: List<OcrWord>)

/**
 * Pages photographed so far. Each is made ready while the next ones are being photographed. All of it is kept on disk,
 * so that nothing is lost when the system ends the app.
 */
class ScanSession(private val folder: File, private val scanner: Scanner, private val scope: CoroutineScope, private val filter: () -> Filter, private val onBad: (Throwable?) -> Unit) {
    private val index = File(folder, "pages.json")
    private val list = mutableStateListOf<ScannedPage>()
    val pages: List<ScannedPage> get() = list

    /** Photos whose page has not been found yet. */
    var pending by mutableIntStateOf(0)
        private set

    /** What the camera has seen. Kept here, or it would photograph the same page again when the phone is turned. */
    val steady = Steady()

    /** Which hints the user has closed: once is enough until the app starts again. */
    val closedTips = HashSet<Flaw>()

    /** The photo of the camera that has been looked at last. */
    var checked by mutableStateOf<ScannedPage?>(null)
        private set

    /** Which pages are ready, by their [ScannedPage.key]; false for those that failed. */
    private val ready = mutableStateMapOf<String, Boolean>()

    /** The page that the next photo is to replace. */
    var retaking: ScannedPage? = null

    /** The page that is looked at comes first. */
    var watched: ScannedPage? = null

    /** The work needs much memory, so only one thing is done at a time. */
    private val lane = Mutex()
    /** The pictures that are being made into pages, so that giving up the scan can stop that. */
    private var adding = SupervisorJob(scope.coroutineContext[Job])
    /** What has been added last. What comes after it waits, or the pages would mix. */
    private var last: Job? = null
    private var worker: Job? = null
    /** The time in the name of the last photo. */
    private var latest = 0L
    private val copying = Dispatchers.IO.limitedParallelism(1)
    private val shapes = object : LinkedHashMap<String, Flattener.Shape?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Flattener.Shape?>) = size > 60
    }

    private val texts = object : LinkedHashMap<String, List<OcrWord>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, List<OcrWord>>) = size > 60
    }

    init {
        folder.mkdirs()
        runCatching {
            val saved = JSONObject(index.readText()).getJSONArray("pages")
            for (i in 0 until saved.length()) read(saved.getJSONObject(i))?.let(list::add)
        }.onFailure {
            // Without the list the photos are still there. The time tells their order.
            list.clear()
            folder.listFiles()?.filter { PAGE.matches(it.name) }?.sortedBy { it.lastModified() }?.forEach { list += ScannedPage(it, null, Filter.ORIGINAL) }
            // From now on there is a list. Without it a photo that is being worked on when the app ends would become two pages.
            save()
        }
        list.forEach { if (result(it).exists()) ready[it.key] = true }
        tidy(atStart = true)
        // Photos taken just before the end of the last run.
        photos().forEach(::take)
        work()
    }

    fun isReady(page: ScannedPage) = page.key in ready

    val isInterrupted get() = pending > 0

    // ---- New pages ----------------------------------------------------------------------------

    /** Where the camera may put a photo. The names keep the order: no two have the same time. */
    fun newPhoto(): File {
        latest = maxOf(System.currentTimeMillis(), latest + 1)
        return File(folder, "photo-$latest-${UUID.randomUUID()}.part")
    }

    private fun whole(photo: File) = File(folder, photo.name.removeSuffix(".part") + ".photo")

    /** The photo is there, now it becomes a page. */
    fun taken(photo: File, instead: ScannedPage?) {
        val done = whole(photo)
        if (photo.renameTo(done)) take(done, instead) else onBad(null)
    }

    /**
     * Makes pages of pictures from elsewhere, in this order and after what is there already.
     * @param pictures each writes one of them into a file. All of that is done at once: the next run of the app may not read them any more.
     */
    fun bring(pictures: List<(File) -> Unit>) = pictures.forEach { copy ->
        val part = newPhoto()
        val photo = whole(part)
        val copied = scope.async(adding + copying) {
            try {
                copy(part)
                ensureActive()
                if (!part.renameTo(photo)) throw IOException("Cannot keep ${photo.name}")
            } finally {
                part.delete()
            }
        }
        take(photo, arrival = copied)
    }

    private fun photos() = folder.listFiles()?.filter { it.name.endsWith(".photo") }?.sortedBy { it.name }.orEmpty()

    /** Which page the next photo replaces. Asked once, at the start: later it may be another one. */
    fun takeRetaking() = retaking.also { retaking = null }

    /**
     * Makes a page of a photo. Until that page is kept the photo stays, so that the next run can go on with it.
     * @param instead the page whose place it takes; else it comes after what is there already
     * @param arrival waits until the photo is there; null for one of the camera, which is there and gets [checked]
     */
    private fun take(photo: File, instead: ScannedPage? = null, arrival: Deferred<Unit>? = null) {
        pending++
        val before = last
        val job = scope.launch(adding) {
            // A page taken again has its place already.
            if (instead == null) before?.join()
            val made = withContext(Dispatchers.Default) {
                runCatching {
                    arrival?.await()
                    lane.withLock { prepare(photo.readBytes()) }
                }
            }
            pending--
            val page = made.getOrNull()
            if (page == null) {
                // What is no picture will not be one at the next start either.
                if (made.exceptionOrNull() is ImageDecoder.DecodeException) photo.delete()
                onBad(made.exceptionOrNull())
                return@launch
            }
            // Taken again, a page keeps its place, even if its look has been changed meanwhile.
            val at = list.indexOfFirst { it.file == instead?.file }
            if (at >= 0) list[at] = page else list += page
            if (save()) photo.delete()
            if (arrival == null) checked = page
            work()
        }
        if (instead == null) last = job
    }

    /** Finds the paper and decides whether cleaning up would help. Slow. */
    private fun prepare(bytes: ByteArray): ScannedPage {
        // What shows through would become black.
        val bitmap = Images.onWhite(Images.decode(bytes, PHOTO))
        val file = File(folder, "page-${UUID.randomUUID()}.jpg")
        try {
            file.writeBytes(Images.encode(bitmap, quality = 93))
        } catch (e: IOException) {
            file.delete()
            throw e
        }
        val photo = Images.pixels(bitmap)
        bitmap.recycle()
        val small = photo.shrunk(1000)
        val corners = scanner.finder.find(small)
        // A photo that is no document stays exactly as it was taken.
        val isDocument = corners != null || ScanMath.looksLikeDocument(small)
        if (!isDocument) return ScannedPage(file, null, Filter.ORIGINAL, flatten = false, flaw = Flaw.of(small, null, isDocument = false, blurred = false))
        val page = ScannedPage(file, corners, filter())
        val flat = scanner.flat(photo, corners, shape(page, photo), 0, Scanner.SIDE)
        return page.copy(turns = scanner.turnsToUpright(flat), flaw = Flaw.of(small, corners, isDocument = true, blurred = scanner.isBlurred(flat)))
    }

    private fun shape(page: ScannedPage, photo: Pixels): Flattener.Shape? {
        val key = "${page.file.name} ${page.corners} ${page.flatten}"
        synchronized(shapes) { if (key in shapes) return shapes[key] }
        return scanner.shape(photo, page.corners, page.flatten).also { synchronized(shapes) { shapes[key] = it } }
    }

    // ---- Making pages ready -------------------------------------------------------------------

    /** Goes on until all pages are ready. Only called on the main thread, as everything that changes the list. */
    private fun work() {
        if (worker?.isActive == true) return
        worker = scope.launch {
            while (true) {
                val page = watched?.takeIf { it in list && it.key !in ready } ?: list.firstOrNull { it.key !in ready } ?: break
                finished(page)
            }
        }
    }

    private class Obsolete : Exception()

    private fun result(page: ScannedPage) = File(folder, page.key + ".page")
    private fun preview(page: ScannedPage) = File(folder, page.key + ".jpg")

    /** The page as it goes into the document; null when that is not possible. */
    suspend fun finished(page: ScannedPage): FinishedPage? = withContext(Dispatchers.Default) {
        if (ready[page.key] == true) runCatching { load(result(page)) }.getOrNull()?.let { return@withContext it }
        lane.withLock {
            // Perhaps it has been made while this was waiting.
            if (ready[page.key] == true) runCatching { load(result(page)) }.getOrNull()?.let { return@withLock it }
            val goOn = {
                ensureActive()
                if (page !in list) throw Obsolete()
            }
            val made = try {
                make(page, page.filter, goOn)
            } catch (_: Obsolete) {
                return@withLock null
            } catch (e: Exception) {
                ensureActive()
                null
            } catch (_: OutOfMemoryError) {
                null
            } ?: runCatching { make(page.copy(flatten = false), Filter.ORIGINAL, goOn, SMALL) }.getOrNull()
            ensureActive()
            ready[page.key] = made != null
            made
        }
    }

    private fun make(page: ScannedPage, filter: Filter, goOn: () -> Unit, side: Int = Scanner.SIDE): FinishedPage {
        val photo = Images.pixels(Images.decode(page.file.readBytes(), if (side < Scanner.SIDE) side else PHOTO))
        goOn()
        val flat = scanner.flat(photo, page.corners, shape(page, photo), page.turns, if (filter == Filter.ORIGINAL && page.corners == null) minOf(side * 2, PHOTO) else side, enlarge = filter != Filter.ORIGINAL)
        goOn()
        // Another look does not change what is written there.
        val place = "${page.file.name} ${page.corners} ${page.flatten} ${page.turns} ${flat.w} ${flat.h}"
        val words = synchronized(texts) { texts[place] } ?: scanner.text.read(flat, goOn).also { synchronized(texts) { texts[place] = it } }
        val made = scanner.finish(flat, filter, words, goOn)
        val grey = made.grey
        val shown = made.pixels ?: Pixels(made.w, made.h, IntArray(made.w * made.h) { (0xff shl 24) or ((checkNotNull(grey)[it].toInt() and 0xff) * 0x010101) })
        val finished = FinishedPage(if (grey != null) Picture.ofGrey(grey, made.w, made.h) else Images.jpeg(Images.bitmap(shown), 90), made.words)
        goOn()
        preview(page).writeBytes(Images.encode(Images.bitmap(shown.shrunk(PREVIEW)), 88))
        val part = File(folder, page.key + ".tmp")
        store(finished, part)
        part.renameTo(result(page))
        return finished
    }

    private fun store(p: FinishedPage, file: File) = DataOutputStream(file.outputStream().buffered()).use { out ->
        with(p.picture) { listOf(width, height, channels, bits, if (isJpeg) 1 else 0, data.size).forEach(out::writeInt) }
        out.write(p.picture.data)
        out.writeInt(p.words.size)
        p.words.forEach { w ->
            out.writeUTF(w.text)
            with(w.rect) { listOf(x0, y0, x1, y1).forEach(out::writeFloat) }
        }
    }

    private fun load(file: File) = DataInputStream(file.inputStream().buffered()).use { input ->
        val (w, h, channels, bits, jpeg) = List(5) { input.readInt() }
        val data = ByteArray(input.readInt()).also(input::readFully)
        FinishedPage(Picture(w, h, channels, bits, jpeg == 1, data), List(input.readInt()) { OcrWord(input.readUTF(), PRect(input.readFloat(), input.readFloat(), input.readFloat(), input.readFloat())) })
    }

    /** What to show of a page: how it will be, or, as long as that is not known, the page in the photo. */
    fun picture(page: ScannedPage, side: Int): Bitmap {
        if (ready[page.key] == true) {
            val options = BitmapFactory.Options().apply { if (side <= PREVIEW / 4) inSampleSize = 4 }
            BitmapFactory.decodeFile(preview(page).path, options)?.let { return it }
        }
        val photo = Images.pixels(Images.decode(page.file.readBytes(), side))
        return Images.bitmap(scanner.rough(photo, page.corners, page.turns, side))
    }

    // ---- The list -----------------------------------------------------------------------------

    private fun read(o: JSONObject): ScannedPage? {
        val file = File(folder, o.getString("file")).takeIf { it.exists() } ?: return null
        val corners = o.optJSONArray("corners")?.let { c -> List(4) { PPoint(c.getDouble(it * 2).toFloat(), c.getDouble(it * 2 + 1).toFloat()) } }?.takeIf { it != Images.WHOLE }
        val filter = Filter.entries.firstOrNull { it.name == o.getString("filter") } ?: Filter.ORIGINAL
        return ScannedPage(file, corners, filter, o.getInt("turns"), o.optBoolean("flatten", true), Flaw.entries.firstOrNull { it.name == o.optString("flaw") })
    }

    /** False when the list could not be written. */
    private fun save(): Boolean {
        val pages = JSONArray()
        for (p in list) {
            val corners = p.corners?.let { c -> JSONArray().apply { c.forEach { put(it.x.toDouble()).put(it.y.toDouble()) } } }
            pages.put(JSONObject().put("file", p.file.name).put("corners", corners).put("filter", p.filter.name).put("turns", p.turns).put("flatten", p.flatten).put("flaw", p.flaw?.name))
        }
        val part = File(folder, "pages.part")
        val written = runCatching {
            part.writeText(JSONObject().put("pages", pages).toString())
            part.renameTo(index)
        }.getOrDefault(false)
        tidy()
        // What is not there any more has to be made again if it comes back.
        val keys = list.mapTo(HashSet()) { it.key }
        ready.keys.filter { it !in keys }.forEach(ready::remove)
        return written
    }

    /** Deletes what belongs to no page any more. */
    private fun tidy(atStart: Boolean = false) {
        val known = list.flatMapTo(HashSet()) { listOf(it.file.name, result(it).name, preview(it).name, it.key + ".tmp") } + index.name
        folder.listFiles()?.filter { f ->
            // A photo may be on its way from the camera, and the page of another be just being made.
            f.name !in known && !f.name.endsWith(".photo") && (atStart || !f.name.endsWith(".part") && (pending == 0 || !f.name.startsWith("page-") || f.name.endsWith(".page")))
        }?.forEach { it.delete() }
    }

    fun add(page: ScannedPage) {
        list += page
        save()
        work()
    }

    fun replace(at: Int, page: ScannedPage) {
        list[at] = page
        save()
        work()
    }

    /** All pages are to look alike. */
    fun filterAll(filter: Filter) {
        for (i in list.indices) list[i] = list[i].copy(filter = filter)
        save()
        work()
    }

    fun move(from: Int, to: Int) {
        list.add(to, list.removeAt(from))
        save()
    }

    fun remove(at: Int) = removeAll(listOf(list[at]))

    fun removeAll(gone: List<ScannedPage>) {
        val files = gone.mapTo(HashSet()) { it.file }
        list.removeAll { it.file in files }
        // If the last one is among them, the camera may take it again.
        synchronized(steady) { steady.forget() }
        save()
    }

    fun clear() {
        adding.cancel()
        adding = SupervisorJob(scope.coroutineContext[Job])
        pending = 0
        retaking = null
        checked = null
        synchronized(steady) { steady.forget() }
        // Otherwise they would become pages again at the next start.
        photos().forEach { it.delete() }
        list.clear()
        ready.clear()
        synchronized(shapes) { shapes.clear() }
        synchronized(texts) { texts.clear() }
        save()
    }

    private companion object {
        /** A photo that belongs to a page, and not what was made of it. */
        val PAGE = Regex("page-[0-9a-f-]{36}\\.jpg")
        /** Longer side of the photos that are kept: as much as a page can use. */
        const val PHOTO = 3600
        const val PREVIEW = 1400
        const val SMALL = 1600
    }
}
