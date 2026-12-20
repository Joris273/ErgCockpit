package de.ergcockpit.ride

import android.content.Context
import android.os.SystemClock
import de.ergcockpit.core.control.HrLimitSource
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.dsp.robust.AlphaMarks
import de.ergcockpit.core.dsp.robust.RobustDfaConfig
import de.ergcockpit.core.dsp.robust.TimedAlphaWindow
import de.ergcockpit.core.engine.LoadChange
import de.ergcockpit.core.engine.MarkerKind
import de.ergcockpit.core.engine.RideEngine
import de.ergcockpit.core.engine.RideEvent
import de.ergcockpit.core.engine.RideMarker
import de.ergcockpit.core.engine.RideSample
import de.ergcockpit.core.engine.RideState
import de.ergcockpit.core.engine.WindowLookup
import de.ergcockpit.core.sound.Announcements
import de.ergcockpit.core.sound.CueSounds
import de.ergcockpit.core.sound.Note
import de.ergcockpit.core.workout.PlayerStatus
import de.ergcockpit.data.AppLog
import de.ergcockpit.data.RecordingChunk
import de.ergcockpit.data.SessionRepository
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.device.DeviceManager
import de.ergcockpit.remote.UploadCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.max

/**
 * Was das α1-Diagramm über der finalen Linie zeigt: den vorläufigen Ausläufer, ausgeschlossene Einbrüche und
 * Extraschläge sowie die Ereignismarken – alle in Wanduhrzeit, [ChartData.of] legt sie auf die Fahrsekunden.
 */
class AlphaOverlay(
    val pending: List<TimedAlphaWindow> = emptyList(),
    val marks: AlphaMarks = AlphaMarks.EMPTY,
    val markers: List<RideMarker> = emptyList(),
    val cfg: RobustDfaConfig = RobustDfaConfig(),
)

/**
 * Verlauf der Fahrt für die Diagramme, auf wenige hundert Punkte verdichtet. Fehlende Werte sind NaN.
 * Die Zeitachse zählt Fahrsekunden (Pausen fallen heraus); [alpha1] ist der finale Wert, [alpha1Provisional]
 * der noch nicht finale Rest am Ende.
 */
class ChartData(
    val seconds: IntArray,
    val power: FloatArray,
    val heartRate: FloatArray,
    val target: FloatArray,
    val alpha1: FloatArray,
    val alpha1Provisional: FloatArray = FloatArray(seconds.size) { Float.NaN },
    /** ausgeschlossene HF-Einbrüche in Fahrsekunden */
    val transients: List<ClosedFloatingPointRange<Float>> = emptyList(),
    /** Extraschläge/Artefakte in Fahrsekunden */
    val extraBeats: FloatArray = FloatArray(0),
    val markers: List<Pair<Float, MarkerKind>> = emptyList(),
) {
    val size: Int get() = seconds.size

    companion object {
        val EMPTY = ChartData(IntArray(0), FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0))

        fun of(samples: List<RideSample>, overlay: AlphaOverlay? = null, maxPoints: Int = 480): ChartData {
            if (samples.isEmpty()) return EMPTY
            val bucket = max(1, ceil(samples.size / maxPoints.toDouble()).toInt())
            val n = (samples.size + bucket - 1) / bucket
            val seconds = IntArray(n)
            val power = FloatArray(n)
            val hr = FloatArray(n)
            val target = FloatArray(n)
            val alpha = FloatArray(n)
            val provisional = FloatArray(n) { Float.NaN }
            // vorläufige Werte nur für Samples, denen noch kein finales Fenster zugeordnet ist
            val tail = DoubleArray(samples.size) { Double.NaN }
            if (overlay != null && overlay.pending.isNotEmpty()) {
                val firstOpen = samples.indexOfLast { it.alpha1Quality != null } + 1
                val lookup = WindowLookup(overlay.pending, overlay.cfg)
                for (k in firstOpen until samples.size) lookup.at(samples[k].timeMs)?.exportedAlpha1?.let { tail[k] = it }
            }
            for (i in 0 until n) {
                val from = i * bucket
                val to = minOf(samples.size, from + bucket)
                seconds[i] = to
                power[i] = mean(samples, from, to) { it.powerW?.toDouble() }
                hr[i] = mean(samples, from, to) { it.heartRate?.toDouble() }
                target[i] = mean(samples, from, to) { it.targetW?.toDouble() }
                alpha[i] = mean(samples, from, to) { it.alpha1 }
                var sum = 0.0
                var count = 0
                for (k in from until to) if (!tail[k].isNaN()) { sum += tail[k]; count++ }
                if (count > 0) provisional[i] = (sum / count).toFloat()
            }
            if (overlay == null) return ChartData(seconds, power, hr, target, alpha, provisional)
            val times = LongArray(samples.size) { samples[it].timeMs }
            fun second(ms: Long) = rideSecond(times, ms)
            return ChartData(
                seconds, power, hr, target, alpha, provisional,
                transients = overlay.marks.transients.map { second(it.first)..second(it.last) },
                extraBeats = FloatArray(overlay.marks.extraBeats.size) { second(overlay.marks.extraBeats[it]) },
                markers = overlay.markers.map { second(it.timeMs) to it.kind },
            )
        }

        /**
         * Fahrsekunde (0 … Zahl der Samples) zu einer Wanduhrzeit: Sample k deckt die Sekunde vor seinem
         * Zeitstempel ab, also die Fahrsekunden k … k + 1. Zeiten in einer Pause landen am Pausenbeginn.
         */
        fun rideSecond(times: LongArray, ms: Long): Float {
            if (times.isEmpty()) return 0f
            var a = 0
            var b = times.size
            while (a < b) {
                val m = (a + b) ushr 1
                if (times[m] < ms) a = m + 1 else b = m
            }
            if (a >= times.size) return times.size.toFloat()
            val into = ((times[a] - ms) / 1000f).coerceIn(0f, 1f)
            return a + 1 - into
        }

        private inline fun mean(samples: List<RideSample>, from: Int, to: Int, value: (RideSample) -> Double?): Float {
            var sum = 0.0
            var count = 0
            for (i in from until to) {
                val v = value(samples[i]) ?: continue
                sum += v
                count++
            }
            return if (count == 0) Float.NaN else (sum / count).toFloat()
        }
    }
}

