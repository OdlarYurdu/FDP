package az.odlaryurdu.fdp.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.FileUtils
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.core.net.toFile
import androidx.core.net.toUri
import az.odlaryurdu.fdp.BuildConfig
import az.odlaryurdu.fdp.word.DOCX_TYPE
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** Moves documents between the user's storage and the private files the engine works on. */
class DocumentFiles(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver

    /** Documents that live in the app: scans, new files and ones received without lasting access. */
    private val ownDir = File(context.filesDir, "documents").apply { mkdirs() }
    private val workDir = File(context.cacheDir, "work").apply { mkdirs() }
    private val shareDir = File(context.cacheDir, "share").apply { mkdirs() }
    private val laidOutDir = File(context.cacheDir, "word").apply { mkdirs() }
    private val thumbDir = File(context.filesDir, "thumbnails").apply { mkdirs() }

    class Opened(val uri: Uri, val title: String, val workFile: File)

    /** Copies the document to a private working file. Blocking. */
    @Throws(IOException::class)
    fun open(source: Uri): Opened {
        val title = displayName(source)
        val work = newWorkFile(title)
        copy(source, work)
        if (isOwn(source) || keepAccess(source)) return Opened(source, title, work)
        // Shared by another app for this moment only: without a copy it could never be opened again.
        val own = sameOwnFile(work) ?: newOwnFile(title).also { work.copyTo(it, overwrite = true) }
        return Opened(own.toUri(), own.name, work)
    }

    /** The copy made when the same document was received before. */
    private fun sameOwnFile(content: File): File? = ownDir.listFiles()?.firstOrNull {
        it.isFile && it.length() == content.length() && same(it, content)
    }

    /** Compared piece by piece: whole documents may not fit into the memory. */
    private fun same(a: File, b: File): Boolean = a.inputStream().buffered(1 shl 16).use { x ->
        b.inputStream().buffered(1 shl 16).use { y ->
            var c: Int
            do {
                c = x.read()
                if (c != y.read()) return false
            } while (c >= 0)
            true
        }
    }

    fun newWorkFile(title: String): File {
        val ext = title.substringAfterLast('.', "pdf").lowercase().filter { it.isLetterOrDigit() }.take(8).ifEmpty { "pdf" }
        return File(workDir, "${UUID.randomUUID()}.$ext")
    }

    /** A free file name in the app's own folder. */
    fun newOwnFile(title: String): File {
        val (base, ext) = fileName(title.replace(Regex("""[\\:*?"<>|\u0000-\u001f]"""), "_"))
        return generateSequence(1) { it + 1 }.map { File(ownDir, base + (if (it == 1) "" else " ($it)") + ext.ifEmpty { ".pdf" }) }.first { !it.exists() }
    }

    fun isOwn(uri: Uri) = uri.scheme == ContentResolver.SCHEME_FILE && uri.toFile().parentFile == ownDir

    private fun keepAccess(uri: Uri): Boolean {
        if (uri.scheme == ContentResolver.SCHEME_FILE) return true
        val write = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val taken = runCatching { resolver.takePersistableUriPermission(uri, write) }.isSuccess ||
            runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess
        return taken || resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
    }

    fun displayName(uri: Uri): String {
        if (uri.scheme == ContentResolver.SCHEME_FILE) return uri.toFile().name
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "FDP"
        if ('.' in name) return name
        return when (resolver.getType(uri)) {
            "application/pdf" -> "$name.pdf"
            DOCX_TYPE -> "$name.docx"
            else -> name
        }
    }

    fun canWrite(uri: Uri): Boolean {
        if (uri.scheme == ContentResolver.SCHEME_FILE) return uri.toFile().canWrite()
        if (resolver.persistedUriPermissions.none { it.uri == uri && it.isWritePermission }) return false
        if (!DocumentsContract.isDocumentUri(context, uri)) return true
        val flags = runCatching {
            resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { if (it.moveToFirst()) it.getInt(0) else 0 }
        }.getOrNull() ?: 0
        return flags and DocumentsContract.Document.FLAG_SUPPORTS_WRITE != 0
    }

    @Throws(IOException::class)
    fun copy(from: Uri, to: File) {
        val input = try {
            resolver.openInputStream(from)
        } catch (e: SecurityException) {
            throw IOException(e)
        } ?: throw IOException("Cannot read $from")
        try {
            // The system copies from file to file by itself, many times faster than piece by piece.
            input.use { i -> to.outputStream().use { FileUtils.copy(i, it) } }
        } catch (e: IOException) {
            // Half a copy is of no use and may have filled the storage.
            to.delete()
            throw e
        }
    }

    /** Replaces the contents of [to] with [from]. */
    @Throws(IOException::class)
    fun write(from: File, to: Uri) {
        if (to.scheme == ContentResolver.SCHEME_FILE) {
            val target = to.toFile()
            val part = File(target.path + ".part")
            try {
                from.copyTo(part, overwrite = true)
                if (!part.renameTo(target)) throw IOException("Cannot replace ${target.name}")
            } finally {
                part.delete()
            }
            return
        }
        try {
            val out = resolver.openOutputStream(to, "wt") ?: throw IOException("Cannot write $to")
            out.use { o -> from.inputStream().use { it.copyTo(o) } }
        } catch (e: SecurityException) {
            throw IOException(e)
        }
        keepAccess(to)
    }

    fun readBytes(uri: Uri): ByteArray = resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("Cannot read $uri")

    // ---- Sharing ------------------------------------------------------------------------------

    /** A file other apps may read once its [shareUri] is handed to them. */
    fun shareFile(name: String): File {
        val dir = File(shareDir, UUID.randomUUID().toString()).apply { mkdirs() }
        return File(dir, fileName(name).let { (base, ext) -> base + ext })
    }

    fun shareUri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    // ---- Housekeeping -------------------------------------------------------------------------

    fun thumbnail(uri: String): File =
        File(thumbDir, short(uri) + ".webp")

    private fun short(uri: String) = hex(MessageDigest.getInstance("SHA-256").digest(uri.toByteArray()).copyOf(12))
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    fun saveThumbnail(uri: String, bitmap: Bitmap) {
        thumbnail(uri).outputStream().use { bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, it) }
    }

    /**
     * Word documents as they were laid out the last time, because that takes seconds. The name tells the document and
     * its contents, so a changed one is laid out anew. Blocking.
     */
    fun laidOut(uri: Uri, content: File): File {
        val digest = MessageDigest.getInstance("SHA-256")
        content.inputStream().use { i ->
            val piece = ByteArray(1 shl 16)
            while (true) digest.update(piece, 0, i.read(piece).takeIf { it > 0 } ?: break)
        }
        return File(laidOutDir, "${short(uri.toString())}-${hex(digest.digest())}-${BuildConfig.VERSION_CODE}.pdf")
    }

    /** Puts what was kept in [place] into [pdf]. False when there is nothing: Android clears caches whenever it likes. Blocking. */
    fun takeLaidOut(place: File, pdf: File): Boolean {
        if (!place.isFile) return false
        return try {
            place.copyTo(pdf)
            place.setLastModified(System.currentTimeMillis())
            true
        } catch (_: IOException) {
            pdf.delete()
            false
        }
    }

    /** Keeps [pdf] for the next time in [place], which came from [laidOut]. Blocking. */
    fun keepLaidOut(pdf: File, place: File) {
        dropLaidOut(place.name.substringBefore('-'))
        val part = File(place.path + ".part")
        try {
            if (pdf.length() < MAX_LAID_OUT && !pdf.copyTo(part, overwrite = true).renameTo(place)) throw IOException("Cannot store ${place.name}")
        } catch (_: IOException) {
            // Without it the next time only takes longer.
            part.delete()
        }
        laidOutDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(LAID_OUT)?.forEach { it.delete() }
    }

    private fun dropLaidOut(document: String) = laidOutDir.listFiles()?.filter { it.name.startsWith("$document-") }?.forEach { it.delete() }

    /** Forgets a document. Its file is deleted only when it lives in the app's own folder. */
    fun forget(uri: Uri) {
        thumbnail(uri.toString()).delete()
        dropLaidOut(short(uri.toString()))
        if (isOwn(uri)) uri.toFile().delete()
        else runCatching {
            val held = resolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return
            var flags = 0
            if (held.isReadPermission) flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
            if (held.isWritePermission) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            resolver.releasePersistableUriPermission(uri, flags)
        }
    }

    private val started = System.currentTimeMillis()

    /** Removes leftovers of earlier runs. A document may already be opening meanwhile, so newer files stay. */
    fun cleanUp() {
        workDir.listFiles()?.filter { it.lastModified() < started - 2000 }?.forEach { it.delete() }
        val old = System.currentTimeMillis() - 24 * 3600 * 1000L
        shareDir.listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
    }

    private companion object {
        const val LAID_OUT = 12
        const val MAX_LAID_OUT = 40L * 1024 * 1024
    }
}

/** A name that Android accepts, without and with only its extension. It allows 255 bytes, and many letters take two or three. */
internal fun fileName(title: String): Pair<String, String> {
    val clean = title.replace('/', '_')
    val ext = Regex("""\.[A-Za-z0-9]{1,8}$""").find(clean)?.value.orEmpty()
    val name = clean.removeSuffix(ext)
    var end = minOf(name.length, 120)
    while (name.take(end).toByteArray().size > 200) end--
    // Not in the middle of an emoji.
    if (end in 1 until name.length && name[end - 1].isHighSurrogate()) end--
    return name.take(end).ifBlank { "FDP" } to ext
}
