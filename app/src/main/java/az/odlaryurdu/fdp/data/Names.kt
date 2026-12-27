package az.odlaryurdu.fdp.data

import az.odlaryurdu.fdp.word.head
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** Names of documents that come from other apps: some come without an extension, and some say nothing at all. */
object Names {
    private val KNOWN = setOf("pdf", "docx", "docm", "dotx", "dotm", "pptx", "ppsx", "pptm", "ppsm", "potx", "potm", "odt", "odp", "ods", "rtf", "csv", "xlsm", "epub", "cbz", "xps", "oxps", "fb2", "mobi", "txt", "md", "markdown", "html", "htm", "xhtml", "tsv", "svg", "png", "jpg", "jpeg", "tif", "tiff", "doc", "ppt", "pps", "pot", "xlsx", "xltx", "xltm", "xls", "xlt")

    /** Not to be seen, or turning letters around so that a name pretends to have another extension. */
    private val UNSEEN = Regex("""[\u0000-\u001f\u007f\u200e\u200f\u202a-\u202e\u2066-\u2069]""")

    /** What WhatsApp writes in place of the name that the sender gave. */
    private val EMPTY = Regex("""(?i)DOC-\d{8}-WA\d+( ?\(\d+\))?|[0-9a-f]{8}-([0-9a-f]{4}-){3}[0-9a-f]{12}|FDP( ?\(\d+\))?""")

    /** The number of a file in a list of its app. With an extension it is a name that somebody gave. */
    private val NUMBER = Regex("""(?i)([a-z]{2,8}:)?\d+""")

    /** What programs put into a new document. The name of PowerPoint is there in every language. */
    private val NO_TITLE = Regex("""(?i)(untitled|document|doc|presentation|slide|slayd|sənəd|təqdimat|title|başlıq|new|yeni)[\s\d._-]*|.*\bpowerpoint\b.*|.*\btemplate\b.*""")

    private val PATH = Regex("""(?i)^([a-z]:[\\/]|\\\\|file:|https?:|/[^/ ]+/)""")
    private val ENCODED = Regex("%[0-9A-Fa-f]{2}")

    /** The text without such signs. */
    fun honest(text: String) = text.replace(UNSEEN, "")

    fun extension(name: String): String? = name.substringAfterLast('.', "").lowercase().takeIf { it in KNOWN }

    fun withoutExtension(name: String) = if (extension(name) != null) name.substringBeforeLast('.') else name

    /** Whether the name tells nothing about the document. */
    fun saysNothing(name: String) = EMPTY.matches(withoutExtension(name).trim(' ', '.')) || NUMBER.matches(name.trim(' ', '.'))

    /** The name in good order, with [extension] when it has none of its own. */
    fun tidy(name: String, extension: String?): String {
        val clean = honest(name).trim()
        val own = extension(clean)
        val base = withoutExtension(clean).trimEnd(' ', '.').ifEmpty { "FDP" }
        return when {
            own != null -> "$base.${clean.substringAfterLast('.')}"
            extension != null -> "$base.$extension"
            else -> base
        }
    }

    /** The [title] that a document gives itself, if it is fit to be its name. */
    fun fromTitle(title: String): String? {
        var text = title.replace(Regex("""\s+"""), " ").replace(UNSEEN, "").trim().removePrefix("Microsoft Word - ").removePrefix("Microsoft PowerPoint - ")
        // Some programs write where the file was.
        if (PATH.containsMatchIn(text)) text = text.substringAfterLast('/').substringAfterLast('\\')
        if (ENCODED.containsMatchIn(text)) return null
        while (extension(text) != null) text = withoutExtension(text)
        val base = text.trim(' ', '.')
        return base.take(100).trim().takeIf { t -> t.count { it.isLetter() } >= 3 && !NO_TITLE.matches(base) && !saysNothing(base) }
    }

    /** The title that a Word document or a presentation has in its properties. Blocking. */
    fun officeTitle(file: File): String? = try {
        ZipFile(file).use { zip ->
            val part = zip.getEntry("docProps/core.xml") ?: return null
            val text = zip.getInputStream(part).use { it.head(1 shl 16) }.decodeToString()
            Regex("""<dc:title>([^<]*)</dc:title>""").find(text)?.groupValues?.get(1)?.let(::unescape)
        }
    } catch (_: IOException) {
        null
    }

    private fun unescape(text: String) = Regex("""&(#x?[0-9A-Fa-f]{1,6}|lt|gt|quot|apos|amp);""").replace(text) { m ->
        when (val name = m.groupValues[1]) {
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "amp" -> "&"
            else -> (if (name[1] == 'x') name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull())
                ?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) }.orEmpty()
        }
    }
}
