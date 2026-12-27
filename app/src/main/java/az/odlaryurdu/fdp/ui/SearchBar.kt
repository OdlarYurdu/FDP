package az.odlaryurdu.fdp.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FindReplace
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.SearchOptions
import az.odlaryurdu.fdp.reader.SearchState
import kotlinx.coroutines.delay

/** What a search can do, in a PDF as well as in a Word document. */
interface Searching {
    val state: SearchState
    /** How many matches there are. */
    val count: Int
    val canReplace: Boolean
    fun find(query: String, options: SearchOptions)
    fun go(step: Int)
    fun replace(new: String)
    fun replaceAll(new: String)
}

/**
 * @param replaces whether the row for another text is open at the beginning
 * @param onList shows all matches; null where there is no list
 */
@Composable
fun SearchBar(search: Searching, onClose: () -> Unit, modifier: Modifier = Modifier, replaces: Boolean = false, onList: (() -> Unit)? = null) {
    val s = search.state
    var text by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(s.query, TextRange(s.query.length))) }
    var new by rememberSaveable { mutableStateOf("") }
    var options by remember { mutableStateOf(s.options) }
    var replacing by rememberSaveable { mutableStateOf(replaces) }
    var menu by remember { mutableStateOf(false) }
    /** What the search key of the keyboard has been pressed for. */
    var asked by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { if (s.query.isEmpty()) focus.requestFocus() }
    LaunchedEffect(text.text, options) {
        fun isFound() = text.text == search.state.query && options == search.state.options
        if (isFound()) return@LaunchedEffect
        // Wait for a pause in typing.
        delay(300)
        if (!isFound()) search.find(text.text, options)
    }
    val scheme = MaterialTheme.colorScheme
    val plain = TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, disabledContainerColor = Color.Transparent,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
    )

    @Composable
    fun kinds(modifier: Modifier) = Segments(listOf(false to R.string.search_everywhere, true to R.string.search_word), options.wholeWord, modifier) { options = options.copy(wholeWord = it) }

    @Composable
    fun steps() {
        Box(Modifier.widthIn(min = 56.dp).padding(start = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }, Alignment.Center) {
            when {
                s.query.isBlank() -> Unit
                s.running && search.count == 0 -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                search.count == 0 -> Text(stringResource(R.string.search_none), color = scheme.error, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                else -> Text(
                    "${s.current + 1}/${search.count}" + if (s.more) "+" else "",
                    Modifier.clip(RoundedCornerShape(10.dp)).then(if (onList == null) Modifier else Modifier.clickable(onClickLabel = stringResource(R.string.search_list), role = Role.Button, onClick = onList)).padding(8.dp, 12.dp).testTag("search-count"),
                    if (onList == null) scheme.onSurfaceVariant else scheme.primary, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                )
            }
        }
        IconAction(Icons.Rounded.KeyboardArrowUp, R.string.previous, search.count > 0) { search.go(-1) }
        IconAction(Icons.Rounded.KeyboardArrowDown, R.string.next, search.count > 0) { search.go(1) }
    }
    // On a phone held sideways a second row would be behind the keyboard.
    val window = LocalWindowInfo.current.containerDpSize
    val oneRow = window.height < 480.dp && window.width >= 600.dp
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.close, onClick = onClose)
            TextField(
                text, { text = it }, Modifier.weight(1f).focusRequester(focus).testTag("search-text"), singleLine = true,
                placeholder = { Text(stringResource(R.string.search_hint), maxLines = 1) },
                trailingIcon = if (text.text.isEmpty()) null else ({ IconAction(Icons.Rounded.Close, R.string.clear) { text = TextFieldValue(); focus.requestFocus() } }),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    keyboard?.hide()
                    // While typing, the first match has been found already. The key goes on to the next one when it is pressed again.
                    if (text.text != search.state.query) search.find(text.text, options) else if (asked == text.text) search.go(1)
                    asked = text.text
                }),
                colors = plain,
            )
            if (oneRow) {
                kinds(Modifier.width(184.dp))
                steps()
            }
            Box {
                IconAction(Icons.Rounded.MoreVert, R.string.search_options) { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    Option(R.string.search_case, R.string.search_case_hint, options.matchCase) { options = options.copy(matchCase = it) }
                    Option(R.string.search_diacritics, R.string.search_diacritics_hint, options.ignoreDiacritics) { options = options.copy(ignoreDiacritics = it) }
                    if (search.canReplace) {
                        HorizontalDivider()
                        DropdownMenuItem({ Text(stringResource(R.string.find_replace)) }, { menu = false; replacing = !replacing }, leadingIcon = { Icon(Icons.Rounded.FindReplace, null, Modifier.padding(horizontal = 12.dp)) })
                    }
                }
            }
        }
        if (!oneRow) Row(Modifier.padding(start = 12.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            kinds(Modifier.weight(1f))
            steps()
        }
        if (replacing && search.canReplace) {
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = scheme.outlineVariant.copy(alpha = 0.6f))
            Row(Modifier.padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val can = search.count > 0 && !s.running && s.query == text.text
                TextField(
                    new, { new = it }, Modifier.weight(1f).testTag("replace-text"), singleLine = true, placeholder = { Text(stringResource(R.string.replace_with), maxLines = 1) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), colors = plain,
                )
                TextButton({ search.replace(new) }, enabled = can) { Text(stringResource(R.string.replace)) }
                TextButton({ keyboard?.hide(); search.replaceAll(new) }, enabled = can) { Text(stringResource(R.string.replace_all)) }
            }
        }
    }
}

@Composable
private fun Option(name: Int, hint: Int, on: Boolean, onChange: (Boolean) -> Unit) = DropdownMenuItem(
    {
        Column(Modifier.heightIn(min = 48.dp).padding(vertical = 6.dp)) {
            Text(stringResource(name))
            Text(stringResource(hint), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    },
    { onChange(!on) }, leadingIcon = { Checkbox(on, null, Modifier.padding(horizontal = 12.dp)) },
)
