package az.odlaryurdu.fdp.reader

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import az.odlaryurdu.fdp.engine.PPoint
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A photographed page before it goes into the document. The picture itself waits in a file. */
data class ScannedPage(val file: File, val corners: List<PPoint>, val filter: Images.Filter, val turns: Int = 0) {
    fun render(maxSide: Int): Bitmap {
        val source = Images.decode(file.readBytes(), maxSide)
        val flat = Images.enhance(Images.straighten(source, corners), filter)
        if (turns % 4 == 0) return flat
        return Bitmap.createBitmap(flat, 0, 0, flat.width, flat.height, Matrix().apply { postRotate(90f * turns) }, true)
    }
}

/**
 * Pages photographed so far. They are kept on disk, because the system often ends the app while the
 * camera is open.
 */
class ScanSession(private val folder: File) {
    private val index = File(folder, "pages.json")
    private val list = mutableStateListOf<ScannedPage>()
    val pages: List<ScannedPage> get() = list

    /** Pictures are being prepared. */
    var working by mutableStateOf(false)

    /** Where the camera app is about to put its photo. */
    var pendingPhoto: File? = null
        private set

    init {
        folder.mkdirs()
        runCatching {
            val o = JSONObject(index.readText())
            val saved = o.getJSONArray("pages")
            for (i in 0 until saved.length()) read(saved.getJSONObject(i))?.let(list::add)
            pendingPhoto = o.optString("photo").takeIf { it.isNotEmpty() }?.let { File(folder, it) }
        }
        val known = list.map { it.file } + index + listOfNotNull(pendingPhoto)
        folder.listFiles()?.filter { it !in known }?.forEach { it.delete() }
    }

    private fun read(o: JSONObject): ScannedPage? {
        val file = File(folder, o.getString("file")).takeIf { it.exists() } ?: return null
        val c = o.getJSONArray("corners")
        val corners = List(4) { PPoint(c.getDouble(it * 2).toFloat(), c.getDouble(it * 2 + 1).toFloat()) }
        val filter = Images.Filter.entries.firstOrNull { it.name == o.getString("filter") } ?: Images.Filter.ORIGINAL
        return ScannedPage(file, corners, filter, o.getInt("turns"))
    }

    private fun save() {
        val pages = JSONArray()
        for (p in list) {
            val corners = JSONArray()
            p.corners.forEach { corners.put(it.x.toDouble()).put(it.y.toDouble()) }
            pages.put(JSONObject().put("file", p.file.name).put("corners", corners).put("filter", p.filter.name).put("turns", p.turns))
        }
        val part = File(folder, "pages.part")
        runCatching {
            part.writeText(JSONObject().put("pages", pages).put("photo", pendingPhoto?.name.orEmpty()).toString())
            part.renameTo(index)
        }
    }

    fun newPhoto(): File = File(folder, "photo-${UUID.randomUUID()}.jpg").also {
        pendingPhoto = it
        save()
    }

    /** The photo the camera was asked for, or null when it took none. */
    fun takePhoto(): File? {
        val photo = pendingPhoto
        pendingPhoto = null
        save()
        return photo?.takeIf { it.length() > 0 }
    }

    /** Prepares a picture: finds the paper and decides whether cleaning up would help. Slow. */
    fun prepare(bytes: ByteArray): ScannedPage {
        val picture = Images.decode(bytes)
        val file = File(folder, "page-${UUID.randomUUID()}.jpg")
        file.writeBytes(Images.encode(picture, quality = 95))
        val corners = Images.findPaper(picture)
        // A photo that is no document stays exactly as it was taken.
        val document = corners != Images.WHOLE || Images.looksLikeDocument(picture)
        return ScannedPage(file, corners, if (document) Images.Filter.DOCUMENT else Images.Filter.ORIGINAL)
    }

    fun add(page: ScannedPage) {
        list += page
        save()
    }

    fun replace(at: Int, page: ScannedPage) {
        list[at] = page
        save()
    }

    fun remove(at: Int) {
        list.removeAt(at).file.delete()
        save()
    }

    fun clear() {
        list.forEach { it.file.delete() }
        list.clear()
        save()
    }
}
