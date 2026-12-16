# Architektur ErgCockpit

Native Android-App (Kotlin, Compose) als Indoor-Cycling-Cockpit: ERG-Steuerung, HR+, DFA α1, FIT-Export,
Upload zu Intervals.icu und Strava.

## Module

| Modul | Art | Inhalt |
|---|---|---|
| `:core` | Kotlin/JVM, ohne Android | Fachlogik, Protokoll-Codecs, Verbindungslogik, Simulator, FIT-Export; per JVM-Tests geprüft |
| `:app` | Android | BLE-Transport, Gerätesuche, Room, Foreground-Service, Cloud-Clients, Compose-UI |
| `:dyn` | Kotlin/JVM | Dynamisches Datenmodell für die Python-Portierung: `Dyn` (JSON ↔ Map/List), `Py` (Python-Semantik: `round`, `fixed`, Wahrheitswert, `-0.0`) |
| `:report` | Kotlin/JVM | Berichtsbausteine der Vorlage (u. a. `WellnessTrends`) |
| `:plan` | Kotlin/JVM | Trainingsplan-Bericht (`gemini_training_plan.md`) |
| `:export` | Kotlin/JVM | „Nach dem Training“: `IcuHttpApi`, `ReportAnalysis`, `PostRideExport` (Quick-Export, Verlauf, Details, Cache) |
| `:drive` | Kotlin/JVM | Google Drive: `DriveSync` (OAuth-Loopback, Token-Erneuerung, Ordner/Dateien mit Scope `drive.file`), `DriveStore` |

`:app:testDebugUnitTest` hängt von `:core:test` ab. Die fünf Portierungsmodule haben eigene Tests
(`:dyn:test :report:test :plan:test :drive:test :export:test`); `:export` vergleicht zeichengenau gegen
Golden-Dateien, die `export/tools/make_golden.py` aus der Python-Vorlage (`intervalls_abruf_final`) erzeugt.

## Toolchain

Gradle 8.14.3 (Wrapper; 9.x ist mit AGP 8.12 unverträglich), AGP 8.12.1, Kotlin 2.2.20, KSP 2.2.20-2.0.4, JDK 17.
compileSdk 36, targetSdk 35 (36 würde auf Tablets die Querformat-Sperre aufheben), minSdk 31.
Build-Ausgaben: `%LOCALAPPDATA%\ErgCockpit\build\<modul>` (Schalter `-PbuildInProject` hält sie im Projekt).
Bibliotheken: Compose BOM 2025.08.00, Room 2.8.4, Koin 4.1.1, DataStore 1.1.7, OkHttp 4.12.0,
kotlinx-serialization 1.8.1, Garmin FIT SDK 21.223.0.

## Pakete in `:core` (`de.ergcockpit.core`)

| Paket | Aufgabe |
|---|---|
| `domain` | `Athlete` (FTP, Zonen), `Workout`/Schritte |
| `physics` | `SpeedModel`: Geschwindigkeit/Distanz über kinetische Energie, 0,25-s-Teilschritte |
| `control` | `HrSpikeFilter`, `HrPlusController`, `DfaGuard`, `SoftStart` |
| `dsp` | `RrArtifactDetector`, `Dfa1`, `HrvAnalyzer`, `RespirationEstimator` (Spektrum mit f² gewichtet) |
| `metrics` | NP/IF/TSS/kJ/Entkopplung, `ThresholdRegression` (α1 → 0,75) |
| `workout` | `WorkoutPlayer`, `RampTestGenerator`, Parser für `.zwo/.erg/.mrc` und Intervals-`workout_doc` |
| `protocol` | `BleUuids`, `FtmsCodec`, `HeartRateCodec` (inkl. Polar PMD), `Dircon` |
| `link` | `GattTransport` (Schnittstelle), `GattLink` (Reconnect-Schleife), `FtmsTrainerLink`, `GattHeartLink`, `DirconTransport` |
| `engine` | `RideEngine` (1-Hz-`tick`), `RideState`, `TrainerLink`/`HeartLink` |
| `ecg` | Ringpuffer, Snapshot-Auslöser mit Rate-Limit |
| `fit` | `FitExporter` (record, hrv, lap, session, Developer-Felder `Alpha1`, `Artifacts`, `RespRate`) |
| `sim` | `SimTrainer`, `SimHeart` (`FractionalNoise`), Artefakt-Injektion |

