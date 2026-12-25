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
Das Befinden im Schnellbericht (`mdWellnessContext`, `BEFINDEN_FIELDS`) kam zuerst in ErgCockpit; die
Python-App hat es am 18.12.2026 wörtlich übernommen (dort Commit `42525b3`), seitdem laufen beide Generatoren
wieder ohne Laufzeit-Patch und erzeugen bitgleiche Goldens. Die frühere Vorgabe `export/tools/befinden_spec.py`
steht nur noch in der Git-Historie (`591a790`).

## Toolchain

Gradle 9.9.4 (Wrapper), AGP 9.5.3 mit eingebautem Kotlin (kein `org.jetbrains.kotlin.android`-Plugin mehr),
Kotlin 2.2.20, KSP 2.3.6, JDK 17. AGP bringt KGP 2.2.10 mit; die JVM-Module (`kotlin.jvm`) heben es auf 2.2.20,
das auch das eingebaute Kotlin der App nutzt (`buildEnvironment`: `2.2.10 -> 2.2.20`). KSP 2.2.x verweigert das
eingebaute Kotlin, KSP 2.3.x ist von der Kotlin-Version entkoppelt. Das Kotlin-JVM-Ziel folgt
`compileOptions.targetCompatibility`.
compileSdk 37, targetSdk 37, minSdk 31. Ab targetSdk 36 ignoriert Android auf Bildschirmen ab 600 dp Ausrichtungs-
und Größensperren: Cockpit muss hoch, quer und im Splitscreen tragen (schmale Kopfzeile kürzt den Schritttext).
Android 17 (target 37): `ACCESS_LOCAL_NETWORK` für DIRCON (TCP + mDNS) als Laufzeitrecht (`Discovery.kt`);
Audiofokus und Töne brauchen eine sichtbare App oder den RideService (While-in-use) – Verweigerung wird unter dem
Logtag „Töne“ einmal protokolliert.
`gradle.properties`: `android.r8.strictFullModeForKeepRules=false` (Room `*_Impl` per Reflexion; erst entfernen,
wenn ein Release am Gerät die Fahrtenliste zeigt). Der Release-Buildtyp hat keine Signatur; für Gerätetests wird
die APK mit dem Debug-Schlüssel nachsigniert (gleiches Zertifikat → `install -r` ohne Datenverlust).
Build-Ausgaben: `%LOCALAPPDATA%\ErgCockpit\build\<modul>` (Schalter `-PbuildInProject` hält sie im Projekt).
Bibliotheken: Compose BOM 2025.08.00, Room 2.8.4, Koin 4.1.1, DataStore 1.1.7, OkHttp 4.12.0,
kotlinx-serialization 1.8.1, Garmin FIT SDK 21.223.0.

## Pakete in `:core` (`de.ergcockpit.core`)

