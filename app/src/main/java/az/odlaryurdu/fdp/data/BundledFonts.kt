package az.odlaryurdu.fdp.data

import android.content.Context
import az.odlaryurdu.fdp.BuildConfig
import az.odlaryurdu.fdp.engine.FontFamily
import az.odlaryurdu.fdp.engine.FontProvider
import java.io.File

/** Copies the bundled fonts out of the APK when first needed: MuPDF reads fonts from files only. */
class BundledFonts(private val context: Context) : FontProvider {

    override fun fontPath(family: FontFamily, bold: Boolean, italic: Boolean, office: Boolean): String {
        val face = when (family) {
            FontFamily.SANS -> if (office) "Carlito" else "LiberationSans"
            FontFamily.SERIF -> if (office) "Caladea" else "LiberationSerif"
            FontFamily.MONO -> "LiberationMono"
            FontFamily.MATH -> return context.extractAsset("fonts/STIXTwoMath-Regular.ttf").path
        }
        val style = when {
            bold && italic -> "BoldItalic"
            bold -> "Bold"
            italic -> "Italic"
            else -> "Regular"
        }
        return context.extractAsset("fonts/$face-$style.ttf").path
    }
}

/** The asset as a file in private storage; written once per app version. */
@Synchronized
fun Context.extractAsset(name: String): File {
    val dir = File(noBackupFilesDir, "assets-${BuildConfig.VERSION_CODE}")
    val file = File(dir, name)
    if (!file.exists()) {
        file.parentFile!!.mkdirs()
        val part = File(file.path + ".part")
        assets.open(name).use { input -> part.outputStream().use { input.copyTo(it) } }
        check(part.renameTo(file)) { "Cannot store $name" }
    }
    return file
}
