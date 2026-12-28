package az.odlaryurdu.fdp.data

import az.odlaryurdu.fdp.engine.DocumentInfo
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Guesses whether an AI made a document, for fun. It looks for what such programs leave behind and for how they like to
 * write. Everything happens on the phone. Nobody can know it for sure, and the screen says so.
 */
object AiCheck {
    enum class Sign { LEFTOVER, NAMED, PICTURE, CODE, NAMES, DASHES, PHRASES, EVEN, WORKED_ON }

    /** @property detail what was found, as it is in the document
     *  @property share how much it says, from 0 to 1; less than 0 speaks for a person */
    class Found(val sign: Sign, val share: Float, val detail: String = "")

    /** @property percent how sure it is that an AI had to do with it
     *  @property isThin whether there was too little to look at */
    class Result(val percent: Int, val found: List<Found>, val isThin: Boolean)

    /** What is known about a document.
     *  @property about what it says about itself, by the kind of what is said
     *  @property names what its shapes are called
     *  @property pictures whether a picture says that it was made by an AI */
    class Facts(val text: String, val about: Map<String, String> = emptyMap(), val names: List<String> = emptyList(), val pictures: Boolean = false)

    fun judge(f: Facts): Result {
        val found = ArrayList<Found>()
        LEFTOVERS.find(f.text)?.let { found += Found(Sign.LEFTOVER, 0.96f, it.value.take(40)) }
        val makers = f.about.filterKeys { it in MAKERS }.values.filter { it.isNotBlank() }
        makers.firstOrNull { NAMED.containsMatchIn(it) }?.let { found += Found(Sign.NAMED, 0.95f, it.take(60)) }
        if (f.pictures) found += Found(Sign.PICTURE, 0.7f)
        val code = makers.firstOrNull { CODE.containsMatchIn(it) }
        if (code != null) found += Found(Sign.CODE, 0.6f, code.take(60))
        val numbered = f.names.count { NUMBERED.matches(it) }
        if (numbered >= 5 && numbered > f.names.size / 2) found += Found(Sign.NAMES, 0.8f, f.names.first { NUMBERED.matches(it) })

        val words = WORD.findAll(f.text).count()
        if (words >= 80) {
            val dashes = f.text.count { it == '—' } * 1000f / words
            if (dashes >= 5) found += Found(Sign.DASHES, if (dashes >= 12) 0.4f else 0.25f, "%.0f / 1000".format(Locale.ROOT, dashes))
            val lower = f.text.lowercase(Locale.ROOT).replace(SPACE, " ")
            val phrases = PHRASES.filter { it in lower }
            val often = phrases.size * 1000f / words.coerceAtLeast(300)
            if (phrases.size >= 3 && often >= 2) found += Found(Sign.PHRASES, (0.12f * phrases.size).coerceAtMost(0.6f), phrases.take(3).joinToString(", "))
            val lengths = f.text.split(END).map { WORD.findAll(it).count() }.filter { it >= 4 }
            if (lengths.size >= 20) {
                val mean = lengths.average()
                val spread = sqrt(lengths.sumOf { (it - mean) * (it - mean) } / lengths.size) / mean
                if (spread < 0.33) found += Found(Sign.EVEN, 0.2f)
            }
        }
        val minutes = f.about["TotalTime"]?.trim()?.toIntOrNull() ?: 0
        val times = f.about["revision"]?.trim()?.toIntOrNull() ?: 0
        if (minutes >= 60 && times >= 5) found += Found(Sign.WORKED_ON, -0.35f, "$minutes min")

        val against = found.filter { it.share < 0 }.fold(1f) { a, x -> a * (1 + x.share) }
        val sure = 1 - found.filter { it.share > 0 }.fold(0.95f) { a, x -> a * (1 - x.share) }
        return Result((sure * against * 100).roundToInt().coerceIn(1, 99), found.sortedByDescending { it.share }, words < 80 && found.isEmpty())
    }

