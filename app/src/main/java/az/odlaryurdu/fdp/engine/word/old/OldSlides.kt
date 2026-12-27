package az.odlaryurdu.fdp.engine.word.old

import az.odlaryurdu.fdp.engine.word.DocxWriter.Companion.escape
import az.odlaryurdu.fdp.engine.remembered
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.DateFormat
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Presentations of PowerPoint 97 to 2003 (.ppt). They become a PPTX, which is read, changed and saved like any other one. */
object OldSlides {
    /**
     * @throws OldSlidesLocked when it has a password
     * @throws TooOldSlides when it is from before PowerPoint 97
     */
    @Throws(IOException::class)
    fun convert(source: File, target: File) = try {
        CompoundFile(source).use { file -> OldSlidesWriter(OldDeck(file)).let { w -> target.outputStream().buffered().use(w::write) } }
    } catch (e: RuntimeException) {
        // Whatever the file claims, it must not take the app with it.
        throw IOException("Damaged document", e)
    }

    /** Whether [file] is a presentation of the old PowerPoint. */
    fun isOldSlides(file: File): Boolean = try {
        CompoundFile(file).use { it.stream("PowerPoint Document") != null || it.stream("PP40") != null }
    } catch (_: IOException) {
        false
    }
}

/** Writes slides with all their looks: what they take from their master is resolved here, so nothing depends on a second reader. */
internal class OldSlidesWriter(private val deck: OldDeck) {
    /** One file of the presentation with what it points to. */
    private class Part(val slide: OldSlide, val masters: List<OldSlide>, colours: IntArray?) {
        val xml = StringBuilder()
        val links = StringBuilder()
        val scheme = colours ?: PLAIN
        val pictures = HashMap<Int, String>()
        var shapes = 1
        var link = 1
    }

    private var left = MOST_TEXT
    private val types = HashMap<Int, String?>()

    fun write(out: OutputStream) = ZipOutputStream(out).use { zip ->
        fun put(name: String, bytes: ByteArray) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
        }
        fun put(name: String, xml: String) {
            // The same slide can be named any number of times.
            left -= xml.length
            if (left < 0) throw IOException("The document is too large")
            put(name, (HEAD + xml).toByteArray())
        }

        if (deck.slides.isEmpty() || deck.masters.isEmpty()) throw IOException("No slides")
        val masters = deck.masters
        val byId = masters.associateBy { it.id }
        fun chain(s: OldSlide): List<OldSlide> {
            val all = ArrayList<OldSlide>()
            var next = byId[s.master]
            while (next != null && next !in all && all.size < 8) {
                all += next
                next = byId[next.master]
            }
            return all
        }
        fun colours(s: OldSlide, above: List<OldSlide>): IntArray? = s.colours.takeUnless { s.hasColoursOfMaster && above.isNotEmpty() } ?: above.firstNotNullOfOrNull { it.colours } ?: s.colours

