package az.odlaryurdu.fdp.reader

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import az.odlaryurdu.fdp.data.Bookmark
import az.odlaryurdu.fdp.data.Library

/** The bookmarks of a document. */
@Stable
class Bookmarks(private val doc: ReaderModel, private val library: Library, moved: List<Bookmark>?) {
    /** Where they are once pages have moved and that is not saved. The [library] keeps the places in the file. */
    var moved by mutableStateOf(moved)
        private set
    val list by derivedStateOf { this.moved ?: library[doc.uri.toString()]?.bookmarks.orEmpty() }

    fun toggle(page: Int) {
        val now = list
        set(if (now.any { it.page == page }) now.filter { it.page != page } else now + Bookmark(page, ""))
    }

    fun rename(mark: Bookmark, title: String) = set(list.map { if (it == mark) it.copy(title = title) else it })
    fun remove(mark: Bookmark) = set(list - mark)

    private fun set(new: List<Bookmark>) {
        val sorted = new.sortedBy(Bookmark::page)
        if (moved != null) moved = sorted else library.update(doc.uri.toString(), doc.title) { it.copy(bookmarks = sorted) }
    }

    /** Those of deleted pages, for when the user takes that back. */
    private val ofDeleted = HashMap<Int, Bookmark>()

    /**
     * They stay with their pages when these move.
     * @param old what told the pages apart before, and [keys] what does now, see [ReaderModel.pageKeys]
     */
    fun follow(old: List<Int>, keys: List<Int>) {
        if (keys == old || old.isEmpty()) return
        val marks = list
        val back = ofDeleted.keys.filter { it in keys }
        val places = keys.withIndex().associate { (i, key) -> key to i }
        moved = (marks.mapNotNull { mark ->
            val key = old.getOrNull(mark.page) ?: return@mapNotNull null
            places[key]?.let { mark.copy(page = it) } ?: null.also { ofDeleted[key] = mark }
        } + back.map { ofDeleted.remove(it)!!.copy(page = places.getValue(it)) }).sortedBy(Bookmark::page)
    }

    /** The changes are given up, and with them where the pages went. */
    fun bringBack() {
        moved = null
        ofDeleted.clear()
    }

    /** The pages are in the file as they are on the screen, and so are the places of [marks] from now on. */
    fun settle(marks: List<Bookmark>? = moved) {
        if (marks == null) return
        moved = null
        set(marks)
    }

    /** The pages that were known before cannot come back. */
    fun forgetDeleted() = ofDeleted.clear()
}
