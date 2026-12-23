package org.futo.voiceinput

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordSuggestionsTest {
    private val words = WordSuggestions(listOf("Zorbinek", "OpenAI", "ďakujem", "FUTO", "vitamin C", "halušky"))
    private fun pairs(text: String) = words.bar(text)!!.suggestions.map { it.from to it.to }

    @Test fun similarWordsComeBeforeTheOtherCapital() {
        assertEquals(listOf("Sorbinek" to "Zorbinek", "Sorbinek" to "sorbinek"), pairs("I met Sorbinek"))
        assertEquals("dakujem" to "ďakujem", pairs("dakujem").first())
        assertEquals("futo" to "FUTO", pairs("I use futo. ").first())
    }

    @Test fun namesHeardAsSeveralWordsAreFound() {
        assertEquals("zor binek" to "Zorbinek", pairs("I met zor binek").first())
        assertEquals("open eye" to "OpenAI", pairs("made by open eye").first())
    }

    @Test fun neighbouringWordsAreNotSwallowed() {
        assertEquals("zorbinek" to "Zorbinek", pairs("a zorbinek").first())
        assertEquals("zorbinek" to "Zorbinek", pairs("yes, zorbinek").first())
    }

    @Test fun theStartOfAWordIsEnough() = assertEquals("hal" to "halušky", pairs("mám rád hal").first())

    @Test fun unrelatedWordsGetOnlyTheOtherCapital() {
        assertEquals(listOf("table" to "Table"), pairs("on the table"))
        assertEquals(emptyList<Pair<String, String>>(), pairs("I saw NASA"))
    }

    @Test fun knownWordsAndSentenceCapitalsAreMarked() {
        assertTrue(words.bar("I met Zorbinek")!!.known)
        assertTrue(words.bar("Ďakujem")!!.known)
        assertFalse(words.bar("I met Peter")!!.known)
        assertTrue(words.bar("Hello. Table")!!.sentenceCapital)
        assertFalse(words.bar("I met Peter")!!.sentenceCapital)
    }

    @Test fun replacementsKeepTheCapitalOfTheSentence() {
        assertEquals("Dakujem" to "Ďakujem", pairs("Hello. Dakujem").first())
        assertEquals("Dakujem" to "ďakujem", pairs("I said Dakujem").first())
        assertFalse(pairs("Ďakujem").any { it.second == "Ďakujem" })
    }

    private val list = WordList("the\ntable\nstole\nstolí\nstola\nstolička\nneviem\nviem\n")
    private fun listed(before: String, after: String = "", own: WordSuggestions = words) =
        own.bar(before, after, sequenceOf(list))!!

    @Test fun anUnknownWordOffersItsOtherCapitalSecond() {
        val many = WordSuggestions(listOf("stolí", "stola", "stolička"))
        assertEquals("Stole" to "stole", many.bar("Stole")!!.suggestions[1].let { it.from to it.to })
        assertEquals(3, many.bar("na stole")!!.suggestions.size)
    }

    @Test fun aListedWordNeedsNoSavingAndOffersItsOtherCapitalLast() {
        val bar = listed("na stole")
        assertTrue(bar.familiar)
        assertFalse(bar.known)
        assertEquals("Stole", bar.suggestions.last().to)
        assertTrue(bar.suggestions.map { it.to }.containsAll(listOf("stolí", "stola")))
        assertFalse(listed("na Zorbinku").familiar)
    }

    @Test fun sharedWordsComeBeforeListedOnes() =
        assertEquals("stolár", listed("na stole", own = WordSuggestions(listOf("stolár"))).suggestions.first().to)

    @Test fun listedWordsKeepTheCapitalOfTheWord() =
        assertTrue(listed("Stole").suggestions.any { it.to == "Stolí" })

    @Test fun twoWordsHeardForOneAreJoined() {
        // "viem" is a word itself, so it is left alone.
        assertFalse(listed("ne viem").suggestions.any { it.from == "ne viem" })
        assertEquals("ta ble" to "table", listed("ta ble").suggestions.first().let { it.from to it.to })
    }

    @Test fun theListOfTheOtherLanguageCountsWhenItHasTheWord() {
        val english = WordList("receive\n")
        assertTrue(words.bar("receive", "", sequenceOf(list, english))!!.familiar)
    }

    @Test fun aCursorInsideAWordTakesTheWholeWord() {
        val bar = listed("na sto", "le je")
        assertEquals("stole", bar.word)
        bar.suggestions.first().let { assertEquals("sto" to "le", it.from to it.after) }
        assertNull(words.bar("I don'", "t know"))
        assertEquals("", listed("na stole", " je").suggestions.first().after)
        assertEquals("stole", listed("na stole ", "je").word)
    }

    @Test fun nothingWithoutAWord() {
        listOf("", "  ", "Hello\n", "12:30", "...").forEach { assertNull(it, words.bar(it)) }
    }
}
