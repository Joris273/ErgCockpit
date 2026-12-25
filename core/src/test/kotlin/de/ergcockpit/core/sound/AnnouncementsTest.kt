package de.ergcockpit.core.sound

import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.engine.LoadChange
import de.ergcockpit.core.engine.StepPreview
import org.junit.Assert.assertEquals
import org.junit.Test

class AnnouncementsTest {

    @Test
    fun `Dauer klingt vorgelesen natuerlich`() {
        assertEquals("30 Sekunden", Announcements.duration(30))
        assertEquals("1 Minute", Announcements.duration(60))
        assertEquals("1 Minute 30", Announcements.duration(90))
        assertEquals("4 Minuten", Announcements.duration(240))
        assertEquals("2 Minuten 15", Announcements.duration(135))
        assertEquals("1 Stunde", Announcements.duration(3600))
        assertEquals("1 Stunde 15 Minuten", Announcements.duration(4500))
    }

    @Test
    fun `krumme Dauern werden zum Vorlesen gerundet, kurze nie`() {
        assertEquals("59 Sekunden", Announcements.duration(59))
        assertEquals("1 Minute", Announcements.duration(62))
        assertEquals("7 Minuten 25", Announcements.duration(443))
        assertEquals("15 Minuten", Announcements.duration(898))
        assertEquals("20 Minuten", Announcements.duration(1229))
        assertEquals("21 Minuten", Announcements.duration(1230))
        assertEquals("1 Stunde", Announcements.duration(3590))
        assertEquals("1 Stunde 15 Minuten", Announcements.duration(77 * 60))
        assertEquals("2 Stunden", Announcements.duration(7190))
    }

    @Test
    fun `Ankuendigung nennt Richtung, Dauer und Watt`() {
        fun p(kind: StepKind, s: Int?, from: Int?, to: Int? = from) = StepPreview("x", kind, s, from, to)
        assertEquals("Gleich geht's los: 4 Minuten, 280 Watt.", Announcements.upcoming(LoadChange.UP, p(StepKind.WORK, 240, 280)))
        assertEquals("Gleich Erholung: 2 Minuten, 150 Watt.", Announcements.upcoming(LoadChange.DOWN, p(StepKind.RECOVERY, 120, 150)))
        assertEquals("Gleich Ausfahren: 10 Minuten, 180 Watt, fallend auf 120 Watt.",
            Announcements.upcoming(LoadChange.DOWN, p(StepKind.COOLDOWN, 600, 180, 120)))
        assertEquals("Weiter: 8 Minuten, 120 Watt, steigend auf 165 Watt.",
            Announcements.upcoming(LoadChange.SAME, p(StepKind.WARMUP, 480, 120, 165)))
        assertEquals("unter 5 W Unterschied gilt nicht als Rampe", "Weiter: 8 Minuten, 160 Watt.",
            Announcements.upcoming(LoadChange.SAME, p(StepKind.STEADY, 480, 160, 164)))
        assertEquals("Weiter: 20 Minuten, 200 Watt.", Announcements.upcoming(LoadChange.SAME, p(StepKind.STEADY, 1200, 200)))
        assertEquals("Gleich geht's los: freie Fahrt.", Announcements.upcoming(LoadChange.UP, p(StepKind.FREE, null, null)))
        val leadIn = p(StepKind.FREE, 30, null).copy(leadIn = true)
        assertEquals("Vorlauf eines All-outs", "Gleich: 30 Sekunden, freie Fahrt.", Announcements.upcoming(LoadChange.SAME, leadIn))
        assertEquals("Gleich: freie Fahrt.", Announcements.upcomingShort(LoadChange.SAME, leadIn))
        assertEquals("Noch zehn Sekunden – gleich geschafft!", Announcements.upcoming(LoadChange.END, null))
    }
}
