"""Erzeugt die Golden-Daten für die Kotlin-Tests des Moduls `export`.

Aufruf (PowerShell, im Ordner C:\\Python\\ErgCockpit):

    $env:PYTHONDONTWRITEBYTECODE = "1"
    python -B export\\tools\\make_golden.py C:\\Python\\intervalls_abruf_final

Das Skript liest nur aus dem Python-Original und schreibt ausschließlich nach
export\\src\\test\\resources\\golden. Es ruft die Python-Funktionen so auf, wie der
Knopf „Nach dem Training" sie aufruft (android_app\\ui\\quick_view.py, Methode
`_run_quicksync_task` und `_training_plan_files`; Dateiliste aus `export_helpers`).
Das Original wird dabei nicht verändert und es entsteht dort keine Datei.

HTTP: eine gefälschte Session mit festen Antworten (Fixtures aus `fixtures.json`,
die das Skript selbst erzeugt). Zeit: fest auf 2026-12-15 10:30. Wartezeiten
(time.sleep) werden protokolliert statt ausgeführt.

Ausgabe je Lauf (Ordner golden\\<lauf>\\): expected.json (Anfragen, Wartezeiten,
Statusmeldungen, Ergebnis-Zähler, Einheiten, Zusammenfassung), cache.json und die
Markdown-/JSON-Dateien in Upload-Reihenfolge.
"""
import copy
import datetime as _dt
import json
import math
import os
import sys
import time

if len(sys.argv) != 2:
    sys.exit("Aufruf: python -B make_golden.py <Pfad zu intervalls_abruf_final>")

SRC = os.path.normpath(sys.argv[1])
HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.normpath(os.path.join(HERE, "..", "src", "test", "resources", "golden"))
os.environ.pop("INTERVALSAI_DEBUG", None)
sys.path.insert(0, SRC)

import requests  # noqa: E402

import export_support  # noqa: E402
import intervals_analysis as analysis  # noqa: E402
import intervals_api  # noqa: E402
import training_plan  # noqa: E402

# Befinden im Export: Vorgabe, bis die Python-App nachgezogen hat (siehe befinden_spec.py).
sys.path.insert(0, HERE)
import befinden_spec  # noqa: E402

befinden_spec.apply(analysis)

# ---------------------------------------------------------------- feste Zeit

class FrozenDate(_dt.date):
    @classmethod
    def today(cls):
        return cls(2026, 12, 15)


class FrozenDateTime(_dt.datetime):
    @classmethod
    def now(cls, tz=None):
        return cls(2026, 12, 15, 10, 30, 0)


_dt.date = FrozenDate
_dt.datetime = FrozenDateTime
for _mod in (export_support, intervals_api, training_plan, analysis):
    if hasattr(_mod, "date"):
        _mod.date = FrozenDate
    if hasattr(_mod, "datetime"):
        _mod.datetime = FrozenDateTime

# ---------------------------------------------------------------- Wartezeiten

WAITS_MS = []


def _record_sleep(seconds):
    WAITS_MS.append(int(round(seconds * 1000)))


time.sleep = _record_sleep

# ---------------------------------------------------------------- Fixture-Daten

API_KEY = "GOLDEN-KEY-0123456789"  # synthetisch; darf in keiner Ausgabe der App stehen
ATHLETE_ID = "i4242"
API_BASE = intervals_api.API_BASE


def _streams(n, seed, running=False):
    """Deterministische Sekundenreihen (Leistung, Puls, Trittfrequenz, Zeit, Tempo)."""
    watts, hr, cad, speed = [], [], [], []
    for t in range(n):
        s = seed * 0.37
        w = 210 + 140 * math.sin(t / 45.0 + s) + 30 * math.sin(t / 7.0)
        watts.append(max(0, int(w)))
        hr.append(int(115 + 35 * math.sin(t / 120.0 + s) + (t + seed) % 3))
        cad.append(int(88 + 6 * math.sin(t / 30.0)))
        speed.append(round(3.2 + 0.9 * math.sin(t / 70.0 + s), 3))
    out = [{"type": "time", "data": list(range(n))}, {"type": "heartrate", "data": hr}]
    if running:
        out.append({"type": "velocity_smooth", "data": speed})
    else:
        out += [{"type": "watts", "data": watts}, {"type": "cadence", "data": cad}]
    return out


