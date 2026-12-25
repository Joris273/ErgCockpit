package de.ergcockpit.core.sound

import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.engine.EngineConfig
import de.ergcockpit.core.engine.LoadChange
import de.ergcockpit.core.engine.RideEngine
import de.ergcockpit.core.engine.RideEvent
import de.ergcockpit.core.engine.SeriesPreview
import de.ergcockpit.core.engine.StepPreview
import de.ergcockpit.core.ftptest.FtpTestProtocols
import de.ergcockpit.core.workout.PlayerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stimme und Einzählen überdecken sich nie, egal wie lang die Ansage ist. */
class AnnouncementTimingTest {

    private val athlete = AthleteProfile(ftpW = 250, lthr = 165, maxHr = 185)

    private fun step(seconds: Int, watts: Double, kind: StepKind = StepKind.STEADY, end: Double = watts, rpm: Int? = null) =
        WorkoutStep("x", seconds, PowerSpec.Watts(watts), PowerSpec.Watts(end), kind, cadenceLow = rpm, cadenceHigh = rpm)

    private fun workout(vararg steps: WorkoutStep) = Workout("t", "Test", steps = steps.toList(), source = WorkoutSource.FILE_ZWO)

    /** Eine Ansage der Fahrt. @param at Sekunde, in der sie beginnt; [changeAt] Sekunde des Wechsels */
    private data class Said(val at: Int, val text: String, val changeAt: Int, val firstTickAt: Int?)

    /** Fährt [workout] und liefert alle Ankündigungen samt dem ersten Zählschlag danach. [act] läuft vor jeder Sekunde. */
    private fun ride(workout: Workout, speechMs: (String) -> Long, act: (RideEngine, Int) -> Unit = { _, _ -> }): List<Said> {
        val engine = RideEngine(workout, EngineConfig(athlete = athlete, softStartSeconds = 0), announceLeadS = { AnnouncementTiming.leadSeconds(it, speechMs) })
        val out = ArrayList<Said>()
        var open: Said? = null
        var now = 1_797_000_000_000L
        var second = 0
        engine.start()
        while (engine.status != PlayerStatus.FINISHED && second < 20_000) {
            act(engine, second)
            second++
            now += 1000
            for (e in engine.tick(now).events) when (e) {
                is RideEvent.Upcoming -> AnnouncementTiming.text(e, speechMs)?.let { open = Said(second, it, second + e.secondsLeft, null) }
                is RideEvent.Countdown -> if (CueSounds.countIn(LoadChange.UP, e.secondsLeft, e.phaseChange) != null) {
                    open?.let { if (it.firstTickAt == null) open = it.copy(firstTickAt = second) }
                }
                is RideEvent.StepStarted, RideEvent.Finished -> {
                    open?.let(out::add)
                    open = null
                }
                else -> Unit
            }
        }
        return out
    }

    private fun assertNoOverlap(said: List<Said>, speechMs: (String) -> Long) {
        for (s in said) {
            val end = s.at * 1000L + speechMs(s.text)
            val tick = requireNotNull(s.firstTickAt) { "kein Einzählen nach „${s.text}“" } * 1000L
            assertTrue("„${s.text}“ endet ${tick - end} ms vor dem Einzählen", tick - end >= AnnouncementTiming.PAUSE_MS)
        }
    }

    @Test
    fun `kurze Ansagen beginnen wie bisher zehn Sekunden vorher, lange frueher`() {
        val short = RideEvent.Upcoming(30, LoadChange.DOWN, StepPreview("x", StepKind.RECOVERY, 120, 150, 150))
        assertEquals(10, AnnouncementTiming.leadSeconds(short) { 3000 })
        assertEquals("6 s Text + 1 s Ruhe + 3 s Einzählen", 10, AnnouncementTiming.leadSeconds(short) { 6000 })
        assertEquals("eine Millisekunde länger braucht die nächste volle Sekunde", 11, AnnouncementTiming.leadSeconds(short) { 6001 })
        assertEquals(13, AnnouncementTiming.leadSeconds(short) { 8600 })
        assertEquals("nie früher als die Obergrenze", AnnouncementTiming.MAX_LEAD_S, AnnouncementTiming.leadSeconds(short) { 60_000 })
        // „Noch zehn Sekunden …“ stimmt nur genau zehn Sekunden vorher
        assertEquals(10, AnnouncementTiming.leadSeconds(RideEvent.Upcoming(30, LoadChange.END, null)) { 9000 })
    }

