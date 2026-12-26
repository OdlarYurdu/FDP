package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.PDFDocument
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream

sealed interface Encryption {
    /** Same protection as the open document. */
    data object Keep : Encryption
    data object Remove : Encryption
    data class Password(val value: String) : Encryption
}

/**
 * Writes the document to a file.
 *
 * MuPDF's undo history does not survive saving the document it belongs to. So the usual path writes
 * the objects out one by one ([writeObjects]) and lets a second document clean up the result. Signed
 * and encrypted files have to be saved directly; [needsReopen] then tells the caller to continue
 * with a fresh session.
 */
class DocumentSaver internal constructor(private val session: PdfSession) {

    /** True after a save that used up this session: open the written file to go on editing. */
    var needsReopen = false
        private set

    private val pdf get() = checkNotNull(session.pdf) { "Read-only document" }

    private val isEncrypted get() = !pdf.trailer.get("Encrypt").isNull

    /** Whether saving leaves this session, with its undo history, usable. */
    val keepsHistory: Boolean
        get() = pdf.countSignatures() == 0 && !isEncrypted

    fun save(destination: File, encryption: Encryption = Encryption.Keep) = guarded {
        // Rewriting a signed file would break its signatures, so changes are appended to it instead, unless its
        // protection is to change.
        if (encryption == Encryption.Keep && pdf.countSignatures() > 0 && pdf.canBeSavedIncrementally()) {
            session.file.copyTo(destination, overwrite = true)
            needsReopen = true
            // Appending leaves nothing out, not even a picture that was added and undone.
            session.dropUnused()
            pdf.save(destination.path, "incremental")
        } else {
            rewrite(destination, encryption) { }
        }
    }

    /**
     * Writes a copy that keeps unsaved work safe. It is read again only after something has gone wrong, so that it need not be
     * small: making it so looks at every page, and meanwhile nobody could go on reading.
     */
    fun snapshot(destination: File) = if (keepsHistory) guarded { writeObjects(destination) } else save(destination)

    /** Writes only [pages], in the given order, as a new document with the same protection. */
    fun extract(pages: List<Int>, destination: File) = guarded {
        require(pages.isNotEmpty())
        rewrite(destination, Encryption.Keep) { it.rearrangePages(pages.toIntArray()) }
    }

    /** What the document is like now, for [markSaved] after the file has reached its place. */
    val state get() = session.currentStepId()

    fun markSaved(state: Long = this.state) = session.markSaved(state)

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: RuntimeException) {
            throw SaveException(e.message ?: "Save failed", e)
        }
    }

    private fun rewrite(destination: File, encryption: Encryption, change: (PDFDocument) -> Unit) {
        val snapshot = File(destination.path + ".snapshot")
        try {
            if (keepsHistory) {
                writeObjects(snapshot)
            } else {
                needsReopen = true
                pdf.save(snapshot.path, "")
            }
            val copy = PDFDocument.openDocument(snapshot.path) as PDFDocument
            if (copy.needsPassword()) copy.authenticatePassword(session.password.orEmpty())
            finish(copy, destination, encryption, change)
        } finally {
            snapshot.delete()
        }
    }

    /** Trims fonts and drops unused objects, which is what really removes redacted content. */
    private fun finish(copy: PDFDocument, destination: File, encryption: Encryption, change: (PDFDocument) -> Unit) {
        try {
            change(copy)
            copy.trimFonts()
            val garbage = if (copy.countObjects() < DEDUPLICATE_LIMIT) "deduplicate" else "compact"
            copy.save(destination.path, "garbage=$garbage,compress" + encryption.option())
        } finally {
            copy.destroy()
        }
    }

    /**
     * Writes a plain PDF file from the live objects, which stay untouched. Object numbers are kept, so
     * nothing has to be followed or mapped, however the objects refer to each other.
     */
    private fun writeObjects(destination: File) {
        val count = pdf.countObjects()
        val offsets = LongArray(count) { -1 }
        CountingOutput(destination.outputStream().buffered(1 shl 16)).use { out ->
            out.text("%PDF-1.7\n%\u00E2\u00E3\u00CF\u00D3\n")
            for (number in 1 until count) {
                val obj = pdf.newIndirect(number, 0)
                try {
                    val value = obj.resolve() ?: continue
                    // Unused and undone objects have no text form at all.
                    val source: String = value.toString(true, true) ?: continue
                    if (source == "null") continue
                    val isStream = obj.isStream
                    // Containers of the old file layout; what they contained is written on its own.
                    if (isStream && value.get("Type").let { it.isName && it.asName() in setOf("ObjStm", "XRef") }) continue
                    offsets[number] = out.position
                    out.text("$number 0 obj\n")
                    if (isStream) {
                        val data = obj.readRawStream()
                        // The last of two equal keys wins, so this corrects a stale length.
                        out.text(source.trimEnd().removeSuffix(">>") + "/Length ${data.size}>>\nstream\n")
                        out.write(data)
                        out.text("\nendstream")
                    } else {
                        out.text(source)
                    }
                    out.text("\nendobj\n")
                } finally {
                    obj.destroy()
                }
            }
            val xref = out.position
            out.text("xref\n0 $count\n0000000000 65535 f \n")
            for (number in 1 until count) {
                val offset = offsets[number]
                out.text(if (offset < 0) "0000000000 00000 f \n" else "${offset.toString().padStart(10, '0')} 00000 n \n")
            }
            out.text("trailer\n<</Size $count")
            listOf("Root", "Info", "ID").forEach { key ->
                pdf.trailer.get(key).let { if (!it.isNull) out.text("/$key ${it.toString(true, true)}") }
            }
            out.text(">>\nstartxref\n$xref\n%%EOF\n")
        }
    }

    private class CountingOutput(out: OutputStream) : FilterOutputStream(out) {
        var position = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            position++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            position += len
        }

        fun text(s: String) = write(s.toByteArray(Charsets.ISO_8859_1))
    }

    private fun Encryption.option() = when (this) {
        Encryption.Keep -> ""
        Encryption.Remove -> ",decrypt"
        is Encryption.Password -> {
            require(isValidPassword(value)) { "Unsupported password" }
            ",encrypt=aes-256,user-password=$value,owner-password=$value"
        }
    }

    companion object {
        private const val DEDUPLICATE_LIMIT = 20_000

        /** Writes some [pages] of the file [source] as a document of their own with the same protection, for when many are made of one. */
        fun take(source: File, password: String?, pages: List<Int>, destination: File) {
            val pdf = PDFDocument.openDocument(source.path) as PDFDocument
            try {
                if (pdf.needsPassword()) pdf.authenticatePassword(password.orEmpty())
                pdf.rearrangePages(pages.toIntArray())
                pdf.trimFonts()
                pdf.save(destination.path, "garbage=compact,compress")
            } finally {
                pdf.destroy()
            }
        }

        /**
         * Commas separate MuPDF's save options, and a quotation mark at the start encloses one, so a password cannot
         * have these. The limit is counted in UTF-8.
         */
        fun isValidPassword(password: String) = password.isNotEmpty() && password.toByteArray().size <= 127 && ',' !in password && password[0] != '"'
    }
}

/** Drops the letters of fonts that no page has. A page that cannot be read must not keep the rest from being saved. */
internal fun PDFDocument.trimFonts() {
    runCatching { subsetFonts() }
}
