package org.futo.voiceinput.downloader

import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.futo.voiceinput.recognition.RecognitionModelArtifact
import org.futo.voiceinput.recognition.RecognitionModelCatalog
import org.futo.voiceinput.recognition.RecognitionModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NestedDownloadTest {
    @Test
    fun severalFilesCompleteTheDownloadAndAreInstalled() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "download-regression")
        // Model files cannot be nested; ModelFileDownloadTest covers creating parent folders.
        val names = listOf("tokens.txt", "en.wav", "ja.wav")
        val hash = "ec654fac9599f62e79e2706abef23dfb7c07c08185aa86db4d8695f0b718d1b3"
        val model = RecognitionModelCatalog.nemotronMultilingual.copy(
            id = "download-regression", version = "1", runtimeId = "download_regression",
            directoryName = directory.name,
            artifacts = names.map { RecognitionModelArtifact(it, "https://example.com/$it", 5, hash) })
        val staging = RecognitionModelStore(context.filesDir).stagingDirectory(model)
        directory.deleteRecursively()
        staging.deleteRecursively()
        DownloadActivity.testModel = model
        val intent = context.recognitionModelDownloadIntent(model)
            .putExtra(EXTRA_PRESERVE_MODEL_SELECTION, true)
        val responses = CountDownLatch(names.size)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("valid".toResponseBody()).build()
                .also { responses.countDown() }
        }.build()
        try {
            ActivityScenario.launch<DownloadActivity>(intent).use { scenario ->
                // Wait for onCreate's asynchronous scan before starting the real downloader.
                val pending = DownloadActivity::class.java.getDeclaredField("modelsToDownload")
                    .apply { isAccessible = true }
                val ready = CountDownLatch(1)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (ready.count > 0 && System.nanoTime() < deadline) {
                    scenario.onActivity {
                        if ((pending.get(it) as List<*>).size == names.size) ready.countDown()
                    }
                    ready.await(20, TimeUnit.MILLISECONDS)
                }
                assertEquals("Downloader did not initialize", 0L, ready.count)
                scenario.onActivity { activity ->
                    DownloadActivity::class.java.getDeclaredField("httpClient")
                        .apply { isAccessible = true }.set(activity, client)
                    DownloadActivity::class.java.getDeclaredMethod("startDownload")
                        .apply { isAccessible = true }.invoke(activity)
                }
                assertTrue("Not all artifacts were requested", responses.await(5, TimeUnit.SECONDS))
                val marker = File(directory, ".download_complete")
                val finished = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (!marker.exists() && System.nanoTime() < finished) Thread.sleep(20)
                names.forEach { name ->
                    val file = File(directory, name)
                    assertTrue("Missing artifact: $name", file.isFile)
                    assertEquals("valid", file.readText())
                }
                assertEquals("download-regression@1", marker.readText())
            }
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            directory.deleteRecursively()
            staging.deleteRecursively()
            DownloadActivity.testModel = null
        }
    }
}
