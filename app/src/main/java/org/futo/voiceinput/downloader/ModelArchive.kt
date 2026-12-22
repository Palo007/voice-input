package org.futo.voiceinput.downloader

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.CompressorStreamFactory
import org.futo.voiceinput.recognition.RecognitionModelArtifact
import java.io.File
import java.io.InputStream
import okhttp3.OkHttpClient

internal fun downloadModelArchive(
    client: OkHttpClient,
    archive: RecognitionModelArtifact,
    savedArchive: File,
    targetDirectory: File,
    archiveRoot: String,
    artifacts: List<RecognitionModelArtifact>,
    onRestart: () -> Unit = {},
    onInstallationProgress: (Float) -> Unit = {},
    transfer: (() -> Unit) -> Unit = { it() },
    onProgress: (Long) -> Unit = {}
) {
    require(archive.sizeBytes > 0)
    transfer {
        downloadSequentialFile(client, archive.url, savedArchive, archive.sizeBytes, archive.sha256,
            onRestart, onProgress)
    }
    // The packed file stays until the model is activated, so a failed check needs no new download.
    savedArchive.inputStream().use { input ->
        extractModelArchive(input, targetDirectory, archiveRoot, artifacts, onInstallationProgress)
    }
}

/** Unpacks into a staging directory; RecognitionModelStore checks the hashes and activates it. */
internal fun extractModelArchive(
    input: InputStream,
    targetDirectory: File,
    archiveRoot: String,
    artifacts: List<RecognitionModelArtifact>,
    onInstallationProgress: (Float) -> Unit = {}
) {
    val extracted = mutableSetOf<RecognitionModelArtifact>()
    val totalBytes = artifacts.sumOf { it.sizeBytes }
    require(totalBytes > 0)
    var installedBytes = 0L

    targetDirectory.deleteRecursively()
    check(targetDirectory.mkdirs()) { "Failed to create model staging directory" }
    try {
        onInstallationProgress(0f)
        input.buffered(128 * 1024).use { buffered ->
            TarArchiveInputStream(CompressorStreamFactory().createCompressorInputStream(buffered)).use { archive ->
                while (true) {
                    val entry = archive.nextEntry ?: break
                    val relativeName = entry.name.removePrefix("$archiveRoot/")
                    val artifact = artifacts.firstOrNull { it.name == relativeName } ?: continue
                    require(!entry.isDirectory) { "Expected ${artifact.name} to be a file" }
                    require(entry.size == artifact.sizeBytes) { "Unexpected size for ${artifact.name}" }
                    require(artifact !in extracted) { "Duplicate model file in archive" }
                    File(targetDirectory, artifact.name).outputStream().use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            val read = archive.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            installedBytes += read
                            onInstallationProgress((installedBytes.toFloat() / totalBytes).coerceAtMost(0.99f))
                        }
                    }
                    extracted += artifact
                }
            }
        }

        require(extracted.size == artifacts.size) { "Downloaded archive is missing model files" }
        artifacts.forEach { artifact ->
            require(File(targetDirectory, artifact.name).length() == artifact.sizeBytes) {
                "Unexpected size for ${artifact.name}"
            }
        }
        onInstallationProgress(1f)
    } catch (error: Throwable) {
        targetDirectory.deleteRecursively()
        throw error
    }
}
