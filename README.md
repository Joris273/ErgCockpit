# ErgCockpit

Native Android-App (Kotlin, Jetpack Compose, Material 3) als Indoor-Cycling-Cockpit für ein 8,8"-Tablet im
Quer- und Hochformat: ERG-Steuerung eines FTMS-Trainers, Herzfrequenz-Regelung (HR+), DFA α1 in Echtzeit mit
Artefakt- und EKG-Diagnose, zwei geführte FTP-Tests, virtuelle Geschwindigkeit, eine FIT-Datei je Training, Upload zu
Intervals.icu und Strava, dazu die Auswertung „Nach dem Training“ mit Ablage in Google Drive.

**Stand 0.2.5:** Build und 522 Unit-Tests sind fehlerfrei, Lint meldet keine Fehler. Die App ist am Tablet mit KICKR BIKE und
Polar H10 geprüft; was dabei belegt wurde und was noch offen ist, steht unten unter „Stand der Geräteprüfung“. Neu in 0.2.5 sind
die FTP-Tests; sie sind bisher nur im Simulator gefahren.

| Cockpit (Querformat, Simulator) | Analyse einer Fahrt |
|---|---|
| ![Cockpit im Querformat](docs/screenshots/cockpit.png) | ![Analyse](docs/screenshots/analyse.png) |

| Auswahl der FTP-Tests | RPO 1–12: das 12-min-Zeitfahren |
|---|---|
| ![Auswahl der FTP-Tests](docs/screenshots/ftp-tests.png) | ![FTP-Test im Cockpit](docs/screenshots/ftp-test-cockpit.png) |

Die Bilder stammen aus dem eingebauten Simulator, nicht aus einer echten Fahrt.

**Was die App während der Fahrt zeigt:** in der Mitte ein Ring mit der Leistung (Soll, Zone, 3-s-Mittel), dessen
Bogen den Fortschritt des Abschnitts zeigt; daneben Karten für Herzfrequenz mit HR+-Grenze, DFA α1 mit Trend und
Qualität, Trittfrequenz samt Atemfrequenz sowie den laufenden Abschnitt mit Restzeit und dem, was danach kommt – die
Watt dort enthalten die gerade eingestellte Korrektur. Darunter liegt der Plan als Zeitleiste – bewusst ohne
Messkurven, die zeigt die Analyse nach der Fahrt. Eigene Bemerkungen zu einem Schritt aus Intervals.icu erscheinen zu
dessen Beginn als Banner, oben rechts stehen Uhrzeit und Akkustand des Tablets. Glocke, Gong und eine natürlich
klingende deutsche Stimme kündigen jeden Abschnitt an (Dauer, Watt, neue Trittfrequenz, Halbzeit; kurze Serien wie
30/15 werden einmal angesagt und dann mitgezählt), Musik wird dabei kurz leiser gestellt.

**Bedienung im Cockpit:**

- Die Flächen am linken und rechten Rand senken bzw. heben die Leistung, oben um 5 %, unten um 1 %. Die Korrektur
  bleibt über die Abschnitte hinweg erhalten.
- Eine Karte antippen holt ihren Wert in den Ring (z. B. die Trittfrequenz bei Kraftausdauer); die Leistung rückt
  dann auf deren Platz. Nochmal antippen stellt die Leistung zurück. Jede Fahrt beginnt mit der Leistung im Ring.
- Die Haupttaste unten links ist vor der Fahrt „Start“, in der Fahrt „Pause“ und teilt sich in der Pause in
  „Weiter“ und „Beenden“.
- „Dauer“ verlängert oder kürzt den laufenden Abschnitt um eine Minute. Bei der Puls-Grenze verstellen − und +
  die Grenze, die Mitte schaltet HR+ ein und aus.
- „Werte“ blendet die Nebenwerte ein (Distanz, Tempo, Fahr- und Restzeit, Runde, Ø Leistung, NP, 10 s, IF, TSS,
  Arbeit, Pw:Hr, HR+ aktiv, EKG) und merkt sich den Zustand.
- „Mehr“ enthält, was selten gebraucht wird: Schritt zurück, Runde, EKG-Ausschnitt, Leistung ± 5 W, Korrektur
  zurücksetzen und den Wechsel zwischen Zonen-Automatik und fester Puls-Grenze.

## Bauen und installieren

