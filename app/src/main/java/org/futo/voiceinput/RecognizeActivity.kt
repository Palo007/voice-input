package org.futo.voiceinput

import android.Manifest
import android.app.Activity.RESULT_CANCELED
import android.app.Activity.RESULT_OK
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.lifecycleScope
import org.futo.voiceinput.downloader.recognitionModelDownloadIntent
import org.futo.voiceinput.recognition.RecognitionModel
import org.futo.voiceinput.settings.UNOBTRUSIVE_RECOGNIZER
import org.futo.voiceinput.settings.deferGetSetting
import org.futo.voiceinput.settings.pages.ConditionalUnpaidNoticeInVoiceInputWindow
import org.futo.voiceinput.theme.UixThemeAuto
import org.futo.voiceinput.updates.scheduleUpdateCheckingJob

internal data class RecognitionActivityResult(
    val resultCode: Int,
    val transcripts: List<String> = emptyList()
)

/** Blank when cleanup removed everything (only "um" was said): there is no text to return. */
internal fun recognitionActivityResult(transcript: String) =
    if (transcript.isBlank()) canceledRecognitionActivityResult()
    else RecognitionActivityResult(RESULT_OK, listOf(transcript))

internal fun canceledRecognitionActivityResult() = RecognitionActivityResult(RESULT_CANCELED)

@Composable
fun RecognizeWindow(forceNoUnpaidNotice: Boolean = false, allowClick: Boolean = false, onClose: (() -> Unit)?, onPauseVAD: (Boolean) -> Unit = { }, onFinish: () -> Unit = { }, content: @Composable ColumnScope.() -> Unit) {
    UixThemeAuto {
        Surface(
            modifier = Modifier
                .recognizerSurfaceClickable(disabled = !allowClick, onPauseVAD = onPauseVAD, onFinish = onFinish)
                .width(280.dp)
                .wrapContentHeight(),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(8.dp)
        ) {
            val icon = painterResource(id = R.drawable.futo_o)
            val bgIconTint = MaterialTheme.colorScheme.outline

            Column(modifier = Modifier.drawBehind {
                // Drawn larger than the drawable's declared size (lint caps vectors at 200dp).
                val iconSize = Size(240.dp.toPx(), 240.dp.toPx())
                with(icon) {
                    translate(left = -iconSize.width/2, top = -iconSize.height/2) {
                        translate(left = size.width / 4, top = size.height / 3) {
                            draw(iconSize, colorFilter = ColorFilter.tint(bgIconTint))
                        }
                    }
                }
            }){
                Box(modifier = Modifier.fillMaxWidth()) {
                    if(!forceNoUnpaidNotice) {
                        Box(modifier = Modifier.align(Alignment.CenterStart)) {
                            ConditionalUnpaidNoticeInVoiceInputWindow(onClose)
                        }
                    }

                    Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                        if (onClose != null) {
                            IconButton(
                                onClick = onClose
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Cancel",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.height(32.dp))
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(0.dp, 0.dp, 0.dp, 40.dp)
                ) {
                    content()
                }
            }
        }
    }
}

class RecognizeActivity : ComponentActivity() {
    private val recognizer = object : RecognizerView() {
        override val liveBenchmarkSession get() = org.futo.voiceinput.benchmark.LiveBenchmark.forEntry(
            "activity", callingActivity?.packageName == packageName)
        override fun probeKeyboardLanguage() = org.futo.voiceinput.diagnostics.KeyboardLanguageProbe
            .fromActivity(this@RecognizeActivity, intent, callingPackage ?: callingActivity?.packageName)
        override val context: Context
            get() = this@RecognizeActivity
        override val lifecycleScope: LifecycleCoroutineScope
            get() = this@RecognizeActivity.lifecycleScope

        override val hostVisible: Boolean get() = !stopped
        // Another app fills this list, so it can hold anything.
        override val callerPhrases: List<String>
            get() = (intent.getStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS) as List<*>?)
                .orEmpty().filterIsInstance<String>()

        override fun setContent(content: @Composable () -> Unit) {
            this@RecognizeActivity.setContent { content() }
        }

        override fun onCancel() {
            this@RecognizeActivity.onCancel()
        }

        override fun sendResult(result: String): Boolean {
            return this@RecognizeActivity.sendResult(result)
        }

        override fun sendPartialResult(result: String): Boolean {
            return false
        }

        override fun requestPermission() {
            this@RecognizeActivity.requestPermission()
        }

        override fun requestRecognitionModelDownload(model: RecognitionModel) {
            this@RecognizeActivity.requestRecognitionModelDownload(model)
        }

        override fun requestWhisperModelDownload(models: List<ModelData>) {
            this@RecognizeActivity.requestWhisperModelDownload(models)
        }

        @Composable
        override fun Window(onClose: () -> Unit, allowClick: Boolean, onPauseVAD: (Boolean) -> Unit, onFinish: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
            RecognizeWindow(onClose = onClose, onPauseVAD = onPauseVAD, onFinish = onFinish, allowClick = allowClick) {
                content()
            }
        }
    }
    private fun onCancel() {
        finishWith(canceledRecognitionActivityResult())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recognizer.reset()
        recognizer.init()
        scheduleUpdateCheckingJob(applicationContext)
        deferGetSetting(UNOBTRUSIVE_RECOGNIZER) { unobtrusive ->
            if (unobtrusive) {
                // Keep focus and result delivery unchanged; only move the dialog and remove dimming.
                window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                window.attributes = window.attributes.apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    y = (24 * resources.displayMetrics.density).toInt()
                }
            }
        }
    }

    private var stopped = false

    override fun onStart() {
        super.onStart()
        stopped = false
    }

    /** Leaving the popup ends the dictation and returns its text. Back finishes the activity and cancels it. */
    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations || isFinishing) return
        stopped = true
        recognizer.finishRecognizerIfRecording()
    }

    override fun onDestroy() {
        super.onDestroy()

        recognizer.reset()
    }

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if(it){
            recognizer.permissionResultGranted()
        } else {
            recognizer.permissionResultRejected()
        }
    }
    private fun requestPermission() {
        permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private val modelDownload = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if(it.resultCode == RESULT_OK) {
            recognizer.reset()
            recognizer.init()
        } else {
            onCancel()
        }
    }
    private fun requestRecognitionModelDownload(model: RecognitionModel) {
        modelDownload.launch(recognitionModelDownloadIntent(model))
    }

    private fun requestWhisperModelDownload(models: List<ModelData>) {
        modelDownload.launch(modelDownloadIntent(models))
    }

    private fun sendResult(result: String): Boolean {
        finishWith(recognitionActivityResult(result))
        return true
    }

    private fun finishWith(result: RecognitionActivityResult) {
        val returnIntent = result.transcripts.takeIf { it.isNotEmpty() }?.let { transcripts ->
            Intent().apply {
                putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, ArrayList(transcripts))
            }
        }
        setResult(result.resultCode, returnIntent)
        finish()
    }
}
