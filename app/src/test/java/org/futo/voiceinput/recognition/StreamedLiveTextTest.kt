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

    @Test fun aStreamEndedBySwitchKeepsItsFinalText() {
        val ended = StreamedLiveText.Ended("", "send the report", "Send the report today.")
        assertEquals("Send the report today.", ended.text)
        assertEquals("send the report", ended.shown)
        assertEquals("today.", ended.afterShown)
    }

    @Test fun aStreamEndedBySwitchDoesNotRepeatPermanentText() {
        val ended = StreamedLiveText.Ended("send the report", "send the report today", "Send the report today please.")
        assertEquals("today please.", ended.text)
        assertEquals("today", ended.shown)
        assertEquals("please.", ended.afterShown)
        val nothingNew = StreamedLiveText.Ended("send the report", null, "Send the report.")
        assertEquals("", nothingNew.text)
        assertEquals(null, nothingNew.shown)
        assertFalse(nothingNew.isBlank)
    }

    @Test fun aStreamThatFailsOrEndsEmptyKeepsWhatTheFieldShows() {
        for (finished in listOf(null, "")) {
            val ended = StreamedLiveText.Ended("", "send the report", finished)
            assertEquals("send the report", ended.text)
            assertEquals("", ended.afterShown)
            assertTrue(StreamedLiveText.Ended("", null, finished).isBlank)
        }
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
