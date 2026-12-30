package az.odlaryurdu.fdp.reader

import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Changes the text that is printed on the pages. */
@Stable
class PageWriting(private val doc: ReaderModel) {
    /** The text that is being changed now. */
    var textEdit by mutableStateOf<TextEdit?>(null)
        internal set

    fun editTextAt(page: Int, at: PPoint) {
        doc.scope.launch {
            val open = textEdit
            if (open != null && !settle(open)) return@launch
            if (!openText(page, at) && open == null) doc.say(if (doc.engine { hasText(page) } == true) R.string.msg_no_text_here else R.string.msg_scan_needs_ocr)
        }
    }

    private suspend fun openText(page: Int, at: PPoint, whole: Boolean = true): Boolean {
        val found = doc.attempt {
            doc.engine {
                text.lineAt(page, at)?.let { line ->
                    val paragraph = text.paragraph(line)
                    TextEdit(at, line, paragraph, whole, text.offsetAt(line, at), text.offsetAt(paragraph, at), text.nextFormula(page))
                }
            }
        } ?: return false
        textEdit = found
        doc.scope.launch {
            // The page follows the writing, a moment after the last letter. A change that has begun is always finished.
            snapshotFlow { found.wanted }.takeWhile { textEdit === found }.collectLatest {
                delay(found.pause)
                withContext(NonCancellable) { show(found) }
            }
        }
        return true
    }

    private val showing = Mutex()

    /**
     * Writes the text of [edit] on the page as it is wanted now, in place of what was shown before. So there is only one
     * step to take back in the end, and what is written so far is saved with the document.
     * @return false when it cannot be written; the page then has its old text
     */
    private suspend fun show(edit: TextEdit): Boolean = showing.withLock {
        val wanted = edit.wanted
        if (textEdit !== edit || edit.shown == wanted) return@withLock edit.problem == null
        val target = edit.target
        val began = SystemClock.uptimeMillis()
        var problem: Message? = null
        val area = doc.attempt({ problem = it }) {
            doc.engine {
                edit.step?.let(::takeBack)
                edit.step = null
                edit.shown = wanted
                if (wanted == edit.original) target.rect else {
                    val before = currentStepId()
                    text.replace(target, wanted.text, wanted.style, wanted.added)
                    edit.step = currentStepId().takeIf { it != before }
                    text.written?.let { PRect(minOf(it.x0, target.rect.x0), target.rect.y0, maxOf(it.x1, target.rect.x0), maxOf(it.y1, target.rect.y0)) } ?: target.rect
                }
            }
        }
        edit.problem = problem
        edit.area = area ?: target.rect
        edit.pause = (SystemClock.uptimeMillis() - began).coerceIn(SHORT_PAUSE, LONG_PAUSE)
        doc.written(target.page)
        problem == null
    }

    /** Ends [edit] with what was written. When that cannot be written on the page, it stays open and says why. */
    private suspend fun settle(edit: TextEdit): Boolean {
        if (!withContext(NonCancellable) { show(edit) }) return false
        if (textEdit !== edit) return true
        textEdit = null
        if (edit.step != null) doc.finder.searchAgain()
        return true
    }

    /** Puts the last letters on the page before the document is written, and leaves the text open. */
    suspend fun showWritten() {
        textEdit?.let { withContext(NonCancellable) { show(it) } }
    }

    fun finishText() {
        val edit = textEdit ?: return
        doc.scope.launch { settle(edit) }
    }

    /** The page gets back the text that it had. */
    fun cancelText() {
        val edit = textEdit ?: return
        edit.reset()
        end(edit)
    }

    fun deleteText() {
        val edit = textEdit ?: return
        edit.clear()
        end(edit)
    }

    private fun end(edit: TextEdit) {
        edit.isEnding = true
        doc.scope.launch { if (!settle(edit)) edit.isEnding = false }
    }

    /** Goes from the line to its paragraph or back. What was written until then stays. */
    fun chooseText(whole: Boolean) {
        val edit = textEdit ?: return
        if (edit.wanted == edit.original) return edit.choose(whole)
        doc.scope.launch { if (settle(edit)) openText(edit.target.page, edit.at, whole) }
    }

    private companion object {
        /** Milliseconds from the last letter until the page shows it. */
        const val SHORT_PAUSE = 200L
        const val LONG_PAUSE = 900L
    }
}
