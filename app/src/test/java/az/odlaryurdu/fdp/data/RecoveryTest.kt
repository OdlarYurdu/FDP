package az.odlaryurdu.fdp.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecoveryTest {
    @get:Rule val folder = TemporaryFolder()

    private val now get() = Recovery(folder.root)

    @Test fun keepsBothDocumentsUntilTheUserDecides() {
        now.run {
            word.file.writeText("word")
            word.describe("content://a", "A.docx", protected = true)
            reader.file.writeText("marks")
            reader.describe("content://b", "B.pdf")
        }
        val next = now
        val found = next.find()
        assertEquals(listOf("B.pdf", "A.docx"), found.map { it.title })
        assertEquals(listOf(false, true), found.map { it.protected })
        // Another document is opened, kept and closed meanwhile.
        next.reader.file.writeText("other")
        next.reader.describe("content://c", "C.pdf")
        next.reader.forget()
        assertEquals(listOf("marks", "word"), found.map { it.file.readText() })
        // Nothing is decided, and the app ends again.
        assertEquals(listOf("B.pdf", "A.docx"), now.find().map { it.title })
    }

    /** While a document is written, its old contents wait: they are gone when all went well, and offered when the app ended. */
    @Test fun oldContentsWaitUntilTheNewOnesAreWritten() {
        fun old() = File(folder.root, "old").apply { writeText("old contents") }
        now.run { drop(keep(old(), "Hesabat.pdf")!!) }
        assertTrue(now.find().isEmpty())
        now.run { keep(old(), "Hesabat.pdf") }
        val found = now.find().single()
        assertEquals(listOf("", "Hesabat.pdf", "old contents"), listOf(found.uri, found.title, found.file.readText()))
        assertEquals(null, now.keep(old(), "notes.txt"))
    }

    @Test fun presentationsHaveAPlaceOfTheirOwn() {
        now.run {
            slides.file.writeText("slides")
            slides.describe("content://s", "Dərs.ppsx")
            reader.file.writeText("marks")
            reader.describe("content://b", "B.pdf")
        }
        val found = now.find()
        assertEquals(listOf("B.pdf", "Dərs.ppsx"), found.map { it.title })
        assertEquals(listOf(false, true), found.map { it.isSlides })
        assertEquals("Dərs.ppsx", now.run { keep(File(folder.root, "old").apply { writeText("x") }, "Dərs.ppsx")!!; find().last().title })
    }

    @Test fun everyOpenDocumentHasAPlaceOfItsOwn() {
        now.run {
            val slots = ArrayList<Recovery.Slot>()
            for (name in listOf("A.pdf", "B.pdf", "C.pdf")) slots += place(slots).also {
                it.file.writeText(name)
                it.describe("content://$name", name)
            }
            assertEquals(3, slots.map { it.file }.toSet().size)
            // A place that has become free is used again.
            slots.removeAt(1).forget()
            assertEquals("document-2.pdf", place(slots).file.name)
            assertEquals("document.pdf", place(emptyList()).file.name)
        }
        val found = now.find()
        assertEquals(listOf("A.pdf", "C.pdf"), found.map { it.title }.sorted())
        assertTrue(found.all { it.file.readText() == it.title && it.uri == "content://${it.title}" })
        found.forEach(now::discard)
        assertFalse(folder.root.walk().any { it.isFile })
    }

    @Test fun whatIsOpenAgainIsStillKept() {
        now.run { reader.file.writeText("marks"); reader.describe("content://b", "B.pdf") }
        now.run { reader.adopt(find().single()); assertTrue(reader.file.exists()) }
        now.run { val f = find().single(); assertEquals("content://b", f.uri); discard(f) }
        assertTrue(now.find().isEmpty())
        assertFalse(folder.root.walk().any { it.isFile })
    }

    @Test fun workThatCannotBeOpenedIsPutAside() {
        now.run {
            reader.file.writeText("locked")
            reader.describe("content://b", "B.pdf")
            assertEquals("B.pdf", reader.release()!!.title)
            assertFalse(reader.file.exists())
            assertEquals(null, reader.release())
        }
        assertEquals("locked", now.find().single().file.readText())
    }

    @Test fun workWithoutItsDescriptionIsNotLost() {
        now.word.file.writeText("word")
        now.reader.file.writeText("marks")
        File(folder.root, "document.pdf.json").writeText("""{"uri":"content://b","ti""")
        val found = now.find()
        assertEquals(listOf("marks", "word"), found.map { it.file.readText() })
        assertEquals(listOf("FDP.pdf", "FDP.docx"), found.map { it.title })
        // Without a place of its own it can never be written over anything.
        assertTrue(found.all { it.uri.isEmpty() })
        found.forEach(now::discard)
        assertFalse(folder.root.walk().any { it.isFile })
    }

    @Test fun aDocumentThatCouldNotBePutBackIsOffered() {
        val old = File(folder.root, "x.old").apply { writeText("old") }
        now.run { keep(old, "A.PDF"); keep(old, "picture.png"); old.delete() }
        val found = now.find().single()
        assertEquals(listOf("A.PDF", "", "old"), listOf(found.title, found.uri, found.file.readText()))
        now.discard(found)
        assertFalse(folder.root.walk().any { it.isFile })
    }

    @Test fun bookmarksOfMovedPagesComeAlong() {
        val marks = listOf(Bookmark(3, "Giriş"), Bookmark(7, "Son"))
        now.run { reader.file.writeText("marks"); reader.describe("content://b", "B.pdf", bookmarks = marks) }
        // Taken over once and found once more.
        now.run { find().single().let { assertEquals(marks, it.bookmarks); reader.adopt(it) } }
        assertEquals(marks, now.find().single().bookmarks)
    }

    @Test fun workThatCannotBeTakenOverIsOfferedAgain() {
        now.run { reader.file.writeText("marks"); reader.describe("content://b", "B.pdf") }
        now.run {
            val f = find().single()
            // Something stands in the way, so that the copy cannot be moved.
            reader.file.mkdirs()
            File(reader.file, "x").writeText("x")
            reader.adopt(f)
            assertTrue(f.file.exists())
            reader.file.deleteRecursively()
        }
        assertEquals("content://b", now.find().single().uri)
    }

    @Test fun halfACopyDoesNotStay() {
        now.run {
            val part = File(reader.file.path + ".part").apply { writeText("mar") }
            reader.forget()
            assertFalse(part.exists())
        }
    }

    @Test fun readsWhatOlderVersionsLeft() {
        File(folder.root, "document.docx").writeText("word")
        File(folder.root, "info.json").writeText("""{"uri":"","title":"Old.docx"}""")
        val f = now.find().single()
        assertEquals("Old.docx", f.title)
        assertTrue(f.isWord && f.uri.isEmpty() && !f.protected)
        assertFalse(File(folder.root, "info.json").exists())
    }
}
