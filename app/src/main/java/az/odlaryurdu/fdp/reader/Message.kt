package az.odlaryurdu.fdp.reader

import androidx.annotation.StringRes
import az.odlaryurdu.fdp.KnownProblem
import az.odlaryurdu.fdp.R
import java.io.FileNotFoundException

/** Something to tell the user, in the language of the app. */
class Message(@param:StringRes val text: Int, vararg val args: Any) {
    override fun equals(other: Any?) = other is Message && other.text == text && other.args.contentEquals(args)
    override fun hashCode() = 31 * text + args.contentHashCode()

    companion object {
        /** What went wrong, in words that help. What nobody could foresee is told as [unforeseen], and only the log has the rest. */
        fun of(e: Throwable, @StringRes unforeseen: Int = R.string.msg_unexpected): Message {
            val causes = generateSequence(e) { it.cause }.take(8).toList()
            fun says(vararg words: String) = causes.any { c -> words.any { it in c.message.orEmpty() } }
            return Message(when {
                says("ENOSPC", "No space left", "EDQUOT", "not enough space") -> R.string.msg_no_space
                causes.any { it is KnownProblem } -> causes.firstNotNullOf { it as? KnownProblem }.text
                causes.any { it is OutOfMemoryError } -> R.string.msg_too_large
                causes.any { it is SecurityException || it is FileNotFoundException && "EACCES" in it.message.orEmpty() } -> R.string.msg_not_allowed
                causes.any { it is FileNotFoundException } -> R.string.msg_no_access
                else -> unforeseen.also { e.printStackTrace() }
            })
        }
    }
}
