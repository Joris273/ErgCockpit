package de.ergcockpit.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.net.toUri
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.workout.FreeErg
import de.ergcockpit.data.AppLog
import de.ergcockpit.data.SessionRepository
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.data.StoredWorkout
import de.ergcockpit.data.WorkoutRepository
import de.ergcockpit.data.db.SessionEntity
import de.ergcockpit.device.DeviceManager
import de.ergcockpit.remote.CloudSync
import de.ergcockpit.remote.IntervalsApi
import de.ergcockpit.remote.UploadCoordinator
import de.ergcockpit.ride.RideController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY_FORMAT = DateTimeFormatter.ofPattern("EE dd.MM.", Locale.GERMANY)
private val DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("EE dd.MM.yyyy HH:mm", Locale.GERMANY).withZone(ZoneId.systemDefault())

fun formatDay(isoDate: String?): String = isoDate?.take(10)?.let { runCatching { LocalDate.parse(it).format(DAY_FORMAT) }.getOrNull() } ?: ""

fun formatDateTime(epochMs: Long): String = DATE_TIME_FORMAT.format(Instant.ofEpochMilli(epochMs))

private fun readDocument(context: Context, uri: Uri): Pair<String, String> {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: uri.lastPathSegment ?: "workout"
    val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
        ?: throw java.io.IOException("Datei nicht lesbar")
    return name to text
}

