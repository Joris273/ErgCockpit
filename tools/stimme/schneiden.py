"""Schneidet die gesprochenen Sätze an den Pausen in Bausteine, wählt je Baustein die beste Aufnahme und packt sie.

  python schneiden.py <arbeitsordner> suchen  --durchgang 0     Sätze prüfen, Schnittstellen finden (Whisper)
  python schneiden.py <arbeitsordner> packen  --ziel <assets>   auswählen, angleichen, als Opus ablegen
  python schneiden.py <arbeitsordner> pruefen --ziel <assets>   fertige Ansagen zusammensetzen und verstehen lassen
  python schneiden.py <arbeitsordner> sperren                   falsch verstandene Aufnahmen aussortieren, dann neu packen
  python schneiden.py <arbeitsordner> luecken --durchgang 2     Satzliste für alles, was fehlt oder auffällt (für sprechen.py)

Ein Baustein gilt nur, wenn Whisper genau seinen Wortlaut verstanden hat und links wie rechts eine echte Pause liegt.
Wo die Pause zu suchen ist, sagt eine buchstabengenaue Ausrichtung (wav2vec2, CTC) – die Wortzeiten von Whisper liegen
bei Zahlen bis zu einer Sekunde daneben. Von mehreren Aufnahmen gewinnt die, die in Tempo, Tonhöhe und Lautstärke am
wenigsten von den übrigen abweicht: Beim Zusammensetzen sollen sie wie aus einem Satz klingen.
"""
import argparse, collections, glob, io, json, os, random, re, time

import numpy as np
import soundfile as sf

from bausteine import bausteine, in_worten, saetze, wort

AUSRICHTUNG = "jonatasgrosman/wav2vec2-large-xlsr-53-german"  # Apache 2.0

RATE = 24_000
RASTER = 240                    # 10 ms
PAUSE_DB = -30                  # leiser als das (unter Sprechpegel) gilt als Pause …
STILLE_DB = -46                 # … und bis hierher klingt ein Laut noch aus
MIN_PAUSE_S = 0.09
AUFFAELLIG = 2.0                # ab hier (Kosten aus bewerten) lohnt es, einen Baustein nachzusprechen
ZIEL_LUFS = -16.5               # Lautheit der fertigen Aufnahmen, gut 1 dB über der Google-Stimme (gemessen -18,1)
SPITZE = 10 ** (-1.5 / 20)      # Obergrenze der Spitzen, mit Luft für die Kodierung
BITRATE = 28_000
# Bausteine ohne Satzzeichen gehen ohne Pause der App weiter; der kurze Atem steckt dann in der Aufnahme selbst
NACHKLANG_MS = {"steigend auf": 90, "fallend auf": 90}
NACHKLANG_INTERVALL_MS = 30

ZAHLEN = {wort(n): str(n) for n in range(1000)}
ZAHLEN.update({"ein" + wort(n): str(n) for n in range(100, 200)})
ZAHLEN.update({"eine": "1", "ein": "1", "einer": "1"})
ERSATZ = {"w": "watt", "sek": "sekunden", "min": "minuten", "sec": "sekunden"}


def norm(text):
    """Vergleichsform: klein, Zahlen als Ziffern, ohne Leer- und Satzzeichen."""
    out = []
    for w in re.findall(r"[a-zäöüß]+|\d+", text.lower().replace("’", "").replace("'", "")):
        w = ZAHLEN.get(w, ERSATZ.get(w, w))
        out.append(w)
    return "".join(out)


def sorte(text):
    """Bausteine gleicher Stelle im Satz werden miteinander verglichen."""
    if text.endswith(" Watt."): return "Watt Ende"
    if text.endswith(" Watt,"): return "Watt Mitte"
    if text.startswith("Trittfrequenz"): return "Trittfrequenz"
    if text.endswith(","): return "Dauer"
    if text.endswith(":"): return "Kopf"
    if text.startswith("Gleich Intervall") or text.startswith("von "): return "Kopf"
    return "einzeln"


def pegel(y):
    n = len(y) // RASTER
    rms = np.sqrt(np.mean(y[: n * RASTER].reshape(n, RASTER) ** 2, axis=1) + 1e-12)
    return 20 * np.log10(rms)


def sprechpegel(db):
    return float(np.percentile(db, 95))


