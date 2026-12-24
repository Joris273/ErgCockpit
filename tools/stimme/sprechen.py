"""Lässt die Sätze aus bausteine.py von der festgelegten Stimme sprechen (Qwen3-TTS, Apache 2.0, NVIDIA-Karte nötig).

  python sprechen.py <arbeitsordner> --durchgang 0 [--stapel 8] [--nur 32] [--referenz referenz.flac]

Die Stimme steckt in referenz.flac: ein mit Qwen3-TTS-VoiceDesign nach einer Beschreibung entworfener Satz, keine
Aufnahme und keine Kopie einer echten Person. Wer neue Bausteine ergänzt, benutzt dieselbe Datei, damit die Stimme
gleich bleibt. Bereits gesprochene Sätze werden übersprungen, ein Abbruch lässt sich also fortsetzen.
"""
import argparse, json, os, time

HIER = os.path.dirname(os.path.abspath(__file__))
REFERENZ_TEXT = ("Gleich geht's los: vier Minuten, zweihundertachtzig Watt. "
                 "Bleib locker in den Schultern und atme ruhig weiter. Danach hast du zwei Minuten Pause.")
MODELL = "Qwen/Qwen3-TTS-12Hz-1.7B-Base"
# etwas ruhiger als die Voreinstellung (0,9), damit Tempo und Melodie über alle Sätze gleich bleiben
TEMPERATUR = 0.7
BILDER_JE_SEKUNDE = 12.5


def main():
    p = argparse.ArgumentParser()
    p.add_argument("ordner")
    p.add_argument("--durchgang", type=int, default=0)
    p.add_argument("--stapel", type=int, default=8)
    p.add_argument("--nur", type=int, default=0, help="nur so viele Sätze (Probe)")
    p.add_argument("--ab", type=int, default=0)
    p.add_argument("--referenz", default=os.path.join(HIER, "referenz.flac"))
    a = p.parse_args()

    import numpy as np
    import soundfile as sf
    import torch
    from qwen_tts import Qwen3TTSModel
    from bausteine import bausteine, gesprochen, saetze

    alle = bausteine()
    ziel = os.path.join(a.ordner, f"d{a.durchgang}")
    os.makedirs(ziel, exist_ok=True)
    liste = os.path.join(ziel, "saetze.json")
    if os.path.exists(liste):  # Fortsetzung: die Nummern der Dateien gehören zu dieser Liste, auch wenn sich die Bausteine geändert haben
        plan = json.load(open(liste, encoding="utf-8"))
    else:
        plan = saetze(a.durchgang)
        json.dump(plan, open(liste, "w", encoding="utf-8"), ensure_ascii=False)
    offen = [i for i in range(a.ab, len(plan)) if not os.path.exists(os.path.join(ziel, f"{i:04d}.flac"))]
    if a.nur:
        offen = offen[:a.nur]
    # Der Rechner bleibt benutzbar: nie mehr als drei Viertel des Grafikspeichers, lieber ein Abbruch als Auslagern
    torch.cuda.set_per_process_memory_fraction(0.75)
    model = Qwen3TTSModel.from_pretrained(MODELL, device_map="cuda:0", dtype=torch.bfloat16, attn_implementation="sdpa")
    stimme = model.create_voice_clone_prompt(ref_audio=a.referenz, ref_text=REFERENZ_TEXT)
    beginn, audio = time.time(), 0.0
    for k in range(0, len(offen), a.stapel):
        teil = offen[k:k + a.stapel]
        texte = [gesprochen(plan[i], alle) for i in teil]
        torch.manual_seed(100_000 * a.durchgang + teil[0])
        torch.cuda.manual_seed_all(100_000 * a.durchgang + teil[0])
        # Obergrenze gegen Sätze, die nicht aufhören: gut die doppelte übliche Länge
        grenze = int(BILDER_JE_SEKUNDE * (2 + 0.13 * max(map(len, texte))))
        wavs, rate = model.generate_voice_clone(
            text=texte, language=["German"] * len(texte), voice_clone_prompt=stimme, max_new_tokens=grenze,
            temperature=TEMPERATUR, subtalker_temperature=TEMPERATUR,
        )
        for i, w in zip(teil, wavs):
            w = np.asarray(w, dtype=np.float32)
            audio += len(w) / rate
            sf.write(os.path.join(ziel, f"{i:04d}.flac"), w, rate)
        spitze = torch.cuda.max_memory_reserved() / 2**30
        torch.cuda.empty_cache()
        fertig = k + len(teil)
        dauer = time.time() - beginn
        print(f"{fertig}/{len(offen)} Sätze, {audio:.0f} s Ton in {dauer:.0f} s, noch {dauer / fertig * (len(offen) - fertig) / 60:.0f} min, Spitze {spitze:.1f} GB", flush=True)


if __name__ == "__main__":
    main()
