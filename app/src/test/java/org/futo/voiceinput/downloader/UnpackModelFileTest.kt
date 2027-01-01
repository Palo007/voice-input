package org.futo.voiceinput.downloader

import kotlinx.coroutines.runBlocking
import org.futo.voiceinput.sha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.GZIPOutputStream

class UnpackModelFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val content = ByteArray(300_000) { (it % 251).toByte() }

    private fun packed(target: File) = packedFile(target).apply {
        GZIPOutputStream(outputStream()).use { it.write(content) }
    }

    private fun hash() = sha256(folder.newFile().apply { writeBytes(content) })

    @Test
    fun installsTheCheckedFileAndRemovesTheDownload() = runBlocking {
        val target = File(folder.newFolder(), "model.bin")
        unpackModelFile(packed(target), target, content.size.toLong(), hash())
        assertTrue(content.contentEquals(target.readBytes()))
        assertEquals(listOf(target), target.parentFile!!.listFiles()!!.toList())
    }

    @Test
    fun wrongContentLeavesNothingBehind() {
        val target = File(folder.newFolder(), "model.bin")
        val download = packed(target)
        assertThrows(DownloadRejected::class.java) {
            runBlocking { unpackModelFile(download, target, content.size.toLong(), "0".repeat(64)) }
        }
        assertFalse(target.exists())
        assertEquals(0, target.parentFile!!.listFiles()!!.size)
    }
}
