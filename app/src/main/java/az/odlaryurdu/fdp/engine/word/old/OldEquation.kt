package az.odlaryurdu.fdp.engine.word.old

import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.engine.word.Accent
import az.odlaryurdu.fdp.engine.word.Barred
import az.odlaryurdu.fdp.engine.word.Brackets
import az.odlaryurdu.fdp.engine.word.Formula
import az.odlaryurdu.fdp.engine.word.Fraction
import az.odlaryurdu.fdp.engine.word.Letters
import az.odlaryurdu.fdp.engine.word.Limits
import az.odlaryurdu.fdp.engine.word.MathPart
import az.odlaryurdu.fdp.engine.word.Matrix
import az.odlaryurdu.fdp.engine.word.Operator
import az.odlaryurdu.fdp.engine.word.Root
import az.odlaryurdu.fdp.engine.word.Scripts
import az.odlaryurdu.fdp.engine.word.Style
import java.io.IOException

/** Reads what the equation editor of the old Word (version 3) has kept, so that an equation stays one and does not become a picture. */
internal class OldEquation private constructor(private val v: Bytes) {
    private var at = 0
    private var depth = 0

    private class Slot(val parts: List<MathPart>, val isEmpty: Boolean)

    private fun byte() = v.u8(at++)

    /** Things that have been moved by hand stay where they belong. */
    private fun skipMove(flags: Int) {
        if (flags and 8 == 0) return
        val isLarge = v.u8(at) == 128 && v.u8(at + 1) == 128
        at += if (isLarge) 6 else 2
    }

    private fun skipRuler() {
        at += 1 + 3 * v.u8(at)
    }

    /** Everything up to the next end. */
    private fun parts(): List<MathPart> {
        val found = ArrayList<MathPart>()
        read(found, null)
        return joined(found)
    }

    /** @param slots gets the lines when they belong to a template, instead of one after the other */
    private fun read(to: ArrayList<MathPart>, slots: ArrayList<Slot>?) {
        if (++depth > 60) throw IOException("Damaged equation")
        while (at < v.size) {
            val tag = byte()
            val flags = tag shr 4
            when (tag and 15) {
                0 -> { depth--; return }
                1 -> {
                    skipMove(flags)
                    if (flags and 4 != 0) at += 2
                    if (flags and 2 != 0) { if (v.u8(at) and 15 == 7) at++; skipRuler() }
                    val line = if (flags and 1 != 0) emptyList() else parts()
                    if (slots != null) slots += Slot(line, flags and 1 != 0) else to += line
                }
                2 -> {
                    skipMove(flags)
                    val face = byte() - 128
                    val letter = v.u16(at)
                    at += 2
                    var part: MathPart? = letter(face, letter)
                    if (flags and 2 != 0) while (at < v.size) {
                        val next = byte()
                        if (next and 15 == 0) break
                        skipMove(next shr 4)
                        part = marked(part, byte())
                    }
                    if (part != null && slots == null) to += part
                }
                3 -> {
                    skipMove(flags)
                    val kind = byte()
                    val variation = byte()
                    at++
                    val inside = ArrayList<Slot>()
                    read(ArrayList(), inside)
                    if (slots != null) ArrayList<MathPart>().let { own -> template(kind, variation, inside, own); slots += Slot(own, false) } else template(kind, variation, inside, to)
                }
                4 -> {
                    skipMove(flags)
                    at += 2
                    if (flags and 2 != 0) { if (v.u8(at) and 15 == 7) at++; skipRuler() }
                    val lines = ArrayList<Slot>()
                    read(ArrayList(), lines)
                    val pile = if (lines.size == 1) lines[0].parts else listOf(Matrix(lines.map { listOf(it.parts) }, listOf(true)))
                    if (slots != null) slots += Slot(pile, false) else to += pile
                }
                5 -> {
                    skipMove(flags)
                    at += 3
                    val rows = byte()
                    val columns = byte()
                    at += (rows + 1 + 3) / 4 + (columns + 1 + 3) / 4
                    val cells = ArrayList<Slot>()
                    read(ArrayList(), cells)
                    if (rows == 0 || columns == 0 || cells.size < rows * columns) throw IOException("Damaged equation")
                    val matrix = Matrix(List(rows) { r -> List(columns) { c -> cells[r * columns + c].parts } }, List(columns) { false })
                    if (slots != null) slots += Slot(listOf(matrix), false) else to += matrix
                }
                6 -> { skipMove(flags); at++ }
                7 -> skipRuler()
                8 -> { at += 2; while (byte() != 0) Unit }
                9 -> when (byte()) { 101 -> at += 2; 100 -> at += 3; else -> at += 1 }
                in 10..14 -> Unit
                else -> throw IOException("Unknown equation")
            }
        }
        depth--
    }

    private fun letter(face: Int, code: Int): MathPart? {
        // Spaces of all widths have numbers of their own.
        if (code in 0xEF00..0xEF0F || face == 24) return Letters(if (code == 0xEF01 || code == 0xEF00) "\u200A" else "\u2009", Style.UPRIGHT)
        if (code in 0xE000..0xF8FF || code < 32) return null
        val style = when (face) {
            1 -> Style.WORDS
            3, 4 -> if (Character.isLetter(code)) Style.ITALIC else Style.UPRIGHT
            7 -> Style.BOLD
            else -> Style.UPRIGHT
        }
        return Letters(code.toChar().toString(), style)
    }

