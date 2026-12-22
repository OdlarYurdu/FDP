package az.odlaryurdu.fdp.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTest {
    @Test fun joinsLinesAndHyphensIntoSentences() = assertEquals(
        listOf("Təyyarənin qanadı hava axınını yönəldir.", "Bu qüvvə artır!", "Yeni abzas"),
        Speech.split("Təyyarənin qa-\nnadı hava axınını\nyönəldir. Bu qüvvə artır!\n\nYeni abzas\n\n* * *\n"),
    )

    @Test fun numbersAndAbbreviationsStayTogether() =
        assertEquals(listOf("Sürət 3.5 m/s, məs. burada."), Speech.split("Sürət 3.5 m/s, məs. burada."))

    @Test fun veryLongTextIsCut() = assertTrue(Speech.split("söz ".repeat(3000)).all { it.length <= 1500 })

    @Test fun guessesTheLanguage() {
        assertEquals("az", Speech.languageOf("Bu bir cümlədir").language)
        assertEquals("tr", Speech.languageOf("Işık hızı").language)
    }
}
