package org.futo.voiceinput.commands

import org.futo.voiceinput.DictationEditing
import java.util.Locale

data class VoiceCommandOptions(
    val enabled: Boolean = false,
    val destructive: Boolean = false,
    /** The user's replaced phrases and own mappings. */
    val mappings: VoiceCommandMappings = VoiceCommandMappings(),
)

/** Remove [deleteBefore] UTF-16 units before the insertion point, then insert [text]. */
data class FormattedInsertion(val text: String, val deleteBefore: Int = 0)

/**
 * Turns one recognized utterance into the text to insert, from the field type and the text before
 * the insertion point ([before]). Pure: the same utterance always gives the same result, so live
 * text can be rendered on every update without running a command twice. Only a [final] result
 * deletes text outside the utterance. Inputs are dictated or field content: never log or persist them.
 */
object DictationFormatter {
    private const val RECOGNIZER_PUNCTUATION = ".,;:!?"
    private const val SENTENCE_END = ".?!"
    private const val SNIPPET_MARKS = ".,;:!?…"

    fun format(
        text: String, before: String, field: FieldProfile, options: VoiceCommandOptions,
        language: String?, final: Boolean, previousDictation: String? = null
    ): FormattedInsertion = when (field.kind) {
        FieldKind.Text -> prose(text, before, field, options, language, final, previousDictation)
        FieldKind.Email -> FormattedInsertion(email(text.lowercase(Locale.ROOT), language))
        FieldKind.Url -> FormattedInsertion(url(text, language))
        FieldKind.Number -> FormattedInsertion(number(text, language, field))
        FieldKind.Phone -> FormattedInsertion(phone(text, language))
        FieldKind.DateTime, FieldKind.Password -> FormattedInsertion(text)
    }

    private enum class Attach { None, Punctuation, Break }
    private enum class Case { Keep, Upper, Lower }

