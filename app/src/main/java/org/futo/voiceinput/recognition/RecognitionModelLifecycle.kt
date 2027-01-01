package org.futo.voiceinput.recognition

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.futo.voiceinput.WhisperGGMLBackend
import org.futo.voiceinput.asr4all.Asr4allModels
import org.futo.voiceinput.backend.SpeechBackend
import org.futo.voiceinput.diagnostics.AppDiagnostics
import org.futo.voiceinput.diagnostics.DiagnosticConfiguration
import org.futo.voiceinput.diagnostics.DiagnosticEvent
import org.futo.voiceinput.diagnostics.DiagnosticMetric
import org.futo.voiceinput.ml.RunState
import org.futo.voiceinput.parakeet.ParakeetEngineManager
import org.futo.voiceinput.parakeet.WARM_PARAKEET_RUNTIMES
import org.futo.voiceinput.parakeet.releaseParakeetArtifacts
import org.futo.voiceinput.parakeet.releaseParakeetRuntime
import org.futo.voiceinput.settings.ASR4ALL_VARIANT
import org.futo.voiceinput.settings.NEMOTRON_PROFILE
import org.futo.voiceinput.settings.SLOVAK_MODEL
import org.futo.voiceinput.settings.SPEECH_BACKEND
import org.futo.voiceinput.settings.SpeechBackendType
import org.futo.voiceinput.settings.dataStore
import org.futo.voiceinput.settings.getSetting
import org.futo.voiceinput.settings.toSpeechBackendType
import java.io.File

data class RecognitionModelSelection(
    val runtimeId: String,
    /** Only for engines with variants (Nemotron, ASR4ALL). */
    val variantId: String? = null
)

enum class RecognitionModelRepairReason { MISSING, INVALID_OR_INCOMPATIBLE }

data class RecognitionModelReadiness(
    val model: RecognitionModel,
    val isReady: Boolean,
    val repairReason: RecognitionModelRepairReason? = null
) {
    val installedModel get() = model.takeIf { isReady }
}

data class RecognitionRuntimeCallbacks(
    val onStatusUpdate: (RunState) -> Unit,
    val onPartialDecode: (String) -> Unit,
    val forceLanguageProvider: () -> String?,
    /** False while dictating into a private field: no personal vocabulary prompt (Whisper). */
    val personalVocabularyAllowed: () -> Boolean = { true }
)

