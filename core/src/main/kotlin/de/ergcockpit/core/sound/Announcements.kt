package de.ergcockpit.core.sound

import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.engine.LoadChange
import de.ergcockpit.core.engine.RideEvent
import de.ergcockpit.core.engine.StepPreview

/**
 * Texte der Sprachansagen (deutsch, kurz, zum Vorlesen gebaut).
 *
 * Regeln, damit es auch bei kurzen Intervallen wie 30/15 passt:
 * - Längere Abschnitte werden 10 s vorher mit Dauer und Watt angekündigt, dazu die Ziel-Trittfrequenz, wenn sie
 *   sich ändert.
 * - Eine Serie kurzer Intervalle wird einmal vorher als Ganzes angesagt („8 mal 30 Sekunden …“); in der Serie
 *   zählt die Stimme beim Start jeder Arbeitsphase nur noch mit („Zwei“, „Drei“ … „Letzte!“), die Pausen bleiben
 *   still bis auf Gong und Einzählen.
 * - Nach der Serie: „Serie geschafft!“.
 */
object Announcements {

    /** Text zum Ereignis oder `null`, wenn es nichts anzusagen gibt. */
    fun forEvent(event: RideEvent): String? = when (event) {
        is RideEvent.Upcoming -> upcoming(event.change, event.next)
        is RideEvent.StepStarted -> stepStarted(event)
        is RideEvent.Halfway -> "Halbzeit!"
        RideEvent.Finished -> "Training beendet. Stark gefahren!"
        else -> null
    }

    /** Ankündigung 10 s vor dem Wechsel. */
    fun upcoming(change: LoadChange, next: StepPreview?): String? {
        if (change == LoadChange.END || next == null) return "Noch zehn Sekunden – gleich geschafft!"
        val series = next.series
        if (series != null) {
            val work = buildString {
                append("${series.reps} mal ${duration(series.workS)}")
                series.workW?.let { append(", $it Watt") }
            }
            val rest = buildString {
                append("Pause ${duration(series.restS)}")
                series.restW?.let { append(" bei $it Watt") }
            }
            return "Gleich: $work. $rest."
        }
        val what = target(next)
        val dur = next.durationS?.let { duration(it) }
        val cadence = next.cadenceRpm?.let { "Trittfrequenz $it" }
        val body = listOfNotNull(dur, what, cadence).joinToString(", ")
        val head = when {
            next.rep != null && next.reps != null -> "Gleich Intervall ${next.rep} von ${next.reps}"
            next.kind == StepKind.COOLDOWN -> "Gleich Ausfahren"
            change == LoadChange.DOWN -> "Gleich Erholung"
            change == LoadChange.UP -> "Gleich geht's los"
            else -> "Weiter"
        }
        return if (body.isEmpty()) "$head." else "$head: $body."
    }

    private fun stepStarted(event: RideEvent.StepStarted): String? {
        val rep = event.rep
        val reps = event.reps
        if (event.shortSeries && rep != null && reps != null) {
            return when (rep) {
                1 -> "Los!"
                reps -> "Letzte!"
                else -> count(rep)
            }
        }
        if (event.afterSeries) return "Serie geschafft!"
        return null
    }

    private fun target(p: StepPreview): String? {
        val from = p.startW ?: return if (p.kind == StepKind.FREE || p.durationS == null) "freie Fahrt" else null
        val to = p.endW
        return if (to != null && kotlin.math.abs(to - from) >= RAMP_MIN_DELTA_W) "Rampe von $from auf $to Watt" else "$from Watt"
    }

    /** Dauer zum Vorlesen: „30 Sekunden“, „1 Minute“, „2 Minuten 30“, „1 Stunde 15 Minuten“. */
    fun duration(seconds: Int): String {
        if (seconds < 60) return if (seconds == 1) "1 Sekunde" else "$seconds Sekunden"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        if (h > 0) {
            val hours = if (h == 1) "1 Stunde" else "$h Stunden"
            return if (m == 0) hours else "$hours ${minutes(m)}"
        }
        return if (s == 0) minutes(m) else "${if (m == 1) "1 Minute" else "$m Minuten"} $s"
    }

    private fun minutes(m: Int) = if (m == 1) "1 Minute" else "$m Minuten"

    private val WORDS = listOf(
        "Null", "Eins", "Zwei", "Drei", "Vier", "Fünf", "Sechs", "Sieben", "Acht", "Neun", "Zehn",
        "Elf", "Zwölf", "Dreizehn", "Vierzehn", "Fünfzehn", "Sechzehn", "Siebzehn", "Achtzehn", "Neunzehn", "Zwanzig",
    )

    private fun count(n: Int): String = WORDS.getOrNull(n) ?: n.toString()

    /** kleinere Unterschiede zwischen Anfang und Ende gelten nicht als Rampe */
    private const val RAMP_MIN_DELTA_W = 5
}
