package az.odlaryurdu.fdp.reader

import android.net.Uri
import androidx.compose.runtime.Stable
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.OcrWord
import az.odlaryurdu.fdp.engine.PasswordRequiredException
import az.odlaryurdu.fdp.engine.PicturePdf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext

/** Turns, moves, adds and deletes the pages of a document, and makes scanned ones readable. */
@Stable
class Pages(private val doc: ReaderModel) {
    fun rotate(which: Collection<Int>, degrees: Int) = doc.edit { pages.rotate(which, degrees) }
    fun delete(which: Collection<Int>) = doc.edit { pages.delete(which) }
    fun move(from: Int, to: Int) = doc.edit { pages.move(from, to) }
    fun insertBlank(at: Int) = doc.edit { pages.insertBlank(at) }
    fun duplicate(page: Int) = doc.edit { pages.duplicate(page) }

    fun insertImages(at: Int, sources: List<Uri>) = doc.longTask(R.string.busy_adding) {
        val file = doc.files.newWorkFile("insert.pdf")
        try {
            doc.readKeys()
            var missing = 0
            withContext(Dispatchers.IO) {
                PicturePdf(file.outputStream()).use { pdf ->
                    workAhead(sources, 2, { runCatching { Images.forPage(doc.files.readBytes(it), Images.Quality.MEDIUM) }.getOrNull() }) { _, p -> if (p == null) missing++ else pdf.add(p) }
                    if (missing < sources.size) pdf.finish()
                }
            }
            if (missing < sources.size) {
                doc.engine { pages.insertDocument(at, file) }
                doc.structureChanged()
                doc.refreshState()
            }
            if (missing > 0) doc.say(R.string.msg_pictures_left_out, missing)
        } finally {
            file.delete()
        }
    }

    /** Puts the pages of another PDF in front of page [at]. */
    fun insertDocument(at: Int, source: Uri, sourcePassword: String? = null, onPassword: () -> Unit) = doc.longTask(R.string.busy_adding) {
        val file = doc.files.newWorkFile("insert.pdf")
        try {
            doc.readKeys()
            withContext(Dispatchers.IO) { doc.files.copy(source, file) }
            val n = doc.engine { pages.insertDocument(at, file, sourcePassword) }
            doc.structureChanged()
            doc.refreshState()
            doc.say(R.string.msg_pages_added, n ?: 0)
        } catch (_: PasswordRequiredException) {
            onPassword()
        } finally {
            file.delete()
        }
    }

    /** Adds other PDFs at the end, one after the other. */
    fun append(sources: List<Uri>) = doc.longTask(R.string.busy_adding) {
        doc.readKeys()
        var added = 0
        val locked = ArrayList<String>()
        val bad = ArrayList<String>()
        val from = doc.engine { position } ?: 0
        for (source in sources) {
            val file = doc.files.newWorkFile("insert.pdf")
            try {
                withContext(Dispatchers.IO) { doc.files.copy(source, file) }
                added += doc.engine { pages.insertDocument(this.pageCount, file) } ?: 0
            } catch (_: PasswordRequiredException) {
                locked += withContext(Dispatchers.IO) { doc.files.displayName(source) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                bad += withContext(Dispatchers.IO) { doc.files.displayName(source) }
            } finally {
                file.delete()
            }
        }
        if (added > 0) {
            doc.engine { joinSince(from) }
            doc.structureChanged()
            doc.refreshState()
        }
        if (added > 0) doc.say(R.string.msg_pages_added, added)
        if (locked.isNotEmpty()) doc.say(R.string.msg_merge_locked, locked.joinToString())
        if (bad.isNotEmpty()) doc.say(R.string.msg_merge_failed, bad.joinToString())
    }

    fun recognizeText(ocr: Ocr, which: List<Int>) = doc.longTask(R.string.busy_ocr, cancellable = true) {
        val todo = which.filter { doc.engine { hasText(it) } == false }
        if (todo.isEmpty()) return@longTask doc.say(R.string.msg_already_text)
        var words = 0
        val layers = LinkedHashMap<Int, List<OcrWord>>()
        try {
            todo.forEachIndexed { i, page ->
                val size = doc.pageSizes[page]
                val scale = minOf(300f / 72f, 4000f / maxOf(size.width, size.height))
                val image = doc.engine { PageRenderer.draw(this, page, size, scale) } ?: return@forEachIndexed
                layers[page] = try {
                    ocr.read(image, scale)
                } finally {
                    image.recycle()
                }
                words += layers.getValue(page).size
                doc.progress((i + 1f) / todo.size)
            }
        } finally {
            // Whatever has been read before a cancel is kept.
            withContext(NonCancellable) {
                ocr.rest()
                if (words > 0) {
                    doc.engine { pages.addTextLayer(layers) }
                    doc.structureChanged()
                    doc.refreshState()
                }
            }
        }
        doc.say(R.string.msg_ocr_done, words)
    }
}
