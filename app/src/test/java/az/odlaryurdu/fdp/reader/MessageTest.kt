package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.KnownProblem
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.data.NoSpace
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

class MessageTest {
    /** Each has another way out, so they must not be told in the same words. */
    @Test fun tellsWhyAFileCannotBeRead() {
        assertEquals(R.string.msg_no_space, Message.of(NoSpace()).text)
        assertEquals(R.string.msg_no_space, Message.of(IOException(FileNotFoundException("x: open failed: ENOSPC (No space left on device)"))).text)
        assertEquals(R.string.msg_no_space, Message.of(IOException("write failed: EDQUOT (Quota exceeded)")).text)
        assertEquals(R.string.msg_not_allowed, Message.of(IOException(SecurityException("Permission Denial"))).text)
        assertEquals(R.string.msg_not_allowed, Message.of(FileNotFoundException("x: open failed: EACCES (Permission denied)")).text)
        assertEquals(R.string.msg_no_access, Message.of(FileNotFoundException("x: open failed: ENOENT")).text)
    }

    /** What FDP has found itself is told in its own words, however deep it lies. */
    @Test fun tellsWhatIsKnown() {
        val known = KnownProblem(R.string.too_heavy, OutOfMemoryError())
        assertEquals(Message(R.string.too_heavy), Message.of(known))
        assertEquals(Message(R.string.too_heavy), Message.of(IOException(RuntimeException(known)), R.string.msg_damaged))
        assertEquals(Message(R.string.msg_too_large), Message.of(OutOfMemoryError()))
    }

    /** What a library or the system says is for nobody who only wants to read. */
    @Test fun keepsTheWordsOfTheSystemToItself() {
        val odd = IllegalStateException("java.lang.Foo: 0x1f at /data/user/0/x")
        assertEquals(Message(R.string.msg_unexpected), Message.of(odd))
        assertEquals(Message(R.string.msg_damaged), Message.of(IOException("no objects found", odd), R.string.msg_damaged))
    }
}
