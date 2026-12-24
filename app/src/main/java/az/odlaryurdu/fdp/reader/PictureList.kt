package az.odlaryurdu.fdp.reader

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A picture that is to become a page.
 * @property id tells it from the same picture added once more
 * @property size of its file in bytes, 0 when nobody knows
 * @property time when it was taken or changed
 * @property turns quarters clockwise
 */
data class PickedPicture(val id: Long, val uri: Uri, val name: String = "", val size: Long = 0, val time: Long = 0, val turns: Int = 0)

/**
 * The pictures chosen for a document, in the order of its pages. The pictures themselves stay where they are, for there may be
 * hundreds; only the list is kept, as the system may end the app while more are being chosen.
 */
class PictureList(private val file: File, private val write: (() -> Unit) -> Unit = { it() }) {
    private var next = 1L

    var items by mutableStateOf(read())
        private set

    fun add(uris: List<Uri>): List<PickedPicture> {
        val new = uris.map { PickedPicture(next++, it) }
        change(items + new)
        return new
    }

    fun change(to: List<PickedPicture>) {
        items = to
        write {
            val part = File(file.path + ".part")
            part.writeText(JSONArray(to.map { JSONObject().put("uri", it.uri.toString()).put("name", it.name).put("size", it.size).put("time", it.time).put("turns", it.turns) }).toString())
            part.renameTo(file)
        }
    }

    /** What has been learned about pictures; meanwhile some may have been moved, turned or taken out. */
    fun learn(facts: Map<Long, PickedPicture>) = change(items.map { p -> facts[p.id]?.let { p.copy(name = it.name, size = it.size, time = it.time) } ?: p })

    fun remove(ids: Set<Long>) = change(items.filter { it.id !in ids })

    fun turn(ids: Set<Long>) = change(items.map { if (it.id in ids) it.copy(turns = (it.turns + 1) % 4) else it })

    fun move(from: Int, to: Int) = change(items.toMutableList().apply { add(to, removeAt(from)) })

    private fun read(): List<PickedPicture> = runCatching {
        val a = JSONArray(file.readText())
        List(a.length()) { i -> a.getJSONObject(i).let { PickedPicture(next++, it.getString("uri").toUri(), it.getString("name"), it.getLong("size"), it.getLong("time"), it.getInt("turns")) } }
    }.getOrDefault(emptyList())
}

/** Compares names the way people count: picture 2 comes before picture 10. */
val BY_NAME = Comparator<String> { a, b ->
    val x = PARTS.findAll(a.lowercase()).map { it.value }.toList()
    val y = PARTS.findAll(b.lowercase()).map { it.value }.toList()
    for (i in 0 until minOf(x.size, y.size)) {
        val c = if (x[i][0].isDigit() && y[i][0].isDigit()) {
            val m = x[i].trimStart('0')
            val n = y[i].trimStart('0')
            if (m.length != n.length) m.length - n.length else m.compareTo(n)
        } else x[i].compareTo(y[i])
        if (c != 0) return@Comparator c
    }
    x.size - y.size
}
private val PARTS = Regex("""\d+|\D+""")