    private fun prose(
        text: String, before: String, field: FieldProfile, options: VoiceCommandOptions,
        language: String?, final: Boolean, previousDictation: String?
    ): FormattedInsertion {
        val destructive = options.destructive && !field.isPrivate
        val pieces = if (options.enabled) {
            VoiceCommandParser.parse(text, VoiceCommandPhrases.forLanguage(language).with(options.mappings), destructive)
        } else listOf(DictationPiece.Text(text.trim()))

        val out = StringBuilder()
        // Where own-mapping text sits in [out]: it is inserted as typed, so no later rule changes it.
        val typed = mutableListOf<IntRange>()
        var attach = Attach.None
        var nextCase = Case.Keep
        var deletePrevious = false
        for (piece in pieces) {
            when (piece) {
                is DictationPiece.Text -> {
                    if (piece.text.isEmpty()) continue
                    val chunk = applyCase(piece.text, nextCase, language)
                    nextCase = Case.Keep
                    if (out.isNotEmpty() && out.last() != '\n' && !out.last().isWhitespace()) out.append(' ')
                    out.append(chunk)
                }
                is DictationPiece.Snippet -> {
                    // A single punctuation mark such as ";" attaches to the text before; other text gets a space.
                    val word = piece.text.length != 1 || piece.text[0] !in SNIPPET_MARKS
                    if (word) {
                        if (out.isNotEmpty() && out.last() != '\n' && !out.last().isWhitespace()) out.append(' ')
                    } else {
                        trimTrailingSpaces(out)
                        if (out.isEmpty()) {
                            if (attach == Attach.None) attach = Attach.Punctuation
                        } else if (out.last() in RECOGNIZER_PUNCTUATION && typed.none { out.lastIndex in it }) {
                            out.setLength(out.length - 1)
                        }
                    }
                    typed += out.length until out.length + piece.text.length
                    out.append(piece.text).append(piece.trailing)
                    nextCase = Case.Keep
                }
                is DictationPiece.Command -> {
                    when (val command = piece.command) {
                        VoiceCommand.Comma, VoiceCommand.Period, VoiceCommand.QuestionMark,
                        VoiceCommand.ExclamationMark, VoiceCommand.Colon -> {
                            val mark = punctuation(command)
                            trimTrailingSpaces(out)
                            if (out.isEmpty()) {
                                if (attach == Attach.None) attach = Attach.Punctuation
                            } else if (out.last() in RECOGNIZER_PUNCTUATION) {
                                out.setLength(out.length - 1)
                            }
                            out.append(mark)
                            // Without a sentence end at the command, a capital after it may be a name.
                            nextCase = if (mark in SENTENCE_END) Case.Upper
                                else if (piece.endsSentence) Case.Lower else Case.Keep
                        }
                        VoiceCommand.NewLine, VoiceCommand.NewParagraph -> {
                            // A single-line field has no line breaks; the editor action is not sent.
                            if (!field.multiline) continue
                            trimTrailingSpaces(out)
                            if (out.isEmpty() && attach == Attach.None) attach = Attach.Break
                            out.append(if (command == VoiceCommand.NewLine) "\n" else "\n\n")
                            nextCase = Case.Upper
                        }
                        VoiceCommand.DeleteThat -> {
                            if (out.isEmpty()) deletePrevious = true else removeLastSentence(out)
                            if (out.isEmpty()) attach = Attach.None
                            nextCase = Case.Keep
                        }
                        VoiceCommand.UndoDictation -> {
                            if (out.isEmpty()) deletePrevious = true
                            out.clear()
                            attach = Attach.None
                            nextCase = Case.Keep
                        }
                    }
                }
            }
            // Deleting commands only shorten the text: drop what they removed.
            typed.removeAll { it.first >= out.length }
            for (i in typed.indices) typed[i] = typed[i].first..minOf(typed[i].last, out.lastIndex)
        }

        var deleteBefore = 0
        var context = before
        if (deletePrevious && final && destructive && !previousDictation.isNullOrEmpty() &&
            before.endsWith(previousDictation)) {
            deleteBefore = previousDictation.length
            context = before.substring(0, before.length - deleteBefore)
        }
        if (final && attach == Attach.Punctuation) {
            // Like the "." editing button: replaces spaces and one trailing "." or ",".
            val start = DictationEditing.punctuationStart(context)
            deleteBefore += context.length - start
            context = context.substring(0, start)
        } else if (final && attach == Attach.Break) {
            val start = context.trimEnd { it == ' ' || it == '\t' }.length
            deleteBefore += context.length - start
            context = context.substring(0, start)
        }

        var result = out.toString()
        if (attach == Attach.None && result.isNotEmpty()) {
            val previous = context.trimEnd { it.isWhitespace() && it != '\n' }
            val sentenceStart = previous.isEmpty() || previous.last() in SENTENCE_END || previous.last() == '\n'
            // A capital after text that continues a sentence is kept: it may be a name.
            val first = result.indexOfFirst { it.isLetterOrDigit() }
            if (sentenceStart && field.capitalization == FieldCapitalization.Sentences &&
                typed.none { first in it }) result = applyCase(result, Case.Upper, language)
        }
        result = when (field.capitalization) {
            FieldCapitalization.Characters -> uppercaseExcept(result, typed)
            FieldCapitalization.Words -> capitalizeWords(result, typed)
            else -> result
        }
        return FormattedInsertion(result, deleteBefore)
    }

    private fun punctuation(command: VoiceCommand): Char = when (command) {
        VoiceCommand.Comma -> ','
        VoiceCommand.Period -> '.'
        VoiceCommand.QuestionMark -> '?'
        VoiceCommand.ExclamationMark -> '!'
        VoiceCommand.Colon -> ':'
        else -> error("not punctuation")
    }

    private fun trimTrailingSpaces(out: StringBuilder) {
        while (out.isNotEmpty() && out.last().isWhitespace() && out.last() != '\n') out.setLength(out.length - 1)
    }

    /** Removes the last sentence, or line breaks after it; the end of the sentence before it stays. */
    private fun removeLastSentence(out: StringBuilder) {
        trimTrailingSpaces(out)
        if (out.endsWith('\n')) {
            out.setLength(out.trimEnd('\n').length)
            return
        }
        var end = out.length
        while (end > 0 && out[end - 1] in SENTENCE_END) end--
        var cut = end
        // A dot inside an address or a number ("example.com", "1.5") does not end a sentence.
        while (cut > 0 && out[cut - 1] != '\n' && !(cut < end && endsSentence(out, cut))) cut--
        out.setLength(cut)
        trimTrailingSpaces(out)
    }

