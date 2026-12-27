package az.odlaryurdu.fdp.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.FileUtils
import android.os.Process
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.core.net.toFile
import androidx.core.net.toUri
import az.odlaryurdu.fdp.BuildConfig
import az.odlaryurdu.fdp.reader.PickedPicture
import az.odlaryurdu.fdp.engine.word.old.OldSlides
import az.odlaryurdu.fdp.engine.word.old.OldWord
import az.odlaryurdu.fdp.word.DOCX_TYPE
import az.odlaryurdu.fdp.table.XlsxBook
import az.odlaryurdu.fdp.table.old.OldBook
import az.odlaryurdu.fdp.text.TextPages
import az.odlaryurdu.fdp.word.OLD_SLIDES_TYPE
import az.odlaryurdu.fdp.word.OLD_WORD_TYPE
import az.odlaryurdu.fdp.word.SLIDES_TYPES
import az.odlaryurdu.fdp.word.WordFile
import az.odlaryurdu.fdp.word.head
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** What has to be written does not fit on the phone. */
class NoSpace : IOException("No space left")

/**
 * Moves documents between the user's storage and the private files the engine works on.
 * @param recovery has the old content of a document as long as the new one is not there
 */
class DocumentFiles(private val context: Context, private val recovery: Recovery) {
    private val resolver: ContentResolver = context.contentResolver

    /** Documents that live in the app: scans, new files and ones received without lasting access. */
    private val ownDir = File(context.filesDir, "documents").apply { mkdirs() }
    /** Not among the caches: Android empties those when the storage is nearly full, and what is open would be gone. */
    private val workDir = File(context.noBackupFilesDir, "work")
    private val shareDir = File(context.cacheDir, "share").apply { mkdirs() }
    private val laidOutDir = File(context.cacheDir, "word").apply { mkdirs() }
    private val thumbDir = File(context.filesDir, "thumbnails").apply { mkdirs() }

    /**
     * @property nameless whether [title] says nothing about the document
     * @property better a name that does, if one came with it
     * @property isNew whether a copy in the app's own folder was made just now
     */
    class Opened(val uri: Uri, val title: String, val workFile: File, val nameless: Boolean = false, val better: String? = null, val isNew: Boolean = false)

    /**
     * Copies the document to a private working file. Blocking.
     * @param hint a name that came along with the document, for when it has none of its own
     */
    @Throws(IOException::class)
    fun open(source: Uri, hint: String? = null): Opened {
        // An extension that is added here would make a mere number look like a name.
        val given = givenName(source)
        val type = extensionOf(runCatching { resolver.getType(source) }.getOrNull())
        val copied = newWorkFile(Names.tidy(given, type))
        sizeOf(source)?.let(::makeRoom)
        copy(source, copied)
        val name = if (hint != null && Names.saysNothing(given)) hint else given
        val nameless = Names.saysNothing(name)
        // What it is counts more than what it is said to be. But only that tells one kind of presentation from another.
        val kind = kindOf(copied).let { if (it == "pptx" && type in SLIDES_TYPES) type else it }
        // Earlier versions called every document without an extension a PDF.
        val wrong = isOwn(source) && kind != null && kind != "pdf" && Names.extension(name) == "pdf"
        val title = Names.tidy(if (wrong) Names.withoutExtension(name) else name, kind ?: type)
        // The engine looks at the extension too.
        val work = newWorkFile(title).let { if (it.extension != copied.extension && copied.renameTo(it)) it else copied }
        if (isOwn(source) || keepAccess(source)) return Opened(source, title, work, nameless)
        // Shared by another app for this moment only: without a copy it could never be opened again.
        val known = sameOwnFile(work)
        val own = known ?: try {
            makeRoom(work.length())
            newOwnFile(title).also { write(work, it.toUri()) }
        } catch (e: IOException) {
            work.delete()
            throw e
        }
        return Opened(own.toUri(), own.name, work, Names.saysNothing(own.name) || nameless && known == null, title.takeUnless { nameless }, isNew = known == null)
    }

    /** What a file is by its contents, whatever it is called. */
    private fun kindOf(file: File): String? = when {
        file.inputStream().use { it.head(1024) }.toString(Charsets.ISO_8859_1).contains("%PDF-") -> "pdf"
        WordFile.isWord(file) -> "docx"
        WordFile.isSlides(file) -> "pptx"
        XlsxBook.isBook(file) -> "xlsx"
        OldBook.isOldBook(file) -> "xls"
        OldWord.isOldWord(file) -> "doc"
        OldSlides.isOldSlides(file) -> "ppt"
        else -> null
    }

