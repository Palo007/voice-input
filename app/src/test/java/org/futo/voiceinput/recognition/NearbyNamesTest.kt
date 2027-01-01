package org.futo.voiceinput.recognition

import org.futo.voiceinput.WordList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NearbyNamesTest {
    private companion object {
        /** The word lists in the app, as used while dictating. */
        val lists = listOf("sk", "en").map { WordList(File("src/main/assets/words/$it.txt").readText()) }
    }

    private fun find(before: String, after: String = "") = NearbyNames.find(NearbyText(before, after)) { word, anyAccents ->
        lists.any { it.hasUncapitalized(word, anyAccents) }
    }

    @Test
    fun findsNamesNearestToTheCursorFirst() = assertEquals(
        listOf("Zuzka", "Kováčová", "Coevera", "Hričovský"),
        find("Ahoj, stretol som Hričovský tím a potom Coevera ľudí. Volala Kováčová a ", "Zuzka príde neskôr.")
    )

    @Test
    fun capitalThatOnlyStartsASentenceIsNoName() {
        assertEquals(emptyList<String>(), find("Dobrý deň. Ďakujem za správu!\nPošlem to zajtra. Please wait. Then call"))
        // Typed without accents.
        assertEquals(emptyList<String>(), find("Prosim ta. Dakujem"))
        assertEquals(listOf("Marek"), find("Včera Marek prišiel"))
        assertEquals(listOf("Ján", "Kováč"), find("Kováč volal. Ján prišiel"))
    }

    @Test
    fun keepsAnOrdinaryWordOnlyAsPartOfAName() = assertEquals(
        listOf("Marek Malý", "Marek"), find("dnes príde Marek Malý")
    )

    @Test
    fun headingsGiveOnlyTheirNames() = assertEquals(
        listOf("Bratislava"), find("see The Best Food And Drinks In Bratislava")
    )

    @Test
    fun findsMixedCaseAndAcronymsButNotShouting() {
        assertEquals(listOf("iPhone", "OpenAI", "ASUS"), find("about ASUS and OpenAI or my iPhone "))
        assertEquals(emptyList<String>(), find("PLEASE CALL ME BACK, IT IS URGENT. NAJNEPRAVDEPODOBNEJŠIE "))
    }

    @Test
    fun cleansEnglishEndings() = assertEquals(
        listOf("O'Brien", "Zbynek"), find("it was Zbynek's idea. I'm sure, Don't ask, I'll tell O'Brien ")
    )

    @Test
    fun skipsAddressesCodesAndSmallLetters() = assertEquals(
        emptyList<String>(),
        find("mail Jana.Hrickova@Example.com or https://Example.com/Zbynek?Name=Coevera or www.Coevera.com code X7K9QZ Zbynek2 " +
            "@Zbynek #Zbynek Docs/Zbynek.Txt and zbynek recieve ")
    )

    @Test
    fun joinsTheWordAtTheCursorAndDropsCutWords() {
        assertEquals(listOf("Zbynek"), find("pozdrav Zby", "nek a ostatných"))
        val before = "Coevera" + " a".repeat((NearbyText.MAX_BEFORE - 7) / 2) + " "
        assertEquals(NearbyText.MAX_BEFORE, before.length)
        val after = " a".repeat((NearbyText.MAX_AFTER - 8) / 2) + " Zbynek" + "s"
        assertEquals(NearbyText.MAX_AFTER, after.length)
        assertEquals(emptyList<String>(), find(before, after))
        assertEquals(listOf("Coevera"), find(before.dropLast(1)))
    }

    @Test
    fun isShortWithoutRepeats() {
        assertEquals(listOf("Zbynek"), find("to Zbynek, pre Zbynek, od Zbynek "))
        val many = ('a'..'z').joinToString(", ") { "q${it}x".replaceFirstChar(Char::uppercase) }
        assertEquals(NearbyNames.MAX_NAMES, find("zoznam $many").size)
        assertEquals("Qzx", find("zoznam $many").first())
    }

    /** Apps decide how much they send. */
    @Test(timeout = 5_000)
    fun ignoresTextBeyondTheLimits() = assertEquals(
        listOf("Zbynek"), find("Coevera " + "x".repeat(200_000) + " Zbynek ", "x".repeat(200_000) + " Coevera")
    )

    @Test
    fun emptyTextHasNoNames() = assertEquals(emptyList<String>(), find(""))

    @Test
    fun wordListKnowsWordsWithoutCapitals() {
        val list = WordList("Peter\nmark\nprosím\n")
        assertFalse(list.hasUncapitalized("Peter", anyAccents = true))
        assertTrue(list.hasUncapitalized("Mark", anyAccents = false))
        assertFalse(list.hasUncapitalized("Prosim", anyAccents = false))
        assertTrue(list.hasUncapitalized("Prosim", anyAccents = true))
        assertFalse(list.hasUncapitalized("-", anyAccents = true))
    }
}
