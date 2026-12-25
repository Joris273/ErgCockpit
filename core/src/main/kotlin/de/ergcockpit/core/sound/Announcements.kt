package de.ergcockpit.core.sound

import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.engine.LoadChange
import de.ergcockpit.core.engine.RideEvent
import de.ergcockpit.core.engine.StepPreview
import kotlin.math.abs

/**
 * Texte der Sprachansagen (deutsch, kurz, zum Vorlesen gebaut).
 *
 * Regeln, damit es auch bei kurzen Intervallen wie 30/15 passt:
 * - Längere Abschnitte werden vor dem Wechsel mit Dauer und Watt angekündigt, dazu die Ziel-Trittfrequenz, wenn sie
 *   sich ändert. Wann die Ankündigung beginnt, regelt [AnnouncementTiming].
 * - Eine Serie kurzer Intervalle wird einmal vorher als Ganzes angesagt („Gleich 8 Intervalle: …“); in der Serie
 *   zählt die Stimme beim Start jeder Arbeitsphase nur noch mit („Zwei“, „Drei“ … „Letzte!“), die Pausen bleiben
 *   still bis auf Gong und Einzählen.
 * - Nach der Serie: „Serie geschafft!“.
 * - In der Rampe eines FTP-Tests nennt die Stimme vor jeder Stufe nur die Leistung („Weiter: 240 Watt.“), vor dem
 *   Vorlauf eines All-outs, dass der ERG-Modus ausgeht („Gleich: 30 Sekunden, freie Fahrt.“).
 *
 * Alle Sätze bestehen aus Bausteinen, die an Satzzeichen enden („Gleich geht's los:“ · „4 Minuten,“ · „280 Watt.“).
 * Die natürliche Stimme ([VoiceBank]) setzt sie aus Aufnahmen dieser Bausteine zusammen – eine neue Wendung braucht
 * deshalb auch neue Aufnahmen (`tools/stimme`), sonst springt die Gerätestimme ein.
 */
object Announcements {

    /** HR+ beginnt zu drosseln */
    const val LIMITER = "Herzfrequenz an der Grenze – Leistung wird reduziert."

    private const val END = "Noch zehn Sekunden – gleich geschafft!"
    private const val END_SHORT = "Gleich geschafft!"
    private const val FREE_RIDE = "freie Fahrt"

    /** Text zum Ereignis oder `null`, wenn es nichts anzusagen gibt. */
    fun forEvent(event: RideEvent): String? = when (event) {
        is RideEvent.Upcoming -> upcoming(event.change, event.next)
        is RideEvent.StepStarted -> stepStarted(event)
        is RideEvent.Halfway -> "Halbzeit!"
        RideEvent.Finished -> "Training beendet. Stark gefahren!"
        else -> null
    }

    /** Ankündigung vor dem Wechsel, ausführliche Fassung. */
    fun upcoming(change: LoadChange, next: StepPreview?): String {
        if (change == LoadChange.END || next == null) return END
        val series = next.series
        if (series != null) {
            val work = listOfNotNull(duration(series.workS), series.workW?.let { "$it Watt" })
            val rest = listOfNotNull(duration(series.restS), series.restW?.let { "$it Watt" })
            return "${sentence("Gleich ${series.reps} Intervalle", work)} ${sentence("Pause", rest)}"
        }
        val cadence = next.cadenceRpm?.let { "Trittfrequenz $it" }
        return sentence(head(change, next), listOfNotNull(next.durationS?.let(::duration), target(next), cadence))
    }

    /** Knappe Fassung für den Fall, dass vor dem Einzählen kaum noch Zeit ist (Abschnitt gekürzt). */
    fun upcomingShort(change: LoadChange, next: StepPreview?): String {
        if (change == LoadChange.END || next == null) return END_SHORT
        val watts = next.series?.workW ?: next.startW
        return sentence(if (next.series != null) "Gleich" else head(change, next), listOfNotNull(watts?.let { "$it Watt" } ?: FREE_RIDE.takeIf { next.leadIn }))
    }

    private fun sentence(head: String, parts: List<String>): String = if (parts.isEmpty()) "$head." else "$head: ${parts.joinToString(", ")}."

    private fun head(change: LoadChange, next: StepPreview): String = when {
        next.rep != null && next.reps != null -> "Gleich Intervall ${next.rep} von ${next.reps}"
        next.kind == StepKind.COOLDOWN -> "Gleich Ausfahren"
        next.leadIn -> "Gleich"
        next.nextRampStage -> "Weiter"
        change == LoadChange.DOWN -> "Gleich Erholung"
        change == LoadChange.UP -> "Gleich geht's los"
        else -> "Weiter"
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
        val from = p.startW ?: return if (p.kind == StepKind.FREE || p.durationS == null) FREE_RIDE else null
        val to = p.endW
        if (to == null || abs(to - from) < RAMP_MIN_DELTA_W) return "$from Watt"
        return "$from Watt, ${if (to > from) "steigend" else "fallend"} auf $to Watt"
    }

    /**
     * Dauer zum Vorlesen: „30 Sekunden“, „1 Minute“, „2 Minuten 30“, „1 Stunde 15 Minuten“. Ab einer Minute gerundet
     * auf 5 s, ab einer Viertelstunde auf Minuten, ab einer Stunde auf 5 min – genau steht die Dauer im Cockpit.
     */
    fun duration(seconds: Int): String {
        if (seconds < 60) return if (seconds == 1) "1 Sekunde" else "$seconds Sekunden"
        val step = if (seconds < 15 * 60) 5 else if (seconds < 3600) 60 else 300
        val rounded = (seconds + step / 2) / step * step
        val h = rounded / 3600
        val m = (rounded % 3600) / 60
        val s = rounded % 60
        if (h > 0) {
            val hours = if (h == 1) "1 Stunde" else "$h Stunden"
            return if (m == 0) hours else "$hours ${minutes(m)}"
        }
        return if (s == 0) minutes(m) else "${minutes(m)} $s"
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
