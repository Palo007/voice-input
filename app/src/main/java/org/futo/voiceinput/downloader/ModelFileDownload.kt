package org.futo.voiceinput.downloader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import org.futo.voiceinput.sha256
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import kotlin.coroutines.coroutineContext

// ponytail: serialize installations; use per-target locks if concurrent model installs are needed.
internal val modelDownloadMutex = Mutex()

private class RangeUnsupported : IOException("Server does not support download ranges")

internal fun retainedDownloadBytes(target: File, size: Long): Long {
    val file = File(target.path + ".download")
    val sequential = File(file.path + ".sequential")
    if (sequential.exists()) return sequential.length().coerceAtMost(size)
    if (!file.exists()) return 0
    return savedRangeBytes(file, rangesOf(size)).sum()
}

private fun rangesOf(size: Long) = downloadRanges(size, if (size >= 32L * 1024 * 1024) 4 else 1)

private fun checkpointFile(file: File, index: Int) = File(file.path + ".range$index")

// A ranged file can be sparse: its apparent length is not its saved byte count.
private fun savedRangeBytes(file: File, ranges: List<DownloadRange>) = ranges.mapIndexed { index, range ->
    val checkpoint = checkpointFile(file, index)
    val count = if (checkpoint.isFile) checkpoint.readText().toLongOrNull() ?: 0L else 0L
    count.takeIf { it in 0..range.size && (it == 0L || range.start + it <= file.length()) } ?: 0L
}

// Replaced, not rewritten: a full disk must not empty the old progress.
private fun saveCheckpoint(checkpoint: File, bytes: Long) {
    val temporary = File(checkpoint.path + ".tmp")
    temporary.writeText(bytes.toString())
    if (!temporary.renameTo(checkpoint)) throw IOException("Cannot save download progress")
}

internal fun validModelFile(file: File, size: Long?, hash: String?): Boolean =
    file.isFile && file.length() > 0 && (size == null || file.length() == size) &&
        (hash == null || sha256(file) == hash)

internal suspend fun downloadModelFile(
    client: OkHttpClient,
    url: String,
    target: File,
    size: Long,
    hash: String,
    onRestart: () -> Unit = {},
    onProgress: (Long) -> Unit = {}
): Unit = modelDownloadMutex.withLock {
    require(size > 0 && hash.isNotBlank())
    coroutineContext.ensureActive()
    if (validModelFile(target, size, hash)) return@withLock
    val file = File(target.path + ".download")
    val identity = File(file.path + ".identity")
    val sequential = File(file.path + ".sequential")
    val expectedIdentity = "$url\n$size\n$hash"
    val ranges = rangesOf(size)
    val checkpoints = ranges.indices.map { checkpointFile(file, it) }
    file.parentFile?.mkdirs()
    // Older releases have no identity sidecar. Their checkpoints remain usable because
    // the complete artifact must still pass the current manifest's size and hash.
    if (file.length() > size ||
        (identity.exists() && identity.readText() != expectedIdentity)) {
        onRestart()
        if (file.exists() && !file.delete()) throw IOException("Cannot reset partial download")
        if (sequential.exists() && !sequential.delete()) throw IOException("Cannot reset partial download")
        checkpoints.forEach { if (it.exists() && !it.delete()) throw IOException("Cannot reset download progress") }
    }
    if (!file.exists()) checkpoints.forEach { it.delete() }
    identity.writeText(expectedIdentity)
    val saved = savedRangeBytes(file, ranges)
    val completed = AtomicLong(saved.sum())
    onProgress(completed.get())
    try {
      if (sequential.exists()) throw RangeUnsupported()
      coroutineScope {
        ranges.mapIndexed { index, range ->
            async(Dispatchers.IO) {
                var downloaded = saved[index]
                if (downloaded == range.size) return@async
                ensureActive()
                val start = range.start + downloaded
                val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
                    .header("Range", "bytes=$start-${range.endInclusive}").build()
                client.newCall(request).execute().use { response ->
                    if (response.code == 200 || response.code == 416 ||
                        response.code == 206 && response.header("Content-Range") != "bytes $start-${range.endInclusive}/$size") {
                        throw RangeUnsupported()
                    }
                    if (response.code != 206) throw httpError(response.code)
                    val body = response.body ?: throw IOException("Empty download response")
                    val remaining = range.size - downloaded
                    if (body.contentLength() >= 0 && body.contentLength() != remaining) {
                        throw DownloadRejected("Download response length mismatch")
                    }
                    RandomAccessFile(file, "rw").use { output ->
                        output.seek(start)
                        try {
                            body.byteStream().use { input ->
                                val buffer = ByteArray(128 * 1024)
                                var lastSaved = downloaded
                                while (downloaded < range.size) {
                                    ensureActive()
                                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), range.size - downloaded).toInt())
                                    if (read < 0) throw IOException("Download ended early")
                                    output.write(buffer, 0, read)
                                    downloaded += read
                                    onProgress(completed.addAndGet(read.toLong()))
                                    if (downloaded - lastSaved >= 1024 * 1024) {
                                        output.fd.sync()
                                        saveCheckpoint(checkpoints[index], downloaded)
                                        lastSaved = downloaded
                                    }
                                }
                                if (input.read() != -1) throw DownloadRejected("Download exceeded expected size")
                            }
                        } finally {
                            output.fd.sync()
                            saveCheckpoint(checkpoints[index], downloaded)
                        }
                    }
                }
            }
        }.awaitAll()
      }
    } catch (_: RangeUnsupported) {
        coroutineContext.ensureActive()
        if (!sequential.exists()) onRestart()
        // The server cannot reuse these ranges. Free their space before the full transfer.
        if (file.exists() && !file.delete()) throw IOException("Cannot restart partial download")
        checkpoints.forEach { if (it.exists() && !it.delete()) throw IOException("Cannot reset download progress") }
        val context = coroutineContext
        downloadSequentialFile(client, url, sequential, size, hash, onRestart) {
            context.ensureActive()
            onProgress(it)
        }
        // Already checked: move it straight to the target, so a kill cannot lose it.
        coroutineContext.ensureActive()
        if (!sequential.renameTo(target)) throw IOException("Failed to install downloaded file")
        identity.delete()
        return@withLock
    }
    coroutineContext.ensureActive()
    if (!validModelFile(file, size, hash)) {
        if (!file.delete()) throw IOException("Cannot discard invalid download")
        checkpoints.forEach { it.delete() }
        throw DownloadRejected("Downloaded file failed size or checksum validation")
    }
    // Adjacent staging allows rename without a partial copy over an installed file.
    coroutineContext.ensureActive()
    if (!file.renameTo(target)) throw IOException("Failed to install downloaded file")
    checkpoints.forEach { it.delete() }
    identity.delete()
}