    private fun extensionOf(type: String?): String? = when (type) {
        "application/pdf" -> "pdf"
        DOCX_TYPE -> "docx"
        OLD_WORD_TYPE -> "doc"
        OLD_SLIDES_TYPE -> "ppt"
        OldBook.TYPE -> "xls"
        "application/epub+zip" -> "epub"
        "application/x-cbz", "application/vnd.comicbook+zip" -> "cbz"
        "application/oxps" -> "oxps"
        "application/vnd.ms-xpsdocument" -> "xps"
        "application/x-fictionbook+xml" -> "fb2"
        "text/x-markdown" -> "md"
        "text/comma-separated-values" -> "csv"
        else -> SLIDES_TYPES.entries.firstOrNull { it.value.equals(type, ignoreCase = true) }?.key
            ?: XlsxBook.TYPES.entries.firstOrNull { it.value.equals(type, ignoreCase = true) }?.key
            ?: TextPages.TYPES.entries.firstOrNull { it.value == type }?.key
            ?: "txt".takeIf { type?.startsWith("text/") == true }
    }

    /** Gives a document in the app's own folder another name, or one like it when that is taken. Null when it cannot be done. Blocking. */
    fun rename(uri: Uri, title: String): Uri? {
        if (!isOwn(uri)) return null
        val old = uri.toFile()
        if (title == old.name || fileName(title).let { (base, ext) -> base + ext } == old.name) return uri
        val new = newOwnFile(title)
        if (!old.renameTo(new)) return null
        val to = new.toUri()
        thumbnail(uri.toString()).renameTo(thumbnail(to.toString()))
        val before = short(uri.toString())
        laidOutDir.listFiles()?.filter { it.name.startsWith("$before-") }?.forEach { it.renameTo(File(laidOutDir, short(to.toString()) + it.name.removePrefix(before))) }
        return to
    }

    /** The copy made when the same document was received before. */
    private fun sameOwnFile(content: File): File? = ownDir.listFiles()?.firstOrNull {
        it.isFile && it.length() == content.length() && same(it, content)
    }

    /** Compared piece by piece: whole documents may not fit into the memory. */
    private fun same(a: File, b: File): Boolean = DataInputStream(a.inputStream()).use { x ->
        DataInputStream(b.inputStream()).use { y ->
            val one = ByteArray(1 shl 16)
            val two = ByteArray(1 shl 16)
            var left = a.length()
            while (left > 0) {
                val n = minOf(left, one.size.toLong()).toInt()
                x.readFully(one, 0, n)
                y.readFully(two, 0, n)
                if (!one.contentEquals(two)) return false
                left -= n
            }
            true
        }
    }

    fun newWorkFile(title: String): File {
        val ext = title.substringAfterLast('.', "pdf").lowercase().filter { it.isLetterOrDigit() }.take(8).ifEmpty { "pdf" }
        workDir.mkdirs()
        return File(workDir, "${UUID.randomUUID()}.$ext")
    }

    /** A free file name in the app's own folder. */
    fun newOwnFile(title: String): File {
        val (base, ext) = fileName(title)
        return generateSequence(1) { it + 1 }.map { File(ownDir, base + (if (it == 1) "" else " ($it)") + ext.ifEmpty { ".pdf" }) }.first { !it.exists() }
    }

