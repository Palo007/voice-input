package org.futo.voiceinput.commands

import java.util.Locale

/** A spoken command. Destructive commands remove text and need their own setting. */
enum class VoiceCommand(val destructive: Boolean = false) {
    NewLine, NewParagraph, Comma, Period, QuestionMark, ExclamationMark, Colon,
    DeleteThat(destructive = true), UndoDictation(destructive = true)
}

/**
 * The phrases of one language. Phrases are lowercase words separated by single spaces.
 * [literal] before a phrase makes it plain text.
 */
class VoiceCommandLanguage(
    val tag: String,
    val phrases: Map<VoiceCommand, List<String>>,
    val literal: String,
    /** The user's own phrases that type text: normalized phrase to the text to insert. */
    val snippets: Map<String, String> = emptyMap(),
) {
    /** This language with the user's replaced phrases and own mappings for its [tag]. */
    fun with(mappings: VoiceCommandMappings): VoiceCommandLanguage {
        if (mappings.isEmpty()) return this
        val own = (0 until VoiceCommandMappings.SNIPPETS).mapNotNull { mappings.snippets[tag to it] }
            .mapNotNull { (say, types) ->
                val phrase = VoiceCommandMappings.normalize(say)
                val text = types.trim()
                if (phrase.isEmpty() || phrase == literal || text.isEmpty()) null else phrase to text
            }.distinctBy { it.first }.toMap()
        return VoiceCommandLanguage(tag, phrases.mapValues { (_, list) ->
            list.flatMap { phrase ->
                mappings.overrides[tag to phrase]?.let(VoiceCommandMappings::split)?.takeIf { it.isNotEmpty() }
                    ?: listOf(phrase)
            }.filter { it != literal && it !in own }.distinct()
        }, literal, own)
    }
}

/**
 * The user's changes to the phrase tables. [overrides] replace a built-in phrase of a language,
 * keyed by (language tag, built-in phrase), with comma-separated phrases as typed. [snippets] are
 * up to [SNIPPETS] own mappings per language, keyed by (language tag, slot), from a phrase to the
 * text it types. Stored as tab-separated lines; the contents are user settings, not dictation.
 */
data class VoiceCommandMappings(
    val overrides: Map<Pair<String, String>, String> = emptyMap(),
    val snippets: Map<Pair<String, Int>, Pair<String, String>> = emptyMap(),
) {
    fun isEmpty() = overrides.values.all(String::isBlank) && snippets.values.all { it.first.isBlank() && it.second.isBlank() }

    fun serialize(): String = (
        overrides.filterValues(String::isNotBlank).map { (key, value) -> listOf("R", key.first, key.second, value) } +
        snippets.filterValues { it.first.isNotBlank() || it.second.isNotBlank() }
            .map { (key, value) -> listOf("S", key.first, key.second.toString(), value.first, value.second) }
    ).sortedBy { it.joinToString("\t") }.joinToString("\n") { fields -> fields.joinToString("\t") { clean(it) } }

    companion object {
        const val SNIPPETS = 3

        fun parse(stored: String): VoiceCommandMappings {
            val overrides = mutableMapOf<Pair<String, String>, String>()
            val snippets = mutableMapOf<Pair<String, Int>, Pair<String, String>>()
            stored.lineSequence().map { it.split('\t') }.forEach { f ->
                when {
                    f.size == 4 && f[0] == "R" -> overrides[f[1] to f[2]] = f[3]
                    f.size == 5 && f[0] == "S" -> f[2].toIntOrNull()?.takeIf { it in 0 until SNIPPETS }
                        ?.let { snippets[f[1] to it] = f[3] to f[4] }
                }
            }
            return VoiceCommandMappings(overrides, snippets)
        }

        /** Comma-separated phrases as typed, normalized; blanks and repeats dropped. */
        fun split(typed: String): List<String> =
            typed.split(',', ';').map(::normalize).filter(String::isNotEmpty).distinct()

        /** Like recognized words: lowercase, punctuation around each word removed. */
        fun normalize(phrase: String): String =
            phrase.trim().split(Regex("\\s+"))
                .map { word -> word.trim { !it.isLetterOrDigit() }.lowercase(Locale.ROOT) }
                .filter(String::isNotEmpty)
                .joinToString(" ")

        private fun clean(value: String) = value.replace(Regex("[\\t\\r\\n]"), " ")
    }
}

/** Phrase tables per language. Add a language here; the parser and settings help list follow. */
object VoiceCommandPhrases {
    val English = VoiceCommandLanguage("en", mapOf(
        VoiceCommand.NewLine to listOf("new line"),
        VoiceCommand.NewParagraph to listOf("new paragraph"),
        VoiceCommand.Comma to listOf("comma"),
        VoiceCommand.Period to listOf("period", "full stop"),
        VoiceCommand.QuestionMark to listOf("question mark"),
        VoiceCommand.ExclamationMark to listOf("exclamation mark", "exclamation point"),
        VoiceCommand.Colon to listOf("colon"),
        VoiceCommand.DeleteThat to listOf("delete that"),
        VoiceCommand.UndoDictation to listOf("undo dictation"),
    ), literal = "literal")

    val Slovak = VoiceCommandLanguage("sk", mapOf(
        VoiceCommand.NewLine to listOf("nový riadok"),
        VoiceCommand.NewParagraph to listOf("nový odsek"),
        VoiceCommand.Comma to listOf("čiarka"),
        VoiceCommand.Period to listOf("bodka"),
        VoiceCommand.QuestionMark to listOf("otáznik"),
        VoiceCommand.ExclamationMark to listOf("výkričník"),
        VoiceCommand.Colon to listOf("dvojbodka"),
        VoiceCommand.DeleteThat to listOf("vymaž to"),
        VoiceCommand.UndoDictation to listOf("zruš diktovanie"),
    ), literal = "doslova")

