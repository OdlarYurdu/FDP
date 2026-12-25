package az.odlaryurdu.fdp.engine.word

import az.odlaryurdu.fdp.engine.AnnotKind
import az.odlaryurdu.fdp.engine.Note
import java.io.File
import kotlin.math.roundToInt

/** Everything that was marked and written in a document, by itself. [page] and [kind] name things in the user's language. */
class NotesDocument(private val title: String, private val notes: List<Note>, private val page: (Int) -> String, private val kind: (AnnotKind) -> String) {

    /** What stands next to a note: who, or what it is when that does not show. */
    private fun detail(n: Note) = listOfNotNull(kind(n.annot.kind).takeIf { n.marked.isEmpty() || n.annot.kind != AnnotKind.HIGHLIGHT }, n.annot.author.ifBlank { null }).joinToString(" · ")

    fun text() = buildString {
        append(title).append('\n')
        for ((p, there) in notes.groupBy { it.annot.id.page }) {
            append('\n').append(page(p)).append('\n')
            for (n in there) {
                append('\n')
                if (n.marked.isNotEmpty()) append('“').append(n.marked).append("”\n")
                if (n.comment.isNotEmpty()) append(if (n.marked.isEmpty()) "" else "→ ").append(n.comment).append('\n')
                detail(n).let { if (it.isNotEmpty()) append('(').append(it).append(")\n") }
            }
        }
    }

    fun writeWord(file: File) {
        val empty = WordDocument.blank()
        val body = empty.body
        val large = body.copy(look = body.look.copy(bold = true), size = 18f)
        val medium = body.copy(look = body.look.copy(bold = true, color = 0x4A3FC4), size = 13f)
        val small = body.copy(look = body.look.copy(color = 0x6B6B6B), size = 9f)
        val blocks = arrayListOf<Block>(ParagraphBlock(listOf(TextRun(title, large)), size = 18f).apply { heading = 1 })
        for ((p, there) in notes.groupBy { it.annot.id.page }) {
            blocks += ParagraphBlock(listOf(TextRun(page(p), medium)), before = 16f, size = 13f).apply { heading = 2 }
            for (n in there) {
                var before = 9f
                fun add(text: String, look: RunLook, left: Float) = text.split('\n').filter(String::isNotBlank).forEach {
                    blocks += ParagraphBlock(listOf(TextRun(it.trim(), look)), left = left, before = before, size = look.size)
                    before = 2f
                }
                add(n.marked, when (n.annot.kind) {
                    AnnotKind.STRIKEOUT -> body.copy(strike = true)
                    AnnotKind.UNDERLINE, AnnotKind.SQUIGGLY -> body.copy(underline = true)
                    else -> body.copy(background = light(n.annot.color ?: 0xFFE95C))
                }, 0f)
                add(n.comment, body, if (n.marked.isEmpty()) 0f else 18f)
                add(detail(n), small, if (n.marked.isEmpty()) 0f else 18f)
            }
        }
        val section = empty.sections[0].let { Section(it.width, it.height, it.margins, it.columns, true, blocks) }
        file.outputStream().use { DocxWriter(WordContent(listOf(section), empty.running, body, mapOf(1 to large, 2 to medium)), title).write(it) }
    }

    /** Dark letters have to stay readable on it. */
    private fun light(color: Int): Int = listOf(16, 8, 0).fold(0) { all, shift ->
        val c = color shr shift and 0xFF
        all shl 8 or (c + (255 - c) * 0.45f).roundToInt()
    }
}
