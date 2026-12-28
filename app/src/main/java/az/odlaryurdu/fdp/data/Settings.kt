package az.odlaryurdu.fdp.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.edit
import az.odlaryurdu.fdp.engine.AnnotStyle
import az.odlaryurdu.fdp.engine.PictureLayout
import az.odlaryurdu.fdp.reader.ColorMode
import az.odlaryurdu.fdp.reader.FitMode
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.reader.PageFlow
import az.odlaryurdu.fdp.reader.Tool
import az.odlaryurdu.fdp.scan.Filter
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** OLED is dark with true black, for which such screens switch their pixels off. */
enum class ThemeMode { SYSTEM, LIGHT, DARK, OLED }

/** User preferences: readable as Compose state, stored as soon as they change. */
class Settings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var theme by enum(ThemeMode.SYSTEM)
    var dynamicColor by boolean(false)
    var colorMode by enum(ColorMode.NORMAL, ColorMode.FORMER)
    /** Share of the blue light that the eye comfort mode holds back. */
    var comfort by float(ColorMode.COMFORT_DEFAULT)
    var flow by enum(PageFlow.SINGLE)
    var continuous by boolean(true)
    var rtl by boolean(false)
    var fit by enum(FitMode.WIDTH)
    var trimMargins by boolean(false)
    var keepScreenOn by boolean(true)
    var author by string("")
    var speechRate by float(1f)
    var lastStamp by string("Approved")
    /** Whether the eraser takes the whole stroke that it touches. */
    var eraseWhole by boolean(true)
    /** Radius of the eraser that takes only what is under it (dp). */
    var eraserSize by float(10f)
    /** How new scans are to look. */
    var scanFilter by enum(Filter.DOCUMENT)
    /** Whether the camera takes a photo by itself when a page is held still. */
    var scanAuto by boolean(true)
    var scanSound by boolean(true)
    /** Whether the camera tells how a photo that did not turn out well could be taken better. */
    var scanTips by boolean(true)
    var pictureQuality by enum(Images.Quality.MEDIUM)
    var pictureLayout by enum(PictureLayout.PICTURE)
    /** Whether what is only there for fun can be found in the menus. */
    var darkSide by boolean(false)
    var checkUpdates by boolean(true)
    /** Version and day on which the user chose to update later. */
    var updatePostponed by string("")

    private val styles = HashMap<Tool, MutableState<AnnotStyle>>()

    /** Every tool remembers its own colour and width. */
    fun style(tool: Tool): AnnotStyle = styleState(tool).value

    fun setStyle(tool: Tool, style: AnnotStyle) {
        styleState(tool).value = style
        prefs.edit {
            putString("style.${tool.name}", listOf(style.color, style.fillColor ?: "-", style.opacity, style.width, style.fontSize).joinToString(";"))
        }
    }

    private fun styleState(tool: Tool) = styles.getOrPut(tool) {
        val saved = prefs.getString("style.${tool.name}", null)?.split(';')
        val style = saved?.takeIf { it.size == 5 }?.let {
            runCatching { AnnotStyle(it[0].toInt(), it[1].toIntOrNull(), it[2].toFloat(), it[3].toFloat(), it[4].toFloat()) }.getOrNull()
        }
        mutableStateOf(style ?: tool.defaultStyle)
    }

    private inner class Pref<T>(initial: (String) -> T, private val write: SharedPreferences.Editor.(String, T) -> Unit, name: String) :
        ReadWriteProperty<Settings, T> {
        private val state = mutableStateOf(initial(name))
        override fun getValue(thisRef: Settings, property: KProperty<*>) = state.value
        override fun setValue(thisRef: Settings, property: KProperty<*>, value: T) {
            state.value = value
            prefs.edit { write(property.name, value) }
        }
    }

    private class Provider<T>(val create: (String) -> ReadWriteProperty<Settings, T>) {
        operator fun provideDelegate(thisRef: Settings, property: KProperty<*>) = create(property.name)
    }

    private fun boolean(default: Boolean) =
        Provider { n -> Pref({ prefs.getBoolean(it, default) }, { k, v -> putBoolean(k, v) }, n) }

    private fun float(default: Float) =
        Provider { n -> Pref({ prefs.getFloat(it, default) }, { k, v -> putFloat(k, v) }, n) }

    private fun string(default: String) =
        Provider { n -> Pref({ prefs.getString(it, null) ?: default }, { k, v -> putString(k, v) }, n) }

    private inline fun <reified T : Enum<T>> enum(default: T, former: Map<String, T> = emptyMap()) = Provider { n ->
        Pref({ key -> prefs.getString(key, null)?.let { v -> enumValues<T>().firstOrNull { it.name == v } ?: former[v] } ?: default }, { k, v -> putString(k, v.name) }, n)
    }
}
