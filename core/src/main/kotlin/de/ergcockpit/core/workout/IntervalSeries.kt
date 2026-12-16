package de.ergcockpit.core.workout

import de.ergcockpit.core.domain.WorkoutStep

/**
 * Eine Serie gleicher Intervalle, z. B. 8 × 30 s / 15 s: abwechselnd ein gleicher Arbeits- und ein gleicher
 * Pausenschritt. Workouts liegen flach als Schrittliste vor; die Serie wird aus diesem Muster erkannt.
 *
 * @param workIndexes Schritte der Arbeitsphasen in Reihenfolge (die härtere Hälfte jedes Paars)
 * @param restIndexes Schritte der Pausen
 */
data class IntervalSeries(val workIndexes: List<Int>, val restIndexes: List<Int>) {
    val reps: Int get() = workIndexes.size
    val firstIndex: Int get() = minOf(workIndexes.first(), restIndexes.firstOrNull() ?: Int.MAX_VALUE)
    val lastIndex: Int get() = maxOf(workIndexes.last(), restIndexes.lastOrNull() ?: Int.MIN_VALUE)
}

/** Lage eines Schritts in seiner Serie. @param number 1-basierte Wiederholung */
data class SeriesPosition(val series: IntervalSeries, val number: Int, val isWork: Boolean) {
    val isFirstWork: Boolean get() = isWork && number == 1
    val isLastWork: Boolean get() = isWork && number == series.reps
}

/** Findet die Intervallserien eines Workouts. */
class SeriesIndex(steps: List<WorkoutStep>, ftpW: Int) {

    private val positions = HashMap<Int, SeriesPosition>()

    init {
        fun same(a: Int, b: Int): Boolean {
            val x = steps[a]
            val y = steps[b]
            return !x.openEnded && !y.openEnded && x.durationS == y.durationS && x.start == y.start && x.end == y.end
        }
        var i = 0
        while (i + 3 < steps.size) {
            // Muster A B A B … mit A ≠ B
            if (!same(i, i + 2) || !same(i + 1, i + 3) || same(i, i + 1)) {
                i++
                continue
            }
            var end = i + 3
            while (end + 1 < steps.size && same(end + 1, end - 1)) end++
            // härtere Hälfte = Arbeit
            val aW = steps[i].meanTargetW(ftpW) ?: 0.0
            val bW = steps[i + 1].meanTargetW(ftpW) ?: 0.0
            val workParity = if (aW >= bW) 0 else 1
            val work = (i..end).filter { (it - i) % 2 == workParity }
            val rest = (i..end).filter { (it - i) % 2 != workParity }
            if (work.size >= MIN_REPS) {
                val series = IntervalSeries(work, rest)
                work.forEachIndexed { n, idx -> positions[idx] = SeriesPosition(series, n + 1, isWork = true) }
                // eine Pause gehört zur Wiederholung davor
                for (idx in rest) {
                    val number = work.count { it < idx }.coerceAtLeast(1)
                    positions[idx] = SeriesPosition(series, number, isWork = false)
                }
            }
            i = end + 1
        }
    }

    /** Position des Schritts [index] in seiner Serie oder `null`, wenn er zu keiner gehört. */
    fun positionOf(index: Int): SeriesPosition? = positions[index]

    companion object {
        /** ab so vielen Arbeitsphasen gilt das Muster als Serie */
        const val MIN_REPS = 2
    }
}
