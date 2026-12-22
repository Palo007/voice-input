package org.futo.voiceinput.downloader

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.futo.voiceinput.recognition.RecognitionModelCatalog
import org.futo.voiceinput.s1.S1MiniModel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecognitionModelRequestTest {
    @Test
    fun requestsNameOnlyTheModelAndResolveToTheCurrentManifest() {
        (RecognitionModelCatalog.models + S1MiniModel.model).forEach { model ->
            val request = Intent().apply { putRecognitionModel(model) }
            assertEquals(setOf(EXTRA_MODEL_ID), request.extras?.keySet())
            assertEquals(model, requestedModel(requireNotNull(request.getStringExtra(EXTRA_MODEL_ID))))
        }
    }
}
