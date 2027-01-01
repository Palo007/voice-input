package org.futo.voiceinput.s1

import org.futo.voiceinput.settings.SpeechBackendType

object S1MiniEnglishGate {
    fun isEstablishedEnglish(
        backend: SpeechBackendType,
        detectedLanguage: String?,
        forcedLanguage: String?,
        nemotronProfile: String,
        nemotronLanguage: String,
        enabledWhisperLanguages: Set<String>
    ): Boolean {
        if (!detectedLanguage.isNullOrBlank()) return detectedLanguage.equals("en", ignoreCase = true)
        if (!forcedLanguage.isNullOrBlank()) return forcedLanguage.equals("en", ignoreCase = true)

        // Enabling English cleanup also covers recognizers that cannot report a language.
        return when (backend) {
            SpeechBackendType.Phonon,
            SpeechBackendType.Asr4all,
            SpeechBackendType.TinyAsrEnglish,
            SpeechBackendType.Orukeet,
            SpeechBackendType.ParakeetUltra,
            SpeechBackendType.Parakeet,
            SpeechBackendType.ParakeetUnified -> true

            SpeechBackendType.Nemotron -> nemotronProfile != "multilingual" ||
                nemotronLanguage == "auto" || nemotronLanguage.equals("en", ignoreCase = true)

            // Cohere always supplies its selected language. Do not assume English if absent.
            SpeechBackendType.Cohere -> false
            SpeechBackendType.Whistle -> false
            SpeechBackendType.TinyAsrSlovak -> false
            SpeechBackendType.ParakeetRedux -> false
            // Slovak-tuned, so English cleanup is not applied unless English is detected or forced.
            SpeechBackendType.ParakeetSlovak -> false

            SpeechBackendType.WhisperGGML ->
                enabledWhisperLanguages.isEmpty() || "en" in enabledWhisperLanguages
        }
    }
}