/** Übersicht: geplante und gespeicherte Workouts, Vorschau, Start ins Cockpit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(notify: (String) -> Unit, openCockpit: () -> Unit, openSession: (Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller: RideController = koinInject()
    val workouts: WorkoutRepository = koinInject()
    val sessions: SessionRepository = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val cloud: CloudSync = koinInject()
    val intervals: IntervalsApi = koinInject()
    val uploads: UploadCoordinator = koinInject()
    val log: AppLog = koinInject()
    val devices: DeviceManager = koinInject()
    val settingsError by settingsStore.readError.collectAsStateWithLifecycle()

    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    val stored by workouts.observeAll().collectAsStateWithLifecycle(emptyList())
    val loaded by controller.workout.collectAsStateWithLifecycle()
    val recording by controller.recording.collectAsStateWithLifecycle()
    val trainerInfo by devices.trainerInfo.collectAsStateWithLifecycle()
    val athlete = remember(settings) { settings.athlete() }

    var selected by remember { mutableStateOf<Workout?>(null) }
    var syncing by remember { mutableStateOf(false) }
    var choosingTest by rememberSaveable { mutableStateOf(false) }
    var unfinished by remember { mutableStateOf<List<SessionEntity>>(emptyList()) }
    var batteryOptimized by remember { mutableStateOf(false) }

    // Schmal (Hochformat, halbe Breite): Liste ODER Detail in voller Breite; breit bleibt alles nebeneinander
    val layout = LocalWindowLayout.current
    val showList = !layout.narrow || selected == null
    val showDetail = !layout.narrow || selected != null
    BackHandler(enabled = layout.narrow && selected != null) { selected = null }

    LaunchedEffect(recording) { if (!recording) unfinished = sessions.unfinished() }
    LifecycleResumeEffect(Unit) {
        batteryOptimized = !context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        onPauseOrDispose {}
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val (name, text) = withContext(Dispatchers.IO) { readDocument(context, uri) }
                    val skipped = ArrayList<String>()
                    selected = workouts.importFile(name, text, skipped)
                    notify(
                        if (skipped.isEmpty()) "„${selected?.name}“ importiert"
                        else "„${selected?.name}“ importiert – übersprungen: ${skipped.joinToString("; ")}",
                    )
                } catch (e: Exception) {
                    notify("Import fehlgeschlagen: ${e.message}")
                }
            }
        }
    }

    fun sync() {
        scope.launch {
            syncing = true
            try {
                val profile = cloud.syncProfile()
                val count = cloud.syncCalendar()
                notify("Profil übernommen, $count geplante Workouts geladen${profile.notice}")
            } catch (e: Exception) {
                notify("Abgleich fehlgeschlagen: ${e.message}")
            }
            syncing = false
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // ---------- Hinweise ----------
        settingsError?.let { Banner(it, Palette.Warn, "Verstanden", settingsStore::acknowledgeReadError) }
        if (loaded != null) {
            Banner(
                if (recording) "Aufzeichnung läuft: ${loaded?.name}" else "Im Cockpit geladen: ${loaded?.name}",
                Palette.Accent, "Zum Cockpit", openCockpit,
            )
        }
        for (session in unfinished) {
            Panel(Modifier.fillMaxWidth(), color = Palette.SurfaceHigh) {
                // Aktionen: breit in einer Zeile neben dem Text, schmal als Umbruchbereich darunter
                val aktionen: @Composable () -> Unit = {
                    TextButton(onClick = {
                        scope.launch {
                            sessions.delete(session.id)
                            unfinished = sessions.unfinished()
                        }
                    }) { Text("Verwerfen") }
                    OutlinedButton(onClick = {
                        scope.launch {
                            val attempt = runCatching { sessions.finalize(session.id, recovered = true) }
                            val done = attempt.getOrNull()
                            unfinished = sessions.unfinished()
                            val failure = attempt.exceptionOrNull()
                            if (failure != null) {
                                log.warn("Wiederherstellen", "Sitzung ${session.id}: ${failure.message}")
                                notify("Wiederherstellen fehlgeschlagen: ${failure.message ?: failure.javaClass.simpleName}")
                            } else if (done != null) {
                                uploads.backup(done)
                                notify("Wiederhergestellt und als FIT gespeichert")
                                openSession(done.id)
                            } else {
                                notify("Die Aufzeichnung enthielt keine Daten")
                            }
                        }
                    }) { Text("Wiederherstellen") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = loaded == null,
                        onClick = {
                            scope.launch {
                                val ride = sessions.load(session.id)
                                runCatching { sessions.finalize(session.id, recovered = true) }
                                    .onSuccess { it?.let(uploads::backup) }
                                    .onFailure {
                                        log.warn("Wiederherstellen", "Sitzung ${session.id}: ${it.message}")
                                        notify("Bisheriger Teil nicht gesichert: ${it.message ?: it.javaClass.simpleName}")
                                    }
                                unfinished = sessions.unfinished()
                                val workout = ride?.workout
                                if (workout == null) {
                                    notify("Workout der Aufzeichnung nicht lesbar")
                                } else if (workout.ftpTest != null) {
                                    // Die Testblöcke gehören in eine Fahrt: Fortgesetzt gäbe es kein gültiges Ergebnis
                                    notify("Bisheriger Teil gesichert – ein FTP-Test lässt sich nicht fortsetzen")
                                    openSession(session.id)
                                } else {
                                    controller.load(workout, resumeAtStep = session.lastStepIndex)
                                    notify("Bisheriger Teil gesichert – weiter ab Schritt ${session.lastStepIndex + 1}")
                                    openCockpit()
                                }
                            }
                        },
                    ) { Text("Sichern und fortsetzen") }
                }
                if (layout.narrow) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Abgebrochene Aufzeichnung", fontWeight = FontWeight.SemiBold, color = Palette.Warn)
                        Hint("${session.workoutName} · ${formatDateTime(session.startMs)} · ${formatDuration(session.durationS)} gesichert")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { aktionen() }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Abgebrochene Aufzeichnung", fontWeight = FontWeight.SemiBold, color = Palette.Warn)
                            Hint("${session.workoutName} · ${formatDateTime(session.startMs)} · ${formatDuration(session.durationS)} gesichert")
                        }
                        aktionen()
                    }
                }
            }
        }
        if (batteryOptimized) {
            Banner("Akku-Optimierung ist aktiv – das System kann die Aufzeichnung im Hintergrund beenden.", Palette.Warn, "Ausnehmen") {
                @Suppress("BatteryLife")
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri())
                runCatching { context.startActivity(intent) }.onFailure {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        }

        // Auswertung nach der Fahrt; im schmalen Fenster nur über der Liste, damit die Workout-Ansicht Platz behält
        if (showList && !recording) PostRidePanel(notify, layout.narrow)

        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // ---------- Liste ----------
            if (showList) Panel(Modifier.weight(1f).fillMaxHeight()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Workouts", Modifier.weight(1f))
                    if (syncing) {
                        CircularProgressIndicator(Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    FilledTonalButton(enabled = !syncing && intervals.configured, onClick = ::sync) { Text("Intervals.icu abgleichen") }
                }
                if (!intervals.configured) Hint("Für den Kalender in den Einstellungen einen Intervals.icu-API-Key hinterlegen.")
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Drei gleich breite Schaltflächen: passt auch in die schmale Spalte des 8,8"-Tablets
                    val tight = PaddingValues(horizontal = 8.dp)
                    OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f), contentPadding = tight) {
                        Text("Datei laden", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(onClick = { choosingTest = true }, modifier = Modifier.weight(1f), contentPadding = tight) {
                        Text("FTP-Tests", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = { selected = FreeErg.workout((settings.ftpW * 0.5 / 5).toInt() * 5) },
                        modifier = Modifier.weight(1f), contentPadding = tight,
                    ) { Text("Freies ERG", maxLines = 1, softWrap = false) }
                }
                Hint("Dateiformate: .zwo, .erg, .mrc")
                Spacer(Modifier.height(8.dp))
                // Der Kalender reicht zwei Tage zurück, damit sich eine verpasste Einheit nachholen lässt.
                // Vergangenes steht getrennt unter dem Kommenden, das Neueste zuerst.
                val today = LocalDate.now().toString()
                val (upcoming, missed) = stored.filter { it.fromCalendar }
                    .partition { (it.workout.plannedDate?.take(10) ?: today) >= today }
                val past = missed.sortedByDescending { it.workout.plannedDate }
                val library = stored.filter { !it.fromCalendar }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (upcoming.isNotEmpty()) item { Hint("GEPLANT", Modifier.padding(top = 6.dp)) }
                    items(upcoming, key = { "c" + it.workout.id }) { WorkoutRow(it, settings.ftpW, selected?.id == it.workout.id) { selected = it.workout } }
                    if (past.isNotEmpty()) item { Hint("VERGANGEN – ZUM NACHHOLEN", Modifier.padding(top = 10.dp)) }
                    items(past, key = { "p" + it.workout.id }) { WorkoutRow(it, settings.ftpW, selected?.id == it.workout.id) { selected = it.workout } }
                    if (library.isNotEmpty()) item { Hint("BIBLIOTHEK", Modifier.padding(top = 10.dp)) }
                    items(library, key = { "l" + it.workout.id }) { WorkoutRow(it, settings.ftpW, selected?.id == it.workout.id) { selected = it.workout } }
                    if (stored.isEmpty()) item { Hint("Noch keine Workouts: Kalender abgleichen oder Datei importieren.", Modifier.padding(top = 12.dp)) }
                }
            }

            // ---------- Vorschau ----------
            if (showDetail) Panel(Modifier.weight(1.25f).fillMaxHeight()) {
                val workout = selected
                if (workout == null) {
                    Hint("Workout auswählen, um die Vorschau zu sehen.")
                } else {
                    val stats = remember(workout, settings.ftpW) { workout.stats(settings.ftpW) }
                    val aktionen: @Composable () -> Unit = {
                        if (workout.source != WorkoutSource.INTERVALS_ICU && stored.any { it.workout.id == workout.id }) {
                            TextButton(onClick = {
                                scope.launch { workouts.delete(workout.id) }
                                selected = null
                            }) { Text("Löschen") }
                        }
                        Button(
                            enabled = !recording,
                            onClick = {
                                controller.load(workout)
                                openCockpit()
                            },
                        ) { Text("Ins Cockpit laden") }
                    }
                    if (layout.narrow) {
                        // schmal: Name über den Schaltflächen, Zurück zur Liste oben
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(workout.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Hint(listOfNotNull(sourceName(workout.source), formatDay(workout.plannedDate).ifEmpty { null }).joinToString(" · "))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { selected = null }) { Text("Zurück zur Liste", maxLines = 1, softWrap = false) }
                                aktionen()
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(workout.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Hint(listOfNotNull(sourceName(workout.source), formatDay(workout.plannedDate).ifEmpty { null }).joinToString(" · "))
                            }
                            aktionen()
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    WorkoutProfile(workout, athlete, Modifier.fillMaxWidth().height(if (layout.narrow && layout.short) 90.dp else 130.dp).clip(RoundedCornerShape(Radius.Inner)).background(Palette.Background))
                    Spacer(Modifier.height(10.dp))
                    val kennzahlen: @Composable () -> Unit = {
                        Stat("Dauer", if (workout.totalDurationS == null) "offen" else formatDuration(stats.durationS))
                        Stat("Ø Soll", formatNumber(stats.avgPowerW), unit = "W")
                        Stat("NP", formatNumber(stats.normalizedPowerW), unit = "W")
                        Stat("IF", formatNumber(stats.intensityFactor, 2))
                        Stat("TSS", formatNumber(stats.tss))
                        Stat("Arbeit", formatNumber(stats.workKj), unit = "kJ")
                    }
                    // breit: eine Zeile über die ganze Breite des Profils; schmal: Raster mit gleich vollen Zeilen
                    if (layout.narrow) {
                        StatGrid(Modifier.fillMaxWidth()) { kennzahlen() }
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { kennzahlen() }
                    }
                    if (workout.description.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Hint(workout.description.take(400))
                    }
                    Spacer(Modifier.height(8.dp))
                    LazyColumn(Modifier.weight(1f)) {
                        items(workout.steps.size) { i ->
                            val step = workout.steps[i]
                            val from = step.targetW(0.0, settings.ftpW)
                            val to = step.targetW(step.durationS.toDouble(), settings.ftpW)
                            val target = when {
                                from == null -> "frei"
                                step.isRamp && to != null -> "${formatNumber(from)} → ${formatNumber(to)} W"
                                else -> "${formatNumber(from)} W"
                            }
                            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                StatusDot(Palette.zone(step.meanTargetW(settings.ftpW)?.let(athlete::powerZone)))
                                Spacer(Modifier.width(8.dp))
                                Text(step.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(target, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
                                Text(if (step.openEnded) "offen" else formatDuration(step.durationS), Modifier.width(70.dp), style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                            }
                        }
                    }
                }
            }
        }
    }

    if (choosingTest) {
        FtpTestHub(
            settings, recording, freeRideSupported = trainerInfo?.supportsFreeRide != false,
            onChange = { change -> scope.launch { settingsStore.update(change) } },
            onLoad = {
                choosingTest = false
                controller.load(it)
                openCockpit()
            },
            onDismiss = { choosingTest = false },
        )
    }
}

private fun sourceName(source: WorkoutSource): String = when (source) {
    WorkoutSource.INTERVALS_ICU -> "Intervals.icu"
    WorkoutSource.FILE_ZWO -> "ZWO-Datei"
    WorkoutSource.FILE_ERG -> "ERG-Datei"
    WorkoutSource.FILE_MRC -> "MRC-Datei"
    WorkoutSource.FREE_ERG -> "Freies ERG"
    WorkoutSource.FTP_RPO, WorkoutSource.FTP_RAMP -> "FTP-Test"
}

@Composable
private fun Banner(text: String, color: androidx.compose.ui.graphics.Color, action: String, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.Button)).background(color.copy(alpha = 0.14f)).padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color)
        Spacer(Modifier.width(10.dp))
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun WorkoutRow(item: StoredWorkout, ftpW: Int, selected: Boolean, onClick: () -> Unit) {
    val workout = item.workout
    val stats = remember(workout, ftpW) { workout.stats(ftpW) }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.Inner))
            .background(if (selected) Palette.SurfaceHigh else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (item.fromCalendar) {
            Text(formatDay(workout.plannedDate), Modifier.width(92.dp), style = MaterialTheme.typography.bodyMedium, color = Palette.Accent)
        }
        // Zweizeilig: lange Workout-Namen brauchen die ganze Spaltenbreite
        Column(Modifier.weight(1f)) {
            Text(workout.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    if (workout.totalDurationS == null) "offen" else formatDuration(stats.durationS),
                    stats.intensityFactor?.let { "IF ${formatNumber(it, 2)}" },
                    stats.tss?.let { "TSS ${formatNumber(it)}" },
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1,
            )
        }
    }
}
