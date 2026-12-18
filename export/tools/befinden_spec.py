"""Befinden im Export: Vorgabe für die Python-App, solange sie noch nicht nachgezogen hat.

Die Readiness-App schreibt seit 18.12.2026 täglich sechs subjektive Felder in die Wellness
von intervals.icu (1–4, 1 = bestens). ErgCockpit gibt sie im Schnellbericht aus; die Python-App
`intervalls_abruf_final` zieht in einer eigenen Sitzung nach (vom Nutzer so festgelegt).

Bis dahin hängen beide Golden-Generatoren (`export/tools`, `report/tools`) diese Vorgabe mit
`apply(modul)` zur Laufzeit an `intervals_analysis`, damit die Goldens zeichengenau bleiben.

Übernahme in die Python-App (danach `apply` aus beiden Generatoren entfernen; die Goldens
müssen dann bitgleich herauskommen):
  1. `extract_wellness`: nach der Zeile mit "motivation" `put("injury", num(rec.get("injury"), int))`.
  2. `WELLNESS_SCALES` und `wellness_scale_text` löschen, dafür `BEFINDEN_FIELDS`,
     `befinden_text` und `_md_wellness_context` aus dieser Datei unverändert übernehmen.
  3. In `build_quick_markdown` den Block „# 4. Erholungs- & Form-Kontext“ durch
     `QUICK_BLOCK_NEU` ersetzen (bis vor „# 4. Detaillierte Einheiten-Analysen“).
  4. Tests der Python-App: `wellness_scale_text` → `befinden_text`, Tabellenkopf ohne „Stress“,
     letzte Spalte „Notiz“.
"""
import inspect
import math  # noqa: F401  (wird in befinden_text über die Modul-Globals von intervals_analysis genutzt)
import types

# ---------------------------------------------------------------------------------------------
# Vorgabe (zeichengenau so in intervals_analysis.py übernehmen)
# ---------------------------------------------------------------------------------------------

# Befinden aus der Readiness-App (intervals.icu-Wellness, 1–4, 1 = bestens), Wörter wie dort.
# sleepQuality ist der Schlafscore der Uhr und gehört nicht dazu.
BEFINDEN_FIELDS = (
    ("fatigue", "Müdigkeit", ("frisch", "normal", "müde", "erschöpft")),
    ("soreness", "Muskelkater", ("keiner", "leicht", "deutlich", "stark")),
    ("stress", "Stress", ("kaum", "normal", "hoch", "sehr hoch")),
    ("mood", "Stimmung", ("sehr gut", "gut", "mäßig", "schlecht")),
    ("motivation", "Motivation", ("sehr hoch", "hoch", "mittel", "gering")),
    ("injury", "Beschwerden", ("keine", "leicht", "deutlich", "verletzt")),
)


def befinden_text(field: str, value) -> str:
    """„2 – normal“: Wert und Wort; alles außerhalb von 1–4 nur als Rohwert."""
    words = next((w for key, _label, w in BEFINDEN_FIELDS if key == field), None)
    if (words and isinstance(value, (int, float)) and not isinstance(value, bool)
            and math.isfinite(value) and value == int(value) and 1 <= value <= 4):
        return f"{int(value)} – {words[int(value) - 1]}"
    return str(value)


