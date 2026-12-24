package de.ergcockpit.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DirectionsBike
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.net.toUri
import de.ergcockpit.BuildConfig
import de.ergcockpit.data.AppSettings
import de.ergcockpit.data.DiagnosticsBundle
import de.ergcockpit.data.FitArchive
import de.ergcockpit.data.LocalFitBackup
import de.ergcockpit.data.SecretStore
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.data.db.AppDatabase
import de.ergcockpit.postride.DRIVE_DIAG_SUBFOLDER
import de.ergcockpit.postride.DRIVE_FIT_SUBFOLDER
import de.ergcockpit.postride.DriveStatus
import de.ergcockpit.postride.PostRideCoordinator
import de.ergcockpit.remote.CloudSync
import de.ergcockpit.remote.StravaApi
import de.ergcockpit.remote.UploadCoordinator
import de.ergcockpit.ride.RideController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val LOG_TIME = DateTimeFormatter.ofPattern("dd.MM. HH:mm:ss", Locale.GERMANY).withZone(ZoneId.systemDefault())
private val RIDE_TIME = DateTimeFormatter.ofPattern("dd.MM. HH:mm", Locale.GERMANY).withZone(ZoneId.systemDefault())

/** Untermenüs für alles, was man einmal einrichtet und danach selten anfasst. */
private enum class SettingsPage(val title: String) {
    ATHLETE("Athlet und Zonen"),
    ACCOUNTS("Konten und Synchronisation"),
    BACKUP("Datensicherung"),
    HR_TUNING("HR+ Feinabstimmung"),
    DFA("DFA α1 und Artefakte"),
    PHYSICS("Physikmodell"),
    DIAGNOSTICS("Diagnose"),
    SYSTEM("System und Protokoll"),
}

/**
 * Einstellungen. Die Hauptseite zeigt, was man vor oder während des Trainings umstellt (HR+, Töne,
 * Sanftanlauf); Konten, Athletendaten, Physikmodell und Feinabstimmung liegen in Untermenüs.
 */
