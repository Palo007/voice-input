package org.futo.voiceinput.recognition

import kotlin.math.sqrt

/**
 * Live text at pauses for offline models (issue #52, idea 2).
 *
 * While the user speaks, the recording is cut at pauses. Pieces next to each other form a group of
 * up to about 15 s that is decoded again as a whole at each pause, because a piece decoded alone
 * ends like a sentence. This object only picks where to cut; it does not decode.
 *
 * Pauses are found from the level of 20 ms frames relative to this piece's own speech level,
 * so quiet recordings (about -37 dBFS) are cut the same way as loud ones.
 */
object PauseChunker {
    private const val FRAME_SAMPLES = 320 // 20 ms at 16 kHz
    /** A pause must be at least this long (500 ms) to cut there. */
    const val MIN_PAUSE_FRAMES = 25
    /** The cut is placed up to 300 ms into the pause, so the piece keeps a short silent tail. */
    private const val MAX_CUT_OFFSET_FRAMES = 15
    /** Pieces shorter than 1.5 s are not decoded alone; short pieces lose context. */
    const val MIN_CHUNK_SAMPLES = 16_000 * 3 / 2
    /** Without a pause, a piece is cut anyway after 15 s, at the quietest point near its end. */
    const val MAX_CHUNK_SAMPLES = 16_000 * 15
    /** Below about -54 dBFS RMS the piece has no speech worth decoding early. */
    private const val MIN_SPEECH_RMS = 0.002
    /** Speech must be at least this many times louder than the background to tell pauses apart. */
    private const val MIN_CONTRAST = 4.0
    /**
     * The speech level is the loudest 10% of frames, but never more than the loudest 500 ms. Without
     * this limit, a short phrase in a long quiet piece (speech under 10% of it) read as background,
     * so the piece was never cut and its text appeared tens of seconds late.
     */
    private const val SPEECH_LEVEL_FRAMES = 25

    /** Speech and background level of the 20 ms frames in [rms]. */
    private class Levels(rms: DoubleArray) {
        private val sorted = rms.sortedArray()
        private val floor = sorted[rms.size / 10]
        private val speech = sorted[maxOf(rms.size * 9 / 10, rms.size - SPEECH_LEVEL_FRAMES)]
        val hasSpeech = speech >= MIN_SPEECH_RMS
        val canTellPauses = speech >= floor * MIN_CONTRAST
        /** Halfway between background and speech on a log scale, but well below speech. */
        val quiet = minOf(sqrt(maxOf(floor, 1e-6) * speech), speech / 4)
    }

    /**
     * Returns an absolute sample index in (from, to) where the piece [from, to) can be cut and its
     * first part decoded, or null when there is no good cut yet. [samples] holds [from, to).
     */
    fun findCut(samples: FloatArray, from: Int, to: Int): Int? {
        val length = to - from
        if (length < MIN_CHUNK_SAMPLES) return null
        val frames = length / FRAME_SAMPLES
        val rms = frameRms(samples, frames)
        val levels = Levels(rms)
        if (!levels.hasSpeech) return null

        if (levels.canTellPauses) {
            val quiet = levels.quiet
            val minCutFrame = MIN_CHUNK_SAMPLES / FRAME_SAMPLES
            // The latest pause wins, so as much text as possible is shown at once.
            var runEnd = frames
            var frame = frames - 1
            while (frame >= 0) {
                if (rms[frame] >= quiet) { runEnd = frame; frame--; continue }
                var runStart = frame
                while (runStart > 0 && rms[runStart - 1] < quiet) runStart--
                val runLength = runEnd - runStart
                if (runLength >= MIN_PAUSE_FRAMES) {
                    val cutFrame = runStart + minOf(runLength / 2, MAX_CUT_OFFSET_FRAMES)
                    val spokeBefore = (0 until runStart).any { rms[it] >= quiet }
                    if (cutFrame >= minCutFrame && spokeBefore) return from + cutFrame * FRAME_SAMPLES
                }
                runEnd = runStart
                frame = runStart - 1
            }
        }

        if (length < MAX_CHUNK_SAMPLES) return null
        // No pause for 15 s: cut at the quietest point in the second before the last 200 ms.
        return SwitchSegments.quietCut(samples, from, to - 10 * FRAME_SAMPLES).takeIf { it > from }
    }

    /** Length in 20 ms frames of the quiet stretch around sample [at] of [samples]. */
    fun pauseFrames(samples: FloatArray, at: Int): Int {
        val rms = frameRms(samples, samples.size / FRAME_SAMPLES)
        if (rms.isEmpty()) return 0
        val quiet = Levels(rms).quiet
        val frame = minOf(at / FRAME_SAMPLES, rms.size)
        return (frame until rms.size).takeWhile { rms[it] < quiet }.size +
            (frame - 1 downTo 0).takeWhile { rms[it] < quiet }.size
    }

    /**
     * Where to close the group that starts at [start], before it grows to [end]: null while it is not
     * full, otherwise the longest of the earlier [cuts] in it, preferring those after its first 5 s.
     */
    fun closingCut(start: Int, end: Int, cuts: Collection<Int>, pauseFrames: (Int) -> Int): Int? {
        if (end - start <= MAX_CHUNK_SAMPLES) return null
        return cuts.filter { it - start >= MAX_CHUNK_SAMPLES / 3 }.ifEmpty { cuts }.maxByOrNull(pauseFrames)
    }

    /** A tail with fewer loud frames than this (60 ms) holds no word, only clicks or breath. */
    private const val MAX_TAIL_SPEECH_FRAMES = 3

    /**
     * True when [tail], the audio left after the last decoded piece, holds no speech, so Stop can
     * deliver the text already shown without waiting to decode it. [reference] is earlier audio of
     * the same recording that holds speech; its levels tell speech from the room. When the levels
     * cannot be told apart, the tail counts as speech and is decoded as usual.
     */
    fun isSilentTail(reference: FloatArray, tail: FloatArray): Boolean {
        val referenceFrames = reference.size / FRAME_SAMPLES
        if (referenceFrames < MIN_CHUNK_SAMPLES / FRAME_SAMPLES) return false
        val levels = Levels(frameRms(reference, referenceFrames))
        if (!levels.hasSpeech || !levels.canTellPauses) return false
        // A partial last frame is checked too: the end of the tail is where a new word would be.
        val tailFrames = (tail.size + FRAME_SAMPLES - 1) / FRAME_SAMPLES
        return frameRms(tail, tailFrames).count { it >= levels.quiet } < MAX_TAIL_SPEECH_FRAMES
    }

    private fun frameRms(samples: FloatArray, frames: Int) = DoubleArray(frames) { frame ->
        val start = frame * FRAME_SAMPLES
        val end = minOf(start + FRAME_SAMPLES, samples.size)
        var sum = 0.0
        for (i in start until end) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        sqrt(sum / (end - start))
    }

    /** Runtimes whose offline engine can decode pieces while recording. */
    val OFFLINE_PARAKEET_RUNTIMES = setOf("parakeet", "orukeet", "parakeet_ultra", "parakeet_sk")
}