    /** What an Office file since 2007 says. Blocking. */
    @Throws(IOException::class)
    fun facts(file: File): Facts = ZipFile(file).use { zip ->
        var left = MOST_TEXT
        fun read(name: String): String {
            val e = zip.getEntry(name) ?: return ""
            val b = zip.getInputStream(e).use { i ->
                val out = ByteArray(minOf(left, 4 shl 20))
                var n = 0
                while (n < out.size) n += i.read(out, n, out.size - n).takeIf { it > 0 } ?: break
                out.copyOf(n)
            }
            left -= b.size
            return b.decodeToString()
        }
        val all = zip.entries().asSequence().take(20_000).map { it.name }.toList()
        val about = HashMap<String, String>()
        for (part in listOf("docProps/core.xml", "docProps/app.xml")) for (m in ABOUT.findAll(read(part))) about[m.groupValues[1]] = plain(m.groupValues[2])
        val text = StringBuilder()
        val names = ArrayList<String>()
        for (part in all.filter(PARTS::matches).take(600)) {
            if (left <= 0) break
            val xml = read(part)
            if (part.startsWith("ppt/")) SHAPE.findAll(xml).forEach { if (names.size < 5000) names += it.groupValues[1] }
            for (m in TEXT.findAll(xml)) if (m.value[1] == '/') text.append('\n') else text.append(plain(m.groupValues[1]))
            text.append('\n')
        }
        val pictures = all.filter { "/media/" in it && PICTURE.containsMatchIn(it) }.take(60).any { name ->
            val head = zip.getInputStream(zip.getEntry(name)).use { i -> ByteArray(256 * 1024).let { b -> var n = 0; while (n < b.size) n += i.read(b, n, b.size - n).takeIf { it > 0 } ?: break; String(b, 0, n, Charsets.ISO_8859_1) } }
            "trainedAlgorithmicMedia" in head
        }
        Facts(text.toString(), about, names, pictures)
    }

    fun facts(info: DocumentInfo, text: String) = Facts(text, mapOf("creator" to info.author, "Application" to info.creator, "producer" to info.producer, "keywords" to info.keywords))

    private fun plain(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    private const val MOST_TEXT = 24 shl 20
    /** The title and the like are the words of the author, who may write about AI. */
    private val MAKERS = setOf("creator", "lastModifiedBy", "description", "Application", "producer", "keywords", "Company")
    private val ABOUT = Regex("""<(?:\w+:)?(creator|lastModifiedBy|description|keywords|Application|Company|TotalTime|revision)\b[^>]*>([^<]{0,500})<""")
    private val PARTS = Regex("""ppt/slides/slide\d+\.xml|ppt/notesSlides/notesSlide\d+\.xml|word/document\d*\.xml|xl/sharedStrings\.xml""")
    private val SHAPE = Regex("""<p:cNvPr\b[^>]*?\bname="([^"]{1,80})"""")
    private val TEXT = Regex("""<(?:a:|w:)?t(?: [^>]*)?>([^<]*)<|</(?:a:p|w:p|si)>""")
    private val PICTURE = Regex("""\.(png|jpe?g|webp)$""", RegexOption.IGNORE_CASE)
    private val WORD = Regex("""\p{L}[\p{L}'’-]*""")
    private val SPACE = Regex("""\s+""")
    private val END = Regex("""[.!?]+\s|\n""")
    /** What gets into a document when an answer is copied from a chat. */
    private val LEFTOVERS = Regex(""":?contentReference\[oaicite|oaicite:\d|utm_source=(?:chatgpt|openai|copilot|claude|perplexity)[.\w]*|\bturn\d+(?:search|view|file)\d+|as an ai (?:language )?model|as a large language model|【\d+†[^】]*】""", RegexOption.IGNORE_CASE)
    private val NAMED = Regex("""\b(?:claude|anthropic|chatgpt|openai|gpt-?\d\w*|gemini|copilot|deepseek|perplexity|midjourney|gamma(?:\.app)?|beautiful\.ai|tome\.app|slidesai|manus)\b""", RegexOption.IGNORE_CASE)
    /** Hardly anybody writes documents with these by hand. */
    private val CODE = Regex("""pptxgenjs|python-pptx|python-docx|\bdocx\.?js\b|openpyxl|xlsxwriter|reportlab|jspdf|pdf-lib|pypdf|\bfpdf|weasyprint|wkhtmltopdf|headlesschrome|puppeteer|playwright""", RegexOption.IGNORE_CASE)
    /** PowerPoint says "TextBox 3" or "Title 1"; a program that only counts says this. */
    private val NUMBERED = Regex("""(?:Text|Shape|Image|Table|Chart) \d+""")
    private val PHRASES = listOf(
        "delve", "tapestry", "testament to", "ever-evolving", "fast-paced", "seamless", "pivotal", "underscore", "multifaceted", "it's important to note", "it is important to note", "crucial role", "vital role", "in today's",
        "unlock", "harness", "holistic", "realm of", "game-changer", "cutting-edge", "robust", "not just", "not only", "fostering", "navigating the", "landscape of", "in conclusion", "key takeaway", "comprehensive", "leverag",
        "mühüm rol oyna", "müasir dövrdə", "günümüzdə", "qeyd etmək vacibdir", "ayrılmaz hissəsi", "yeni imkanlar aç", "təkcə", "getdikcə artan", "xüsusi əhəmiyyət kəsb", "bir sözlə", "nəticə olaraq", "əhəmiyyətli dərəcədə",
    )
}
