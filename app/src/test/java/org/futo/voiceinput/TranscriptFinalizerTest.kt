package org.futo.voiceinput

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.futo.voiceinput.history.AudioHistoryStore
import org.futo.voiceinput.s1.S1MiniCleanupResult
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class TranscriptFinalizerTest {
    @get:Rule val temporary = TemporaryFolder()
    @Test fun vocabularyAppliesToBothS1SuccessAndFallback() {
        for (s1 in listOf(
            S1MiniCleanupResult("I met john.", true),
            S1MiniCleanupResult("I met john.", false, fallbackCategory = "service_failure")
        )) {
            val result = TranscriptFinalizer.finish(s1, "John => Jon")
            assertEquals("I met Jon.", result.text)
            assertFalse(result.validEmpty)
        }
    }

    @Test fun validEmptyS1OutputStaysEmptyWithoutRevivingRawText() {
        val result = TranscriptFinalizer.finish(S1MiniCleanupResult("", true, validEmpty = true), "john => Jon")
        assertEquals("", result.text)
        assertTrue(result.validEmpty)
        assertFalse(TranscriptFinalizer.finish(S1MiniCleanupResult("", false), "").validEmpty)
    }

    @Test fun historyStoresSharedResultButPreservesPreviousTranscriptOnCancellationOrFailure() = runBlocking {
        val store = AudioHistoryStore(temporary.newFolder())
        val recording = store.begin().apply { append(shortArrayOf(1), 1); close() }
        store.saveTranscript(recording.id, "Previous text")
        assertThrows(CancellationException::class.java) {
            runBlocking {
                store.retranscribe(recording.id) {
                    throw CancellationException()
                }
            }
        }
        assertEquals("Previous text", store.transcript(recording.id))
        assertThrows(IllegalStateException::class.java) {
            runBlocking { store.retranscribe(recording.id) { error("Recognition failed") } }
        }
        assertEquals("Previous text", store.transcript(recording.id))
        val final = store.retranscribe(recording.id) {
            TranscriptFinalizer.finish(S1MiniCleanupResult("I met john.", false), "John => Jon").text
        }
        assertEquals("I met Jon.", final)
        assertEquals(final, store.transcript(recording.id))
        store.retranscribe(recording.id) {
            TranscriptFinalizer.finish(S1MiniCleanupResult("", true, validEmpty = true), "").text
        }
        assertEquals("", store.transcript(recording.id))
    }
}
