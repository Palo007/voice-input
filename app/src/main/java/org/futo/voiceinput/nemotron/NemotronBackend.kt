package org.futo.voiceinput.nemotron

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.futo.voiceinput.backend.ContextBiasing
import org.futo.voiceinput.backend.StreamingSpeechBackend
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private const val SAMPLE_RATE = 16_000
private val LANGUAGE_TAG = Regex("\\s*<([A-Za-z]{2,3}(?:-[A-Za-z]{2,4})?)>\\s*$")

internal interface SherpaStreamingDecoder {
    fun reset() {}
    fun setLanguage(language: String) {}
    fun acceptAudio(samples: FloatArray): String
    /** [keepLiveText]: the final text may not differ from the live text, for a decoder that could improve it. */
    fun finish(keepLiveText: Boolean): String
    /** A whole recording at once; null when the decoder has no separate way for it. */
    fun transcribe(samples: FloatArray): String? = null
    fun setContextPhrases(phrases: List<String>) {}
    fun close()
}

class SherpaStreamingBackend internal constructor(
    private val modelDirectory: (Context) -> File = { it.nemotronModelDirectory() },
    private val backendName: String = "Nemotron",
    private val decoderFactory: (File) -> SherpaStreamingDecoder = { SherpaOnlineDecoder(it) },
    private val catchingUpSamples: Int = SAMPLE_RATE,
    private var decoder: SherpaStreamingDecoder? = null,
    private val languageOverride: String? = null
) : StreamingSpeechBackend, ContextBiasing {
    /** Waits for the thread that uses the decoder. */
    private val newPhrases = AtomicReference<List<String>?>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val queuedSamples = AtomicLong()
    private var audio: Channel<FloatArray>? = null
    private var worker: Deferred<Unit>? = null
    private var onPartial: (String) -> Unit = {}
    private var onCatchingUp: (Boolean) -> Unit = {}
    private var catchingUp = false
    private var lastText = ""
    @Volatile private var keepLiveText = false
    private var autoDetectLanguage = false
    override var detectedLanguage: String? = null
        private set

    override suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        load(modelDirectory(context), languageOverride ?: context.selectedNemotronLanguageCode())
    }

    internal fun load(modelDirectory: File, languageCode: String?) {
        autoDetectLanguage = languageCode == "auto"
        detectedLanguage = null
        if (decoder == null) {
            decoder = decoderFactory(modelDirectory).also { decoder ->
                languageCode?.let(decoder::setLanguage)
            }
        }
    }

    override fun startStreaming(
        onPartial: (String) -> Unit,
        onCatchingUp: (Boolean) -> Unit
    ) {
        check(worker == null) { "$backendName streaming has already started" }
        val decoder = decoderOrThrow()
        decoder.reset()
        this.onPartial = onPartial
        this.onCatchingUp = onCatchingUp
        queuedSamples.set(0)
        catchingUp = false
        lastText = ""
        keepLiveText = false
        // ponytail: preserve all audio in memory; add disk spooling if sustained backlog becomes a real limit.
        audio = Channel(Channel.UNLIMITED)
        worker = scope.async {
            for (chunk in requireNotNull(audio)) {
                currentCoroutineContext().ensureActive()
                applyNewPhrases(decoder)
                val text = decoder.acceptAudio(chunk).trim()
                queuedSamples.addAndGet(-chunk.size.toLong())
                updateCatchingUp(queuedSamples.get() > catchingUpSamples)
                if (!catchingUp && text.isNotBlank() && text != lastText) {
                    lastText = text
                    this@SherpaStreamingBackend.onPartial(text)
                }
            }
        }
    }

    override fun acceptAudio(samples: FloatArray) {
        queuedSamples.addAndGet(samples.size.toLong())
        updateCatchingUp(queuedSamples.get() > catchingUpSamples)
        requireNotNull(audio) { "$backendName streaming has not started" }
            .trySend(samples)
            .getOrThrow()
    }

    override fun keepLiveText() { keepLiveText = true }

    override suspend fun finishStreaming(): String {
        audio?.close()
        worker?.await()
        audio = null
        worker = null
        updateCatchingUp(false)
        val decoder = decoderOrThrow()
        applyNewPhrases(decoder)
        val result = decoder.finish(keepLiveText).trim()
        if (!autoDetectLanguage) return result
        val tag = LANGUAGE_TAG.find(result) ?: return result
        detectedLanguage = tag.groupValues[1]
        return result.removeRange(tag.range).trim()
    }

    override suspend fun transcribe(samples: FloatArray): String {
        withContext(Dispatchers.Default) {
            val decoder = decoderOrThrow()
            applyNewPhrases(decoder)
            decoder.transcribe(samples)
        }?.let { return it.trim() }
        startStreaming({}, {})
        acceptAudio(samples)
        return finishStreaming()
    }

    override suspend fun close() {
        audio?.close()
        worker?.cancelAndJoin()
        worker = null
        audio = null
        decoder?.close()
        decoder = null
        scope.cancel()
    }

    override fun setContextPhrases(phrases: List<String>) = newPhrases.set(phrases)

    private fun applyNewPhrases(decoder: SherpaStreamingDecoder) {
        newPhrases.getAndSet(null)?.let(decoder::setContextPhrases)
    }

    private fun updateCatchingUp(value: Boolean) {
        val changed = synchronized(this) {
            if (catchingUp == value) false else {
                catchingUp = value
                true
            }
        }
        if (changed) onCatchingUp(value)
    }

    private fun decoderOrThrow() =
        decoder ?: throw IllegalStateException("$backendName backend is not loaded")
}

internal class SherpaOnlineDecoder(modelDirectory: File, featureDim: Int = 80) : SherpaStreamingDecoder {
    private val recognizer: OnlineRecognizer
    private var stream: OnlineStream
    private var language: String? = null

    init {
        fun model(name: String) = File(modelDirectory, name).absolutePath
        val config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = featureDim, dither = 0.0f),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = model("encoder.int8.onnx"),
                    decoder = model("decoder.int8.onnx"),
                    joiner = model("joiner.int8.onnx")
                ),
                tokens = model("tokens.txt"),
                numThreads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4),
                provider = "cpu"
            ),
            enableEndpoint = false,
            decodingMethod = "greedy_search",
            maxActivePaths = 4
        )
        recognizer = OnlineRecognizer(assetManager = null, config = config)
        stream = recognizer.createStream()
    }

    override fun setLanguage(language: String) {
        this.language = language
        stream.setOption("language", language)
    }

    override fun reset() {
        stream.release()
        stream = recognizer.createStream()
        language?.let { stream.setOption("language", it) }
    }

    override fun acceptAudio(samples: FloatArray): String {
        stream.acceptWaveform(samples, SAMPLE_RATE)
        decodeReady()
        return recognizer.getResult(stream).text
    }

    override fun finish(keepLiveText: Boolean): String {
        stream.inputFinished()
        decodeReady()
        return recognizer.getResult(stream).text
    }

    override fun close() {
        stream.release()
        recognizer.release()
    }

    private fun decodeReady() {
        while (recognizer.isReady(stream)) recognizer.decode(stream)
    }
}
