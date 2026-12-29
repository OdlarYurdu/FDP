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
 *
 * What is said about the style was measured on 17,000 texts by people and 12,000 by AIs (the collection
 * multi_domain_ai_human_text, papers from Turkey, the Azerbaijani Wikipedia). It is made so that it rarely blames a person,
 * and therefore misses much. A model that had learned from all words found more, but took one in nine English papers by
 * Turkish authors for the work of a machine, so there is none.
 */
object AiCheck {
    enum class Sign { LEFTOVER, NAMED, CHAT, PICTURE, CODE, NAMES, MARKDOWN, HIDDEN, DASHES, PHRASES, EVEN, WORKED_ON }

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
        // A small İ is an i with a dot of its own.
        val lower = f.text.lowercase(Locale.ROOT).replace("\u0307", "").replace(SPACE, " ").replace('’', '\'')
        CHAT.find(lower)?.let { found += Found(Sign.CHAT, 0.75f, it.value.take(60)) }
        if (f.pictures) found += Found(Sign.PICTURE, 0.7f)
        val code = makers.firstOrNull { CODE.containsMatchIn(it) }
        if (code != null) found += Found(Sign.CODE, 0.6f, code.take(60))
        val numbered = f.names.count { NUMBERED.matches(it) }
        if (numbered >= 5 && numbered > f.names.size / 2) found += Found(Sign.NAMES, 0.8f, f.names.first { NUMBERED.matches(it) })

        MARKDOWN.findAll(f.text).take(3).toList().let { if (it.size == 3) found += Found(Sign.MARKDOWN, 0.6f, it[0].value.trim().take(40)) }
        if (HIDDEN.findAll(f.text).take(3).count() == 3) found += Found(Sign.HIDDEN, 0.4f)

