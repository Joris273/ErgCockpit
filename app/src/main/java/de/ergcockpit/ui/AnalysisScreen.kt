package de.ergcockpit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ergcockpit.core.ecg.SnapshotReason
import de.ergcockpit.core.engine.Alpha1Final
import de.ergcockpit.core.engine.AlphaSeconds
import de.ergcockpit.core.engine.LapMark
import de.ergcockpit.core.engine.RangeStats
import de.ergcockpit.core.engine.RideSummary
import de.ergcockpit.core.ftptest.FtpTestEvaluator
import de.ergcockpit.core.ftptest.FtpTestResult
import de.ergcockpit.core.metrics.DfaPoint
import de.ergcockpit.core.metrics.ThresholdIssue
import de.ergcockpit.core.metrics.ThresholdOutcome
import de.ergcockpit.core.metrics.ThresholdRegression
import de.ergcockpit.data.FitArchive
import de.ergcockpit.data.SessionRepository
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.data.StoredRide
import de.ergcockpit.data.db.SessionEntity
import de.ergcockpit.data.db.SessionStatus
import de.ergcockpit.data.db.UploadEntity
import de.ergcockpit.data.db.UploadStatus
import de.ergcockpit.data.db.UploadTarget
import de.ergcockpit.remote.IntervalsApi
import de.ergcockpit.remote.StravaApi
import de.ergcockpit.remote.UploadCoordinator
import de.ergcockpit.ride.AlphaOverlay
import de.ergcockpit.ride.ChartData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.GERMANY).withZone(ZoneId.systemDefault())

/** Aufbereitete Fahrt für die Analyse; wird einmal je Sitzung im Hintergrund berechnet. */
private class Analysis(val ride: StoredRide) {
    /** Fenster, Einbrüche und Extraschläge aus derselben Vollrechnung wie die α1-Werte der Fahrt */
    private val alpha = Alpha1Final.analysis(ride.beats, ride.samples)
    val alphaSeconds = AlphaSeconds(ride.samples, alpha.windows)
    val chart: ChartData = ChartData.of(ride.samples, AlphaOverlay(marks = alpha.marks, markers = ride.markers), maxPoints = 720)
    val total: RangeStats? = RideSummary.of(ride.samples, ftpW = ride.session.ftpW)
    val laps: List<Pair<LapMark, RangeStats>> = RideSummary.laps(ride.samples, ride.laps, ride.session.ftpW)
    val dfaPoints: List<DfaPoint> = alphaSeconds.points
    val thresholds: ThresholdOutcome = ThresholdRegression.evaluate(dfaPoints)
    /** α1-Mittel ohne Aussage, weil der Atemrhythmus das Signal bestimmt: ganze Fahrt und je Runde */
    val alphaUnreliable: Boolean = alphaSeconds.unreliable()
    val lapAlphaUnreliable: List<Boolean> = laps.map { (mark, s) -> alphaSeconds.unreliable(mark.startSampleIndex, mark.startSampleIndex + s.timerS) }
    val maxPower: Float = ride.samples.maxOfOrNull { it.powerW ?: 0 }?.toFloat() ?: 0f
    val maxHr: Float = ride.samples.maxOfOrNull { it.heartRate ?: 0 }?.toFloat() ?: 0f

    /** Ergebnis, wenn die Fahrt ein FTP-Test war */
    val ftpTest: FtpTestResult? = ride.workout?.let { FtpTestEvaluator.evaluate(it, ride.samples) }
}

