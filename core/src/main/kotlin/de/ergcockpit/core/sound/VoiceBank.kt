package de.ergcockpit.core.sound

/**
 * Verzeichnis der natürlichen Stimme: vorab gesprochene Bausteine, aus denen jede Ansage zusammengesetzt wird.
 *
 * „Gleich geht's los: 4 Minuten, 280 Watt.“ besteht aus drei Aufnahmen. Jeder Baustein endet an einem Satzzeichen und
 * ist mit der dazu passenden Betonung gesprochen (Doppelpunkt und Komma schwebend, Punkt fallend); die Pausen
 * dazwischen setzt [parts]. So klingt der Satz natürlich, braucht weder Netz noch Sprachausgabe des Geräts, und seine
 * Dauer steht vorher genau fest – darauf baut [AnnouncementTiming].
 *
 * Die Aufnahmen liegen hintereinander in einer Datei; [Clip.offset] und [Clip.length] sind Bytes darin. Erzeugt
 * werden Datei und Verzeichnis von `tools/stimme`.
 */
class VoiceBank(clips: Collection<Clip>) {

    /** @param text Wortlaut samt Satzzeichen, zugleich der Schlüssel */
    data class Clip(val text: String, val offset: Int, val length: Int, val durationMs: Int)

    /** Eine Aufnahme der Ansage und die Stille danach (nach der letzten keine). */
    data class Part(val clip: Clip, val pauseMs: Int)

    private val byText: Map<String, Clip> = clips.associateBy { it.text }
    private val longestWords = clips.maxOfOrNull { c -> c.text.count { it == ' ' } + 1 } ?: 0

    val size: Int get() = byText.size

    /**
     * Zerlegt [text] in Bausteine, der längste passende zuerst. Fehlt ein Baustein mit genau diesem Satzzeichen, gilt
     * derselbe Wortlaut mit anderer Betonung („15 Sekunden,“ statt „15 Sekunden.“).
     *
     * @return `null`, wenn ein Teil des Textes nicht aufgenommen ist
     */
    fun parts(text: String): List<Part>? {
        val words = text.trim().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        val found = ArrayList<Clip>()
        var at = 0
        while (at < words.size) {
            var next: Clip? = null
            var end = minOf(words.size, at + longestWords)
            while (end > at) {
                next = find(words.subList(at, end).joinToString(" "))
                if (next != null) break
                end--
            }
            found += next ?: return null
            at = end
        }
        return found.mapIndexed { i, clip -> Part(clip, if (i < found.lastIndex) pauseAfter(clip.text) else 0) }
    }

    /** Dauer der ganzen Ansage samt Pausen; `null`, wenn sie sich nicht zusammensetzen lässt. */
    fun durationMs(text: String): Long? = parts(text)?.sumOf { (it.clip.durationMs + it.pauseMs).toLong() }

    private fun find(key: String): Clip? {
        byText[key]?.let { return it }
        val words = key.trimEnd(*MARKS)
        // Nur innerhalb der Satzmelodie tauschen: Ein Baustein ohne Satzzeichen geht nahtlos weiter und passt nicht ans Ende
        if (words.length == key.length) return null
        return MARKS.asList().firstNotNullOfOrNull { byText["$words$it"] }
    }

    private fun pauseAfter(text: String): Int = when (text.last()) {
        '.', '!' -> PAUSE_SENTENCE_MS
        ':' -> PAUSE_COLON_MS
        ',' -> PAUSE_COMMA_MS
        else -> 0
    }

    companion object {
        private val MARKS = charArrayOf('.', ',', ':', '!')

        /**
         * So lange nach der Anforderung setzt die Stimme ein. Der Vorlauf steht fest, damit die Dauer einer Ansage
         * vorher genau bekannt ist; bis dahin muss der erste Baustein dekodiert sein. Am Tablet gemessen (Prozessor im
         * Leerlauf): 0,12 s für ein Wort, gut 0,1 s je Sekunde Aufnahme, der längste Baustein also unter 0,5 s.
         */
        const val START_MS = 500L

        const val PAUSE_SENTENCE_MS = 420
        const val PAUSE_COLON_MS = 260
        const val PAUSE_COMMA_MS = 190

        /** Liest das Verzeichnis: je Zeile Text, Anfang, Länge und Dauer, mit Tabulator getrennt; `#` leitet Kommentare ein. */
        fun parse(lines: Sequence<String>): VoiceBank = VoiceBank(
            lines.filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
                val f = line.split('\t')
                require(f.size == 4) { "Stimmverzeichnis: unlesbare Zeile „$line“" }
                Clip(f[0], f[1].toInt(), f[2].toInt(), f[3].trim().toInt())
            }.toList(),
        )
    }
}