def pausen(db):
    """Stille Abschnitte (Anfang, Ende) in Rasterschritten, mit dem äußersten Rand."""
    leise = db < sprechpegel(db) + PAUSE_DB
    out, start = [], None
    for i, q in enumerate(list(leise) + [False]):
        if q and start is None: start = i
        if not q and start is not None:
            out.append((start, i))
            start = None
    return out


def raender(db, a, b, vorher):
    """Rand eines Lauts in der Pause [a, b): so weit, bis er wirklich ausgeklungen ist, höchstens bis zur Mitte."""
    grenze = sprechpegel(db) + STILLE_DB
    mitte = (a + b) // 2
    if vorher:  # Ende des Lauts vor der Pause
        i = a
        while i < mitte and db[i] > grenze: i += 1
        return i
    i = b
    while i > mitte and db[i - 1] > grenze: i -= 1
    return i


def whisper(klein):
    import torch
    os.environ["PATH"] = os.path.join(os.path.dirname(torch.__file__), "lib") + os.pathsep + os.environ["PATH"]
    from faster_whisper import WhisperModel
    return WhisperModel("large-v3", device="cuda", compute_type="int8_float16" if klein else "float16")


def auf16k(y):
    import librosa
    return librosa.resample(y, orig_sr=RATE, target_sr=16_000)


class Ausrichter:
    """Zeit jedes Buchstabens in der Aufnahme (20-ms-Raster) und wie deutlich er zu hören ist."""

    def __init__(self):
        import torch
        from huggingface_hub import snapshot_download
        from transformers import Wav2Vec2ForCTC
        ordner = snapshot_download(AUSRICHTUNG, allow_patterns=["config.json", "vocab.json", "pytorch_model.bin"])
        self.zeichen = json.load(open(os.path.join(ordner, "vocab.json"), encoding="utf-8"))
        self.model = Wav2Vec2ForCTC.from_pretrained(ordner, dtype=torch.float16).to("cuda").eval()
        self.leer = self.model.config.pad_token_id

    def __call__(self, y16, texte):
        """je Text (gesprochene Form): Liste (Beginn, Ende, Deutlichkeit) seiner Buchstaben, Zeiten in Sekunden"""
        import torch
        from torchaudio.functional import forced_align, merge_tokens
        folge, gehoert_zu = [], []
        for i, text in enumerate(texte):
            for w in text.lower().split():
                if folge: folge.append(self.zeichen["|"]); gehoert_zu.append(-1)
                for z in w:
                    if z in self.zeichen and z.isalpha(): folge.append(self.zeichen[z]); gehoert_zu.append(i)
        x = torch.tensor((y16 - y16.mean()) / (y16.std() + 1e-7))[None].to("cuda", torch.float16)
        with torch.inference_mode():
            logp = self.model(x).logits.float().log_softmax(-1)
        pfad, guete = forced_align(logp, torch.tensor([folge], device="cuda"), blank=self.leer)
        out = [[] for _ in texte]
        for i, s in zip(gehoert_zu, merge_tokens(pfad[0], guete[0].exp(), blank=self.leer)):
            if i >= 0: out[i].append((s.start * 0.02, s.end * 0.02, float(s.score)))
        return out


def verstanden(satz, text):
    """Bausteine des Satzes, deren Wortlaut im Verstandenen vorkommt: in dieser Reihenfolge und an Wortgrenzen."""
    text = re.sub(r"\b([1-9]) und ([2-9])0\b", r"\2\1", text.replace("geht es", "geht's"))  # „5 und 30“ = 35
    teile = [norm(w) for w in text.split()]
    grenzen = set(np.cumsum([0] + [len(t) for t in teile]).tolist())
    hyp, ab, out = "".join(teile), 0, set()
    for i, t in enumerate(satz):
        soll = norm(t)
        pos = hyp.find(soll, ab)
        while pos >= 0 and not (pos in grenzen and pos + len(soll) in grenzen): pos = hyp.find(soll, pos + 1)
        if pos >= 0:
            out.add(i)
            ab = pos + len(soll)
    return out


def ohne_pause(text):
    """Nach „Gleich Intervall 23“ geht es im selben Atemzug weiter („von 30:“)."""
    return text.startswith("Gleich Intervall") and not text.endswith(":")


