package az.odlaryurdu.fdp.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.charset.Charset
import kotlin.random.Random

class TextPagesTest {
    @get:Rule val folder = TemporaryFolder()

    private fun sheet(name: String, bytes: ByteArray) = folder.newFile(name).let { f ->
        f.writeBytes(bytes)
        TextPages.sheet(f, TextPages.kindOf(f, name)!!) { rows, columns -> "-$rows -$columns" }
    }

    private fun body(name: String, text: String) = sheet(name, text.toByteArray()).html.substringAfter("<body>").substringBefore("</body>")
    private fun md(text: String) = Markdown.html(text.trimIndent())

    @Test fun readsLettersOfEveryAge() {
        val words = "Şəhər, çay, göl, dağ, ığ"
        assertEquals(words, TextPages.decode(words.toByteArray()))
        assertEquals(words, TextPages.decode(byteArrayOf(-17, -69, -65) + words.toByteArray()))
        assertEquals(words, TextPages.decode(byteArrayOf(-1, -2) + words.toByteArray(Charsets.UTF_16LE)))
        assertEquals("Şəkər".replace('ə', 'e'), TextPages.decode("Şeker".toByteArray(Charset.forName("windows-1254"))))
        val cyrillic = "\u0421\u0430\u043b\u0430\u043c"
        assertEquals(cyrillic, TextPages.decode(cyrillic.toByteArray(Charset.forName("windows-1251"))))
        assertEquals("a\nb\nc", TextPages.decode("a\r\nb\rc".toByteArray()))
    }

    @Test fun knowsTheKindByNameAndContents() {
        fun kind(name: String, bytes: ByteArray) = TextPages.kindOf(folder.newFile().apply { writeBytes(bytes) }, name)
        assertEquals("txt", kind("a.TXT", "salam".toByteArray()))
        assertEquals("md", kind("a.md", ByteArray(0)))
        assertNull(kind("a.txt", "%PDF-1.7".toByteArray()))
        assertNull(kind("a.csv", byteArrayOf(80, 75, 3, 4, 0)))
        assertNull(kind("a.txt", byteArrayOf(65, 0, 1)))
        assertNull(kind("a.docx", "salam".toByteArray()))
    }

    @Test fun showsTextAsItIs() {
        assertEquals("<section><div>a &lt;b&gt; &amp; c\n  d\n</div></section><section class=\"new\"><div>e\n</div></section>", body("a.txt", "a <b> & c\n  d\u000ce"))
        assertFalse(TextPages.isColumns("Bir sətir.\n\nBaşqa bir sətir.\n".repeat(20)))
        assertTrue(TextPages.isColumns("Ad      Qiymət\nNərə    25\nKütüm   1.8\nÇəki    3.5"))
    }

    @Test fun readsTables() {
        assertEquals(listOf(listOf("a", "b,\"c\"\nd", ""), listOf("1", "2", "3")), DelimitedText.rows("a,\"b,\"\"c\"\"\nd\",\n1,2,3\n"))
        assertEquals(listOf(listOf("Ad", "Qiymət"), listOf("Nərə", "2,5")), DelimitedText.rows("Ad;Qiymət\nNərə;2,5"))
        assertEquals(listOf(listOf("a,b", "c")), DelimitedText.rows("sep=;\na,b;c"))
        assertEquals(listOf(listOf("a \"b", "\"c")), DelimitedText.rows("a \"b,\"c", ','))
        val html = body("a.csv", "Ad,Çəki\nNərə <1>,25\nKütüm,1.8")
        assertTrue(html.startsWith("<table><thead><tr><th>Ad</th><th>Çəki</th></tr></thead><tbody><tr><td>Nərə &lt;1&gt;</td><td class=\"n\">25</td>"))
        assertEquals(794, sheet("b.csv", "a,b".toByteArray()).width)
        val wide = sheet("c.csv", List(60) { "Sütun nömrə $it" }.joinToString(",").toByteArray())
        assertTrue(wide.width in 4000..6000 && wide.height < wide.width)
        assertTrue(body("d.csv", "a\n".repeat(20_010)).endsWith("<p>-10 -0</p>"))
        assertEquals("", body("e.csv", ""))
    }

