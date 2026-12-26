package az.odlaryurdu.fdp.reader

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Locale

/** Reads the document aloud, sentence by sentence, turning pages as it goes. */
class Speech(private val context: Context, private val scope: CoroutineScope) {
    enum class State { OFF, STARTING, PLAYING, PAUSED }

    var state by mutableStateOf(State.OFF)
        private set
    var page by mutableIntStateOf(0)
        private set
    var sentence by mutableStateOf("")
        private set

    private var tts: TextToSpeech? = null
    private var ready = false
    private var sentences: List<String> = emptyList()
    private var index = 0
    private var run = 0
    /** Sentences in a row that the engine could not say. */
    private var failures = 0
    private var rate = 1f
    private var onlyText = false
    private var lastPage = 0
    private var textOf: suspend (Int) -> String = { "" }
    private var onPage: (Int) -> Unit = {}
    private var onFailure: () -> Unit = {}

    fun readDocument(from: Int, pageCount: Int, rate: Float, textOf: suspend (Int) -> String, onPage: (Int) -> Unit, onFailure: () -> Unit) {
        this.textOf = textOf
        this.onPage = onPage
        lastPage = pageCount - 1
        onlyText = false
        begin(rate, onFailure) { loadPage(from) }
    }

    fun readText(text: String, rate: Float, onFailure: () -> Unit) {
        onlyText = true
        begin(rate, onFailure) {
            sentences = split(text)
            index = 0
            speak()
        }
    }

    private fun begin(rate: Float, onFailure: () -> Unit, then: suspend () -> Unit) {
        val mine = ++run
        failures = 0
        tts?.stop()
        this.rate = rate
        this.onFailure = onFailure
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
        onFailure()
    }

    private suspend fun loadPage(from: Int) {
        val mine = run
        for (p in from..lastPage) {
            val text = split(textOf(p))
            if (mine != run) return
            if (text.isEmpty()) continue
            page = p
            onPage(p)
            sentences = text
            index = 0
            speak()
            return
        }
        stop()
    }

    private fun speak() {
        val text = sentences.getOrNull(index) ?: return advancePage()
        val engine = tts ?: return
        sentence = text
        val locale = languageOf(text)
        if (engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) engine.language = locale
        if (!keepLocal(engine, locale)) return fail()
        engine.setSpeechRate(rate)
        state = State.PLAYING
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
        if (onlyText) stop() else scope.launch { loadPage(page + 1) }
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
                index++
                speak()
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
        if (state == State.OFF) return
        run++
        index = (index + step).coerceAtLeast(0)
        speak()
    }

    fun changeRate(value: Float) {
        rate = value
        if (state == State.PLAYING) skip(0)
    }

    fun stop() {
        run++
        state = State.OFF
        sentence = ""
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

        /** Sentences of joined lines, none longer than the speech engine accepts. */
        fun split(text: String): List<String> {
            val joined = text.replace(Regex("""(\p{L})[-\u00AD]\r?\n(\p{Ll})"""), "$1$2").replace(Regex("""\r?\n\s*\r?\n"""), "\u2029")
                .replace(Regex("""\s*\r?\n"""), " ")
            return joined.split('\u2029').flatMap { it.split(Regex("""(?<=[.!?…:;])\s+(?=[\p{Lu}\d"«“(–-])""")) }
                .flatMap { it.trim().chunked(MAX_LENGTH) }
                .filter { s -> s.any(Char::isLetterOrDigit) }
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
