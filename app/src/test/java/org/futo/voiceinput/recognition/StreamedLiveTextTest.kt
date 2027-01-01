package org.futo.voiceinput.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamedLiveTextTest {
    @Test fun withoutPermanentTextEverythingIsNew() {
        assertEquals("Hello there.", StreamedLiveText.after("", " Hello there. "))
    }

    @Test fun onlyWordsAfterThePermanentOnesAreNew() {
        assertEquals("and then home.", StreamedLiveText.after("We go to school.", "We go to school and then home."))
        assertEquals("", StreamedLiveText.after("We go to school.", "We go to school"))
    }

    @Test fun aCorrectedLastWordIsNotRepeated() {
        assertEquals("ho Dár al-Bajda a španielski obchodníci", StreamedLiveText.after(
            "Marocký sultán mesto prestaval a pomrkne.",
            "Marocký sultán mesto prestaval a pomenoval ho Dár al-Bajda a španielski obchodníci"))
    }

    @Test fun anEarlierWordSplitOrJoinedDoesNotMoveTheCut() {
        val permanent = "the play ground is open every day of the week"
        assertEquals("except Monday", StreamedLiveText.after(permanent, "the playground is open every day of the week except Monday"))
        assertEquals("except Monday", StreamedLiveText.after(permanent, "the play ground is o pen every day of the week except Monday"))
    }

    @Test fun aRepeatedPhraseMatchesTheNearOccurrence() {
        assertEquals("one two three four five six seven", StreamedLiveText.after("one two three four five six",
            "one two three four five six one two three four five six seven"))
    }

    @Test fun textThatBecameShorterLeavesNothingNew() {
        assertEquals("", StreamedLiveText.after("hidden at the moment. h", "hidden and"))
        assertEquals("", StreamedLiveText.after("something", ""))
    }

    @Test fun editingNeedsLiveTextThatCanBecomePermanentFromEveryModel() {
        assertTrue(StreamedLiveText.canEdit(listOf("tinyasr_sk", "tinyasr_en"), liveTextAtPauses = false))
        assertTrue(StreamedLiveText.canEdit(listOf("parakeet_sk", "tinyasr_en"), liveTextAtPauses = true))
        assertFalse(StreamedLiveText.canEdit(listOf("parakeet_sk", "tinyasr_en"), liveTextAtPauses = false))
        assertTrue(StreamedLiveText.canEdit(listOf("parakeet"), liveTextAtPauses = true))
        assertFalse(StreamedLiveText.canEdit(listOf("parakeet"), liveTextAtPauses = false))
        assertFalse(StreamedLiveText.canEdit(listOf("tinyasr_sk", "nemotron"), liveTextAtPauses = true))
        assertFalse(StreamedLiveText.canEdit(emptyList(), liveTextAtPauses = true))
    }
}
