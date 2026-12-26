package az.odlaryurdu.fdp.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import az.odlaryurdu.fdp.BuildConfig
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.reader.Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate

/** A published version with the APK that suits this device. */
data class Release(val version: String, val notes: String, val url: String, val size: Long) {
    companion object {
        /** Reads GitHub's description of a release. Null when it has no APK for any of [abis]. */
        fun parse(json: String, abis: List<String>): Release? {
            val o = JSONObject(json)
            val assets = o.getJSONArray("assets")
            val apks = (0 until assets.length()).map(assets::getJSONObject).filter { it.getString("name").endsWith(".apk") }
            val apk = (abis + "universal").firstNotNullOfOrNull { abi -> apks.firstOrNull { it.getString("name").endsWith("-$abi.apk") } } ?: return null
            val size = apk.getLong("size")
            if (size !in 1..LARGEST) throw IOException("An app of $size bytes")
            return Release(o.getString("tag_name").removePrefix("v"), plain(o.optString("body")), apk.getString("browser_download_url"), size)
        }

        /** Several times what FDP has, in bytes. */
        private const val LARGEST = 500L shl 20

        /** The notes are written for GitHub; a dialog shows no Markdown. */
        private fun plain(markdown: String) = markdown.lines().joinToString("\n") {
            it.trimEnd().replace("**", "").replace("`", "").replace(Regex("^#+ "), "").replace(Regex("^[-*] "), "• ")
        }.trim()

        fun isNewer(version: String, than: String): Boolean {
            fun parts(v: String) = v.split('.').map { p -> p.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val a = parts(version)
            val b = parts(than)
            for (i in 0 until maxOf(a.size, b.size)) {
                val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
                if (d != 0) return d > 0
            }
            return false
        }
    }
}

/**
 * Looks for a newer version on GitHub and installs it when the user agrees. Nothing is sent but the
 * request itself. Android accepts the new APK only if it is signed with the same key as this one.
 */
class Updates(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settings: Settings,
    private val messages: Channel<Message>,
    /** Called just before Android replaces the app, which ends it. Returns false when unsaved work would be lost. */
    private val beforeInstall: suspend () -> Boolean,
) {
    sealed interface State {
        data object None : State
        data object Checking : State
        data class Offered(val release: Release) : State
        /** [progress] runs from 0 to 1. */
        data class Loading(val release: Release, val progress: Float) : State
        /** Android is asking the user or is at work. */
        data object Installing : State
        /** Android did not install it and gave no reason: the user said no, or the phone blocks apps from outside its store. */
        data object Stopped : State
    }

    var state by mutableStateOf<State>(State.None)
        private set
    /** Replaced by tests. */
    var address = "https://api.github.com/repos/OdlarYurdu/FDP/releases/latest"
    private var job: Job? = null

    /** The installation that the answers of Android have to be about; those about an earlier one do not matter any more. */
    private var session = -1

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != session) return
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    if (question == null) state = State.Stopped
                    else if (inFront) ask(question) else waiting = question
                }
                PackageInstaller.STATUS_SUCCESS -> state = State.None
                // The same answer comes when the user says no and when something like Samsung's Auto Blocker does.
                PackageInstaller.STATUS_FAILURE_ABORTED, PackageInstaller.STATUS_FAILURE_BLOCKED -> state = State.Stopped
                else -> failed(IOException(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Status $status"))
            }
        }
    }

    /** Android's question to the user. It cannot appear while another app is in front, so then it waits. */
    private var waiting: Intent? = null
    var inFront = true
        set(value) {
            field = value
            if (value) waiting?.let { waiting = null; ask(it) }
        }

    /** Whether the user can touch FDP. Not so while Android's question lies over it. */
    var isActive = false
        set(value) {
            field = value
            watch()
        }
    private var patience: Job? = null

    /** A phone that blocks the installation may never answer. The user is not left waiting for that. */
    private fun watch() {
        patience?.cancel()
        if (!isActive || state != State.Installing) return
        patience = scope.launch {
            delay(PATIENCE)
            if (state == State.Installing) state = State.Stopped
        }
    }

    private fun ask(question: Intent) {
        // The question may come after all, when FDP has given up already.
        state = State.Installing
        watch()
        runCatching { context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure(::failed)
    }

    init {
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun close() = context.unregisterReceiver(receiver)

    /** Looks for a new version. Unless [asked] by the user, it is silent when there is nothing to say. */
    fun check(asked: Boolean) {
        // Android tells nobody when its question was left with the home button, so asking again begins anew.
        if (state != State.None && !(asked && (state == State.Installing || state == State.Stopped))) return
        session = -1
        state = State.Checking
        job = scope.launch {
            var next: State = State.None
            try {
                val release = withContext(Dispatchers.IO) {
                    val c = connect(address)
                    try {
                        Release.parse(c.inputStream.bufferedReader().use { it.readText() }, Build.SUPPORTED_ABIS.toList())
                    } finally {
                        c.disconnect()
                    }
                }
                val isNew = release != null && Release.isNewer(release.version, BuildConfig.VERSION_NAME)
                if (isNew && (asked || settings.updatePostponed != postponed(release))) next = State.Offered(release)
                else if (asked) messages.trySend(Message(R.string.msg_up_to_date))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (asked) messages.trySend(Message(R.string.msg_update_unreachable))
            } finally {
                // One that was cancelled can still be waiting for the network when the next has begun.
                if (job === coroutineContext[Job]) state = next
            }
        }
    }

    /** Asks again tomorrow. */
    fun postpone() {
        (state as? State.Offered)?.let { settings.updatePostponed = postponed(it.release) }
        state = State.None
    }

    private fun postponed(r: Release) = "${r.version} ${LocalDate.now()}"

    fun install() {
        val release = (state as? State.Offered)?.release ?: return
        state = State.Loading(release, 0f)
        job = scope.launch {
            val installer = context.packageManager.packageInstaller
            var id = -1
            try {
                // Better to know before the download. Until its end there can be new work, so it is asked again.
                if (!beforeInstall()) throw IOException(context.getString(R.string.update_save_first))
                withContext(Dispatchers.IO) {
                    // An earlier attempt may have ended at the question, and its copy of the app takes much space.
                    installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
                    val wanted = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    wanted.setAppPackageName(context.packageName)
                    wanted.setSize(release.size)
                    id = installer.createSession(wanted)
                    installer.openSession(id).use { session -> load(release, session) }
                }
                if (!beforeInstall()) throw IOException(context.getString(R.string.update_save_first))
                state = State.Installing
                session = id
                watch()
                val answer = Intent(ACTION).setPackage(context.packageName)
                // Android adds the result, so the intent has to be mutable.
                val sender = PendingIntent.getBroadcast(context, id, answer, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                withContext(Dispatchers.IO) { installer.openSession(id).use { it.commit(sender.intentSender) } }
            } catch (e: Exception) {
                if (id >= 0) runCatching { installer.abandonSession(id) }
                if (e is CancellationException) throw e
                failed(e)
            }
        }
    }

    private suspend fun load(release: Release, session: PackageInstaller.Session) = withContext(Dispatchers.IO) {
        val c = connect(release.url)
        try {
            c.inputStream.use { from ->
                session.openWrite("FDP.apk", 0, release.size).use { to ->
                    val buffer = ByteArray(128 * 1024)
                    var done = 0L
                    var shown = 0L
                    while (true) {
                        ensureActive()
                        // The network hands out small pieces; the installer is faster with large ones.
                        var n = 0
                        while (n < buffer.size) {
                            val k = from.read(buffer, n, buffer.size - n)
                            if (k < 0) break
                            n += k
                        }
                        if (n == 0) break
                        done += n
                        if (done > release.size) throw IOException("More than ${release.size} bytes")
                        to.write(buffer, 0, n)
                        val percent = done * 100 / release.size
                        if (percent == shown) continue
                        shown = percent
                        // Waiting for the screen after every piece would take longer than the download.
                        withContext(Dispatchers.Main) { state = State.Loading(release, (percent / 100f).coerceAtMost(1f)) }
                    }
                    if (done != release.size) throw IOException("$done of ${release.size} bytes")
                    session.fsync(to)
                }
            }
        } finally {
            c.disconnect()
        }
    }

    fun cancel() {
        job?.cancel()
        session = -1
        waiting = null
        state = State.None
    }

    private fun failed(e: Throwable) {
        state = State.None
        messages.trySend(Message(R.string.msg_update_failed, e.message ?: e.javaClass.simpleName))
    }

    private fun connect(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "FDP")
        if (c.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${c.responseCode}")
        return c
    }

    private companion object {
        const val ACTION = "az.odlaryurdu.fdp.UPDATE_RESULT"

        /** How long Android may take for its answer while the user looks at FDP, in milliseconds. */
        const val PATIENCE = 12_000L
    }
}
