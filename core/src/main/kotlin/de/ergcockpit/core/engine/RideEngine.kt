package de.ergcockpit.core.engine

import de.ergcockpit.core.control.DfaGuard
import de.ergcockpit.core.control.DfaGuardConfig
import de.ergcockpit.core.control.HrPlusConfig
import de.ergcockpit.core.control.HrLimitSource
import de.ergcockpit.core.control.HrPlusController
import de.ergcockpit.core.control.HrSpikeFilter
import de.ergcockpit.core.diag.EngineProbe
import de.ergcockpit.core.control.LimiterState
import de.ergcockpit.core.control.SoftStart
import de.ergcockpit.core.control.ZoneHrLimit
import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.TestPhase
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.dsp.AccRespiration
import de.ergcockpit.core.dsp.HrvAnalyzer
import de.ergcockpit.core.dsp.HrvConfig
import de.ergcockpit.core.dsp.HrvSnapshot
import de.ergcockpit.core.dsp.RrBeat
import de.ergcockpit.core.dsp.robust.Alpha1Quality
import de.ergcockpit.core.dsp.robust.AlphaMarks
import de.ergcockpit.core.dsp.robust.QualityReason
import de.ergcockpit.core.dsp.robust.RobustDfaConfig
import de.ergcockpit.core.dsp.robust.RobustDfaStream
import de.ergcockpit.core.dsp.robust.TimedAlphaWindow
import de.ergcockpit.core.ecg.EcgRingBuffer
import de.ergcockpit.core.ecg.EcgSnapshot
import de.ergcockpit.core.ecg.SnapshotReason
import de.ergcockpit.core.ecg.SnapshotTrigger
import de.ergcockpit.core.ftptest.FtpTestEvaluator
import de.ergcockpit.core.ftptest.FtpTestProgress
import de.ergcockpit.core.ftptest.GearFit
import de.ergcockpit.core.ftptest.GearFitConfig
import de.ergcockpit.core.ftptest.LeadIn
import de.ergcockpit.core.metrics.Decoupling
import de.ergcockpit.core.metrics.PowerMetrics
import de.ergcockpit.core.metrics.RollingMean
import de.ergcockpit.core.physics.PhysicsParams
import de.ergcockpit.core.physics.SpeedModel
import de.ergcockpit.core.workout.PlayerEvent
import de.ergcockpit.core.workout.PlayerSnapshot
import de.ergcockpit.core.workout.PlayerStatus
import de.ergcockpit.core.workout.SeriesIndex
import de.ergcockpit.core.workout.SeriesPosition
import de.ergcockpit.core.workout.WorkoutPlayer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Einstellungen einer Fahrt.
 *
 * @param useWorkoutHrAsLimit trägt ein Workout-Schritt eine HF-Obergrenze, gilt sie als HR+-Grenze
 * @param useTrainerSpeed Geschwindigkeit direkt vom Trainer statt aus dem Physikmodell
 * @param hrLimitFromZone ohne HF-Vorgabe des Schritts gilt die Obergrenze der HF-Zone, die zur Leistungszone
 *   des Schritts gehört (siehe [ZoneHrLimit]); `false` = feste Grenze aus [HrPlusConfig.limitBpm]
 * @param hrLimitOffsetBpm persönliche Korrektur der automatisch ermittelten Grenze (Workout oder Zone)
 * @param hrPlusRestInRecovery in Erholungsabschnitten (Leistungszone 1) ruht HR+, es gilt die reine ERG-Leistung
 */
data class EngineConfig(
    val athlete: AthleteProfile = AthleteProfile(),
    val physics: PhysicsParams = PhysicsParams(),
    val hrPlus: HrPlusConfig = HrPlusConfig(),
    val hrPlusEnabled: Boolean = false,
    val dfaGuard: DfaGuardConfig = DfaGuardConfig(),
    val dfaGuardEnabled: Boolean = false,
    val hrv: HrvConfig = HrvConfig(),
    val robustDfa: RobustDfaConfig = RobustDfaConfig(),
    val useWorkoutHrAsLimit: Boolean = false,
    val useTrainerSpeed: Boolean = false,
    val softStartSeconds: Int = 5,
    val hrLimitFromZone: Boolean = false,
    val hrLimitOffsetBpm: Int = 0,
    val hrPlusRestInRecovery: Boolean = false,
    /** so lange zeigt das Cockpit die letzte gültige Atemfrequenz, danach „–“ (nur Anzeige, FIT unverändert) */
    val respirationHoldSeconds: Double = 15.0,
    val limits: SafetyLimits = SafetyLimits(),
    val timing: EngineTiming = EngineTiming(),
    val gearFit: GearFitConfig = GearFitConfig(),
)

/**
 * Zeiten und Schwellen der Engine an einer Stelle (Befund N10); die Werte sind die bisherigen Festwerte.
 *
 * @param staleMs so lange gilt ein Sensorwert als frisch
 * @param hrvUpdateSeconds Abstand der HRV-Auswertungen
 * @param commandRefreshSeconds das ERG-Soll wird spätestens nach so vielen Sekunden erneut gesendet
 * @param filterNoticeSeconds so lange zeigt das Cockpit „gefiltert“ nach einem verworfenen Wert
 * @param steadyBlockSeconds ab dieser Dauer gilt ein gleichmäßiger Abschnitt als Block für den Entkopplungs-Hinweis
 * @param decouplingSettleSeconds Anfang eines Blocks, der in der Entkopplung nicht zählt: die Herzfrequenz schwingt erst ein
 * @param accFreshMs so lange nach dem letzten Beschleunigungspaket gilt die Atemfrequenz aus der Bewegung
 * @param accHoldMs so lange zählt eine gültige Atemschätzung für den angezeigten Median
 * @param pedalingMinW unter dieser Leistung …
 * @param pedalingMinFraction … bzw. diesem Anteil des gesendeten Solls gilt: es wird nicht getreten
 * @param alphaTrendValues Zahl der α1-Werte für die Trendanzeige (30 s bei einem Wert alle 5 s)
 * @param alphaTrendDelta kleinere Änderungen gelten als „stabil“
 */
data class EngineTiming(
    val staleMs: Long = 3500L,
    val hrvUpdateSeconds: Int = 5,
    val commandRefreshSeconds: Int = 10,
    val filterNoticeSeconds: Int = 8,
    val steadyBlockSeconds: Int = 1200,
    val decouplingSettleSeconds: Int = 300,
    val accFreshMs: Long = 5000L,
    val accHoldMs: Long = 30_000L,
    val pedalingMinW: Double = 30.0,
    val pedalingMinFraction: Double = 0.5,
    val alphaTrendValues: Int = 7,
    val alphaTrendDelta: Double = 0.03,
    /** kommen Trainerdaten nach einer längeren Lücke wieder (Reconnect), wird das Soll neu eingeblendet (Befund M9) */
    val trainerGapSoftStartMs: Long = 5000L,
    /** so dicht hintereinander gilt ein inhaltsgleiches HF-Paket als Doppel (Befund M1) */
    val duplicateHeartWindowMs: Long = 60L,
    /** die Rampe eines FTP-Tests endet von selbst, wenn die Leistung länger als so viele Sekunden … */
    val rampStopSeconds: Int = 10,
    /** … unter diesem Anteil des Solls liegt (der Fahrer tritt nicht mehr) … */
    val rampStopFraction: Double = 0.25,
    /** … frühestens nach so vielen Sekunden Rampe: vorher gäbe es kein Ergebnis */
    val rampStopAfterSeconds: Int = 60,
)

/**
 * Sicherheits- und Plausibilitätsgrenzen an einer Stelle (Befunde H2, M4, M10).
 *
 * @param maxTargetW höchstes ERG-Soll, das je an den Trainer geht, unabhängig von der FTP
 * @param maxTargetFtpFraction höchstes ERG-Soll als Vielfaches der FTP (3,0 = 300 %); die kleinere Grenze gilt
 * @param maxPowerW Leistungswerte des Trainers darüber gelten als Messfehler (fehlender Wert)
 * @param maxCadenceRpm Trittfrequenz darüber gilt als Messfehler
 * @param maxSpeedKmh Geschwindigkeit des Trainers darüber gilt als Messfehler
 */
data class SafetyLimits(
    val maxTargetW: Int = 1500,
    val maxTargetFtpFraction: Double = 3.0,
    val maxPowerW: Int = 3000,
    val maxCadenceRpm: Double = 250.0,
    val maxSpeedKmh: Double = 120.0,
) {
    /** Obergrenze des ERG-Solls für die gegebene FTP */
    fun targetCapW(ftpW: Int): Int =
        if (ftpW > 0) minOf(maxTargetW, (maxTargetFtpFraction * ftpW).toInt()) else maxTargetW

    /** Trainerwerte außerhalb der Grenzen oder nicht endlich werden zu „kein Wert“. */
    fun sanitize(data: TrainerData): TrainerData = data.copy(
        powerW = data.powerW?.takeIf { it in 0..maxPowerW },
        cadenceRpm = data.cadenceRpm?.takeIf { it.isFinite() && it >= 0.0 && it <= maxCadenceRpm },
        speedKmh = data.speedKmh?.takeIf { it.isFinite() && it >= 0.0 && it <= maxSpeedKmh },
    )
}

