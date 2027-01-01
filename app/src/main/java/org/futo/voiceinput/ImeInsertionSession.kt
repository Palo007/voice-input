package org.futo.voiceinput

import org.futo.voiceinput.commands.DictationFormatter
import org.futo.voiceinput.commands.FieldKind
import org.futo.voiceinput.commands.FieldProfile
import org.futo.voiceinput.commands.LastDictationMemory
import org.futo.voiceinput.commands.VoiceCommandOptions

/** The editor boundary. Snapshots are transient and must never be logged or persisted. */
internal interface InsertionEditor {
    fun snapshot(): InsertionSnapshot?
    fun replace(text: String, composing: Boolean): Boolean
    fun finishComposition(): Boolean
    /** Deletes [deleteBefore] units before the cursor, then commits [insert] over the selection, as one edit. */
    fun edit(deleteBefore: Int, insert: String): Boolean
    /** Replaces absolute [start] until [end] with [text], then puts the cursor at absolute [cursor], as one edit. */
    fun replaceRange(start: Int, end: Int, text: String, cursor: Int): Boolean
    /** Moves the cursor one character back or [forward], as an arrow key does. */
    fun moveCursor(forward: Boolean): Boolean = false
    /** Makes existing text from absolute [start] until [end] the composing text, without changing it. */
    fun composeRange(start: Int, end: Int): Boolean = false
}

internal class InsertionSnapshot(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val offset: Int = 0
)

/** [imeOptions] is part of the key so a restart that turns a field private starts a new session. */
internal data class ImeEditorKey(val packageName: String?, val fieldId: Int, val inputType: Int, val imeOptions: Int = 0)

/**
 * Voice commands and field formatting for one field. [options] is read on each delivery because
 * settings load asynchronously. [memory] holds the last dictation for "delete that" under [key].
 */
internal class InsertionFormatting(
    val field: FieldProfile,
    val options: () -> VoiceCommandOptions,
    val memory: LastDictationMemory,
    val key: ImeEditorKey
)

/**
 * What happens when the app empties the field during dictation, as sending a message does.
 * [stop] ends the dictation and returns whether it did; it may run inside a delivery.
 */
internal class SentField(val enabled: () -> Boolean = { false }, val stop: () -> Boolean = { false })

/** Owns dictation across Android input callbacks, including view-only recreation. */
internal class ImeInputSessionLifecycle(
    /** See [ImeInsertionSession.freezeLiveText]. */
    private val freezeLiveText: () -> Boolean = { false },
    private val sentField: SentField = SentField(),
    private val resetRecognizer: () -> Unit
) {
    var insertion: ImeInsertionSession? = null
        private set
    private var editorKey: ImeEditorKey? = null
    private var connection: Any? = null
    private var needsInitialization = true

    fun startInput(key: ImeEditorKey, connection: Any?, restarting: Boolean) {
        // A restart of the same field may bring a new connection; startView then checks the field.
        if (!restarting || editorKey != key) {
            cancel()
            this.connection = connection
        }
        editorKey = key
    }

    /** See [ImeInsertionSession.isElsewhere]. Ask before [startInput], which may end the session. */
    fun isElsewhere(key: ImeEditorKey, editor: InsertionEditor?, settled: Boolean): Boolean =
        insertion?.isElsewhere(editor, otherKey = editorKey != key, settled) == true

    fun startView(connection: Any?, editor: InsertionEditor?, automaticSpacing: Boolean,
        formatting: InsertionFormatting? = null): Boolean {
        if (this.connection !== connection && insertion?.rebind(editor) != true) cancel()
        this.connection = connection
        if (!needsInitialization) return false
        insertion = editor?.let { ImeInsertionSession(it, automaticSpacing, formatting, freezeLiveText, sentField) }
        needsInitialization = false
        return true
    }

    fun finishView(recreating: Boolean) {
        if (!recreating) cancel()
    }

    fun finishInput() {
        cancel()
        editorKey = null
    }

    fun cancel() {
        insertion?.cancel()
        insertion = null
        connection = null
        needsInitialization = true
        resetRecognizer()
    }
}

