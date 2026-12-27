package az.odlaryurdu.fdp.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTest {
    private fun split(text: String) = Speech.sentences(text).map { it.text }

    @Test fun joinsLinesAndHyphensIntoSentences() = assertEquals(
        listOf("Təyyarənin qanadı hava axınını yönəldir.", "Bu qüvvə artır!", "Yeni abzas"),
        split("Təyyarənin qa-\nnadı hava axınını\nyönəldir. Bu qüvvə artır!\n\nYeni abzas\n\n* * *\n"),
    )

    @Test fun numbersAndAbbreviationsStayTogether() =
        assertEquals(listOf("Sürət 3.5 m/s, məs. burada."), split("Sürət 3.5 m/s, məs. burada."))

    @Test fun veryLongTextIsCut() = assertTrue(split("söz ".repeat(3000)).all { it.length <= 1500 })

    @Test fun aNumberStaysWithItsHeading() {
        assertEquals(listOf("1. Giriş", "2.1. Qanad", "48. Radar nədir?", "İl 1990.", "Sonra 5.", "Yer."), split("1. Giriş\n\n2.1. Qanad\n\n48. Radar nədir?\n\nİl 1990. Sonra 5. Yer."))
    }

    @Test fun everyWordKnowsItsPlace() {
        val text = "Təyyarənin qa-\nnadı hava\naxınını yönəldir. Bu artır!\n\n• Birinci bənd\n• İkinci bənd\n"
        val all = Speech.sentences(text)
        assertEquals(listOf("Təyyarənin qanadı hava axınını yönəldir.", "Bu artır!", "Birinci bənd", "İkinci bənd"), all.map { it.text })
        assertEquals(listOf(false, true, false, true), all.map { it.endsParagraph })
        assertEquals(text.indexOf("Bu artır!").let { it..it + 8 }, all[1].whole)
        fun place(word: String) = all.first { word in it.text }.let { s -> s.placeOf(s.text.indexOf(word), s.text.indexOf(word) + word.length)!! }
        assertEquals("qa-\nnadı", text.substring(place("qanadı")))
        assertEquals("axınını", text.substring(place("axınını")))
        assertEquals("İkinci", text.substring(place("İkinci")))
        // What a voice says about places can be wrong.
        assertEquals(null, all[1].placeOf(5, 50))
        assertEquals(null, all[1].placeOf(3, 3))
        assertEquals(107..108, Speech.sentences("Bu artır!", 100).single().placeOf(7, 9))
    }

    @Test fun guessesTheLanguage() {
        assertEquals("az", Speech.languageOf("Bu bir cümlədir").language)
        assertEquals("tr", Speech.languageOf("Işık hızı").language)
    }
}
