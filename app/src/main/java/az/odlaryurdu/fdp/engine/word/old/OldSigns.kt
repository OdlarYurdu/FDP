package az.odlaryurdu.fdp.engine.word.old

import java.nio.charset.Charset

/** What the letters of old fonts mean that have signs in place of letters. Phones do not have these fonts. */
internal object OldSigns {
    /** From the space on, and from 160 on. */
    private val SYMBOL = letters(" !∀#∃%&∍()∗+,−./0123456789:;<=>?≅ΑΒΧΔΕΦΓΗΙϑΚΛΜΝΟΠΘΡΣΤΥςΩΞΨΖ[∴]⊥_‾αβχδεφγηιϕκλμνοπθρστυϖωξψζ{|}∼")
    private val SYMBOL_HIGH = letters("€ϒ′≤⁄∞ƒ♣♦♥♠↔←↑→↓°±″≥×∝∂•÷≠≡≈…⏐⎯↵ℵℑℜ℘⊗⊕∅∩∪⊃⊇⊄⊂⊆∈∉∠∇®©™∏√⋅¬∧∨⇔⇐⇑⇒⇓◊〈®©™∑⎛⎜⎝⎡⎢⎣⎧⎨⎩⎪ 〉∫⌠⎮⌡⎞⎟⎠⎤⎥⎦⎫⎬⎭")
    private val OTHERS = mapOf(
        "wingdings" to pairs("l● m❍ n■ o□ p❐ q❑ r❒ s⬧ t⧫ u◆ v❖ w⬥ x⌧ y⍓ z⌘ §▪ ¨◻ ª✦ «★ ¡○ ¤◉ ¢⚬ Ø➢ Ù⮙ Ú⮚ Û⮘ à→ ß← á↑ â↓ ã↖ ä↗ å↙ æ↘ è➔ ð⇨ ï⇦ ñ⇧ ò⇩ ó⬄ ô⇳ õ⬀ û✗ ü✓ ý☒ þ☑ J☺ L☹ (☎ )✆ *✉ ?✍ !✏ \"✂ E☜ F☞ G☝ H☟ A✌ N☠ S❄ T✞ R☼ Q✈ 6⌛ 7⌨ Z☪ Y✡ X✠ {❀ |❁ €⓪ ①① ¬✴ ¯✹ ®✵"),
        "wingdings 2" to pairs("P✓ O✗ R☑ S☒ Q☒ T☒ —● ˜● £■ ¢■ ¡▫ Ÿ• ž▪ ê★ ì★"),
        "wingdings 3" to pairs("}▶ |◀ {▲ …▲ ~▼ u▶ t◀ p▲ q▼ x◥ \"→ !← #↑ \$↓ Æ↻ ƒ⇧ w▶ v◀"),
        "webdings" to pairs("4▶ 3◀ 5▲ 6▼ <■ =■ g■ n● a✓ r✕ Y♥ ;■"),
    )
    private val WESTERN = Charset.forName("windows-1252")

    private fun letters(all: String) = all.codePoints().toArray()
    private fun pairs(all: String) = all.split(' ').associate { it[0] to it.substring(1) }

    fun isSigns(font: String?) = font != null && font.lowercase().let { it == "symbol" || it in OTHERS }

    /** The sign in Unicode. Null when the font is not known or has no such sign. */
    fun meaning(font: String, letter: Int): String? {
        val code = if (letter in 0xF020..0xF0FF) letter - 0xF000 else letter
        val name = font.lowercase()
        if (name == "symbol") return (if (code < 128) SYMBOL.getOrNull(code - 32) else SYMBOL_HIGH.getOrNull(code - 160))?.let { String(Character.toChars(it)) }
        val c = if (code in 0x80..0x9F) String(byteArrayOf(code.toByte()), WESTERN)[0] else code.toChar()
        return OTHERS[name]?.get(c)
    }
}
