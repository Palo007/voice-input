package org.futo.voiceinput.recognition

import java.text.Normalizer
import java.util.Locale

/**
 * Guesses Slovak or English from the words before the cursor. Null when they don't say clearly.
 * The text is dictated or typed content: it must never be logged or stored.
 */
object TextLanguageGuess {
    /** How much text before the cursor is worth reading: about 25 words. */
    const val MAX_CHARS = 250

    /**
     * How many of the nearest words to look at; more only while fewer don't say clearly.
     * Starting at 4 follows a change of language in the last sentence.
     */
    private val windows = listOf(4, 12, 25)

    /** One common word, or two capitalised words with Slovak letters. */
    private const val MIN_POINTS = 2

    /** Words that are common in one language and not used in the other ("to", "do", "on", "no", "a" are in both). */
    private val english = words("""
        the and is of you it that for with this have are was not but what can will be your we they
        i'm it's that's don't doesn't didn't can't won't isn't i've i'll you're we're let's there's
        in at if or an he she has from there would could should about just like when how who why where
        which their our his them then than been were did does get go know think want need make please
        thanks thank hello hi here yes now some more all any out up only also because today tomorrow
        yesterday good very much really still these those into after before over other time
        me am him her he's she's we've they're us had got never see something everything
        people work must without last many cannot every always again next help too
    """)

    /** Also without accents, because many people type Slovak that way. */
    private val slovak = words("""
        je nie som sa si na že ze aj ako ale už uz len pre pri od za po tak ktorý ktory ktorá ktora ktoré
        ktore bude budem budeš budes budú budu bol bola bolo boli byť byt mám mám mas máš máme máte
        čo co kde keď ked kedy dobre dobrý dobry ďakujem dakujem ahoj prosím prosim neviem viem vieš vies
        môžem mozem môže moze môžeš mozes ešte este teraz dnes zajtra včera vcera všetko vsetko niečo nieco
        preto prečo preco lebo alebo podľa podla tiež tiez veľmi velmi toto tento táto tato tam tu ho mu ich
        jej jeho nás nas vás vas sme ste sú su treba asi potom aby ani či ci cez bez medzi pred nad pod
        chcem chceš chces idem ideš ides ideme práve prave iba lepšie lepsie máš nemám nemam nebude nebol
        neni nech keby takže takze však vsak aké ake aký aky aká tebe mne ťa mňa seba svoj svoje
        ma má mi ti ta tá ja ty ona vo zo ku ak rád rad rada radi koľko kolko kto vám vam nám nam ju
        nič nic nikdy nikto vždy vzdy každý kazdy musím musim musíme musime potrebujem nemôžem nemozem
        nechcem nemá nema majú maju môj moj moja moje tvoj tvoja áno ano stále stale naozaj vela veľa
        ďalej dalej späť spat všetci vsetci všetky vsetky tuto deň den ráno rano večer vecer vôbec vobec
    """)

    /** Too short to count fully: also used as abbreviations. */
    private val slovakWeak = words("v z s k o u")

    private const val SLOVAK_LETTERS = "áäčďéíĺľňóôŕšťúýž"
    private const val CZECH_LETTERS = "ěřů"
    private val word = Regex("\\p{L}+(?:['-]\\p{L}+)*")

    fun guess(textBeforeCursor: CharSequence?): DictationLanguage? {
        if (textBeforeCursor.isNullOrBlank()) return null
        val text = Normalizer.normalize(textBeforeCursor.takeLast(MAX_CHARS), Normalizer.Form.NFC).replace('’', '\'')
        val words = text.split(Regex("\\s+"))
            .filterNot { '@' in it || "://" in it || it.startsWith("www.") }
            .flatMap { part -> word.findAll(part).map { it.value } }
        for (window in windows) {
            val (slovak, english) = score(words.takeLast(window)) ?: return null
            if (slovak >= MIN_POINTS && slovak >= 2 * english) return DictationLanguage.Slovak
            if (english >= MIN_POINTS && english >= 2 * slovak) return DictationLanguage.English
        }
        return null
    }

    /** Slovak and English points; null for Czech, which is neither. */
    private fun score(words: List<String>): Pair<Int, Int>? {
        var slovakPoints = 0
        var englishPoints = 0
        for (original in words) {
            val word = original.lowercase(Locale.ROOT)
            // A capital may be a name, such as "Štefan" or "Dvořák" in an English sentence.
            val maybeName = original.first().isUpperCase()
            when {
                word in slovak -> slovakPoints += 2
                word in english -> englishPoints += 2
                word in slovakWeak -> slovakPoints += 1
                !maybeName && word.any { it in CZECH_LETTERS } -> return null
                word.any { it in SLOVAK_LETTERS } -> slovakPoints += if (maybeName) 1 else 2
            }
        }
        return slovakPoints to englishPoints
    }

    private fun words(list: String): Set<String> = list.trim().split(Regex("\\s+")).toSet()
}
