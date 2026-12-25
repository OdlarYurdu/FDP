package az.odlaryurdu.fdp.reader

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import az.odlaryurdu.fdp.engine.EditableText
import az.odlaryurdu.fdp.engine.Formula
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.engine.StyleOverride
import az.odlaryurdu.fdp.web.FormulaDraft

/**
 * Printed text that is being changed, by the line or by the paragraph. The page shows it while it is written.
 * It is kept here while a formula for it is written, or the phone turned.
 * @property at where it was tapped
 */
@Stable
class TextEdit(
    val at: PPoint, val line: EditableText, private val paragraph: EditableText, whole: Boolean,
    private val lineOffset: Int, private val paragraphOffset: Int, private var nextFormula: Int = 0,
) {
    /** What the page is to show. */
    data class Version(val text: String, val style: StyleOverride, val added: Map<Int, Formula>)

    var whole by mutableStateOf(whole)
        private set
    val target get() = if (whole) paragraph else line
    var text by mutableStateOf(beginning())
        private set
    var style by mutableStateOf(StyleOverride())

    /** The formulas that were written, by the letters that stand for them in [text]. */
    var added by mutableStateOf(emptyMap<Int, Formula>())
        private set
    /** The formula that is being written. Its place is the letter of the one that it takes the place of. */
    var formula by mutableStateOf<FormulaDraft<Int>?>(null)

    val original get() = Version(target.text.trimEnd(), StyleOverride(), emptyMap())
    val wanted get() = Version(text.text, style, added)

    /** What the page shows now, and the step of the history that this is. Touched on the engine thread. */
    @Volatile var shown = original
    @Volatile var step: Long? = null
    /** Where it stands on the page. */
    var area by mutableStateOf(target.rect)
    /** The line of [area] that the caret is in, as well as that can be told from the text alone. */
    val caretArea: PRect get() {
        val height = (target.style.size * 1.5f).coerceAtMost(area.height)
        val part = if (text.text.isEmpty()) 0f else text.selection.end / text.text.length.toFloat()
        val y = area.y0 + (area.height - height) * part
        return PRect(area.x0, y, area.x1, y + height)
    }
    /** Why the page does not show what is wanted. */
    var problem by mutableStateOf<Message?>(null)
    /** How long to wait for the next letter: slow pages are not written anew after each one. */
    var pause = 200L

    private fun beginning() = target.text.trimEnd().let { TextFieldValue(it, TextRange((if (whole) paragraphOffset else lineOffset).coerceAtMost(it.length))) }

    fun choose(whole: Boolean) {
        if (whole == this.whole) return
        this.whole = whole
        reset()
        shown = original
        area = target.rect
    }

    fun reset() {
        text = beginning()
        style = StyleOverride()
        added = emptyMap()
    }

    fun clear() {
        text = TextFieldValue()
        style = StyleOverride()
    }

    /** Set while the text is being deleted or given back. The keyboard may still send the old text then, which would undo that. */
    var isEnding = false

    /** What comes from the keyboard. */
    fun write(value: TextFieldValue) {
        if (!isEnding) text = value
    }

    fun insert(sign: String) {
        val at = text.selection
        text = TextFieldValue(text.text.replaceRange(at.min, at.max, sign), TextRange(at.min + sign.length))
    }

    /** The formulas in the text, in its order. */
    val formulas: List<Pair<Int, String>> get() = text.text.codePoints().toArray().distinct().mapNotNull { c -> (added[c]?.latex ?: target.formulas[c])?.let { c to it } }

    /** Puts a finished formula at the caret or in the place of the old one, which goes when there is none. */
    fun setFormula(written: Formula?, place: Int?) {
        val sign = if (written == null) "" else String(Character.toChars(nextFormula))
        if (written != null) added = added + (nextFormula++ to written)
        if (place == null) return insert(sign)
        val old = String(Character.toChars(place))
        val at = text.text.indexOf(old)
        if (at >= 0) text = TextFieldValue(text.text.replace(old, sign), TextRange(at + sign.length))
    }
}