class RecognitionModelLifecycle(
    private val store: RecognitionModelStore,
    private val models: List<RecognitionModel> = RecognitionModelCatalog.models,
    private val isBundled: (RecognitionModel) -> Boolean = { false }
) {
    /** The installed ones of [LanguageRouting.ROUTED_RUNTIMES]. */
    fun installedRoutes(): Set<String> = LanguageRouting.ROUTED_RUNTIMES.filter { runtime ->
        runCatching { readiness(RecognitionModelSelection(runtimeId = runtime))?.isReady == true }.getOrDefault(false)
    }.toSet()

    fun readiness(selection: RecognitionModelSelection): RecognitionModelReadiness? {
        val variantId = if (selection.runtimeId == "asr4all") Asr4allModels.selected(selection.variantId ?: "m").variantId
            else selection.variantId
        val model = models.firstOrNull {
            it.runtimeId == selection.runtimeId && it.variantId == variantId
        } ?: return null
        val ready = isReady(model)
        return RecognitionModelReadiness(
            model = model,
            isReady = ready,
            repairReason = if (ready) null else if (store.modelDirectory(model).exists())
                RecognitionModelRepairReason.INVALID_OR_INCOMPATIBLE else RecognitionModelRepairReason.MISSING
        )
    }

    fun isReady(model: RecognitionModel): Boolean = isBundled(model) || store.isInstalled(model)

    fun isIncluded(model: RecognitionModel): Boolean = isBundled(model)

    fun downloadDirectory(model: RecognitionModel): File = store.stagingDirectory(model)

    /** Does not wait for a model that is loading or closing: the microphone starts after this. */
    suspend fun acquireSession(model: RecognitionModel?): AutoCloseable = sessionMutex.withLock {
        check(!benchmarkOwned) { "Model comparison is running. Cancel it before dictation." }
        val token = Any()
        synchronized(activeSessions) { activeSessions[token] = model?.id ?: "whisper_ggml" }
        AutoCloseable {
            synchronized(activeSessions) { activeSessions.remove(token) }
            runtimeChanges.update { it + 1 }
        }
    }

    /** Whether a background preload of [selection]'s engine is allowed now: installed and no model comparison. */
    fun canPreload(selection: RecognitionModelSelection): Boolean =
        !benchmarkOwned && runCatching { readiness(selection)?.isReady == true }.getOrDefault(false)

    suspend fun acquireBenchmark(): AutoCloseable = runtimeMutex.withLock {
        sessionMutex.withLock {
            check(!benchmarkOwned && activeRuntimes.isEmpty() && synchronized(activeSessions) { activeSessions.isEmpty() }) {
                "Dictation or another comparison is active. Finish it before comparing models."
            }
            benchmarkOwned = true
        }
        // Owned first, so that no new preload starts while the engines close.
        try { ParakeetEngineManager.forceClose()
        } catch (failure: Throwable) {
            benchmarkOwned = false
            runtimeChanges.update { it + 1 }
            throw failure
        }
        AutoCloseable { benchmarkOwned = false; runtimeChanges.update { it + 1 } }
    }

    private fun modelInUse(model: RecognitionModel): Boolean =
        activeRuntimes.values.any { it == model.id } ||
            synchronized(activeSessions) { activeSessions.values.any { it == model.id } }

    suspend fun activateInstallation(model: RecognitionModel, updateSelection: (RecognitionModelSelection) -> Unit) {
        try {
            check(store.validateStaged(model)) { "Downloaded model failed validation" }
            publishChange()
            while (true) {
                val revision = runtimeChanges.value
                val activated = runtimeMutex.withLock {
                    sessionMutex.withLock {
                        currentCoroutineContext().ensureActive()
                        if (benchmarkOwned || modelInUse(model)) false else {
                            val wasInstalled = store.isInstalled(model)
                            releaseRuntimeArtifacts(model)
                            store.activateStaged(model)
                            if (!wasInstalled) updateSelection(selectionFor(model))
                            true
                        }
                    }
                }
                if (activated) break
                runtimeChanges.first { it != revision }
            }
        } catch (failure: Throwable) {
            recordOperationFailure(model, 1L, failure)
            throw failure
        } finally {
            publishChange()
        }
    }

    fun selectionFor(model: RecognitionModel) = model.selection()

    fun select(model: RecognitionModel, updateSelection: (RecognitionModelSelection) -> Unit) {
        check(!benchmarkOwned) { "Model comparison is running" }
        check(isReady(model)) { "${model.displayName} is not installed" }
        updateSelection(selectionFor(model))
        publishChange()
    }

    suspend fun delete(model: RecognitionModel, selectedModelId: String?) {
        check(!isBundled(model)) { "Included models cannot be deleted" }
        try {
            runtimeMutex.withLock {
                sessionMutex.withLock {
                    check(!benchmarkOwned) { "Model comparison is running" }
                    check(!modelInUse(model)) { "Model is in use by dictation" }
                    withContext(Dispatchers.IO) { store.delete(model, selectedModelId, ::releaseRuntimeArtifacts) }
                }
            }
        } catch (failure: Throwable) {
            recordOperationFailure(model, 2L, failure)
            throw failure
        } finally { publishChange() }
    }

    /** A failed load alone does not mean broken files: Repair downloads everything again. */
    private suspend fun invalidateIfDamaged(model: RecognitionModel) {
        try { withContext(Dispatchers.IO) { store.invalidateIfDamaged(model) }
        } catch (failure: Exception) {
            recordOperationFailure(model, 3L, failure)
        } finally { publishChange() }
    }

    private fun recordOperationFailure(model: RecognitionModel, operation: Long, error: Throwable) {
        if (error is CancellationException) return
        runCatching {
            AppDiagnostics.event(
                DiagnosticEvent.MODEL_OPERATION_FAILED, model = model.id,
                metrics = mapOf(DiagnosticMetric.OPERATION to operation),
                error = error, configuration = DiagnosticConfiguration(
                    runtime = model.runtimeId, modelVersion = model.version))
        }
    }

    private suspend fun releaseRuntimeArtifacts(model: RecognitionModel) {
        releaseParakeetArtifacts(model.runtimeId)
    }

    suspend fun load(
        context: Context,
        selection: RecognitionModelSelection,
        callbacks: RecognitionRuntimeCallbacks
    ): SpeechBackend = acquireRuntime(selection) {
        val runtime = selection.runtimeId.toSpeechBackendType()
        val warm = runtime.id in WARM_PARAKEET_RUNTIMES
        val backend = when {
            warm -> ParakeetEngineManager.acquire(context, runtime.id)
            runtime == SpeechBackendType.WhisperGGML -> WhisperGGMLBackend(
                callbacks.onStatusUpdate,
                callbacks.onPartialDecode,
                callbacks.forceLanguageProvider,
                personalVocabularyAllowed = callbacks.personalVocabularyAllowed
            )
            else -> managedRecognitionBackend(context, selection.copy(runtimeId = runtime.id))
        }
        if (!warm) {
            // Free the warm Parakeet engines before another model needs the memory.
            WARM_PARAKEET_RUNTIMES.forEach { warmRuntime ->
                if (models.none { it.runtimeId == warmRuntime && modelInUse(it) }) releaseParakeetArtifacts(warmRuntime)
            }
            backend.loadOrCloseOnFailure { load(context) }
        }
        backend
    }

    internal suspend fun acquireRuntime(
        selection: RecognitionModelSelection,
        preserveInstallation: Boolean = false,
        load: suspend (RecognitionModelReadiness?) -> SpeechBackend
    ): SpeechBackend = runtimeMutex.withLock {
        check(!benchmarkOwned) { "Model comparison is running. Cancel it before dictation." }
        val readiness = readiness(selection)
        val backend = try {
            load(readiness)
        } catch (failure: Exception) {
            if (!preserveInstallation && failure !is CancellationException) {
                readiness?.installedModel?.takeUnless(isBundled)?.let { invalidateIfDamaged(it) }
            }
            throw failure
        }
        readiness?.model?.id?.let { activeRuntimes[backend] = it }
        backend
    }

    /** Not cancellable: a closed backend that stayed in [activeRuntimes] would block its model for good. */
    internal suspend fun releaseRuntime(backend: SpeechBackend, close: suspend () -> Unit): Unit = withContext(NonCancellable) {
        runtimeMutex.withLock {
            try {
                close()
                activeRuntimes.remove(backend)
                Unit
            } finally { runtimeChanges.update { it + 1 } }
        }
    }

    suspend fun release(
        backend: SpeechBackend,
        keepWarm: Boolean = false,
        timeoutMs: Long = 0L
    ) = releaseRuntime(backend) {
        if (!releaseParakeetRuntime(backend, keepWarm, timeoutMs)) backend.close()
    }

    companion object {
        @Volatile private var benchmarkOwned = false
        private val runtimeMutex = Mutex()
        /** Guards the start of a session. Whoever needs both takes [runtimeMutex] first. */
        private val sessionMutex = Mutex()
        private val activeRuntimes = mutableMapOf<SpeechBackend, String>()
        private val activeSessions = mutableMapOf<Any, String>()
        private val runtimeChanges = MutableStateFlow(0L)
        private val changes = MutableStateFlow(0L)
        val invalidations = changes.asStateFlow()
        fun publishChange() { changes.update { it + 1 } }

        fun create(rootDirectory: File, parakeetBundled: Boolean) = RecognitionModelLifecycle(
            store = RecognitionModelStore(rootDirectory),
            isBundled = { it == Asr4allModels.bundled ||
                (parakeetBundled && it.runtimeId == "parakeet") }
        )
    }
}

