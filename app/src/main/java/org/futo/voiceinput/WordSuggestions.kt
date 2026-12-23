package org.futo.voiceinput

/**
 * Replaces [from], the last words before the cursor, and [after], the rest of the word behind it,
 * with [to]. Editor content: never log it.
 */
internal class WordSuggestion(val from: String, val to: String, val after: String = "")

/** What the suggestion bar shows for the [word] at the cursor. Editor content: never log it. */
internal class WordBar(
    val word: String,
    /** The best first. */
    val suggestions: List<WordSuggestion>,
    /** [word] is in the shared dictionary, in this or in small letters. */
    val known: Boolean,
    /** [word] is in a word list, so there is no need to save it. */
    val familiar: Boolean,
    /** [word] has only the capital that starts its sentence, so the capital may not belong to it. */
    val sentenceCapital: Boolean
)

/** Finds words that look like the last words before the cursor, first in the shared dictionary, then in word lists. */
internal class WordSuggestions(words: Collection<String>) {
    private class Entry(val word: String, val key: String)

    private val spellings = words.toSet()
    private val entries = words.map { Entry(it, WordKey.of(it)) }.filter { it.key.length > 1 }

    /**
     * Null when there is no word at the cursor. With selected text, [textBeforeCursor] ends with it.
     * [lists] are asked in turn until one has the word; otherwise the first one counts.
     */
    fun bar(textBeforeCursor: String, textAfterCursor: String = "", lists: Sequence<WordList> = emptySequence()): WordBar? {
        // The cursor may be inside a word that the user wants to correct.
        if (JOINER_AT_END.containsMatchIn(textBeforeCursor) && textAfterCursor.firstOrNull()?.let(::isWordChar) == true) return null
        val after = if (textBeforeCursor.lastOrNull()?.let(::isWordChar) == true)
            REST_OF_WORD.find(textAfterCursor)?.value.orEmpty() else ""
        val text = textBeforeCursor.replace(TRAILING, "") + after
        val found = WORD.findAll(text).toList().takeLast(MAX_SPAN)
        val last = found.lastOrNull()?.takeIf { it.range.last == text.length - 1 } ?: return null
        val word = last.value
        if (word.none(Char::isLetter) || !SharedDictionary.isValid(word)) return null
        // The last word, the last two and the last three: names are often heard as several words.
        val starts = found.indices.reversed().takeWhile { i ->
            i == found.lastIndex || text.substring(found[i].range.last + 1, found[i + 1].range.first) == " "
        }.map { found[it].range.first }

        val known = word in spellings || word.lowercase() in spellings
        var matches: WordList.Matches? = null
        var list: WordList? = null
        for (next in lists) {
            val own = next.matches(word, MAX_SUGGESTIONS)
            if (matches == null || own.familiar) { matches = own; list = next }
            if (own.familiar) break
        }
        val familiar = matches?.familiar == true
        val sentenceCapital = DictationEditing.isPlainCapitalized(word) && startsSentence(text, last.range.first)

        val replacements = similar(text, starts).take(MAX_SHARED).toMutableList()
        // "ne viem" for "neviem"; common words that happen to form another one are left alone.
        if (starts.size > 1 && !familiar) text.substring(starts[1]).let { two ->
            list?.joined(two)?.let { replacements.add(two to withCapitalOf(two, it)) }
        }
        matches?.similar?.mapTo(replacements) { word to withCapitalOf(word, it) }
        // For an unknown word it is often the spelling to save, so it must be in sight.
        otherCapital(word)?.let {
            replacements.add(if (known || familiar) minOf(replacements.size, MAX_SUGGESTIONS - 1) else minOf(replacements.size, 1), word to it)
        }
        val suggestions = replacements.distinctBy { it.second }.filter { it.first != it.second }.take(MAX_SUGGESTIONS)
            .map { (from, to) -> WordSuggestion(from.dropLast(after.length), to, after) }
        return WordBar(word, suggestions, known, familiar, sentenceCapital)
    }

    private fun withCapitalOf(word: String, replacement: String) =
        if (word.first().isUpperCase() && replacement.none(Char::isUpperCase)) replacement.replaceFirstChar(Char::uppercaseChar)
        else replacement

    private fun startsSentence(text: String, start: Int): Boolean {
        val before = text.substring(0, start).trimEnd(' ', '\t')
        return before.isEmpty() || before.last() in SENTENCE_ENDS
    }

    /** [starts]: where the last word, the last two and the last three begin in [text]. */
    private fun similar(text: String, starts: List<Int>): List<Pair<String, String>> {
        val spans = starts.map(text::substring)
        val keys = spans.map(WordKey::of)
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
            if (spans[span] == to) null else score to (spans[span] to to)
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
        /** Text to read behind the cursor: the rest of a word. */
        const val AFTER_CHARS = SharedDictionary.MAX_WORD_LENGTH
        private const val MAX_SPAN = 3
        private const val MAX_SUGGESTIONS = 12
        /** Of the shared dictionary, so that a large one does not hide the common words. */
        private const val MAX_SHARED = 5
        private const val MIN_PREFIX = 3
        private const val SENTENCE_ENDS = ".!?…\n"
        private val WORD = Regex("[\\p{L}\\p{M}\\p{N}]+(?:['’-][\\p{L}\\p{M}\\p{N}]+)*")
        /** Spaces and punctuation behind the word, on the same line. */
        private val TRAILING = Regex("[^\\p{L}\\p{M}\\p{N}\\n]+$")
        private val JOINER_AT_END = Regex("[\\p{L}\\p{M}\\p{N}]['’-]$")
        private val REST_OF_WORD = Regex("^(?:['’-]?[\\p{L}\\p{M}\\p{N}]+)+")

        private fun isWordChar(char: Char) = char.isLetterOrDigit() || Character.getType(char) == Character.NON_SPACING_MARK.toInt()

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