Voraussetzungen: JDK 17, Android-SDK (API 37). Der Gradle-Wrapper (9.9.4) liegt im Projekt.

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\java\17.0.13+11"
.\gradlew.bat test :app:lintDebug :app:assembleDebug
```

- Build-Ausgaben liegen außerhalb des Projekts unter `%LOCALAPPDATA%\ErgCockpit\build\<modul>`
  (`-PbuildInProject` hält sie im Projektordner).
- Die Debug-APK liegt danach unter `%LOCALAPPDATA%\ErgCockpit\build\app\outputs\apk\debug\app-debug.apk`.
  Installation mit `adb install -r <Pfad>`, als eigener Schritt und nicht mit dem Build verkettet.
- Fertige, signierte APKs stehen auf GitHub unter „Releases“. Eine davon installierte App lässt sich nicht mit einem
  selbst gebauten Stand überschreiben (andere Signatur); Android verlangt dann erst die Deinstallation, und dabei
  gehen die Daten der App verloren.
- Gradle führt Tests bei unveränderten Eingaben nicht erneut aus; für einen erzwungenen Lauf `--rerun` anhängen.

## Erster Start ohne Hardware: Simulator

Unter **Sensoren** den Schalter **Simulator** einschalten. Trainer (Watt-Latenz 3–5 s) und Pulsgurt
(verzögerte Herzfrequenz, R-R-Intervalle mit lastabhängiger Korrelation, EKG) werden dann nachgebildet.
Über die Schaltflächen daneben lassen sich Störungen einspeisen (HF-Spike, ausgelassener Schlag,
Signalausfall), um Artefaktschutz und EKG-Snapshots zu prüfen. Zum Verbinden echter Geräte den Simulator wieder ausschalten.

## Einrichtung

### Geräte
- **Trainer per Bluetooth:** Sensoren → Suchen → Gerät wählen. Genutzt wird FTMS (Dienst 0x1826); meldet ein
  Gerät nur Cycling Power (0x1818), werden Leistung und Trittfrequenz angezeigt, aber kein ERG gesteuert.
- **Trainer per WLAN (DIRCON):** Tablet und Trainer im selben WLAN; unter Sensoren „WLAN (DIRCON)“ wählen,
  das Gerät erscheint über mDNS (`_wahoo-fitness-tnp._tcp`, Port 36866). Bluetooth oder WLAN wird je Gerät
  gespeichert.
- **Pulsgurt:** Polar H10 per Bluetooth. Herzfrequenz und alle R-R-Intervalle kommen über den
  Standard-Dienst, das Roh-EKG (130 Hz) und die Beschleunigung (50 Hz) über den Polar-Messdienst.
- **Atemfrequenz:** Mit dem H10 kommt sie aus der Brustkorbbewegung: Der Gurt kippt bei jedem Atemzug leicht mit.
  Die App blendet das Treten (über eine Kurbelumdrehung gemittelt) und Lagewechsel des Oberkörpers aus und sucht
  die Dauer eines Atemzugs per Autokorrelation. Findet sie keinen gültigen Wert (beim Treten bisher fast immer),
  gilt die Schätzung aus den R-R-Intervallen (Sinusarrhythmie; bei flacher Atmung liegt sie oft beim Doppelten).
  Die Kachel hält den letzten gültigen Wert 15 s und zeigt danach „Atmung –“. Die Bewegungsschätzung ist im Sitzen
  gegen Mitzählen geprüft; die Rohdaten jeder Fahrt bleiben in der App (`files/acc`, etwa 1 MB je Stunde).
- Bricht eine Verbindung ab, verbindet die App selbständig neu; die Aufzeichnung läuft weiter.

### Intervals.icu
Einstellungen → Intervals.icu → API-Key eintragen (intervals.icu → Einstellungen →
Entwickler-Einstellungen) und „Testen und Profil übernehmen“ wählen (FTP, Zonen, Gewicht). Auf der
Startseite lädt „Intervals.icu abgleichen“ Profil und geplante Einheiten von −2 bis +14 Tagen; die
vergangenen stehen getrennt unter „Vergangen – zum Nachholen“. Als FTP gilt die Indoor-FTP des Profils.
Fertige Trainings werden auf Wunsch automatisch hochgeladen.

### Nach dem Training (Berichte für die Trainingsanalyse) und Google Drive
Der Knopf „Nach dem Training“ auf der Startseite entspricht dem gleichnamigen Knopf der Python-App
`intervalls_abruf_final`: Er holt die letzten 7 Tage, den Verlauf und den Trainingsplan von Intervals.icu
und erzeugt `gemini_quick_export.md`, `gemini_training_history.md`, `gemini_training_details.md` und
`gemini_training_plan.md`. Der erste Lauf lädt den ganzen Verlauf (einige Minuten), jeder weitere nur Neues.
Ein Lauf lässt sich abbrechen und setzt beim nächsten Mal dort fort.

Ist Google Drive verbunden (Startseite „Drive verbinden“ oder Einstellungen → Konten und Synchronisation),
landen die Berichte im selben Ordner wie bei der Python-App (Vorgabe `NotebookLM_Intervals`) und überschreiben
dort die gleichnamigen Dateien. Ordnername und optional die Ordner-ID (aus der Drive-Adresse hinter
`…/folders/`) sind einstellbar; „Ordner prüfen“ zeigt nur lesend, welcher Ordner gefunden wurde und welche
Dateien darin liegen. Ein fehlender Ordner wird beim Abgleich nie still angelegt, sondern nur über den Knopf
„Ordner … neu anlegen“. Die Anmeldung läuft im Browser; danach zur App zurückwechseln. Ohne Verbindung bleiben
die Berichte in der App, der Quick-Export lässt sich über „Teilen“ weitergeben.

Hat eine Fahrt bei Intervals.icu die Streams `dfa_a1` oder `respiration` (laut `stream_types`, z. B. von
ErgCockpit aufgezeichnet), holen beide Apps sie mit einem Zusatzabruf und ergänzen im Kennzahlenblock
DFA α1 (Mittel, Zeit über 0,75 und unter 0,5), eine HRVT1-Schätzung (Puls und Leistung bei α1 = 0,75 aus einer
linearen Regression, nur ohne Extrapolation) und die Atemfrequenz; die Intervalltabelle bekommt die Spalten
„Ø α1“ und „Ø AF“. Ohne diese Streams bleiben die Berichte unverändert. Das Roh-EKG kennt Intervals.icu nicht;
es bleibt in ErgCockpit (Analyse, EKG-Export).

Der Zugriff nutzt den Scope `drive.file`: Die App sieht nur Dateien, die mit demselben Google-OAuth-Client
angelegt wurden. Deshalb übernimmt der Build den Client der Python-App aus
`%USERPROFILE%\.intervalsai\oauth_client.json` (Typ „Desktop-App“); die Datei gehört nicht ins Repository. Die
veröffentlichten APKs bringen diesen Client mit. Google stuft Client-ID und Secret installierter Apps nicht als
geheim ein; geschützt wird über PKCE und die eigene Anmeldung jeder Person. Fehlt die Datei beim Bauen, lässt sich
der Inhalt einer `client_secret.json` in den Einstellungen einfügen.

### Datensicherung der Fahrten
Jede fertige Fahrt liegt zuerst als FIT-Datei im privaten Speicher der App, zusammen mit allen Rohdaten in der
Datenbank. Ein fehlgeschlagener Upload zu Intervals.icu oder Strava löscht nichts; unter „Analyse“ lässt er sich
erneut anstoßen. Zusätzlich legt die App nach jeder Fahrt zwei Kopien an, abschaltbar unter Einstellungen →
Datensicherung:

- **`Documents/ErgCockpit`** auf dem Tablet (öffentlicher Ordner „Dokumente“). Diese Kopie bleibt bei
  Deinstallation und „Daten löschen“ erhalten und ist per USB oder Dateimanager erreichbar. Ein erneuter Versuch
  überschreibt dieselbe Datei. Nach einer Neuinstallation sieht die App ihre alten Kopien nicht mehr; Android
  hängt dann bei gleichem Namen eine Nummer an.
- **Google Drive, Unterordner `ErgCockpit_FIT`** im eingestellten Drive-Ordner (nur wenn Drive verbunden ist).
  Den Unterordner legt die App bei Bedarf selbst an, den Hauptordner wie beim Abgleich nie. Ist Drive nicht
  erreichbar, wartet die Sicherung und wird beim nächsten App-Start und nach der nächsten Fahrt nachgeholt.

Die Sicherungen laufen vor den Uploads, auch für wiederhergestellte Fahrten. „Alle Fahrten nachsichern“ holt
die Kopien für alle gespeicherten Fahrten nach, die noch keine haben. Beim Löschen einer Fahrt in der App
bleiben beide Kopien erhalten.

### Diagnose (Fehlersuche)
Unter Einstellungen → Diagnose lässt sich der **Diagnosemodus** einschalten. Dann schreibt die App je Fahrt
zusätzlich mit (etwa 6 MB je Stunde, privater Speicher `files/diag/session_<id>/`):

- `takt.csv`: jede Sekunde der vollständige Zustand der Regelung – Plan, Soll, gesendetes Kommando und Antwort des
  Trainers, HR+, vorläufiger DFA α1 mit Kenngrößen, beide Atemschätzungen (Bewegung und R-R), Rohpuls vor dem
  Störfilter, Alter der Sensordaten, Verbindungen, Akku, Taktverzug,
- `ereignisse.csv`: Bedienschritte, Kommandos an den Trainer mit Antwortzeit, Verbindungswechsel, geänderte
  Einstellungen und alle Zeilen des App-Protokolls,
- `rohpakete.bin`: jedes empfangene Paket von Trainer und Gurt unverändert (damit auch das vollständige Roh-EKG),
- `fahrt.txt`: Gerät, App-Version, Workout, Einstellungen und Engine-Konfiguration beim Start.

Auf derselben Seite lässt sich für jede der letzten Fahrten ein **Diagnosepaket** (ZIP) bauen und entweder in den
Drive-Unterordner `ErgCockpit_Diagnose` legen oder über das Teilen-Menü weitergeben. Das Paket enthält auch ohne
Diagnosemodus die FIT-Datei, Sekundenwerte, R-R-Intervalle, EKG-Ausschnitte, die Rohdaten der
Brustgurt-Beschleunigung, Einstellungen und das App-Protokoll; alle Formate beschreibt die beiliegende
`LIESMICH.txt`. Es enthält Messdaten, Gerätenamen und -adressen und die Namen der Konten, aber keine Zugangsdaten.
Der Schalter wirkt sofort, auch in einer laufenden Fahrt; ein Schreibfehler beendet nur das Protokoll, nie die
Aufzeichnung. „Protokolle löschen“ entfernt nur die Zusatzprotokolle.

### Strava
1. Unter strava.com/settings/api eine eigene API-Anwendung anlegen. Strava verlangt zuerst ein App-Symbol, z. B.
   `app\src\main\res\mipmap-xxxhdpi\ic_launcher.png` (192 × 192). Website beliebig (z. B. `https://localhost`),
   „Authorization Callback Domain“ `localhost`.