@Composable
fun SettingsScreen(notify: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store: SettingsStore = koinInject()
    val secrets: SecretStore = koinInject()
    val cloud: CloudSync = koinInject()
    val strava: StravaApi = koinInject()
    val controller: RideController = koinInject()
    val db: AppDatabase = koinInject()
    val postRide: PostRideCoordinator = koinInject()

    val s by store.settings.collectAsStateWithLifecycle()
    val secretsVersion by secrets.version.collectAsStateWithLifecycle()
    val recording by controller.recording.collectAsStateWithLifecycle()
    val driveStatus by postRide.drive.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var busy by remember { mutableStateOf(false) }
    var batteryExempt by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        batteryExempt = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        onPauseOrDispose {}
    }
    BackHandler(enabled = page != null) { page = null }

    fun update(transform: (AppSettings) -> AppSettings) {
        scope.launch { store.update(transform) }
    }

    val hasIntervalsKey = remember(secretsVersion) { secrets.has(SecretStore.INTERVALS_API_KEY) }
    val hasStravaSecret = remember(secretsVersion) { secrets.has(SecretStore.STRAVA_CLIENT_SECRET) }
    val stravaConnected = remember(secretsVersion) { strava.connected }
    val layout = LocalWindowLayout.current
    // schmal: Feldpaare liegen untereinander, damit lange Beschriftungen vollständig lesbar bleiben
    val half = if (layout.narrow) Modifier.fillMaxWidth() else Modifier.fillMaxWidth(0.5f).padding(end = 6.dp)

    val current = page
    if (current != null) {
        SubPage(current.title, onBack = { page = null }) {
            when (current) {
                SettingsPage.ATHLETE -> AthletePanel(s, layout.narrow, half, ::update)
                SettingsPage.ACCOUNTS -> {
                    IntervalsPanel(s, hasIntervalsKey, busy, half, secrets, ::update) {
                        scope.launch {
                            busy = true
                            try {
                                val result = cloud.syncProfile()
                                val p = result.profile
                                notify("Verbunden: ${p.name.ifBlank { p.athleteId }} · FTP ${p.indoorFtpW ?: p.ftpW ?: "–"} W${result.notice}")
                            } catch (e: Exception) {
                                notify("Intervals.icu: ${e.message}")
                            }
                            busy = false
                        }
                    }
                    StravaPanel(
                        s, layout.narrow, half, hasStravaSecret, stravaConnected, secrets, ::update,
                        onConnect = {
                            try {
                                val url = cloud.stravaLoginUrl().toUri()
                                try {
                                    CustomTabsIntent.Builder().build().launchUrl(context, url)
                                } catch (e: ActivityNotFoundException) {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, url))
                                }
                            } catch (e: Exception) {
                                notify("Strava-Anmeldung nicht möglich: ${e.message}")
                            }
                        },
                        onDisconnect = { scope.launch { cloud.disconnectStrava() } },
                    )
                    DriveSettingsPanel(notify)
                }
                SettingsPage.BACKUP -> BackupPanel(s, driveStatus == DriveStatus.CONNECTED, ::update, notify)
                SettingsPage.HR_TUNING -> HrTuningPanel(s, layout.narrow, half, ::update)
                SettingsPage.DFA -> DfaPanel(s, layout.narrow, half, ::update)
                SettingsPage.PHYSICS -> PhysicsPanel(s, layout.narrow, half, ::update)
                SettingsPage.DIAGNOSTICS -> DiagnosticsPanel(s, driveStatus == DriveStatus.CONNECTED, recording, layout.narrow, ::update, notify)
                SettingsPage.SYSTEM -> SystemPanels(batteryExempt, recording, layout.narrow, db)
            }
        }
        return
    }

    // ---------- Hauptseite ----------
    val menu: @Composable (Modifier) -> Unit = { mod ->
        Column(mod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Einrichtung", Modifier.padding(start = 4.dp, bottom = 2.dp))
            MenuCard(
                Icons.Rounded.Person, Palette.Power, SettingsPage.ATHLETE.title,
                "FTP ${s.ftpW} W · LTHR ${s.lthr} · ${formatNumber(s.weightKg, 1)} kg" +
                    if (s.profileSyncedMs > 0) " · aus Intervals.icu" else "",
            ) { page = SettingsPage.ATHLETE }
            MenuCard(
                Icons.Rounded.CloudSync, Palette.Accent, SettingsPage.ACCOUNTS.title,
                listOf(
                    "Intervals.icu " + if (hasIntervalsKey) "✓" else "–",
                    "Strava " + if (stravaConnected) "✓" else "–",
                    "Drive " + if (driveStatus == DriveStatus.CONNECTED) "✓" else "–",
                ).joinToString(" · "),
                warn = !hasIntervalsKey,
            ) { page = SettingsPage.ACCOUNTS }
            MenuCard(
                Icons.Rounded.Backup, Palette.Ok, SettingsPage.BACKUP.title,
                listOf(
                    "Dokumente " + if (s.backupLocal) "✓" else "aus",
                    "Drive " + when {
                        !s.backupDrive -> "aus"
                        driveStatus == DriveStatus.CONNECTED -> "✓"
                        else -> "nicht verbunden"
                    },
                ).joinToString(" · "),
                warn = !s.backupLocal && !(s.backupDrive && driveStatus == DriveStatus.CONNECTED),
            ) { page = SettingsPage.BACKUP }
            MenuCard(
                Icons.Rounded.MonitorHeart, Palette.HeartRate, SettingsPage.HR_TUNING.title,
                "Schritte ${formatNumber(s.hrStepDownW, 0)} W / ${s.hrStepIntervalS} s · Untergrenze ${formatNumber(s.hrFloorW, 0)} W",
            ) { page = SettingsPage.HR_TUNING }
            MenuCard(
                Icons.AutoMirrored.Rounded.ShowChart, Palette.Ok, SettingsPage.DFA.title,
                "Wächter " + (if (s.dfaGuardEnabled) "an · Ziel ${formatNumber(s.dfaGuardTarget, 2)}" else "aus") + " · robuste Auswertung",
            ) { page = SettingsPage.DFA }
            MenuCard(
                Icons.AutoMirrored.Rounded.DirectionsBike, Palette.Cadence, SettingsPage.PHYSICS.title,
                "Crr ${formatNumber(s.crr, 4)} · CdA ${formatNumber(s.cdA, 2)} m² · " +
                    if (s.useTrainerSpeed) "Tempo vom Trainer" else "Tempo aus dem Modell",
            ) { page = SettingsPage.PHYSICS }
            MenuCard(
                Icons.Rounded.BugReport, Palette.Warn, SettingsPage.DIAGNOSTICS.title,
                (if (s.diagnostics) "Diagnosemodus an" else "Diagnosemodus aus") + " · Paket weitergeben",
            ) { page = SettingsPage.DIAGNOSTICS }
            MenuCard(
                Icons.Rounded.Info, Palette.Target, SettingsPage.SYSTEM.title,
                "Version ${BuildConfig.VERSION_NAME} · Akku-Optimierung " + if (batteryExempt) "aus" else "aktiv",
                warn = !batteryExempt,
            ) { page = SettingsPage.SYSTEM }
        }
    }
    val training: @Composable (Modifier) -> Unit = { mod ->
        Column(mod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel(Modifier.fillMaxWidth()) {
                SectionTitle("HR+ (Herzfrequenz-Regelung)")
                SwitchRow("HR+ einschalten", s.hrPlusEnabled, { v -> update { it.copy(hrPlusEnabled = v) } }, hint = "Hält die Herzfrequenz an der Grenze: senkt die ERG-Leistung schrittweise, wenn sie darüber liegt, und hebt sie wieder an, wenn sie stabil darunter liegt. Im Cockpit jederzeit mit der HR+-Taste umschaltbar.")
                SwitchRow("Grenze automatisch aus der Zone des Abschnitts", s.hrLimitFromZone, { v -> update { it.copy(hrLimitFromZone = v) } }, hint = "Als Grenze gilt die Obergrenze der HF-Zone, die zur Leistungszone des Abschnitts gehört (Zonen aus Intervals.icu). Aus: Es gilt die feste Grenze.")
                SwitchRow("HF-Obergrenze des Workout-Schritts verwenden", s.useWorkoutHrAsLimit, { v -> update { it.copy(useWorkoutHrAsLimit = v) } }, hint = "Gibt ein Schritt eine HF-Obergrenze vor, gilt sie vorrangig.")
                SwitchRow("In Erholungsabschnitten ruhen", s.hrRestInRecovery, { v -> update { it.copy(hrRestInRecovery = v) } }, hint = "In Leistungszone 1 wird unabhängig vom Puls die ERG-Leistung des Workouts gefahren.")
                UmbruchReihe(layout.narrow, Modifier.padding(top = 4.dp), zeilenAbstand = 6.dp) {
                    IntField("Feste Grenze", s.hrLimitBpm, 80..220, { v -> update { it.copy(hrLimitBpm = v) } }, half, "bpm")
                    IntField("Korrektur der Zonengrenze", s.hrLimitOffsetBpm, -20..20, { v -> update { it.copy(hrLimitOffsetBpm = v) } }, Modifier.fillMaxWidth(), "bpm")
                }
                TextButton(onClick = { page = SettingsPage.HR_TUNING }) { Text("Feinabstimmung ›") }
            }
            Panel(Modifier.fillMaxWidth()) {
                SectionTitle("Ablauf")
                SwitchRow("Signalton und Farbblitz", s.soundEnabled, { v -> update { it.copy(soundEnabled = v) } }, hint = "Zählt die letzten drei Sekunden vor einem Lastwechsel mit Holzblock-Schlägen ein (steigend vor mehr Last, fallend vor weniger). Intervallstart: dreifache Ringglocke; Erholung: tiefer Gong.")
                SwitchRow("Sprachansagen", s.voiceEnabled, { v -> update { it.copy(voiceEnabled = v) } }, hint = "Mindestens 10 s vor dem Wechsel: was kommt (Dauer, Watt, Intervall 3 von 5). Lange Ansagen beginnen früher, damit sie vor dem Einzählen fertig sind. Kurze Serien wie 30/15 werden einmal vorher angesagt, danach zählt die Stimme nur mit („Zwei“ … „Letzte!“). Halbzeit in langen, harten Abschnitten.")
                SwitchRow("Natürliche Stimme", s.voiceNatural, { v -> update { it.copy(voiceNatural = v) } }, hint = "Mit KI erzeugte Frauenstimme, fest in der App – ohne Netz und ohne Sprachausgabe des Geräts. Aus: Es spricht die Sprachausgabe des Geräts.")
                SwitchRow("Musik währenddessen leiser", s.duckMusic, { v -> update { it.copy(duckMusic = v) } }, hint = "Spotify & Co. werden für Ton und Ansage kurz abgesenkt und kommen danach von selbst zurück – so sind die Signale auch im Kopfhörer zu hören.")
                UmbruchReihe(layout.narrow, zeilenAbstand = 6.dp) {
                    IntField("Lautstärke von Ton und Stimme", s.soundVolumePct, 5..100, { v -> update { it.copy(soundVolumePct = v) } }, half, "%")
                    IntField("ERG-Sanftanlauf", s.softStartS, 0..20, { v -> update { it.copy(softStartS = v) } }, Modifier.fillMaxWidth(), "s")
                }
                Hint("Lautstärke relativ zur Medienlautstärke des Geräts. Der Sanftanlauf wirkt nur nach dem Start und nach einer Pause. Beim Intervallwechsel liegt sofort das volle Soll an.", Modifier.padding(bottom = 4.dp))
                UmbruchReihe(layout.narrow, Modifier.padding(bottom = 4.dp), abstand = 8.dp, zeilenAbstand = 8.dp) {
                    OutlinedButton(onClick = { controller.previewCues(up = true) }) { Text("Probe: Intervall") }
                    OutlinedButton(onClick = { controller.previewCues(up = false) }) { Text("Probe: Erholung") }
                    OutlinedButton(onClick = { controller.previewShortSeries() }) { Text("Probe: 30/15") }
                }
                UmbruchReihe(layout.narrow, zeilenAbstand = 6.dp) {
                    IntField("Stufentest: Stufendauer", s.rampStepMinutes, 2..10, { v -> update { it.copy(rampStepMinutes = v) } }, half, "min")
                    IntField("Stufentest: Stufenhöhe", s.rampStepWatts, 5..50, { v -> update { it.copy(rampStepWatts = v) } }, Modifier.fillMaxWidth(), "W")
                }
            }
        }
    }

    if (layout.narrow) {
        Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            menu(Modifier.fillMaxWidth())
            training(Modifier.fillMaxWidth())
        }
    } else {
        Row(Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            menu(Modifier.weight(0.85f).fillMaxHeight().verticalScroll(rememberScrollState()))
            training(Modifier.weight(1.15f).fillMaxHeight().verticalScroll(rememberScrollState()))
        }
    }
}

