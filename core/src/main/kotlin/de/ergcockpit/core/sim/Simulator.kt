package de.ergcockpit.core.sim

import de.ergcockpit.core.physics.PhysicsParams
import de.ergcockpit.core.protocol.HeartRateMeasurement
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Messwerte des simulierten Trainers für eine Sekunde. */
data class SimTrainerOutput(val powerW: Int, val cadenceRpm: Double, val speedKmh: Double)

/** Gang des simulierten Rads. */
data class SimGear(val chainring: Int, val sprocket: Int) {
    /** Weg je Kurbelumdrehung in m bei 2,10 m Radumfang */
    val developmentM: Double get() = 2.10 * chainring / sprocket

    override fun toString() = "$chainring×$sprocket"

    companion object {
        /** 1×12-Schaltung, vom schwersten zum leichtesten Gang */
        val ALL: List<SimGear> = listOf(10, 11, 12, 14, 16, 18, 21, 24, 28, 32, 37, 44).map { SimGear(42, it) }
        val DEFAULT = SimGear(42, 16)
    }
}

/**
 * Simulierter Smarttrainer. Im ERG-Modus folgt die Leistung der Vorgabe mit Totzeit und Verzögerung erster Ordnung
 * (zusammen etwa 3–5 s bis zum neuen Wert) und leichtem Rauschen. In der freien Fahrt ergibt sie sich wie am echten Gerät
 * aus Gang, Trittfrequenz und Steigung.
 */
class SimTrainer(seed: Long = 1L, private val deadTimeS: Int = 1, private val tauS: Double = 1.2) {
    private val random = Random(seed)
    private val delay = ArrayDeque<Double>()
    private var power = 0.0
    private var cadence = ROLLING_RPM

    /** Vorgabe im ERG-Modus; `null` = freie Fahrt mit [freeRidePowerW] */
    var targetW: Double? = null

    /** Leistung des „Fahrers“ ohne ERG-Vorgabe */
    var freeRidePowerW: Double = ROLLING_POWER_W

    /** eingelegter Gang, wirksam nur in der freien Fahrt gegen eine Steigung */
    var gear: SimGear = SimGear.DEFAULT

    /** Steigung der freien Fahrt; `null` im ERG-Modus und nach der Freigabe */
    private var climbPct: Double? = null
    private var climbS = 0.0

    /** Trainer freigegeben: Der Fahrer rollt locker weiter. */
    fun roll() {
        targetW = null
        climbPct = null
        freeRidePowerW = ROLLING_POWER_W
    }

    /** Freie Fahrt gegen eine Steigung. In der Ebene rollt der Fahrer zunächst nur mit, am Berg tritt er an. */
    fun climb(gradePct: Double) {
        targetW = null
        if (climbPct == null) climbS = 0.0
        climbPct = gradePct
    }

    /** `false` = der Fahrer tritt nicht (Tretpause) */
    var pedaling: Boolean = true

    fun step(dtS: Double = 1.0): SimTrainerOutput {
        if (targetW != null) climbPct = null
        val climb = climbPct
        if (climb != null) climbS += dtS
        val pace = if (climb != null && (climb != 0.0 || climbS > ROLL_IN_S)) ALL_OUT_RPM else ROLLING_RPM
        val wanted = when {
            !pedaling -> 0.0
            climb != null -> max(0.0, PHYSICS.climbPowerW(gear.developmentM * cadence / 60.0, climb))
            else -> targetW ?: freeRidePowerW
        }
        delay.addLast(wanted)
        val delayed = if (delay.size > deadTimeS) delay.removeFirst() else delay.first()
        power += (delayed - power) * (1.0 - exp(-dtS / tauS))
        cadence += 0.15 * (pace - cadence) + 0.8 * random.nextGaussian()
        val noisy = if (power < 1.0) 0.0 else power * (1.0 + 0.012 * random.nextGaussian())
        val rpm = if (pedaling) cadence.coerceIn(60.0, 110.0) else 0.0
        return SimTrainerOutput(max(0.0, noisy).roundToInt(), rpm, speedKmh = 0.0)
    }

