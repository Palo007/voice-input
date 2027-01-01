package org.futo.voiceinput.downloader

import android.util.Log
import org.futo.voiceinput.diagnostics.DiagnosticFailure

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment.Companion.CenterVertically
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.futo.voiceinput.R
import org.futo.voiceinput.BuildConfig
import org.futo.voiceinput.ENGLISH_MODELS
import org.futo.voiceinput.MULTILINGUAL_MODELS
import org.futo.voiceinput.ModelData
import org.futo.voiceinput.diagnostics.AppDiagnostics
import org.futo.voiceinput.diagnostics.DiagnosticEvent
import org.futo.voiceinput.diagnostics.DiagnosticMetric
import org.futo.voiceinput.diagnostics.DiagnosticSession
import org.futo.voiceinput.recognition.RecognitionModel
import org.futo.voiceinput.recognition.RecognitionModelCatalog
import org.futo.voiceinput.recognition.RecognitionModelLifecycle
import org.futo.voiceinput.recognition.updateRecognitionModelSelection
import org.futo.voiceinput.s1.EXTRA_ENABLE_S1_MINI_AFTER_DOWNLOAD
import org.futo.voiceinput.s1.S1MiniModel
import org.futo.voiceinput.settings.S1_MINI_ENABLED
import org.futo.voiceinput.settings.setSettingBlocking
import org.futo.voiceinput.settings.ScreenTitle
import org.futo.voiceinput.settings.ScrollableList
import org.futo.voiceinput.theme.UixThemeAuto
import org.futo.voiceinput.theme.Typography
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import org.futo.voiceinput.recognition.PackedDownload
import org.futo.voiceinput.recognition.RecognitionModelArtifact
import kotlin.math.max

const val EXTRA_MODEL_ID = "recognition_model_id"
const val EXTRA_PRESERVE_MODEL_SELECTION = "preserve_model_selection"


fun Intent.putRecognitionModel(model: RecognitionModel) {
    putExtra(EXTRA_MODEL_ID, model.id)
}

/** The models a download request can name; S1-mini is not a speech recognizer and so not in the catalogue. */
internal fun requestedModel(id: String, extra: List<RecognitionModel> = emptyList()): RecognitionModel? =
    (RecognitionModelCatalog.models + S1MiniModel.model + extra).firstOrNull { it.id == id }

fun Context.recognitionModelDownloadIntent(model: RecognitionModel) =
    Intent(this, DownloadActivity::class.java).apply {
        putRecognitionModel(model)
    }

