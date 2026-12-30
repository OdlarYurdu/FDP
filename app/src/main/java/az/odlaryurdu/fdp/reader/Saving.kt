package az.odlaryurdu.fdp.reader

import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.data.Names
import az.odlaryurdu.fdp.engine.Encryption
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.word.OLD_SLIDES
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Writes the document: where it belongs, for other apps, and for when the system ends FDP. */
@Stable
class Saving(private val doc: ReaderModel) {
    /** A PDF is never written over the Word document it was made from. */
    fun canSaveInPlace() = doc.isPdf && doc.word == null && doc.files.canWrite(doc.uri)

    fun save(to: Uri = doc.uri, encryption: Encryption = Encryption.Keep, then: () -> Unit = {}) = doc.longTask(R.string.busy_saving) {
        doc.marks.finishPolygon()
        doc.writing.showWritten()
        val file = doc.files.newWorkFile(doc.title)
        try {
            val state = if (encryption == Encryption.Keep) doc.writeTo(file) else 0L.also { writeProtected(file, encryption) }
            withContext(Dispatchers.IO) { doc.files.write(file, to) }
            if (encryption != Encryption.Keep) {
                // The open document still has the old protection: go on with the new file.
                val new = (encryption as? Encryption.Password)?.value
                doc.goOnWith(file, new, to)
            } else {
                doc.saved(state, to)
            }
            doc.say(R.string.msg_saved)
            doc.storeThumbnail()
            doc.onSaved()
            then()
        } finally {
            file.delete()
        }
    }

    /** The document as it is now in a file of its own, which others can work on. */
    suspend fun copyTo(file: File) {
        doc.writing.showWritten()
        // Saving leaves the file that was opened as it is, so that alone does not tell what the document is like now.
        if (doc.engine { isDirty || position > 0 } == true) doc.writeTo(file) else withContext(Engine.dispatcher) { doc.workFile.copyTo(file, overwrite = true) }
    }

    /** Like [ReaderModel.writeTo], but with another protection. The open document keeps the one it has. */
    private suspend fun writeProtected(file: File, encryption: Encryption) {
        val plain = doc.files.newWorkFile(doc.title)
        try {
            doc.writeTo(plain)
            withContext(Engine.dispatcher) { PdfSession.open(plain, doc.password, doc.fonts).use { it.saver.save(file, encryption) } }
        } finally {
            plain.delete()
        }
    }

    // ---- Copies for others --------------------------------------------------------------------

    /** A copy on its way to another app or to the printer. */
    class Outgoing(val file: File, val print: Boolean)

    /** Waits for the screen. Kept here, because the screen goes when the phone is turned. */
    var outgoing by mutableStateOf<Outgoing?>(null)

    fun send(print: Boolean) = doc.longTask(R.string.busy_saving) {
        outgoing = sharedCopy(withoutPassword = print)?.let { Outgoing(it, print) }
    }

    /** A copy with all changes that other apps can read, or null when it failed. A protected document goes on with the file written here. */
    suspend fun sharedCopy(withoutPassword: Boolean = false): File? = doc.attempt {
        doc.writing.showWritten()
        val source = doc.word
        if (source != null && !doc.isDirty && !withoutPassword) return@attempt withContext(Dispatchers.IO) {
            doc.files.shareFile(doc.title).also { if (Names.extension(doc.title).let { e -> e == "doc" || e in OLD_SLIDES }) doc.files.copy(doc.uri, it) else source.copyTo(it) }
        }
        // What is printed goes to no other app, so a copy without its password is gone at the next start at the latest.
        if (withoutPassword) doc.files.newWorkFile("x.pdf").also { if (doc.isEncrypted) writeProtected(it, Encryption.Remove) else copyTo(it) }
        else doc.files.shareFile(if (source != null) doc.title.substringBeforeLast('.') + ".pdf" else doc.title).also { copyTo(it) }
    }

    // ---- Unsaved work -------------------------------------------------------------------------

    /** The session and its state that the last snapshot has. */
    private var kept: Pair<PdfSession, Long>? = null

    private var keptAt = SystemClock.elapsedRealtime()
    private var seen: Long? = null

    /** Whether now is a moment to keep unsaved work safe without anybody noticing. Asked every few seconds. */
    suspend fun wantsKeeping(): Boolean {
        if (!doc.isDirty || !doc.isPdf || doc.phase != ReaderModel.Phase.Ready || doc.busy != null || doc.writing.textEdit != null || doc.workFile.length() > KEEP_UP_TO) return false
        // Where writing ends the history, only leaving the app is worth that.
        val now = doc.engine { if (saver.keepsHistory) this to saver.state else null } ?: return false
        val rests = now.second == seen
        seen = now.second
        if (!rests || now == kept || SystemClock.elapsedRealtime() - keptAt < KEEP_EVERY) return false
        keptAt = SystemClock.elapsedRealtime()
        return true
    }

    /** Keeps unsaved work safe when the system ends the app in the background. */
    suspend fun snapshot(file: File): Boolean {
        doc.writing.showWritten()
        if (!doc.isDirty || !doc.isPdf) return false
        // Writing the same again would end the history of a protected or signed document for nothing.
        if (kept != null && file.exists() && doc.engine { this to saver.state } == kept) return true
        val part = File(file.path + ".part")
        return runCatching {
            val state = doc.writeTo(part, quick = true)
            part.renameTo(file).also { done -> if (done) kept = doc.engine { this to state } }
        }.getOrDefault(false).also { part.delete() }
    }

    private companion object {
        /** Unsaved work is kept safe at most this often, in milliseconds, and by itself only up to this many bytes. */
        const val KEEP_EVERY = 45_000L
        const val KEEP_UP_TO = 30L * 1024 * 1024
    }
}
