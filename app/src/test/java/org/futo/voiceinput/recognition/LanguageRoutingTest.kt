package org.futo.voiceinput.recognition

import org.futo.voiceinput.s1.S1MiniEnglishGate
import org.futo.voiceinput.settings.DICTATION_LANGUAGE
import org.futo.voiceinput.settings.ROUTE_BY_LANGUAGE
import org.futo.voiceinput.settings.SpeechBackendType
import org.futo.voiceinput.settings.toSpeechBackendType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageRoutingTest {
    private val selected = "parakeet_ultra"

    @Test
    fun inactiveRoutingKeepsSelectedModel() {
        DictationLanguage.values().forEach {
            assertEquals(selected, LanguageRouting.routeRuntime(selected, active = false, it))
        }
        assertNull(LanguageRouting.cleanupLanguage(active = false, DictationLanguage.Slovak))
    }

    @Test
    fun slovakRoutesToSlovakModel() {
        assertEquals("parakeet_sk", LanguageRouting.routeRuntime(selected, true, DictationLanguage.Slovak))
        assertEquals("parakeet_sk", LanguageRouting.routeRuntime("asr4all", true, DictationLanguage.Slovak))
        assertEquals(SpeechBackendType.ParakeetSlovak, LanguageRouting.SLOVAK_RUNTIME.toSpeechBackendType())
    }

    @Test
    fun englishRoutesToSelectedModel() {
        assertEquals(selected, LanguageRouting.routeRuntime(selected, true, DictationLanguage.English))
        assertEquals("whisper_ggml", LanguageRouting.routeRuntime("whisper_ggml", true, DictationLanguage.English))
    }

    @Test
    fun noOrOtherLanguageKeepsSelectedModel() {
        assertEquals(selected, LanguageRouting.routeRuntime(selected, true, null))
        assertEquals(selected, LanguageRouting.routeRuntime(selected, true, LanguageRouting.parseLanguage("cs")))
    }

    @Test
    fun parsesLocaleTags() {
        listOf("sk", "sk-SK", "sk_SK", "SK", " sk-sk ").forEach {
            assertEquals(it, DictationLanguage.Slovak, LanguageRouting.parseLanguage(it))
        }
        listOf("en", "en-US", "en_GB", "EN-us").forEach {
            assertEquals(it, DictationLanguage.English, LanguageRouting.parseLanguage(it))
        }
        listOf("cs", "cs-CZ", "pl", "de-DE", "", null, "skx", "eng-x").forEach {
            if (it == "eng-x") assertEquals(DictationLanguage.English, LanguageRouting.parseLanguage(it))
            else assertNull(it.toString(), LanguageRouting.parseLanguage(it))
        }
    }

    @Test
    fun unknownSavedLanguageFallsBackToEnglish() {
        assertEquals(DictationLanguage.Slovak, DictationLanguage.fromSetting("sk"))
        // Unknown or missing saved values fall back to English, the setting's default.
        assertEquals(DictationLanguage.English, DictationLanguage.fromSetting(null))
        assertEquals(DictationLanguage.English, DictationLanguage.fromSetting("cs"))
        assertEquals("en", DICTATION_LANGUAGE.default)
        assertFalse(ROUTE_BY_LANGUAGE.default)
    }

    private fun s1(backend: SpeechBackendType, forced: String?) = S1MiniEnglishGate.isEstablishedEnglish(
        backend, null, forced, "balanced", "en", setOf("en"))

    @Test
    fun cleanupLanguageOpensEnglishGatesOnlyForEnglish() {
        val sk = LanguageRouting.cleanupLanguage(true, DictationLanguage.Slovak)
        val en = LanguageRouting.cleanupLanguage(true, DictationLanguage.English)
        assertEquals("sk", sk)
        assertEquals("en", en)
        // SK routes to the Slovak model: the gate stays closed.
        assertFalse(s1(SpeechBackendType.ParakeetSlovak, sk))
        // EN routes to the selected model: the gate opens.
        assertTrue(s1(SpeechBackendType.ParakeetUltra, en))
        // The user selected the Slovak model itself and chose EN: English is forced, so cleanup runs.
        assertTrue(s1(SpeechBackendType.ParakeetSlovak, en))
        // A Slovak choice also blocks cleanup on a model that would otherwise be assumed English.
        assertFalse(s1(SpeechBackendType.ParakeetUltra, sk))
    }

    @Test
    fun routingOffLeavesGatesToTheirBackendDefaults() {
        val none = LanguageRouting.cleanupLanguage(false, DictationLanguage.English)
        assertNull(none)
        assertTrue(s1(SpeechBackendType.ParakeetUltra, none))
    }
}
