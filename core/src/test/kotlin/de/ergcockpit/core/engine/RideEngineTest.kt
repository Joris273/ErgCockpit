package de.ergcockpit.core.engine

import com.garmin.fit.EventType
import de.ergcockpit.core.control.HrLimitSource
import de.ergcockpit.core.control.HrPlusConfig
import de.ergcockpit.core.control.LimiterState
import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.ecg.SnapshotReason
import de.ergcockpit.core.fit.DecodedFit
import de.ergcockpit.core.fit.FitExporter
import de.ergcockpit.core.fit.FitRrReader
import de.ergcockpit.core.dsp.robust.RobustDfa
import de.ergcockpit.core.protocol.AccFrame
import de.ergcockpit.core.protocol.EcgFrame
import de.ergcockpit.core.sim.SimArtifact
import de.ergcockpit.core.sim.SimHeart
import de.ergcockpit.core.sim.SimTrainer
import de.ergcockpit.core.workout.PlayerStatus
import de.ergcockpit.core.workout.RampTestGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Fährt eine Engine mit simuliertem Trainer und Pulsgurt in virtueller Zeit. */
private class SimRide(
    val engine: RideEngine,
    seed: Long = 7,
    ftpW: Int = 250,
    private val withEcg: Boolean = true,
) {
    val trainer = SimTrainer(seed)
    val heart = SimHeart(seed + 1, ftpW = ftpW.toDouble())
    var nowMs = 1_797_000_000_000L
    val results = ArrayList<TickResult>()
    val commands = ArrayList<Pair<Int, Int>>() // (Sekunde, Sollleistung)
    var heartConnected = true

    fun second(): TickResult {
        nowMs += 1000
        val t = trainer.step()
        engine.onTrainerData(TrainerData(nowMs, t.powerW, t.cadenceRpm, null))
        val h = heart.step(t.powerW.toDouble())
        if (heartConnected) {
            h.measurement?.let { engine.onHeartRate(HeartPacket(nowMs, it)) }
            if (withEcg && h.ecgUv.isNotEmpty()) engine.onEcg(EcgPacket(nowMs, EcgFrame(nowMs * 1_000_000L, h.ecgUv)))
        }
        val result = engine.tick(nowMs)
        result.targetCommandW?.let {
            trainer.targetW = it.toDouble()
            commands += results.size to it
        }
        results += result
        return result
    }

    fun run(seconds: Int) = repeat(seconds) { second() }
}

class RideEngineTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val athlete = AthleteProfile(ftpW = 250, lthr = 165, maxHr = 185)

    private fun enduranceWorkout() = Workout(
        id = "e2e", name = "Grundlage mit HR+", source = WorkoutSource.FILE_ZWO,
        steps = listOf(
            WorkoutStep("Einfahren", 300, PowerSpec.PercentFtp(50.0), kind = StepKind.WARMUP),
            WorkoutStep("Grundlage", 900, PowerSpec.PercentFtp(80.0), kind = StepKind.STEADY),
        ),
    )

    @Test
    fun `Ende zu Ende - simulierte Fahrt, HR+ greift, FIT-Datei wird korrekt dekodiert`() {
        val limit = 138
        val engine = RideEngine(
            enduranceWorkout(),
            EngineConfig(athlete = athlete, hrPlus = HrPlusConfig(limitBpm = limit), hrPlusEnabled = true),
        )
        val ride = SimRide(engine)
        engine.start()

        // Einfahren: Störungen dürfen nichts drosseln
        ride.run(150)
        ride.heart.inject(SimArtifact.SPIKE)
        ride.run(40)
        ride.heart.inject(SimArtifact.MISSED_BEAT)
        ride.run(110)
        assertEquals(1, engine.currentState().player!!.stepIndex)
        assertTrue("im Einfahren keine Drosselung", ride.results.take(300).all { it.state.hrReductionW == 0 })
        assertTrue("Spike wurde herausgefiltert", ride.results.any { r -> r.events.any { it is RideEvent.HrSpikeFiltered } })
        assertTrue(ride.results.any { r -> r.events.any { it is RideEvent.ArtifactsFiltered } })

        // Grundlage bei 200 W: die HF liefe über die Grenze, HR+ regelt ab
        ride.run(450)
        ride.heart.inject(SimArtifact.SPIKE)
        ride.run(450)
        val last = ride.results.last()
        assertEquals(PlayerStatus.FINISHED, last.state.status)
        assertTrue(last.events.contains(RideEvent.Finished))
        assertEquals(1200, engine.samples.size)

        val steady = ride.results.subList(300, 1200)
        val maxReduction = steady.maxOf { it.state.hrReductionW }
        assertTrue("HR+ hat gedrosselt ($maxReduction W)", maxReduction >= 6)
        assertTrue("nie unter den Floor von 120 W", ride.commands.filter { it.first >= 310 }.all { it.second >= 120 })
        assertTrue("nie über das Original-Soll", ride.commands.all { it.second <= 200 })
        val tailHr = steady.takeLast(300).mapNotNull { it.state.smoothedHr }
        assertTrue("HF am Ende an der Grenze (max ${tailHr.max()})", tailHr.max() <= limit + 2.0)
        assertTrue("und nicht unnötig weit darunter (min ${tailHr.min()})", tailHr.min() >= limit - 8.0)
        // Der Spike während der Drosselung verändert die Sollleistung nicht sprunghaft
        val steps = ride.commands.filter { it.first in 320..1199 }.zipWithNext().map { (a, b) -> b.second - a.second }
        assertTrue("nur kleine Schritte: $steps", steps.all { it in -5..3 })
        assertTrue(engine.hrPlusThrottledSeconds > 300)
        assertTrue(steady.any { it.state.hrPlusState == LimiterState.REDUCING })

        // Sanftanlauf: die ersten Kommandos blenden von 50 % ein
        assertEquals(63, ride.commands[0].second) // 125 W · 0,5
        assertEquals(125, ride.commands.first { it.first >= 5 }.second)

        // R-R roh und vollständig, Artefakte nur markiert
        assertEquals(engine.totalBeats, engine.beats.size)
        assertTrue(engine.totalArtifacts >= 3)
        assertEquals(engine.totalArtifacts, engine.beats.count { it.isArtifact })
        assertTrue(engine.beats.zipWithNext().all { (a, b) -> b.timeMs >= a.timeMs })

        // DFA a1: live final nachgetragen, nach dem Füllen des Fensters vorhanden und unter Belastung niedriger
        val alphaWarmup = engine.samples.subList(150, 300).mapNotNull { it.alpha1 }
        val alphaSteady = engine.samples.subList(600, 1000).mapNotNull { it.alpha1 }
        assertTrue(engine.samples.take(100).all { it.alpha1 == null })
        assertTrue("${alphaWarmup.size} / ${alphaSteady.size}", alphaWarmup.size > 100 && alphaSteady.size > 300)
        assertTrue("locker ${alphaWarmup.average()}, belastet ${alphaSteady.average()}", alphaWarmup.average() > alphaSteady.average() + 0.1)
        assertTrue(engine.samples.take(1000).drop(150).all { it.alpha1Quality != null })
        assertNotNull("vorläufiger Wert live", last.state.alpha1Quality)
        // live nachgetragene Werte gleichen der Vollrechnung nach der Fahrt
        val final = Alpha1Final.apply(engine.samples, engine.beats)
        val liveDone = engine.samples.indexOfLast { it.alpha1Quality != null }
        assertTrue("final bis ${liveDone}", liveDone in 1000..1190)
        for (i in 0..liveDone) {
            assertEquals("Sample $i", final[i].alpha1Quality, engine.samples[i].alpha1Quality)
            assertEquals("Sample $i", final[i].alpha1, engine.samples[i].alpha1)
        }
        // Fahrten der neuen Auswertung gelten nicht als alt; eine alte (α1 ohne Qualität) wird erkannt
        // und ist nach der Neuberechnung keine alte mehr (die App rechnet sie also genau einmal neu)
        assertFalse(Alpha1Final.isLegacy(engine.samples, engine.beats))
        val legacy = engine.samples.map { it.copy(alpha1Quality = null, alpha1 = it.alpha1?.let { a -> a + 0.3 }) }
        assertTrue(Alpha1Final.isLegacy(legacy, engine.beats))
        assertFalse("ohne Schläge nichts neu zu rechnen", Alpha1Final.isLegacy(legacy, emptyList()))
        val upgraded = Alpha1Final.apply(legacy, engine.beats)
        assertEquals(final, upgraded)
        assertFalse(Alpha1Final.isLegacy(upgraded, engine.beats))
        assertFalse("ohne α1 nichts neu zu rechnen", Alpha1Final.isLegacy(legacy.map { it.copy(alpha1 = null) }, engine.beats))

        // EKG-Ausschnitte: gespeichert, zehn Sekunden lang, begrenzt
        assertTrue(engine.snapshots.isNotEmpty() && engine.snapshots.size <= 6)
        assertTrue(engine.snapshots.all { it.samplesUv.size in 1290..1310 })
        assertTrue(engine.snapshots.any { it.reason == SnapshotReason.RR_ARTIFACT || it.reason == SnapshotReason.HR_JUMP })
        assertNotNull(engine.snapshots.first().powerW)

        // Runden und Kennzahlen
        assertEquals(listOf("Einfahren", "Grundlage"), engine.laps.map { it.name })
        assertEquals(300, engine.laps[1].startSampleIndex)
        assertNotNull(last.state.normalizedPowerW)
        assertNotNull(last.state.decouplingPct)
        assertTrue(last.state.distanceKm in 7.0..12.0)
        assertTrue(last.state.tss!! > 8.0)

        // FIT-Datei
        val file = temp.newFile("e2e.fit")
        FitExporter.write(file, engine.export())
        // Für die Gegenprobe mit einem fremden Decoder lässt sich die Datei herauskopieren.
        System.getenv("ERGCOCKPIT_FIT_COPY")?.takeIf { it.isNotBlank() }?.let { file.copyTo(java.io.File(it), overwrite = true) }
        val fit = DecodedFit(file)
        assertTrue(fit.integrityOk)
        // Kommandozeile (liest die hrv-Nachrichten der Datei) und App-Vollrechnung liefern dieselben Fenster
        val cli = RobustDfa.analyse(FitRrReader.read(file)).windows
        assertEquals(Alpha1Final.windows(engine.beats, engine.samples).map { it.window }, cli)
        assertTrue(cli.size > 200)
        assertEquals("Record bei t = 0 und je Sekunde", 1201, fit.records.size)
        assertEquals(1200L, fit.records.last().timestamp.timestamp - fit.records.first().timestamp.timestamp)
        assertEquals(engine.beats.count { it.rrMs > 0 }, fit.hrv.sumOf { it.numTime })
        assertEquals(2, fit.laps.size)
        assertEquals(300f, fit.laps[0].totalTimerTime)
        assertTrue(fit.records.count { fit.developerValue(it, "Alpha1") != null } > 800)
        assertTrue(fit.records.all { it.positionLat == null })
        val distances = fit.records.map { it.distance }
        assertTrue(distances.zipWithNext().all { (a, b) -> b >= a })
        val session = fit.sessions.single()
        assertEquals(1200f, session.totalTimerTime)
        assertEquals(last.state.distanceKm * 1000.0, session.totalDistance.toDouble(), 1.0)
        assertTrue(session.avgPower in 160..185)
        assertTrue(session.avgHeartRate in 110..140)
    }

    @Test
    fun `gleiche Startwerte ergeben bitgleiche Aufzeichnung`() {
        fun run(): List<RideSample> {
            val engine = RideEngine(enduranceWorkout(), EngineConfig(athlete, hrPlus = HrPlusConfig(limitBpm = 138), hrPlusEnabled = true))
            val ride = SimRide(engine, seed = 21)
            engine.start()
            ride.run(600)
            return engine.samples.toList()
        }
        assertEquals(run(), run())
    }

    @Test
    fun `Pause erzeugt keine Samples und erscheint in der FIT-Datei als Timer-Stopp`() {
        val engine = RideEngine(enduranceWorkout(), EngineConfig(athlete))
        val ride = SimRide(engine, withEcg = false)
        assertNull("vor dem Start wird nichts aufgezeichnet", ride.second().sample)
        engine.start()
        ride.run(60)
        engine.pause()
        val paused = (1..45).map { ride.second() }
        assertTrue(paused.all { it.sample == null && it.targetCommandW == null })
        assertEquals(PlayerStatus.PAUSED, paused.last().state.status)
        engine.resume()
        ride.run(60)
        assertEquals(120, engine.samples.size)
        assertEquals(46_000L, engine.samples[60].timeMs - engine.samples[59].timeMs)
        // Nach der Pause wieder Sanftanlauf
        val afterResume = ride.commands.first { it.first > 106 }
        assertTrue("Einblenden nach der Pause (${afterResume.second} W)", afterResume.second < 110)

        val file = temp.newFile("pause.fit")
        FitExporter.write(file, engine.export())
        val fit = DecodedFit(file)
        assertEquals(
            listOf(EventType.START, EventType.STOP_ALL, EventType.START, EventType.STOP_ALL),
            fit.events.map { it.eventType },
        )
        assertEquals(120f, fit.sessions.single().totalTimerTime)
        assertEquals(165f, fit.sessions.single().totalElapsedTime)
    }

    @Test
    fun `Ereignismarken nur in der gestarteten Fahrt, Metronom wechselt an und aus`() {
        val engine = RideEngine(enduranceWorkout(), EngineConfig(athlete))
        val ride = SimRide(engine, withEcg = false)
        ride.run(5)
        assertNull("vor dem Start keine Marke", engine.mark(MarkerKind.SIGH, 1L))
        engine.start()
        ride.run(30)
        assertNotNull(engine.mark(MarkerKind.SIGH, 2L))
        assertEquals(MarkerKind.METRONOME_ON, engine.metronomeToggle)
        engine.mark(engine.metronomeToggle, 3L)
        assertTrue(engine.currentState().metronomeOn)
        assertEquals(MarkerKind.METRONOME_OFF, engine.metronomeToggle)
        engine.pause()
        assertNotNull("auch in der Pause", engine.mark(MarkerKind.DRINK, 4L))
        engine.mark(engine.metronomeToggle, 5L)
        assertEquals(
            listOf(MarkerKind.SIGH, MarkerKind.METRONOME_ON, MarkerKind.DRINK, MarkerKind.METRONOME_OFF),
            engine.markers.map { it.kind },
        )
        assertEquals(listOf(2L, 3L, 4L, 5L), engine.markers.map { it.timeMs })
        assertEquals(4, engine.currentState().markerCount)
        assertEquals(engine.markers, engine.export().markers)
    }

    @Test
    fun `Atmung - R-R-Schaetzung, wenn die Bewegung keine liefert, Anzeige haelt 15 s`() {
        val engine = RideEngine(enduranceWorkout(), EngineConfig(athlete))
        val ride = SimRide(engine, withEcg = false)
        // Gurt liefert Beschleunigung, aber ohne Atembewegung (wie beim Treten, wenn jedes Fenster verworfen wird).
        // Bis 1b38c58 schaltete schon der Beschleunigungsstrom die R-R-Schätzung ab: dann gab es gar keinen Wert.
        var withAcc = true
        fun second() {
            val t = ride.nowMs + 1000
            if (withAcc) engine.onAcc(AccPacket(t, AccFrame(t * 1_000_000L, IntArray(50), IntArray(50) { 1000 }, IntArray(50)), 50))
            ride.second()
        }
        engine.start()
        val shown = ArrayList<Double?>()
        repeat(400) {
            second()
            shown += engine.currentState().respirationRate
            assertFalse(engine.currentState().respirationFromMotion)
        }
        // Die Aufzeichnung (und damit die FIT-Datei) trägt die R-R-Schätzung, wo sie gültig ist (der Simulator
        // liefert sie lückenhaft); vorher war es hier kein einziger Wert.
        val samples = engine.samples
        assertEquals(400, samples.size)
        assertTrue(samples.count { it.respiration != null } > 30)
        // Anzeige je Sekunde = letzter gültiger Wert der letzten 15 s, sonst „–“
        var held = 0
        var dash = 0
        for (i in samples.indices) {
            val last = (i downTo 0).firstOrNull { samples[it].respiration != null }
            val expected = last?.takeIf { samples[i].timeMs - samples[it].timeMs <= 15_000 }?.let { samples[it].respiration }
            assertEquals("Sekunde $i", expected, shown[i])
            if (samples[i].respiration == null && expected != null) held++
            if (expected == null && last != null) dash++
        }
        assertTrue("Lücken werden überbrückt ($held)", held > 0)
        assertTrue("lange Lücken zeigen „–“ ($dash)", dash > 0)

        // Gurt weg: nach mehr als 15 s ohne gültigen Wert „–“
        ride.heartConnected = false
        withAcc = false
        repeat(30) { second() }
        assertNull(engine.currentState().respirationRate)
    }

    @Test
    fun `R-R-Intervalle werden nur waehrend der laufenden Fahrt aufgezeichnet`() {
        val engine = RideEngine(enduranceWorkout(), EngineConfig(athlete))
        val ride = SimRide(engine, withEcg = false)
        ride.run(90) // Workout geladen, noch nicht gestartet
        assertTrue("die Auswertung läuft schon vor dem Start", engine.totalBeats > 60)
        assertTrue("vor dem Start wird kein Schlag aufgezeichnet", engine.beats.isEmpty())

        engine.start()
        ride.run(60)
        val beforePause = engine.beats.size
        assertTrue(beforePause > 40)
        engine.pause()
        val paused = (1..45).map { ride.second() }
        assertEquals("in der Pause kommt nichts dazu", beforePause, engine.beats.size)
        assertTrue(paused.all { it.newBeats.isEmpty() })
        engine.resume()
        ride.run(60)

        // Die Summe der aufgezeichneten Intervalle entspricht der Fahrzeit, nicht der Wanduhr
        assertEquals(120.0, engine.beats.sumOf { it.rrMs } / 1000.0, 4.0)
        assertTrue(engine.beats.all { it.timeMs >= engine.samples.first().timeMs - 1000 })
        assertTrue("die Auswertung zählt weiter alle Schläge", engine.totalBeats > engine.beats.size + 100)
    }

    @Test
    fun `Intervallwechsel - volles Soll in derselben Sekunde, kein Einblenden`() {
        val workout = Workout(
            id = "ou", name = "Over-Under", source = WorkoutSource.FILE_ZWO,
            steps = listOf(
                WorkoutStep("Einfahren", 60, PowerSpec.PercentFtp(50.0), kind = StepKind.WARMUP),
                WorkoutStep("Under", 120, PowerSpec.PercentFtp(90.0), kind = StepKind.STEADY),
                WorkoutStep("Over", 60, PowerSpec.PercentFtp(104.0), kind = StepKind.STEADY),
                WorkoutStep("Pause", 60, PowerSpec.PercentFtp(50.0), kind = StepKind.RECOVERY),
            ),
        )
        val engine = RideEngine(workout, EngineConfig(athlete))
        val ride = SimRide(engine, withEcg = false)
        engine.start()
        ride.run(250)
        fun commandAt(stepIndex: Int): Pair<Int, Int> {
            val second = ride.results.indexOfFirst { it.state.player!!.stepIndex == stepIndex }
            return second to ride.results[second].targetCommandW!!
        }
        // Das Kommando geht in der Sekunde des Wechsels hinaus und trägt sofort die volle Leistung
        val under = commandAt(1)
        val over = commandAt(2)
        val rest = commandAt(3)
        assertEquals(225, under.second)
        assertEquals(260, over.second)
        // Das Over-Intervall dauert genau eine Minute, und in jeder Sekunde davon liegt das volle Soll an
        assertEquals(60, rest.first - over.first)
        assertEquals(120, over.first - under.first)
        assertTrue(ride.results.subList(over.first, rest.first).all { it.state.targetW == 260 })
        // auch die Entlastung kommt ohne Verzögerung
        assertEquals(125, rest.second)
    }

    @Test
    fun `Bedienung - Springen, Verlaengern, Bias, manuelle Runde, HR+-Grenze`() {
        val engine = RideEngine(enduranceWorkout(), EngineConfig(athlete, hrPlus = HrPlusConfig(limitBpm = 150)))
        val ride = SimRide(engine, withEcg = false)
        engine.start()
        ride.run(30)
        engine.lap()
        ride.run(30)
        engine.adjustStep(60)
        assertEquals(360, ride.second().state.player!!.stepDurationS)
        engine.adjustBiasPercent(4.0)
        engine.adjustBiasWatts(5.0)
        ride.run(10)
        assertEquals(135, engine.currentState().baseTargetW) // 125 · 1,04 + 5
        assertEquals(135, engine.currentState().targetW)

        engine.skipForward()
        val afterSkip = ride.second()
        assertEquals(1, afterSkip.state.player!!.stepIndex)
        // kein Sanftanlauf nach einem Sprung: sofort das volle Soll des neuen Schritts (200 · 1,04 + 5)
        assertEquals(213, afterSkip.targetCommandW)
        assertTrue(ride.results.any { r -> r.events.any { it is RideEvent.StepStarted && it.manual } })
        assertEquals(listOf(false, true, false), engine.laps.map { it.manual })
        assertEquals(listOf(0, 30, 71), engine.laps.map { it.startSampleIndex })

        // HR+ einschalten und Grenze live verstellen
        assertFalse(afterSkip.state.hrPlusEnabled)
        assertEquals(LimiterState.OFF, afterSkip.state.hrPlusState)
        engine.updateConfig { it.copy(hrPlusEnabled = true, hrPlus = it.hrPlus.copy(limitBpm = it.hrPlus.limitBpm - 1)) }
        val on = ride.second().state
        assertTrue(on.hrPlusEnabled && on.hrPlusActive)
        assertEquals(149, on.hrLimitBpm)

        engine.stop()
        assertEquals(PlayerStatus.FINISHED, ride.second().state.status)
    }

    @Test
    fun `Stufentest - HR+ bleibt aus, freies ERG verstellt die Leistung direkt`() {
        val ramp = RideEngine(
            RampTestGenerator.generate(250),
            EngineConfig(athlete, hrPlus = HrPlusConfig(limitBpm = 90), hrPlusEnabled = true),
        )
        val ride = SimRide(ramp, withEcg = false)
        ramp.start()
        ride.run(1000) // 10 min Einfahren, erste Stufe 6 min, dann 40 s in der zweiten
        assertTrue("im Stufentest ist HR+ je Schritt abgeschaltet", ride.results.all { it.state.hrReductionW == 0 })
        assertFalse(ride.results.last().state.hrPlusActive)
        assertEquals(150, ride.results.last().state.targetW) // zweite Stufe: 130 + 20 W

        val free = RideEngine(RampTestGenerator.freeErg(150), EngineConfig(athlete))
        val freeRide = SimRide(free, withEcg = false)
        free.start()
        freeRide.run(20)
        assertEquals(150, free.currentState().targetW)
        free.adjustBiasWatts(5.0)
        free.adjustBiasWatts(5.0)
        freeRide.run(2)
        assertEquals(160, free.currentState().targetW)
        assertNull(free.currentState().player!!.totalRemainingS)
    }

    @Test
    fun `Sensorausfall - Aufzeichnung laeuft weiter, Regler friert ein`() {
        val engine = RideEngine(
            enduranceWorkout(),
            EngineConfig(athlete, hrPlus = HrPlusConfig(limitBpm = 120), hrPlusEnabled = true),
        )
        val ride = SimRide(engine, withEcg = false)
        engine.start()
        ride.run(300)
        ride.run(240)
        val reduced = engine.currentState().hrReductionW
        assertTrue(reduced > 0)

        ride.heartConnected = false
        ride.run(120)
        val lost = engine.currentState()
        assertFalse(lost.heartFresh)
        assertNull(lost.heartRate)
        assertEquals("Drosselung eingefroren", reduced, lost.hrReductionW)
        assertEquals(LimiterState.FROZEN, lost.hrPlusState)
        assertEquals(660, engine.samples.size)
        assertTrue(engine.samples.takeLast(100).all { it.heartRate == null && it.powerW != null })

        ride.heartConnected = true
        ride.run(30)
        assertTrue(engine.currentState().heartFresh)
        assertNotNull(engine.currentState().heartRate)
    }

    @Test
    fun `Entkopplungs-Hinweis nach einem stabilen Grundlagenblock`() {
        val workout = Workout(
            id = "dec", name = "Lang", source = WorkoutSource.FILE_ZWO,
            steps = listOf(
                WorkoutStep("Grundlage", 1500, PowerSpec.PercentFtp(65.0)),
                WorkoutStep("Ausfahren", 60, PowerSpec.PercentFtp(40.0), kind = StepKind.COOLDOWN),
            ),
        )
        val engine = RideEngine(workout, EngineConfig(athlete))
        val ride = SimRide(engine, withEcg = false)
        engine.start()
        ride.run(1560)
        val hints = ride.results.flatMap { it.events }.filterIsInstance<RideEvent.DecouplingHint>()
        assertEquals(1, hints.size)
        assertEquals("Grundlage", hints.single().stepName)
        // Das Einschwingen der HF zählt nicht mehr mit (erste 5 min), übrig bleibt die leichte Drift des Simulators
        assertTrue("Entkopplung ${hints.single().percent}", hints.single().percent in 0.05..3.0)
    }

    @Test
    fun `Live-Entkopplung zaehlt nur den gleichmaessigen Block`() {
        val workout = Workout(
            id = "dec2", name = "Mit Ein- und Ausfahren", source = WorkoutSource.FILE_ZWO,
            steps = listOf(
                WorkoutStep("Einfahren", 600, PowerSpec.Watts(100.0), kind = StepKind.WARMUP),
                WorkoutStep("Grundlage", 1500, PowerSpec.Watts(180.0)),
                WorkoutStep("Ausfahren", 600, PowerSpec.Watts(90.0), kind = StepKind.COOLDOWN),
            ),
        )
        val engine = RideEngine(workout, EngineConfig(athlete))
        engine.start()
        var nowMs = 1_797_000_000_000L
        val results = ArrayList<TickResult>()
        repeat(2700) { s ->
            nowMs += 1000
            // im Block konstanter Puls (Entkopplung 0), in dessen ersten 5 min noch einschwingend
            val (watts, bpm) = when {
                s < 600 -> 100 to 100
                s < 900 -> 180 to 100 + (s - 600) / 10
                s < 2100 -> 180 to 130
                else -> 90 to 115
            }
            engine.onTrainerData(TrainerData(nowMs, watts, 90.0, null))
            engine.onHeartRate(HeartPacket(nowMs, de.ergcockpit.core.protocol.HeartRateMeasurement(bpm, null, null, listOf(60_000.0 / bpm))))
            results += engine.tick(nowMs)
        }
        assertNull("beim Einfahren kein Wert", results[1000].state.decouplingPct)
        assertNull("zu kurzer Block", results[600 + 300 + 550].state.decouplingPct)
        assertEquals("im Block", 0.0, results[2095].state.decouplingPct!!, 0.2)
        assertEquals("Ausfahren ändert nichts mehr", 0.0, results.last().state.decouplingPct!!, 0.2)
        val hint = results.flatMap { it.events }.filterIsInstance<RideEvent.DecouplingHint>().single()
        assertEquals("Hinweis und Anzeige stimmen überein", hint.percent, results.last().state.decouplingPct!!, 1e-9)
    }

    @Test
    fun `M9 nach einem Trainer-Funkloch blendet das Soll neu ein`() {
        val workout = Workout(
            id = "m9", name = "Konstant", source = WorkoutSource.FILE_ZWO,
            steps = listOf(WorkoutStep("Hart", 900, PowerSpec.Watts(300.0))),
        )
        val engine = RideEngine(workout, EngineConfig(athlete))
        engine.start()
        var nowMs = 1_797_000_000_000L
        val results = ArrayList<TickResult>()
        repeat(200) { s ->
            nowMs += 1000
            // 20 s ohne Trainerdaten (Verbindung neu aufgebaut), danach wieder jede Sekunde
            if (s !in 100 until 120) engine.onTrainerData(TrainerData(nowMs, 300, 90.0, null))
            results += engine.tick(nowMs)
        }
        assertEquals("vor der Lücke volles Soll", 300, results.subList(30, 100).mapNotNull { it.targetCommandW }.last())
        val after = results.subList(120, 130)
        assertTrue("Sanftanlauf aktiv", after.first().state.softStartActive)
        val firstCommand = after.firstNotNullOf { it.targetCommandW }
        assertEquals("startet bei der Hälfte", 150, firstCommand)
        assertEquals("nach 5 s wieder voll", 300, results.subList(125, 200).mapNotNull { it.targetCommandW }.last())
    }

    @Test
    fun `M9 nach einer Pause vergleicht der Alpha-Trend nicht mit Werten von vor der Pause`() {
        val workout = Workout(
            id = "m9b", name = "Trend", source = WorkoutSource.FILE_ZWO,
            steps = listOf(
                WorkoutStep("Locker", 600, PowerSpec.PercentFtp(50.0)),
                WorkoutStep("Hart", 900, PowerSpec.PercentFtp(95.0)),
            ),
        )
        val engine = RideEngine(workout, EngineConfig(athlete))
        val ride = SimRide(engine, withEcg = false)
        engine.start()
        ride.run(780)
        engine.pause()
        ride.run(600)
        engine.resume()
        // die ersten 30 s nach der Pause reichen nicht für einen Trend aus neuen Werten (7 Werte im 5-s-Takt)
        val trends = (1..30).map { ride.second().state.alpha1Trend }
        assertTrue("Trend nach der Pause: $trends", trends.all { it == 0 })
    }

    @Test
    fun `H4 fehlende Trainerleistung zaehlt in der Entkopplung nicht als 0 W`() {
        val workout = Workout(
            id = "dec0", name = "Konstant", source = WorkoutSource.FILE_ZWO,
            steps = listOf(
                WorkoutStep("Grundlage", 1200, PowerSpec.Watts(200.0)),
                WorkoutStep("Ausfahren", 30, PowerSpec.Watts(100.0), kind = StepKind.COOLDOWN),
            ),
        )
        val engine = RideEngine(workout, EngineConfig(athlete))
        engine.start()
        var nowMs = 1_797_000_000_000L
        val results = ArrayList<TickResult>()
        repeat(1230) { s ->
            nowMs += 1000
            // 60 s Funkloch des Trainers in der zweiten Hälfte, Puls und Leistung sonst völlig konstant
            if (s !in 900 until 960) engine.onTrainerData(TrainerData(nowMs, 200, 90.0, null))
            engine.onHeartRate(HeartPacket(nowMs, de.ergcockpit.core.protocol.HeartRateMeasurement(140, null, null, listOf(428.0))))
            results += engine.tick(nowMs)
        }
        assertTrue("Lücke angekommen", engine.samples.subList(910, 955).all { it.powerW == null })
        val live = results[1199].state.decouplingPct
        assertNotNull(live)
        assertEquals("live", 0.0, live!!, 0.5)
        val hint = results.flatMap { it.events }.filterIsInstance<RideEvent.DecouplingHint>().singleOrNull()
        assertNotNull(hint)
        assertEquals("Hinweis am Blockende", 0.0, hint!!.percent, 0.5)
    }

    @Test
    fun `Lastwechsel werden mit ihrer Richtung angekuendigt - auch das Ende des Workouts`() {
        val workout = Workout(
            id = "cue", name = "Lastwechsel", source = WorkoutSource.FILE_ZWO,
            steps = listOf(
                WorkoutStep("Locker", 20, PowerSpec.PercentFtp(50.0)),
                WorkoutStep("Hart", 20, PowerSpec.PercentFtp(100.0)),
                WorkoutStep("Fast gleich", 20, PowerSpec.PercentFtp(98.0)),
                WorkoutStep("Aus", 20, PowerSpec.PercentFtp(50.0)),
            ),
        )
        val engine = RideEngine(workout, EngineConfig(athlete))
        val ride = SimRide(engine, withEcg = false)
        engine.start()
        ride.run(82)
        val events = ride.results.flatMap { it.events }

        val starts = events.filterIsInstance<RideEvent.StepStarted>()
        assertEquals(
            "Start bringt Last, dann mehr Last, kaum Unterschied, Last weg",
            listOf(LoadChange.UP, LoadChange.UP, LoadChange.SAME, LoadChange.DOWN),
            starts.map { it.change },
        )

        val countdowns = events.filterIsInstance<RideEvent.Countdown>().chunked(5)
        assertEquals(4, countdowns.size)
        assertTrue(countdowns.all { block -> block.map { it.secondsLeft } == listOf(5, 4, 3, 2, 1) })
        assertTrue("innerhalb eines Countdowns bleibt die Richtung gleich", countdowns.all { block -> block.all { it.change == block.first().change } })
        assertEquals(
            listOf(LoadChange.UP, LoadChange.SAME, LoadChange.DOWN, LoadChange.END),
            countdowns.map { it.first().change },
        )
        assertTrue(events.contains(RideEvent.Finished))
    }

    @Test
    fun `Richtung eines Lastwechsels - kleine Unterschiede zaehlen nicht`() {
        assertEquals(LoadChange.UP, LoadChange.between(150.0, 250.0))
        assertEquals(LoadChange.DOWN, LoadChange.between(250.0, 150.0))
        assertEquals(LoadChange.SAME, LoadChange.between(250.0, 258.0))
        assertEquals(LoadChange.SAME, LoadChange.between(100.0, 109.0))
        assertEquals(LoadChange.UP, LoadChange.between(100.0, 111.0))
        assertEquals("5 % von 400 W sind 20 W", LoadChange.SAME, LoadChange.between(400.0, 382.0))
        assertEquals(LoadChange.DOWN, LoadChange.between(400.0, 378.0))
        // Wechsel zwischen ERG-Ziel und freier Fahrt
        assertEquals(LoadChange.UP, LoadChange.between(null, 200.0))
        assertEquals(LoadChange.DOWN, LoadChange.between(200.0, null))
        assertEquals(LoadChange.SAME, LoadChange.between(null, null))
    }

    private val zoneAthlete = AthleteProfile(
        ftpW = 250, lthr = 165, maxHr = 185,
        powerZoneUpperPct = listOf(55, 75, 90, 105, 120, 150, 999),
        hrZoneUpperBpm = listOf(132, 147, 153, 163, 168, 173, 185),
    )

    @Test
    fun `Zonen-Automatik - die HR+-Grenze folgt der Leistungszone des Schritts`() {
        val workout = Workout(
            id = "zone", name = "Zonen", source = WorkoutSource.FILE_ZWO,
            steps = listOf(
                WorkoutStep("Locker", 30, PowerSpec.PercentFtp(50.0)),
                WorkoutStep("Grundlage", 30, PowerSpec.PercentFtp(70.0)),
                WorkoutStep("Schwelle", 30, PowerSpec.PercentFtp(100.0)),
                WorkoutStep("Sprint", 30, PowerSpec.PercentFtp(130.0)),
                WorkoutStep("Vorgabe", 30, PowerSpec.PercentFtp(70.0), hrHighBpm = 140),
            ),
        )
        val engine = RideEngine(
            workout,
            EngineConfig(
                zoneAthlete, hrPlus = HrPlusConfig(limitBpm = 120), hrPlusEnabled = true,
                useWorkoutHrAsLimit = true, hrLimitFromZone = true, hrLimitOffsetBpm = 2,
            ),
        )
        val ride = SimRide(engine, withEcg = false)
        engine.start()

        ride.run(15)
        var s = engine.currentState()
        assertEquals(HrLimitSource.ZONE, s.hrLimitSource)
        assertEquals(1, s.hrLimitZone)
        assertEquals("Z1-Grenze plus Korrektur", 134, s.hrLimitBpm)
        assertTrue(s.hrPlusActive)

        ride.run(30)
        s = engine.currentState()
        assertEquals(2, s.hrLimitZone)
        assertEquals(149, s.hrLimitBpm)

        ride.run(30)
        s = engine.currentState()
        assertEquals("an der Schwelle gilt Z5a", 5, s.hrLimitZone)
        assertEquals(170, s.hrLimitBpm)

        ride.run(30)
        s = engine.currentState()
        assertEquals(HrLimitSource.NO_LIMIT, s.hrLimitSource)
        assertNull(s.hrLimitZone)
        assertFalse("oberhalb VO2max ruht HR+", s.hrPlusActive)
        assertEquals(0, s.hrReductionW)
        assertEquals(325, s.targetW)

        ride.run(30)
        s = engine.currentState()
        assertEquals("HF-Vorgabe des Schritts geht vor", HrLimitSource.WORKOUT, s.hrLimitSource)
        assertEquals(142, s.hrLimitBpm)
        assertTrue(s.hrPlusActive)

        // Korrektur und Automatik lassen sich während der Fahrt ändern
        engine.updateConfig { it.copy(hrLimitFromZone = false, useWorkoutHrAsLimit = false) }
        ride.run(2)
        s = engine.currentState()
        assertEquals(HrLimitSource.MANUAL, s.hrLimitSource)
        assertEquals("feste Grenze ohne Korrektur", 120, s.hrLimitBpm)
    }

    @Test
    fun `Zonen-Automatik - angehoben wird nur bis zum oberen Rand der Leistungszone`() {
        // Hohe Schwellen-HF: Die simulierte Herzfrequenz bleibt weit unter der Z2-Grenze
        val strong = AthleteProfile(ftpW = 250, lthr = 195, maxHr = 215)
        val workout = Workout(
            id = "boost", name = "Grundlage", source = WorkoutSource.FILE_ZWO,
            steps = listOf(WorkoutStep("Grundlage", 900, PowerSpec.PercentFtp(70.0))),
        )
        val engine = RideEngine(
            workout,
            EngineConfig(
                strong, hrPlus = HrPlusConfig(limitBpm = 120, boostCeilingW = 250.0), hrPlusEnabled = true,
                hrLimitFromZone = true,
            ),
        )
        val ride = SimRide(engine, withEcg = false)
        engine.start()
        ride.run(600)
        val s = engine.currentState()
        assertEquals(HrLimitSource.ZONE, s.hrLimitSource)
        assertEquals(174, s.hrLimitBpm) // 89 % von 195
        assertTrue("HF ${s.heartRate} unter der Grenze", (s.heartRate ?: 999) < 170)
        // Soll 175 W, Zone 2 endet bei 187,5 W – nicht erst bei der allgemeinen Obergrenze von 250 W
        assertTrue("Ziel ${s.targetW}", s.targetW in 187..188)
        assertEquals(LimiterState.AT_CEILING, s.hrPlusState)
        assertTrue(ride.commands.all { it.second <= 188 })
    }

    @Test
    fun `HR+ ruht in Erholungsabschnitten - dort gilt die reine ERG-Leistung`() {
        val workout = Workout(
            id = "rest", name = "Intervall", source = WorkoutSource.FILE_ZWO,
            steps = listOf(
                WorkoutStep("Belastung", 600, PowerSpec.PercentFtp(85.0)),
                WorkoutStep("Erholung", 300, PowerSpec.PercentFtp(50.0)),
                WorkoutStep("Belastung 2", 120, PowerSpec.PercentFtp(85.0)),
            ),
        )
        fun engine(rest: Boolean) = RideEngine(
            workout,
            EngineConfig(
                athlete, hrPlus = HrPlusConfig(limitBpm = 120, boostCeilingW = 250.0), hrPlusEnabled = true,
                hrPlusRestInRecovery = rest,
            ),
        )

        val resting = engine(rest = true)
        val ride = SimRide(resting, withEcg = false)
        resting.start()
        ride.run(590)
        assertTrue("in der Belastung wird gedrosselt", resting.currentState().hrReductionW > 0)
        assertEquals(HrLimitSource.MANUAL, resting.currentState().hrLimitSource)

        ride.run(300)
        val s = resting.currentState()
        assertEquals(HrLimitSource.RECOVERY, s.hrLimitSource)
        assertFalse(s.hrPlusActive)
        assertEquals(LimiterState.OFF, s.hrPlusState)
        assertEquals(0, s.hrReductionW)
        assertEquals(125, s.targetW)
        // in der ganzen Erholung (nach dem Sanftanlauf) wird genau das Workout-Soll gefahren
        assertTrue(ride.commands.filter { it.first in 615 until 900 }.all { it.second == 125 })

        ride.run(30)
        assertEquals(HrLimitSource.MANUAL, resting.currentState().hrLimitSource)
        assertTrue(resting.currentState().hrPlusActive)

        // Gegenprobe ohne die Ruhe-Regel: HR+ greift auch in der Erholung ein
        val regulating = engine(rest = false)
        val ride2 = SimRide(regulating, withEcg = false)
        regulating.start()
        ride2.run(900)
        assertEquals(HrLimitSource.MANUAL, regulating.currentState().hrLimitSource)
        assertTrue(regulating.currentState().hrPlusActive)
        assertTrue(ride2.commands.filter { it.first in 615 until 900 }.any { it.second != 125 })
    }
}
