package de.ergcockpit.core.sound

/**
 * Geschätzte Sprechdauer der Gerätestimme. Gezählt werden die gesprochenen Buchstaben, also „zweihundertachtzig“ statt
 * „280“: Zahlen machen den größten Teil einer Ansage aus und sind ausgeschrieben fünf- bis sechsmal so lang.
 *
 * Die Festwerte sind an zwölf gemessenen Ansagen der deutschen Google-Stimme mit Sprechtempo 1,1 geeicht (0,7 bis 9,0 s;
 * Abweichung −0,2 bis +0,6 s). Sie liegen eher zu hoch, damit auch eine langsamere Stimme nicht ins Einzählen läuft.
 */
object SpeechEstimate {

    fun ms(text: String): Long {
        val spoken = NUMBER.replace(text) { m -> m.value.toIntOrNull()?.let(::numberWord) ?: "ziffer".repeat(m.value.length) }
        val letters = spoken.count { it.isLetter() }
        // Satzzeichen am Ende kosten keine Zeit, nur die dazwischen
        val inner = spoken.trimEnd().dropLast(1)
        val shortPauses = inner.count { it == ',' || it == ':' || it == '–' }
        val longPauses = inner.count { it == '.' || it == '!' }
        return START_MS + letters * MS_PER_LETTER + shortPauses * SHORT_PAUSE_MS + longPauses * LONG_PAUSE_MS
    }

    /** Zahl als deutsches Wort (0 bis 9999), z. B. 283 → „zweihundertdreiundachtzig“. */
    internal fun numberWord(n: Int): String = when {
        n < 0 || n > 9999 -> "ziffer".repeat(n.toString().length)
        n >= 1000 -> (if (n / 1000 == 1) "ein" else ONES[n / 1000]) + "tausend" + rest(n % 1000)
        n >= 100 -> (if (n / 100 == 1) "ein" else ONES[n / 100]) + "hundert" + rest(n % 100)
        n >= 20 -> {
            val ones = n % 10
            (if (ones == 0) "" else (if (ones == 1) "ein" else ONES[ones]) + "und") + TENS[n / 10]
        }
        else -> ONES[n]
    }

    private fun rest(n: Int): String = if (n == 0) "" else numberWord(n)

    private val NUMBER = Regex("\\d+")
    private val ONES = listOf(
        "null", "eins", "zwei", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun", "zehn", "elf", "zwölf",
        "dreizehn", "vierzehn", "fünfzehn", "sechzehn", "siebzehn", "achtzehn", "neunzehn",
    )
    private val TENS = listOf("", "", "zwanzig", "dreißig", "vierzig", "fünfzig", "sechzig", "siebzig", "achtzig", "neunzig")

    /** Anlauf der Sprachausgabe, bis der erste Laut kommt */
    private const val START_MS = 540L
    private const val MS_PER_LETTER = 68L
    private const val SHORT_PAUSE_MS = 340L
    private const val LONG_PAUSE_MS = 600L
}