def _md_wellness_context(wellness_map: dict, sorted_activities: list) -> list:
    """Tabelle „Erholungs- & Form-Kontext“ für die Tage rund um die exportierten Einheiten.

    Befinden steht nur in Spalten, die im Fenster mindestens einen Wert haben; leere Tage
    zeigen „-“. Die Skala steht einmal unter der Tabelle, nur wenn Befinden vorkommt.
    """
    sorted_wellness = _wellness_window(wellness_map, sorted_activities)  # noqa: F821
    fields = [f for f in BEFINDEN_FIELDS if any(w.get(f[0]) is not None for _d, w in sorted_wellness)]
    head = (["Datum", "Gewicht", "Schlaf", "HRV", "Ruhe-HF", "SpO2", "CTL (Fitness)", "ATL (Ermüdung)",
             "Form (TSB)"] + [label for _key, label, _words in fields] + ["Notiz"])
    md = [f"## 🛌 Erholungs- & Form-Kontext ({len(sorted_wellness)} Tage)",
          "| " + " | ".join(head) + " |",
          "|" + " :--- |" * len(head)]

    for d, w in sorted_wellness:
        sl_val = w.get('sleep_hours')
        score = w.get('sleep_score')
        if sl_val is not None:
            sl = f"{sl_val}h (Score {score})" if score is not None else f"{sl_val}h"
        else:
            sl = "-"
        spo2 = f"{w.get('spO2')}%" if w.get('spO2') is not None else "-"
        cells = [d, _fmt_day_weight(w), sl, str(w.get('hrv', '-')), str(w.get('resting_hr', '-')), spo2,  # noqa: F821
                 str(w.get('ctl_fitness', '-')), str(w.get('atl_fatigue', '-')), str(w.get('form_tsb', '-'))]
        cells += [befinden_text(key, w.get(key)) if w.get(key) is not None else "-" for key, _l, _w in fields]
        note_parts = []
        if w.get("readiness") is not None:
            note_parts.append(f"Readiness: {w.get('readiness')}")
        if w.get("comments"):
            note_parts.append(str(w.get('comments')))
        cells.append("; ".join(note_parts) if note_parts else "-")
        md.append("| " + " | ".join(cells) + " |")

    if fields:
        md.append("")
        md.append("Befinden = Selbsteinschätzung 1–4, 1 = bestens: "
                  + "; ".join(f"{label} {'/'.join(words)}" for _key, label, words in fields))
    md.append("\n---\n")
    return md


# Neuer Block 4 in build_quick_markdown (ersetzt den alten bis vor „# 4. Detaillierte …“).
QUICK_BLOCK_NEU = '''    # 4. Erholungs- & Form-Kontext (Tagesverlauf)
    #
    # Das Wellness-Fenster reicht bewusst weit zurück, damit sich Baselines rechnen
    # lassen. Als Tabelle erscheinen aber nur die Tage rund um die exportierten
    # Einheiten — 42 Tageszeilen wären hier reine Token-Last.
    if wellness_map:
        md.extend(_md_wellness_context(wellness_map, sorted_activities))

'''

# ---------------------------------------------------------------------------------------------
# Laufzeit-Patch für die Golden-Generatoren
# ---------------------------------------------------------------------------------------------

_QUICK_START = "    # 4. Erholungs- & Form-Kontext (Tagesverlauf)\n"
_QUICK_END = "    # 4. Detaillierte Einheiten-Analysen"
_MOTIVATION = '    put("motivation", num(rec.get("motivation"), int))\n'
_INJURY = '    put("injury", num(rec.get("injury"), int))\n'


def _once(text: str, needle: str, where: str) -> int:
    count = text.count(needle)
    if count != 1:
        raise RuntimeError(f"befinden_spec: {where}: Anker {needle.strip()!r} {count}× statt 1× gefunden")
    return text.index(needle)


def _redefine(module, source: str, where: str) -> None:
    exec(compile(source, f"<befinden_spec:{where}>", "exec"), module.__dict__)  # noqa: S102


def apply(module) -> None:
    """Hängt die Vorgabe an `intervals_analysis` (nur in den Golden-Generatoren)."""
    if hasattr(module, "BEFINDEN_FIELDS"):
        raise RuntimeError("befinden_spec: die Python-App hat das Befinden schon – apply() aus den "
                           "Golden-Generatoren entfernen")

    src = inspect.getsource(module.extract_wellness)
    pos = _once(src, _MOTIVATION, "extract_wellness") + len(_MOTIVATION)
    _redefine(module, src[:pos] + _INJURY + src[pos:], "extract_wellness")

    src = inspect.getsource(module.build_quick_markdown)
    start = _once(src, _QUICK_START, "build_quick_markdown")
    end = _once(src, _QUICK_END, "build_quick_markdown")
    _redefine(module, src[:start] + QUICK_BLOCK_NEU + src[end:], "build_quick_markdown")

    module.BEFINDEN_FIELDS = BEFINDEN_FIELDS
    for fn in (befinden_text, _md_wellness_context):
        setattr(module, fn.__name__, types.FunctionType(fn.__code__, module.__dict__, fn.__name__,
                                                        fn.__defaults__, fn.__closure__))
    # Die alte Skala fällt weg; ein vergessener Aufruf soll laut scheitern.
    del module.WELLNESS_SCALES
    del module.wellness_scale_text
