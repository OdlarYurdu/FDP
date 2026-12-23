package az.odlaryurdu.fdp.word

import az.odlaryurdu.fdp.engine.word.DocxWriter
import az.odlaryurdu.fdp.engine.word.WordDocument
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** Looks at a Word file before anything opens it. */
object WordFile {
    /** Far more than a real document needs; a small file can claim to hold petabytes. */
    private const val MAX_UNPACKED = 400L * 1024 * 1024
    private const val MAX_XML = 80L * 1024 * 1024
    private const val MAX_ENTRIES = 20_000

    /** A document protected with a password is not a ZIP file but an old compound file. */
    private val COMPOUND = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte())

    fun createBlank(file: File) = file.outputStream().use { DocxWriter(WordDocument.blank()).write(it) }

    fun isWord(file: File): Boolean = try {
        ZipFile(file).use { it.getEntry("word/document.xml") != null }
    } catch (_: IOException) {
        false
    }

    fun isEncrypted(file: File, title: String): Boolean =
        title.endsWith(".docx", ignoreCase = true) && file.inputStream().use { i -> ByteArray(4).also { i.read(it) } }.contentEquals(COMPOUND)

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
                        if (total > MAX_UNPACKED || (size > MAX_XML && entry.name.endsWith(".xml"))) throw IOException("The document is too large")
                    }
                }
            }
        }
    }
}
