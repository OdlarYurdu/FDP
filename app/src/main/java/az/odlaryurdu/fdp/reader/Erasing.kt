package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.engine.AnnotationEditor
import az.odlaryurdu.fdp.engine.Letter
import az.odlaryurdu.fdp.engine.PPoint
import kotlinx.coroutines.launch

/** One movement of the eraser over [page]. A single undo brings back all that it took. */
class Erasing(private val doc: ReaderModel, private val page: Int, private val radius: Float) {
    private val whole = doc.settings.eraseWhole
    /** Null for all that is drawn. */
    private val kind = doc.marks.tool.kind
    /** They stay the same while a finger moves. */
    private var letters: Lazy<List<Letter>>? = null
    private val waiting = ArrayList<PPoint>()
    private var last: PPoint? = null
    private var isBusy = false
    private var before = -1

    /** What comes while the document is still at work is done in one go afterwards. */
    fun along(points: List<PPoint>) {
        waiting += points
        if (isBusy) return
        isBusy = true
        doc.scope.launch {
            while (waiting.isNotEmpty()) {
                val path = listOfNotNull(last) + waiting
                last = path.last()
                waiting.clear()
                val hit = doc.attempt {
                    doc.engine {
                        if (before < 0) before = position
                        annotations.erase(page, path, radius, whole, kind?.let(::setOf) ?: AnnotationEditor.DRAWN, letters ?: lazy { annotations.letters(page) }.also { letters = it }).also { if (it) joinSince(before) }
                    }
                } ?: return@launch // Said once; this movement stays "busy" and does nothing more.
                if (hit) doc.showChanged(listOf(page))
            }
            isBusy = false
        }
    }
}
