package az.odlaryurdu.fdp.reader

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/** Something to say in one go, with the place of each of its letters in the text of the page. */
class Sentence(val text: String, private val from: IntArray, val endsParagraph: Boolean) {
    val whole get() = from.first()..from.last()
    fun placeOf(start: Int, end: Int): IntRange? = if (start in from.indices && end in start + 1..from.size) from[start]..from[end - 1] else null
}

/** Reads the document aloud, sentence by sentence, turning pages as it goes. */
class Speech(private val context: Context, private val scope: CoroutineScope) {
    enum class State { OFF, STARTING, PLAYING, PAUSED }

    /** What is being said: places in the text of [page]. The [word] is known only if the voice tells it. */
    class Said(val page: Int, val sentence: IntRange, val word: IntRange?)

    /** Where the text comes from, and what shows how far it has been read. */
    interface Source {
        suspend fun textOf(page: Int): String
        /** Where in the text of the first page to begin. */
        suspend fun beginOf(page: Int): Int
        /** Null at the end. */
        fun show(said: Said?)
        fun fail()
    }

    var state by mutableStateOf(State.OFF)
        private set

    private var tts: TextToSpeech? = null
    private var ready = false
    private var page = 0
    private var sentences: List<Sentence> = emptyList()
    private var index = 0
    private var run = 0
    /** Sentences in a row that the engine could not say. */
    private var failures = 0
    private var rate = 1f
    private var lastPage = 0
    private var part: IntRange? = null
    private var source: Source? = null

    /** Reads [pages], or only a [part] of the text of the first of them. */
    fun read(pages: IntRange, rate: Float, source: Source, part: IntRange? = null) {
        this.source?.show(null)
        this.source = source
        this.part = part
        lastPage = if (part != null) pages.first else pages.last
        begin(rate) { loadPage(pages.first, isFirst = true) }
    }

    private fun begin(rate: Float, then: suspend () -> Unit) {
        val mine = ++run
        failures = 0
        tts?.stop()
        this.rate = rate
        state = State.STARTING
        if (ready) {
            scope.launch { then() }
            return
        }
        tts?.shutdown()
        tts = TextToSpeech(context) { status ->
            scope.launch {
                // Starting can take seconds, and meanwhile it may have been stopped or begun anew.
                if (mine != run) return@launch
                if (status != TextToSpeech.SUCCESS) return@launch fail()
                ready = true
                tts?.setOnUtteranceProgressListener(listener)
                then()
            }
        }
    }

    /** The system may have ended the engine for good, so the next attempt begins with a new one. */
    private fun fail() {
        shutdown()
        source?.fail()
    }

    private suspend fun loadPage(from: Int, isFirst: Boolean = false) {
        val mine = run
        val source = source ?: return
        for (p in from..lastPage) {
            val whole = source.textOf(p)
            val part = part?.takeIf { it.last < whole.length }
            val text = if (part != null) sentences(whole.substring(part), part.first) else sentences(whole)
            val begin = if (isFirst && p == from && part == null) source.beginOf(p) else 0
            if (mine != run) return
            if (text.isEmpty()) continue
            page = p
            sentences = text
            index = text.indexOfFirst { it.whole.last >= begin }.coerceAtLeast(0)
            speak()
            return
        }
        stop()
    }

