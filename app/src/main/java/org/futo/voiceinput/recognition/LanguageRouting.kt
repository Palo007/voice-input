package org.futo.voiceinput.recognition

import java.util.Locale

/** The two dictation languages offered by the SK | EN button. */
enum class DictationLanguage(val tag: String) {
    Slovak("sk"), English("en");

    companion object {
        fun fromSetting(value: String?): DictationLanguage =
            values().firstOrNull { it.tag == value } ?: English
    }
}

/**
 * Chooses the recognition model per recording from the dictation language. Active when the setting
 * is on and the Slovak model is installed.
 * The saved model choice (SPEECH_BACKEND) is never changed here.
 */
object LanguageRouting {
    const val SLOVAK_RUNTIME = "parakeet_sk"

    /** Slovak goes to the Slovak model; everything else keeps the user's selected model. */
    fun routeRuntime(selectedRuntime: String, active: Boolean, language: DictationLanguage?): String =
        if (active && language == DictationLanguage.Slovak) SLOVAK_RUNTIME else selectedRuntime

    /** Language given to the English cleanup gate (S1); null when routing is inactive. */
    fun cleanupLanguage(active: Boolean, language: DictationLanguage?): String? = language?.tag?.takeIf { active }

    /** Parses a locale tag such as "sk", "sk-SK", "sk_SK" or "en-US". Other languages give null. */
    fun parseLanguage(tag: String?): DictationLanguage? {
        val language = tag?.trim()?.replace('_', '-')?.substringBefore('-')?.lowercase(Locale.ROOT)
        return when (language) {
            "sk", "slk", "slo" -> DictationLanguage.Slovak
            "en", "eng" -> DictationLanguage.English
            else -> null
        }
    }
}
