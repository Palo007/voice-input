package org.futo.voiceinput

import org.junit.Assert.assertEquals
import org.junit.Test

class PersonalVocabularyTest {
    @Test
    fun explicitAliasesAndVocabularyTermsCorrectTranscript() {
        val vocabulary = """
            photo => FUTO
            Nemotron
            Parakeet TDT
        """.trimIndent()

        assertEquals(
            "FUTO runs Nemotron and Parakeet TDT.",
            PersonalVocabulary.apply("photo runs Nemotrn and parakeet tdt.", vocabulary)
        )
    }

    @Test
    fun shortWordsAreNotFuzzilyReplaced() {
        assertEquals("cut the paper", PersonalVocabulary.apply("cut the paper", "cat"))
    }

    @Test
    fun legacyCommaSeparatedTermsStillWork() {
        assertEquals(
            "FUTO uses OpenAI and FUTO",
            PersonalVocabulary.apply("futo uses Open AI and futo", "FUTO, OpenAI")
        )
    }
}
