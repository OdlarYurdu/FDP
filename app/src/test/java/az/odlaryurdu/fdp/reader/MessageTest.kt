package az.odlaryurdu.fdp.reader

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
}
