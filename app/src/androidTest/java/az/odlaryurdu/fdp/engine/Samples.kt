package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.Rect
import java.io.File

/** Documents that several tests need. */
object Samples {
    /** A page with a text field, a check box and a list. */
    fun form(file: File): File {
        val pdf = PDFDocument()
        val page = pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, pdf.newDictionary(), "")
        pdf.insertPage(-1, page)
        val fields = pdf.newArray()
        val annots = pdf.newArray()
        fun field(name: String, type: String, y: Int, init: (PDFObject) -> Unit) {
            val f = pdf.newDictionary()
            f.put("Type", pdf.newName("Annot"))
            f.put("Subtype", pdf.newName("Widget"))
            f.put("FT", pdf.newName(type))
            f.put("T", pdf.newString(name))
            f.put("F", 4)
            f.put("Rect", Rect(72f, y.toFloat(), 272f, y + 24f))
            init(f)
            val ref = pdf.addIndirect(f)
            fields.append(ref)
            annots.append(ref)
        }
        field("name", "Tx", 700) { it.put("DA", pdf.newString("/Helv 12 Tf 0 g")) }
        field("agree", "Btn", 660) {
            val on = pdf.addStream("0 0 24 24 re f", pdf.newDictionary().apply { put("Type", pdf.newName("XObject")); put("Subtype", pdf.newName("Form")); put("BBox", Rect(0f, 0f, 24f, 24f)) })
            val n = pdf.newDictionary().apply { put("Yes", on) }
            it.put("AP", pdf.newDictionary().apply { put("N", n) })
            it.put("V", pdf.newName("Off"))
            it.put("AS", pdf.newName("Off"))
        }
        field("city", "Ch", 620) {
            it.put("Ff", 1 shl 17)
            it.put("DA", pdf.newString("/Helv 12 Tf 0 g"))
            it.put("Opt", pdf.newArray().apply { append(pdf.newString("Bakı")); append(pdf.newString("Gəncə")) })
        }
        page.put("Annots", annots)
        val form = pdf.newDictionary()
        form.put("Fields", fields)
        form.put("DA", pdf.newString("/Helv 12 Tf 0 g"))
        pdf.trailer.get("Root").put("AcroForm", form)
        pdf.save(file.path, "")
        pdf.destroy()
        return file
    }

    /** One text field that is seen on the first and the last of three pages. */
    fun sharedField(file: File): File {
        val pdf = PDFDocument()
        repeat(3) { pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, pdf.newDictionary(), "")) }
        val field = pdf.addIndirect(pdf.newDictionary().apply {
            put("FT", pdf.newName("Tx"))
            put("T", pdf.newString("ad"))
            put("DA", pdf.newString("/Helv 12 Tf 0 g"))
        })
        val kids = pdf.newArray()
        for (p in listOf(0, 2)) {
            val seen = pdf.addIndirect(pdf.newDictionary().apply {
                put("Type", pdf.newName("Annot"))
                put("Subtype", pdf.newName("Widget"))
                put("F", 4)
                put("Rect", Rect(72f, 700f, 272f, 724f))
                put("Parent", field)
                put("P", pdf.findPage(p))
            })
            kids.append(seen)
            pdf.findPage(p).put("Annots", pdf.newArray().apply { append(seen) })
        }
        field.put("Kids", kids)
        pdf.trailer.get("Root").put("AcroForm", pdf.newDictionary().apply { put("Fields", pdf.newArray().apply { append(field) }) })
        pdf.save(file.path, "")
        pdf.destroy()
        return file
    }
}