/**
 * Bindeglied zwischen Geräten, [RideEngine], Datenbank und Oberfläche.
 *
 * Die Engine läuft auf einem eigenen, einsträngigen Dispatcher: Sensorwerte, Bedienung und der
 * Sekundentakt kommen dort nacheinander an. Aufgezeichnet wird in den Speicher der Engine und
 * alle fünf Sekunden zusätzlich in die Datenbank, damit ein Absturz höchstens diese Sekunden kostet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RideController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settings: SettingsStore,
    private val devices: DeviceManager,
    private val sessions: SessionRepository,
    private val uploads: UploadCoordinator,
    private val log: AppLog,
) {
    private sealed interface Command {
        data class Erg(val watts: Int) : Command
        data object FreeRide : Command
    }

    private sealed interface WriteJob {
        class Append(val sessionId: Long, val chunk: RecordingChunk) : WriteJob
        class Barrier(val done: CompletableDeferred<Unit>) : WriteJob
    }

    private val engineDispatcher = Dispatchers.Default.limitedParallelism(1)

    // nur auf dem Engine-Dispatcher angefasst
    private var engine: RideEngine? = null
    private var sessionId: Long? = null
    private var resumeStep = 0
    private var persistedSamples = 0
    private var persistedBeats = 0
    private var persistedSnapshots = 0
    private var persistedMarkers = 0
    private var sinceFlush = 0
    private var freeRide = false
    private var rideJob: Job? = null

    private val loaded = MutableStateFlow<Workout?>(null)
    val workout: StateFlow<Workout?> get() = loaded
    private val rideState = MutableStateFlow(RideState())
    val state: StateFlow<RideState> get() = rideState
    private val chartData = MutableStateFlow(ChartData.EMPTY)
    val chart: StateFlow<ChartData> get() = chartData
    private val isRecording = MutableStateFlow(false)

    /** `true` zwischen Start und Abschluss einer Aufzeichnung */
    val recording: StateFlow<Boolean> get() = isRecording
    private val finished = MutableStateFlow<Long?>(null)

    /** Kennung der zuletzt abgeschlossenen Sitzung, bis die Oberfläche sie angezeigt hat */
    val lastFinished: StateFlow<Long?> get() = finished
    private val rideEvents = MutableSharedFlow<RideEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<RideEvent> get() = rideEvents
    private val notices = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** kurze Hinweise für die Oberfläche */
    val messages: SharedFlow<String> get() = notices
    private val accepted = MutableStateFlow<Boolean?>(null)

    /** ob der Trainer das letzte Sollwert-Kommando bestätigt hat; `null`, solange keines gesendet wurde */
    val trainerAccepted: StateFlow<Boolean?> get() = accepted

    private val commands = Channel<Command>(Channel.CONFLATED)
    private val writes = Channel<WriteJob>(Channel.UNLIMITED)
    private val accRecorder = AccRecorder(sessions::accFile)
    private val ducker = AudioDucker(context)
    private val cues = CuePlayer(ducker)
    private val voice = VoiceCoach(context, ducker) { message -> log.warn(TAG, message) }

    @Volatile
    private var discardOnFinish = false

    init {
        scope.launch(Dispatchers.IO) {
            for (job in writes) {
                when (job) {
                    is WriteJob.Append -> try {
                        sessions.append(job.sessionId, job.chunk)
                    } catch (e: Exception) {
                        log.warn(TAG, "Zwischenspeichern fehlgeschlagen: ${e.message}")
                    }
                    is WriteJob.Barrier -> job.done.complete(Unit)
                }
            }
        }
        scope.launch {
            for (command in commands) {
                val link = devices.trainer.value ?: continue
                accepted.value = when (command) {
                    is Command.Erg -> link.setTargetPower(command.watts)
                    Command.FreeRide -> {
                        val s = settings.settings.value
                        link.setSimulation(gradePct = 0.0, crr = s.crr, cwKgM = 0.5 * s.rho * s.cdA)
                    }
                }
            }
        }
    }

    private fun onEngine(block: suspend (RideEngine) -> Unit) {
        scope.launch(engineDispatcher) { engine?.let { block(it) } }
    }

    /** Lädt ein Workout ins Cockpit. Die Aufzeichnung beginnt erst mit [start]. */
    fun load(workout: Workout, resumeAtStep: Int = 0) {
        if (isRecording.value) return
        val previous = rideJob
        rideJob = scope.launch(engineDispatcher) {
            previous?.cancel()
            previous?.join()
            val e = RideEngine(workout, settings.settings.value.engineConfig())
            engine = e
            sessionId = null
            resumeStep = resumeAtStep
            freeRide = false
            accepted.value = null
            loaded.value = workout
            chartData.value = ChartData.EMPTY
            rideState.value = e.currentState()
            launch { devices.trainerData.collect { e.onTrainerData(it) } }
            launch { devices.heartPackets.collect { e.onHeartRate(it) } }
            launch { devices.ecgPackets.collect { e.onEcg(it) } }
            launch {
                devices.accPackets.collect { p ->
                    e.onAcc(p)
                    sessionId?.let { id -> if (isRecording.value) accRecorder.write(id, p) }
                }
            }
            launch { settings.settings.collect { s -> e.updateConfig { s.engineConfig() } } }
            tickLoop(e)
            coroutineContext.cancelChildren()
        }
    }

    /** Verwirft ein geladenes, noch nicht gestartetes Workout. */
    fun unload() {
        if (isRecording.value) return
        val job = rideJob
        rideJob = null
        scope.launch(engineDispatcher) {
            job?.cancel()
            job?.join()
            engine = null
            loaded.value = null
            rideState.value = RideState()
            chartData.value = ChartData.EMPTY
        }
    }

    private suspend fun tickLoop(e: RideEngine) {
        var next = SystemClock.elapsedRealtime() + TICK_MS
        var ticks = 0
        while (true) {
            delay(max(0L, next - SystemClock.elapsedRealtime()))
            next += TICK_MS
            // Nach einer Unterbrechung (Standby) nicht nachholen: jede Sekunde wird genau einmal aufgezeichnet.
            if (SystemClock.elapsedRealtime() - next > 3 * TICK_MS) next = SystemClock.elapsedRealtime() + TICK_MS

            val result = e.tick(System.currentTimeMillis())
            rideState.value = result.state
            result.events.forEach(::onEvent)

            val target = result.targetCommandW
            if (target != null) {
                freeRide = false
                commands.trySend(Command.Erg(target))
            } else if (result.state.status == PlayerStatus.RUNNING && result.state.targetW == null && !freeRide) {
                freeRide = true
                commands.trySend(Command.FreeRide)
            }

            if (result.sample != null && ++sinceFlush >= FLUSH_EVERY_S) flush(e)
            if (++ticks % 2 == 0 || result.newLap != null) chartData.value = liveChart(e)
            if (RideEvent.Finished in result.events) {
                finish(e)
                return
            }
        }
    }

    private fun liveChart(e: RideEngine) =
        ChartData.of(e.samples, AlphaOverlay(e.alphaPending, e.alphaMarks(), e.markers.toList(), e.config.robustDfa))

    /**
     * Setzt eine Ereignismarke. Für das Metronom genügt [MarkerKind.METRONOME_ON]: die Engine wechselt
     * selbst zwischen an und aus.
     */
    fun mark(kind: MarkerKind) = onEngine { e ->
        val actual = if (kind == MarkerKind.METRONOME_ON || kind == MarkerKind.METRONOME_OFF) e.metronomeToggle else kind
        val marker = e.mark(actual, System.currentTimeMillis()) ?: return@onEngine
        log.info(TAG, "Marke: ${marker.kind.label}")
        rideState.value = e.currentState()
        chartData.value = liveChart(e)
    }

    private fun onEvent(event: RideEvent) {
        rideEvents.tryEmit(event)
        // Sprachansage zum Ereignis (Ankündigung, Mitzählen in Serien, Halbzeit, Ende)
        Announcements.forEvent(event)?.let { text ->
            // nach Glocke/Gong sprechen, damit sich Stimme und Signal nicht überdecken
            val afterSignal = if (event is RideEvent.StepStarted || event == RideEvent.Finished) VOICE_AFTER_SIGNAL_MS else 0L
            speak(text, afterSignal)
        }
        when (event) {
            is RideEvent.StepStarted -> {
                log.info(TAG, "Schritt ${event.index + 1}: ${event.name}${if (event.manual) " (manuell)" else ""}")
                // Glocke: Last ist da, Gong: Last ist weg
                cue(CueSounds.stepStart(event.change))
            }
            // Einzählen: steigende Töne vor mehr Last, fallende vor weniger Last und vor dem Ende
            is RideEvent.Countdown -> cue(CueSounds.countIn(event.change, event.secondsLeft))
            is RideEvent.LimiterChanged -> {
                // positiv = gedrosselt, negativ = über das Workout-Soll angehoben
                fun text(w: Int) = when {
                    w > 0 -> "Drosselung −$w W"
                    w < 0 -> "Anhebung +${-w} W"
                    else -> "kein Eingriff"
                }
                log.info(TAG, "Leistungsregelung: ${text(event.previousW)} → ${text(event.reductionW)}")
                if (event.previousW == 0 && event.reductionW > 0) {
                    cue(CueSounds.limiterEngaged())
                    speak("Herzfrequenz an der Grenze – Leistung wird reduziert.", VOICE_AFTER_SIGNAL_MS)
                }
            }
            is RideEvent.SnapshotSaved -> log.info(TAG, "EKG-Ausschnitt gespeichert (${event.reason})")
            is RideEvent.DecouplingHint -> {
                val text = "Entkopplung Pw:Hr in „${event.stepName}“: ${String.format(java.util.Locale.GERMANY, "%.1f", event.percent)} %"
                log.info(TAG, text)
                notices.tryEmit(text)
            }
            RideEvent.Finished -> cue(CueSounds.finished())
            else -> Unit
        }
    }

    private fun cue(notes: List<Note>?) {
        val s = settings.settings.value
        if (!s.soundEnabled) return
        cues.play(notes, s.soundVolumePct / 100f, s.duckMusic)
    }

    private fun speak(text: String, delayMs: Long = 0) {
        val s = settings.settings.value
        if (!s.soundEnabled || !s.voiceEnabled) return
        voice.say(text, s.soundVolumePct / 100f, s.duckMusic, delayMs)
    }

    /**
     * Spielt eine Ansage mit Einzählen und Signal zur Probe ab (Einstellungen), so wie in der Fahrt.
     * @param up `true` = Last kommt (Intervall), `false` = Last geht (Erholung)
     */
    fun previewCues(up: Boolean) {
        val change = if (up) LoadChange.UP else LoadChange.DOWN
        val s = settings.settings.value
        val volume = s.soundVolumePct / 100f
        scope.launch {
            if (s.voiceEnabled) {
                voice.say(if (up) "Gleich geht's los: 4 Minuten, 280 Watt." else "Gleich Erholung: 2 Minuten, 150 Watt.", volume, s.duckMusic)
                delay(PREVIEW_VOICE_MS)
            }
            for (secondsLeft in CueSounds.COUNT_IN_SECONDS downTo 1) {
                cues.play(CueSounds.countIn(change, secondsLeft), volume, s.duckMusic)
                delay(1000)
            }
            cues.play(CueSounds.stepStart(change), volume, s.duckMusic)
        }
    }

    /** Probe einer Serie kurzer Intervalle (30/15): Ansage, dann zwei Wiederholungen mit Mitzählen. */
    fun previewShortSeries() {
        val s = settings.settings.value
        val volume = s.soundVolumePct / 100f
        scope.launch {
            if (s.voiceEnabled) {
                voice.say("Gleich: 8 mal 30 Sekunden, 330 Watt. Pause 15 Sekunden.", volume, s.duckMusic)
                delay(PREVIEW_VOICE_MS)
            }
            for ((change, word) in listOf(LoadChange.UP to "Los!", LoadChange.DOWN to null, LoadChange.UP to "Zwei")) {
                for (secondsLeft in CueSounds.COUNT_IN_SECONDS downTo 1) {
                    cues.play(CueSounds.countIn(change, secondsLeft), volume, s.duckMusic)
                    delay(1000)
                }
                cues.play(CueSounds.stepStart(change), volume, s.duckMusic)
                if (word != null && s.voiceEnabled) voice.say(word, volume, s.duckMusic, VOICE_AFTER_SIGNAL_MS)
                delay(PREVIEW_GAP_MS)
            }
        }
    }

    private fun flush(e: RideEngine) {
        sinceFlush = 0
        val id = sessionId ?: return
        val chunk = RecordingChunk(
            firstSampleIndex = persistedSamples,
            samples = e.samples.subList(persistedSamples, e.samples.size).toList(),
            firstBeatIndex = persistedBeats,
            beats = e.beats.subList(persistedBeats, e.beats.size).toList(),
            laps = e.laps.toList(),
            snapshots = e.snapshots.subList(persistedSnapshots, e.snapshots.size).toList(),
            stepIndex = e.currentState().player?.stepIndex ?: 0,
            firstMarkerIndex = persistedMarkers,
            markers = e.markers.subList(persistedMarkers, e.markers.size).toList(),
        )
        persistedSamples = e.samples.size
        persistedBeats = e.beats.size
        persistedSnapshots = e.snapshots.size
        persistedMarkers = e.markers.size
        writes.trySend(WriteJob.Append(id, chunk))
    }

    private suspend fun finish(e: RideEngine) {
        flush(e)
        val barrier = CompletableDeferred<Unit>()
        writes.send(WriteJob.Barrier(barrier))
        barrier.await()
        val id = sessionId
        val throttled = e.hrPlusThrottledSeconds + e.dfaGuardThrottledSeconds
        accRecorder.close()
        engine = null
        sessionId = null
        log.sessionId = null
        // Trainer aus dem ERG-Modus entlassen, damit nach dem Ende kein Sollwert stehen bleibt
        commands.trySend(Command.FreeRide)
        val discard = discardOnFinish
        discardOnFinish = false
        val done = if (discard) {
            try {
                id?.let { sessions.delete(it) }
            } catch (ex: Exception) {
                log.warn(TAG, "Verwerfen fehlgeschlagen: ${ex.message}")
            }
            null
        } else try {
            id?.let { sessions.finalize(it, recovered = false, throttledS = throttled) }
        } catch (ex: Exception) {
            log.warn(TAG, "Abschluss fehlgeschlagen: ${ex.message}")
            notices.tryEmit("FIT-Export fehlgeschlagen – die Aufzeichnung bleibt zur Wiederherstellung gespeichert")
            null
        }
        isRecording.value = false
        loaded.value = null
        rideState.value = RideState()
        chartData.value = ChartData.EMPTY
        if (discard) {
            log.info(TAG, "Fahrt verworfen")
            notices.tryEmit("Fahrt verworfen – nichts gespeichert, nichts hochgeladen")
        } else if (done != null) {
            log.info(TAG, "Fahrt abgeschlossen: ${done.durationS} s, FIT ${done.fitFile}")
            finished.value = done.id
            uploads.autoUpload(done)
        } else if (id != null) {
            notices.tryEmit("Keine Daten aufgezeichnet")
        }
    }

    fun start() = onEngine { e ->
        if (e.status != PlayerStatus.READY || sessionId != null) return@onEngine
        val s = settings.settings.value
        val id = sessions.create(e.workout, System.currentTimeMillis(), s.ftpW, s.stravaVirtualRide)
        sessionId = id
        log.sessionId = id
        persistedSamples = 0
        persistedBeats = 0
        persistedSnapshots = 0
        persistedMarkers = 0
        sinceFlush = 0
        discardOnFinish = false
        e.start()
        if (resumeStep > 0) e.jumpTo(resumeStep)
        isRecording.value = true
        log.info(TAG, "Start: ${e.workout.name}")
        RideService.start(context)
    }

    fun pause() = onEngine { e ->
        e.pause()
        flush(e)
    }

    fun resume() = onEngine { it.resume() }

    /** Beendet die Fahrt; Abschluss und FIT-Export folgen mit dem nächsten Sekundentakt. */
    fun stop() = onEngine { e ->
        if (e.status == PlayerStatus.READY) unload() else e.stop()
    }

    /** Beendet die Fahrt und löscht die Aufzeichnung: keine FIT-Datei, kein Upload (z. B. nach einem Test). */
    fun discard() = onEngine { e ->
        if (e.status == PlayerStatus.READY) {
            unload()
        } else {
            discardOnFinish = true
            e.stop()
        }
    }

    fun skipForward() = onEngine { it.skipForward() }

    fun skipBack() = onEngine { it.skipBack() }

    fun adjustStep(deltaSeconds: Int) = onEngine { it.adjustStep(deltaSeconds) }

    fun adjustBiasPercent(delta: Double) = onEngine { it.adjustBiasPercent(delta) }

    fun adjustBiasWatts(delta: Double) = onEngine { it.adjustBiasWatts(delta) }

    fun resetBias() = onEngine { it.resetBias() }

    fun lap() = onEngine { it.lap() }

    /** Speichert einen EKG-Ausschnitt um den jetzigen Zeitpunkt. */
    fun markEcg() = onEngine { it.markEcg(System.currentTimeMillis()) }

    fun toggleHrPlus() {
        scope.launch { settings.update { it.copy(hrPlusEnabled = !it.hrPlusEnabled) } }
    }

    /**
     * Verstellt die HF-Grenze: Bei automatisch ermittelter Grenze (Zone oder Workout-Schritt) ändert sich
     * die persönliche Korrektur, sonst die feste Grenze.
     */
    fun adjustHrLimit(delta: Int) {
        val source = rideState.value.hrLimitSource
        scope.launch {
            settings.update {
                val automatic = when (source) {
                    HrLimitSource.ZONE, HrLimitSource.WORKOUT, HrLimitSource.NO_LIMIT -> true
                    HrLimitSource.RECOVERY -> it.hrLimitFromZone
                    HrLimitSource.MANUAL -> false
                }
                if (automatic) {
                    it.copy(hrLimitOffsetBpm = (it.hrLimitOffsetBpm + delta).coerceIn(-RideEngine.HR_OFFSET_MAX, RideEngine.HR_OFFSET_MAX))
                } else {
                    it.copy(hrLimitBpm = (it.hrLimitBpm + delta).coerceIn(RideEngine.HR_LIMIT_MIN, RideEngine.HR_LIMIT_MAX))
                }
            }
        }
    }

    /** Wechselt zwischen Zonen-Automatik und fester HF-Grenze. */
    fun toggleHrLimitMode() {
        scope.launch { settings.update { it.copy(hrLimitFromZone = !it.hrLimitFromZone) } }
    }

    fun toggleDfaGuard() {
        scope.launch { settings.update { it.copy(dfaGuardEnabled = !it.dfaGuardEnabled) } }
    }

    fun consumeFinished() {
        finished.value = null
    }

    private companion object {
        const val TAG = "Fahrt"
        const val TICK_MS = 1000L
        const val FLUSH_EVERY_S = 5

        /** die Stimme setzt nach dem Anschlag von Glocke/Gong ein */
        const val VOICE_AFTER_SIGNAL_MS = 450L

        /** Probe: Zeit für die Ansage vor dem Einzählen */
        const val PREVIEW_VOICE_MS = 3500L
        const val PREVIEW_GAP_MS = 1500L
    }
}
