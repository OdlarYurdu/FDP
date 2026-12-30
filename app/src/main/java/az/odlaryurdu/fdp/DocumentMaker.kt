package az.odlaryurdu.fdp

import android.app.ActivityManager
import android.app.Application
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.net.toUri
import az.odlaryurdu.fdp.data.LibraryEntry
import az.odlaryurdu.fdp.data.NoSpace
import az.odlaryurdu.fdp.engine.Encryption
import az.odlaryurdu.fdp.engine.OcrWord
import az.odlaryurdu.fdp.engine.PageEditor
import az.odlaryurdu.fdp.engine.PasswordRequiredException
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.engine.Picture
import az.odlaryurdu.fdp.engine.PictureLayout
import az.odlaryurdu.fdp.engine.PicturePdf
import az.odlaryurdu.fdp.reader.Engine
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.reader.Message
import az.odlaryurdu.fdp.reader.PickedPicture
import az.odlaryurdu.fdp.reader.PictureList
import az.odlaryurdu.fdp.reader.ScanSession
import az.odlaryurdu.fdp.reader.ScannedPage
import az.odlaryurdu.fdp.reader.workAhead
import az.odlaryurdu.fdp.scan.onPage
import az.odlaryurdu.fdp.word.WordFile
import az.odlaryurdu.fdp.word.WordPasswordException
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A document that is being made of many pictures. */
class Making(val total: Int, val cancel: () -> Unit) {
    var done by mutableIntStateOf(0)
}

/** Makes new documents: empty ones, and those of pictures, scanned pages and other documents. */
class DocumentMaker(private val app: AppModel, private val writer: CoroutineDispatcher) {
    private val folder = app.getApplication<Application>().filesDir

    // ---- Empty documents ----------------------------------------------------------------------

    fun createWord(title: String) {
        if (app.opening) return
        app.scope.launch {
            val work = app.files.newWorkFile(title)
            withContext(Dispatchers.IO) { WordFile.createBlank(work) }
            app.editWord(null, title, work, unsaved = false)
        }
    }

    /** Creates a document in the app's own folder and opens it. */
    private fun create(title: String, done: () -> Unit = {}, build: (File) -> Unit) {
        if (app.opening) return
        app.opening = true
        app.scope.launch {
            try {
                val file = withContext(Dispatchers.IO) { app.files.newOwnFile(title) }
                withContext(Engine.dispatcher) { build(file) }
                val work = app.files.newWorkFile(file.name)
                withContext(Dispatchers.IO) { file.copyTo(work) }
                // In the list from now on: closing it before it is on the screen must not take it for a leftover.
                app.library.update(file.toUri().toString(), file.name)
                app.show(file.toUri(), file.name, work, unsaved = false)
                done()
            } catch (e: Exception) {
                app.messages.trySend(Message.of(e))
            } finally {
                app.opening = false
            }
        }
    }

    fun createBlank(title: String) = create(title) { PageEditor.createBlank(it) }

    // ---- Pictures -----------------------------------------------------------------------------

    /** Not null while a document is being made of pictures. */
    var making by mutableStateOf<Making?>(null)
        private set

