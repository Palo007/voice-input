package org.futo.voiceinput

import android.app.Activity.RESULT_CANCELED
import android.app.Activity.RESULT_OK
import org.junit.Assert.assertEquals
import org.junit.Test

class RecognitionActivityResultTest {
    @Test
    fun successfulAndCanceledResultsMatchTheActivityContract() {
        val success = recognitionActivityResult("hello world")

        assertEquals(RESULT_OK, success.resultCode)
        assertEquals(listOf("hello world"), success.transcripts)

        val canceled = canceledRecognitionActivityResult()

        assertEquals(RESULT_CANCELED, canceled.resultCode)
        assertEquals(emptyList<String>(), canceled.transcripts)
    }

    @Test
    fun blankTranscriptIsReturnedAsCanceled() {
        assertEquals(canceledRecognitionActivityResult(), recognitionActivityResult(" "))
    }
}