/** Richtung eines Lastwechsels zwischen zwei Abschnitten – bestimmt, wie er angekündigt wird. */
enum class LoadChange {
    /** die Sollleistung steigt deutlich: Last kommt */
    UP,

    /** die Sollleistung fällt deutlich oder der ERG-Modus gibt frei: Last geht */
    DOWN,

    /** kein spürbarer Unterschied */
    SAME,

    /** Ende des Workouts */
    END;

    companion object {
        /** kleinere Unterschiede als dieser Anteil der höheren Leistung gelten nicht als Lastwechsel */
        private const val MIN_FRACTION = 0.05
        private const val MIN_WATTS = 10.0

        /**
         * @param fromW Sollleistung am Ende des laufenden Abschnitts; `null` = kein ERG-Ziel
         * @param toW Sollleistung am Anfang des nächsten Abschnitts; `null` = kein ERG-Ziel
         */
        fun between(fromW: Double?, toW: Double?): LoadChange {
            if (fromW == null && toW == null) return SAME
            if (fromW == null) return UP
            if (toW == null) return DOWN
            val threshold = max(MIN_WATTS, MIN_FRACTION * max(fromW, toW))
            return when {
                toW - fromW > threshold -> UP
                fromW - toW > threshold -> DOWN
                else -> SAME
            }
        }
    }
}

/** Eine Intervallserie in der Vorschau: 8 Intervalle mit 30 Sekunden bei 330 Watt, dazwischen 15 Sekunden Pause. */
data class SeriesPreview(val reps: Int, val workS: Int, val workW: Int?, val restS: Int, val restW: Int?)

/**
 * Vorschau auf den nächsten Abschnitt für die Sprachansage.
 *
 * @param startW Soll am Anfang (inkl. Bias); `null` ohne ERG-Ziel
 * @param endW Soll am Ende – weicht bei Rampen ab
 * @param rep Nummer der Arbeitsphase in einer Serie langer Intervalle, sonst `null`
 * @param series gesetzt, wenn der Abschnitt eine Serie kurzer Intervalle beginnt
 * @param cadenceRpm Ziel-Trittfrequenz des Abschnitts, nur wenn sie sich gegenüber dem laufenden Abschnitt
 *   spürbar ändert (z. B. Kraftausdauer mit 65 rpm nach einer Pause mit 85 rpm)
 * @param nextRampStage der Abschnitt ist die nächste Stufe einer laufenden Rampe
 * @param leadIn der Abschnitt ist der Vorlauf vor einem All-out
 */
data class StepPreview(
    val name: String,
    val kind: StepKind,
    val durationS: Int?,
    val startW: Int?,
    val endW: Int?,
    val rep: Int? = null,
    val reps: Int? = null,
    val series: SeriesPreview? = null,
    val cadenceRpm: Int? = null,
    val nextRampStage: Boolean = false,
    val leadIn: Boolean = false,
)

/** Ereignisse einer Sekunde für Ton, Anzeige und Protokoll. */
sealed interface RideEvent {
    /**
     * @param change Richtung des Lastwechsels gegenüber dem vorigen Abschnitt
     * @param rep Nummer der Arbeitsphase, wenn der Abschnitt zu einer Intervallserie gehört
     * @param shortSeries die Serie besteht aus kurzen Intervallen (Arbeit oder Pause unter einer Minute)
     * @param afterSeries der Abschnitt folgt direkt auf eine Serie
     */
    data class StepStarted(
        val index: Int,
        val name: String,
        val manual: Boolean,
        val change: LoadChange = LoadChange.SAME,
        val rep: Int? = null,
        val reps: Int? = null,
        val shortSeries: Boolean = false,
        val afterSeries: Boolean = false,
    ) : RideEvent

    /**
     * @param change Richtung des bevorstehenden Lastwechsels; [LoadChange.END] im letzten Abschnitt
     * @param phaseChange es beginnt eine neue Phase eines FTP-Tests
     */
    data class Countdown(val secondsLeft: Int, val change: LoadChange = LoadChange.SAME, val phaseChange: Boolean = false) : RideEvent

    /**
     * Ankündigung des nächsten Abschnitts [secondsLeft] Sekunden vor dem Wechsel (Sprachansage).
     * @param next `null` vor dem Ende des Workouts
     * @param phaseChange es beginnt eine neue Phase eines FTP-Tests
     */
    data class Upcoming(
        val secondsLeft: Int,
        val change: LoadChange,
        val next: StepPreview?,
        val phaseChange: Boolean = false,
    ) : RideEvent

    /** Halbzeit eines langen, harten Abschnitts. */
    data class Halfway(val remainingS: Int) : RideEvent
    data class LimiterChanged(val reductionW: Int, val previousW: Int) : RideEvent
    data class ArtifactsFiltered(val count: Int) : RideEvent
    data class HrSpikeFiltered(val rawBpm: Int) : RideEvent
    data class SnapshotSaved(val reason: SnapshotReason) : RideEvent
    data class DecouplingHint(val stepName: String, val percent: Double) : RideEvent
    data class LapStarted(val index: Int, val manual: Boolean) : RideEvent

    /** Das Soll lag über der Sicherheitsgrenze und wurde auf [cappedW] begrenzt (einmal je Abschnitt gemeldet). */
    data class TargetCapped(val requestedW: Int, val cappedW: Int) : RideEvent

    /** Ende des Vorlaufs: Die Startsteigung des All-outs geht an den Trainer. */
    data class StartGradeSet(val lead: LeadIn) : RideEvent

    /** Der Trainer meldete unplausible Werte; sie wurden als fehlend behandelt (einmal je Minute gemeldet). */
    data class ImplausibleTrainerData(val count: Int) : RideEvent
    data object Finished : RideEvent
}

/** Vollständiger Anzeigezustand des Cockpits. */
data class RideState(
    val status: PlayerStatus = PlayerStatus.READY,
    val player: PlayerSnapshot? = null,
    val workoutName: String = "",
    val powerW: Int? = null,
    val power3sW: Double? = null,
    val power10sW: Double? = null,
    val cadenceRpm: Int? = null,
    val heartRate: Int? = null,
    val smoothedHr: Double? = null,
    val powerZone: Int? = null,
    val hrZone: Int? = null,
    /** an den Trainer gesendete Sollleistung */
    val targetW: Int? = null,
    /** Original-Soll inkl. Bias, vor HR+ */
    val baseTargetW: Int? = null,
    /** Steigung, gegen die gerade frei gefahren wird; `null` im ERG-Modus */
    val gradePct: Double? = null,
    /** Stand des FTP-Tests; `null` in jeder anderen Einheit */
    val ftpTest: FtpTestProgress? = null,
    val hrReductionW: Int = 0,
    val dfaReductionW: Int = 0,
    val hrPlusEnabled: Boolean = false,
    val hrPlusActive: Boolean = false,
    val hrPlusState: LimiterState = LimiterState.OFF,
    val hrLimitBpm: Int = 0,
    /** Herkunft der Grenze; bei [HrLimitSource.NO_LIMIT] und [HrLimitSource.RECOVERY] ruht HR+ */
    val hrLimitSource: HrLimitSource = HrLimitSource.MANUAL,
    /** HF-Zone, deren Obergrenze gerade gilt (nur bei [HrLimitSource.ZONE]) */
    val hrLimitZone: Int? = null,
    val dfaGuardEnabled: Boolean = false,
    val dfaGuardState: LimiterState = LimiterState.OFF,
    /** vorläufiger robuster DFA α1 (kausal, nur Artefakte ausgeschlossen); leer bei „ungültig“ */
    val alpha1: Double? = null,
    /** Qualität des vorläufigen Fensters oder `null`, solange es keines gibt */
    val alpha1Quality: Alpha1Quality? = null,
    /** Gründe für „eingeschränkt“ oder „ungültig“ */
    val alpha1Reasons: List<QualityReason> = emptyList(),
    /** −1 fallend, 0 gleich, +1 steigend (gegenüber vor 30 s) */
    val alpha1Trend: Int = 0,
    /** zuletzt gesetzte Metronom-Marke war „an“ */
    val metronomeOn: Boolean = false,
    /** Zahl der gesetzten Ereignismarken */
    val markerCount: Int = 0,
    /** in den letzten Sekunden wurden Artefakte oder HF-Spikes herausgefiltert */
    val filteredRecently: Boolean = false,
    val respirationRate: Double? = null,
    /** `true`: Atemfrequenz aus der Brustkorbbewegung (Beschleunigung), sonst aus den R-R-Intervallen */
    val respirationFromMotion: Boolean = false,
    val speedKmh: Double = 0.0,
    val distanceKm: Double = 0.0,
    val avgPowerW: Double? = null,
    val normalizedPowerW: Double? = null,
    val intensityFactor: Double? = null,
    val tss: Double? = null,
    val workKj: Double = 0.0,
    /** Entkopplung des laufenden, sonst des letzten gleichmäßigen Grundlagenblocks (ohne Ein- und Ausfahren) */
    val decouplingPct: Double? = null,
    val lapIndex: Int = 0,
    val lapElapsedS: Int = 0,
    val throttledSeconds: Int = 0,
    val snapshotCount: Int = 0,
    val softStartActive: Boolean = false,
    val trainerFresh: Boolean = false,
    val heartFresh: Boolean = false,
    val ecgFresh: Boolean = false,
    val sampleCount: Int = 0,
)