2. Unter Einstellungen → Konten und Synchronisation Client-ID und Client-Secret eintragen, dann
   „Mit Strava verbinden“. Die Anmeldung läuft im Browser und kehrt über `ergcockpit://localhost/strava`
   in die App zurück.
3. „Nach der Fahrt automatisch hochladen“ einschalten. Die Basis-URL der API ist einstellbar.

Die Datei beginnt mit einem Record genau bei der Startzeit und endet genau nach der Fahrzeit (60 min = 3601
Records); Strava zeigt deshalb die volle Dauer (vorher 59:59). Strava zeigt die Entwicklerfelder nicht an; sie stehen in der FIT-Datei und werden von Intervals.icu
ausgewertet: `Alpha1` (finaler robuster Wert, leer bei „ungültig“), `Alpha1Quality` (0 = ungültig,
1 = eingeschränkt, 2 = gut) und `RespRate`. Die Marken stehen als FIT-Ereignisse `user_marker` mit dem
Markencode im Feld `data` (1 Seufzer, 2 Atem anhalten, 3 Trinken, 4 Metronom an, 5 Metronom aus).

### HyperOS: Aufzeichnung im Hintergrund
Die App meldet auf der Startseite, wenn die Akku-Optimierung noch aktiv ist, und führt direkt zur
Ausnahme. Zusätzlich in den App-Einstellungen von HyperOS **Autostart** erlauben und den Energiesparmodus
der App auf **Keine Beschränkungen** stellen. Während der Fahrt hält ein Vordergrunddienst mit
Benachrichtigung die Aufzeichnung am Leben; der Bildschirm bleibt an.