## Pakete in `:app` (`de.ergcockpit`)

| Paket | Aufgabe |
|---|---|
| (Wurzel) | `App` (Koin-Modul `appModule`), `MainActivity` (Strava-Redirect, Bildschirm an) |
| `data` | `AppSettings` (ein JSON-Dokument im DataStore), `SettingsStore`, `SecretStore`, `AppLog`, `SessionRepository`, `WorkoutRepository`, `FitArchive`, `LocalFitBackup` |
| `data.db` | Room: Session, Sample, Rr, ArtifactMark, Lap, EcgSnapshot, Workout, Upload, EventLog |
| `device` | `BleGattTransport`, `BleScanner`, `DirconDiscovery` (NSD), `DeviceManager` |
| `remote` | `HttpRunner`, `IntervalsApi`, `StravaApi`, `UploadCoordinator`, `FitDriveBackup`, `CloudSync` |
| `ride` | `RideController` (Bindeglied Engine ↔ Geräte ↔ Datenbank ↔ UI; `discard()` verwirft eine Fahrt), `RideService` |
| `postride` | `PostRideCoordinator` (Knopf „Nach dem Training“: Abruf, Verlaufs-Cache, lokale Ablage, Drive-Abgleich), `SecretDriveStore`, `DriveStatus` |
| `ui` | `AppRoot` (Navigation), Cockpit, Dashboard, Sensoren, Analyse, Einstellungen, `PostRidePanel`, `Charts`, `Theme` (`WindowLayout`) |

## Datenfluss

Gerät (BLE / DIRCON / Simulator) → `GattLink`-Unterklasse → `DeviceManager` (Flows) → `RideController` →
`RideEngine.tick` (Filter → HR+ → Sollwert zurück an den Trainer; Physik, DFA, Runden, EKG-Snapshots) →
`StateFlow<RideState>` für die UI sowie Schreib-Channel → Room (alle 5 s, eine Transaktion) →
nach Trainingsende `FitExporter` → `FitArchive` → `UploadCoordinator`: zuerst Sicherungen (`LOCAL_FIT` über
`LocalFitBackup` → MediaStore `Documents/ErgCockpit`, `DRIVE_FIT` über `FitDriveBackup` = `PostRideCoordinator.backupFit`
→ Drive `<Ordner>/ErgCockpit_FIT`), dann Intervals.icu und Strava.

„Nach dem Training“ (unabhängig von der Aufzeichnung): `PostRideCoordinator.run()` → `PostRideExport.run`
(Profil, Plan, letzte 7 Tage, Verlauf; lädt je Lauf nur Neues, Stand in `filesDir/intervals_history_cache.json`)
→ Dateien nach `filesDir/nach_dem_training/` → falls verbunden `DriveSync.syncFiles` in den Ordner
`NotebookLM_Intervals` (gleichnamige Dateien werden überschrieben).

## Regelung und Ablauf

- **HR+ beidseitig:** `HrPlusOutput.reductionW` > 0 drosselt, < 0 hebt an. Angehoben wird nur, wenn getreten wird
  (`pedaling`: 3-s-Leistung ≥ max(30 W, 50 % des Solls)) und frühestens `boostSettleS` (45 s) nach einem Sollsprung.
- **HF-Grenze:** Priorität Workout-HF-Ziel → Ruhe in Zone 1 (kein Anheben) → `ZoneHrLimit` aus der Leistungszone
  des Schritts und den HF-Zonen aus Intervals.icu (Sweet-Spot 84–97 % → HF-Zone 4) → feste Grenze. FTP = Indoor-FTP.
- **Sanftanlauf** nur nach Start und Pause. Intervallwechsel und Sprung setzen das volle Soll sofort, damit kurze
  Intervalle ihre volle Zeit in der Zone behalten.
- **Töne:** `CueSounds` (steigend = Last kommt, fallend = Last geht), `CuePlayer` über `AudioTrack` ohne Audiofokus.
- **Bemerkungen** der Schritte aus Intervals.icu erscheinen als Banner im Cockpit.

