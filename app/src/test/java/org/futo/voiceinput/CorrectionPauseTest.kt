package org.futo.voiceinput

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CorrectionPauseTest {
    private val pause = CorrectionPause()

    @Test fun silenceCountsAsUsualWithoutACorrection() {
        assertFalse(pause.holds(1_000, 100, 0))
        pause.start(1_000)
        pause.clear()
        assertFalse(pause.holds(1_100, 100, 0))
    }

    @Test fun holdsForALimitedTimeAfterTheLastMove() {
        pause.start(1_000)
        assertTrue(pause.holds(20_999, 500, 0))
        pause.start(20_999)
        assertTrue(pause.holds(40_998, 900, 0))
        assertFalse(pause.holds(40_999, 900, 0))
        assertFalse(pause.holds(41_000, 900, 0))
    }

    @Test fun endsWithSpeechAfterSomeSilence() {
        pause.start(1_000)
        assertTrue(pause.holds(1_030, 0, 50))
        assertTrue(pause.holds(2_000, 30, 0))
        assertTrue(pause.holds(2_030, 0, 1))
        assertFalse(pause.holds(3_000, 0, 9))
        // The silence after it stops the recording as usual.
        assertFalse(pause.holds(4_000, 34, 0))
        pause.start(4_100)
        assertTrue(pause.holds(4_130, 35, 0))
    }

    @Test fun speechThatGoesOnThroughTheTapDoesNotEndIt() {
        pause.start(1_000)
        assertTrue(pause.holds(1_030, 0, 50))
        assertTrue(pause.holds(3_000, 0, 120))
        assertTrue(pause.holds(4_000, 34, 0))
    }
}