    private companion object {
        const val ROLLING_POWER_W = 130.0
        const val ROLLING_RPM = 88.0
        const val ALL_OUT_RPM = 98.0

        /** So lange rollt der Fahrer in der Ebene höchstens mit, bevor er antritt (Vorlauf eines All-outs) */
        const val ROLL_IN_S = 30.0

        /** Der Trainer rechnet mit seiner eigenen Systemmasse, nicht mit der aus den Einstellungen */
        val PHYSICS = PhysicsParams(massKg = 75.0)
    }
}

/** Störungen, die sich gezielt in den simulierten Pulsgurt einspeisen lassen. */
enum class SimArtifact {
    /** ein ausgelassener Schlag (doppeltes R-R-Intervall) */
    MISSED_BEAT,

    /** einige Sekunden Störimpulse: kurze R-R-Intervalle, gemeldete HF springt nach oben */
    SPIKE,

    /** einige Sekunden gar keine Daten */
    DROPOUT,
}

/** Ausgabe des simulierten Pulsgurts für eine Sekunde. */
class SimHeartOutput(
    /** HR-Paket oder `null` bei Aussetzer */
    val measurement: HeartRateMeasurement?,
    /** 130-Hz-Roh-EKG dieser Sekunde in µV */
    val ecgUv: IntArray,
)

/**
 * Simulierter Polar H10: physiologisch verzögerte Herzfrequenz, R-R-Intervalle mit
 * belastungsabhängiger Korrelation (DFA a1 sinkt mit der Intensität) und Atemmodulation,
 * dazu ein synthetisches Roh-EKG, das zu den Schlägen passt.
 *
 * @param ftpW Bezugsleistung; bei rund 78 % davon liegt DFA a1 bei 0,75, an der FTP bei 0,5
 */
