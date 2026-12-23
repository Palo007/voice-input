package org.futo.voiceinput

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.futo.voiceinput.diagnostics.DiagnosticEvent
import org.futo.voiceinput.diagnostics.DiagnosticMetric
import org.futo.voiceinput.diagnostics.DiagnosticSession
import org.futo.voiceinput.s1.S1MiniCleanupResult
import org.futo.voiceinput.s1.S1MiniTranscriptCleaner
import org.futo.voiceinput.s1.S1MiniTranscriptCapture
import org.futo.voiceinput.s1.S1MiniTranscriptDelivery
import org.futo.voiceinput.settings.*

internal data class FinalTranscript(val text: String, val validEmpty: Boolean,
    val capture: S1MiniTranscriptCapture? = null)

/** Prepares text only; callers retain ownership of history replacement and delivery. */
internal object TranscriptFinalizer {
    suspend fun clean(
        context: Context, raw: String, backend: SpeechBackendType,
        detectedLanguage: String?, forcedLanguage: String?, vocabulary: String,
        report: DiagnosticSession?, sharedWords: SharedWords = SharedWords.NONE, onCleaning: suspend () -> Unit = {}
    ): FinalTranscript {
        val started = SystemClock.elapsedRealtime()
        report?.event(DiagnosticEvent.CLEANUP_STARTED)
        val s1 = S1MiniTranscriptCleaner.clean(context, raw, backend, detectedLanguage, forcedLanguage, onCleaning)
        currentCoroutineContext().ensureActive()
        report?.event(DiagnosticEvent.CLEANUP_FINISHED, mapOf(
            DiagnosticMetric.DURATION_MS to SystemClock.elapsedRealtime() - started,
            DiagnosticMetric.APPLIED to if (s1.applied) 1L else 0L), reportId = s1.diagnosticReportId)
        val result = withContext(Dispatchers.Default) { finish(s1, vocabulary, sharedWords) }
        val capture = try {
            if (s1.diagnosticReportId != null && context.getSetting(S1_MINI_TRANSCRIPT_DIAGNOSTICS)) {
                S1MiniTranscriptCapture.create(s1.diagnosticReportId, System.currentTimeMillis(), raw,
                    s1.text.takeIf { s1.applied }, result.text, s1.fallbackCategory,
                    S1MiniTranscriptDelivery.Prepared)
            } else null
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
        } catch (_: Throwable) { null }
        return result.copy(capture = capture)
    }

    internal fun finish(s1: S1MiniCleanupResult, vocabulary: String,
        sharedWords: SharedWords = SharedWords.NONE): FinalTranscript {
        return FinalTranscript(PersonalVocabulary.apply(s1.text, vocabulary, sharedWords), s1.validEmpty)
    }
}
