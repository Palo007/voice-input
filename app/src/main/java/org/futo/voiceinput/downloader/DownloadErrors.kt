package org.futo.voiceinput.downloader

import java.io.IOException

/** A failure that another try or a better connection would not fix. */
internal class DownloadRejected(message: String) : IOException(message)

internal enum class DownloadError { NO_SPACE, NETWORK, OTHER }

internal fun downloadError(error: Throwable): DownloadError = when {
    // Android and the JVM word a full disk differently.
    generateSequence(error) { it.cause }.any {
        val message = it.message.orEmpty()
        "ENOSPC" in message || "No space left" in message
    } -> DownloadError.NO_SPACE
    error is IOException && error !is DownloadRejected -> DownloadError.NETWORK
    else -> DownloadError.OTHER
}

/**
 * Repeats [attempt] after a lost connection, at most five times in a row without new [savedBytes].
 * The attempt resumes its partial file. [pause] also has to stop a cancelled download.
 */
internal inline fun retryDownload(savedBytes: () -> Long, pause: () -> Unit, attempt: () -> Unit) {
    var failures = 0
    while (true) {
        val before = savedBytes()
        try {
            attempt()
            return
        } catch (error: IOException) {
            if (savedBytes() > before) failures = 0
            if (downloadError(error) != DownloadError.NETWORK || ++failures > 5) throw error
            pause()
        }
    }
}
