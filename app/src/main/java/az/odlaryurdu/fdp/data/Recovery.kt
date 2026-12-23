package az.odlaryurdu.fdp.data

import org.json.JSONObject
import java.io.File

/**
 * Copies of unsaved work, for when the system ends the app. The document in the reader and the one in the Word
 * editor each have a place of their own, and what is found at the next start is moved out of the way of both: it
 * stays until the user has decided about it.
 */
class Recovery(private val folder: File) {
    /** @property uri empty for a document that has never been saved
     *  @property protected the document had a password, which the copy lacks */
    class Found(val uri: String, val title: String, val protected: Boolean, val file: File) {
        val isWord get() = file.extension == WORD
    }

    /** The copy of the document that is open in one place. */
    inner class Slot(extension: String) {
        val file = File(folder, "document.$extension")

        fun describe(uri: String, title: String, protected: Boolean = false) = infoOf(file).writeText(
            JSONObject().put("uri", uri).put("title", title).put("protected", protected).toString(),
        )

        fun forget() {
            file.delete()
            infoOf(file).delete()
        }

        /** Takes over work that was found and is open again. */
        fun adopt(found: Found) {
            forget()
            if (found.file.renameTo(file)) describe(found.uri, found.title, found.protected)
            infoOf(found.file).delete()
        }

        /** Puts the copy aside for later, like after an end of the app. */
        fun release(): Found? {
            if (!file.exists()) return null
            // Versions up to 1.5.1 had one description for both.
            val info = infoOf(file).takeIf { it.exists() } ?: File(folder, "info.json")
            aside.mkdirs()
            val to = generateSequence(1) { it + 1 }.map { File(aside, "$it.${file.extension}") }.first { !it.exists() }
            return if (info.copyTo(infoOf(to), overwrite = true).exists() && file.renameTo(to)) read(to).also { forget() } else null
        }
    }

    private val aside = File(folder, "found")
    val reader = Slot("pdf")
    val word = Slot(WORD)

    init {
        folder.mkdirs()
    }

    private fun infoOf(file: File) = File(file.path + ".json")

    private fun read(file: File) = runCatching {
        JSONObject(infoOf(file).readText()).let { Found(it.optString("uri"), it.getString("title"), it.optBoolean("protected"), file) }
    }.getOrNull()

    /** What earlier runs left behind. Call once, before anything is opened. */
    fun find(): List<Found> {
        for (slot in listOf(reader, word)) runCatching { slot.release() }
        File(folder, "info.json").delete()
        // The editor opens on top of the reader, so its document comes last.
        return aside.listFiles().orEmpty().filter { it.extension == "pdf" || it.extension == WORD }.mapNotNull(::read).sortedBy { it.isWord }
    }

    fun discard(found: Found) {
        found.file.delete()
        infoOf(found.file).delete()
    }

    private companion object {
        const val WORD = "docx"
    }
}