class TickResult(
    val state: RideState,
    /** aufgezeichneter Sekundenwert oder `null` (Pause, noch nicht gestartet) */
    val sample: RideSample?,
    /** in dieser Sekunde eingetroffene R-R-Intervalle, roh und mit Markierung */
    val newBeats: List<RrBeat>,
    /** an den Trainer zu sendende Sollleistung (ERG) oder `null`, wenn nichts zu senden ist */
    val targetCommandW: Int?,
    val events: List<RideEvent>,
    val snapshot: EcgSnapshot?,
    val newLap: LapMark?,
    /** Zwischenwerte nur für das Diagnoseprotokoll */
    val probe: EngineProbe = EngineProbe(),
    /** an den Trainer zu sendende Steigung (freie Fahrt, kein ERG) oder `null`, wenn nichts zu senden ist */
    val gradeCommandPct: Double? = null,
)

/**
 * Zustandsmaschine einer Fahrt. Sie hat keine eigenen Threads und keine Uhr: Sensorwerte kommen
 * über die `on…`-Methoden herein, [tick] verarbeitet genau eine Sekunde. Alle Aufrufe müssen aus
 * demselben Thread kommen (der Dienst reiht sie in eine Warteschlange).
 *
 * Reihenfolge je Sekunde: R-R-Artefakte markieren → HF plausibilisieren → Sekundenwert
 * aufzeichnen → Workout fortschreiben → HR+ und DFA-Wächter → Sollleistung für den Trainer.
 *
 * @param announceLeadS so viele Sekunden vor dem Wechsel muss eine Ankündigung beginnen, damit sie vor dem Einzählen
 *   zu Ende gesprochen ist (siehe `sound.AnnouncementTiming`); die Engine kennt weder Texte noch Stimme
 */
