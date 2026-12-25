package az.odlaryurdu.fdp.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Bookmark(val page: Int, val title: String)

fun List<Bookmark>.toJson() = JSONArray(map { JSONObject().put("page", it.page).put("title", it.title) })
fun JSONArray.toBookmarks() = List(length()) { getJSONObject(it).let { m -> Bookmark(m.getInt("page"), m.getString("title")) } }

/** What is remembered about a document the user has opened. */
data class LibraryEntry(
    val uri: String,
    val title: String,
    val openedAt: Long,
    val page: Int = 0,
    val fraction: Float = 0f,
    val zoom: Float = 0f,
    val pageCount: Int = 0,
    val bookmarks: List<Bookmark> = emptyList(),
    val pinned: Boolean = false,
    /** The user has chosen the name. */
    val named: Boolean = false,
)

/** Recent documents with reading positions and bookmarks, kept in one small JSON file. */
class Library(private val file: File, private val write: (() -> Unit) -> Unit = { it() }) {

    /** The list could not be read, or only in part. What the user kept in the app has to be found again, see [find]. */
    var isDamaged = false
        private set

    var entries by mutableStateOf(read())
        private set

    operator fun get(uri: String): LibraryEntry? = entries.firstOrNull { it.uri == uri }

    fun update(uri: String, title: String, change: (LibraryEntry) -> LibraryEntry = { it }) {
        val now = change(this[uri]?.copy(title = title) ?: LibraryEntry(uri, title, System.currentTimeMillis()))
        entries = (entries.filter { it.uri != uri } + now).sortedWith(ORDER)
        save()
    }

    /** The document has got another name and with it another address. */
    fun move(from: String, to: String, title: String, byUser: Boolean = false) {
        val moved = this[from]?.let { it.copy(uri = to, title = title, named = it.named || byUser) } ?: return
        entries = entries.mapNotNull { if (it.uri == from) moved else it.takeIf { e -> e.uri != to } }
        save()
    }

    /** Drops old entries beyond the newest [keep] and returns them. Pinned ones and those that [mustStay] are never dropped. */
    fun trim(keep: Int = MAX_ENTRIES, mustStay: (LibraryEntry) -> Boolean): List<LibraryEntry> {
        val dropped = entries.filter { !it.pinned && !mustStay(it) }.drop(keep)
        if (dropped.isNotEmpty()) {
            entries = entries - dropped.toSet()
            save()
        }
        return dropped
    }

    fun remove(uri: String) = remove(setOf(uri))

    fun remove(uris: Set<String>) {
        entries = entries.filter { it.uri !in uris }
        save()
    }

    private fun save() {
        val snapshot = entries
        write {
            val part = File(file.path + ".part")
            part.writeText(JSONArray(snapshot.map(::toJson)).toString())
            part.renameTo(file)
        }
    }

    private fun read(): List<LibraryEntry> {
        if (!file.exists()) return emptyList()
        val array = runCatching { JSONArray(file.readText()) }.getOrNull()
        val good = array?.let { a -> List(a.length()) { runCatching { fromJson(a.getJSONObject(it)) }.getOrNull() }.filterNotNull() }.orEmpty()
        isDamaged = array == null || good.size < array.length()
        if (isDamaged) runCatching { file.copyTo(File(file.path + ".bad"), overwrite = true) }
        return good
    }

    /** Puts documents back into the list that are missing in it. */
    fun find(documents: List<LibraryEntry>) {
        val new = documents.filter { this[it.uri] == null }
        if (new.isEmpty()) return
        entries = (entries + new).sortedWith(ORDER)
        save()
    }

    private fun toJson(e: LibraryEntry) = JSONObject().apply {
        put("uri", e.uri)
        put("title", e.title)
        put("openedAt", e.openedAt)
        put("page", e.page)
        put("fraction", e.fraction.toDouble())
        put("zoom", e.zoom.toDouble())
        put("pageCount", e.pageCount)
        put("pinned", e.pinned)
        put("named", e.named)
        put("bookmarks", e.bookmarks.toJson())
    }

    private fun fromJson(o: JSONObject): LibraryEntry {
        return LibraryEntry(
            uri = o.getString("uri"),
            title = o.getString("title"),
            openedAt = o.getLong("openedAt"),
            page = o.optInt("page"),
            fraction = o.optDouble("fraction", 0.0).toFloat(),
            zoom = o.optDouble("zoom", 0.0).toFloat(),
            pageCount = o.optInt("pageCount"),
            pinned = o.optBoolean("pinned"),
            named = o.optBoolean("named"),
            bookmarks = o.optJSONArray("bookmarks")?.toBookmarks().orEmpty(),
        )
    }

    private companion object {
        const val MAX_ENTRIES = 60
        val ORDER = compareByDescending<LibraryEntry> { it.pinned }.thenByDescending { it.openedAt }
    }
}
