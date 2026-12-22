package org.futo.voiceinput.downloader

import org.futo.voiceinput.parakeet.OrukeetModel
import org.futo.voiceinput.recognition.RecognitionModelStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadLeftoversTest {
    @get:Rule val temporary = TemporaryFolder()

    private val model = OrukeetModel.recognitionModel
    private val root get() = temporary.root
    private fun directory(name: String) = File(root, name).apply { mkdirs(); File(this, "part").writeText("x") }
    private fun file(name: String) = File(root, name).apply { writeText("x") }

    @Test fun onlyDownloadsThatCannotBeResumedAreRemoved() {
        val old = "0".repeat(64)
        val store = RecognitionModelStore(root)
        val kept = listOf(
            directory(store.stagingDirectory(model).name),
            file(".${requireNotNull(model.archive).sha256}.archive.download"),
            directory(model.directoryName),
            file("tiny_en_acft_q8_0.bin"),
            file("tiny_en_acft_q8_0.bin.download")
        )
        val stale = listOf(
            file(".$old.archive.download"),
            directory(".${model.directoryName}-$old.staging"),
            directory("..${model.directoryName}-$old.staging.download"),
            file("base_en_acft_q8_0.bin.download.single")
        )
        removeStaleDownloads(root, listOf(model))
        kept.forEach { assertTrue(it.name, it.exists()) }
        stale.forEach { assertFalse(it.name, it.exists()) }
    }

    @Test fun theArchiveOfAnInstalledModelIsRemoved() {
        val small = model.copy(artifacts = listOf(model.artifacts.first().copy(sizeBytes = 1)))
        val installed = File(root, small.directoryName).apply { mkdirs() }
        File(installed, small.artifacts.single().name).writeText("x")
        File(installed, small.completionMarker).writeText("${small.id}@${small.version}")
        val archive = file(".${requireNotNull(small.archive).sha256}.archive.download")
        removeStaleDownloads(root, listOf(small))
        assertFalse(archive.exists())
        assertTrue(installed.exists())
    }

    @Test fun deletingAModelFreesItsPartialDownload() {
        val staging = directory(RecognitionModelStore(root).stagingDirectory(model).name)
        val archive = file(".${requireNotNull(model.archive).sha256}.archive.download")
        val installed = directory(model.directoryName)
        deletePartialDownloads(root, model)
        assertFalse(staging.exists())
        assertFalse(archive.exists())
        assertTrue(installed.exists())
    }

    @Test fun discardingPartialFilesKeepsTheTarget() {
        val target = file("model.bin")
        val partials = listOf("model.bin.download", "model.bin.download.range0", "model.bin.download.identity")
            .map { file(it) }
        deletePartialFiles(target)
        assertTrue(target.exists())
        partials.forEach { assertFalse(it.name, it.exists()) }
    }
}
