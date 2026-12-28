package az.odlaryurdu.fdp

import android.os.Process
import android.os.SystemClock
import android.util.Log

/** Only for the measurement of one build: when each step of the first opening is done, counted from the start of the app. */
object Steps {
    fun at(what: String) {
        Log.i("FDPStep", "${SystemClock.uptimeMillis() - Process.getStartUptimeMillis()} $what")
    }
}
