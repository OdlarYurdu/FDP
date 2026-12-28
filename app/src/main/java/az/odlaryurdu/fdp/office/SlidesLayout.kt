package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.table.ChartReader
import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.DrawingReader
import az.odlaryurdu.fdp.table.Figure
import az.odlaryurdu.fdp.table.Ground
import az.odlaryurdu.fdp.table.Inks
import az.odlaryurdu.fdp.table.NumberFormats
import az.odlaryurdu.fdp.table.Pen
import az.odlaryurdu.fdp.table.Picture
import az.odlaryurdu.fdp.table.Route
import az.odlaryurdu.fdp.table.Styles
import az.odlaryurdu.fdp.table.XmlScanner.Node
import az.odlaryurdu.fdp.table.ZipParts
import az.odlaryurdu.fdp.table.draw
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Lays the slides of a presentation out, each on a page of its own. What it does not know, or knows that it would not come out
 * right, ends in a [NotSimpleException]: then the whole renderer for slides is needed.
 * @param once whether all slides are wanted now; otherwise [shown] gives them one by one until this is closed
 * @param begins gets the first slide while the others are not there yet
 * @param goOn is called again and again, and throws when nobody waits for the slides any more
 */
internal class SlidesLayout(file: File, private val pen: Pen, once: Boolean = true, private val begins: (Leaf) -> Unit = {}, private val goOn: () -> Unit = {}) : Closeable {
    val leaves = ArrayList<Leaf>()

    private val files = ZipParts(file)
    val formats = NumberFormats(Locale.getDefault())
    private val setter = Setter(pen, 96f, formats)

    private val zip = ZipFile(file)
    private val deck: Deck

    init {
        try {
            deck = Deck(zip)
            deck.check()
            if (once) deck.read()
        } catch (e: Throwable) {
            zip.close()
            throw e
        }
        if (once) {
            zip.close()
            if (leaves.isEmpty()) throw IOException("No slides")
        }
    }

    val count get() = deck.order.size
    val width get() = deck.width
    val height get() = deck.height

    /** The slide with the number [index] in pieces that can move. */
    fun shown(index: Int): ShownSlide = deck.shown(index)

    override fun close() = zip.close()

    /** A slide, what it is laid out on, or that one's master, each of which has its own pictures. */
    private class Sheet(val path: String, val tree: Node, val links: Map<String, ZipParts.Link>) {
        val things = tree.at("cSld", "spTree")?.children.orEmpty()
        val holders = things.filter { holder(it) != null }

        fun next(type: String) = links.values.firstOrNull { it.type.endsWith(type) && !it.outside }?.path
        fun target(id: String?) = links[id]?.takeIf { !it.outside }?.path
    }

    /** The colours, fills and fonts of a master. */
    private class Theme(val colours: List<Int>, val formats: Node?, val fonts: Map<String, String?>)

