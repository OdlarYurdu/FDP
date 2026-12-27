package az.odlaryurdu.fdp.word

import android.app.ActivityManager
import android.content.Context
import android.view.View
import az.odlaryurdu.fdp.web.OfflinePage

/**
 * The page that lays out the next Word document or presentation, made before it is needed. Its script is large, and a
 * phone needs a second or more to begin with it. Each page gets one document only, so none can learn anything of another.
 * For the main thread.
 */
object PageAhead {
    private const val ENOUGH_MEMORY = 3_500_000_000L

    private var page: OfflinePage? = null

    /** Whether the phone has the memory to keep a page that may never be used. */
    fun isWorth(context: Context): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        return !manager.isLowRamDevice && memory.totalMem > ENOUGH_MEMORY && !memory.lowMemory
    }

    fun prepare(context: Context, isSlides: Boolean) {
        if (page?.let { if (isSlides) it is SlidesPage else it is WordPage } == true) return
        forget()
        page = if (isSlides) SlidesPage(context, null, on = ::on) else WordPage(context, null, printing = true, author = "", on = ::on)
        layOut(page!!)
    }

    /** Nobody looks at the page yet, so whatever it has to tell now means that it is of no use. */
    private fun on(event: String, value: Any?) {
        if (event != "problem") forget()
    }

    /** It may never be shown, but without a size it would lay nothing out. */
    private fun layOut(page: OfflinePage) {
        page.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 1200, 1600)
    }

    private inline fun <reified T : OfflinePage> take(): T? = (page as? T)?.also { page = null }

    fun word(context: Context, on: (String, Any?) -> Unit): WordPage =
        take<WordPage>()?.also { it.on = on } ?: WordPage(context, null, printing = true, author = "", on = on).also(::layOut)

    fun slides(context: Context, on: (String, Any?) -> Unit): SlidesPage =
        take<SlidesPage>()?.also { it.on = on } ?: SlidesPage(context, null, on = on).also(::layOut)

    fun forget() {
        page?.close()
        page = null
    }
}