/** Warum keine Schwellen angezeigt werden; [rhythmSkipped] = 30-s-Abschnitte, die nur wegen des Atemrhythmus fehlen. */
internal fun thresholdIssueText(outcome: ThresholdOutcome, rhythmSkipped: Int): String {
    val reason = when (outcome.issue) {
        ThresholdIssue.TOO_FEW_POINTS, null -> (if (outcome.points == 0) "keine brauchbaren" else "nur ${outcome.points} brauchbare") +
            " 30-s-Abschnitte mit α1 zwischen 0,5 und 1,0, nötig sind ${ThresholdRegression.MIN_POINTS}."
        ThresholdIssue.SPAN_TOO_SMALL -> "α1 hat sich in dieser Fahrt kaum verändert."
        ThresholdIssue.NO_CLEAR_RELATION -> "α1 fällt in dieser Fahrt nicht erkennbar mit der Belastung (R² unter ${formatNumber(ThresholdRegression.MIN_R2, 1)})."
    }
    val rhythm = if (rhythmSkipped > 0) " In $rhythmSkipped weiteren Abschnitten bestimmt der Atemrhythmus das Signal." else ""
    return "Nicht auswertbar: $reason$rhythm Am besten eignet sich eine Fahrt mit langsam steigender Belastung."
}

