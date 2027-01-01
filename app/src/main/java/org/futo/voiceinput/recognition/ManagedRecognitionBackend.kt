package org.futo.voiceinput.recognition

import android.content.Context
import org.futo.voiceinput.asr4all.asr4allBackend
import org.futo.voiceinput.backend.SpeechBackend
import org.futo.voiceinput.cohere.CohereBackend
import org.futo.voiceinput.nemotron.SherpaStreamingBackend
import org.futo.voiceinput.nemotron.nemotronModelDirectory
import org.futo.voiceinput.nemotron.toNemotronProfile
import org.futo.voiceinput.parakeet.OFFLINE_PARAKEET_BACKENDS
import org.futo.voiceinput.parakeet.parakeetUnifiedBackend
import org.futo.voiceinput.tinyasr.TinyAsrModels
import org.futo.voiceinput.tinyasr.tinyAsrBackend

internal fun RecognitionModel.selection() = RecognitionModelSelection(runtimeId, variantId)

/** Constructs independent managed runtimes; warm leasing and selection changes belong to callers. */
internal fun managedRecognitionBackend(
    context: Context,
    selection: RecognitionModelSelection,
    languageOverride: String? = null
): SpeechBackend = when (selection.runtimeId) {
    in OFFLINE_PARAKEET_BACKENDS -> OFFLINE_PARAKEET_BACKENDS.getValue(selection.runtimeId)()
    "parakeet_unified" -> parakeetUnifiedBackend()
    "parakeet_redux" -> org.futo.voiceinput.redux.ReduxBackend()
    "phonon" -> org.futo.voiceinput.phonon.PhononBackend()
    "whistle" -> org.futo.voiceinput.whistle.WhistleBackend()
    "cohere" -> CohereBackend(languageOverride = languageOverride)
    "nemotron" -> SherpaStreamingBackend(
        modelDirectory = { it.nemotronModelDirectory(requireNotNull(selection.variantId).toNemotronProfile()) },
        languageOverride = languageOverride
    )
    "asr4all" -> asr4allBackend(context, selection.variantId ?: "m")
    "tinyasr_sk" -> tinyAsrBackend(context, TinyAsrModels.slovak)
    "tinyasr_en" -> tinyAsrBackend(context, TinyAsrModels.english)
    else -> error("Unsupported recognition runtime")
}
