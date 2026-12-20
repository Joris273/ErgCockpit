package de.ergcockpit.data

import android.Manifest

import android.content.Context
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import de.ergcockpit.BuildConfig
import de.ergcockpit.core.diag.TickCsv
import de.ergcockpit.data.db.AppDatabase
import de.ergcockpit.data.db.SessionEntity
import de.ergcockpit.device.DeviceManager
import de.ergcockpit.ride.DiagnosticsRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Angaben zu Gerät und App für die Fehlersuche (keine Zugangsdaten). */
object DiagnosticsInfo {
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx").withZone(ZoneId.systemDefault())

    fun time(ms: Long): String = STAMP.format(Instant.ofEpochMilli(ms))

    fun device(context: Context): String = buildString {
        fun line(key: String, value: Any?) = append(key).append(": ").append(value ?: "–").append('\n')
        line("Zeit", time(System.currentTimeMillis()))
        line("App", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), ${BuildConfig.BUILD_TYPE}")
        line("Gerät", "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        line("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.DISPLAY}")
        line("Sprache/Zeitzone", "${Locale.getDefault()} / ${ZoneId.systemDefault()}")
        val metrics = context.resources.displayMetrics
        line("Anzeige", "${metrics.widthPixels}×${metrics.heightPixels} px, Dichte ${metrics.densityDpi} dpi, Schrift ×${context.resources.configuration.fontScale}")
        runCatching {
            line("Akku-Optimierung", if (context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)) "ausgenommen" else "aktiv")
            line("Energiesparmodus", if (context.getSystemService(PowerManager::class.java).isPowerSaveMode) "an" else "aus")
            line("Tablet-Akku", "${context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)} %")
        }
        val permissions = buildList {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_SCAN)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        for (permission in permissions) {
            val granted = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            line("Recht ${permission.substringAfterLast('.')}", if (granted) "erteilt" else "fehlt")
        }
        runCatching {
            val stat = StatFs(context.filesDir.path)
            line("Freier Speicher", "${stat.availableBytes / (1024 * 1024)} MB")
        }
        val rt = Runtime.getRuntime()
        line("Arbeitsspeicher der App", "${(rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)} MB belegt, höchstens ${rt.maxMemory() / (1024 * 1024)} MB")
    }
}

/**
 * Baut das Diagnosepaket einer Fahrt: eine ZIP-Datei mit allem, was zur Fehlersuche außerhalb des Tablets gebraucht
 * wird. Zugangsdaten (API-Key, Tokens) sind nie enthalten – sie liegen im [SecretStore], nicht in [AppSettings].
 *
 * Inhalt: `LIESMICH.txt` (Formate), `geraet.txt`, `einstellungen.json`, `protokoll.csv` (App-Protokoll),
 * `fahrten.csv` (Übersicht mit Upload-Stand) und im Ordner `fahrt/` die FIT-Datei, die Sekundenwerte, R-R-Intervalle,
 * Runden, Marken und EKG-Ausschnitte aus der Datenbank, die Beschleunigungs-Rohdaten sowie – wenn die Fahrt im
 * Diagnosemodus lief – das Protokoll des [DiagnosticsRecorder].
 */
