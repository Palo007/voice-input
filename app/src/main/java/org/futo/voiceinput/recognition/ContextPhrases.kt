package org.futo.voiceinput.recognition

/** The names and words a recognizer should look out for. Private like dictated text: never log or report them. */
internal object ContextPhrases {
    const val MAX_PHRASES = 64
    private const val MAX_CALLER_PHRASES = 32
    private const val MAX_LENGTH = 48
    private val ENTRY_SEPARATOR = Regex("[,\\r\\n]+")
    private val SPACES = Regex("\\s+")

    /**
     * Most useful first, because only [MAX_PHRASES] are used: what the calling app asked for, [nearby]
     * names from the text around the cursor, the personal dictionary, then the shared keyboard dictionary with names and abbreviations (capitals) before common words.
     */
    fun build(
        caller: List<String>, personalDictionary: String, sharedWords: Collection<String>, nearby: List<String> = emptyList()
    ): List<String> {
        val personal = personalDictionary.split(ENTRY_SEPARATOR).map { it.substringAfter("=>") }
        val (names, others) = sharedWords.partition { word -> word.any(Char::isUpperCase) }
        return (usable(caller).take(MAX_CALLER_PHRASES) + usable(nearby) + usable(personal) + usable(names) + usable(others))
            .distinct().take(MAX_PHRASES).toList()
    }

    private fun usable(phrases: Collection<String>): Sequence<String> = phrases.asSequence()
        .map { it.replace(SPACES, " ").trim() }
        .filter { it.length in 2..MAX_LENGTH && it.any(Char::isLetter) }
}