def _hrv_streams(n, seed):
    """Wie `_streams`, dazu DFA α1 (fällt mit dem Puls, schneidet 0,75 bei etwa 143 bpm) und
    Atemfrequenz alle 10 s, so wie ErgCockpit sie in die FIT-Datei schreibt."""
    out = _streams(n, seed)
    hr = out[1]["data"]
    alpha = [None if t % 11 == 0 else round(1.45 - 0.012 * (h - 85), 3) for t, h in enumerate(hr)]
    resp = [round(14 + 0.2 * (h - 80), 1) if t % 10 == 0 else None for t, h in enumerate(hr)]
    return out + [{"type": "dfa_a1", "data": alpha}, {"type": "respiration", "data": resp}]


HRV_STREAM_TYPES = ["time", "watts", "cadence", "heartrate", "dfa_a1", "respiration"]


def _curve(scale):
    secs = [5, 15, 30, 60, 120, 180, 300, 600, 1200, 1800, 3600]
    watts = [int(scale * (1.0 - 0.05 * i)) for i in range(len(secs))]
    return {"secs": secs, "watts": watts}


ATHLETE = {
    "id": ATHLETE_ID,
    "name": "Beispielathlet",
    "icu_weight": 72.5,
    "icu_resting_hr": 48,
    "icu_date_of_birth": "1985-06-15",
    "sportSettings": [
        {"types": ["Ride", "VirtualRide"], "ftp": 260, "indoor_ftp": 245, "w_prime": 20000,
         "p_max": 900, "lthr": 165, "max_hr": 185, "power_zones": [55, 75, 90, 105, 120, 150, 999],
         "sweet_spot_min": 84, "sweet_spot_max": 97},
        {"types": ["Run"], "threshold_pace": 3.6, "lthr": 168, "max_hr": 188},
    ],
}

WELLNESS = []
for _i in range(-130, 1):
    _day = (_dt.date(2026, 12, 15) + _dt.timedelta(days=_i)).isoformat()
    WELLNESS.append({
        "id": _day,
        "sleepSecs": 25200 + ((_i * 37) % 3600),
        "sleepScore": 70 + (_i % 20),
        "restingHR": 47 + (_i % 4),
        "hrv": round(60 + 8 * math.sin(_i / 5.0), 1),
        "steps": 6000 + (_i * 211) % 5000,
        "weight": round(72.5 + 0.1 * math.sin(_i / 9.0), 1) if _i % 3 == 0 else None,
        "vo2max": 54.0 if _i % 30 == 0 else None,
    })
# Befinden (synthetisch, Readiness-App 1–4) nur an zwei Tagen und ohne `injury` → keine Spalte Beschwerden.
WELLNESS[-2].update({"fatigue": 2, "soreness": 3, "stress": 1, "mood": 2, "motivation": 3})
WELLNESS[-3].update({"fatigue": 1, "mood": 1})

# (id, name, type, start, moving_time, distance, training_load)
ACTIVITY_ROWS = [
    ("r1001", "Intervalle Schwelle", "Ride", "2026-12-14T07:05:00", 3900, 42000.0, 95),
    ("r1002", "Lauf locker", "Run", "2026-12-13T18:00:00", 2700, 8200.0, 45),
    ("r1003", "Rolle Grundlage", "VirtualRide", "2026-12-12T19:30:00", 3600, 0.0, 60),
    ("r1004", "Ausfahrt Huegel", "Ride", "2026-12-11T08:00:00", 5400, 98000.0, 130),
    ("r1005", "Trail", "TrailRun", "2026-12-10T10:00:00", 3000, 9500.0, 70),
    ("r1006", "Tempoblock", "Ride", "2026-12-09T09:00:00", 3300, 55000.0, 110),
    ("r1007", "Ausfahrt flach", "Ride", "2026-12-08T09:30:00", 7200, 150000.0, 150),
    ("r1008", "Rolle Intervalle", "Ride", "2026-12-14T07:03:00", 2400, 0.0, 80),
    ("o2001", "Grundlage", "Ride", "2026-11-20T08:00:00", 4000, 85000.0, 120),
    ("o2002", "Lauf Intervalle", "Run", "2026-11-02T17:00:00", 3200, 11000.0, 90),
    ("x3001", "Notiz", "Workout", "2026-12-14T12:00:00", 600, 0.0, 0),
]

