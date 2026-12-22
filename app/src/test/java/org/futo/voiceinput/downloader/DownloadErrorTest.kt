package org.futo.voiceinput.downloader

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

class DownloadErrorTest {
    @Test fun onlyNetworkFailuresAskForAConnection() {
        assertEquals(DownloadError.NETWORK, downloadError(UnknownHostException("host")))
        assertEquals(DownloadError.NETWORK, downloadError(IOException("Download ended early")))
        assertEquals(DownloadError.NO_SPACE, downloadError(IOException("write failed: ENOSPC (No space left on device)")))
        assertEquals(DownloadError.NO_SPACE, downloadError(IOException("save", IOException("No space left on device"))))
        assertEquals(DownloadError.OTHER, downloadError(DownloadRejected("HTTP 404")))
        assertEquals(DownloadError.OTHER, downloadError(IllegalStateException("broken")))
    }
}
