# Abarbeitung der unabhängigen Analyse

Branch `fix/unabhaengige-analyse` (ab `eefb2ba`), Stand 21.12.2026. Grundlage: `ANALYSE_UNABHAENGIG.md` (unverändert).

## 1. Zusammenfassung

Alle 26 Befunde wurden am Code geprüft, Fehler wo möglich zuerst mit einem roten Test nachgestellt. Jeder Befund
war ganz oder teilweise richtig. 23 sind behoben. H3, H6, N4 und der Kontrastteil von N3 kamen nach deiner
Entscheidung vom 21.12. dazu (Abschnitt 3). 3 bleiben bewusst ohne Fix (M10, N5, N8; Gründe in der Tabelle).
Behoben sind auch beide kritischen: die Trainer-Freigabe hat jetzt
Ersatzwege und wartet nicht mehr auf ein hängendes Kommando, ein Gurtwechsel trennt den Trainer nicht mehr. Dabei
kam ein weiterer, ernster Fehler zutage (NB1): Ein Verbindungsabbruch während eines Kommandos beendete die
Kommandoschleife, danach kam kein Sollwert mehr am Trainer an. Bei H2 lag der Bericht falsch, sein Vorschlag hätte
einen Fehler eingebaut. Die App ist **einsatzbereit mit Auflagen**: alle Tests, Lint und beide Builds sind grün,
die DFA-Referenz ist unverändert. Die Freigabe-Wege (K1, K2, NB1) liefen aber nur gegen nachgebildete Geräte und
müssen am KICKR geprüft werden (Abschnitt 6). Die Release-APK 0.2.0 ist gebaut und muss noch signiert werden.

## 2. Befunde

Urteile: bestätigt / teilweise bestätigt / nicht bestätigt / nicht prüfbar. „rot → grün“ heißt: der Test schlug vor
dem Fix fehl.

