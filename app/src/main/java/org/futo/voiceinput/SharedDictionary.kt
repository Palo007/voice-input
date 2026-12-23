package org.futo.voiceinput

import android.content.ContentValues
import android.content.Context
import android.provider.UserDictionary.Words
import android.util.Log
import android.view.inputmethod.InputMethodManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.futo.voiceinput.settings.SHARE_KEYBOARD_DICTIONARY
import org.futo.voiceinput.settings.getSetting

/**
 * Android's personal dictionary, the list FUTO Keyboard also reads and edits. It is the only copy of
 * these words: they are read when needed and never stored in this app's settings.
 * Android gives access only while this app is an enabled keyboard; otherwise it acts as an empty list.
 */
internal object SharedDictionary {
    /** FUTO Keyboard ignores longer words. */
    const val MAX_WORD_LENGTH = 48
    private const val DEFAULT_FREQUENCY = 250
    private const val AROUND_WORDS = " .,;:!?…\"'“”„‚‘’«»()[]{}<>-–—/\\*_"
    private val SPACES = Regex("[\\s\\u00A0]+")

    /** Goes up with every change made by this app, so that a running dictation reads the words again. */
    val version = MutableStateFlow(0)

    fun isAvailable(context: Context): Boolean =
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .enabledInputMethodList.any { it.packageName == context.packageName }

    fun isValid(word: String): Boolean =
        word.isNotBlank() && word.length <= MAX_WORD_LENGTH && !word.contains("=>") && word.none(Char::isISOControl)

    /** The word or short name in [selected] text, without the punctuation around it; null when there is none. */
    fun wordFrom(selected: String): String? =
        selected.replace(SPACES, " ").trim { it in AROUND_WORDS }.takeIf { isValid(it) && it.any(Char::isLetter) }

    /** All words in all languages, sorted, without repeats. */
    fun words(context: Context): List<String> {
        val cursor = context.contentResolver.query(Words.CONTENT_URI, arrayOf(Words.WORD), null, null, null)
            ?: error("The shared dictionary did not answer")
        return cursor.use {
            buildList { while (it.moveToNext()) it.getString(0)?.takeIf(String::isNotBlank)?.let(::add) }
        }.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    /** Adds the words that are missing, for all languages. Returns how many were added. */
    fun add(context: Context, words: Collection<String>): Int {
        val known = words(context).toSet()
        return words.distinct().filter { it !in known && isValid(it) }.onEach { word ->
            val row = ContentValues().apply {
                put(Words.WORD, word)
                put(Words.FREQUENCY, DEFAULT_FREQUENCY)
                putNull(Words.LOCALE)
            }
            checkNotNull(context.contentResolver.insert(Words.CONTENT_URI, row)) { "The shared dictionary refused a word" }
        }.size.also { if (it > 0) version.update(Int::inc) }
    }

    /** Removes the word in every language. Returns false when nothing was removed. */
    fun delete(context: Context, word: String): Boolean =
        context.contentResolver.delete(Words.CONTENT_URI, "${Words.WORD}=?", arrayOf(word)).also { if (it > 0) version.update(Int::inc) } > 0

    /** The words for correcting dictation. Dictation must go on without them, so a failure gives none. */
    suspend fun forDictation(context: Context): SharedWords = try {
        if (!context.getSetting(SHARE_KEYBOARD_DICTIONARY)) SharedWords.NONE
        else withContext(Dispatchers.IO) { SharedWords(words(context)) }
    } catch (cancelled: CancellationException) { throw cancelled
    } catch (error: Exception) {
        Log.w("SharedDictionary", "Could not read the shared dictionary (${error.javaClass.simpleName})")
        SharedWords.NONE
    }
}
