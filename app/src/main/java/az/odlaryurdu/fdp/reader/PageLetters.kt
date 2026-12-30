package az.odlaryurdu.fdp.reader

import android.graphics.Bitmap
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PQuad
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.engine.PageText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Selected letters: [range] are their numbers on the page, [place] is where they are in its whole text. */
class Selection(val page: Int, val range: IntRange, val place: IntRange, val quads: List<PQuad>, val text: String)

/**
 * A finger that went from [from] to [to] over text. It may begin up to [reach] beside it and then stray from its line by [stray].
 * It takes whole words, unless the letters are at least [exact] high: then it can hit each of them.
 */
class TextTouch(val from: PPoint, val to: PPoint, private val reach: Float, private val stray: Float, private val exact: Float) {
    fun find(text: PageText): IntRange? {
        val letter = text.wordAt(from, reach, whole = false) ?: return null
        val words = text.heightOf(letter.first) < exact
        return text.between(if (words) text.wordAt(from, reach) ?: letter else letter, to, stray, words)
    }
}

/** The letters that are on the pages, and what the user selects of them. */
@Stable
class PageLetters(private val doc: ReaderModel) {
    /** What is selected now. */
    var selection by mutableStateOf<Selection?>(null)
        internal set
    /** A picture of a part of a page, to be copied or shared. */
    var areaCopy by mutableStateOf<Bitmap?>(null)

    /**
     * The letters of the last pages, each with the revision it was read at, or null where that failed. The engine does one
     * thing at a time, and drawing a page full of pictures takes seconds: a finger that rests on a word must not wait for that.
     */
    private val texts = LinkedHashMap<Int, Pair<Int, PageText?>>()

    fun lacksText(page: Int) = texts[page]?.first != doc.revision(page)

    suspend fun textOf(page: Int): PageText? {
        if (lacksText(page)) {
            val now = doc.revision(page)
            val text = doc.engine { runCatching { pageText(page) }.getOrNull() }
            texts.remove(page)
            texts[page] = now to text
            while (texts.size > TEXTS) texts.remove(texts.keys.first())
            return text
        }
        return texts[page]?.second
    }

    /** A finger has come down on the page and may stay to select something. */
    fun touched(page: Int) {
        if (!lacksText(page)) return
        doc.renderer.makeWay()
        doc.scope.launch { textOf(page) }
    }

    private var selecting: Job? = null
    /** The word that a finger is held on, from which it can go on selecting. */
    private var heldWord: IntRange? = null

    private fun select(page: Int, find: PageText.() -> IntRange?, then: (Selection) -> Unit = {}) {
        selecting?.cancel()
        selecting = doc.scope.launch {
            val text = textOf(page) ?: return@launch
            // A page can have so many letters that the screen would falter.
            val found = withContext(Dispatchers.Default) { text.find()?.let { Selection(page, it, text.placesOf(it), text.areas(it), text.copy(it)) } }?.takeIf { it.quads.isNotEmpty() } ?: return@launch
            selection = found
            then(found)
        }
    }

    /**
     * Selects the word nearest to a finger, if one is within [reach], and then calls [onFound]. Returns false when it is known
     * that there is none.
     */
    fun selectWord(page: Int, at: PPoint, reach: Float, onFound: () -> Unit): Boolean {
        if (!lacksText(page) && texts[page]?.second?.wordAt(at, reach) == null) return false
        doc.marks.selectedAnnot = null
        heldWord = null
        select(page, { wordAt(at, reach) }) {
            heldWord = it.range
            onFound()
        }
        return true
    }

    /** Says why no word can be selected on a page that is only a picture. */
    fun tellOfPicture(page: Int) {
        if (doc.canEdit && !lacksText(page) && texts[page]?.second?.size == 0) doc.say(R.string.msg_scan_needs_ocr)
    }

    /** Goes on selecting from the word that [selectWord] has found. */
    fun extendSelection(page: Int, to: PPoint, stray: Float) {
        val from = heldWord ?: return
        select(page, { between(from, to, stray, words = true) })
    }

    /** Moves one end of the selection to [to], while the letter [fixed] at the other end stays. */
    fun moveSelection(page: Int, fixed: Int, to: PPoint) = select(page, { upTo(fixed, to) })

    fun selectAlong(page: Int, touch: TextTouch) = select(page, { touch.find(this) })

    fun selectPage(page: Int) = select(page, { if (size > 0) 0..<size else null })

    fun clearSelection() {
        selecting?.cancel()
        selection = null
    }

    fun copyArea(page: Int, rect: PRect) {
        doc.scope.launch {
            areaCopy = doc.engine { PageRenderer.draw(this, page, rect, minOf(300f / 72f, 3000f / maxOf(rect.width, rect.height))) }
        }
    }

    /** The document leaves the screen, and what is only there to be quick can go. */
    fun forget() = texts.clear()

    private companion object {
        /** So many pages keep their letters ready. */
        const val TEXTS = 6
    }
}