| ID | Schwere laut Bericht | Urteil | Begründung / Beleg | Fix (kurz) | Test | Commit |
|---|---|---|---|---|---|---|
| K1 | kritisch | bestätigt | FreeRide sendete nur 0x11; lehnte der Trainer ab oder fehlte das Simulations-Bit, blieb ERG aktiv. Die Notfreigabe wartete hinter einem hängenden 0x05 auf das Lock. | `release()`: Simulation 0 % → sonst Ziel 0 W → sonst Reset 0x01; `abortPendingCommand()` vor der Notfreigabe; Fahrtende wartet ≤ 3 s auf die Freigabe | `LinkTest`: Kaskade, ohne Sim-Bit, Notfreigabe bei hängendem 0x05 (rot → grün) | 74e4985 |
| NB1 | neu | bestätigt | `onDisconnected()` brach ein laufendes Kommando mit `cancel()` ab. Beim Aufrufer kam eine `CancellationException` an, die Kommandoschleife im `RideController` endete still. | Abbruch mit `IOException` → Ergebnis `false` | `LinkTest` „Verbindungsabbruch während eines Kommandos“ (rot → grün) | 74e4985 |
| K2 | kritisch | bestätigt | `DeviceManager.rebuild()` baute bei jeder Auswahländerung alle Links neu, auch bei einem Gurtwechsel. Ein abgewählter Trainer wurde ohne Freigabe getrennt. | `rebuildPlan()` baut nur Geändertes neu; `retire()` gibt einen verbundenen Trainer vorher frei (≤ 1,5 s) | `RebuildPlanTest` (3 von 4 rot → grün) | 0e5350a |
| H1 | hoch | bestätigt | Dicht folgende Pakete oder der Höchstwert 65535 erzeugten fallende Schlagzeitstempel. Live- und Final-DFA sortierten dadurch unterschiedlich. | Zeitstempel nie kleiner als der vorige; `RobustDfa.isUsable` unverändert (Gleichstand mit robust_dfa.py) | `HrvAnalyzerTest`, Szenario aus dem Bericht (rot → grün) | 4103ea7 |
| H2 | hoch | teilweise bestätigt | Laut Polar BLE SDK (`PmdControlPointResponseCode`) ist 6 = ALREADY_IN_STATE. Die Laufzeitlogik war richtig. Falsch war nur die Texttabelle ab Code 4. Der Vorschlag des Berichts (5) wäre falsch gewesen. | Texte nach SDK; gemeinsame Konstante `PmdControlResponse.ALREADY_IN_STATE` | `CodecTest` korrigiert (hatte die falschen Texte festgeschrieben); `LinkTest` Code 6/5 (war schon grün) | 82fe62a |
| H3 | hoch | teilweise bestätigt | Zahlen stimmen (`beispiel.fit`: 316 eingeschränkt, 19 ungültig, 2 gut, Kotlin-CLI = Python). Dass „eingeschränkt“ zählt, ist bewusst (Commit b5bdcfe). Der Wächter ist ab Werk aus. In der Z1-Fahrt liegt α1 im Median bei 0,64; fast jedes Fenster trägt „Atemrhythmus dominiert“, der Wächter hätte fälschlich gedrosselt. | nach deiner Entscheidung: Bei „Atemrhythmus dominiert“ friert der Wächter ein wie bei „ungültig“, „nicht linear“ zählt weiter. Schalter `DfaGuardConfig.freezeOnRhythmDominance` (Standard an), robust_dfa unverändert | `DfaGuardTest` (neu); DFA-Referenzlauf (Abschnitt 7) | 56c17a6 |
| H4 | hoch | bestätigt | Fehlende Leistung ging als 0 W in die Entkopplung ein (+9,50 % nachgestellt). | NaN statt 0 W | `RideEngineTest` (rot → grün) | 71a89b1 |
| H5 | hoch | bestätigt | Der Intervals-Parser prüfte `ImportLimits` nicht. Die Grenze liegt bei 2000 Schritten, nicht bei 500 wie im Bericht. | Abbruch ab `MAX_STEPS`, `ImportLimits.check` | `WorkoutSourcesTest`, 6 Fälle (rot → grün) | 1d326b3 |
| H6 | hoch | teilweise bestätigt | apksigner auf `release/ErgCockpit-0.1.0.apk` (18.12.): v1/v2 fehlen. v3 für API 24–32 trägt das Debug-Zertifikat, v3.1 ab API 33 den Release-Schlüssel (Lineage-Rotation, bewusst). `signingConfigs` fehlt, weil du selbst signierst. versionCode war noch 1. | Version 0.2.0 / versionCode 2. Signieren bleibt Handarbeit (kein Passwort im Build) | `aapt2 dump badging`: versionCode 2, 0.2.0 | 2ff2193 |
| M1 | mittel | bestätigt | Das Doppelfenster `rr/2` (300 ms bei 100 bpm) verwarf echte Folgepakete. | Fenster 60 ms (`EngineTiming.duplicateHeartWindowMs`) | `EngineSafetyTest` 250 ms (rot → grün) | 8869388 |
| M2 | mittel | teilweise bestätigt | (a) Trennung während `requestMtu()` wurde verschluckt; (d) Notify vor Indicate am Control Point: beides am Code bestätigt. (b) BT-Aus erst nach 6–12 s und (c) parallele Scans: bestätigt, ohne Gerät nicht nachstellbar. | (a) Flag `disconnected`; (d) Indication am FTMS Control Point; (b) und (c) ohne Fix | ohne Unit-Test (Android-GATT); manuelle Testliste | 52d5fdc |
| M3 | mittel | bestätigt | Ist `startForeground()` gescheitert, löste `onDestroy()` die Notfreigabe auf dem Main-Thread aus. | Notfreigabe nur, wenn der Dienst wirklich im Vordergrund war | ohne Unit-Test (Android-Dienst) | bbe26ba |
| M4 | mittel | bestätigt | Eine Pause genau auf der Rundengrenze fehlte in `lap.total_elapsed_time`. Die Summe der Runden war kleiner als die Sitzung. | Die Pause zählt zur Runde davor, Runden schließen lückenlos an | `FitExporterTest` M4 (660/300/300, Summe = Sitzung) (rot → grün) | 568cebe |
| M5 | mittel | bestätigt | (a) `.mrc` ohne MINUTES-Zeile wurde als Watt gelesen; (b) `IntervalsT` mit PowerOnLow/High wurde konstant auf High gefahren. | `.mrc` standardmäßig % FTP; Low → High als Rampe, OnPower bleibt konstant | `WorkoutSourcesTest` (rot → grün) | e686ceb |
| M6 | mittel | bestätigt | Netzfehler bei Intervals/Strava führten zu FAILED, ohne Nachholen. | `uploadFailureStatus`: Netzfehler, 5xx, 429 → PENDING, nachgeholt wie bei Drive | `UploadFailureTest` (rot → grün) | 5ea6c81 |
| M7 | mittel | teilweise bestätigt | (a) und (b): Schreiben der CSV und Erzeugen des PNG liefen auf dem Main-Thread. (c) `runBlocking` beim ersten Lesen der Einstellungen bleibt bewusst (sonst kurz Standardwerte wie die FTP). | Export auf IO/Default, Teilen auf Main | ohne Unit-Test (Compose-Klick); kompiliert, Lint grün | fa2ee78 |
| M8 | mittel | teilweise bestätigt | (b) Beim Überschreiben einer vorhandenen FIT-Kopie fehlte `IS_PENDING`: bestätigt. (a) `readBytes()` des Diagnosepakets: bestätigt, aber nur auf Knopfdruck und bei Paketen von wenigen bis einigen zehn MB. | (b) `IS_PENDING = 1` vor dem Überschreiben; (a) ohne Fix | ohne Unit-Test (MediaStore) | 12a162a |
| M9 | mittel | bestätigt | (a) Nach einer Trainerlücke sprang die volle Last ohne Sanftanlauf; (b) der α1-Trend verglich mit Werten von vor der Pause. | Sanftanlauf nach Lücke > 5 s; Trendspeicher leer bei Pause/Ausfall | `RideEngineTest` 2 Tests (rot → grün) | fe5ac91 |
| M10 | mittel | bestätigt | Die App-Schicht hat wenig Tests, detekt/ktlint sind nicht eingerichtet. | kein eigener Fix; neu sind `RebuildPlanTest`, `UploadFailureTest`, `FormatNumberTest` (`:app` 21 → 28 Tests). detekt bewusst nicht eingeführt (wäre ein Umbau) | – | – |
| N1 | niedrig | bestätigt | `controller.chart` hat keinen Abnehmer mehr, `liveChart()` lief trotzdem alle 2 s. | Berechnung entfernt; `ChartData` bleibt für die Analyse | `:app` grün | f945354 |
| N2 | niedrig | bestätigt | Der Hinweis „höchstens 3 % Artefakte“ stimmt seit der robusten DFA nicht mehr. | Text nach `dfaPoints()` | – | 85f5eb6 |
| N3 | niedrig | teilweise bestätigt | (a) `formatNumber(∞)` zeigte „Infinity“; (b) Lint-Warnung zum Offset; (c) Kontrast nachgerechnet: #FF6B6B auf #653D43 = 3,29:1. | (a) `!isFinite()`; (b) `offset { IntOffset }`; (c) nach deiner Entscheidung: Schrift und Symbol in `Palette.ErrorOnTint` #FFC2C2. Beenden 5,97:1, Verwerfen 6,86:1, bestätigt 4,82:1 | `FormatNumberTest` (rot → grün); Lint-Warnung verschwunden; Kontrast nachgerechnet | 30e090e, ec3e748 |
| N4 | niedrig | bestätigt | Das Display bleibt an, solange ein Workout geladen ist. Laut Code-Kommentar seit 0.1.0 so gewollt. Ein liegen gelassenes Tablet mit geladenem Workout blieb aber unbegrenzt an. | nach deiner Entscheidung: während der Fahrt immer an, bereit oder pausiert höchstens 20 min, danach gilt die Bildschirmsperre des Geräts (`screenOnMs`) | `ScreenOnTest` | 43e646f |
| N5 | niedrig | bestätigt | Der OAuth-Client steht in `BuildConfig`, wenn `%USERPROFILE%\.intervalsai\oauth_client.json` existiert. `Log.*` bleibt im Release, `strictFullModeForKeepRules=false` bleibt. Für Eigengebrauch bewusst so. | kein Fix | – | – |
| N6 | niedrig | bestätigt | `put()` ohne `catch` hätte die App beim Speichern abstürzen lassen; `has()` meldete nach Schlüsselverlust „hinterlegt“. | `put()` fängt ab und protokolliert; `has()` prüft die Entschlüsselung. Es wird nichts gelöscht | ohne Unit-Test (Android-Keystore) | e32d91a |
| N7 | niedrig | teilweise bestätigt | (a) `reset()` wird seit K1 genutzt, `stopOrPause()` bleibt ein harmloser Rest; (b) namenlose Geräte mit FTMS/CPS/HRS fehlten in der Suche; (c) `maxCadence` fehlt im FIT (die Portale rechnen sie aus den Records); (d) die 8-s-Nachkontrolle läuft im Lock, darauf baut die RPE-Reihenfolge auf. | (b) Anzeige als „Gerät <Adresse>“; (a), (c), (d) ohne Fix | ohne Unit-Test (Android-Scan) | 32646ab |
| N8 | niedrig | bestätigt | lifecycle 2.9.2 löst `ObsoleteLintCustomCheck` aus; 3 Warnungen „Unchecked cast“ in den `:plan`-Tests. | kein Fix (ein Abhängigkeits-Update gehört nicht in diese Runde) | – | – |