// ---------- Rahmen ----------

@Composable
private fun MenuCard(icon: ImageVector, tint: Color, title: String, summary: String, warn: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .valueSurface(tint, strength = 0.08f)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).background(tint.copy(alpha = 0.16f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                summary, style = MaterialTheme.typography.bodySmall, color = if (warn) Palette.Warn else Palette.TextDim,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Palette.TextDim)
    }
}

@Composable
private fun SubPage(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(6.dp))
                Text("Einstellungen")
            }
            Text(title, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 880.dp).fillMaxWidth().padding(top = 8.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                content()
            }
        }
    }
}

// ---------- Untermenüs ----------

// half = Breite der Eingabefelder, nicht der Rahmen des Panels
@Suppress("ModifierParameter")
@Composable
private fun AthletePanel(s: AppSettings, narrow: Boolean, half: Modifier, update: ((AppSettings) -> AppSettings) -> Unit) {
    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("Athlet")
        Hint(
            if (s.profileSyncedMs > 0) "Zuletzt von Intervals.icu übernommen: ${formatDateTime(s.profileSyncedMs)}. Ein neuer Abgleich auf der Übersicht überschreibt diese Werte."
            else "Werte von Hand pflegen oder unter Konten von Intervals.icu übernehmen.",
            Modifier.padding(bottom = 6.dp),
        )
        UmbruchReihe(narrow, zeilenAbstand = 6.dp) {
            IntField("FTP (Rolle)", s.ftpW, 50..600, { v -> update { it.copy(ftpW = v) } }, half, "W")
            DecimalField("Körpergewicht", s.weightKg, 30.0..200.0, { v -> update { it.copy(weightKg = v) } }, Modifier.fillMaxWidth(), "kg")
        }
        UmbruchReihe(narrow, zeilenAbstand = 6.dp) {
            IntField("Schwellen-HF (LTHR)", s.lthr, 80..220, { v -> update { it.copy(lthr = v) } }, half, "bpm")
            IntField("Maximale HF", s.maxHr, 100..240, { v -> update { it.copy(maxHr = v) } }, Modifier.fillMaxWidth(), "bpm")
        }
        UmbruchReihe(narrow, zeilenAbstand = 6.dp) {
            IntField("Ruhe-HF", s.restingHr, 25..120, { v -> update { it.copy(restingHr = v) } }, half, "bpm")
            DecimalField("Rad", s.bikeKg, 0.0..40.0, { v -> update { it.copy(bikeKg = v) } }, Modifier.fillMaxWidth(), "kg")
        }
    }
    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("Zonen")
        if (s.powerZonesPct.isNotEmpty()) {
            KeyValue("Leistungszonen bis", s.powerZonesPct.joinToString(" · ") { if (it >= 999) "offen" else "$it %" })
        } else {
            Hint("Leistungszonen: Standard (55 · 75 · 90 · 105 · 120 · 150 % FTP).")
        }
        if (s.hrZonesBpm.isNotEmpty()) KeyValue("HF-Zonen bis", s.hrZonesBpm.joinToString(" · ") + " bpm")
        else Hint("HF-Zonen: aus der Schwellen-HF abgeleitet.")
        KeyValue("Sweet-Spot", "${s.sweetSpotMinPct}–${s.sweetSpotMaxPct} % FTP")
        Hint("Die Zonen kommen aus Intervals.icu und steuern Farben, Zonenanzeige und die automatische HR+-Grenze.", Modifier.padding(top = 4.dp))
    }
}

