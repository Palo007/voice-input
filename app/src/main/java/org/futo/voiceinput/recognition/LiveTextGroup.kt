package org.futo.voiceinput.recognition

/**
 * The newest live text: [closedText] never changes again (null when nothing was closed), [text] is the
 * open group from sample [start] on. [cuts] maps the pauses in it to the text up to there, if known.
 */
internal class LiveTextGroup(val closedText: String?, val start: Int, val text: String, val cuts: Map<Int, String?>)

/**
 * Decodes the group from [start] again, now until the pause at [cut]. A full group is closed first at its
 * longest pause. Null when [transcribe] fails or loses words that [openText] (up to [openEnd]) already had.
 */
internal suspend fun decodeLiveTextGroup(
    start: Int, openEnd: Int, openText: String, cuts: Map<Int, String?>, cut: Int,
    pauseFrames: (Int) -> Int, transcribe: suspend (from: Int, to: Int) -> String?
): LiveTextGroup? {
    // Closing where the model heard nothing would drop the words that a longer decode did find there.
    val known = if (openText.isBlank()) cuts else cuts.filterValues { it == null || it.isNotBlank() }
    val closeAt = PauseChunker.closingCut(start, cut, known.keys, pauseFrames)
    val closedText = closeAt?.let { known[it] ?: transcribe(start, it) ?: return null }
    if (closedText != null && closedText.isBlank() && openText.isNotBlank()) {
        return decodeLiveTextGroup(start, openEnd, openText, cuts + (closeAt to closedText), cut, pauseFrames, transcribe)
    }
    val groupStart = closeAt ?: start
    val text = transcribe(groupStart, cut) ?: return null
    if (text.isBlank() && groupStart < openEnd && openText.isNotBlank()) return null
    // After closing, the text up to the later pauses is not known: it started at the old group.
    val left = if (closeAt == null) cuts else cuts.filterKeys { it > closeAt }.mapValues { null }
    return LiveTextGroup(closedText, groupStart, text, left + (cut to text))
}