    /** All documents that are kept in the app. Blocking. */
    fun own(): List<File> = ownDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }.orEmpty()

    fun isOwn(uri: Uri) = uri.scheme == ContentResolver.SCHEME_FILE && uri.toFile().parentFile == ownDir

    private fun keepAccess(uri: Uri): Boolean {
        if (uri.scheme == ContentResolver.SCHEME_FILE) return true
        val write = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val taken = runCatching { resolver.takePersistableUriPermission(uri, write) }.isSuccess ||
            runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess
        return taken || resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
    }

    fun displayName(uri: Uri): String =
        if (uri.scheme == ContentResolver.SCHEME_FILE) uri.toFile().name else Names.tidy(givenName(uri), extensionOf(resolver.getType(uri)))

    private fun givenName(uri: Uri): String {
        if (uri.scheme == ContentResolver.SCHEME_FILE) return uri.toFile().name
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "FDP"
    }

    /** Name, size and time of a picture, for sorting and to say how large the document will be. */
    fun describe(p: PickedPicture): PickedPicture = runCatching {
        // Not every provider knows every column, and some refuse to answer when asked for one they do not know.
        resolver.query(p.uri, null, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            fun column(vararg names: String) = names.map(c::getColumnIndex).firstOrNull { it >= 0 && !c.isNull(it) }
            p.copy(
                name = column(OpenableColumns.DISPLAY_NAME)?.let(c::getString).orEmpty(),
                size = column(OpenableColumns.SIZE)?.let(c::getLong) ?: 0,
                time = column(MediaStore.MediaColumns.DATE_TAKEN, DocumentsContract.Document.COLUMN_LAST_MODIFIED)?.let(c::getLong) ?: 0,
            )
        }
    }.getOrNull() ?: p

    fun word(text: Int): String = context.getString(text)

    fun freeSpace() = ownDir.usableSpace

    /** Said before a large document is copied, not after minutes of it. Caches of other apps give way to it. */
    @Throws(IOException::class)
    private fun makeRoom(bytes: Long) {
        if (bytes + SPARE <= freeSpace()) return
        val storage = context.getSystemService(StorageManager::class.java)
        try {
            val place = storage.getUuidForPath(ownDir)
            if (storage.getAllocatableBytes(place) < bytes + SPARE) throw NoSpace()
            storage.allocateBytes(place, bytes + SPARE)
        } catch (e: NoSpace) {
            throw e
        } catch (_: Exception) {
            // Nobody knows then, and copying will tell.
            if (bytes > freeSpace()) throw NoSpace()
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

    /** Whether [uri] can be read. What is out of reach only for now, like without a connection, counts as readable. */
    fun canRead(uri: Uri): Boolean = try {
        resolver.openAssetFileDescriptor(uri, "r")?.close()
        true
    } catch (_: SecurityException) {
        false
    } catch (_: FileNotFoundException) {
        false
    } catch (_: Exception) {
        true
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
        // Writing empties the document first, so what was in it is put back when writing fails.
        val before = newWorkFile("x.old")
        val wasEmpty = try {
            copy(to, before)
            before.length() == 0L
        } catch (e: IOException) {
            // Without that a full storage would cost the document. A new one is empty, and some cannot be read then.
            val size = sizeOf(to)
            if (size != null && size > 0) throw e
            size == 0L
        }
        // Until the new contents are there the old ones are found again even if the app ends now.
        val name = displayName(to)
        val kept = if (before.length() > 0) runCatching { recovery.keep(before, name) }.getOrNull() else null
        val old = kept ?: before
        try {
            pour(from, to)
        } catch (e: Throwable) {
            if (old.length() > 0) {
                if (runCatching { pour(old, to) }.isSuccess) kept?.let(recovery::drop)
            } else if (wasEmpty) runCatching { DocumentsContract.deleteDocument(resolver, to) } // Made for this only, and nobody wants an empty one.
            throw e
        } finally {
            before.delete()
        }
        kept?.let(recovery::drop)
        keepAccess(to)
    }

    private fun pour(from: File, to: Uri) {
        try {
            val out = resolver.openOutputStream(to, "wt") ?: throw IOException("Cannot write $to")
            out.use { o -> from.inputStream().use { it.copyTo(o) } }
        } catch (e: SecurityException) {
            throw IOException(e)
        }
    }

    /** Null when nobody knows. */
    private fun sizeOf(uri: Uri): Long? = if (uri.scheme == ContentResolver.SCHEME_FILE) uri.toFile().length() else runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
    }.getOrNull()

    fun readBytes(uri: Uri): ByteArray = resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("Cannot read $uri")

    // ---- Sharing ------------------------------------------------------------------------------

    /** A file other apps may read once its [shareUri] is handed to them. */
    fun shareFile(name: String): File {
        val dir = File(shareDir, UUID.randomUUID().toString()).apply { mkdirs() }
        return File(dir, fileName(name).let { (base, ext) -> base + ext })
    }

    /** The address under which other apps can read a document of the list; null when FDP itself can no longer. */
    fun forOthers(uri: Uri): Uri? = when {
        uri.scheme == ContentResolver.SCHEME_FILE -> uri.toFile().takeIf { it.exists() }?.let(::shareUri)
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED -> uri
        else -> null
    }

    fun shareUri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    // ---- Housekeeping -------------------------------------------------------------------------

    fun thumbnail(uri: String): File =
        File(thumbDir, short(uri) + ".webp")

    private fun short(uri: String) = hex(MessageDigest.getInstance("SHA-256").digest(uri.toByteArray()).copyOf(12))
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    fun saveThumbnail(uri: String, bitmap: Bitmap) {
        val part = File(thumbDir, "${UUID.randomUUID()}.part")
        try {
            // The list may be reading it at this moment.
            if (part.outputStream().use { bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, it) }) part.renameTo(thumbnail(uri))
        } finally {
            part.delete()
        }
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

    /** Whether the pages of this document were kept, though it may have changed since. Blocking. */
    fun hasLaidOut(uri: Uri): Boolean = short(uri.toString()).let { id -> laidOutDir.list()?.any { it.startsWith("$id-") && it.endsWith("-${BuildConfig.VERSION_CODE}.pdf") } == true }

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
        // Where they were up to version 2.4.
        File(context.cacheDir, "work").deleteRecursively()
        val old = System.currentTimeMillis() - 24 * 3600 * 1000L
        shareDir.listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
    }

    private companion object {
        /** Stays free, for the phone and for what is written beside a document. */
        const val SPARE = 16L * 1024 * 1024
        const val LAID_OUT = 12
        const val MAX_LAID_OUT = 40L * 1024 * 1024
    }
}

/** A name that Android accepts, without and with only its extension. It allows 255 bytes, and many letters take two or three. */
internal fun fileName(title: String): Pair<String, String> {
    val clean = title.replace(Regex("""[/\u0000-\u001f]"""), "_")
    val ext = Regex("""\.[A-Za-z0-9]{1,8}$""").find(clean)?.value.orEmpty()
    val name = clean.removeSuffix(ext)
    var end = minOf(name.length, 230)
    while (name.take(end).toByteArray().size > 230) end--
    // Not in the middle of an emoji.
    if (end in 1 until name.length && name[end - 1].isHighSurrogate()) end--
    return name.take(end).ifBlank { "FDP" } to ext
}