    @Test
    fun `keine Ansage laeuft ins Einzaehlen - langsame Stimme, lange Texte, Serien, Rampen`() {
        val w = workout(
            step(300, 125.0, StepKind.WARMUP, end = 190.0, rpm = 90),
            step(240, 283.0, StepKind.WORK, rpm = 65), step(150, 137.0, StepKind.RECOVERY, rpm = 95),
            step(240, 283.0, StepKind.WORK, rpm = 65), step(150, 137.0, StepKind.RECOVERY, rpm = 95),
            step(240, 283.0, StepKind.WORK, rpm = 65), step(150, 137.0, StepKind.RECOVERY, rpm = 95),
            step(200, 175.0, StepKind.STEADY),
            step(45, 377.0, StepKind.WORK), step(15, 127.0, StepKind.RECOVERY),
            step(45, 377.0, StepKind.WORK), step(15, 127.0, StepKind.RECOVERY),
            step(45, 377.0, StepKind.WORK), step(15, 127.0, StepKind.RECOVERY),
            step(300, 175.0, StepKind.STEADY),
            step(4500, 163.0, StepKind.COOLDOWN, end = 113.0, rpm = 85),
        )
        for (msPerLetterFactor in listOf(0.7, 1.0, 1.4)) {
            val speech = { t: String -> (SpeechEstimate.ms(t) * msPerLetterFactor).toLong() }
            val said = ride(w, speech)
            assertTrue(said.toString(), said.any { "Gleich Intervall 2 von 3: 4 Minuten, 283 Watt, Trittfrequenz 65." == it.text })
            assertTrue(said.any { it.text == "Gleich 3 Intervalle: 45 Sekunden, 377 Watt. Pause: 15 Sekunden, 127 Watt." })
            assertTrue(said.any { it.text == "Gleich Ausfahren: 1 Stunde 15 Minuten, 163 Watt, fallend auf 113 Watt, Trittfrequenz 85." })
            assertNoOverlap(said, speech)
        }
        // mit der langsamen Stimme beginnt die längste Ansage deutlich früher als zehn Sekunden vorher
        val slow = { t: String -> (SpeechEstimate.ms(t) * 1.4).toLong() }
        val longest = ride(w, slow).maxBy { it.text.length }
        assertTrue("${longest.changeAt - longest.at} s", longest.changeAt - longest.at > 12)
    }

    @Test
    fun `FTP-Tests - angesagt wird jede Phase, auch vor dem laengeren Einzaehlen rechtzeitig`() {
        for (factor in listOf(0.7, 1.0, 1.4)) {
            val speech = { t: String -> (SpeechEstimate.ms(t) * factor).toLong() }
            val rpo = ride(FtpTestProtocols.rpo(250), speech)
            assertEquals(
                listOf(
                    "Gleich 3 Intervalle: 15 Sekunden, 244 Watt. Pause: 45 Sekunden, 125 Watt.",
                    "Weiter: 1 Minute 30, 125 Watt.",
                    "Gleich: 30 Sekunden, freie Fahrt.",
                    "Gleich geht's los: 1 Minute.",
                    "Gleich Erholung: 20 Minuten, 100 Watt.",
                    "Gleich: 30 Sekunden, freie Fahrt.",
                    "Gleich geht's los: 12 Minuten.",
                    "Gleich Ausfahren: 5 Minuten, 100 Watt.",
                    "Noch zehn Sekunden – gleich geschafft!",
                ),
                rpo.map { it.text },
            )
            // „Weiter“ kündigt keinen Lastwechsel an und wird deshalb nicht eingezählt
            assertNoOverlap(rpo.filter { !it.text.startsWith("Weiter") }, speech)

            val ramp = ride(FtpTestProtocols.ramp(250), speech) { e, s -> if (s == 300 + 3 * 60 + 20) e.endTest() }
            assertEquals(
                listOf("Gleich geht's los: 100 Watt.", "Weiter: 120 Watt.", "Weiter: 140 Watt.", "Weiter: 160 Watt.", "Noch zehn Sekunden – gleich geschafft!"),
                ramp.map { it.text },
            )
            assertNoOverlap(ramp, speech)
        }
    }

