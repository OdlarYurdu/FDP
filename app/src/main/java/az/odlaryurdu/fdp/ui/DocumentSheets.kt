package az.odlaryurdu.fdp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.data.LibraryEntry
import az.odlaryurdu.fdp.engine.Shrink
import az.odlaryurdu.fdp.reader.PageParts
import az.odlaryurdu.fdp.reader.ReaderModel

private enum class By { SIZE, PAGES, CHAPTERS }

/** Makes several documents of one. */
@Composable
fun SplitSheet(model: ReaderModel, onDismiss: () -> Unit) = Sheet(onDismiss, stringResource(R.string.split)) {
    val chapters = remember(model.outline, model.pageCount) { PageParts.chapters(model.outline, model.pageCount) }
    var by by rememberSaveable { mutableStateOf(By.SIZE) }
    var size by rememberSaveable { mutableStateOf("1") }
    var pages by rememberSaveable { mutableStateOf("") }
    val parts = when (by) {
        By.SIZE -> PageParts.every(size.trim().toIntOrNull() ?: 0, model.pageCount)
        By.PAGES -> PageParts.parse(pages, model.pageCount).orEmpty()
        By.CHAPTERS -> chapters
    }
    Text(stringResource(R.string.split_text), Modifier.padding(start = 24.dp, end = 24.dp, bottom = 14.dp), style = MaterialTheme.typography.bodyMedium)
    Segments(
        listOfNotNull(By.SIZE to R.string.split_size, By.PAGES to R.string.split_pages, (By.CHAPTERS to R.string.split_chapters).takeIf { chapters.isNotEmpty() }),
        by, Modifier.padding(horizontal = 24.dp),
    ) { by = it }
    val field = Modifier.padding(24.dp, 14.dp, 24.dp, 0.dp).fillMaxWidth().testTag("split-field")
    when (by) {
        By.SIZE -> OutlinedTextField(
            size, { size = it.filter(Char::isDigit).take(5) }, field, label = { Text(stringResource(R.string.split_size_label)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        By.PAGES -> OutlinedTextField(
            pages, { pages = it }, field, label = { Text(stringResource(R.string.split_pages_label)) }, singleLine = true, placeholder = { Text("1-3, 5, 8-${maxOf(8, model.pageCount)}") },
            isError = pages.isNotBlank() && parts.isEmpty(), supportingText = { Text(stringResource(R.string.split_pages_hint, model.pageCount)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false),
        )
        By.CHAPTERS -> Unit
    }
    val many = parts.size > PageParts.MOST
    Text(
        if (many) stringResource(R.string.split_many, PageParts.MOST) else stringResource(R.string.split_n, parts.size), Modifier.padding(24.dp, 12.dp, 24.dp, 0.dp),
        if (many) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
    )
    Button({ onDismiss(); model.copies.split(parts) }, Modifier.fillMaxWidth().padding(24.dp, 16.dp, 24.dp, 0.dp), enabled = parts.isNotEmpty() && !many && parts != listOf(0 until model.pageCount)) {
        Text(stringResource(R.string.split))
    }
}

/** Writes a copy that needs less space. */
@Composable
fun ShrinkSheet(model: ReaderModel, onDismiss: () -> Unit) = Sheet(onDismiss, stringResource(R.string.shrink)) {
    Text(stringResource(R.string.shrink_text), Modifier.padding(start = 24.dp, end = 24.dp, bottom = 10.dp), style = MaterialTheme.typography.bodyMedium)
    ChoiceCard(Icons.Rounded.Tune, stringResource(R.string.shrink_medium), stringResource(R.string.shrink_medium_hint)) { onDismiss(); model.copies.shrink(Shrink.MEDIUM) }
    ChoiceCard(Icons.Rounded.HighQuality, stringResource(R.string.shrink_light), stringResource(R.string.shrink_light_hint)) { onDismiss(); model.copies.shrink(Shrink.LIGHT) }
    ChoiceCard(Icons.Rounded.Compress, stringResource(R.string.shrink_strong), stringResource(R.string.shrink_strong_hint)) { onDismiss(); model.copies.shrink(Shrink.STRONG) }
}

/** What has been made of a document, and what to do with it. */
@Composable
fun MadeDialog(app: AppModel, model: ReaderModel) {
    val made = model.copies.made ?: return
    val context = LocalContext.current
    val close = { model.copies.made = null }
    val one = made.files.singleOrNull()
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(if (made.before > 0) "${sizeText(made.before)} → ${sizeText(made.after)}" else stringResource(R.string.made_n, made.files.size)) },
        text = {
            Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.made_text))
                made.files.forEach { Text(it.name, Modifier.padding(top = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = {
            TextButton({
                runCatching { share(context, made.files.map { app.files.shareUri(it) to "application/pdf" }) }.onFailure { model.say(R.string.msg_no_app) }
            }) { Text(stringResource(R.string.share)) }
            if (one != null) TextButton({ close(); app.open(one.toUri()) }) { Text(stringResource(R.string.open)) }
        },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.close)) } },
    )
}

/** The order in which documents are joined, and the name of what comes out. */
@Composable
fun MergeSheet(chosen: List<LibraryEntry>, onDismiss: () -> Unit, onMerge: (List<LibraryEntry>, String) -> Unit) = Sheet(onDismiss, stringResource(R.string.merge)) {
    var order by rememberSaveable { mutableStateOf(chosen.map { it.uri }) }
    var name by rememberSaveable { mutableStateOf(chosen.first().title.substringBeforeLast('.') + " +${chosen.size - 1}") }
    fun move(from: Int, to: Int) { order = order.toMutableList().apply { add(to, removeAt(from)) } }
    val entries = order.mapNotNull { uri -> chosen.firstOrNull { it.uri == uri } }
    Text(stringResource(R.string.merge_text), Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodyMedium)
    Column(Modifier.padding(start = 24.dp, end = 12.dp, top = 8.dp)) {
        entries.forEachIndexed { i, e ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Text("${i + 1}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                Text(e.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                Row {
                    IconAction(Icons.Rounded.KeyboardArrowUp, R.string.move_up, i > 0) { move(i, i - 1) }
                    IconAction(Icons.Rounded.KeyboardArrowDown, R.string.move_down, i < entries.lastIndex) { move(i, i + 1) }
                }
            }
        }
    }
    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().padding(24.dp, 10.dp, 24.dp, 0.dp), label = { Text(stringResource(R.string.file_name)) }, suffix = { Text(".pdf") }, singleLine = true)
    Button({ onDismiss(); onMerge(entries, name.trim() + ".pdf") }, Modifier.fillMaxWidth().padding(24.dp, 16.dp, 24.dp, 0.dp), enabled = name.isNotBlank()) { Text(stringResource(R.string.merge)) }
}

/** Whether FDP can make pages of it that go into a PDF. */
fun canBeMerged(e: LibraryEntry) = e.title.substringAfterLast('.').lowercase().let { it == "pdf" || it == "docx" || it == "doc" || it in az.odlaryurdu.fdp.word.SLIDES_TYPES || it in az.odlaryurdu.fdp.word.OLD_SLIDES || it in az.odlaryurdu.fdp.text.TextPages.TYPES || it in az.odlaryurdu.fdp.table.XlsxBook.TYPES || it in az.odlaryurdu.fdp.table.old.OldBook.TYPES }
