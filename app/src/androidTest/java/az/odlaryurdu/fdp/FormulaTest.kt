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

    /** What [script] answers in the page of the editor. */
    private fun ask(script: String): String {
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
        return runBlocking {
            withTimeout(60_000) { ready.await() }
            withContext(Dispatchers.Main) {
                val answer = CompletableDeferred<String>()
                page.evaluateJavascript(script) { answer.complete(it) }
                withTimeout(120_000) { answer.await() }.also { page.close() }
            }
        }
    }

    @Test fun drawsEveryElement() {
        val result = ask(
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
        )
        val all = JSONTokener(result).nextValue() as JSONArray
        assertTrue("${all.length()}", all.length() > 300)
        val failed = (0 until all.length()).map(all::getJSONObject).mapNotNull { o -> o.optString("error").ifEmpty { problemOf(o) }?.let { "${o.getString("tex")}: $it" } }
        assertEquals(emptyList<String>(), failed)
    }

    /** A key takes away one letter, never all that is around it. */
    @Test fun deletesLetterByLetter() {
        val result = ask(
            """(() => {
              const erase = [...document.querySelectorAll('#keys button')].at(-1);
              const signs = () => fdp.toOmml(fdp.latex()).replace(/<[^>]*>/g, '').length;
              const out = [];
              for (const tex of ['\\begin{cases}x+y=5\\\\x-y=1\\end{cases}', '\\overline{z_1+z_2}', '{\\left(\\frac{a}{b}\\right)}^{2}', 'v_{\\operatorname{çıxış}}', '\\mu_0\\varepsilon_0', '\\text{sıxlıq 5\\% Ə}']) {
                fdp.field.setValue(tex);
                fdp.field.position = fdp.field.lastOffset;
                for (let n = 0; n < 60 && fdp.latex(); n++) {
                  const before = signs();
                  erase.click();
                  if (before - signs() > 2) out.push(tex + ' lost ' + (before - signs()) + ' at ' + n);
                }
                if (fdp.latex()) out.push(tex + ' stays ' + fdp.latex());
              }
              fdp.field.setValue('\\mu_0\\varepsilon_0');
              fdp.field.position = fdp.field.lastOffset - 3;
              erase.click();
              try { fdp.toOmml(fdp.latex()); fdp.toDrawing('\\text{Əmsal ı}', true); } catch (e) { out.push(String(e.message)); }
              if (getComputedStyle(fdp.field).webkitUserSelect === 'none') out.push('hears no finger');
              return out;
            })()""",
        )
        assertEquals("[]", result)
    }

    private fun problemOf(o: JSONObject): String? = runCatching {
        fun number(name: String) = o.getDouble(name).toFloat()
        Formula(o.getString("tex"), number("x"), number("bottom"), number("width"), number("height"), o.getString("ops"))
        check("<m:oMath" in o.getString("omml"))
    }.exceptionOrNull()?.toString()
}
