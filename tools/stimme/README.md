# Natürliche Stimme der Ansagen

Erzeugt `app/src/main/assets/stimme/ansagen.ogg` und `ansagen.tsv`: rund 2000 kurze Aufnahmen, aus denen die App jede
Ansage zusammensetzt („Gleich geht's los:“ · „4 Minuten,“ · „280 Watt.“). Auf dem Tablet läuft kein Sprachmodell, es
spielt nur fertige Aufnahmen ab. Diese Werkzeuge braucht es erst wieder, wenn eine neue Wendung dazukommt.

Die Stimme ist künstlich. `referenz.flac` ist ein Satz, den Qwen3-TTS-VoiceDesign nach einer Beschreibung entworfen hat
(weiblich, Anfang dreißig, warm, freundlich, ruhiges Tempo) – keine Aufnahme und keine Kopie einer echten Person.

## Ablauf

| Schritt | Befehl | Dauer (RTX, 16 GB) |
|---|---|---|
| 1. Sätze sprechen | `python sprechen.py <ordner> --durchgang 0` | etwa 45 min |
| 2. Prüfen und schneiden | `python schneiden.py <ordner> suchen --durchgang 0` | etwa 10 min |
| 3. Auswählen und packen | `python schneiden.py <ordner> packen --ziel ..\..\app\src\main\assets\stimme` | 2 min |
| 4. Fertige Ansagen prüfen | `python schneiden.py <ordner> pruefen --ziel ..\..\app\src\main\assets\stimme` | etwa 5 min |

Der Arbeitsordner gehört nicht ins Projekt (hier: `%LOCALAPPDATA%\ErgCockpit\stimme`). Weitere Durchgänge (`--durchgang 1`,
`2` …) sprechen andere Satzkombinationen; `packen` wählt dann je Baustein die unauffälligste aller Aufnahmen. Alle
Schritte überspringen, was schon da ist, ein Abbruch lässt sich fortsetzen.

- **bausteine.py** legt fest, welche Bausteine es gibt und in welchen ganzen Sätzen sie gesprochen werden. Gesprochen
  werden immer ganze Sätze, sonst klingt jede Zahl wie ein Satzende.
- **schneiden.py suchen:** Whisper large-v3 muss genau den Wortlaut verstehen. Eine buchstabengenaue Ausrichtung
  (wav2vec2) sagt, zwischen welchen Lauten die Grenze liegt, geschnitten wird in der Pause dort. Ohne echte Pause
  gilt die Aufnahme nicht.
- **schneiden.py packen:** Abweichung in Tempo, Tonhöhe, Lautstärke und Deutlichkeit entscheidet, die Lautstärke wird
  angeglichen, dann folgt Opus mit 28 kbit/s.
- **schneiden.py pruefen** setzt neue Ansagen zusammen und lässt sie von Whisper verstehen. Was mehrfach falsch ankommt,
  steht in `verdacht0.json`; `sperren` nimmt diese Aufnahmen aus dem Rennen, danach wieder `packen`.
- **schneiden.py luecken** legt einen kleinen Durchgang nur für fehlende und auffällige Bausteine an, danach Schritte 1–4
  mit dessen Nummer.

Neue Bausteine: in `bausteine.py` ergänzen, einen neuen Durchgang sprechen, Schritte 2–4. `VoiceAssetsTest` (Modul `app`)
prüft, dass jede übliche Ansage vollständig vorhanden ist.

## Umgebung

Windows, NVIDIA-Karte mit 16 GB, Python 3.12. Qwen und die Prüfwerkzeuge verlangen verschiedene Transformers-Versionen,
deshalb zwei Umgebungen (geprüft mit den Ständen in Klammern); vorher jeweils `torch` und `torchaudio` 2.8 (cu128).

- Sprechen: `pip install qwen-tts soundfile` (qwen-tts 0.1.1)
- Schneiden: `pip install faster-whisper transformers librosa soundfile av` (1.2.1, 5.27.1, 1.0.1, 0.14.0, 19.1.0)

Modelle, beim ersten Lauf von Hugging Face geladen: `Qwen/Qwen3-TTS-12Hz-1.7B-Base` (Apache 2.0),
`Systran/faster-whisper-large-v3` (MIT), `jonatasgrosman/wav2vec2-large-xlsr-53-german` (Apache 2.0).
