package org.futo.voiceinput

/**
 * Gives dictated words the capitals they have in the shared keyboard dictionary: "futo" becomes "FUTO",
 * and "open ai" becomes "OpenAI". Only the same letters match. Similar-sounding words are left alone,
 * because a typing dictionary holds many words and would replace correct ones (other word endings).
 */
internal class SharedWords(val words: Collection<String>) {
    /** For the suggestion bar; prepared on first use, off the main thread. */
    val suggestions by lazy { WordSuggestions(words) }

    private val tokens: Map<String, String>
    private val phrases: Map<String, String>
    private val phrasePattern: Regex?

    init {
        // A lowercase entry has no capitals to give, and must not lowercase the start of a sentence.
        // Of two spellings like "Polish" and "polish" both are right, so the text stays as it is.
        val spellings = words.map(String::trim).filter { it.length > 1 }.groupBy(String::lowercase)
            .filterValues { it.distinct().size == 1 }.mapValues { it.value.first() }
            .filter { (lower, word) -> lower != word }
        tokens = spellings.filterKeys { it.all(Char::isLetterOrDigit) }
            // "IT" or "US" would change every "it" and "us".
            .filterKeys { it.length > 2 }
        val splitNames = tokens.values.mapNotNull { word ->
            val parts = word.split(CAMEL_CASE)
            // "iPhone" is not split: "can I phone you" must stay.
            if (parts.size > 1 && parts.all { it.length > 1 }) parts.joinToString(" ").lowercase() to word else null
        }
        phrases = splitNames.toMap() + spellings.filterKeys { !it.all(Char::isLetterOrDigit) }
        phrasePattern = phrases.keys.sortedByDescending(String::length).takeIf { it.isNotEmpty() }
            ?.joinToString("|", "(?<![\\p{L}\\p{N}])(?:", ")(?![\\p{L}\\p{N}])") { Regex.escape(it) }
            ?.toRegex(RegexOption.IGNORE_CASE)
    }

    /** Text that one of [reserved] matches stays as it is, for the user's own corrections. */
    fun apply(text: String, reserved: List<Regex> = emptyList()): String {
        if (tokens.isEmpty() && phrases.isEmpty()) return text
        val joined = if (phrasePattern == null) text else replace(text, phrasePattern, phrases, reserved)
        return replace(joined, TOKEN, tokens, reserved)
    }

    private fun replace(text: String, pattern: Regex, spellings: Map<String, String>, reserved: List<Regex>): String {
        val kept = reserved.flatMap { own -> own.findAll(text).map { it.range } }
        return pattern.replace(text) { match ->
            val word = spellings[match.value.lowercase()]
            when {
                word == null || kept.any { it.first <= match.range.last && match.range.first <= it.last } -> match.value
                // "Vitamin C" at the start of a sentence, saved as "vitamin C".
                match.value.first().isUpperCase() && word.substringBefore(' ').none(Char::isUpperCase) ->
                    word.replaceFirstChar(Char::uppercaseChar)
                else -> word
            }
        }
    }

    companion object {
        val NONE = SharedWords(emptyList())
        private val CAMEL_CASE = Regex("(?<=\\p{Ll})(?=\\p{Lu})")
        /** A run of letters and digits, but not the ending after an apostrophe ("we're"). */
        private val TOKEN = Regex("(?<![\\p{L}\\p{N}])(?<![\\p{L}\\p{N}]['’])[\\p{L}\\p{N}]+")
    }
}
