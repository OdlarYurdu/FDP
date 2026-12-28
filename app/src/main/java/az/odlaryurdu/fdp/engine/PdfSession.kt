package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.Context
import com.artifex.mupdf.fitz.Cookie
import com.artifex.mupdf.fitz.Device
import com.artifex.mupdf.fitz.DisplayList
import com.artifex.mupdf.fitz.DisplayListDevice
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Link
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Outline
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.StructuredText
import java.io.Closeable
import java.io.File

/**
 * One open document. MuPDF documents are not thread safe, so every call must come from the same
 * thread; the app layer guarantees that with a single-thread dispatcher.
 *
 * Editing lives in the helper classes ([annotations], [text], [pages], [forms], [saver]); this
 * class owns the document, the page cache and the undo history they all share.
 */
class PdfSession private constructor(
    internal val document: Document,
    val file: File,
    internal val password: String?,
    internal val fonts: FontProvider,
) : Closeable {

    /** Null for formats that can only be read (EPUB, XPS, CBZ and so on). */
    internal val pdf: PDFDocument? = if (document.isPDF) document.asPDF() else null

    val isPdf get() = pdf != null
    val canAnnotate = pdf != null && document.hasPermission(Document.PERMISSION_ANNOTATE)
    val canEdit = pdf != null && document.hasPermission(Document.PERMISSION_EDIT)
    val canFillForms = pdf != null && (canAnnotate || document.hasPermission(Document.PERMISSION_FORM))
    val canCopy = document.hasPermission(Document.PERMISSION_COPY)

    val annotations by lazy { AnnotationEditor(this) }
    val text by lazy { TextEditor(this) }
    val pages by lazy { PageEditor(this) }
    val forms by lazy { FormEditor(this) }
    val saver by lazy { DocumentSaver(this) }

    private val pageCache = object : LinkedHashMap<Int, Page>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Page>): Boolean {
            if (size <= PAGE_CACHE) return false
            eldest.value.destroy()
            return true
        }
    }
    private val textCache = object : LinkedHashMap<Int, StructuredText>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, StructuredText>): Boolean {
            if (size <= PAGE_CACHE) return false
            eldest.value.destroy()
            return true
        }
    }

    private val letterCache = object : LinkedHashMap<Int, PageText>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PageText>) = size > PAGE_CACHE
    }

    /** A step of the history: [id] keeps "has unsaved changes" right after undo followed by new edits. */
    private class Step(val id: Long, val createdObjects: IntRange?, val pages: Set<Int>) {
        /** Whether this step comes and goes with the one before it. */
        var isJoined = false
        /** Given up while it was being written, so it is not offered to be done again. */
        var isDropped = false
    }

    /** What the running change has said about the pages. Only changes of annotations call [pageChanged]. */
    private val touched = HashSet<Int>()
    private var onlyAnnotations = false

    private val history = ArrayList<Step>()
    private var nextStepId = 1L
    private var savedStepId = 0L

    private val resources = pdf?.let(::Resources)

    init {
        pdf?.enableJournal()
    }

    // ---- Undo history -------------------------------------------------------------------------

    val canUndo get() = pdf?.canUndo() == true
    val canRedo get() = pdf?.canRedo() == true && history.getOrNull(position)?.isDropped != true
    val isDirty get() = currentStepId() != savedStepId

    fun currentStepId(): Long {
        val position = pdf?.undoRedoPosition() ?: 0
        return if (position in 1..history.size) history[position - 1].id else 0L
    }

    internal fun markSaved(step: Long) {
        savedStepId = step
    }

    /**
     * Runs [block] as a single undo step. If it throws, the document is left as it was.
     * @param reuses whether MuPDF may use the fonts and pictures added here again, see [Resources]
     * @param everywhere whether pages may look different that the change does not name
     */
    internal fun <T> edit(label: String, reuses: Boolean = true, everywhere: Boolean = false, block: (PDFDocument) -> T): T {
        val pdf = checkNotNull(pdf) { "Read-only document" }
        val before = pdf.undoRedoPosition()
        val objects = pdf.countObjects()
        touched.clear()
        onlyAnnotations = false
        pdf.beginOperation(label)
        val result = try {
            resources?.restore()
            block(pdf).also { pdf.endOperation() }
        } catch (e: Throwable) {
            if (reuses) runCatching { resources?.keep(objects until pdf.countObjects()) }
            pdf.abandonOperation()
            dropCaches()
            throw e
        }
        val after = pdf.undoRedoPosition()
        if (after != before) {
            while (history.size >= after) history.removeAt(history.lastIndex)
            val changed = if (onlyAnnotations && !everywhere) touched.toSet() else emptySet()
            history.add(Step(nextStepId++, (objects until pdf.countObjects()).takeIf { reuses }, changed))
        }
        return result
    }

    /** Takes out what an undo has left behind. Only for a document that is about to be written and closed. */
    internal fun dropUnused() {
        resources?.takeIf { it.mayBeUnused }?.let { edit("Drop unused") { _ -> it.drop() } }
    }

    /** @return the pages that look different now; empty when that is not known and it can be any of them */
    fun undo(): Set<Int> {
        if (!canUndo) return emptySet()
        dropCaches()
        return several {
            val step = history.getOrNull(pdf!!.undoRedoPosition() - 1)
            step?.createdObjects?.let { resources?.keep(it) }
            pdf.undo()
            step to (step?.isJoined == true)
        }
    }

    /** Takes [next] steps as long as each says that another one belongs to it. */
    private fun several(next: () -> Pair<Step?, Boolean>): Set<Int> {
        val pages = HashSet<Int>()
        var isKnown = true
        do {
            val (step, goesOn) = next()
            if (step == null || step.pages.isEmpty()) isKnown = false else pages += step.pages
        } while (goesOn)
        return if (isKnown) pages else emptySet()
    }

    /** Makes one step of the history of all that were taken since [position], see [position]. */
    fun joinSince(position: Int) {
        for (i in position + 1 until minOf(this.position, history.size)) history[i].isJoined = true
    }

    /** How many steps of the history lie behind the document as it is. */
    val position get() = pdf?.undoRedoPosition() ?: 0

    /** Takes back the change that led to [step] when nothing has been done since, so that it can be made in another way. */
    fun takeBack(step: Long) {
        if (currentStepId() != step) return
        undo()
        history.getOrNull(position)?.isDropped = true
    }

    /** @return as [undo] */
    fun redo(): Set<Int> {
        if (!canRedo) return emptySet()
        dropCaches()
        return several {
            val step = history.getOrNull(pdf!!.undoRedoPosition())
            pdf.redo()
            step to (canRedo && history.getOrNull(pdf.undoRedoPosition())?.isJoined == true)
        }
    }

    // ---- Pages --------------------------------------------------------------------------------

    /** Tells the pages apart wherever they go, as long as this document is open. */
    fun pageKeys(): List<Int> = pdf?.let { pdf -> List(pageCount) { runCatching { pdf.findPage(it).run { if (isIndirect) asIndirect() else null } }.getOrNull() ?: (-1 - it) } } ?: List(pageCount) { it }

    val pageCount: Int get() = document.countPages()

    internal fun page(index: Int): Page = pageCache[index] ?: document.loadPage(index).also { pageCache[index] = it }

    internal fun pdfPage(index: Int): PDFPage = page(index) as PDFPage

    /** Call after changing a page: rebuilds appearances and forgets the extracted text. */
    internal fun pageChanged(index: Int) {
        (page(index) as? PDFPage)?.update()
        touched.add(index)
        onlyAnnotations = true
        oledCache.remove(index)
        forgetText(index)
    }

    /** Call after changing page contents or resources directly: MuPDF has to read the page again. */
    internal fun reloadPage(index: Int) {
        touched.add(index)
        pageCache.remove(index)?.destroy()
        oledCache.remove(index)
        forgetText(index)
    }

    private fun forgetText(index: Int) {
        textCache.remove(index)?.destroy()
        letterCache.remove(index)
    }

    internal fun dropCaches() {
        pageCache.values.forEach { it.destroy() }
        pageCache.clear()
        oledCache.clear()
        textCache.values.forEach { it.destroy() }
        textCache.clear()
        letterCache.clear()
    }

    /** Page sizes in points. For PDF this reads only the page dictionaries, so it is fast on huge files. */
    fun pageSizes(): List<PRect> = List(pageCount, ::pageSize)

    /** A page that cannot be read is an empty sheet: the others are still worth reading. */
    fun pageSize(index: Int): PRect =
        runCatching { pdf?.let { quickPageSize(it, index) } ?: loadedPageSize(index) }.getOrNull()?.takeUnless { it.isEmpty } ?: PRect(0f, 0f, 595f, 842f)

    private fun loadedPageSize(index: Int): PRect = page(index).bounds.toPRect()

    private fun quickPageSize(pdf: PDFDocument, index: Int): PRect? {
        val obj = pdf.findPage(index)
        val media = obj.getInheritable("MediaBox").asRect() ?: return null
        val crop = obj.getInheritable("CropBox").asRect()
        val box = if (crop != null && crop.intersects(media)) {
            PRect(maxOf(crop.x0, media.x0), maxOf(crop.y0, media.y0), minOf(crop.x1, media.x1), minOf(crop.y1, media.y1))
        } else {
            media
        }
        if (box.isEmpty) return null
        val unit = obj.get("UserUnit").let { if (it.isNumber) it.asFloat() else 1f }
        val rotate = obj.getInheritable("Rotate").let { if (it.isNumber) it.asInteger() else 0 }
        val w = box.width * unit
        val h = box.height * unit
        return if (Math.floorMod(rotate, 180) == 90) PRect(0f, 0f, h, w) else PRect(0f, 0f, w, h)
    }

    /**
     * Draws a page, its annotations and form fields. Abort through [cookie] from another thread.
     * @param oled for black paper: draws in colours that suit it, and pictures as they are
     */
    fun draw(index: Int, device: Device, scale: Float, cookie: Cookie?, oled: Boolean = false) {
        if (oled) onBlack(index, device, scale, whole = true) { page(index).run(it, Matrix(scale, scale), cookie) } else page(index).run(device, Matrix(scale, scale), cookie)
    }

    /**
     * Everything that is drawn on a page, read once. It does not need the document any more, so that several threads can draw
     * from it at the same time. Null when that was aborted. The caller destroys it.
     */
    fun sheet(index: Int, cookie: Cookie?, aborted: () -> Boolean): DisplayList? {
        val list = DisplayList(page(index).bounds)
        try {
            quietly(DisplayListDevice(list)) {
                // A damaged page still shows whatever could be read.
                runCatching { page(index).run(it, Matrix(), cookie) }
                it.close()
            }
            if (!aborted()) return list
        } catch (e: Throwable) {
            list.destroy()
            throw e
        }
        list.destroy()
        return null
    }

    /** Whether a page has a picture that takes long to unpack. Each thread that draws a part of it would do that by itself. */
    fun hasLargePicture(index: Int): Boolean {
        if (pdf == null) return true
        var left = 200
        fun look(resources: PDFObject?, depth: Int): Boolean {
            val all = resources?.get("XObject")?.takeIf { it.isDictionary } ?: return false
            for (key in all.keys()) {
                if (left-- <= 0) return true
                val x = all.get(key)
                if (x.get("Subtype").asName() == "Image") {
                    if (x.get("Width").asInteger().toLong() * x.get("Height").asInteger() > LARGE_PICTURE) return true
                } else if (depth < 4 && look(x.get("Resources"), depth + 1)) return true
            }
            return false
        }
        return runCatching { look(pdfPage(index).`object`.getInheritable("Resources"), 0) }.getOrDefault(true)
    }

    /**
     * Lets [draw] use colours for black paper on [device].
     * @param whole whether the page is drawn, and not something of it whose pictures have other numbers
     */
    internal fun onBlack(index: Int, device: Device, scale: Float, whole: Boolean = false, draw: (Device) -> Unit) {
        val ofPage = oledCache.getOrPut(index) { quietly(OledDevice.Lights()) { page(index).run(it, Matrix(), null); OledDevice.Known(it.found, it.written) } }
        val known = if (whole) ofPage else OledDevice.Known(ofPage.lights, ofPage.written)
        val size = pageSize(index)
        quietly(OledDevice(device, known, PRect(size.x0 * scale, size.y0 * scale, size.x1 * scale, size.y1 * scale), scale), draw)
    }

    private val oledCache = HashMap<Int, OledDevice.Known>()

    private inline fun <D : Device, T> quietly(device: D, block: (D) -> T): T = try { block(device) } finally { device.destroy() }

    /**
     * Bounding box of what is printed on the page, used to trim the margins; null for an empty page.
     * Coloured paper counts as empty, and so do the specks and dark edges of a scan.
     */
    fun contentBounds(index: Int): PRect? {
        val full = loadedPageSize(index)
        val pix = page(index).toPixmap(Matrix(TRIM_SCALE, TRIM_SCALE), ColorSpace.DeviceGray, false, true)
        val area = try {
            printedArea(pix.samples, pix.width, pix.height, pix.stride)
        } finally {
            pix.destroy()
        } ?: return null
        val pad = 8f
        return PRect(
            maxOf(full.x0, area[0] / TRIM_SCALE - pad), maxOf(full.y0, area[1] / TRIM_SCALE - pad),
            minOf(full.x1, area[2] / TRIM_SCALE + pad), minOf(full.y1, area[3] / TRIM_SCALE + pad),
        )
    }

    // ---- Navigation ---------------------------------------------------------------------------

    fun outline(): List<OutlineNode> {
        val result = ArrayList<OutlineNode>()
        fun walk(items: Array<Outline>?, depth: Int) {
            items?.forEach { item ->
                val target = resolve(item.uri)
                val internal = target as? LinkTarget.Internal
                result += OutlineNode(item.title.orEmpty().trim(), internal?.page ?: -1, internal?.y, depth, !item.down.isNullOrEmpty())
                walk(item.down, depth + 1)
            }
        }
        walk(document.loadOutline(), 0)
        return result
    }

    fun links(index: Int): List<PageLink> = page(index).links.orEmpty().mapNotNull { link ->
        resolve(link.uri)?.let { PageLink(link.bounds.toPRect(), it) }
    }

    private fun resolve(uri: String?): LinkTarget? {
        if (uri.isNullOrBlank()) return null
        if (Link.isExternal(uri)) return LinkTarget.External(uri)
        val dest = document.resolveLinkDestination(uri) ?: return null
        val page = document.pageNumberFromLocation(dest)
        if (page < 0) return null
        return LinkTarget.Internal(page, if (dest.hasY()) dest.y else null)
    }

    // ---- Text ---------------------------------------------------------------------------------

    internal fun structuredText(index: Int): StructuredText =
        textCache[index] ?: page(index).toStructuredText("preserve-whitespace").also { textCache[index] = it }

    fun plainText(index: Int): String = TextFormula.without(structuredText(index).asText())

    /** The letters of the page, to be selected and read aloud. */
    fun pageText(index: Int): PageText = letterCache[index] ?: PageText(structuredText(index)).also { letterCache[index] = it }

    fun hasText(index: Int): Boolean = plainText(index).isNotBlank()

    fun search(index: Int, query: String, options: SearchOptions): List<SearchHit> {
        if (query.isBlank()) return emptyList()
        var flags = StructuredText.SEARCH_EXACT
        if (!options.matchCase) flags = flags or StructuredText.SEARCH_IGNORE_CASE
        if (options.ignoreDiacritics) flags = flags or StructuredText.SEARCH_IGNORE_DIACRITICS
        // Only for the lines around what was found: most pages have nothing.
        val st by lazy { structuredText(index) }
        // Not StructuredText.search: its Java binding in MuPDF 1.28 passes a missing argument and crashes.
        val lines by lazy { st.blocks.orEmpty().flatMap { b -> b.lines.orEmpty().map { it.chars.orEmpty().toList() } } }
        return page(index).search(query, flags).orEmpty().filter { it.isNotEmpty() }.map { quads -> quads.map { it.toPQuad() } }
            .filter { !options.wholeWord || isWhole(lines, it, query) }.map { SearchHit(index, it, snippetAround(st, it.first())) }
    }

    /** Whether what was found is not a part of a longer word. */
    private fun isWhole(lines: List<List<StructuredText.TextChar>>, quads: List<PQuad>, query: String): Boolean {
        fun isLetter(c: Int) = Character.isLetterOrDigit(c) || Character.getType(c) == Character.NON_SPACING_MARK.toInt()
        /** The line that [quad] lies in, with the first and the last letter that it covers. */
        fun place(quad: PQuad): Triple<Int, Int, Int>? {
            val area = quad.bounds
            var best: Triple<Int, Int, Int>? = null
            for ((i, line) in lines.withIndex()) {
                val covered = line.indices.filter { n -> !line[n].isWhitespace && line[n].quad.toPQuad().bounds.let { area.contains(PPoint(it.centerX, it.centerY)) } }
                if (covered.size > (best?.let { it.third - it.second + 1 } ?: 0)) best = Triple(i, covered.first(), covered.last())
            }
            return best
        }
        if (isLetter(query.codePointAt(0))) place(quads.first())?.let { (i, first, _) ->
            val before = if (first > 0) lines[i][first - 1].c else lines.getOrNull(i - 1)?.let { l -> l.lastOrNull()?.c?.takeIf { it == '-'.code && l.size > 1 && isLetter(l[l.size - 2].c) }?.let { 'a'.code } }
            if (before != null && isLetter(before)) return false
        }
        if (isLetter(query.codePointBefore(query.length))) place(quads.last())?.let { (i, _, last) ->
            val next = lines[i].getOrNull(last + 1)?.c ?: return true
            // The word goes on in the next line.
            val isDivided = next == '-'.code && last + 2 >= lines[i].size && lines.getOrNull(i + 1)?.firstOrNull()?.c?.let(Character::isLowerCase) == true
            if (isLetter(next) || isDivided) return false
        }
        return true
    }

    private fun snippetAround(st: StructuredText, quad: PQuad): String {
        val middle = quad.bounds
        val line = PPoint(middle.centerX, middle.centerY).toFitz()
        val snapped = st.snapSelection(line, PPoint(middle.centerX, middle.centerY).toFitz(), StructuredText.SELECT_LINES)
            ?: return ""
        val b = snapped.toPQuad().bounds
        return st.copy(PPoint(b.x0, b.centerY).toFitz(), PPoint(b.x1, b.centerY).toFitz()).orEmpty().trim()
    }

    // ---- Document data ------------------------------------------------------------------------

    fun info(): DocumentInfo {
        fun meta(key: String) = document.getMetaData(key).orEmpty()
        val size = if (pageCount > 0) loadedPageSize(0) else PRect(0f, 0f, 0f, 0f)
        return DocumentInfo(
            title = meta(Document.META_INFO_TITLE),
            author = meta(Document.META_INFO_AUTHOR),
            subject = meta(Document.META_INFO_SUBJECT),
            keywords = meta(Document.META_INFO_KEYWORDS),
            creator = meta(Document.META_INFO_CREATOR),
            producer = meta(Document.META_INFO_PRODUCER),
            created = meta(Document.META_INFO_CREATIONDATE),
            modified = meta(Document.META_INFO_MODIFICATIONDATE),
            format = meta(Document.META_FORMAT),
            encryption = meta(Document.META_ENCRYPTION),
            pageCount = pageCount,
            widthPt = size.width,
            heightPt = size.height,
        )
    }

    fun setInfo(title: String, author: String, subject: String, keywords: String) = edit("Properties") {
        it.setMetaData(Document.META_INFO_TITLE, title)
        it.setMetaData(Document.META_INFO_AUTHOR, author)
        it.setMetaData(Document.META_INFO_SUBJECT, subject)
        it.setMetaData(Document.META_INFO_KEYWORDS, keywords)
    }

    fun layers(): List<LayerInfo> {
        val pdf = pdf ?: return emptyList()
        return List(pdf.countLayers()) { LayerInfo(it, pdf.getLayerName(it).orEmpty(), pdf.isLayerVisible(it)) }
    }

    fun setLayerVisible(index: Int, visible: Boolean) {
        pdf?.setLayerVisible(index, visible)
        dropCaches()
    }

    fun attachments(): List<AttachmentInfo> = attachmentObjects().mapIndexed { i, spec ->
        val params = pdf!!.getFilespecParams(spec)
        AttachmentInfo(i, params.filename.orEmpty().ifBlank { "file-${i + 1}" }, params.size)
    }

    fun attachmentBytes(key: Int): ByteArray =
        pdf!!.loadEmbeddedFileContents(attachmentObjects()[key]).asByteArray()

    private fun attachmentObjects(): List<PDFObject> {
        val pdf = pdf ?: return emptyList()
        val result = ArrayList<PDFObject>()
        // A damaged tree may lead back to itself.
        var left = 10_000
        fun walk(node: PDFObject, depth: Int) {
            if (depth > 16 || !node.isDictionary || left-- <= 0) return
            val names = node.get("Names")
            if (names.isArray) for (i in 1 until names.size() step 2) {
                val spec = names.get(i)
                if (pdf.isEmbeddedFile(spec)) result.add(spec)
            }
            val kids = node.get("Kids")
            if (kids.isArray) for (i in 0 until kids.size()) walk(kids.get(i), depth + 1)
        }
        walk(pdf.trailer.get("Root").get("Names").get("EmbeddedFiles"), 0)
        return result
    }

    override fun close() {
        dropCaches()
        document.destroy()
    }

    companion object {
        private const val TRIM_SCALE = 0.5f
        private const val PAGE_CACHE = 6
        /** Dots of a picture. */
        private const val LARGE_PICTURE = 700_000L

        /**
         * A thread fit for engine work. MuPDF follows object references recursively when it saves, and
         * a long outline overflows the usual 1 MB stack. The memory is only used if it is needed.
         */
        fun newThread(name: String, work: Runnable) = Thread(null, work, name, 64L * 1024 * 1024)

        /** Loads the engine, which takes a moment the first time. */
        fun warmUp() = Context.init()

        /** Gives up the fonts and pictures that the engine keeps for the next page. It reads them again when it needs them. */
        fun spareMemory() = Context.emptyStore()

        /** @throws PasswordRequiredException when the password is missing or wrong. */
        fun open(file: File, password: String? = null, fonts: FontProvider): PdfSession {
            val doc = Document.openDocument(file.path)
            try {
                if (doc.needsPassword() && (password == null || !doc.authenticatePassword(password))) {
                    throw PasswordRequiredException()
                }
                return PdfSession(doc, file, password, fonts)
            } catch (e: Throwable) {
                doc.destroy()
                throw e
            }
        }
    }
}

internal fun PDFObject.asRect(): PRect? {
    if (!isArray || size() < 4) return null
    val v = FloatArray(4) { get(it).let { o -> if (o.isNumber) o.asFloat() else return null } }
    return PRect(minOf(v[0], v[2]), minOf(v[1], v[3]), maxOf(v[0], v[2]), maxOf(v[1], v[3]))
}
