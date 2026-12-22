package org.futo.voiceinput.downloader

import org.futo.voiceinput.recognition.RecognitionModel
import org.futo.voiceinput.recognition.RecognitionModelStore
import java.io.File

private fun archiveName(sha256: String) = ".$sha256.archive.download"

internal fun savedArchiveFile(filesDir: File, sha256: String) = File(filesDir, archiveName(sha256))

private val partialName = Regex("""\.[0-9a-f]{64}\.archive\.download|\..+-[0-9a-f]{64}\.staging""")

/**
 * Removes downloads nothing can resume: other versions than [models] pins, and files of older
 * downloaders. The caller holds [modelDownloadMutex].
 */
internal fun removeStaleDownloads(filesDir: File, models: List<RecognitionModel>) {
    val store = RecognitionModelStore(filesDir)
    val current = models.flatMap { model ->
        // An installed model no longer needs its archive; a kill right after activation can leave it.
        val archive = model.archive?.takeUnless { runCatching { store.isInstalled(model) }.getOrDefault(false) }
        listOfNotNull(store.stagingDirectory(model).name, archive?.let { archiveName(it.sha256) })
    }.toSet()
    filesDir.listFiles().orEmpty().forEach {
        val name = it.name
        if (partialName.matches(name) && name !in current || name.endsWith(".staging.download") ||
            name.endsWith(".staging.previous") || name.endsWith(".download.single")) {
            it.deleteRecursively()
        }
    }
}

/** Frees what an unfinished download of [model] saved. Does nothing while a download is writing. */
internal fun deletePartialDownloads(filesDir: File, model: RecognitionModel) {
    if (!modelDownloadMutex.tryLock()) return
    try {
        RecognitionModelStore(filesDir).stagingDirectory(model).deleteRecursively()
        model.archive?.let { savedArchiveFile(filesDir, it.sha256).delete() }
    } finally {
        modelDownloadMutex.unlock()
    }
}

/** The partial files of one target file, not the target itself. */
internal fun deletePartialFiles(target: File) {
    val prefix = "${target.name}.download"
    target.parentFile?.listFiles().orEmpty()
        .filter { it.name.startsWith(prefix) }
        .forEach { it.delete() }
}
