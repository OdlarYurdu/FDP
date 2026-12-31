package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.KnownProblem
import az.odlaryurdu.fdp.R
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.lang.ref.SoftReference
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** The files that a document of Office since 2007 is made of. */
internal class ZipParts(private val file: File) {
    /** Letters that can still be unpacked. A small file can claim to hold petabytes. */
    private var left = MOST_UNPACKED

    /** For the next part of the work. */
    fun renew() { left = MOST_UNPACKED }

    class Link(val type: String, val path: String, val outside: Boolean)

    /** Some programs write the names of the parts as on Windows, or in small letters only. */
    @Volatile private var plain: Map<String, String>? = null

    private fun entry(zip: ZipFile, path: String): ZipEntry? {
        zip.getEntry(path)?.let { return it }
        fun plain(name: String) = name.replace('\\', '/').trimStart('/').lowercase()
        val all = plain ?: zip.entries().asSequence().take(MOST_PARTS).associate { plain(it.name) to it.name }.also { plain = it }
        return all[plain(path)]?.let(zip::getEntry)
    }

    fun open(zip: ZipFile, path: String?, knows: (String) -> Boolean = { it.startsWith("cx") }): XmlScanner? {
        val entry = entry(zip, path ?: return null) ?: return null
        return XmlScanner(object : FilterInputStream(zip.getInputStream(entry)) {
            override fun read(): Int = super.read().also { if (it >= 0) used(1) }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) used(it) }
            private fun used(n: Int) {
                left -= n
                if (left < 0) throw KnownProblem(R.string.too_heavy)
            }
        }, knows)
    }

    fun links(zip: ZipFile, of: String): Map<String, Link> {
        val folder = of.substringBeforeLast('/', "")
        val all = HashMap<String, Link>()
        open(zip, (if (folder.isEmpty()) "" else "$folder/") + "_rels/" + of.substringAfterLast('/') + ".rels")?.use { xml ->
            xml.begin()
            xml.inside {
                val target = xml.attr("Target").orEmpty()
                val outside = xml.attr("TargetMode") == "External"
                all[xml.attr("Id").orEmpty()] = Link(xml.attr("Type").orEmpty(), if (outside) target else resolve(folder, target), outside)
            }
        }
        return all
    }

    private fun resolve(folder: String, target: String): String {
        if (target.startsWith("/")) return target.drop(1)
        val path = ArrayList(folder.split('/').filter { it.isNotEmpty() })
        for (step in target.split('/')) if (step == "..") path.removeLastOrNull() else if (step != "." && step.isNotEmpty()) path += step
        return path.joinToString("/")
    }

    /** Of a picture, whenever it is looked at. */
    fun bytes(path: String): ByteArray? = synchronized(held) { held[path]?.get() } ?: read(path)?.also { synchronized(held) { held[path] = SoftReference(it) } }

    /** The same picture is often on many pages. */
    private val held = HashMap<String, SoftReference<ByteArray>>()

    private fun read(path: String): ByteArray? = try {
        ZipFile(file).use { zip ->
            val entry = entry(zip, path)
            if (entry == null || entry.size > MOST_PICTURE) null else zip.getInputStream(entry).use { it.upTo(MOST_PICTURE) }
        }
    } catch (_: IOException) {
        null
    }

    private companion object {
        const val MOST_UNPACKED = 400L * 1024 * 1024
        const val MOST_PARTS = 20_000
        const val MOST_PICTURE = 60 * 1024 * 1024
    }
}
