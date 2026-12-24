package az.odlaryurdu.fdp.word

import android.view.KeyEvent
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper

/**
 * Between the keyboard and the editor. When their delete key takes away selected text, keyboards put nothing in its
 * place or delete as many letters as were selected. The web view changes the page by itself then, or does nothing, and
 * the editor is not asked. Here both become a press of the delete key, which the editor understands. A word that is
 * written over [several][WordPage.several] paragraphs or cells does not begin either as long as they are selected.
 */
internal class DeletingConnection(to: InputConnection, private val page: WordPage) : InputConnectionWrapper(to, false) {

    /** Whether a word is being written that is not finished yet: nothing in its place takes away that word only. */
    private var writing = false

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!writing && deletesSelected(text) && text.isNullOrEmpty()) return true
        writing = !text.isNullOrEmpty()
        return super.setComposingText(text, newCursorPosition)
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!writing && deletesSelected(text) && text.isNullOrEmpty()) return true
        writing = false
        return super.commitText(text, newCursorPosition)
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        writing = start != end
        return super.setComposingRegion(start, end)
    }

    override fun finishComposingText(): Boolean {
        writing = false
        return super.finishComposingText()
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        // Letter by letter, and within a paragraph, the web view can do it.
        if (writing || beforeLength < 2 || afterLength != 0 || getTextBeforeCursor(beforeLength, 0)?.contains('\n') != true) {
            return super.deleteSurroundingText(beforeLength, afterLength)
        }
        val at = getExtractedText(ExtractedTextRequest(), 0)?.let { it.startOffset + it.selectionStart } ?: return super.deleteSurroundingText(beforeLength, afterLength)
        setSelection((at - beforeLength).coerceAtLeast(0), at)
        return pressDelete()
    }

    private fun deletesSelected(text: CharSequence?) = (text.isNullOrEmpty() || page.several) && !getSelectedText(0).isNullOrEmpty() && pressDelete()

    private fun pressDelete(): Boolean {
        // The page tells it a moment later, and the next letter must not be taken for the first one.
        page.several = false
        return listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map { sendKeyEvent(KeyEvent(it, KeyEvent.KEYCODE_DEL)) }.all { it }
    }
}
