package de.ergcockpit.core.sound

import de.ergcockpit.core.engine.RideEngine
import de.ergcockpit.core.engine.RideEvent

/**
 * Zeitplan der Ansagen: Stimme und Einzählen dürfen sich nie überdecken. Eine Ankündigung beginnt deshalb so früh,
 * dass sie [PAUSE_MS] vor dem ersten Zählschlag zu Ende gesprochen ist – kurze Texte wie bisher 10 s vor dem Wechsel,
 * lange entsprechend früher.
 *
 * Die Sprechdauer kommt von außen (`speechMs`), weil sie von der Stimme abhängt: Bei den vorab gesprochenen
 * Bausteinen ([VoiceBank]) ist sie genau bekannt, bei der Gerätestimme geschätzt ([SpeechEstimate]).
 */
object AnnouncementTiming {

    /** Ruhe zwischen dem Ende der Ansage und dem ersten Zählschlag */
    const val PAUSE_MS = 1000L

    /** So weit vor dem Wechsel darf eine Ankündigung höchstens beginnen, auch wenn sie dann nicht fertig wird. */
    const val MAX_LEAD_S = 25

    /** Unter dieser Restzeit gehört die Stimme dem nächsten Wechsel: Nebenansagen entfallen, ihr Ton bleibt. */
    const val ASIDE_MIN_REMAINING_S = 20

    /** Sekunden vor dem Wechsel, in denen die Ankündigung [event] beginnen muss. */
    fun leadSeconds(event: RideEvent.Upcoming, speechMs: (String) -> Long): Int {
        // „Noch zehn Sekunden …“ stimmt nur genau zehn Sekunden vorher
        if (event.next == null) return RideEngine.ANNOUNCE_SECONDS
        val neededMs = countInMs(event) + PAUSE_MS + speechMs(Announcements.upcoming(event.change, event.next))
        val seconds = ((neededMs + 999) / 1000).toInt()
        return seconds.coerceIn(RideEngine.ANNOUNCE_SECONDS, MAX_LEAD_S)
    }

    /**
     * Text der Ankündigung [event]: die ausführliche Fassung, wenn sie vor dem Einzählen zu Ende gesprochen ist. Reicht
     * die Zeit nicht mehr (der Abschnitt wurde gekürzt), die knappe Fassung, sonst `null` – dann genügen Einzählen und
     * Glocke.
     */
    fun text(event: RideEvent.Upcoming, speechMs: (String) -> Long): String? {
        val full = Announcements.upcoming(event.change, event.next)
        val short = Announcements.upcomingShort(event.change, event.next)
        val onTime = event.next != null || event.secondsLeft == RideEngine.ANNOUNCE_SECONDS
        // Der längste zulässige Vorlauf geht vor: Eine Ansage, die nie hineinpasst, wird trotzdem gesprochen
        if (onTime && (event.secondsLeft >= MAX_LEAD_S || fits(event, speechMs(full)))) return full
        return short.takeIf { fits(event, speechMs(it)) }
    }

    /** `true`, wenn ein Text von [speechMs] vor dem Einzählen zu Ende ist. */
    private fun fits(event: RideEvent.Upcoming, speechMs: Long): Boolean =
        event.secondsLeft * 1000L >= countInMs(event) + PAUSE_MS + speechMs

    private fun countInMs(event: RideEvent.Upcoming): Long = CueSounds.countInSeconds(event.phaseChange) * 1000L
}
