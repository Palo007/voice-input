package org.futo.voiceinput.recognition

import org.futo.voiceinput.parakeet.OrukeetModel
import org.futo.voiceinput.parakeet.ParakeetModel
import org.futo.voiceinput.parakeet.ParakeetSlovakModel
import org.futo.voiceinput.parakeet.ParakeetUltraModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import org.futo.voiceinput.tinyasr.TinyAsrModels
import java.io.RandomAccessFile

class RecognitionModelCatalogTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun catalogHasCompleteImmutableManifests() {
        val models = RecognitionModelCatalog.models

        assertEquals(15, RecognitionModelCatalog.cards.size)
        assertTrue(models.isNotEmpty())
        models.forEach { model ->
            assertTrue(model.version.isNotBlank())
            assertTrue(model.artifacts.isNotEmpty())
            assertEquals(model.archive?.sizeBytes ?: model.artifacts.sumOf { it.packed?.sizeBytes ?: it.sizeBytes }, model.transferBytes)
            model.artifacts.forEach { artifact ->
                assertTrue(artifact.url.startsWith("https://"))
                assertFalse(artifact.url.contains("/main/"))
                assertEquals(64, artifact.sha256.length)
                assertTrue(artifact.sizeBytes > 0L)
            }
        }

        val nemotron = RecognitionModelCatalog.nemotronEnglishBalanced
        assertEquals("nemotron", nemotron.runtimeId)
        assertEquals("balanced", nemotron.variantId)
        assertEquals(TranscriptionBehavior.LIVE, nemotron.transcription)
        assertEquals(PerformanceClass.BALANCED, nemotron.performanceClass)
        assertEquals(4, nemotron.artifacts.size)
        assertEquals(
            "0ae73a41cd51599dc7cac9ac083d9d35de53d762ca45923505fde47a3751814b",
            nemotron.archive?.sha256
        )

        val unified = RecognitionModelCatalog.parakeetUnified
        val unifiedCard = RecognitionModelCatalog.cards.single { it.id == "parakeet-unified" }
        assertEquals("parakeet_unified", unified.runtimeId)
        assertEquals("sherpa-onnx-nemo-parakeet-unified-en-0.6b-int8-streaming-560ms", unified.directoryName)
        assertEquals(TranscriptionBehavior.BUFFERED_LIVE, unified.transcription)
        assertEquals("English", unified.recognitionLanguages)
        assertEquals(4, unified.artifacts.size)
        assertEquals(663_048_978, unified.transferBytes)
        assertEquals(null, unified.archive)
        assertTrue(unified.artifacts.all { it.url.contains(unified.version) })
        assertEquals(listOf(unified), unifiedCard.models)
        assertTrue(unifiedCard.description.contains("buffered", ignoreCase = true))
        assertFalse(unifiedCard.description.contains("cache-aware", ignoreCase = true))
        assertFalse(unifiedCard.description.contains("80 ms", ignoreCase = true))