    private fun speak() {
        val sentence = sentences.getOrNull(index) ?: return advancePage()
        val text = sentence.text
        val engine = tts ?: return
        val locale = languageOf(text)
        if (engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) engine.language = locale
        if (!keepLocal(engine, locale)) return fail()
        engine.setSpeechRate(rate * CALM)
        state = State.PLAYING
        source?.show(Said(page, sentence.whole, null))
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "$run:$index") == TextToSpeech.ERROR) fail()
    }

    /** Some voices send the text to their maker. Only those that work on the phone itself may read a document. */
    private fun keepLocal(engine: TextToSpeech, locale: Locale): Boolean {
        // An engine that names no voice may use any, so it is given one.
        val now = engine.voice
        if (now != null && !now.isNetworkConnectionRequired) return true
        val language = (now?.locale ?: locale).language
        val local = engine.voices.orEmpty().filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
        val voice = local.filter { it.locale.language == language }.maxByOrNull { it.quality } ?: engine.defaultVoice?.takeIf { it in local } ?: return false
        return engine.setVoice(voice) == TextToSpeech.SUCCESS
    }

    private fun advancePage() {
        scope.launch { loadPage(page + 1) }
    }

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(id: String?) = Unit
        override fun onDone(id: String?) = goOn(id, said = true)

        private fun goOn(id: String?, said: Boolean) {
            scope.launch {
                if (id != "$run:$index" || state != State.PLAYING) return@launch
                failures = if (said) 0 else failures + 1
                // An engine that says nothing at all would rush through the whole document.
                if (failures == MOST_FAILURES) return@launch fail()
                val mine = run
                val pause = if (sentences[index].endsParagraph) PARAGRAPH_PAUSE else SENTENCE_PAUSE
                index++
                // As someone who takes a breath.
                if (said) delay((pause / rate).toLong())
                if (mine == run && state == State.PLAYING) speak()
            }
        }

        override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) {
            scope.launch {
                if (id != "$run:$index" || state != State.PLAYING) return@launch
                val sentence = sentences.getOrNull(index) ?: return@launch
                source?.show(Said(page, sentence.whole, sentence.placeOf(start, end)))
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(id: String?) = goOn(id, said = false)
        override fun onError(id: String?, errorCode: Int) = goOn(id, said = false)
    }

    fun togglePause() {
        if (state == State.PLAYING) {
            state = State.PAUSED
            tts?.stop()
        } else if (state == State.PAUSED) {
            run++
            speak()
        }
    }

    fun skip(step: Int) {
        if (state == State.OFF || state == State.STARTING) return
        run++
        index = (index + step).coerceIn(0, sentences.size)
        speak()
    }

    fun changeRate(value: Float) {
        rate = value
        if (state == State.PLAYING) skip(0)
    }

    fun stop() {
        run++
        state = State.OFF
        source?.show(null)
        tts?.stop()
    }

    fun shutdown() {
        stop()
        tts?.shutdown()
        tts = null
        ready = false
    }

    companion object {
        private const val MOST_FAILURES = 3

        /** Most voices are in a hurry at their usual speed, so 1.0 means a little less. */
        private const val CALM = 0.8f
        /** Silence after a sentence and after a paragraph (ms). */
        private const val SENTENCE_PAUSE = 250f
        private const val PARAGRAPH_PAUSE = 500f

        /** Sentences of joined lines, with the number of a heading in front of it, none longer than the speech engine accepts. Their places count from [offset]. */
        fun sentences(text: String, offset: Int = 0): List<Sentence> {
            val joined = Mapped(text, IntArray(text.length) { it + offset })
                .replace(Regex("""(?<=\p{L})[-\u00AD]\r?\n(?=\p{Ll})"""), "").replace(Regex("""\r?\n\s*\r?\n"""), "\u2029").replace(Regex("""\s*\r?\n"""), " ")
            return joined.split(Regex("\u2029")).flatMap { paragraph ->
                val parts = paragraph.split(Regex("""(?<=[.!?…:;])(?<!^\s{0,9}[\d.]{1,9}\.)\s+(?=[\p{Lu}\d"«“(–-])|\s+(?=[$BULLETS]\s)""")).flatMap { it.chunked(MAX_LENGTH) }.map { it.trim() }
                    .filter { s -> s.text.any(Char::isLetterOrDigit) }
                parts.mapIndexed { i, s -> Sentence(s.text, s.from, endsParagraph = i == parts.lastIndex) }
            }
        }

        private const val BULLETS = "•▪‣◦●○■□➢"

        /** A text that knows of each of its letters where it was before. */
        private class Mapped(val text: String, val from: IntArray) {
            fun part(a: Int, b: Int) = Mapped(text.substring(a, b), from.copyOfRange(a, b))

            fun replace(what: Regex, with: String): Mapped {
                val out = StringBuilder()
                val places = ArrayList<Int>(text.length)
                var at = 0
                fun keep(to: Int) {
                    out.append(text, at, to)
                    for (i in at until to) places += from[i]
                }
                for (m in what.findAll(text)) {
                    keep(m.range.first)
                    out.append(with)
                    repeat(with.length) { places += from[m.range.first] }
                    at = m.range.last + 1
                }
                keep(text.length)
                return Mapped(out.toString(), places.toIntArray())
            }

            fun split(where: Regex): List<Mapped> {
                val result = ArrayList<Mapped>()
                var at = 0
                for (m in where.findAll(text)) {
                    result += part(at, m.range.first)
                    at = m.range.last + 1
                }
                return result + part(at, text.length)
            }

            fun chunked(size: Int) = (text.indices step size).map { part(it, minOf(it + size, text.length)) }

            /** Without spaces around it and without the sign of a list, which some voices would read. */
            fun trim(): Mapped {
                val a = text.indexOfFirst { !it.isWhitespace() && it !in BULLETS }
                return if (a < 0) part(0, 0) else part(a, text.indexOfLast { !it.isWhitespace() } + 1)
            }
        }

        private const val MAX_LENGTH = 1500

        fun languageOf(text: String): Locale {
            val t = text.lowercase(Locale.ROOT)
            return when {
                'ə' in t -> Locale.forLanguageTag("az-AZ")
                t.any { it in "ığş" } -> Locale.forLanguageTag("tr-TR")
                Locale.getDefault().language in setOf("az", "tr") && t.none { it > '\u007f' } -> Locale.US
                else -> Locale.getDefault()
            }
        }
    }
}