        masters.forEachIndexed { i, m ->
            val n = i + 1
            val above = chain(m).filter { it !== m }
            val part = Part(m, listOf(m) + above, colours(m, above))
            master(part, n)
            put("ppt/slideMasters/slideMaster$n.xml", part.xml.toString())
            put("ppt/slideMasters/_rels/slideMaster$n.xml.rels", links("""<Relationship Id="rIdL" Type="$OFFICE/relationships/slideLayout" Target="../slideLayouts/slideLayout$n.xml"/><Relationship Id="rIdT" Type="$OFFICE/relationships/theme" Target="../theme/theme$n.xml"/>""" + part.links))
            put("ppt/slideLayouts/slideLayout$n.xml", """<p:sldLayout $NAMES preserve="1"><p:cSld name="Layout $n"><p:spTree>$ROOT</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>""")
            put("ppt/slideLayouts/_rels/slideLayout$n.xml.rels", links("""<Relationship Id="rIdM" Type="$OFFICE/relationships/slideMaster" Target="../slideMasters/slideMaster$n.xml"/>"""))
            put("ppt/theme/theme$n.xml", theme(part))
        }
        deck.slides.forEachIndexed { i, s ->
            val above = chain(s).ifEmpty { listOf(masters.first()) }
            val part = Part(s, above, colours(s, above))
            slide(part, deck.firstNumber + i)
            put("ppt/slides/slide${i + 1}.xml", part.xml.toString())
            put("ppt/slides/_rels/slide${i + 1}.xml.rels", links("""<Relationship Id="rIdL" Type="$OFFICE/relationships/slideLayout" Target="../slideLayouts/slideLayout${masters.indexOf(above.first()) + 1}.xml"/>""" + part.links))
        }
        put("ppt/presentation.xml", presentation())
        put("ppt/_rels/presentation.xml.rels", links(masters.indices.joinToString("") { """<Relationship Id="rIdM${it + 1}" Type="$OFFICE/relationships/slideMaster" Target="slideMasters/slideMaster${it + 1}.xml"/>""" } +
            deck.slides.indices.joinToString("") { """<Relationship Id="rId${it + 1}" Type="$OFFICE/relationships/slide" Target="slides/slide${it + 1}.xml"/>""" } + """<Relationship Id="rIdT" Type="$OFFICE/relationships/theme" Target="theme/theme1.xml"/>"""))
        put("_rels/.rels", links("""<Relationship Id="rId1" Type="$OFFICE/relationships/officeDocument" Target="ppt/presentation.xml"/>"""))
        // One after the other: together they may not fit into the memory.
        var room = MOST_PICTURES
        for ((n, type) in types) if (type != null) {
            val bytes = deck.pictures[n - 1]()?.bytes ?: ByteArray(0)
            room -= bytes.size
            if (room < 0) throw IOException("The document is too large")
            put("ppt/media/image$n.$type", bytes)
        }
        put("[Content_Types].xml", contents())
    }

    private fun links(inside: String) = """<Relationships xmlns="$PACKAGE/relationships">$inside</Relationships>"""

    // ---- Parts --------------------------------------------------------------------------------

    private fun presentation() = buildString {
        fun side(n: Int, usual: Int) = emu(if (n in 100..32_000) n else usual)
        append("""<p:presentation $NAMES firstSlideNum="${deck.firstNumber}"><p:sldMasterIdLst>""")
        deck.masters.indices.forEach { append("""<p:sldMasterId id="${FIRST_ID + 2 * it}" r:id="rIdM${it + 1}"/>""") }
        append("</p:sldMasterIdLst><p:sldIdLst>")
        deck.slides.indices.forEach { append("""<p:sldId id="${256 + it}" r:id="rId${it + 1}"/>""") }
        append("""</p:sldIdLst><p:sldSz cx="${side(deck.width, 5760)}" cy="${side(deck.height, 4320)}"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>""")
    }

    private fun contents() = buildString {
        append("""<Types xmlns="$PACKAGE/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/>""")
        types.values.filterNotNull().distinct().forEach { append("""<Default Extension="$it" ContentType="image/${if (it == "emf" || it == "wmf") "x-$it" else it}"/>""") }
        fun override(name: String, type: String) = append("""<Override PartName="/ppt/$name.xml" ContentType="application/vnd.openxmlformats-officedocument.$type+xml"/>""")
        override("presentation", "presentationml.presentation.main")
        for (n in 1..deck.masters.size) {
            override("slideMasters/slideMaster$n", "presentationml.slideMaster")
            override("slideLayouts/slideLayout$n", "presentationml.slideLayout")
            override("theme/theme$n", "theme")
        }
        for (n in 1..deck.slides.size) override("slides/slide$n", "presentationml.slide")
        append("</Types>")
    }

    private fun theme(part: Part) = buildString {
        fun colour(n: Int) = """<a:srgbClr val="${rgb(part.scheme[n])}"/>"""
        append("""<a:theme xmlns:a="$DRAWING/main" name="Theme"><a:themeElements><a:clrScheme name="Colours">""")
        // Background, text, shadow, title, fill, three accents. The last two are for links.
        for ((name, n) in listOf("dk1" to 1, "lt1" to 0, "dk2" to 3, "lt2" to 2, "accent1" to 4, "accent2" to 5, "accent3" to 6, "accent4" to 7, "accent5" to 4, "accent6" to 5, "hlink" to 6, "folHlink" to 7)) append("<a:$name>${colour(n)}</a:$name>")
        append("</a:clrScheme>")
        fun font(kind: Int) = escape(look(part, kind, 0).second.font?.let(deck.fonts::getOrNull) ?: "Arial")
        append("""<a:fontScheme name="Fonts"><a:majorFont><a:latin typeface="${font(TITLE)}"/><a:ea typeface=""/><a:cs typeface=""/></a:majorFont><a:minorFont><a:latin typeface="${font(BODY)}"/><a:ea typeface=""/><a:cs typeface=""/></a:minorFont></a:fontScheme>""")
        val fill = """<a:solidFill><a:schemeClr val="phClr"/></a:solidFill>"""
        append("""<a:fmtScheme name="Looks"><a:fillStyleLst>${fill.repeat(3)}</a:fillStyleLst><a:lnStyleLst>${"""<a:ln w="9525">$fill</a:ln>""".repeat(3)}</a:lnStyleLst><a:effectStyleLst>${"<a:effectStyle><a:effectLst/></a:effectStyle>".repeat(3)}</a:effectStyleLst><a:bgFillStyleLst>${fill.repeat(3)}</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>""")
    }

    private fun master(part: Part, n: Int) = with(part) {
        xml.append("<p:sldMaster $NAMES><p:cSld>")
        ground(part, part.masters.firstOrNull { it === part.masters.last() || !it.hasGroundOfMaster } ?: slide)
        xml.append("<p:spTree>$ROOT")
        // A master for titles has what is on the one above it, too.
        for (m in masters.drop(1).takeIf { slide.showsMaster }.orEmpty().reversed()) shapes(part, m) { placed(it) == 0 }
        shapes(part, slide) { placed(it).let { at -> at == 0 || at in 1..4 } }
        xml.append("""</p:spTree></p:cSld><p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>""")
        xml.append("""<p:sldLayoutIdLst><p:sldLayoutId id="${FIRST_ID + 2 * n - 1}" r:id="rIdL"/></p:sldLayoutIdLst><p:txStyles>""")
        for ((name, kind) in listOf("titleStyle" to TITLE, "bodyStyle" to BODY, "otherStyle" to OldText.OTHER)) {
            xml.append("<p:$name>")
            for (level in 0..4) {
                val (paragraph, letters) = look(part, kind, level)
                xml.append(paragraph(part, paragraph, letters, level, "a:lvl${level + 1}pPr", null, letters(part, letters, "a:defRPr")))
            }
            xml.append("</p:$name>")
        }
        xml.append("</p:txStyles></p:sldMaster>")
    }

    private fun slide(part: Part, number: Int) = with(part) {
        xml.append("""<p:sld $NAMES${if (slide.isHidden) " show=\"0\"" else ""}${if (!slide.showsMaster) " showMasterSp=\"0\"" else ""}><p:cSld>""")
        if (!slide.hasGroundOfMaster) ground(part, slide)
        xml.append("<p:spTree>$ROOT")
        val foot = slide.record.first(4057) ?: deck.foot
        val own = HashSet<Int>()
        foots = Foots(foot, number)
        shapes(part, slide) { s -> own += placed(s); true }
        // The date, the foot and the number stand on the master, and each slide says whether it shows them.
        if (slide.showsMaster) masters.firstOrNull()?.let { m -> shapes(part, m) { s -> placed(s).let { it in FOOTS && it !in own && foots.shows(it) } } }
        xml.append("</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>")
    }

    /** What stands in the place of the letters for the number, the date and the foot. */
    private class Foots(record: Record?, val number: Int) {
        private val flags = record?.first(4058)?.body?.u16(2) ?: 0
        private val words = record?.all(4026).orEmpty().associate { it.instance to it.body.utf16(0, it.body.size / 2) }
        fun shows(place: Int) = flags and when (place) { DATE -> 1; NUMBER -> 8; FOOT -> 32; else -> 0 } != 0
        fun text(field: Int): String = when (field) {
            OldText.NUMBER -> "$number"
            OldText.HEADER -> words[1].orEmpty()
            OldText.FOOTER -> words[2].orEmpty()
            else -> if (flags and 4 != 0) words[0].orEmpty() else DateFormat.getDateInstance(DateFormat.SHORT).format(Date())
        }
    }

    private var foots = Foots(null, 1)

    /** The background: the one shape that stands outside of all others. */
    private fun ground(part: Part, from: OldSlide) {
        val shape = from.drawing?.first(0xF004)?.let { Drawings.shape(it.body) } ?: return
        val fill = fill(part, Looks(shape, null, null)) ?: """<a:solidFill><a:srgbClr val="${rgb(part.scheme[0])}"/></a:solidFill>"""
        part.xml.append("<p:bg><p:bgPr>$fill<a:effectLst/></p:bgPr></p:bg>")
    }

    // ---- Shapes -------------------------------------------------------------------------------

    /** What a shape says, else what the one says that it follows in the master, else what is usual in this presentation. */
    private class Looks(val shape: Shape, val above: Shape?, val usual: Shape?) {
        fun value(id: Int) = shape.value(id) ?: above?.value(id) ?: usual?.value(id)
        fun flag(id: Int, bit: Int) = shape.flag(id, bit) ?: above?.flag(id, bit) ?: usual?.flag(id, bit)
    }

    private fun placed(record: Record) = record.first(0xF011)?.first(3011)?.body?.takeIf { it.size >= 5 }?.u8(4) ?: 0

    private fun shapes(part: Part, of: OldSlide, wanted: (Record) -> Boolean) {
        val root = of.drawing?.first(0xF003) ?: return
        // The first one stands for the slide itself.
        for (r in root.parts.drop(1)) if (r.type == 0xF004) { if (wanted(r)) shape(part, r, of) } else if (r.type == 0xF003 && wanted(r)) group(part, r, of, 0)
    }

    private fun area(record: Record): IntArray? {
        record.first(0xF00F)?.body?.let { b -> return IntArray(4) { b.i32(4 * it) } }
        val b = record.first(0xF010)?.body ?: return null
        // The top comes first here.
        return if (b.size >= 16) intArrayOf(b.i32(4), b.i32(0), b.i32(8), b.i32(12)) else intArrayOf(b.s16(2), b.s16(0), b.s16(4), b.s16(6))
    }

    /** Units are the 576th part of an inch. */
    private fun emu(n: Int) = n * 3175L / 2

    private fun place(shape: Shape, area: IntArray, tag: String, inside: IntArray? = null, standsOnHead: Boolean = false): String {
        // It is turned first and turned over then, while it is the other way round in the new format.
        val turn = (((shape.value(4) ?: 0) / 65536.0 * (if (shape.turnedOver != shape.upsideDown) -1 else 1) % 360) + 360) % 360
        var (x0, y0, x1, y1) = area.map { emu(it) }
        if (x1 < x0) x0 = x1.also { x1 = x0 }
        if (y1 < y0) y0 = y1.also { y1 = y0 }
        // The place of a shape that lies on its side is the one it takes up then.
        if (turn in 45.0..<135.0 || turn in 225.0..<315.0) {
            val (x, y) = (x0 + x1) / 2 to (y0 + y1) / 2
            val (w, h) = (y1 - y0) / 2 to (x1 - x0) / 2
            x0 = x - w; x1 = x + w; y0 = y - h; y1 = y + h
        }
        return buildString {
            append("<$tag")
            if (turn != 0.0) append(""" rot="${(turn * 60000).roundToInt()}"""")
            if (shape.turnedOver) append(" flipH=\"1\"")
            if (shape.upsideDown != standsOnHead) append(" flipV=\"1\"")
            append("""><a:off x="$x0" y="$y0"/><a:ext cx="${x1 - x0}" cy="${y1 - y0}"/>""")
            inside?.let { (a, b, c, d) -> append("""<a:chOff x="${emu(a)}" y="${emu(b)}"/><a:chExt cx="${emu(max(c - a, 1))}" cy="${emu(max(d - b, 1))}"/>""") }
            append("</$tag>")
        }
    }

    private fun group(part: Part, record: Record, of: OldSlide, depth: Int) {
        if (depth > 16) return
        val head = record.first(0xF004) ?: return
        val area = area(head) ?: return
        val inside = head.first(0xF009)?.body?.let { b -> IntArray(4) { b.i32(4 * it) } } ?: area
        val shape = Drawings.shape(head.body) ?: return
        val n = ++part.shapes
        part.xml.append("""<p:grpSp><p:nvGrpSpPr><p:cNvPr id="$n" name="Group $n"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr>${place(shape, area, "a:xfrm", inside)}</p:grpSpPr>""")
        for (r in record.parts.dropWhile { it !== head }.drop(1)) if (r.type == 0xF004) shape(part, r, of) else if (r.type == 0xF003) group(part, r, of, depth + 1)
        part.xml.append("</p:grpSp>")
    }

    /** The shape of a master whose place this one takes, with its text. */
    private fun above(part: Part, shape: Shape, place: Int): Shape? {
        val wanted = when (place) { TITLE_PLACE, CENTRE_TITLE, UPRIGHT_TITLE -> setOf(1, 3); BODY_PLACE, SUBTITLE, UPRIGHT_BODY -> setOf(2, 4); in FOOTS -> setOf(place); else -> emptySet() }
        for (m in part.masters) {
            if (m === part.slide) continue
            val all = m.drawing?.first(0xF003)?.all(0xF004).orEmpty()
            val found = shape.value(0x301)?.let { id -> all.firstOrNull { it.first(0xF00A)?.body?.i32(0) == id } } ?: all.firstOrNull { placed(it) in wanted }
            if (found != null) return Drawings.shape(found.body)
        }
        return null
    }

    private fun shape(part: Part, record: Record, of: OldSlide) {
        val shape = Drawings.shape(record.body) ?: return
        if (shape.flags and (DELETED or GROUND) != 0 || shape.flag(0x3BF, 1) == true) return
        val area = area(record) ?: return
        val place = placed(record)
        val isPlace = place != 0
        val looks = Looks(shape, if (isPlace) above(part, shape, place) else null, if (isPlace || shape.kind == PICTURE) null else deck.shape)
        val picture = shape.value(0x104)?.let { picture(part, it) }
        val n = ++part.shapes
        if (picture != null) {
            val cut = listOf(258 to "l", 256 to "t", 259 to "r", 257 to "b").mapNotNull { (id, side) -> shape.value(id)?.takeIf { it != 0 }?.let { """ $side="${it * 100000L / 65536}"""" } }.joinToString("")
            val line = if (looks.flag(0x1FF, 3) == true) line(part, looks) else ""
            val ground = if (looks.flag(0x1BF, 4) == true) fill(part, looks).orEmpty() else ""
            part.xml.append("""<p:pic><p:nvPicPr><p:cNvPr id="$n" name="Picture $n"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr><p:blipFill><a:blip r:embed="$picture"/>${if (cut.isEmpty()) "" else "<a:srcRect$cut/>"}<a:stretch><a:fillRect/></a:stretch></p:blipFill>""" +
                """<p:spPr>${place(shape, area, "a:xfrm")}<a:prstGeom prst="rect"><a:avLst/></a:prstGeom>$ground$line</p:spPr></p:pic>""")
            return
        }
        // A picture that is not there, or a film.
        if (shape.kind == PICTURE && shape.value(0x104) != null) return
        val text = text(part, record, of, place)
        val word = shape.text(Drawings.TEXT)?.takeIf { it.isNotBlank() }
        // An empty place for a text only shows while a presentation is made.
        if (isPlace && place !in 1..4 && text == null) return
        val form = if (word != null) "rect" else FORMS.getOrNull(shape.kind)?.ifEmpty { null } ?: "rect"
        val isLine = form == "line" || form.contains("Connector")
        val fill = if (isLine || word != null || (looks.flag(0x1BF, 4) ?: !isPlace) == false) "<a:noFill/>" else fill(part, looks) ?: "<a:noFill/>"
        val line = if (word == null && (looks.flag(0x1FF, 3) ?: !isPlace)) line(part, looks) else "<a:ln><a:noFill/></a:ln>"
        val holder = PLACES[place]?.let { """<p:ph type="$it"${if (it == "body") " idx=\"1\"" else ""}/>""" }.orEmpty()
        part.xml.append("""<p:sp><p:nvSpPr><p:cNvPr id="$n" name="${if (holder.contains("itle")) "Title" else if (text != null) "Text" else "Shape"} $n"/><p:cNvSpPr${if (shape.kind == TEXT_BOX) " txBox=\"1\"" else ""}/><p:nvPr>$holder</p:nvPr></p:nvSpPr>""" +
            "<p:spPr>${place(shape, area, "a:xfrm", standsOnHead = form == "trapezoid")}${form(shape, form, area)}$fill$line${shadow(part, looks)}</p:spPr>")
        val inside = when {
            text != null -> body(part, looks) to paragraphs(part, text, of, record)
            word != null -> """<a:bodyPr wrap="none" lIns="0" tIns="0" rIns="0" bIns="0" anchor="ctr"/>""" to drawnWord(part, looks, word, area)
            // A place without text must still say that it is one.
            isPlace -> "<a:bodyPr/>" to "<a:p/>"
            else -> null
        }
        if (inside != null) part.xml.append("<p:txBody>${inside.first}<a:lstStyle/>${inside.second}</p:txBody>")
        part.xml.append("</p:sp>")
    }

    /** Names the picture with this number for the part. Null when it cannot be read. */
    private fun picture(part: Part, n: Int): String? {
        val type = types.remembered(n) { deck.pictures.getOrNull(n - 1)?.invoke()?.type } ?: return null
        return part.pictures.remembered(n) {
            part.links.append("""<Relationship Id="rIdP$n" Type="$OFFICE/relationships/image" Target="../media/image$n.$type"/>""")
            "rIdP$n"
        }
    }

    // ---- Forms, fills and lines ---------------------------------------------------------------

    private fun form(shape: Shape, form: String, area: IntArray): String {
        if (shape.kind == 0 || shape.kind == BY_FORMULAS) drawnByHand(shape, area)?.let { return it }
        val width = abs(area[2] - area[0]).coerceAtLeast(1).toDouble()
        val height = abs(area[3] - area[1]).coerceAtLeast(1).toDouble()
        val short = min(width, height)
        fun old(n: Int) = shape.value(0x147 + n)
        // In a square of 21600, while the new forms measure by their shorter side.
        val values: List<Double?> = when (form) {
            "roundRect", "plaque", "plus", "octagon", "bevel", "foldedCorner", "can", "cube" -> listOf(old(0)?.let { a -> (if (form == "foldedCorner") 21600 - a else a) / 21600.0 * (if (form == "can") height / short else 1.0) })
            "triangle" -> listOf(old(0)?.let { it / 21600.0 })
            "parallelogram", "trapezoid", "hexagon" -> listOf(old(0)?.let { it / 21600.0 * width / short })
            "rightArrow", "notchedRightArrow", "stripedRightArrow" -> arrow(21600 - (old(0) ?: 16200), old(1), width / short)
            "leftArrow", "leftRightArrow" -> arrow(old(0) ?: if (form == "leftArrow") 5400 else 4320, old(1), width / short)
            "downArrow" -> arrow(21600 - (old(0) ?: 16200), old(1), height / short)
            "upArrow" -> arrow(old(0) ?: 5400, old(1), height / short)
            "upDownArrow" -> arrow(old(1) ?: 4320, old(0), height / short)
            "wedgeRectCallout", "wedgeRoundRectCallout", "wedgeEllipseCallout", "cloudCallout" -> if (old(0) == null && old(1) == null) emptyList() else listOf(((old(0) ?: 1350) - 10800) / 21600.0, ((old(1) ?: 25920) - 10800) / 21600.0)
            "bentConnector3", "curvedConnector3" -> listOf(old(0)?.let { it / 21600.0 })
            else -> emptyList()
        }
        val list = if (values.isEmpty() || values.any { it == null }) "" else values.withIndex().joinToString("") { (i, v) ->
            """<a:gd name="adj${if (values.size == 1 && form !in NUMBERED) "" else i + 1}" fmla="val ${(v!! * 100_000).roundToInt().coerceIn(-10_000_000, 10_000_000)}"/>"""
        }
        return """<a:prstGeom prst="$form"><a:avLst>$list</a:avLst></a:prstGeom>"""
    }

    /** How thick the shaft is, and how long the head. */
    private fun arrow(head: Int, side: Int?, stretch: Double) = listOf((21600 - 2 * (side ?: 5400)) / 21600.0, head / 21600.0 * stretch)

    private class Numbers(list: Bytes) {
        val count = list.u16(0)
        val size = list.u16(4).let { if (it == 0xFFF0) 4 else it }
        private val all = list.from(6)
        fun pair(n: Int): Pair<Int, Int> = if (size == 8) all.i32(8 * n) to all.i32(8 * n + 4) else all.s16(4 * n) to all.s16(4 * n + 2)
        fun one(n: Int) = all.u16(2 * n)
        fun long(n: Int) = all.i32(size * n) to all.i32(size * n + 4)
        /** What is to be done, and with which three numbers. */
        fun formula(n: Int) = all.u16(8 * n) to IntArray(3) { all.s16(8 * n + 2 + 2 * it) }
    }

    /** The numbers that points are made from. */
    private fun formulas(shape: Shape): DoubleArray {
        val list = shape.list(0x156)?.let(::Numbers)?.takeIf { it.size == 8 } ?: return DoubleArray(0)
        val all = DoubleArray(list.count)
        for (i in all.indices) {
            val (what, given) = list.formula(i)
            // A number itself, a property of the shape, or an earlier formula. The largest number stands for the whole, which is too large for it.
            val (a, b, c) = List(3) { n ->
                val v = given[n]
                if (what shr (13 + n) and 1 == 0) (if (v == 0x7FFF) 100_000.0 else v.toDouble()) else if (v in 0x400..0x47F) all.getOrElse(v - 0x400) { 0.0 } else (shape.value(v) ?: 0).toDouble()
            }
            fun angle(v: Double) = Math.toRadians(v / 65536)
            all[i] = when (what and 0x1FFF) {
                0 -> a + b - c
                1 -> if (c == 0.0) 0.0 else a * b / c
                2 -> (a + b) / 2
                3 -> abs(a)
                4 -> min(a, b)
                5 -> max(a, b)
                6 -> if (a > 0) b else c
                7 -> sqrt(a * a + b * b + c * c)
                8 -> Math.toDegrees(atan2(b, a)) * 65536
                9 -> a * sin(angle(b))
                10 -> a * cos(angle(b))
                11 -> a * cos(atan2(c, b))
                12 -> a * sin(atan2(c, b))
                13 -> sqrt(max(a, 0.0))
                14 -> a + (b - c) * 65536
                15 -> if (b == 0.0) 0.0 else c * sqrt(max(1 - a / b * (a / b), 0.0))
                16 -> a * tan(angle(b))
                else -> 0.0
            }
        }
        return all
    }

    /** A line through points, straight or curved. */
    private fun drawnByHand(shape: Shape, area: IntArray): String? {
        val points = shape.list(0x145)?.let(::Numbers)?.takeIf { it.count > 0 && (it.size == 4 || it.size == 8) } ?: return null
        val parts = shape.list(0x146)?.let(::Numbers)?.takeIf { it.count > 0 && it.size == 2 }
        val left = shape.value(0x140) ?: 0
        val top = shape.value(0x141) ?: 0
        var width = (shape.value(0x142) ?: 21600) - left
        var height = (shape.value(0x143) ?: 21600) - top
        // LibreOffice writes none, and counts in hundredths of a millimetre.
        if (width == 0 && height == 0) { width = abs(area[2] - area[0]) * 2540 / 576; height = abs(area[3] - area[1]) * 2540 / 576 }
        if (width < 0 || height < 0) return null
        val formulas = formulas(shape)
        fun number(v: Int): Int = when {
            points.size == 8 && v ushr 16 == 0x8000 -> formulas.getOrElse(v and 0xFFFF) { 0.0 }.coerceIn(-1e8, 1e8).roundToInt()
            points.size == 4 && v + 0x8000 in formulas.indices -> formulas[v + 0x8000].coerceIn(-1e8, 1e8).roundToInt()
            else -> v
        }
        // LibreOffice writes some ready forms with all points in one place. Then the plain form at least shows where it is.
        val start = points.pair(0).let { number(it.first) to number(it.second) }
        if ((1 until points.count).all { n -> points.pair(n).let { number(it.first) to number(it.second) } == start }) return null
        val path = StringBuilder()
        var next = 0
        fun point(): String {
            val (x, y) = points.pair(next++)
            return """<a:pt x="${number(x) - left}" y="${number(y) - top}"/>"""
        }
        fun go(tag: String, n: Int) {
            if (next + n > points.count) return
            path.append("<a:$tag>").also { repeat(n) { path.append(point()) } }.append("</a:$tag>")
        }
        if (parts == null) {
            // Without parts it goes from point to point, or by curves.
            go("moveTo", 1)
            val curved = (shape.value(0x144) ?: 1).let { it == 2 || it == 3 }
            while (next < points.count) if (curved && next + 3 <= points.count) go("cubicBezTo", 3) else go("lnTo", 1)
            if ((shape.value(0x144) ?: 1).let { it == 1 || it == 3 }) path.append("<a:close/>")
        } else for (i in 0 until parts.count) {
            val part = parts.one(i)
            val count = part and 0x1FFF
            when (part shr 13) {
                // No number at all means one.
                0 -> repeat(min(max(count, 1), points.count - next)) { go("lnTo", 1) }
                1 -> repeat(min(max(count, 1), (points.count - next) / 3)) { go("cubicBezTo", 3) }
                2 -> go("moveTo", 1)
                3 -> path.append("<a:close/>")
                // Arcs, which only ready forms have. A plain form is better than lines that run anywhere.
                5 -> if (part shr 8 and 0x1F in 1..9) return null
            }
        }
        // LibreOffice writes the arcs of ready forms as if they were lines, and nobody can read that.
        if (parts != null && next < points.count) return null
        if (!path.startsWith("<a:moveTo>")) return null
        return """<a:custGeom><a:avLst/><a:gdLst/><a:ahLst/><a:cxnLst/><a:rect l="0" t="0" r="r" b="b"/><a:pathLst><a:path w="$width" h="$height">$path</a:path></a:pathLst></a:custGeom>"""
    }

    private fun rgb(n: Int) = "%02X%02X%02X".format(n and 0xFF, n shr 8 and 0xFF, n shr 16 and 0xFF)

    /** A colour of a shape: itself, one of the eight of the slide, or one made from another colour of the shape. */
    private fun colour(part: Part, looks: Looks, value: Int, depth: Int = 0): String {
        val kind = value ushr 24
        if (kind and 8 != 0) return rgb(part.scheme[value and 7])
        if (kind and 0x10 == 0) return rgb(value)
        val base = when (value and 0xFF) { 0xF0, 0xF7 -> looks.value(0x181) ?: 0xFFFFFF; 0xF1, 0xF2 -> looks.value(0x1C0) ?: 0; 0xF3 -> looks.value(0x201) ?: 0x808080; 0xF5 -> looks.value(0x183) ?: 0xFFFFFF; else -> 0x808080 }
        val from = if (depth > 2 || base == value) "808080" else colour(part, looks, base, depth + 1)
        val share = (value shr 16 and 0xFF) / 255.0
        return from.chunked(2).joinToString("") { c ->
            val v = c.toInt(16)
            "%02X".format(when (value shr 8 and 0xF) { 1 -> v * share; 2 -> 255 - (255 - v) * share; else -> v.toDouble() }.roundToInt())
        }
    }

    private fun solid(colour: String, share: Int?) = "<a:solidFill>${tone(colour, share)}</a:solidFill>"

    private fun tone(colour: String, share: Int?) =
        if (share == null || share >= 0x10000) """<a:srgbClr val="$colour"/>""" else """<a:srgbClr val="$colour"><a:alpha val="${share.coerceAtLeast(0) * 100_000L / 0x10000}"/></a:srgbClr>"""

    private fun fill(part: Part, looks: Looks): String? {
        if (looks.flag(0x1BF, 4) == false) return null
        val front = colour(part, looks, looks.value(0x181) ?: 0xFFFFFF)
        val back = colour(part, looks, looks.value(0x183) ?: 0xFFFFFF)
        val share = looks.value(0x182)
        return when (val kind = looks.value(0x180) ?: 0) {
            1 -> solid(front.chunked(2).zip(back.chunked(2)).joinToString("") { (a, b) -> "%02X".format((a.toInt(16) + b.toInt(16)) / 2) }, share)
            2, 3 -> looks.value(0x186)?.let { picture(part, it) }?.let { """<a:blipFill><a:blip r:embed="$it"/>${if (kind == 2) "<a:tile/>" else "<a:stretch><a:fillRect/></a:stretch>"}</a:blipFill>""" } ?: solid(front, share)
            in 4..8 -> shaded(part, looks, kind, front, back)
            9 -> solid(rgb(part.scheme[0]), null)
            else -> solid(front, share)
        }
    }

    /** From one colour to another, or through several. */
    private fun shaded(part: Part, looks: Looks, kind: Int, front: String, back: String): String {
        val several = looks.shape.list(0x197)?.let(::Numbers)?.takeIf { it.count in 2..64 && it.size == 8 }
        var stops = several?.let { all -> List(all.count) { i -> all.long(i).let { (c, at) -> (at.coerceIn(0, 0x10000) / 65536.0) to colour(part, looks, c) } }.sortedBy { it.first } }
            ?: listOf(0.0 to front, 1.0 to back)
        // Where the second colour is: in the middle, it goes back to the first one from there.
        val focus = ((looks.value(0x18C) ?: 0) / 100.0).coerceIn(-1.0, 1.0)
        val centre = kind == 5 || kind == 6
        if (!centre) {
            val middle = abs(focus)
            val turned = stops.map { 1 - it.first to it.second }.reversed()
            stops = when {
                middle < 0.01 -> turned
                middle > 0.99 -> stops
                else -> (if (focus < 0) turned else stops).let { s -> s.map { it.first * middle to it.second } + s.map { 1 - it.first * (1 - middle) to it.second }.reversed().drop(1) }
            }
        } else if (focus < 0.5) stops = stops.map { 1 - it.first to it.second }.reversed()
        val (a, b) = (looks.value(0x182) ?: 0x10000) to (looks.value(0x184) ?: 0x10000)
        val list = stops.joinToString("") { (at, c) -> """<a:gs pos="${(at * 100_000).roundToInt()}">${tone(c, if (several == null && a != b) (if (c == front) a else b) else a)}</a:gs>""" }
        val way = if (centre) {
            fun side(id: Int) = ((looks.value(id) ?: 0) * 100_000L / 0x10000).coerceIn(0, 100_000)
            val (l, t, r, d) = if (kind == 6) listOf(50_000L, 50_000L, 50_000L, 50_000L) else listOf(side(0x18D), side(0x18E), 100_000 - side(0x18F), 100_000 - side(0x190))
            """<a:path path="rect"><a:fillToRect l="$l" t="$t" r="$r" b="$d"/></a:path>"""
        } else {
            val angle = (90 - (looks.value(0x18B) ?: 0) / 65536.0 % 360 + 720) % 360
            """<a:lin ang="${(angle * 60000).roundToInt()}" scaled="1"/>"""
        }
        return """<a:gradFill rotWithShape="1"><a:gsLst>$list</a:gsLst>$way</a:gradFill>"""
    }

    private fun line(part: Part, looks: Looks) = buildString {
        append("""<a:ln w="${(looks.value(0x1CB) ?: 9525).coerceIn(0, 20_000_000)}"""")
        when (looks.value(0x1CD)) { 1 -> append(" cmpd=\"dbl\""); 2 -> append(" cmpd=\"thickThin\""); 3 -> append(" cmpd=\"thinThick\""); 4 -> append(" cmpd=\"tri\"") }
        append(">").append(solid(colour(part, looks, looks.value(0x1C0) ?: 0), looks.value(0x1C1)))
        DASHES.getOrNull(looks.value(0x1CE) ?: 0)?.let { if (it != "solid") append("""<a:prstDash val="$it"/>""") }
        for ((name, first) in listOf("headEnd" to 0, "tailEnd" to 1)) {
            val kind = HEADS.getOrNull(looks.value(0x1D0 + first) ?: 0)?.takeIf { it != "none" } ?: continue
            fun size(id: Int) = listOf("sm", "med", "lg").getOrElse(looks.value(id) ?: 1) { "med" }
            append("""<a:$name type="$kind" w="${size(0x1D2 + 2 * first)}" len="${size(0x1D3 + 2 * first)}"/>""")
        }
        append("</a:ln>")
    }

    private fun shadow(part: Part, looks: Looks): String {
        if (looks.flag(0x23F, 1) != true) return ""
        val (x, y) = (looks.value(0x205) ?: 25400).toDouble() to (looks.value(0x206) ?: 25400).toDouble()
        return """<a:effectLst><a:outerShdw dist="${hypot(x, y).roundToInt()}" dir="${((Math.toDegrees(atan2(y, x)) + 360) % 360 * 60000).roundToInt()}" algn="ctr" rotWithShape="0">${tone(colour(part, looks, looks.value(0x201) ?: 0x808080), looks.value(0x204))}</a:outerShdw></a:effectLst>"""
    }

    // ---- Text ---------------------------------------------------------------------------------

    /** The text of a shape. That of titles and lists is kept with the outline of the presentation. */
    private fun text(part: Part, record: Record, of: OldSlide, place: Int): OldText? {
        val box = record.first(0xF00D) ?: return null
        val own = box.parts.takeIf { all -> all.any { it.type == OldText.HEAD } } ?: box.first(3998)?.let { of.texts.getOrNull(it.body.i32(0)) }?.let { it + box.parts } ?: return null
        val text = OldText(own)
        // On a master stands how to use it.
        if (place in 1..4) return null
        return text.takeIf { it.letters.isNotEmpty() }
    }

    /** How the text of this kind and level looks before it says anything itself. */
    private fun look(part: Part, kind: Int, level: Int): Pair<ParagraphLook, LetterLook> {
        val paragraph = ParagraphLook()
        val letters = LetterLook()
        fun add(all: List<Pair<ParagraphLook, LetterLook>>?) {
            // A level goes on with what the one above it has.
            for (n in min(level, (all?.size ?: 0) - 1) downTo 0) all!![n].let { (p, l) -> paragraph.fill(p); letters.fill(l) }
        }
        val base = when (kind) { 6 -> TITLE; 5, 7, 8 -> BODY; else -> null }
        for (k in listOfNotNull(kind, base)) for (m in part.masters) add(m.styles[k])
        if (kind == OldText.OTHER || part.masters.all { it.styles.isEmpty() }) add(deck.usual)
        return paragraph to letters
    }

    private fun body(part: Part, looks: Looks) = buildString {
        fun space(id: Int, usual: Int) = (looks.value(id) ?: usual).coerceIn(0, 20_000_000)
        append("""<a:bodyPr lIns="${space(0x81, 91440)}" tIns="${space(0x82, 45720)}" rIns="${space(0x83, 91440)}" bIns="${space(0x84, 45720)}"""")
        if (looks.value(0x85) == 2) append(" wrap=\"none\"")
        val anchor = looks.value(0x87) ?: 0
        append(when (anchor) { 1, 4 -> " anchor=\"ctr\""; 2, 5, 7, 9 -> " anchor=\"b\""; else -> " anchor=\"t\"" })
        if (anchor in setOf(3, 4, 5, 8, 9)) append(" anchorCtr=\"1\"")
        when (looks.value(0x88)) { 1, 3 -> append(" vert=\"vert\""); 2 -> append(" vert=\"vert270\""); 5 -> append(" vert=\"eaVert\"") }
        append("/>")
    }

    private fun paragraphs(part: Part, text: OldText, of: OldSlide, record: Record): String = buildString {
        val numbers = (record.first(0xF011)?.let(OldDeck::newer)?.firstOrNull { it.type == 4012 } ?: record.first(0xF00D)?.first(3998)?.let { deck.listLooks[of.id to text.type] })?.let(OldDeck::numbers).orEmpty()
        val all = text.letters
        var from = 0
        var looked = 0
        var ran = 0
        // Four bits count on from entry to entry.
        var entry = -1
        fun entryOf(look: LetterLook?): Int {
            if (look != null) {
                if (entry < 0) entry = look.further
                while (entry and 15 != look.further) entry++
            }
            return max(entry, 0)
        }
        val links = text.links.mapNotNull { l -> deck.links[l.number]?.let(::address)?.let { l to it } }
        while (from <= all.length) {
            val end = all.indexOf('\r', from).let { if (it < 0) all.length else it }
            if (from == all.length && from > 0) break
            while (looked < text.paragraphs.size - 1 && text.paragraphs[looked].first <= from) looked++
            val said = text.paragraphs.getOrNull(looked)
            val level = said?.second ?: 0
            val (base, letters) = look(part, text.type, level)
            val look = ParagraphLook()
            said?.let { look.fill(it.third) }
            text.ruler[level]?.let(look::fill)
            look.fill(base)
            val inside = StringBuilder()
            var at = from
            var first: LetterLook? = null
            var number: Pair<Int, Int>? = null
            fun lettersAt(n: Int): LetterLook {
                while (ran < text.runs.size - 1 && text.runs[ran].first <= n) ran++
                val own = text.runs.getOrNull(ran)?.second
                if (first == null && numbers.isNotEmpty()) number = numbers.getOrNull(entryOf(own))
                return LetterLook().also { l -> own?.let(l::fill); l.fill(letters) }.also { if (first == null) first = it }
            }
            while (at < end) {
                val now = lettersAt(at)
                val link = links.firstOrNull { (l, _) -> at in l.from until l.to }
                val stop = listOfNotNull(end, text.runs.getOrNull(ran)?.first?.takeIf { it > at }, link?.first?.to, links.map { it.first.from }.filter { it > at }.minOrNull()).min().coerceAtLeast(at + 1)
                run(part, text, now, at, minOf(stop, end), link?.second, inside)
                at = stop
            }
            val last = lettersAt(end)
            val mark = first ?: last
            append("<a:p>").append(paragraph(part, look, mark, level, "a:pPr", number, "")).append(inside).append(letters(part, last, "a:endParaRPr")).append("</a:p>")
            from = end + 1
        }
    }

    private fun address(link: String): String? {
        val text = link.trim().trimEnd('\u0000')
        return if (SCHEMES.none { text.startsWith(it, ignoreCase = true) } || text.any { it.isWhitespace() || it < ' ' || it in "\"<>\\^`{|}" }) null else text
    }

    private fun run(part: Part, text: OldText, look: LetterLook, from: Int, to: Int, address: String?, out: StringBuilder) {
        val link = address?.let {
            val id = "rIdH${part.link++}"
            part.links.append("""<Relationship Id="$id" Type="$OFFICE/relationships/hyperlink" Target="${escape(it)}" TargetMode="External"/>""")
            """<a:hlinkClick r:id="$id"/>"""
        }.orEmpty()
        val font = look.font?.let(deck.fonts::getOrNull)
        val signs = look.signs?.let(deck.fonts::getOrNull)
        val plain = letters(part, look, "a:rPr", link)
        val piece = StringBuilder()
        fun flush() {
            if (piece.isNotEmpty()) out.append("<a:r>$plain<a:t>${escape(piece.toString())}</a:t></a:r>")
            piece.setLength(0)
        }
        for (i in from until to) {
            val c = text.letters[i]
            val field = text.fields[i]
            when {
                field != null -> {
                    flush()
                    out.append("""<a:fld id="{${if (field == OldText.NUMBER) "B6F15528-21DE-4FAA-801E-634DDDAF4B2B" else "5BCAD085-E8A6-8845-BD4E-CB4CCA059FC4"}}" type="${if (field == OldText.NUMBER) "slidenum" else "datetime1"}">$plain<a:t>${escape(foots.text(field))}</a:t></a:fld>""".takeIf { field != OldText.FOOTER && field != OldText.HEADER }
                        ?: "<a:r>$plain<a:t>${escape(foots.text(field))}</a:t></a:r>")
                }
                c == '\u000B' -> { flush(); out.append("<a:br>$plain</a:br>") }
                c == '\t' -> piece.append(c)
                c < ' ' -> {}
                c in '\uF020'..'\uF0FF' -> piece.append(OldSigns.meaning(signs ?: font ?: "Symbol", c.code) ?: OldSigns.meaning("Symbol", c.code) ?: c)
                OldSigns.isSigns(font) -> piece.append(OldSigns.meaning(font!!, c.code) ?: c)
                else -> piece.append(c)
            }
        }
        flush()
    }

    /** The colour of a text: one of its own, or one of the eight of the slide. */
    private fun textColour(part: Part, value: Int?): String? = value?.let { v -> when (val n = v ushr 24) { in 0..7 -> rgb(part.scheme[n]); 0xFE -> rgb(v); else -> null } }

    private fun letters(part: Part, look: LetterLook, tag: String, link: String = "") = buildString {
        append("<$tag")
        append(""" sz="${(look.size ?: 18).coerceIn(1, 4000) * 100}"""")
        append(if (look.bold == true) " b=\"1\"" else " b=\"0\"")
        append(if (look.italic == true) " i=\"1\"" else " i=\"0\"")
        if (look.underline == true) append(" u=\"sng\"")
        look.raised?.takeIf { it != 0 }?.let { append(""" baseline="${it.coerceIn(-100, 100) * 1000}"""") }
        append(">")
        append(solid(textColour(part, look.colour) ?: rgb(part.scheme[1]), null))
        if (look.shadow == true) append("""<a:effectLst><a:outerShdw dist="25400" dir="2700000" algn="tl"><a:srgbClr val="${rgb(part.scheme[2])}"/></a:outerShdw></a:effectLst>""")
        val font = look.font?.let(deck.fonts::getOrNull)?.takeUnless(OldSigns::isSigns)
        if (!font.isNullOrEmpty()) append("""<a:latin typeface="${escape(font)}"/>""")
        look.eastern?.let(deck.fonts::getOrNull)?.takeIf { it.isNotEmpty() && it != font }?.let { append("""<a:ea typeface="${escape(it)}"/>""") }
        append(link)
        append("</$tag>")
    }

    private fun paragraph(part: Part, look: ParagraphLook, letters: LetterLook, level: Int, tag: String, number: Pair<Int, Int>?, inside: String) = buildString {
        append("<$tag")
        val left = look.left ?: 0
        val first = look.indent ?: left
        append(""" marL="${emu(left).coerceIn(0, 51_206_400)}" indent="${emu(first - left).coerceIn(-51_206_400, 51_206_400)}"""")
        if (tag == "a:pPr" && level > 0) append(""" lvl="$level"""")
        append(when (look.align) { 1 -> " algn=\"ctr\""; 2 -> " algn=\"r\""; 3 -> " algn=\"just\""; 4 -> " algn=\"dist\""; else -> " algn=\"l\"" })
        look.tab?.takeIf { it in 1..32_000 }?.let { append(""" defTabSz="${emu(it)}"""") }
        if (look.rightToLeft == true) append(" rtl=\"1\"")
        append(">")
        // Above zero in hundredths of a line, below it in units.
        for ((name, value) in listOf("lnSpc" to (look.line ?: 100), "spcBef" to (look.before ?: 0), "spcAft" to (look.after ?: 0)))
            append("<a:$name>${if (value >= 0) """<a:spcPct val="${value * 1000}"/>""" else """<a:spcPts val="${-value * 100 / 8}"/>"""}</a:$name>")
        if (look.bullet == true || number != null) {
            val colour = textColour(part, look.bulletColour.takeIf { look.bulletHasColour == true })
            if (colour != null) append("""<a:buClr><a:srgbClr val="$colour"/></a:buClr>""")
            look.bulletSize?.takeIf { look.bulletHasSize != false }?.let { append(if (it in 25..400) """<a:buSzPct val="${it * 1000}"/>""" else if (it < 0) """<a:buSzPts val="${min(-it, 4000) * 100}"/>""" else "") }
            val font = look.bulletFont?.takeIf { look.bulletHasFont != false }?.let(deck.fonts::getOrNull) ?: letters.font?.let(deck.fonts::getOrNull)
            val sign = look.sign ?: 0x2022
            val meaning = font?.let { OldSigns.meaning(it, sign) } ?: if (sign in 0xF020..0xF0FF) "•" else null
            if (number != null) append("""<a:buFont typeface="+mj-lt"/><a:buAutoNum type="${NUMBERS.getOrElse(number.first) { "arabicPeriod" }}"${if (number.second in 2..32767) " startAt=\"${number.second}\"" else ""}/>""")
            else append("""<a:buFont typeface="${escape(if (meaning != null || font == null) "Arial" else font)}"/><a:buChar char="${escape(meaning ?: sign.toChar().takeIf { it > ' ' && !it.isSurrogate() }?.toString() ?: "•")}"/>""")
        } else append("<a:buNone/>")
        look.tabs?.takeIf { it.isNotEmpty() }?.let { all -> append("<a:tabLst>").also { all.sortedBy { it.first }.forEach { (at, kind) -> append("""<a:tab pos="${emu(at)}" algn="${listOf("l", "ctr", "r", "dec").getOrElse(kind) { "l" }}"/>""") } }.append("</a:tabLst>") }
        append(inside)
        append("</$tag>")
    }

    /** Words that are drawn as large as their shape. The letters of most fonts are about half as wide as high. */
    private fun drawnWord(part: Part, looks: Looks, word: String, area: IntArray): String {
        val rows = word.split('\r', '\n', '\u000B').filter { it.isNotBlank() }
        val (width, height) = abs(area[2] - area[0]) / 8.0 to abs(area[3] - area[1]) / 8.0
        val size = min(height / rows.size * 0.8, width / max(1, rows.maxOf { it.length }) * 1.7).coerceIn(4.0, 400.0)
        val fill = fill(part, looks) ?: solid("000000", null)
        val font = looks.shape.text(FONT)?.takeUnless(String::isBlank) ?: "Arial Black"
        return rows.joinToString("") { """<a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="${(size * 100).roundToInt()}"${if (looks.flag(0xFF, 5) == true) " b=\"1\"" else ""}${if (looks.flag(0xFF, 4) == true) " i=\"1\"" else ""}>$fill<a:latin typeface="${escape(font)}"/></a:rPr><a:t>${escape(it)}</a:t></a:r></a:p>""" }
    }

    private companion object {
        const val TITLE = 0
        const val BODY = 1

        /** The places that a master has for titles, texts, the date, the number and the foot. */
        const val DATE = 7
        const val NUMBER = 8
        const val FOOT = 9
        const val TITLE_PLACE = 13
        const val BODY_PLACE = 14
        const val CENTRE_TITLE = 15
        const val SUBTITLE = 16
        const val UPRIGHT_TITLE = 17
        const val UPRIGHT_BODY = 18
        val FOOTS = DATE..FOOT
        val PLACES = mapOf(1 to "title", 2 to "body", 3 to "title", 4 to "body", DATE to "dt", NUMBER to "sldNum", FOOT to "ftr", TITLE_PLACE to "title", CENTRE_TITLE to "ctrTitle", SUBTITLE to "subTitle", BODY_PLACE to "body", UPRIGHT_TITLE to "title", UPRIGHT_BODY to "body")

        const val PICTURE = 75
        const val BY_FORMULAS = 0xFFF
        const val TEXT_BOX = 202
        const val DELETED = 0x8
        const val GROUND = 0x400
        /** The font of words that are drawn. */
        const val FONT = 0xC5

        const val MOST_TEXT = 150L * 1024 * 1024
        const val MOST_PICTURES = 350L * 1024 * 1024
        const val FIRST_ID = 2147483648L

        /** Black on white, when a slide does not say it. */
        val PLAIN = intArrayOf(0xFFFFFF, 0, 0x808080, 0, 0x99CC00, 0xCC3333, 0xFFCCCC, 0xB2B2B2)
        val SCHEMES = listOf("http://", "https://", "mailto:")
        val DASHES = listOf("solid", "sysDash", "sysDot", "sysDashDot", "sysDashDotDot", "dot", "dash", "lgDash", "dashDot", "lgDashDot", "lgDashDotDot")
        val HEADS = listOf("none", "triangle", "stealth", "diamond", "oval", "arrow")
        val NUMBERS = listOf("alphaLcPeriod", "alphaUcPeriod", "arabicParenR", "arabicPeriod", "romanLcParenBoth", "romanLcParenR", "romanLcPeriod", "romanUcPeriod", "alphaLcParenBoth", "alphaLcParenR", "alphaUcParenBoth", "alphaUcParenR",
            "arabicParenBoth", "arabicPlain", "romanUcParenBoth", "romanUcParenR", "ea1ChsPlain", "ea1ChsPeriod", "circleNumDbPlain", "circleNumWdWhitePlain", "circleNumWdBlackPlain")
        /** Forms with one value that is still called the first one. */
        val NUMBERED = setOf("bentConnector3", "curvedConnector3")

        /** The new names of the forms by their old numbers. */
        val FORMS = (" rect roundRect ellipse diamond triangle rtTriangle parallelogram trapezoid hexagon octagon plus star5 rightArrow rightArrow homePlate cube wedgeRoundRectCallout star16 arc line plaque can donut" +
            " rect".repeat(8) + " straightConnector1 bentConnector2 bentConnector3 bentConnector4 bentConnector5 curvedConnector2 curvedConnector3 curvedConnector4 curvedConnector5 callout1 callout2 callout3 accentCallout1 accentCallout2 accentCallout3" +
            " borderCallout1 borderCallout2 borderCallout3 accentBorderCallout1 accentBorderCallout2 accentBorderCallout3 ribbon ribbon2 chevron pentagon noSmoking star8 star16 star32 wedgeRectCallout wedgeRoundRectCallout wedgeEllipseCallout wave foldedCorner" +
            " leftArrow downArrow upArrow leftRightArrow upDownArrow irregularSeal1 irregularSeal2 lightningBolt heart rect quadArrow leftArrowCallout rightArrowCallout upArrowCallout downArrowCallout leftRightArrowCallout upDownArrowCallout quadArrowCallout" +
            " bevel leftBracket rightBracket leftBrace rightBrace leftUpArrow bentUpArrow bentArrow star24 stripedRightArrow notchedRightArrow blockArc smileyFace verticalScroll horizontalScroll circularArrow circularArrow uturnArrow curvedRightArrow curvedLeftArrow" +
            " curvedUpArrow curvedDownArrow cloudCallout ellipseRibbon ellipseRibbon2 flowChartProcess flowChartDecision flowChartInputOutput flowChartPredefinedProcess flowChartInternalStorage flowChartDocument flowChartMultidocument flowChartTerminator" +
            " flowChartPreparation flowChartManualInput flowChartManualOperation flowChartConnector flowChartPunchedCard flowChartPunchedTape flowChartSummingJunction flowChartOr flowChartCollate flowChartSort flowChartExtract flowChartMerge flowChartOfflineStorage" +
            " flowChartOnlineStorage flowChartMagneticTape flowChartMagneticDisk flowChartMagneticDrum flowChartDisplay flowChartDelay" + " rect".repeat(40) + " flowChartAlternateProcess flowChartOffpageConnector callout1 accentCallout1 borderCallout1 accentBorderCallout1" +
            " leftRightUpArrow sun moon bracketPair bracePair star4 doubleWave actionButtonBlank actionButtonHome actionButtonHelp actionButtonInformation actionButtonForwardNext actionButtonBackPrevious actionButtonEnd actionButtonBeginning actionButtonReturn" +
            " actionButtonDocument actionButtonSound actionButtonMovie rect rect").split(' ')

        const val HEAD = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" + "\n"
        const val PACKAGE = "http://schemas.openxmlformats.org/package/2006"
        const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006"
        const val DRAWING = "http://schemas.openxmlformats.org/drawingml/2006"
        const val NAMES = """xmlns:a="$DRAWING/main" xmlns:r="$OFFICE/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main""""
        const val ROOT = """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>"""
    }
}
