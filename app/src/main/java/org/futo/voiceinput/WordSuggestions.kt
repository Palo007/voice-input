package org.futo.voiceinput

import java.text.Normalizer

/** Replaces [from], the last words before the cursor, with [to]. Editor content: never log it. */
internal class WordSuggestion(val from: String, val to: String)

/** What the suggestion bar shows for the last [word] before the cursor. Editor content: never log it. */
internal class WordBar(
    val word: String,
    /** At most two, the best first. */
    val suggestions: List<WordSuggestion>,
    /** [word] is in the shared dictionary, in this or in small letters. */
    val known: Boolean,
    /** [word] has only the capital that starts its sentence, so the capital may not belong to it. */
    val sentenceCapital: Boolean
)

/** Finds words of the shared dictionary that look like the last words before the cursor. */
internal class WordSuggestions(words: Collection<String>) {
    private class Entry(val word: String, val key: String)

    private val spellings = words.toSet()
    private val entries = words.map { Entry(it, key(it)) }.filter { it.key.length > 1 }

    /** Null when there is no word right before the cursor. */
    fun bar(textBeforeCursor: String): WordBar? {
        val text = textBeforeCursor.replace(TRAILING, "")
        val found = WORD.findAll(text).toList().takeLast(MAX_SPAN)
        val last = found.lastOrNull()?.takeIf { it.range.last == text.length - 1 } ?: return null
        val word = last.value
        if (word.none(Char::isLetter) || !SharedDictionary.isValid(word)) return null
        // The last word, the last two and the last three: names are often heard as several words.
        val starts = found.indices.reversed().takeWhile { i ->
            i == found.lastIndex || text.substring(found[i].range.last + 1, found[i + 1].range.first) == " "
        }.map { found[it].range.first }

        val known = word in spellings || word.lowercase() in spellings
        val sentenceCapital = DictationEditing.isPlainCapitalized(word) && startsSentence(text, last.range.first)
        val otherCapital = listOfNotNull(otherCapital(word)?.let { WordSuggestion(word, it) })
        // The small-letter version is the one to save, so similar words must not push it out.
        val similar = similar(text, starts).distinctBy { it.to }
            .take(if (sentenceCapital && !known) MAX_SUGGESTIONS - 1 else MAX_SUGGESTIONS)
        val suggestions = (similar + otherCapital).distinctBy { it.to }.take(MAX_SUGGESTIONS)
        return WordBar(word, suggestions, known, sentenceCapital)
    }

    private fun startsSentence(text: String, start: Int): Boolean {
        val before = text.substring(0, start).trimEnd(' ', '\t')
        return before.isEmpty() || before.last() in SENTENCE_ENDS
    }

    /** [starts]: where the last word, the last two and the last three begin in [text]. */
    private fun similar(text: String, starts: List<Int>): List<WordSuggestion> {
        val spans = starts.map(text::substring)
        val keys = spans.map(::key)
        // These keep their capital: "Dakujem" becomes "Ďakujem", not "ďakujem".
        val capital = starts.indices.map { spans[it].first().isUpperCase() && startsSentence(text, starts[it]) }
        return entries.mapNotNull { entry ->
            val allowed = allowedDistance(entry.key.length)
            // The closest span; of equal ones the shortest, so "a Zorbinek" does not lose its "a".
            val (index, distance) = keys.map { distance(it, entry.key, allowed) }.withIndex().minBy { it.value }
            val score = when {
                distance <= allowed -> distance.toDouble() / entry.key.length
                // The start of a longer word, as while typing it with the letter keys.
                keys[0].length >= MIN_PREFIX && entry.key.startsWith(keys[0]) -> 1.0
                else -> return@mapNotNull null
            }
            val span = if (distance <= allowed) index else 0
            val to = if (capital[span] && entry.word.substringBefore(' ').none(Char::isUpperCase))
                entry.word.replaceFirstChar(Char::uppercaseChar) else entry.word
            if (spans[span] == to) null else score to WordSuggestion(spans[span], to)
        }.sortedBy { it.first }.map { it.second }
    }

    private fun otherCapital(word: String): String? = when {
        DictationEditing.isPlainCapitalized(word) -> word.replaceFirstChar(Char::lowercaseChar)
        word.none(Char::isUpperCase) -> word.replaceFirstChar(Char::uppercaseChar).takeIf { it != word }
        else -> null
    }

    companion object {
        /** Text to read before the cursor: enough for three long words. */
        const val CONTEXT_CHARS = 200
        private const val MAX_SPAN = 3
        private const val MAX_SUGGESTIONS = 2
        private const val MIN_PREFIX = 3
        private const val SENTENCE_ENDS = ".!?…\n"
        private val WORD = Regex("[\\p{L}\\p{M}\\p{N}]+(?:['’-][\\p{L}\\p{M}\\p{N}]+)*")
        /** Spaces and punctuation behind the word, on the same line. */
        private val TRAILING = Regex("[^\\p{L}\\p{M}\\p{N}\\n]+$")
        private val MARKS = Regex("\\p{M}+")

        /** Letters and digits only, without accents, and with letters that sound alike made equal. */
        private fun key(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "")
            .lowercase().filter(Char::isLetterOrDigit).replace('y', 'i').replace('w', 'v').replace('c', 'k')

        private fun allowedDistance(length: Int): Int = when {
            length < 4 -> 0
            length < 6 -> 1
            length < 9 -> 2
            else -> 3
        }

        /** Letters to add, remove or change; more than [limit] is only known to be more. */
        private fun distance(a: String, b: String, limit: Int): Int {
            if (kotlin.math.abs(a.length - b.length) > limit) return limit + 1
            var previous = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val row = IntArray(b.length + 1)
                row[0] = i
                for (j in 1..b.length) {
                    row[j] = minOf(previous[j] + 1, row[j - 1] + 1, previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                }
                previous = row
            }
            return previous[b.length]
        }
    }
}