/** One utterance in one input connection, independent of the input view's lifetime. */
internal class ImeInsertionSession(
    private var editor: InsertionEditor,
    private val automaticSpacing: Boolean = true,
    private val formatting: InsertionFormatting? = null,
    /**
     * Makes the live text sent so far permanent, so later live and final text holds only newer
     * speech. True when the recognizer supports that for this dictation; dictation then goes on at
     * the cursor after the user moves it or edits the field. Main thread.
     */
    private val freezeLiveText: () -> Boolean = { false },
    private val sentField: SentField = SentField()
) {
    private var active = true
    private var started = false
    private var composingStart = -1
    private var composingText: String? = null
    /**
     * What the recognizer sent for the live text in the field, while its later results still start
     * with it. Set without [composingText]: the user moved the cursor and the text could not be frozen.
     */
    private var liveRaw: String? = null
    private var pronounI = true
    /** The whole text of the field when last known, to notice that it was sent or left. Never log it. */
    private var fieldText: String? = null

    init {
        editor.snapshot()?.let(::remember)
    }

    /** Live text is in the field and may still change. */
    val isComposing: Boolean get() = composingText != null

    /** Live text of this dictation has reached the field. */
    var holdsText = false
        private set

    /** [language] selects the voice-command phrases; see [InsertionFormatting]. */
    fun partial(text: String, language: String? = null): Boolean = deliver(text, composing = true, language)

    fun finish(text: String, language: String?): Boolean = deliver(text, composing = false, language)

    fun cancel() {
        // Keep already accepted text. Removing it could undo a selection replacement or user edit.
        // Finishing composition does not change text or selection, even after ownership was lost.
        if (composingText != null) editor.finishComposition()
        active = false
        composingText = null
    }

    /**
     * Continues on [newEditor], a new connection to the same field. Live text that is still in place
     * with the cursor behind it proves that it is the same field, or else mostly the same text (some
     * apps restart input when the user taps or edits). Otherwise returns false.
     */
    fun rebind(newEditor: InsertionEditor?): Boolean {
        if (!active) return false
        val snapshot = newEditor?.snapshot() ?: return false
        val length = composingText?.length
        // The app ended the composition together with the old connection.
        if (length == null || !ownsComposition(snapshot) ||
            !newEditor.composeRange(composingStart, composingStart + length)) {
            val known = fieldText?.takeUnless(::isBlankField) ?: return false
            if (snapshot.offset != 0 || sharedLength(known, snapshot.text) * 2 < maxOf(known.length, snapshot.text.length)) return false
            if (length != null) {
                if (!newEditor.finishComposition() || !freezeLiveText()) return false
                composingText = null
                liveRaw = null
                formatting?.memory?.forget()
            }
        }
        editor = newEditor
        remember(snapshot)
        return true
    }

    /** Only a complete read counts: a failed one looks empty too. */
    private fun remember(snapshot: InsertionSnapshot) {
        if (snapshot.offset == 0) fieldText = snapshot.text
    }

    /** The app emptied the field, which held text before. */
    private fun isCleared(snapshot: InsertionSnapshot): Boolean =
        sentField.enabled() && fieldText?.let(::isBlankField) == false && snapshot.offset == 0 && isBlankField(snapshot.text)

    /**
     * After the app restarted input: [newEditor] is a field that was cleared, or another one. Only
     * with [SentField.enabled]. Apps restart input for the same field too, after an edit of their
     * own and often right after focus: [settled] is false that early. [otherKey]: the kind of field changed.
     */
    fun isElsewhere(newEditor: InsertionEditor?, otherKey: Boolean, settled: Boolean): Boolean {
        if (!active || !sentField.enabled()) return false
        val snapshot = newEditor?.snapshot()
        val known = fieldText
        if (snapshot == null || snapshot.offset != 0 || known == null) return settled && otherKey
        if (isCleared(snapshot)) return true
        if (isBlankField(known)) return settled && (otherKey || !isBlankField(snapshot.text))
        // A word cut, pasted or corrected by the app leaves most of the text as it was.
        return (settled || holdsText) &&
            sharedLength(known, snapshot.text) * 2 < minOf(known.length, snapshot.text.length)
    }

    fun edit(edit: DictationEdit, committed: () -> Unit): Boolean {
        val applied = applyEdit(edit, committed)
        // Our own buttons may empty the field; that is not a sent message.
        fieldText = null
        editor.snapshot()?.let(::remember)
        return applied
    }

    /**
     * Applies [edit] at the cursor. Live text that is still composing is first committed as it
     * stands, then [committed] runs, so the caller can stop sending that text again: later partial
     * and final results then insert only newer text at the cursor, after the edit.
     * Without ownership (the user moved the cursor or edited the field) the edit still applies at
     * the cursor, and dictation goes on from there.
     */
    private fun applyEdit(edit: DictationEdit, committed: () -> Unit): Boolean {
        // Also clears a stale composing span from an earlier IME, which some editors skip when deleting.
        if (!editor.finishComposition()) return false
        started = true
        // The field changed by hand; "delete that" must not remove an earlier dictation now.
        formatting?.memory?.forget()
        composingText = null
        liveRaw = null
        committed()
        // The editor moves the cursor; later live text goes in wherever it ends up.
        if (edit is DictationEdit.MoveCursor) return editor.moveCursor(edit.forward)
        val snapshot = editor.snapshot() ?: return false
        val start = minOf(snapshot.selectionStart, snapshot.selectionEnd)
        val end = maxOf(snapshot.selectionStart, snapshot.selectionEnd)
        if (edit == DictationEdit.Lowercase || edit is DictationEdit.ReplaceWord) return replaceBefore(edit, snapshot, start)
        // Even an empty replacement removes the selection.
        if (start != end) return editor.edit(0, DictationEditing.selectionReplacement(edit))
        val before = snapshot.text.substring(0, start)
        val plan = DictationEditing.plan(before.takeLast(DictationEditing.contextChars(edit)), edit)
        if (plan.isNoop) return true
        // "." replaces a space before the cursor; the space then goes behind it when a word follows.
        val space = edit == DictationEdit.Period && automaticSpacing && before.lastOrNull()?.isWhitespace() == true &&
            plan.deleteBefore > 0 && needsSpace(".", snapshot.text.substring(end))
        return editor.edit(plan.deleteBefore, if (space) plan.insert + " " else plan.insert)
    }

    /** Changes only the letter or word where offsets are known, so links or mentions around it survive. */
    private fun replaceBefore(edit: DictationEdit, snapshot: InsertionSnapshot, start: Int): Boolean {
        val end = maxOf(snapshot.selectionStart, snapshot.selectionEnd)
        if (edit is DictationEdit.ReplaceWord && (start != end || edit.after.isNotEmpty())) return replaceWordAt(edit, snapshot, end)
        // A selection is left alone: there is no obvious text to change.
        if (start != end) return true
        val before = snapshot.text.substring(0, start).takeLast(DictationEditing.contextChars(edit))
        if (snapshot.offset < 0) {
            // Without offsets the text from the change is rewritten, which drops links and
            // formatting in it, so only nearby text is changed.
            val plan = DictationEditing.plan(before, edit, pronounI)
            if (plan.isNoop || plan.deleteBefore > DictationEditing.CONTEXT_CHARS) return true
            return editor.edit(plan.deleteBefore, plan.insert)
        }
        val target = (if (edit is DictationEdit.ReplaceWord) DictationEditing.replaceTarget(before, edit)
            else DictationEditing.lowercaseTarget(before, pronounI)) ?: return true
        val cursor = snapshot.offset + start
        val from = cursor - target.distance
        val after = cursor + target.text.length - target.length
        return editor.replaceRange(from, from + target.length, target.text, after)
    }

    /** Replaces a word that is selected or has the cursor inside it; only where offsets are known. */
    private fun replaceWordAt(edit: DictationEdit.ReplaceWord, snapshot: InsertionSnapshot, cursor: Int): Boolean {
        if (snapshot.offset < 0 || !snapshot.text.startsWith(edit.after, cursor)) return true
        val before = snapshot.text.substring(0, cursor).takeLast(DictationEditing.CONTEXT_CHARS)
        val target = DictationEditing.replaceTarget(before, edit) ?: return true
        if (edit.after.isNotEmpty() && target.distance != target.length) return true
        val from = snapshot.offset + cursor - target.distance
        val to = from + target.length + edit.after.length
        return editor.replaceRange(from, to, target.text, snapshot.offset + cursor + target.text.length - target.length)
    }

    fun selectionChanged(start: Int, end: Int, candidatesStart: Int, candidatesEnd: Int) {
        if (!active) return
        // An emptied field puts the cursor at its start, or behind an invisible character left there.
        // Without live text to look after, the report may also follow an edit by the user.
        if (sentField.enabled() && (composingText == null || maxOf(start, end) <= CLEARED_CURSOR)) {
            editor.snapshot()?.let {
                if (!isCleared(it)) remember(it) else if (sentField.stop()) return
            }
        }
        val length = composingText?.length ?: return
        val composingEnd = composingStart + length
        if (start == end && end == composingEnd) {
            if (candidatesStart == composingStart && candidatesEnd == composingEnd) return
            // The composition is gone although text and cursor are unchanged; a snapshot cannot show that.
            if (candidatesStart == -1 && candidatesEnd == -1) return userMoved()
        }
        // Late reports of our own earlier writes end up here too: the field itself decides.
        val snapshot = editor.snapshot() ?: return
        if (snapshot.offset >= 0 && !ownsComposition(snapshot)) userMoved()
    }

    /**
     * The user moved the cursor or edited the field. Live text is committed where it stands.
     * When the recognizer can stop resending it, dictation goes on at the new cursor; otherwise
     * only the final result goes on there, see [finishAfterMove].
     */
    private fun userMoved() {
        if (!editor.finishComposition()) {
            active = false
            return
        }
        composingText = null
        if (freezeLiveText()) liveRaw = null
        // The field changed by hand; "delete that" must not remove an earlier dictation now.
        formatting?.memory?.forget()
    }

    /**
     * The final result repeats live text that was committed when the user moved on: only what
     * follows it goes in, at the cursor. Refused when the result does not start with the same words
     * (a better final text may have other punctuation), and in number, phone and password fields, where half of a value could be wrong unnoticed.
     */
    private fun finishAfterMove(live: String, text: String, language: String?): Boolean {
        if (composingText != null) userMoved()
        fun words(text: String) = WORD.findAll(text).toList()
        fun plain(words: List<MatchResult>) = words.map { it.value.filter(Char::isLetterOrDigit).lowercase() }
        val shown = plain(words(live))
        val result = words(text)
        val rest = result.getOrNull(shown.size)?.let { text.substring(it.range.first).trim() }.orEmpty()
        val continues = active && plain(result.take(shown.size)) == shown &&
            formatting?.field?.kind in setOf(null, FieldKind.Text, FieldKind.Email, FieldKind.Url)
        liveRaw = null
        val delivered = continues && (rest.isEmpty() || deliver(rest, composing = false, language))
        // Never a second try: the live text is no longer known.
        active = false
        return delivered
    }

    private fun deliver(text: String, composing: Boolean, language: String?): Boolean {
        if (!active) return false
        if (!started) {
            // An earlier IME/connection may have left a composing span around unrelated text.
            if (!editor.finishComposition()) return false
            started = true
        }
        if (language != null) pronounI = !DictationFormatter.isSlovak(language)
        val live = liveRaw
        // Later live text would repeat what is already committed.
        if (composing && live != null && composingText == null) return false
        val snapshot = editor.snapshot() ?: return false
        if (isCleared(snapshot)) {
            if (composing) {
                if (sentField.stop()) return false
            } else if (holdsText) {
                // The text it belongs to was sent; the rest must not start the next message.
                active = false
                composingText = null
                return true
            }
        }
        val previous = composingText
        // A blank interim hypothesis must not erase the user's selection or the last partial.
        if (composing && text.isBlank()) return true
        // Without absolute selection offsets we cannot safely replace a later partial.
        if (composing && snapshot.offset < 0) return false
        if (live != null && !ownsComposition(snapshot)) {
            if (!composing) return finishAfterMove(live, text, language)
            // After a freeze, live text not yet accepted is sent again and goes in at the new cursor.
            userMoved()
            return false
        }
        val from = if (previous == null) minOf(snapshot.selectionStart, snapshot.selectionEnd)
            else composingStart - snapshot.offset
        val to = if (previous == null) maxOf(snapshot.selectionStart, snapshot.selectionEnd)
            else from + previous.length
        if (from !in 0..snapshot.text.length || to !in from..snapshot.text.length) return false
        // Formatting sees only the field text before the insertion point; it never leaves this method.
        val formatted = formatting?.let {
            DictationFormatter.format(text, snapshot.text.substring(0, from), it.field, it.options(), language,
                final = !composing,
                previousDictation = if (composing || it.field.isPrivate) null else it.memory.recall(it.key))
        }
        val output = formatted?.text ?: text
        // Final only, and within the text read above. A selection is replaced as usual, without
        // also deleting text before it.
        val deleteBefore = if (previous == null && from != to) 0 else (formatted?.deleteBefore ?: 0).coerceIn(0, from)
        val start = from - deleteBefore
        if (output.isEmpty() && previous == null && deleteBefore == 0) {
            // Live text that formats to nothing (only a command so far) leaves the field alone.
            if (!composing) active = false
            return true
        }
        val spaced = if (output.isNotEmpty() && automaticSpacing &&
            language?.substringBefore('-') !in setOf("zh", "ja", "th", "lo", "km", "my")) {
            val before = snapshot.text.substring(0, start)
            (if (needsSpace(before, output)) " " else "") + output +
                (if (needsSpace(before + output, snapshot.text.substring(to))) " " else "")
        } else output
        if (composing && spaced == previous) return true
        // An empty composing span is not kept by editors, which would look like a lost composition.
        // Earlier live text stays until the final result replaces it.
        if (composing && spaced.isEmpty()) return true
        val written = when {
            deleteBefore == 0 -> editor.replace(spaced, composing)
            snapshot.offset >= 0 -> {
                // commitText would replace a composing region instead of the range, so end it first.
                (previous == null || editor.finishComposition()) && editor.replaceRange(
                    snapshot.offset + start, snapshot.offset + to, spaced, snapshot.offset + start + spaced.length)
            }
            // Without offsets nothing composes; the text read before the cursor excludes a selection.
            else -> editor.edit(deleteBefore, spaced)
        }
        if (!written) return false
        if (!composing) formatting?.let {
            if (it.field.isPrivate) it.memory.forget() else it.memory.remember(it.key, spaced)
        }
        if (composing) {
            composingStart = snapshot.offset + from
            composingText = spaced
            liveRaw = text
            holdsText = true
            if (snapshot.offset == 0) fieldText = snapshot.text.replaceRange(start, to, spaced)
        } else {
            active = false
            composingText = null
        }
        return true
    }

    private fun ownsComposition(snapshot: InsertionSnapshot): Boolean {
        val previous = composingText ?: return false
        if (snapshot.offset < 0) return false
        val from = composingStart - snapshot.offset
        val to = from + previous.length
        return from >= 0 && to <= snapshot.text.length && snapshot.selectionStart == to &&
            snapshot.selectionEnd == to && snapshot.text.substring(from, to) == previous
    }

    /** Whether a space belongs between [before] and [after], which follows it directly. */
    private fun needsSpace(before: String, after: String): Boolean {
        if (before.isEmpty() || after.isEmpty()) return false
        val left = before.codePointBefore(before.length)
        val right = after.codePointAt(0)
        val unspaced = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA, Character.UnicodeScript.THAI,
            Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER, Character.UnicodeScript.MYANMAR)
        if (Character.UnicodeScript.of(left) in unspaced || Character.UnicodeScript.of(right) in unspaced) return false
        val leftWord = Character.isLetterOrDigit(left) || left in SPACED_MARKS || left in SKIN_TONES ||
            Character.getType(left) in setOf(Character.END_PUNCTUATION.toInt(),
                Character.FINAL_QUOTE_PUNCTUATION.toInt(), Character.OTHER_SYMBOL.toInt()) ||
            (Character.getType(left) == Character.CURRENCY_SYMBOL.toInt() && Character.isLetter(right)) ||
            (left == HIGH_QUOTE.code && closesQuote(before.dropLast(1)))
        val rightWord = Character.isLetterOrDigit(right) ||
            (Character.getType(right) in setOf(Character.START_PUNCTUATION.toInt(), Character.INITIAL_QUOTE_PUNCTUATION.toInt()) &&
                !(right == HIGH_QUOTE.code && closesQuote(before)))
        return leftWord && rightWord
    }

    /** A high quote after [before] closes a Slovak quotation (low quote first); in English it opens one. */
    private fun closesQuote(before: String): Boolean =
        before.lastOrNull { it == LOW_QUOTE || it == HIGH_QUOTE } == LOW_QUOTE

    private companion object {
        const val LOW_QUOTE = '\u201E'
        const val HIGH_QUOTE = '\u201C'
        /** Punctuation a word follows with a space, and the variation selector that ends many emoji. */
        val SPACED_MARKS = ".,!?;:%\u2030\u2026\uFE0F".map { it.code }.toSet()
        val SKIN_TONES = 0x1F3FB..0x1F3FF
        const val CLEARED_CURSOR = 2
        val WORD = Regex("\\S+")

        /** Some editors keep a line break or a zero-width character in an empty field. */
        fun isBlankField(text: String) =
            text.all { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }

        /** How much of both texts is the same, counted from their start and from their end. */
        fun sharedLength(a: String, b: String): Int {
            val prefix = a.commonPrefixWith(b).length
            return prefix + a.substring(prefix).commonSuffixWith(b.substring(prefix)).length
        }
    }
}