    @Test
    fun `Leistungskorrektur kurz vor dem Wechsel loest keine zweite Ansage aus`() {
        val w = workout(step(120, 150.0), step(240, 283.0, StepKind.WORK, rpm = 65))
        // Der Vorlauf hängt am Text: 16 s mit „283 Watt“, 10 s nach der Korrektur
        val speech = { t: String -> if ("283 Watt" in t) 12_000L else 3000L }
        for (deltaAt in 98..116) {
            val said = ride(w, speech) { e, s -> if (s == deltaAt) e.adjustBiasPercent(-10.0) }
            assertEquals("Korrektur in Sekunde $deltaAt: $said", 1, said.count { it.changeAt == 120 })
            assertEquals("$said", if (deltaAt < 104) 110 else 104, said.first().at)
        }
    }

    @Test
    fun `verlaengerter Abschnitt wird neu angesagt, gekuerzter knapp oder gar nicht`() {
        val w = workout(step(180, 150.0), step(240, 283.0, StepKind.WORK, rpm = 65))
        val speech = SpeechEstimate::ms

        // nach der Ansage um eine Minute verlängert: sie kommt zum neuen Zeitpunkt noch einmal
        val events = ArrayList<Pair<Int, Int>>()
        val engine = RideEngine(w, EngineConfig(athlete = athlete), announceLeadS = { AnnouncementTiming.leadSeconds(it, speech) })
        engine.start()
        repeat(245) { s ->
            if (s == 175) engine.adjustStep(60)
            engine.tick(1_797_000_000_000L + s * 1000L).events.filterIsInstance<RideEvent.Upcoming>().forEach { events += s to it.secondsLeft }
        }
        assertEquals(events.toString(), 2, events.size)
        assertEquals(events[0].second, events[1].second)

        // um eine Minute gekürzt, danach bleiben 8 s: Die ausführliche Fassung liefe ins Einzählen, die knappe passt
        val said = ride(w, speech) { e, s -> if (s == 111) e.adjustStep(-60) }
        assertEquals("Gleich geht's los: 283 Watt.", said.first().text)
        assertNoOverlap(said, speech)
    }

    @Test
    fun `reicht die Zeit auch fuer die knappe Fassung nicht, bleibt die Stimme still`() {
        val next = StepPreview("x", StepKind.WORK, 240, 283, 283)
        val speech = { _: String -> 2500L }
        assertEquals("Gleich geht's los: 4 Minuten, 283 Watt.", AnnouncementTiming.text(RideEvent.Upcoming(7, LoadChange.UP, next), speech))
        assertNull(AnnouncementTiming.text(RideEvent.Upcoming(6, LoadChange.UP, next), speech))
        // „Noch zehn Sekunden“ wäre bei sieben Sekunden falsch
        assertEquals("Noch zehn Sekunden – gleich geschafft!", AnnouncementTiming.text(RideEvent.Upcoming(10, LoadChange.END, null), speech))
        assertEquals("Gleich geschafft!", AnnouncementTiming.text(RideEvent.Upcoming(7, LoadChange.END, null), speech))
    }

    @Test
    fun `Serie - die knappe Fassung nennt nur die Watt der Arbeitsphase`() {
        val next = StepPreview("x", StepKind.WORK, 30, 330, 330, series = SeriesPreview(8, 30, 330, 15, 150))
        val speech = { t: String -> if (t.length > 40) 9000L else 2000L }
        assertEquals("Gleich: 330 Watt.", AnnouncementTiming.text(RideEvent.Upcoming(8, LoadChange.UP, next), speech))
    }
}