ACTIVITIES = [
    {"id": aid, "name": name, "type": typ, "start_date_local": start,
     "moving_time": mt, "elapsed_time": mt + 120, "distance": dist, "icu_training_load": tl}
    for aid, name, typ, start, mt, dist, tl in ACTIVITY_ROWS
]


def _detail(row):
    aid, name, typ, start, mt, dist, tl = row
    detail = {"id": aid, "name": name, "type": typ, "start_date_local": start,
              "moving_time": mt, "elapsed_time": mt + 120, "distance": dist,
              "icu_training_load": tl, "average_heartrate": 140, "max_heartrate": 175,
              "device_name": "Testgeraet", "description": "Synthetische Notiz"}
    # Zonen zum Zeitpunkt der Einheit, wie intervals.icu sie an jeder Aktivität mitliefert.
    # Sie landen als Tupel im Verlauf (JSON: Listen) und müssen den Weg über den Cache überstehen.
    shares = (0.20, 0.30, 0.20, 0.15, 0.10, 0.05, 0.0)
    if typ in ("Ride", "VirtualRide"):
        detail.update({
            "icu_ftp": 255,
            "icu_power_zones": [55, 75, 90, 105, 120, 150, 999],
            "icu_hr_zones": [128, 141, 149, 157, 162, 167, 185],
            "icu_zone_times": [{"id": f"Z{i + 1}", "secs": int(mt * s)} for i, s in enumerate(shares)],
            "icu_hr_zone_times": [int(mt * s) for s in reversed(shares)],
        })
        if aid in ("r1001", "o2001"):
            detail["power_zone_names"] = ["Active Recovery", "Endurance", "Tempo", "Threshold",
                                          "VO2 Max", "Anaerobic", "Neuromuscular"]
            detail["hr_zone_names"] = ["Recovery", "Aerobic", "Tempo", "SubThreshold",
                                       "SuperThreshold", "Aerobic Capacity", "Anaerobic"]
    elif typ in ("Run", "TrailRun"):
        detail.update({
            "threshold_pace": 3.6,
            "pace_zones": [77.5, 87.7, 94.3, 100, 103.4, 111.5, 999],
            "icu_hr_zones": [130, 144, 152, 160, 165, 170, 188],
            "icu_hr_zone_times": [int(mt * s) for s in shares],
        })
    # Aufzeichnungen mit DFA α1 / Atemfrequenz: r1008 mit Streams, r1003 ohne (404).
    if aid in ("r1003", "r1008"):
        detail["stream_types"] = HRV_STREAM_TYPES
    # Ohne `average_torque` (wie bei Intervals.icu): Ø-Drehmoment wird aus Leistung/Trittfrequenz genähert.
    if aid == "r1008":
        detail.update({"icu_average_watts": 215, "average_cadence": 87.5})
    return detail


ROWS = {row[0]: row for row in ACTIVITY_ROWS}
INTERVALS_WITH_WORK = {"icu_intervals": [
    {"type": "WORK", "label": "Block 1", "start_time": 600, "moving_time": 300,
     "average_watts": 280, "average_heartrate": 160, "distance": 0.0,
     "average_dfa_a1": 0.6149, "average_respiration": None},
    {"type": "WORK", "label": "Block 2", "start_time": 1200, "moving_time": 300,
     "average_watts": 285, "average_heartrate": 163, "distance": 0.0,
     "average_dfa_a1": 0.0, "average_respiration": 31.25},
]}

EVENTS = [
    {"id": 901, "category": "WORKOUT", "start_date_local": "2026-12-16T18:00:00",
     "name": "Schwelle 2x20", "type": "Ride", "moving_time": 3600, "icu_training_load": 80,
     "description": "Aufwaermen\n- 10m 55%\n- 2x 20m 95%\n- 5m 50%\n", "indoor": True},
    {"id": 902, "category": "WORKOUT", "start_date_local": "2026-12-19T08:00:00",
     "name": "Lauf locker", "type": "Run", "moving_time": 2700, "description": "- 45m 70%"},
    {"id": 903, "category": "NOTE", "start_date_local": "2026-12-17T00:00:00", "name": "Ruhetag"},
]


