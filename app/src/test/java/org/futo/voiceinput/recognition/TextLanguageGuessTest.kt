package org.futo.voiceinput.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextLanguageGuessTest {
    private fun slovak(text: String) = assertEquals(text, DictationLanguage.Slovak, TextLanguageGuess.guess(text))
    private fun english(text: String) = assertEquals(text, DictationLanguage.English, TextLanguageGuess.guess(text))
    private fun unsure(text: String?) = assertNull(text, TextLanguageGuess.guess(text))

    @Test
    fun recognisesPlainSentences() {
        slovak("Zajtra prídem o piatej, počkaj ma pred školou. ")
        english("I will be there at five, wait for me. ")
        slovak("Ahoj")
        english("Hello")
    }

    @Test
    fun recognisesSlovakWithoutAccents() = slovak("neviem ci to stihnem, ale skusim")

    @Test
    fun combiningAccentsAndCurlyApostrophesCount() {
        slovak("ty\u0301z\u030Cden\u030C")
        english("don’t")
    }

    @Test
    fun nearestWordsDecideAfterAChangeOfLanguage() {
        slovak("Thanks for the update, I will check it. Pozriem sa na to zajtra")
        english("Pozriem sa na to zajtra večer. Thanks for the update")
    }

    @Test
    fun namesDoNotOutweighTheSentence() {
        english("I had a meeting with Štefan Kováč")
        english("I think the best composer was Antonín Dvořák")
    }

    @Test
    fun unclearTextGivesNoGuess() {
        listOf(null, "", "  \n", "12:30", "to do", "Štefan", "https://the.example/je/som", "the.and@example.com")
            .forEach(::unsure)
    }

    @Test
    fun czechIsNotTakenForSlovakWhenItsLettersShow() = unsure("příští týden přijedeme")
}
