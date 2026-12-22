package org.futo.voiceinput.downloader

import org.futo.voiceinput.recognition.RecognitionModelCatalog
import org.futo.voiceinput.s1.S1MiniModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RequestedModelTest {
    @Test fun everyRequestableModelResolvesByItsIdAlone() {
        (RecognitionModelCatalog.models + S1MiniModel.model).forEach {
            assertEquals(it, requestedModel(it.id))
        }
        assertNull(requestedModel("removed-model"))
    }
}