    private inner class Deck(private val zip: ZipFile) {
        private val main = files.links(zip, "").values.firstOrNull { it.type.endsWith("/officeDocument") }?.path ?: "ppt/presentation.xml"
        private val links = files.links(zip, main)
        private val tree = whole(main) ?: throw IOException("No presentation")
        private val wide = tree.child("sldSz")?.let { it.float("cx")?.toDouble() ?: throw IOException("Bad size of slides") } ?: 9_144_000.0
        private val high = tree.child("sldSz")?.let { it.float("cy")?.toDouble() ?: throw IOException("Bad size of slides") } ?: 6_858_000.0
        val width = (wide / Inks.EMU).toFloat()
        val height = (high / Inks.EMU).toFloat()
        val order = tree.child("sldIdLst")?.all("sldId").orEmpty().mapNotNull { links[it["id"]]?.path ?: links[it.values.lastOrNull { v -> v in links }]?.path }
        private val tables by lazy { files.open(zip, links.values.firstOrNull { it.type.endsWith("/tableStyles") }?.path)?.use { it.tree() }?.all("tblStyle").orEmpty().associateBy { it["styleId"].orEmpty() } }
        private val sheets = HashMap<String, Sheet?>()
        private val themes = HashMap<String, Theme>()
        /** What is seen of layouts and masters, which is the same on many slides. */
        private val grounds = HashMap<String, List<Drawing.Part>>()

        fun check() {
            if (width !in 1f..10_000f || height !in 1f..10_000f) throw IOException("Bad size of slides")
            // Such fonts are part of the presentation, and letters of another width would not fit.
            if (tree.child("embeddedFontLst")?.children?.isNotEmpty() == true) throw NotSimpleException("fonts")
            if (order.size > MOST) throw NotSimpleException("size")
        }

        fun shown(index: Int): ShownSlide {
            files.renew()
            val path = order[index]
            return Slide(sheet(path) ?: throw IOException("No slide"), index).shown().also { sheets.remove(path) }
        }

        fun read() {
            for ((i, path) in order.withIndex()) {
                goOn()
                files.renew()
                Slide(sheet(path) ?: throw IOException("No slide"), i).read()
                sheets.remove(path)
                if (i == 0) begins(leaves[0])
            }
        }

        private fun whole(path: String): Node? = files.open(zip, path, ::knows)?.use { x -> x.tree().also { x.finish() } }

        private fun sheet(path: String?): Sheet? = if (path == null) null else sheets.getOrPut(path) { whole(path)?.let { Sheet(path, it, files.links(zip, path)) } }

        private fun theme(master: Sheet?): Theme = themes.getOrPut(master?.path.orEmpty()) {
            val path = master?.next("/theme") ?: links.values.firstOrNull { it.type.endsWith("/theme") }?.path
            val all = files.open(zip, path)?.use { it.tree() }
            val fonts = all?.find("fontScheme")
            Theme(files.open(zip, path)?.use(Styles::theme) ?: Styles.USUAL_THEME, all?.find("fmtScheme"), mapOf("major" to fonts?.at("majorFont", "latin")?.get("typeface"), "minor" to fonts?.at("minorFont", "latin")?.get("typeface")))
        }

        private inner class Slide(private val own: Sheet, private val index: Int) {
            private val layout = sheet(own.next("/slideLayout"))
            private val master = sheet(layout?.next("/slideMaster"))
            private val theme = theme(master)
            private val names = listOfNotNull(own, layout).firstNotNullOfOrNull { it.tree.at("clrMapOvr", "overrideClrMapping") } ?: master?.tree?.child("clrMap")
            private val inks = Inks(theme.colours, names?.let { n -> n.keys.zip(n.values).toMap() }.orEmpty())
            private val number = (tree.int("firstSlideNum") ?: 1) + index

            /** What lies below the things of the slide itself. */
            private fun base(): ArrayList<Drawing.Part> {
                val parts = ArrayList<Drawing.Part>()
                ground()?.let { parts += Drawing.Part(it) }
                if (own.tree.flag("showMasterSp") != false) {
                    if (layout?.tree?.flag("showMasterSp") != false) parts += below(master)
                    parts += below(layout)
                }
                return parts
            }

            fun shown(): ShownSlide {
                val steps = SlideMotion.steps(own.tree.child("timing"))
                val moves = steps.flatten().groupBy { it.shape }
                val all = ArrayList<ShownSlide.Piece>()
                /** What does not move by itself is one piece with what lies directly below it. */
                var still = base()
                val whole = ArrayList(still)
                fun rest() { if (still.isNotEmpty()) all += ShownSlide.Piece(still); still = ArrayList() }
                for (t in own.things) {
                    val parts = things(own, listOf(t))
                    if (parts.isEmpty()) continue
                    whole += parts
                    val id = t.children.firstOrNull { it.name.startsWith("nv") }?.child("cNvPr")?.int("id")
                    val mine = id?.let(moves::get)
                    val film = (parts.singleOrNull()?.content as? Picture)?.takeIf { it.type in FILMS }
                    val words = parts.last().content as? Written
                    if (mine == null && film == null) { still += parts; continue }
                    rest()
                    if (mine != null && mine.any { it.first != null } && words != null && words.bands.isNotEmpty() && parts.last().turn == 0f) {
                        if (parts.size > 1) all += ShownSlide.Piece(parts.dropLast(1), id, -1)
                        for ((i, band) in words.bands.withIndex()) all += ShownSlide.Piece(listOf(parts.last()), id, i, band)
                    } else all += ShownSlide.Piece(parts, id, film = film)
                }
                rest()
                return ShownSlide(all, whole, steps, SlideMotion.turn(own.tree.child("transition")))
            }

            fun read() {
                val parts = base()
                parts += things(own, own.things)
                val leaf = Leaf(width, height)
                val title = own.holders.firstOrNull { holder(it)?.get("type") in TITLES }?.child("txBody")?.all("p")?.joinToString(" ") { p -> p.children.joinToString("") { it.child("t")?.text.orEmpty() } }?.replace(SPACES, " ")?.trim()?.take(200)
                leaf.main += Placed(Strip(height, listOf(Mark { pen, _, _ -> parts.draw(pen, width, height, formats) }), ways = ways(parts, 0f, 0f, width, height), names = listOfNotNull(Name(0f, "slide${index + 1}"), title?.takeIf { it.isNotEmpty() }?.let { Name(0f, it, 0) })), 0f, 0f)
                leaves += leaf
            }

            private fun ways(parts: List<Drawing.Part>, x: Float, y: Float, w: Float, h: Float): List<Way> = parts.filter { it.turn == 0f }.flatMap { p ->
                val left = x + p.left * w
                val top = y + p.top * h
                when (val c = p.content) {
                    is Written -> c.ways.map { Way(left + it.left, top + it.top, left + it.right, top + it.bottom, it.to) }
                    is Drawing.Group -> ways(c.parts, left, top, p.width * w, p.height * h)
                    else -> emptyList()
                }
            }

            /** What a layout or a master shows by itself. Its places to be filled in are only seen where a slide has filled them. */
            private fun below(s: Sheet?): List<Drawing.Part> {
                val things = s?.things?.filter { holder(it) == null } ?: return emptyList()
                val changes = things.any { it.find("fld") != null }
                return grounds.getOrPut("${s.path} ${names?.values?.joinToString()} ${if (changes) number else ""}") { things(s, things) }
            }

            private fun things(s: Sheet, all: List<Node>): List<Drawing.Part> {
                val reader = Things(s).reader
                return reader.all(all, wide, high).also { if (reader.lost > 0 || reader.isOdd) throw NotSimpleException("thing") }
            }

            private fun ground(): Drawing.Content? {
                for (s in listOfNotNull(own, layout, master)) {
                    val bg = s.tree.at("cSld", "bg") ?: continue
                    val reader = Things(s).reader
                    val pr = bg.child("bgPr")
                    val image = pr?.child("blipFill")
                    val what = if (image != null) reader.picture(image, null).takeIf { image.child("tile") == null } ?: throw NotSimpleException("ground")
                    else if (pr != null) inks.fill(pr)?.let { Figure("rect", it, null) } else bg.child("bgRef")?.let(reader::fill)
                    if (reader.lost > 0 || reader.isOdd) throw NotSimpleException("ground")
                    return what
                }
                return null
            }

            /** The shapes on the layout and the master that a [thing] is an example of. */
            private fun under(thing: Node): List<Node> {
                val h = holder(thing) ?: return emptyList()
                val type = h["type"] ?: "obj"
                val alone = type in TITLES || type in FEET
                fun alike(n: Node, t: String) = holder(n)!!.let { (it["type"] ?: "obj") == t || t in TITLES && it["type"] in TITLES }
                val first = layout?.holders?.let { all ->
                    val index = h["idx"] ?: "0"
                    (if (alone) all.firstOrNull { alike(it, type) } else null) ?: all.firstOrNull { (holder(it)!!["idx"] ?: "0") == index && (h["idx"] != null || alike(it, type)) } ?: all.firstOrNull { alike(it, type) }
                }
                val kind = (first?.let { holder(it)!!["type"] ?: "obj" } ?: type).let { if (it in TITLES) "title" else if (it in FEET) it else "body" }
                return listOfNotNull(first, master?.holders?.firstOrNull { holder(it)!!["type"].let { t -> t == kind } })
            }

            /** Reads what is on [s], whose names for pictures and links count. */
            private inner class Things(private val s: Sheet, private val shapes: Sheet = s) {
                private val words = SlideWords(setter, inks, theme.fonts, number, ::leads)
                val reader: DrawingReader = DrawingReader(
                    inks, s::target, { p -> files.open(zip, p)?.use { ChartReader(inks.plain, isFramed = false) { null }.read(it.tree()) } }, files::bytes, ::words, formats = theme.formats, under = { if (s === own) under(it) else emptyList() },
                )

                private fun leads(click: Node): String? {
                    val link = s.links[click["id"]]
                    val action = click["action"].orEmpty()
                    return when {
                        action.startsWith("ppaction://hlinksldjump") -> order.indexOf(link?.path).takeIf { it >= 0 }?.let { "#slide${it + 1}" }
                        action.startsWith("ppaction://hlinkshowjump") -> when (action.substringAfter("jump=")) { "nextslide" -> index + 1; "previousslide" -> index - 1; "firstslide" -> 0; "lastslide" -> order.size - 1; else -> -1 }
                            .takeIf { it in order.indices }?.let { "#slide${it + 1}" }
                        else -> link?.takeIf { it.outside }?.path
                    }
                }

                private fun words(n: Node, form: DrawingReader.Form, w: Float, h: Float): Drawing.Content? {
                    goOn()
                    val pw = w * width
                    val ph = h * height
                    if (n.name == "graphicFrame") return n.at("graphic", "graphicData")?.let { frame(it, pw) }
                    val about = n.children.firstOrNull { it.name.startsWith("nv") }
                    val whole = about?.child("cNvPr")?.child("hlinkClick")?.let(::leads)?.let { Way(0f, 0f, pw, ph, it) }
                    val film = n.name == "pic" && about?.child("nvPr")?.children.orEmpty().any { it.name == "videoFile" || it.name == "quickTimeFile" }
                    val text = n.child("txBody")?.let { text(n, it, form, pw, ph) }
                    if (whole == null) return if (film) Written(emptyList(), draw = ::play) else text
                    return Written(listOf(whole) + text?.ways.orEmpty(), text?.bands.orEmpty()) { pen, a, b -> if (film) play(pen, a, b); text?.draw?.invoke(pen, a, b) }
                }

                private fun text(n: Node, body: Node, form: DrawingReader.Form, w: Float, h: Float): Written? {
                    val holder = holder(n)
                    val all = listOf(n) + if (s === own) under(n) else emptyList()
                    val says = all.mapNotNull { it.at("txBody", "bodyPr") }
                    if (says.firstNotNullOfOrNull { it.child("prstTxWarp") }?.get("prst").let { it != null && it != "textNoShape" }) throw NotSimpleException("bent words")
                    val styles = master?.tree?.child("txStyles")
                    val usual = if (holder == null) tree.child("defaultTextStyle") else styles?.child(if (holder["type"] in TITLES) "titleStyle" else if (holder["type"] in FEET) "otherStyle" else "bodyStyle")
                    val ref = n.at("style", "fontRef")
                    // The shapes of a diagram say where their words are.
                    val apart = n.child("txXfrm")
                    val shape = n.at("spPr", "xfrm")
                    fun px(of: Node?, tag: String, key: String) = (of?.child(tag)?.float(key) ?: 0f) / Inks.EMU
                    val room = if (apart == null || shape == null) form.room(w, h) else (px(apart, "off", "x") - px(shape, "off", "x")).let { x -> (px(apart, "off", "y") - px(shape, "off", "y")).let { y -> floatArrayOf(x, y, x + px(apart, "ext", "cx"), y + px(apart, "ext", "cy")) } }
                    val turn = if (apart == null) 0f else (apart.float("rot") ?: 0f)
                    return words.box(
                        body, Usual(listOf(usual ?: Node("", emptyArray(), emptyArray(), emptyList(), "")) + all.drop(1).asReversed().mapNotNull { it.at("txBody", "lstStyle") }) { l ->
                            if (ref == null) l else words.font(l, if (ref["idx"] == "major") "+mj-lt" else if (ref["idx"] == "minor") "+mn-lt" else null).let { it.copy(colour = inks.colour(ref) ?: it.colour) }
                        }, w, h, room, { key -> if (key == "rot" && turn != 0f) "$turn" else says.firstNotNullOfOrNull { it[key] } }, says.firstNotNullOfOrNull { b -> b.children.firstOrNull { it.name.endsWith("utofit") || it.name.endsWith("utoFit") } },
                    )
                }

                /** What is neither a shape nor a picture nor a chart: a table, a diagram, or something of another program with a picture of it. */
                private fun frame(data: Node, w: Float): Drawing.Content? {
                    data.child("tbl")?.let { return SlideTable(it, inks, words, tree.child("defaultTextStyle"), tables[it.at("tblPr", "tableStyleId")?.text?.trim()], goOn).content(w) }
                    data.child("relIds")?.let { return diagram(it["dm"]) }
                    return data.find("pic")?.let { Drawing.Group(reader.one(it)) }?.takeIf { it.parts.isNotEmpty() }
                }

                /** Office has laid diagrams out itself and keeps their shapes beside what they mean. */
                private fun diagram(id: String?): Drawing.Content? {
                    val drawn = files.open(zip, s.target(id))?.use { it.tree() }?.find("dataModelExt")?.get("relId")
                    val path = s.target(drawn) ?: return null
                    val shapes = files.open(zip, path, ::knows)?.use { it.tree() } ?: return null
                    val part = Things(Sheet(path, shapes, files.links(zip, path)))
                    val group = Drawing.Group(part.reader.all(shapes.child("spTree")?.children.orEmpty(), wide, high))
                    if (part.reader.lost > 0 || part.reader.isOdd) throw NotSimpleException("diagram")
                    // Its shapes are placed from the corner of the frame on, but measured like everything else.
                    return Drawing.Inlay { pen, _, _ -> group.parts.draw(pen, width, height, formats) }
                }
            }
        }
    }

    private companion object {
        const val MOST = 5000
        val TITLES = setOf("title", "ctrTitle")
        /** Pictures of these kinds can move. */
        val FILMS = setOf("gif", "webp")
        val FEET = setOf("dt", "ftr", "sldNum", "hdr")
        val SPACES = Regex("\\s+")

        /** Newer ways to write something that are understood here; for all others the older one beside it is taken. */
        fun knows(way: String) = way == "a14" || way == "a16"

        /** Says that a shape fills a place of the layout, and which one. */
        fun holder(n: Node): Node? = n.children.firstOrNull { it.name.startsWith("nv") }?.at("nvPr", "ph")

        /** Paper has no films. This is the sign that there is more to a picture. */
        fun play(pen: Pen, w: Float, h: Float) {
            val x = w / 2
            val y = h / 2
            pen.draw(Route().ellipse(x - 28, y - 28, x + 28, y + 28), Ground(0xAA000000.toInt()), null)
            pen.draw(Route().move(x - 8, y - 13).line(x + 14, y).line(x - 8, y + 13).close(), Ground(Styles.WHITE), null)
        }
    }
}
