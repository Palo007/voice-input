package org.futo.voiceinput

import org.futo.voiceinput.diagnostics.DiagnosticFailure

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.SensorPrivacyManager
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.MicrophoneDirection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import android.provider.Settings
import android.util.Log
import androidx.core.net.toUri
import androidx.lifecycle.LifecycleCoroutineScope
import com.konovalov.vad.webrtc.VadWebRTC
import com.konovalov.vad.webrtc.config.FrameSize
import com.konovalov.vad.webrtc.config.Mode
import com.konovalov.vad.webrtc.config.SampleRate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.futo.voiceinput.ml.RunState
import org.futo.voiceinput.diagnostics.AppDiagnostics
import org.futo.voiceinput.diagnostics.DiagnosticEvent
import org.futo.voiceinput.diagnostics.DiagnosticMetric
import org.futo.voiceinput.diagnostics.DiagnosticSession
import org.futo.voiceinput.diagnostics.DiagnosticConfiguration
import org.futo.voiceinput.history.AudioHistoryStore
import org.futo.voiceinput.history.audioHistory
import org.futo.voiceinput.s1.S1MiniDiagnostics
import org.futo.voiceinput.s1.S1MiniTranscriptCapture
import org.futo.voiceinput.s1.S1MiniTranscriptDelivery
import org.futo.voiceinput.settings.DICTATION_LANGUAGE
import org.futo.voiceinput.tinyasr.TinyAsrModels
import org.futo.voiceinput.settings.S1_MINI_TRANSCRIPT_DIAGNOSTICS
import org.futo.voiceinput.settings.AUDIO_HISTORY_ENABLED
import org.futo.voiceinput.settings.AUDIO_HISTORY_RETENTION_HOURS
import org.futo.voiceinput.settings.ENABLE_30S_LIMIT
import org.futo.voiceinput.settings.END_OF_SPEECH_PROFILE
import org.futo.voiceinput.settings.IS_VAD_ENABLED
import org.futo.voiceinput.settings.MANUAL_STOP_DRAIN_MS
import org.futo.voiceinput.settings.PARAKEET_KEEP_WARM
import org.futo.voiceinput.settings.PARAKEET_KEEP_TWO_WARM
import org.futo.voiceinput.settings.PARAKEET_KEEP_WARM_TIMEOUT_MS
import org.futo.voiceinput.settings.PARAKEET_USE_VAD
import org.futo.voiceinput.settings.NAMES_FROM_NEARBY_TEXT
import org.futo.voiceinput.settings.PERSONAL_DICTIONARY
import org.futo.voiceinput.settings.SPEECH_BACKEND
import org.futo.voiceinput.settings.ROUTE_BY_LANGUAGE
import org.futo.voiceinput.settings.LIVE_TEXT_AT_PAUSES
import org.futo.voiceinput.settings.RETRANSCRIBE_WHOLE_RECORDING
import org.futo.voiceinput.settings.EDIT_BUTTONS_WHILE_DICTATING
import org.futo.voiceinput.settings.SpeechBackendType
import org.futo.voiceinput.settings.getSetting
import org.futo.voiceinput.parakeet.ParakeetEngineLease
import org.futo.voiceinput.backend.ContextBiasing
import org.futo.voiceinput.backend.SpeechBackend
import org.futo.voiceinput.backend.StreamingSpeechBackend
import org.futo.voiceinput.backend.prepareRecordingFinalization
import org.futo.voiceinput.recognition.RecognitionModel
import org.futo.voiceinput.recognition.RecognitionModelLifecycle
import org.futo.voiceinput.recognition.RecognitionModelSelection
import org.futo.voiceinput.recognition.ContextPhrases
import org.futo.voiceinput.recognition.NearbyNames
import org.futo.voiceinput.recognition.NearbyText
import org.futo.voiceinput.recognition.DictationLanguage
import org.futo.voiceinput.recognition.LanguageRouting
import org.futo.voiceinput.recognition.StreamedLiveText
import org.futo.voiceinput.recognition.SwitchSegments
import org.futo.voiceinput.recognition.PauseChunker
import org.futo.voiceinput.recognition.decodeLiveTextGroup
import org.futo.voiceinput.parakeet.ParakeetEngineManager
import org.futo.voiceinput.recognition.RecognitionRuntimeCallbacks
import org.futo.voiceinput.recognition.loadOrCloseOnFailure
import org.futo.voiceinput.recognition.languageRoutes
import org.futo.voiceinput.recognition.savedRecognitionModelSelection
import org.futo.voiceinput.settings.toSpeechBackendType
import org.futo.voiceinput.settings.toEndOfSpeechProfile
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

private const val AUDIO_SAMPLE_RATE = 16000
private const val AUDIO_READ_SIZE = 1600
private const val AUTO_STOP_DRAIN_MS = 100L
private const val PARAKEET_AUTO_STOP_DRAIN_MS = 300L
private const val FINAL_SILENCE_PAD_MS = 200
private const val RECORDER_RETRY_MS = 100L
/** How often live text at pauses looks for a finished piece. */
private const val LIVE_TEXT_POLL_MS = 250L
private const val LIVE_TEXT_ANALYSIS_SAMPLES = AUDIO_SAMPLE_RATE * 30

internal class NoSpeechRecognizedException : Exception("The recognizer returned no text")

internal enum class StopReason {
    Manual,
    Vad,
    DurationLimit,
    Cancel,
    CaptureFailed
}

private enum class AppendResult {
    Accepted,
    DurationLimit,
    SessionEnded
}

internal object RecordingSessionPolicy {
    fun shouldRetryRecorderInitialization(failedAttempt: Int) = failedAttempt < 2
    fun shouldReportRecorderReadFailure(readCount: Int, stopping: Boolean) = readCount <= 0 && !stopping
    fun shouldAcceptSamples(stopReason: StopReason?, captureGeneration: Long, currentGeneration: Long) =
        stopReason != StopReason.Cancel && captureGeneration == currentGeneration

    fun tailDrainMs(reason: StopReason, backendType: SpeechBackendType, manualDrainMs: Long) = when(reason) {
        StopReason.Manual -> manualDrainMs.coerceIn(0L, 1500L)
        StopReason.Vad -> if (backendType == SpeechBackendType.Parakeet) PARAKEET_AUTO_STOP_DRAIN_MS else AUTO_STOP_DRAIN_MS
        StopReason.DurationLimit -> AUTO_STOP_DRAIN_MS
        StopReason.Cancel, StopReason.CaptureFailed -> 0L
    }
}

internal class StreamingAudioReplay {
    private val pendingAudio = mutableListOf<FloatArray>()
    private var activeBackend: StreamingSpeechBackend? = null
    private var enabled = false

    @Synchronized
    fun reset(enabled: Boolean = false) {
        pendingAudio.clear()
        activeBackend = null
        this.enabled = enabled
    }

    @Synchronized
    fun isEnabled() = enabled

    @Synchronized
    fun acceptAudio(samples: FloatArray) {
        if (!enabled) return

        val backend = activeBackend
        if (backend == null) {
            pendingAudio.add(samples)
        } else {
            backend.acceptAudio(samples)
        }
    }

    @Synchronized
    fun start(
        backend: StreamingSpeechBackend,
        onPartial: (String) -> Unit,
        onCatchingUp: (Boolean) -> Unit
    ) {
        if (!enabled || activeBackend === backend) return
        check(activeBackend == null)

        backend.startStreaming(onPartial, onCatchingUp)
        pendingAudio.forEach(backend::acceptAudio)
        pendingAudio.clear()
        activeBackend = backend
    }
}

abstract class RecordingSession {
    internal var liveBenchmarkSession: org.futo.voiceinput.benchmark.LiveBenchmarkSession? = null
    protected var diagnostics: DiagnosticSession? = null
        private set
    private var diagnosticSamplingJob: Job? = null
    private data class OwnedParakeetLease(
        val generation: Long,
        val lease: ParakeetEngineLease
    )

    private var isRecording = false
    private var recorder: AudioRecord? = null
    private val routingHandler = Handler(Looper.getMainLooper())
    private var microphoneRouting: Pair<AudioRecord, MicrophoneRouting>? = null

    protected open fun microphoneRouteChanged(state: MicrophoneRouteState) {}

    fun selectMicrophone(device: MicrophoneDevice) {
        if (isRecording) microphoneRouting?.second?.select(device)
    }

    private fun failRecognition(error: Throwable, generation: Long) {
        liveBenchmarkSession?.failure("Recognition failed (${error.javaClass.simpleName})")
        if (generation != recognitionGeneration) return
        // End capture without clearing retained samples/history or restarting the utterance.
        cancelCapture()
        stopAndReleaseRecorder()
        isRecording = false
        unfocusAudio()
        microphoneRouting?.second?.close()
        microphoneRouting = null
        releaseModelSession(generation)
        failed(error)
    }

    private fun observeMicrophone(activeRecorder: AudioRecord, generation: Long) {
        routingHandler.post {
            if (generation != recognitionGeneration || recorder !== activeRecorder || !isRecording) return@post
            microphoneRouting?.second?.close()
            var lastCategories: List<Long>? = null
            val routing = MicrophoneRouting(AndroidMicrophonePlatform(context, activeRecorder)) { state ->
                if (generation == recognitionGeneration) {
                    // Categories only: no device IDs, names, addresses or platform exception text.
                    val categories = listOf(state.active?.kind?.ordinal?.toLong() ?: -1L,
                        state.pending?.kind?.ordinal?.toLong() ?: -1L,
                        state.failure?.ordinal?.toLong() ?: -1L)
                    if (state.recording && categories != lastCategories) {
                        diagnostics?.event(DiagnosticEvent.MICROPHONE_ROUTE_CHANGED, mapOf(
                            DiagnosticMetric.MICROPHONE_ACTIVE to categories[0],
                            DiagnosticMetric.MICROPHONE_PENDING to categories[1],
                            DiagnosticMetric.MICROPHONE_FAILURE to categories[2]))
                        lastCategories = categories
                    }
                    microphoneRouteChanged(state)
                }
            }
            microphoneRouting = activeRecorder to routing
            routing.start()
        }
    }

    private fun releaseMicrophone(activeRecorder: AudioRecord) {
        routingHandler.post {
            microphoneRouting?.takeIf { it.first === activeRecorder }?.let {
                it.second.close()
                microphoneRouting = null
            }
        }
    }
    @Volatile private var stopReason: StopReason? = null

    fun isCurrentlyRecording(): Boolean {
        return isRecording
    }

    private var backend: SpeechBackend? = null
    private var modelSession: Pair<Long, AutoCloseable>? = null
    private var backendGeneration = -1L
    private var parakeetLease: OwnedParakeetLease? = null
    @Volatile
    private var recognitionGeneration = 0L

    private var floatSamples: FloatBuffer = FloatBuffer.allocate(16000 * 30)
    private val waveform = RecordingWaveform()
    private var recorderJob: Job? = null
    private var modelJob: Job? = null
    private var loadModelJob: Job? = null
    /** Decodes pieces at pauses while recording (LIVE_TEXT_AT_PAUSES). Stop waits for it. */
    private var liveTextJob: Job? = null
    private var personalVocabulary = ""
    @Volatile private var sharedWords = SharedWords.NONE
    private var backup: Pair<Long, AudioHistoryStore.Capture>? = null
    private var backupId: Pair<Long, String>? = null
    private class CaptureEvidence {
        var samples = 0L
        /** Input level for the log line of debug builds. */
        var sumSquares = 0.0
        var peak = 0f
        var vadFrames = 0L
        var speechFrames = 0L
        var drainSamples = 0L
        var drainRequestedMs: Long? = null
        var zeroReads = 0L
        var failedReads = 0L
    }
    private var captureEvidence: Pair<Long, CaptureEvidence>? = null

