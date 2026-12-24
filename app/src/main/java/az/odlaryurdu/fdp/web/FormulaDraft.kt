package az.odlaryurdu.fdp.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import az.odlaryurdu.fdp.engine.Formula

/** A formula that is being written. [place] says which one is changed; a new one has none. */
class FormulaDraft<P : Any>(
    val place: P? = null,
    val original: String = "",
    /** Whether the caret begins before the formula instead of behind it. */
    val fromStart: Boolean = false,
    /** What a new formula begins with, with `#?` for its empty places. */
    val beginning: String? = null,
) {
    /** What is in the editor now. It outlives the editor when the phone is turned. */
    var latex by mutableStateOf(original)
    /** Whether anything was written. The editor may put the same formula in other words by itself. */
    var changed = false
}

/** A finished formula: as a drawing for a PDF page, if it is for one, and as an equation for Word. */
class WrittenFormula(val drawing: Formula?, val omml: String)
