package org.futo.voiceinput

import android.content.Context
import android.util.Log
import org.futo.voiceinput.recognition.DictationLanguage
import java.lang.ref.SoftReference
import java.text.Normalizer
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min

/** Compares words by their letters only: without accents and capitals, and with letters that sound alike made equal. */
internal object WordKey {
    /** 0 for characters that do not count. */
    private val table = CharArray(0x250) { code ->
        val base = Normalizer.normalize(code.toChar().toString(), Normalizer.Form.NFD)[0].lowercaseChar()
        when {
            !base.isLetterOrDigit() -> '\u0000'
            base == 'y' -> 'i'
            base == 'w' -> 'v'
            base == 'c' -> 'k'
            else -> base
        }
    }

    fun of(char: Char): Char = when {
        char.code < table.size -> table[char.code]
        char.isLetterOrDigit() -> char.lowercaseChar()
        else -> '\u0000'
    }

    fun of(text: String): String = buildString(text.length) {
        for (char in text) of(char).let { if (it != '\u0000') append(it) }
    }
}

/**
 * The common words of one language, the most common first; see tools/word_lists/build.py.
 * Kept in a few arrays, because 150,000 strings would take several times the memory.
 */
internal class WordList(private val text: String) {
    /** [familiar]: the word itself is in the list, in any capitals. [similar]: the best first. */
    class Matches(val familiar: Boolean, val similar: List<String>)

    private val starts: IntArray
    private val keys: CharArray
    private val keyStarts: IntArray
    /** The letters in each key as bits, to skip most words without comparing them. */
    private val letters: IntArray

    init {
        val count = text.count { it == '\n' }
        starts = IntArray(count + 1)
        keyStarts = IntArray(count + 1)
        letters = IntArray(count)
        val buffer = CharArray(text.length)
        var word = 0
        var size = 0
        for (i in text.indices) {
            val char = text[i]
            if (char == '\n') {
                letters[word] = letterBits(buffer, keyStarts[word], size)
                word++
                starts[word] = i + 1
                keyStarts[word] = size
            } else WordKey.of(char).let { if (it != '\u0000') buffer[size++] = it }
        }
        keys = buffer.copyOf(size)
    }

    private fun word(index: Int) = text.substring(starts[index], starts[index + 1] - 1)

    fun matches(word: String, limit: Int): Matches {
        val key = WordKey.of(word).toCharArray()
        if (key.isEmpty() || key.size > MAX_LENGTH) return Matches(false, emptyList())
        val bits = letterBits(key, 0, key.size)
        val plain = word.replace('’', '\'')
        val allowed = when {
            key.size < 2 -> SOUND
            key.size < 4 -> EDIT
            key.size < 6 -> EDIT + SOUND
            key.size < 9 -> 2 * EDIT
            else -> 2 * EDIT + SOUND
        }
        val prefix = key.size >= MIN_PREFIX
        val best = PriorityQueue<Pair<Double, Int>>(limit + 1, compareByDescending { it.first })
        var familiar = false
        for (index in letters.indices) {
            val from = keyStarts[index]
            val length = keyStarts[index + 1] - from
            val longer = prefix && length > key.size && length <= key.size + MAX_ENDING && startsWith(key, from)
            if (!longer) {
                if (abs(length - key.size) * EDIT > allowed) continue
                // One replaced letter changes two bits.
                if (Integer.bitCount(bits xor letters[index]) * SOUND > 2 * allowed) continue
            }
            var cost = if (longer) ENDING + (length - key.size) * ENDING_LETTER else Int.MAX_VALUE
            cost = min(cost, distance(key, from, length, allowed))
            if (!longer && cost > allowed) continue
            if (cost == 0) {
                val own = word(index)
                if (own.equals(plain, ignoreCase = true)) {
                    familiar = true
                    // Of its other spellings only missing capitals are worth offering: "Peter" for "peter".
                    if (word.any(Char::isUpperCase) || own.none(Char::isUpperCase)) continue
                }
            }
            // Ten times less common counts as much as a quarter of a changed letter.
            val score = cost + ln(index + 1.0) * RARITY
            if (best.size == limit && score >= best.peek()!!.first) continue
            best.add(score to index)
            if (best.size > limit) best.poll()
        }
        return Matches(familiar, best.sortedBy { it.first }.map { word(it.second) })
    }