    private fun backupFailed(operation: Long = 0L, error: Throwable? = null) {
        runCatching { diagnostics?.event(DiagnosticEvent.HISTORY_OPERATION_FAILED,
            mapOf(DiagnosticMetric.OPERATION to operation), error = error) }
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, R.string.audio_history_save_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun saveBackupTranscript(id: String?, text: String) {
        if (id == null) return
        try {
            context.audioHistory().saveTranscript(id, text)
        } catch (error: Exception) {
            backupFailed(13L, error)
        }
    }

    /**
     * The user left or sent the message without stopping: the live text stays in the field, so it belongs to the
     * recording too. Text saved after Stop is the better one and stays.
     */
    private fun saveLiveTranscript(id: String, text: String) {
        try {
            val history = context.audioHistory()
            if (history.transcript(id) == null) history.saveTranscript(id, text)
        } catch (error: Exception) {
            backupFailed(13L, error)
        }
    }
    private val streamingAudio = StreamingAudioReplay()
    private var selectedManagedModel: RecognitionModel? = null
    var selectedModelName: String? = null
        private set
    private val modelLifecycle by lazy {
        RecognitionModelLifecycle.create(context.filesDir, BuildConfig.BUNDLE_PARAKEET_MODEL)
    }

    private var canExpandSpace = true

    private class DecodedSegment(val text: String, val language: String?)
    /** Finished text in order: closed live-text groups and the audio before an SK | EN switch. Guarded by this. */
    private var decodedSegments = emptyList<DecodedSegment>()
    /** First sample after [decodedSegments]: the open group starts here, and so does the final decode. Guarded by this. */
    private var segmentStart = 0
    /**
     * Live text of [segmentStart] until [end], decoded again with more audio at each pause. [cuts] are
     * the pauses in it, with the group's text up to there when it was decoded from the current start.
     */
    private class OpenGroup(val segment: DecodedSegment, val end: Int, val cuts: Map<Int, String?>)
    private var openGroup: OpenGroup? = null
    /**
     * What the editor last accepted as live text: these segments. [notShown] follows them; together
     * they are the audio before [end]. Guarded by this.
     */
    private class ShownText(val segments: List<DecodedSegment>, val end: Int, val notShown: List<DecodedSegment> = emptyList())
    private var shownText: ShownText? = null
    /**
     * Segments the user made permanent by editing. They are never sent again, so live and final
     * text after an edit contain only newer segments. Guarded by this.
     */
    private var frozenSegments = 0
    /**
     * The same for a model in [StreamedLiveText.EDITABLE_RUNTIMES], which always sends its whole text since
     * [segmentStart]: that text when the editor last accepted live text, and when the user last made it
     * permanent. Guarded by this.
     */
    private var shownStream: String? = null
    private var permanentStream = ""
    /** The live text of a streaming model that is not in [StreamedLiveText.EDITABLE_RUNTIMES]. Guarded by this. */
    private var otherStream = ""
    /** The streaming model of this recording, and the sample where a switch ended its audio. Guarded by this. */
    private class LiveStream(val backend: StreamingSpeechBackend, val language: String?) { var end: Int? = null }
    private var liveStream: LiveStream? = null
    private var editedWhileDictating = false
    /** Editing buttons are shown for this dictation; transcript cleanup is then skipped. Written in create(). */
    @Volatile private var dictationEditing = false
    /** Set by the host when it can apply edits to a target field (the IME). */
    @Volatile var dictationEditingHost = false
    /**
     * The target field is a password or asks for no personalized learning: no personal vocabulary,
     * no audio history or saved transcript, no transcript-inclusive capture. Set by the host.
     */
    @Volatile var privateTarget = false

    @Synchronized
    private fun clearCapturedSamples() {
        if (floatSamples.capacity() > AUDIO_SAMPLE_RATE * 30) floatSamples = FloatBuffer.allocate(AUDIO_SAMPLE_RATE * 30)
        else floatSamples.clear()
        waveform.clear()
        decodedSegments = emptyList()
        segmentStart = 0
        openGroup = null
        shownText = null
        frozenSegments = 0
        shownStream = null
        permanentStream = ""
        otherStream = ""
        liveStream = null
    }

    /** All live text of this recording so far, also what the user already made permanent. */
    @Synchronized
    private fun liveTextSoFar(): String = SwitchSegments.join(
        decodedSegments.map { it.text } + listOfNotNull(openGroup?.segment?.text) +
            (shownStream ?: permanentStream.ifEmpty { otherStream }))

    @Synchronized
    private fun capturedSampleCount(): Int = floatSamples.position()

    @Synchronized
    private fun copyCapturedSamples(from: Int, to: Int): FloatArray {
        val samples = floatSamples.array()
        // After a reset a decode of the old recording may still ask for audio that is gone.
        return if (from in 0..minOf(to, samples.size)) samples.copyOfRange(from, to) else FloatArray(maxOf(0, to - from))
    }

    /**
     * True when live text already holds everything spoken: the audio after the last decoded pause
     * holds no speech. Stop then skips the recorder drain and the final decode.
     */
    @Synchronized
    private fun remainingAudioIsSilent(): Boolean {
        val open = openGroup
        if ((decodedSegments.isEmpty() && open == null) || backend is StreamingSpeechBackend) return false
        val start = open?.end ?: segmentStart
        val end = capturedSampleCount()
        val referenceStart = maxOf(0, start - LIVE_TEXT_ANALYSIS_SAMPLES)
        return PauseChunker.isSilentTail(copyCapturedSamples(referenceStart, start), copyCapturedSamples(start, end))
    }

    @Synchronized
    private fun cancelCapture() {
        stopReason = StopReason.Cancel
    }

    private fun expandSpaceIfAllowed(): Boolean {
        if(canExpandSpace) {
            // Allocate an extra 30 seconds
            val newSampleBuffer = try {
                FloatBuffer.allocate(floatSamples.capacity() + 16000 * 30)
            } catch (_: OutOfMemoryError) {
                // Ends the recording like the duration limit; what was said so far is transcribed.
                return false
            }
            newSampleBuffer.put(floatSamples.array(), 0, floatSamples.capacity() - floatSamples.remaining())
            floatSamples = newSampleBuffer
            return true
        }
        return false
    }


    protected abstract val context: Context
    protected abstract val lifecycleScope: LifecycleCoroutineScope

    protected abstract fun cancelled()
    protected abstract fun finished(result: String): Boolean
    protected abstract fun failed(error: Throwable)
    protected abstract fun languageDetected(result: String)
    /** Returns true when the editor accepted the text. */
    protected abstract fun partialResult(result: String): Boolean
    /** Whether this dictation shows the editing buttons. Called on the main thread. */
    protected open fun dictationEditingChanged(enabled: Boolean) {}

    /** The editing buttons apply to this dictation. Main thread. */
    val isDictationEditingActive: Boolean get() = dictationEditing

    /**
     * Once the host has committed the live text, before it applies an edit: the text shown so far
     * becomes permanent and is not sent again. Call on the main thread. False when live text of
     * this dictation cannot be made permanent (none shown yet or an unsuitable model, no editing).
     */
    fun freezeLiveText(): Boolean = synchronized(this) {
        val shown = shownText
        val stream = shownStream
        if (!dictationEditing && shown == null && stream == null) return false
        if (shown != null) {
            // Text decoded since then is not in the field; its audio is decoded again.
            decodedSegments = shown.segments + shown.notShown
            segmentStart = shown.end
            openGroup = null
            shownText = null
            frozenSegments = shown.segments.size
        }
        if (stream != null) {
            permanentStream = stream
            shownStream = null
            liveStream?.backend?.keepLiveText()
        }
        editedWhileDictating = true
        true
    }

    /** Null while the shared dictionary is off, unavailable or not read yet. */
    internal val wordSuggestions: SharedWords? get() = sharedWords.takeIf { it !== SharedWords.NONE }

    /** After a word was added or removed during this dictation. */
    internal suspend fun reloadSharedWords() {
        if (privateTarget) return
        val generation = recognitionGeneration
        val words = SharedDictionary.forDictation(context)
        if (generation == recognitionGeneration) {
            sharedWords = words
            updateContextPhrases(backend)
        }
    }

    /** Words the calling app expects (RecognizerIntent.EXTRA_BIASING_STRINGS). */
    @Volatile var callerPhrases: List<String> = emptyList()

    /** Names from the text around the cursor, for this dictation only. Never log or report them. */
    @Volatile private var nearbyNames: List<String> = emptyList()

    /** Reads the text around the cursor of the current field, off the main thread; null where the host cannot. Main thread. */
    internal open fun nearbyTextReader(): (() -> NearbyText?)? = null

    /** Gives [target] the names to look out for; none in private fields and model comparison. */
    @Synchronized private fun updateContextPhrases(target: SpeechBackend?) {
        if (target !is ContextBiasing) return
        target.setContextPhrases(if (privateTarget || liveBenchmarkSession != null) emptyList()
            else ContextPhrases.build(callerPhrases, personalVocabulary, sharedWords.words, nearbyNames))
    }

    private fun correctWords(text: String): String =
        PersonalVocabulary.apply(text, personalVocabulary, sharedWords)

    /** Sends the text after the frozen segments as live text. Main thread. */
    private fun deliverLiveText() {
        val (text, sent) = synchronized(this) {
            val open = openGroup
            SwitchSegments.join(decodedSegments.drop(frozenSegments).map { it.text } +
                listOfNotNull(open?.let { SwitchSegments.withoutLastPeriod(it.segment.text) })) to
                ShownText(decodedSegments + listOfNotNull(open?.segment), open?.end ?: segmentStart)
        }
        diagnostics?.partial(text.length)
        // The editor may call freezeLiveText() from here when it finds that the user moved the cursor.
        if (partialResult(correctWords(text))) {
            synchronized(this) { shownText = sent }
        }
    }

    /** Sends the text after the permanent text as live text: [text] and what was spoken before a switch. Main thread. */
    private fun deliverStreamedText(text: String) {
        val (new, earlier) = synchronized(this) {
            SwitchSegments.join(decodedSegments.drop(frozenSegments).map { it.text } +
                SwitchSegments.withoutLastPeriod(StreamedLiveText.after(permanentStream, text))) to
                ShownText(decodedSegments, segmentStart)
        }
        // The editor may call freezeLiveText() from here; it ignores blank text, which replaces nothing.
        if (partialResult(correctWords(new)) && new.isNotBlank()) {
            synchronized(this) {
                shownStream = text
                if (earlier.segments.isNotEmpty()) shownText = earlier
            }
        }
    }
    protected abstract fun decodingStatus(status: RunState)

    protected abstract fun loading()
    protected abstract fun needRecognitionModelDownload(model: RecognitionModel)
    protected abstract fun needWhisperModelDownload(models: List<ModelData>)
    protected abstract fun needPermission()
    protected abstract fun permissionRejected()

    protected abstract fun recordingStarted()
    protected open fun recordingInterrupted() {}
    protected abstract fun updateWaveform(bars: List<Pair<Float, Float>>, state: MagnitudeState)

    protected abstract fun processing()
    protected abstract fun cleaning()

    private var isVADPaused = false
    fun pauseVAD(v: Boolean) {
        isVADPaused = v
    }

    /** Set while the user types on the letter keyboard: silence then does not end the recording. */
    @Volatile private var silenceStopHeld = false
    /** Set when the hold ends, so the silence before it does not count towards stopping. */
    @Volatile private var silenceRestart = false

    /**
     * Holds or releases the automatic stop on silence, for typing during dictation. Speech is
     * still recognized while held. Releasing starts the silence count again from zero.
     */
    fun holdSilenceStop(hold: Boolean) {
        if (!hold && silenceStopHeld) silenceRestart = true
        silenceStopHeld = hold
    }

    private val correctionPause = CorrectionPause()

    /** The user moved the cursor or edited the field; correcting text takes longer than a pause in speech. */
    fun pauseSilenceStopForCorrection() = correctionPause.start(SystemClock.elapsedRealtime())

    fun finishRecognizerIfRecording() {
        if (isRecording) {
            finishRecognizer()
        }
    }

    protected fun finishRecognizer() {
        println("Finish called")
        onFinishRecording()
    }

    fun cancelRecognizer() {
        liveBenchmarkSession?.failure("Reading cancelled")
        println("Cancelling recognition")
        diagnostics?.end(DiagnosticEvent.SESSION_CANCELLED)
        reset()

        cancelled()
    }

    @Synchronized
    private fun stopAndReleaseRecorder(target: AudioRecord? = recorder) {
        val current = target ?: return
        if (recorder !== current) {
            return
        }

        releaseMicrophone(current)

        try {
            if (current.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                current.stop()
            }
        } catch(e: Exception) {
            Log.e("AudioRecognizer", "Recorder stop failed (${DiagnosticFailure.from(e).kind})")
        } finally {
            try {
                current.release()
            } catch(e: Exception) {
                Log.e("AudioRecognizer", "Recorder release failed (${DiagnosticFailure.from(e).kind})")
            } finally {
                if (recorder === current) {
                    recorder = null
                }
            }
        }
    }

    fun reset() {
        createJob?.cancel()
        createJob = null
        nearbyNames = emptyList()
        diagnostics?.end(DiagnosticEvent.SESSION_RESET)
        diagnosticSamplingJob?.cancel()
        isVADPaused = false
        silenceStopHeld = false
        silenceRestart = false
        correctionPause.clear()
        cancelCapture()
        stopAndReleaseRecorder()
        val recorderJobToJoin: Job?
        val modelJobToJoin: Job?
        val loadModelJobToJoin: Job?
        val liveTextJobToCancel: Job?
        val backendToClose: SpeechBackend?
        val parakeetLeaseToRelease: OwnedParakeetLease?
        val backupToClose: AudioHistoryStore.Capture?
        val modelSessionToRelease: AutoCloseable?
        val unsavedTranscript: Pair<String, String>?
        synchronized(this) {
            unsavedTranscript = backupId?.second?.let { it to correctWords(liveTextSoFar()) }?.takeIf { it.second.isNotBlank() }
            modelSessionToRelease = modelSession?.second
            modelSession = null
            recognitionGeneration += 1
            backupToClose = backup?.second
            backup = null
            backupId = null
            recorderJobToJoin = recorderJob
            modelJobToJoin = modelJob
            loadModelJobToJoin = loadModelJob
            liveTextJobToCancel = liveTextJob
            liveTextJob = null
            backendToClose = backend
            parakeetLeaseToRelease = parakeetLease
            recorderJob = null
            modelJob = null
            loadModelJob = null
            backend = null
            backendGeneration = -1L
            parakeetLease = null
            streamingAudio.reset()
            baseSelection = null
            sessionSelection = null
            routingLanguage = null
            switchableRuntimes = null
            modelSessionJob = null
            dictationEditing = false
            // Kept across the capture start, so an edit made while the model loads still counts.
            editedWhileDictating = false
        }
        recorderJobToJoin?.cancel()
        modelJobToJoin?.cancel()
        loadModelJobToJoin?.cancel()
        liveTextJobToCancel?.cancel()
        isRecording = false

        clearCapturedSamples()

        microphoneRouteChanged(MicrophoneRouteState())

        unfocusAudio()

        lifecycleScope.launch(NonCancellable) {
            recorderJobToJoin?.join()
            modelJobToJoin?.join()
            loadModelJobToJoin?.join()
            withContext(Dispatchers.IO) {
                runCatching { backupToClose?.close() }
                unsavedTranscript?.let { (id, text) -> saveLiveTranscript(id, text) }
            }
            try {
                (parakeetLeaseToRelease?.lease ?: backendToClose)?.let { releaseKeepingWarm(it) }
            } finally { modelSessionToRelease?.close() }
        }
    }

    protected fun openPermissionSettings() {
        val packageName = context.packageName
        val myAppSettings = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()
        )
        myAppSettings.addCategory(Intent.CATEGORY_DEFAULT)
        myAppSettings.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        context.startActivity(myAppSettings)

        cancelRecognizer()
    }

