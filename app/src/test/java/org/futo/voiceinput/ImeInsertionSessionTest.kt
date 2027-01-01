package org.futo.voiceinput

import android.text.InputType
import org.futo.voiceinput.commands.FieldProfile
import org.futo.voiceinput.commands.LastDictationMemory
import org.futo.voiceinput.commands.VoiceCommandOptions
import org.junit.Assert.*
import org.junit.Test

class ImeInsertionSessionTest {
    private open class Editor(var text: String = "", var start: Int = text.length, var end: Int = start) : InsertionEditor {
        var composingStart = -1
        var composingEnd = -1
        var accepts = true
        var writes = 0
        var available = true
        var extracted = true
        override fun snapshot() = if (available) InsertionSnapshot(text, start, end, if (extracted) 0 else -1) else null
        override fun replace(text: String, composing: Boolean): Boolean {
            writes++
            if (!accepts) return false
            val from = if (composingStart >= 0) composingStart else minOf(start, end)
            val to = if (composingStart >= 0) composingEnd else maxOf(start, end)
            this.text = this.text.replaceRange(from, to, text)
            start = from + text.length
            end = start
            composingStart = if (composing) from else -1
            composingEnd = if (composing) start else -1
            return true
        }
        override fun finishComposition(): Boolean { composingStart = -1; composingEnd = -1; return true }
        override fun composeRange(start: Int, end: Int): Boolean { composingStart = start; composingEnd = end; return true }
        /** What a tap by the user does, without telling the session. */
        fun moveTo(cursor: Int) { start = cursor; end = cursor }
        var rangeReplacements = 0
        override fun replaceRange(start: Int, end: Int, text: String, cursor: Int): Boolean {
            writes++
            if (!accepts) return false
            rangeReplacements++
            this.text = this.text.replaceRange(start, end, text)
            this.start = cursor
            this.end = cursor
            return true
        }
        var cursorMoves = 0
        override fun moveCursor(forward: Boolean): Boolean {
            cursorMoves++
            val cursor = if (forward) maxOf(start, end) + 1 else minOf(start, end) - 1
            start = cursor.coerceIn(0, text.length)
            end = start
            return true
        }
        override fun edit(deleteBefore: Int, insert: String): Boolean {
            writes++
            if (!accepts) return false
            val from = minOf(start, end) - deleteBefore
            text = text.replaceRange(from, maxOf(start, end), insert)
            start = from + insert.length
            end = start
            return true
        }
    }