    val all = listOf(English, Slovak)

    /** "sk" (any region) selects Slovak; every other or unknown language uses English. */
    fun forLanguage(tag: String?): VoiceCommandLanguage {
        val base = tag?.trim()?.replace('_', '-')?.substringBefore('-')?.lowercase(Locale.ROOT)
        return all.firstOrNull { it.tag == base } ?: English
    }
}

sealed interface DictationPiece {
    data class Text(val text: String) : DictationPiece
    /** [endsSentence]: the recognizer ended a sentence at the command words. */
    data class Command(val command: VoiceCommand, val endsSentence: Boolean = false) : DictationPiece
    /** A user mapping: [text] is inserted as typed in settings. */
    data class Snippet(val text: String, val trailing: String = "") : DictationPiece
}

/**
 * Splits recognized text into plain text and commands. Case and punctuation attached to the words
 * are ignored; a multi-word phrase must not contain punctuation between its words.
 * Destructive commands match only as a sentence of their own. Text here is dictated content:
 * never log or persist it.
 */
object VoiceCommandParser {
    private class Token(val start: Int, val end: Int, val core: String, val leading: Boolean, val trailing: String)

    private const val SENTENCE_END = ".?!"
    private const val MARKS = ".,;:!?"

    /** Letters or digits, other than a short emoticon such as ":D" or "<3". */
    private fun isWording(text: String): Boolean =
        text.any { it.isLetterOrDigit() } && !(text.length <= 3 && text[0] in ":;=<")

    fun parse(text: String, language: VoiceCommandLanguage, destructive: Boolean): List<DictationPiece> {
        val tokens = tokenize(text)
        val phrases = (language.phrases.entries
            .filter { destructive || !it.key.destructive }
            .flatMap { (command, list) -> list.map { it.split(' ') to (DictationPiece.Command(command) as DictationPiece) } } +
            language.snippets.map { (phrase, text) -> phrase.split(' ') to DictationPiece.Snippet(text) })
            .sortedByDescending { it.first.size }
        val pieces = mutableListOf<DictationPiece>()
        val pending = StringBuilder()
        var copied = 0
        // Index of the first token after the last command; a destructive command may start there.
        var afterCommand = -1
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]
            if (token.core == language.literal && !token.leading && token.trailing.isEmpty()) {
                val literal = match(phrases, tokens, i + 1)
                if (literal != null) {
                    pending.append(text, copied, token.start)
                    val last = tokens[i + literal.first]
                    pending.append(text, tokens[i + 1].start, last.end)
                    copied = last.end
                    i += 1 + literal.first
                    continue
                }
            }
            val found = match(phrases, tokens, i)
            val accepted = found?.takeIf { (size, piece) ->
                (piece as? DictationPiece.Command)?.command?.destructive != true || (
                    (i == 0 || i == afterCommand || tokens[i - 1].trailing.any { it in SENTENCE_END }) &&
                    (i + size == tokens.size || tokens[i + size - 1].trailing.any { it in SENTENCE_END }))
            }
            if (accepted == null) { i++; continue }
            pending.append(text, copied, token.start)
            pending.toString().trim().takeIf { it.isNotEmpty() }?.let { pieces += DictationPiece.Text(it) }
            pending.clear()
            i += accepted.first
            var piece = accepted.second
            // Words typed by a mapping keep the sentence's punctuation; marks and emoticons replace it.
            if (piece is DictationPiece.Snippet && isWording(piece.text)) {
                var trailing = tokens[i - 1].trailing
                if (piece.text.last() in MARKS) trailing = trailing.trimStart { it == '.' || it == piece.text.last() }
                piece = piece.copy(trailing = trailing)
            }
            if (piece is DictationPiece.Command) {
                piece = piece.copy(endsSentence = tokens[i - 1].trailing.any { it in SENTENCE_END })
            }
            pieces += piece
            copied = tokens[i - 1].end
            afterCommand = i
        }
        pending.append(text, copied, text.length)
        pending.toString().trim().takeIf { it.isNotEmpty() }?.let { pieces += DictationPiece.Text(it) }
        return pieces
    }

    private fun match(phrases: List<Pair<List<String>, DictationPiece>>, tokens: List<Token>, index: Int): Pair<Int, DictationPiece>? {
        for ((words, piece) in phrases) {
            if (index + words.size > tokens.size) continue
            if (words.indices.all { k ->
                    val token = tokens[index + k]
                    token.core == words[k] && !token.leading && (k == words.size - 1 || token.trailing.isEmpty())
                }) return words.size to piece
        }
        return null
    }

    private fun tokenize(text: String): List<Token> {
        val tokens = mutableListOf<Token>()
        var i = 0
        while (i < text.length) {
            while (i < text.length && text[i].isWhitespace()) i++
            if (i >= text.length) break
            val start = i
            while (i < text.length && !text[i].isWhitespace()) i++
            val raw = text.substring(start, i)
            var coreStart = 0
            while (coreStart < raw.length && !raw[coreStart].isLetterOrDigit()) coreStart++
            var coreEnd = raw.length
            while (coreEnd > coreStart && !raw[coreEnd - 1].isLetterOrDigit()) coreEnd--
            tokens += Token(start, i, raw.substring(coreStart, coreEnd).lowercase(Locale.ROOT),
                leading = coreStart > 0, trailing = raw.substring(coreEnd))
        }
        return tokens
    }
}