def suchen(a):
    import librosa
    from scipy.signal import butter, sosfiltfilt
    ordner = os.path.join(a.ordner, f"d{a.durchgang}")
    plan = json.load(open(os.path.join(ordner, "saetze.json"), encoding="utf-8"))
    alle = bausteine()
    ziel = os.path.join(ordner, "funde.json")
    alt = json.load(open(ziel, encoding="utf-8")) if os.path.exists(ziel) else {}
    asr, ausrichten = whisper(a.klein), Ausrichter()
    tiefpass = butter(4, [80, 450], "bandpass", fs=RATE, output="sos")
    t0, neu, ganz = time.time(), 0, 0
    for i, satz in enumerate(plan):
        datei = os.path.join(ordner, f"{i:04d}.flac")
        if str(i) in alt or not os.path.exists(datei): continue
        y, rate = sf.read(datei, dtype="float32")
        assert rate == RATE, rate
        db, y16 = pegel(y), auf16k(y)
        segs, _ = asr.transcribe(y16, language="de", beam_size=5, condition_on_previous_text=False)
        text = " ".join(s.text.strip() for s in segs)
        gut = verstanden(satz, text)
        laute = ausrichten(y16, [alle.get(t) or in_worten(t) for t in satz])
        stille = pausen(db)
        spitze = sprechpegel(db)

        def naht(k):
            """Grenze zwischen Baustein k und k + 1 als Pause (Anfang, Ende) im 10-ms-Raster"""
            von, bis = laute[k][-1][0], laute[k + 1][0][1] + 0.06
            passend = [(p, q) for p, q in stille if q * 0.01 > von and p * 0.01 < bis and (q - p) * 0.01 >= MIN_PAUSE_S]
            if passend: return max(passend, key=lambda r: min(r[1] * 0.01, bis) - max(r[0] * 0.01, von))
            if not ohne_pause(satz[k]): return None
            # „… dreizehn von“: vom stimmhaften „o“ zurück bis zum stimmlosen „f“, dann der leiseste Punkt davor
            tief = pegel(sosfiltfilt(tiefpass, y).astype(np.float32))
            q = int(laute[k + 1][1][0] * 100) + 2
            while q > 20 and tief[q - 1] > spitze - 22: q -= 1
            schnitt = q - 16 + int(np.argmin(db[q - 16:q - 4]))
            return schnitt, schnitt

        naehte = [naht(k) for k in range(len(satz) - 1)]
        f0 = librosa.yin(y, fmin=110, fmax=420, sr=RATE, frame_length=1200, hop_length=RASTER)
        laut = db > spitze - 18
        funde = []
        for k, t in enumerate(satz):
            if k not in gut: continue
            if k == 0:
                rand = next((q for p, q in stille if p == 0), 0)
                start = raender(db, 0, rand, False) if rand else 0
            elif naehte[k - 1]: start = raender(db, *naehte[k - 1], False)
            else: continue
            if k == len(satz) - 1:
                rand = next((p for p, q in stille if q >= len(db)), len(db))
                ende = rand
                while ende < len(db) and db[ende] > spitze + STILLE_DB: ende += 1
            elif naehte[k]: ende = raender(db, *naehte[k], True)
            else: continue
            if ende - start < 12: continue
            stimmhaft = f0[start:ende][laut[start:ende]]
            funde.append(dict(
                text=t, start=int(start), ende=int(ende), klar=round(float(np.mean([s for *_, s in laute[k]])), 3),
                f0=round(float(np.median(stimmhaft)), 1) if len(stimmhaft) else 0.0,
                db=round(float(10 * np.log10(np.mean(10 ** (db[start:ende][laut[start:ende]] / 10)))) if laut[start:ende].any() else -99.0, 1),
                satz_db=round(spitze, 1),
            ))
        ganz += len(funde) == len(satz)
        alt[str(i)] = dict(verstanden=text, funde=funde)
        neu += 1
        if neu % 100 == 0:
            json.dump(alt, open(ziel, "w", encoding="utf-8"), ensure_ascii=False)
            print(f"{neu} Sätze in {time.time() - t0:.0f} s, vollständig {ganz}", flush=True)
    json.dump(alt, open(ziel, "w", encoding="utf-8"), ensure_ascii=False)
    print(f"Durchgang {a.durchgang}: {neu} Sätze neu geprüft in {time.time() - t0:.0f} s, davon {ganz} vollständig geschnitten; {sum(len(v['funde']) for v in alt.values())} Funde")


def buchstaben(text, alle):
    return sum(c.isalpha() for c in alle[text])


