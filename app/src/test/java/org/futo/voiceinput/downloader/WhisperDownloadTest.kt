package org.futo.voiceinput.downloader

import org.futo.voiceinput.ENGLISH_MODELS
import org.futo.voiceinput.MULTILINGUAL_MODELS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhisperDownloadTest {
    @Test fun everyDownloadableWhisperFileHasAPinnedSizeAndHash() {
        (ENGLISH_MODELS + MULTILINGUAL_MODELS).filterNot { it.ggml.is_builtin_asset }.forEach {
            val model = requireNotNull(whisperModel(it.ggml.ggml_file))
            assertEquals(it.sizeBytes, model.sizeBytes)
            assertTrue(model.ggml.digest.matches(Regex("[0-9a-f]{64}")))
        }
        assertNull(whisperModel("unknown.bin"))
    }
}