Läuft keine Fahrt, gibt die App Trainer und Gurt frei, sobald sie 5 Minuten nicht mehr zu sehen ist. Beim nächsten
Öffnen verbindet sie sich von selbst wieder.

### Geheimnisse
API-Key, Client-Secret und Tokens liegen AES-256-GCM-verschlüsselt mit einem Schlüssel aus dem Android
Keystore auf dem Gerät. Sie stehen weder im Quellcode noch in der Datensicherung.

## FTP-Tests

Startseite → „FTP-Tests“. Beide Tests laufen als geführte Einheit: Die Kopfzeile sagt, was zu tun ist, vor jedem
Phasenwechsel zählen Ton und Anzeige fünf Sekunden herunter, und jede Phase bzw. Stufe beginnt eine Runde.
Aufgezeichnet, gespeichert und hochgeladen wird wie bei jedem Training. HR+ und DFA-Wächter ruhen.

| | RPO 1–12 (Universität Mailand / GCN) | FTP-Stufentest (Ramp Test) |
|---|---|---|
| Ablauf | 10 min Einfahren mit drei Spin-ups, 1 min All-out, 20 min locker, 12 min All-out, 5 min Ausfahren | 5 min Einfahren, dann ab 100 W jede Minute +20 W bis zur Ausbelastung, 5 min Ausfahren |
| Trainer | All-outs und je 30 s Vorlauf gegen eine Steigung, alles andere im ERG-Modus | durchgehend ERG-Modus |
| FTP | Ø 12 min minus 5 % von Ø 1 min | 75 % der besten gleitenden Minute |
| Einstellbar | Leistung beim Einfahren, Zieltrittfrequenz der All-outs | Startleistung (80–200 W), Steigerung (15, 20, 25 W) |