// half = Breite der Eingabefelder, nicht der Rahmen des Panels
@Suppress("ModifierParameter")
@Composable
private fun IntervalsPanel(
    s: AppSettings,
    hasKey: Boolean,
    busy: Boolean,
    half: Modifier,
    secrets: SecretStore,
    update: ((AppSettings) -> AppSettings) -> Unit,
    onSync: () -> Unit,
) {
    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("Intervals.icu")
        Hint(
            if (hasKey) "API-Key ist hinterlegt (verschlüsselt)." + if (s.intervalsAthleteName.isNotBlank()) " Konto: ${s.intervalsAthleteName}" else ""
            else "API-Key: intervals.icu → Einstellungen → Entwickler-Einstellungen → API-Key.",
            Modifier.padding(bottom = 6.dp),
            color = if (hasKey) Palette.Ok else Palette.TextDim,
        )
        CommitField(
            if (hasKey) "API-Key ersetzen" else "API-Key", "",
            { v -> secrets.put(SecretStore.INTERVALS_API_KEY, v.trim()) }, Modifier.fillMaxWidth(), secret = true,
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = hasKey && !busy, onClick = onSync) { Text("Testen und Profil übernehmen") }
            if (hasKey) {
                TextButton(onClick = {
                    secrets.put(SecretStore.INTERVALS_API_KEY, null)
                    update { it.copy(intervalsAutoUpload = false, intervalsAthleteName = "") }
                }) { Text("Key entfernen") }
            }
        }
        SwitchRow(
            "Nach der Fahrt automatisch hochladen", s.intervalsAutoUpload && hasKey, { v -> update { it.copy(intervalsAutoUpload = v && hasKey) } },
            hint = "Lädt jede beendete Fahrt als FIT-Datei hoch. Verworfene Fahrten werden nie hochgeladen.",
        )
        CommitField(
            "Adresse", s.intervalsBaseUrl, { v -> update { it.copy(intervalsBaseUrl = v.trim()) } }, half,
            keyboard = KeyboardType.Uri, valid = { it.trim().toHttpUrlOrNull() != null },
        )
    }
}