class RideEngine(
    val workout: Workout,
    config: EngineConfig = EngineConfig(),
    private val announceLeadS: (RideEvent.Upcoming) -> Int = { ANNOUNCE_SECONDS },
) {

    var config: EngineConfig = config
        private set

    private val player = WorkoutPlayer(workout, config.athlete.ftpW)
    private val series = SeriesIndex(workout.steps, config.athlete.ftpW)
    private val hrFilter = HrSpikeFilter()
    private val hrPlus = HrPlusController(config.hrPlus)
    private val dfaGuard = DfaGuard(config.dfaGuard)
    private val softStart = SoftStart(config.softStartSeconds)
    private val speedModel = SpeedModel(config.physics)
    private val hrv = HrvAnalyzer(config.hrv)
    private val dfa = RobustDfaStream(config.robustDfa)
    private val finalLookup = WindowLookup(dfa.finals, config.robustDfa)

    /** erstes Sample, dem noch kein finales Fenster zugeordnet ist */
    private var finalSampleIndex = 0
    private val metrics = PowerMetrics(config.athlete.ftpW)
    private val power3s = RollingMean(3)
    private val power10s = RollingMean(10)
    private val ecgBuffer = EcgRingBuffer()
    private val snapshotTrigger = SnapshotTrigger()

    private val _samples = ArrayList<RideSample>()
    private val _beats = ArrayList<RrBeat>()
    private val _laps = ArrayList<LapMark>()
    private val _snapshots = ArrayList<EcgSnapshot>()

    /** alle Sekundenwerte der Fahrt */
    val samples: List<RideSample> get() = _samples

    /** alle R-R-Intervalle, roh und mit Markierung */
    val beats: List<RrBeat> get() = _beats
    val laps: List<LapMark> get() = _laps
    val snapshots: List<EcgSnapshot> get() = _snapshots

    /** Ereignismarken der Fahrt in zeitlicher Folge */
    val markers: List<RideMarker> get() = _markers
    private val _markers = ArrayList<RideMarker>()
    private var metronomeOn = false

    val status: PlayerStatus get() = player.status
    val hrPlusThrottledSeconds: Int get() = hrPlus.throttledSeconds
    val hrPlusPeakReductionW: Double get() = hrPlus.peakReductionW
    val dfaGuardThrottledSeconds: Int get() = dfaGuard.throttledSeconds
    val totalBeats: Int get() = hrv.totalBeats
    val totalArtifacts: Int get() = hrv.totalArtifacts

    /** finale α1-Fenster der Fahrt (wachsen während der Fahrt um etwa drei Minuten verzögert) */
    val alphaFinals: List<TimedAlphaWindow> get() = dfa.finals

    /** vorläufige, noch nicht finale Fenster am Ende der Fahrt */
    val alphaPending: List<TimedAlphaWindow> get() = dfa.pending
    val suppressedSnapshots: Int get() = snapshotTrigger.suppressed

    // Sensor-Eingänge seit dem letzten Tick
    private var trainer: TrainerData? = null
    private var trainerResumed = false
    private val heartPackets = ArrayList<HeartPacket>()
    private var lastHeartMs = Long.MIN_VALUE / 2
    private var lastBpm: Int? = null
    private var lastEcgMs = Long.MIN_VALUE / 2

    private var hrvSnapshot: HrvSnapshot? = null
    private val accRespiration = AccRespiration()
    private var accRespirationRate: Double? = null
    private val accEstimates = ArrayDeque<Pair<Long, Double>>()
    private val respirationShown = HeldValue((config.respirationHoldSeconds * 1000).toLong())
    private val alphaHistory = ArrayDeque<Double>()
    private var lastCommandW: Int? = null
    private var lastGradePct: Double? = null
    private var secondsSinceCommand = 0

    /** Sekunden in Folge, in denen in der Rampe eines FTP-Tests nicht mehr getreten wird */
    private var rampIdleS = 0

    /** Gang und Startsteigung, solange der Vorlauf vor einem All-out läuft */
    private var gearFit: GearFit? = null

    /** die Startsteigung liegt schon am Trainer an, ab jetzt gilt die Steigung des Players */
    private var startGradeSet = false

    /** FTP beim Start; eine im Ausfahren übernommene Test-FTP ändert sie nicht mehr */
    private var startFtpW = config.athlete.ftpW

    /** Abschnitt, für den die Sollwertgrenze zuletzt gemeldet wurde */
    private var cappedStep = -1

    /** Abschnitt, dessen Ansage bzw. Halbzeit schon gemeldet wurde (Befund N6) */
    private var announcedStep = -1

    /** Restzeit, bei der die Ansage kam; steigt die Restzeit darüber, wurde der Abschnitt verlängert oder neu begonnen */
    private var announcedAtS = 0
    private var halfwayStep = -1
    private var lastReductionW = 0

    /** Last der zuletzt verarbeiteten Sekunde (siehe [loadW]) – Bezug für die Richtung eines Lastwechsels */
    private var previousLoadW: Double? = null
    private var rideStarted = false
    private var filteredAgo = Int.MAX_VALUE / 2
    private var decoupling: Double? = null
    private var tickCount = 0
    private val pendingEvents = ArrayList<RideEvent>()
    private var pendingLap: LapMark? = null
    private var state = RideState(workoutName = workout.name)

    /** Ändert Einstellungen während der Fahrt (HR+-Grenze, Schalter, Reglerwerte). */
    fun updateConfig(transform: (EngineConfig) -> EngineConfig) {
        config = transform(config)
        hrPlus.config = config.hrPlus
        dfaGuard.config = config.dfaGuard
        hrv.config = config.hrv
        speedModel.params = config.physics
        player.ftpW = config.athlete.ftpW
        metrics.ftpW = config.athlete.ftpW
    }

    fun onTrainerData(data: TrainerData) {
        val clean = config.limits.sanitize(data)
        if (clean != data) implausibleTrainerValues++
        trainer?.let { if (clean.timeMs - it.timeMs > config.timing.trainerGapSoftStartMs) trainerResumed = true }
        trainer = clean
    }

    /**
     * Nimmt ein HF-Paket an. Unbrauchbare R-R-Werte (NaN, ≤ 0, ≥ 65 s) fallen schon hier heraus (Befund N4).
     * Ein Paket, das ein unmittelbar zuvor angekommenes wiederholt (gleiche HF, gleiche Intervalle, höchstens
     * [EngineTiming.duplicateHeartWindowMs] danach), ist ein Doppel – etwa über eine zweite Verbindung – und wird
     * verworfen (Befund M7). Befund M1: Früher galt die halbe Intervallsumme; ein echtes Folgepaket mit gleichem
     * Inhalt kann durch BLE-Bündelung aber 100–300 ms nach dem vorigen ankommen und ging dann verloren.
     */
    fun onHeartRate(packet: HeartPacket) {
        val usable = packet.measurement.rrMs.filter { de.ergcockpit.core.dsp.robust.RobustDfa.isUsable(it) }
        invalidRrValues += packet.measurement.rrMs.size - usable.size
        val clean = if (usable.size == packet.measurement.rrMs.size) packet
        else packet.copy(measurement = packet.measurement.copy(rrMs = usable))
        val previous = lastHeartPacket
        if (previous != null && clean.measurement.rrMs.isNotEmpty() &&
            clean.measurement.bpm == previous.measurement.bpm &&
            clean.measurement.rrMs == previous.measurement.rrMs &&
            clean.timeMs - previous.timeMs in 0..config.timing.duplicateHeartWindowMs
        ) {
            duplicateHeartPackets++
            return
        }
        lastHeartPacket = clean
        heartPackets.add(clean)
    }

    /** verworfene doppelte HF-Pakete (Befund M7) */
    var duplicateHeartPackets: Int = 0
        private set

    /** verworfene unbrauchbare R-R-Werte (Befund N4) */
    var invalidRrValues: Int = 0
        private set

    /** als Messfehler verworfene Trainerpakete (Befund M4) */
    var implausibleTrainerValues: Int = 0
        private set
    private var reportedImplausible = 0
    private var lastHeartPacket: HeartPacket? = null

    fun onEcg(packet: EcgPacket) {
        ecgBuffer.add(packet.frame.samplesUv, packet.timeMs)
        lastEcgMs = packet.timeMs
    }

    /** Beschleunigung des Brustgurts (Atembewegung). */
    fun onAcc(packet: AccPacket) {
        accRespiration.add(packet.timeMs, packet.rateHz, packet.frame.xMg, packet.frame.yMg, packet.frame.zMg)
    }

    // ---- Bedienung ----

    fun start() {
        startFtpW = config.athlete.ftpW
        handle(player.start())
        softStart.trigger()
    }

    fun pause() {
        player.pause()
        // Befund M9: der Trend vergleicht sonst nach der Pause mit Werten von vor der Pause
        alphaHistory.clear()
        // Die Stimme verstummt mit der Pause; reicht die Zeit danach noch, kommt die Ansage noch einmal
        announcedStep = -1
    }

    fun resume() {
        if (player.status == PlayerStatus.PAUSED) {
            player.resume()
            softStart.trigger()
            gearFit?.restart()
        }
    }

    fun stop() = handle(player.stop())

    // Bei Sprüngen und Intervallwechseln gibt es bewusst keinen Sanftanlauf: das volle Soll gilt ab der
    // ersten Sekunde, sonst fehlt kurzen Intervallen Zeit in der Zielzone.
    //
    // In den Testblöcken eines FTP-Tests liegen Dauer und Soll fest, heraus geht es nur über [endTest]. Sonst wäre das
    // Ergebnis nicht vergleichbar. Auch der Vorlauf davor läuft durch: Er braucht die Zeit, um den Gang zu messen.

    /** Zum nächsten Schritt; in die Rampe nie unvorbereitet, sondern mit [TEST_LEAD_S] Vorlauf samt Einzählen. */
    fun skipForward() {
        if (fixedStep) return
        if (player.snapshot().nextStep?.testPhase?.scored == true) player.shortenTo(TEST_LEAD_S) else handle(player.skipForward())
    }

    fun skipBack() {
        // Nach dem Einfahren würde ein Testblock doppelt gefahren
        if (workout.ftpTest == null || player.snapshot().step?.testPhase == TestPhase.WARMUP) handle(player.skipBack())
    }

    fun jumpTo(index: Int) = handle(player.jumpTo(index))

    /** Beendet die Testblöcke eines FTP-Tests (Ausbelastung oder Abbruch): Es geht sofort ins Ausfahren. */
    fun endTest() {
        val phase = player.snapshot().step?.testPhase
        if (phase == null || phase == TestPhase.COOLDOWN) return
        jumpTo(workout.steps.indexOfFirst { it.testPhase == TestPhase.COOLDOWN })
    }

    /** `true` in einem Testblock und im Vorlauf davor: Dauer und Soll lassen sich nicht verstellen */
    private val fixedStep: Boolean get() = player.snapshot().step?.testPhase.let { it?.scored == true || it == TestPhase.LEAD_IN }

    fun adjustStep(deltaSeconds: Int) {
        if (!fixedStep) player.adjustCurrentStep(deltaSeconds)
    }

    /** Verstellt die Steigung, gegen die gerade frei gefahren wird, im Vorlauf die, mit der der All-out beginnt. */
    fun adjustGrade(deltaPct: Double) {
        val fit = gearFit.takeIf { !startGradeSet }
        if (fit != null) fit.adjust(deltaPct) else player.adjustGrade(deltaPct)
    }

    fun adjustBiasPercent(delta: Double) {
        if (!fixedStep) player.adjustBiasPercent(delta)
    }

    fun adjustBiasWatts(delta: Double) {
        if (fixedStep) return
        // Im freien ERG-Modus verstellen die Watt-Tasten direkt die Sollleistung.
        val step = player.snapshot().step
        if (step != null && step.openEnded && step.start != null) {
            val current = player.manualTargetW ?: step.start.watts(config.athlete.ftpW)
            player.manualTargetW = (current + delta).coerceIn(0.0, config.limits.targetCapW(config.athlete.ftpW).toDouble())
        } else {
            player.adjustBiasWatts(delta)
        }
    }

    fun resetBias() = player.resetBias()

    /** Setzt eine manuelle Runde. */
    fun lap() {
        if (player.status != PlayerStatus.RUNNING && player.status != PlayerStatus.PAUSED) return
        addLap(manual = true, name = "Runde ${_laps.size + 1}")
    }

    /** Merkt einen EKG-Ausschnitt von Hand vor (z. B. bei spürbarem Stolpern). */
    fun markEcg(nowMs: Long) {
        snapshotTrigger.onEvent(nowMs, SnapshotReason.MANUAL, trainer?.powerW, lastBpm)
    }

    /**
     * Setzt eine Ereignismarke (Seufzer, Atem anhalten, Trinken, Metronom) – nur während der gestarteten Fahrt.
     * [MarkerKind.METRONOME_ON] und [MarkerKind.METRONOME_OFF] wechseln einander ab: wer „Metronom“ drückt,
     * bekommt [metronomeToggle].
     *
     * @return die gesetzte Marke oder `null`, wenn gerade keine Fahrt läuft
     */
    fun mark(kind: MarkerKind, nowMs: Long): RideMarker? {
        if (player.status != PlayerStatus.RUNNING && player.status != PlayerStatus.PAUSED) return null
        val marker = RideMarker(nowMs, kind)
        _markers += marker
        when (kind) {
            MarkerKind.METRONOME_ON -> metronomeOn = true
            MarkerKind.METRONOME_OFF -> metronomeOn = false
            else -> Unit
        }
        state = state.copy(metronomeOn = metronomeOn, markerCount = _markers.size)
        return marker
    }

    /** Die passende Metronom-Marke zum aktuellen Stand: an, wenn es aus ist, sonst aus. */
    val metronomeToggle: MarkerKind get() = if (metronomeOn) MarkerKind.METRONOME_OFF else MarkerKind.METRONOME_ON

    /** Einbrüche und Extraschläge der Fahrt nach aktuellem Stand (für das Diagramm). */
    fun alphaMarks(): AlphaMarks = dfa.marks()

    private fun handle(events: List<PlayerEvent>) {
        for (event in events) {
            when (event) {
                is PlayerEvent.StepStarted -> {
                    val step = workout.steps[event.index]
                    halfwayStep = -1
                    closeStep(event.index)
                    if (step.testPhase?.scored == true) {
                        // Die Korrektur aus dem Einfahren soll nicht unbemerkt in Erholung und Ausfahren weitergelten
                        player.resetBias()
                        // Der All-out läuft mit der Steigung weiter, die am Ende des Vorlaufs anliegt
                        if (startGradeSet) player.gradePct(event.index - 1)?.let(player::setGrade)
                    }
                    startGradeSet = false
                    gearFit = if (step.testPhase == TestPhase.LEAD_IN) {
                        workout.steps.getOrNull(event.index + 1)?.free?.let { GearFit(it, config.physics, config.gearFit) }
                    } else {
                        null
                    }
                    // Der erste Abschnitt nach dem Start bringt immer Last auf die Beine
                    val change = changeInto(step, if (rideStarted) previousLoadW else null, player.snapshot().baseTargetW)
                    rideStarted = true
                    val pos = series.positionOf(event.index)
                    val workPos = pos?.takeIf { it.isWork }
                    val afterSeries = !event.manual && pos == null && series.positionOf(event.index - 1) != null
                    pendingEvents += RideEvent.StepStarted(
                        event.index, step.name, event.manual, change,
                        rep = workPos?.number, reps = workPos?.series?.reps,
                        shortSeries = pos != null && isShort(pos), afterSeries = afterSeries,
                    )
                    addLap(manual = false, name = step.name)
                }
                is PlayerEvent.Countdown -> {
                    val snap = player.snapshot()
                    val next = snap.nextStep
                    val change = if (next == null) LoadChange.END else changeInto(next, loadW(snap.step, snap.baseTargetW), snap.nextTargetW)
                    pendingEvents += RideEvent.Countdown(event.secondsLeft, change, next?.beginsTestPhase(snap.step) == true)
                }
                PlayerEvent.Finished -> {
                    closeStep(workout.steps.size)
                    pendingEvents += RideEvent.Finished
                }
            }
        }
    }

    /** Last eines Schritts für Signal und Ansage: das ERG-Soll, bei freier Fahrt im FTP-Test die erwartete Leistung. */
    private fun loadW(step: WorkoutStep?, targetW: Double?): Double? = targetW ?: step?.free?.expectedW?.toDouble()

    /** Richtung des Wechsels in [next] */
    private fun changeInto(next: WorkoutStep, fromW: Double?, targetW: Double?): LoadChange = when (next.testPhase) {
        // jede Stufe einer Rampe bringt mehr Last, auch wenn der Sprung anteilig klein ist
        TestPhase.RAMP -> LoadChange.UP
        // Der Vorlauf ist noch nicht der Start: Einzählen und Glocke gehören dem All-out, sonst tritt jemand zu früh an
        TestPhase.LEAD_IN -> LoadChange.SAME
        else -> LoadChange.between(fromW, loadW(next, targetW))
    }

    /** Serie kurzer Intervalle: Arbeit oder Pause dauert unter einer Minute. */
    private fun isShort(pos: SeriesPosition): Boolean {
        val work = pos.series.workIndexes.first()
        val rest = pos.series.restIndexes.firstOrNull()
        return player.stepDurationS(work) < SHORT_INTERVAL_S || (rest != null && player.stepDurationS(rest) < SHORT_INTERVAL_S)
    }

    /** Ziel-Trittfrequenz des nächsten Abschnitts, wenn sie neu ist oder sich um mindestens [CADENCE_CHANGE_RPM] ändert. */
    private fun cadenceChange(current: WorkoutStep, next: WorkoutStep): Int? {
        val target = cadenceTarget(next) ?: return null
        val now = cadenceTarget(current)
        return if (now == null || kotlin.math.abs(target - now) >= CADENCE_CHANGE_RPM) target else null
    }

    private fun cadenceTarget(step: WorkoutStep): Int? {
        val lo = step.cadenceLow
        val hi = step.cadenceHigh
        return when {
            lo != null && hi != null -> (lo + hi) / 2
            else -> lo ?: hi
        }
    }

    /**
     * Sprachansagen: Ankündigung des nächsten Abschnitts [announceLeadS] vor dem Wechsel und Halbzeit langer, harter
     * Abschnitte. In einer Serie kurzer Intervalle wird nur vor der Serie angekündigt; die Wiederholungen zählt
     * [RideEvent.StepStarted] mit.
     */
    private fun announce() {
        if (player.status != PlayerStatus.RUNNING) return
        val snap = player.snapshot()
        val step = snap.step ?: return
        val duration = snap.stepDurationS ?: return
        val remaining = snap.remainingInStepS ?: return
        val index = snap.stepIndex
        val currentPos = series.positionOf(index)
        val inShortSeries = currentPos != null && isShort(currentPos)

        // „erreicht oder unterschritten“ statt exakter Gleichheit, einmal je Abschnitt: Verkürzt man den Abschnitt
        // über die Ansage hinweg, kommt sie trotzdem (Befund N6); im Einzählen nicht mehr. Wird er danach wieder
        // verlängert oder neu begonnen, darf sie erneut kommen. Verglichen wird mit der Restzeit bei der Ansage, nicht
        // mit dem Vorlauf: der ändert sich mit dem Text (z. B. nach einer Leistungskorrektur).
        if (announcedStep == index && remaining > announcedAtS) announcedStep = -1
        if (announcedStep != index && remaining > WorkoutPlayer.COUNTDOWN_SECONDS && !(inShortSeries && index != currentPos!!.series.lastIndex)) {
            val event = upcoming(snap, step, remaining)
            if (event != null && worthAnnouncing(event, duration) && remaining <= announceLeadS(event)) {
                announcedStep = index
                announcedAtS = remaining
                pendingEvents += event
            }
        }

        // Halbzeit nur in langen, harten Abschnitten außerhalb kurzer Serien; die Arbeitsphase einer Serie langer
        // Intervalle zählt immer als hart (z. B. 3 × 4 min Kraftausdauer bei 84 % FTP)
        val hard = step.kind == StepKind.WORK || currentPos?.isWork == true ||
            (snap.baseTargetW ?: 0.0) >= HARD_FRACTION * player.ftpW
        if (!inShortSeries && hard && duration >= HALFWAY_MIN_STEP_S && halfwayStep != index &&
            snap.elapsedInStepS >= duration / 2 && remaining > ANNOUNCE_SECONDS
        ) {
            halfwayStep = index
            pendingEvents += RideEvent.Halfway(remaining)
        }
    }

    /**
     * Ob sich die Ankündigung [event] aus einem Abschnitt von [duration] Sekunden heraus lohnt. Kurze Abschnitte
     * (Sprint, letzte Pause einer 30/15-Serie, Stufe einer Treppe) sagen nur an, was wirklich fordert: eine neue Serie
     * oder einen langen, harten Abschnitt. „Gleich Erholung“ mitten im Sprint wäre nur Gerede, und nach einer Serie
     * sagt „Serie geschafft!“ schon alles.
     */
    private fun worthAnnouncing(event: RideEvent.Upcoming, duration: Int): Boolean {
        if (duration >= ANNOUNCE_MIN_STEP_S) return true
        val next = event.next ?: return false
        val hard = next.kind == StepKind.WORK || next.rep != null || (next.startW ?: 0) >= HARD_FRACTION * player.ftpW
        return next.series != null || (hard && (next.durationS ?: 0) >= SHORT_INTERVAL_S)
    }

    /** Ankündigung dessen, was nach dem laufenden Schritt kommt; `null` mitten in einer Serie kurzer Intervalle. */
    private fun upcoming(snap: PlayerSnapshot, step: WorkoutStep, remaining: Int): RideEvent.Upcoming? {
        val next = snap.nextStepIndex ?: return RideEvent.Upcoming(remaining, LoadChange.END, null)
        val nextStep = workout.steps[next]
        val nextPos = series.positionOf(next)
        val nextShort = nextPos != null && isShort(nextPos)
        if (nextShort && next != nextPos!!.series.firstIndex) return null
        val seriesPreview = if (nextShort) nextPos!!.series.let { s ->
            val rest = s.restIndexes.firstOrNull()
            SeriesPreview(
                reps = s.reps,
                workS = player.stepDurationS(s.workIndexes.first()),
                workW = player.targetRange(s.workIndexes.first())?.fromW,
                restS = rest?.let { player.stepDurationS(it) } ?: 0,
                restW = rest?.let { player.targetRange(it)?.fromW },
            )
        } else null
        val repPos = nextPos?.takeIf { it.isWork && !nextShort }
        val ramp = nextStep.testPhase == TestPhase.RAMP
        return RideEvent.Upcoming(
            remaining,
            changeInto(nextStep, loadW(step, snap.baseTargetW), snap.nextTargetW),
            phaseChange = nextStep.beginsTestPhase(step),
            next = StepPreview(
                name = nextStep.name,
                kind = nextStep.kind,
                // Eine Rampe endet erst mit der Ausbelastung, die Dauer der Stufe sagt nichts
                durationS = if (nextStep.openEnded || ramp) null else player.stepDurationS(next),
                startW = snap.nextTarget?.fromW,
                endW = snap.nextTarget?.toW,
                rep = repPos?.number,
                reps = repPos?.series?.reps,
                series = seriesPreview,
                cadenceRpm = cadenceChange(step, nextStep),
                nextRampStage = ramp && step.testPhase == TestPhase.RAMP,
                leadIn = nextStep.testPhase == TestPhase.LEAD_IN,
            ),
        )
    }

    private fun addLap(manual: Boolean, name: String) {
        // Eine Runde ohne Samples wird ersetzt statt verdoppelt (z. B. mehrfaches Springen).
        if (_laps.isNotEmpty() && _laps.last().startSampleIndex == _samples.size) _laps.removeAt(_laps.lastIndex)
        val mark = LapMark(_laps.size, _samples.size, name, manual, player.stepIndex)
        _laps += mark
        pendingLap = mark
        pendingEvents += RideEvent.LapStarted(mark.index, manual)
    }

    /** Prüft beim Verlassen eines stabilen Grundlagenblocks die aerobe Entkopplung. */
    private fun closeStep(nextIndex: Int) {
        val lap = _laps.lastOrNull() ?: return
        val stepIndex = lap.stepIndex ?: return
        if (stepIndex == nextIndex) return
        val step = workout.steps.getOrNull(stepIndex) ?: return
        val block = steadyBlock(stepIndex) ?: return
        val percent = blockDecoupling(block) ?: return
        decoupling = percent
        if (block.size >= config.timing.steadyBlockSeconds) pendingEvents += RideEvent.DecouplingHint(step.name, percent)
    }

    /** Die letzten zusammenhängenden Sekunden im Schritt [stepIndex], wenn er ein gleichmäßiger Grundlagenblock ist. */
    private fun steadyBlock(stepIndex: Int): List<RideSample>? {
        val step = workout.steps.getOrNull(stepIndex) ?: return null
        if (!isSteadyEndurance(step)) return null
        val from = _samples.indexOfLast { it.stepIndex != stepIndex } + 1
        return _samples.subList(from, _samples.size)
    }

    /** Entkopplung eines Blocks ohne dessen Einschwingzeit – für Anzeige und Hinweis dieselbe Rechnung. */
    private fun blockDecoupling(block: List<RideSample>): Double? {
        val b = block.drop(config.timing.decouplingSettleSeconds)
        return Decoupling.percent(
            DoubleArray(b.size) { b[it].powerW?.toDouble() ?: Double.NaN }, // Befund H4: Lücke ≠ 0 W
            DoubleArray(b.size) { b[it].heartRate?.toDouble() ?: 0.0 },
        )
    }

    private fun isSteadyEndurance(step: WorkoutStep): Boolean {
        if (step.isRamp || step.start == null || step.testPhase != null) return false
        if (step.kind == StepKind.WARMUP || step.kind == StepKind.COOLDOWN) return false
        val ftp = config.athlete.ftpW
        val mean = step.meanTargetW(ftp) ?: return false
        return ftp > 0 && mean / ftp <= 0.85
    }

    // ---- Sekundentakt ----

    fun tick(nowMs: Long): TickResult {
        tickCount++
        filteredAgo++
        val athlete = config.athlete

        // 1. R-R-Intervalle: roh speichern, Artefakte nur markieren
        val newBeats = ArrayList<RrBeat>()
        var rawBpm: Int? = null
        for (packet in heartPackets) {
            rawBpm = packet.measurement.bpm
            lastHeartMs = packet.timeMs
            newBeats += hrv.addPacket(packet.timeMs, packet.measurement.rrMs)
        }
        heartPackets.clear()
        // Aufgezeichnet werden nur Schläge der laufenden Fahrt. Schläge vor dem Start und in der Pause
        // würden die R-R-Reihe gegen die Zeitachse der FIT-Datei verschieben; die Auswertung (DFA a1,
        // Artefaktrate) läuft unabhängig davon durch.
        val recordedBeats: List<RrBeat> = if (player.status == PlayerStatus.RUNNING) newBeats else emptyList()
        _beats += recordedBeats
        // DFA α1 läuft auf genau den aufgezeichneten Schlägen – dieselbe Folge wie in der FIT-Datei
        for (b in recordedBeats) dfa.add(b.rrMs, b.timeMs)
        val artifacts = newBeats.count { it.isArtifact }
        val heartFresh = nowMs - lastHeartMs <= config.timing.staleMs
        if (rawBpm == null && heartFresh) rawBpm = lastBpm
        if (!heartFresh) rawBpm = null
        lastBpm = rawBpm

        // 2. Herzfrequenz für die Regelung plausibilisieren
        val filtered = hrFilter.accept(rawBpm, rrSuspect = artifacts > 0)
        // Angezeigt und aufgezeichnet wird der plausibilisierte Wert: ein Störimpuls soll weder die
        // Kurve noch die Maximal-HF der Aktivität verfälschen. Die R-R-Reihe bleibt davon unberührt.
        // Ohne frische Gurtdaten kein Wert: Der Filter hält für die Regelung noch einige Sekunden, die Anzeige
        // stand dadurch bis zu 12 s nach dem Ausfall (Befund M6).
        val shownBpm = filtered.bpm?.takeIf { heartFresh }?.roundToInt()
        val trainerNow = trainer?.takeIf { nowMs - it.timeMs <= config.timing.staleMs }
        if (trainerResumed) {
            trainerResumed = false
            // Befund M9: nach einem Funkloch des Trainers nicht mit voller Last weiter, sondern neu einblenden
            if (player.status == PlayerStatus.RUNNING) softStart.trigger()
        }
        if (artifacts > 0) {
            filteredAgo = 0
            pendingEvents += RideEvent.ArtifactsFiltered(artifacts)
            snapshotTrigger.onEvent(nowMs, SnapshotReason.RR_ARTIFACT, trainerNow?.powerW, rawBpm)
        }
        if (filtered.rejected && rawBpm != null) {
            filteredAgo = 0
            pendingEvents += RideEvent.HrSpikeFiltered(rawBpm)
            snapshotTrigger.onEvent(nowMs, SnapshotReason.HR_JUMP, trainerNow?.powerW, rawBpm)
        }

        // 3. Robuster DFA α1 jede Sekunde (rechnet nur das Ende neu); Atemfrequenz aus R-R alle fünf Sekunden
        dfa.update()
        val provisional = dfa.provisional?.takeIf {
            heartFresh && nowMs - it.wallEndMs <= (config.robustDfa.holdSeconds * 1000).toLong()
        }?.window
        if (provisional == null) alphaHistory.clear() // Befund M9: Gurtausfall, kein Trend über die Lücke
        if (tickCount % config.timing.hrvUpdateSeconds == 0) {
            provisional?.exportedAlpha1?.let {
                alphaHistory.addLast(it)
                while (alphaHistory.size > config.timing.alphaTrendValues) alphaHistory.removeFirst()
            }
        }
        if (tickCount % config.timing.hrvUpdateSeconds == 0 && hrv.totalBeats > 0) {
            val snap = hrv.compute(nowMs)
            hrvSnapshot = if (heartFresh) snap else null
        }
        val hrvNow = hrvSnapshot

        // 3b. Atemfrequenz: aus der Brustkorbbewegung, sobald sie eine gültige Schätzung liefert (Median der gültigen
        // Schätzungen der letzten 30 s). Sonst gilt die Schätzung aus den R-R-Intervallen (Sinusarrhythmie).
        // Früher schaltete schon der bloße Beschleunigungsstrom die R-R-Schätzung ab; beim Treten verwirft die
        // Bewegungsschätzung aber praktisch jedes Fenster, und die Atmung fehlte in Anzeige und FIT ganz
        // (Fahrt 19.12.: 0 von 3660 Werten). Die Anzeige hält den letzten gültigen Wert [EngineConfig.respirationHoldSeconds].
        val accFresh = nowMs - accRespiration.lastDataMs <= config.timing.accFreshMs
        if (tickCount % config.timing.hrvUpdateSeconds == 0) {
            val est = if (accFresh) accRespiration.estimate(nowMs, trainerNow?.cadenceRpm) else null
            if (est != null) accEstimates.addLast(nowMs to est)
            while (accEstimates.isNotEmpty() && nowMs - accEstimates.first().first > config.timing.accHoldMs) accEstimates.removeFirst()
            accRespirationRate = if (accFresh && accEstimates.isNotEmpty()) median(accEstimates.map { it.second }) else null
        }
        val motionRate = accRespirationRate?.takeIf { accFresh }
        val respirationFromMotion = motionRate != null
        val respirationNow = motionRate ?: hrvNow?.respirationRate?.takeIf { heartFresh }
        // Haltezeit ab der letzten Messung, auf der der Wert beruht (Befund M6: vorher 21 s statt 15 s)
        val measuredAt = if (respirationFromMotion) accRespiration.lastDataMs else lastHeartMs
        val respirationDisplay = respirationShown.update(respirationNow, nowMs, measuredAt)

        // 4. Sekundenwert aufzeichnen und Workout fortschreiben
        val before = player.snapshot()
        var sample: RideSample? = null
        val running = player.status == PlayerStatus.RUNNING
        if (running) {
            val power = trainerNow?.powerW
            val trainerSpeed = trainerNow?.speedKmh?.takeIf { config.useTrainerSpeed }
            if (trainerSpeed != null) {
                speedModel.reset(trainerSpeed / 3.6, speedModel.distance + trainerSpeed / 3.6)
            } else {
                speedModel.step(power?.toDouble() ?: 0.0)
            }
            metrics.add(power?.toDouble())
            power3s.add(power?.toDouble() ?: 0.0)
            power10s.add(power?.toDouble() ?: 0.0)
            sample = RideSample(
                timeMs = nowMs,
                elapsedS = _samples.size + 1,
                powerW = power,
                heartRate = shownBpm,
                cadence = trainerNow?.cadenceRpm?.roundToInt(),
                speedMs = speedModel.speed,
                distanceM = speedModel.distance,
                targetW = lastCommandW,
                baseTargetW = before.baseTargetW?.roundedOrNull(),
                reductionW = lastReductionW,
                // α1 und Qualität trägt [assignFinals] nach, sobald das Fenster final ist
                respiration = respirationNow,
                stepIndex = before.stepIndex,
                lapIndex = max(0, _laps.size - 1),
            )
            _samples += sample
            assignFinals()
            // Außerhalb eines Blocks bleibt der Wert des letzten stehen
            if (_samples.size % 10 == 0) steadyBlock(sample.stepIndex)?.let(::blockDecoupling)?.let { decoupling = it }
            val stepEvents = player.tick()
            if (rampGivenUp(before, power)) {
                endTest()
            } else {
                handle(stepEvents)
                fitGear(before.stepIndex, trainerNow)
                announce()
            }
        }

        // 5. Regelung: HR+ und DFA-Wächter wirken auf das Soll der kommenden Sekunde
        val now = player.snapshot()
        val step = now.step
        // Ein nicht endliches Soll (z. B. NaN aus einer Workout-Datei) gilt als „kein ERG-Ziel“ statt den Takt mit
        // einer Ausnahme abzubrechen (Befund H3)
        val base = now.baseTargetW?.takeIf { player.status == PlayerStatus.RUNNING && it.isFinite() }
        // Freie Fahrt gegen eine Steigung (All-out im FTP-Test)
        val grade = now.gradePct?.takeIf { player.status == PlayerStatus.RUNNING && base == null }
        // Die Stufen einer Rampe liegen fest und enden bei der Ausbelastung; ein Vielfaches einer zu niedrig hinterlegten
        // FTP würde sie kappen und das Ergebnis verfälschen
        val capW = if (step?.testPhase == TestPhase.RAMP) config.limits.maxTargetW else config.limits.targetCapW(config.athlete.ftpW)
        previousLoadW = loadW(step, now.baseTargetW)
        // Grenze des Abschnitts: HF-Vorgabe des Schritts, sonst Zonen-Automatik, sonst feste Grenze
        val choice = resolveHrLimit(step, now.baseTargetW)
        val limitBpm = choice.effectiveBpm(config.hrLimitOffsetBpm)
        var ceiling = config.hrPlus.boostCeilingW
        // Mit Zonen-Grenze hebt HR+ nie über den Leistungsbereich des Schritts hinaus an
        if (choice.source == HrLimitSource.ZONE && ceiling != null && choice.ceilingW != null) {
            ceiling = min(ceiling, choice.ceilingW)
        }
        val wanted = config.hrPlus.copy(limitBpm = limitBpm, boostCeilingW = ceiling)
        if (hrPlus.config != wanted) hrPlus.config = wanted
        val hrActive = config.hrPlusEnabled && (step?.hrPlus ?: true) && choice.regulates
        val dfaActive = config.dfaGuardEnabled && (step?.hrPlus ?: true)
        var command: Int? = null
        var gradeCommand: Double? = null
        var hrState = if (config.hrPlusEnabled) LimiterState.IDLE else LimiterState.OFF
        var dfaState = if (config.dfaGuardEnabled) LimiterState.IDLE else LimiterState.OFF
        var hrReduction = 0.0
        var dfaReduction = 0.0
        var smoothed: Double? = null
        if (player.status == PlayerStatus.RUNNING) {
            // Wird nicht oder weit unter Soll getreten, hebt HR+ nicht an (sinkender Puls im Stand)
            val pedaling = (power3s.mean ?: 0.0) >= max(config.timing.pedalingMinW, config.timing.pedalingMinFraction * (lastCommandW ?: 0))
            val hrOut = hrPlus.update(base, filtered.bpm, hrActive, pedaling)
            hrState = hrOut.state
            hrReduction = hrOut.reductionW
            smoothed = hrOut.smoothedHr
            if (base != null) {
                val room = max(0.0, base - hrOut.floorW - hrReduction)
                val dfaOut = dfaGuard.update(
                    alpha1 = provisional?.exportedAlpha1,
                    quality = provisional?.quality,
                    maxReductionW = room,
                    active = dfaActive,
                    rhythmDominates = provisional?.rhythmDominates == true,
                )
                dfaState = dfaOut.state
                dfaReduction = dfaOut.reductionW
                val target = softStart.apply(base - hrReduction - dfaReduction)
                val wanted = if (target.isFinite()) target.roundToInt().coerceAtLeast(0) else 0
                // Sicherheitsgrenze (Befund H2): nie mehr als SafetyLimits an den Trainer
                val rounded = min(wanted, capW)
                if (wanted > capW && cappedStep != now.stepIndex) {
                    cappedStep = now.stepIndex
                    pendingEvents += RideEvent.TargetCapped(wanted, capW)
                }
                secondsSinceCommand++
                // Senden bei Änderung, sonst alle zehn Sekunden zur Auffrischung
                if (rounded != lastCommandW || secondsSinceCommand >= config.timing.commandRefreshSeconds) {
                    command = rounded
                    lastCommandW = rounded
                    secondsSinceCommand = 0
                }
            } else {
                lastCommandW = null
                softStart.cancel()
            }
            if (grade != null) {
                secondsSinceCommand++
                if (grade != lastGradePct || secondsSinceCommand >= config.timing.commandRefreshSeconds) {
                    gradeCommand = grade
                    secondsSinceCommand = 0
                }
            }
            lastGradePct = grade
        } else if (player.status == PlayerStatus.PAUSED) {
            // In der Pause gibt der Controller den Trainer frei (Befund M9); nach dem Fortsetzen geht das Soll sofort
            // wieder hinaus, auch wenn es sich nicht geändert hat.
            lastCommandW = null
            lastGradePct = null
        }
        if (implausibleTrainerValues > reportedImplausible && tickCount % IMPLAUSIBLE_REPORT_SECONDS == 0) {
            pendingEvents += RideEvent.ImplausibleTrainerData(implausibleTrainerValues - reportedImplausible)
            reportedImplausible = implausibleTrainerValues
        }
        val totalReduction = (hrReduction + dfaReduction).roundToInt()
        if (totalReduction != lastReductionW) {
            pendingEvents += RideEvent.LimiterChanged(totalReduction, lastReductionW)
            lastReductionW = totalReduction
        }

        // 6. EKG-Ausschnitt, sobald die Nachlaufzeit im Puffer liegt
        val snapshot = snapshotTrigger.poll(nowMs, ecgBuffer, _beats.takeLast(60))
        if (snapshot != null) {
            _snapshots += snapshot
            pendingEvents += RideEvent.SnapshotSaved(snapshot.reason)
        }

        // 7. Anzeigezustand
        val livePower = trainerNow?.powerW
        val lapStart = _laps.lastOrNull()?.startSampleIndex ?: 0
        state = RideState(
            status = player.status,
            player = now,
            workoutName = workout.name,
            powerW = livePower,
            power3sW = power3s.mean,
            power10sW = power10s.mean,
            cadenceRpm = trainerNow?.cadenceRpm?.roundToInt(),
            heartRate = shownBpm,
            smoothedHr = smoothed ?: filtered.bpm,
            powerZone = livePower?.let { athlete.powerZone(it.toDouble()) },
            hrZone = shownBpm?.let { athlete.hrZone(it.toDouble()) },
            // in der Pause das Soll, das nach dem Fortsetzen gilt (auch nach „Nächster“ in der Pause, Befund M9)
            targetW = if (player.status == PlayerStatus.PAUSED) {
                now.baseTargetW?.roundedOrNull()?.let { min(it, capW) }
            } else {
                lastCommandW
            },
            baseTargetW = now.baseTargetW?.roundedOrNull(),
            gradePct = now.gradePct.takeIf { now.baseTargetW == null },
            ftpTest = testProgress(now),
            hrReductionW = hrReduction.roundToInt(),
            dfaReductionW = dfaReduction.roundToInt(),
            hrPlusEnabled = config.hrPlusEnabled,
            hrPlusActive = hrActive,
            hrPlusState = hrState,
            hrLimitBpm = limitBpm,
            hrLimitSource = choice.source,
            hrLimitZone = choice.hrZone,
            dfaGuardEnabled = config.dfaGuardEnabled,
            dfaGuardState = dfaState,
            alpha1 = provisional?.exportedAlpha1,
            alpha1Quality = provisional?.quality,
            alpha1Reasons = provisional?.reasons ?: emptyList(),
            alpha1Trend = alphaTrend(),
            metronomeOn = metronomeOn,
            markerCount = _markers.size,
            filteredRecently = filteredAgo <= config.timing.filterNoticeSeconds,
            respirationRate = respirationDisplay,
            respirationFromMotion = respirationFromMotion,
            speedKmh = speedModel.speed * 3.6,
            distanceKm = speedModel.distance / 1000.0,
            avgPowerW = metrics.avgPowerW,
            normalizedPowerW = metrics.normalizedPowerW,
            intensityFactor = metrics.intensityFactor,
            tss = metrics.tss,
            workKj = metrics.workKj,
            decouplingPct = decoupling,
            lapIndex = max(0, _laps.size - 1),
            lapElapsedS = _samples.size - lapStart,
            throttledSeconds = hrPlus.throttledSeconds + dfaGuard.throttledSeconds,
            snapshotCount = _snapshots.size,
            softStartActive = softStart.active,
            trainerFresh = trainerNow != null,
            heartFresh = heartFresh,
            ecgFresh = nowMs - lastEcgMs <= config.timing.staleMs,
            sampleCount = _samples.size,
        )

        val events = pendingEvents.toList()
        pendingEvents.clear()
        val lap = pendingLap
        pendingLap = null
        val probe = EngineProbe(
            rawHeartRate = rawBpm,
            hrRejected = filtered.rejected,
            heartAgeMs = (nowMs - lastHeartMs).takeIf { lastHeartMs > 0 },
            trainerAgeMs = trainer?.let { nowMs - it.timeMs },
            accFresh = accFresh,
            respirationMotion = accRespirationRate,
            motionEstimates = accEstimates.size,
            respirationRr = hrvNow?.respirationRate,
            rmssdMs = hrvNow?.rmssdMs,
            meanRrMs = hrvNow?.meanRrMs,
            fastArtifactPct = hrvNow?.artifactPct,
            alphaWindow = dfa.provisional?.window,
            alphaFinalCount = dfa.finals.size,
            arrivedBeats = newBeats,
        )
        return TickResult(state, sample, recordedBeats, command, events, snapshot, lap, probe, gradeCommand)
    }

    /**
     * `true`, wenn der Fahrer in der Rampe eines FTP-Tests aufgehört hat zu treten. Sekunden ohne Messwert sind ein
     * Funkloch und zählen weder als Abbruch noch als Weiterfahren.
     */
    private fun rampGivenUp(before: PlayerSnapshot, powerW: Int?): Boolean {
        val timing = config.timing
        if (before.step?.testPhase != TestPhase.RAMP) {
            rampIdleS = 0
        } else if (powerW != null) {
            val idle = powerW < timing.rampStopFraction * (before.baseTargetW ?: 0.0)
            val rampS = _samples.count { workout.steps[it.stepIndex].testPhase == TestPhase.RAMP }
            rampIdleS = if (idle && rampS > timing.rampStopAfterSeconds) rampIdleS + 1 else 0
        }
        return rampIdleS > timing.rampStopSeconds
    }

    /**
     * Vorlauf vor einem All-out: Solange der Fahrer in der Ebene rollt, misst [GearFit] den Gang. Mit dem Einzählen geht die
     * passende Steigung an den Trainer, damit sie zum Start voll anliegt.
     *
     * @param steppedFrom Schritt der abgelaufenen Sekunde; beim Beginn des Vorlaufs stammen die Werte noch aus dem ERG-Modus
     */
    private fun fitGear(steppedFrom: Int, data: TrainerData?) {
        val fit = gearFit ?: return
        if (startGradeSet || steppedFrom != player.stepIndex) return
        val remaining = player.snapshot().remainingInStepS ?: return
        if (remaining > config.gearFit.applyS) {
            fit.add(data?.powerW, data?.cadenceRpm)
        } else {
            player.setGrade(fit.startGradePct)
            startGradeSet = true
            pendingEvents += RideEvent.StartGradeSet(fit.leadIn())
        }
    }

    private fun testProgress(now: PlayerSnapshot): FtpTestProgress? {
        val phase = now.step?.testPhase ?: return null
        val result = FtpTestEvaluator.evaluate(workout, _samples) ?: return null
        return FtpTestProgress(
            phase = phase,
            result = result,
            previousFtpW = startFtpW,
            finished = phase == TestPhase.COOLDOWN || now.status == PlayerStatus.FINISHED,
            stopInS = if (rampIdleS > 0 && phase == TestPhase.RAMP) config.timing.rampStopSeconds + 1 - rampIdleS else null,
            lead = gearFit?.let { fit -> now.gradePct?.takeIf { startGradeSet }?.let(fit::leadIn) ?: fit.leadIn() },
        )
    }

    /** Letzter Anzeigezustand (ohne neue Sekunde zu verarbeiten). */
    fun currentState(): RideState = state

    /** Gerade geltende HR+-Grenze samt Herkunft; [rawBpm] ist der Wert vor der persönlichen Korrektur. */
    private data class LimitChoice(
        val source: HrLimitSource,
        val rawBpm: Int,
        val hrZone: Int?,
        val ceilingW: Double?,
    ) {
        /** `false`: HR+ ruht in diesem Abschnitt */
        val regulates: Boolean get() = source != HrLimitSource.NO_LIMIT && source != HrLimitSource.RECOVERY

        /** Die Korrektur gilt nur für automatisch ermittelte Grenzen; die feste Grenze stellt man direkt ein. */
        fun effectiveBpm(offset: Int): Int = when (source) {
            HrLimitSource.WORKOUT, HrLimitSource.ZONE -> (rawBpm + offset).coerceIn(HR_LIMIT_MIN, HR_LIMIT_MAX)
            else -> rawBpm
        }
    }

    /**
     * Bestimmt die HR+-Grenze des Abschnitts. Reihenfolge: HF-Obergrenze des Workout-Schritts, Ruhe in
     * Erholungsabschnitten, Zonen-Automatik, feste Grenze.
     *
     * @param targetW Sollleistung inkl. Bias, auch vor dem Start und in der Pause; `null` ohne ERG-Ziel
     */
    private fun resolveHrLimit(step: WorkoutStep?, targetW: Double?): LimitChoice {
        val manual = LimitChoice(HrLimitSource.MANUAL, config.hrPlus.limitBpm, null, null)
        val stepLimit = step?.hrHighBpm?.takeIf { config.useWorkoutHrAsLimit }
        if (stepLimit != null) return LimitChoice(HrLimitSource.WORKOUT, stepLimit, null, null)
        if (!config.hrLimitFromZone && !config.hrPlusRestInRecovery) return manual
        if (targetW == null) return manual
        val zone = ZoneHrLimit.forTarget(config.athlete, targetW)
        // Schaltet das Workout HR+ für den Schritt ausdrücklich ein, bleibt es auch in Zone 1 aktiv
        if (config.hrPlusRestInRecovery && zone.powerZone == 1 && step?.hrPlus != true) {
            return LimitChoice(HrLimitSource.RECOVERY, config.hrPlus.limitBpm, null, null)
        }
        if (!config.hrLimitFromZone) return manual
        val limit = zone.limitBpm ?: return LimitChoice(HrLimitSource.NO_LIMIT, config.hrPlus.limitBpm, null, null)
        return LimitChoice(HrLimitSource.ZONE, limit, zone.hrZone, zone.ceilingW)
    }

    /**
     * Trägt finale α1-Werte in die Sekundenwerte ein, deren Zuordnung feststeht: Es gibt schon ein finales
     * Fenster, das danach endet. Die Werte gleichen denen, die [Alpha1Final] nach der Fahrt berechnet.
     */
    private fun assignFinals() {
        val lastEnd = dfa.finals.lastOrNull()?.wallEndMs ?: return
        while (finalSampleIndex < _samples.size && _samples[finalSampleIndex].timeMs < lastEnd) {
            val s = _samples[finalSampleIndex]
            val w = finalLookup.at(s.timeMs)
            if (w != null) _samples[finalSampleIndex] = s.copy(alpha1 = w.exportedAlpha1, alpha1Quality = w.quality)
            finalSampleIndex++
        }
    }

    private fun alphaTrend(): Int {
        if (alphaHistory.size < config.timing.alphaTrendValues) return 0
        val delta = alphaHistory.last() - alphaHistory.first()
        return when {
            delta > config.timing.alphaTrendDelta -> 1
            delta < -config.timing.alphaTrendDelta -> -1
            else -> 0
        }
    }

    /** Daten für die FIT-Datei. */
    fun export(name: String = workout.name, virtualActivity: Boolean = false, appVersion: Int = 100) =
        de.ergcockpit.core.fit.RideExport(
            name = name,
            samples = _samples.toList(),
            beats = _beats.toList(),
            laps = _laps.toList(),
            ftpW = config.athlete.ftpW,
            virtualActivity = virtualActivity,
            appVersion = appVersion,
            markers = _markers.toList(),
        )

    companion object {
        /** kürzester Vorlauf einer Ankündigung vor dem Wechsel; lange Texte beginnen früher */
        const val ANNOUNCE_SECONDS = 10

        /** kürzere Abschnitte sagen den nächsten nur an, wenn er wirklich fordert (siehe [worthAnnouncing]) */
        const val ANNOUNCE_MIN_STEP_S = 20

        /** Arbeit oder Pause unter dieser Dauer macht eine Serie „kurz“ (z. B. 30/15, 40/20) */
        const val SHORT_INTERVAL_S = 60

        /** so viel bleibt vor der Rampe, wenn man das Einfahren abkürzt (vor einem All-out liegt der Vorlauf) */
        const val TEST_LEAD_S = 15

        /** ab dieser Dauer sagt die Stimme in harten Abschnitten die Halbzeit an */
        const val HALFWAY_MIN_STEP_S = 120

        /** ab diesem Anteil der FTP gilt ein Abschnitt als hart */
        const val HARD_FRACTION = 0.88

        private fun median(values: List<Double>): Double {
            val s = values.sorted()
            return if (s.size % 2 == 1) s[s.size / 2] else 0.5 * (s[s.size / 2 - 1] + s[s.size / 2])
        }

        /** Kleinere Änderungen der Ziel-Trittfrequenz werden nicht angesagt. */
        const val CADENCE_CHANGE_RPM = 5
        const val HR_LIMIT_MIN = 80
        const val HR_LIMIT_MAX = 220
        const val HR_OFFSET_MAX = 20

        /** unplausible Trainerwerte werden höchstens so oft gemeldet */
        const val IMPLAUSIBLE_REPORT_SECONDS = 60
    }
}

/** gerundeter Wert oder `null` bei NaN/unendlich (roundToInt würfe dort eine Ausnahme, Befund H3) */
internal fun Double.roundedOrNull(): Int? = if (isFinite()) roundToInt() else null
