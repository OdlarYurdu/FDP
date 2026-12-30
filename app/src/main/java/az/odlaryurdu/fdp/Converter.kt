package az.odlaryurdu.fdp

import android.app.Application
import android.net.Uri
import androidx.core.net.toUri
import az.odlaryurdu.fdp.data.BundledFonts
import az.odlaryurdu.fdp.data.DocumentFiles
import az.odlaryurdu.fdp.data.LibraryEntry
import az.odlaryurdu.fdp.data.Names
import az.odlaryurdu.fdp.engine.word.old.OldSlides
import az.odlaryurdu.fdp.engine.word.old.OldSlidesLocked
import az.odlaryurdu.fdp.engine.word.old.OldWord
import az.odlaryurdu.fdp.engine.word.old.OldWordLocked
import az.odlaryurdu.fdp.engine.word.old.TooOldSlides
import az.odlaryurdu.fdp.engine.word.old.TooOldWord
import az.odlaryurdu.fdp.table.Book
import az.odlaryurdu.fdp.table.TextBook
import az.odlaryurdu.fdp.table.XlsxBook
import az.odlaryurdu.fdp.table.old.OldBook
import az.odlaryurdu.fdp.table.old.OldBookLocked
import az.odlaryurdu.fdp.table.old.OldBookTooOld
import az.odlaryurdu.fdp.text.TextPages
import az.odlaryurdu.fdp.web.BookToPdf
import az.odlaryurdu.fdp.web.TextToPdf
import az.odlaryurdu.fdp.word.WordFile
import az.odlaryurdu.fdp.word.WordPasswordException
import az.odlaryurdu.fdp.word.WordToPdf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Turns documents that are not PDFs into what FDP can show: tables, newer files of Office, and pages. */
class Converter(private val app: Application, private val files: DocumentFiles, private val fonts: BundledFonts) {
    /** The document of Word or the presentation of PowerPoint 97 to 2003 in [work] as a DOCX or PPTX, which takes its place. */
    suspend fun fromOld(work: File, isSlides: Boolean): File {
        val new = files.newWorkFile(if (isSlides) "x.pptx" else "x.docx")
        try {
            withContext(Dispatchers.IO) { if (isSlides) OldSlides.convert(work, new) else OldWord.convert(work, new) }
        } catch (e: IOException) {
            new.delete()
            val reason = when (e) {
                is OldWordLocked -> R.string.old_word_locked
                is OldSlidesLocked -> R.string.slides_protected
                is TooOldWord, is TooOldSlides -> R.string.office_old
                else -> throw e
            }
            throw IOException(app.getString(reason), e)
        }
        work.delete()
        return new
    }

    /** The workbook of Excel 5 to 2003 in [work]. Blocking. */
    fun oldBook(work: File): Book = try {
        OldBook(work)
    } catch (e: OldBookLocked) {
        throw IOException(app.getString(R.string.table_protected), e)
    } catch (e: OldBookTooOld) {
        throw IOException(app.getString(R.string.office_old), e)
    }

    /** The document as a table, or null when it is none. Blocking. */
    fun bookOf(work: File, title: String): Book? {
        if (XlsxBook.isBook(work)) return XlsxBook(work)
        if (OldBook.isOldBook(work)) return oldBook(work)
        val kind = TextPages.kindOf(work, title)
        return if (kind == "csv" || kind == "tsv") TextBook(work, Names.withoutExtension(title), kind == "tsv") else null
    }

    /** Makes the pages that show [book], or takes those of the last time. */
    suspend fun print(book: Book, uri: Uri, work: File, pdf: File) {
        val known = withContext(Dispatchers.IO) { files.laidOut(uri, work) }
        if (withContext(Dispatchers.IO) { files.takeLaidOut(known, pdf) }) return
        try {
            if (book is TextBook) TextToPdf.convert(app, work, if (book.isTabbed) "tsv" else "csv", pdf) else BookToPdf.convert(app, book, fonts, pdf)
        } catch (e: OutOfMemoryError) {
            throw IOException(app.getString(R.string.too_heavy), e)
        }
        withContext(Dispatchers.IO) { files.keepLaidOut(pdf, known) }
    }

    /** The document as a PDF in a file that goes to [used]. */
    suspend fun pagesOf(entry: LibraryEntry, used: MutableList<File>): File {
        var file = files.newWorkFile(entry.title).also(used::add)
        withContext(Dispatchers.IO) { files.copy(entry.uri.toUri(), file) }
        val isOldSlides = withContext(Dispatchers.IO) { OldSlides.isOldSlides(file) }
        if (isOldSlides || withContext(Dispatchers.IO) { OldWord.isOldWord(file) }) file = fromOld(file, isOldSlides).also(used::add)
        withContext(Dispatchers.IO) { if (XlsxBook.isBook(file)) XlsxBook(file) else if (OldBook.isOldBook(file)) oldBook(file) else null }?.let { book ->
            return files.newWorkFile("x.pdf").also(used::add).also { BookToPdf.convert(app, book, fonts, it) }
        }
        withContext(Dispatchers.IO) { TextPages.kindOf(file, entry.title) }?.let { kind ->
            return files.newWorkFile("x.pdf").also(used::add).also { TextToPdf.convert(app, file, kind, it) }
        }
        val isWord = withContext(Dispatchers.IO) { WordFile.isWord(file) }
        if (!isWord && !withContext(Dispatchers.IO) { WordFile.isSlides(file) }) {
            if (withContext(Dispatchers.IO) { WordFile.isCompound(file) }) throw WordPasswordException()
            return file
        }
        val pdf = files.newWorkFile("x.pdf").also(used::add)
        withContext(Dispatchers.IO) { WordFile.check(file); if (isWord) WordFile.useUsualNames(file) }
        if (isWord) WordToPdf.convert(app, file, pdf) else WordToPdf.convertSlides(app, file, pdf)
        return pdf
    }
}
