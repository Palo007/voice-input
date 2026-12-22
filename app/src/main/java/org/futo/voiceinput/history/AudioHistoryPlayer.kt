package org.futo.voiceinput.history

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.InputStream

private const val SAMPLE_RATE = 16000

/**
 * Plays a saved recording (16 kHz mono 16-bit PCM) through the media stream. Returns when playback
 * ends; cancel the calling coroutine to stop early.
 */
suspend fun playAudioHistory(context: Context, input: InputStream) = withContext(Dispatchers.IO) { input.use { stream ->
    val playback = coroutineContext.job
    val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    val audioManager = context.getSystemService(AudioManager::class.java)
    val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        // Every kind of loss is negative.
        .setOnAudioFocusChangeListener { change -> if (change < 0) playback.cancel() }
        .build()
    // Headphones unplugged: a private recording must not continue on the speaker.
    val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = playback.cancel()
    }
    val minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT)
    val track = AudioTrack.Builder()
        .setAudioAttributes(attributes)
        .setAudioFormat(AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build())
        .setBufferSizeInBytes(maxOf(minBuffer, SAMPLE_RATE)) // At least half a second.
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
    try {
        check(track.state == AudioTrack.STATE_INITIALIZED) { "Audio output is not available" }
        context.applicationContext.registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        check(audioManager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            "Audio output is in use"
        }
        track.play()
        // About a quarter of a second, so Stop reacts quickly.
        val buffer = ByteArray(8192)
        fun write(data: ByteArray, length: Int) {
            var offset = 0
            while (offset < length) {
                ensureActive()
                val written = track.write(data, offset, minOf(buffer.size, length - offset))
                check(written >= 0) { "Audio output failed ($written)" }
                offset += written
            }
        }
        var carry = 0
        while (true) {
            ensureActive()
            val read = stream.read(buffer, carry, buffer.size - carry)
            if (read < 0) break
            val available = carry + read
            // AudioTrack takes whole 16-bit frames only.
            val whole = available - available % 2
            write(buffer, whole)
            carry = available - whole
            if (carry > 0) buffer[0] = buffer[whole]
        }
        // A stream starts only once its buffer is full. One buffer of silence starts even a short
        // recording, and when it has been accepted all speech has been played out of the buffer.
        write(ByteArray(track.bufferSizeInFrames * 2), track.bufferSizeInFrames * 2)
        track.stop()
    } finally {
        audioManager.abandonAudioFocusRequest(focus)
        // Throws if the receiver was never registered.
        runCatching { context.applicationContext.unregisterReceiver(noisy) }
        runCatching { track.pause(); track.flush() }
        track.release()
    }
} }