    /** A sentence mark, possibly inside closing quotes or brackets, then whitespace at [at]. */
    private fun endsSentence(text: CharSequence, at: Int): Boolean {
        if (!text[at].isWhitespace()) return false
        var mark = at - 1
        while (mark >= 0 && text[mark] in CLOSERS) mark--
        if (mark < 0 || text[mark] !in SENTENCE_END) return false
        // A dot before a small word belongs to a date or an abbreviation ("5. mája", "napr. mlieko").
        val next = text.substring(at).trimStart().takeWhile { !it.isWhitespace() }.trim { !it.isLetterOrDigit() }
        return text[mark] != '.' || next.isEmpty() || !next.all { it.isLowerCase() || it in WORD_JOINERS }
    }

    private const val CLOSERS = "\"'\u2019\u201C\u201D)]"

    /**
     * Upper: capitalize a first word that has no capitals ("iPhone" is kept).
     * Lower: lowercase a plainly capitalized first word ("I", "USA", "O'Brien" are kept).
     */
    private fun applyCase(text: String, case: Case, language: String?): String {
        if (case == Case.Keep) return text
        val first = text.indexOfFirst { it.isLetterOrDigit() }
        if (first < 0) return text
        var end = first
        while (end < text.length && (text[end].isLetterOrDigit() ||
                (text[end] in WORD_JOINERS && end + 1 < text.length && text[end + 1].isLetter()))) end++
        val word = text.substring(first, end)
        val change = if (case == Case.Upper) word.none { it.isUpperCase() || it.isTitleCase() }
            else DictationEditing.isPlainCapitalized(word, pronounI = !isSlovak(language))
        if (!change) return text
        val letter = text.substring(first, first + 1)
        return text.substring(0, first) +
            (if (case == Case.Upper) letter.uppercase(Locale.ROOT) else letter.lowercase(Locale.ROOT)) +
            text.substring(first + 1)
    }

    private const val WORD_JOINERS = "'\u2019\u02BC-"

    /** [keep] holds ordered, non-overlapping ranges of [text] that stay as they are. */
    private fun uppercaseExcept(text: String, keep: List<IntRange>): String {
        val out = StringBuilder(text.length)
        var copied = 0
        for (range in keep) {
            out.append(text.substring(copied, range.first).uppercase(Locale.ROOT))
            out.append(text, range.first, range.last + 1)
            copied = range.last + 1
        }
        return out.append(text.substring(copied).uppercase(Locale.ROOT)).toString()
    }

    private fun capitalizeWords(text: String, keep: List<IntRange>): String {
        val out = StringBuilder(text.length)
        var start = true
        for ((i, c) in text.withIndex()) {
            out.append(if (start && c.isLetter() && keep.none { i in it }) c.titlecaseChar() else c)
            start = c.isWhitespace()
        }
        return out.toString()
    }

    private fun lowercaseFirst(text: String): String =
        if (text.isNotEmpty() && text[0].isUpperCase()) text[0].lowercaseChar() + text.substring(1) else text

    private val ADDRESS_WORDS = mapOf(
        "en" to mapOf("at" to "@", "dot" to ".", "underscore" to "_", "dash" to "-", "hyphen" to "-",
            "slash" to "/", "colon" to ":"),
        "sk" to mapOf("zavináč" to "@", "bodka" to ".", "podčiarkovník" to "_", "pomlčka" to "-",
            "lomka" to "/", "dvojbodka" to ":"))

    private val NUMBER_WORDS = mapOf(
        "en" to mapOf("zero" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
            "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "minus" to "-",
            "plus" to "+", "star" to "*", "hash" to "#", "pound" to "#"),
        "sk" to mapOf("nula" to "0", "jeden" to "1", "jedna" to "1", "jedno" to "1", "dva" to "2", "dve" to "2",
            "tri" to "3", "štyri" to "4", "päť" to "5", "šesť" to "6", "sedem" to "7", "osem" to "8",
            "deväť" to "9", "mínus" to "-", "plus" to "+", "hviezdička" to "*", "mriežka" to "#"))