        val multilingual = RecognitionModelCatalog.nemotronMultilingual
        val multilingualCard = RecognitionModelCatalog.cards.single { it.id == "nemotron-multilingual" }
        assertEquals("nemotron", multilingual.runtimeId)
        assertEquals("multilingual", multilingual.variantId)
        assertEquals("2026-06-11", multilingual.version)
        assertEquals(4, multilingual.artifacts.size)
        assertEquals(682_215_356, multilingual.transferBytes)
        assertEquals(null, multilingual.archive)
        assertTrue(multilingual.artifacts.all { it.url.contains("ab43d895f5985b1bbab8b6eac8607fcdc05343f3") })
        assertTrue(multilingual.source.contains("OpenMDW 1.1"))
        assertEquals(listOf(multilingual), multilingualCard.models)
    }

    @Test
    fun nemotronMultilingualInstallsOnlyRuntimeArtifacts() {
        assertEquals(
            listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
            RecognitionModelCatalog.nemotronMultilingual.artifacts.map { it.name }
        )
    }

    @Test
    fun cohereIncludesExternalWeightsAndRemainsOptional() {
        val model = RecognitionModelCatalog.cohereTranscribe
        assertEquals("cohere", model.runtimeId)
        assertEquals(TranscriptionBehavior.FINAL_ONLY, model.transcription)
        assertEquals("Cohere Transcribe", model.displayName)
        assertEquals(2_888_052_036L, model.transferBytes)
        assertTrue(model.artifacts.all { it.url.contains(model.version) })
        assertEquals(2_731_503_072L, model.artifacts.single { it.name == "encoder.int8.onnx.data" }.sizeBytes)
        assertEquals(listOf(model), RecognitionModelCatalog.cards.single { it.id == "cohere" }.models)
    }

    @Test
    fun downloadableModelsExposeSourceNotices() {
        RecognitionModelCatalog.models.forEach { model ->
            assertTrue(model.source.isNotBlank())
            assertTrue(model.licenseAttribution.isNotBlank())
        }
    }

    @Test
    fun reduxUsesPackedWeightsWithItsOwnRuntime() {
        val model = RecognitionModelCatalog.parakeetRedux
        assertEquals("parakeet_redux", model.runtimeId)
        assertEquals(null, model.variantId)
        assertEquals(TranscriptionBehavior.FINAL_ONLY, model.transcription)
        assertEquals(213_319_296L, model.transferBytes)
        assertEquals("redux-packed.gguf", model.artifacts.single().name)
        assertEquals(listOf(model), RecognitionModelCatalog.cards.single { it.id == "parakeet-redux" }.models)
        val lifecycle = RecognitionModelLifecycle(RecognitionModelStore(temporaryFolder.root))
        assertEquals(model, lifecycle.readiness(RecognitionModelSelection("parakeet_redux"))?.model)
        assertFalse(lifecycle.readiness(RecognitionModelSelection("parakeet_redux"))!!.isReady)
    }

    @Test
    fun installIsMarkedOnlyAfterEveryArtifactValidates() {
        val modelPackage = testPackage()
        val store = RecognitionModelStore(temporaryFolder.root)
        val staging = store.stagingDirectory(modelPackage).apply { mkdirs() }

        assertFalse(store.validateStaged(modelPackage))
        File(staging, "model.bin").writeText("no")
        assertFalse(store.validateStaged(modelPackage))
        File(staging, "model.bin").writeText("wrong")
        assertFalse(store.validateStaged(modelPackage))
        assertFalse(File(staging, modelPackage.completionMarker).exists())
        assertFalse(store.isInstalled(modelPackage))

        File(staging, "model.bin").writeText("valid")
        install(store, modelPackage)
        assertTrue(store.isInstalled(modelPackage))
    }

    @Test
    fun selectedPackageCannotBeDeletedButInactivePackageCan() = kotlinx.coroutines.runBlocking {
        val modelPackage = testPackage()
        var released = false
        val store = RecognitionModelStore(temporaryFolder.root)
        val packageDir = store.modelDirectory(modelPackage)
        install(store, modelPackage)

        val selectedDeletion = runCatching {
            store.delete(modelPackage, selectedModelId = modelPackage.id) { released = true }
        }.exceptionOrNull()
        assertTrue(selectedDeletion is SelectedModelDeletionException)
        assertTrue(store.isInstalled(modelPackage))

        store.delete(modelPackage, selectedModelId = "another-model") { released = true }
        assertTrue(released)
        assertFalse(packageDir.exists())
    }

    @Test
    fun selectionRequiresACompletedInstall() {
        val modelPackage = testPackage()
        val store = RecognitionModelStore(temporaryFolder.root)
        val lifecycle = RecognitionModelLifecycle(store, listOf(modelPackage))
        var selected = false

        assertThrows(IllegalStateException::class.java) {
            lifecycle.select(modelPackage) { selected = true }
        }
        assertFalse(selected)

        install(store, modelPackage)
        lifecycle.select(modelPackage) { selected = true }
        assertTrue(selected)
    }

    @Test
    fun unifiedPackageUsesTheSharedInstallSelectionAndDeletionFlow() = kotlinx.coroutines.runBlocking {
        val model = RecognitionModelCatalog.parakeetUnified
        val store = RecognitionModelStore(temporaryFolder.root)
        val directory = store.modelDirectory(model).apply { mkdirs() }
        model.artifacts.forEach { artifact ->
            RandomAccessFile(File(directory, artifact.name), "rw").use {
                it.setLength(artifact.sizeBytes)
            }
        }
        File(directory, model.completionMarker).writeText("${model.id}@${model.version}")

        assertTrue(store.isInstalled(model))
        var selected = false
        RecognitionModelLifecycle(store).select(model) { selected = true }
        assertTrue(selected)
        val selectedDeletion = runCatching {
            store.delete(model, selectedModelId = model.id) {}
        }.exceptionOrNull()
        assertTrue(selectedDeletion is SelectedModelDeletionException)

        store.delete(model, selectedModelId = "another-model") {}
        assertFalse(directory.exists())
    }

    @Test
    fun removedEngineModelsAreDeletedAndOtherFilesKept() {
        val root = temporaryFolder.root
        val removed = listOf("moonshine-small-streaming-en", "moonshine-medium-streaming-en",
            ".moonshine-small-streaming-en.previous")
        val kept = listOf("parakeet-tdt", "moonshine-other")
        (removed + kept).forEach { File(root, it).apply { mkdirs() }.resolve("model.bin").writeText("x") }

        RecognitionModelStore(root).deleteRemovedModels()

        removed.forEach { assertFalse(it, File(root, it).exists()) }
        kept.forEach { assertTrue(it, File(root, it).resolve("model.bin").exists()) }
    }

    @Test
    fun completionMarkerIsBoundToPackageIdentityAndVersion() {
        val modelPackage = testPackage()
        val store = RecognitionModelStore(temporaryFolder.root)
        val packageDir = store.modelDirectory(modelPackage).apply { mkdirs() }
        File(packageDir, "model.bin").writeText("valid")
        File(packageDir, modelPackage.completionMarker).writeText("test-package@older")

        assertFalse(store.isInstalled(modelPackage))
        assertTrue(File(packageDir, modelPackage.completionMarker).exists())
    }

    @Test
    fun interactiveReadinessDoesNotHashArtifactContents() {
        val modelPackage = testPackage()
        val store = RecognitionModelStore(temporaryFolder.root) {
            throw AssertionError("Interactive readiness hashed an artifact")
        }
        val packageDir = store.modelDirectory(modelPackage).apply { mkdirs() }
        File(packageDir, "model.bin").writeText("wrong")
        File(packageDir, modelPackage.completionMarker)
            .writeText("${modelPackage.id}@${modelPackage.version}")

        assertTrue(store.isInstalled(modelPackage))
    }

    @Test
    fun invalidatingInstallRemovesReadinessMarkerButKeepsArtifacts() {
        val modelPackage = testPackage()
        val store = RecognitionModelStore(temporaryFolder.root)
        val packageDir = store.modelDirectory(modelPackage).apply { mkdirs() }
        val artifact = File(packageDir, "model.bin").apply { writeText("valid") }
        File(packageDir, modelPackage.completionMarker)
            .writeText("${modelPackage.id}@${modelPackage.version}")

        store.invalidate(modelPackage)

        assertFalse(store.isInstalled(modelPackage))
        assertTrue(artifact.exists())
    }

    @Test
    fun legacyCompletionMarkerIsNotUpgradedDuringInteractiveReadiness() {
        val modelPackage = testPackage()
        val store = RecognitionModelStore(temporaryFolder.root)
        val packageDir = store.modelDirectory(modelPackage).apply { mkdirs() }
        File(packageDir, "model.bin").writeText("valid")
        File(packageDir, modelPackage.completionMarker).writeText("ok")

        assertFalse(store.isInstalled(modelPackage))
    }

    @Test
    fun cardsKeepTheirOrderIdsAndTexts() {
        val same: (RecognitionModel) -> Triple<String, String, TranscriptionBehavior> =
            { Triple(it.displayName, it.description, it.transcription) }
        val single = listOf(
            "phonon-2" to RecognitionModelCatalog.phonon,
            "whistle" to RecognitionModelCatalog.whistle,
            "tinyasr-sk" to TinyAsrModels.slovak,
            "tinyasr-en" to TinyAsrModels.english,
            "parakeet-redux" to RecognitionModelCatalog.parakeetRedux,
            "parakeet-ultra" to ParakeetUltraModel.recognitionModel,
            "parakeet-sk" to ParakeetSlovakModel.recognitionModel,
            "orukeet" to OrukeetModel.recognitionModel,
            "cohere" to RecognitionModelCatalog.cohereTranscribe
        ).associate { (id, model) -> id to same(model) }
        val texts = single + mapOf(
            "asr4all" to Triple("ASR4ALL", "English text as you speak, with built-in text cleanup.", TranscriptionBehavior.LIVE),
            "nemotron" to Triple("Nemotron", "NVIDIA live recognition through Sherpa-ONNX.", TranscriptionBehavior.LIVE),
            "nemotron-multilingual" to Triple("Nemotron 3.5",
                "Live multilingual dictation with Auto-detect and 28 selectable languages.", TranscriptionBehavior.LIVE),
            "parakeet" to Triple("Parakeet TDT",
                "Final-only multilingual NVIDIA recognition focused on accuracy.", TranscriptionBehavior.FINAL_ONLY),
            "parakeet-unified" to Triple("Parakeet Unified",
                "Buffered live English recognition that recomputes left context; choose Nemotron for lower-latency streaming.",
                TranscriptionBehavior.BUFFERED_LIVE),
            "whisper" to Triple("Whisper (legacy)",
                "Legacy English and multilingual recognition that returns text after recording stops.",
                TranscriptionBehavior.FINAL_ONLY)
        )
        assertEquals(
            listOf("phonon-2", "whistle", "asr4all", "tinyasr-sk", "tinyasr-en", "parakeet-redux", "nemotron", "nemotron-multilingual", "parakeet",
                "parakeet-ultra", "parakeet-sk", "orukeet", "parakeet-unified", "cohere", "whisper"),
            RecognitionModelCatalog.cards.map { it.id }
        )
        RecognitionModelCatalog.cards.forEach { card ->
            assertEquals(card.id, texts[card.id], Triple(card.displayName, card.description, card.transcription))
            assertTrue(card.id, card.models.all { it.runtimeId == card.runtimeId })
        }
    }

    @Test
    fun packedModelsNeedSpaceForTheDownloadAndTheUnpackedFile() {
        val model = TinyAsrModels.slovak
        assertEquals(33_750_624L, model.transferBytes)
        assertEquals(33_750_624L + 41_901_226L, model.requiredFreeSpaceBytes)
        TinyAsrModels.models.forEach { tiny ->
            assertTrue(tiny.artifacts.all { ".gz?" in it.url && it.packed != null && tiny.version in it.url })
        }
    }

    @Test
    fun engineFactsMatchTheFormerIdLists() {
        RecognitionModelCatalog.models.forEach { model ->
            assertEquals(model.id, model.runtimeId in setOf(
                "parakeet", "orukeet", "parakeet_ultra", "parakeet_sk", "parakeet_redux", "whistle"
            ), model.detectsLanguage)
            assertEquals(model.id, model.runtimeId in setOf("asr4all", "nemotron", "parakeet_unified", "tinyasr_sk", "tinyasr_en"),
                model.transcription != TranscriptionBehavior.FINAL_ONLY)
            assertEquals(model.id, when (model.runtimeId) {
                "nemotron" -> if (model.variantId == "multilingual")
                    "https://huggingface.co/csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11"
                else "https://huggingface.co/nvidia/nemotron-speech-streaming-en-0.6b"
                "parakeet" -> "https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3"
                "orukeet" -> "https://huggingface.co/oruk/orukeet"
                "parakeet_ultra" -> "https://huggingface.co/moondream/parakeet-ultra"
                "parakeet_sk" -> "https://huggingface.co/kinit/parakeet-tdt-0.6b-v3-sk"
                "parakeet_redux" -> "https://huggingface.co/moondream/parakeet-redux"
                "phonon" -> "https://www.fermionresearch.com/models/phonon-2/"
                "tinyasr_sk", "tinyasr_en" -> "https://huggingface.co/TelegramMessenger/TinyASR"
                "whistle" -> "https://huggingface.co/Cactus-Compute/whistle"
                "parakeet_unified" ->
                    "https://huggingface.co/csukuangfj2/sherpa-onnx-nemo-parakeet-unified-en-0.6b-int8-streaming-560ms"
                "cohere" -> "https://huggingface.co/CohereLabs/cohere-transcribe-03-2026"
                else -> "https://huggingface.co/futo-org/${model.id}"
            }, model.infoUrl)
        }
    }

    @Test
    fun huggingFaceAddressesStayPinned() {
        fun first(model: RecognitionModel) = model.artifacts.first().url
        assertEquals("https://huggingface.co/twmht/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/" +
            "1247204e1cc87d84abf1c9a5e45c1caee15b314a/encoder.int8.onnx?download=true", first(ParakeetModel.recognitionModel))
        assertEquals("https://huggingface.co/csukuangfj2/sherpa-onnx-nemo-parakeet-unified-en-0.6b-int8-streaming-560ms/resolve/" +
            "7551fd26fc810cc1e4e043e608db4d13b59be31e/encoder.int8.onnx?download=true",
            first(RecognitionModelCatalog.parakeetUnified))
        assertEquals("https://huggingface.co/csukuangfj2/sherpa-onnx-cohere-transcribe-14-lang-int8-2026-04-01/resolve/" +
            "156a470cf08eefe706a0004f3c52d9ee567ca7a0/encoder.int8.onnx?download=true",
            first(RecognitionModelCatalog.cohereTranscribe))
        assertEquals("https://huggingface.co/csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11/resolve/" +
            "ab43d895f5985b1bbab8b6eac8607fcdc05343f3/encoder.int8.onnx?download=true",
            first(RecognitionModelCatalog.nemotronMultilingual))
    }

    private fun install(store: RecognitionModelStore, model: RecognitionModel) {
        File(store.stagingDirectory(model).apply { mkdirs() }, "model.bin").writeText("valid")
        assertTrue(store.validateStaged(model))
        store.activateStaged(model)
    }

    private fun testPackage() = RecognitionModel(
        id = "test-package",
        version = "1",
        runtimeId = "test",
        variantId = null,
        directoryName = "test-package-1",
        source = "Test source",
        displayName = "Test",
        description = "Test package",
        transcription = TranscriptionBehavior.FINAL_ONLY,
        recognitionLanguages = "English",
        performanceClass = PerformanceClass.LIGHT,
        artifacts = listOf(
            RecognitionModelArtifact(
                name = "model.bin",
                url = "https://example.com/revision/model.bin",
                sizeBytes = 5,
                sha256 = "ec654fac9599f62e79e2706abef23dfb7c07c08185aa86db4d8695f0b718d1b3"
            )
        )
    )
}