// half = Breite der Eingabefelder, nicht der Rahmen des Panels
@Suppress("ModifierParameter")
@Composable
private fun StravaPanel(
    s: AppSettings,
    narrow: Boolean,
    half: Modifier,
    hasSecret: Boolean,
    connected: Boolean,
    secrets: SecretStore,
    update: ((AppSettings) -> AppSettings) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("Strava")
        if (!connected) {
            Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Hint("Einmalig einrichten (Strava erlaubt Uploads nur über eine eigene API-Anwendung):")
                Hint("1. strava.com/settings/api öffnen und zuerst ein App-Symbol hochladen – vorher lässt Strava nichts bearbeiten.")
                Hint("2. Name z. B. „ErgCockpit“, Website beliebig (z. B. https://localhost), „Authorization Callback Domain“: localhost.")
                Hint("3. Client-ID und Client-Secret von dort hier eintragen, dann „Mit Strava verbinden“ und in Strava zustimmen.")
                Hint("4. Danach „Nach der Fahrt automatisch hochladen“ einschalten.")
            }
            UmbruchReihe(narrow, zeilenAbstand = 6.dp) {
                CommitField("Client-ID", s.stravaClientId, { v -> update { it.copy(stravaClientId = v.trim()) } }, half, keyboard = KeyboardType.Number)
                CommitField(
                    if (hasSecret) "Client-Secret ersetzen" else "Client-Secret", "",
                    { v -> secrets.put(SecretStore.STRAVA_CLIENT_SECRET, v.trim()) }, Modifier.fillMaxWidth(), secret = true,
                )
            }
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (connected) {
                Hint("Verbunden" + if (s.stravaAthleteName.isNotBlank()) " als ${s.stravaAthleteName}" else "", Modifier.weight(1f), color = Palette.Ok)
                TextButton(onClick = onDisconnect) { Text("Trennen") }
            } else {
                Button(enabled = s.stravaClientId.isNotBlank() && hasSecret, onClick = onConnect) { Text("Mit Strava verbinden") }
                if (!hasSecret || s.stravaClientId.isBlank()) Hint("Erst Client-ID und Secret eintragen.")
            }
        }
        SwitchRow(
            "Nach der Fahrt automatisch hochladen", s.stravaAutoUpload && connected, { v -> update { it.copy(stravaAutoUpload = v && connected) } },
            hint = if (connected) "Jede beendete Fahrt geht als FIT-Datei an Strava." else "Erst nach der Verbindung möglich.",
        )
        SwitchRow(
            "Als virtuelle Fahrt speichern", s.stravaVirtualRide, { v -> update { it.copy(stravaVirtualRide = v) } },
            hint = "Kennzeichnet neue Aufzeichnungen als virtuelle Aktivität statt als Indoor-Training.",
        )
        CommitField(
            "Adresse", s.stravaBaseUrl, { v -> update { it.copy(stravaBaseUrl = v.trim()) } }, half,
            keyboard = KeyboardType.Uri, valid = { it.trim().toHttpUrlOrNull() != null },
        )
        Hint("Strava übernimmt Leistung, Herzfrequenz, Kadenz und Distanz; DFA α1 und Atmung wertet nur Intervals.icu aus.", Modifier.padding(top = 4.dp))
    }
}

