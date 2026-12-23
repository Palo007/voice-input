package org.futo.voiceinput

import org.junit.Assert.assertEquals
import org.junit.Test

class SharedWordsTest {
    private fun apply(text: String, vararg words: String) = SharedWords(words.toList()).apply(text)

    @Test
    fun givesWordsTheirCapitals() {
        assertEquals("FUTO is in Košice.", apply("futo is in košice.", "FUTO", "Košice"))
        assertEquals("Orukeet's voice", apply("orukeet's voice", "Orukeet"))
    }

    @Test
    fun joinsNamesHeardAsTwoWords() {
        assertEquals("OpenAI and OpenAI", apply("Open AI and openai", "OpenAI"))
        assertEquals("can I phone you", apply("can I phone you", "iPhone"))
    }

    @Test
    fun matchesPhrasesAndWordsWithSigns() {
        assertEquals("Parakeet TDT in C++", apply("parakeet tdt in c++", "Parakeet TDT", "C++"))
        assertEquals("parakeets", apply("parakeets", "Parakeet TDT", "Parakeet"))
    }

    @Test
    fun keepsOtherWordEndings() {
        assertEquals("v Bratislave", apply("v Bratislave", "Bratislava"))
        assertEquals("the market", apply("the market", "Marek"))
    }

    @Test
    fun keepsSentenceStartsAndContractions() {
        assertEquals("Kubernetes runs", apply("Kubernetes runs", "kubernetes"))
        assertEquals("it'sit here", apply("it'sit here", "SIT"))
        assertEquals("Vitamin C and vitamin C", apply("Vitamin C and vitamin c", "vitamin C"))
        assertEquals("give it to us", apply("give it to us", "IT", "US"))
        assertEquals("polish and Polish", apply("polish and Polish", "Polish", "polish"))
    }

    @Test
    fun ownEntriesWin() {
        val shared = SharedWords(listOf("OpenAI", "AnyDesk", "FUTO"))
        assertEquals("Open-AI", PersonalVocabulary.apply("open ai", "open ai => Open-AI", shared))
        assertEquals("any desk", PersonalVocabulary.apply("any desk", "any desk => any desk", shared))
        assertEquals("X and FUTO", PersonalVocabulary.apply("open ai studio and futo", "open ai studio => X", shared))
        assertEquals("Futo", PersonalVocabulary.apply("futo", "Futo", shared))
    }

    @Test
    fun emptyDictionaryChangesNothing() {
        assertEquals("some text", SharedWords.NONE.apply("some text"))
    }
}
