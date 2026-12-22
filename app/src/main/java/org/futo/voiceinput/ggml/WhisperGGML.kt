package org.futo.voiceinput.ggml

import androidx.annotation.Keep
import com.konovalov.vad.webrtc.VadWebRTC
import com.konovalov.vad.webrtc.config.FrameSize
import com.konovalov.vad.webrtc.config.Mode
import com.konovalov.vad.webrtc.config.SampleRate
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.withContext
import java.nio.Buffer

@OptIn(DelicateCoroutinesApi::class)
val inferenceContext = newSingleThreadContext("whisper-ggml-inference")

enum class DecodingMode(val value: Int) {
    Greedy(0),
    BeamSearch5(5)
}

class BailLanguageException(val language: String): Exception()

private const val MIN_WHISPER_SAMPLES = 17_600
private const val WHISPER_WINDOW_SAMPLES = 16_000 * 30
private const val END_PADDING_SAMPLES = 11_200

/**
 * whisper.cpp skips audio under one second, and up to one second left over after a 30 s window.
 * Silence is added so such words are decoded, but only when the end of the audio holds speech:
 * Whisper invents words for silence.
 */
internal fun padForWhisper(samples: FloatArray, hasSpeech: (FloatArray) -> Boolean): FloatArray {
    if (samples.size in MIN_WHISPER_SAMPLES..WHISPER_WINDOW_SAMPLES) return samples
    val end = samples.copyOfRange(maxOf(0, samples.size - MIN_WHISPER_SAMPLES), samples.size)
    if (!hasSpeech(end)) return samples
    return samples.copyOf(maxOf(MIN_WHISPER_SAMPLES, samples.size + END_PADDING_SAMPLES))
}

/** The same speech detector settings as the recorder uses for Whisper. */
private fun hasSpeech(samples: FloatArray): Boolean = VadWebRTC(
    sampleRate = SampleRate.SAMPLE_RATE_16K,
    frameSize = FrameSize.FRAME_SIZE_480,
    mode = Mode.VERY_AGGRESSIVE,
    speechDurationMs = 150,
    silenceDurationMs = 300
).use { vad ->
    (0..samples.size - 480 step 480).any { vad.isSpeech(samples.copyOfRange(it, it + 480)) }
}

class WhisperGGML(
    modelBuffer: Buffer,
    val partialResultCallback: (String) -> Unit
) {
    companion object {
        init {
            System.loadLibrary("voiceinput")
        }
    }

    private var handle: Long = 0L
    private var inferenceJob: Job? = null
    init {
        handle = openFromBufferNative(modelBuffer)

        if(handle == 0L) {
            throw IllegalArgumentException("The Whisper model could not be loaded from the given buffer")
        }
    }

    @Keep
    private fun invokePartialResult(text: ByteArray) {
        partialResultCallback(text.toString(Charsets.UTF_8).trim())
    }

    /** Asked by the native code between decoding steps; true makes inferNative throw CancellationException. */
    @Keep
    private fun isCancelled(): Boolean = inferenceJob?.isActive == false

    // empty languages = autodetect any language
    // 1 language = will force that language
    // 2 or more languages = autodetect between those languages
    @Throws(BailLanguageException::class)
    suspend fun infer(samples: FloatArray, prompt: String, languages: Array<String>, bailLanguages: Array<String>, decodingMode: DecodingMode, suppressNonSpeechTokens: Boolean): String = withContext(inferenceContext) {
        if(handle == 0L) {
            throw IllegalStateException("WhisperGGML has already been closed, cannot infer")
        }
        inferenceJob = coroutineContext.job
        val result = inferNative(handle, padForWhisper(samples, ::hasSpeech), prompt.toByteArray(), languages, bailLanguages, decodingMode.value, suppressNonSpeechTokens)
            .toString(Charsets.UTF_8).trim()

        if(result.contains("<>CANCELLED<>")) {
            val language = result.split("lang=")[1]
            throw BailLanguageException(language)
        } else {
            return@withContext result
        }
    }

    suspend fun close() = withContext(inferenceContext) {
        if(handle != 0L) {
            closeNative(handle)
        }
        handle = 0L
    }

    private external fun openFromBufferNative(buffer: Buffer): Long
    private external fun inferNative(handle: Long, samples: FloatArray, prompt: ByteArray, languages: Array<String>, bailLanguages: Array<String>, decodingMode: Int, suppressNonSpeechTokens: Boolean): ByteArray
    private external fun closeNative(handle: Long)
}