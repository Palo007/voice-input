package org.futo.voiceinput.recognition

import android.content.Context
import org.futo.voiceinput.asr4all.asr4allBackend
import org.futo.voiceinput.backend.SpeechBackend
import org.futo.voiceinput.cohere.CohereBackend
import org.futo.voiceinput.nemotron.SherpaStreamingBackend
import org.futo.voiceinput.nemotron.nemotronModelDirectory
import org.futo.voiceinput.nemotron.toNemotronProfile
import org.futo.voiceinput.parakeet.ParakeetBackend
import org.futo.voiceinput.parakeet.orukeetBackend
import org.futo.voiceinput.parakeet.parakeetSlovakBackend
import org.futo.voiceinput.parakeet.parakeetUltraBackend
import org.futo.voiceinput.parakeet.parakeetUnifiedBackend

internal fun RecognitionModel.selection() = RecognitionModelSelection(
    runtimeId = runtimeId,
    nemotronVariantId = variantId.takeIf { runtimeId == "nemotron" },
    asr4allVariantId = variantId.takeIf { runtimeId == "asr4all" }
)

/** Constructs independent managed runtimes; warm leasing and selection changes belong to callers. */
internal fun managedRecognitionBackend(
    context: Context,
    selection: RecognitionModelSelection,
    languageOverride: String? = null
): SpeechBackend = when (selection.runtimeId) {
    "parakeet" -> ParakeetBackend()
    "orukeet" -> orukeetBackend()
    "parakeet_ultra" -> parakeetUltraBackend()
    "parakeet_sk" -> parakeetSlovakBackend()
    "parakeet_unified" -> parakeetUnifiedBackend()
    "parakeet_redux" -> org.futo.voiceinput.redux.ReduxBackend()
    "phonon" -> org.futo.voiceinput.phonon.PhononBackend()
    "whistle" -> org.futo.voiceinput.whistle.WhistleBackend()
    "cohere" -> CohereBackend(languageOverride = languageOverride)
    "nemotron" -> SherpaStreamingBackend(
        modelDirectory = { selectedContext ->
            selection.nemotronVariantId?.let { selectedContext.nemotronModelDirectory(it.toNemotronProfile()) }
                ?: selectedContext.nemotronModelDirectory()
        },
        languageOverride = languageOverride
    )
    "asr4all" -> asr4allBackend(context, selection.asr4allVariantId ?: "m")
    else -> error("Unsupported recognition runtime")
}