class DiagnosticsBundle(
    private val context: Context,
    private val db: AppDatabase,
    private val sessions: SessionRepository,
    private val archive: FitArchive,
    private val settings: SettingsStore,
    private val devices: DeviceManager,
) {
    /** Eine Fahrt in der Auswahl: [hasProtocol] = im Diagnosemodus aufgezeichnet, [bytes] = Rohgröße der Dateien */
    class RideEntry(val session: SessionEntity, val hasProtocol: Boolean, val bytes: Long)

    suspend fun rides(limit: Int = 6): List<RideEntry> = withContext(Dispatchers.IO) {
        db.sessions().recent(limit).map { s ->
            val dir = archive.diagDir(s.id)
            val files = listOfNotNull(sessions.fitFile(s), archive.accFile(s.id).takeIf { it.exists() }) + (dir.listFiles()?.toList() ?: emptyList())
            RideEntry(s, File(dir, DiagnosticsRecorder.TICK_FILE).exists(), files.sumOf { it.length() })
        }
    }

    /** Größe aller Diagnoseprotokolle auf dem Tablet */
    suspend fun protocolBytes(): Long = withContext(Dispatchers.IO) {
        archive.diagRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** Löscht die Diagnoseprotokolle (nicht die Fahrten); das der laufenden Fahrt [keep] bleibt. */
    suspend fun clear(keep: Long?): Int = withContext(Dispatchers.IO) {
        val dirs = archive.diagRoot.listFiles()?.filter { it.isDirectory && it != keep?.let(archive::diagDir) } ?: emptyList()
        dirs.count { it.deleteRecursively() }
    }

    /**
     * Baut das Paket im Export-Zwischenspeicher.
     *
     * @param sessionId Fahrt oder `null` für ein Paket ohne Fahrt (Gerät, Einstellungen, Protokoll)
     */
    suspend fun build(sessionId: Long?): File = withContext(Dispatchers.IO) {
        val ride = sessionId?.let { sessions.load(it) }
        val stamp = FILE_STAMP.format(Instant.ofEpochMilli(ride?.session?.startMs ?: System.currentTimeMillis()))
        val target = archive.exportFile("$FILE_PREFIX$stamp" + (ride?.let { "_Fahrt${it.session.id}" } ?: "") + ".zip")
        // ältere Pakete aufräumen; frische bleiben, weil eine Ziel-App sie nach dem Teilen noch lesen kann
        val old = System.currentTimeMillis() - KEEP_EXPORT_MS
        target.parentFile?.listFiles()?.filter { it.name.startsWith(FILE_PREFIX) && it.lastModified() < old }?.forEach { it.delete() }
        ZipOutputStream(FileOutputStream(target).buffered()).use { zip ->
            zip.text("LIESMICH.txt", README)
            zip.text("geraet.txt", DiagnosticsInfo.device(context) + "\n" + devices.describe())
            zip.text("einstellungen.json", PRETTY.encodeToString(AppSettings.serializer(), settings.settings.value))
            zip.text("protokoll.csv", csv(listOf("id", "zeit_ms", "zeit", "fahrt", "stufe", "bereich", "text")) {
                for (r in db.eventLog().all()) row(r.id, r.timeMs, DiagnosticsInfo.time(r.timeMs), r.sessionId, r.level, r.tag, r.message)
            })
            val uploads = db.uploads().all().groupBy { it.sessionId }
            zip.text("fahrten.csv", csv(listOf("id", "start_ms", "start", "name", "status", "dauer_s", "fit", "protokoll", "uploads")) {
                for (s in db.sessions().recent(200)) {
                    row(
                        s.id, s.startMs, DiagnosticsInfo.time(s.startMs), s.workoutName, s.status, s.durationS, s.fitFile,
                        File(archive.diagDir(s.id), DiagnosticsRecorder.TICK_FILE).exists(),
                        uploads[s.id].orEmpty().joinToString(" | ") { "${it.target}=${it.status}" + (it.message?.let { m -> " ($m)" } ?: "") },
                    )
                }
            })
            if (ride != null) addRide(zip, ride)
        }
        target
    }

    private fun addRide(zip: ZipOutputStream, ride: StoredRide) {
        val id = ride.session.id
        val s = ride.session
        zip.text(
            "fahrt/fahrt_uebersicht.txt",
            "Fahrt $id: ${s.workoutName}\nStart: ${DiagnosticsInfo.time(s.startMs)}\nStatus: ${s.status}\nDauer: ${s.durationS} s\n" +
                "FTP: ${s.ftpW} W\nRPE: ${s.rpe ?: "–"}\nSchläge: ${ride.beats.size}\nWorkout (JSON):\n${s.workoutJson}\n",
        )
        sessions.fitFile(s)?.let { zip.file("fahrt/${it.name}", it) }
        archive.accFile(id).takeIf { it.exists() }?.let { zip.file("fahrt/beschleunigung.acc", it) }
        archive.diagDir(id).listFiles()?.sortedBy { it.name }?.forEach { if (it.isFile) zip.file("fahrt/${it.name}", it) }
        zip.text("fahrt/sekundenwerte.csv", csv(SAMPLE_COLUMNS) {
            for (x in ride.samples) {
                row(
                    x.timeMs, x.elapsedS, x.powerW, x.heartRate, x.cadence, x.speedMs, x.distanceM, x.targetW, x.baseTargetW, x.reductionW,
                    x.alpha1, x.alpha1Quality?.code, x.respiration, x.stepIndex, x.lapIndex,
                )
            }
        })
        zip.text("fahrt/rr.csv", csv(listOf("zeit_ms", "rr_ms", "artefakt")) {
            for (b in ride.beats) row(b.timeMs, b.rrMs, if (b.isArtifact) b.artifact.name else "")
        })
        zip.text("fahrt/runden.csv", csv(listOf("nr", "erstes_sample", "name", "manuell", "schritt")) {
            for (l in ride.laps) row(l.index, l.startSampleIndex, l.name, l.manual, l.stepIndex)
        })
        zip.text("fahrt/marken.csv", csv(listOf("zeit_ms", "art")) {
            for (m in ride.markers) row(m.timeMs, m.kind.label)
        })
        ride.snapshots.forEachIndexed { i, snap ->
            zip.text("fahrt/ekg_ausschnitt_${i + 1}_${snap.reason}_${snap.eventTimeMs}.csv", snap.toCsv())
        }
    }

    private class CsvBuilder(val out: StringBuilder) {
        fun row(vararg cells: Any?) {
            cells.joinTo(out, ";") { if (it is Double) (if (it.isFinite()) String.format(Locale.ROOT, "%.4f", it).trimEnd('0').trimEnd('.') else "") else TickCsv.cell(it) }
            out.append('\n')
        }
    }

    private inline fun csv(header: List<String>, rows: CsvBuilder.() -> Unit): String {
        val sb = StringBuilder(header.joinToString(";")).append('\n')
        CsvBuilder(sb).rows()
        return sb.toString()
    }

    private fun ZipOutputStream.text(name: String, content: String) {
        putNextEntry(ZipEntry(name))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun ZipOutputStream.file(name: String, file: File) {
        putNextEntry(ZipEntry(name))
        file.inputStream().use { it.copyTo(this) }
        closeEntry()
    }

    private companion object {
        val FILE_STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm").withZone(ZoneId.systemDefault())
        val PRETTY = Json {
            prettyPrint = true
            encodeDefaults = true
        }
        val SAMPLE_COLUMNS = listOf(
            "zeit_ms", "fahrsekunde", "leistung_w", "puls", "kadenz", "tempo_ms", "distanz_m", "soll_w", "basis_w", "eingriff_w",
            "a1", "a1_qualitaet", "atmung", "schritt", "runde",
        )

        private const val FILE_PREFIX = "ErgCockpit_Diagnose_"
        private const val KEEP_EXPORT_MS = 24 * 3600 * 1000L

        val README = """
            |ErgCockpit – Diagnosepaket
            |==========================
            |
            |Enthält Messdaten einer Fahrt (Puls, Leistung, EKG-Ausschnitte), Gerätenamen und -adressen
            |sowie die Namen der verbundenen Konten.
            |Zugangsdaten (API-Key, Tokens, Passwörter) sind NICHT enthalten.
            |Alle Zeiten sind Epochenzeit in Millisekunden (UTC), CSV-Dateien: Trennzeichen ";", Dezimalpunkt, UTF-8,
            |leere Zelle = kein Wert, Wahrheitswerte 1/0.
            |
            |geraet.txt              Tablet, Android, App-Version, Rechte, Akku-Optimierung, Verbindungen
            |einstellungen.json      alle Einstellungen der App
            |protokoll.csv           App-Protokoll (Verbindungen, Uploads, Warnungen), älteste Zeile zuerst
            |fahrten.csv             Übersicht der gespeicherten Fahrten mit Upload-Stand
            |
            |fahrt/                  die gewählte Fahrt
            |  fahrt_uebersicht.txt  Eckdaten und das Workout als JSON
            |  *.fit                 die FIT-Datei, wie sie hochgeladen wird
            |  sekundenwerte.csv     gespeicherte Sekundenwerte (a1 = endgültiger robuster DFA α1; Qualität 0 ungültig, 1 eingeschränkt, 2 gut)
            |  rr.csv                R-R-Intervalle mit Ankunftszeit und Markierung des schnellen Artefakt-Detektors
            |  runden.csv, marken.csv
            |  ekg_ausschnitt_*.csv  gespeicherte EKG-Ausschnitte (Zeit relativ zum Ereignis in ms; Spannung in µV)
            |  beschleunigung.acc    Brustgurt-Beschleunigung, binär, Little Endian. Je Paket: Ankunftszeit int64 ms,
            |                        Abtastrate int16 Hz, Anzahl n int16, dann n × (x, y, z) als int16 in mG.
            |                        Die Ankunftszeit gehört zum letzten Sample des Pakets.
            |
            |Nur wenn die Fahrt im Diagnosemodus lief:
            |  fahrt.txt             Gerät, Workout, Einstellungen und Engine-Konfiguration beim Start
            |  takt.csv              eine Zeile je Sekundentakt der Engine (auch in der Pause). Wichtige Spalten:
            |                        soll_w = an den Trainer gesendet, basis_w = Workout inkl. Bias vor HR+,
            |                        kommando = in dieser Sekunde gesendet (ERG <W> / FREI), puls_roh = vor dem Störfilter,
            |                        a1 = vorläufiger Live-Wert (der endgültige steht in sekundenwerte.csv),
            |                        a1_roh … a1_r2 = Kenngrößen des vorläufigen Fensters,
            |                        atmung = angezeigter Wert, atmung_bewegung = aus der Brustkorbbewegung,
            |                        atmung_rr = aus den R-R-Intervallen, rr_ms = in dieser Sekunde eingetroffene Intervalle,
            |                        *_alter_ms = Alter des letzten Pakets, takt_verzug_ms = Verspätung des Takts.
            |  ereignisse.csv        Ereignisse, Bedienung, Kommandos an den Trainer mit Antwort und Dauer,
            |                        Verbindungswechsel, geänderte Einstellungen, alle Protokollzeilen (zeit_ms;art;text)
            |  rohpakete.bin         jedes empfangene Bluetooth-/DIRCON-Paket unverändert. 8 Byte Kennung "ERGRAW1\n",
            |                        dann je Paket (Little Endian): Ankunftszeit int64 ms, Quelle uint8 (1 Trainer, 2 Gurt),
            |                        Characteristic-UUID als zwei int64 (höherwertige, dann niederwertige Hälfte),
            |                        Länge uint16, Nutzdaten. Enthält das vollständige Roh-EKG (Polar PMD,
            |                        Characteristic fb005c82-…) und die Beschleunigung in Rohform.
            |                        Nach einer Unterbrechung (Absturz, Diagnosemodus aus und wieder an) geht es in
            |                        rohpakete_2.bin, rohpakete_3.bin … weiter; ein halbes Paket am Dateiende verwerfen.
            |                        In takt.csv kann an derselben Stelle eine unvollständige Zeile stehen.
            |
        """.trimMargin()
    }
}
