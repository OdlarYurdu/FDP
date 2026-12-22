package az.odlaryurdu.fdp.engine

import androidx.test.platform.app.InstrumentationRegistry
import az.odlaryurdu.fdp.data.BundledFonts
import java.io.File

/** Where the engine tests get files and fonts from on a device. */
object TestEnv {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    val fonts: FontProvider get() = BundledFonts(context)
    val tempDir: File get() = File(context.cacheDir, "engine-test").apply { mkdirs() }
}
