package az.odlaryurdu.fdp.word

import org.junit.Assert.assertEquals
import org.junit.Test

class AddressTest {
    @Test fun anAddressIsWholeAsWritten() {
        for (whole in listOf("https://a.az/b?c", "HTTP://a.az", "mailto:a@b.az", "tel:+99412", "#Bölmə")) assertEquals(whole, wholeAddress(whole))
    }

    @Test fun whatIsMissingIsAdded() {
        assertEquals("https://example.com", wholeAddress("example.com"))
        assertEquals("https://example.com:8080/x", wholeAddress("example.com:8080/x"))
        assertEquals("https://a.az/@ad", wholeAddress("a.az/@ad"))
        assertEquals("mailto:ad@example.com", wholeAddress("ad@example.com"))
    }
}