/** Verlauf aller Fahrten und Post-Ride-Analyse der ausgewählten. */
@Composable
fun HistoryScreen(
    selectedId: Long?,
    onSelect: (Long?) -> Unit,
    notify: (String) -> Unit,
    askRpeFor: Long? = null,
    onRpeAsked: () -> Unit = {},
) {
    val sessions: SessionRepository = koinInject()
    val uploads: UploadCoordinator = koinInject()
    val all by sessions.observeAll().collectAsStateWithLifecycle(emptyList())
    val allUploads by uploads.observeAll().collectAsStateWithLifecycle(emptyList())
    val finished = all.filter { it.status != SessionStatus.RUNNING }
    val layout = LocalWindowLayout.current
    val current = finished.firstOrNull { it.id == selectedId }
    // schmal: Systemzurück-Geste holt bei offener Fahrt die Liste zurück (nur aktiv, wenn ein Detail offen ist)
    BackHandler(enabled = layout.narrow && current != null) { onSelect(null) }

    Row(Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // schmal: Liste ODER Detail in voller Breite; breit bleibt die Liste links neben dem Detail
        if (!layout.narrow || current == null) Panel(if (layout.narrow) Modifier.weight(1f).fillMaxHeight() else Modifier.width(320.dp).fillMaxHeight(), padding = 8.dp) {
            SectionTitle("Fahrten", Modifier.padding(6.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(finished, key = { it.id }) { session ->
                    SessionRow(session, allUploads.filter { it.sessionId == session.id }, session.id == selectedId) { onSelect(session.id) }
                }
                if (finished.isEmpty()) item { Hint("Noch keine aufgezeichneten Fahrten.", Modifier.padding(8.dp)) }
            }
        }
        if (current == null) {
            if (!layout.narrow) Panel(Modifier.weight(1f).fillMaxHeight()) { Hint("Fahrt auswählen, um die Analyse zu öffnen.") }
        } else {
            SessionDetail(
                current, allUploads.filter { it.sessionId == current.id }, Modifier.weight(1f).fillMaxHeight(), notify,
                onBack = { onSelect(null) }, onDeleted = { onSelect(null) },
                askRpe = askRpeFor == current.id, onRpeAsked = onRpeAsked,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionRow(session: SessionEntity, uploads: List<UploadEntity>, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.Inner))
            .background(if (selected) Palette.SurfaceHigh else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(session.workoutName, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
        Hint(formatDateTime(session.startMs))
        // Kennzahlen und Erledigt-Haken in je einer eigenen Zeile. FlowRow statt Row: Was nicht mehr passt, rutscht
        // als Ganzes in die nächste Zeile, statt auf Buchstabenbreite zusammengequetscht zu werden (die Liste ist im
        // Querformat nur 320 dp breit).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Hint(formatDuration(session.durationS), color = Palette.Text)
            session.normalizedPowerW?.let { Hint("NP ${formatNumber(it)} W", color = Palette.Power) }
            session.tss?.let { Hint("TSS ${formatNumber(it)}") }
            session.rpe?.let { Hint("RPE $it") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (session.status == SessionStatus.RECOVERED) Hint("wiederhergestellt", color = Palette.Warn)
            for (u in uploads.filter { it.status == UploadStatus.DONE && UploadTarget.isActivityUpload(it.target) }) {
                Hint(if (u.target == UploadTarget.STRAVA) "Strava ✓" else "Intervals ✓", color = Palette.Ok)
            }
            // gesichert = mindestens eine Kopie außerhalb des privaten App-Speichers
            if (uploads.any { it.status == UploadStatus.DONE && UploadTarget.isBackup(it.target) }) Hint("gesichert ✓", color = Palette.Ok)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionDetail(
    session: SessionEntity,
    uploads: List<UploadEntity>,
    modifier: Modifier,
    notify: (String) -> Unit,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
    askRpe: Boolean = false,
    onRpeAsked: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val layout = LocalWindowLayout.current
    val sessions: SessionRepository = koinInject()
    val coordinator: UploadCoordinator = koinInject()
    val archive: FitArchive = koinInject()
    val intervals: IntervalsApi = koinInject()
    val strava: StravaApi = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val settings by settingsStore.settings.collectAsStateWithLifecycle()

    val analysis by produceState<Analysis?>(null, session.id) {
        value = null
        value = withContext(Dispatchers.Default) { sessions.load(session.id)?.let(::Analysis) }
    }
    var highlightLap by remember(session.id) { mutableIntStateOf(-1) }
    var snapshotIndex by remember(session.id) { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf(false) }

    Panel(modifier) {
        // schmal: Zurück-Schaltfläche bleibt oberhalb des scrollenden Inhalts, auch während die Aufzeichnung lädt
        if (layout.narrow) OutlinedButton(onClick = onBack) { Text("Zurück zur Liste") }
        val a = analysis
        if (a == null) {
            Hint("Lade Aufzeichnung …")
            return@Panel
        }
        Column((if (layout.narrow) Modifier.weight(1f) else Modifier).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // ---------- Kopf ----------
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(session.workoutName, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // Dateiname in eigener Zeile: sonst bleibt beim Umbruch ein Trennpunkt allein am Zeilenende stehen
                    Hint("${formatDateTime(session.startMs)} · FTP ${session.ftpW} W")
                    session.fitFile?.let { Hint(it) }
                }
                TextButton(onClick = { confirmDelete = true }) { Text("Löschen", color = Palette.Error) }
            }
            // breit: waagerecht scrollbar wie bisher; schmal: Schaltflächen brechen um, damit keine verdeckt bleibt
            UmbruchReihe(
                layout.narrow, if (layout.narrow) Modifier else Modifier.horizontalScroll(rememberScrollState()),
                abstand = 8.dp, zeilenAbstand = 8.dp,
            ) {
                val fit = sessions.fitFile(session)
                FilledTonalButton(enabled = fit != null, onClick = { fit?.let { archive.share(it) } }) { Text("FIT teilen") }
                UploadButton("Intervals.icu", uploads.firstOrNull { it.target == UploadTarget.INTERVALS }, fit != null && intervals.configured) {
                    coordinator.start(session.id, UploadTarget.INTERVALS)
                }
                UploadButton("Strava", uploads.firstOrNull { it.target == UploadTarget.STRAVA }, fit != null && strava.connected) {
                    coordinator.start(session.id, UploadTarget.STRAVA)
                }
                UploadButton("Dokumente", uploads.firstOrNull { it.target == UploadTarget.LOCAL_FIT }, fit != null, idle = "In Dokumente sichern") {
                    coordinator.start(session.id, UploadTarget.LOCAL_FIT)
                }
                UploadButton("Drive", uploads.firstOrNull { it.target == UploadTarget.DRIVE_FIT }, fit != null && coordinator.driveBackupReady, idle = "In Drive sichern") {
                    coordinator.start(session.id, UploadTarget.DRIVE_FIT)
                }
                OutlinedButton(onClick = {
                    scope.launch {
                        val csv = withContext(Dispatchers.Default) {
                            buildString {
                                append("zeit_ms;rr_ms;artefakt\n")
                                for (b in a.ride.beats) append(b.timeMs).append(';').append(String.format(Locale.ROOT, "%.3f", b.rrMs)).append(';').append(b.artifact.name).append('\n')
                            }
                        }
                        val file = withContext(Dispatchers.IO) { archive.exportText("rr_${session.startMs}.csv", csv) }
                        archive.share(file, "text/csv")
                    }
                }) { Text("R-R als CSV") }
            }
            for (u in uploads.sortedBy { if (UploadTarget.isBackup(it.target)) 0 else 1 }) {
                Hint("${UploadTarget.label(u.target)}: ${u.message ?: u.status}", color = when {
                    u.status == UploadStatus.DONE -> Palette.Ok
                    u.status == UploadStatus.FAILED -> Palette.Error
                    u.message == UploadCoordinator.WAITING_MESSAGE || u.message == UploadCoordinator.RPE_WAITING_MESSAGE -> Palette.Warn
                    else -> Palette.TextDim
                })
            }

            // ---------- FTP-Test ----------
            a.ftpTest?.let { result ->
                Panel(Modifier.fillMaxWidth(), color = Palette.SurfaceHigh) {
                    SectionTitle("FTP-Test: ${result.kind.label}", Modifier.padding(bottom = 6.dp))
                    FtpResultView(result, session.ftpW, settings.ftpW, settings.weightKg) { ftp ->
                        scope.launch { settingsStore.update { it.withTestFtp(ftp) } }
                    }
                }
            }

            // ---------- Anstrengung ----------
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Anstrengung (RPE)", fontWeight = FontWeight.Medium)
                RpeSelector(session.rpe, { coordinator.setRpe(session.id, it) })
                if (!intervals.configured) Hint("Ohne Intervals.icu-Key bleibt die RPE nur in der App.")
            }

            // ---------- Kennzahlen ----------
            val total = a.total
            // Raster statt waagerechtem Scrollen: sonst bleiben die hinteren Kennzahlen unentdeckt; Zeilen gleich voll
            StatGrid(Modifier.fillMaxWidth()) {
                Stat("Dauer", formatDuration(session.durationS))
                Stat("Distanz", formatNumber(session.distanceM / 1000.0, 1), unit = "km")
                Stat("Ø Leistung", formatNumber(total?.avgPowerW), unit = "W", color = Palette.Power)
                Stat("NP", formatNumber(total?.normalizedPowerW), unit = "W", color = Palette.Power)
                Stat("IF", formatNumber(total?.normalizedPowerW?.let { it / session.ftpW }, 2))
                Stat("TSS", formatNumber(session.tss))
                Stat("Arbeit", formatNumber(session.workKj), unit = "kJ")
                Stat("Ø HF", formatNumber(total?.avgHeartRate), unit = "bpm", color = Palette.HeartRate)
                Stat("Max HF", formatInt(total?.maxHeartRate), unit = "bpm", color = Palette.HeartRate)
                Stat("Ø α1", formatNumber(total?.avgAlpha1, 2), color = if (a.alphaUnreliable) Palette.TextDim else Palette.Alpha)
                Stat("HR+ aktiv", formatDuration(session.throttledS))
                Stat("Artefakte", formatNumber(if (session.beatCount > 0) session.artifactCount * 100.0 / session.beatCount else null, 1), unit = "%")
            }

            // ---------- Verlauf ----------
            val highlight = a.laps.getOrNull(highlightLap)?.let { (mark, stats) -> mark.startSampleIndex..(mark.startSampleIndex + stats.timerS) }
            LineChart(
                a.chart.seconds,
                listOf(
                    Series(a.chart.target, Palette.Target, 0f, a.maxPower * 1.05f + 1f, 1.2f),
                    Series(a.chart.power, Palette.Power, 0f, a.maxPower * 1.05f + 1f),
                    Series(a.chart.heartRate, Palette.HeartRate, 50f, a.maxHr + 5f),
                ),
                Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(Radius.Inner)).background(Palette.Background),
                highlight,
            )
            UmbruchReihe(layout.narrow, abstand = 16.dp, zeilenAbstand = 6.dp) {
                Legend("Soll", Palette.Target)
                Legend("Leistung", Palette.Power)
                Legend("Herzfrequenz", Palette.HeartRate)
            }

            // ---------- DFA α1 ----------
            AlphaChart(
                a.chart,
                Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(Radius.Inner)).background(Palette.Background),
                highlight,
            )
            UmbruchReihe(layout.narrow, abstand = 16.dp, zeilenAbstand = 6.dp) {
                Legend("DFA α1 robust (0,2–1,6; Lücke = ungültig)", Palette.Alpha)
                if (a.chart.alpha1Provisional.any { !it.isNaN() }) Legend("vorläufig (noch nicht final)", Palette.Alpha.copy(alpha = 0.4f))
                Legend("HF-Einbruch ausgeschlossen", Palette.Alpha.copy(alpha = 0.35f))
                Legend("Extraschlag", Palette.Error)
                if (a.ride.markers.isNotEmpty()) Legend("Marken (gepunktet): ${a.ride.markers.size}", Palette.Text)
            }

            // ---------- Intervalle ----------
            SectionTitle("Intervalle")
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                Row {
                    for ((title, width) in LAP_COLUMNS) HeaderCell(title, width)
                }
                a.laps.forEachIndexed { i, (mark, s) ->
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(Radius.Chip))
                            .background(if (i == highlightLap) Palette.SurfaceHigh else Color.Transparent)
                            .clickable { highlightLap = if (highlightLap == i) -1 else i }
                            .padding(vertical = 5.dp),
                    ) {
                        Cell("${i + 1}", LAP_COLUMNS[0].second)
                        Cell(mark.name + if (mark.manual) " ⚑" else "", LAP_COLUMNS[1].second, alignEnd = false)
                        Cell(formatDuration(s.timerS), LAP_COLUMNS[2].second)
                        Cell(formatNumber(s.avgPowerW), LAP_COLUMNS[3].second, Palette.Power)
                        Cell(formatNumber(s.normalizedPowerW), LAP_COLUMNS[4].second)
                        Cell(formatNumber(s.avgHeartRate), LAP_COLUMNS[5].second, Palette.HeartRate)
                        Cell(formatInt(s.maxHeartRate), LAP_COLUMNS[6].second)
                        Cell(formatNumber(s.avgCadence), LAP_COLUMNS[7].second, Palette.Cadence)
                        Cell(formatNumber(s.avgAlpha1, 2), LAP_COLUMNS[8].second, if (a.lapAlphaUnreliable[i]) Palette.TextDim else Palette.dfa(s.avgAlpha1))
                        Cell(formatNumber(s.avgRespiration), LAP_COLUMNS[9].second)
                        Cell(if (s.throttledSeconds > 0) formatDuration(s.throttledSeconds) else "–", LAP_COLUMNS[10].second)
                    }
                }
            }

            if (a.alphaUnreliable || a.lapAlphaUnreliable.any { it }) {
                Hint("α1 in Grau: Der Atemrhythmus bestimmt das Signal, der Wert sagt nichts über die Belastung.")
            }

            // ---------- Schwellen ----------
            SectionTitle("DFA-α1-Schwellen")
            val t = a.thresholds.estimate
            if (t == null) {
                Hint(thresholdIssueText(a.thresholds, a.alphaSeconds.rhythmSkipped))
            } else {
                UmbruchReihe(layout.narrow, abstand = 28.dp, zeilenAbstand = 8.dp) {
                    Stat("α1 0,75 · HF", formatNumber(t.hrAtVt1), unit = "bpm", color = Palette.Ok)
                    Stat("α1 0,75 · Leistung", formatNumber(t.powerAtVt1), unit = "W", color = Palette.Ok)
                    Stat("α1 0,50 · HF", formatNumber(t.hrAtVt2), unit = "bpm", color = Palette.Warn)
                    Stat("α1 0,50 · Leistung", formatNumber(t.powerAtVt2), unit = "W", color = Palette.Warn)
                    Stat("R² HF / Leistung", "${formatNumber(t.hrLine?.r2, 2)} / ${formatNumber(t.powerLine?.r2, 2)}")
                }
                if (layout.narrow) {
                    // schmal: die beiden Streudiagramme untereinander, je volle Breite
                    val boxSchmal = Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(Radius.Inner)).background(Palette.Background)
                    DfaScatter(a.dfaPoints, t.hrLine, { it.hr }, "bpm", Palette.HeartRate, boxSchmal)
                    DfaScatter(a.dfaPoints, t.powerLine, { it.powerW }, "W", Palette.Power, boxSchmal)
                } else {
                    Row(Modifier.fillMaxWidth().height(210.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val box = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(Radius.Inner)).background(Palette.Background)
                        DfaScatter(a.dfaPoints, t.hrLine, { it.hr }, "bpm", Palette.HeartRate, box)
                        DfaScatter(a.dfaPoints, t.powerLine, { it.powerW }, "W", Palette.Power, box)
                    }
                }
                Hint("Jeder Punkt ist ein 30-s-Mittel der Sekunden mit gültigem α1, in denen nicht der Atemrhythmus dominiert; nötig sind mindestens zwei Drittel davon. Die Gerade nutzt nur Werte zwischen 0,5 und 1,0; außerhalb des gefahrenen Bereichs ist der Schnittpunkt eine Extrapolation.")
            }

            // ---------- EKG ----------
            SectionTitle("EKG-Inspektor")
            val snapshots = a.ride.snapshots
            if (snapshots.isEmpty()) {
                Hint("Keine EKG-Ausschnitte in dieser Fahrt. Sie entstehen automatisch bei R-R-Artefakten und HF-Sprüngen, wenn das Roh-EKG läuft.")
            } else {
                val index = snapshotIndex.coerceIn(0, snapshots.lastIndex)
                val snapshot = snapshots[index]
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    snapshots.forEachIndexed { i, s ->
                        FilterChip(i == index, onClick = { snapshotIndex = i }, label = { Text("${TIME_FORMAT.format(Instant.ofEpochMilli(s.eventTimeMs))} · ${reasonText(s.reason)}") })
                    }
                }
                EcgView(snapshot, Modifier.fillMaxWidth().height(230.dp).clip(RoundedCornerShape(Radius.Inner)).background(Palette.Background))
                UmbruchReihe(layout.narrow, vertikal = Alignment.CenterVertically, abstand = 18.dp, zeilenAbstand = 6.dp) {
                    Hint("Zwei Finger: Zoom · ein Finger: verschieben")
                    Hint("HF ${formatInt(snapshot.heartRate)} bpm · ${formatInt(snapshot.powerW)} W", color = Palette.Text)
                    val marked = snapshot.beats.count { it.isArtifact }
                    Hint("${snapshot.beats.size} R-R-Intervalle, davon $marked markiert", color = if (marked > 0) Palette.Warn else Palette.TextDim)
                    // Export und PNG-Erzeugung abseits des Main-Threads (Befund M7), Teilen danach wieder im Main-Thread
                    OutlinedButton(onClick = {
                        scope.launch {
                            val file = withContext(Dispatchers.IO) { archive.exportText("ekg_${snapshot.eventTimeMs}.csv", snapshot.toCsv()) }
                            archive.share(file, "text/csv")
                        }
                    }) { Text("Als CSV") }
                    OutlinedButton(onClick = {
                        scope.launch {
                            val file = withContext(Dispatchers.Default) { ecgPng(snapshot) }
                                .let { png -> withContext(Dispatchers.IO) { archive.exportBytes("ekg_${snapshot.eventTimeMs}.png", png) } }
                            archive.share(file, "image/png")
                        }
                    }) { Text("Als PNG") }
                }
                Hint(snapshot.beats.joinToString("  ") { (if (it.isArtifact) "[" else "") + formatNumber(it.rrMs) + (if (it.isArtifact) "]" else "") } + "  ms  ·  [ ] = als Artefakt markiert")
            }
        }
    }

    // direkt nach dem Ende der Fahrt: Abfrage der Anstrengung (einmal; „Später“ lässt sie in der Analyse offen)
    if (askRpe && session.rpe == null) {
        RpeDialog(
            initial = null,
            onDismiss = onRpeAsked,
            onConfirm = { rpe ->
                coordinator.setRpe(session.id, rpe)
                onRpeAsked()
            },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Fahrt löschen?") },
            text = { Text("Aufzeichnung und FIT-Datei werden aus der App entfernt. Bereits hochgeladene Aktivitäten und die Sicherungen in Documents/ErgCockpit und Drive bleiben erhalten.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        sessions.delete(session.id)
                        notify("Fahrt gelöscht")
                        onDeleted()
                    }
                }) { Text("Löschen", color = Palette.Error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
        )
    }
}

