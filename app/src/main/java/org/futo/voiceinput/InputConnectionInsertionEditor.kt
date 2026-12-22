package org.futo.voiceinput

import android.icu.text.BreakIterator
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/** Never follows a newly focused editor. Each instance belongs to one connection. */
internal class InputConnectionInsertionEditor(
    private val connection: InputConnection,
    private val isCurrent: () -> Boolean
) : InsertionEditor {
    override fun snapshot(): InsertionSnapshot? {
        if (!isCurrent()) return null
        return try {
            val extracted = connection.getExtractedText(ExtractedTextRequest().apply {
                hintMaxChars = 4096
            }, 0)
            val text = extracted?.text
            val snapshot = if (extracted != null && text != null && extracted.startOffset >= 0 &&
                extracted.partialStartOffset < 0 && extracted.selectionStart in 0..text.length &&
                extracted.selectionEnd in 0..text.length) {
                InsertionSnapshot(text.toString(), extracted.selectionStart, extracted.selectionEnd, extracted.startOffset)
            } else {
                // Unknown absolute positions disable composing updates, not final-only dictation.
                // Enough before the cursor for field formatting and "delete that" to check earlier text.
                val before = connection.getTextBeforeCursor(FALLBACK_BEFORE_CHARS, 0)?.toString().orEmpty()
                val selected = connection.getSelectedText(0)?.toString().orEmpty()
                val after = connection.getTextAfterCursor(2, 0)?.toString().orEmpty()
                InsertionSnapshot(before + selected + after, before.length, before.length + selected.length, offset = -1)
            }
            snapshot.takeIf { isCurrent() }
        } catch (_: RuntimeException) {
            // An editor failure must not put its text or exception message in diagnostics.
            null
        }
    }

    override fun replace(text: String, composing: Boolean): Boolean {
        if (!isCurrent()) return false
        return try {
            if (composing) connection.setComposingText(text, 1) else connection.commitText(text, 1)
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun composeRange(start: Int, end: Int): Boolean {
        if (!isCurrent()) return false
        return try {
            connection.setComposingRegion(start, end)
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun edit(deleteBefore: Int, insert: String): Boolean {
        if (!isCurrent()) return false
        return try {
            connection.beginBatchEdit()
            try {
                // With a selection deleteBefore is 0: commitText then replaces the selection,
                // and an empty commit just removes it.
                val commit = insert.isNotEmpty() || deleteBefore == 0
                (deleteBefore == 0 || connection.deleteSurroundingText(deleteBefore, 0)) &&
                    (!commit || connection.commitText(insert, 1))
            } finally {
                connection.endBatchEdit()
            }
        } catch (_: RuntimeException) {
            // Do not expose editor contents through the exception.
            false
        }
    }

    override fun replaceRange(start: Int, end: Int, text: String, cursor: Int): Boolean {
        if (!isCurrent()) return false
        return try {
            connection.beginBatchEdit()
            try {
                connection.setSelection(start, end) && connection.commitText(text, 1) &&
                    connection.setSelection(cursor, cursor)
            } finally {
                connection.endBatchEdit()
            }
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun moveCursor(forward: Boolean): Boolean {
        if (!isCurrent()) return false
        return try {
            val snapshot = snapshot() ?: return false
            val start = minOf(snapshot.selectionStart, snapshot.selectionEnd)
            val end = maxOf(snapshot.selectionStart, snapshot.selectionEnd)
            // Text on that side, outside any selection; empty at the start or end of the field.
            val near = if (forward) snapshot.text.drop(end).take(CURSOR_CONTEXT_CHARS)
                else snapshot.text.take(start).takeLast(CURSOR_CONTEXT_CHARS)
            if (snapshot.offset >= 0) {
                // Like an arrow key: a selection collapses to its edge, otherwise one character.
                val cursor = when {
                    start != end -> if (forward) end else start
                    forward -> start + nextCharacterEnd(near)
                    else -> start - (near.length - DictationEditing.previousCharacterStart(near, near.length))
                }
                if (start == end && cursor == start) return true
                return connection.setSelection(snapshot.offset + cursor, snapshot.offset + cursor)
            }
            // Without positions an arrow key event is the fallback. Never at an end of the field:
            // there the editor would not use it and focus could move to another field.
            if (near.isEmpty()) return true
            val code = if (forward) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
            // Flags as in InputMethodService.sendDownUpKeyEvents, so the editor stays in touch mode.
            val time = SystemClock.uptimeMillis()
            fun key(action: Int) = KeyEvent(time, time, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE)
            connection.sendKeyEvent(key(KeyEvent.ACTION_DOWN)) && connection.sendKeyEvent(key(KeyEvent.ACTION_UP))
        } catch (_: RuntimeException) {
            false
        }
    }

    /** End of the whole character (emoji, combining marks) at the start of [text]. */
    private fun nextCharacterEnd(text: String): Int {
        if (text.isEmpty()) return 0
        val breaks = BreakIterator.getCharacterInstance().apply { setText(text) }
        return breaks.following(0).let { if (it == BreakIterator.DONE) text.length else it }
    }

    override fun finishComposition(): Boolean {
        if (!isCurrent()) return false
        return try {
            connection.finishComposingText()
        } catch (_: RuntimeException) {
            // The connection may disappear while finishing input. Do not expose editor contents.
            false
        }
    }

    private companion object {
        const val FALLBACK_BEFORE_CHARS = 1024
        /** Enough for the longest emoji sequence next to the cursor. */
        const val CURSOR_CONTEXT_CHARS = 32
    }
}
