package org.futo.voiceinput

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WordListTest {
    private fun list(vararg words: String) = WordList(words.joinToString("") { "$it\n" })

    /** The files in the app; unit tests run in the module's folder. */
    private fun asset(language: String) = WordList(File("src/main/assets/words/$language.txt").readText())

    @Test fun accentsAndCapitalsDoNotMakeAWordUnfamiliar() {
        val list = list("Peter", "vyskúšať")
        assertTrue(list.matches("Peter", 5).familiar)
        list.matches("peter", 5).let {
            assertTrue(it.familiar)
            assertEquals(listOf("Peter"), it.similar)
        }
        list.matches("vyskusat", 5).let {
            assertFalse(it.familiar)
            assertEquals(listOf("vyskúšať"), it.similar)
        }
    }

    @Test fun theCloserWordComesFirstThenTheMoreCommon() {
        assertEquals(listOf("pracovať", "pracoval"), list("pracoval", "pracovať").matches("pracovat", 5).similar)
        assertEquals("stola", list("stola", "stolu").matches("stolx", 5).similar.first())
        assertEquals(1, list("stola", "stolu").matches("stolx", 1).similar.size)
    }

    @Test fun longerWordsWithTheSameStartAreFound() {
        assertEquals(listOf("halušky"), list("halušky", "stolička").matches("hal", 5).similar)
        assertTrue(list("halušky").matches("ha", 5).similar.isEmpty())
    }

    @Test fun joinedNeedsExactlyTheSameLetters() {
        val list = list("neviem", "neviete")
        assertEquals("neviem", list.joined("ne viem"))
        assertNull(list.joined("ne vie"))
    }

    @Test fun oddTextIsHarmless() {
        listOf("", "...", "x".repeat(200), "日本語").forEach { assertTrue(list("a", "stola").matches(it, 5).similar.isEmpty()) }
        assertTrue(WordList("").matches("stola", 5).similar.isEmpty())
    }

    @Test fun theListsInTheAppCorrectCommonMistakes() {
        val slovak = asset("sk")
        assertEquals("vyskúšať", slovak.matches("vyskusat", 12).similar.first())
        assertTrue(slovak.matches("pracovať", 12).familiar)
        assertEquals(12, slovak.matches("pracovat", 12).similar.size)
        listOf("a", "v", "s", "z", "k", "o", "u", "i").forEach { assertTrue(it, slovak.matches(it, 12).familiar) }
        val english = asset("en")
        assertTrue(english.matches("don’t", 12).familiar)
        assertEquals("receive", english.matches("recieve", 12).similar.first())
        assertEquals("tomorrow", english.joined("to morrow"))
        assertFalse(english.matches("Zorbinek", 12).familiar)
    }

    @Test fun aSelectionBecomesAWord() {
        assertEquals("Zorbinek", SharedDictionary.wordFrom(" „Zorbinek“, "))
        assertEquals("vitamin C", SharedDictionary.wordFrom("vitamin\u00A0 C."))
        assertEquals("C++", SharedDictionary.wordFrom("C++"))
        listOf("", " ... ", "12:30", "a => b", "x".repeat(49)).forEach { assertNull(it, SharedDictionary.wordFrom(it)) }
    }
}