    @Test fun writesMarkdown() {
        assertEquals("<h1>Baş <em>lıq</em></h1><h2>İki</h2><p>Bir\niki<br>üç</p>", md("# Baş *lıq* #\nİki\n---\nBir\niki  \nüç"))
        assertEquals("<p><strong>a</strong> <em>b</em> <strong><em>c</em></strong> <del>d</del> e_f_g 2*3*4 <code>*x*&lt;</code></p>".replace("2*3*4", "2<em>3</em>4"), md("**a** _b_ ***c*** ~~d~~ e_f_g 2*3*4 `*x*<`"))
        assertEquals("<ul><li>a\n<ul><li>b\n</li></ul></li><li>c\n</li></ul>", md("- a\n  - b\n- c"))
        assertEquals("<ol start=\"3\"><li><p>a</p><p>b</p></li><li><p>c</p></li></ol>", md("3. a\n\n   b\n4. c"))
        assertEquals("<ul><li class=\"task\">☐ a\n</li><li class=\"task\">☑ b\n</li></ul>", md("- [ ] a\n- [x] b"))
        assertEquals("<blockquote><p>a\nb</p></blockquote><p>c</p>", md("> a\nb\n\nc"))
        assertEquals("<pre><code>if (a &lt; b) {\n  *c*\n}\n</code></pre><hr>", md("```kotlin\nif (a < b) {\n  *c*\n}\n```\n***"))
        assertEquals("<table><thead><tr><th>a</th><th style=\"text-align:right\">b</th></tr></thead><tbody><tr><td>1|2</td><td style=\"text-align:right\"></td></tr></tbody></table>", md("| a | b |\n|---|--:|\n| 1\\|2 |"))
    }

    @Test fun followsOnlyLinksToTheWeb() {
        assertEquals("<p><a href=\"https://a.az/b_c_(d)\">x <strong>y</strong></a></p>", md("[x **y**](https://a.az/b_c_(d) \"t\")"))
        assertEquals("<p><a href=\"https://a.az\">b</a> <a href=\"https://c.az/?x=1&amp;y=2\">https://c.az/?x=1&amp;y=2</a>.</p>", md("[b][q] https://c.az/?x=1&y=2.\n\n[Q]: https://a.az"))
        assertEquals("<p>x y şəkil</p>", md("[x](javascript:alert(1)) [y](../z.md) ![şəkil](https://a.az/p.png)"))
        assertEquals("<p>ab<br>c</p>", md("<script>a</script><b onclick=\"x\">b</b><br/>c<!-- d -->"))
        assertEquals("<p>a &lt; b &amp;&amp; \\d [z]</p>", md("a < b && \\d [z]"))
    }

    /** Whatever a file has, it ends soon and leaves no tag open to the page around it. */
    @Test(timeout = 60_000) fun survivesAnything() {
        val random = Random(7)
        val pieces = listOf("*", "**", "_", "`", "```", "\n", "\n\n", "> ", "- ", "1. ", "    ", "|", "|-|-|", "[", "](", ")", "<", ">", "<a ", "!", "\\", "#", "~~", "a", "ə ", "https://", "\t", "---", "\uE000", "\uE0011", "&", "\"", ",")
        repeat(3000) {
            val text = buildString { repeat(random.nextInt(1, 60)) { append(pieces.random(random)) } }
            val html = Markdown.html(text)
            assertFalse(html, '\uE000' in html || "<script" in html)
            for (tag in listOf("p", "ul", "ol", "li", "table", "blockquote", "pre")) assertEquals("$text → $html", html.split("<$tag>", "<$tag ").size, html.split("</$tag>").size)
            DelimitedText.rows(text)
        }
        for (piece in listOf("*a ", "**a ", "[", "`a", "<a ", "> ", "- ", "|", "\"", ",\"", "_a", "~~a", "#", " ", "![](", "- a\n", "\n", "``` ", "1) ")) {
            val long = "# " + piece.repeat(300_000 / piece.length) + "x"
            Markdown.html(long)
            Markdown.html(long.drop(2))
            DelimitedText.rows(long)
        }
    }
}