- **All-outs:** Die Leistung bestimmen Gang, Trittfrequenz und Steigung. Randflächen (1 % und 0,2 %) und Leiste (0,5 %)
  verstellen die Steigung sofort. Ob der Trainer Steigungen annimmt, prüft die App schon beim Laden des Tests und warnt
  sonst vor dem Start.
- **Vorlauf für den richtigen Gang:** Im ERG-Modus ist der Gang gleichgültig, im All-out entscheidet er. Deshalb endet
  der ERG-Modus 30 s vor jedem All-out. In dieser Zeit rollt man in der Ebene mit gewohnter Trittfrequenz weiter, und die
  App erkennt den Gang aus Leistung und Trittfrequenz. Daraus folgt die Startsteigung, die bei 100 rpm (1 min) bzw.
  95 rpm (12 min) genau die erwartete Leistung verlangt: das 2-fache bzw. 1,1-fache der bisherigen FTP. Sie kommt mit
  dem ersten Zählschlag, fünf Sekunden vor dem Start. Schalten ist bis dahin jederzeit möglich; reicht die Steigung für
  einen Gang nicht aus, bittet die Kopfzeile darum. Der Vorlauf zählt zum Einfahren bzw. zur Erholung, der Test wird
  also nicht länger.

  ![Vorlauf vor dem 1-min-All-out: Der Gang passt, die Startsteigung steht fest](docs/screenshots/ftp-test-vorlauf.png)

- **Während des Tests** steht am Platz von α1 die Testkarte mit dem Mittelwert des Blocks bzw. der besten Minute und der
  daraus hochgerechneten FTP. In den Testblöcken liegen Dauer und Soll fest. Die Erholung lässt sich nach einer
  Rückfrage verkürzen, das Ergebnis trägt dann einen Hinweis.
- **Ende der Rampe:** Taste „Ausbelastung / Test beenden“, oder von selbst, wenn die Leistung länger als 10 s unter
  einem Viertel des Solls liegt.
- **Gültig** ist ein Test nur, wenn die Testblöcke ganz gefahren sind (Rampe mindestens 60 s), nicht länger als 5 s
  unterbrochen waren, höchstens 10 % der Leistungswerte fehlen und die FTP zwischen 50 und 700 W liegt. Fehlende Werte
  zählen nicht als 0 W. Sonst nennt das Ergebnis den Grund, und es gibt keine Übernahme.
- **Übernahme:** Das Ergebnis steht im Ausfahren und später in der Analyse. „Neue FTP übernehmen“ ändert nach einer
  Rückfrage die FTP in der App, nicht die bei Intervals.icu. Der Profilabgleich lässt die Test-FTP stehen, bis dort ein
  neuer Wert eingetragen ist.
