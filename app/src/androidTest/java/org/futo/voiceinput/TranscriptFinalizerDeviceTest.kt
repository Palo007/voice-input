package org.futo.voiceinput

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.futo.voiceinput.settings.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TranscriptFinalizerDeviceTest {
    @Test fun preparingTextDoesNotPersistAnUndeliveredTranscript() = runBlocking {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(base.cacheDir, "prepared-transcript-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = directory
        }
        val enabled = base.getSetting(S1_MINI_ENABLED)
        val captureEnabled = base.getSetting(S1_MINI_TRANSCRIPT_DIAGNOSTICS)
        try {
            base.setSetting(S1_MINI_ENABLED, true)
            base.setSetting(S1_MINI_TRANSCRIPT_DIAGNOSTICS, true)
            val result = TranscriptFinalizer.clean(context, "Prepared text", SpeechBackendType.Phonon,
                "en", null, "", null)
            assertEquals("Prepared text", result.text)
            assertTrue(org.futo.voiceinput.s1.S1MiniDiagnostics.transcriptCaptures(context).captures.isEmpty())
        } finally {
            base.setSetting(S1_MINI_ENABLED, enabled)
            base.setSetting(S1_MINI_TRANSCRIPT_DIAGNOSTICS, captureEnabled)
            directory.deleteRecursively()
        }
    }

    @Test fun diagnosticResourceFailureDoesNotReplaceMissingModelFallback() = runBlocking {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(base.cacheDir, "diagnostic-isolation-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = directory
            override fun getApplicationInfo(): ApplicationInfo = throw IllegalStateException("resource unavailable")
        }
        val enabled = base.getSetting(S1_MINI_ENABLED)
        try {
            base.setSetting(S1_MINI_ENABLED, true)
            val result = org.futo.voiceinput.s1.S1MiniTranscriptCleaner.clean(context, "Keep this text",
                SpeechBackendType.Phonon, "en", null) { }
            assertEquals("Keep this text", result.text)
            assertEquals("model_not_installed", result.fallbackCategory)
        } finally {
            base.setSetting(S1_MINI_ENABLED, enabled)
            directory.deleteRecursively()
        }
    }
}
