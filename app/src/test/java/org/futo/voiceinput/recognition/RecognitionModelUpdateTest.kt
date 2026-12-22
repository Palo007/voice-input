package org.futo.voiceinput.recognition

import android.content.Context
import org.futo.voiceinput.backend.SpeechBackend
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.futo.voiceinput.sha256
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecognitionModelUpdateTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun fixture(version: String, content: String): RecognitionModel {
        val payload = temporaryFolder.newFile().apply { writeText(content) }
        return RecognitionModel("fixture", version, "fixture", null, "fixture", "Fixture",
            displayName = "Fixture", description = "Pinned test fixture",
            transcription = TranscriptionBehavior.FINAL_ONLY, recognitionLanguages = "English",
            performanceClass = PerformanceClass.LIGHT,
            artifacts = listOf(RecognitionModelArtifact("model.bin", "https://example.com/$version/model.bin",
                payload.length(), sha256(payload))))
    }

    private fun install(store: RecognitionModelStore, model: RecognitionModel, content: String) {
        stage(store, model, content)
        assertTrue(store.validateStaged(model))
        store.activateStaged(model)
    }

    private fun stage(store: RecognitionModelStore, model: RecognitionModel, content: String) {
        File(store.stagingDirectory(model).apply { mkdirs() }, "model.bin").writeText(content)
    }

    @Test fun reinstallingAModelKeepsTheSelectionAndLeavesNoFilesBehind() = runBlocking {
        val model = fixture("1", "old")
        val store = RecognitionModelStore(temporaryFolder.root)
        install(store, model, "old")
        stage(store, model, "old")
        val lifecycle = RecognitionModelLifecycle(store, listOf(model))
        val revision = RecognitionModelLifecycle.invalidations.value
        lifecycle.activateInstallation(model) { fail("A reinstall changed the selection") }
        assertTrue(store.isInstalled(model, verifyHashes = true))
        assertFalse(store.stagingDirectory(model).exists())
        assertFalse(File(temporaryFolder.root, ".fixture.previous").exists())
        assertTrue(RecognitionModelLifecycle.invalidations.value > revision)
    }

    @Test fun corruptOrInterruptedCandidatePreservesWorkingInstallationAndPublishesFailure() = runBlocking {
        val old = fixture("1", "old")
        val next = fixture("2", "new")
        val store = RecognitionModelStore(temporaryFolder.root)
        install(store, old, "old")
        val lifecycle = RecognitionModelLifecycle(store, listOf(next))
        stage(store, next, "bad")
        val revision = RecognitionModelLifecycle.invalidations.value
        assertTrue(runCatching { lifecycle.activateInstallation(next) {} }.isFailure)
        assertTrue(RecognitionModelLifecycle.invalidations.value > revision)
        assertTrue(store.isInstalled(old, verifyHashes = true))
        assertEquals("old", File(store.modelDirectory(old), "model.bin").readText())
        store.stagingDirectory(next).deleteRecursively()
        assertTrue(RecognitionModelStore(temporaryFolder.root).isInstalled(old))
    }

    @Test fun failedRenameRollsBackAndProcessInterruptionRestoresPreviousVersion() {
        val old = fixture("1", "old")
        val next = fixture("2", "new")
        val store = RecognitionModelStore(temporaryFolder.root, moveDirectory = { from, to ->
            if (from.name.endsWith(".staging")) false else from.renameTo(to)
        })
        install(RecognitionModelStore(temporaryFolder.root), old, "old")
        stage(store, next, "new")
        assertTrue(store.validateStaged(next))
        assertThrows(IllegalStateException::class.java) { store.activateStaged(next) }
        assertTrue(store.isInstalled(old, verifyHashes = true))
        val backup = File(temporaryFolder.root, ".fixture.previous")
        assertTrue(store.modelDirectory(old).renameTo(backup))
        File(temporaryFolder.root, ".fixture.activating").writeText("2")
        // Simulate a process dying after publishing the new directory, before committing it.
        assertTrue(store.stagingDirectory(next).renameTo(store.modelDirectory(next)))
        assertTrue(RecognitionModelStore(temporaryFolder.root).isInstalled(old))
        assertFalse(backup.exists())
    }

    @Test fun activationWaitsForRecordingIncludingBeforeRuntimeLoadAndCancellationRetainsOldVersion() = runBlocking {
        val old = fixture("1", "old")
        val next = fixture("2", "new")
        val store = RecognitionModelStore(temporaryFolder.root)
        install(store, old, "old")
        stage(store, next, "new")
        val lifecycle = RecognitionModelLifecycle(store, listOf(next))
        val recording = lifecycle.acquireSession(old)
        try {
            val canceledUpdate = launch(start = CoroutineStart.UNDISPATCHED) {
                lifecycle.activateInstallation(next) { fail("Update changed selection") }
            }
            assertTrue(canceledUpdate.isActive)
            assertTrue(store.isInstalled(old))
            canceledUpdate.cancel()
            canceledUpdate.join()
            assertTrue(store.isInstalled(old))
            var selected = false
            val update = launch(start = CoroutineStart.UNDISPATCHED) {
                lifecycle.activateInstallation(next) { selected = true }
            }
            // A second recording cannot lose its installation while the first one ends.
            val secondRecording = lifecycle.acquireSession(old)
            recording.close()
            yield()
            assertTrue(update.isActive)
            assertTrue(store.isInstalled(old))
            secondRecording.close()
            update.join()
            assertTrue(store.isInstalled(next))
            assertTrue(selected)
        } finally { recording.close() }
    }

    @Test fun canceledOrOomRuntimeLoadPreservesTheInstalledVersion() = runBlocking {
        val old = fixture("1", "old")
        val store = RecognitionModelStore(temporaryFolder.root)
        install(store, old, "old")
        val lifecycle = RecognitionModelLifecycle(store, listOf(old))
        for (failure in listOf(kotlinx.coroutines.CancellationException("injected"), OutOfMemoryError("injected"))) {
            val revision = RecognitionModelLifecycle.invalidations.value
            val result = runCatching {
                lifecycle.acquireRuntime(RecognitionModelSelection("fixture")) { throw failure }
            }
            assertSame(failure, result.exceptionOrNull())
            assertTrue(store.isInstalled(old))
            assertEquals(revision, RecognitionModelLifecycle.invalidations.value)
        }
    }

    @Test fun backendAcquisitionUsesInstalledVersionAndNextLoadUsesActivatedPayload() = runBlocking {
        val old = fixture("1", "old")
        val next = fixture("2", "new")
        val store = RecognitionModelStore(temporaryFolder.root)
        install(store, old, "old")
        stage(store, next, "new")
        val lifecycle = RecognitionModelLifecycle(store, listOf(next))
        val selection = RecognitionModelSelection("fixture")
        val versions = mutableListOf<String>()
        suspend fun load(lifecycle: RecognitionModelLifecycle) = lifecycle.acquireRuntime(selection) { readiness ->
            val installed = requireNotNull(readiness?.installedModel)
            versions += installed.version
            FixtureBackend(File(store.modelDirectory(installed), "model.bin").readText())
        }
        val first = load(RecognitionModelLifecycle(store, listOf(old)))
        val update = launch(start = CoroutineStart.UNDISPATCHED) { lifecycle.activateInstallation(next) {} }
        assertTrue(update.isActive)
        assertEquals("old", first.transcribe(floatArrayOf()))
        assertTrue(runCatching { lifecycle.releaseRuntime(first) { error("close failed") } }.isFailure)
        yield()
        assertTrue(update.isActive)
        assertTrue(store.isInstalled(old))
        lifecycle.releaseRuntime(first) { first.close() }
        update.join()
        val second = load(lifecycle)
        assertEquals("new", second.transcribe(floatArrayOf()))
        assertEquals(listOf("1", "2"), versions)
        lifecycle.releaseRuntime(second) { second.close() }
    }

    @Test fun selectionDeleteAndFailedDeleteInvalidateObserversAcrossLifecycleInstances() = runBlocking {
        val model = fixture("1", "old")
        val store = RecognitionModelStore(temporaryFolder.root)
        install(store, model, "old")
        val writer = RecognitionModelLifecycle(store, listOf(model))
        val observer = RecognitionModelLifecycle(RecognitionModelStore(temporaryFolder.root), listOf(model))
        var revision = RecognitionModelLifecycle.invalidations.value
        writer.select(model) { assertEquals(RecognitionModelSelection("fixture"), it) }
        assertTrue(RecognitionModelLifecycle.invalidations.value > revision)
        revision = RecognitionModelLifecycle.invalidations.value
        assertTrue(runCatching { writer.delete(model, model.id) }.isFailure)
        assertTrue(RecognitionModelLifecycle.invalidations.value > revision)
        assertTrue(observer.readiness(RecognitionModelSelection("fixture"))!!.isReady)
        revision = RecognitionModelLifecycle.invalidations.value
        writer.delete(model, null)
        assertTrue(RecognitionModelLifecycle.invalidations.value > revision)
        assertFalse(observer.readiness(RecognitionModelSelection("fixture"))!!.isReady)
    }

    @Test fun loadFailureOfADamagedModelPublishesRepairAndKeepsItsFiles() = runBlocking {
        val model = fixture("1", "old")
        val store = RecognitionModelStore(temporaryFolder.root)
        install(store, model, "old")
        File(store.modelDirectory(model), "model.bin").writeText("bad")
        val lifecycle = RecognitionModelLifecycle(store, listOf(model))
        val revision = RecognitionModelLifecycle.invalidations.value
        assertTrue(runCatching {
            lifecycle.acquireRuntime(RecognitionModelSelection("fixture")) { error("injected load failure") }
        }.isFailure)
        assertTrue(RecognitionModelLifecycle.invalidations.value > revision)
        val readiness = requireNotNull(lifecycle.readiness(RecognitionModelSelection("fixture")))
        assertFalse(readiness.isReady)
        assertEquals(RecognitionModelRepairReason.INVALID_OR_INCOMPATIBLE, readiness.repairReason)
        assertEquals("bad", File(store.modelDirectory(model), "model.bin").readText())
    }

    private class FixtureBackend(private val payload: String) : SpeechBackend {
        override suspend fun load(context: Context) = Unit
        override suspend fun transcribe(samples: FloatArray) = payload
        override suspend fun close() = Unit
    }
}
