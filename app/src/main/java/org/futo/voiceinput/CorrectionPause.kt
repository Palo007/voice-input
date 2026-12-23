package org.futo.voiceinput

/**
 * Keeps silence from ending the recording while the user corrects text: until speech that follows
 * some silence, or for [MAX_MS] after the last cursor move or edit, so the microphone cannot stay
 * on without end. [start] and [clear] run on the main thread, [holds] on the recorder thread.
 */
internal class CorrectionPause {
    /** 0 when no correction is going on. */
    @Volatile private var startedAt = 0L
    private var seen = 0L
    private var wasQuiet = false
    private var over = true

    fun start(nowMs: Long) { startedAt = nowMs }

    fun clear() { startedAt = 0L }

    /** [silentFrames] and [speechFrames] are the current run of 30 ms frames; one of them is 0. */
    fun holds(nowMs: Long, silentFrames: Int, speechFrames: Int): Boolean {
        val started = startedAt
        if (started == 0L) return false
        if (started != seen) {
            seen = started
            wasQuiet = false
            over = false
        }
        // Speech that simply goes on through the tap is not yet the end of the correction.
        if (silentFrames >= QUIET_FRAMES) wasQuiet = true
        if ((wasQuiet && speechFrames > SPEECH_FRAMES) || nowMs - started >= MAX_MS) over = true
        return !over
    }

    companion object {
        const val MAX_MS = 20_000L
        const val QUIET_FRAMES = 10
        const val SPEECH_FRAMES = 8
    }
}
