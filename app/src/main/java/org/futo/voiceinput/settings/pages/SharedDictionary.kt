package org.futo.voiceinput.settings.pages

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.futo.voiceinput.R
import org.futo.voiceinput.SharedDictionary
import org.futo.voiceinput.settings.PERSONAL_DICTIONARY
import org.futo.voiceinput.settings.SHARE_KEYBOARD_DICTIONARY
import org.futo.voiceinput.settings.SettingToggleDataStoreItem
import org.futo.voiceinput.settings.getSetting
import org.futo.voiceinput.settings.useDataStore

private const val SHOWN_WORDS = 50
private val OWN_ENTRY_SEPARATOR = Regex("[,\\r\\n]+")

/** The words shared with FUTO Keyboard: find, add and delete. */
@Composable
fun SharedDictionarySection() {
    val item = useDataStore(SHARE_KEYBOARD_DICTIONARY)
    SettingToggleDataStoreItem(
        title = stringResource(R.string.shared_dictionary_title),
        dataStoreItem = item,
        subtitle = stringResource(R.string.shared_dictionary_subtitle)
    )
    if (item.value) SharedDictionaryWords()
}

@Composable
private fun SharedDictionaryWords() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var available by remember { mutableStateOf<Boolean?>(null) }
    var words by remember { mutableStateOf<List<String>?>(null) }
    var typed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf<Int?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }

    /** Runs [change] and shows the list as it is afterwards. */
    suspend fun update(change: suspend () -> Unit = {}) {
        busy = true
        try {
            failed = false
            withContext(Dispatchers.IO) {
                val allowed = SharedDictionary.isAvailable(context)
                if (allowed) change()
                val current = if (allowed) SharedDictionary.words(context) else null
                withContext(Dispatchers.Main) { available = allowed; words = current }
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { failed = true
        } finally { busy = false }
    }

    // Words may have changed in FUTO Keyboard, and the keyboard may have been enabled, while away.
    LaunchedEffect(lifecycleOwner) { lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) { update() } }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (failed) Text(stringResource(R.string.shared_dictionary_failed), color = MaterialTheme.colorScheme.error)
        if (available == false) {
            Text(stringResource(R.string.shared_dictionary_enable_keyboard))
            Button(onClick = { context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }) {
                Text(stringResource(R.string.shared_dictionary_open_keyboards))
            }
        }
        val list = words ?: return@Column
        val word = typed.trim()
        OutlinedTextField(value = typed, onValueChange = { typed = it; copied = null }, singleLine = true,
            label = { Text(stringResource(R.string.shared_dictionary_field)) }, modifier = Modifier.fillMaxWidth())
        Button(enabled = !busy && SharedDictionary.isValid(word) && word !in list, onClick = {
            scope.launch {
                update { SharedDictionary.add(context, listOf(word)) }
                if (!failed) typed = ""
            }
        }) { Text(stringResource(R.string.shared_dictionary_add)) }
        OutlinedButton(enabled = !busy, onClick = {
            scope.launch {
                update {
                    copied = SharedDictionary.add(context, context.getSetting(PERSONAL_DICTIONARY)
                        .split(OWN_ENTRY_SEPARATOR).map(String::trim))
                }
            }
        }) { Text(stringResource(R.string.shared_dictionary_copy_own)) }
        copied?.let { Text(pluralStringResource(R.plurals.shared_dictionary_copied, it, it)) }

        val matches = if (word.isEmpty()) list else list.filter { it.contains(word, ignoreCase = true) }
        Text(pluralStringResource(R.plurals.shared_dictionary_count, list.size, list.size),
            style = MaterialTheme.typography.titleSmall)
        matches.take(SHOWN_WORDS).forEach { entry ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(entry, Modifier.weight(1f))
                IconButton(onClick = { deleting = entry }, enabled = !busy) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.shared_dictionary_delete, entry))
                }
            }
        }
        if (matches.size > SHOWN_WORDS) {
            Text(stringResource(R.string.shared_dictionary_more, SHOWN_WORDS), style = MaterialTheme.typography.bodySmall)
        }
    }

    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.shared_dictionary_delete, entry)) },
            text = { Text(stringResource(R.string.shared_dictionary_delete_message)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch { update { SharedDictionary.delete(context, entry) } }
                }) { Text(stringResource(R.string.shared_dictionary_delete_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(android.R.string.cancel)) }
            }
        )
    }
}