internal fun packedFile(target: File) = File(target.path + ".gz")

/** Turns a checked gzip download into [target], which appears only complete and checked. */
internal suspend fun unpackModelFile(packed: File, target: File, size: Long, hash: String): Unit = modelDownloadMutex.withLock {
    val unpacked = File(target.path + ".unpacking")
    try {
        GZIPInputStream(packed.inputStream()).use { input ->
            unpacked.outputStream().use { output ->
                input.copyTo(output, 128 * 1024)
                output.fd.sync()
            }
        }
        coroutineContext.ensureActive()
        val valid = validModelFile(unpacked, size, hash)
        // Removed before the target exists, so that it is never installed together with the model.
        if (!packed.delete()) throw IOException("Cannot remove the packed download")
        if (!valid) throw DownloadRejected("Unpacked file failed size or checksum validation")
        if (!unpacked.renameTo(target)) throw IOException("Failed to install downloaded file")
    } finally {
        unpacked.delete()
    }
}

// Used by archives and servers without multipart range support. The file length is
// the checkpoint, and only pinned, hash-checked artifacts can reuse a partial body.
internal fun downloadSequentialFile(
    client: OkHttpClient,
    url: String,
    file: File,
    size: Long,
    hash: String,
    onRestart: () -> Unit = {},
    onProgress: (Long) -> Unit = {}
) {
    file.parentFile?.mkdirs()
    if (file.length() > size) {
        onRestart()
        if (!file.delete()) throw IOException("Cannot restart partial download")
    }
    var downloaded = file.length()
    onProgress(downloaded)
    if (downloaded < size) {
        var restart = false
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
        if (downloaded > 0) request.header("Range", "bytes=$downloaded-")
        client.newCall(request.build()).execute().use { response ->
            val append = response.code == 206
            if (downloaded > 0 && (response.code == 416 || append &&
                response.header("Content-Range") != "bytes $downloaded-${size - 1}/$size")) {
                restart = true
                return@use
            }
            if (append) {
                if (response.header("Content-Range") != "bytes $downloaded-${size - 1}/$size") {
                    throw DownloadRejected("Server returned an unexpected download range")
                }
            } else if (response.code == 200) {
                if (downloaded > 0) onRestart()
                downloaded = 0
            } else throw httpError(response.code)
            val body = response.body ?: throw IOException("Empty download response")
            if (body.contentLength() >= 0 && body.contentLength() != size - downloaded) {
                throw DownloadRejected("Download response length mismatch")
            }
            body.byteStream().use { input ->
                java.io.FileOutputStream(file, append).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read > size - downloaded) throw DownloadRejected("Download exceeded expected size")
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress(downloaded)
                    }
                }
            }
            if (downloaded != size) throw IOException("Download ended early")
        }
        if (restart) {
            onRestart()
            if (!file.delete()) throw IOException("Cannot restart partial download")
            // A fresh request has offset zero, so a second invalid response fails instead of looping.
            downloadSequentialFile(client, url, file, size, hash, onRestart, onProgress)
            return
        }
    }
    if (file.length() != size) throw IOException("Download ended early")
    if (!validModelFile(file, size, hash)) {
        if (!file.delete()) throw IOException("Cannot discard invalid download")
        throw DownloadRejected("Downloaded file failed size or checksum validation")
    }
}

// A server error or a timeout can pass; other 4xx answers stay.
private fun httpError(code: Int): IOException =
    if (code in 400..499 && code != 408 && code != 429) DownloadRejected("HTTP $code") else IOException("HTTP $code")