class SimHeart(
    seed: Long = 2L,
    private val restHr: Double = 58.0,
    private val thresholdHr: Double = 165.0,
    private val ftpW: Double = 250.0,
    private val sampleRateHz: Int = 130,
) {
    private val random = Random(seed)
    private val noise = FractionalNoise(random, 1.0, taps = 128, normTaps = 8).also { n -> repeat(512) { n.next() } }

    /** aktuelle „wahre“ Herzfrequenz */
    var hr: Double = restHr + 12.0
        private set

    /** Korrelation, mit der die R-R-Reihe gerade erzeugt wird (Soll-DFA-a1) */
    var targetAlpha: Double = 1.0
        private set

    private var clockMs = 0.0
    private var nextBeatMs = 0.0
    private var currentInterval = 0.0
    private var driftBpm = 0.0
    private val recentRr = ArrayDeque<Double>()
    private val beatTimes = ArrayDeque<Double>()
    private var pendingMissed = 0
    private var spikeSeconds = 0
    private var dropoutSeconds = 0
    private var ecgPhase = 0.0

    /** Speist eine Störung ein, die ab der nächsten Sekunde wirkt. */
    fun inject(artifact: SimArtifact) {
        when (artifact) {
            SimArtifact.MISSED_BEAT -> pendingMissed++
            SimArtifact.SPIKE -> spikeSeconds = 3
            SimArtifact.DROPOUT -> dropoutSeconds = 6
        }
    }

    /** Schreibt eine Sekunde fort. */
    fun step(powerW: Double): SimHeartOutput {
        val intensity = (powerW / ftpW).coerceIn(0.0, 1.6)
        // Stationäre HF linear in der Leistung, dazu langsame Drift bei längerer Belastung
        val steady = restHr + 12.0 + (thresholdHr - restHr - 12.0) * intensity + driftBpm
        val tau = if (steady > hr) 32.0 else 48.0
        hr += (steady - hr) / tau
        driftBpm = (driftBpm + if (intensity > 0.6) 0.0015 else -0.003).coerceIn(0.0, 8.0)

        targetAlpha = (0.75 - 1.136 * (intensity - 0.78)).coerceIn(0.3, 1.2)
        // Atemmodulation und Trendbereinigung drücken das gemessene a1 unter die Korrelation des
        // Rauschens; die Überhöhung ist so kalibriert, dass die Auswertung targetAlpha wiederfindet.
        noise.setAlpha(0.5 + ALPHA_GAIN * (targetAlpha - 0.5))
        val sd = (38.0 * exp(-3.2 * intensity)).coerceIn(1.6, 38.0)
        val breathHz = 0.2 + 0.32 * intensity
        val startMs = clockMs
        clockMs += 1000.0

        val rr = ArrayList<Double>()
        while (nextBeatMs <= clockMs) {
            // Ein Schlag trifft ein: das Intervall, das mit ihm endet, wird gemeldet.
            beatTimes.addLast(nextBeatMs)
            if (currentInterval > 0.0) {
                rr.add(currentInterval)
                recentRr.addLast(currentInterval)
                while (recentRr.size > 4) recentRr.removeFirst()
            }
            val rsa = RSA_FRACTION * sd * sin(2.0 * PI * breathHz * nextBeatMs / 1000.0)
            var interval = (60_000.0 / hr + sd * 0.55 * noise.next() + rsa).coerceIn(280.0, 1800.0)
            if (pendingMissed > 0) {
                pendingMissed--
                // Der Gurt übersieht einen Schlag: im EKG ist er da, in der R-R-Reihe fehlt er.
                beatTimes.addLast(nextBeatMs + interval)
                interval *= 2.0
            }
            currentInterval = interval
            nextBeatMs += interval
        }
        while (beatTimes.isNotEmpty() && beatTimes.first() < startMs - 1500.0) beatTimes.removeFirst()

        val ecg = ecgSecond(startMs, spikeSeconds > 0)
        if (dropoutSeconds > 0) {
            dropoutSeconds--
            return SimHeartOutput(null, IntArray(0))
        }
        var bpm = if (recentRr.isEmpty()) hr.roundToInt() else (60_000.0 / recentRr.average()).roundToInt()
        val packetRr = ArrayList<Double>(rr)
        if (spikeSeconds > 0) {
            spikeSeconds--
            // Störimpulse: der Gurt erkennt Scheinschläge → kurze Intervalle, HF springt
            packetRr.clear()
            repeat(3) { packetRr.add(190.0 + 90.0 * random.nextDouble()) }
            bpm += 45 + random.nextInt(15)
        }
        return SimHeartOutput(HeartRateMeasurement(bpm, contactDetected = true, energyExpendedKj = null, rrMs = packetRr), ecg)
    }

    /** Synthetisches EKG einer Sekunde: R-Zacke, kleine Q/S-Zacken, T-Welle, Grundrauschen. */
    private fun ecgSecond(startMs: Double, disturbed: Boolean): IntArray {
        val out = IntArray(sampleRateHz)
        for (i in 0 until sampleRateHz) {
            val t = startMs + i * 1000.0 / sampleRateHz
            var v = 12.0 * random.nextGaussian() + 40.0 * sin(2.0 * PI * 0.25 * t / 1000.0)
            for (beat in beatTimes) {
                val d = t - beat
                if (d < -80.0 || d > 420.0) continue
                v += 1100.0 * gauss(d, 0.0, 9.0)
                v -= 140.0 * gauss(d, -22.0, 8.0)
                v -= 220.0 * gauss(d, 24.0, 9.0)
                v += 230.0 * gauss(d, 210.0, 45.0)
            }
            if (disturbed) {
                ecgPhase += 0.9
                v += 900.0 * sin(ecgPhase) + 500.0 * random.nextGaussian()
            }
            out[i] = v.roundToInt()
        }
        return out
    }

    private fun gauss(x: Double, mean: Double, sigma: Double): Double {
        val z = (x - mean) / sigma
        return exp(-0.5 * z * z)
    }

    private companion object {
        /** Anteil der Atemmodulation (RSA) an der Streuung der R-R-Intervalle */
        const val RSA_FRACTION = 0.45

        /** Überhöhung der Rauschkorrelation, empirisch gegen die DFA α1 abgeglichen (heute [de.ergcockpit.core.dsp.robust.RobustDfa.dfaAlpha1]) */
        const val ALPHA_GAIN = 1.8
    }
}
