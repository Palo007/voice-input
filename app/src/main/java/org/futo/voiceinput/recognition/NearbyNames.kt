package org.futo.voiceinput.recognition

import java.text.Normalizer

/** Text around the cursor of the target field. Never log, store or report it. */
internal class NearbyText(val before: String, val after: String) {
    companion object {
        const val MAX_BEFORE = 1000
        const val MAX_AFTER = 500
        /** Live text needs longer than this to appear. */
        const val MAX_READ_MS = 500L
    }
}

/**
 * Finds the names in the text around the cursor, so the recognizer can spell them the same way. Only words with
 * capitals count: an unknown word in small letters is more often a typing mistake. The result is as private as the text.
 */
internal object NearbyNames {
    /** A long list makes the recognizer hear names nobody said, so only the nearest ones are used. */
    const val MAX_NAMES = 16
    private const val MAX_WORDS = 3
    private const val MAX_ACRONYM = 6
    /** Web and mail addresses. */
    private val ADDRESS = Regex("\\S*(?:@|://|www\\.)\\S*", RegexOption.IGNORE_CASE)
    /** Whole words only: codes such as "X7K9" and parts of paths are not names. */
    private val WORD = Regex("(?<![\\p{L}\\p{N}_#/\\\\.'’-])\\p{L}++(?:['’-]\\p{L}++)*+(?![\\p{N}_/\\\\]|\\.\\p{L})")
    private val CONTRACTION = Regex("['’](?:m|d|t|ll|re|ve)$", RegexOption.IGNORE_CASE)
    private val POSSESSIVE = Regex("['’][sS]$")
    private val ACCENT = Regex("\\p{Mn}")
    private const val SENTENCE_ENDS = ".!?…:;•*-–—\n"
    private const val OPENING = " \t\u00a0\"'„“”‚‘’«»([{"

    private class Word(val text: String, val start: Int, val end: Int, val isName: Boolean)

    /**
     * The nearest to the cursor first. [isOrdinary] tells whether a word is also written in small letters;
     * with anyAccents, words that differ only in accents count too.
     */
    fun find(text: NearbyText, isOrdinary: (word: String, anyAccents: Boolean) -> Boolean): List<String> {
        // The first and the last word may be cut off. Apps may send more text than asked for.
        val before = compose(if (text.before.length < NearbyText.MAX_BEFORE) text.before
            else text.before.takeLast(NearbyText.MAX_BEFORE).dropWhile { !it.isWhitespace() })
        val after = compose(if (text.after.length < NearbyText.MAX_AFTER) text.after
            else text.after.take(NearbyText.MAX_AFTER).dropLastWhile { !it.isWhitespace() })
        val all = ADDRESS.replace(before + after) { " ".repeat(it.value.length) }

        val runs = mutableListOf<MutableList<Word>>()
        for (match in WORD.findAll(all)) {
            val raw = match.value
            if (raw.none(Char::isUpperCase) || CONTRACTION.containsMatchIn(raw)) continue
            val word = raw.replace(POSSESSIVE, "")
            if (word.length < 2) continue
            val startsSentence = startsSentence(all, match.range.first)
            val isName = isName(word, startsSentence, isOrdinary)
            // "Včera Marek": the capital of the first word is not part of a name.
            if (!isName && (startsSentence || !word[0].isUpperCase())) continue
            val next = Word(word, match.range.first, match.range.last + 1, isName)
            val run = runs.lastOrNull()
            if (run != null && next.start == run.last().end + 1 && all[run.last().end] == ' ') run += next
            else runs += mutableListOf(next)
        }

        fun distance(start: Int, end: Int) = maxOf(before.length - end, start - before.length, 0)
        return runs.filter { run -> run.any { it.isName } }.flatMap { run ->
            // "Marek Malý" also teaches a surname that is an ordinary word otherwise. A longer row is a heading.
            val full = if (run.size in 2..MAX_WORDS) listOf(
                distance(run.first().start, run.last().end) to run.joinToString(" ") { it.text }) else emptyList()
            full + run.filter { it.isName }.map { distance(it.start, it.end) to it.text }
        }.sortedBy { it.first }.map { it.second }.distinct().take(MAX_NAMES)
    }

    private fun isName(word: String, startsSentence: Boolean, isOrdinary: (String, Boolean) -> Boolean): Boolean {
        val capitals = word.count(Char::isUpperCase)
        if (capitals == word.length && capitals > MAX_ACRONYM) return false
        // "iPhone" and "OpenAI" are never ordinary words; "Anna-Mária" has one capital in each part.
        if (capitals < word.length && word.split('-', '\'', '’').any { part -> part.drop(1).any(Char::isUpperCase) }) return true
        // At the start of a sentence "Prosim" is more likely "prosím" typed without accents than a name.
        val anyAccents = startsSentence && !ACCENT.containsMatchIn(Normalizer.normalize(word, Normalizer.Form.NFD))
        return !isOrdinary(word, anyAccents)
    }

    private fun startsSentence(text: String, start: Int): Boolean {
        val previous = text.substring(0, start).trimEnd { it in OPENING }
        return previous.isEmpty() || previous.last() in SENTENCE_ENDS || previous.last() == '\r'
    }

    private fun compose(text: String) = Normalizer.normalize(text, Normalizer.Form.NFC)
}