    /**
     * Creates a document with one of [items] on every page and opens it. One picture after the other goes into the file,
     * so there may be any number of them.
     * @param picture null when it cannot be read; the others are still wanted then
     * @param expected how many bytes it will have, as far as one can know
     * @param finish what is left to do with the file when all pages are there; it gets the item of every page
     */
    private fun <T> make(
        title: String, items: List<T>, layout: PictureLayout, atOnce: Int, turns: (T) -> Int, expected: Long, done: () -> Unit,
        finish: suspend (File, List<T>) -> Unit = { _, _ -> }, picture: suspend (T) -> Picture?,
    ) {
        if (app.opening || making != null || items.isEmpty()) return
        val job = Job(app.scope.coroutineContext[Job])
        val state = Making(items.size, job::cancel)
        making = state
        app.scope.launch(job) {
            var file: File? = null
            var work: File? = null
            var made = false
            try {
                // It is written twice: the document and the copy that is worked on.
                if (expected * 2 > app.files.freeSpace()) throw NoSpace()
                val own = withContext(Dispatchers.IO) { app.files.newOwnFile(title) }
                file = own
                val placed = ArrayList<T>()
                withContext(Dispatchers.IO) {
                    PicturePdf(own.outputStream(), layout).use { pdf ->
                        workAhead(items, atOnce, picture) { item, p ->
                            if (p != null) {
                                pdf.add(p, turns(item))
                                placed += item
                            }
                            state.done++
                        }
                        if (placed.isEmpty()) throw IOException(app.getApplication<Application>().getString(R.string.msg_bad_image))
                        pdf.finish()
                    }
                    finish(own, placed)
                    work = app.files.newWorkFile(own.name).also { own.copyTo(it) }
                }
                made = true
                // In the list from now on: closing it before it is on the screen must not take it for a leftover.
                app.library.update(own.toUri().toString(), own.name)
                // Something else may have been opened from another app meanwhile.
                if (app.opening || app.editor != null) work?.delete() else app.show(own.toUri(), own.name, checkNotNull(work), unsaved = false)
                done()
                if (placed.size < items.size) app.messages.trySend(Message(R.string.msg_pictures_left_out, items.size - placed.size))
            } catch (e: IOException) {
                val full = e is NoSpace || app.files.freeSpace() < 16L * 1024 * 1024
                app.messages.trySend(if (full) Message(R.string.msg_no_space) else Message.of(e))
            } finally {
                making = null
                // Half a document is of no use to anyone and could not be found either.
                if (!made) {
                    file?.delete()
                    work?.delete()
                }
                job.cancel()
            }
        }
    }

    /** Joins documents to a new one, in this order. Those of Word and slides become pages first. */
    fun merge(parts: List<LibraryEntry>, title: String) {
        if (app.opening || making != null || parts.isEmpty()) return
        val job = Job(app.scope.coroutineContext[Job])
        val state = Making(parts.size, job::cancel)
        making = state
        app.scope.launch(job) {
            val used = ArrayList<File>()
            var own: File? = null
            var whole: PdfSession? = null
            try {
                for (part in parts) {
                    try {
                        val file = app.converter.pagesOf(part, used)
                        withContext(Engine.dispatcher) { whole?.let { it.pages.insertDocument(it.pageCount, file) } ?: run { whole = PdfSession.open(file, null, app.fonts) } }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        // Which of them is the useful part of what can be told.
                        if (e is PasswordRequiredException || e is WordPasswordException) app.messages.trySend(Message(R.string.msg_merge_locked, part.title))
                        else app.messages.trySend(Message(R.string.msg_merge_failed, part.title))
                        return@launch
                    }
                    state.done++
                }
                val file = withContext(Dispatchers.IO) { app.files.newOwnFile(title) }
                own = file
                withContext(Engine.dispatcher) { whole!!.saver.save(file, Encryption.Remove) }
                val work = app.files.newWorkFile(file.name)
                withContext(Dispatchers.IO) { file.copyTo(work) }
                app.library.update(file.toUri().toString(), file.name)
                own = null
                if (app.opening || app.editor != null) work.delete() else app.show(file.toUri(), file.name, work, unsaved = false)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                app.messages.trySend(Message.of(e))
            } finally {
                making = null
                withContext(NonCancellable + Engine.dispatcher) { whole?.close() }
                used.forEach(File::delete)
                own?.delete()
                job.cancel()
            }
        }
    }

    val pictures = PictureList(File(folder, "pictures.json")) { work ->
        app.scope.launch(writer + NonCancellable) { work() }
    }

    /** Shows the list of pictures with [uris] added to it, when the work on what is open is done. */
    fun addPictures(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val busy = { making != null || app.opening || app.isBusy() }
        if (busy()) {
            app.messages.trySend(Message(R.string.msg_opens_later))
            app.scope.launch {
                snapshotFlow(busy).first { !it }
                addPictures(uris)
            }
            return
        }
        if (app.editor?.isDirty == true || app.readers.any { it.isDirty }) {
            app.messages.trySend(Message(R.string.msg_save_first))
            return
        }
        app.closeEditor(reopen = false)
        app.speech.stop()
        app.readers.toList().forEach { app.end(it) }
        val new = pictures.add(uris)
        app.screen = Screen.PICTURES
        app.scope.launch {
            // For hundreds of pictures this takes a while, so what is known already is shown.
            for (some in new.chunked(50)) pictures.learn(withContext(Dispatchers.IO) { some.associate { it.id to app.files.describe(it) } })
        }
    }