## Verbindung (am Gerät erarbeitet)

- Android meldet beim Abschalten von Bluetooth keine Trennung → `GattLink.silenceTimeoutMs` (6 s ohne Daten = verloren).
- Geräte mit zufälliger statischer Adresse (KICKR BIKE) sind nach einem Bluetooth-Neustart über
  `getRemoteDevice` nicht erreichbar → `BleGattTransport.findByScan` sucht erst und verbindet mit dem Suchtreffer.
- `DeadObjectException` des Bluetooth-Dienstes wird als Verbindungsverlust behandelt.

## Layout

`WindowLayout`: `narrow` < 840 dp Breite, `short` < 800 dp Höhe, `tight` = beides (Splitscreen quer, 530×668 dp).
Geprüft am Tablet: Hochformat 668×1069 dp, Querformat 1070×668 dp, halbe Breite neben einer zweiten App.

## Entscheidungen

- **Koin statt Hilt:** kein Annotation-Processing, weniger Kopplung an AGP/KSP.
- **Koin-Singletons statt ViewModels:** Zustand lebt im `RideController` und in den Stores; Composables holen
  sie per `koinInject()`. Der Zustand überlebt so auch ohne Activity (Dienst läuft weiter).
- **Eigene Navigation:** enum `Screen` + NavigationRail; das Cockpit läuft im Vollbild.
- **Gemeinsame `GattTransport`-Abstraktion:** BLE und DIRCON nutzen dieselbe, in `:core` getestete Link-Logik;
  in `:app` liegt nur der dünne Android-Transport.
- **Eigener GATT-Client, PMD direkt:** keine Fremdbibliothek; Codecs sind byte-genau testbar.
- **Garmin-FIT-SDK** schreibt die Datei; Tests dekodieren und prüfen Header/CRC zusätzlich unabhängig.
- **Roh-R-R unverändert:** Artefakt-Markierungen liegen getrennt (`artifact_mark`), Korrekturen gelten nur
  für abgeleitete Werte.
- **Herzfrequenz in Anzeige, Zone und FIT = plausibilisierter Wert** des `HrSpikeFilter`; der Rohwert geht
  nur in Ereignisse und EKG-Snapshots.
- **Engine synchron:** `RideEngine` ist eine Zustandsmaschine ohne eigene Threads; in der App läuft sie auf
  einem einsträngigen Dispatcher. Regelung und Aufzeichnung sind so mit virtueller Zeit testbar.
- **Geheimnisse:** AES-256-GCM mit Keystore-Schlüssel (`ergcockpit.secrets.v1`), von der Sicherung ausgenommen.
- **Foreground-Service Typ `connectedDevice`** mit WakeLock; `FLAG_KEEP_SCREEN_ON`, solange ein Workout geladen ist.
- **Absturz-Wiederherstellung:** Sitzung mit Status RUNNING beim Start → FIT wiederherstellen oder
  sichern und ab `lastStepIndex` in neuer Sitzung fortsetzen.
- **Strava-Redirect** `ergcockpit://localhost/strava` (Callback-Domain `localhost`).
- **Simulator-Kalibrierung:** `FractionalNoise(taps = 128, normTaps = 8)`, `RSA_FRACTION 0.45`,
  `ALPHA_GAIN 1.8` – empirisch so gewählt, dass gemessenes α1 mit der Last von ≈ 1,0 auf ≈ 0,5 fällt.
- **Oberflächentexte** stehen deutsch im Kotlin-Code (nicht in `strings.xml`).
- **Portierung statt Neuentwurf:** „Nach dem Training“ ist eine zeichengenaue Portierung der Python-Vorlage auf ein
  dynamisches Modell (`:dyn`), damit die Berichte für die Auswertung unverändert bleiben.
- **Google-OAuth-Client:** Der Build liest `%USERPROFILE%\.intervalsai\oauth_client.json` (derselbe Client wie die
  Python-App, sonst findet `drive.file` deren Ordner nicht) in `BuildConfig.DRIVE_CLIENT_*`; fehlt die Datei, bleiben
  die Felder leer und ein Client lässt sich in den Einstellungen einfügen. Die Datei gehört nie ins Repo.
  Token und Datei-IDs liegen im `SecretStore`.
