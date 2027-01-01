package org.futo.voiceinput.recognition

import org.futo.voiceinput.tinyasr.TinyAsrModels
import kotlin.math.abs

/**
 * Editing while a model streams: it always sends the whole text and may still change words the user has
 * already made permanent, so the text after those words is found by comparing words.
 */
internal object StreamedLiveText {
    /** Streaming models whose live text can be made permanent. */
    val EDITABLE_RUNTIMES = setOf(TinyAsrModels.SLOVAK_RUNTIME, TinyAsrModels.ENGLISH_RUNTIME)

    private const val COMPARED_WORDS = 6
    /** Against one wrong word = 1. Keeps a repeated phrase from matching its other occurrence. */
    private const val PENALTY_PER_MOVED_WORD = 0.5

    /**
     * The text of a stream that an SK | EN switch ended: [permanent] and [lastShown] are its whole text when the
     * user last made it permanent and when the field last showed it; [finished] is null when the model failed.
     */
    class Ended(val permanent: String, lastShown: String?, finished: String?) {
        private val whole = finished?.takeIf { it.isNotBlank() } ?: lastShown ?: permanent
        /** Everything after [permanent]. */
        val text = after(permanent, whole)
        /** The part of it the field shows, and what came later. */
        val shown = lastShown?.let { after(permanent, it) }
        val afterShown = after(lastShown ?: permanent, whole)
        val isBlank = whole.isBlank()
    }

    /** True when every model this dictation may use has live text that an edit can make permanent. */
    fun canEdit(runtimes: List<String>, liveTextAtPauses: Boolean): Boolean = runtimes.isNotEmpty() && runtimes.all {
        it in EDITABLE_RUNTIMES || (liveTextAtPauses && it in PauseChunker.OFFLINE_PARAKEET_RUNTIMES)
    }

    /**
     * The part of [text] after the words of [permanent], an earlier version of the same text. The cut is
     * where the words before it are most like the last permanent ones, and near the same word count.
     * Measured in docs/plans/tinyasr-integration.md.
     */
    fun after(permanent: String, text: String): String {
        val before = words(permanent)
        val now = words(text)
        if (before.isEmpty()) return text.trim()
        val last = before.takeLast(COMPARED_WORDS).map(::plain)
        val plain = now.map(::plain)
        var best = Double.MAX_VALUE
        var cut = 0
        for (candidate in (0..now.size).sortedBy { abs(it - before.size) }) {
            val moved = PENALTY_PER_MOVED_WORD * abs(candidate - before.size)
            if (moved >= best) break
            val cost = moved + differentWords(last, plain.subList(maxOf(0, candidate - last.size), candidate))
            if (cost < best) {
                best = cost
                cut = candidate
            }
        }
        return now.drop(cut).joinToString(" ")
    }

    private fun words(text: String) = text.split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun plain(word: String) = word.filter(Char::isLetterOrDigit).lowercase()

    /** Words to change, add or remove to turn [a] into [b]. */
    private fun differentWords(a: List<String>, b: List<String>): Int {
        var row = IntArray(b.size + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.size + 1)
            next[0] = i + 1
            for (j in b.indices) {
                next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
            }
            row = next
        }
        return row[b.size]
    }
}
