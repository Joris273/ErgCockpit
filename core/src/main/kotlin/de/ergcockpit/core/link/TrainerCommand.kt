package de.ergcockpit.core.link

import de.ergcockpit.core.engine.TickResult
import de.ergcockpit.core.engine.TrainerLink
import de.ergcockpit.core.workout.PlayerStatus
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import java.util.Locale

/** Was der Trainer als Nächstes tun soll. */
sealed interface TrainerCommand {
    /** Kurztext für das Diagnoseprotokoll */
    val text: String

    /** ERG: Der Trainer hält [watts] unabhängig von der Trittfrequenz. */
    data class Erg(val watts: Int) : TrainerCommand {
        override val text get() = "ERG $watts"
    }

    /** Freie Fahrt gegen eine Steigung: Die Leistung bestimmt der Fahrer mit Gang und Trittfrequenz. */
    data class Slope(val gradePct: Double) : TrainerCommand {
        override val text get() = "STEIGUNG ${String.format(Locale.ROOT, "%.1f", gradePct)} %"
    }

    /** Freigabe in Pause, am Ende und im Fehlerfall: Es darf kein ERG-Soll stehen bleiben. */
    data object FreeRide : TrainerCommand {
        override val text get() = "FREI"
    }
}

/**
 * Kommando, das dieser Takt verlangt, oder `null`, wenn nichts zu senden ist.
 *
 * @param released der Trainer ist schon freigegeben (das letzte Kommando war [TrainerCommand.FreeRide])
 */
fun TickResult.trainerCommand(released: Boolean): TrainerCommand? {
    targetCommandW?.let { return TrainerCommand.Erg(it) }
    gradeCommandPct?.let { return TrainerCommand.Slope(it) }
    // Befund M9: In der Pause bleibt kein ERG-Soll am Trainer stehen, ebenso in Abschnitten ganz ohne Vorgabe
    val idle = state.status == PlayerStatus.PAUSED ||
        (state.status == PlayerStatus.RUNNING && state.targetW == null && state.gradePct == null)
    return TrainerCommand.FreeRide.takeIf { idle && !released }
}

/**
 * Führt [command] am Trainer aus; `false`, wenn er es nicht bestätigt hat. Die Steigung geht nie den Umweg über
 * [TrainerLink.release]: Dessen Ersatz wäre ein ERG-Soll von 0 W, und das wäre im All-out das Gegenteil von frei.
 */
suspend fun TrainerLink.execute(command: TrainerCommand, crr: Double, cwKgM: Double): Boolean = when (command) {
    is TrainerCommand.Erg -> setTargetPower(command.watts)
    is TrainerCommand.Slope -> setSimulation(command.gradePct, crr, cwKgM)
    // Befund K1: Kaskade im Link (freie Fahrt, sonst niedrigste Sollleistung, sonst Reset)
    TrainerCommand.FreeRide -> release(crr, cwKgM)
}

/**
 * Stellt die Kommandos nacheinander zu; es zählt immer nur das neueste.
 *
 * Ein Wechsel der Betriebsart (ERG → Steigung und zurück) und jede neue Steigung werden wiederholt, bis der Trainer sie
 * bestätigt oder ein neueres Kommando vorliegt: Ein All-out dauert nur eine Minute und verträgt keine zehn Sekunden bis
 * zur nächsten Auffrischung. Nach [QUICK_ATTEMPTS] schnellen Versuchen gilt das Kommando als nicht bestätigt; bis zur
 * Auffrischung der Engine folgt jede Sekunde ein weiterer. Ein nicht bestätigtes Soll innerhalb des ERG-Modus erledigt
 * allein die Auffrischung.
 *
 * @param send führt ein Kommando aus: `true` bestätigt, `false` nicht, `null` kein Trainer da
 * @param onDone Ergebnis: `false`, sobald die schnellen Versuche gescheitert sind, danach noch das des letzten
 */
class CommandDelivery(
    private val send: suspend (TrainerCommand) -> Boolean?,
    private val onDone: (TrainerCommand, Boolean?) -> Unit = { _, _ -> },
) {
    private val queue = Channel<TrainerCommand>(Channel.CONFLATED)

    /** der Trainer hat seit der letzten freien Fahrt wieder ein ERG-Soll bestätigt */
    private var inErg = true

    /** Reiht [command] ein; ein noch wartendes älteres verfällt. */
    fun offer(command: TrainerCommand) {
        queue.trySend(command)
    }

    /** Läuft, bis der Aufrufer abbricht. */
    suspend fun run() {
        var next: TrainerCommand? = null
        while (true) next = deliver(next ?: queue.receive())
    }

    /** @return ein neueres Kommando, das die Wiederholungen abgelöst hat */
    private suspend fun deliver(command: TrainerCommand): TrainerCommand? {
        val mustArrive = command is TrainerCommand.Slope || (command is TrainerCommand.Erg && !inErg)
        if (command !is TrainerCommand.Erg) inErg = false
        var attempt = 1
        while (true) {
            val ok = send(command)
            if (ok == true && command is TrainerCommand.Erg) inErg = true
            val last = ok != false || !mustArrive || attempt == MAX_ATTEMPTS
            if (last || attempt == QUICK_ATTEMPTS) onDone(command, ok)
            if (last) return null
            // tryReceive statt einer Wartezeit auf receive(): Ein Abbruch genau beim Eintreffen verlöre das Kommando
            val newer = queue.tryReceive().getOrNull() ?: run {
                delay(if (attempt < QUICK_ATTEMPTS) RETRY_MS else SLOW_RETRY_MS)
                queue.tryReceive().getOrNull()
            }
            if (newer != null) return newer
            attempt++
        }
    }

    companion object {
        const val QUICK_ATTEMPTS = 4
        const val RETRY_MS = 300L
        const val SLOW_RETRY_MS = 1_000L

        /** der letzte Versuch liegt knapp vor der nächsten Auffrischung der Engine (10 s) */
        const val MAX_ATTEMPTS = 13
    }
}
