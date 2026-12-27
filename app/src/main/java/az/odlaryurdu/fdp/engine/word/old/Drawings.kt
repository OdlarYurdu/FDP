package az.odlaryurdu.fdp.engine.word.old

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/** A picture with the ending of its file name. */
internal class OldPicture(val bytes: ByteArray, val type: String)

/** A shape of a drawing: a picture, a text box, or lines. */
internal class Shape(val number: Int, val kind: Int, val flags: Int, private val values: Map<Int, Int>, private val texts: Map<Int, String>, private val lists: Map<Int, Bytes>) {
    /** The rectangle in the coordinates of the group it belongs to, if it does. */
    var area: IntArray? = null
    fun value(id: Int) = values[id]
    fun text(id: Int) = texts[id]
    /** Numbers of a list, like the points of a line that was drawn by hand: how many there are, and the size of each before them. */
    fun list(id: Int) = lists[id]
    /** One of up to sixteen yes and no in a value: the upper half says which of them count. */
    fun flag(id: Int, bit: Int): Boolean? = values[id]?.let { if (it shr (16 + bit) and 1 != 0) it shr bit and 1 != 0 else null }
    fun colour(id: Int): String? = values[id]?.takeIf { it ushr 24 == 0 }?.let { "%02X%02X%02X".format(it and 0xFF, it shr 8 and 0xFF, it shr 16 and 0xFF) }
    val turnedOver get() = flags and 0x40 != 0
    val upsideDown get() = flags and 0x80 != 0
}

/** Shapes that belong together, with the coordinates they are given in. */
internal class ShapeGroup(val shapes: List<Shape>, val area: IntArray?) {
    /** Where it is in the group around it. */
    var place: IntArray? = null
}

/** Reads the drawings of Office: records in records. */
internal object Drawings {
    private const val GROUP = 0xF003
    private const val SHAPE = 0xF004
    private const val MOST = 100L * 1024 * 1024

    inline fun records(of: Bytes, each: (type: Int, instance: Int, body: Bytes) -> Unit) {
        var i = 0
        while (i + 8 <= of.size) {
            val size = of.i32(i + 4)
            if (size < 0) return
            val body = of.part(i + 8, minOf(size, of.size - i - 8))
            each(of.u16(i + 2), of.u16(i) shr 4, body)
            i += 8 + body.size
        }
    }

    /** A picture in the line, with the shape that says how it is cut. */
    fun inLine(of: Bytes): Pair<OldPicture?, Shape?> {
        var picture: OldPicture? = null
        var shape: Shape? = null
        records(of) { type, instance, body ->
            if (type == SHAPE) shape = shape(body) else if (picture == null) picture = picture(type, instance, body) { null }
        }
        return picture to shape
    }

    /** All pictures of drawings beside the text, in the order in which shapes name them. */
    fun pictures(info: Bytes, stored: (Int) -> Bytes?): List<() -> OldPicture?> {
        val all = ArrayList<() -> OldPicture?>()
        records(info) { type, _, body ->
            if (type == 0xF000) records(body) { inner, _, store ->
                if (inner == 0xF001) records(store) { kind, instance, one -> all += { runCatching { picture(kind, instance, one, stored) }.getOrNull() } }
            }
        }
        return all
    }

    /** The shapes of the document (0) or of its headers (1), by their numbers. */
    fun shapes(info: Bytes, wanted: Int): Map<Int, ShapeGroup> {
        val found = HashMap<Int, ShapeGroup>()
        // The pictures come first, then one byte and the drawing for each of the two.
        var i = 8 + info.i32(4)
        while (i + 9 <= info.size) {
            val which = info.u8(i)
            val size = info.i32(i + 5)
            if (size < 0) break
            val body = info.part(i + 9, minOf(size, info.size - i - 9))
            if (which == wanted) records(body) { type, _, all ->
                if (type == GROUP) records(all) { kind, _, one ->
                    if (kind == SHAPE) shape(one)?.let { found[it.number] = ShapeGroup(listOf(it), null) } else if (kind == GROUP) group(one, 0)?.let { (n, g) -> found[n] = g }
                }
            }
            i += 9 + body.size
        }
        return found
    }

    private fun group(of: Bytes, depth: Int): Pair<Int, ShapeGroup>? {
        if (depth > 8) return null
        val shapes = ArrayList<Shape>()
        var number: Int? = null
        var area: IntArray? = null
        var place: IntArray? = null
        records(of) { type, _, one ->
            if (type == SHAPE) {
                if (number == null) {
                    // The first one is the group itself.
                    records(one) { kind, _, body ->
                        when (kind) {
                            0xF009 -> area = IntArray(4) { body.i32(4 * it) }
                            0xF00A -> number = body.i32(0)
                            0xF00F -> place = IntArray(4) { body.i32(4 * it) }
                        }
                    }
                } else shape(one)?.let(shapes::add)
            } else if (type == GROUP) group(one, depth + 1)?.second?.let { g ->
                val from = g.area
                val to = g.place
                if (from != null && to != null) for (s in g.shapes) s.area?.let { a ->
                    s.area = IntArray(4) { k ->
                        val (low, high) = if (k % 2 == 0) 0 to 2 else 1 to 3
                        to[low] + ((a[k] - from[low]).toLong() * (to[high] - to[low]) / (from[high] - from[low]).coerceAtLeast(1)).toInt()
                    }
                }
                shapes += g.shapes
            }
        }
        return (number ?: return null) to ShapeGroup(shapes, area).also { it.place = place }
    }