    private var focusRequest: AudioFocusRequest? = null
    private fun focusAudio() {
        unfocusAudio()
        try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val request =
                AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .build()
            focusRequest = request
            audioManager.requestAudioFocus(request)
        }catch(e: Exception) {
            Log.e("AudioRecognizer", "Recorder setup failed (${DiagnosticFailure.from(e).kind})")
        }
    }
    private fun unfocusAudio() {
        try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
        }catch(e: Exception) {
            Log.e("AudioRecognizer", "Recorder setup failed (${DiagnosticFailure.from(e).kind})")
        }
    }

    internal open suspend fun loadRuntime(
        context: Context, selection: RecognitionModelSelection, callbacks: RecognitionRuntimeCallbacks
    ): SpeechBackend = modelLifecycle.load(context, selection, callbacks)

    internal suspend fun loadModelInner(
        loadBackend: suspend (Context, RecognitionModelSelection, RecognitionRuntimeCallbacks) -> SpeechBackend =
            ::loadRuntime
    ) {
        val loadGeneration = recognitionGeneration
        val report = diagnostics
        val loadStarted = SystemClock.elapsedRealtime()
        try {
            val selection = liveBenchmarkSession?.selection ?: sessionSelection ?: context.savedRecognitionModelSelection()
            runCatching {
                report?.event(DiagnosticEvent.MODEL_LOAD_STARTED, configuration = DiagnosticConfiguration(
                    runtime = selection.runtimeId,
                    modelVersion = modelLifecycle.readiness(selection)?.installedModel?.version,
                    runtimeVersion = if (selection.runtimeId in setOf("parakeet", "orukeet", "parakeet_ultra", "parakeet_sk", "parakeet_unified", "nemotron", "cohere"))
                        BuildConfig.SHERPA_ONNX_VERSION else null,
                    language = if (selection.runtimeId == "whisper_ggml") forcedLanguage else routingLanguage
                ))
            }
            val loadedBackend = if (liveBenchmarkSession != null) {
                modelLifecycle.acquireRuntime(selection, preserveInstallation = true) {
                    val independent = liveBenchmarkSession!!.model.backend(context, onPartial = { text ->
                        if (text.isNotBlank()) liveBenchmarkSession?.milestone("firstPartial")
                        lifecycleScope.launch(Dispatchers.Main) { partialResult(text) }
                    })
                    independent.loadOrCloseOnFailure { load(context) }
                    independent
                }
            } else loadBackend(
                context,
                selection,
                RecognitionRuntimeCallbacks(
                    onStatusUpdate = { status ->
                        lifecycleScope.launch(Dispatchers.Main) {
                            if (loadGeneration == recognitionGeneration) decodingStatus(status)
                        }
                    },
                    onPartialDecode = {
                        report?.partial(it.length)
                        lifecycleScope.launch {
                            withContext(Dispatchers.Main) {
                                if (loadGeneration == recognitionGeneration) partialResult(it)
                            }
                        }
                    },
                    forceLanguageProvider = { forcedLanguage },
                    personalVocabularyAllowed = { !privateTarget }
                )
            )
            val published = synchronized(this) {
                if (loadGeneration != recognitionGeneration) {
                    false
                } else {
                    backend = loadedBackend
                    backendGeneration = loadGeneration
                    if (loadedBackend is ParakeetEngineLease) {
                        parakeetLease = OwnedParakeetLease(loadGeneration, loadedBackend)
                    }
                    true
                }
            }
            if (!published) {
                releaseKeepingWarm(loadedBackend)
                throw CancellationException("Recognition was reset while the model loaded")
            }
            updateContextPhrases(loadedBackend)
            (loadedBackend as? StreamingSpeechBackend)?.let { startStreaming(it, selection.runtimeId, loadGeneration) }
            if (loadedBackend is ParakeetEngineLease) preloadOtherRoutedModel(loadGeneration)
            report?.event(DiagnosticEvent.MODEL_LOAD_FINISHED,
                mapOf(DiagnosticMetric.DURATION_MS to SystemClock.elapsedRealtime() - loadStarted))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            if (error !is Exception && error !is OutOfMemoryError) throw error
            report?.event(DiagnosticEvent.MODEL_LOAD_FAILED, error = error)
            if (loadGeneration != recognitionGeneration) return
            try {
                closeFailedBackend(loadGeneration)
            } catch (closeError: Exception) {
                error.addSuppressed(closeError)
            }
            withContext(Dispatchers.Main) { failRecognition(error, loadGeneration) }
        }
    }

    private fun loadModel() {
        if (backend == null) {
            loadModelJob = lifecycleScope.launch {
                withContext(Dispatchers.Default) {
                    loadModelInner()
                }
            }
        }
    }

    private var forcedLanguage: String? = null
    /** The dictation language when known ("sk" or "en" from the SK | EN choice, or a forced language). */
    val dictationLanguageTag: String? get() = routingLanguage ?: forcedLanguage
    fun forceLanguage(language: String?) {
        forcedLanguage = language
    }

    // Language routing (SK | EN button). Chooses the model per recording; SPEECH_BACKEND is never written.
    // Written on the main thread; read by the load and decode coroutines.
    @Volatile private var dictationLanguage: DictationLanguage? = null
    /** The saved model choice, read once per dictation in create(). */
    @Volatile private var baseSelection: RecognitionModelSelection? = null
    /** The model used for this dictation: [baseSelection] or the routed one. Null until create() commits it. */
    @Volatile private var sessionSelection: RecognitionModelSelection? = null
    /** ROUTE_BY_LANGUAGE is on and both languages have a model (never during model comparison). */
    @Volatile private var routingAvailable = false
    /** Models the button may use, read together with [routingAvailable]. */
    @Volatile private var installedRoutes: Set<String> = emptySet()
    /** "sk" or "en" for the S1 gate while routing is active. Whisper's forcedLanguage stays separate. */
    @Volatile private var routingLanguage: String? = null
    /** Runtimes the button may switch to in this dictation (installed); null until create() has checked. */
    @Volatile private var switchableRuntimes: Set<String>? = null
    /** Whisper's caption when the saved model is Whisper (it has no catalog entry). */
    private var whisperCaption: String? = null
    private var modelSessionJob: Job? = null

    private fun routedSelection(language: DictationLanguage?): RecognitionModelSelection? {
        val base = baseSelection ?: return null
        val runtime = LanguageRouting.routeRuntime(base.runtimeId, routingAvailable, language, installedRoutes)
        return if (runtime == base.runtimeId) base else RecognitionModelSelection(runtimeId = runtime)
    }

    /** Runtime of this dictation's model; model comparison keeps its own selection. */
    private suspend fun effectiveRuntimeId(): String =
        liveBenchmarkSession?.selection?.runtimeId ?: sessionSelection?.runtimeId ?: context.getSetting(SPEECH_BACKEND)

    private fun modelCaption(model: RecognitionModel?, backendType: SpeechBackendType): String? =
        if (backendType == SpeechBackendType.WhisperGGML) whisperCaption
        else model?.displayName?.let { name ->
            if (backendType == SpeechBackendType.Nemotron && !name.startsWith("Nemotron")) "Nemotron $name" else name
        }

    private suspend fun isInstalled(selection: RecognitionModelSelection): Boolean =
        if (selection.runtimeId.toSpeechBackendType() == SpeechBackendType.WhisperGGML) {
            context.selectedWhisperModelsForCurrentSettings(forcedLanguage).none { context.modelNeedsDownloading(it) }
        } else modelLifecycle.readiness(selection)?.isReady != false

    /** Applies the current SK | EN choice to this dictation's model state. Main thread, no suspension. */
    private fun commitSessionSelection(selection: RecognitionModelSelection) {
        val type = selection.runtimeId.toSpeechBackendType()
        val model = modelLifecycle.readiness(selection)?.model
        sessionSelection = selection
        routingLanguage = LanguageRouting.cleanupLanguage(routingAvailable, dictationLanguage)
        selectedManagedModel = model
        selectedModelName = modelCaption(model, type)
    }

    private fun isStreamingRuntime(backendType: SpeechBackendType) =
        backendType == SpeechBackendType.ParakeetUnified ||
            backendType == SpeechBackendType.Nemotron ||
            backendType == SpeechBackendType.Asr4all ||
            backendType == SpeechBackendType.TinyAsrSlovak ||
            backendType == SpeechBackendType.TinyAsrEnglish

    /** The SK | EN position before the first tap: the language of the selected model. */
    suspend fun defaultLanguageTag(): String =
        if (context.savedRecognitionModelSelection().runtimeId == TinyAsrModels.SLOVAK_RUNTIME) DictationLanguage.Slovak.tag
        else DICTATION_LANGUAGE.default

    /** Whether both languages have a model; the SK | EN button is only offered then. */
    suspend fun languageRoutingPossible(): Boolean =
        LanguageRouting.isAvailable(context.savedRecognitionModelSelection().runtimeId, context.languageRoutes(modelLifecycle))

    /** Whether [language] can be dictated without a download, before [create] has read the settings. */
    suspend fun canDictate(language: DictationLanguage): Boolean {
        val saved = context.savedRecognitionModelSelection()
        val installed = context.languageRoutes(modelLifecycle)
        if (language == DictationLanguage.Slovak) return LanguageRouting.slovakRuntime(saved.runtimeId, installed) != null
        // Routed only to installed models.
        return LanguageRouting.routeRuntime(saved.runtimeId, true, language, installed) != saved.runtimeId || isInstalled(saved)
    }

    protected open fun routedModelChanged(modelName: String?) {}

    protected open fun sharedWordsLoaded() {}

    /** Of the models that stream, only those whose text can be split and continued by another model. */
    private fun switchableWhileRecording(runtimeId: String) =
        runtimeId in StreamedLiveText.EDITABLE_RUNTIMES || !isStreamingRuntime(runtimeId.toSpeechBackendType())

    fun dictationLanguageSwitchableWhileRecording(): Boolean = DictationLanguage.values().all { language ->
        routedSelection(language)?.runtimeId?.let(::switchableWhileRecording) ?: true
    }

    /**
     * Sets the SK | EN choice for this dictation. Call on the main thread.
     * Before recording it only changes which model will load. During recording the old engine is
     * closed and the other model starts loading at once, while the user keeps talking.
     * Returns false when the switch is not possible now (after Stop, or a model is not [switchableWhileRecording]).
     */
    fun setDictationLanguage(language: DictationLanguage?): Boolean {
        val next = routedSelection(language)
        val targets = switchableRuntimes
        if (next != null && targets != null && next.runtimeId !in targets) return false
        val previous = sessionSelection
        if (liveBenchmarkSession != null || previous == null || next == null) {
            // create() has not committed the model yet; it applies the latest language itself.
            dictationLanguage = language
            return true
        }
        val generation = recognitionGeneration
        val loading = synchronized(this) { loadModelJob != null || backendForGeneration(generation) != null }
        if (next == previous) {
            dictationLanguage = language
            routingLanguage = LanguageRouting.cleanupLanguage(routingAvailable, language)
            return true
        }
        if (loading && !(isRecording && switchableWhileRecording(previous.runtimeId) &&
                switchableWhileRecording(next.runtimeId))) return false

        val previousLanguage = routingLanguage
        // Everything spoken before the tap stays with the model that was active then. A streaming model
        // gets no audio from here on; the next one starts with what is captured since (startStreaming).
        val tapSample = synchronized(this) {
            sessionSelection = next
            routingLanguage = LanguageRouting.cleanupLanguage(routingAvailable, language)
            liveStream?.let { if (it.end == null) it.end = capturedSampleCount() }
            streamingAudio.reset(!loading && isStreamingRuntime(next.runtimeId.toSpeechBackendType()))
            capturedSampleCount()
        }
        dictationLanguage = language
        commitSessionSelection(next)
        routedModelChanged(selectedModelName)
        swapModelSession(generation, selectedManagedModel)
        if (loading) reloadRoutedModel(generation, tapSample, previousLanguage)
        return true
    }

    /**
     * With PARAKEET_KEEP_TWO_WARM and the SK | EN button, loads the model of the other language in the
     * background once this dictation's model is ready, so the first switch is instant too.
     */
    private fun preloadOtherRoutedModel(generation: Long) {
        if (!routingAvailable || liveBenchmarkSession != null) return
        val current = sessionSelection?.runtimeId ?: return
        val other = switchableRuntimes?.firstOrNull { it != current } ?: return
        lifecycleScope.launch(Dispatchers.Default) {
            if (generation != recognitionGeneration) return@launch
            if (!modelLifecycle.canPreload(RecognitionModelSelection(runtimeId = other))) return@launch
            try {
                val timeoutMs = context.getSetting(PARAKEET_KEEP_WARM_TIMEOUT_MS)
                // Not cancelled with the dictation: a finished load must still be stored or closed.
                withContext(NonCancellable) { ParakeetEngineManager.preload(context, other, timeoutMs) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                // Optional: a failed preload only means the switch loads the model as before.
                if (error !is Exception && error !is OutOfMemoryError) throw error
                Log.e("AudioRecognizer", "Preloading the other language model failed (${DiagnosticFailure.from(error).kind})")
            }
        }
    }

    /** Keeps model deletion blocked for the model this dictation now uses. */
    private fun swapModelSession(generation: Long, model: RecognitionModel?) {
        val pendingSession = modelSessionJob
        lifecycleScope.launch {
            // Wait until the dictation stored its first session, so the swap cannot be overwritten by it.
            pendingSession?.join()
            val lease = try { modelLifecycle.acquireSession(model) } catch (_: Exception) { return@launch }
            val old = synchronized(this@RecordingSession) {
                val current = modelSession
                if (generation == recognitionGeneration && current?.first == generation) {
                    modelSession = generation to lease
                    current.second
                } else lease // Recording never started or was reset.
            }
            old.close()
        }
    }

    /**
     * Transcribes the audio before the tap ([segmentStart] to a quiet point near [tapSample]) with the
     * model that was active then, so the next model only gets the rest. When there is too little new
     * audio or the decode fails, the open group's text is kept and the audio after it goes to the next model.
     */
    private suspend fun decodeSegmentBeforeSwitch(
        generation: Long,
        oldBackend: SpeechBackend,
        tapSample: Int,
        language: String?
    ) {
        val showText = context.getSetting(LIVE_TEXT_AT_PAUSES)
        while (true) {
            val (start, open) = synchronized(this) { segmentStart to openGroup }
            val from = open?.end ?: start
            var cut = from
            var text: String? = null
            if (tapSample - from >= SwitchSegments.MIN_SEGMENT_SAMPLES) {
                cut = SwitchSegments.quietCut(copyCapturedSamples(from, tapSample), from, tapSample)
                if (cut - start >= SwitchSegments.MIN_SEGMENT_SAMPLES) {
                    text = transcribeOrNull(oldBackend, start, cut)
                        ?.takeIf { it.isNotBlank() || open?.segment?.text.isNullOrBlank() }
                }
            }
            val segment = text?.let {
                DecodedSegment(it, SwitchSegments.cleanupLanguage(listOf(open?.segment?.language), language))
            } ?: open?.segment ?: return
            val end = if (text != null) cut else from
            val stored = withContext(Dispatchers.Main) {
                synchronized(this@RecordingSession) {
                    if (generation != recognitionGeneration) return@withContext true
                    // An edit made the open group permanent meanwhile: decode only the rest.
                    if (segmentStart != start) return@withContext false
                    decodedSegments += segment
                    segmentStart = end
                    openGroup = null
                }
                // Text already in the field must match the new start, or a later edit would repeat it.
                if (showText || shownText != null) deliverLiveText()
                // Delivery may find a moved cursor and freeze less than this: decode the rest here too.
                segmentStart >= end || generation != recognitionGeneration
            }
            if (stored) return
        }
    }

    /**
     * The same for a model that streamed until the tap: its text becomes segments, split where the
     * user made it permanent. When it heard nothing, its audio goes to the next model.
     */
    private suspend fun endStreamBeforeSwitch(generation: Long, ended: LiveStream) {
        val finished = try {
            ended.backend.finishStreaming()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            if (error !is Exception && error !is OutOfMemoryError) throw error
            Log.e("AudioRecognizer", "Ending live text failed (${DiagnosticFailure.from(error).kind})")
            val (start, end) = synchronized(this) { segmentStart to (ended.end ?: capturedSampleCount()) }
            transcribeOrNull(ended.backend, start, end)
        }
        withContext(Dispatchers.Main) {
            synchronized(this@RecordingSession) {
                if (generation != recognitionGeneration) return@withContext
                val stream = StreamedLiveText.Ended(permanentStream, shownStream, finished)
                if (stream.isBlank) return@withContext
                val end = ended.end ?: capturedSampleCount()
                fun segments(text: String) = listOf(DecodedSegment(text, ended.language)).filter { it.text.isNotBlank() }
                val permanent = decodedSegments + segments(stream.permanent)
                // An edit from here on makes only the text in the field permanent, not what came after it.
                shownText = when {
                    stream.shown != null -> ShownText(permanent + segments(stream.shown), end, segments(stream.afterShown))
                    else -> shownText?.let { ShownText(it.segments, end, it.notShown + segments(stream.text)) }
                }
                if (stream.permanent.isNotBlank()) frozenSegments = permanent.size
                decodedSegments = permanent + segments(stream.text)
                segmentStart = end
                shownStream = null
                permanentStream = ""
            }
            deliverLiveText()
        }
    }

    /** Null when the model fails, also for lack of memory; the audio is then decoded another way. */
    private suspend fun transcribeOrNull(speechBackend: SpeechBackend, from: Int, to: Int): String? = try {
        speechBackend.transcribe(copyCapturedSamples(from, to))
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        if (error !is Exception && error !is OutOfMemoryError) throw error
        Log.e("AudioRecognizer", "Decoding part of the recording failed (${DiagnosticFailure.from(error).kind})")
        null
    }

    /** Releases this recording's engine and loads the routed model. Stop waits for this job. */
    private fun reloadRoutedModel(generation: Long, tapSample: Int, previousLanguage: String?) {
        synchronized(this) {
            val previousLoad = loadModelJob
            loadModelJob = lifecycleScope.launch {
                // reset() cancels only the latest job; take the earlier ones in the chain down with it.
                coroutineContext[Job]?.invokeOnCompletion { if (it is CancellationException) previousLoad?.cancel() }
                withContext(Dispatchers.Default) {
                    previousLoad?.join()
                    val (oldBackend, oldLease) = synchronized(this@RecordingSession) {
                        // A failed earlier load cancels the capture; do not load another engine for it.
                        if (generation != recognitionGeneration || stopReason == StopReason.Cancel) return@withContext
                        // Tapped twice while loading: the load for the first tap already took this choice.
                        if (liveStream?.end == null && liveStream?.backend === backend && backend != null) return@withContext
                        val loaded = backend.takeIf { backendGeneration == generation }
                        val lease = parakeetLease?.takeIf { it.generation == generation }
                        if (loaded != null) { backend = null; backendGeneration = -1L }
                        if (lease != null) parakeetLease = null
                        loaded to lease
                    }
                    try {
                        (oldBackend ?: oldLease?.lease)?.let { old ->
                            val stream = synchronized(this@RecordingSession) { liveStream?.takeIf { it.backend === old } }
                            if (stream != null) endStreamBeforeSwitch(generation, stream)
                            else decodeSegmentBeforeSwitch(generation, old, tapSample, previousLanguage)
                        }
                    } finally {
                        // With one engine allowed it is closed before the new load. With two it stays
                        // loaded, so switching back needs no reload.
                        (oldLease?.lease ?: oldBackend)?.let { releaseKeepingWarm(it, forSwitch = true) }
                    }
                    // The decode above takes seconds; a reset meanwhile must not load an engine for the next dictation.
                    if (generation != recognitionGeneration || stopReason == StopReason.Cancel) return@withContext
                    loadModelInner()
                }
            }
        }
    }

    /** Settings and model checks of [create]; cancelled by [reset] so a stopped start never records. */
    private var createJob: Job? = null

    fun create() {
        selectedModelName = null
        loading()

        createJob?.cancel()
        createJob = lifecycleScope.launch {
            val base = liveBenchmarkSession?.selection ?: context.savedRecognitionModelSelection()
            baseSelection = base
            installedRoutes = context.languageRoutes(modelLifecycle)
            routingAvailable = liveBenchmarkSession == null &&
                context.getSetting(ROUTE_BY_LANGUAGE) && LanguageRouting.isAvailable(base.runtimeId, installedRoutes)
            whisperCaption = if (base.runtimeId.toSpeechBackendType() == SpeechBackendType.WhisperGGML) {
                context.selectedWhisperModelsForCurrentSettings(forcedLanguage).joinToString(" / ") {
                    it.name.substringBefore(" (")
                }
            } else null
            switchableRuntimes = if (routingAvailable) {
                DictationLanguage.values().mapNotNull { routedSelection(it) }.distinct()
                    .filter { isInstalled(it) }.map { it.runtimeId }.toSet()
            } else null
            // Editing needs live text that can be made permanent, for every model the SK | EN button may route to.
            val runtimes = if (routingAvailable) DictationLanguage.values().mapNotNull { routedSelection(it)?.runtimeId }
                else listOf(base.runtimeId)
            dictationEditing = dictationEditingHost && liveBenchmarkSession == null &&
                context.getSetting(EDIT_BUTTONS_WHILE_DICTATING) &&
                StreamedLiveText.canEdit(runtimes, context.getSetting(LIVE_TEXT_AT_PAUSES))
            dictationEditingChanged(dictationEditing)
            // The model checks below use the language chosen so far; a tap meanwhile is committed after them.
            val selection = if (liveBenchmarkSession != null) base else routedSelection(dictationLanguage) ?: base
            val backendType = selection.runtimeId.toSpeechBackendType()
            diagnostics?.end(DiagnosticEvent.SESSION_RESET)
            diagnosticSamplingJob?.cancel()
            personalVocabulary = if (liveBenchmarkSession != null || privateTarget) "" else context.getSetting(PERSONAL_DICTIONARY)
            sharedWords = SharedWords.NONE
            nearbyNames = emptyList()
            // Only for models that can use names.
            val readNearbyText = if (liveBenchmarkSession == null && !privateTarget && runtimes.any { it in TinyAsrModels.RUNTIMES } &&
                context.getSetting(NAMES_FROM_NEARBY_TEXT)) nearbyTextReader() else null
            // The other app answers, and recording must not wait for it.
            if (readNearbyText != null) launch {
                val started = SystemClock.elapsedRealtime()
                nearbyNames = withContext(Dispatchers.IO) {
                    val nearbyText = readNearbyText()
                    // After a slow answer the text may already contain what is being dictated.
                    if (nearbyText == null || SystemClock.elapsedRealtime() - started > NearbyText.MAX_READ_MS) return@withContext emptyList()
                    val lists = DictationLanguage.values().mapNotNull { WordLists.get(context, it) }
                    NearbyNames.find(nearbyText) { word, anyAccents -> lists.any { it.hasUncapitalized(word, anyAccents) } }
                }
                updateContextPhrases(backend)
            }
            // Read next to the start: another app answers, and recording must not wait for it.
            if (liveBenchmarkSession == null && !privateTarget) launch {
                sharedWords = SharedDictionary.forDictation(context)
                updateContextPhrases(backend)
                sharedWordsLoaded()
            }
            val readiness = modelLifecycle.readiness(selection)
            selectedManagedModel = readiness?.model
            selectedModelName = modelCaption(readiness?.model, backendType)
            val report = AppDiagnostics.session(readiness?.model?.id ?: backendType.id)
            diagnostics = report
            report?.event(DiagnosticEvent.SESSION_STARTED)
            diagnosticSamplingJob = report?.let { activeReport ->
                lifecycleScope.launch {
                    AppDiagnostics.sample(activeReport.id, activeReport.model)
                    while (!activeReport.terminal) {
                        delay(5_000L)
                        if (!activeReport.terminal) AppDiagnostics.sample(activeReport.id, activeReport.model, detailed = true)
                    }
                }
            }
            if (readiness != null && !readiness.isReady) {
                report?.event(DiagnosticEvent.MODEL_REQUIRED)
                needRecognitionModelDownload(readiness.model)
                return@launch
            }
            streamingAudio.reset(isStreamingRuntime(backendType))
            if (backendType == SpeechBackendType.WhisperGGML) {
                    val requiredModels = liveBenchmarkSession?.model?.whisper?.let { listOf(it) }
                        ?: context.selectedWhisperModelsForCurrentSettings(forcedLanguage)
                    selectedModelName = requiredModels.joinToString(" / ") {
                        it.name.substringBefore(" (")
                    }
                    if (requiredModels.any { context.modelNeedsDownloading(it) }) {
                        report?.event(DiagnosticEvent.MODEL_REQUIRED)
                        needWhisperModelDownload(requiredModels)
                        return@launch
                    }
            }

            // No suspension from here on: commit the model for the latest SK | EN choice.
            if (liveBenchmarkSession != null) {
                sessionSelection = selection
            } else {
                val committed = routedSelection(dictationLanguage)?.takeIf {
                    it == selection || switchableRuntimes?.contains(it.runtimeId) == true
                } ?: selection
                commitSessionSelection(committed)
                if (committed != selection) {
                    streamingAudio.reset(isStreamingRuntime(committed.runtimeId.toSpeechBackendType()))
                    routedModelChanged(selectedModelName)
                }
            }

            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                report?.event(DiagnosticEvent.PERMISSION_REQUIRED)
                needPermission()
            } else {
                startRecordingWithModelSession()
            }
        }
    }

    fun permissionResultGranted() {
        startRecordingWithModelSession()
    }

    fun permissionResultRejected() {
        diagnostics?.event(DiagnosticEvent.PERMISSION_REJECTED)
        permissionRejected()
    }

    private fun readRecorder(activeRecorder: AudioRecord, samples: ShortArray): Int = try {
        activeRecorder.read(samples, 0, AUDIO_READ_SIZE, AudioRecord.READ_BLOCKING)
    } catch (_: RuntimeException) {
        AudioRecord.ERROR_INVALID_OPERATION
    }

    private fun releaseModelSession(generation: Long) {
        synchronized(this) {
            modelSession?.takeIf { it.first == generation }?.let {
                modelSession = null
                it.second.close()
            }
        }
    }

    private fun startRecordingWithModelSession() {
        val generation = recognitionGeneration
        modelSessionJob = lifecycleScope.launch {
            val lease = try { modelLifecycle.acquireSession(selectedManagedModel) } catch (failure: Exception) {
                failRecognition(failure, generation)
                return@launch
            }
            val current = synchronized(this@RecordingSession) {
                if (generation != recognitionGeneration || modelSession != null) false else {
                    modelSession = generation to lease
                    true
                }
            }
            if (!current) { lease.close(); return@launch }
            try { startRecording() } catch (failure: Throwable) {
                if (failure !is Exception || failure is CancellationException) {
                    releaseModelSession(generation)
                    throw failure
                }
                failRecognition(failure, generation)
            }
        }
    }

    /**
     * Null when a reset came while waiting for a busy microphone. The permission is checked before
     * recording starts; if it is taken away since, [startRecording] catches the SecurityException.
     */
    @SuppressLint("MissingPermission")
    private suspend fun openRecorder(generation: Long, report: DiagnosticSession?): AudioRecord? {
        var attempt = 0
        while (true) {
            val opened = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                AUDIO_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                AUDIO_SAMPLE_RATE * 2 * 5
            )
            if (opened.state != AudioRecord.STATE_UNINITIALIZED) return opened
            opened.release()

            println("Failed to initialize AudioRecord, retrying")
            report?.event(DiagnosticEvent.RECORDER_RETRY,
                mapOf(DiagnosticMetric.ATTEMPT to attempt.toLong()))
            if (!RecordingSessionPolicy.shouldRetryRecorderInitialization(attempt)) {
                throw IllegalStateException("AudioRecord could not be initialized")
            }
            attempt++
            delay(RECORDER_RETRY_MS)
            if (generation != recognitionGeneration) return null
        }
    }

    private suspend fun startRecording() {
        val report = diagnostics
        if (BuildConfig.DEBUG) Log.d("WaveformTiming", "recorder_requested t=${SystemClock.elapsedRealtime()}")
        if (isRecording) {
            throw IllegalStateException("Start recording when already recording")
        }

        isVADPaused = false
        stopReason = null
        clearCapturedSamples()
        canExpandSpace = true

        try {
            recorder = openRecorder(recognitionGeneration, report) ?: return

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    recorder!!.setPreferredMicrophoneDirection(MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER)
                }
            } catch(e: Exception) {
                println("Failed to set preferred mic direction")
                Log.e("AudioRecognizer", "Recorder start failed (${DiagnosticFailure.from(e).kind})")
            }

            recorder!!.startRecording()
            report?.event(DiagnosticEvent.RECORDER_STARTED)
            if (BuildConfig.DEBUG) Log.d("WaveformTiming", "recorder_started t=${SystemClock.elapsedRealtime()}")
            val activeRecorder = recorder!!
            val captureGeneration = recognitionGeneration
            val evidence = CaptureEvidence()
            captureEvidence = captureGeneration to evidence

            focusAudio()
            isRecording = true
            observeMicrophone(activeRecorder, captureGeneration)

            (backend as? StreamingSpeechBackend)?.let { startStreaming(it, sessionSelection?.runtimeId, captureGeneration) }

            val canMicBeBlocked = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(SensorPrivacyManager::class.java) as SensorPrivacyManager).supportsSensorToggle(
                    SensorPrivacyManager.Sensors.MICROPHONE
                )
            } else {
                false
            }

            recorderJob = lifecycleScope.launch {
                withContext(Dispatchers.Default) {
                    var shouldUseVad = false
                    var numConsecutiveNonSpeech = 0
                    var vadToClose: VadWebRTC? = null
                    var capture: AudioHistoryStore.Capture? = null
                    try {
                        canExpandSpace = context.getSetting(ENABLE_30S_LIMIT) == false
                        val backendType = effectiveRuntimeId().toSpeechBackendType()
                        shouldUseVad = context.getSetting(IS_VAD_ENABLED) &&
                            (backendType != SpeechBackendType.Parakeet || context.getSetting(PARAKEET_USE_VAD))
                        val endOfSpeechProfile = context.getSetting(END_OF_SPEECH_PROFILE).toEndOfSpeechProfile()
                        liveBenchmarkSession?.configuration(mapOf(
                            "vadEnabled" to shouldUseVad.toString(), "endOfSpeechProfile" to endOfSpeechProfile.toString(),
                            "durationLimit" to if (canExpandSpace) "180 seconds for benchmark" else "30 seconds",
                            "cleanup" to "disabled; ASR4ALL inseparable built-in processing disclosed",
                            "language" to "en", "personalVocabulary" to "disabled"))

                        var hasTalked = false
                        var anyNoiseAtAll = false
                        var isMicBlocked = false

                        val vad = VadWebRTC(
                            sampleRate = SampleRate.SAMPLE_RATE_16K,
                            frameSize = FrameSize.FRAME_SIZE_480,
                            mode = if (backendType == SpeechBackendType.Parakeet) Mode.AGGRESSIVE else Mode.VERY_AGGRESSIVE,
                            speechDurationMs = 150,
                            silenceDurationMs = 300
                        ).also { vadToClose = it }

                        val vadSampleBuffer = ShortBuffer.allocate(480)
                        var numConsecutiveSpeech = 0

                        val samples = ShortArray(AUDIO_READ_SIZE)
                        var firstRead = true
                        var firstUpdate = true

                        capture = try {
                            val store = context.audioHistory()
                            // Read before begin(): a cancelled read after it would leave the new recording open.
                            val retentionHours = context.getSetting(AUDIO_HISTORY_RETENTION_HOURS)
                            val created = if (liveBenchmarkSession == null && !privateTarget &&
                                context.getSetting(AUDIO_HISTORY_ENABLED)) store.begin() else null
                            try {
                                store.purge(retentionHours)
                            } catch (error: Exception) {
                                report?.event(DiagnosticEvent.HISTORY_OPERATION_FAILED,
                                    mapOf(DiagnosticMetric.OPERATION to 14L), error = error)
                            }
                            created
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            backupFailed(10L, error)
                            null
                        }

                        synchronized(this@RecordingSession) {
                            if (captureGeneration == recognitionGeneration) {
                                backup = capture?.let { captureGeneration to it }
                                backupId = capture?.let { captureGeneration to it.id }
                            }
                        }
                        while(stopReason == null && activeRecorder.recordingState == AudioRecord.RECORDSTATE_RECORDING){
                            yield()
                            val nRead = readRecorder(activeRecorder, samples)

                            if(nRead <= 0) {
                                if (nRead == 0) evidence.zeroReads++ else evidence.failedReads++
                                if (RecordingSessionPolicy.shouldReportRecorderReadFailure(nRead,
                                    stopReason != null || captureGeneration != recognitionGeneration || report?.terminal == true)) {
                                    report?.event(DiagnosticEvent.RECORDER_READ_FAILED,
                                        mapOf(DiagnosticMetric.ERROR_CODE to nRead.toLong()))
                                }
                                break
                            }
                            if (firstRead) {
                                firstRead = false
                                report?.event(DiagnosticEvent.FIRST_AUDIO)
                                if (BuildConfig.DEBUG) Log.d("WaveformTiming", "first_samples t=${SystemClock.elapsedRealtime()}")
                            }
                            yield()

                            // Persist before VAD or streaming recognition can fail.
                            val appendResult = appendSamples(samples, nRead, captureGeneration)
                            if (appendResult == AppendResult.SessionEnded) break
                            if (appendResult == AppendResult.DurationLimit) {
                                withContext(Dispatchers.Main) {
                                    if (isRecording && captureGeneration == recognitionGeneration) finishRecognizer()
                                }
                                break
                            }

                            // Run VAD
                            if(shouldUseVad && !isVADPaused) {
                                var remainingSamples = nRead
                                var offset = 0
                                while(remainingSamples > 0) {
                                    if(!vadSampleBuffer.hasRemaining()) {
                                        val isSpeech = vad.isSpeech(vadSampleBuffer.array())
                                        evidence.vadFrames++
                                        if (isSpeech) evidence.speechFrames++
                                        if (isSpeech) liveBenchmarkSession?.speech()
                                        vadSampleBuffer.clear()
                                        vadSampleBuffer.rewind()

                                        if(!isSpeech) {
                                            numConsecutiveNonSpeech++
                                            numConsecutiveSpeech = 0
                                        } else {
                                            numConsecutiveNonSpeech = 0
                                            numConsecutiveSpeech++
                                        }
                                    }

                                    val samplesToRead = min(min(remainingSamples, 480), vadSampleBuffer.remaining())
                                    for(i in 0 until samplesToRead) {
                                        vadSampleBuffer.put(samples[offset])
                                        offset += 1
                                        remainingSamples -= 1
                                    }
                                }
                            } else {
                                numConsecutiveNonSpeech = 0
                            }

                            if(stopReason != null) break

                            // Don't set hasTalked if the start sound may still be playing, otherwise on some
                            // devices the rms just explodes and `hasTalked` is always true
                            val startSoundPassed = (floatSamples.position() > AUDIO_SAMPLE_RATE*0.6)
                            if(!startSoundPassed){
                                numConsecutiveSpeech = 0
                                numConsecutiveNonSpeech = 0
                            }

                            val rms = sqrt(samples.sumOf { ((it.toFloat() / Short.MAX_VALUE.toFloat()).pow(2)).toDouble() } / samples.size).toFloat()

                            if(startSoundPassed && ((rms > 0.01) || (numConsecutiveSpeech > 8))) hasTalked = true

                            if(rms > 0.0001){
                                anyNoiseAtAll = true
                                isMicBlocked = false
                            }

                            // Check if mic is blocked
                            if(!anyNoiseAtAll && canMicBeBlocked && (floatSamples.position() > 2*AUDIO_SAMPLE_RATE)){
                                isMicBlocked = true
                            }

                            if (silenceStopHeld || silenceRestart) {
                                silenceRestart = false
                                numConsecutiveNonSpeech = 0
                            }

                            val correcting = correctionPause.holds(
                                SystemClock.elapsedRealtime(), numConsecutiveNonSpeech, numConsecutiveSpeech)

                            // End if VAD hasn't detected speech in a while
                            if(shouldUseVad && hasTalked && !correcting && (numConsecutiveNonSpeech > endOfSpeechProfile.silenceFrames)) {
                                stopReason = StopReason.Vad
                                withContext(Dispatchers.Main){
                                    if(isRecording) {
                                        finishRecognizer()
                                    }
                                }
                                break
                            }

                            val state = if (!canExpandSpace && floatSamples.remaining() < (AUDIO_SAMPLE_RATE * 5)) {
                                MagnitudeState.ENDING_SOON_30S
                            } else if(hasTalked && shouldUseVad && !correcting && (numConsecutiveNonSpeech > 33)) {
                                MagnitudeState.ENDING_SOON_VAD
                            } else if(hasTalked) {
                                MagnitudeState.TALKING
                            } else if(isMicBlocked) {
                                MagnitudeState.MIC_MAY_BE_BLOCKED
                            } else {
                                MagnitudeState.NOT_TALKED_YET
                            }

                            yield()
                            withContext(Dispatchers.Main) {
                                yield()
                                if(isRecording && captureGeneration == recognitionGeneration) {
                                    if (firstUpdate) {
                                        firstUpdate = false
                                        if (BuildConfig.DEBUG) Log.d("WaveformTiming", "first_update t=${SystemClock.elapsedRealtime()}")
                                    }
                                    updateWaveform(synchronized(this@RecordingSession) { waveform.snapshot() }, state)
                                }
                            }
                        }

                        finishAfterCaptureFailure(captureGeneration)
                        val reason = stopReason
                        if(reason != null && reason != StopReason.Cancel && reason != StopReason.CaptureFailed &&
                            activeRecorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            // Live text already shows every word: the drain would only add silence.
                            if (reason != StopReason.Manual || !remainingAudioIsSilent()) {
                                drainRecorderTail(activeRecorder, reason, samples, captureGeneration)
                            }
                            appendFinalSilence(captureGeneration)
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        // What was said so far is still transcribed.
                        report?.event(DiagnosticEvent.RECORDER_FAILED, error = error)
                        finishAfterCaptureFailure(captureGeneration)
                    } finally {
                        runCatching { vadToClose?.close() }
                        runCatching {
                        report?.event(DiagnosticEvent.CAPTURE_SUMMARY, mapOf(
                            DiagnosticMetric.CAPTURED_SAMPLES to evidence.samples,
                            DiagnosticMetric.VAD_FRAMES to evidence.vadFrames,
                            DiagnosticMetric.VAD_SPEECH_FRAMES to evidence.speechFrames,
                            DiagnosticMetric.DRAIN_SAMPLES to evidence.drainSamples,
                            DiagnosticMetric.ZERO_READS to evidence.zeroReads,
                            DiagnosticMetric.READ_FAILURES to evidence.failedReads,
                            DiagnosticMetric.STOPPING_SILENCE_FRAMES to numConsecutiveNonSpeech.toLong(),
                            DiagnosticMetric.STOP_REASON to (stopReason?.ordinal ?: -1).toLong()) +
                            listOfNotNull(evidence.drainRequestedMs?.let { DiagnosticMetric.DRAIN_REQUESTED_MS to it }).toMap(),
                            configuration = DiagnosticConfiguration(vadEnabled = shouldUseVad, durationLimitEnabled = !canExpandSpace))
                        }
                        try {
                            // A session that goes on to decoding closes (and syncs) the file after
                            // delivery, so the sync does not delay the text.
                            if (stopReason == null || stopReason == StopReason.Cancel ||
                                captureGeneration != recognitionGeneration) capture?.close()
                        } catch (error: Exception) {
                            runCatching { capture?.close() }
                            backupFailed(12L, error)
                        }
                        stopAndReleaseRecorder(activeRecorder)
                    }
                }
            }

            // We can only load model now, because the model loading may fail and need to cancel
            // everything we just did.
            // TODO: We could check if the model exists before doing all this work
            loadModel()
            startLiveTextAtPauses(captureGeneration)

            liveBenchmarkSession?.milestone("recordingStarted")
            recordingStarted()
        } catch(e: SecurityException){
            report?.event(DiagnosticEvent.RECORDER_FAILED, error = e)
            releaseModelSession(recognitionGeneration)
            stopAndReleaseRecorder()
            // It's possible we may have lost permission, so let's just ask for permission again
            needPermission()
        } catch(e: Exception) {
            report?.event(DiagnosticEvent.RECORDER_FAILED, error = e)
            stopAndReleaseRecorder()
            throw e
        }
    }

    /** Capture ended without Stop, the silence limit or the duration limit. */
    private suspend fun finishAfterCaptureFailure(captureGeneration: Long) = withContext(Dispatchers.Main) {
        if (stopReason == null && captureGeneration == recognitionGeneration && isRecording) {
            stopReason = StopReason.CaptureFailed
            recordingInterrupted()
            finishRecognizer()
        }
    }

    @Synchronized
    private fun appendSamples(samples: ShortArray, nRead: Int, captureGeneration: Long): AppendResult {
        if (!RecordingSessionPolicy.shouldAcceptSamples(stopReason, captureGeneration, recognitionGeneration)) {
            return AppendResult.SessionEnded
        }

        backup?.takeIf { it.first == captureGeneration }?.second?.let { capture ->
            try {
                capture.append(samples, nRead)
            } catch (error: Exception) {
                backup = null
                runCatching { capture.close() }
                backupFailed(11L, error)
            }
        }

        if(floatSamples.remaining() < nRead && !expandSpaceIfAllowed()) {
            stopReason = StopReason.DurationLimit
            return AppendResult.DurationLimit
        }
        if (liveBenchmarkSession != null && floatSamples.position() + nRead > 16000 * 180) {
            stopReason = StopReason.DurationLimit
            return AppendResult.DurationLimit
        }

        val streamingChunk = if (streamingAudio.isEnabled()) FloatArray(nRead) else null
        val evidence = captureEvidence?.takeIf { it.first == captureGeneration }?.second
        evidence?.let { it.samples += nRead }
        for(i in 0 until nRead) {
            // PCM16 is asymmetric: -32768 must remain within the recognizers' [-1, 1] range.
            val sample = samples[i].toFloat() / 32768f
            floatSamples.put(sample)
            streamingChunk?.set(i, sample)
            if (BuildConfig.DEBUG && evidence != null) {
                evidence.sumSquares += sample * sample
                evidence.peak = maxOf(evidence.peak, kotlin.math.abs(sample))
            }
        }
        streamingChunk?.let(streamingAudio::acceptAudio)
        waveform.append(samples, nRead)

        return AppendResult.Accepted
    }

    /**
     * Live text at pauses (issue #52, idea 2): while recording with an offline Parakeet model, decodes
     * the open group again at each pause and shows the text so far. After Stop only the open group is
     * left to decode.
     */
    private fun startLiveTextAtPauses(generation: Long) {
        if (liveBenchmarkSession != null) return
        val job = lifecycleScope.launch(Dispatchers.Default) {
            if (!context.getSetting(LIVE_TEXT_AT_PAUSES)) return@launch
            // After a failed decode, wait for more audio each time instead of trying again at every poll.
            var failedGroup: Pair<SpeechBackend, Int>? = null
            var retryAt = 0
            var retryAfter = PauseChunker.MIN_CHUNK_SAMPLES
            while (generation == recognitionGeneration && stopReason == null && isActive) {
                delay(LIVE_TEXT_POLL_MS)
                if (sessionSelection?.runtimeId !in PauseChunker.OFFLINE_PARAKEET_RUNTIMES) continue
                // Read before the backend: a tap in between then tags the piece with the old language.
                val language = routingLanguage
                // Null while the model loads or an SK | EN switch reloads it.
                // Right after a switch it can still be the streaming model, which one thread at a time may use.
                val groupBackend = backendForGeneration(generation)?.takeIf { it !is StreamingSpeechBackend } ?: continue
                val (start, open, end) = synchronized(this@RecordingSession) {
                    Triple(segmentStart, openGroup, capturedSampleCount())
                }
                if (failedGroup == groupBackend to start && end < retryAt) continue
                val searchStart = open?.end ?: start
                if (end - searchStart < PauseChunker.MIN_CHUNK_SAMPLES) continue
                // Only the newest audio is searched for a pause, so a long quiet stretch with no cut
                // does not make each poll copy and scan the whole recording.
                val windowStart = maxOf(searchStart, end - LIVE_TEXT_ANALYSIS_SAMPLES)
                val cut = PauseChunker.findCut(copyCapturedSamples(windowStart, end), windowStart, end) ?: continue
                // Stop may have come during the search; do not start a new decode it would wait for.
                if (!isActive || stopReason != null || generation != recognitionGeneration) break
                // Not cancelled by Stop: the decoded text is kept and Stop waits for it.
                val decoded = withContext(NonCancellable) {
                    decodeOpenGroup(generation, groupBackend, language, start, open, cut)
                }
                if (!decoded) {
                    retryAfter = if (failedGroup == groupBackend to start) retryAfter * 2 else PauseChunker.MIN_CHUNK_SAMPLES
                    failedGroup = groupBackend to start
                    retryAt = end + retryAfter
                } else failedGroup = null
            }
        }
        synchronized(this) {
            if (generation == recognitionGeneration) liveTextJob = job else job.cancel()
        }
    }

    /**
     * Decodes the audio from [start] until [cut] as one group and shows it in place of [open]. A full
     * group is closed first at its longest pause, and the audio after that starts the next one.
     * False when the model fails: the audio stays for the next pause or the final decode.
     */
    private suspend fun decodeOpenGroup(
        generation: Long, groupBackend: SpeechBackend, language: String?, start: Int, open: OpenGroup?, cut: Int
    ): Boolean {
        val group = decodeLiveTextGroup(start, open?.end ?: start, open?.segment?.text.orEmpty(), open?.cuts.orEmpty(), cut,
            pauseFrames = { pause ->
                val from = maxOf(0, pause - PauseChunker.MAX_CHUNK_SAMPLES)
                PauseChunker.pauseFrames(copyCapturedSamples(from, minOf(capturedSampleCount(), pause + 5 * AUDIO_SAMPLE_RATE)),
                    pause - from)
            },
            // The final decode covers this audio, so Stop need not wait for a second one here.
            transcribe = { from, to -> if (stopReason != null) null else transcribeOrNull(groupBackend, from, to) }
        ) ?: return false
        withContext(Dispatchers.Main) {
            synchronized(this@RecordingSession) {
                // An edit moved the start, or an SK | EN switch took the engine and decodes from the start itself.
                if (generation != recognitionGeneration || segmentStart != start ||
                    backendForGeneration(generation) !== groupBackend) return@withContext
                val groupLanguage = SwitchSegments.cleanupLanguage(listOf(open?.segment?.language), language)
                group.closedText?.let { decodedSegments += DecodedSegment(it, groupLanguage) }
                segmentStart = group.start
                openGroup = OpenGroup(DecodedSegment(group.text, groupLanguage), cut, group.cuts)
            }
            deliverLiveText()
        }
        return true
    }

    @Synchronized
    private fun startStreaming(backend: StreamingSpeechBackend, runtimeId: String?, streamGeneration: Long) {
        if (streamGeneration != recognitionGeneration || liveStream?.backend === backend) return
        // SK | EN was tapped while this model loaded: the next load takes over from here.
        if (sessionSelection?.let { it.runtimeId != runtimeId } == true) return
        val report = diagnostics
        val editable = runtimeId in StreamedLiveText.EDITABLE_RUNTIMES
        if (!streamingAudio.isEnabled()) {
            // After a switch: this model starts behind the text so far. An edit must not go back before it.
            if (shownText?.end != segmentStart) shownText = null
            streamingAudio.reset(enabled = true)
            val captured = copyCapturedSamples(segmentStart, capturedSampleCount())
            if (captured.isNotEmpty()) streamingAudio.acceptAudio(captured)
        }
        liveStream = LiveStream(backend, routingLanguage)
        streamingAudio.start(
            backend = backend,
            onPartial = { result ->
                report?.partial(result.length)
                lifecycleScope.launch {
                    withContext(Dispatchers.Main) {
                        // Not after a switch took this model: its text is then already a segment.
                        if (backendForGeneration(streamGeneration) === backend) {
                            if (result.isNotBlank()) liveBenchmarkSession?.milestone("firstPartial")
                            if (editable) deliverStreamedText(result) else {
                                synchronized(this@RecordingSession) { otherStream = result }
                                partialResult(correctWords(result))
                            }
                        }
                    }
                }
            },
            onCatchingUp = { catchingUp ->
                report?.event(DiagnosticEvent.CATCHING_UP,
                    mapOf(DiagnosticMetric.CATCHING_UP to if (catchingUp) 1L else 0L), detailed = true)
                lifecycleScope.launch(Dispatchers.Main) {
                    if (streamGeneration == recognitionGeneration) {
                        decodingStatus(if (catchingUp) RunState.CatchingUp else RunState.Streaming)
                    }
                }
            }
        )
    }

    private suspend fun drainRecorderTail(
        recorder: AudioRecord,
        reason: StopReason,
        scratch: ShortArray,
        captureGeneration: Long
    ) {
        val drainMs = RecordingSessionPolicy.tailDrainMs(
            reason,
            effectiveRuntimeId().toSpeechBackendType(),
            context.getSetting(MANUAL_STOP_DRAIN_MS)
        )
        captureEvidence?.takeIf { it.first == captureGeneration }?.second?.drainRequestedMs = drainMs

        val deadline = System.currentTimeMillis() + drainMs
        while(drainMs > 0L && System.currentTimeMillis() < deadline && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            yield()
            val nRead = recorder.read(scratch, 0, scratch.size, AudioRecord.READ_NON_BLOCKING)
            if(nRead > 0) {
                if(appendSamples(scratch, nRead, captureGeneration) != AppendResult.Accepted) {
                    return
                }
                captureEvidence?.takeIf { it.first == captureGeneration }?.second?.let { it.drainSamples += nRead }
            } else {
                delay(10L)
            }
        }
    }

    @Synchronized
    private fun appendFinalSilence(captureGeneration: Long) {
        if (!RecordingSessionPolicy.shouldAcceptSamples(stopReason, captureGeneration, recognitionGeneration)) return

        val silenceSamples = (AUDIO_SAMPLE_RATE * FINAL_SILENCE_PAD_MS) / 1000
        if(floatSamples.remaining() < silenceSamples && !expandSpaceIfAllowed()) {
            return
        }

        repeat(silenceSamples) {
            floatSamples.put(0.0f)
        }
        streamingAudio.acceptAudio(FloatArray(silenceSamples))
    }

    private suspend fun runModel() {
        val runGeneration = recognitionGeneration
        val report = diagnostics
        val runLoadModelJob = synchronized(this) {
            if (runGeneration == recognitionGeneration) loadModelJob else null
        }
        try {
            runModelInner(runGeneration, runLoadModelJob)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            if (error !is Exception && error !is OutOfMemoryError) throw error
            if (runGeneration != recognitionGeneration) {
                return
            }
            Log.e("AudioRecognizer", "Speech recognition failed (${DiagnosticFailure.from(error).kind})")
            report?.end(DiagnosticEvent.SESSION_FAILED, error)
            try {
                closeFailedBackend(runGeneration)
            } catch (closeError: Exception) {
                error.addSuppressed(closeError)
            }
            withContext(Dispatchers.Main) {
                failRecognition(error, runGeneration)
            }
        } finally {
            withContext(NonCancellable) {
                // The text may already be delivered; a failure here has nothing left to report.
                runCatching { releaseParakeetLease(runGeneration) }
                val capture = synchronized(this@RecordingSession) {
                    backup?.takeIf { it.first == runGeneration }?.second
                }
                withContext(Dispatchers.IO) { runCatching { capture?.close() } }
                releaseModelSession(runGeneration)
            }
        }
    }

    private suspend fun runModelInner(runGeneration: Long, runLoadModelJob: Job?) {
        val report = diagnostics
        val savedAudioId = synchronized(this) { backupId?.takeIf { it.first == runGeneration }?.second }
        // Stop ends the live-text loop at once; a piece already being decoded is finished and kept,
        // so the final decode starts after it.
        synchronized(this) { liveTextJob.takeIf { runGeneration == recognitionGeneration } }?.cancelAndJoin()
        if(runLoadModelJob != null && runLoadModelJob.isActive) {
            println("Model was not finished loading...")
            runLoadModelJob.join()
        }
        if (runGeneration != recognitionGeneration || stopReason == StopReason.Cancel) {
            throw CancellationException("Recognition ended before the model became ready")
        }

        val runBackend = backendForGeneration(runGeneration)
            ?: throw IllegalStateException("Model did not load for this recognition")

        val finalStopReason = stopReason
        val backendType = effectiveRuntimeId().toSpeechBackendType()
        // Whisper keeps its forced language first; for other models the SK | EN choice wins over the old picker.
        // Parts spoken before an SK | EN switch were already transcribed by the model active then.
        val earlierSegments = synchronized(this) { decodedSegments + listOfNotNull(openGroup?.segment) }
        val routedLanguage = if (earlierSegments.isEmpty()) routingLanguage
            else SwitchSegments.cleanupLanguage(earlierSegments.map { it.language }, routingLanguage)
        val cleanupLanguage = if (backendType == SpeechBackendType.WhisperGGML) forcedLanguage ?: routedLanguage
            else routedLanguage ?: forcedLanguage
        val sampleCount = capturedSampleCount()
        // Only when one model decoded everything so far (no SK | EN switch) and no edit can make text permanent.
        val wholeRecording = earlierSegments.isNotEmpty() && runBackend !is StreamingSpeechBackend &&
            !dictationEditing && liveBenchmarkSession == null &&
            earlierSegments.all { it.language == routingLanguage } &&
            context.getSetting(RETRANSCRIBE_WHOLE_RECORDING)
        var streamedText: String? = null
        val finalizeRecording: suspend () -> String = if (earlierSegments.isEmpty() || runBackend is StreamingSpeechBackend) {
            val finalize = runBackend.prepareRecordingFinalization(floatSamples)
            suspend {
                val last = finalize()
                if (runBackend is StreamingSpeechBackend) streamedText = last
                SwitchSegments.join(earlierSegments.map { it.text } + last)
            }
        } else {
            suspend { decodeAfterLiveText(runGeneration, runBackend, sampleCount, wholeRecording) }
        }
        if (BuildConfig.DEBUG) {
            val evidence = captureEvidence?.takeIf { it.first == runGeneration }?.second
            val rms = sqrt((evidence?.sumSquares ?: 0.0) / maxOf(sampleCount, 1))
            Log.d(
                "AudioRecognizer",
                "capture samples=$sampleCount durationSec=${"%.2f".format(sampleCount.toFloat() / AUDIO_SAMPLE_RATE)} rms=${"%.5f".format(rms)} peak=${"%.5f".format(evidence?.peak ?: 0f)} stopReason=$finalStopReason backend=$backendType"
            )
        }

        yield()
        var validEmpty = false
        var transcriptCapture: S1MiniTranscriptCapture? = null
        var rawText = ""
        val text = run {
            val recognitionStarted = SystemClock.elapsedRealtime()
            report?.event(DiagnosticEvent.RECOGNITION_STARTED,
                mapOf(DiagnosticMetric.AUDIO_MS to sampleCount.toLong() * 1000 / AUDIO_SAMPLE_RATE))
            rawText = finalizeRecording()
            liveBenchmarkSession?.raw(rawText)
            if (liveBenchmarkSession != null) return@run rawText
            report?.event(DiagnosticEvent.RECOGNITION_FINISHED, mapOf(
                DiagnosticMetric.DURATION_MS to SystemClock.elapsedRealtime() - recognitionStarted,
                DiagnosticMetric.CHARACTERS to rawText.length.toLong()),
                configuration = DiagnosticConfiguration(language = runBackend.detectedLanguage))
            saveBackupTranscript(savedAudioId, rawText)
            // Cleanup would rewrite the whole utterance, but text before an edit is already final.
            // Delivery below drops the frozen segments.
            if (dictationEditing || editedWhileDictating) return@run correctWords(rawText)
            val finalized = try {
                TranscriptFinalizer.clean(context, rawText, backendType,
                    runBackend.detectedLanguage, cleanupLanguage, personalVocabulary, report,
                    sharedWords = sharedWords,
                    onCleaning = { withContext(Dispatchers.Main) { cleaning() } })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (error !is Exception && error !is OutOfMemoryError) throw error
                // Text without cleanup is better than none.
                report?.event(DiagnosticEvent.CLEANUP_FINISHED, mapOf(DiagnosticMetric.APPLIED to 0L), error = error)
                FinalTranscript(correctWords(rawText), validEmpty = false)
            }
            validEmpty = finalized.validEmpty
            // Transcript-inclusive capture is history too; a private field keeps none.
            transcriptCapture = finalized.capture.takeIf { !privateTarget }
            finalized.text
        }

        if (runGeneration != recognitionGeneration) {
            throw CancellationException("Recognition was reset while decoding")
        }

        if (releaseKeepingWarm(runBackend)) synchronized(this) {
            if (parakeetLease?.generation == runGeneration) parakeetLease = null
        }
        clearBackend(runGeneration, runBackend)

        var delivery = S1MiniTranscriptDelivery.Canceled
        try {
            withContext(Dispatchers.Main) {
                if (runGeneration != recognitionGeneration) return@withContext
                runBackend.detectedLanguage?.let(::languageDetected)
                // Read now: the user may still edit during cleanup, which makes more text permanent.
                val (deliverText, edited) = synchronized(this@RecordingSession) {
                    when {
                        !editedWhileDictating || (decodedSegments.isEmpty() && permanentStream.isEmpty()) -> text
                        else -> correctWords(SwitchSegments.join(decodedSegments.drop(frozenSegments).map { it.text } +
                            listOfNotNull(streamedText?.let { StreamedLiveText.after(permanentStream, it) })))
                    } to editedWhileDictating
                }
                // After an edit, an empty rest just ends the dictation.
                if (deliverText.isBlank() && !validEmpty && !edited) {
                    delivery = S1MiniTranscriptDelivery.Prepared
                    report?.event(DiagnosticEvent.NO_SPEECH)
                    failRecognition(NoSpeechRecognizedException(), runGeneration)
                } else {
                    report?.event(DiagnosticEvent.RESULT_READY,
                        mapOf(DiagnosticMetric.CHARACTERS to deliverText.length.toLong()))
                    delivery = S1MiniTranscriptDelivery.Rejected
                    delivery = if (finished(deliverText)) S1MiniTranscriptDelivery.Accepted else S1MiniTranscriptDelivery.Rejected
                }
            }
        } finally {
            // A successful IME commit may synchronously reset/cancel this coroutine.
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) {
                    if (text != rawText) saveBackupTranscript(savedAudioId, text)
                    val captureToSave = transcriptCapture
                    if (delivery != S1MiniTranscriptDelivery.Canceled && captureToSave != null) runCatching {
                        if (context.getSetting(S1_MINI_TRANSCRIPT_DIAGNOSTICS)) {
                            S1MiniDiagnostics.recordTranscript(context, captureToSave.withDelivery(delivery))
                        }
                    }
                }
            }
        }
    }

    /**
     * After Stop with live text: decodes what is not final yet and returns the whole text. The result
     * is stored and shown like live text, so an edit before delivery can still make it permanent.
     */
    private suspend fun decodeAfterLiveText(
        generation: Long, finalBackend: SpeechBackend, sampleCount: Int, wholeRecording: Boolean
    ): String {
        while (true) {
            val (start, open, frozen) = synchronized(this) { Triple(segmentStart, openGroup, frozenSegments) }
            // Blank whole-recording text would drop the text so far.
            val whole = if (wholeRecording && frozen == 0) {
                transcribeOrNull(finalBackend, 0, sampleCount)?.takeIf { it.isNotBlank() }
            } else null
            val text = whole ?: decodeOpenAudio(finalBackend, start, open, sampleCount)
            val stored = withContext(Dispatchers.Main) {
                synchronized(this@RecordingSession) {
                    if (generation != recognitionGeneration) throw CancellationException("Recognition was reset while decoding")
                    // An edit made earlier text permanent meanwhile: decode only the audio after it.
                    if (segmentStart != start || (whole != null && frozenSegments > 0)) return@withContext false
                    decodedSegments = (if (whole != null) emptyList() else decodedSegments) + DecodedSegment(text, routingLanguage)
                    segmentStart = sampleCount
                    openGroup = null
                }
                val shown = shownText
                if (shown != null) {
                    deliverLiveText()
                    // Not accepted: an edit must not go back to the older text and lose this one.
                    if (shownText === shown) shownText = null
                }
                segmentStart == sampleCount
            }
            if (stored) return synchronized(this) { SwitchSegments.join(decodedSegments.map { it.text }) }
        }
    }

    private suspend fun decodeOpenAudio(
        finalBackend: SpeechBackend, start: Int, open: OpenGroup?, sampleCount: Int
    ): String {
        // Everything spoken is already live text: deliver it without decoding silence.
        if (start == sampleCount || remainingAudioIsSilent()) return open?.segment?.text.orEmpty()
        if (open == null) return finalBackend.transcribe(copyCapturedSamples(start, sampleCount))
        return transcribeOrNull(finalBackend, start, sampleCount)?.takeIf { it.isNotBlank() }
            ?: SwitchSegments.join(listOf(open.segment.text,
                finalBackend.transcribe(copyCapturedSamples(open.end, sampleCount))))
    }

    /**
     * Releases a working engine as the "keep in memory" settings say. False when that failed: an error
     * here must not cost the user finished text.
     */
    private suspend fun releaseKeepingWarm(released: SpeechBackend, forSwitch: Boolean = false): Boolean =
        withContext(NonCancellable) {
            try {
                val (keepWarm, timeoutMs) = try {
                    (context.getSetting(PARAKEET_KEEP_WARM) &&
                        (!forSwitch || context.getSetting(PARAKEET_KEEP_TWO_WARM))) to
                        context.getSetting(PARAKEET_KEEP_WARM_TIMEOUT_MS)
                } catch (_: Exception) {
                    false to 0L
                }
                modelLifecycle.release(released, keepWarm, timeoutMs)
                true
            } catch (error: Exception) {
                Log.e("AudioRecognizer", "Releasing the model failed (${DiagnosticFailure.from(error).kind})")
                false
            }
        }

    private suspend fun closeFailedBackend(generation: Long) {
        val backendToClose = backendForGeneration(generation)
        if (!releaseParakeetLease(generation)) {
            backendToClose?.let { modelLifecycle.release(it) }
        }
        clearBackend(generation, backendToClose)
    }

    private suspend fun releaseParakeetLease(generation: Long): Boolean {
        val ownedLease = synchronized(this) {
            parakeetLease?.takeIf { it.generation == generation }?.also {
                parakeetLease = null
            }
        } ?: return false
        modelLifecycle.release(ownedLease.lease)
        return true
    }

    private fun backendForGeneration(generation: Long): SpeechBackend? = synchronized(this) {
        backend.takeIf { backendGeneration == generation }
    }

    private fun clearBackend(generation: Long, expectedBackend: SpeechBackend?) {
        synchronized(this) {
            if (backendGeneration == generation && backend === expectedBackend) {
                backend = null
                backendGeneration = -1L
            }
        }
    }

    private fun onFinishRecording() {
        if(!isRecording) {
            throw IllegalStateException("Should not call onFinishRecording when not recording")
        }

        isRecording = false

        unfocusAudio()
        if(stopReason == null) {
            stopReason = StopReason.Manual
        }
        diagnostics?.event(DiagnosticEvent.RECORDING_STOPPED, mapOf(
            DiagnosticMetric.STOP_REASON to (stopReason?.ordinal ?: -1).toLong()))
        liveBenchmarkSession?.milestone("captureStopped")
        if (stopReason == StopReason.Manual) liveBenchmarkSession?.milestone("stopPressed")

        processing()

        modelJob = lifecycleScope.launch {
            withContext(Dispatchers.Default) {
                recorderJob?.join()
                runModel()
            }
        }
    }
}