// half = Breite der Eingabefelder, nicht der Rahmen des Panels
@Suppress("ModifierParameter")
@Composable
private fun HrTuningPanel(s: AppSettings, narrow: Boolean, half: Modifier, update: ((AppSettings) -> AppSettings) -> Unit) {
    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("Regelung")
        UmbruchReihe(narrow, Modifier.padding(top = 4.dp), zeilenAbstand = 6.dp) {
            IntField("Glättung der Herzfrequenz", s.hrSmoothingS, 3..30, { v -> update { it.copy(hrSmoothingS = v) } }, half, "s")
            DecimalField("Freigabe unter Grenze −", s.hrRecoverBufferBpm, 1.0..10.0, { v -> update { it.copy(hrRecoverBufferBpm = v) } }, Modifier.fillMaxWidth(), "bpm", 0)
        }
        UmbruchReihe(narrow, zeilenAbstand = 6.dp) {
            DecimalField("Absenkung je Schritt", s.hrStepDownW, 2.0..5.0, { v -> update { it.copy(hrStepDownW = v) } }, half, "W", 0)
            IntField("Abstand der Schritte", s.hrStepIntervalS, 10..15, { v -> update { it.copy(hrStepIntervalS = v) } }, Modifier.fillMaxWidth(), "s")
        }
        UmbruchReihe(narrow, zeilenAbstand = 6.dp) {
            DecimalField("Untergrenze", s.hrFloorW, 0.0..400.0, { v -> update { it.copy(hrFloorW = v) } }, half, "W", 0)
            DecimalField("Untergrenze relativ zum Soll", s.hrFloorPct, 30.0..100.0, { v -> update { it.copy(hrFloorPct = v) } }, Modifier.fillMaxWidth(), "%", 0)
        }
        Hint("Es gilt die höhere der beiden Untergrenzen.", Modifier.padding(top = 2.dp))
    }
    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("Anheben")
        SwitchRow("Leistung auch über das Workout-Soll anheben", s.hrBoostEnabled, { v -> update { it.copy(hrBoostEnabled = v) } }, hint = "Aus: HR+ wirkt nur als Deckel und führt die Leistung höchstens bis zum Workout-Soll zurück.")
        Row {
            IntField("Obergrenze beim Anheben", s.hrBoostCeilingPct, 40..150, { v -> update { it.copy(hrBoostCeilingPct = v) } }, half, "% FTP")
        }
        Hint("Angehoben wird nur, solange getreten wird, die Herzfrequenz nicht mehr steigt und frühestens 45 s nach einem Lastsprung. Einzelne HF-Ausreißer und R-R-Artefakte lösen nie einen Eingriff aus.", Modifier.padding(top = 4.dp))
    }
}

// half = Breite der Eingabefelder, nicht der Rahmen des Panels
@Suppress("ModifierParameter")
@Composable
private fun DfaPanel(s: AppSettings, narrow: Boolean, half: Modifier, update: ((AppSettings) -> AppSettings) -> Unit) {
    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("DFA α1")
        SwitchRow("DFA-Wächter", s.dfaGuardEnabled, { v -> update { it.copy(dfaGuardEnabled = v) } }, hint = "Senkt die Leistung zusätzlich, wenn α1 stabil unter dem Zielwert liegt – nicht bei Qualität „ungültig“ und nicht, wenn der Atemrhythmus das Signal bestimmt.")
        UmbruchReihe(narrow, Modifier.padding(top = 4.dp), zeilenAbstand = 6.dp) {
            DecimalField("Zielwert", s.dfaGuardTarget, 0.4..1.2, { v -> update { it.copy(dfaGuardTarget = v) } }, half, decimals = 2)
        }
        Hint(
            "Robuste Auswertung: Fenster 2 min alle 5 s, Skalen 4–16 Schläge. Extraschläge und kurze HF-Einbrüche " +
                "werden ausgeschlossen statt geglättet. Live zeigt die Kachel einen vorläufigen Wert; Diagramm und " +
                "FIT-Datei nutzen den finalen Wert (rund drei Minuten später). Roh-R-R-Werte bleiben unverändert gespeichert.",
            Modifier.padding(top = 4.dp),
        )
    }
}

// half = Breite der Eingabefelder, nicht der Rahmen des Panels
@Suppress("ModifierParameter")
@Composable
private fun PhysicsPanel(s: AppSettings, narrow: Boolean, half: Modifier, update: ((AppSettings) -> AppSettings) -> Unit) {
    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("Virtuelle Geschwindigkeit")
        Hint("Geschwindigkeit und Distanz auf flacher Strecke aus Leistung, Systemgewicht (${formatNumber(s.weightKg + s.bikeKg, 1)} kg), Roll- und Luftwiderstand.", Modifier.padding(bottom = 4.dp))
        UmbruchReihe(narrow, Modifier.padding(top = 4.dp), zeilenAbstand = 6.dp) {
            DecimalField("Rollwiderstand Crr", s.crr, 0.001..0.02, { v -> update { it.copy(crr = v) } }, half, decimals = 4)
            DecimalField("CdA", s.cdA, 0.15..0.7, { v -> update { it.copy(cdA = v) } }, Modifier.fillMaxWidth(), "m²", 2)
        }
        UmbruchReihe(narrow, zeilenAbstand = 6.dp) {
            DecimalField("Luftdichte", s.rho, 0.9..1.4, { v -> update { it.copy(rho = v) } }, half, "kg/m³", 3)
            DecimalField("Antriebsverlust", s.drivetrainLoss * 100, 0.0..10.0, { v -> update { it.copy(drivetrainLoss = v / 100) } }, Modifier.fillMaxWidth(), "%")
        }
        SwitchRow("Geschwindigkeit des Trainers übernehmen", s.useTrainerSpeed, { v -> update { it.copy(useTrainerSpeed = v) } }, hint = "Aus: Geschwindigkeit und Distanz kommen aus dem Physikmodell.")
    }
}

