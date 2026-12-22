package org.futo.voiceinput.recognition

import android.content.Context
import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.futo.voiceinput.backend.SpeechBackend
import org.futo.voiceinput.settings.ASR4ALL_VARIANT
import org.futo.voiceinput.settings.NEMOTRON_PROFILE
import org.futo.voiceinput.settings.SPEECH_BACKEND
import org.futo.voiceinput.settings.SpeechBackendType
import org.futo.voiceinput.settings.toSpeechBackendType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecognitionModelLifecycleTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun defaultSelectionIncludesAsr4allAndPreservesExplicitModels() {
        assertEquals("asr4all", SPEECH_BACKEND.default)
        assertEquals(SpeechBackendType.Asr4all, "unknown".toSpeechBackendType())
        assertEquals(SpeechBackendType.Asr4all, "moonshine".toSpeechBackendType())
        val lifecycle = RecognitionModelLifecycle.create(temporaryFolder.root, parakeetBundled = false)
        val readiness = requireNotNull(lifecycle.readiness(RecognitionModelSelection(SPEECH_BACKEND.default)))
        assertEquals("asr4all-m", readiness.model.id)
        assertTrue(readiness.isReady)
        assertTrue(lifecycle.isIncluded(readiness.model))
        assertEquals("orukeet-v0.1.0", lifecycle.readiness(RecognitionModelSelection("orukeet"))?.model?.id)
        assertFalse(requireNotNull(lifecycle.readiness(RecognitionModelSelection("orukeet"))).isReady)
    }

    @Test
    fun includedDefaultCannotBeDeletedEvenWhenAnotherModelIsSelected() = runBlocking {
        val lifecycle = RecognitionModelLifecycle.create(temporaryFolder.root, false)
        val bundled = org.futo.voiceinput.asr4all.Asr4allModels.bundled
        val failure = runCatching { lifecycle.delete(bundled, "orukeet-v0.1.0") }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertTrue(lifecycle.isReady(bundled))
        assertTrue(requireNotNull(org.futo.voiceinput.settings.pages.presentRecognitionModel(bundled, true, false)
            .fields.toMap()["Download size"]).contains("Included"))
    }

    @Test
    fun selectedManagedModelsUseTheSameValidatedReadinessCheck() {
        val models = listOf(
            model("asr4all", "m"),
            model("nemotron", "balanced"),
            model("parakeet", null),
            model("orukeet", null),
            model("cohere", null),
            model("parakeet_unified", null)
        )
        val lifecycle = RecognitionModelLifecycle(
            RecognitionModelStore(temporaryFolder.root),
            models
        )
        val selections = listOf(
            RecognitionModelSelection("asr4all", "m"),
            RecognitionModelSelection("nemotron", "balanced"),
            RecognitionModelSelection("parakeet"),
            RecognitionModelSelection("orukeet"),
            RecognitionModelSelection("cohere"),
            RecognitionModelSelection("parakeet_unified")
        )

        selections.forEachIndexed { index, selection ->
            val missing = requireNotNull(lifecycle.readiness(selection))
            assertEquals(models[index], missing.model)
            assertFalse(missing.isReady)

            install(models[index])
            assertTrue(
                requireNotNull(lifecycle.readiness(selection)).isReady
            )

            File(temporaryFolder.root, "${models[index].directoryName}/model.bin").writeText("bad")
            assertFalse(
                requireNotNull(lifecycle.readiness(selection)).isReady
            )
        }
    }

    @Test
    fun bundledModelIsReadyWithoutDownloadedArtifacts() {
        val model = model("parakeet", null)
        val lifecycle = RecognitionModelLifecycle(
            RecognitionModelStore(temporaryFolder.root),
            listOf(model),
            isBundled = { it.id == model.id }
        )

        assertTrue(
            requireNotNull(lifecycle.readiness(RecognitionModelSelection("parakeet"))).isReady
        )
    }

    @Test
    fun bundledParakeetDoesNotMakeOrukeetReady() {
        val lifecycle = RecognitionModelLifecycle.create(temporaryFolder.root, parakeetBundled = true)
        assertTrue(requireNotNull(lifecycle.readiness(RecognitionModelSelection("parakeet"))).isReady)
        val readiness = requireNotNull(lifecycle.readiness(RecognitionModelSelection("orukeet")))
        assertEquals("orukeet-v0.1.0", readiness.model.id)
        assertFalse(readiness.isReady)
        assertEquals(RecognitionModelSelection("orukeet"), lifecycle.selectionFor(readiness.model))
    }

    @Test
    fun modelSelectionCarriesOnlyItsRuntimeVariant() {
        val lifecycle = RecognitionModelLifecycle(
            RecognitionModelStore(temporaryFolder.root),
            emptyList()
        )

        assertEquals(
            RecognitionModelSelection("asr4all", "m"),
            lifecycle.selectionFor(model("asr4all", "m"))
        )
        assertEquals(
            RecognitionModelSelection("nemotron", "balanced"),
            lifecycle.selectionFor(model("nemotron", "balanced"))
        )
        assertEquals(
            RecognitionModelSelection("parakeet"),
            lifecycle.selectionFor(model("parakeet", null))
        )
    }

    @Test
    fun everyCatalogVariantRoundTripsThroughProductionSelectionAndReadiness() {
        val lifecycle = RecognitionModelLifecycle.create(temporaryFolder.root, parakeetBundled = false)
        RecognitionModelCatalog.models.forEach { model ->
            val selection = lifecycle.selectionFor(model)
            assertEquals(model, requireNotNull(lifecycle.readiness(selection)).model)
            assertEquals(model.runtimeId, selection.runtimeId)
            assertEquals(model.variantId, selection.variantId)
        }
    }

    @Test
    fun everyCatalogModelIsReadBackFromTheSettingsItWasSavedIn() {
        val lifecycle = RecognitionModelLifecycle.create(temporaryFolder.root, parakeetBundled = false)
        RecognitionModelCatalog.models.forEach { model ->
            val settings = mutablePreferencesOf()
            settings.setRecognitionModelSelection(lifecycle.selectionFor(model))
            assertEquals(model, lifecycle.readiness(settings.recognitionModelSelection())?.model)
        }
    }

    @Test
    fun savedVariantsStayInTheirOwnSettings() {
        assertEquals(RecognitionModelSelection("asr4all", ASR4ALL_VARIANT.default),
            mutablePreferencesOf().recognitionModelSelection())

        val settings = mutablePreferencesOf(SPEECH_BACKEND.key to "nemotron",
            NEMOTRON_PROFILE.key to "saved-profile", ASR4ALL_VARIANT.key to "s")
        assertEquals(RecognitionModelSelection("nemotron", "saved-profile"), settings.recognitionModelSelection())

        settings.setRecognitionModelSelection(RecognitionModelSelection("orukeet"))
        assertEquals(RecognitionModelSelection("orukeet"), settings.recognitionModelSelection())
        settings.setRecognitionModelSelection(RecognitionModelSelection("asr4all", "m"))
        assertEquals("m", settings[ASR4ALL_VARIANT.key])
        assertEquals("saved-profile", settings[NEMOTRON_PROFILE.key])
    }

    @Test
    fun onlyDamagedFilesNeedRepairAfterAFailedLoad() = runBlocking {
        val model = model("orukeet", null)
        install(model)
        val lifecycle = RecognitionModelLifecycle(RecognitionModelStore(temporaryFolder.root), listOf(model))
        val selection = RecognitionModelSelection("orukeet")
        suspend fun failToLoad() = assertTrue(runCatching {
            lifecycle.acquireRuntime(selection) { error("load failed") }
        }.isFailure)

        failToLoad()
        assertTrue(requireNotNull(lifecycle.readiness(selection)).isReady)

        // Same size, so only the hash shows the damage.
        File(temporaryFolder.root, "${model.directoryName}/model.bin").writeText("wrong")
        failToLoad()
        val readiness = requireNotNull(lifecycle.readiness(selection))
        assertFalse(readiness.isReady)
        assertEquals(RecognitionModelRepairReason.INVALID_OR_INCOMPATIBLE, readiness.repairReason)
    }

    @Test
    fun sessionStartsWhileAModelLoadsAndStillProtectsItsModel() = runBlocking {
        val model = model("orukeet", null)
        install(model)
        val lifecycle = RecognitionModelLifecycle(RecognitionModelStore(temporaryFolder.root), listOf(model))
        val finishLoad = CompletableDeferred<Unit>()
        val backend = FailingBackend()
        val loading = launch(start = CoroutineStart.UNDISPATCHED) {
            lifecycle.acquireRuntime(RecognitionModelSelection("orukeet")) { finishLoad.await(); backend }
        }
        try {
            val session = withTimeout(5_000) { lifecycle.acquireSession(model) }
            finishLoad.complete(Unit)
            loading.join()
            lifecycle.releaseRuntime(backend) {}
            assertTrue(runCatching { lifecycle.delete(model, null) }.exceptionOrNull() is IllegalStateException)
            assertTrue(lifecycle.isReady(model))
            session.close()
            lifecycle.delete(model, null)
            assertFalse(lifecycle.isReady(model))
        } finally { finishLoad.complete(Unit) }
    }

    @Test
    fun cancelledReleaseStillForgetsTheRuntime() = runBlocking {
        val model = model("orukeet", null)
        install(model)
        val lifecycle = RecognitionModelLifecycle(RecognitionModelStore(temporaryFolder.root), listOf(model))
        val backend = lifecycle.acquireRuntime(RecognitionModelSelection("orukeet")) { FailingBackend() }
        launch {
            coroutineContext[Job]!!.cancel()
            lifecycle.release(backend)
        }.join()
        assertTrue((backend as FailingBackend).closed)
        lifecycle.delete(model, null)
        assertFalse(lifecycle.isReady(model))
    }

    @Test
    fun failedBackendLoadClosesTheBackend() = runBlocking {
        val backend = FailingBackend()

        val failure = runCatching {
            backend.loadOrCloseOnFailure { error("load failed") }
        }.exceptionOrNull()

        assertTrue(backend.closed)
        assertEquals("load failed", failure?.message)
    }

    private fun install(model: RecognitionModel) {
        val directory = File(temporaryFolder.root, model.directoryName).apply { mkdirs() }
        File(directory, "model.bin").writeText("valid")
        File(directory, model.completionMarker).writeText("${model.id}@${model.version}")
    }

    private fun model(runtimeId: String, variantId: String?) = RecognitionModel(
        id = "$runtimeId-${variantId ?: "default"}",
        version = "1",
        runtimeId = runtimeId,
        variantId = variantId,
        directoryName = "$runtimeId-${variantId ?: "default"}",
        source = "Test",
        displayName = runtimeId,
        description = "Test model",
        transcription = TranscriptionBehavior.LIVE,
        recognitionLanguages = "English",
        performanceClass = PerformanceClass.LIGHT,
        artifacts = listOf(
            RecognitionModelArtifact(
                name = "model.bin",
                url = "https://example.com/model.bin",
                sizeBytes = 5,
                sha256 = "ec654fac9599f62e79e2706abef23dfb7c07c08185aa86db4d8695f0b718d1b3"
            )
        )
    )

    private class FailingBackend : SpeechBackend {
        var closed = false

        override suspend fun load(context: Context) = error("unused")
        override suspend fun transcribe(samples: FloatArray) = ""
        override suspend fun close() {
            closed = true
        }
    }
}
