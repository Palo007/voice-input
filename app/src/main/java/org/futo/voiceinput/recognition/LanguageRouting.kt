package org.futo.voiceinput.recognition

import org.futo.voiceinput.tinyasr.TinyAsrModels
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
 * is on and a Slovak model is installed.
 * The saved model choice (SPEECH_BACKEND) is never changed here.
 */
object LanguageRouting {
    private const val PARAKEET_SLOVAK = "parakeet_sk"
    private const val TINY_SLOVAK = TinyAsrModels.SLOVAK_RUNTIME
    private const val TINY_ENGLISH = TinyAsrModels.ENGLISH_RUNTIME

    val SLOVAK_RUNTIMES = listOf(PARAKEET_SLOVAK, TINY_SLOVAK)

    /** Models the button may use instead of the selected one. */
    val ROUTED_RUNTIMES = SLOVAK_RUNTIMES + TINY_ENGLISH

    /** [installed] without the Slovak models the user did not choose (SLOVAK_MODEL), if the chosen one is installed. */
    fun withChosenSlovak(installed: Set<String>, chosen: String): Set<String> =
        if (chosen in SLOVAK_RUNTIMES && chosen in installed) installed - (SLOVAK_RUNTIMES - chosen).toSet() else installed

    /**
     * Slovak goes to a Slovak model, TinyASR first when the selected model is a TinyASR one. Everything else keeps
     * the user's selected model, except that English goes to TinyASR English when TinyASR Slovak is selected.
     * [installed] holds the installed ones of [ROUTED_RUNTIMES], see [withChosenSlovak].
     */
    fun routeRuntime(
        selectedRuntime: String, active: Boolean, language: DictationLanguage?, installed: Set<String>
    ): String = when {
        !active -> selectedRuntime
        language == DictationLanguage.Slovak -> slovakRuntime(selectedRuntime, installed) ?: selectedRuntime
        language == DictationLanguage.English && selectedRuntime == TINY_SLOVAK && TINY_ENGLISH in installed -> TINY_ENGLISH
        else -> selectedRuntime
    }

    /** Whether both languages have a model. TinyASR Slovak alone understands no English. */
    fun isAvailable(selectedRuntime: String, installed: Set<String>): Boolean =
        slovakRuntime(selectedRuntime, installed) != null &&
            (selectedRuntime != TINY_SLOVAK || TINY_ENGLISH in installed)

    fun slovakRuntime(selectedRuntime: String, installed: Set<String>): String? =
        (if (selectedRuntime == TINY_SLOVAK || selectedRuntime == TINY_ENGLISH) listOf(TINY_SLOVAK, PARAKEET_SLOVAK)
        else listOf(PARAKEET_SLOVAK, TINY_SLOVAK)).firstOrNull { it in installed }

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