def zoegern(db, k):
    """längste Stille mitten in der Aufnahme (ms)"""
    laengste = lauf = 0
    for leise in db[k["start"]:k["ende"]] < k["satz_db"] + PAUSE_DB:
        lauf = lauf + 1 if leise else 0
        laengste = max(laengste, lauf)
    return 10 * laengste


def kandidaten(ordner, alle, gesperrt):
    """alle brauchbaren Aufnahmen je Baustein"""
    out = collections.defaultdict(list)
    for datei in sorted(glob.glob(os.path.join(ordner, "d*", "funde.json"))):
        d = os.path.dirname(datei)
        for i, eintrag in json.load(open(datei, encoding="utf-8")).items():
            ton, db = os.path.join(d, f"{int(i):04d}.flac"), None
            for f in eintrag["funde"]:
                key = f"{os.path.basename(d)}/{i}/{f['start']}"
                if f["text"] not in alle or key in gesperrt.get(f["text"], []) or f["f0"] <= 0: continue
                if db is None: db = pegel(sf.read(ton, dtype="float32")[0])
                out[f["text"]].append(dict(f, datei=ton, key=key, ms=10 * (f["ende"] - f["start"]), innen=zoegern(db, f)))
    return out


def bewerten(kand, alle):
    """Abstand jeder Aufnahme vom Üblichen ihrer Sorte: Dauer gegen Textlänge, Tonhöhe, Lautstärke, Deutlichkeit, Zögern."""
    je = collections.defaultdict(list)
    for text, liste in kand.items(): je[sorte(text)] += [(text, k) for k in liste]
    for name, liste in je.items():
        x = np.array([buchstaben(t, alle) for t, _ in liste], float)
        ms = np.array([k["ms"] for _, k in liste], float)
        f0 = np.array([k["f0"] for _, k in liste])
        db = np.array([k["db"] - k["satz_db"] for _, k in liste])
        gut = np.ones(len(x), bool)
        for _ in range(4):  # robuste Gerade: Ausreißer fallen heraus
            A = np.vstack([np.ones(gut.sum()), x[gut]]).T
            c, *_ = np.linalg.lstsq(A, ms[gut], rcond=None)
            rest = ms - (c[0] + c[1] * x)
            gut = np.abs(rest) < 2.5 * np.std(rest[gut]) + 1e-6
        erwartet = np.maximum(c[0] + c[1] * x, 120)
        ton = 12 * np.log2(f0 / np.median(f0))
        laut = db - np.median(db)
        for (t, k), e, r, h, l in zip(liste, erwartet, rest, ton, laut):
            k["tempo"], k["ton"], k["laut"] = r / e, h, l
            k["kosten"] = 6 * abs(r / e) + 0.35 * abs(h) + 0.25 * abs(l) + 3 * (1 - k["klar"]) + max(0, k["innen"] - 130) / 80
        print(f"  {name:14s} {len(liste):5d} Aufnahmen, {c[0]:4.0f} ms + {c[1]:4.1f} ms je Buchstabe (±{np.std(rest[gut]):3.0f} ms), Ton {np.median(f0):3.0f} Hz ±{np.std(ton):.1f} HT, Pegel ±{np.std(laut):.1f} dB")


def ausschnitt(k):
    """Der Laut selbst mit kurzem Rand, weich ein- und ausgeblendet."""
    y, _ = sf.read(k["datei"], dtype="float32")
    von = max(0, k["start"] * RASTER - 10 * 24)
    bis = min(len(y), k["ende"] * RASTER + 20 * 24)
    y = y[von:bis].copy()
    ein, aus = 5 * 24, 15 * 24
    y[:ein] *= np.linspace(0, 1, ein)
    y[-aus:] *= np.linspace(1, 0, aus)
    return y


def lautheit(y):
    """K-bewertete Lautheit (ITU-R BS.1770) der gesprochenen Teile in LUFS."""
    import librosa
    from scipy.signal import lfilter
    y = librosa.resample(y, orig_sr=RATE, target_sr=48_000)
    y = lfilter([1.53512485958697, -2.69169618940638, 1.19839281085285], [1, -1.69065929318241, 0.73248077421585], y)
    y = lfilter([1.0, -2.0, 1.0], [1, -1.99004745483398, 0.99007225036621], y)
    n = 2400
    y = np.pad(y, (0, -len(y) % n))
    q = np.mean(y.reshape(-1, n) ** 2, axis=1)
    return float(-0.691 + 10 * np.log10(q[q > q.max() * 0.01].mean() + 1e-12))


