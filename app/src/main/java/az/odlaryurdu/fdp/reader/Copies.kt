package az.odlaryurdu.fdp.reader

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.DocumentSaver
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.engine.Shrink
import az.odlaryurdu.fdp.engine.Shrinker
import az.odlaryurdu.fdp.engine.WordExport
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Makes other documents out of this one, which stays as it is: parts of it, smaller ones, and ones of other kinds. */
@Stable
class Copies(private val doc: ReaderModel) {
    /** Documents that were made of this one and are in the list now. [before] and [after] are bytes, when it is about them. */
    class Made(val files: List<File>, val before: Long = 0, val after: Long = 0)

    var made by mutableStateOf<Made?>(null)

    /** Runs [work], which makes new documents and tells each. They go into the list only when all are there. */
    private fun making(@StringRes label: Int, work: suspend (whole: File, tell: (File) -> Unit) -> Made?) = doc.longTask(label, cancellable = true) {
        val whole = doc.files.newWorkFile("whole.pdf")
        val new = ArrayList<File>()
        var done = false
        try {
            doc.saving.copyTo(whole)
            made = work(whole) { new += it }?.also { m ->
                m.files.asReversed().forEach { doc.library.update(it.toUri().toString(), it.name) }
                done = true
            }
        } finally {
            whole.delete()
            if (!done) new.forEach(File::delete)
        }
    }

    private val name get() = doc.title.substringBeforeLast('.')

    fun split(parts: List<IntRange>) = making(R.string.busy_splitting) { whole, tell ->
        Made(parts.mapIndexed { i, part ->
            doc.progress(i.toFloat() / parts.size)
            val file = withContext(Dispatchers.IO) { doc.files.newOwnFile("$name (${PageParts.name(part)}).pdf") }
            tell(file)
            withContext(Engine.dispatcher) { DocumentSaver.take(whole, doc.password, part.toList(), file) }
            file
        })
    }

    /** Writes a smaller copy. The document itself stays as it is. */
    fun shrink(how: Shrink) = making(R.string.busy_shrinking) { whole, tell ->
        val shrinker = withContext(Engine.dispatcher) { Shrinker(whole, doc.password, how) }
        try {
            val steps = shrinker.pageCount * PAGE_PART + shrinker.pictureCount
            for (page in 0 until shrinker.pageCount) {
                withContext(Engine.dispatcher) { shrinker.look(page) }
                doc.progress(page * PAGE_PART / steps)
            }
            for (i in 0 until shrinker.pictureCount) {
                withContext(Engine.dispatcher) { shrinker.shrink(i) }
                doc.progress((shrinker.pageCount * PAGE_PART + i) / steps)
            }
            val file = withContext(Dispatchers.IO) { doc.files.newOwnFile("$name (${doc.files.word(R.string.small)}).pdf") }
            tell(file)
            withContext(Engine.dispatcher) { shrinker.save(file) }
            val before = whole.length()
            if (file.length() < before * 0.95f) Made(listOf(file), before, file.length()) else null.also { doc.say(R.string.msg_small_already) }
        } finally {
            withContext(NonCancellable + Engine.dispatcher) { shrinker.close() }
        }
    }

    fun extractPages(which: List<Int>, to: Uri) = doc.longTask(R.string.busy_saving) {
        val file = doc.files.newWorkFile("extract.pdf")
        val whole = doc.files.newWorkFile("whole.pdf")
        try {
            // Signed and protected documents cannot go on after being written, so a copy is taken apart instead.
            if (doc.engine { saver.keepsHistory } == true) {
                doc.engine { saver.extract(which, file) }
            } else {
                doc.saving.copyTo(whole)
                withContext(Engine.dispatcher) { PdfSession.open(whole, doc.password, doc.fonts).use { it.saver.extract(which, file) } }
            }
            withContext(Dispatchers.IO) { doc.files.write(file, to) }
            doc.say(R.string.msg_saved)
        } finally {
            file.delete()
            whole.delete()
        }
    }

    /** Makes a Word document out of this one and hands it to [then], which owns it from there on. */
    fun toWord(then: (File) -> Unit) = doc.longTask(R.string.busy_word, cancellable = true) {
        val folder = doc.files.newWorkFile("pictures")
        WordExport(folder, slides = doc.isSlides).use { export ->
            for (page in 0 until doc.pageCount) {
                doc.engine { export.add(this, page) }
                doc.progress((page + 1f) / doc.pageCount)
            }
            if (export.letters == 0) return@longTask doc.say(R.string.word_no_text)
            val file = doc.files.newWorkFile("x.docx")
            withContext(Dispatchers.IO) { file.outputStream().use { export.write(it, doc.title) } }
            then(file)
        }
    }

    fun exportText(to: Uri) = doc.longTask(R.string.busy_saving) {
        val file = doc.files.newWorkFile("text.txt")
        try {
            file.bufferedWriter().use { out ->
                for (p in 0 until doc.pageCount) {
                    if (p > 0) out.write("\n\u000C")
                    out.write(doc.engine { plainText(p) }.orEmpty())
                }
            }
            withContext(Dispatchers.IO) { doc.files.write(file, to) }
            doc.say(R.string.msg_saved)
        } finally {
            file.delete()
        }
    }

    fun exportImage(page: Int, to: Uri) = doc.longTask(R.string.busy_saving) {
        val size = doc.pageSizes[page]
        val image = doc.engine { PageRenderer.draw(this, page, size, minOf(300f / 72f, 5000f / maxOf(size.width, size.height))) } ?: return@longTask
        val file = doc.files.newWorkFile("page.png")
        try {
            val done = withContext(Dispatchers.IO) {
                file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.also { if (it) doc.files.write(file, to) }
            }
            if (done) doc.say(R.string.msg_saved) else doc.say(R.string.msg_failed, doc.title)
        } finally {
            image.recycle()
            file.delete()
        }
    }

    /** Writes what was marked and written into a document of its own. */
    fun exportNotes(asWord: Boolean, to: Uri) = doc.longTask(R.string.busy_saving) {
        val notes = doc.notes ?: return@longTask
        val file = doc.files.newWorkFile("notes")
        try {
            withContext(Dispatchers.IO) {
                if (asWord) notes.writeWord(file) else file.writeText(notes.text())
                doc.files.write(file, to)
            }
            doc.say(R.string.msg_saved)
        } finally {
            file.delete()
        }
    }

    private companion object {
        /** What looking at a page takes, compared with writing a picture anew. */
        const val PAGE_PART = 0.1f
    }
}