/** Sicherung der FIT-Dateien außerhalb des privaten App-Speichers, unabhängig von Intervals.icu und Strava. */
@Composable
private fun BackupPanel(s: AppSettings, driveConnected: Boolean, update: ((AppSettings) -> AppSettings) -> Unit, notify: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val uploads: UploadCoordinator = koinInject()
    var running by remember { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("FIT-Dateien sichern")
        Hint(
            "Jede fertige Fahrt wird zuerst als FIT-Datei im privaten Speicher der App abgelegt; ein fehlgeschlagener " +
                "Upload zu Intervals.icu oder Strava löscht nichts. Die Sicherungen legen nach jeder Fahrt zusätzlich " +
                "Kopien ab, die auch eine Deinstallation oder den Verlust des Tablets überstehen.",
            Modifier.padding(bottom = 4.dp),
        )
        SwitchRow(
            "Kopie in ${LocalFitBackup.DISPLAY_DIR}", s.backupLocal, { v -> update { it.copy(backupLocal = v) } },
            hint = "Öffentlicher Ordner „Dokumente“ auf dem Tablet. Bleibt bei Deinstallation und „Daten löschen“ erhalten " +
                "und ist per USB oder Dateimanager erreichbar.",
        )
        SwitchRow(
            "Kopie in Google Drive", s.backupDrive, { v -> update { it.copy(backupDrive = v) } },
            hint = "Unterordner „$DRIVE_FIT_SUBFOLDER“ im Drive-Ordner „${s.driveFolderName}“. Ohne Netz wird die Sicherung " +
                "beim nächsten App-Start oder nach der nächsten Fahrt nachgeholt." +
                if (driveConnected) "" else " Drive ist nicht verbunden: unter „Konten und Synchronisation“ anmelden.",
        )
        OutlinedButton(
            enabled = !running && (s.backupLocal || (s.backupDrive && driveConnected)),
            onClick = {
                scope.launch {
                    running = true
                    val started = try {
                        uploads.backupAll()
                    } finally {
                        running = false
                    }
                    notify(if (started == 0) "Alle Fahrten sind bereits gesichert" else "$started Sicherungen gestartet – Stand unter Analyse")
                }
            },
            modifier = Modifier.padding(top = 4.dp),
        ) { Text("Alle Fahrten nachsichern") }
        Hint("Sichert jede gespeicherte Fahrt, für die an einem eingeschalteten Ziel noch keine Kopie gelungen ist.")
    }
}

/**
 * Diagnose: Schalter für das ausführliche Protokoll je Fahrt und die Weitergabe eines Pakets (ZIP) je Fahrt –
 * in den Drive-Ordner oder über das Teilen-Menü des Systems.
 */
