package org.futo.voiceinput.settings.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import org.futo.voiceinput.R
import org.futo.voiceinput.commands.VoiceCommand
import org.futo.voiceinput.commands.VoiceCommandMappings
import org.futo.voiceinput.commands.VoiceCommandPhrases
import org.futo.voiceinput.settings.ScreenTitle
import org.futo.voiceinput.settings.ScrollableList
import org.futo.voiceinput.settings.SettingToggleDataStore
import org.futo.voiceinput.settings.Tip
import org.futo.voiceinput.settings.getSetting
import org.futo.voiceinput.settings.setSetting
import org.futo.voiceinput.settings.VOICE_COMMAND_MAPPINGS
import org.futo.voiceinput.settings.VOICE_COMMANDS_DESTRUCTIVE
import org.futo.voiceinput.settings.VOICE_COMMANDS_ENABLED
import org.futo.voiceinput.settings.useDataStore

@Composable
fun VoiceCommandsScreen(navController: NavHostController = rememberNavController()) {
    val enabled = useDataStore(VOICE_COMMANDS_ENABLED)
    ScrollableList {
        ScreenTitle(stringResource(R.string.voice_commands_title), showBack = true, navController = navController)
        Tip(stringResource(R.string.voice_commands_tip))
        SettingToggleDataStore(
            stringResource(R.string.voice_commands_enable),
            VOICE_COMMANDS_ENABLED,
            subtitle = stringResource(R.string.voice_commands_enable_description)
        )
        SettingToggleDataStore(
            stringResource(R.string.voice_commands_destructive),
            VOICE_COMMANDS_DESTRUCTIVE,
            subtitle = stringResource(R.string.voice_commands_destructive_description),
            disabled = !enabled.value
        )
        Spacer(Modifier.height(16.dp))
        MappingTables(disabled = !enabled.value)
        HelpText(stringResource(R.string.voice_commands_literal_help))
        HelpText(stringResource(R.string.voice_commands_fields_help))
        HelpText(stringResource(R.string.voice_commands_private_help))
        Spacer(Modifier.height(32.dp))
    }
}

/**
 * Per language: each built-in phrase on the left with a field on the right that replaces it,
 * then the user's own "say → type" mappings. Every field saves as it is typed.
 */
@Composable
private fun MappingTables(disabled: Boolean) {
    val context = LocalContext.current
    // Finish requested saves even when the user leaves this settings page.
    val saveScope = LocalLifecycleOwner.current.lifecycleScope
    val saveMutex = remember { Mutex() }
    val overrides = remember { mutableStateMapOf<Pair<String, String>, String>() }
    val snippets = remember { mutableStateMapOf<Pair<String, Int>, Pair<String, String>>() }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val stored = VoiceCommandMappings.parse(context.getSetting(VOICE_COMMAND_MAPPINGS))
        overrides.putAll(stored.overrides)
        snippets.putAll(stored.snippets)
        loaded = true
    }
    fun save() {
        val next = VoiceCommandMappings(overrides.toMap(), snippets.toMap()).serialize()
        saveScope.launch { saveMutex.withLock { context.setSetting(VOICE_COMMAND_MAPPINGS, next) } }
    }
    val enabled = loaded && !disabled

    HelpText(stringResource(R.string.voice_commands_mappings_help))
    VoiceCommandPhrases.all.forEach { language ->
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(stringResource(if (language.tag == "sk") R.string.voice_commands_slovak else R.string.voice_commands_english),
                style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                ColumnHeader(stringResource(R.string.voice_commands_column_builtin), Modifier.weight(1f))
                ColumnHeader(stringResource(R.string.voice_commands_column_yours), Modifier.weight(1.2f))
            }
            VoiceCommand.values().forEach { command ->
                language.phrases[command].orEmpty().forEach { phrase ->
                    val key = language.tag to phrase
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("“$phrase”", style = MaterialTheme.typography.bodyLarge)
                            Text("→ ${stringResource(effect(command))}", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedTextField(
                            value = overrides[key].orEmpty(),
                            onValueChange = { overrides[key] = it.replace('\n', ' '); save() },
                            placeholder = { Hint(stringResource(R.string.voice_commands_unchanged)) },
                            singleLine = true, enabled = enabled,
                            modifier = Modifier.weight(1.2f)
                        )
                    }
                }
            }
            Text(stringResource(R.string.voice_commands_own_title), style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 12.dp))
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                ColumnHeader(stringResource(R.string.voice_commands_column_say), Modifier.weight(1f))
                ColumnHeader(stringResource(R.string.voice_commands_column_types), Modifier.weight(1f))
            }
            repeat(VoiceCommandMappings.SNIPPETS) { slot ->
                val key = language.tag to slot
                val (say, types) = snippets[key] ?: ("" to "")
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = say, onValueChange = { snippets[key] = it.replace('\n', ' ') to types; save() },
                        placeholder = { if (slot == 0) Hint(stringResource(R.string.voice_commands_say_example)) },
                        singleLine = true, enabled = enabled, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = types, onValueChange = { snippets[key] = say to it.replace('\n', ' '); save() },
                        placeholder = { if (slot == 0) Hint(stringResource(R.string.voice_commands_types_example)) },
                        singleLine = true, enabled = enabled, modifier = Modifier.weight(1f))
                }
            }
            Text(stringResource(R.string.voice_commands_literal_word, language.literal),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** Placeholder text that reads as a hint, not as a saved value. */
@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
}

@Composable
private fun ColumnHeader(text: String, modifier: Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun HelpText(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun effect(command: VoiceCommand): Int = when (command) {
    VoiceCommand.NewLine -> R.string.voice_command_new_line
    VoiceCommand.NewParagraph -> R.string.voice_command_new_paragraph
    VoiceCommand.Comma -> R.string.voice_command_comma
    VoiceCommand.Period -> R.string.voice_command_period
    VoiceCommand.QuestionMark -> R.string.voice_command_question_mark
    VoiceCommand.ExclamationMark -> R.string.voice_command_exclamation_mark
    VoiceCommand.Colon -> R.string.voice_command_colon
    VoiceCommand.DeleteThat -> R.string.voice_command_delete_that
    VoiceCommand.UndoDictation -> R.string.voice_command_undo_dictation
}