def _base_routes():
    routes = {
        "/athlete/0": [{"body": ATHLETE}],
        f"/athlete/{ATHLETE_ID}/wellness": [{"body": WELLNESS}],
        f"/athlete/{ATHLETE_ID}/events": [{"body": EVENTS}],
        f"/athlete/{ATHLETE_ID}/activities": [
            {"status": 429, "headers": {"Retry-After": "3"}, "body": None},
            {"body": ACTIVITIES},
        ],
    }
    streams = {
        "r1001": [{"body": _streams(900, 1)}],
        "r1002": [{"body": _streams(900, 2, running=True)}],
        "r1003": [{"status": 404, "body": {"error": "nicht gefunden"}}],
        "r1004": [{"status": 500, "body": None}, {"body": _streams(900, 4)}],
        "r1005": [{"body": []}],
        "r1006": [{"error": "connection"}],
        "r1007": [{"body": _streams(900, 7)}],
        "r1008": [{"body": _hrv_streams(600, 8)}],
        "o2001": [{"body": _streams(900, 21)}],
        "o2002": [{"body": _streams(900, 22, running=True)}],
    }
    details_429 = {"r1004": [{"status": 429, "headers": {"Retry-After": "3"}, "body": None},
                             {"body": _detail(ROWS["r1004"])}]}
    intervals = {
        "r1001": [{"body": INTERVALS_WITH_WORK}],
        "r1002": [{"body": []}],
        "r1003": [{"body": {"icu_intervals": []}}],
        "r1004": [{"body": {"icu_intervals": []}}],
        "r1005": [{"body": {"icu_intervals": []}}],
        "r1006": [{"body": {"icu_intervals": []}}],
        "r1007": [{"body": {"icu_intervals": []}}],
        "r1008": [{"body": []}],
        "o2001": [{"body": {"icu_intervals": []}}],
        "o2002": [{"body": []}],
    }
    curves = {aid: [{"body": _curve(900 - 30 * i)}] for i, aid in enumerate(ROWS)}
    curves["r1003"] = [{"status": 404, "body": {"error": "nicht gefunden"}}]
    curves["r1007"] = [{"status": 422, "body": {"error": "abgelehnt"}}]
    for aid, row in ROWS.items():
        if aid == "x3001":
            continue
        routes[f"/activity/{aid}"] = details_429.get(aid, [{"body": _detail(row)}])
        routes[f"/activity/{aid}/intervals"] = intervals[aid]
        routes[f"/activity/{aid}/streams"] = streams[aid]
        routes[f"/activity/{aid}/power-curve"] = curves[aid]
    return routes


SCENARIOS = {
    "run1": {"conf": {"include_wellness": True, "detail_weeks": 12, "export_json": True,
                      "plan_days_ahead": 14},
             "cache_from": None, "routes_override": {}},
    "run2": {"conf": {"include_wellness": True, "detail_weeks": 12, "export_json": True,
                      "plan_days_ahead": 14},
             "cache_from": "run1", "routes_override": {}},
    "run3": {"conf": {"include_wellness": True, "detail_weeks": 12, "export_json": False,
                      "plan_days_ahead": 14},
             "cache_from": None,
             "routes_override": {f"/athlete/{ATHLETE_ID}/wellness": [{"error": "timeout"}]}},
}

# ---------------------------------------------------------------- Fake-HTTP

class FakeResponse:
    def __init__(self, spec):
        self.status_code = spec.get("status", 200)
        self.headers = dict(spec.get("headers", {}))
        self._spec = spec

    def json(self):
        if "raw" in self._spec:
            return json.loads(self._spec["raw"])
        return copy.deepcopy(self._spec.get("body"))

    def raise_for_status(self):
        if 400 <= self.status_code:
            raise requests.exceptions.HTTPError(str(self.status_code), response=self)


