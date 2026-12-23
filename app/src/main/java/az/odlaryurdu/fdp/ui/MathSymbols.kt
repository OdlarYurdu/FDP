package az.odlaryurdu.fdp.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import az.odlaryurdu.fdp.R
import androidx.compose.ui.text.font.FontFamily as ComposeFontFamily

/** Signs that can stand in a line of text; whole formulas are written in the formula editor. */
private val SYMBOLS = listOf(
    R.string.math_letters to letters(0x1D44E, 26) + "ℎ𝜋𝜃𝜑𝜔𝜆𝜇𝜎𝜌𝛼𝛽𝛾𝛿𝜀" + letters(0x1D434, 26) + "ℝℕℤℚℂℙ𝔼",
    R.string.math_operators to "∫∬∭∮∯∰∑∏∐√∛∜∂∇∆∞±∓×÷·∗∘∙⊕⊖⊗⊙¬∧∨%‰!′″°",
    R.string.math_relations to "=≠≈≡≅∼≃<>≤≥⩽⩾≪≫∝∥⊥∠∣∤≔≜",
    R.string.math_sets to "∈∉∋∅∩∪⊂⊃⊆⊇⊄⊅∖∀∃∄∴∵⊢⊨",
    R.string.math_greek to "αβγδεζηθικλμνξπρστυφχψωϵϑϕϱςΓΔΘΛΞΠΣΥΦΨΩ",
    R.string.math_indices to "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾ⁿⁱ₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎ₐₑₒₓₙₘᵢⱼ",
    R.string.math_others to "←→↑↓↔⇐⇒⇔↦⇌½⅓¼¾⅔ℏℓℜℑℵ⟨⟩⌊⌋⌈⌉‖…⋯⋮",
).map { (name, signs) -> name to signs.codePoints().toArray().map { String(Character.toChars(it)) } }

/** In Unicode the italic h is missing from its row. */
private fun letters(first: Int, count: Int) = (first until first + count).filter { it != 0x1D455 }.joinToString("") { String(Character.toChars(it)) }

@Composable
fun MathSymbols(onPick: (String) -> Unit) {
    var group by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current
    val font = remember { ComposeFontFamily(Typeface.createFromAsset(context.assets, MATH_FONT)) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
            SYMBOLS.forEachIndexed { i, (name, _) -> FilterChip(i == group, { group = i }, { Text(stringResource(name)) }) }
        }
        LazyHorizontalGrid(GridCells.Fixed(3), Modifier.fillMaxWidth().height(138.dp).testTag("symbols"), contentPadding = PaddingValues(vertical = 3.dp)) {
            items(SYMBOLS[group].second) { sign ->
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { onPick(sign) }, Alignment.Center) {
                    Text(sign, fontFamily = font, fontSize = 21.sp, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

private const val MATH_FONT = "fonts/STIXTwoMath-Regular.ttf"

/** One of the bundled fonts that takes the signs it lacks from the mathematics font. Not every phone has them. */
fun textFont(context: Context, face: String): ComposeFontFamily {
    fun font(name: String) = Font.Builder(context.assets, "fonts/$name.ttf").build()
    val base = FontFamily.Builder(font("Liberation$face-Regular"))
    for (style in listOf("Bold", "Italic", "BoldItalic")) base.addFont(font("Liberation$face-$style"))
    return ComposeFontFamily(
        Typeface.CustomFallbackBuilder(base.build()).addCustomFallback(FontFamily.Builder(font("STIXTwoMath-Regular")).build()).setSystemFallback("sans-serif").build(),
    )
}