def huellkurve(x, ms):
    """gleitendes Mittel über [ms] Millisekunden, zentriert"""
    n = int(ms * 24) | 1
    fenster = np.hanning(n + 2)[1:-1]
    return np.convolve(x, fenster / fenster.sum(), "same")


def aussteuern(y, ziel):
    """Sanft verdichten (Verhältnis 1,6), auf [ziel] LUFS bringen, Spitzen abfangen: besteht neben Musik und Ventilator."""
    pegel_db = 10 * np.log10(huellkurve(y ** 2, 40) + 1e-9)
    bezug = np.percentile(pegel_db, 80)
    y = y * 10 ** (-np.maximum(pegel_db - (bezug - 8), 0) * (1 - 1 / 1.6) / 20)
    for _ in range(3):  # das Abfangen der Spitzen kostet etwas Lautheit
        y = y * 10 ** ((ziel - lautheit(y.astype(np.float32))) / 20)
        n = 24 * 4 | 1
        spitze = np.lib.stride_tricks.sliding_window_view(np.pad(np.abs(y), n // 2), n).max(axis=1)
        y = y * huellkurve(np.minimum(1, SPITZE / np.maximum(spitze, 1e-9)), 4)
    return np.clip(y, -SPITZE, SPITZE).astype(np.float32)


def mit_nachklang(y, text):
    nach = NACHKLANG_MS.get(text, NACHKLANG_INTERVALL_MS if ohne_pause(text) else 0)
    n = len(y) + nach * 24
    return np.pad(y, (0, n - len(y) + -n % 24))  # ganze Millisekunden


def opus(y):
    import av
    puffer = io.BytesIO()
    with av.open(puffer, "w", format="ogg") as c:
        s = c.add_stream("libopus", rate=RATE, layout="mono", options={"application": "audio", "vbr": "on", "frame_duration": "20"})
        s.bit_rate = BITRATE
        pcm = np.clip(np.round(y * 32767), -32768, 32767).astype(np.int16)[None, :]
        frame = av.AudioFrame.from_ndarray(pcm, format="s16", layout="mono")
        frame.sample_rate = RATE
        for p in s.encode(frame): c.mux(p)
        for p in s.encode(None): c.mux(p)
    return puffer.getvalue()


def packen(a):
    alle = bausteine()
    sperrliste = os.path.join(a.ordner, "gesperrt.json")
    gesperrt = json.load(open(sperrliste, encoding="utf-8")) if os.path.exists(sperrliste) else {}
    kand = kandidaten(a.ordner, alle, gesperrt)
    bewerten(kand, alle)
    fehlt = [t for t in alle if t not in kand]
    print(f"{len(alle) - len(fehlt)} von {len(alle)} Bausteinen vorhanden, im Mittel {np.mean([len(v) for v in kand.values()]):.1f} Aufnahmen")
    if fehlt: print("  fehlen:", ", ".join(fehlt[:40]), "…" if len(fehlt) > 40 else "")
    wahl = {t: min(kand[t], key=lambda k: k["kosten"]) for t in alle if t in kand}
    schlecht = sorted(wahl, key=lambda t: -wahl[t]["kosten"])[:12]
    print("  auffälligste gewählte:", "; ".join(f"{t} {wahl[t]['kosten']:.1f} (Tempo {wahl[t]['tempo']:+.0%}, Ton {wahl[t]['ton']:+.1f}, Pegel {wahl[t]['laut']:+.1f}, Stille {wahl[t]['innen']} ms)" for t in schlecht))
    os.makedirs(a.ziel, exist_ok=True)
    roh = {t: ausschnitt(k) for t, k in wahl.items()}
    laut = {t: lautheit(y) for t, y in roh.items()}
    je = collections.defaultdict(list)
    for t, l in laut.items(): je[sorte(t)].append(l)
    # Ein Satz wird nach hinten leiser: Davon bleibt die Hälfte stehen, sonst ist jede Aufnahme gleich laut
    mitte = np.median(list(laut.values()))
    ziele = {s: ZIEL_LUFS + float(np.clip(0.5 * (np.median(l) - mitte), -1, 1)) for s, l in je.items()}
    print("  Lautheit vorher:", ", ".join(f"{s} {np.median(l):.1f} ± {np.std(l):.1f}" for s, l in je.items()), "LUFS")
    zeilen, ton, ms, hart = [], bytearray(), 0, []
    for text in alle:
        if text not in wahl: continue
        y = mit_nachklang(aussteuern(roh[text], ziele[sorte(text)]), text)
        kante = [np.sqrt(np.mean(y[q] ** 2)) for q in (slice(0, 240), slice(-240, None))]
        if max(kante) > 10 ** (-38 / 20): hart.append(text)
        b = opus(y)
        zeilen.append(f"{text}\t{len(ton)}\t{len(b)}\t{len(y) // 24}")
        ton += b
        ms += len(y) // 24
    open(os.path.join(a.ziel, "ansagen.ogg"), "wb").write(ton)
    kopf = "# Natürliche Stimme, erzeugt mit tools/stimme (Qwen3-TTS, künstliche Stimme): Text, Anfang, Länge (Bytes), Dauer (ms)\n"
    open(os.path.join(a.ziel, "ansagen.tsv"), "w", encoding="utf-8", newline="\n").write(kopf + "\n".join(zeilen) + "\n")
    json.dump({t: wahl[t]["key"] for t in wahl}, open(os.path.join(a.ordner, "wahl.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=0)
    print(f"{len(zeilen)} Aufnahmen, {ms / 1000:.0f} s, {len(ton) / 2**20:.1f} MB; {len(hart)} beginnen oder enden nicht in Stille: {', '.join(hart[:30])}")


# Pausen nach dem Satzzeichen (ms) wie in core/sound/VoiceBank.kt
PAUSEN = {".": 420, "!": 420, ":": 260, ",": 190}


def lesen(ziel):
    import av
    ton = open(os.path.join(ziel, "ansagen.ogg"), "rb").read()
    out = {}
    for z in open(os.path.join(ziel, "ansagen.tsv"), encoding="utf-8"):
        if z.startswith("#") or not z.strip(): continue
        text, an, l, ms = z.rstrip("\n").split("\t")
        out[text] = (int(an), int(l), int(ms))

    def pcm(text):
        an, l, ms = out[text]
        with av.open(io.BytesIO(ton[an:an + l])) as c:
            r = av.AudioResampler(format="flt", layout="mono", rate=RATE)
            y = np.concatenate([g.to_ndarray()[0] for f in c.decode(audio=0) for g in r.resample(f)])
        return np.pad(y, (0, max(0, ms * 24 - len(y))))[: ms * 24]
    return out, pcm


def ansage(satz, pcm):
    y = []
    for i, t in enumerate(satz):
        y.append(pcm(t))
        if i < len(satz) - 1: y.append(np.zeros(PAUSEN.get(t[-1], 0) * 24, np.float32))
    return np.concatenate(y)


def pruefen(a):
    """Neue, zufällige Ansagen aus den fertigen Aufnahmen: jeder Baustein kommt mindestens einmal vor."""
    verzeichnis, pcm = lesen(a.ziel)
    plan = [s for s in saetze(77 + a.runde) if all(t in verzeichnis for t in s)]
    if a.nur: plan = plan[:: max(1, len(plan) // a.nur)]
    asr = whisper(a.klein)
    t0, treffer, daneben = time.time(), 0, collections.Counter()
    gut = collections.Counter()
    beispiele = []
    for satz in plan:
        y = np.concatenate([np.zeros(RATE // 3, np.float32), ansage(satz, pcm), np.zeros(RATE // 3, np.float32)])
        segs, _ = asr.transcribe(auf16k(y), language="de", beam_size=5, condition_on_previous_text=False)
        gehoert = " ".join(s.text.strip() for s in segs)
        richtig = verstanden(satz, gehoert)
        falsch = [t for i, t in enumerate(satz) if i not in richtig]
        gut.update(t for i, t in enumerate(satz) if i in richtig)
        treffer += not falsch
        for t in falsch: daneben[t] += 1
        if falsch: beispiele.append(f"{' '.join(satz)}  →  {gehoert}")
    verdacht = {t: n for t, n in daneben.items() if gut[t] == 0 or n > gut[t]}
    print(f"{treffer} von {len(plan)} Ansagen vollständig verstanden ({time.time() - t0:.0f} s); verdächtig: {len(verdacht)} Bausteine")
    for b in beispiele[: a.zeigen]: print("   ", b)
    json.dump(verdacht, open(os.path.join(a.ordner, f"verdacht{a.runde}.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=0)
    print("verdächtig:", ", ".join(verdacht))


def sperren(a):
    """Nimmt die Aufnahmen aus dem Rennen, die pruefen beanstandet hat – sofern es eine andere gibt."""
    lesen_json = lambda name: json.load(open(os.path.join(a.ordner, name), encoding="utf-8"))
    wahl = lesen_json("wahl.json")
    liste = lesen_json("gesperrt.json") if os.path.exists(os.path.join(a.ordner, "gesperrt.json")) else {}
    kand = kandidaten(a.ordner, bausteine(), liste)
    neu, allein = 0, []
    for text in lesen_json(f"verdacht{a.runde}.json"):
        if len(kand[text]) < 2:
            allein.append(text)
            continue
        liste.setdefault(text, []).append(wahl[text])
        neu += 1
    json.dump(liste, open(os.path.join(a.ordner, "gesperrt.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=0)
    print(f"{neu} Aufnahmen gesperrt; ohne Ersatz: {', '.join(allein) or 'keine'}")


def luecken(a):
    """Legt für einen neuen Durchgang nur Sätze mit fehlenden und auffälligen Bausteinen an, jeden fünfmal."""
    alle = bausteine()
    sperrliste = os.path.join(a.ordner, "gesperrt.json")
    kand = kandidaten(a.ordner, alle, json.load(open(sperrliste, encoding="utf-8")) if os.path.exists(sperrliste) else {})
    bewerten(kand, alle)
    ziele = [t for t in alle if t not in kand or min(k["kosten"] for k in kand[t]) > AUFFAELLIG]
    r = random.Random(a.durchgang)
    gute = collections.defaultdict(list)
    for t in alle:
        if t not in ziele and not ohne_pause(t) and not t.startswith("von "): gute[sorte(t)].append(t)
    koepfe = [t for t in gute["Kopf"] if "Intervall " in t or "geht's" in t]
    satz = {
        "Watt Ende": lambda t: [r.choice(koepfe), r.choice(gute["Dauer"]), t],
        "Watt Mitte": lambda t: [r.choice(koepfe), r.choice(gute["Dauer"]), t, r.choice(gute["Trittfrequenz"])],
        "Trittfrequenz": lambda t: [r.choice(koepfe), r.choice(gute["Dauer"]), r.choice(gute["Watt Mitte"]), t],
        "Dauer": lambda t: [r.choice(koepfe), t, r.choice(gute["Watt Ende"])],
        "Kopf": lambda t: [t, r.choice(gute["Dauer"]), r.choice(gute["Watt Ende"])],
        "einzeln": lambda t: [t],
    }

    def rahmen(t):
        if ohne_pause(t): return [t, "von 24:", r.choice(gute["Dauer"]), r.choice(gute["Watt Ende"])]
        if t.startswith("von "): return ["Gleich Intervall 5", *satz["Kopf"](t)]
        if t == "Pause:": return [*satz["Kopf"]("Gleich 8 Intervalle:"), *satz["Kopf"](t)]
        if t in NACHKLANG_MS: return [*satz["Watt Mitte"](r.choice(gute["Watt Mitte"]))[:3], t, r.choice(gute["Watt Ende"])]
        return satz[sorte(t)](t)

    plan = sorted((rahmen(t) for t in ziele for _ in range(5)), key=lambda s: len(" ".join(s)))
    ordner = os.path.join(a.ordner, f"d{a.durchgang}")
    os.makedirs(ordner, exist_ok=True)
    json.dump(plan, open(os.path.join(ordner, "saetze.json"), "x", encoding="utf-8"), ensure_ascii=False)
    print(f"{len(ziele)} Bausteine, {len(plan)} Sätze: {', '.join(ziele)}")


def main():
    p = argparse.ArgumentParser()
    p.add_argument("ordner")
    p.add_argument("was", choices=["suchen", "packen", "pruefen", "sperren", "luecken"])
    p.add_argument("--durchgang", type=int, default=0)
    p.add_argument("--ziel")
    p.add_argument("--runde", type=int, default=0)
    p.add_argument("--zeigen", type=int, default=25)
    p.add_argument("--nur", type=int, default=0, help="Stichprobe: etwa so viele Ansagen")
    p.add_argument("--klein", action="store_true", help="Whisper sparsam laden (wenn die Karte nebenbei spricht)")
    a = p.parse_args()
    {"suchen": suchen, "packen": packen, "pruefen": pruefen, "sperren": sperren, "luecken": luecken}[a.was](a)


if __name__ == "__main__":
    main()