    fun shape(of: Bytes): Shape? {
        var number = 0
        var kind = 0
        var flags = 0
        var known = false
        val values = HashMap<Int, Int>()
        val texts = HashMap<Int, String>()
        val lists = HashMap<Int, Bytes>()
        var area: IntArray? = null
        records(of) { type, instance, body ->
            when (type) {
                0xF00A -> { number = body.i32(0); flags = body.i32(4); kind = instance; known = true }
                0xF00F -> area = IntArray(4) { body.i32(4 * it) }
                0xF00B, 0xF121, 0xF122 -> {
                    var behind = instance * 6
                    for (n in 0 until instance) {
                        val id = body.u16(6 * n)
                        val value = body.i32(6 * n + 2)
                        values[id and 0x3FFF] = value
                        if (id and 0x8000 != 0) {
                            if (value < 0 || behind + value > body.size) break
                            var size = value
                            if (id and 0x3FFF == TEXT) texts[TEXT] = body.utf16(behind, value / 2).trimEnd('\u0000')
                            else if (id and 0x3FFF in LISTS && value > 0) {
                                // The head of six bytes is not always counted.
                                val one = body.u16(behind + 4).let { if (it == 0xFFF0) 4 else it }
                                if (body.u16(behind).toLong() * one == value.toLong()) size = minOf(value + 6, body.size - behind)
                                lists[id and 0x3FFF] = body.part(behind, size)
                            }
                            behind += size
                        }
                    }
                }
            }
        }
        return if (known) Shape(number, kind, flags, values, texts, lists).also { it.area = area } else null
    }

    private fun picture(type: Int, instance: Int, body: Bytes, stored: (Int) -> Bytes?): OldPicture? {
        if (type == 0xF007) {
            val name = body.u8(33)
            val inside = 36 + name
            val record = if (body.size >= inside + 8) body.from(inside) else body.i32(28).takeIf { it >= 0 }?.let(stored) ?: return null
            return picture(record.u16(2), record.u16(0) shr 4, record.part(8, record.i32(4).coerceIn(0, record.size - 8))) { null }
        }
        // Numbers of the contents come first; some kinds have two.
        val ids = if (instance and 1 != 0) 32 else 16
        return when (type) {
            0xF01A, 0xF01B -> {
                val packed = body.from(ids + 34)
                val bytes = if (body.u8(ids + 32) == 0) unpack(packed) else packed.copy()
                if (type == 0xF01A) OldPicture(bytes, "emf") else OldPicture(placeable(bytes, twips(body.i32(ids + 20)), twips(body.i32(ids + 24))), "wmf")
            }
            0xF01D, 0xF02A -> OldPicture(body.from(ids + 1).copy(), "jpeg")
            0xF01E -> OldPicture(body.from(ids + 1).copy(), "png")
            0xF01F -> OldPicture(bitmap(body.from(ids + 1)), "bmp")
            0xF029 -> OldPicture(body.from(ids + 1).copy(), "tiff")
            else -> null
        }
    }

    private fun unpack(packed: Bytes): ByteArray {
        val out = ByteArrayOutputStream(packed.size * 4)
        val inflater = Inflater()
        try {
            inflater.setInput(packed.data, packed.start, packed.size)
            val some = ByteArray(1 shl 16)
            while (!inflater.finished()) {
                val n = inflater.inflate(some)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                out.write(some, 0, n)
                if (out.size() > MOST) break
            }
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }

    /** Twentieths of a point of English metric units. */
    private fun twips(units: Int) = units / 635

    /** A drawing of Windows does not say how large it is unless this stands before it. The size is in twentieths of a point. */
    fun placeable(bytes: ByteArray, width: Int, height: Int): ByteArray {
        if (bytes.size >= 4 && bytes[0] == 0xD7.toByte() && bytes[1] == 0xCD.toByte()) return bytes
        val words = intArrayOf(0xCDD7, 0x9AC6, 0, 0, 0, width.coerceIn(1, 32767), height.coerceIn(1, 32767), 1440, 0, 0)
        val head = ByteArray(22)
        (words + words.fold(0) { a, b -> a xor b }).forEachIndexed { i, w ->
            head[2 * i] = w.toByte()
            head[2 * i + 1] = (w shr 8).toByte()
        }
        return head + bytes
    }

    /** The head that a file with a bitmap has and that is left out in documents. */
    private fun bitmap(body: Bytes): ByteArray {
        val head = body.i32(0)
        val depth = body.u16(14)
        val colours = if (head < 40) 0 else body.i32(32).let { if (it == 0 && depth <= 8) 1 shl depth else it.coerceIn(0, 256) }
        val masks = if (head == 40 && body.i32(16) == 3) 12 else 0
        val from = 14 + head + colours * 4 + masks
        val size = 14 + body.size
        val start = byteArrayOf('B'.code.toByte(), 'M'.code.toByte(), size.toByte(), (size shr 8).toByte(), (size shr 16).toByte(), (size shr 24).toByte(), 0, 0, 0, 0, from.toByte(), (from shr 8).toByte(), (from shr 16).toByte(), (from shr 24).toByte())
        return start + body.copy()
    }

    /** The points, the parts between them, the formulas for points, and the colours of a fill that goes from one to another. */
    val LISTS = setOf(0x145, 0x146, 0x155, 0x156, 0x157, 0x197)

    /** The letters of a text that is drawn as a picture (WordArt). */
    const val TEXT = 0xC0
}
