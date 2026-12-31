package az.odlaryurdu.fdp.word

import az.odlaryurdu.fdp.KnownProblem
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.word.DocxWriter
import az.odlaryurdu.fdp.engine.word.WordDocument
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

const val DOCX_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

/** What Word wrote before 2007 (.doc). FDP reads it and never writes it. */
const val OLD_WORD_TYPE = "application/msword"

/** What PowerPoint wrote before 2007, and its extensions: presentations, shows and templates. They are read and never written, too. */
const val OLD_SLIDES_TYPE = "application/vnd.ms-powerpoint"
val OLD_SLIDES = setOf("ppt", "pps", "pot")

/** Presentations by their extensions. They differ only in what PowerPoint does first; macros never run here. Android writes all types in small letters. */
val SLIDES_TYPES = mapOf(
    "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "ppsx" to "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
    "pptm" to "application/vnd.ms-powerpoint.presentation.macroenabled.12",
    "ppsm" to "application/vnd.ms-powerpoint.slideshow.macroenabled.12",
    "potx" to "application/vnd.openxmlformats-officedocument.presentationml.template",
    "potm" to "application/vnd.ms-powerpoint.template.macroenabled.12",
)

/** The first [size] bytes, or all if there are fewer. */
internal fun InputStream.head(size: Int): ByteArray {
    val start = ByteArray(size)
    var n = 0
    while (n < size) n += read(start, n, size - n).takeIf { it > 0 } ?: break
    return start.copyOf(n)
}

/** Looks at a Word document or a presentation before anything opens it. */
object WordFile {
    /** Far more than a real document needs; a small file can claim to hold petabytes. */
    const val MAX_UNPACKED = 400L * 1024 * 1024
    private const val MAX_XML = 80L * 1024 * 1024
    private const val MAX_DRAWING = 32L * 1024 * 1024
    private const val MAX_ENTRIES = 20_000
    private const val MAIN = "word/document.xml"

    /** Films in presentations are not unpacked, see word/src/slides.js. */
    private val FILM = Regex("""(?i)ppt/media/.*\.(mp4|m4v|mov|avi|wmv|asf|mpe?g|mpg|mkv|webm|3gp|flv|swf|ogv|ogg|mp3|m4a|aac|wav|wma|aiff?|mid|midi)""")