- **Drive-Ordner nie still anlegen:** `PostRideCoordinator.execute` ruft `DriveSync.syncFiles(..., allowCreate = false)`
  mit `AppSettings.driveFolderName/driveFolderId`; fehlt der Ordner → `FolderMissingException`. `inspectFolder` ist rein
  lesend („Ordner prüfen“), `createFolder` nur auf Knopfdruck. Ziel: dieselben Dateien wie die Python-App überschreiben.
- **HRV-Metriken im Bericht (Parität zur Python-App):** `report/HrvStreams.kt` = `summarize_hrv_streams`
  (α1-Mittel, Zeit > 0,75 / < 0,5, HRVT1 per linearer Regression α1 ~ HF/Watt ohne Extrapolation, Atemfrequenz);
  `IcuHttpApi.fetchHrvSummary` holt `dfa_a1,respiration,heartrate,watts` nur bei passendem `stream_types`;
  `extractMetrics(..., hrvSummary)` hängt die Werte an `session_metrics`, Intervalle bekommen `avg_dfa_a1`/
  `avg_respiration` nur wenn > 0. Markdown: `mdHrvRows` und Zusatzspalten nur bei Daten → alte Berichte zeichengleich.
  Summen laufen wie in Python von links nach rechts (bitgleiche Rundung). EKG gibt es bei Intervals.icu nicht.
- **FIT-Sicherung als Upload-Ziel:** `UploadTarget.LOCAL_FIT`/`DRIVE_FIT` laufen durch dieselbe Warteschlange
  (`UploadEntity`, ein Mutex) wie Intervals/Strava → Status, Neuversuch und Fortsetzen ohne Schemaänderung.
  `DriveUnreachableException` (Netz/Zeitüberschreitung, auch beim Token-Erneuern; außerdem 429/5xx und Drives
  Ratenlimit `403 userRateLimitExceeded`, das `isTransient` erkennt und wie 429 mit 2 s/4 s wiederholt – am Tablet
  am 16.12. direkt nach Netzrückkehr aufgetreten) → Status `PENDING` mit
  `UploadCoordinator.WAITING_MESSAGE`; nachgeholt in `resumePending` (App-Start) und `autoUpload` (nächste Fahrt),
  dort mit `force = false` (erledigte Ziele nicht doppelt). Andere Fehler → `FAILED`. Drive: Hauptordner nie anlegen
  (`allowCreate = false`), Unterordner per `getOrCreateFolder(parentId)` schon; Upsert per `uploadOrUpdateBytes`
  (gleicher Name → überschreiben). Lokal: vorhandene eigene Kopie (auch `IS_PENDING`) wird überschrieben.
  Wiederhergestellte Fahrten: nur `backup(session)`, kein Auto-Upload. Gemerkte Ordner-ID ohne Elternordner
  behält ihren alten Schlüssel `folder:<Name>`.
- **Einstellungen als Untermenüs** (`SettingsPage`): Einmal-Daten (Athlet, Konten, Datensicherung, HR+-Feinabstimmung, DFA,
  Physik, System) hinter `MenuCard`s; auf der Hauptseite nur, was vor einer Fahrt geändert wird.
- **Werte-Hinterlegung:** `Modifier.valueSurface(tint)` (Verlauf + getönter Rand) für Kacheln und `StatChip`s;
  Nebenwerte als Raster (quer 2 × 6, hoch 3 × 4, Splitscreen 2 × 6 mit `StackedStatChip`).

## Unbelegt

Fahrt mit echter Tretleistung (ERG-Regelgüte, HR+ unter Last), Töne nur im Log belegt, HyperOS-Hintergrundverhalten
über eine ganze Einheit, Strava, Google-Drive-Abgleich (Schreiben) am Gerät, HRV-Berichtsteile mit echten Daten.
Am Tablet mit KICKR BIKE und Polar H10 belegt: BLE (FTMS, HF, R-R, EKG), DIRCON, Wiederverbindung, alle drei Layouts.