    /** The most common word with exactly the letters of [text], which may be several words. */
    fun joined(text: String): String? {
        val key = WordKey.of(text).toCharArray()
        if (key.size < MIN_JOINED) return null
        return letters.indices.firstOrNull { keyStarts[it + 1] - keyStarts[it] == key.size && startsWith(key, keyStarts[it]) }?.let(::word)
    }

    /** Whether [word] is in the list without capitals; with [anyAccents] also when only accents or similar letters differ. */
    fun hasUncapitalized(word: String, anyAccents: Boolean): Boolean {
        val key = WordKey.of(word).toCharArray()
        if (key.isEmpty()) return false
        val bits = letterBits(key, 0, key.size)
        val plain = word.lowercase().replace('’', '\'')
        return letters.indices.any { index ->
            letters[index] == bits && keyStarts[index + 1] - keyStarts[index] == key.size && startsWith(key, keyStarts[index]) &&
                word(index).let { own -> if (anyAccents) own.none(Char::isUpperCase) else own == plain }
        }
    }

    private fun startsWith(key: CharArray, from: Int): Boolean {
        for (i in key.indices) if (keys[from + i] != key[i]) return false
        return true
    }

    private val previous = ThreadLocal.withInitial { Array(2) { IntArray(MAX_LENGTH * 2 + 1) } }

    /** Cost of the changes from [key] to the key at [from]; above [allowed] it is only known to be more. */
    private fun distance(key: CharArray, from: Int, length: Int, allowed: Int): Int {
        if (abs(length - key.size) * EDIT > allowed) return Int.MAX_VALUE
        var (above, row) = previous.get()!!
        for (j in 0..length) above[j] = j * EDIT
        for (i in 1..key.size) {
            row[0] = i * EDIT
            var lowest = row[0]
            val own = key[i - 1]
            for (j in 1..length) {
                val other = keys[from + j - 1]
                val change = if (own == other) 0 else if (soundAlike(own, other)) SOUND else EDIT
                val cost = min(min(above[j], row[j - 1]) + EDIT, above[j - 1] + change)
                row[j] = cost
                if (cost < lowest) lowest = cost
            }
            if (lowest > allowed) return Int.MAX_VALUE
            val swap = above; above = row; row = swap
        }
        return above[length]
    }

    companion object {
        /** Cost of one letter more, less or different, and of one that sounds similar. */
        private const val EDIT = 10
        private const val SOUND = 5
        /** Cost of a longer word that starts with the word, as while typing it. */
        private const val ENDING = 6
        private const val ENDING_LETTER = 2
        private const val MAX_ENDING = 7
        private const val MIN_PREFIX = 3
        private const val MIN_JOINED = 4
        private const val RARITY = 1.1
        private const val MAX_LENGTH = 48
        private const val VOWELS = "aeiou"
        private val PAIRS = setOf("bp", "dt", "gk", "sz", "fv", "gh", "hk", "mn", "kq", "sk")

        private val alike = BooleanArray(128 * 128).also { table ->
            fun mark(a: Char, b: Char) { table[a.code * 128 + b.code] = true; table[b.code * 128 + a.code] = true }
            for (a in VOWELS) for (b in VOWELS) mark(a, b)
            PAIRS.forEach { mark(it[0], it[1]) }
        }

        private fun soundAlike(a: Char, b: Char) = a.code < 128 && b.code < 128 && alike[a.code * 128 + b.code]

        private fun letterBits(chars: CharArray, from: Int, to: Int): Int {
            var bits = 0
            for (i in from until to) bits = bits or (1 shl (chars[i].code and 31))
            return bits
        }
    }
}

/** The word lists in the app, loaded on first use and dropped again when memory runs low. */
internal object WordLists {
    private val loaded = HashMap<DictationLanguage, SoftReference<WordList>>()

    /** Reads a file: call it off the main thread. Suggestions go on without a list that cannot be read. */
    @Synchronized fun get(context: Context, language: DictationLanguage): WordList? {
        loaded[language]?.get()?.let { return it }
        return runCatching {
            WordList(context.assets.open("words/${language.tag}.txt").bufferedReader().use { it.readText() })
        }.onFailure { Log.w("WordLists", "Could not read a word list (${it.javaClass.simpleName})") }
            .getOrNull()?.also { loaded[language] = SoftReference(it) }
    }
}
