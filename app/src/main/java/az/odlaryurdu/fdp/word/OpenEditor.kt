package az.odlaryurdu.fdp.word

import android.net.Uri
import java.io.File

/** A document of Office that is being changed, over the one in the reader. */
interface OpenEditor {
    /** Where the document lives, or null while it exists only here. */
    val uri: Uri?
    val title: String
    val isDirty: Boolean
    /** Where the document was last saved. */
    val savedAs: Uri?
    /** The original had a password. */
    val protected: Boolean
    /** There is something to copy, or something has failed. */
    val isOpen: Boolean
    /** What is being done at the moment, in words. */
    val busy: Int?

    fun wantsKeeping(): Boolean
    /** Keeps unsaved work safe when the system ends the app in the background. */
    suspend fun snapshot(file: File): Boolean
    fun close()
}
