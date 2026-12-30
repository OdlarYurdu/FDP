package az.odlaryurdu.fdp.reader

import androidx.annotation.StringRes
import az.odlaryurdu.fdp.R
import java.io.FileNotFoundException

/** Something to tell the user, in the language of the app. */
class Message(@param:StringRes val text: Int, vararg val args: Any) {
    override fun equals(other: Any?) = other is Message && other.text == text && other.args.contentEquals(args)
    override fun hashCode() = 31 * text + args.contentHashCode()

    companion object {
        /** What went wrong, in words that help. Only what nobody could foresee is told as the system calls it. */
        fun of(e: Throwable, @StringRes other: Int = R.string.msg_failed): Message {
            val causes = generateSequence(e) { it.cause }.take(8).toList()
            return when {
                causes.any { c -> c.message.orEmpty().let { "ENOSPC" in it || "No space left" in it || "EDQUOT" in it } } -> Message(R.string.msg_no_space)
                causes.any { it is OutOfMemoryError } -> Message(R.string.msg_too_large)
                causes.any { it is SecurityException || it is FileNotFoundException && "EACCES" in it.message.orEmpty() } -> Message(R.string.msg_not_allowed)
                causes.any { it is FileNotFoundException } -> Message(R.string.msg_no_access)
                else -> Message(other, e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName)
            }
        }
    }
}
