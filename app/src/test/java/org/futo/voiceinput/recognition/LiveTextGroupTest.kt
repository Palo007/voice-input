package org.futo.voiceinput.recognition

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveTextGroupTest {
    private val rate = 16_000
    private val decoded = mutableListOf<Pair<Int, Int>>()

    /** Times are in seconds. [answers] maps the decoded stretch to its text; others fail. */
    private fun decode(openEnd: Int, openText: String, cuts: Map<Int, String?>, cut: Int,
        answers: Map<Pair<Int, Int>, String>) = runBlocking {
        decodeLiveTextGroup(0, openEnd * rate, openText, cuts.mapKeys { it.key * rate }, cut * rate,
            pauseFrames = { it }) { from, to -> (from / rate to to / rate).let { decoded += it; answers[it] } }
    }

    @Test fun anOpenGroupIsDecodedAgainAsAWhole() {
        val group = decode(3, "We go.", mapOf(3 to "We go."), 6, mapOf((0 to 6) to "We go home."))!!
        assertNull(group.closedText)
        assertEquals(0, group.start)
        assertEquals("We go home.", group.text)
        assertEquals(mapOf(3 * rate to "We go.", 6 * rate to "We go home."), group.cuts)
    }

    @Test fun aFullGroupClosesWithTheTextKnownAtThatPause() {
        val group = decode(12, "One two.", mapOf(7 to "One.", 12 to "One two."), 17, mapOf((12 to 17) to "Three."))!!
        assertEquals("One two.", group.closedText)
        assertEquals(12 * rate, group.start)
        assertEquals("Three.", group.text)
        assertEquals(listOf(12 to 17), decoded)
    }

    @Test fun aFullGroupNeverClosesAtAPauseWhereNoTextWasHeard() {
        val group = decode(14, "One two.", mapOf(8 to "One two.", 12 to ""), 17, mapOf((8 to 17) to "Three."))!!
        assertEquals("One two.", group.closedText)
        assertEquals(8 * rate, group.start)
    }

    @Test fun aBlankDecodeOfTheClosingPartKeepsTheGroupOpen() {
        val group = decode(12, "One two.", mapOf(12 to null), 17, mapOf((0 to 12) to "", (0 to 17) to "One two three."))!!
        assertNull(group.closedText)
        assertEquals(0, group.start)
        assertEquals("One two three.", group.text)
        assertEquals("", group.cuts[12 * rate])
    }

    @Test fun aStretchWithoutAnyWordsStillCloses() {
        val group = decode(12, "", mapOf(12 to ""), 17, mapOf((12 to 17) to "Hello."))!!
        assertEquals("", group.closedText)
        assertEquals(12 * rate, group.start)
    }

    @Test fun losingWordsOrAFailedDecodeChangesNothing() {
        assertNull(decode(3, "We go.", mapOf(3 to "We go."), 6, mapOf((0 to 6) to " ")))
        assertNull(decode(3, "We go.", mapOf(3 to "We go."), 6, emptyMap()))
        assertNull(decode(12, "One.", mapOf(12 to null), 17, emptyMap()))
    }
}