        val words = WORD.findAll(f.text).count()
        if (words >= 80) {
            // In Azerbaijani and many other languages a long dash is as common as a comma.
            val isEnglish = ENGLISH.findAll(lower).count() > words * 0.08f
            val dashes = f.text.count { it == '—' }
            val often = dashes * 1000f / words
            if (isEnglish && dashes >= 3 && often >= 5) found += Found(Sign.DASHES, if (often >= 10) 0.3f else 0.2f, "%.0f / 1000".format(Locale.ROOT, often))
            val strong = if (isEnglish) STRONG.filter { it in lower } else emptyList()
            val weak = (if (isEnglish) WEAK else AZERBAIJANI).filter { it in lower }
            val points = strong.size * 2 + weak.size
            val least = if (isEnglish) 4 else 3
            val dense = points * 1000f / words.coerceAtLeast(300)
            if (points >= least && dense >= 3) found += Found(Sign.PHRASES, if (points > least && dense >= 5) 0.6f else 0.4f, (strong + weak).take(4).joinToString(", "))
            // Lines say nothing about sentences: in a PDF they all are as long as the page is wide.
            val lengths = f.text.split(END).map { WORD.findAll(it).count() }.filter { it in 4..90 }
            if (lengths.size >= 20) {
                val mean = lengths.average()
                val spread = sqrt(lengths.sumOf { (it - mean) * (it - mean) } / lengths.size) / mean
                if (spread < 0.28) found += Found(Sign.EVEN, 0.3f)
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
            MADE.containsMatchIn(head)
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
    private val END = Regex("""[.!?…]+["')\]”»]*\s""")
    private val ENGLISH = Regex("""\b(?:the|of|and|to|in|is|that)\b""")
    /** What programs that make pictures write into them. */
    private val MADE = Regex("""trainedAlgorithmicMedia|Made with Google AI|Steps: \d+, Sampler""")
    /** What gets into a document when an answer is copied from a chat. */
    private val LEFTOVERS = Regex(""":?contentReference\[oaicite|oaicite:\d|utm_source=(?:chatgpt|openai|copilot|claude|perplexity)[.\w]*|\bturn\d+(?:search|view|file)\d+|as an ai (?:language )?model|as a large language model|【\d+†[^】]*】|referrer=grok\.com|\[cite_start]|\[cite: ?\d+(?:, ?\d+)*]""", RegexOption.IGNORE_CASE)
    /** Claude is also what people are called. */
    private val NAMED = Regex("""^claude$|\bclaude (?:ai|code|opus|sonnet|haiku|\d)|\b(?:anthropic|chatgpt|openai|gpt-?\d\w*|gemini|copilot|deepseek|perplexity|midjourney|gamma(?:\.app)?|beautiful\.ai|tome\.app|slidesai|notebooklm|genspark|manus\.im)\b""", RegexOption.IGNORE_CASE)
    /** An AI that speaks to whom it writes for, in small letters. */
    private val CHAT = Regex(
        """as of my last (?:knowledge|training|update)|my knowledge cutoff|would you like me to|let me know if you(?:'d| would) like (?:me|any|further|more)|(?:certainly|sure|absolutely|of course)! (?:here|below)""" +
            """|here(?:'s| is) (?:a|an|the|your) (?:revised|polished|rewritten|improved|expanded|refined) (?:version|draft)|i(?:'m| am) sorry, but (?:i can(?:'t|not)|as an)|feel free to (?:adjust|customi[sz]e|tweak)""" +
            """|(?:süni intellekt|dil) modeli (?:kimi|olaraq) mən|(?:yapay zeka|dil) modeli olarak|istəsəniz,? [^.!?]{0,80}(?:hazırlaya|yaza|edə|verə|qura) bilərəm|isterseniz,? [^.!?]{0,80}(?:hazırlayabilirim|yazabilirim|yapabilirim)""",
    )
    /** Signs for bold words and headings that no office program knows. */
    private val MARKDOWN = Regex("""\*\*[^*\n]{2,80}\*\*|(?m:^#{2,4} \S.{0,60})""")
    /** Spaces that nobody types, in the middle of words of Latin letters. */
    private val HIDDEN = Regex("""(?<=\p{IsLatin})[\u202F\u200B\u2060](?=\p{IsLatin})""")
    /** Hardly anybody writes documents with these by hand. The person made the template of python-pptx. */
    private val CODE = Regex("""pptxgenjs|python-pptx|^steve canny$|python-docx|\bdocx\.?js\b|openpyxl|xlsxwriter|reportlab|jspdf|pdf-lib|pypdf|\bfpdf|weasyprint|wkhtmltopdf|headlesschrome|puppeteer|playwright""", RegexOption.IGNORE_CASE)
    /** PowerPoint says "TextBox 3", "Title 1" or "Chart 2"; a program that only counts says this. */
    private val NUMBERED = Regex("""(?:Text|Shape|Image) \d+""")
    /** AIs use these at least eight times as often as people do, whatever they write about. */
    private val STRONG = listOf(
        "delve", "tapestry of", "testament to", "pivotal", "underscores the", "underscoring", "important to remember", "fostering a", "fosters", "navigating the", "landscape of", "rich history", "profound impact", "intricate", "complexities",
        "sense of community", "valuable insights", "continues to evolve", "unwavering", "tirelessly", "reminder that", "resonate", "align with", "meticulous", "nestled", "stands as", "glimpse into", "grappling with", "indelible", "nuanced", "comprehensive overview", "thought-provoking", "captivating",
    )
    /** And these five times as often. */
    private val WEAK = listOf(
        "ever-evolving", "multifaceted", "game-changer", "key takeaway", "highlighting the", "crucial for", "serves as a", "reminder of", "deeper understanding", "diverse range of", "broader", "shift towards", "vibrant",
        "plays a vital", "can significantly", "mitigate", "technological advancements", "advocating for", "while maintaining", "leveraging", "has emerged as", "societal", "cannot be overstated", "paving the way", "at its core", "poised to", "empower", "groundbreaking", "holistic approach",
    )
    /** Of these it is only known that people rarely use three of them in one text. */
    private val AZERBAIJANI = listOf(
        "mühüm rol oyna", "müasir dövrdə", "günümüzdə", "qeyd etmək vacibdir", "ayrılmaz hissəsi", "yeni imkanlar aç", "təkcə", "getdikcə artan", "xüsusi əhəmiyyət kəsb", "bir sözlə", "nəticə olaraq", "əhəmiyyətli dərəcədə",
    )
}
