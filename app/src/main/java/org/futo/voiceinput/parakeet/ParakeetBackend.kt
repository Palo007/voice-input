package org.futo.voiceinput.parakeet

import org.futo.voiceinput.diagnostics.DiagnosticFailure

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.futo.voiceinput.BuildConfig
import org.futo.voiceinput.backend.SpeechBackend
import org.futo.voiceinput.recognition.LatinScript
import org.futo.voiceinput.recognition.RecognitionModel
import org.futo.voiceinput.settings.LATIN_SCRIPT_ONLY
import org.futo.voiceinput.settings.PARAKEET_ENGINE_DIAGNOSTICS
import org.futo.voiceinput.settings.getSetting
import java.io.File
import java.util.concurrent.atomic.AtomicLong

private const val SAMPLE_RATE = 16_000

internal interface ParakeetDecoder {
    fun transcribe(samples: FloatArray): String
    fun close()
}

class ParakeetBackend internal constructor(
    private val decoderFactory: (Context) -> ParakeetDecoder = { SherpaParakeetDecoder(it) },
    private var decoder: ParakeetDecoder? = null,
    private val latinScheme: LatinScript.Scheme = LatinScript.Scheme.English
) : SpeechBackend {
    private companion object {
        const val DIAGNOSTICS_TAG = "ParakeetDiagnostics"
        val requestSequence = AtomicLong()
    }

    private val mutex = Mutex()

    @Volatile
    private var diagnosticsEnabled = false

    @Volatile
    private var latinScriptOnly = true

    /** Reads the settings that apply per recording; called on load and each time a warm engine is acquired. */
    internal suspend fun configure(context: Context) {
        diagnosticsEnabled = context.getSetting(PARAKEET_ENGINE_DIAGNOSTICS)
        latinScriptOnly = context.getSetting(LATIN_SCRIPT_ONLY)
    }

    internal fun logEngineAcquired(warm: Boolean, elapsedMs: Long) {
        if (diagnosticsEnabled) {
            Log.i(DIAGNOSTICS_TAG, "engine_acquired warm=$warm elapsedMs=$elapsedMs")
        }
    }

    override suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        configure(context)
        mutex.withLock {
            if (decoder == null) decoder = decoderFactory(context.applicationContext)
        }
    }

    override suspend fun transcribe(samples: FloatArray): String = withContext(Dispatchers.Default) {
        val requestId = requestSequence.incrementAndGet()
        val startedAt = System.nanoTime()
        if (diagnosticsEnabled) {
            Log.i(DIAGNOSTICS_TAG, "request=$requestId decode_start samples=${samples.size}")
        }
        try {
            mutex.withLock {
                decoderOrThrow().transcribe(InputLevel.normalize(samples)).let { text ->
                    if (latinScriptOnly) LatinScript.toLatin(text, latinScheme) else text
                }.also { result ->
                    if (diagnosticsEnabled) {
                        val outcome = if (result.isBlank()) "no_speech" else "text"
                        Log.i(
                            DIAGNOSTICS_TAG,
                            "request=$requestId decode_complete elapsedMs=${(System.nanoTime() - startedAt) / 1_000_000} outputChars=${result.length} outcome=$outcome"
                        )
                    }
                }
            }
        } catch (error: Exception) {
            if (diagnosticsEnabled) {
                Log.e(DIAGNOSTICS_TAG, "request=$requestId decode_failed kind=${DiagnosticFailure.from(error).kind}")
            }
            throw error
        }
    }

    /** Finishes even when the caller is cancelled: nobody else frees the native memory. */
    override suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            decoder?.close()
            decoder = null
        }
    }

    private fun decoderOrThrow() =
        decoder ?: throw IllegalStateException("Parakeet backend is not loaded")
}

/** The Parakeet engines that transcribe a finished recording, by runtime id. */
internal val OFFLINE_PARAKEET_BACKENDS: Map<String, () -> ParakeetBackend> = mapOf(
    "parakeet" to { ParakeetBackend() },
    "orukeet" to { ParakeetBackend({ SherpaParakeetDecoder(it, OrukeetModel.recognitionModel) }) },
    "parakeet_ultra" to { ParakeetBackend({ SherpaParakeetDecoder(it, ParakeetUltraModel.recognitionModel) }) },
    "parakeet_sk" to {
        ParakeetBackend({ SherpaParakeetDecoder(it, ParakeetSlovakModel.recognitionModel) },
            latinScheme = LatinScript.Scheme.Slovak)
    }
)

private class SherpaParakeetDecoder(
    context: Context,
    recognitionModel: RecognitionModel = ParakeetModel.recognitionModel
) : ParakeetDecoder {
    private val recognizer: OfflineRecognizer

    init {
        val assetManager = if (BuildConfig.BUNDLE_PARAKEET_MODEL &&
            recognitionModel.id == ParakeetModel.recognitionModel.id
        ) context.assets else null
        fun model(name: String) = if (assetManager != null) {
            "${recognitionModel.directoryName}/$name"
        } else {
            File(File(context.filesDir, recognitionModel.directoryName), name).absolutePath
        }
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 128, dither = 0.0f),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = model("encoder.int8.onnx"),
                    decoder = model("decoder.int8.onnx"),
                    joiner = model("joiner.int8.onnx")
                ),
                tokens = model("tokens.txt"),
                numThreads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4),
                provider = "cpu",
                modelType = "nemo_transducer"
            ),
            decodingMethod = "greedy_search"
        )
        recognizer = OfflineRecognizer(assetManager = assetManager, config = config)
    }

    override fun transcribe(samples: FloatArray): String {
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    override fun close() = recognizer.release()
}