    /** How large the document will be, judged by a few of its pictures. Null when nothing is known. */
    suspend fun expectedSize(items: List<PickedPicture>, quality: Images.Quality): Long? = withContext(Dispatchers.Default) {
        val known = items.filter { it.size > 0 }
        if (known.isEmpty()) return@withContext null
        val step = maxOf(1, known.size / 6)
        var before = 0L
        var after = 0L
        for (p in known.filterIndexed { i, _ -> i % step == 0 }.take(6)) {
            ensureActive()
            // The same picture is looked at again and again while others are added.
            val size = seen.getOrPut(p.uri to quality) { runCatching { Images.forPage(app.files.readBytes(p.uri), quality).data.size.toLong() }.getOrDefault(0) }
            if (size == 0L) continue
            before += p.size
            after += size
        }
        if (before == 0L) null else (items.sumOf { p -> p.size.takeIf { it > 0 } ?: (known.sumOf { it.size } / known.size) } * (after.toDouble() / before)).toLong()
    }

    private val seen = ConcurrentHashMap<Pair<Uri, Images.Quality>, Long>()

    fun createFromPictures(title: String, expected: Long?) {
        val quality = app.settings.pictureQuality
        make(title, pictures.items, app.settings.pictureLayout, atOnce(), PickedPicture::turns, expected ?: 0, { pictures.change(emptyList()) }) { p ->
            val read = { q: Images.Quality -> runCatching { Images.forPage(app.files.readBytes(p.uri), q) } }
            // A giant picture is better smaller than not at all.
            read(quality).recoverCatching { if (it is OutOfMemoryError) read(Images.Quality.SMALL).getOrThrow() else throw it }.getOrNull()
        }
    }

    /** How many large pictures can be worked on at the same time. */
    private fun atOnce(): Int {
        val memory = ActivityManager.MemoryInfo().also { app.getApplication<Application>().getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return if (memory.lowMemory) 1 else (memory.availMem / (300L * 1024 * 1024)).toInt().coerceIn(1, minOf(4, Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1))
    }

    // ---- Scanning -----------------------------------------------------------------------------

    val scan = ScanSession(File(folder, "scan"), app.ocr.scanner, app.scope, { app.settings.scanFilter }) { e ->
        app.messages.trySend(if (e == null || e is ImageDecoder.DecodeException) Message(R.string.msg_bad_image) else Message.of(e, R.string.msg_bad_image))
    }

    /** Turns the scanned pages into a document in which one can search. They are given up only once it exists. */
    fun createFromScan(title: String) {
        // Several pages are finished at the same time.
        val words = ConcurrentHashMap<ScannedPage, List<OcrWord>>()
        val widths = ConcurrentHashMap<ScannedPage, Int>()
        val all = scan.pages.toList()
        var placed = emptyList<ScannedPage>()
        val done: () -> Unit = {
            // A page that had to be left out stays, to be looked at or taken again.
            if (placed.size == all.size) endScan() else {
                scan.removeAll(placed)
                app.scope.launch { app.ocr.rest() }
            }
        }
        make(title, all, PictureLayout.PICTURE, 1, { 0 }, 0, done, finish = { file, pages ->
            placed = pages
            if (words.values.any { it.isNotEmpty() }) withContext(Engine.dispatcher) {
                val part = app.files.newWorkFile("x.pdf")
                try {
                    PdfSession.open(file, null, app.fonts).use { pdf ->
                        val sizes = pdf.pageSizes()
                        pdf.pages.addTextLayer(pages.withIndex().associate { (i, p) -> i to words.getValue(p).onPage(widths.getValue(p), sizes[i].width) })
                        pdf.saver.save(part)
                    }
                    part.copyTo(file, overwrite = true)
                } finally {
                    part.delete()
                }
            }
        }) { page ->
            scan.finished(page)?.let {
                words[page] = it.words
                widths[page] = it.picture.width
                it.picture
            }
        }
    }

    /** Gives up the scanned pages, and the memory of the models with them. */
    fun endScan() {
        scan.clear()
        app.scope.launch { app.ocr.rest() }
    }
}
