package org.futo.voiceinput

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Add to dictionary" in the menu of selected text in any app: saves the selection to the
 * [SharedDictionary]. Shows only a message, and closes at once so that a running dictation can go on.
 */
class AddWordActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == Intent.ACTION_PROCESS_TEXT) {
            // Any app can start this, and an extra that cannot be read must not stop the keyboard.
            val selected = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString() }.getOrNull()
            save(applicationContext, selected.orEmpty())
        }
        // A NoDisplay activity must be finished before onCreate returns.
        finish()
    }

    private companion object {
        /** Outlives the activity. */
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        fun save(context: Context, selected: String) {
            scope.launch {
                val word = SharedDictionary.wordFrom(selected)
                val message = when {
                    word == null -> context.getString(R.string.add_word_select)
                    !SharedDictionary.isAvailable(context) -> context.getString(R.string.shared_dictionary_enable_keyboard)
                    else -> try {
                        val added = withContext(Dispatchers.IO) { SharedDictionary.add(context, listOf(word)) } > 0
                        context.getString(if (added) R.string.add_word_added else R.string.add_word_known, word)
                    } catch (error: Exception) {
                        // Never log the word.
                        Log.w("AddWordActivity", "Could not save a word (${error.javaClass.simpleName})")
                        context.getString(R.string.suggestion_failed)
                    }
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