private fun reasonText(reason: SnapshotReason): String = when (reason) {
    SnapshotReason.RR_ARTIFACT -> "R-R-Artefakt"
    SnapshotReason.HR_JUMP -> "HF-Sprung"
    SnapshotReason.MANUAL -> "manuell"
}

private val LAP_COLUMNS: List<Pair<String, Dp>> = listOf(
    "#" to 34.dp, "Abschnitt" to 190.dp, "Dauer" to 70.dp, "Ø W" to 60.dp, "NP" to 60.dp, "Ø HF" to 60.dp, "Max HF" to 66.dp,
    "Ø rpm" to 60.dp, "Ø α1" to 60.dp, "Atmung" to 66.dp, "HR+ aktiv" to 84.dp,
)

@Composable
private fun HeaderCell(text: String, width: Dp) {
    Text(text, Modifier.width(width).padding(horizontal = 4.dp), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim,
        textAlign = if (text == "Abschnitt") TextAlign.Start else TextAlign.End, maxLines = 1)
}

@Composable
private fun Cell(text: String, width: Dp, color: Color = Palette.Text, alignEnd: Boolean = true) {
    Text(text, Modifier.width(width).padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = color,
        textAlign = if (alignEnd) TextAlign.End else TextAlign.Start, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Legend(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(color, size = 8.dp)
        Spacer(Modifier.width(5.dp))
        Hint(text)
    }
}

@Composable
private fun UploadButton(target: String, upload: UploadEntity?, possible: Boolean, idle: String = "Zu $target", onClick: () -> Unit) {
    // eine auf das Netz wartende Sicherung lässt sich sofort neu anstoßen
    val waiting = upload?.status == UploadStatus.PENDING && upload.message == UploadCoordinator.WAITING_MESSAGE
    val busy = !waiting && (upload?.status == UploadStatus.RUNNING || upload?.status == UploadStatus.PENDING)
    FilledTonalButton(enabled = possible && !busy, onClick = onClick) {
        Text(
            when {
                busy -> "$target …"
                upload?.status == UploadStatus.DONE -> "$target ✓ erneut"
                waiting || upload?.status == UploadStatus.FAILED -> "$target erneut versuchen"
                else -> idle
            },
        )
    }
}
