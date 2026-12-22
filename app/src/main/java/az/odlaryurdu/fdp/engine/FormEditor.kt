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
                value = w.value.orEmpty(),
                options = if (kind == FieldKind.COMBO || kind == FieldKind.LIST) w.options.orEmpty().toList() else emptyList(),
                multiline = isText && w.isMultiline,
                password = isText && w.isPassword,
                maxLength = if (isText) w.maxLen else 0,
                readOnly = w.isReadOnly,
                signed = kind == FieldKind.SIGNATURE && w.isSigned,
            )
        }
    }

    fun setText(field: FormField, value: String) = change(field) { it.setTextValue(value) }

    fun setChoice(field: FormField, value: String) = change(field) { it.setChoiceValue(value) }

    fun toggle(field: FormField) = change(field) { it.toggle() }

    private fun change(field: FormField, block: (PDFWidget) -> Unit) {
        session.edit("Fill form") {
            val widget = session.pdfPage(field.page).widgets.orEmpty().getOrNull(field.index) ?: return@edit
            block(widget)
            widget.update()
            session.pageChanged(field.page)
        }
        // Fields with the same name share a value and may sit on other pages.
        session.dropCaches()
    }

    fun signatures(): List<SignatureInfo> {
        val pdf = session.pdf ?: return emptyList()
        if (pdf.countSignatures() == 0) return emptyList()
        return (0 until session.pageCount).flatMap { page ->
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
    }
}