class FakeSession:
    """Liefert Antworten aus der Route. Gibt es mehrere, wird der Reihe nach genommen;
    die letzte bleibt bestehen. Unbekannte Routen brechen den Lauf ab."""

    def __init__(self, routes):
        self.routes = {k: list(v) for k, v in routes.items()}
        self.requests = []

    def get(self, url, params=None, timeout=None):
        assert url.startswith(API_BASE), url
        path = url[len(API_BASE):]
        self.requests.append({"method": "GET", "path": path,
                              "params": [[k, str(v)] for k, v in (params or {}).items()]})
        queue = self.routes.get(path)
        if not queue:
            raise RuntimeError(f"keine Fixture für {path}")
        spec = queue.pop(0) if len(queue) > 1 else queue[0]
        if spec.get("error") == "timeout":
            raise requests.exceptions.Timeout("timeout")
        if spec.get("error") == "connection":
            raise requests.exceptions.ConnectionError("connection")
        return FakeResponse(spec)


# ---------------------------------------------------------------- Ablauf wie der Knopf

def _one_click_summary(run, uploaded, errors, plan_note=""):
    """Kopie von export_helpers.one_click_summary (ohne Import der UI-Module)."""
    if run.get("quick_md"):
        head = f"✓ Letzte 7 Tage: {run.get('quick_count', 0)} Einheit(en)"
    elif run.get("cancelled") and run.get("window_ids"):
        head = "Abgebrochen – Quick-Export nicht aktualisiert"
    else:
        head = "Keine Einheit in den letzten 7 Tagen – Quick-Export unverändert"
    parts = [head, f"Historie + Detailarchiv ({run.get('detail_count', 0)} Einheiten)"]
    if run.get("backfilled"):
        parts.append(f"{run['backfilled']} ältere nachgeholt")
    if run.get("backfill_pending"):
        parts.append(f"{run['backfill_pending']} noch offen (nächster Klick)")
    if run.get("incomplete"):
        parts.append(f"{run['incomplete']} ohne Sekundendaten")
    if run.get("skipped"):
        parts.append(f"{run['skipped']} übersprungen")
    if run.get("removed"):
        parts.append(f"{run['removed']} gelöschte entfernt")
    if run.get("duplicates"):
        parts.append(f"{len(run['duplicates'])} mögliche Doppelaufzeichnung(en)")
    if run.get("wellness_error"):
        parts.append("ohne Erholungsdaten")
    if run.get("save_failed"):
        parts.append("Verlauf NICHT gespeichert")
    text = " · ".join(parts) + plan_note + _sync_summary(uploaded, errors)
    is_error = bool(errors) or bool(run.get("save_failed"))
    return text, is_error


def _one_click_details(run, uploaded, errors):
    """Kopie von export_helpers.one_click_details."""
    lines = [f"Drive ✓ {name}" for name in uploaded or []]
    lines += [f"Drive ✗ {err}" for err in errors or []]
    for a, b in run.get("duplicates") or []:
        lines.append(f"Mögliche Doppelaufzeichnung: {a.get('name')} ({a.get('id')}) und "
                     f"{b.get('name')} ({b.get('id')}), Start {str(a.get('start_date_local'))[:16]}")
    if run.get("wellness_error"):
        lines.append(f"Erholungsdaten fehlen: {run['wellness_error']}")
    return lines


def _sync_summary(uploaded, errors):
    """Kopie von export_helpers.sync_summary."""
    if errors:
        return f" · Drive-Sync unvollständig ({len(errors)} Fehler)"
    if uploaded:
        return " · Google Drive synchronisiert"
    return ""


