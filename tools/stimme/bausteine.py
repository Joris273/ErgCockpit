"""Bausteine der natürlichen Stimme und die Sätze, aus denen sie geschnitten werden.

Jede Ansage der App (core/sound/Announcements.kt) setzt sich aus Bausteinen zusammen, die an Satzzeichen enden:
„Gleich geht's los:“ · „4 Minuten,“ · „280 Watt.“. Hier steht, welche es gibt, wie sie gesprochen werden und in welchen
ganzen Sätzen sie vorkommen. Gesprochen werden immer ganze Sätze, geschnitten wird danach an den Pausen: So behält
jeder Baustein die Betonung, die er an seiner Stelle im Satz hat.
"""
import random
import re

ONES = ["null", "eins", "zwei", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun", "zehn", "elf", "zwölf",
        "dreizehn", "vierzehn", "fünfzehn", "sechzehn", "siebzehn", "achtzehn", "neunzehn"]
TENS = ["", "", "zwanzig", "dreißig", "vierzig", "fünfzig", "sechzig", "siebzig", "achtzig", "neunzig"]


def wort(n):
    """Zahl als gesprochenes Wort; „hundertfünfzig“ statt „einhundertfünfzig“, wie man es sagt."""
    if n >= 100:
        return ("" if n // 100 == 1 else ONES[n // 100]) + "hundert" + (wort(n % 100) if n % 100 else "")
    if n >= 20:
        eins = n % 10
        return ("" if eins == 0 else ("ein" if eins == 1 else ONES[eins]) + "und") + TENS[n // 10]
    return ONES[n]


def anzahl(n, eine, viele):
    """„1 Minute“ → („1 Minute“, „eine Minute“), „4 Minuten“ → („4 Minuten“, „vier Minuten“)."""
    return (f"1 {eine}", f"eine {eine}") if n == 1 else (f"{n} {viele}", f"{wort(n)} {viele}")


WATT_ENDE = range(20, 801)      # „280 Watt.“
WATT_MITTE = range(20, 501)     # „280 Watt,“ – darüber nimmt die App die Aufnahme mit Punkt
TRITTFREQUENZ = range(40, 131)
INTERVALLE_GANZ = 20            # „Gleich Intervall 3 von 5:“ bis 20 am Stück …
INTERVALLE_GETEILT = 40         # … darüber aus „Gleich Intervall 13“ und „von 24:“
SERIE = range(2, 61)            # „Gleich 8 Intervalle:“
ZAEHLEN = range(2, 61)          # „Zwei“ … „Zwanzig“, „21“ …


def dauern():
    """Dauern wie Announcements.duration() samt deren Rundung: (Text, gesprochen), ohne Satzzeichen."""
    out = [anzahl(s, "Sekunde", "Sekunden") for s in range(1, 60)]
    out += [anzahl(m, "Minute", "Minuten") for m in range(1, 60)]
    for m in range(1, 15):
        text, spoken = anzahl(m, "Minute", "Minuten")
        out += [(f"{text} {s}", f"{spoken} {wort(s)}") for s in range(5, 60, 5)]
    for h in (1, 2, 3):
        text, spoken = anzahl(h, "Stunde", "Stunden")
        out.append((text, spoken))
        out += [(f"{text} {m} Minuten", f"{spoken} {wort(m)} Minuten") for m in range(5, 60, 5)]
    return out


KOEPFE = [("Gleich geht's los:", "Gleich geht's los:"), ("Gleich Erholung:", "Gleich Erholung:"),
          ("Gleich Ausfahren:", "Gleich Ausfahren:"), ("Weiter:", "Weiter:")]

# Ansagen, die für sich stehen: (Text in der App, gesprochen)
EINZELN = [
    ("Los!", "Los!"), ("Letzte!", "Letzte!"), ("Serie geschafft!", "Serie geschafft!"), ("Halbzeit!", "Halbzeit!"),
    ("Training beendet. Stark gefahren!", "Training beendet. Stark gefahren!"),
    ("Noch zehn Sekunden – gleich geschafft!", "Noch zehn Sekunden, gleich geschafft!"),
    ("Gleich geschafft!", "Gleich geschafft!"),
    ("Herzfrequenz an der Grenze – Leistung wird reduziert.", "Herzfrequenz an der Grenze. Leistung wird reduziert."),
]
GROSS = {n: wort(n).capitalize() for n in range(61)}


def zaehlwort(n):
    return GROSS[n] if n <= 20 else str(n)


def bausteine():
    """Alle Bausteine: Text → gesprochen."""
    out = dict(KOEPFE)
    out["Gleich:"] = "Gleich:"
    out["Pause:"] = "Pause:"
    for m in range(2, INTERVALLE_GANZ + 1):
        for n in range(1, m + 1):
            out[f"Gleich Intervall {n} von {m}:"] = f"Gleich Intervall {wort(n)} von {wort(m)}:"
    for n in range(1, INTERVALLE_GETEILT + 1):
        out[f"Gleich Intervall {n}"] = f"Gleich Intervall {wort(n)},"
        if n > INTERVALLE_GANZ:
            out[f"von {n}:"] = f"von {wort(n)}:"
    for r in SERIE:
        out[f"Gleich {r} Intervalle:"] = f"Gleich {wort(r)} Intervalle:"
    for text, spoken in dauern():
        out[f"{text},"] = f"{spoken},"
    for w in WATT_ENDE:
        out[f"{w} Watt."] = f"{wort(w)} Watt."
    for w in WATT_MITTE:
        out[f"{w} Watt,"] = f"{wort(w)} Watt,"
    for c in TRITTFREQUENZ:
        out[f"Trittfrequenz {c}."] = f"Trittfrequenz {wort(c)}."
    out["steigend auf"] = "steigend auf:"
    out["fallend auf"] = "fallend auf:"
    out["freie Fahrt."] = "freie Fahrt."
    for n in ZAEHLEN:
        out[zaehlwort(n)] = f"{wort(n).capitalize()}!"
    out.update(EINZELN)
    return out


class Vorrat:
    """Gibt die Bausteine einer Sorte gemischt reihum aus, damit jeder etwa gleich oft vorkommt."""

    def __init__(self, texte, rnd):
        self.texte, self.rnd, self.rest = list(texte), rnd, []

    def nimm(self):
        if not self.rest:
            self.rest = self.texte[:]
            self.rnd.shuffle(self.rest)
        return self.rest.pop()


def saetze(durchgang):
    """Sätze eines Durchgangs: Listen von Baustein-Texten. Jeder Baustein kommt mindestens einmal vor."""
    rnd = random.Random(1000 + durchgang)
    alle = bausteine()
    dauer = Vorrat([f"{t}," for t, _ in dauern()], rnd)
    watt_ende = Vorrat([f"{w} Watt." for w in WATT_ENDE], rnd)
    serie = Vorrat([f"Gleich {r} Intervalle:" for r in SERIE], rnd)
    tritt = Vorrat([f"Trittfrequenz {c}." for c in TRITTFREQUENZ], rnd)
    ganz = [[t] for t in alle if t.startswith("Gleich Intervall ") and t.endswith(":")]
    hinten = Vorrat([t for t in alle if t.startswith("von ")], rnd)
    vorn = [t for t in alle if t.startswith("Gleich Intervall ") and not t.endswith(":")]
    kopf = Vorrat([(t,) for t, _ in KOEPFE] * 12 + [tuple(g) for g in ganz] + [(v, hinten.nimm()) for v in vorn] + [(v, hinten.nimm()) for v in vorn], rnd)

    out = []
    mitte = [f"{w} Watt," for w in WATT_MITTE]
    rnd.shuffle(mitte)
    for i, w in enumerate(mitte):
        satz = [*kopf.nimm(), dauer.nimm(), w]
        # jeder sechste Satz ist eine Rampe
        if i % 6 == 0:
            satz += ["steigend auf" if i % 12 else "fallend auf", watt_ende.nimm()]
        else:
            satz.append(tritt.nimm())
        out.append(satz)
    for _ in range((len(WATT_ENDE) - len(mitte) // 6 + 1) // 2 + 1):
        out.append([serie.nimm(), dauer.nimm(), watt_ende.nimm(), "Pause:", dauer.nimm(), watt_ende.nimm()])
    out += [["Gleich:", watt_ende.nimm()] for _ in range(8)]
    out += [[rnd.choice(KOEPFE)[0], dauer.nimm(), "freie Fahrt."] for _ in range(6)]
    einzeln = [t for t, _ in EINZELN] + [zaehlwort(n) for n in ZAEHLEN]
    out += [[t] for t in einzeln for _ in range(3)]
    fehlt = set(alle) - {t for s in out for t in s}
    assert not fehlt, f"nicht abgedeckt: {sorted(fehlt)[:10]} … ({len(fehlt)})"
    # ähnlich lange Sätze gehören in denselben Stapel, sonst rechnet das Modell für die kurzen umsonst mit
    out.sort(key=lambda s: len(gesprochen(s, alle)))
    return out


def in_worten(text):
    return re.sub(r"\d+", lambda m: wort(int(m[0])), text)


def gesprochen(satz, alle=None):
    """Der Satz, wie er gesprochen wird; eine ältere Satzliste darf Bausteine enthalten, die es nicht mehr gibt."""
    alle = alle or bausteine()
    text = " ".join(alle.get(t) or in_worten(t) for t in satz)
    return text[0].upper() + text[1:]


if __name__ == "__main__":
    b = bausteine()
    s = saetze(0)
    print(len(b), "Bausteine,", len(s), "Sätze je Durchgang")
    for satz in s[:2] + s[len(s) // 2: len(s) // 2 + 3] + s[-2:]:
        print("  ", gesprochen(satz, b))
