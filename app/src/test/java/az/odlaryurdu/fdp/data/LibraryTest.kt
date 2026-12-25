package az.odlaryurdu.fdp.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { folder.root.resolve("library.json") }

    @Test fun remembersEverythingAcrossRestarts() {
        Library(file).update("content://a", "Əsas.pdf") {
            it.copy(page = 7, fraction = 0.25f, zoom = 1.5f, pageCount = 20, bookmarks = listOf(Bookmark(3, "Giriş")), pinned = true)
        }
        val e = Library(file)["content://a"]!!
        assertEquals(listOf("Əsas.pdf", 7, 0.25f, 1.5f, 20, listOf(Bookmark(3, "Giriş")), true), listOf(e.title, e.page, e.fraction, e.zoom, e.pageCount, e.bookmarks, e.pinned))
    }

    /** One bad entry does not cost the others, and a list that cannot be read is kept and told of. */
    @Test fun aDamagedListLosesAsLittleAsPossible() {
        Library(file).run { update("a", "A"); update("b", "B") }
        file.writeText(file.readText().replaceFirst("\"uri\":\"a\"", "\"was\":\"a\""))
        Library(file).run { assertEquals(listOf("b"), entries.map { it.uri }); assertTrue(isDamaged) }
        file.writeText("[{")
        val l = Library(file)
        assertTrue(l.isDamaged && l.entries.isEmpty())
        assertEquals("[{", folder.root.resolve("library.json.bad").readText())
        l.find(listOf(LibraryEntry("c", "C.pdf", 1)))
        Library(file).run { assertEquals(listOf("c"), entries.map { it.uri }); assertTrue(!isDamaged) }
    }

    @Test fun pinnedFirstThenNewest() {
        val l = Library(file)
        for (i in 1..3) l.update("u$i", "$i") { it.copy(openedAt = i.toLong(), pinned = i == 1) }
        assertEquals(listOf("u1", "u3", "u2"), l.entries.map { it.uri })
    }

    @Test fun trimmingNeverDropsPinnedOrOwnDocuments() {
        val l = Library(file)
        for (i in 1..10) l.update("u$i", "$i") { it.copy(openedAt = i.toLong(), pinned = i == 1) }
        val dropped = l.trim(keep = 3) { it.uri == "u2" }
        assertEquals(listOf("u7", "u6", "u5", "u4", "u3"), dropped.map { it.uri })
        assertTrue(l["u1"] != null && l["u2"] != null)
    }

    @Test fun manyLeaveAtOnce() {
        val l = Library(file)
        for (i in 1..5) l.update("u$i", "$i") { it.copy(openedAt = i.toLong()) }
        l.remove(setOf("u2", "u3", "u5", "nothing"))
        assertEquals(listOf("u4", "u1"), Library(file).entries.map { it.uri })
    }

    @Test fun aNewNameKeepsWhatIsRemembered() {
        val l = Library(file)
        for (i in 1..3) l.update("u$i", "$i") { it.copy(openedAt = i.toLong(), page = i) }
        l.move("u2", "file:///new", "Yeni ad.pdf")
        l.move("nothing", "u1", "x")
        assertEquals(listOf("u3", "file:///new", "u1"), Library(file).entries.map { it.uri })
        assertEquals("Yeni ad.pdf" to 2, l["file:///new"]!!.run { title to page })
    }

    @Test fun aDamagedFileIsNotFatal() {
        file.writeText("{oops")
        assertEquals(emptyList<LibraryEntry>(), Library(file).entries)
    }
}