    private fun marked(part: MathPart?, mark: Int): MathPart? {
        if (part == null) return null
        fun prime(n: Int) = Scripts(listOf(part), emptyList(), listOf(Letters("′".repeat(n), Style.UPRIGHT)))
        return when (mark) {
            2 -> Accent(0x307, listOf(part))
            3 -> Accent(0x308, listOf(part))
            4 -> Accent(0x20DB, listOf(part))
            5 -> prime(1)
            6 -> prime(2)
            18 -> prime(3)
            8 -> Accent(0x303, listOf(part))
            9 -> Accent(0x302, listOf(part))
            10 -> if (part is Letters) part.copy(text = part.text + "\u0338") else part
            11, 14 -> Accent(0x20D7, listOf(part))
            12, 15 -> Accent(0x20D6, listOf(part))
            13 -> Accent(0x20E1, listOf(part))
            17 -> Barred(true, listOf(part))
            19 -> Accent(0x311, listOf(part))
            20 -> Accent(0x306, listOf(part))
            else -> part
        }
    }

    private fun template(kind: Int, variation: Int, slots: List<Slot>, to: ArrayList<MathPart>) {
        fun slot(n: Int) = slots.getOrNull(n)?.parts.orEmpty()
        fun sign(c: Int, stacked: Boolean) = Operator(c, slot(1), slot(2), stacked, slot(0))
        when (kind) {
            in 0..12 -> {
                val (open, close) = FENCES[kind]
                to += Brackets(if (variation == 2) 0 else open, if (variation == 1) 0 else close, slot(0))
            }
            13 -> to += Root(slot(1), slot(0))
            14, 41 -> to += Fraction(slot(0), slot(1))
            15 -> {
                // Written behind what it belongs to.
                val base = to.removeLastOrNull()
                to += Scripts(listOf(base ?: Letters("\u200B", Style.UPRIGHT)), slot(0), slot(1)).takeIf { it.sub.isNotEmpty() || it.sup.isNotEmpty() } ?: base ?: return
            }
            44 -> to += Scripts(listOf(Letters("\u200B", Style.UPRIGHT)), slot(0), slot(1)).takeIf { it.sub.isNotEmpty() || it.sup.isNotEmpty() } ?: return
            16 -> to += Barred(false, slot(0))
            17 -> to += Barred(true, slot(0))
            18, 19, 20 -> to += Limits(listOf(Letters(listOf("⟵", "⟶", "⟷")[kind - 18], Style.UPRIGHT)), slot(1), slot(0))
            21, 24 -> to += sign(0x222B, kind == 24)
            22, 25 -> to += sign(0x222C, kind == 25)
            23, 26 -> to += sign(0x222D, kind == 26)
            27 -> to += Limits(listOf(Accent(0x23DE, slot(0))), emptyList(), slot(1))
            28 -> to += Limits(listOf(Accent(0x23DF, slot(0))), slot(1), emptyList())
            in 29..38 -> to += sign(SUMS[(kind - 29) / 2], (kind - 29) % 2 == 0)
            39 -> to += Limits(slot(0), slot(1), slot(2))
            45 -> to += Brackets(0x27E8, 0x27E9, slot(0) + (if (variation == 0) listOf(Letters("|", Style.UPRIGHT)) else emptyList()) + slot(1))
            46, 47 -> to += Accent(0x20D7, slot(0))
            48 -> to += Accent(0x311, slot(0))
            else -> slots.forEach { to += it.parts }
        }
    }

    /** Letters of one look that follow each other are one word. */
    private fun joined(parts: List<MathPart>): List<MathPart> {
        val all = ArrayList<MathPart>()
        for (p in parts) {
            val last = all.lastOrNull()
            if (p is Letters && last is Letters && last.style == p.style) all[all.lastIndex] = Letters(last.text + p.text, p.style) else all += p
        }
        return all
    }

    companion object {
        private val FENCES = listOf(
            0x27E8 to 0x27E9, '('.code to ')'.code, '{'.code to '}'.code, '['.code to ']'.code, '|'.code to '|'.code, 0x2016 to 0x2016, 0x230A to 0x230B, 0x2308 to 0x2309,
            '['.code to '['.code, ']'.code to ']'.code, ']'.code to '['.code, '['.code to ')'.code, '('.code to ']'.code,
        )
        private val SUMS = listOf(0x2211, 0x220F, 0x2210, 0x22C3, 0x22C2)

        /** The equation, or null when it cannot be read; its picture is still there then. */
        fun read(stored: Bytes): Formula? = runCatching {
            val inside = stored.from(stored.u16(0))
            // Other versions write other records.
            if (inside.u8(0) != 3) return null
            val parts = OldEquation(inside.from(5)).parts()
            if (parts.isEmpty()) null else Formula(parts, PRect(0f, 0f, 0f, 0f), 0f, 12f, 0)
        }.getOrNull()
    }
}
