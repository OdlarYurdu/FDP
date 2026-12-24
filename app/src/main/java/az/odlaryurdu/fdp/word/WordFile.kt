package az.odlaryurdu.fdp.word

import az.odlaryurdu.fdp.engine.word.DocxWriter
import az.odlaryurdu.fdp.engine.word.WordDocument
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Looks at a Word file before anything opens it. */
object WordFile {
    /** Far more than a real document needs; a small file can claim to hold petabytes. */
    private const val MAX_UNPACKED = 400L * 1024 * 1024
    private const val MAX_XML = 80L * 1024 * 1024
    private const val MAX_ENTRIES = 20_000
    private const val MAIN = "word/document.xml"

    /** A document protected with a password is not a ZIP file but an old compound file. */
    private val COMPOUND = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte())

    fun createBlank(file: File) = file.outputStream().use { DocxWriter(WordDocument.blank()).write(it) }

    fun isWord(file: File): Boolean = try {
        ZipFile(file).use { mainPart(it) != null }
    } catch (_: IOException) {
        false
    }

    /** Where the text of the document is. Word on the web calls it "document2.xml" and the like. */
    private fun mainPart(zip: ZipFile): String? {
        if (zip.getEntry(MAIN) != null) return MAIN
        val links = zip.getEntry("_rels/.rels") ?: return null
        // The size a file claims to have means nothing.
        val start = ByteArray(1 shl 16)
        var size = 0
        zip.getInputStream(links).use { input -> while (size < start.size) size += input.read(start, size, start.size - size).takeIf { it > 0 } ?: break }
        val text = String(start, 0, size)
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

    fun isEncrypted(file: File, title: String): Boolean =
        title.endsWith(".docx", ignoreCase = true) && file.inputStream().use { i -> ByteArray(4).also { i.read(it) } }.contentEquals(COMPOUND)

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
        if (!isWord(file)) return
        ZipFile(file).use { zip ->
            if (zip.size() > MAX_ENTRIES) throw IOException("Too many parts")
            var total = 0L
            val buffer = ByteArray(1 shl 16)
            for (entry in zip.entries()) {
                var size = 0L
                zip.getInputStream(entry).use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        size += n
                        total += n
                        if (total > MAX_UNPACKED || (size > MAX_XML && (entry.name.endsWith(".xml") || entry.name.endsWith(".rels")))) throw IOException("The document is too large")
                    }
                }
            }
        }
    }
}