fun Context.startRecognitionModelDownloadActivity(model: RecognitionModel) {
    startActivity(recognitionModelDownloadIntent(model).apply {
        if (this@startRecognitionModelDownloadActivity !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    })
}


class ModelInfo(
    val name: String,
    val url: String,
    val targetFile: File = File(name),
    val sha256: String? = null,
    val expectedSize: Long? = null,
    size: Long,
    progress: Float = 0.0f,
    error: Boolean = false,
    finished: Boolean = false,
    /** Set when [url] is a gzip file; [size] is then its size. */
    val packed: PackedDownload? = null
) {
    var size by mutableStateOf(size)
    var progress by mutableStateOf(progress)
    var error by mutableStateOf(error)
    var finished by mutableStateOf(finished)
    var verifying by mutableStateOf(false)
    var installationProgress by mutableStateOf<Float?>(null)
    var errorMessage by mutableStateOf<String?>(null)
    var restarted by mutableStateOf(false)

    /** Needed on the device to download and unpack this file. */
    val spaceBytes get() = (expectedSize ?: size) + (packed?.sizeBytes ?: 0L)

    /** What an earlier, interrupted download left here. */
    fun savedBytes(): Long = when (val packed = packed) {
        null -> retainedDownloadBytes(targetFile, requireNotNull(expectedSize))
        else -> packedFile(targetFile).let { if (it.isFile) it.length() else retainedDownloadBytes(it, packed.sizeBytes) }
    }
}

internal fun whisperModel(fileName: String): ModelData? =
    (ENGLISH_MODELS + MULTILINGUAL_MODELS).firstOrNull { it.ggml.ggml_file == fileName }

internal fun incompleteDownloads(
    files: List<ModelInfo>,
    isValid: (ModelInfo) -> Boolean
) = files.filterNot(isValid)

val EXAMPLE_MODELS = listOf(
    ModelInfo(
        name = "tiny_en_acft_q8_0.bin",
        url = "example.com",
        size = 56L * 1024L * 1024L,
        progress = 0.5f,
        error = true
    ),
    ModelInfo(
        name = "tiny_acft_q8_0.bin",
        url = "example.com",
        size = 73L * 1024L * 1024L,
        progress = 0.3f,
        error = false
    ),
)

data class DownloadConfirmation(
    val source: String,
    val transferBytes: Long,
    val requiredFreeSpaceBytes: Long,
    val availableBytes: Long,
    val cellular: Boolean
) {
    val hasEnoughSpace = availableBytes >= requiredFreeSpaceBytes
}

private fun Long.megabytes() = "%.1f MB".format(this / 1_000_000.0)

@Composable
fun ModelItem(model: ModelInfo, showProgress: Boolean) {
    Column(modifier = Modifier.padding(16.dp, 8.dp)) {
        val color = if (model.error) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.primaryContainer
        }
        Surface(modifier = Modifier, color = color, shape = RoundedCornerShape(4.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp)
            ) {
                if (model.error) {
                    Icon(
                        Icons.Default.Warning, contentDescription = "Failed", modifier = Modifier
                            .align(CenterVertically)
                            .padding(4.dp)
                    )
                }

                val size = "%.1f".format(model.size.toFloat() / 1000000.0f)

                Column {
                    Text(model.name, style = Typography.bodyLarge)
                    Text(
                        "$size MB",
                        style = Typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                    if (model.restarted) {
                        Text(stringResource(R.string.download_restarted), style = Typography.bodySmall)
                    }
                    if (showProgress && !model.error) {
                        val progressModifier = Modifier
                            .fillMaxWidth()
                            .padding(0.dp, 8.dp)

                        if (model.finished) {
                            LinearProgressIndicator(
                                progress = 1.0f,
                                modifier = progressModifier,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else if (model.verifying && model.installationProgress == null) {
                            LinearProgressIndicator(
                                modifier = progressModifier,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            LinearProgressIndicator(
                                progress = model.installationProgress ?: model.progress,
                                modifier = progressModifier,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                    }
                }

            }
        }
    }
}

@Composable
@Preview(showBackground = true)
fun DownloadPrompt(
    onContinue: () -> Unit = {},
    onCancel: () -> Unit = {},
    models: List<ModelInfo> = EXAMPLE_MODELS,
    confirmation: DownloadConfirmation? = null,
    onDiscard: (() -> Unit)? = null
) {
    ScrollableList {
        ScreenTitle(stringResource(R.string.download_required))

        Text(
            stringResource(R.string.download_required_body),
            modifier = Modifier.padding(16.dp, 0.dp),
            style = Typography.bodyMedium
        )

        confirmation?.let {
            Text(stringResource(R.string.download_source, it.source), modifier = Modifier.padding(16.dp, 4.dp))
            Text(stringResource(R.string.download_transfer_size, it.transferBytes.megabytes()), modifier = Modifier.padding(16.dp, 4.dp))
            Text(stringResource(R.string.download_required_space, it.requiredFreeSpaceBytes.megabytes()), modifier = Modifier.padding(16.dp, 4.dp))
            if (it.requiredFreeSpaceBytes > it.transferBytes) {
                Text(stringResource(R.string.download_compressed_space_explanation), modifier = Modifier.padding(16.dp, 4.dp))
            }
            Text(
                stringResource(if (it.cellular) R.string.download_network_cellular else R.string.download_network_not_cellular),
                modifier = Modifier.padding(16.dp, 4.dp)
            )
            if (!it.hasEnoughSpace) {
                Text(
                    stringResource(R.string.download_insufficient_space, it.availableBytes.megabytes()),
                    modifier = Modifier.padding(16.dp, 4.dp),
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        models.forEach { ModelItem(it, showProgress = false) }

        Spacer(modifier = Modifier.height(8.dp))

        onDiscard?.let {
            Button(onClick = it, modifier = Modifier.padding(8.dp)) {
                Text(stringResource(R.string.download_discard_partial))
            }
        }

        Row {
            Button(
                onClick = onCancel, colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                ), modifier = Modifier
                    .padding(8.dp)
                    .weight(1.0f)
            ) {
                Text(stringResource(R.string.cancel))
            }
            Button(
                onClick = onContinue,
                enabled = confirmation?.hasEnoughSpace != false,
                modifier = Modifier
                    .padding(8.dp)
                    .weight(1.5f)
            ) {
                Text(stringResource(R.string.continue_))
            }
        }
    }
}

@Composable
@Preview(showBackground = true)
fun DownloadScreen(models: List<ModelInfo> = EXAMPLE_MODELS, onRetry: (() -> Unit)? = null,
                   activationPending: Boolean = false) {
    val finishedCount = models.count { it.finished }
    val installing = models.firstOrNull { it.verifying && !it.finished }
    val knownSizeProgress = if (activationPending) null else if (installing != null) installing.installationProgress else {
        val totalSize = models.sumOf { it.size }
        if (totalSize > 0L) {
            val downloaded = models.sumOf {
                (it.size.toDouble() * if (it.finished) 1.0 else it.progress.toDouble()).toLong()
            }
            downloaded.toFloat() / totalSize.toFloat()
        } else {
            finishedCount.toFloat() / max(models.size, 1).toFloat()
        }
    }

    ScrollableList {
        ScreenTitle(stringResource(R.string.download_progress))
        if (models.any { it.error }) {
            Text(
                models.mapNotNull { it.errorMessage }.distinct().joinToString("\n")
                    .ifEmpty { stringResource(R.string.download_failed) },
                modifier = Modifier.padding(16.dp, 0.dp),
                style = Typography.bodyMedium
            )
        } else {
            Text(
                if (activationPending) "Finishing installation; any active dictation or comparison must finish first." else
                    installing?.installationProgress?.let { stringResource(R.string.download_installing, (it * 100).toInt().coerceAtMost(99)) } ?:
                    stringResource(if (models.any { it.verifying }) R.string.download_verifying else R.string.download_in_progress),
                modifier = Modifier.padding(16.dp, 0.dp),
                style = Typography.bodyMedium
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (installing == null && !activationPending) Text(
            pluralStringResource(R.plurals.download_file_count, models.size, finishedCount, models.size),
            modifier = Modifier.padding(16.dp, 0.dp),
            style = Typography.bodySmall,
            color = MaterialTheme.colorScheme.outline
        )

        if (knownSizeProgress == null) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp, 8.dp)
            )
        } else {
            LinearProgressIndicator(
                progress = knownSizeProgress.coerceIn(0.0f, 1.0f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp, 8.dp)
            )
        }

        models.forEach { ModelItem(it, showProgress = true) }
        if (models.any { it.error } && onRetry != null) {
            Button(onClick = onRetry, modifier = Modifier.padding(16.dp, 8.dp)) {
                Text(stringResource(R.string.download_retry))
            }
        }
    }
}

class DownloadActivity : ComponentActivity() {
    internal companion object {
        /** Lets a device test install a model that is not in the catalogue. */
        @Volatile var testModel: RecognitionModel? = null
    }

    private var diagnosticDownload: DiagnosticSession? = null
    private var downloadStartedMs = 0L
    private var managedModel: RecognitionModel? = null
    private val modelLifecycle by lazy {
        RecognitionModelLifecycle.create(filesDir, BuildConfig.BUNDLE_PARAKEET_MODEL)
    }
    private lateinit var modelsToDownload: List<ModelInfo>
    private lateinit var allRequestedFiles: List<ModelInfo>
    private val httpClient = OkHttpClient()
    private var isDownloading by mutableStateOf(false)
    private var activationPending by mutableStateOf(false)
    private var completionMarker: File? = null
    private var confirmation: DownloadConfirmation? = null
    private var archiveToDownload: ModelInfo? = null
    private var archiveRoot: String? = null

    private fun updateContent() {
        setContent {
            val keepAwake = isDownloading && modelsToDownload.none { it.error }
            DisposableEffect(keepAwake) {
                if (keepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
            UixThemeAuto {
                // A surface container using the 'background' color from the theme
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    if (isDownloading) {
                        DownloadScreen(models = modelsToDownload,
                            onRetry = { retryDownloads() }, activationPending = activationPending)
                    } else {
                        DownloadPrompt(
                            onContinue = { startDownload() },
                            onCancel = { cancel() },
                            models = modelsToDownload,
                            confirmation = confirmation,
                            onDiscard = if (hasPartialDownload) ({ discardPartialDownload() }) else null
                        )
                    }
                }
            }
        }
    }

    private var reservingSpace = false
    private var hasPartialDownload = false

    private fun discardPartialDownload() {
        if (reservingSpace) return
        reservingSpace = true
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                managedModel?.let { deletePartialDownloads(filesDir, it) }
                    ?: modelDownloadMutex.withLock { allRequestedFiles.forEach { deletePartialFiles(it.targetFile) } }
            }
            recreate()
        }
    }

    private fun startDownload() {
        if (confirmation?.hasEnoughSpace == false || reservingSpace) return
        lifecycleScope.launch {
            // Free clearable cache first when the files only fit after Android clears it.
            confirmation?.requiredFreeSpaceBytes?.let { required ->
                reservingSpace = true
                try {
                    withContext(Dispatchers.IO) { reserveBytes(filesDir, required) }
                } finally {
                    reservingSpace = false
                }
            }
            // The user may have cancelled while Android was clearing cache.
            if (isFinishing || isDestroyed) return@launch
            startConfirmedDownload()
        }
    }

    internal fun startBenchmarkDownload(): Boolean {
        check(BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_PRESERVE_MODEL_SELECTION, false))
        if (!::modelsToDownload.isInitialized || isDownloading || confirmation?.hasEnoughSpace == false) return false
        startDownload()
        return true
    }

    internal fun benchmarkDownloadFailed(): Boolean =
        ::modelsToDownload.isInitialized && modelsToDownload.any { it.error }

    private fun startConfirmedDownload() {
        diagnosticDownload?.end(DiagnosticEvent.DOWNLOAD_CANCELLED)
        diagnosticDownload = AppDiagnostics.session(managedModel?.id ?: if (
            intent.getBooleanExtra(EXTRA_ENABLE_S1_MINI_AFTER_DOWNLOAD, false)) "s1_mini" else "whisper_ggml")
        downloadStartedMs = SystemClock.elapsedRealtime()
        diagnosticDownload?.event(DiagnosticEvent.DOWNLOAD_STARTED,
            mapOf(DiagnosticMetric.FILE_COUNT to allRequestedFiles.size.toLong()))
        completionMarker?.delete()
        isDownloading = true

        archiveToDownload?.let {
            downloadArchive(it)
            return
        }

        if (modelsToDownload.isEmpty()) {
            downloadsFinished()
            return
        }

        modelsToDownload.forEach { downloadFile(it) }
    }

    private fun retryDownloads() {
        archiveToDownload?.let {
            if (it.error) downloadArchive(it)
            return
        }
        modelsToDownload.filter { it.error }.forEach { downloadFile(it) }
    }

    private fun downloadFile(model: ModelInfo) {
        // Clear failure synchronously so repeated taps cannot enqueue duplicate retries.
        model.error = false
        model.errorMessage = null
        model.finished = false
        model.restarted = false
        lifecycleScope.launch(Dispatchers.IO) {
            val lastUpdate = AtomicLong(0)
            val context = coroutineContext
            val packed = model.packed
            val transferSize = packed?.sizeBytes ?: requireNotNull(model.expectedSize)
            val progress: (Long) -> Unit = { downloaded ->
                context.ensureActive()
                val now = SystemClock.elapsedRealtime()
                val previous = lastUpdate.get()
                if (downloaded == transferSize ||
                    now - previous >= 250L && lastUpdate.compareAndSet(previous, now)) {
                    updateModelOnMain {
                        model.progress = downloaded.toFloat() / transferSize
                    }
                }
            }
            val restart: () -> Unit = { updateModelOnMain { model.restarted = true } }
            try {
                val size = requireNotNull(model.expectedSize)
                val hash = requireNotNull(model.sha256)
                val file = if (packed == null) model.targetFile else packedFile(model.targetFile)
                retryDownload(model::savedBytes, { ensureActive(); delay(2_000) }) {
                    downloadModelFile(httpClient, model.url, file, transferSize, packed?.sha256 ?: hash, restart, progress)
                }
                if (packed != null) unpackModelFile(file, model.targetFile, size, hash)
                ensureActive()
                markFinished(model)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                markError(model, when (downloadError(error)) {
                    DownloadError.NETWORK -> null
                    DownloadError.NO_SPACE -> noSpaceMessage()
                    DownloadError.OTHER -> getString(R.string.download_file_failed,
                        error.message ?: error.javaClass.simpleName)
                }, error = error)
            }
        }
    }

    private fun downloadArchive(model: ModelInfo) {
        model.error = false
        model.errorMessage = null
        model.verifying = false
        model.installationProgress = null
        model.finished = false
        model.restarted = false
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                modelDownloadMutex.withLock {
                    ensureActive()
                    if (allRequestedFiles.all { isValidTargetFile(it) }) {
                        markFinished(model)
                        return@withLock
                    }
                    val total = requireNotNull(model.expectedSize)
                    var lastUpdate = 0L
                    val context = coroutineContext
                    downloadModelArchive(
                        client = httpClient,
                        archive = RecognitionModelArtifact(model.name, model.url, total, requireNotNull(model.sha256)),
                        savedArchive = savedArchive(model),
                        targetDirectory = requireNotNull(allRequestedFiles.firstOrNull()?.targetFile?.parentFile),
                        archiveRoot = requireNotNull(archiveRoot),
                        onRestart = { updateModelOnMain { model.restarted = true } },
                        // Only the transfer is repeated, not the unpacking.
                        transfer = { attempt ->
                            retryDownload({ savedArchive(model).length() },
                                { context.ensureActive(); Thread.sleep(2_000) }, attempt)
                        },
                        onInstallationProgress = { progress ->
                            context.ensureActive()
                            val now = SystemClock.elapsedRealtime()
                            if (progress == 0f || progress == 1f || now - lastUpdate >= 250L) {
                                lastUpdate = now
                                updateModelOnMain { model.verifying = true; model.installationProgress = progress }
                            }
                        },
                        artifacts = allRequestedFiles.map {
                            RecognitionModelArtifact(it.name, it.url, requireNotNull(it.expectedSize), requireNotNull(it.sha256))
                        }
                    ) { downloaded ->
                        ensureActive()
                        val now = SystemClock.elapsedRealtime()
                        if (downloaded == total || now - lastUpdate >= 250L) {
                            lastUpdate = now
                            updateModelOnMain {
                                model.progress = downloaded.toFloat() / total
                                model.verifying = downloaded == total
                            }
                        }
                    }
                    ensureActive()
                    updateModelOnMain { model.installationProgress = null }
                    markFinished(model)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                Log.e("DownloadActivity", "Model download failed (${DiagnosticFailure.from(error).kind})")
                markError(model, if (downloadError(error) == DownloadError.NO_SPACE) noSpaceMessage() else
                    getString(R.string.download_archive_failed, error.message ?: error.javaClass.simpleName),
                    error = error)
            }
        }
    }

    private fun noSpaceMessage() =
        getString(R.string.download_insufficient_space, usableBytes(filesDir).megabytes())

    private fun savedArchive(model: ModelInfo) = savedArchiveFile(filesDir, requireNotNull(model.sha256))

    private fun updateModelOnMain(update: () -> Unit) {
        lifecycleScope.launch(Dispatchers.Main) {
            update()
        }
    }

    private fun markError(model: ModelInfo, message: String? = null, error: Throwable? = null, code: Int = 0) {
        RecognitionModelLifecycle.publishChange()
        // The UI's message can contain URLs or file paths; never include it in a standard report.
        diagnosticDownload?.event(DiagnosticEvent.DOWNLOAD_FAILED,
            mapOf(DiagnosticMetric.ERROR_CODE to code.toLong()) +
                listOfNotNull(model.expectedSize?.let { DiagnosticMetric.EXPECTED_BYTES to it }).toMap(), error = error)
        updateModelOnMain {
            model.errorMessage = message
            model.error = true
        }
    }

    private fun markFinished(model: ModelInfo) {
        updateModelOnMain {
            model.finished = true
            model.progress = 1.0f

            if (modelsToDownload.all { it.finished }) {
                downloadsFinished()
            }
        }
    }

    private fun isValidTargetFile(model: ModelInfo): Boolean =
        validModelFile(model.targetFile, model.expectedSize, model.sha256)

    override fun onDestroy() {
        RecognitionModelLifecycle.publishChange()
        // Cancel first: the interrupted reads below must not count as failures.
        lifecycleScope.cancel()
        httpClient.dispatcher.cancelAll()
        diagnosticDownload?.end(DiagnosticEvent.DOWNLOAD_CANCELLED)
        super.onDestroy()
    }

    private fun cancel() {
        RecognitionModelLifecycle.publishChange()
        val returnIntent = Intent()
        setResult(RESULT_CANCELED, returnIntent)
        finish()
    }

    private fun downloadsFinished() {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    managedModel?.let { model ->
                        withContext(Dispatchers.Main) { activationPending = true }
                        modelLifecycle.activateInstallation(model) { selection ->
                            if (!intent.getBooleanExtra(EXTRA_PRESERVE_MODEL_SELECTION, false)) updateRecognitionModelSelection(selection)
                        }
                    } ?: run {
                        check(allRequestedFiles.all { isValidTargetFile(it) }) {
                            "Downloaded model files failed validation"
                        }
                        completionMarker?.let { marker ->
                            marker.parentFile?.mkdirs()
                            marker.writeText("${S1MiniModel.ID}@${S1MiniModel.VERSION}")
                        }
                    }
                    archiveToDownload?.let { savedArchive(it).delete() }
                }
                finishSuccessfulDownload()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                activationPending = false
                if (modelsToDownload.isEmpty()) {
                    modelsToDownload = archiveToDownload?.let { listOf(it) } ?: allRequestedFiles
                }
                diagnosticDownload?.event(DiagnosticEvent.DOWNLOAD_FAILED, error = error)
                modelsToDownload.forEach {
                    it.finished = false
                    it.error = true
                    it.errorMessage = error.message
                }
                isDownloading = true
                updateContent()
            }
        }
    }

    private fun finishSuccessfulDownload() {
        diagnosticDownload?.event(DiagnosticEvent.DOWNLOAD_FINISHED, mapOf(
            DiagnosticMetric.DURATION_MS to SystemClock.elapsedRealtime() - downloadStartedMs) +
            if (allRequestedFiles.all { it.expectedSize != null }) mapOf(
                DiagnosticMetric.EXPECTED_BYTES to allRequestedFiles.sumOf { it.expectedSize!! }) else emptyMap())
        diagnosticDownload = null
        if (intent.getBooleanExtra(EXTRA_ENABLE_S1_MINI_AFTER_DOWNLOAD, false)) {
            setSettingBlocking(S1_MINI_ENABLED.key, true)
        }
        setResult(RESULT_OK, Intent())
        finish()
    }

    private fun modelDownloadRequests(model: RecognitionModel): List<ModelInfo> {
        val targetDir = managedModel?.let(modelLifecycle::downloadDirectory)
            ?: File(filesDir, model.directoryName)
        targetDir.mkdirs()
        completionMarker = File(targetDir, model.completionMarker)

        model.archive?.let { archive ->
            archiveRoot = model.archiveRoot
            archiveToDownload = ModelInfo(
                name = archive.name,
                url = archive.url,
                sha256 = archive.sha256,
                expectedSize = archive.sizeBytes,
                size = archive.sizeBytes
            )
        }

        return model.artifacts.map {
            ModelInfo(
                name = it.name,
                url = it.url,
                targetFile = File(targetDir, it.name),
                sha256 = it.sha256,
                expectedSize = it.sizeBytes,
                packed = it.packed,
                size = it.transferBytes
            )
        }
    }

    private fun legacyDownloadRequests(): List<ModelInfo> {
        val models = intent.getStringArrayListExtra("models")
            ?: throw IllegalStateException("intent extra `models` must be specified for DownloadActivity")

        return models.map {
            val model = requireNotNull(whisperModel(it)) { "Unknown Whisper model" }
            ModelInfo(
                name = it,
                url = "https://voiceinput.futo.org/VoiceInput/${it}",
                targetFile = File(filesDir, it),
                sha256 = model.ggml.digest,
                expectedSize = model.sizeBytes,
                size = model.sizeBytes
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A running download or installation keeps going; a prompt or a stopped failure is replaced.
        if (!isDownloading || modelsToDownload.any { it.error } &&
            modelsToDownload.all { it.error || it.finished }) {
            setIntent(intent)
            recreate()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Only the id travels, so a restored activity uses the manifest of the installed app version.
        val id = intent.getStringExtra(EXTRA_MODEL_ID)
        val model = id?.let { requestedModel(it, listOfNotNull(testModel)) }
        if (id != null && model == null) {
            finish()
            return
        }
        managedModel = model?.takeUnless { it.id == S1MiniModel.ID }
        allRequestedFiles = model?.let(::modelDownloadRequests) ?: legacyDownloadRequests()
        val transferBytes = archiveToDownload?.expectedSize ?: allRequestedFiles.sumOf { it.size }
        confirmation = DownloadConfirmation(
            source = model?.source ?: "voiceinput.futo.org",
            transferBytes = transferBytes,
            requiredFreeSpaceBytes = ((model?.requiredFreeSpaceBytes ?: transferBytes) -
                (archiveToDownload?.let { savedArchive(it).length().coerceAtMost(transferBytes) } ?: 0L))
                .coerceAtLeast(0L),
            // Cheap first value; the IO block below adds clearable cache.
            availableBytes = usableBytes(filesDir),
            cellular = isCellularNetwork()
        )
        // Hashing files that are already here can take a while.
        setContent {
            UixThemeAuto {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column { LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp)) }
                }
            }
        }
        lifecycleScope.launch {
            modelsToDownload = withContext(Dispatchers.IO) {
                if (modelDownloadMutex.tryLock()) {
                    try {
                        removeStaleDownloads(filesDir, RecognitionModelCatalog.models + S1MiniModel.model)
                    } finally {
                        modelDownloadMutex.unlock()
                    }
                }
                val incomplete = incompleteDownloads(allRequestedFiles, ::isValidTargetFile)
                val archive = archiveToDownload
                if (archive == null) {
                    val partial = incomplete.sumOf { it.savedBytes() }
                    val complete = allRequestedFiles.filter { it !in incomplete }.sumOf { it.spaceBytes }
                    // Complete files of a managed model wait in staging; other ones are installed.
                    hasPartialDownload = partial > 0 || managedModel != null && incomplete.isNotEmpty() && complete > 0
                    confirmation = confirmation?.let {
                        it.copy(requiredFreeSpaceBytes = (it.requiredFreeSpaceBytes - partial - complete).coerceAtLeast(0L),
                            availableBytes = allocatableBytes(filesDir))
                    }
                } else {
                    hasPartialDownload = incomplete.isNotEmpty() && savedArchive(archive).length() > 0
                    // Unpacking first removes what an interrupted one left.
                    val unpacked = if (incomplete.isEmpty()) 0L else allRequestedFiles.sumOf { it.targetFile.length() }
                    confirmation = confirmation?.let {
                        it.copy(requiredFreeSpaceBytes = (it.requiredFreeSpaceBytes - unpacked).coerceAtLeast(0L),
                            availableBytes = allocatableBytes(filesDir))
                    }
                }
                if (archiveToDownload != null && incomplete.isNotEmpty()) {
                    listOf(requireNotNull(archiveToDownload))
                } else {
                    incomplete
                }
            }
            if (modelsToDownload.isEmpty()) {
                // Everything is already here and only needs installing.
                isDownloading = true
                updateContent()
                downloadsFinished()
                return@launch
            }

            isDownloading = false
            updateContent()
        }
    }

    private fun isCellularNetwork(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java)
        val network = manager.activeNetwork ?: return false
        return manager.getNetworkCapabilities(network)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    }
}
