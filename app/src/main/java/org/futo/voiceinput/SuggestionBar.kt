package org.futo.voiceinput

import android.os.SystemClock
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * [bar] is null while there is no word before the cursor; the bar then stays, empty.
 * [justSaved]: the word was saved from this bar, so another tap takes it back.
 */
internal class SuggestionBarState(val bar: WordBar?, val justSaved: Boolean)

/** A tap this soon after the words changed was meant for what was there before. */
private const val SETTLE_MS = 300L

/**
 * The last word in the middle, saved to the shared dictionary by a tap, with replacements beside it.
 * As high as the waveform and its message, which it replaces, so the buttons below do not move.
 * [warning] takes the place of the hint.
 */
@Composable
internal fun SuggestionBar(state: SuggestionBarState, warning: String?,
    onSuggestion: (WordSuggestion) -> Unit, onWord: (String) -> Unit) {
    val bar = state.bar
    val changedAt = remember(bar?.word, bar?.suggestions?.map { it.from to it.to }) { SystemClock.uptimeMillis() }
    fun whenSettled(action: () -> Unit) { if (SystemClock.uptimeMillis() - changedAt >= SETTLE_MS) action() }
    val replace = { suggestion: WordSuggestion -> whenSettled { onSuggestion(suggestion) } }
    // A tap between the words, or where they just were, must not stop dictation.
    Column(Modifier.fillMaxWidth().testTag("suggestion-bar").pointerInput(Unit) { detectTapGestures { } }) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (bar == null) return@Row
            Replacement(bar.suggestions.getOrNull(0), replace, Modifier.weight(1f))
            val description = stringResource(when {
                state.justSaved -> R.string.suggestion_undo_description
                bar.known -> R.string.suggestion_known_description
                else -> R.string.suggestion_save_description
            }, bar.word)
            DictationKey("word", description, repeats = false, onPress = { whenSettled { onWord(bar.word) } },
                modifier = Modifier.weight(1f), highlighted = true) {
                EditLabel(if (bar.known) "✓ ${bar.word}" else "+ ${bar.word}")
            }
            Replacement(bar.suggestions.getOrNull(1), replace, Modifier.weight(1f))
        }
        Text(
            warning ?: if (bar == null) "" else stringResource(when {
                state.justSaved && bar.sentenceCapital -> R.string.suggestion_saved_capital
                state.justSaved -> R.string.suggestion_saved
                bar.known -> R.string.suggestion_known
                else -> R.string.suggestion_hint
            }),
            modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1,
            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun Replacement(suggestion: WordSuggestion?, onSuggestion: (WordSuggestion) -> Unit, modifier: Modifier) {
    if (suggestion == null) return Spacer(modifier)
    DictationKey("replacement", stringResource(R.string.suggestion_replace_description, suggestion.from, suggestion.to),
        repeats = false, onPress = { onSuggestion(suggestion) }, modifier = modifier) { EditLabel(suggestion.to) }
}
