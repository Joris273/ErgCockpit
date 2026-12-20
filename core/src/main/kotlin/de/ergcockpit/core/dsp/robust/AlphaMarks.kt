package de.ergcockpit.core.dsp.robust

/**
 * Stellen, die die robuste Auswertung aus α1 heraushält, in Wanduhrzeit (ms) – für die Markierung im Diagramm.
 *
 * @param transients Einbruch-Episoden als Zeitspanne vom Beginn des ersten bis zum Ende des letzten Schlags
 * @param extraBeats je zusammenhängender Artefaktgruppe (etwa kurz-lang-Paar eines Extraschlags) eine Zeit
 */
data class AlphaMarks(val transients: List<LongRange>, val extraBeats: List<Long>) {
    companion object {
        val EMPTY = AlphaMarks(emptyList(), emptyList())

        /**
         * @param wallMs Wanduhrzeit am Ende jedes Schlags
         * @param rrMs Intervalle (für den Beginn einer Episode)
         * @param n Zahl der gültigen Einträge
         */
        fun of(artifacts: BooleanArray, transients: BooleanArray, wallMs: LongArray, rrMs: DoubleArray, n: Int = wallMs.size): AlphaMarks {
            val episodes = ArrayList<LongRange>()
            val extra = ArrayList<Long>()
            var i = 0
            while (i < n) {
                if (transients[i]) {
                    val start = i
                    while (i + 1 < n && transients[i + 1]) i++
                    episodes += (wallMs[start] - rrMs[start].toLong())..wallMs[i]
                }
                i++
            }
            i = 0
            while (i < n) {
                if (artifacts[i]) {
                    extra += wallMs[i]
                    while (i + 1 < n && artifacts[i + 1]) i++
                }
                i++
            }
            return AlphaMarks(episodes, extra)
        }
    }
}
