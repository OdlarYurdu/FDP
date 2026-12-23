package az.odlaryurdu.fdp

import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import az.odlaryurdu.fdp.engine.Formula
import az.odlaryurdu.fdp.web.FormulaPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Every element of the formula editor, in the web view of the phone. */
@RunWith(AndroidJUnit4::class)
class FormulaTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun drawsEveryElement() {
        val ready = CompletableDeferred<Unit>()
        lateinit var page: FormulaPage
        instrumentation.runOnMainSync {
            page = FormulaPage(instrumentation.targetContext, "\\frac{a}{b}", emptyMap(), emptyMap()) { event, value ->
                if (event == "ready") ready.complete(Unit)
                if (event == "error" || event == "gone" || event == "problem") ready.completeExceptionally(AssertionError("$event: $value"))
            }
            page.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1800, View.MeasureSpec.EXACTLY))
            page.layout(0, 0, 1000, 1800)
        }
        val result = runBlocking {
            withTimeout(60_000) { ready.await() }
            withContext(Dispatchers.Main) {
                val answer = CompletableDeferred<String>()
                page.evaluateJavascript(
                    """(() => {
                      const all = [...fdp.groups.flatMap((g) => g.items), ...fdp.numbers.flat()].map((i) => (Array.isArray(i) ? i[1] : i));
                      const out = [];
                      for (const item of all) {
                        fdp.field.setValue('ab');
                        fdp.put(item + (/[a-zA-Z]$/.test(item) ? ' ' : ''));
                        const tex = fdp.latex();
                        try { out.push({ tex, omml: fdp.toOmml(tex), ...fdp.toDrawing(tex, true) }); } catch (e) { out.push({ tex, error: String(e.message) }); }
                      }
                      return out;
                    })()""",
                ) { answer.complete(it) }
                withTimeout(120_000) { answer.await() }.also { page.close() }
            }
        }
        val all = JSONTokener(result).nextValue() as JSONArray
        assertTrue("${all.length()}", all.length() > 300)
        val failed = (0 until all.length()).map(all::getJSONObject).mapNotNull { o -> o.optString("error").ifEmpty { problemOf(o) }?.let { "${o.getString("tex")}: $it" } }
        assertEquals(emptyList<String>(), failed)
    }

    private fun problemOf(o: JSONObject): String? = runCatching {
        fun number(name: String) = o.getDouble(name).toFloat()
        Formula(o.getString("tex"), number("x"), number("bottom"), number("width"), number("height"), o.getString("ops"))
        check("<m:oMath" in o.getString("omml"))
    }.exceptionOrNull()?.toString()
}
