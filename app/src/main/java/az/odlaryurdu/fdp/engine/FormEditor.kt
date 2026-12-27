package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.PDFWidget

/** Reads and fills interactive form fields. */
class FormEditor internal constructor(private val session: PdfSession) {

    val hasForm get() = session.pdf?.hasAcroForm() == true

    fun fields(page: Int): List<FormField> {
        if (!hasForm) return emptyList()
        return session.pdfPage(page).widgets.orEmpty().mapIndexedNotNull { i, w ->
            val kind = when (w.fieldType) {
                PDFWidget.TYPE_TEXT -> FieldKind.TEXT
                PDFWidget.TYPE_CHECKBOX -> FieldKind.CHECKBOX
                PDFWidget.TYPE_RADIOBUTTON -> FieldKind.RADIO
                PDFWidget.TYPE_COMBOBOX -> FieldKind.COMBO
                PDFWidget.TYPE_LISTBOX -> FieldKind.LIST
                PDFWidget.TYPE_SIGNATURE -> FieldKind.SIGNATURE
                PDFWidget.TYPE_BUTTON -> FieldKind.BUTTON
                else -> return@mapIndexedNotNull null
            }
            val isText = kind == FieldKind.TEXT
            FormField(
                page = page,
                index = i,
                kind = kind,
                rect = w.bounds.toPRect(),
                label = w.label.orEmpty().ifBlank { w.name.orEmpty() },
                value = if (kind == FieldKind.COMBO || kind == FieldKind.LIST) shownChoice(w) else w.value.orEmpty(),
                options = if (kind == FieldKind.COMBO || kind == FieldKind.LIST) w.options.orEmpty().toList() else emptyList(),
                multiline = isText && w.isMultiline,
                password = isText && w.isPassword,
                maxLength = if (isText) w.maxLen else 0,
                readOnly = w.isReadOnly,
                signed = kind == FieldKind.SIGNATURE && w.isSigned,
            )
        }
    }

    /** An option can have one name for the reader and another for the file, which keeps the latter as the value. */
    private fun shownChoice(w: PDFWidget): String {
        val value = w.value.orEmpty()
        val options = w.`object`.get("Opt").let { if (it.isArray) it else w.`object`.get("Parent").get("Opt") }
        if (!options.isArray) return value
        return (0 until options.size()).map(options::get).firstOrNull { it.isArray && it.size() == 2 && it.get(0).asString() == value }?.get(1)?.asString() ?: value
    }

    fun setText(field: FormField, value: String) = change(field) { it.setTextValue(value) }

    fun setChoice(field: FormField, value: String) = change(field) { it.setChoiceValue(value) }

    fun toggle(field: FormField) = change(field) { it.toggle() }

    /** @return other pages on which the field can be seen as well */
    private fun change(field: FormField, block: (PDFWidget) -> Unit): List<Int> {
        val others = session.edit("Fill form", everywhere = true) { pdf ->
            val widget = session.pdfPage(field.page).widgets.orEmpty().getOrNull(field.index) ?: return@edit emptyList<Int>()
            block(widget)
            widget.update()
            session.pageChanged(field.page)
            // Fields with the same name share a value and may sit on other pages. Looking for them takes a while.
            val kids = widget.`object`.get("Parent").get("Kids")
            val here = pdf.findPage(field.page).asIndirect()
            if (!kids.isArray || (0 until kids.size()).all { i -> kids.get(i).get("P").let { it.isIndirect && it.asIndirect() == here } }) return@edit emptyList<Int>()
            val name = widget.name
            (0 until session.pageCount).filter { p ->
                p != field.page && runCatching { session.pdfPage(p).widgets.orEmpty().any { it.name == name } }.getOrDefault(false)
            }.onEach(session::pageChanged)
        }
        session.dropCaches()
        return others
    }

    val hasSignatures get() = (session.pdf?.countSignatures() ?: 0) > 0

    /** The signature fields of one page, so that a long document can be looked through bit by bit. */
    fun signatures(page: Int): List<SignatureInfo> =
        session.pdfPage(page).widgets.orEmpty().filter { it.fieldType == PDFWidget.TYPE_SIGNATURE }.map { w ->
            val signed = w.isSigned
            val name = if (signed) w.`object`.get("V").get("Name").let { if (it.isString) it.asString() else "" } else ""
            val state = when {
                !signed -> SignatureState.UNSIGNED
                w.incrementalChangeAfterSigning() -> SignatureState.CHANGED_AFTER_SIGNING
                else -> SignatureState.UNCHANGED
            }
            SignatureInfo(page, w.bounds.toPRect(), name.ifBlank { w.label.orEmpty() }, state)
        }
}
