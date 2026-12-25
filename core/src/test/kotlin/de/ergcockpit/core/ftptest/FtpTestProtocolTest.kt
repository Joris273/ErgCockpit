package de.ergcockpit.core.ftptest

import de.ergcockpit.core.domain.FtpTestKind
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.TestPhase
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.physics.PhysicsParams
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Aufbau der beiden Testprotokolle nach Vorgabe. */
class FtpTestProtocolTest {

    private fun Workout.watts() = steps.map { s -> s.start?.watts(250)?.toInt() }

    @Test
    fun `RPO - Phasen, Dauern und Sollwerte`() {
        val w = FtpTestProtocols.rpo(250)
        assertEquals(FtpTestKind.RPO, w.ftpTest)
        assertEquals(
            listOf(300, 15, 45, 15, 45, 15, 45, 90, 30, 60, 1170, 30, 720, 300),
            w.steps.map { it.durationS },
        )
        // 55 % · 97,5 % und 50 % im Wechsel · 50 % · Vorlauf · All-out · 100 W · Vorlauf · All-out · 100 W
        assertEquals(listOf(138, 244, 125, 244, 125, 244, 125, 125, null, null, 100, null, null, 100), w.watts())
        val phases = w.steps.map { it.testPhase!! }
        assertEquals("Einfahren samt Vorlauf", 600, w.steps.take(phases.indexOf(TestPhase.SPRINT)).sumOf { it.durationS })
        assertEquals("Erholung samt Vorlauf", 1200, w.steps.subList(phases.indexOf(TestPhase.RECOVERY), phases.indexOf(TestPhase.TRIAL)).sumOf { it.durationS })
        assertEquals(48 * 60, w.totalDurationS)
        assertEquals(
            listOf(TestPhase.LEAD_IN, TestPhase.SPRINT, TestPhase.RECOVERY, TestPhase.LEAD_IN, TestPhase.TRIAL, TestPhase.COOLDOWN),
            phases.dropWhile { it == TestPhase.WARMUP },
        )
        for (s in w.steps) {
            val free = s.testPhase == TestPhase.LEAD_IN || s.testPhase == TestPhase.SPRINT || s.testPhase == TestPhase.TRIAL
            assertEquals("${s.name}: genau die All-outs und ihr Vorlauf laufen ohne ERG", free, s.start == null)
            assertEquals(free, s.free != null)
            assertEquals("HR+ und DFA-Wächter ruhen", false, s.hrPlus)
        }
        assertTrue("im Vorlauf rollt es in der Ebene", w.steps.filter { it.testPhase == TestPhase.LEAD_IN }.all { it.free!!.gradePct == 0.0 })
        val spinUp = w.steps[1]
        assertEquals(105 to 115, spinUp.cadenceLow to spinUp.cadenceHigh)
        assertEquals("Hohe Trittfrequenz 105–115 rpm!", spinUp.text)
        assertEquals("60 Sekunden ALL-OUT – kein Pacing, alles geben!", w.steps[9].text)
        assertEquals("Aktive Erholung für vollständigen Laktatabbau – sehr locker treten.", w.steps[10].text)
        assertEquals("12 Minuten gleichmäßig am Limit – kontrolliert anfahren, nicht überpacen!", w.steps[12].text)
    }

    @Test
    fun `Erholung 100 W, hoechstens 45 Prozent der FTP`() {
        assertEquals(100, FtpTestProtocols.easyW(250))
        assertEquals(100, FtpTestProtocols.easyW(223))
        assertEquals("99,9 W: abgerundet, nie über der Grenze", 99, FtpTestProtocols.easyW(222))
        assertEquals(81, FtpTestProtocols.easyW(180))
        val w = FtpTestProtocols.rpo(180)
        assertEquals(listOf(81, 81), w.steps.filter { it.kind == StepKind.RECOVERY || it.kind == StepKind.COOLDOWN }.map { it.start!!.watts(180).toInt() })
    }