Zusätzlich: `9467a73` (FIT-Prüftest 30/60 min mit Pause), `8bb047d` und `2999a0c` (`docs/architecture.md`).

## 3. Bewusste Verhaltensentscheidungen

- **Freigabe-Kaskade (K1):** Simulation 0 % → Ziel 0 W → Reset (0x01). Reset gibt die Steuerung ab; danach muss
  die App die Steuerung neu anfordern. Das passiert beim nächsten Kommando von selbst.
- **Fahrtende wartet höchstens 3 s** auf die bestätigte Freigabe, bevor die Aufzeichnung schließt. Die Notfreigabe
  (Absturz, Dienstende) wartet weiterhin höchstens 800 ms.
- **Trainerwechsel während der Fahrt bleibt erlaubt (K2).** Der alte Trainer wird vorher freigegeben (≤ 1,5 s),
  ein Gurtwechsel lässt den Trainer unberührt.
- **Nach Wiederverbinden (M9)** sendet der Link zunächst den letzten Sollwert. Die Engine blendet ab einer Lücke
  über 5 s per Sanftanlauf neu ein.
- **HF-Doppel (M1):** Nur identische Pakete innerhalb von 60 ms gelten als Doppel.
- **Uploads (M6, Frage 4):** Netzfehler, 5xx und 429 bei Intervals/Strava → „wartet“, nachgeholt beim App-Start und
  nach der nächsten Fahrt. Andere Fehler (z. B. 401, abgelehnte Datei) bleiben „fehlgeschlagen“.
