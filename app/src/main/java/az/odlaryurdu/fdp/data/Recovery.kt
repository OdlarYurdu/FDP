package az.odlaryurdu.fdp.data

import az.odlaryurdu.fdp.word.SLIDES_TYPES
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Copies of unsaved work, for when the system ends the app. Every document in the reader and the one in the Word
 * editor have a place of their own, and what is found at the next start is moved out of the way of all of them: it
 * stays until the user has decided about it.
 */
class Recovery(private val folder: File) {
    /** @property uri empty for a document that has never been saved
     *  @property protected the document had a password, which the copy lacks
     *  @property bookmarks where they are now, when pages have moved */
    class Found(val uri: String, val title: String, val protected: Boolean, val bookmarks: List<Bookmark>?, val file: File) {
        val isWord get() = file.extension == WORD
        val isSlides get() = file.extension == SLIDES
        /** Opens over the document in the reader. */
        val isOffice get() = isWord || isSlides
    }

    /** The copy of the document that is open in one place. */
    inner class Slot(name: String) {
        val file = File(folder, name)

        /** Call before the copy is written: a copy without a description has lost its name and place. */
        fun describe(uri: String, title: String, protected: Boolean = false, bookmarks: List<Bookmark>? = null) {
            val part = File(infoOf(file).path + ".part")
            part.writeText(JSONObject().put("uri", uri).put("title", title).put("protected", protected).put("bookmarks", bookmarks?.toJson()).toString())
            if (!part.renameTo(infoOf(file))) throw IOException("The description could not be written")
        }

        fun forget() {
            file.delete()
            infoOf(file).delete()
            // Left behind when the app ended while it was being written.
            File(file.path + ".part").delete()
        }

        /** Takes over work that was found and is open again. */
        fun adopt(found: Found) {
            forget()
            describe(found.uri, found.title, found.protected, found.bookmarks)
            if (found.file.renameTo(file)) infoOf(found.file).delete() else infoOf(file).delete()
        }

        /** Puts the copy aside for later, like after an end of the app. */
        fun release(): Found? {
            if (!file.exists()) return null
            // Versions up to 1.5.1 had one description for both.
            val info = infoOf(file).takeIf { it.exists() } ?: File(folder, "info.json")
            val to = free(file.extension)
            // Work without a description is still work.
            runCatching { info.copyTo(infoOf(to), overwrite = true) }
            if (!file.renameTo(to)) {
                infoOf(to).delete()
                return null
            }
            infoOf(file).delete()
            return read(to)
        }
    }

    private val aside = File(folder, "found")
    val reader = Slot("document.pdf")
    val word = Slot("document.$WORD")
    val slides = Slot("document.$SLIDES")

    /** A place for one more document in the reader, beside those that are [taken]. */
    fun place(taken: Collection<Slot>): Slot =
        if (reader !in taken) reader else generateSequence(2) { it + 1 }.map { "document-$it.pdf" }.first { name -> taken.none { it.file.name == name } }.let(::Slot)

    init {
        folder.mkdirs()
    }

    private fun infoOf(file: File) = File(file.path + ".json")

    /** A copy whose description is lost or damaged comes back as a new document. */
    private fun read(file: File): Found {
        val info = runCatching { JSONObject(infoOf(file).readText()) }.getOrDefault(JSONObject())
        return Found(info.optString("uri"), info.optString("title").ifBlank { "FDP.${file.extension}" }, info.optBoolean("protected"), runCatching { info.optJSONArray("bookmarks")?.toBookmarks() }.getOrNull(), file)
    }

    /** What earlier runs left behind. Call once, before anything is opened. */
    fun find(): List<Found> {
        for (file in folder.listFiles().orEmpty()) if (COPY.matches(file.name)) runCatching { Slot(file.name).release() }
        File(folder, "info.json").delete()
        // The editor opens on top of the reader, so its document comes last.
        return aside.listFiles().orEmpty().filter { it.extension in setOf("pdf", WORD, SLIDES) }.map(::read).sortedBy { it.isOffice }
    }

    /** Moves [file] to where the next start finds it and offers it as a document without a place, unless it is [drop]ped before. */
    fun keep(file: File, title: String): File? {
        val extension = title.substringAfterLast('.').lowercase().let { if (it in SLIDES_TYPES) SLIDES else it }
        if (extension !in setOf("pdf", WORD, SLIDES)) return null
        val to = free(extension)
        infoOf(to).writeText(JSONObject().put("title", title).toString())
        // Moving takes no space, and there may be none.
        if (!file.renameTo(to)) runCatching { file.copyTo(to) }.onFailure { drop(to) }.getOrThrow()
        return to
    }

    fun drop(kept: File) {
        kept.delete()
        infoOf(kept).delete()
    }

    private fun free(extension: String): File {
        aside.mkdirs()
        return generateSequence(1) { it + 1 }.map { File(aside, "$it.$extension") }.first { !it.exists() }
    }

    fun discard(found: Found) = drop(found.file)

    private companion object {
        const val WORD = "docx"
        const val SLIDES = "pptx"
        val COPY = Regex("""document(-\d+)?\.(pdf|docx|pptx)""")
    }
}
