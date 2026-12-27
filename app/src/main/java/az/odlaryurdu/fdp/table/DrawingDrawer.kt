package az.odlaryurdu.fdp.table

/** Draws all parts into [w] × [h]. Blocking, as pictures are read. */
fun Drawing.draw(pen: Pen, w: Float, h: Float, formats: NumberFormats, tones: Tones = Tones.PLAIN) = parts.draw(pen, w, h, formats, tones)

fun List<Drawing.Part>.draw(pen: Pen, w: Float, h: Float, formats: NumberFormats, tones: Tones = Tones.PLAIN) {
    for (p in this) {
        val pw = p.width * w
        val ph = p.height * h
        if (pw <= 0 && ph <= 0) continue
        val c = p.content
        pen.at(p.left * w, p.top * h, pw, ph, p.turn, p.flipX && c is Picture, p.flipY && c is Picture) {
            when (c) {
                is Chart -> ChartDrawer(pen, c, pw, ph, formats, tones).draw()
                is Figure -> FigureDrawer(pen, c, pw, ph, tones).draw(p.flipX, p.flipY)
                is Picture -> c.draw(pen, pw, ph, tones)
                is Drawing.Inlay -> c.draw(pen, pw, ph)
                is Drawing.Group -> c.parts.draw(pen, pw, ph, formats, tones)
            }
        }
    }
}

/** With what is cut off it lies beyond the edges. */
private fun Picture.draw(pen: Pen, w: Float, h: Float, tones: Tones) {
    val bytes = bytes()
    val meta = bytes?.let(Metafile::of)
    val wide = w / (1 - (cut?.let { it[0] + it[2] } ?: 0f)).coerceAtLeast(0.01f)
    val high = h / (1 - (cut?.let { it[1] + it[3] } ?: 0f)).coerceAtLeast(0.01f)
    val x = -(cut?.get(0) ?: 0f) * wide
    val y = -(cut?.get(1) ?: 0f) * high
    val around = frame?.let { FigureDrawer(pen, it, w, h, tones) }
    if (bytes != null && isSolid(bytes)) around?.shadow(false, false, true)
    around?.fill(false, false)
    val what = {
        if (meta != null) {
            // Such a picture is made for white paper.
            if (tones.isDark) pen.draw(Route().rect(0f, 0f, w, h), Ground(Styles.WHITE), null)
            pen.at(x, y, wide, high) { meta.draw(pen, wide, high) }
        } else if (bytes == null || !pen.picture(bytes, x, y, x + wide, y + high, alpha)) {
            val line = Stroke(Inks.GREY)
            pen.draw(Route().rect(0.5f, 0.5f, w - 0.5f, h - 0.5f).move(0f, 0f).line(w, h).move(w, 0f).line(0f, h), null, line)
        }
    }
    if (around == null) pen.within(0f, 0f, w, h, what) else around.inside(false, false, what)
    around?.lines(false, false)
}

/** Whether the picture has no places that one can look through: a photo, or a PNG that has only colours. */
private fun isSolid(b: ByteArray) = b.size > 26 && (b[0] == 0xFF.toByte() || b[0] == 0x89.toByte() && b[25].toInt() and 4 == 0 && b[25].toInt() != 3)
