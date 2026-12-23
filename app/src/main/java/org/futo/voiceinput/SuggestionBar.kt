package org.futo.voiceinput

import android.os.SystemClock
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * [bar] is null while there is no word at the cursor; the bar then stays, empty.
 * [justSaved]: the word was saved from this bar, so another tap takes it back.
 */
internal class SuggestionBarState(val bar: WordBar?, val justSaved: Boolean)

/** A tap this soon after the words changed was meant for what was there before. */
private const val SETTLE_MS = 300L

/**
 * Replacements for the word at the cursor, in a row that scrolls sideways. A word that no list has
 * comes first, to be saved to the shared dictionary by a tap; other words are saved from the menu of
 * selected text, see [AddWordActivity].
 * As high as the waveform and its message, which it replaces, so the buttons below do not move.
 * [warning] takes the place of the hint.
 */
@Composable
internal fun SuggestionBar(state: SuggestionBarState, warning: String?,
    onSuggestion: (WordSuggestion) -> Unit, onWord: (String) -> Unit) {
    val bar = state.bar
    val saving = bar != null && (state.justSaved || (!bar.known && !bar.familiar))
    val changedAt = remember(bar?.word, saving, state.justSaved, bar?.suggestions?.map { it.from to it.to }) { SystemClock.uptimeMillis() }
    fun whenSettled(action: () -> Unit) { if (SystemClock.uptimeMillis() - changedAt >= SETTLE_MS) action() }
    // Another word starts at the beginning of the row again.
    val scroll = remember(bar?.word) { ScrollState(0) }
    // A tap between the words, or where they just were, must not stop dictation.
    Column(Modifier.fillMaxWidth().testTag("suggestion-bar").pointerInput(Unit) { detectTapGestures { } }) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).horizontalScroll(scroll).testTag("suggestion-row"),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (bar == null) return@Row
            if (saving) key(bar.word) {
                Chip(if (state.justSaved) "✓ ${bar.word}" else "+ ${bar.word}",
                    stringResource(if (state.justSaved) R.string.suggestion_undo_description
                        else R.string.suggestion_save_description, bar.word),
                    highlighted = true) { whenSettled { onWord(bar.word) } }
            }
            // The key ends a touch on a word that is replaced by another one under the finger.
            for (suggestion in bar.suggestions) key(suggestion.from, suggestion.after, suggestion.to) {
                Chip(suggestion.to, stringResource(R.string.suggestion_replace_description,
                    suggestion.from + suggestion.after, suggestion.to)) { whenSettled { onSuggestion(suggestion) } }
            }
        }
        Text(
            warning ?: when {
                bar == null -> ""
                state.justSaved -> stringResource(
                    if (bar.sentenceCapital) R.string.suggestion_saved_capital else R.string.suggestion_saved)
                saving -> stringResource(R.string.suggestion_hint)
                bar.suggestions.isEmpty() -> ""
                else -> stringResource(R.string.suggestion_replace_hint, bar.word)
            },
            modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1,
            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface
        )
    }
}

/** Acts when the finger is lifted, unlike [DictationKey], so that the row can be scrolled by its words. */
@Composable
private fun Chip(text: String, description: String, highlighted: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.semantics { role = Role.Button; contentDescription = description },
        shape = RoundedCornerShape(24.dp),
        color = if (highlighted) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (highlighted) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Box(Modifier.heightIn(min = 48.dp).widthIn(min = 56.dp, max = 240.dp).padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center) { EditLabel(text) }
    }
}