    fun isSlovak(language: String?): Boolean = VoiceCommandPhrases.forLanguage(language).tag == "sk"

    private fun words(language: String?, table: Map<String, Map<String, String>>): Map<String, String> =
        table[VoiceCommandPhrases.forLanguage(language).tag] ?: emptyMap()

    private fun tokens(text: String): List<String> = text.trim().split(Regex("\\s+"))

    private fun core(token: String): String = token.trim { !it.isLetterOrDigit() }.lowercase(Locale.ROOT)

    /** Replaces whole spoken words from [map], keeping other tokens, and joins without spaces. */
    private fun spokenSymbols(text: String, map: Map<String, String>): String =
        tokens(text).joinToString("") { map[core(it)] ?: it }

    /** Spoken symbols, no spaces, no commas, no trailing period. */
    private fun email(text: String, language: String?): String =
        spokenSymbols(text, words(language, ADDRESS_WORDS).filterValues { it != "/" && it != ":" })
            .replace(",", "").trimEnd('.')

    /** An address only when a symbol was spoken; address bars are search boxes too, so other text keeps its spaces. */
    private fun url(text: String, language: String?): String {
        val symbols = words(language, ADDRESS_WORDS).filterValues { it in setOf(".", "/", ":") }
        if (tokens(text).none { core(it) in symbols }) return text.trim().trimEnd('.', ',')
        return lowercaseFirst(spokenSymbols(text, symbols).trimEnd('.', ','))
    }

    /** Words that change the value of digits around them, so the digits alone would be a wrong number. */
    private val NUMBER_MODIFIERS = setOf(
        "hundred", "thousand", "million", "billion", "point", "dot", "comma", "half", "double", "triple",
        "sto", "tisíc", "tisíce", "milión", "milióny", "miliónov", "miliarda", "miliardy", "miliárd",
        "celá", "celé", "celých", "bodka", "čiarka", "pol")

    /**
     * Spoken digits and symbols as characters, without spaces. Null when the text holds number words
     * that cannot be combined ("twenty-five", "one hundred"): it is then left for the field to filter.
     */
    private fun spokenDigits(text: String, language: String?): String? {
        val map = words(language, NUMBER_WORDS)
        val cores = tokens(text).map(::core)
        if (cores.any { it in NUMBER_MODIFIERS }) return null
        val joined = spokenSymbols(text, map)
        val unknownWord = cores.any { it !in map && it.any(Char::isLetter) }
        val spokenDigit = cores.any { map[it]?.first()?.isDigit() == true }
        return joined.takeUnless { unknownWord && (spokenDigit || joined.none(Char::isDigit)) }
    }

    private fun number(text: String, language: String?, field: FieldProfile): String {
        val spoken = spokenDigits(text, language) ?: return text.trim().trimEnd('.')
        val out = StringBuilder()
        var separator = -1
        for ((i, c) in spoken.withIndex()) {
            when {
                c.isDigit() -> out.append(c)
                c == '-' && field.signed && out.isEmpty() -> out.append(c)
                (c == '.' || c == ',') && field.decimal && out.lastOrNull()?.isDigit() == true &&
                    spoken.getOrNull(i + 1)?.isDigit() == true -> {
                    // Only one separator: an earlier one was a thousands separator.
                    if (separator >= 0) out.deleteCharAt(separator)
                    separator = out.length
                    out.append(c)
                }
            }
        }
        if (separator >= 0 && out[separator] == ',') {
            // Android number fields accept only "."; outside Slovak "1,234" is a thousands mark.
            if (!isSlovak(language) && out.length - separator == 4) out.deleteCharAt(separator)
            else out.setCharAt(separator, '.')
        }
        return out.toString()
    }

    private fun phone(text: String, language: String?): String =
        spokenDigits(text, language)?.filter { it.isDigit() || it in "+*#" } ?: text.trim().trimEnd('.')
}