- **Genauigkeit:** In der Studie zum RPO 1–12 ([Gotti u. a. 2026](https://doi.org/10.1055/a-2974-4845), 23 trainierte
  Radfahrer) hing das Ergebnis eng mit den Schwellen aus dem Labor zusammen (r = 0,87 bis 0,99), im Einzelfall wichen
  beide aber spürbar voneinander ab. Am aussagekräftigsten ist der Vergleich mit den eigenen früheren Tests.

## Funktionen in Kürze

- **Workouts:** Intervals.icu-Kalender, Dateien `.zwo`, `.erg`, `.mrc`, FTP-Tests, freies ERG und
  freie Fahrt. Pause, Schritt vor/zurück, ±1 min, Leistungskorrektur in % und Watt, manuelle Runde.
- **HR+:** hält die Herzfrequenz an der Grenze – nimmt die Sollleistung in kleinen Schritten zurück, wenn der
  geglättete Puls darüber liegt, und hebt sie an, wenn er dauerhaft darunter bleibt (nur während getreten wird
  und frühestens 45 s nach einem Lastsprung). Im Cockpit mit einem Druck auf die Mitte der Puls-Grenze-Taste ein-
  und ausschaltbar, etwa für Erholungsintervalle. Einzelne Fehlmessungen lösen nichts aus.
- **HF-Grenze aus der Zone:** Die Grenze folgt dem Abschnitt – HF-Ziel des Workouts, sonst die Obergrenze der
  HF-Zone, die zur Leistungszone des Schritts gehört (Zonen aus Intervals.icu; Sweet-Spot zählt zur HF-Zone 4),
  sonst der fest eingestellte Wert. In Zone 1 wird nie angehoben.
- **Signale und Sprachansagen:** Einzähler 3-2-1 vor jedem Lastwechsel, dann eine dreifache Glocke, wenn die Last
  kommt, ein Gong für die Erholung und eine Fanfare am Ende. Vor jedem Abschnitt sagt eine deutsche Stimme an, was
  kommt („Gleich Intervall 2 von 4: 4 Minuten, 260 Watt“), und zwar so früh, dass sie 1 s vor dem Einzählen fertig
  ist: mindestens 10 s, bei langen Ansagen bis zu 25 s vorher. In harten Abschnitten kommt „Halbzeit!“. Kurze Serien
  wie 30/15 werden einmal vorher als Ganzes angesagt und dann nur mitgezählt („Los! – Zwei – … – Letzte!“).
  Überspringen und Pause brechen eine laufende Ansage ab.
  Signale und Stimme laufen über die Medienlautstärke und Kopfhörer; Spotify & Co. werden dabei kurz leiser
  (abschaltbar). Probe-Knöpfe unter Einstellungen → Ablauf.
- **Natürliche Stimme:** Die Ansagen setzt die App aus fest eingebauten Aufnahmen einer künstlichen Frauenstimme
  zusammen, ohne Netz und ohne Sprachausgabe des Geräts. Was es dort nicht gibt (z. B. über 800 W), spricht die
  Sprachausgabe des Geräts (Google-Sprachausgabe, deutsche Stimme nötig); sie lässt sich in den Einstellungen auch
  ganz statt der natürlichen Stimme wählen.
- **RPE:** Nach dem Training fragt die App, wie anstrengend es war (1–10). Der Wert geht als RPE an die
  Intervals.icu-Aktivität (auch nachträglich in der Analyse änderbar) und steht damit in den Berichten von
  „Nach dem Training“. Strava kennt kein RPE-Feld in seiner Schnittstelle.
- **Fenstergrößen:** Hochformat, Querformat und halbe Breite im Splitscreen sind vollständig bedienbar.
- **DFA α1 (robust):** 2-Minuten-Fenster alle 5 s. Extraschläge und kurze HF-Einbrüche werden erkannt und
  aus der Rechnung ausgeschlossen statt geglättet; jedes Fenster bekommt eine Qualität (gut / eingeschränkt /
  ungültig) mit Begründung. Die Karte zeigt live einen vorläufigen Wert, das Diagramm der Analyse und die
  FIT-Datei den finalen (rund drei Minuten später, nach der Fahrt vollständig neu gerechnet). Bei „ungültig“
  steuert der Wert nichts.
  Optionaler Guard bei 0,75. Die Karte zeigt die Qualität: Wert in Bandfarbe = gut, gedimmt = eingeschränkt
  (mit Kurzgrund), grau „ohne Aussage“ = der Atemrhythmus bestimmt das Signal und drückt α1 unabhängig von der
  Belastung, „–“ = ungültig. Bei dominierendem Atemrhythmus drosselt der Guard nicht. Das Diagramm schattiert ausgeschlossene HF-Einbrüche, markiert Extraschläge
  rot am oberen Rand und zieht Linien bei 0,75 und 0,5. **Marken:** Taste „Marke“ oder Tasten 1–4 einer
  Bluetooth-Tastatur: 1 Seufzer, 2 Atem anhalten, 3 Trinken, 4 Metronom an/aus; sie erscheinen gepunktet im
  Diagramm. Alle Parameter: `core/.../dsp/robust/RobustDfaConfig.kt`. Eine FIT-Datei lässt
  sich mit demselben Code auswerten: `gradlew :core:robustDfa -Pfit=<datei.fit> [-Pcsv=<ausgabe.csv>]`.
- **Aufzeichnung:** alle 5 s in die lokale Datenbank. Nach einem Absturz bietet die App an, die Sitzung als
  FIT-Datei wiederherzustellen oder zu sichern und am letzten Schritt fortzusetzen.
- **Analyse:** Intervall-Tabelle, DFA-Schwellen-Diagramm mit Regression auf 0,75 (nur ohne dominierenden
  Atemrhythmus und ab R² 0,5, sonst „nicht auswertbar“ mit Grund), EKG-Inspektor, Export als CSV und PNG.
- **Pw:Hr (Entkopplung):** nur im gleichmäßigen Grundlagenblock (konstantes Ziel bis 85 % FTP), ohne dessen erste
  5 Minuten; sichtbar ab Minute 15 des Blocks, danach bleibt der Wert stehen. Ohne solchen Block „–“.
- **Zusätze:** Sanftanlauf der Sollleistung nach Start und Pause (Intervallwechsel setzen das volle Soll
  sofort, damit kurze Intervalle ihre ganze Zeit in der Zone behalten), Entkopplungs-Hinweis, Kontrolle nach
  dem Upload, ob Intervals.icu den DFA-Stream erkannt hat. Beim Beenden lässt sich eine Fahrt verwerfen.

## Prüfung gegen das echte Intervals.icu-Konto

Ein rein lesender Selbsttest (Profil und Kalender, gibt keine Messwerte aus) läuft nur, wenn der Key als
Umgebungsvariable der Sitzung gesetzt ist:

```powershell
$env:INTERVALS_API_KEY = "<Key>"
.\gradlew.bat :app:testDebugUnitTest --rerun --tests "*LiveIntervalsCheck*" -i
```

Den Key nicht in Dateien speichern.

<!-- Sprungziele für die Links aus den Release-Texten bis 0.2.4, als das Datum noch in der Überschrift stand -->
<a id="stand-der-geräteprüfung-17122026"></a><a id="stand-der-geräteprüfung-24122026"></a>

## Stand der Geräteprüfung

Stand: 25.12.2026. Am Tablet mit KICKR BIKE und Polar H10 geprüft:

- Mehrere echte Trainings (30 und 60 min) zwischen dem 16. und 23.12.: ERG-Regelgüte (mittlere Abweichung unter
  1,5 W, Lastwechsel in 2–3 s, auch bei 64 rpm), Aufzeichnung ohne Lücke, Töne und Ansagen mit Musik, RPE-Abfrage und
  Übertragung an Intervals.icu, Sicherung lokal und in Google Drive, Upload zu Intervals.icu und Strava (die
  Strava-Anmeldung erneuert sich selbst), seit dem 21.12. mit der neu gestalteten Oberfläche im Querformat.
- Natürliche Stimme (24.12.): Einzählen und Ansagen über die Probe-Knöpfe in den Einstellungen.
- Atemfrequenz aus der Brustkorbbewegung im Sitzen gegen Mitzählen: Abweichung unter 0,5 Atemzügen je Minute.

- Bluetooth: Trainer (FTMS, ERG-Freigabe, bestätigtes Soll), Herzfrequenz, R-R und Roh-EKG; Wiederverbindung
  nach Bluetooth aus/an (Trainer nach 1 s, Gurt nach wenigen Sekunden).
- DIRCON über WLAN: Fund per mDNS, Verbindung, ERG-Freigabe, Fahrt mit bestätigtem Soll.
- Intervals.icu: Profil (Indoor-FTP, Zonen), Kalender, Workout mit Bemerkungen.
- Cockpit in Hochformat, Querformat und Splitscreen; HF-Grenze aus der Zone (auch Sweet-Spot); Schrittwechsel;
  Wiederherstellung nach erzwungenem App-Ende; Verwerfen einer Fahrt.
- Neu gestaltete Oberfläche (20.12., Release-Bau) im Querformat mit dem Simulator: Cockpit bereit, fahrend und in
  der Pause, „Werte“, Blätter „Mehr“, „Marke“ und „Fahrt beenden?“, Verwerfen; dazu Übersicht, Sensoren, Analyse
  und Einstellungen. Seit dem 25.12. auch in Hochformat und Splitscreen.
- FTP-Tests (25.12., Release-Bau 0.2.5) mit dem Simulator: Stufentest bis zum Ergebnis; RPO 1–12 mit Gangerkennung und
  Handkorrektur im Vorlauf, 1-min-All-out, Beginn des 12-min-All-outs und Abbruch. Der KICKR BIKE nimmt Steigungen an;
  abgefragt wurden nur 0 % über WLAN.
- „Nach dem Training“: voller Lauf und Folgelauf gegen das echte Konto, Berichte zeichengleich mit der
  Python-Vorlage (bis auf den Zeitstempel); Abbruch und Fortsetzen.

Noch nicht geprüft:

1. HR+ unter Last: Die Herzfrequenzgrenze wurde in den bisher ausgewerteten Trainings nicht erreicht.
2. Natürliche Stimme und Randtasten (0.2.3 und 0.2.4) in einer echten Fahrt mit Musik.
3. HyperOS: mehrstündige Aufzeichnung bei ausgeschaltetem Bildschirm bzw. App im Hintergrund.
4. Dateiimport (`.zwo`, `.erg`, `.mrc`) und Exporte am Gerät.
5. FTP-Tests am echten Trainer unter Last: Umschalten zwischen ERG und Steigung, wie schnell er auf eine neue Steigung
   reagiert und ob der Vorlauf den Gang richtig erkennt.

## Bekannte Einschränkungen

- Die Lenkertasten des KICKR BIKE werden nicht ausgewertet (proprietäres Protokoll).
- Beim Treten findet die Atemmessung aus der Brustkorbbewegung fast nie einen gültigen Wert; dann gilt die Schätzung
  aus den R-R-Intervallen.
- ±1 min ändert nur den laufenden Schritt.
- „Sichern und fortsetzen“ nach einem Absturz ergibt zwei FIT-Dateien; ein FTP-Test lässt sich danach nur sichern.
- Die All-outs der FTP-Tests fahren gegen eine Steigung (FTMS-Simulation), nicht gegen feste Widerstandsstufen. Den
  Gang meldet der Trainer nicht, die App berechnet ihn. Weil sie nicht weiß, mit welchem Gewicht der Trainer rechnet,
  kann die Leistung bei Zieltrittfrequenz um bis zu etwa 20 % von der erwarteten abweichen.
- Die aufgezeichnete Herzfrequenz ist der plausibilisierte Wert (Störimpulse ausgefiltert). Die
  R-R-Intervalle stehen immer unverändert in der Datei.
- Die Oberflächentexte stehen deutsch im Kotlin-Code, nicht in `strings.xml`.
- Die Debug-APK ist rund 78 MB groß (kein Shrinking im Debug-Build).

## Aufbau

`:core` (reines Kotlin, gesamte Fachlogik und Verbindungslogik, per JVM-Tests geprüft) und `:app` (Android:
Bluetooth, Datenbank, Dienst, Cloud, Oberfläche). Dazu fünf reine Kotlin-Module für „Nach dem Training“:
`:dyn`, `:report`, `:plan`, `:export` (Portierung der Python-Auswertung, per Golden-Dateien zeichengenau gegen
das Original geprüft) und `:drive` (Google-Drive-Abgleich). Einzelheiten in
[docs/architecture.md](docs/architecture.md), aktueller Arbeitsstand in [docs/state.md](docs/state.md).
Die Stimme der Ansagen ist mit KI erzeugt ([Qwen3-TTS](https://github.com/QwenLM/Qwen3-TTS), Apache 2.0): nach einer
Beschreibung entworfen, keine Aufnahme und keine Kopie einer echten Person. Wie die Aufnahmen entstehen und wie man
sie ergänzt, steht in [tools/stimme](tools/stimme/README.md).

Das App-Symbol wird mit `tools\make_icons.py` (Python, Pillow) erzeugt. Die Schrift der Oberfläche ist
[Figtree](https://github.com/erikdkennedy/figtree) (SIL Open Font License 1.1, Lizenztext in
[licenses/Figtree-OFL.txt](licenses/Figtree-OFL.txt)).