    /** A document protected with a password is not a ZIP file but an old compound file. */
    private val COMPOUND = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte())

    fun createBlank(file: File) = file.outputStream().use { DocxWriter(WordDocument.blank()).write(it) }

    fun isWord(file: File): Boolean = try {
        ZipFile(file).use { mainPart(it) != null }
    } catch (_: IOException) {
        false
    }

    /** A PowerPoint presentation. */
    fun isSlides(file: File): Boolean = try {
        ZipFile(file).use { it.getEntry("ppt/presentation.xml") != null }
    } catch (_: IOException) {
        false
    }

    /** The extension a presentation must have: PowerPoint refuses one whose name says something else than its contents. */
    fun slidesExtension(file: File): String = ZipFile(file).use { zip ->
        val text = zip.getEntry("[Content_Types].xml")?.let { e -> zip.getInputStream(e).use { it.head(1 shl 20) }.decodeToString().lowercase() }.orEmpty()
        SLIDES_TYPES.entries.firstOrNull { (_, type) -> "\"" + type.removeSuffix(".12") + ".main+xml\"" in text }?.key ?: "pptx"
    }

    /** Where the text of the document is. Word on the web calls it "document2.xml" and the like. */
    private fun mainPart(zip: ZipFile): String? {
        if (zip.getEntry(MAIN) != null) return MAIN
        val links = zip.getEntry("_rels/.rels") ?: return null
        // The size a file claims to have means nothing.
        val text = zip.getInputStream(links).use { it.head(1 shl 16) }.decodeToString()
        val link = Regex("""<Relationship\s[^>]*>""").findAll(text).map { it.value }.firstOrNull { it.contains("/relationships/officeDocument\"") } ?: return null
        val name = Regex("""\sTarget="/?(word/[^"/]+\.xml)"""").find(link)?.groupValues?.get(1)
        return name?.takeIf { zip.getEntry(it) != null }
    }

    /** Gives the main part its usual name, the only one the editor looks for. To be called after [check]. */
    @Throws(IOException::class)
    fun useUsualNames(file: File) {
        val part = File(file.path + ".part")
        try {
            ZipFile(file).use { zip ->
                val main = mainPart(zip) ?: return
                if (main == MAIN) return
                val links = "word/_rels/${main.substringAfter('/')}.rels"
                ZipOutputStream(part.outputStream().buffered()).use { out ->
                    for (entry in zip.entries()) {
                        val name = when (entry.name) { main -> MAIN; links -> "word/_rels/document.xml.rels"; else -> entry.name }
                        out.putNextEntry(ZipEntry(name))
                        zip.getInputStream(entry).use { input ->
                            if (name == "[Content_Types].xml" || name == "_rels/.rels") {
                                out.write(input.readBytes().decodeToString().replace("$main\"", "$MAIN\"").encodeToByteArray())
                            } else input.copyTo(out)
                        }
                    }
                }
            }
            if (!part.renameTo(file)) throw IOException("The document could not be prepared")
        } finally {
            part.delete()
        }
    }

    /**
     * Writes [source] to [target] with other contents for some of its parts. Films were not looked at by [check]. A real one
     * hardly gets smaller in a ZIP file, so together they may only unpack to a few times the size of the whole file.
     */
    @Throws(IOException::class)
    fun replaceParts(source: File, target: File, parts: Map<String, String>) = ZipFile(source).use { zip ->
        // What came from a page must not bring in anything new.
        if (parts.keys.any { zip.getEntry(it) == null }) throw IOException("No such part")
        var left = MAX_UNPACKED + 4 * source.length()
        val buffer = ByteArray(1 shl 16)
        ZipOutputStream(target.outputStream().buffered()).use { out ->
            for (entry in zip.entries()) {
                out.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                val other = parts[entry.name]
                if (other != null) out.write(other.toByteArray())
                else zip.getInputStream(entry).use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        left -= n
                        if (left < 0) throw KnownProblem(R.string.too_heavy)
                        out.write(buffer, 0, n)
                    }
                }
            }
        }
    }

    fun isEncrypted(file: File, title: String): Boolean = title.endsWith(".docx", ignoreCase = true) && isCompound(file)

    /** Either protected with a password or in the format from before 2007. */
    fun isCompound(file: File): Boolean = file.inputStream().use { it.head(4) }.contentEquals(COMPOUND)

    /** The drawings of Windows in the document. No page can show these as they are. */
    fun drawings(file: File): List<String> = try {
        ZipFile(file).use { zip -> zip.entries().asSequence().map { it.name }.filter(DRAWING::matches).take(2000).toList() }
    } catch (_: IOException) {
        emptyList()
    }

    /** One of the [drawings]. */
    @Throws(IOException::class)
    fun drawing(file: File, name: String): ByteArray = ZipFile(file).use { zip ->
        // In a small file there can be a drawing that would fill the whole memory.
        val entry = zip.getEntry(name)?.takeIf { it.size in 0..MAX_DRAWING } ?: throw IOException("No drawing")
        zip.getInputStream(entry).use { it.head(entry.size.toInt()) }
    }

    private val DRAWING = Regex("""word/media/[^/]+\.(emf|wmf)""", RegexOption.IGNORE_CASE)

    /** Whether anything in the document is an equation. One that cannot be looked into may have some. */
    fun hasEquations(file: File): Boolean = try {
        val mark = "<m:oMath".toByteArray()
        ZipFile(file).use { zip ->
            zip.entries().asSequence().filter { it.name.startsWith("word/") && it.name.endsWith(".xml") }.any { entry ->
                zip.getInputStream(entry).buffered(1 shl 16).use { input ->
                    var matched = 0
                    while (matched < mark.size) {
                        val b = input.read()
                        if (b < 0) break
                        matched = if (b == mark[matched].toInt()) matched + 1 else if (b == mark[0].toInt()) 1 else 0
                    }
                    matched == mark.size
                }
            }
        }
    } catch (_: IOException) {
        true
    }

    /** Refuses files made to fill up the memory. The real sizes count, not the ones the file claims. */
    @Throws(IOException::class)
    fun check(file: File) {
        val word = isWord(file)
        // The usual parts of both are in it: it opens as a Word document, and then nothing is left out.
        val slides = !word && isSlides(file)
        if (!slides && !word) return
        ZipFile(file).use { zip ->
            if (zip.size() > MAX_ENTRIES) throw IOException("Too many parts")
            var total = 0L
            val buffer = ByteArray(1 shl 16)
            for (entry in zip.entries()) {
                if (slides && FILM.matches(entry.name)) continue
                var size = 0L
                zip.getInputStream(entry).use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        size += n
                        total += n
                        if (total > MAX_UNPACKED || (size > MAX_XML && (entry.name.endsWith(".xml") || entry.name.endsWith(".rels")))) throw KnownProblem(R.string.too_heavy)
                    }
                }
            }
        }
    }
}