- **FIT-Runden (M4, Frage 6):** Eine Pause genau auf der Grenze zählt zur Runde davor, damit die Summe der Runden der
  Sitzungszeit entspricht. Die Timerzeit der Runden bleibt unverändert.
- **`.mrc` ohne Einheitenzeile = % FTP, `.erg` ohne Einheitenzeile = Watt (M5).**
- **Einstellungen werden beim Start weiter synchron gelesen (M7 c):** lieber 10–50 ms Wartezeit als einige
  Millisekunden mit Standard-FTP.
- **Keine Änderung an robust_dfa-Schwellen.** `RobustDfa.isUsable` blieb unverändert.

Nach deiner Entscheidung vom 21.12. (umgesetzt nach meiner Empfehlung):

- **DFA-Wächter (H3):** Bei „Atemrhythmus dominiert“ friert er ein: Eine bestehende Drosselung bleibt, es wird
  weder weiter gedrosselt noch angehoben. Die Atemschwingung drückt α1 nach unten. In lockeren Fahrten würde der
  Wächter sonst gerade dort eingreifen, wo er nicht soll. Folge: In Fahrten mit starker Atemmodulation greift er
  kaum noch ein. „Nicht linear“ zählt weiter mit. Zurück zum alten Verhalten mit
  `DfaGuardConfig(freezeOnRhythmDominance = false)`.
