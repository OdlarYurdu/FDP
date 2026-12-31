package az.odlaryurdu.fdp

import androidx.annotation.StringRes
import java.io.IOException

/** Something that FDP itself has found in the way. The user is told [text], which is a whole sentence. */
class KnownProblem(@param:StringRes val text: Int, cause: Throwable? = null) : IOException("Known problem", cause)