    @Test
    fun `RPO - Einfahren und Zieltrittfrequenz sind einstellbar`() {
        fun cadences(w: Workout) = w.steps.filter { it.testPhase!!.scored }.map { it.free!!.cadenceRpm }
        assertEquals(listOf(100, 95), cadences(FtpTestProtocols.rpo(250)))
        val w = FtpTestProtocols.rpo(250, config = RpoConfig(warmupPct = 60, cadenceShift = -10))
        assertEquals(150, w.watts().first())
        assertEquals(listOf(90, 85), cadences(w))
    }

    @Test
    fun `Startsteigung passt zu 36 kmh und waechst mit der erwarteten Leistung`() {
        val physics = PhysicsParams()
        // 500 W bei 10 m/s und 83 kg: 49 N Antrieb − 19,6 N Luft = 29,4 N → 3,6 % − 0,4 % Rollwiderstand
        assertEquals(3.0, FtpTestProtocols.startGrade(500.0, physics), 1e-9)
        assertEquals(0.5, FtpTestProtocols.startGrade(275.0, physics), 1e-9)
        assertEquals("nie bergab", 0.0, FtpTestProtocols.startGrade(120.0, physics), 1e-9)
        assertEquals("nie steiler als 8 %", 8.0, FtpTestProtocols.startGrade(1500.0, physics), 1e-9)
    }

    @Test
    fun `Rampe - Einfahren, Stufen je Minute, offenes Ende, Ausfahren`() {
        val w = FtpTestProtocols.ramp(250)
        assertEquals(FtpTestKind.RAMP, w.ftpTest)
        val stages = w.steps.filter { it.testPhase == TestPhase.RAMP }
        assertEquals(300 to 125, w.steps.first().durationS to w.watts().first())
        assertEquals((100..620 step 20).toList(), stages.map { it.start!!.watts(250).toInt() })
        assertTrue(stages.all { it.durationS == 60 })
        assertEquals("nur die letzte Stufe bleibt stehen", listOf(stages.last()), w.steps.filter { it.openEnded })
        assertNull(w.totalDurationS)
        assertEquals("Stufe 1 · 100 W", stages.first().name)
        assertEquals(300 to 100, w.steps.last().durationS to w.watts().last())
        assertTrue("durchgehend ERG", w.steps.all { it.start != null && it.free == null && it.hrPlus == false })

        val custom = FtpTestProtocols.ramp(300, RampConfig(startW = 150, stepW = 25)).steps.filter { it.testPhase == TestPhase.RAMP }
        assertEquals(listOf(150, 175, 200), custom.take(3).map { it.start!!.watts(300).toInt() })
    }

    @Test
    fun `Rampe reicht auch bei zu niedrig hinterlegter FTP bis 600 W, ohne FTP faehrt man mit 100 W ein`() {
        fun top(ftp: Int) = FtpTestProtocols.ramp(ftp).steps.filter { it.testPhase == TestPhase.RAMP }.last().start!!.watts(ftp).toInt()
        assertEquals(600, top(120))
        assertEquals(1000, top(400))
        assertEquals(100.0, FtpTestProtocols.ramp(0).steps.first().start!!.watts(0), 1e-9)
    }

    @Test
    fun `Vorschau rechnet die All-outs mit der erwarteten Leistung`() {
        val stats = FtpTestProtocols.rpo(250).stats(250)
        assertEquals(48 * 60, stats.durationS)
        // 60 s · 500 W + 720 s · 275 W stecken in der Arbeit
        assertTrue(stats.workKj > 0.001 * (60 * 500 + 720 * 275 + 1470 * 100))
    }

    @Test
    fun `Test uebersteht das Speichern, eine geloeschte Quelle macht das Workout unlesbar statt falsch`() {
        val json = Json { ignoreUnknownKeys = true }
        val w = FtpTestProtocols.rpo(250)
        val text = json.encodeToString(Workout.serializer(), w)
        assertEquals(w, json.decodeFromString(Workout.serializer(), text))
        assertTrue(runCatching { json.decodeFromString(Workout.serializer(), text.replace("FTP_RPO", "ENTFALLEN")) }.isFailure)
    }
}