- **Version 0.2.0 / versionCode 2 (H6):** Statt 0.1.1, weil seit 0.1.0 neue Funktionen dazukamen (robuste DFA,
  neues Cockpit, Diagnosemodus).
- **Beenden- und Verwerfen-Taste (N3 c):** Die rote Tönung bleibt, Schrift und Symbol sind hellrot (#FFC2C2). So
  bleibt die Taste als „rot = Ende“ erkennbar und erreicht ≥ 4,5:1 auch in der dunkleren Bestätigungsstufe.
- **Display (N4):** Während der Fahrt immer an. Vor dem Start und in Pausen 20 min, damit Aufbauen und Trinkpausen
  nicht vom Sperrbildschirm unterbrochen werden. Danach greift die Bildschirmsperre des Tablets, die Aufzeichnung
  läuft unberührt weiter.
- **Uploads ohne Netz (M6) und Pause auf der Rundengrenze (M4):** bleiben wie umgesetzt.

## 4. Neu gefundene Probleme

- **NB1 (behoben, ernst):** Ein Verbindungsabbruch mitten in einem Kommando beendete die Kommandoschleife. Danach
  erreichte kein Sollwert und keine Freigabe mehr den Trainer, bis die Fahrt neu gestartet wurde.
- **`CodecTest` schrieb die falschen PMD-Fehlertexte fest (H2).** Der Test ist korrigiert.
- **Bericht H2 und H5 enthielten Sachfehler:** Bei H2 ist Code 6 laut Polar-SDK korrekt. Bei H5 gilt die Grenze 2000,
  nicht 500.
- **FIT mit Pause:** Nach einer Pause setzt der Zeitstrahl an der Wanduhr an. Bis dahin aufgelaufene Taktdrift
  landet in der Pause, die Wanduhrzeit kann um 1 s von „Dauer + Pause“ abweichen. Die Timerzeit stimmt exakt.
  Kein Fehler, im Test so festgehalten.
- **DFA-Referenz:** Zusätzlich zu den vier erwarteten HF-Einbrüchen erkennt die DFA einen bei 0,8–20,8 s
  (Randeffekt am Fahrtbeginn). Python und Kotlin rechnen dabei gleich.
- Nicht behoben, nur notiert: `FtmsCodec.stopOrPause()` ist ungenutzt; `maxCadence` fehlt im FIT; das Lock im
  `UploadCoordinator` hält Strava-Abfragen und die 8-s-Nachkontrolle.

## 5. Offen für dich

Erledigt am 21.12.: H3, H6 (Version), N3 c, N4, M6 und M4 (Abschnitt 3). Offen bleibt:

1. **Frage 2 (Trainer):** Welche Trainer außer dem KICKR BIKE v2? Was die Firmware bei einem Funkabbruch mit dem
   Widerstand macht, lässt sich nur am Gerät klären (Abschnitt 6, Schritte 2 c und 4).
2. **N8:** lifecycle beim nächsten Abhängigkeits-Update anheben?
3. **Branch:** Nicht gepusht und nicht nach `main` gemergt. Die Release-APK 0.2.0 ist gebaut, aber nicht signiert
   und nicht am Tablet installiert.

## 6. Manuelle Testliste am Trainer

Voraussetzung: Release-APK signiert (`apksigner verify --print-certs` zeigt deinen Schlüssel) und am Tablet
installiert, KICKR und H10 verbunden. Wo eine Fahrt beendet wird, lädt Intervals automatisch hoch. Das ist für eine
echte Trainingsfahrt gedacht.

1. **Freigabe am Fahrtende (K1).** ERG-Workout starten, im Intervall bei ≥ 200 W „Beenden“ und „Speichern“ wählen.
   *Erwartet:* Der Widerstand fällt innerhalb von 3 s spürbar ab, freies Weiterkurbeln ist möglich. Das
   Diagnoseprotokoll zeigt „Freigabe“ ohne Fehler.
2. **Notfreigabe (K1).** ERG-Fahrt bei ≥ 200 W. (a) App aus der Übersicht der letzten Apps wischen.
   *Erwartet:* Die Aufzeichnung und die ERG-Last laufen weiter (so gewollt). (b) Am PC
   `adb shell am crash de.ergcockpit` ausführen (Absturz nachstellen). *Erwartet:* Der Widerstand fällt innerhalb
   von etwa 1 s ab. Nach dem Neustart bietet die App die Fahrt zur Wiederherstellung an. (c) „Beenden erzwingen“
   in den App-Infos. Hier kann die App nichts mehr senden. *Beobachten:* Was macht der KICKR (gehört zu Frage 2)?
3. **Gurtwechsel während der Fahrt (K2).** In den Einstellungen einen anderen Gurt wählen (oder H10 ab- und wieder
   anwählen). *Erwartet:* Der Trainer bleibt verbunden, die ERG-Last bleibt, nur die HF fällt kurz aus.
4. **Funkabbruch des Trainers (K1/NB1/M9).** Bei 200 W Bluetooth am Tablet für 10 s ausschalten.
   *Beobachten:* Was macht der KICKR mit dem Widerstand (halten oder abfallen)? Notieren, das beantwortet Frage 2.
   Bluetooth wieder einschalten. *Erwartet:* Wiederverbindung innerhalb von 30 s. Danach steigt das Soll über
   etwa 5 s an, statt zu springen. Weitere Sollwertwechsel kommen wieder an (das zeigt NB1).
5. **Bluetooth aus erkennen (M2 b).** Wie Schritt 4. *Erwartet:* Das Cockpit meldet den Ausfall nach 6 bis 12 s.
   Die tatsächliche Zeit notieren.
6. **Beide Sensoren gleichzeitig weg (M2 c).** H10 abnehmen und den KICKR kurz vom Strom trennen.
   *Erwartet:* Beide verbinden sich innerhalb von 30 s neu. Im Protokoll steht kein Scan-Fehler („scanning too
   frequently“).
7. **H10-EKG nach Wiederverbinden (H2).** EKG in den Einstellungen an, H10 kurz abnehmen und wieder anlegen.
   *Erwartet:* Das EKG läuft weiter, ohne die Meldung „ungültiger Parameter“.
8. **Geräte ohne Namen (N7 b).** Gerätesuche öffnen. *Erwartet:* Trainer/Gurte erscheinen mit Namen. Ein Gerät,
   das zuerst ohne Namen meldet, steht kurz als „Gerät <Adresse>“ da und wird dann ersetzt.
9. **Upload ohne Netz (M6).** Eine echte Fahrt im Flugmodus beenden. *Erwartet:* Intervals/Strava zeigen „wartet“
   statt „fehlgeschlagen“. Netz an, App neu öffnen: Upload erledigt, keine Doppelung in Intervals.
10. **FIT-Kopie überschreiben (M8 b).** In der Analyse zweimal „In Dokumente sichern“. *Erwartet:* Eine
    vollständige Datei in `Documents/ErgCockpit`, die sich in Intervals öffnen lässt.
11. **Export in der Analyse (M7).** „Als PNG“ und „R-R als CSV“ antippen. *Erwartet:* Kein Hängen der
    Oberfläche, der Teilen-Dialog erscheint.
12. **Workout-Import (M5).** Eine `.mrc` ohne `MINUTES PERCENT`-Zeile und eine `.zwo` mit `IntervalsT
    PowerOnLow/PowerOnHigh` laden. *Erwartet:* Die `.mrc`-Werte als % FTP, die Intervalle als Rampe im Profil.
13. **Ring im Cockpit (N3 b).** Beim Wechsel der Ringanzeige mit weniger Zeilen. *Erwartet:* Der Inhalt bleibt
    zentriert und gleitet wie bisher.
14. **Pause auf der Intervallgrenze (M4).** Genau beim Intervallwechsel pausieren, 1 min warten, fortsetzen. Nach
    der Fahrt in Intervals die Runden ansehen. *Erwartet:* Die Runden schließen lückenlos an, ihre Summe entspricht
    der Gesamtzeit.
15. **DFA in Intervals.** Nach einer Fahrt mit H10. *Erwartet:* Der Stream „Alpha1“ ist sichtbar. Die
    Upload-Meldung lautet „DFA a1 erkannt“.
16. **DFA-Wächter in lockerer Fahrt (H3).** Z1/Z2-Fahrt mit eingeschaltetem DFA-Wächter. *Erwartet:* Zeigt die
    α1-Karte „Atemrhythmus ~3“, drosselt der Wächter nicht (Zustand ruhig oder eingefroren), auch wenn α1 unter
    0,75 liegt. Ist der Hinweis weg und α1 stabil unter dem Ziel, drosselt er nach etwa 1 min um 3 W.
17. **Display (N4).** Workout laden, nicht starten, Tablet liegen lassen. *Erwartet:* Etwa 20 min lang an, danach
    greift die normale Bildschirmsperre. In der Fahrt geht das Display nie aus. In einer Pause bleibt es 20 min an.
18. **Beenden-Taste (N3 c).** Pausieren. *Erwartet:* „Beenden“ steht hellrot auf rot getönter Fläche und ist aus
    Fahrposition gut lesbar. Ebenso „Verwerfen“ im Beenden-Blatt.
19. **Version.** Einstellungen bzw. App-Infos. *Erwartet:* 0.2.0. `adb install -r` klappt über 0.1.0 (versionCode 2 > 1).

## 7. Abschlussprüfung

JDK `%USERPROFILE%\java\17.0.13+11`, Gradle 9.9.4, AGP 9.5.3. detekt/ktlint sind nicht eingerichtet, instrumentierte
Tests gibt es nicht.

| Prüfung | Befehl | Ergebnis |
|---|---|---|
| Unit-Tests aller Module | `gradlew test :app:testDebugUnitTest --rerun-tasks` (zuletzt nach den Entscheidungen vom 21.12.) | 388 Tests, 0 Fehler, 1 übersprungen (`LiveIntervalsCheck`, wie vorher). Vorher 364. |
| Kotlin-Warnungen | dieselbe Ausgabe, Zeilen `w:` | nur die 3 bekannten „Unchecked cast“ in `ExportSupportGoldenTest` (N8), keine neuen |
| Android Lint | `gradlew :app:lintDebug :app:lintRelease` | je 0 Fehler, 1 Warnung (`ObsoleteLintCustomCheck` lifecycle, N8). Vorher 2: `UseOfNonLambdaOffsetOverload` ist mit N3 behoben |
| Builds | `gradlew :app:assembleDebug :app:assembleRelease` | erfolgreich: `app-debug.apk` (70,4 MB), `app-release-unsigned.apk` mit R8 (4,9 MB), nicht signiert; `aapt2 dump badging`: versionCode 2, versionName 0.2.0 |
| DFA-Referenz | `gradlew :core:robustDfa -Pfit=…\referenz\data\beispiel.fit -Pcsv=…` und `sollwerte.py data\beispiel.fit` | CSV bitgleich mit dem Lauf vor allen Änderungen. Extraschläge 193,2/193,9 s, 548,8/549,5 s, 920,9/921,6 s. Einbrüche 100,7–130,8, 755,1–781,1, 1129,5–1160,5, 1529,7–1556,6 s (+ Randeffekt 0,8–20,8 s). Median α1 13–15 min 0,643, 26–28 min 0,729 bei (lo, hi] bzw. 0,742 bei [lo, hi]. Qualität 316 eingeschränkt / 19 ungültig / 2 gut. Kotlin = Python |
| FIT 30/60 min | `FitExporterTest` „30 und 60 min …“ | erster Record = `session.start_time`, letzter − erster = 1800 bzw. 3600 s, ein Record je Sekunde |
| FIT mit Pause | `FitExporterTest` „30 und 60 min mit 2 min Pause …“, „M4 Pause auf der Rundengrenze …“ | erster Record = `start_time`, Timerzeit = geplante Dauer, Wanduhr = Dauer + Pause (± 1 s), Zeitstempel in Dateireihenfolge monoton, Runden lückenlos |
| Developer-Felder | `FitExporterTest` „Roundtrip …“ | Feldbeschreibungen `Alpha1`, `RespRate`, `Alpha1Quality`. `Alpha1` fehlt bei ungültiger Qualität (Qualität 0) und vor dem ersten finalen Fenster |
| Datenbank | – | keine Schemaänderung, keine Migration nötig. Einstellungen, Fahrten und Strava-Verknüpfung bleiben unberührt |
