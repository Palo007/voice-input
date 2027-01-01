package org.futo.voiceinput.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextPhrasesTest {
    @Test
    fun ordersCallerPersonalThenSharedNames() = assertEquals(
        listOf("Caller Name", "Coevera", "Pipeliner", "Žilina", "ASR", "apple"),
        ContextPhrases.build(listOf(" Caller \n Name "), "Coevera, pipe liner => Pipeliner\n\nCoevera", listOf("apple", "Žilina", "ASR"))
    )

    @Test
    fun namesFromNearbyTextComeBeforeTheDictionaries() = assertEquals(
        listOf("Caller", "Zbynek", "Mine", "Shared"),
        ContextPhrases.build(listOf("Caller"), "Mine", listOf("Shared"), nearby = listOf("Zbynek"))
    )

    @Test
    fun skipsWhatCannotBeHeardAsAName() = assertEquals(
        listOf("ok"),
        ContextPhrases.build(listOf("", "a", "12", "x".repeat(49), "ok"), ", =>\n", emptyList())
    )

    @Test
    fun callerCannotCrowdOutThePersonalDictionary() {
        val phrases = ContextPhrases.build(List(500) { "caller$it" }, "Mine", List(500) { "Shared$it" })
        assertEquals(ContextPhrases.MAX_PHRASES, phrases.size)
        assertTrue("Mine" in phrases)
    }
}