internal suspend fun SpeechBackend.loadOrCloseOnFailure(
    load: suspend SpeechBackend.() -> Unit
) {
    try {
        load()
    } catch (failure: Throwable) {
        try {
            withContext(NonCancellable) { close() }
        } catch (closeFailure: Throwable) {
            failure.addSuppressed(closeFailure)
        }
        throw failure
    }
}

/** The setting with the chosen variant, for engines that have variants. */
private fun variantSetting(runtimeId: String) = when (runtimeId.toSpeechBackendType()) {
    SpeechBackendType.Nemotron -> NEMOTRON_PROFILE
    SpeechBackendType.Asr4all -> ASR4ALL_VARIANT
    else -> null
}

internal fun Preferences.recognitionModelSelection(): RecognitionModelSelection {
    val runtimeId = this[SPEECH_BACKEND.key] ?: SPEECH_BACKEND.default
    return RecognitionModelSelection(runtimeId, variantSetting(runtimeId)?.let { this[it.key] ?: it.default })
}

internal fun MutablePreferences.setRecognitionModelSelection(selection: RecognitionModelSelection) {
    this[SPEECH_BACKEND.key] = selection.runtimeId
    selection.variantId?.let { variant -> variantSetting(selection.runtimeId)?.let { this[it.key] = variant } }
}

/** What [LanguageRouting] may choose from: the installed models, with only the chosen Slovak one. */
suspend fun Context.languageRoutes(lifecycle: RecognitionModelLifecycle): Set<String> =
    LanguageRouting.withChosenSlovak(lifecycle.installedRoutes(), getSetting(SLOVAK_MODEL))

suspend fun Context.savedRecognitionModelSelection(): RecognitionModelSelection =
    dataStore.data.first().recognitionModelSelection()

fun Context.updateRecognitionModelSelection(selection: RecognitionModelSelection) {
    runBlocking { dataStore.edit { it.setRecognitionModelSelection(selection) } }
}
