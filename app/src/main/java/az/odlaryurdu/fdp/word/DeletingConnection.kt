package az.odlaryurdu.fdp.word

import android.view.KeyEvent
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper

/**
 * Between the keyboard and the editor. Some keyboards take away selected text by deleting as many letters as were
 * selected. Over several paragraphs or cells the web view would do that by itself, and the editor would not be asked.
 * Here it becomes a press of the delete key on that selection, which the editor understands.
 */
internal class DeletingConnection(to: InputConnection) : InputConnectionWrapper(to, false) {

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        // Letter by letter, and within a paragraph, the web view can do it.
        if (beforeLength < 2 || afterLength != 0 || getTextBeforeCursor(beforeLength, 0)?.contains('\n') != true) {
            return super.deleteSurroundingText(beforeLength, afterLength)
        }
        val at = getExtractedText(ExtractedTextRequest(), 0)?.let { it.startOffset + it.selectionStart } ?: return super.deleteSurroundingText(beforeLength, afterLength)
        setSelection((at - beforeLength).coerceAtLeast(0), at)
        return listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map { sendKeyEvent(KeyEvent(it, KeyEvent.KEYCODE_DEL)) }.all { it }
    }
}
