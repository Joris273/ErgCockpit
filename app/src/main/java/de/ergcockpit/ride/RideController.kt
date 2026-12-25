package de.ergcockpit.ride

import android.content.Context
import android.os.BatteryManager
import android.os.SystemClock
import de.ergcockpit.core.control.HrLimitSource
import de.ergcockpit.core.diag.TickCsv
import de.ergcockpit.core.diag.TickExtras
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.dsp.robust.AlphaMarks
import de.ergcockpit.core.dsp.robust.RobustDfaConfig
import de.ergcockpit.core.dsp.robust.TimedAlphaWindow
import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.engine.LoadChange
import de.ergcockpit.core.engine.MarkerKind
import de.ergcockpit.core.engine.RideEngine
import de.ergcockpit.core.engine.RideEvent
import de.ergcockpit.core.engine.RideMarker
import de.ergcockpit.core.engine.RideSample
import de.ergcockpit.core.engine.RideState
import de.ergcockpit.core.engine.SeriesPreview
import de.ergcockpit.core.engine.StepPreview
import de.ergcockpit.core.engine.TickResult
import de.ergcockpit.core.engine.WindowLookup
import de.ergcockpit.core.link.CommandDelivery
import de.ergcockpit.core.link.TrainerCommand
import de.ergcockpit.core.link.execute
import de.ergcockpit.core.link.trainerCommand
import de.ergcockpit.core.sound.AnnouncementTiming
import de.ergcockpit.core.sound.Announcements
import de.ergcockpit.core.sound.CueSounds
import de.ergcockpit.core.sound.Note
import de.ergcockpit.core.workout.PlayerStatus
import de.ergcockpit.data.AppLog
import de.ergcockpit.data.AppSettings
import de.ergcockpit.data.DiagnosticsInfo
import de.ergcockpit.data.RecordingChunk
import de.ergcockpit.data.SessionRepository
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.device.DeviceManager
import de.ergcockpit.remote.UploadCoordinator
import de.ergcockpit.core.engine.TrainerLink
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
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
    private val diagnostics: DiagnosticsRecorder,
) {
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
    private var released = false
    private var tickFailures = 0
    private var tabletBatteryPct: Int? = null

    // nur unter der Sperre von load/unload getauscht (Befund N5)
    @Volatile
    private var rideJob: Job? = null

    /** zuletzt an den Trainer gegebenes Kommando, damit ein neu gewählter Trainer es sofort bekommt (Befund M14) */
    @Volatile
    private var lastCommand: TrainerCommand? = null

    private val loaded = MutableStateFlow<Workout?>(null)
    val workout: StateFlow<Workout?> get() = loaded
    private val rideState = MutableStateFlow(RideState())
    val state: StateFlow<RideState> get() = rideState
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
    private val saveFailing = MutableStateFlow(false)

    /** `true`, solange das Zwischenspeichern in die Datenbank fehlschlägt (Befund H5); die Blöcke warten im Speicher */
    val storageProblem: StateFlow<Boolean> get() = saveFailing

    /** zählt die abgearbeiteten Freigaben, damit das Fahrtende darauf warten kann (Befund K1) */
    private val releasesDone = MutableStateFlow(0L)
    private val commands = CommandDelivery(::send) { command, ok ->
        if (command is TrainerCommand.Slope && !isRecording.value && ok != null && ok != accepted.value) slopeProbed(ok)
        if (ok != null) accepted.value = ok
        if (command == TrainerCommand.FreeRide) releasesDone.update { it + 1 }
    }
    private val writes = Channel<WriteJob>(Channel.UNLIMITED)
    private val accRecorder = AccRecorder(sessions::accFile)
    private val ducker = AudioDucker(context)
    private val cues = CuePlayer(ducker)
    private val voice = VoiceCoach(
        context, ducker, { settings.settings.value.voiceNatural },
        onUnavailable = { message -> log.warn(TAG, message) },
        onStarted = { late -> if (diagnostics.active) diagnostics.event(RideClock.now(), "ANSAGE", "Stimme setzt ein, $late ms nach Plan") },
    )
    private var preview: Job? = null

    @Volatile
    private var discardOnFinish = false

    init {
        scope.launch(Dispatchers.IO) {
            // Befund H5: Ein Block, der nicht gespeichert werden konnte, bleibt in der Warteschlange und wird vor
            // dem nächsten erneut versucht (eine Transaktion mit REPLACE je Block, Wiederholen ist also sicher).
            val pending = ArrayDeque<WriteJob.Append>()
            for (job in writes) {
                when (job) {
                    is WriteJob.Append -> {
                        pending.addLast(job)
                        writePending(pending)
                    }
                    is WriteJob.Barrier -> {
                        var attempt = 0
                        while (!writePending(pending) && ++attempt < FINAL_WRITE_ATTEMPTS) delay(FINAL_WRITE_PAUSE_MS)
                        if (pending.isNotEmpty()) {
                            log.warn(TAG, "${pending.size} Blöcke ließen sich nicht speichern")
                            pending.clear()
                        }
                        job.done.complete(Unit)
                    }
                }
            }
        }
        scope.launch { commands.run() }
        // Diagnosemodus: App-Protokoll und Verbindungswechsel in das Protokoll der laufenden Fahrt
        log.mirror = { level, tag, message -> diagnostics.event(RideClock.now(), "LOG/$level", "$tag: $message") }
        scope.launch { devices.trainerState.collect { diagnostics.event(RideClock.now(), "VERBINDUNG", "Trainer $it") } }
        scope.launch { devices.heartState.collect { diagnostics.event(RideClock.now(), "VERBINDUNG", "Gurt $it") } }
        // Befund M14: Wird während der Fahrt der Trainer gewechselt, bekommt der neue sofort das letzte Kommando
        // (die Verbindung schickt es nach dem Aufbau selbst), nicht erst mit der nächsten Auffrischung.
        scope.launch {
            var previous: TrainerLink? = null
            devices.trainer.collect { link ->
                val command = lastCommand
                if (link != null && previous != null && link !== previous && isRecording.value && command != null) {
                    log.info(TAG, "Trainer gewechselt – letztes Kommando erneut gesendet")
                    commands.offer(command)
                }
                previous = link
            }
        }
    }

    /** Ein Zustellversuch samt Eintrag im Diagnoseprotokoll; `null`, wenn kein Trainer gewählt ist. */
    private suspend fun send(command: TrainerCommand): Boolean? {
        lastCommand = command
        val link = devices.trainer.value
        if (link == null) {
            diagnostics.event(RideClock.now(), "KOMMANDO", "${command.text} – kein Trainer gewählt")
            return null
        }
        val began = SystemClock.elapsedRealtime()
        val ok = execute(link, command)
        diagnostics.event(
            RideClock.now(), "KOMMANDO",
            "${command.text} → ${if (ok) "bestätigt" else "nicht bestätigt"} nach ${SystemClock.elapsedRealtime() - began} ms",
        )
        return ok
    }

    private suspend fun execute(link: TrainerLink, command: TrainerCommand): Boolean {
        val s = settings.settings.value
        return link.execute(command, crr = s.crr, cwKgM = 0.5 * s.rho * s.cdA)
    }

    /**
     * Fragt den Trainer vor einem Test mit freien Blöcken, ob er eine Steigung annimmt: nach dem Laden und nach jedem
     * Verbinden bis zum Start. Seine Feature-Angabe allein belegt das nicht, und im All-out wäre es zu spät.
     */
    private suspend fun probeSlope() {
        devices.trainerState.collect {
            if (it == LinkState.CONNECTED && !isRecording.value && devices.trainerInfo.value?.supportsErg != false) {
                commands.offer(TrainerCommand.Slope(0.0))
            }
        }
    }

    private fun slopeProbed(ok: Boolean) {
        if (ok) {
            log.info(TAG, "Trainer nimmt Steigungen an")
        } else {
            log.warn(TAG, "Trainer nimmt keine Steigung an")
            notices.tryEmit("Der Trainer nimmt keine Steigung an – die All-outs würden im ERG-Modus laufen")
        }
    }

    /** Schreibt die wartenden Blöcke der Reihe nach; `false`, wenn einer scheitert (er bleibt dann vorn stehen). */
    private suspend fun writePending(pending: ArrayDeque<WriteJob.Append>): Boolean {
        while (pending.isNotEmpty()) {
            val job = pending.first()
            try {
                sessions.append(job.sessionId, job.chunk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!saveFailing.value) {
                    saveFailing.value = true
                    log.warn(TAG, "Zwischenspeichern fehlgeschlagen, wird wiederholt: ${e.message}")
                    notices.tryEmit("Speichern fehlgeschlagen – die Fahrt läuft weiter, neuer Versuch in 5 s")
                }
                return false
            }
            pending.removeFirst()
        }
        if (saveFailing.value) {
            saveFailing.value = false
            log.info(TAG, "Zwischenspeichern wieder in Ordnung")
            notices.tryEmit("Speichern wieder in Ordnung – nichts verloren")
        }
        return true
    }

    /**
     * Gibt den Trainer frei, ohne auf die Engine zu warten (Befund H4): bei einem Absturz der App oder wenn das
     * System den Aufzeichnungsdienst beendet. Blockiert höchstens [RELEASE_TIMEOUT_MS]. Ob der Trainer ohne
     * Verbindung selbst freigibt, entscheidet er allein; hier wird nur versucht, solange die Verbindung steht.
     */
    fun emergencyRelease(reason: String) {
        if (!isRecording.value) return
        val link = devices.trainer.value ?: return
        log.warn(TAG, "Notfreigabe des Trainers: $reason")
        // Befund K1: ein Kommando, das noch auf Antwort wartet, hielte die Sperre bis zu 2,5 s
        link.abortPendingCommand()
        runBlocking {
            withTimeoutOrNull(RELEASE_TIMEOUT_MS) { runCatching { execute(link, TrainerCommand.FreeRide) } }
        }
    }

    /**
     * Führt eine Bedienung auf dem Engine-Strang aus; ein Fehler darin beendet weder Fahrt noch App (Befund H3).
     * @param action Bezeichnung für das Diagnoseprotokoll
     */
    private fun onEngine(action: String, block: suspend (RideEngine) -> Unit) {
        scope.launch(engineDispatcher) {
            val e = engine ?: return@launch
            diagnostics.event(RideClock.now(), "BEDIENUNG", action)
            try {
                block(e)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                log.warn(TAG, "Bedienung fehlgeschlagen: ${ex.javaClass.simpleName}: ${ex.message}")
                notices.tryEmit("Aktion fehlgeschlagen: ${ex.message ?: ex.javaClass.simpleName}")
            }
        }
    }

    /** Lädt ein Workout ins Cockpit. Die Aufzeichnung beginnt erst mit [start]. */
    @Synchronized
    fun load(workout: Workout, resumeAtStep: Int = 0) {
        if (isRecording.value) return
        RideClock.reanchor()
        val previous = rideJob
        rideJob = scope.launch(engineDispatcher) {
            previous?.cancel()
            previous?.join()
            val e = RideEngine(workout, settings.settings.value.engineConfig(), announceLeadS = { AnnouncementTiming.leadSeconds(it, voice::durationMs) })
            engine = e
            sessionId = null
            resumeStep = resumeAtStep
            released = false
            tickFailures = 0
            lastCommand = null
            accepted.value = null
            loaded.value = workout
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
            launch {
                var before: AppSettings? = null
                settings.settings.collect { s ->
                    e.updateConfig { s.engineConfig() }
                    before?.let { old -> if (diagnostics.active) diagnostics.event(RideClock.now(), "EINSTELLUNG", settingsDiff(old, s)) }
                    before = s
                }
            }
            if (workout.steps.any { it.free != null }) launch { probeSlope() }
            tickLoop(e)
            coroutineContext.cancelChildren()
        }
    }

    /** Verwirft ein geladenes, noch nicht gestartetes Workout. */
    @Synchronized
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
        }
    }

    private suspend fun tickLoop(e: RideEngine) {
        var next = SystemClock.elapsedRealtime() + TICK_MS
        var ticks = 0
        while (true) {
            delay(max(0L, next - SystemClock.elapsedRealtime()))
            val lateMs = SystemClock.elapsedRealtime() - next
            next += TICK_MS
            // Nach einer Unterbrechung (Standby) nicht nachholen: jede Sekunde wird genau einmal aufgezeichnet.
            if (SystemClock.elapsedRealtime() - next > 3 * TICK_MS) next = SystemClock.elapsedRealtime() + TICK_MS

            // Befund H3: Ein Fehler im Takt darf die Fahrt nicht beenden. Er wird protokolliert, der Trainer wird
            // freigegeben, die Aufzeichnung läuft weiter; erst nach mehreren Fehlern in Folge wird gespeichert und beendet.
            val nowMs = RideClock.now()
            val result = try {
                e.tick(nowMs)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                tickFailures++
                log.warn(TAG, "Fehler im Sekundentakt ($tickFailures. in Folge): ${ex.javaClass.simpleName}: ${ex.message}")
                if (tickFailures == 1) {
                    released = true
                    commands.offer(TrainerCommand.FreeRide)
                    notices.tryEmit("Interner Fehler im Fahrtakt – Trainer freigegeben, Aufzeichnung läuft weiter")
                }
                if (tickFailures >= MAX_TICK_FAILURES) {
                    notices.tryEmit("Fahrt nach wiederholten Fehlern beendet und gespeichert")
                    finish(e)
                    return
                }
                continue
            }
            tickFailures = 0
            rideState.value = result.state
            result.events.forEach(::onEvent)

            val sent = result.trainerCommand(released)
            if (sent != null) {
                released = sent == TrainerCommand.FreeRide
                commands.offer(sent)
            }
            recordDiagnostics(e, nowMs, lateMs, ticks, result, sent)

            if (result.sample != null && ++sinceFlush >= FLUSH_EVERY_S) flush(e)
            ++ticks
            if (RideEvent.Finished in result.events) {
                finish(e)
                return
            }
        }
    }

    /**
     * Diagnosemodus: schaltet das Protokoll passend zur Einstellung ein oder aus (auch mitten in der Fahrt) und
     * schreibt die Zeile dieses Takts. Ohne Diagnosemodus kostet das einen Vergleich je Sekunde.
     */
    private fun recordDiagnostics(e: RideEngine, nowMs: Long, lateMs: Long, tick: Int, result: TickResult, sent: TrainerCommand?) {
        val id = sessionId
        val wanted = id != null && settings.settings.value.diagnostics
        if (!wanted) {
            if (diagnostics.active) diagnostics.end()
            return
        }
        if (!diagnostics.isFor(id!!)) beginDiagnostics(id, e)
        if (!diagnostics.active) return
        if (tick % BATTERY_EVERY_TICKS == 0 || tabletBatteryPct == null) {
            tabletBatteryPct = runCatching {
                context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            }.getOrNull()
        }
        val rt = Runtime.getRuntime()
        val extras = TickExtras(
            monoMs = SystemClock.elapsedRealtime(),
            lateMs = lateMs,
            command = sent?.text ?: "",
            accepted = accepted.value,
            trainerLink = devices.trainerState.value,
            heartLink = devices.heartState.value,
            trainerRssi = devices.trainerInfo.value?.rssi,
            heartRssi = devices.heartInfo.value?.rssi,
            heartBatteryPct = devices.heartInfo.value?.batteryPct,
            tabletBatteryPct = tabletBatteryPct,
            heapMb = ((rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)).toInt(),
            storageProblem = saveFailing.value,
        )
        runCatching { diagnostics.tick(nowMs, TickCsv.row(nowMs, result, extras)) }
    }

    private fun beginDiagnostics(id: Long, e: RideEngine) {
        diagnostics.begin(id) {
            buildString {
                append("Fahrt ").append(id).append(": ").append(e.workout.name).append('\n')
                append(DiagnosticsInfo.device(context)).append('\n')
                append(devices.describe()).append('\n')
                append("Engine-Konfiguration:\n").append(e.config).append("\n\n")
                append("Einstellungen:\n").append(SETTINGS_JSON.encodeToString(AppSettings.serializer(), settings.settings.value)).append("\n\n")
                append("Workout:\n").append(SETTINGS_JSON.encodeToString(Workout.serializer(), e.workout)).append('\n')
            }
        }
        // Start läuft vor dem Öffnen des Protokolls, spätes Einschalten mitten in der Fahrt ebenso: der Beginn steht deshalb hier
        diagnostics.event(RideClock.now(), "FAHRT", "Protokoll beginnt bei Fahrsekunde ${e.samples.size} · Status ${e.status}")
    }

    /** geänderte Einstellungen als `name: alt → neu` */
    private fun settingsDiff(old: AppSettings, new: AppSettings): String {
        val a = COMPACT_JSON.encodeToJsonElement(AppSettings.serializer(), old).jsonObject
        val b = COMPACT_JSON.encodeToJsonElement(AppSettings.serializer(), new).jsonObject
        return b.keys.filter { a[it] != b[it] }.joinToString(", ") { "$it: ${a[it]} → ${b[it]}" }.ifEmpty { "unverändert" }
    }

    /**
     * Setzt eine Ereignismarke. Für das Metronom genügt [MarkerKind.METRONOME_ON]: die Engine wechselt
     * selbst zwischen an und aus.
     */
    fun mark(kind: MarkerKind) = onEngine("Marke ${kind.label}") { e ->
        val actual = if (kind == MarkerKind.METRONOME_ON || kind == MarkerKind.METRONOME_OFF) e.metronomeToggle else kind
        val marker = e.mark(actual, RideClock.now()) ?: return@onEngine
        log.info(TAG, "Marke: ${marker.kind.label}")
        rideState.value = e.currentState()
    }

    private fun onEvent(event: RideEvent) {
        rideEvents.tryEmit(event)
        // Eine verworfene Fahrt endet still, ohne „Stark gefahren!“
        if (event == RideEvent.Finished && discardOnFinish) {
            voice.hush()
            return
        }
        // Ein Sprung macht die laufende Ansage hinfällig, und das Einzählen hat immer Vorrang: Hineinreden könnte die
        // Stimme, wenn der Abschnitt währenddessen gekürzt wurde oder die Gerätestimme langsamer spricht als geschätzt.
        val jumped = event is RideEvent.StepStarted && event.manual
        val countIn = event is RideEvent.Countdown && event.secondsLeft <= CueSounds.countInSeconds(event.phaseChange)
        if (jumped || countIn) voice.hush()
        // Sprachansage zum Ereignis (Ankündigung, Mitzählen in Serien, Halbzeit, Ende)
        val announcement = if (event is RideEvent.Upcoming) AnnouncementTiming.text(event, voice::durationMs) else Announcements.forEvent(event)
        announcement?.let { text ->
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
            is RideEvent.Countdown -> cue(CueSounds.countIn(event.change, event.secondsLeft, event.phaseChange))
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
                    speakAside(Announcements.LIMITER, VOICE_AFTER_SIGNAL_MS)
                }
            }
            is RideEvent.SnapshotSaved -> log.info(TAG, "EKG-Ausschnitt gespeichert (${event.reason})")
            is RideEvent.StartGradeSet -> {
                val lead = event.lead
                val grade = "Startsteigung ${format(lead.startGradePct, 1)} %"
                log.info(
                    TAG,
                    if (lead.developmentM == null) "Vorlauf: kein Gang erkannt, $grade nach Plan"
                    else "Vorlauf: ${format(lead.developmentM, 2)} m je Umdrehung (${lead.status}), $grade, erwartet ${lead.expectedW} W bei ${lead.goal.cadenceRpm} rpm",
                )
            }
            is RideEvent.DecouplingHint -> {
                val text = "Entkopplung Pw:Hr in „${event.stepName}“: ${format(event.percent, 1)} %"
                log.info(TAG, text)
                notices.tryEmit(text)
            }
            RideEvent.Finished -> cue(CueSounds.finished())
            is RideEvent.TargetCapped -> {
                val text = "Sollleistung auf ${event.cappedW} W begrenzt (Workout verlangt ${event.requestedW} W)"
                log.warn(TAG, text)
                notices.tryEmit(text)
            }
            is RideEvent.ImplausibleTrainerData -> log.warn(TAG, "${event.count} unplausible Trainerwerte verworfen")
            else -> Unit
        }
    }

    private fun format(value: Double?, digits: Int) = String.format(Locale.GERMANY, "%.${digits}f", value)

    private fun cue(notes: List<Note>?) {
        val s = settings.settings.value
        if (!s.soundEnabled) return
        cues.play(notes, s.soundVolumePct / 100f, s.duckMusic)
    }

    private fun speak(text: String, delayMs: Long = 0) {
        val s = settings.settings.value
        if (!s.soundEnabled || !s.voiceEnabled) return
        voice.say(text, s.soundVolumePct / 100f, s.duckMusic, delayMs)
        if (diagnostics.active) {
            val left = rideState.value.player?.remainingInStepS
            diagnostics.event(RideClock.now(), "ANSAGE", "$text · ${voice.durationMs(text)} ms · Rest ${left ?: "–"} s")
        }
    }

    /**
     * Nebenansage (HR+ greift ein): tritt zurück, wenn gerade gesprochen wird oder bald ein Wechsel ansteht. Sie würde
     * sonst die Ankündigung abschneiden oder ins Einzählen laufen; ihr Ton allein sagt genug.
     */
    private fun speakAside(text: String, delayMs: Long) {
        val remaining = rideState.value.player?.remainingInStepS
        if (voice.speaking || (remaining != null && remaining < AnnouncementTiming.ASIDE_MIN_REMAINING_S)) return
        speak(text, delayMs)
    }

    /** Probeansage der Einstellungen: spricht und wartet wie in der Fahrt, bis vor dem Einzählen Ruhe ist. */
    private suspend fun previewVoice(change: LoadChange, next: StepPreview, s: AppSettings) {
        if (!s.voiceEnabled) return
        val text = Announcements.upcoming(change, next)
        voice.say(text, s.soundVolumePct / 100f, s.duckMusic)
        delay(voice.durationMs(text) + AnnouncementTiming.PAUSE_MS)
    }

    /** Startet eine Probe; eine noch laufende wird ersetzt, damit nicht zwei durcheinander klingen. */
    private fun startPreview(block: suspend () -> Unit) {
        preview?.cancel()
        voice.hush()
        preview = scope.launch { block() }
    }

    /**
     * Spielt eine Ansage mit Einzählen und Signal zur Probe ab (Einstellungen), so wie in der Fahrt.
     * @param up `true` = Last kommt (Intervall), `false` = Last geht (Erholung)
     */
    fun previewCues(up: Boolean) {
        val change = if (up) LoadChange.UP else LoadChange.DOWN
        val s = settings.settings.value
        val volume = s.soundVolumePct / 100f
        startPreview {
            previewVoice(change, if (up) StepPreview("", StepKind.WORK, 240, 280, 280) else StepPreview("", StepKind.RECOVERY, 120, 150, 150), s)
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
        startPreview {
            previewVoice(LoadChange.UP, StepPreview("", StepKind.WORK, 30, 330, 330, series = SeriesPreview(8, 30, 330, 15, 150)), s)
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
        diagnostics.event(RideClock.now(), "FAHRT", if (discardOnFinish) "Ende (verworfen)" else "Ende")
        // Diagnose-Nachlauf: Das Protokoll bleibt bis DIAGNOSTICS_TAIL_MS nach der Freigabe offen, damit das
        // Freigabe-Kommando und die Antwort des Trainers mit aufgezeichnet werden. Verworfene Fahrten schließen sofort
        // (ihr Ordner wird gelöscht).
        if (discardOnFinish || id == null) diagnostics.end() else diagnostics.flush()
        engine = null
        sessionId = null
        log.sessionId = null
        // Trainer aus dem ERG-Modus entlassen, damit nach dem Ende kein Sollwert stehen bleibt
        val releaseTicket = releasesDone.value
        commands.offer(TrainerCommand.FreeRide)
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
        // Befund K1: Erst wenn die Freigabe hinaus ist, gilt die Aufzeichnung als beendet; sonst könnte ein schnelles
        // Schließen der App (disconnectAll) die Verbindung vorher trennen. Höchstens FINISH_RELEASE_WAIT_MS.
        withTimeoutOrNull(FINISH_RELEASE_WAIT_MS) { releasesDone.first { it > releaseTicket } }
        if (!discard && id != null) {
            scope.launch {
                delay(DIAGNOSTICS_TAIL_MS)
                diagnostics.endFor(id, RideClock.now(), "Mitschnitt endet (Nachlauf ${DIAGNOSTICS_TAIL_MS / 1000} s nach der Freigabe)")
            }
        }
        isRecording.value = false
        loaded.value = null
        rideState.value = RideState()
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

    fun start() = onEngine("Start") { e ->
        if (e.status != PlayerStatus.READY || sessionId != null) return@onEngine
        val s = settings.settings.value
        val id = sessions.create(e.workout, RideClock.now(), s.ftpW, s.stravaVirtualRide)
        sessionId = id
        log.sessionId = id
        if (s.diagnostics) beginDiagnostics(id, e)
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

    fun pause() = onEngine("Pause") { e ->
        e.pause()
        voice.hush()
        flush(e)
    }

    fun resume() = onEngine("Weiter") { it.resume() }

    /** Beendet die Fahrt; Abschluss und FIT-Export folgen mit dem nächsten Sekundentakt. */
    fun stop() = onEngine("Beenden") { e ->
        if (e.status == PlayerStatus.READY) unload() else e.stop()
    }

    /** Beendet die Fahrt und löscht die Aufzeichnung: keine FIT-Datei, kein Upload (z. B. nach einem Test). */
    fun discard() = onEngine("Verwerfen") { e ->
        if (e.status == PlayerStatus.READY) {
            unload()
        } else {
            discardOnFinish = true
            e.stop()
        }
    }

    fun skipForward() = onEngine("Nächster Schritt") { it.skipForward() }

    fun skipBack() = onEngine("Schritt zurück") { it.skipBack() }

    fun adjustStep(deltaSeconds: Int) = onEngine("Schrittdauer $deltaSeconds s") { it.adjustStep(deltaSeconds) }

    fun adjustBiasPercent(delta: Double) = onEngine("Bias $delta %") { it.adjustBiasPercent(delta) }

    fun adjustBiasWatts(delta: Double) = onEngine("Bias $delta W") { it.adjustBiasWatts(delta) }

    fun resetBias() = onEngine("Bias zurücksetzen") { it.resetBias() }

    /** Steigung der freien Fahrt (All-outs des FTP-Tests); im Vorlauf die, mit der sie beginnen */
    fun adjustGrade(deltaPct: Double) = onEngine("Steigung $deltaPct %") { it.adjustGrade(deltaPct) }

    /** FTP-Test: Ausbelastung erreicht oder Testblock abgebrochen, es geht ins Ausfahren. */
    fun endTest() = onEngine("Test beenden") { it.endTest() }

    fun lap() = onEngine("Runde") { it.lap() }

    /** Speichert einen EKG-Ausschnitt um den jetzigen Zeitpunkt. */
    fun markEcg() = onEngine("EKG-Ausschnitt") { it.markEcg(RideClock.now()) }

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

        /** Diagnosemodus: so oft wird der Akkustand des Tablets neu gelesen */
        const val BATTERY_EVERY_TICKS = 30
        val COMPACT_JSON = Json { encodeDefaults = true }
        val SETTINGS_JSON = Json {
            prettyPrint = true
            encodeDefaults = true
        }

        /** so viele Taktfehler in Folge beenden die Fahrt (gespeichert wird, was aufgezeichnet ist) */
        const val MAX_TICK_FAILURES = 10

        /** Abschluss: so oft wird ein nicht gespeicherter Block noch versucht */
        const val FINAL_WRITE_ATTEMPTS = 3
        const val FINAL_WRITE_PAUSE_MS = 500L

        /** Notfreigabe: länger darf das Beenden nicht blockiert werden */
        const val RELEASE_TIMEOUT_MS = 800L
        const val FINISH_RELEASE_WAIT_MS = 3000L

        /** Diagnosemodus: so lange schreibt das Protokoll nach der Freigabe am Fahrtende weiter (Antwort des Trainers) */
        const val DIAGNOSTICS_TAIL_MS = 5000L

        /** die Stimme setzt nach dem Anschlag von Glocke/Gong ein */
        const val VOICE_AFTER_SIGNAL_MS = 450L

        /** Probe: Abstand zwischen zwei Wiederholungen */
        const val PREVIEW_GAP_MS = 1500L
    }
}