    @Test fun repeatedPartialsReplaceSelectionAndFinalCommitsOnce() {
        val editor = Editor("hello old world", 6, 9)
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("new"))
        assertTrue(session.partial("new"))
        assertEquals(1, editor.writes)
        assertTrue(session.finish("better", "en"))
        assertFalse(session.finish("better", "en"))
        assertEquals("hello better world", editor.text)
        assertEquals(2, editor.writes)
    }

    @Test fun rejectedOperationsCanBeRetriedAndIdenticalLaterUtterancesAreDelivered() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        editor.accepts = false
        assertFalse(session.partial("hello"))
        editor.accepts = true
        assertTrue(session.partial("hello"))
        editor.accepts = false
        assertFalse(session.finish("hello", "en"))
        editor.accepts = true
        assertTrue(session.finish("hello", "en"))
        editor.text = ""
        editor.start = 0
        editor.end = 0
        assertTrue(ImeInsertionSession(editor).finish("hello", "en"))
        assertEquals("hello", editor.text)
    }

    @Test fun lostCompositionWithUnchangedTextAddsOnlyTheRest() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("hello"))
        editor.finishComposition()
        session.selectionChanged(5, 5, -1, -1)
        assertFalse(session.partial("hello world"))
        assertEquals("hello", editor.text)
        assertTrue(session.finish("hello world", "en"))
        assertEquals("hello world", editor.text)
        assertFalse(session.finish("hello world", "en"))
        assertEquals("hello world", editor.text)
    }

    @Test fun spacingUsesCurrentContextAroundTheWholeReplacement() {
        val editor = Editor("helloworld", 5)
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("new"))
        assertEquals("hello new world", editor.text)
        assertTrue(session.finish("better", "en"))
        assertEquals("hello better world", editor.text)
    }

    @Test fun punctuationWhitespaceAndUnspacedScriptsDoNotGainIndiscriminateSpaces() {
        val cases = listOf(
            Triple("hello|, world", "friend", "hello friend, world"),
            Triple("hello | world", "friend", "hello friend world"),
            Triple("hello|", ",", "hello,"),
            Triple("(|)", "word", "(word)"),
            Triple("hello.|Next", "Yes.", "hello. Yes. Next"),
            Triple("你|吗", "好", "你好吗"),
            Triple("ก|ข", "ค", "กคข"),
            Triple("hello|world", "", "helloworld")
        )
        for ((context, result, expected) in cases) {
            val cursor = context.indexOf('|')
            val editor = Editor(context.replace("|", ""), cursor)
            assertTrue(ImeInsertionSession(editor).finish(result, null))
            assertEquals(context, expected, editor.text)
        }
        val editor = Editor("abcxyz", 3)
        assertTrue(ImeInsertionSession(editor).finish("def", "ja"))
        assertEquals("abcdefxyz", editor.text)
    }

    @Test fun afterCursorMovementAndUserEditsTheRestGoesInAtTheCursorWithoutWaitingForNotifications() {
        for (moveCursor in listOf(true, false)) {
            val editor = Editor()
            val session = ImeInsertionSession(editor)
            assertTrue(session.partial("hello"))
            if (moveCursor) editor.moveTo(0) else editor.text = "other"
            assertTrue(session.finish("hello world", "en"))
            assertEquals(if (moveCursor) "world hello" else "other world", editor.text)
        }
    }

    @Test fun cancellationRetainsAcceptedPartialWithoutOverwritingSelection() {
        val editor = Editor("old", 0, 3)
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("new"))
        session.cancel()
        assertFalse(session.finish("later", "en"))
        assertEquals("new", editor.text)
        assertEquals(-1, editor.composingStart)
    }

    @Test fun cancellingAfterCursorMovementCannotLeaveACompositionForTheNextUtterance() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("hello"))
        editor.start = 0
        editor.end = 0
        assertFalse(session.finish("discarded", "en"))
        session.cancel()
        assertTrue(ImeInsertionSession(editor).finish("next", "en"))
        assertEquals("next hello", editor.text)
    }

    @Test fun emptyResultsPreserveSelectionsButAnEmptyFinalClearsOurOwnPartial() {
        val editor = Editor("old", 0, 3)
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial(""))
        assertEquals("old", editor.text)
        assertTrue(session.partial("new"))
        assertTrue(session.partial(""))
        assertEquals("new", editor.text)
        assertTrue(session.finish("", "en"))
        assertEquals("", editor.text)
        val untouched = Editor("old", 0, 3)
        assertTrue(ImeInsertionSession(untouched).finish("", "en"))
        assertEquals("old", untouched.text)
    }

    @Test fun missingContextUsesFinalOnlyAndMissingConnectionRejectsDelivery() {
        val editor = Editor("beforeafter", 6).apply { extracted = false }
        val session = ImeInsertionSession(editor)
        assertFalse(session.partial("word"))
        assertTrue(session.finish("word", "en"))
        assertEquals("before word after", editor.text)
        val missing = Editor().apply { available = false }
        assertFalse(ImeInsertionSession(missing).finish("word", "en"))
    }

    @Test fun delayedAcknowledgmentsOfOurEarlierPartialsDoNotCancelTheSession() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("one"))
        assertTrue(session.partial("one two"))
        session.selectionChanged(3, 3, 0, 3)
        session.selectionChanged(7, 7, 0, 7)
        assertTrue(session.finish("one two three", "en"))
        assertEquals("one two three", editor.text)
    }

    @Test fun spacingCanBeDisabledForStructuredFields() {
        val editor = Editor("a@c", 1)
        assertTrue(ImeInsertionSession(editor, automaticSpacing = false).finish("b", "en"))
        assertEquals("ab@c", editor.text)
    }

    @Test fun recreationRetainsTheUtteranceButDismissalAndEditorChangesEndIt() {
        val editor = Editor()
        val key = ImeEditorKey("editor", 1, 1)
        val lifecycle = ImeInputSessionLifecycle { }
        lifecycle.startInput(key, editor, restarting = false)
        assertTrue(lifecycle.startView(editor, editor, automaticSpacing = true))
        val original = checkNotNull(lifecycle.insertion)
        assertTrue(original.partial("hello"))
        lifecycle.finishView(recreating = true)
        lifecycle.startInput(key, editor, restarting = true)
        assertFalse(lifecycle.startView(editor, editor, automaticSpacing = true))
        assertTrue(checkNotNull(lifecycle.insertion).partial("hello"))
        assertEquals(1, editor.writes)
        assertTrue(checkNotNull(lifecycle.insertion).finish("hello world", "en"))
        assertEquals("hello world", editor.text)

        lifecycle.finishView(recreating = false)
        assertFalse(original.finish("stale", "en"))
        assertTrue(lifecycle.startView(editor, editor, automaticSpacing = true))
        val next = checkNotNull(lifecycle.insertion)
        assertTrue(next.partial("again"))
        val other = Editor()
        lifecycle.startInput(key.copy(fieldId = 2), other, restarting = false)
        assertTrue(lifecycle.startView(other, other, automaticSpacing = true))
        assertFalse(next.finish("stale", "en"))
        assertTrue(checkNotNull(lifecycle.insertion).finish("hello", "en"))
        assertEquals("hello", other.text)
        assertEquals("hello world again", editor.text)
    }

    // Dictation editing: live text is committed, then the edit applies before the cursor.

    @Test fun deleteWhileComposingCommitsLiveTextThenDeletesFromIt() {
        val editor = Editor("Note:", 5)
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("hello world."))
        assertEquals("Note: hello world.", editor.text)
        var commits = 0
        assertTrue(session.edit(DictationEdit.DeleteWord) { commits++ })
        assertEquals(1, commits)
        assertEquals(-1, editor.composingStart)
        assertEquals("Note: hello", editor.text)
        assertTrue(session.edit(DictationEdit.DeleteCharacter) { commits++ })
        assertEquals("Note: hell", editor.text)
        // The recognizer now sends only text after the committed part.
        assertTrue(session.partial("again"))
        assertEquals("Note: hell again", editor.text)
        assertTrue(session.finish("again later", "en"))
        assertEquals("Note: hell again later", editor.text)
    }

    @Test fun lateSelectionUpdatesFromEditsAndOldLiveTextKeepOwnership() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("one two"))
        assertTrue(session.edit(DictationEdit.DeleteWord) { })
        assertTrue(session.partial("three"))
        assertEquals("one three", editor.text)
        // Notifications for the first partial, the commit and the delete arrive late, in order.
        session.selectionChanged(7, 7, 0, 7)
        session.selectionChanged(7, 7, -1, -1)
        session.selectionChanged(3, 3, -1, -1)
        session.selectionChanged(9, 9, 3, 9)
        assertTrue(session.finish("three four", "en"))
        assertEquals("one three four", editor.text)
    }

    @Test fun editsOnTheSelectionReplaceItLikeAKeyboard() {
        val editor = Editor("keep this text", 5, 9)
        val session = ImeInsertionSession(editor)
        assertTrue(session.edit(DictationEdit.DeleteWord) { })
        assertEquals("keep  text", editor.text)
        editor.start = 4; editor.end = 5
        assertTrue(session.edit(DictationEdit.Period) { })
        assertEquals("keep. text", editor.text)
    }

    @Test fun editsInAnEmptyFieldChangeNothingAndDictationStillInserts() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.edit(DictationEdit.DeleteCharacter) { })
        assertTrue(session.edit(DictationEdit.DeleteWord) { })
        assertEquals(0, editor.writes)
        assertTrue(session.edit(DictationEdit.Space) { })
        assertEquals(" ", editor.text)
        assertTrue(session.finish("hi", "en"))
        assertEquals(" hi", editor.text)
    }

    @Test fun typedLettersFollowLiveTextAndDictationGoesOnAfterThem() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("the quick brown"))
        var commits = 0
        assertTrue(session.edit(DictationEdit.DeleteCharacter) { commits++ })
        assertTrue(session.edit(DictationEdit.Type("w")) { commits++ })
        assertTrue(session.edit(DictationEdit.Type("n")) { commits++ })
        assertEquals(3, commits)
        assertEquals("the quick browwn", editor.text)
        assertTrue(session.finish("fox", "en"))
        assertEquals("the quick browwn fox", editor.text)
    }

    @Test fun typedLetterReplacesTheSelection() {
        val editor = Editor("cat", 1, 2)
        val session = ImeInsertionSession(editor)
        assertTrue(session.edit(DictationEdit.Type("u")) { })
        assertEquals("cut", editor.text)
    }

    @Test fun cursorMoveCommitsLiveTextAndDictationGoesOnAtTheNewCursor() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("helo"))
        var commits = 0
        assertTrue(session.edit(DictationEdit.MoveCursor(forward = false)) { commits++ })
        assertEquals(1, commits)
        assertEquals(-1, editor.composingStart)
        assertEquals(1, editor.cursorMoves)
        // The editor reports the moved cursor; it is not taken as a user edit that ends dictation.
        session.selectionChanged(3, 3, -1, -1)
        assertTrue(session.edit(DictationEdit.Type("l")) { })
        assertEquals("hello", editor.text)
        assertTrue(session.edit(DictationEdit.MoveCursor(forward = true)) { })
        session.selectionChanged(5, 5, -1, -1)
        assertTrue(session.finish("world", "en"))
        assertEquals("hello world", editor.text)
    }

    @Test fun periodReplacesTheFinalCommaOfLiveText() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("That is all,"))
        assertTrue(session.edit(DictationEdit.Period) { })
        assertEquals("That is all.", editor.text)
        assertTrue(session.finish("Thanks.", "en"))
        assertEquals("That is all. Thanks.", editor.text)
    }

    @Test fun failedCommitLeavesLiveTextComposingAndDoesNotFreeze() {
        val editor = object : Editor() {
            var finishing = true
            override fun finishComposition(): Boolean = finishing && super.finishComposition()
        }
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("hello"))
        editor.finishing = false
        var commits = 0
        assertFalse(session.edit(DictationEdit.DeleteCharacter) { commits++ })
        assertEquals(0, commits)
        assertEquals("hello", editor.text)
        assertTrue(session.partial("hello there"))
        assertEquals("hello there", editor.text)
    }

    @Test fun editAfterALostCompositionAppliesAndNewerTextFollows() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("hello"))
        editor.moveTo(2)
        session.selectionChanged(2, 2, 0, 5)
        editor.moveTo(5)
        assertTrue(session.edit(DictationEdit.DeleteCharacter) { })
        assertEquals("hell", editor.text)
        assertTrue(session.finish("world", "en"))
        assertEquals("hell world", editor.text)
    }

    @Test fun cursorMovedByTheUserAfterAnEditTakesDictationAlong() {
        val editor = Editor("abc")
        val session = ImeInsertionSession(editor, freezeLiveText = { true })
        assertTrue(session.partial("hello"))
        assertTrue(session.edit(DictationEdit.Space) { })
        assertEquals("abc hello ", editor.text)
        session.selectionChanged(9, 9, -1, -1)
        session.selectionChanged(10, 10, -1, -1)
        editor.moveTo(3)
        session.selectionChanged(3, 3, -1, -1)
        assertTrue(session.partial("more"))
        assertEquals("abc more hello ", editor.text)
    }

    @Test fun dictationGoesOnAtTheEndAfterTheUserDeletesAnEarlierWord() {
        val editor = Editor()
        var freezes = 0
        val session = ImeInsertionSession(editor, freezeLiveText = { freezes++; true })
        assertTrue(session.partial("one two three"))
        // The user taps after "two", deletes it, then taps at the end again.
        editor.finishComposition()
        editor.start = 7; editor.end = 7
        session.selectionChanged(7, 7, 0, 13)
        assertEquals(1, freezes)
        editor.text = "one  three"; editor.start = 4; editor.end = 4
        session.selectionChanged(4, 4, -1, -1)
        editor.start = editor.text.length; editor.end = editor.start
        session.selectionChanged(editor.start, editor.end, -1, -1)
        // After the freeze the recognizer sends only newer speech.
        assertTrue(session.partial("four"))
        assertEquals("one  three four", editor.text)
        assertTrue(session.finish("four five", "en"))
        assertEquals("one  three four five", editor.text)
    }

    @Test fun dictationGoesOnInsideTheSentenceAfterACursorMove() {
        val editor = Editor()
        val session = ImeInsertionSession(editor, freezeLiveText = { true })
        assertTrue(session.partial("one three"))
        editor.finishComposition()
        editor.start = 4; editor.end = 4
        session.selectionChanged(4, 4, -1, -1)
        assertTrue(session.partial("two"))
        assertEquals("one two three", editor.text)
        assertTrue(session.finish("two", "en"))
        assertEquals("one two three", editor.text)
    }

    @Test fun cursorMoveWithoutFreezingHoldsLiveTextBackAndInsertsTheRestAtTheEnd() {
        val editor = Editor()
        val session = ImeInsertionSession(editor, freezeLiveText = { false })
        assertTrue(session.partial("one three"))
        editor.moveTo(4)
        session.selectionChanged(4, 4, -1, -1)
        assertFalse(session.partial("one three two"))
        assertEquals("one three", editor.text)
        assertEquals(-1, editor.composingStart)
        assertTrue(session.finish("one three two", "en"))
        assertEquals("one two three", editor.text)
        assertFalse(session.finish("one three two", "en"))
        assertEquals("one two three", editor.text)
    }

    @Test fun afterACursorMoveAChangedStartOfTheResultIsRefused() {
        for (result in listOf("won three two", "one threes", "one")) {
            val editor = Editor()
            val session = ImeInsertionSession(editor)
            assertTrue(session.partial("one three"))
            editor.moveTo(4)
            assertFalse(session.finish(result, "en"))
            assertFalse(session.finish("one three two", "en"))
            assertEquals("one three", editor.text)
        }
    }

    @Test fun afterACursorMoveAFullStopHiddenInLiveTextIsNoReasonToRefuse() {
        for ((result, expected) in listOf("Hello world." to "Hello world", "Hello world. Next" to "Next Hello world")) {
            val editor = Editor()
            val session = ImeInsertionSession(editor)
            assertTrue(session.partial("Hello world"))
            editor.moveTo(0)
            assertTrue(session.finish(result, "en"))
            assertEquals(expected, editor.text)
        }
    }

    @Test fun afterACursorMoveOtherPunctuationInTheResultIsNoReasonToRefuse() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("One. Three"))
        editor.moveTo(0)
        assertTrue(session.finish("One, three, two", "en"))
        assertEquals("two One. Three", editor.text)
    }

    @Test fun afterACursorMoveAResultWithoutNewTextChangesNothing() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("one three"))
        editor.moveTo(4)
        assertTrue(session.finish("one three", "en"))
        assertEquals("one three", editor.text)
    }

    @Test fun aFailedWriteOfTheRestIsNotRetriedWithTheWholeText() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("one three"))
        editor.moveTo(4)
        editor.accepts = false
        assertFalse(session.finish("one three two", "en"))
        editor.accepts = true
        assertFalse(session.finish("one three two", "en"))
        assertEquals("one three", editor.text)
    }

    @Test fun oneReadWithoutOffsetsDoesNotLoseTheRest() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("hello"))
        editor.extracted = false
        assertTrue(session.finish("hello world", "en"))
        assertEquals("hello world", editor.text)
    }

    @Test fun halfANumberIsNotInsertedAfterACursorMove() {
        val field = FieldProfile.from(InputType.TYPE_CLASS_NUMBER, 0)
        val options = VoiceCommandOptions(enabled = false, destructive = false)
        val editor = Editor()
        val session = ImeInsertionSession(editor, automaticSpacing = false, formatting = InsertionFormatting(
            field, { options }, LastDictationMemory(), ImeEditorKey("app", 1, 1)))
        assertTrue(session.partial("12", "en"))
        editor.moveTo(0)
        assertFalse(session.finish("12 34", "en"))
        assertEquals("12", editor.text)
    }

    @Test fun holdsTextOnlyAfterLiveTextReachedTheField() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertFalse(session.holdsText)
        editor.accepts = false
        assertFalse(session.partial("hello"))
        assertTrue(session.edit(DictationEdit.MoveCursor(forward = true)) { })
        assertFalse(session.holdsText)
        editor.accepts = true
        assertTrue(session.partial("hello"))
        assertTrue(session.holdsText)
        assertTrue(session.edit(DictationEdit.MoveCursor(forward = false)) { })
        assertTrue(session.holdsText)
    }

    @Test fun livePartialsMayChangeTheirLastPart() {
        val editor = Editor("Note:  end", 6)
        val session = ImeInsertionSession(editor)
        for (text in listOf("one two tree", "one two", "one two three four", "one too")) {
            assertTrue(session.partial(text))
            assertEquals("Note: $text end", editor.text)
        }
        assertTrue(session.finish("one two three", "en"))
        assertEquals("Note: one two three end", editor.text)
    }

    @Test fun livePartialsAfterAnEditReplaceOnlyTheirOwnText() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("one two"))
        assertTrue(session.edit(DictationEdit.Period) { })
        for (text in listOf("Tree for", "Three", "Three four five")) {
            assertTrue(session.partial(text))
            assertEquals("one two. $text", editor.text)
        }
        assertTrue(session.finish("Three four", "en"))
        assertEquals("one two. Three four", editor.text)
    }

    @Test fun oddOrLateSelectionReportsAreCheckedAgainstTheField() {
        val editor = Editor("ab")
        val session = ImeInsertionSession(editor, automaticSpacing = false)
        assertTrue(session.partial("one"))
        // Wrong composing ranges and a stale cursor, while the field still holds the live text.
        session.selectionChanged(5, 5, 0, 5)
        session.selectionChanged(2, 2, -1, -1)
        editor.extracted = false
        session.selectionChanged(4, 4, -1, -1)
        editor.extracted = true
        assertTrue(session.partial("one two"))
        assertEquals("abone two", editor.text)
    }

    @Test fun restartWithANewConnectionKeepsLiveTextThatIsStillInPlace() {
        val old = Editor()
        val key = ImeEditorKey("editor", 1, 1)
        var resets = 0
        val lifecycle = ImeInputSessionLifecycle { resets++ }
        lifecycle.startInput(key, old, restarting = false)
        assertTrue(lifecycle.startView(old, old, automaticSpacing = true))
        val session = checkNotNull(lifecycle.insertion)
        assertTrue(session.partial("hello"))
        val before = resets
        val new = Editor("hello")
        lifecycle.startInput(key, new, restarting = true)
        assertFalse(lifecycle.startView(new, new, automaticSpacing = true))
        assertSame(session, lifecycle.insertion)
        assertEquals(before, resets)
        assertTrue(session.finish("hello world", "en"))
        assertEquals("hello world", new.text)
        assertEquals("hello", old.text)
    }

    @Test fun restartWithANewConnectionEndsTheSessionWhenLiveTextIsNotInPlace() {
        val refusing = object : Editor("hello") {
            override fun composeRange(start: Int, end: Int) = false
        }
        for (new in listOf(Editor(""), Editor("hello", 2), Editor("other"), refusing)) {
            val old = Editor()
            val key = ImeEditorKey("editor", 1, 1)
            val lifecycle = ImeInputSessionLifecycle { }
            lifecycle.startInput(key, old, restarting = false)
            assertTrue(lifecycle.startView(old, old, automaticSpacing = true))
            val session = checkNotNull(lifecycle.insertion)
            assertTrue(session.partial("hello"))
            val text = new.text
            lifecycle.startInput(key, new, restarting = true)
            assertTrue(lifecycle.startView(new, new, automaticSpacing = true))
            assertFalse(session.finish("hello world", "en"))
            assertEquals(text, new.text)
            assertEquals("hello", old.text)
        }
    }

    @Test fun spacesFollowTheCharactersAroundTheInsertion() {
        val cases = listOf(
            "100%|" to "100% word", "5\u20AC|" to "5\u20AC word", "wait\u2026|" to "wait\u2026 word",
            "\uD83D\uDE00|" to "\uD83D\uDE00 word", "\u2764\uFE0F|" to "\u2764\uFE0F word",
            "\uD83D\uDC4D\uD83C\uDFFD|" to "\uD83D\uDC4D\uD83C\uDFFD word",
            "\u201Eahoj\u201C|" to "\u201Eahoj\u201C word", "\u201Eahoj|\u201C" to "\u201Eahoj word\u201C",
            "\u201C|" to "\u201Cword", "he said|\u201Chi\u201D" to "he said word \u201Chi\u201D",
            "a/|" to "a/word", "@|" to "@word"
        )
        for ((context, expected) in cases) {
            val editor = Editor(context.replace("|", ""), context.indexOf('|'))
            assertTrue(ImeInsertionSession(editor).finish("word", "en"))
            assertEquals(expected, editor.text)
        }
        // A currency sign before a number belongs to it.
        val price = Editor("$")
        assertTrue(ImeInsertionSession(price).finish("5", "en"))
        assertEquals("$5", price.text)
    }

    @Test fun periodKeepsTheSpaceBeforeTheNextWord() {
        val editor = Editor()
        val session = ImeInsertionSession(editor, freezeLiveText = { true })
        assertTrue(session.partial("one three"))
        editor.moveTo(4)
        session.selectionChanged(4, 4, -1, -1)
        assertTrue(session.partial("two"))
        assertEquals("one two three", editor.text)
        editor.moveTo(8)
        assertTrue(session.edit(DictationEdit.Period) { })
        assertEquals("one two. three", editor.text)
        for ((context, expected) in listOf("3|5" to "3.5", "example|com" to "example.com")) {
            val plain = Editor(context.replace("|", ""), context.indexOf('|'))
            assertTrue(ImeInsertionSession(plain).edit(DictationEdit.Period) { })
            assertEquals(expected, plain.text)
        }
    }

    @Test fun lowercaseChangesASlovakWordI() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("on prišiel. I", "sk"))
        assertTrue(session.edit(DictationEdit.Lowercase) { })
        assertEquals("on prišiel. i", editor.text)
    }

    @Test fun editsReplaceASelectionWithoutOffsets() {
        val editor = Editor("keep this text", 5, 9).apply { extracted = false }
        assertTrue(ImeInsertionSession(editor).edit(DictationEdit.DeleteWord) { })
        assertEquals("keep  text", editor.text)
    }

    @Test fun editAfterACursorMoveKeepsDictating() {
        val editor = Editor("abc")
        val session = ImeInsertionSession(editor, freezeLiveText = { true })
        assertTrue(session.partial("hello"))
        assertTrue(session.edit(DictationEdit.Space) { })
        editor.start = 3; editor.end = 3
        session.selectionChanged(3, 3, -1, -1)
        assertTrue(session.edit(DictationEdit.DeleteCharacter) { })
        assertEquals("ab hello ", editor.text)
        editor.start = editor.text.length; editor.end = editor.start
        session.selectionChanged(editor.start, editor.end, -1, -1)
        assertTrue(session.finish("more", "en"))
        assertEquals("ab hello more", editor.text)
    }

    @Test fun deleteWordReadsAWindowThatStartsInsideAnEmoji() {
        val plan = DictationEditing.plan("\uDE00" + "x".repeat(10), DictationEdit.DeleteWord)
        assertEquals(10, plan.deleteBefore)
    }

    @Test fun lowercaseChangesOnlyTheLetterAndKeepsTheCursor() {
        val editor = Editor("Note: I went home. And then")
        val session = ImeInsertionSession(editor)
        assertTrue(session.edit(DictationEdit.Lowercase) { })
        assertEquals("Note: I went home. and then", editor.text)
        assertEquals(editor.text.length, editor.start)
        assertEquals(1, editor.rangeReplacements)
        // The next tap goes further back and skips "I".
        session.selectionChanged(19, 20, -1, -1)
        session.selectionChanged(20, 20, -1, -1)
        session.selectionChanged(27, 27, -1, -1)
        assertTrue(session.edit(DictationEdit.Lowercase) { })
        assertEquals("note: I went home. and then", editor.text)
        assertTrue(session.edit(DictationEdit.Lowercase) { })
        assertEquals("note: I went home. and then", editor.text)
        assertTrue(session.finish("Done", "en"))
        assertEquals("note: I went home. and then Done", editor.text)
    }

    @Test fun lowercaseWhileComposingCommitsLiveTextFirst() {
        val editor = Editor()
        val session = ImeInsertionSession(editor)
        assertTrue(session.partial("I said. Hello"))
        var commits = 0
        assertTrue(session.edit(DictationEdit.Lowercase) { commits++ })
        assertEquals(1, commits)
        assertEquals("I said. hello", editor.text)
        assertTrue(session.partial("there"))
        assertEquals("I said. hello there", editor.text)
    }

    @Test fun lowercaseWithoutOffsetsRewritesFromTheLetter() {
        val editor = Editor("one Two three")
        editor.extracted = false
        assertTrue(ImeInsertionSession(editor).edit(DictationEdit.Lowercase) { })
        assertEquals("one two three", editor.text)
        assertEquals(0, editor.rangeReplacements)
    }

    @Test fun lowercaseLeavesASelectionAndCapitalFreeTextAlone() {
        val editor = Editor("Keep This", 5, 9)
        assertTrue(ImeInsertionSession(editor).edit(DictationEdit.Lowercase) { })
        assertEquals("Keep This", editor.text)
        val plain = Editor("all small USA I")
        assertTrue(ImeInsertionSession(plain).edit(DictationEdit.Lowercase) { })
        assertEquals("all small USA I", plain.text)
        assertEquals(0, plain.writes)
    }

    @Test fun lateRangeAckFromLowercaseKeepsOwnershipOfNewLiveText() {
        val editor = Editor("one Two")
        val session = ImeInsertionSession(editor)
        assertTrue(session.edit(DictationEdit.Lowercase) { })
        assertTrue(session.partial("three"))
        assertEquals("one two three", editor.text)
        session.selectionChanged(4, 5, -1, -1)
        session.selectionChanged(7, 7, -1, -1)
        session.selectionChanged(13, 13, 7, 13)
        assertTrue(session.finish("three four", "en"))
        assertEquals("one two three four", editor.text)
    }

    @Test fun dictationFollowsACursorMoveAfterANoOpEdit() {
        val editor = Editor("all small")
        val session = ImeInsertionSession(editor, freezeLiveText = { true })
        assertTrue(session.partial("words"))
        assertTrue(session.edit(DictationEdit.Lowercase) { })
        assertEquals("all small words", editor.text)
        editor.moveTo(3)
        session.selectionChanged(3, 3, -1, -1)
        assertTrue(session.partial("more"))
        assertEquals("all more small words", editor.text)
    }

    @Test fun lowercaseWithoutOffsetsOnlyRewritesNearbyText() {
        val editor = Editor("Far " + "x".repeat(300))
        editor.extracted = false
        assertTrue(ImeInsertionSession(editor).edit(DictationEdit.Lowercase) { })
        assertTrue(editor.text.startsWith("Far "))
    }

    @Test fun aSuggestionReplacesTheLastWordAndDictationGoesOn() {
        for (offsets in listOf(true, false)) {
            val editor = Editor("I met Sorbinek. ").apply { extracted = offsets }
            val session = ImeInsertionSession(editor)
            var frozen = 0
            assertTrue(session.edit(DictationEdit.ReplaceWord("Sorbinek", "Zorbinek")) { frozen++ })
            assertEquals("I met Zorbinek. ", editor.text)
            assertEquals(editor.text.length, editor.start)
            assertEquals(1, frozen)
            assertTrue(session.finish("Today", "en"))
            assertEquals("I met Zorbinek. Today", editor.text)
        }
    }

    @Test fun aLateSuggestionTapChangesNothing() {
        val editor = Editor("I met Sorbinek today")
        val session = ImeInsertionSession(editor)
        assertTrue(session.edit(DictationEdit.ReplaceWord("Sorbinek", "Zorbinek")) {})
        assertTrue(session.edit(DictationEdit.ReplaceWord("day", "Day")) {})
        assertEquals("I met Sorbinek today", editor.text)
    }

    @Test fun aSuggestionReplacesASelectedWord() {
        val editor = Editor("I met Sorbinek today", 6, 14)
        val session = ImeInsertionSession(editor)
        assertTrue(session.edit(DictationEdit.ReplaceWord("Sorbinek", "Zorbineks")) {})
        assertEquals("I met Zorbineks today", editor.text)
        assertEquals(15, editor.start)
        assertEquals(15, editor.end)
    }

    @Test fun aSuggestionReplacesTheWordAroundTheCursor() {
        val editor = Editor("I met Sorbinek today", 10)
        val session = ImeInsertionSession(editor)
        assertTrue(session.edit(DictationEdit.ReplaceWord("Sorb", "Zorbinek", after = "inek")) {})
        assertEquals("I met Zorbinek today", editor.text)
        assertEquals(14, editor.start)
        assertEquals(1, editor.rangeReplacements)
    }

    @Test fun aWordAroundTheCursorIsLeftAloneWhenItChangedOrHasNoOffsets() {
        for (offsets in listOf(true, false)) {
            val editor = Editor("I met Sorbinek today", 10).apply { extracted = offsets }
            val session = ImeInsertionSession(editor)
            val after = if (offsets) "ina" else "inek"
            assertTrue(session.edit(DictationEdit.ReplaceWord("Sorb", "Zorbinek", after)) {})
            assertEquals("I met Sorbinek today", editor.text)
        }
    }

    // Stop when the field is sent or left: the app empties it, or restarts input elsewhere.

    private class Sent(var on: Boolean = true) {
        var stops = 0
        var session: ImeInsertionSession? = null
        val field = SentField({ on }) { stops++; session?.cancel(); true }
        fun session(editor: InsertionEditor) =
            ImeInsertionSession(editor, freezeLiveText = { true }, sentField = field).also { session = it }
    }

    private fun Editor.clear(rest: String = "") {
        text = rest
        moveTo(rest.length)
        composingStart = -1
        composingEnd = -1
    }

    @Test fun anEmptiedFieldStopsDictationAlsoWithAnInvisibleRest() {
        for (rest in listOf("", "\n", "\u200B")) {
            val editor = Editor()
            val sent = Sent()
            val session = sent.session(editor)
            assertTrue(session.partial("hello"))
            editor.clear(rest)
            session.selectionChanged(rest.length, rest.length, -1, -1)
            assertEquals(1, sent.stops)
            assertFalse(session.partial("hello again"))
            assertEquals(rest, editor.text)
        }
    }

    @Test fun liveTextNoticesAnEmptiedFieldBeforeItsReport() {
        val editor = Editor()
        val sent = Sent()
        val session = sent.session(editor)
        assertTrue(session.partial("hello"))
        editor.clear()
        assertFalse(session.partial("hello again"))
        assertEquals(1, sent.stops)
        assertEquals("", editor.text)
    }

    @Test fun sendingADraftStopsDictationBeforeAnyLiveText() {
        val editor = Editor("draft")
        val sent = Sent()
        val session = sent.session(editor)
        editor.clear()
        session.selectionChanged(0, 0, -1, -1)
        assertEquals(1, sent.stops)
    }

    @Test fun anEmptyFieldAtTheStartIsNotSent() {
        val editor = Editor()
        val sent = Sent()
        val session = sent.session(editor)
        session.selectionChanged(0, 0, -1, -1)
        assertTrue(session.partial("hello"))
        // A late report of the empty field.
        session.selectionChanged(0, 0, -1, -1)
        assertEquals(0, sent.stops)
        assertTrue(session.isComposing)
    }

    @Test fun aTapOnAWordKeepsDictating() {
        val editor = Editor()
        val sent = Sent()
        val session = sent.session(editor)
        assertTrue(session.partial("one two"))
        editor.moveTo(0)
        session.selectionChanged(0, 0, 0, 7)
        assertFalse(session.isComposing)
        assertTrue(session.partial("zero"))
        assertEquals("zero one two", editor.text)
        assertEquals(0, sent.stops)
    }

    @Test fun ourOwnDeletingToEmptyIsNotSentButALaterSendIs() {
        val editor = Editor()
        val sent = Sent()
        val session = sent.session(editor)
        assertTrue(session.partial("hello"))
        assertTrue(session.edit(DictationEdit.DeleteWord) { })
        assertEquals("", editor.text)
        session.selectionChanged(0, 0, -1, -1)
        assertTrue(session.partial("again"))
        assertEquals(0, sent.stops)
        editor.clear()
        session.selectionChanged(0, 0, -1, -1)
        assertEquals(1, sent.stops)
    }

    @Test fun aFailedReadIsNotAnEmptiedField() {
        val editor = Editor()
        val sent = Sent()
        val session = sent.session(editor)
        assertTrue(session.partial("hello"))
        editor.clear()
        editor.extracted = false
        session.selectionChanged(0, 0, -1, -1)
        editor.available = false
        session.selectionChanged(0, 0, -1, -1)
        assertEquals(0, sent.stops)
    }

    @Test fun theFinalResultDoesNotStartTheNextMessage() {
        val editor = Editor()
        val session = Sent().session(editor)
        assertTrue(session.partial("hello"))
        editor.clear()
        assertTrue(session.finish("hello world", "en"))
        assertEquals("", editor.text)
    }

    @Test fun withTheSettingOffAnEmptiedFieldChangesNothing() {
        val editor = Editor()
        val sent = Sent(on = false)
        val session = sent.session(editor)
        assertTrue(session.partial("hello"))
        editor.clear()
        session.selectionChanged(0, 0, -1, -1)
        assertFalse(session.isElsewhere(Editor(), otherKey = true, settled = true))
        assertTrue(session.partial("again"))
        assertEquals("again", editor.text)
        assertEquals(0, sent.stops)
    }

    @Test fun aBlankFieldIsNotSentByTheFirstLiveText() {
        for (rest in listOf("\n", "\u200B", " ")) {
            val editor = Editor(rest)
            val sent = Sent()
            val session = sent.session(editor)
            session.selectionChanged(1, 1, -1, -1)
            assertTrue(session.partial("hello"))
            assertEquals(0, sent.stops)
        }
    }

    @Test fun liveTextThatIsOnlyALineBreakIsNotSent() {
        val editor = Editor()
        val sent = Sent()
        val session = sent.session(editor)
        assertTrue(session.partial("\n") || editor.text.isEmpty())
        session.selectionChanged(editor.start, editor.end, 0, editor.text.length)
        assertTrue(session.partial("hello"))
        assertEquals(0, sent.stops)
    }

    private fun ImeInsertionSession.elsewhere(text: String, otherKey: Boolean = false, settled: Boolean = true) =
        isElsewhere(Editor(text), otherKey, settled)

    @Test fun restartedInputWithOurTextChangedByTheAppIsTheSameField() {
        val session = Sent().session(Editor())
        assertTrue(session.partial("one two three"))
        for (same in listOf("one two three", "one  three", "one 2 three", "One two three", "one two three @Anna")) {
            assertFalse(same, session.elsewhere(same))
            assertFalse(same, session.elsewhere(same, otherKey = true))
        }
        for (other in listOf("", "\n", "Dear Sir or Madam")) assertTrue(other, session.elsewhere(other))
        assertFalse(session.isElsewhere(Editor("x").apply { available = false }, otherKey = false, settled = true))
        assertFalse(session.isElsewhere(Editor("x").apply { extracted = false }, otherKey = false, settled = true))
    }

    @Test fun beforeAnyLiveTextAnotherFieldIsKnownByItsKindOrText() {
        val session = Sent().session(Editor())
        assertFalse(session.elsewhere(""))
        assertTrue(session.elsewhere("", otherKey = true))
        assertTrue(session.elsewhere("other field"))
        // Right after focus an app may still fill in a draft or change the kind of field.
        assertFalse(session.elsewhere("", otherKey = true, settled = false))
        assertFalse(session.elsewhere("draft", settled = false))
    }

    @Test fun afterOurOwnDeletingToEmptyARestartIsNotASend() {
        val session = Sent().session(Editor())
        assertTrue(session.partial("hello"))
        assertTrue(session.edit(DictationEdit.DeleteWord) { })
        assertFalse(session.elsewhere(""))
    }

    @Test fun anAppThatRestartsInputOnATapKeepsDictating() {
        for (moved in listOf(false, true)) {
            val old = Editor()
            val key = ImeEditorKey("editor", 1, 1)
            val lifecycle = ImeInputSessionLifecycle(freezeLiveText = { true }) { }
            lifecycle.startInput(key, old, restarting = false)
            assertTrue(lifecycle.startView(old, old, automaticSpacing = true))
            val session = checkNotNull(lifecycle.insertion)
            assertTrue(session.partial("one two"))
            if (moved) {
                old.moveTo(3)
                session.selectionChanged(3, 3, 0, 7)
            }
            val new = Editor("one two", 3)
            lifecycle.startInput(key, new, restarting = true)
            assertFalse(lifecycle.startView(new, new, automaticSpacing = true))
            assertSame(session, lifecycle.insertion)
            assertTrue(session.finish("and", "en"))
            assertEquals("one and two", new.text)
            assertEquals("one two", old.text)
        }
    }
}