def run_button(session, conf, cache_text):
    """Nachbau von QuickView._run_quicksync_task ohne Oberfläche und ohne Drive."""
    api = intervals_api.IntervalsApiService()
    status = []

    def status_cb(progress, text):
        status.append([progress, text])

    # Profil und Athleten-ID (build_current_profile, dann get_athlete_profile aus dem Cache).
    profile = api.build_current_profile(session, conf)
    athlete_id = api.get_athlete_profile(session)["athlete_id"]

    # Trainingsplan zuerst (QuickView._training_plan_files).
    status_cb(0.05, "Lade Trainingsplan...")
    plan_files = []
    days = export_support.normalize_plan_days(conf.get("plan_days_ahead"))
    try:
        plan_md, plan_count = export_support.export_training_plan(
            api, session, athlete_id, profile, days)
        plan_files = [("gemini_training_plan.md", plan_md)]
        plan_note = f" · Trainingsplan: {plan_count} Workout(s), {days} Tage"
    except Exception as ex:  # noqa: BLE001 - so wie die App
        plan_count, plan_note = None, f" · Trainingsplan nicht aktualisiert ({intervals_api.friendly_error(ex)})"

    # Cache laden: load_cache liefert {"activities": []} oder die Datei, danach Migration.
    cache = json.loads(cache_text) if cache_text else {"activities": []}
    saves = []

    def save_cb(data):
        saves.append(json.dumps(data, ensure_ascii=False))
        return True

    migrated = export_support.migrate_cache(cache)
    if migrated:
        save_cb(cache)

    run = export_support.run_one_click(
        api, session, athlete_id, profile, cache,
        include_wellness=conf.get("include_wellness", True),
        detail_weeks=conf.get("detail_weeks"),
        should_cancel=lambda: False,
        status_cb=status_cb,
        save_cb=save_cb,
    )

    # Dateien in der Reihenfolge der App (QuickView._run_quicksync_task).
    files = []
    if run["quick_md"]:
        files.append(("gemini_quick_export.md", run["quick_md"]))
        if conf.get("export_json", False):
            quick_json = json.dumps(
                analysis.build_final_json(run["quick_activities"], profile,
                                          run["wellness_map"], mode="quick"),
                indent=2, ensure_ascii=False, allow_nan=False)
            files.append(("gemini_quick_export.json", quick_json))
    for name, text in (("gemini_training_history.md", run["history_md"]),
                       ("gemini_training_details.md", run["details_md"])):
        if text:
            files.append((name, text))
    files += plan_files

    names = [name for name, _ in files]
    uploaded_ok = names[:]
    summary_ok = _one_click_summary(run, uploaded_ok, [], plan_note)
    details_ok = _one_click_details(run, uploaded_ok, [])
    summary_err = _one_click_summary(run, names[:1], ["Drive-Fehler 503"], plan_note)

    result = {k: v for k, v in run.items()
              if k not in ("quick_md", "history_md", "details_md")}
    expected = {
        "requests": session.requests,
        "waits_ms": list(WAITS_MS),
        "status": status,
        "plan": {"note": plan_note},
        "cache_migrated": migrated,
        "cache_saves": len(saves),
        "files": names,
        "result": result,
        "summary_ok": {"text": summary_ok[0], "is_error": summary_ok[1]},
        "details_ok": details_ok,
        "summary_err": {"text": summary_err[0], "is_error": summary_err[1]},
    }
    return expected, files, json.dumps(cache, ensure_ascii=False, allow_nan=False)


def _write_text(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(text.encode("utf-8"))


def main():
    fixtures = {
        "now": "2026-12-15T10:30:00",
        "today": "2026-12-15",
        "api_key": API_KEY,
        "athlete_id": ATHLETE_ID,
        "scenarios": {name: {"conf": s["conf"], "cache_from": s["cache_from"],
                             "routes_override": s["routes_override"]}
                      for name, s in SCENARIOS.items()},
    }
    os.makedirs(OUT, exist_ok=True)
    cache_by_run = {}
    for name, scenario in SCENARIOS.items():
        routes = _base_routes()
        routes.update(scenario["routes_override"])
        session = FakeSession(routes)
        WAITS_MS.clear()
        cache_text = cache_by_run.get(scenario["cache_from"]) if scenario["cache_from"] else None
        expected, files, cache_out = run_button(session, scenario["conf"], cache_text)
        run_dir = os.path.join(OUT, name)
        for file_name, text in files:
            _write_text(os.path.join(run_dir, file_name), text)
        _write_text(os.path.join(run_dir, "cache.json"), cache_out)
        _write_text(os.path.join(run_dir, "expected.json"),
                    json.dumps(expected, ensure_ascii=False, indent=2, allow_nan=False) + "\n")
        cache_by_run[name] = cache_out
        print(f"{name}: {len(session.requests)} Anfragen, {len(WAITS_MS)} Wartezeiten, "
              f"Dateien {[n for n, _ in files]}")

    _write_text(os.path.join(OUT, "fixtures.json"),
                json.dumps({**fixtures, "routes": _base_routes()}, ensure_ascii=False,
                           indent=1, allow_nan=False) + "\n")
    print("Fertig:", OUT)


if __name__ == "__main__":
    main()
