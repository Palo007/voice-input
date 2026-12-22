package org.futo.voiceinput.ggml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class WhisperPaddingTest {
    @Test
    fun shortSpeechIsPaddedToWhatWhisperAccepts() {
        val padded = padForWhisper(FloatArray(4_000) { 1f }) { true }

        assertEquals(17_600, padded.size)
        assertEquals(1f, padded[3_999])
        assertEquals(0f, padded[4_000])
    }

    @Test
    fun shortSilenceIsLeftForWhisperToSkip() {
        val samples = FloatArray(8_000)

        assertSame(samples, padForWhisper(samples) { false })
    }

    @Test
    fun audioOfOneWindowIsUnchangedWithoutSpeechCheck() {
        for (size in listOf(17_600, 480_000)) {
            val samples = FloatArray(size)
            assertSame(samples, padForWhisper(samples) { error("not needed") })
        }
    }

    @Test
    fun longAudioIsPaddedOnlyWhenItEndsInSpeech() {
        val samples = FloatArray(490_000)

        assertEquals(501_200, padForWhisper(samples) { end ->
            assertEquals(17_600, end.size)
            true
        }.size)
        assertSame(samples, padForWhisper(samples) { false })
    }
}
