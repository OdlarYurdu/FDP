package az.odlaryurdu.fdp.reader

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.PQuad
import az.odlaryurdu.fdp.engine.PRect
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What is being read aloud: the sentence, and the word if the voice tells which one it says. */
class Spoken(val page: Int, val revision: Int, val sentence: List<PQuad>, val word: List<PQuad>)

/** For [Speech]: reads the document and shows on the page what it says. */
@Stable
class ReadAloud(private val doc: ReaderModel) : Speech.Source {
    var spoken by mutableStateOf<Spoken?>(null)
        private set
    /** Whoever moves the page while it is read aloud is not taken back, until what is read can be seen again. */
    var looksElsewhere = false
    private var marking: Job? = null

    /** The page that is read, as it was when its text was taken. */
    private var taken = -1

    override suspend fun textOf(page: Int): String {
        taken = doc.revision(page)
        return doc.attempt { doc.engine { pageText(page).text } }.orEmpty()
    }

    override suspend fun beginOf(page: Int): Int {
        looksElsewhere = false
        val box = doc.viewport.visibleBoxes().firstOrNull { it.page == page } ?: return 0
        val top = doc.viewport.toPage(box, doc.viewport.width / 2f, doc.viewport.upper).y
        return if (top <= box.crop.y0) 0 else doc.engine { pageText(page).placeBelow(top) } ?: 0
    }

    override fun show(said: Speech.Said?) {
        marking?.cancel()
        if (said == null) {
            spoken = null
            return
        }
        marking = doc.scope.launch {
            val now = taken
            val next = doc.engine { pageText(said.page).run { Spoken(said.page, now, areasOfText(said.sentence), said.word?.let(::areasOfText).orEmpty()) } }
            // After a change on the page the places are others.
            spoken = next?.takeIf { it.sentence.isNotEmpty() && doc.revision(it.page) == now }
            spoken?.let(::follow)
        }
    }

    override fun fail() = doc.say(R.string.msg_no_speech)

    /** Keeps what is read in sight. */
    private fun follow(s: Spoken) {
        val area = s.sentence.map { it.bounds }.reduce(PRect::union)
        val first = (s.word.firstOrNull() ?: s.sentence.first()).bounds
        val px = doc.viewport.scale * (doc.viewport.visibleBoxes().firstOrNull { it.page == s.page } ?: return goToSpoken(s.page, first)).factor
        // Of a line that is wider than the screen only its beginning has to be seen.
        val start = PRect(first.x0, first.y0, minOf(first.x1, first.x0 + doc.viewport.width / px / 3), first.y1)
        // A sentence comes into view as a whole, unless it is very long.
        val isShort = s.word.isEmpty() && area.height * px < (doc.viewport.lower - doc.viewport.upper) * 0.6f
        val target = if (isShort) PRect(start.x0, area.y0, start.x1, area.y1) else start
        if (doc.viewport.isVisible(s.page, target)) looksElsewhere = false else goToSpoken(s.page, target)
    }

    private fun goToSpoken(page: Int, target: PRect) {
        if (!looksElsewhere) doc.goTo(page, target, jump = false)
    }
}