| Paket | Aufgabe |
|---|---|
| `domain` | `Athlete` (FTP, Zonen), `Workout`/Schritte (`free` = freie Fahrt gegen eine Steigung, `testPhase` = Phase eines FTP-Tests), `FtpTest.kt` (`FtpTestKind`, `TestPhase`, `FreeLoad`, `PLAUSIBLE_FTP_W`) |
| `physics` | `SpeedModel`: Geschwindigkeit/Distanz über kinetische Energie, 0,25-s-Teilschritte; `PhysicsParams.climbPowerW/climbGradePct` (Leistung ↔ Steigung bei festem Tempo) |
| `control` | `HrSpikeFilter`, `HrPlusController`, `DfaGuard`, `SoftStart` |
| `dsp` | `RrArtifactDetector` (schneller Detektor: EKG-Auslöser, Filter der Atemschätzung), `HrvAnalyzer` (Atmung aus R-R, RMSSD – kein α1 mehr), `RespirationEstimator` (aus R-R, nur noch Ersatz), `AccRespiration` + `AccRespirationEstimator` (Atmung aus der Brustkorbbewegung) |
| `dsp.robust` | Robuster DFA α1 (Port von `robust_dfa.py`, 20.12.): `RobustDfaConfig` (ALLE Parameter + `Alpha1Quality`/`QualityReason`), `RobustDfa` (Artefakte → Interpolation → Einbrüche → DFA mit Box-Ausschluss, Atemdominanz, Qualität; Batch `analyse`), `RobustDfaStream` (live zweistufig: vorläufig kausal nur mit Artefakt-Ausschluss; final, sobald ein Ruhepunkt der Einbruch-Abweichung ≥ Rand hinter dem Fenster endgültig ist → bitgleich zur Gesamtauswertung), `RobustDfaCli` (`gradlew :core:robustDfa -Pfit=… [-Pcsv=…]`) |
| `metrics` | NP/IF/TSS/kJ/Entkopplung, `ThresholdRegression` (α1 → 0,75; `evaluate` nennt den Grund, `MIN_R2` 0,5) |
| `workout` | `WorkoutPlayer`, `FreeErg`, `SeriesIndex` (kurze Serien), Parser für `.zwo/.erg/.mrc` und Intervals-`workout_doc` |
| `ftptest` | FTP-Tests RPO 1–12 und Stufentest: `FtpTestProtocols` (baut sie als normale Workouts), `FtpFormulas`, `FtpTestEvaluator` (Ergebnis aus den Sekundenwerten, live und in der Analyse dieselbe Rechnung), `GearFit` (Gang und Startsteigung im Vorlauf der All-outs) |
| `sound` | `CueSounds` (Klangsynthese), `Announcements` (Ansagetexte) |
| `protocol` | `BleUuids`, `FtmsCodec`, `HeartRateCodec` (inkl. Polar PMD), `Dircon` |
| `link` | `GattTransport` (Schnittstelle), `GattLink` (Reconnect-Schleife), `FtmsTrainerLink`, `GattHeartLink`, `DirconTransport`, `TrainerCommand` (ERG, Steigung, Freigabe) + `CommandDelivery` (Zustellung mit Wiederholung) |
| `engine` | `RideEngine` (1-Hz-`tick`; α1 vorläufig → `RideState` + `DfaGuard`, final → Samples nachgetragen; `mark()` + `RideMarker`/`MarkerKind` Seufzer/Atem anhalten/Trinken/Metronom an-aus), `RideState`, `TrainerLink`/`HeartLink`, `Alpha1Final` (Vollrechnung aus der FIT-Schlagfolge: sortiert, ≤ letztes Sample, gültig, ganze ms; `WindowLookup` hält einen Fensterwert `holdSeconds`) |
| `ecg` | Ringpuffer, Snapshot-Auslöser mit Rate-Limit |
| `fit` | `FitExporter` (record, hrv auf ganze ms, lap, session, Developer-Felder #0 `Alpha1` (final robust, leer bei ungültig), #2 `RespRate`, #3 `Alpha1Quality` uint8 0/1/2; #1 frei (früher Artifacts); Marken als `event` user_marker/marker, `data` = `MarkerKind.code`, Pausen-Marken zwischen Timer-Stopp und -Start), `FitRrReader` (hrv → ms), `FitMarkerReader` (Marken zurück, Sekundenauflösung), `FitTimeline` (Zeitachse in ganzen Sekunden: Start = erstes Sample − 1 s abgerundet, Record bei t = 0, je Sample +1 s, nach Pause Neuansatz an der gerundeten Wanduhr; Runden/Session/Timer daraus → 60 min = 3601 Records, Spanne = elapsed = timer; vorher fehlte t = 0 → Strava 59:59, und Tick-Zittern gab 3659,999 s) |
| `sim` | `SimTrainer` (freie Fahrt: Leistung aus Gang `SimGear`, Tritt und Steigung, mit eigener Masse), `SimHeart` (`FractionalNoise`), `SimChest` (Brustkorb: Schwerkraft + Atmung + Tretbewegung, 50 Hz), Artefakt-Injektion |

## Pakete in `:app` (`de.ergcockpit`)

| Paket | Aufgabe |
|---|---|
| (Wurzel) | `App` (Koin-Modul `appModule`), `MainActivity` (Strava-Redirect, Bildschirm an) |
| `data` | `AppSettings` (ein JSON-Dokument im DataStore), `SettingsStore`, `SecretStore`, `AppLog`, `SessionRepository`, `WorkoutRepository`, `FitArchive`, `LocalFitBackup` |
| `data.db` | Room v4: Session, Sample (`alpha1` final + `alpha1Quality`), Rr, ArtifactMark (schneller Detektor), Lap, EcgSnapshot, Workout, Upload, EventLog, RideMarker (`ride_marker`: Ereignismarken, `kind` = `MarkerKind.code`) |
| `device` | `BleGattTransport`, `BleScanner`, `DirconDiscovery` (NSD), `DeviceManager`, `IdleRelease` (App 5 min nicht zu sehen und keine Aufzeichnung → Trainer und Gurt frei; `MainActivity.onStart/onStop`) |
| `remote` | `HttpRunner`, `IntervalsApi`, `StravaApi`, `UploadCoordinator`, `FitDriveBackup`, `CloudSync` |
| `ride` | `RideController` (Bindeglied Engine ↔ Geräte ↔ Datenbank ↔ UI; `discard()` verwirft eine Fahrt; `mark()` Ereignismarken; `ChartData` + `AlphaOverlay`: finale α1-Linie, vorläufiger Ausläufer, Einbrüche/Extraschläge/Marken auf Fahrsekunden), `RideService`, `AccRecorder` (Beschleunigungs-Rohdaten je Fahrt nach `files/acc/session_<id>.acc`) |
| `postride` | `PostRideCoordinator` (Knopf „Nach dem Training“: Abruf, Verlaufs-Cache, lokale Ablage, Drive-Abgleich), `SecretDriveStore`, `DriveStatus` |
| `ui` | `AppRoot` (Navigation), Cockpit (`CockpitScreen` + Bausteine `CockpitParts`; Kopfzeile rechts `SystemStatus`: Uhrzeit + Tablet-Akku, weil das Cockpit im Vollbild ohne Statusleiste läuft), Dashboard, Sensoren, Analyse, Einstellungen, `PostRidePanel`, `FtpTestHub` (Auswahl der FTP-Tests), `FtpTestViews` (Testkarte, Anweisung, Ergebnis), `Charts` (u. a. `PlanTimeline`), `Theme` (`Palette`, `Radius`, Schrift, `WindowLayout`), `Components` (eigene Tasten) |

## Datenfluss

Gerät (BLE / DIRCON / Simulator) → `GattLink`-Unterklasse → `DeviceManager` (Flows) → `RideController` →
`RideEngine.tick` (Filter → HR+ → Sollwert zurück an den Trainer; Physik, DFA, Runden, EKG-Snapshots) →
`StateFlow<RideState>` für die UI sowie Schreib-Channel → Room (alle 5 s, eine Transaktion) →
nach Trainingsende `SessionRepository.finalize` (α1-Vollrechnung `Alpha1Final` → Samples in der DB ersetzt, DB v3:
`sample.alpha1Quality` statt `artifactPct`; Fahrten von vor dem 20.12. – α1 ohne jede Qualität,
`Alpha1Final.isLegacy` – rechnet `SessionRepository.load` einmal neu und speichert sie, FIT-Dateien bleiben) → `FitExporter` → `FitArchive` → `UploadCoordinator`: zuerst Sicherungen (`LOCAL_FIT` über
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
- **Töne und Stimme:** `core/sound/CueSounds` synthetisiert Klangfarben je Bedeutung (`Timbre`: TICK = Einzähler
  3-2-1, BELL = dreifache Glocke „Last kommt“, GONG = „Erholung“, BRASS = Ende/HR+-Eingriff; Grundtöne ≤ 900 Hz,
  Pegel 0,95 FS mit tanh-Sättigung). `core/sound/Announcements` macht aus `RideEvent`s deutsche Texte.
  App: `ride/CuePlayer.kt` = `AudioDucker` (Audiofokus `GAIN_TRANSIENT_MAY_DUCK`, Halten 1,1 s, damit die Musik über
  den Einzähler leise bleibt) + `CuePlayer` (`AudioTrack`), `ride/VoiceCoach.kt` = Stimme; alle mit
  `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` → laufen über die Medienlautstärke und Kopfhörer, Spotify wird abgesenkt.
- **Natürliche Stimme** (23.12.): Ansagen bestehen aus Bausteinen, die an Satzzeichen enden („Gleich geht's los:“ ·
  „4 Minuten,“ · „280 Watt.“). `core/sound/VoiceBank` zerlegt den Text (längster Baustein zuerst, Schlüssel =
  Wortlaut samt Satzzeichen) und kennt die genaue Dauer; `VoiceCoach.BankVoice` dekodiert die Ogg-Opus-Ausschnitte aus
  `assets/stimme/ansagen.ogg` (Verzeichnis `ansagen.tsv`: Text, Anfang, Länge, ms). Das geschieht fortlaufend
  (24.12.): `AudioTrack` im `MODE_STREAM` mit Platz für den ganzen Satz, Start nach dem ersten Baustein genau
  `VoiceBank.START_MS` (500 ms) nach der Anforderung, der Rest folgt während der Wiedergabe. Grund: Am Tablet kostet das
  Dekodieren rund 115 ms je Sekunde Aufnahme (Prozessor im Leerlauf), ein ganzer Satz also bis über 1 s; der Emulator
  ist schneller und zeigt das nicht. Am Tablet nachgemessen (lautlos, bis 6 Bausteine/7,6 s): erster Baustein nach
  140–260 ms bereit, Start 30–60 ms nach Plan, mindestens 0,6 s Reserve bis zu einer Lücke, keine Aussetzer.
  `hush()` bricht eine Ansage ab (Sprung, Pause, Einzählen, Verwerfen). Fehlt
  ein Baustein, spricht die Geräte-TTS (`DeviceVoice`) die ganze Ansage. Erzeugt mit `tools/stimme` (Qwen3-TTS,
  künstliche Stimme aus `referenz.flac`). Neue Wendung in `Announcements` → neue Aufnahmen; `VoiceAssetsTest` (app)
  prüft die Abdeckung aller üblichen Ansagen. `Announcements.duration` rundet beim Sprechen (ab 1 min 5 s, ab 15 min
  1 min, ab 1 h 5 min), damit der Vorrat endlich bleibt.
- **Ansagen** (`RideEngine.announce`): `RideEvent.Upcoming` zum nächsten Abschnitt (Art, Dauer, Watt/Rampe,
  „Intervall n von m“, neue Ziel-Trittfrequenz ab 5 rpm Änderung: `StepPreview.cadenceRpm`). Aus Abschnitten unter 20 s
  heraus nur, wenn eine neue Serie oder ein harter Abschnitt ab 1 min folgt (`worthAnnouncing`), sonst redet die Stimme
  in Sprints und Treppen dazwischen. Eine Pause verwirft den Merker, die Ansage kommt danach erneut. „Halbzeit!“ in harten
  Abschnitten ≥ 2 min (Arbeitsschritt, Arbeitsteil einer Serie oder ≥ 88 % FTP). **Kurze Serien** (`workout/IntervalSeries.kt`:
  `SeriesIndex` erkennt A-B-A-B mit gleichen Schritten, Teil < 60 s) werden einmal vorher als Ganzes angesagt
  („Gleich 8 Intervalle: 30 Sekunden, 325 Watt. Pause: 15 Sekunden, 145 Watt.“) und dann nur mitgezählt (Los! …
  Letzte!, „Serie geschafft!“). Stimme nach dem Signal mit 450 ms Versatz (natürliche Stimme 500 ms).
- **Zeitplan der Ansagen** (`core/sound/AnnouncementTiming`): Vorlauf = Sprechdauer samt Anlauf der Stimme + 1 s Ruhe
  + 3 s Einzählen, mindestens 10 s, höchstens 25 s (`RideEngine(announceLeadS = …)`). Das Einzählen hat immer Vorrang:
  Spricht die Stimme dann noch (Abschnitt währenddessen gekürzt), verstummt sie. Reicht die Zeit nach dem Kürzen eines Abschnitts
  nicht mehr, kommt die knappe Fassung oder nur das Einzählen. Nebenansagen (HR+) entfallen, solange die Stimme
  spricht oder < 20 s Rest sind. Sprechdauer der Geräte-TTS schätzt `SpeechEstimate` (an 12 Google-Messungen geeicht).
  Im Diagnosemodus steht jede Ansage als Ereignis `ANSAGE` mit Dauer und Restzeit im Protokoll, dazu, wie viele
  Millisekunden nach Plan die Stimme wirklich eingesetzt hat.
- **FTP-Tests** (24.12., ersetzen den DFA-Stufentest): Beide sind gewöhnliche Workouts mit `testPhase` je Schritt; Player,
  Aufzeichnung, Runden, FIT und Upload brauchen keine Sonderwege. Alle Sollwerte stehen in Watt, damit eine Übernahme im
  Ausfahren sie nicht verschiebt. Schritte mit `free` haben kein ERG-Soll: `TickResult.gradeCommandPct` →
  `TrainerCommand.Slope` → `setSimulation` (0x11); ERG ↔ Steigung wechselt im Takt des Phasenwechsels, wird alle 10 s
  aufgefrischt und von `CommandDelivery` wiederholt, bis der Trainer bestätigt (4× im Abstand von 300 ms, danach Warnung
  und jede Sekunde ein weiterer Versuch). Ob der Trainer überhaupt Steigungen annimmt, fragt `RideController.probeSlope`
  schon nach dem Laden des Tests mit 0 % (Ergebnis im App-Protokoll, bei Ablehnung Hinweis und Warnzeile vor dem Start).
  In Testblöcken (`TestPhase.scored`) und im Vorlauf davor sperrt die Engine Sprünge, Dauer und Leistungskorrektur; hinaus
  geht es nur über `endTest()`, in die Rampe nur mit `TEST_LEAD_S` (15 s) Einfahren davor. Die Rampe
  endet von selbst nach > 10 s unter 25 % des Solls (`EngineTiming.rampStop…`, erst ab 60 s Rampe; Funklöcher zählen
  nicht). Das ERG-Soll begrenzt in der Rampe nur `maxTargetW`, nicht 3 × FTP. Vor Phasenwechseln zählt es 5 statt 3 s ein
  (`CueSounds.countInSeconds`). HR+, DFA-Wächter und Entkopplungshinweis ruhen.
- **Vorlauf der All-outs** (25.12., `TestPhase.LEAD_IN`, `GearFit`): Beim Wechsel aus dem ERG-Modus liegt der falsche Gang auf,
  eine feste Startsteigung träfe die erwartete Leistung (±20 %) nur in jedem vierten bis fünften Fall. Die letzten 30 s von Einfahren und
  Erholung laufen deshalb frei bei 0 %. `GearFit` misst über 3–5 s die Entfaltung (Tempo in der Ebene aus der Leistung ÷
  Trittfrequenz) und rechnet daraus die Steigung für `FreeLoad.expectedW` bei `FreeLoad.cadenceRpm`, begrenzt auf −2…+8 %, sonst
  „zu leicht“/„zu schwer“. Mit dem ersten Zählschlag (`GearFitConfig.applyS`) geht sie an den Trainer
  (`RideEngine.fitGear` → `WorkoutPlayer.setGrade`, `RideEvent.StartGradeSet`) und gilt im All-out weiter; dort regelt nichts mehr
  von selbst. Handkorrektur im Vorlauf = Zuschlag, der beim Schalten bleibt. Gemessen wird in der Ebene, weil sich Messfehler und
  die unbekannte Masse des Trainers dort kaum auswirken (P ~ v³). Ohne erkannten Gang gilt die Steigung des Plans (≈ 36 km/h).
  Modellrechnung mit trägem Rad, Rauschen und Schalten: 96 % (1 min) bzw. 90 % (12 min) landen innerhalb ±20 % der erwarteten
  Leistung. Signale: Der Vorlauf beginnt nur mit einem kurzen Schlag, Einzählen und Glocke gehören dem All-out.
- **Auswertung der FTP-Tests:** arithmetisches Mittel der rohen Sekundenwerte; fehlende Werte zählen wie in `PowerMetrics`
  nicht mit, gemeldete 0 W schon. `TestFault` macht ungültig (Block unvollständig, Pause > 5 s, > 10 % der Werte fehlen,
  FTP außerhalb `PLAUSIBLE_FTP_W`), `TestNote` schränkt nur ein (Erholung < 20 min, Minute nicht stärker als 12 min).
  Bezug für den Vergleich ist die FTP beim Start (`session.ftpW`).
- **Test-FTP und Profilabgleich** (`AppSettings.withTestFtp/withProfileFtp/withManualFtp`): `ftpFromTest` schützt die
  übernommene FTP, bis Intervals.icu einen neuen Wert meldet (`profileFtpW` = zuletzt gemeldeter); sonst nähme der nächste
  Abgleich das Ergebnis unbemerkt zurück.
- **Bemerkungen** der Schritte aus Intervals.icu erscheinen zu Schrittbeginn als Banner im Cockpit, aber nur, wenn sie
  mehr sagen als der Name (`cockpitNote`/`stepRemark`; Intervals schreibt den Namen oft als Text). „Gleich …“ steht
  nicht mehr im Banner – das sagt die Stimme und steht unter der Restzeit.
- **Atemfrequenz** (17.12.): Der H10 liefert neben dem EKG immer den PMD-Beschleunigungsstrom (Messart 2, 50 Hz,
  ±4 g, 16 Bit, 36 Werte je Paket). `AccRespiration` mittelt auf ein 10-Hz-Raster (90 s Puffer), alle 5 s schätzt
  `AccRespirationEstimator` über 60 s: zweifaches Kurbelfilter (gleitender Mittelwert über eine gebrochene
  Kurbelumdrehung), Lagesprünge > 50 mG/s ±2 s ausblenden, Trend je ruhigem Abschnitt (≥ 10 s) entfernen,
  Autokorrelation (1,2–10 s), erste deutliche Wiederholung + Oktavprüfung. Engine zeigt den Median der gültigen
  Schätzungen aus 30 s (`ACC_HOLD_MS`); `RideState.respirationFromMotion`.
  Am echten Gurt nur im Sitzen gegen Mitzählen geprüft (Abweichung < 0,5/min); FIT-Feld unverändert `RespRate`.
- **Atemfrequenz-Rückfall** (20.12., Bug D1): Bis dahin schaltete schon der bloße Beschleunigungsstrom die R-R-Schätzung ab.
  Beim Treten verwirft die Bewegungsschätzung praktisch jedes Fenster → Fahrt 19.12.: 0/3660 `RespRate`, Kachelzeile
  verschwunden (16./17.12. mit älterem Build 84 %/77 %). Jetzt: Bewegung, wenn sie einen gültigen Wert hat, sonst R-R
  (Sinusarrhythmie, bei flacher Atmung anfällig für Oberwellen). Die Anzeige hält den letzten gültigen Wert
  `EngineConfig.respirationHoldSeconds` = 15 s (`HeldValue`), danach „Atmung –“; Platz in der Kadenz-Kachel direkt nach
  dem Kadenzziel (vor km/h). Aufzeichnung/FIT halten nicht. Die Bewegungsschätzung selbst wurde nicht verändert.
- **Uploads:** Der RPE-PUT an Intervals läuft nur einmal je Wert (`UploadCoordinator.rpeDoneMessage`; vorher doppelt
  bei gleichzeitigem Auslösen).

## Robustheit (Abnahme 20.12., Befunde in REVIEW.md)

- **Zeit:** `app/ride/RideClock` ist die monotone Fahrtuhr (elapsedRealtime-basiert) für Engine-Takt, Links und
  Simulator; Uhrzeitsprünge des Systems verschieben keine Fahrsekunden mehr (M3).
- **Grenzen zentral:** `EngineConfig.safety` (`SafetyLimits`: Sollobergrenze → `RideEvent.TargetCapped`, unplausible
  Trainerwerte → `ImplausibleTrainerData`), `EngineConfig.timing` (`EngineTiming`: Frische 3,5 s, HRV-Takt, Kommando-
  Auffrischung 10 s, Tretschwelle, α1-Trend …), `HrPlusConfig` (Trendfenster, Steigungen, Band, Schrittsprung),
  `workout/ImportLimits` (Schritt ≤ 6 h, Workout ≤ 12 h, ≤ 100 Wiederholungen, ≤ 2000 Schritte, ≤ 500 % FTP,
  ≤ 2000 W; übersprungene Abschnitte werden gemeldet). `RobustDfaConfig` unverändert (M5: nur Grundtext „zu wenige Schläge“).
- **Leistungskennzahlen (M1):** Sekunden ohne Leistungswert zählen für Ø/NP/IF/TSS nicht, gemeldete 0 W zählen;
  3-s-/10-s-Anzeige rechnet fehlend als 0 W. Eine TSS-Formel (`PowerMetrics.trainingStress`) für Live, Runden, Sitzung, FIT.
- **Notfreigabe:** Absturz eines Ticks, ungefangene Ausnahme (`App`-Handler), Ende des Dienstes → `RideController.
  emergencyRelease` gibt den Trainer frei (ERG aus, ≤ 800 ms). Tick-Schleife bricht erst nach 10 Fehlern in Folge ab.
- **Speichern:** Schreibvorgänge mit 3 Versuchen und Barriere (`storageProblem` im Zustand); FIT atomar
  (temporäre Datei, `fd.sync()`, `ATOMIC_MOVE`); `SettingsStore` sichert unlesbare Einstellungen als
  `einstellungen_unlesbar_<ms>.json` und zeigt ein Banner (H6).
- **Workout-Ablauf:** Rampen treffen in der ersten Sekunde den Anfangs-, in der letzten den Endwert; Schritte ≤ 0 s
  werden ohne Tick übersprungen, Indizes bleiben die des Workouts (N2). Live-α1 nutzt dieselbe Ausreißermaske wie
  die Endrechnung (K1).
- **Schrift:** `ui/FitText` (BasicText + `TextAutoSize.StepBased`, mindestens 70 %) für Werte und Beschriftungen,
  die bei großer Systemschrift/Dichte sonst abgeschnitten würden (M15); `AlphaAxis` (0,2–1,6) für alle α1-Achsen.

## Unabhängige Analyse (21.12., Branch `fix/unabhaengige-analyse`, Details in ABARBEITUNG.md)

- **Trainer-Freigabe (K1):** `TrainerLink.release(crr, cwKgM)` – FTMS: Simulation 0 % (falls Bit 13 nicht verneint),
  sonst/abgelehnt Ziel 0 W, sonst Reset 0x01. `abortPendingCommand()` bricht ein hängendes Kommando vor der
  Notfreigabe ab; ein Verbindungsabbruch beendet laufende Kommandos mit `IOException` (→ `false`), nie mit Cancel
  (NB1, sonst starb die Kommandoschleife). `RideController.finish` wartet ≤ 3 s (`FINISH_RELEASE_WAIT_MS`) auf die Freigabe.
- **Gerätewechsel (K2):** `DeviceManager.rebuildPlan(alt, neu)` baut nur geänderte Teile neu; ein abgewählter
  verbundener Trainer wird vor dem Trennen freigegeben (`retire`, ≤ 1,5 s).
- **Engine:** Sanftanlauf nach Trainerlücke > 5 s (`EngineTiming.trainerGapSoftStartMs`), α1-Trend nach Pause/Ausfall
  leer (M9); HF-Doppel nur innerhalb 60 ms (`duplicateHeartWindowMs`, M1); Entkopplung ohne Leistung = NaN (H4);
  Schlagzeitstempel nie fallend (`HrvAnalyzer`, H1).
- **Uploads (M6):** `uploadFailureStatus` – Netzfehler, 5xx/429 → `PENDING` mit `WAITING_MESSAGE`, nachgeholt wie Drive.
- **FIT (M4):** Pause auf einer Rundengrenze zählt zur Runde davor; Runden schließen lückenlos an.
- **DFA-Wächter (H3):** Fenster mit `QualityReason.RhythmDominates` frieren den Stand ein wie „ungültig“
  (`DfaGuardConfig.freezeOnRhythmDominance`, Standard an); „nicht linear“ zählt weiter.
- **Atemrhythmus (21.12., nach Forschungsbericht):** `rhythmBeatsMin` 2,5 → 2,0 in Kotlin **und** `robust_dfa.py`, Referenzen neu
  (Fall `schnelle_atmung`). Ab `rhythmDominanceUnreliable` 0,50 (nur App) ist `RhythmDominates.unreliable` gesetzt: Kachel, Ø α1 und
  Rundentabelle grau, Chip „ohne Aussage“; Qualitätscode und FIT bleiben „eingeschränkt“.
- **Schwellenschätzung:** Punkte aus `AlphaSeconds` (finale Fenster ohne Atemdominanz), nicht mehr aus den gespeicherten Sekundenwerten.
- **Entkopplung:** Anzeige und Hinweis nutzen dieselbe Rechnung `blockDecoupling` (ein gleichmäßiger Grundlagenschritt ohne die ersten
  `decouplingSettleSeconds` 300 s); außerhalb eines Blocks bleibt der letzte Wert stehen, ohne Block keiner.
- **Display (N4):** `screenOnMs()` – Fahrt immer an, bereit/pausiert höchstens 20 min, ohne Workout nicht.
- **Farben (N3):** `Palette.ErrorOnTint` (#FFC2C2) für Schrift auf rot getönten Tasten (≥ 4,8 : 1).
- **Version:** 0.2.5 / versionCode 7 (25.12., FTP-Tests mit Vorlauf); 0.2.4 / versionCode 6 (24.12., Sprechbeginn, Ansagen bei Sprung/Pause/Verwerfen, Geräte im Hintergrund frei); 0.2.3 / versionCode 5 (24.12., Ansage-Zeitplan, Stimme, Randtasten); 0.2.2 / versionCode 4 (21.12., Atemrhythmus, Schwellen, Entkopplung); 0.2.1 / versionCode 3 (21.12., Diagnose-Nachlauf); 0.2.0 / versionCode 2 (21.12.).

## Diagnosemodus (20.12.)

Zuschaltbar unter Einstellungen → Diagnose (`AppSettings.diagnostics`, Standard aus). Ziel: Fehlersuche an echten
Fahrten ohne Debug-Build (Release ist nicht per `run-as` lesbar).

- **`core/diag/Diagnostics.kt`:** `EngineProbe` (Zwischenwerte eines Ticks: Rohpuls, Filterurteil, Alter der Daten,
  beide Atemschätzungen, vorläufiges α1-Fenster, eingetroffene Schläge; hängt als `TickResult.probe` an jedem Tick),
  `TickExtras` (Werte der App-Hülle: Kommando, Verbindungen, RSSI, Akku, Heap, Taktverzug), `TickCsv` (83 Spalten,
  neue nur ans Ende), `RawPacketLog` (Binärformat `ERGRAW1`, lesbar bis zum letzten vollständigen Paket).
- **`GattLink.trace`:** optionaler Mitschnitt jedes empfangenen Pakets vor der Auswertung (Fehler dort werden
  geschluckt); `DeviceManager` reicht ihn an `DiagnosticsRecorder.raw` weiter. Der Simulator hat keine Pakete.
- **`app/ride/DiagnosticsRecorder`:** schreibt nach `files/diag/session_<id>/` (`takt.csv`, `ereignisse.csv`,
  `rohpakete.bin`, `fahrt.txt`), Flush alle 5 s, threadsicher. Fortsetzen hängt an (Text) bzw. beginnt
  `rohpakete_<n>.bin`; ein Schreibfehler beendet nur das Protokoll und wird für die Fahrt nicht wiederholt.
- **`RideController`:** `recordDiagnostics` je Tick (Schalter wirkt sofort, auch mitten in der Fahrt), Ereignisse
  `BEDIENUNG` (`onEngine(action)`), `KOMMANDO` (mit Antwort und Dauer), `VERBINDUNG`, `EINSTELLUNG` (Diff),
  `LOG/<Stufe>` (`AppLog.mirror`), `FAHRT`. Nachlauf (21.12.): `finish()` schreibt die Puffer nur weg (`flush`),
  das Protokoll bleibt `DIAGNOSTICS_TAIL_MS` (5 s) nach der Freigabe offen, damit Freigabe-Kommando und
  Trainer-Antwort im Mitschnitt stehen; danach `endFor(id, …)` (wirkungslos, wenn schon eine neue Fahrt läuft).
  Verworfene Fahrten schließen sofort.
- **`app/data/DiagnosticsBundle`:** baut das Paket `ErgCockpit_Diagnose_<Start>_Fahrt<id>.zip` im Export-Cache
  (LIESMICH, Gerät, Einstellungen ohne Geheimnisse – die liegen getrennt im `SecretStore` –, App-Protokoll,
  Fahrtenliste, FIT, DB-Tabellen als CSV, `beschleunigung.acc`, Diagnoseordner). Weitergabe: `FitArchive.share`
  oder `PostRideCoordinator.uploadDiagnostics` → Drive `<Ordner>/ErgCockpit_Diagnose` (Upsert nach Dateiname).
  Pakete im Cache werden nach 24 h aufgeräumt; `SessionRepository.delete` löscht den Diagnoseordner mit.
- **Tests:** `core/diag/DiagnosticsTest`, `LinkTest` (Mitschnitt), `app/ride/DiagnosticsRecorderTest`.

## Verbindung (am Gerät erarbeitet)

- Android meldet beim Abschalten von Bluetooth keine Trennung → `GattLink.silenceTimeoutMs` (6 s ohne Daten = verloren).
- Geräte mit zufälliger statischer Adresse (KICKR BIKE) sind nach einem Bluetooth-Neustart über
  `getRemoteDevice` nicht erreichbar → `BleGattTransport.findByScan` sucht erst und verbindet mit dem Suchtreffer.
- `DeadObjectException` des Bluetooth-Dienstes wird als Verbindungsverlust behandelt.

## Layout

`WindowLayout`: `narrow` < 840 dp Breite, `short` < 800 dp Höhe, `tight` = beides (Splitscreen quer, 530×668 dp).
Geprüft am Tablet: Hochformat 668×1069 dp, Querformat 1070×668 dp, halbe Breite neben einer zweiten App. Im Splitscreen
bleiben Status- und Navigationsleiste stehen, nutzbar sind dort nur etwa 620 dp (`Sizes.neededHeight` rechnet damit). Mit der
Zeile des FTP-Tests wird der Ring rund 160 dp groß, mit Warnung oder Simulatorzeile 120 dp; `MetricRing` lässt unter 185 dp
eine, unter 155 dp beide Zeilen und eine Beschriftung weg.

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
- **RPE:** `session.rpe` (Room v2, `MIGRATION_1_2`, Schemas unter `app/schemas`). Abfrage per `RpeDialog` direkt nach
  dem Fahrtende (`AppRoot.askRpeFor`), änderbar in der Analyse. Übertragung als eigenes Upload-Ziel
  `UploadTarget.INTERVALS_RPE` (PUT `activity/{id}` `{"icu_rpe": n}`), das wartet, bis `INTERVALS` erledigt ist
  (`processAndFollow`). Strava hat kein RPE-Feld in der API, die FIT-Datei auch nicht. In den Berichten beider Apps:
  RPE = `icu_rpe`, sonst `perceived_exertion`.
- **Exportspalten (Parität):** Verlaufstabelle und Vergleichsübersicht führen Ø/Max HF, Ø TF/Drehmoment und
  Arbeit (kJ aus `icu_joules`, sonst ≈ Ø P × Zeit)/KH; Kennzahlentabelle „Arbeit / Energie / Carbs“.
  HRVT1 nur bei Spanne P10–P90 ≥ 15 bpm bzw. 40 W und r(α1, x) ≤ −0,5 (sonst bei Dauerfahrten unsinnig).
- **Einstellungen als Untermenüs** (`SettingsPage`): Einmal-Daten (Athlet, Konten, Datensicherung, HR+-Feinabstimmung, DFA,
  Physik, System) hinter `MenuCard`s; auf der Hauptseite nur, was vor einer Fahrt geändert wird.
- **Gestaltung (seit 20.12.2026, Entwurf „D v2“):** `Theme.kt` – Schrift Figtree (`res/font/figtree.ttf`, variabel,
  SIL OFL 1.1, Lizenztext `licenses/Figtree-OFL.txt`), `Palette` (flache Flächen `Surface` < `SurfaceHigh` < `SurfaceTop`
  ohne Rahmen; Farbe nur für Messwerte, Zustände und die Hauptaktion; `Palette.tinted()` für getönte Flächen),
  `Radius` (Card 22, Button 18, Inner 14, Chip 9), `Panel` als flache Karte. `Components.kt` definiert `Button`,
  `FilledTonalButton`, `OutlinedButton`, `TextButton` im eigenen Paket (gerundetes Rechteck statt Pille) – die
  Bildschirme importieren die Material-Tasten deshalb absichtlich NICHT. Symmetrie-Regel: keine Restzeilen –
  `StatGrid` (Kennzahlen in gleich vollen Zeilen) und `RpeSelector` (10 oder 5 + 5) wählen die Spaltenzahl danach.
- **Cockpit:** `CockpitScreen.kt` (Zustand, drei Anordnungen `WideBody`/`NarrowBody` mit `Sizes`, Kopfzeile, Bemerkungen,
  Blätter „Mehr“/„Marke“/„Beenden“) + `CockpitParts.kt` (Modell `MetricView` je Messwert → `MetricCard` hoch/flach,
  `MetricRing`, `MiniValue`; `Stepper`, `MainButton`, `DockButton`, `EdgeButtons`, `DetailList`). Quer: Randflächen
  − · Puls/α1 · Ring · Zeit/Kadenz · Randflächen + (je zwei: oben 5 %, unten 1 %, `EdgeControl`), Zeitkarte mit Soll des
  laufenden und nächsten Abschnitts samt Korrektur (`PlayerSnapshot.stepTarget/nextTarget`), darunter `PlanTimeline` (Charts.kt, Marke in Planzeit, damit
  sie nach ±1 min im richtigen Block bleibt) und die spiegelbildliche Leiste. Ringwert = `ringMetric` (nicht
  gespeichert, startet mit Leistung); wer im Ring steht, gibt seinen Platz an die Leistung ab. Haupttaste: Start →
  Pause → Weiter | Beenden. Mitte der Puls-Grenze-Taste = `toggleHrPlus`; `toggleHrLimitMode` liegt in „Mehr“.
  „Werte“ = `AppSettings.cockpitDetails` (Karten flach + zwei Listen à 7; auf halber Breite ersetzen Mini-Zeile und
  Listen die Karten und die Zeitleiste). Kein Live-Diagramm mehr im Cockpit (`RideChart` entfernt; `ChartData`
  bleibt für die Analyse). Feste Zeilenplätze in Karten und Ring, damit nichts springt.
- **Cockpit im FTP-Test:** dieselbe Anordnung, nur der Inhalt wechselt mit `CockpitUi.testPhase`: Testkarte (`testView`)
  auf dem Platz von α1, Anweisung und Countdown (`testHeadline`) statt des Namens in der Kopfzeile (schmal: eigene Zeile),
  Randflächen für die Steigung in Vorlauf und All-outs, Mitte der Leiste (`Controls`) mit den Bedienelementen der Phase. Im
  Vorlauf zeigt die Testkarte den Gang (`leadView`). Ergebnis
  (`FtpResultView`) als Blatt im Ausfahren und als Karte in der Analyse, jeweils mit Übernahme nach Rückfrage.
- **Sichtprüfung ohne Tablet:** Emulator-AVD `ErgCockpit_Tablet` (1504 × 940, `wm density 225` → 1070 × 668 dp; halbe
  Breite `wm size 746x940`, so hoch wie der echte Splitscreen mit Systemleisten `746x871`, Hochformat `940x1504`;
  Pixel-7-Aussparung per `cmd overlay disable com.android.internal.emulation.pixel_7` aus). Debug-Bau dort mit
  `install -r -g`, immer `-s emulator-5554`.

## Unbelegt

HR+ unter Last (griff in den Fahrten bis 21.12. nicht ein), natürliche Stimme und Randtasten in einer echten Fahrt,
FTP-Tests am echten Trainer unter Last (Umschalten ERG ↔ Steigung, Reaktionszeit auf eine Steigung, Gangerkennung im Vorlauf;
nachzusehen in `takt.csv`, Spalten `vorlauf_*`, und an der Protokollzeile „Vorlauf: …“).
Am 25.12. am Tablet belegt: Der KICKR BIKE nimmt 0x11 an (Abfrage mit 0 % beim Laden des RPO, DIRCON); beide FTP-Tests mit dem
Simulator im Release-Bau; Hochformat und Splitscreen der neuen Oberfläche.
Am 16.12. mit echter Fahrt belegt: ERG-Regelgüte (Ø < 1 W), Hintergrundbetrieb über 30 min, Strava-, Intervals- und
Drive-Upload, HRV-Berichtsteile. Am 17.12. (zweite Fahrt, 60 min) belegt: neue Töne/Ansagen mit Musik, RPE-Dialog und
RPE-PUT (Intervals übernimmt `icu_rpe`), ERG bei 64 rpm (Ø −1 W), H10-Beschleunigungsstrom (im Sitzen gegen Mitzählen).
Am Tablet mit KICKR BIKE und Polar H10 belegt: BLE (FTMS, HF, R-R, EKG), DIRCON, Wiederverbindung, alle drei Layouts.