@Composable
private fun DiagnosticsPanel(
    s: AppSettings,
    driveConnected: Boolean,
    recording: Boolean,
    narrow: Boolean,
    update: ((AppSettings) -> AppSettings) -> Unit,
    notify: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val bundle: DiagnosticsBundle = koinInject()
    val archive: FitArchive = koinInject()
    val postRide: PostRideCoordinator = koinInject()
    var rides by remember { mutableStateOf<List<DiagnosticsBundle.RideEntry>>(emptyList()) }
    var protocolBytes by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableIntStateOf(0) }
    LaunchedEffect(version, recording) {
        rides = bundle.rides()
        protocolBytes = bundle.protocolBytes()
    }

    /** baut das Paket und gibt es weiter; [toDrive] = in den Drive-Ordner, sonst Teilen-Menü */
    fun send(sessionId: Long?, toDrive: Boolean) {
        scope.launch {
            busy = if (toDrive) "Paket wird gebaut und nach Google Drive geladen …" else "Paket wird gebaut …"
            try {
                val file = bundle.build(sessionId)
                if (toDrive) {
                    val place = withContext(Dispatchers.IO) { postRide.uploadDiagnostics(file) }
                    notify("Diagnosepaket in Drive abgelegt: $place/${file.name} (${megabytes(file.length())})")
                } else {
                    archive.share(file, "application/zip")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notify("Diagnosepaket fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}")
            } catch (e: OutOfMemoryError) {
                notify("Diagnosepaket zu groß für den Upload – bitte „Teilen“ verwenden")
            } finally {
                busy = null
            }
        }
    }

    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("Diagnosemodus")
        SwitchRow(
            "Fahrten ausführlich protokollieren", s.diagnostics, { v -> update { it.copy(diagnostics = v) } },
            hint = "Schreibt je Fahrt zusätzlich mit: jede Sekunde den vollständigen Zustand der Regelung (Soll, Kommandos an den " +
                "Trainer, HR+, vorläufiger DFA α1 mit Kenngrößen, beide Atemschätzungen, Alter der Sensordaten, Verbindungen), " +
                "alle Ereignisse und Bedienschritte, das App-Protokoll und jedes empfangene Datenpaket von Trainer und Gurt " +
                "(samt vollständigem Roh-EKG). Etwa 6 MB je Stunde. Wirkt sofort, auch in einer laufenden Fahrt.",
        )
        KeyValue("Protokolle auf dem Tablet", megabytes(protocolBytes))
        OutlinedButton(
            enabled = busy == null && protocolBytes > 0,
            onClick = {
                scope.launch {
                    val n = bundle.clear(keep = rides.firstOrNull()?.session?.id.takeIf { recording })
                    version++
                    notify((if (n == 1) "1 Diagnoseprotokoll" else "$n Diagnoseprotokolle") + " gelöscht – die Fahrten selbst bleiben erhalten")
                }
            },
            modifier = Modifier.padding(top = 4.dp),
        ) { Text("Protokolle löschen") }
        Hint("Löscht nur die zusätzlichen Protokolle. Fahrten, FIT-Dateien und Sicherungen bleiben erhalten.")
    }
    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("Diagnosepaket weitergeben")
        Hint(
            "Ein Paket ist eine ZIP-Datei je Fahrt: FIT-Datei, Sekundenwerte, R-R-Intervalle, EKG-Ausschnitte, Rohdaten der " +
                "Brustgurt-Beschleunigung, Gerät, Einstellungen und App-Protokoll – und das ausführliche Protokoll, wenn die Fahrt " +
                "im Diagnosemodus lief. Es enthält Messdaten, Gerätenamen und -adressen und die Namen der Konten, aber keine " +
                "Zugangsdaten. „Drive“ legt es im Unterordner " +
                "„$DRIVE_DIAG_SUBFOLDER“ des Drive-Ordners „${s.driveFolderName}“ ab." +
                if (driveConnected) "" else " Drive ist nicht verbunden: unter „Konten und Synchronisation“ anmelden.",
            Modifier.padding(bottom = 4.dp),
        )
        busy?.let { Hint(it, color = Palette.Accent) }
        if (rides.isEmpty()) Hint("Noch keine Fahrt gespeichert.")
        for (ride in rides) {
            val session = ride.session
            UmbruchReihe(narrow, Modifier.fillMaxWidth().padding(vertical = 4.dp), abstand = 8.dp, zeilenAbstand = 4.dp, vertikal = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${RIDE_TIME.format(Instant.ofEpochMilli(session.startMs))} · ${session.workoutName}",
                        style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Hint(
                        (if (ride.hasProtocol) "mit Diagnoseprotokoll" else "ohne Diagnoseprotokoll") +
                            " · ${session.durationS / 60} min · ${megabytes(ride.bytes)} Rohdaten",
                        color = if (ride.hasProtocol) Palette.Ok else Palette.TextDim,
                    )
                }
                FilledTonalButton(enabled = busy == null && driveConnected, onClick = { send(session.id, toDrive = true) }) { Text("Drive") }
                OutlinedButton(enabled = busy == null, onClick = { send(session.id, toDrive = false) }) { Text("Teilen") }
            }
        }
        UmbruchReihe(narrow, Modifier.fillMaxWidth().padding(vertical = 4.dp), abstand = 8.dp, zeilenAbstand = 4.dp, vertikal = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Ohne Fahrt", style = MaterialTheme.typography.bodyLarge)
                Hint("nur Gerät, Einstellungen und App-Protokoll")
            }
            FilledTonalButton(enabled = busy == null && driveConnected, onClick = { send(null, toDrive = true) }) { Text("Drive") }
            OutlinedButton(enabled = busy == null, onClick = { send(null, toDrive = false) }) { Text("Teilen") }
        }
    }
}

private fun megabytes(bytes: Long): String = String.format(Locale.GERMANY, "%.1f MB", bytes / (1024.0 * 1024.0))

@Composable
private fun SystemPanels(batteryExempt: Boolean, recording: Boolean, narrow: Boolean, db: AppDatabase) {
    val context = LocalContext.current
    val log by remember { db.eventLog().recent(60) }.collectAsStateWithLifecycle(emptyList())
    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("System")
        KeyValue("Akku-Optimierung", if (batteryExempt) "ausgenommen" else "aktiv – Aufzeichnung gefährdet", valueColor = if (batteryExempt) Palette.Ok else Palette.Warn)
        UmbruchReihe(narrow, Modifier.padding(vertical = 6.dp), abstand = 8.dp, zeilenAbstand = 8.dp) {
            if (!batteryExempt) {
                FilledTonalButton(onClick = {
                    @Suppress("BatteryLife")
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri())
                    runCatching { context.startActivity(intent) }
                }) { Text("Von Akku-Optimierung ausnehmen") }
            }
            OutlinedButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
            }) { Text("App-Einstellungen des Systems") }
        }
        Hint("HyperOS: zusätzlich in den App-Einstellungen „Autostart“ erlauben und den Energiesparmodus der App auf „Keine Beschränkungen“ stellen.")
        Spacer(Modifier.height(8.dp))
        KeyValue("Version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        KeyValue("Aufzeichnung", if (recording) "läuft" else "keine")
    }
    Panel(Modifier.fillMaxWidth()) {
        SectionTitle("Ereignisprotokoll")
        if (log.isEmpty()) Hint("Noch keine Einträge.")
        for (row in log) {
            Hint(
                "${LOG_TIME.format(Instant.ofEpochMilli(row.timeMs))}  ${row.tag}: ${row.message}",
                color = if (row.level == "W") Palette.Warn else Palette.TextDim,
            )
        }
    }
}
