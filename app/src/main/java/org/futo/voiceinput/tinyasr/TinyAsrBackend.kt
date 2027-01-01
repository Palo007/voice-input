package org.futo.voiceinput.tinyasr

import android.content.Context
import org.futo.voiceinput.nemotron.SherpaStreamingBackend
import org.futo.voiceinput.nemotron.SherpaStreamingDecoder
import org.futo.voiceinput.recognition.RecognitionModel
import org.futo.voiceinput.recognition.RecognitionModelStore
import java.io.File

internal fun tinyAsrBackend(context: Context, model: RecognitionModel): SherpaStreamingBackend {
    val store = RecognitionModelStore(context.filesDir)
    val language = TinyAsrModels.languageCode(model)
    return SherpaStreamingBackend(
        modelDirectory = {
            check(store.isInstalled(model)) { "${model.displayName} is missing or invalid" }
            store.modelDirectory(model)
        },
        backendName = model.displayName,
        decoderFactory = { directory ->
            try {
                TinyAsrDecoder(File(directory, model.artifacts.first().name), File(directory, TinyAsrModels.VOICE_DETECTOR), language)
            } catch (failure: Exception) {
                store.invalidateIfDamaged(model)
                throw failure
            }
        },
        languageOverride = language
    )
}

/** Used by one thread at a time; see SherpaStreamingBackend. */
private class TinyAsrDecoder(speech: File, voiceDetector: File, language: String) : SherpaStreamingDecoder {
    private var handle = TinyAsrNative.open(speech.path.toByteArray(), voiceDetector.path.toByteArray(), language.toByteArray())

    override fun reset() { TinyAsrNative.start(opened()) }

    override fun acceptAudio(samples: FloatArray): String = TinyAsrNative.push(opened(), samples).decodeToString()

    override fun finish(keepLiveText: Boolean): String = TinyAsrNative.finish(opened(), keepLiveText).decodeToString()

    override fun transcribe(samples: FloatArray): String = TinyAsrNative.transcribe(opened(), samples).decodeToString()

    override fun setContextPhrases(phrases: List<String>) {
        TinyAsrNative.setPhrases(opened(), phrases.joinToString("\n").toByteArray())
    }

    override fun close() {
        if (handle != 0L) TinyAsrNative.close(handle)
        handle = 0L
    }

    private fun opened(): Long = handle.also { check(it != 0L) { "TinyASR is closed" } }
}

/** app/src/main/rust/tinyasr_jni. Text is UTF-8; a failure is an IllegalStateException. */
private object TinyAsrNative {
    init { System.loadLibrary("tinyasr_jni") }

    external fun open(speech: ByteArray, voiceDetector: ByteArray, language: ByteArray): Long
    external fun start(handle: Long): ByteArray
    /** Returns all text so far. */
    external fun push(handle: Long, samples: FloatArray): ByteArray
    /** The whole recording recognized again sentence by sentence, or with [keepLive] the live text. */
    external fun finish(handle: Long, keepLive: Boolean): ByteArray
    /** A whole recording at once, more accurate than live text. */
    external fun transcribe(handle: Long, samples: FloatArray): ByteArray
    external fun setPhrases(handle: Long, phrases: ByteArray): ByteArray
    external fun close(handle: Long)
}
